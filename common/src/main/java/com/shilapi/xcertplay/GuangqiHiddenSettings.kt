package com.shilapi.xcertplay

/**
 * Settings that do nothing on the Guangqi GS5 (GAEI AVNTG2A10, Android 4.4) and are hidden there.
 *
 * Only the rows are hidden. The stored values, their defaults and the code that reads them stay
 * as they are, so upstream changes still cherry-pick cleanly. Hidden on this unit:
 * - picture-in-picture / split-screen adaptation and CarPlay in split screen (API 19 has neither);
 * - CarPlay rotation and its square picture (the screen is fixed in landscape);
 * - right-hand drive (the car is left-hand drive);
 * - the car hotspot group, smooth video and advanced audio channel mapping;
 * - the audio sample rate (the hardware runs at 48 kHz);
 * - the media and navigation audio streams (audio goes through the DSP policy and sources 25/27).
 *
 * Day/night mode offers only Scheduled, Always night and Always day here, Scheduled by default.
 * Android 4.4 only flips the uiMode night bit in car or desk mode, so "Follow Android system"
 * stays day, and the unit has no light sensor, so "Automatic (ambient light)" falls back to it.
 * A stored system or ambient value is read as Scheduled; the stored value itself is not rewritten.
 *
 * The unit is recognised the same way as the other Guangqi-only rows: its framework has
 * `android.media.AudioSourceManager`.
 */
internal object GuangqiHiddenSettings {
    val active: Boolean by lazy {
        runCatching { Class.forName("android.media.AudioSourceManager") }.isSuccess
    }

    /** Day/night choices in menu order: all of them on other head units. */
    val nightModes: List<CarPlayNightMode>
        get() = if (active) {
            listOf(CarPlayNightMode.SCHEDULE, CarPlayNightMode.NIGHT, CarPlayNightMode.DAY)
        } else {
            CarPlayNightMode.entries
        }

    /** The mode that applies here for a stored value; a choice not offered here becomes Scheduled. */
    fun nightMode(stored: CarPlayNightMode): CarPlayNightMode =
        if (stored in nightModes) stored else CarPlayNightMode.SCHEDULE
}
