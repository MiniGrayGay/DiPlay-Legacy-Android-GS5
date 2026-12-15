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
 * The unit is recognised the same way as the other Guangqi-only rows: its framework has
 * `android.media.AudioSourceManager`.
 */
internal object GuangqiHiddenSettings {
    val active: Boolean by lazy {
        runCatching { Class.forName("android.media.AudioSourceManager") }.isSuccess
    }
}
