package com.shilapi.xcertplay

import android.content.Context
import android.content.pm.ApplicationInfo
import android.content.pm.PackageInfo
import com.shilapi.xcertplay.airplay.AirPlayInsets
import com.shilapi.xcertplay.airplay.CarPlayClusterDisplay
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
import org.robolectric.shadows.ShadowDisplayManager
import org.robolectric.util.ReflectionHelpers

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [29])
class GuangqiClusterTest {
    private lateinit var context: Context

    @Before fun setUp() {
        context = RuntimeEnvironment.getApplication()
        context.getSharedPreferences("xcertplay_airplay", Context.MODE_PRIVATE).edit().clear().commit()
    }

    @Test fun readyIsReportedTheAmapWayToTheClusterServiceOnly() {
        installClusterService()
        val logs = mutableListOf<String>()
        val reporter = GuangqiCluster.ReadyReporter(context, logs::add)

        reporter.update(true)
        reporter.update(true)

        val sent = shadowOf(RuntimeEnvironment.getApplication()).broadcastIntents
        assertEquals(listOf(GuangqiCluster.STATE_INIT, GuangqiCluster.STATE_FOREGROUND), sent.map { it.getIntExtra("EXTRA_STATE", -1) })
        for (intent in sent) {
            assertEquals("AUTONAVI_STANDARD_BROADCAST_SEND", intent.action)
            assertEquals("gaei.cluster.service", intent.`package`)
            assertEquals(10019, intent.getIntExtra("KEY_TYPE", -1))
        }
        assertTrue(reporter.reported)
        assertEquals(1, logs.size)

        reporter.update(false)
        assertEquals(GuangqiCluster.STATE_EXIT, sent.last().getIntExtra("EXTRA_STATE", -1))
        assertEquals(3, sent.size)
        assertFalse(reporter.reported)
    }

    @Test fun aRefreshSaysReadyAgainWhileTheLayerShows() {
        installClusterService()
        val reporter = GuangqiCluster.ReadyReporter(context) {}
        reporter.update(true)
        reporter.refresh(true, "session active")
        val sent = shadowOf(RuntimeEnvironment.getApplication()).broadcastIntents.map { it.getIntExtra("EXTRA_STATE", -1) }
        assertEquals(listOf(1, 3, 1, 3), sent)
        reporter.refresh(false, "gone")
        assertFalse(reporter.reported)
        reporter.refresh(false, "gone")
        assertEquals("exit once", 5, shadowOf(RuntimeEnvironment.getApplication()).broadcastIntents.size)
    }

    @Test fun aTurnGoesToTheClusterTheAmapWayAndIsClearedOnce() {
        val logs = mutableListOf<String>()
        val sender = GuangqiCluster.GuidanceSender(context, logs::add)
        val turn = com.shilapi.xcertplay.hud.ClusterTurnGuidance(2, 0, 120, "Main St", remainingSeconds = 600, remainingMeters = 5_000)
        sender.update(turn, enabled = true)
        sender.update(turn.copy(distanceMeters = 80, remainingMeters = 4_960, remainingSeconds = 590), enabled = true)
        val roundabout = turn.copy(icon = 11, roundaboutExit = 3)
        sender.update(roundabout, enabled = true)
        sender.update(null, enabled = true)
        sender.update(null, enabled = true)
        val sent = shadowOf(RuntimeEnvironment.getApplication()).broadcastIntents
        assertEquals(4, sent.size)
        assertTrue(sent.all { it.`package` == "gaei.cluster.service" && it.getIntExtra("KEY_TYPE", -1) == 10001 })
        assertEquals(2, sent[0].getIntExtra("ICON", -1))
        assertEquals(120, sent[0].getIntExtra("SEG_REMAIN_DIS", -1))
        assertEquals("Main St", sent[0].getStringExtra("NEXT_ROAD_NAME"))
        assertEquals("the progress bar keeps the route's size", 5_000, sent[1].getIntExtra("ROUTE_ALL_DIS", -1))
        assertEquals(4_960, sent[1].getIntExtra("ROUTE_REMAIN_DIS", -1))
        assertEquals(3, sent[2].getIntExtra("ROUND_ABOUT_NUM", -1))
        assertEquals(0, sent[3].getIntExtra("ICON", -1))
        assertEquals(listOf("Cluster map: turn-by-turn sent to the cluster", "Cluster map: turn-by-turn cleared on the cluster"), logs)
    }

