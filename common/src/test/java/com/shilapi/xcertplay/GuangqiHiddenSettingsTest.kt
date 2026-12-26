package com.shilapi.xcertplay

import android.content.Context
import android.content.pm.PackageInfo
import android.view.View
import android.view.ViewGroup
import android.widget.TextView
import com.shilapi.xcertplay.host.R
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.util.ReflectionHelpers

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [29], qualifiers = "en-w600dp-h700dp")
class GuangqiHiddenSettingsTest {
    private val app: Context get() = RuntimeEnvironment.getApplication()

    private val hidden = listOf(
        R.string.efficient_video, R.string.settings_legacy_reverse_cold_start, R.string.settings_dock_bar_refront,
        R.string.settings_call_mic_compatibility, R.string.settings_telephony_downlink_via_music,
        R.string.settings_announcement_duck_media, R.string.launcher_map_sharing,
        R.string.settings_force_square_corners, R.string.center_map_auto_hide,
        R.string.center_map_follows_dashboard, R.string.picture_adjustments,
    )
    /** Below the map card: whether auto-hide works. Which one shows depends on Usage Access. */
    private val autoHideStatus = listOf(R.string.center_map_auto_hide_active, R.string.center_map_auto_hide_needed)

    /** Listed on Guangqi only with "Show more options". */
    private val more = listOf(
        R.string.carplay_dock, R.string.settings_safe_area_insets, R.string.hide_the_status_bar,
        R.string.hide_the_navigation_bar, R.string.settings_audio_sample_rate, R.string.settings_gesture_fingers_label,
        R.string.car_button_in_carplay, R.string.settings_direct_surface_view, R.string.side_panel,
        R.string.settings_vehicle_summary,
    )

    @Before fun setUp() {
        AppLocale.save(app, AppLocale.ENGLISH)
        GuangqiHiddenSettings.forgetForTest()
        // As a driver may have left them; the map card brings its own rows with it.
        AirPlayPersistence.saveClusterMapEnabled(app, true)
        AirPlayPersistence.saveCenterMapOverlay(app, true)
        AirPlayPersistence.saveDirectSurfaceView(app, true)
        AirPlayPersistence.saveHevcEnabled(app, true)
        AirPlayPersistence.saveLegacyReverseColdStart(app, true)
        AirPlayPersistence.saveDockBarRefront(app, true)
        AirPlayPersistence.saveCallMicCompatibility(app, true)
        AirPlayPersistence.saveTelephonyDownlinkViaMusic(app, true)
        AirPlayPersistence.saveAnnouncementDuckMedia(app, true)
        AirPlayPersistence.saveLauncherMapSharing(app, true)
        AirPlayPersistence.saveForceSquareCorners(app, true)
        AirPlayPersistence.saveCenterMapAutoHide(app, false)
        AirPlayPersistence.saveCenterMapFollowsDashboard(app, false)
    }

    @After fun tearDown() {
        GuangqiHiddenSettings.forgetForTest()
        app.getSharedPreferences("diplay", 0).edit().clear().commit()
        app.getSharedPreferences("xcertplay_airplay", 0).edit().clear().commit()
    }

    private fun guangqi() = shadowOf(app.packageManager)
        .installPackage(PackageInfo().apply { packageName = GuangqiHiddenSettings.SETTINGS_PACKAGE })

    private fun values() = listOf(
        AirPlayPersistence.loadHevcEnabled(app), AirPlayPersistence.loadLegacyReverseColdStart(app),
        AirPlayPersistence.loadDockBarRefront(app), AirPlayPersistence.loadCallMicCompatibility(app),
        AirPlayPersistence.loadTelephonyDownlinkViaMusic(app), AirPlayPersistence.loadAnnouncementDuckMedia(app),
        AirPlayPersistence.loadLauncherMapSharing(app), AirPlayPersistence.loadForceSquareCorners(app),
        !AirPlayPersistence.loadCenterMapAutoHide(app), !AirPlayPersistence.loadCenterMapFollowsDashboard(app),
    )

    /** Every text on the settings pages that hold these options. */
    private fun shown(): Set<String> {
        val controller = Robolectric.buildActivity(DiPlayActivity::class.java).setup()
        val screen = controller.get()
        return listOf(SettingsCategory.OVERVIEW, SettingsCategory.DISPLAY, SettingsCategory.AUDIO, SettingsCategory.VEHICLE,
            SettingsCategory.ADVANCED).filter { it != SettingsCategory.VEHICLE || GuangqiHiddenSettings.moreOptionsShown(app) }.flatMap { category ->
            ReflectionHelpers.setField(screen, "page", "settings")
            ReflectionHelpers.setField(screen, "settingsCategory", category)
            ReflectionHelpers.callInstanceMethod<Unit>(screen, "render")
            texts(screen.window.decorView)
        }.toSet().also { controller.pause().stop().destroy() }
    }

    private fun texts(view: View): List<String> = when (view) {
        is TextView -> listOf(view.text.toString())
        is ViewGroup -> (0 until view.childCount).flatMap { texts(view.getChildAt(it)) }
        else -> emptyList()
    }

    private fun Set<String>.has(title: Int) = any { it.startsWith(app.getString(title)) }

    @Test fun guangqiHidesTheRowsAndIgnoresWhatWasStored() {
        guangqi()
        assertTrue(GuangqiHiddenSettings.active(app))
        assertEquals(List(10) { false }, values())
        val shown = shown()
        (hidden + autoHideStatus).forEach { assertFalse(app.getString(it), shown.has(it)) }
        assertTrue("the rest of the pages is there", shown.has(R.string.call_echo_cancellation))
        assertTrue(shown.has(R.string.center_map_card))
    }

    @Test fun moreOptionsBringBackTheRarelyUsedRowsOnly() {
        guangqi()
        AirPlayPersistence.saveAudioSampleRate(app, 48_000)
        val before = shown()
        assertTrue(before.has(R.string.settings_more_options))
        more.forEach { assertFalse(app.getString(it), before.has(it)) }
        assertEquals("a hidden value still applies", 48_000, AirPlayPersistence.loadAudioSampleRate(app))

        AirPlayPersistence.saveGuangqiMoreOptions(app, true)
        val after = shown()
        more.forEach { assertTrue(app.getString(it), after.has(it)) }
        hidden.forEach { assertFalse(app.getString(it), after.has(it)) }
    }

    @Test fun pictureAdjustmentsComeBackWithoutTheDirectSurface() {
        guangqi()
        AirPlayPersistence.saveDirectSurfaceView(app, false)
        assertTrue(shown().has(R.string.picture_adjustments))
    }

    @Test fun otherHeadUnitsKeepThem() {
        assertFalse(GuangqiHiddenSettings.active(app))
        assertEquals(List(10) { true }, values())
        val shown = shown()
        hidden.forEach { assertTrue(app.getString(it), shown.has(it)) }
        assertTrue(autoHideStatus.any { shown.has(it) })
        more.forEach { assertTrue(app.getString(it), shown.has(it)) }
        assertFalse(shown.has(R.string.settings_more_options))
    }
}
