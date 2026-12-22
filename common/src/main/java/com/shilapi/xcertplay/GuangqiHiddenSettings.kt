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
 * - the media and navigation audio streams (audio goes through the DSP policy and sources 25/27);
 * - switching to the communication audio mode during calls (the standing microphone decides it:
 *   off enters the mode for each call as 0.4.6 did, on keeps calls in MODE_NORMAL).
 *
 * Day/night mode offers Automatic (自动), Scheduled, Always night and Always day. Automatic is
 * the default: the unit has no light sensor, and Android 4.4 does not flip the uiMode night bit,
 * so "Follow Android system" is not offered. Automatic is the stored ambient value, read from
 * the low beam and high beam (see [GuangqiHeadlight]). A stored system value is read as
 * Automatic. The stored value itself is not rewritten.
 *
 * The audio sample rate is shown. It defaults to 44.1 kHz here, the rate of the primary output in
 * `/etc/audio_policy.conf` (16-bit stereo into the TEF6638); 48 kHz is resampled by AudioFlinger.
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
        get() = modes(active)

    /** The mode that applies here for a stored value. On this unit, system becomes Automatic. */
    fun nightMode(stored: CarPlayNightMode): CarPlayNightMode = mode(active, stored)

    internal fun modes(guangqi: Boolean): List<CarPlayNightMode> = if (guangqi) {
        listOf(CarPlayNightMode.AMBIENT, CarPlayNightMode.SCHEDULE, CarPlayNightMode.NIGHT, CarPlayNightMode.DAY)
    } else {
        CarPlayNightMode.entries
    }

    internal fun mode(guangqi: Boolean, stored: CarPlayNightMode): CarPlayNightMode =
        if (!guangqi || stored in modes(guangqi)) stored else CarPlayNightMode.AMBIENT
}
