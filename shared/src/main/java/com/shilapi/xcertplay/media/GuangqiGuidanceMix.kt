package com.shilapi.xcertplay.media

import android.content.Context
import android.os.Handler
import android.os.HandlerThread
import android.os.Looper
import android.util.Log

/**
 * Guangqi head unit, self-mix (`docs/SELF_MIX_PLAN.md` stage 2): guidance mixed by DiPlay into the
 * music stream, used instead of [GuangqiNavigationSource] for a connection that started with the
 * standing microphone on. Source 27 is never asked for, so the DSP stays in its media mode and
 * DiPlay's own output plays at the media volume:
 *
 * - At the first audible guidance write of a prompt, the media and navigation levels are read from
 *   `DspManager` and turned into a PCM gain ([GuangqiSelfMix.guidanceGainDb]); navigation level 0
 *   mutes the prompt. DiPlay's music goes down by the guidance music setting
 *   ([GuangqiGuidanceMusic], default 6 dB) over 300 ms.
 * - The hold ends as with source 27: the guidance track's latency less 50 ms after the last audible
 *   write. Music comes back over 500 ms.
 * - Over the radio or Bluetooth music (DSP policy 2 or 4) the DSP does not play Android at all, so
 *   mixing cannot be heard. The prompt then holds the voice source 25 through [GuangqiAssistantSource],
 *   as Siri does: the radio pauses for the prompt, which plays at the voice volume with no gain.
 *
 * A prompt waits ([awaitGate]) only until its gain is known, or over the radio until the car has
 * switched, at most [GuangqiNavigationSource.GATE_TIMEOUT_MILLIS].
 */
