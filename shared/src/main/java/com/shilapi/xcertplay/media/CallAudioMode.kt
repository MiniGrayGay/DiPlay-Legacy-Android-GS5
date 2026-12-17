package com.shilapi.xcertplay.media

/**
 * Whether a call switches the head unit into MODE_IN_COMMUNICATION. Kept apart from the call
 * microphone's source: which input a call records from and whether the platform's audio mode moves
 * are two choices, and a silent VOICE_COMMUNICATION capture must not change how calls are routed.
 *
 * Decided once when the call microphone starts and not changed during the call. On the Guangqi
 * head unit an open standing microphone keeps the call in MODE_NORMAL: avoiding the mode switch
 * is what it is for. Without one the call enters the mode as 0.4.6 did.
 */
internal object CallAudioMode {
    enum class Decision(val enter: Boolean, val reason: String) {
        ENTER(true, "setting"),
        SKIP_SETTING(false, "setting"),
        SKIP_STANDING(false, "standing-microphone"),
        SKIP_DOWNLINK_VIA_MUSIC(false, "downlink-via-music"),
    }

    fun decide(communicationModeSetting: Boolean, downlinkViaMusic: Boolean, standingMicrophone: Boolean = false): Decision = when {
        // Issue #343: the music-stream downlink must never be pulled into the communication mode.
        downlinkViaMusic -> Decision.SKIP_DOWNLINK_VIA_MUSIC
        standingMicrophone -> Decision.SKIP_STANDING
        communicationModeSetting -> Decision.ENTER
        else -> Decision.SKIP_SETTING
    }
}
