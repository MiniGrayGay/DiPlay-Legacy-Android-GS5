package com.shilapi.xcertplay.media

import android.content.Context
import android.os.Handler
import android.os.HandlerThread
import android.os.Looper
import android.util.Log

/**
 * Guangqi head unit, self-mix (`docs/SELF_MIX_PLAN.md` stage 2): guidance mixed by DiPlay into the
 * music stream, used instead of [GuangqiNavigationSource] for a connection that started with the
 * standing microphone on. Source 27 is never asked for, so the DSP stays in its media mode:
 *
 * - At the first audible guidance write of a prompt, the media and navigation levels are read from
 *   `DspManager`. The car's main volume is raised to where the prompt is as loud as in the car's own
 *   navigation mode ([CarPromptLevel], [GuangqiSelfMix.raisedLevel]), and everything else DiPlay
 *   plays goes down by the same dB, so only the prompt gets louder. DiPlay's sound goes down first
 *   and the car up after it, and the other way round at the end: a mismatch is a short dip, never a
 *   burst. The iPhone's sound is what is lowered; the car's own beeps are louder during a prompt.
 * - Volume keys then set the navigation level, and the running prompt follows.
 * - With the car's media muted the prompt is still heard, as the car's own guidance is: DiPlay keeps
 *   its music silent, and the car's channel opens for the prompt only. The mute itself stays on.
 * - Without that (volume keys left to the car, hook of an older DiPlay until a restart, reversing,
 *   another player such as USB music on the car, which DiPlay could not lower) guidance is raised in
 *   PCM instead ([GuangqiSelfMix.guidanceGainDb]).
 * - Navigation level 0 mutes the prompt. DiPlay's music goes down by the guidance music setting
 *   ([GuangqiGuidanceMusic], default 6 dB) over 300 ms, on top of the above.
 * - The hold ends as with source 27: the guidance track's latency less 50 ms after the last audible
 *   write. Music comes back over 500 ms.
 * - Over the radio or Bluetooth music (DSP policy 2 or 4) the DSP does not play Android at all, so
 *   mixing cannot be heard. The prompt then holds the voice source 25 through [GuangqiAssistantSource],
 *   as Siri does: the radio pauses for the prompt, which plays at the voice volume with no gain.
 *
 * A prompt waits ([awaitGate]) only until its gain is known and the volume will be up in time, or
 * over the radio until the car has switched, at most [GuangqiNavigationSource.GATE_TIMEOUT_MILLIS].
 */
