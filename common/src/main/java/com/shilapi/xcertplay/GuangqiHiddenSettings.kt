package com.shilapi.xcertplay

import android.content.Context
import android.content.pm.PackageManager

/**
 * Settings that are no use on the Guangqi (GAEI) head units and are hidden there. The 2018 to 2022
 * units are all i.MX6 and differ only in the system: Android 4.4.2 (GS5, A10) or 6.0.1 (GS4, A39).
 *
 * The first group below only loses its rows; stored values are still read. Hidden:
 * - picture-in-picture / split-screen adaptation and CarPlay in split screen (API 19 has neither);
 * - CarPlay rotation and its square picture (the screen is fixed in landscape);
 * - right-hand drive (the car is left-hand drive);
 * - the car hotspot group, smooth video and advanced audio channel mapping;
 * - the media and navigation audio streams (audio goes through the DSP policy and sources 25/27);
 * - switching to the communication audio mode during calls (the standing microphone decides it:
 *   off enters the mode for each call as 0.4.6 did, on keeps calls in MODE_NORMAL).
 *
 * The second group is also fixed at its default, whatever was stored: a value left on from before
 * could not be switched off any more. [AirPlayPersistence] returns the default for these:
 * - HEVC (the i.MX6 has no hardware decoder; the GS5 has none at all, the GS4 a software one);
 * - the reverse cold start (MTK 8227L), re-fronting for a launcher's dock bar, the call microphone
 *   compatibility mode (Allwinner) and the call downlink on the music stream;
 * - ducking media for announcements (the car ducks, and the guidance music level sets how much);
 * - sharing the live map with other launchers (the stock launchers do not ask for it);
 * - square corners (the clipping it removes needs Android 5, and it drops the safe area);
 * - hiding the map card away from the home screen (needs Usage Access, Android 5);
 * - the map card following the dashboard (off only hides the card, which has its own switch).
 *
 * Picture adjustments are hidden while the picture is on a direct SurfaceView, the default here,
 * because they cannot change it.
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
 * A third group works there but is rarely changed: dock position, safe-area insets, the system bar
 * switches, sample rate, settings-gesture fingers, the car button, the cluster turn card and stock
 * maps, the direct SurfaceView and the side panel. Their rows show with "Show more options" in
 * Advanced ([moreOptionsShown]); their stored values apply either way.
 *
 * The units are recognised by their own settings app, [SETTINGS_PACKAGE], which the GS5 and the GS4
 * firmware both have. Features that call the car's framework classes test for those instead.
 */
internal object GuangqiHiddenSettings {
    const val SETTINGS_PACKAGE = "com.gaei.settings"

    @Volatile private var known: Boolean? = null

    /** Whether this is a Guangqi head unit. Looked up once per process; a system app does not come and go. */
    fun active(context: Context): Boolean = known ?: try {
        context.packageManager.getPackageInfo(SETTINGS_PACKAGE, 0)
        true
    } catch (_: PackageManager.NameNotFoundException) {
        false
    } catch (_: RuntimeException) {
        // The package manager did not answer: ask again next time.
        null
    }.also { known = it } ?: false

    /** Whether to list the third group; always on other head units. */
    fun moreOptionsShown(context: Context): Boolean =
        !active(context) || AirPlayPersistence.loadGuangqiMoreOptions(context)

    internal fun forgetForTest() {
        known = null
    }

    /** Day/night choices in menu order: all of them on other head units. */
    fun nightModes(context: Context): List<CarPlayNightMode> = modes(active(context))

    /** The mode that applies here for a stored value. On this unit, system becomes Automatic. */
    fun nightMode(context: Context, stored: CarPlayNightMode): CarPlayNightMode = mode(active(context), stored)

    internal fun modes(guangqi: Boolean): List<CarPlayNightMode> = if (guangqi) {
        listOf(CarPlayNightMode.AMBIENT, CarPlayNightMode.SCHEDULE, CarPlayNightMode.NIGHT, CarPlayNightMode.DAY)
    } else {
        CarPlayNightMode.entries
    }

    internal fun mode(guangqi: Boolean, stored: CarPlayNightMode): CarPlayNightMode =
        if (!guangqi || stored in modes(guangqi)) stored else CarPlayNightMode.AMBIENT
}
