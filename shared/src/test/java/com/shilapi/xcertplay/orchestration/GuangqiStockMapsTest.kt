package com.shilapi.xcertplay.orchestration

import android.content.pm.ApplicationInfo
import android.content.pm.PackageInfo
import android.content.pm.PackageManager
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [29], manifest = Config.NONE)
class GuangqiStockMapsTest {
    private val app = RuntimeEnvironment.getApplication()
    private val pm = app.packageManager

    @Test fun defaultsToLeavingTheMapsAlone() {
        assertEquals(GuangqiStockMaps.Mode.OFF, GuangqiStockMaps.mode(app))
    }

    @Test fun disablesBothMapsAndTurnsBackOnOnlyWhatItDisabled() {
        install(TENCENT)
        install(AMAP)
        // The driver disabled AMap in Android Settings before DiPlay did anything.
        pm.setApplicationEnabledSetting(AMAP, PackageManager.COMPONENT_ENABLED_STATE_DISABLED_USER, 0)

        GuangqiStockMaps.apply(app, GuangqiStockMaps.Mode.DISABLE, null)
        assertEquals(PackageManager.COMPONENT_ENABLED_STATE_DISABLED, pm.getApplicationEnabledSetting(TENCENT))
        assertEquals(PackageManager.COMPONENT_ENABLED_STATE_DISABLED_USER, pm.getApplicationEnabledSetting(AMAP))

        // The car turned Tencent Maps back on after a restart; the next start disables it again.
        pm.setApplicationEnabledSetting(TENCENT, PackageManager.COMPONENT_ENABLED_STATE_DEFAULT, 0)
        GuangqiStockMaps.apply(app, GuangqiStockMaps.Mode.DISABLE, null)
        assertEquals(PackageManager.COMPONENT_ENABLED_STATE_DISABLED, pm.getApplicationEnabledSetting(TENCENT))

        val lines = mutableListOf<String>()
        GuangqiStockMaps.apply(app, GuangqiStockMaps.Mode.OFF, lines::add)
        assertEquals(PackageManager.COMPONENT_ENABLED_STATE_DEFAULT, pm.getApplicationEnabledSetting(TENCENT))
        assertEquals("the driver's own disable stays", PackageManager.COMPONENT_ENABLED_STATE_DISABLED_USER,
            pm.getApplicationEnabledSetting(AMAP))
        assertEquals(listOf("stock map $TENCENT enabled again"), lines)
        assertTrue(GuangqiStockMaps.describe(app).contains("disabledByDiPlay=[]"))
    }

    @Test fun skipsMapsThatAreNotInstalled() {
        install(TENCENT)
        GuangqiStockMaps.apply(app, GuangqiStockMaps.Mode.DISABLE, null)
        assertTrue(GuangqiStockMaps.describe(app).contains("$AMAP=absent"))
        assertTrue(GuangqiStockMaps.describe(app).contains("disabledByDiPlay=[$TENCENT]"))
    }

    private fun install(name: String) {
        shadowOf(pm).installPackage(PackageInfo().apply {
            packageName = name
            applicationInfo = ApplicationInfo().apply { packageName = name }
        })
    }

    private companion object {
        const val TENCENT = "com.tencent.wecarnavi"
        const val AMAP = "com.autonavi.amapauto"
    }
}
