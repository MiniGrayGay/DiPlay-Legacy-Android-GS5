package com.shilapi.xcertplay.media

/**
 * Guangqi: the car's main volume, raised for one prompt while the car stays in its media mode
 * (`docs/SELF_MIX_PLAN.md` D4). The work is done in system_server, see
 * `orchestration/GuangqiPromptLevel`; [GuangqiGuidanceMix] is the only user.
 */
internal interface CarPromptLevel {
    /** Called on any thread. */
    interface Listener {
        /** The level is back at the driver's own without a [release]. */
        fun onLost(reason: String)
        /** A volume key during the prompt set the navigation level. */
        fun onNavigationLevel(level: Int)
        /** The driver muted or unmuted the car's media during the prompt. */
        fun onMute(muted: Boolean)
    }

    /**
     * [refusal] is null when the level is held; [ownLevel] is the DSP step the car plays media at
     * itself. With [muted] the car's media is muted: the prompt is let through once DiPlay's music,
     * which has to be silent by then, no longer is heard.
     */
    data class Answer(val refusal: String?, val ownLevel: Int, val muted: Boolean = false)

    /**
     * Holds the main volume and moves it to DSP step [level], one step every [stepMillis], starting
     * after [delayMillis]. Called again to change the level.
     */
    fun hold(level: Int, delayMillis: Long, stepMillis: Long, listener: Listener): Answer

    /** Must be called every few seconds during a prompt; false when it is no longer held. */
    fun renew(): Boolean

    /** Lets the level go back to the driver's own, starting after [delayMillis]. */
    fun release(delayMillis: Long)
}