internal class GuangqiGuidanceMix(
    private val api: GuangqiNavigationSource.CarAudioSourceApi?,
    private val voiceSource: GuangqiAssistantSource?,
    private val handler: Handler,
    private val prefs: android.content.SharedPreferences?,
    private val carLevel: () -> CarPromptLevel? = { promptLevel },
    private val nowNanos: () -> Long = System::nanoTime,
) {
    /** The audio sink's side: its sound, and how long its guidance takes to be heard. */
    interface Music {
        /** DiPlay's music volume during guidance, 1 for full. */
        fun setGuidanceDuck(volume: Float)
        /** Volume of everything but guidance, calls and Siri included, while the car's is raised. */
        fun setRaiseCompensation(volume: Float) {}
        /** Music silent, whatever else holds: the car's muted channel is open for a prompt. Calls are not music. */
        fun setMusicMuted(muted: Boolean) {}
        /** How long a change of these volumes takes to be heard. */
        fun volumeLatencyMillis(): Long = GuangqiNavigationSource.DEFAULT_LATENCY_MILLIS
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
    /** The car's main volume while this prompt holds it, and the levels it was worked out from. */
    private var held: CarPromptLevel? = null
    private var ownLevel = 0
    private var navigationLevel = 0
    /** The DSP step DiPlay's other sound makes up for now, [ownLevel] when nothing is raised. */
    private var compensated = 0
    private var raise: Runnable? = null
    private val levelListener = object : CarPromptLevel.Listener {
        override fun onLost(reason: String) {
            handler.post { levelLost(reason) }
        }

        override fun onNavigationLevel(level: Int) {
            handler.post { navigationLevelChanged(level) }
        }

        override fun onMute(muted: Boolean) {
            handler.post { if (held != null) muteMusic(muted) }
        }
    }
    private var musicMuted = false
    private val unmuteMusic = Runnable { muteMusic(false) }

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
            var wait = 0L
            if (levels == null) {
                gain = 1f
                log("guidance mix: car volumes unreadable, gain 0 dB")
            } else {
                val (media, navi) = levels
                wait = setLoudness(media, navi)
            }
            if (gain > 0f) duckMusic()
            if (wait > 0) handler.postDelayed({ openGate("car level raised") }, wait) else openGate("")
        }
        handler.removeCallbacks(check)
        handler.postDelayed(check, releaseMillis)
    }

    /**
     * Raises the car's volume for guidance, or guidance in PCM where that is not possible. Returns how
     * long guidance has to wait for the car's volume; nothing in the usual case, where the guidance
     * track's own buffer takes longer.
     */
    private fun setLoudness(media: Int, navi: Int): Long {
        navigationLevel = navi
        val car = held ?: carLevel()
        val other = otherPlayer()
        val refusal = when {
            car == null -> "volume hook not ready"
            other != null -> "car source $other is playing"
            else -> raiseCar(car, media, navi)
        }
        if (refusal == null) {
            val level = GuangqiSelfMix.raisedLevel(ownLevel, navi)
            val db = GuangqiSelfMix.raisedGainDb(ownLevel, navi, level)
            gain = db?.let(GuangqiSelfMix::linear) ?: 0f
            log(levelsLine(ownLevel, navi) +
                (if (level == ownLevel) "car level stays" else "car level $ownLevel → $level (${GuangqiSelfMix.dspDb(level)} dB), " +
                    "other sound ${GuangqiSelfMix.dspDb(ownLevel) - GuangqiSelfMix.dspDb(level)} dB") +
                (if (db == null) ", muted" else ", gain ${"%+.1f".format(db)} dB") +
                (if (musicMuted) "; car media muted, music silent and open for the prompt" else ""))
            val up = upDelayMillis() + (level - compensated).coerceAtLeast(0) * GuangqiSelfMix.RAISE_STEP_MILLIS
            moveCompensation(level)
            val heardAfter = runCatching { music?.navigationLatencyMillis() }.getOrNull()
                ?: GuangqiNavigationSource.DEFAULT_GUIDANCE_LATENCY_MILLIS
            return if (level > ownLevel || musicMuted) (up - heardAfter).coerceAtLeast(0L) else 0L
        }
        setPcmGain(media, navi, refusal)
        return 0L
    }

    /** Asks for the level; returns why not, or null with [held], [ownLevel] and [compensated] set. */
    private fun raiseCar(car: CarPromptLevel, media: Int, navi: Int): String? {
        var own = if (held != null) ownLevel else media
        // Twice at most: with volume following speed the car may play the media level a few steps higher.
        repeat(2) {
            val level = GuangqiSelfMix.raisedLevel(own, navi)
            val delay = if (held != null && level < compensated) downDelayMillis() else upDelayMillis()
            val answer = runCatching { car.hold(level, delay, GuangqiSelfMix.RAISE_STEP_MILLIS, levelListener) }
                .getOrElse { CarPromptLevel.Answer("call failed: $it", own) }
            if (answer.refusal != null) {
                if (held != null) forgetLevel()
                return answer.refusal
            }
            if (held == null) {
                held = car
                // Nothing raised and nothing on its way back: the starting point is the car's own level.
                if (raise == null) compensated = answer.ownLevel
            }
            ownLevel = answer.ownLevel
            handler.removeCallbacks(unmuteMusic)
            muteMusic(answer.muted)
            if (answer.ownLevel == own) return null
            own = answer.ownLevel
        }
        return null
    }

    /** The car's source when it is another player on Android's output; raising would make it louder too. */
    private fun otherPlayer(): Int? =
        runCatching { api?.currentSource() }.getOrNull()?.takeIf { it in OTHER_PLAYERS }

    private fun muteMusic(muted: Boolean) {
        if (musicMuted == muted) return
        musicMuted = muted
        runCatching { music?.setMusicMuted(muted) }
    }

    /** The way without the car's volume: gain in PCM, the limiter taking the peaks. */
    private fun setPcmGain(media: Int, navi: Int, reason: String) {
        val db = GuangqiSelfMix.guidanceGainDb(media, navi)
        val drive = db?.let(GuangqiSelfMix::driveDb) ?: 0f
        gain = db?.let { GuangqiSelfMix.linear(it + drive) } ?: 0f
        log(levelsLine(media, navi) + "car level not raised ($reason), " +
            (if (db == null) "muted" else "gain ${"%+.1f".format(db)} dB" +
                (if (drive > 0f) " and ${"%+.1f".format(drive)} dB into the limiter" else "")))
    }

    private fun levelsLine(media: Int, navi: Int) =
        "guidance mix: media $media (${GuangqiSelfMix.dspDb(media)} dB) navi $navi " +
            "(${"%.1f".format(GuangqiSelfMix.toneDb(navi))} dB): "

    /** After DiPlay's own sound has been heard going down. */
    private fun upDelayMillis() = volumeLatencyMillis() + GuangqiSelfMix.RAISE_SLACK_MILLIS

    /** Before DiPlay's own sound is heard coming up. */
    private fun downDelayMillis() = (volumeLatencyMillis() - GuangqiSelfMix.RAISE_SLACK_MILLIS).coerceAtLeast(0L)

    private fun volumeLatencyMillis(): Long = (runCatching { music?.volumeLatencyMillis() }.getOrNull()
        ?: GuangqiNavigationSource.DEFAULT_LATENCY_MILLIS).coerceIn(MIN_VOLUME_LATENCY_MILLIS, MAX_VOLUME_LATENCY_MILLIS)

    /** DiPlay's other sound, one DSP step at a time to what makes up for [level]. */
    private fun moveCompensation(level: Int) {
        raise?.let(handler::removeCallbacks)
        raise = null
        val own = ownLevel
        val next = object : Runnable {
            override fun run() {
                if (compensated == level) {
                    raise = null
                    return
                }
                compensated += if (level > compensated) 1 else -1
                setCompensation(own, compensated)
                if (compensated == level) raise = null else handler.postDelayed(this, GuangqiSelfMix.RAISE_STEP_MILLIS)
            }
        }
        raise = next
        next.run()
    }

    private fun setCompensation(own: Int, level: Int) {
        runCatching { music?.setRaiseCompensation(GuangqiSelfMix.compensation(own, level)) }
    }

    /** The car's level is its own again; so is the rest of DiPlay's sound, at once. */
    private fun forgetLevel() {
        held = null
        raise?.let(handler::removeCallbacks)
        raise = null
        if (compensated != ownLevel) {
            compensated = ownLevel
            setCompensation(ownLevel, ownLevel)
        }
        handler.removeCallbacks(unmuteMusic)
        muteMusic(false)
    }

    /** Gives the level back: the car goes down first, then DiPlay's other sound comes up. */
    private fun returnLevel(fade: Boolean) {
        val car = held ?: return
        val delay = if (fade) downDelayMillis() else 0L
        runCatching { car.release(delay) }
        if (!fade) return forgetLevel()
        held = null
        moveCompensation(ownLevel)
        // The mute is closed by then, so the music that comes back is not heard.
        if (musicMuted) handler.postDelayed(unmuteMusic, delay + GuangqiSelfMix.RAISE_SLACK_MILLIS)
    }

    private fun levelLost(reason: String) {
        if (held == null) return
        forgetLevel()
        if (wanted) setPcmGain(ownLevel, navigationLevel, reason)
    }

    private fun navigationLevelChanged(level: Int) {
        if (held == null || !wanted || level == navigationLevel) return
        setLoudness(ownLevel, level)
        if (gain > 0f) duckMusic()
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
        if (held?.renew() == false) levelLost("no longer held")
        val other = if (held != null) otherPlayer() else null
        if (other != null) {
            returnLevel(fade = true)
            setPcmGain(ownLevel, navigationLevel, "car source $other is playing")
        }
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
        if (held != null) {
            log("guidance mix: car level back to $ownLevel" + if (musicMuted) ", mute closed" else "")
            returnLevel(fade)
        }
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
        /** `sources_conf.xml`, policy 0 (Android's output) but not DiPlay: USB music and video, read-out messages, CarLife. */
        private val OTHER_PLAYERS = setOf(10, 11, 12, 13, 14, 15, 22)
        private const val SWITCH_POLL_MILLIS = 50L
        private const val MIN_RELEASE_MILLIS = 250L
        private const val MAX_RELEASE_MILLIS = 1_500L
        private const val RECHECK_SLACK_MILLIS = 50L
        private const val MIN_VOLUME_LATENCY_MILLIS = 40L
        private const val MAX_VOLUME_LATENCY_MILLIS = 500L

        /** Set once the car's system process has the volume hook that carries it; null where it does not. */
        @Volatile var promptLevel: CarPromptLevel? = null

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
