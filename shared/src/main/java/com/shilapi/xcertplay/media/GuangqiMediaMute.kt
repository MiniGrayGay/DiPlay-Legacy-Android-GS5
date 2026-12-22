package com.shilapi.xcertplay.media

import android.content.Context
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import android.util.Log
import android.widget.Toast
import com.shilapi.xcertplay.shared.R
import java.lang.reflect.Proxy
import java.util.concurrent.FutureTask
import java.util.concurrent.TimeUnit

/**
 * Guangqi head unit: the car's own media mute, logged and shown. DiPlay never sets or clears it.
 *
 * The flag is `DspService.isMediaMute` in system_server. It is kept in the vendor backup
 * (`LAST_MEDIA_MUTE`), so it survives a reboot and every reconnect, and while it is on every DSP
 * source switch keeps the media channel at zero: CarPlay plays and nothing is heard. In the stock
 * image only these turn it on: the mute key on its release (wheel bit 0x01 or panel bit 0x20, key
 * 164, `PhoneWindowManager` → `DspManager.setMute(false)`, which toggles), the voice assistant
 * (`GaeiSpeechAdapter` → `setMediaMute()`, `GaeiAudio` → `setMute(true)`), and the boot restore of
 * `LAST_MEDIA_MUTE`. No source request, release, failure or call turns it on. A volume key
 * (`setUnmute`) or a media volume set (`setVolumeByFlag(vol, 0)`) turns it off.
 *
 * So this logs the state at session start and at the end of each DiPlay call, Siri or guidance hold,
 * and every change while DiPlay runs. When it turns on, it copies the system log lines that name who
 * did it, before the car's log buffer drops them. Whenever it is found on, a short message on the
 * screen says that a volume key turns it off: the driver decides, DiPlay does not unmute.
 */
internal object GuangqiMediaMute {
    private const val TAG = "DiPlay-GQ-MediaMute"
    private const val DSP_CLASS = "android.os.DspManager"
    private const val LISTENER_CLASS = "android.os.DspManager\$OnMeidaMuteStateChangedListener"
    private const val EVIDENCE_SECONDS = 10L
    private const val EVIDENCE_LINES = 40
    /** At most one on-screen message in this long, so a session start right after a call shows one. */
    private const val HINT_INTERVAL_MILLIS = 15_000L
    private val EVIDENCE = Regex(
        "KeyCode: 164|doSetMute|press mute|setMediaMute|setUnmute|set media mute|set mute long press|" +
            "muteVolume|媒体静音|解除媒体静音|setVolumeControl|DealVolumeCommand|init mediaMute",
    )

    @Volatile private var sink: (String) -> Unit = {}
    // Kept so the manager and its callback binder live as long as the process.
    @Volatile private var watched: Any? = null
    @Volatile private var last: Boolean? = null
    @Volatile private var lastHintMillis = 0L
    private val main = Handler(Looper.getMainLooper())

    /** The car's media mute, or null where this image has no DSP service. */
    fun state(context: Context): Boolean? = runCatching {
        val dsp = context.applicationContext.getSystemService("dsp") ?: return null
        dsp.javaClass.getMethod("isMediaMute").invoke(dsp) as? Boolean
    }.getOrNull()

    /** Logs the state at [moment], such as the start of a session or the end of a call. */
    fun check(context: Context, moment: String, log: (String) -> Unit) {
        val muted = state(context) ?: return
        last = muted
        val line = "Audio: car media mute=${if (muted) "on" else "off"} at $moment (DSP policy ${policy(context)})" +
            if (muted) "; CarPlay is not heard until a volume or mute key turns it off" else ""
        Log.i(TAG, line)
        runCatching { log(line) }
        if (muted) hint(context)
    }

    /** Tells the driver the car's media mute is on and that a volume key turns it off. */
    fun hint(context: Context) {
        val now = SystemClock.elapsedRealtime()
        if (lastHintMillis != 0L && now - lastHintMillis < HINT_INTERVAL_MILLIS) return
        lastHintMillis = now
        val app = context.applicationContext
        main.post {
            runCatching { Toast.makeText(app, R.string.car_media_mute_hint, Toast.LENGTH_LONG).show() }
                .onFailure { Log.w(TAG, "media mute hint failed", it) }
        }
    }

    /** Logs each change of the car's media mute. Registers once per process; [log] replaces the last. */
    fun watch(context: Context, log: (String) -> Unit) {
        sink = log
        if (watched != null) return
        synchronized(this) {
            if (watched != null) return
            runCatching {
                val app = context.applicationContext
                val dsp = app.getSystemService("dsp") ?: return
                val managerClass = Class.forName(DSP_CLASS)
                val listenerClass = Class.forName(LISTENER_CLASS)
                val listener = Proxy.newProxyInstance(listenerClass.classLoader, arrayOf(listenerClass)) { proxy, method, args ->
                    when (method.name) {
                        "onMediaMuteStateChanged" -> { (args?.getOrNull(0) as? Boolean)?.let { changed(app, it) }; null }
                        "hashCode" -> System.identityHashCode(proxy)
                        "equals" -> proxy === args?.firstOrNull()
                        "toString" -> "DiPlayMediaMuteWatch"
                        else -> null
                    }
                }
                managerClass.getMethod("setOnMediaMuteStateChangedListener", listenerClass).invoke(dsp, listener)
                watched = dsp
            }.onFailure { Log.w(TAG, "media mute watch unavailable", it) }
        }
    }

    private fun changed(app: Context, muted: Boolean) {
        val before = last
        last = muted
        val line = "Audio: car media mute changed ${before?.let { if (it) "on" else "off" } ?: "?"} -> " +
            "${if (muted) "on" else "off"} (DSP policy ${policy(app)})"
        Log.i(TAG, line)
        runCatching { sink(line) }
        if (muted) {
            evidence()
            hint(app)
        }
    }

    /** The system log lines that show who turned the mute on: a key, the voice assistant, or neither. */
    private fun evidence() {
        val task = FutureTask {
            val process = ProcessBuilder("/system/bin/logcat", "-d", "-b", "main", "-v", "threadtime", "-t", "3000")
                .redirectErrorStream(true).start()
            try {
                process.inputStream.bufferedReader().useLines { lines ->
                    lines.filter { EVIDENCE.containsMatchIn(it) }.toList().takeLast(EVIDENCE_LINES)
                }
            } finally { process.destroy() }
        }
        Thread {
            Thread(task, "diplay-mute-evidence").apply { isDaemon = true; start() }
            val lines = runCatching { task.get(EVIDENCE_SECONDS, TimeUnit.SECONDS) }
                .getOrElse { task.cancel(true); null }
            val report = sink
            if (lines == null) {
                runCatching { report("Audio: car media mute evidence unavailable") }
                return@Thread
            }
            runCatching { report("Audio: car media mute evidence lines=${lines.size}; no key 164 and no voice line means neither") }
            lines.forEach { runCatching { report("Audio:   $it") } }
        }.apply { isDaemon = true; name = "diplay-mute-report"; start() }
    }

    private fun policy(context: Context): String = runCatching {
        val dsp = context.applicationContext.getSystemService("dsp") ?: return "?"
        (dsp.javaClass.getMethod("getAudioStrategy").invoke(dsp) as? Int)?.toString() ?: "?"
    }.getOrDefault("?")
}
