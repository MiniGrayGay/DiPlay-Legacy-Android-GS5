package com.shilapi.xcertplay.media

/**
 * Whether a call switches the head unit into MODE_IN_COMMUNICATION. Kept apart from the call
 * microphone's source: which input a call records from and whether the platform's audio mode moves
 * are two choices, and a silent VOICE_COMMUNICATION capture must not change how calls are routed.
 *
 * Decided once when the call microphone starts and not changed during the call.
 */
internal object CallAudioMode {
    enum class Decision(val enter: Boolean, val reason: String) {
        ENTER(true, "setting"),
        SKIP_SETTING(false, "setting"),
        SKIP_DOWNLINK_VIA_MUSIC(false, "downlink-via-music"),
    }

    fun decide(communicationModeSetting: Boolean, downlinkViaMusic: Boolean): Decision = when {
        // Issue #343: the music-stream downlink must never be pulled into the communication mode.
        downlinkViaMusic -> Decision.SKIP_DOWNLINK_VIA_MUSIC
        communicationModeSetting -> Decision.ENTER
        else -> Decision.SKIP_SETTING
    }
}