    @Test fun turnedOffSendsNothing() {
        GuangqiCluster.GuidanceSender(context) {}.update(com.shilapi.xcertplay.hud.ClusterTurnGuidance(2, 0, 120, ""), enabled = false)
        assertTrue(shadowOf(RuntimeEnvironment.getApplication()).broadcastIntents.isEmpty())
    }

    @Test fun otherHeadUnitsNeverReportReady() {
        val reporter = GuangqiCluster.ReadyReporter(context) {}
        reporter.update(true)
        assertFalse(reporter.reported)
        assertTrue(shadowOf(RuntimeEnvironment.getApplication()).broadcastIntents.isEmpty())
    }

    @Test fun guangqiDefaultsLeaveVpuRoomForTheClusterStream() {
        assertFalse(AirPlayPersistence.loadClusterMapEnabled(context))
        assertEquals(CarPlayClusterDisplay.STREAM_SCALE_PERCENT, AirPlayPersistence.loadClusterMapScalePercent(context))
        val upstreamResolution = AirPlayPersistence.loadDisplayScalePercent(context)

        installClusterService()

        assertTrue(AirPlayPersistence.loadClusterMapEnabled(context))
        assertEquals(GuangqiCluster.CLUSTER_SCALE_PERCENT, AirPlayPersistence.loadClusterMapScalePercent(context))
        assertEquals(GuangqiCluster.MAIN_RESOLUTION_PERCENT, AirPlayPersistence.loadDisplayScalePercent(context))
        assertEquals(30, AirPlayPersistence.loadFps(context))
        assertEquals(100, upstreamResolution)

        // The driver's own choices still win.
        AirPlayPersistence.saveDisplayScalePercent(context, 100)
        assertEquals(100, AirPlayPersistence.loadDisplayScalePercent(context))
    }

    @Test fun clusterStreamIsRequestedAt4FpsAndNativeResolution() {
        val config = CarPlayClusterDisplay.config(
            1280, 720, GuangqiCluster.CLUSTER_SCALE_PERCENT, fps = GuangqiCluster.CLUSTER_FPS,
        )
        assertEquals(4, config.fps)
        assertEquals(1280, config.widthPixels)
        assertEquals(720, config.heightPixels)
        assertEquals(CarPlayClusterDisplay.FPS, CarPlayClusterDisplay.config(1280, 720).fps)
    }

    @Test fun clusterSafeAreaIsTheMeasuredAreaScaledToTheStream() {
        val full = GuangqiCluster.safeArea(1280, 720)
        assertEquals(AirPlayInsets(top = 82, bottom = 88, left = 158, right = 158), full)
        assertEquals(964, 1280 - full.left - full.right)
        assertEquals(550, 720 - full.top - full.bottom)
        assertEquals(AirPlayInsets(top = 55, bottom = 59, left = 106, right = 106), GuangqiCluster.safeArea(856, 480))
    }

    @Test fun testOverridesChangeOnlyWhatIsSet() {
        val base = CarPlayClusterDisplay.config(1280, 720, 67, fps = 15)
        val none = GuangqiCluster.Tuning.apply(base) { "" }
        assertEquals(base, none.first)
        assertEquals("", none.second)

        val props = mapOf(
            GuangqiCluster.Tuning.MM to "155",
            GuangqiCluster.Tuning.URL to "instruments",
            GuangqiCluster.Tuning.SAFE to "158,82,158,88",
        )
        val (tuned, used) = GuangqiCluster.Tuning.apply(base) { props[it] ?: "" }
        assertEquals(155, tuned.widthPhysicalMm)
        assertEquals(87, tuned.heightPhysicalMm)
        assertEquals("maps:/car/instrumentcluster", tuned.initialUrl)
        assertEquals(base.fps, tuned.fps)
        assertEquals(GuangqiCluster.safeArea(856, 480), tuned.safeArea)
        assertTrue(used.contains("mm=155") && used.contains("url=maps:/car/instrumentcluster"))
    }

    @Test fun aRepeatedTurnIsSentTwiceMoreThenOnlyWhenItChanges() {
        val sender = GuangqiCluster.GuidanceSender(context) {}
        val turn = com.shilapi.xcertplay.hud.ClusterTurnGuidance(2, 0, 120, "Main St")
        sender.repeatNext()
        repeat(6) { sender.update(turn, enabled = true) }
        assertEquals(3, shadowOf(RuntimeEnvironment.getApplication()).broadcastIntents.size)
    }