internal class GuangqiGuidanceMix(
    private val api: GuangqiNavigationSource.CarAudioSourceApi?,
    private val voiceSource: GuangqiAssistantSource?,
    private val handler: Handler,
    private val prefs: android.content.SharedPreferences?,
    private val nowNanos: () -> Long = System::nanoTime,
) {
    /** The audio sink's side: its music, and how long its guidance takes to be heard. */
    interface Music {
        /** DiPlay's music volume during guidance, 1 for full. */
        fun setGuidanceDuck(volume: Float)
        fun navigationLatencyMillis(): Long = GuangqiNavigationSource.DEFAULT_GUIDANCE_LATENCY_MILLIS
    }

    val available: Boolean get() = api != null

    /** The gain the guidance writer multiplies its PCM by; 0 mutes. Set before the gate opens. */
    @Volatile var gain: Float = 1f
        private set

    @Volatile private var lastPcmNanos = 0L
    @Volatile private var wanted = false
    @Volatile private var gateOpen = true
    private val gateLock = Object()

    // Handler thread only below.
    private var report: (String) -> Unit = {}
    private var music: Music? = null
    private val check = Runnable { checkIdle() }
    private var releaseMillis = GuangqiNavigationSource.DEFAULT_RELEASE_MILLIS
    /** DiPlay's music volume as last set, and the steps still to come. */
    private var musicVolume = 1f
    private var ramp: Runnable? = null
    /** Set while the voice source is held for a prompt over the radio. */
    private var voiceHeld = false
    private val voiceToken = Any()
    private var switchWaitStarted = 0L

    /** Blocks the guidance writer until the prompt's gain is set, at most [timeoutMillis]. */
    fun awaitGate(timeoutMillis: Long): Boolean {
        if (gateOpen) return true
        val deadline = System.nanoTime() + timeoutMillis * 1_000_000L
        synchronized(gateLock) {
            while (!gateOpen) {
                val left = (deadline - System.nanoTime()) / 1_000_000L
                if (left <= 0) break
                gateLock.wait(left)
            }
        }
        return gateOpen
    }

    private fun openGate(reason: String) {
        if (gateOpen) return
        synchronized(gateLock) {
            gateOpen = true
            gateLock.notifyAll()
        }
        lastPcmNanos = nowNanos()
        if (reason.isNotEmpty()) log("guidance mix: guidance plays ($reason)")
    }

    /** Called on every guidance PCM write; [audible] is false for silence. */
    fun onNavigationPcm(report: (String) -> Unit, music: Music, audible: Boolean) {
        if (!audible) return
        lastPcmNanos = nowNanos()
        if (api == null || wanted) return
        wanted = true
        gateOpen = false
        handler.post { start(report, music) }
    }

    /** The audio sink closed: music back at once, voice source given back. */
    fun releaseNow() {
        if (api == null) return
        handler.post { release("audio closed", fade = false) }
    }

    private fun start(report: (String) -> Unit, music: Music) {
        this.report = report
        this.music = music
        releaseMillis = runCatching { music.navigationLatencyMillis() }.getOrNull()
            ?.let { (it - GuangqiNavigationSource.EARLY_MILLIS).coerceIn(MIN_RELEASE_MILLIS, MAX_RELEASE_MILLIS) }
            ?: GuangqiNavigationSource.DEFAULT_RELEASE_MILLIS
        val policy = runCatching { api?.dspPolicy() }.getOrNull()
        if (policy in DEAF_POLICIES && voiceSource != null) {
            // Android is not heard: take the DSP for the prompt as Siri does, at the voice volume.
            gain = 1f
            voiceHeld = true
            voiceSource.started(voiceToken, "guidance", report)
            switchWaitStarted = nowNanos()
            log("guidance mix: DSP policy $policy does not play DiPlay, voice source for the prompt")
            handler.postDelayed({ awaitSwitch() }, SWITCH_POLL_MILLIS)
        } else {
            val levels = runCatching { api?.levels() }.getOrNull()
            if (levels == null) {
                gain = 1f
                log("guidance mix: car volumes unreadable, gain 0 dB")
            } else {
                val (media, navi) = levels
                val db = GuangqiSelfMix.guidanceGainDb(media, navi)
                val drive = db?.let(GuangqiSelfMix::driveDb) ?: 0f
                gain = db?.let { GuangqiSelfMix.linear(it + drive) } ?: 0f
                log("guidance mix: media $media (${GuangqiSelfMix.dspDb(media)} dB) navi $navi " +
                    "(${"%.1f".format(GuangqiSelfMix.toneDb(navi))} dB) " +
                    (if (db == null) "muted" else "gain ${"%+.1f".format(db)} dB" +
                        (if (drive > 0f) " and ${"%+.1f".format(drive)} dB into the limiter" else "")))
            }
            if (gain > 0f) duckMusic()
            openGate("")
        }
        handler.removeCallbacks(check)
        handler.postDelayed(check, releaseMillis)
    }

    /** Over the radio: guidance plays once the DSP has left the radio, or after the timeout anyway. */
    private fun awaitSwitch() {
        if (gateOpen || !voiceHeld) return
        val policy = runCatching { api?.dspPolicy() }.getOrNull()
        val waited = (nowNanos() - switchWaitStarted) / 1_000_000L
        when {
            policy != null && policy !in DEAF_POLICIES ->
                handler.postDelayed({ openGate("car switched to policy $policy") }, GuangqiNavigationSource.GATE_SETTLE_MILLIS)
            waited >= GuangqiNavigationSource.GATE_TIMEOUT_MILLIS -> openGate("no switch after ${waited}ms")
            else -> handler.postDelayed({ awaitSwitch() }, SWITCH_POLL_MILLIS)
        }
    }

    private fun duckMusic() {
        val duckDb = prefs?.let(GuangqiGuidanceMusic::duckDb) ?: GuangqiGuidanceMusic.DEFAULT_DUCK_DB
        val target = GuangqiSelfMix.linear(-duckDb.toFloat())
        if (target == musicVolume && ramp == null) return
        log("guidance mix: music -$duckDb dB fade ${GuangqiSelfMix.DUCK_DOWN_MILLIS}ms")
        fade(target, GuangqiSelfMix.DUCK_DOWN_MILLIS)
    }

    private fun restoreMusic(fade: Boolean) {
        if (musicVolume == 1f && ramp == null) return
        if (!fade) {
            stopRamp()
            setMusic(1f)
            log("guidance mix: music restored")
            return
        }
        log("guidance mix: restore ${GuangqiSelfMix.DUCK_UP_MILLIS}ms")
        fade(1f, GuangqiSelfMix.DUCK_UP_MILLIS)
    }

    private fun fade(target: Float, millis: Long) {
        stopRamp()
        val steps = ArrayDeque(GuangqiSelfMix.rampSteps(musicVolume, target, millis))
        val next = object : Runnable {
            override fun run() {
                val volume = steps.removeFirstOrNull() ?: run { ramp = null; return }
                setMusic(volume)
                if (steps.isEmpty()) ramp = null else handler.postDelayed(this, GuangqiSelfMix.DUCK_STEP_MILLIS)
            }
        }
        ramp = next
        next.run()
    }

    private fun stopRamp() {
        ramp?.let(handler::removeCallbacks)
        ramp = null
    }

    private fun setMusic(volume: Float) {
        musicVolume = volume
        runCatching { music?.setGuidanceDuck(volume) }
    }

    private fun checkIdle() {
        if (!gateOpen) {
            handler.postDelayed(check, releaseMillis)
            return
        }
        val idleMillis = (nowNanos() - lastPcmNanos) / 1_000_000L
        if (idleMillis < releaseMillis) {
            handler.postDelayed(check, releaseMillis - idleMillis + RECHECK_SLACK_MILLIS)
        } else {
            release("${idleMillis}ms after the last audible guidance, hold ${releaseMillis}ms", fade = true)
        }
    }

    private fun release(reason: String, fade: Boolean) {
        handler.removeCallbacks(check)
        openGate(reason)
        restoreMusic(fade)
        if (voiceHeld) {
            voiceHeld = false
            voiceSource?.ended(voiceToken)
        }
        wanted = false
    }

    private fun log(message: String) {
        Log.i(TAG, message)
        runCatching { report("Audio: $message") }
    }

    companion object {
        private const val TAG = "DiPlay-GQ-GuidanceMix"
        /** Radio and Bluetooth music: the DSP does not play Android's output. */
        private val DEAF_POLICIES = setOf(2, 4)
        private const val SWITCH_POLL_MILLIS = 50L
        private const val MIN_RELEASE_MILLIS = 250L
        private const val MAX_RELEASE_MILLIS = 1_500L
        private const val RECHECK_SLACK_MILLIS = 50L

        @Volatile private var shared: GuangqiGuidanceMix? = null

        /** The process-wide instance; inert where the car's source manager is missing. */
        fun get(context: Context): GuangqiGuidanceMix = shared ?: synchronized(this) {
            shared ?: run {
                val app = context.applicationContext
                val api = GuangqiNavigationSource.reflectedApi(app)
                val looper = if (api != null) HandlerThread("diplay-gq-guidance-mix").apply { start() }.looper
                    else Looper.getMainLooper()
                val voice = runCatching { GuangqiAssistantSource.get(app) }.getOrNull()?.takeIf { it.available }
                GuangqiGuidanceMix(api, voice, Handler(looper),
                    app.getSharedPreferences(GuangqiGuidanceMusic.PREFS, Context.MODE_PRIVATE)).also { shared = it }
            }
        }
    }
}
