package com.shilapi.xcertplay

import android.util.Log

/**
 * How often the GS5's SurfaceFlinger gives a composition round to the cluster.
 *
 * It counts rounds, not frames: `persist.sys.ratio` rounds for the centre screen, then one for the
 * cluster, in which the centre screen's frame is dropped. With the ROM's default of 2 that is every
 * third frame while the cluster shows navigation, media or phone, and visible as stutter. With
 * [WANTED] it is every 15th; the cluster then gets about 4 rounds a second while the centre screen
 * runs at 60, and about 2 while only a 24-30 fps video moves there. When nothing moved for 200 ms
 * SurfaceFlinger composes the screen it dropped last, whatever the ratio, so a still picture on
 * either screen is never stale.
 *
 * SurfaceFlinger reads the property once, when the head unit starts. The value stays after DiPlay is
 * removed; `setprop persist.sys.ratio 2` as root restores the ROM's behaviour. 0 must never be
 * written: it drops every frame of the centre screen.
 */
internal object GuangqiCompositionRatio {
    const val PROPERTY = "persist.sys.ratio"
    const val WANTED = 14

    /** Writes [WANTED] when nobody chose a value yet, so one set by hand on the car is kept. Returns the log line. */
    fun apply(
        get: (String) -> String = GuangqiCluster.Tuning::systemProperty,
        set: (String, String) -> Unit = ::setSystemProperty,
    ): String {
        val current = get(PROPERTY).trim()
        if (current.isNotEmpty()) return "Composition ratio: $PROPERTY=$current"
        try {
            set(PROPERTY, WANTED.toString())
        } catch (e: Exception) {
            Log.w("DiPlay-GuangqiRatio", "setting $PROPERTY failed", e)
        }
        return if (get(PROPERTY).trim() == WANTED.toString()) {
            "Composition ratio: $PROPERTY set to $WANTED; it applies after the head unit restarts"
        } else {
            "Composition ratio: setting $PROPERTY failed; the ROM's 2 stays"
        }
    }

    private fun setSystemProperty(name: String, value: String) {
        Class.forName("android.os.SystemProperties")
            .getMethod("set", String::class.java, String::class.java).invoke(null, name, value)
    }
}