    @Test fun turnsReachTheClusterWithTheMapOffWhileARouteRuns() = withHost { host ->
        AirPlayPersistence.saveClusterMapEnabled(context, false)
        host.tick(null)
        assertTrue("nothing without a route", sent().isEmpty())

        val turn = com.shilapi.xcertplay.hud.ClusterTurnGuidance(2, 0, 120, "Main St")
        repeat(4) { host.tick(turn) }
        // Ready first, then the turn; again twice, because the service may not listen yet.
        assertEquals(listOf("ready1", "ready3", "turn2", "turn2", "turn2"), sent())
        val layer = host.layer()!!
        assertTrue(layer.isShowing)
        val label: android.widget.TextView = ReflectionHelpers.getField(layer, "waitingLabel")
        assertEquals(context.getString(com.shilapi.xcertplay.host.R.string.cluster_map_off), label.text.toString())
        assertFalse("no video surface", hasSurfaceView(layer.window!!.decorView))

        host.tick(null)
        assertEquals("cleared before the exit", listOf("turn0", "ready2"), sent().drop(5))
        assertFalse(layer.isShowing)
        assertEquals(null, host.layer())
    }

    @Test fun turningTheTurnsOffStopsThemWithTheMapOff() = withHost { host ->
        AirPlayPersistence.saveClusterMapEnabled(context, false)
        AirPlayPersistence.saveClusterTurnInfo(context, false)
        host.tick(com.shilapi.xcertplay.hud.ClusterTurnGuidance(2, 0, 120, "Main St"))
        assertTrue(sent().isEmpty())
        assertEquals(null, host.layer())
    }

    @Test fun withTheMapOnTheTurnsNeedNoLayerOfTheirOwn() = withHost { host ->
        AirPlayPersistence.saveClusterMapEnabled(context, true)
        host.tick(com.shilapi.xcertplay.hud.ClusterTurnGuidance(2, 0, 120, "Main St"))
        assertEquals(listOf("turn2"), sent())
        assertEquals(null, host.layer())
    }

    private fun CarPlayHostActivity.tick(turn: com.shilapi.xcertplay.hud.ClusterTurnGuidance?) {
        ReflectionHelpers.setField(this, "clusterTurnGuidance", turn)
        ReflectionHelpers.callInstanceMethod<Unit>(this, "updateGuangqiGuidance")
    }

    private fun CarPlayHostActivity.layer(): ClusterMapPresentation? = ReflectionHelpers.getField(this, "turnOnlyPresentation")

    /** What went to the cluster service: "ready" with its state, "turn" with its icon. */
    private fun sent() = shadowOf(RuntimeEnvironment.getApplication()).broadcastIntents
        .filter { it.action == GuangqiCluster.ACTION }.map {
            if (it.getIntExtra("KEY_TYPE", -1) == GuangqiCluster.KEY_TYPE_GUIDANCE) "turn${it.getIntExtra("ICON", -1)}"
            else "ready${it.getIntExtra("EXTRA_STATE", -1)}"
        }

    private fun hasSurfaceView(view: android.view.View): Boolean = view is android.view.SurfaceView ||
        view is android.view.ViewGroup && (0 until view.childCount).any { hasSurfaceView(view.getChildAt(it)) }

    private fun withHost(block: (CarPlayHostActivity) -> Unit) {
        installClusterService()
        val id = ShadowDisplayManager.addDisplay("w1280dp-h720dp-mdpi", 5)
        val manager = context.getSystemService(android.hardware.display.DisplayManager::class.java)
        shadowOf(manager.getDisplay(id)).setFlags(android.view.Display.FLAG_PRESENTATION)
        val host = Robolectric.buildActivity(CarPlayHostActivity::class.java).get()
        try {
            block(host)
        } finally {
            host.layer()?.dismiss()
            for (name in listOf("teardownExecutor", "airPlayCommandExecutor")) {
                ReflectionHelpers.getField<java.util.concurrent.ExecutorService>(host, name).shutdownNow()
            }
            ShadowDisplayManager.removeDisplay(id)
        }
    }

    private fun installClusterService() {
        shadowOf(context.packageManager).installPackage(PackageInfo().apply {
            packageName = GuangqiCluster.SERVICE_PACKAGE
            applicationInfo = ApplicationInfo().apply {
                packageName = GuangqiCluster.SERVICE_PACKAGE
                flags = ApplicationInfo.FLAG_SYSTEM
            }
        })
    }
}
