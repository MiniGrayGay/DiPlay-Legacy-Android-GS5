package com.shilapi.xcertplay.media

import android.content.Context
import android.os.Handler
import android.os.HandlerThread

/**
 * Guangqi head unit: one diplay.log line whenever the DSP policy or the car's current audio source
 * changes during a CarPlay session, whoever changed it. Before, the log only showed the sources
 * DiPlay itself asked for, so the radio or Bluetooth taking the DSP mid-session was invisible.
 *
 * Two cheap Binder reads every [POLL_MILLIS] on its own thread, only while a session is up. The
 * guidance and Siri pollers run only around a prompt or a Siri/call stream, so they cannot cover
 * this. Inert on other head units.
 */
internal class GuangqiDspWatch(
    private val api: GuangqiNavigationSource.CarAudioSourceApi?,
    private val handler: Handler,
) {
    // Handler thread only.
    private var log: ((String) -> Unit)? = null
    private var last: DspState? = null
    private var unreadableReported = false
    private val poll = Runnable { poll() }

    fun sessionStarted(log: (String) -> Unit) {
        if (api == null) return
        handler.post {
            this.log = log
            last = null
            unreadableReported = false
            handler.removeCallbacks(poll)
            poll()
        }
    }

    fun sessionEnded() {
        if (api == null) return
        handler.post {
            handler.removeCallbacks(poll)
            log = null
            last = null
        }
    }

    private fun poll() {
        val car = api ?: return
        val sink = log ?: return
        val state = DspState(
            policy = runCatching { car.dspPolicy() }.getOrNull(),
            source = runCatching { car.currentSource() }.getOrNull(),
        )
        if (state.policy == null && state.source == null) {
            if (!unreadableReported) {
                unreadableReported = true
                runCatching { sink("Audio: DSP state unavailable") }
            }
        } else {
            describeChange(last, state)?.let { line -> runCatching { sink(line) } }
            last = state
        }
        handler.postDelayed(poll, POLL_MILLIS)
    }

    internal data class DspState(val policy: Int?, val source: Int?)

    companion object {
        const val POLL_MILLIS = 1_000L

        /** DSP policies as the car's sources_conf.xml and DspService use them. */
        private val POLICY_NAMES = mapOf(
            0 to "android", 1 to "navigation", 2 to "radio", 3 to "voice", 4 to "btMusic", 5 to "btCall",
        )

        internal fun policyLabel(policy: Int?): String =
            policy?.let { "$it(${POLICY_NAMES[it] ?: "other"})" } ?: "unknown"

        /** The line to log for a change from [before] to [now]; null when nothing changed. */
        internal fun describeChange(before: DspState?, now: DspState): String? {
            if (before == now) return null
            val current = "policy=${policyLabel(now.policy)} source=${now.source ?: "unknown"}"
            return if (before == null) {
                "Audio: DSP state $current"
            } else {
                "Audio: DSP state changed $current was policy=${policyLabel(before.policy)} " +
                    "source=${before.source ?: "unknown"}"
            }
        }

        @Volatile private var shared: GuangqiDspWatch? = null

        fun get(context: Context): GuangqiDspWatch = shared ?: synchronized(this) {
            shared ?: run {
                val api = GuangqiNavigationSource.reflectedApi(context.applicationContext)
                // No thread at all on head units without the car's source manager.
                val looper = if (api != null) HandlerThread("diplay-gq-dsp-watch").apply { start() }.looper
                    else android.os.Looper.getMainLooper()
                GuangqiDspWatch(api, Handler(looper)).also { shared = it }
            }
        }
    }
}
