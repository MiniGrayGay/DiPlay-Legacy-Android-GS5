package com.shilapi.xcertplay.hud

import android.util.Log

/**
 * Logcat plus the exported `diplay.log` for the GS5 vehicle readers: headlights, speed and gear.
 *
 * The host activity sets [sink] while its session log is open, so these lines reach the report a
 * user exports without adb. With no sink a line goes to logcat only. Per-packet failures stay in
 * logcat, because a read that fails once a second would fill the file.
 */
object GuangqiVehicleLog {
    @Volatile var sink: ((String) -> Unit)? = null

    fun i(tag: String, message: String) {
        Log.i(tag, message)
        write(tag, message)
    }

    fun w(tag: String, message: String, error: Throwable? = null) {
        if (error != null) Log.w(tag, message, error) else Log.w(tag, message)
        write(tag, if (error == null) message else "$message (${error.javaClass.simpleName})")
    }

    internal fun line(tag: String, message: String): String = "Vehicle: [$tag] $message"

    private fun write(tag: String, message: String) {
        val target = sink ?: return
        runCatching { target(line(tag, message)) }
    }
}
