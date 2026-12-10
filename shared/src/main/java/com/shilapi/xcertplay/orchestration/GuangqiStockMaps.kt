package com.shilapi.xcertplay.orchestration

import android.app.ActivityManager
import android.content.Context
import android.content.pm.PackageManager
import android.util.Log
import java.util.concurrent.Executors

/**
 * The head unit's own map apps, kept off the instrument cluster while DiPlay runs.
 *
 * On the GS4 (GAC_AVNT A39, Android 6) a running stock map owns the cluster layer, and
 * `gaei.cluster.service` opens AMap's cluster widget when DiPlay reports navigation ready; DiPlay's
 * layer then loses the cluster (issues #11, #12). The driver picks what DiPlay does with these apps:
 * nothing (the default), force-stop them, or disable them. Force-stopped apps can be started again by
 * the car. A disabled app stays off, but that head unit turns it back on after a restart, so both are
 * applied again when DiPlay's main process starts and at every CarPlay session.
 *
 * Only apps DiPlay disabled itself are remembered, and only those are turned back on when the driver
 * leaves "disable": an app the driver disabled in Android Settings or with `pm disable` stays off.
 * DiPlay runs as android.uid.system, which may force-stop packages and change their enabled state.
 */
object GuangqiStockMaps {
    enum class Mode(val key: String) { OFF("off"), FORCE_STOP("force_stop"), DISABLE("disable") }

    /** Tencent Maps (the GS5's, and the GS4's) and the stock AMap for cars. Not the phone AMap. */
    val PACKAGES = listOf("com.tencent.wecarnavi", "com.autonavi.amapauto")

    private const val TAG = "DiPlay-StockMaps"
    private const val PREFS = "guangqi_stock_maps"
    private const val KEY_MODE = "mode"
    private const val KEY_DISABLED_BY_DIPLAY = "disabled_by_diplay"

    private val worker = Executors.newSingleThreadExecutor { runnable ->
        Thread(runnable, "stock-maps").apply { isDaemon = true }
    }

    fun mode(context: Context): Mode {
        val key = prefs(context).getString(KEY_MODE, null)
        return Mode.entries.firstOrNull { it.key == key } ?: Mode.OFF
    }

    /** Saves the driver's choice and applies it at once, including turning DiPlay's disables back on. */
    fun setMode(context: Context, mode: Mode) {
        val app = context.applicationContext
        prefs(app).edit().putString(KEY_MODE, mode.key).apply()
        worker.execute { apply(app, mode, null) }
    }

    /** DiPlay's main process started. */
    fun start(context: Context) {
        val app = context.applicationContext
        if (mode(app) == Mode.OFF && disabledByDiplay(app).isEmpty()) return
        worker.execute { apply(app, mode(app), null) }
    }

    /** A CarPlay session started; [log] is its diagnostic log. */
    fun sessionStarted(context: Context, log: (String) -> Unit) {
        val app = context.applicationContext
        worker.execute {
            apply(app, mode(app), log)
            val runningMaps = PACKAGES.filter { running(app, it) }
            report(log, "Stock maps: ${describe(app)} running=$runningMaps")
        }
    }

    /** One line for the diagnostic report: the choice and each stock map's state. */
    fun describe(context: Context): String {
        val pm = context.packageManager
        val states = PACKAGES.joinToString(" ") { name -> "$name=${stateLabel(enabledState(pm, name))}" }
        return "mode=${mode(context).key} $states disabledByDiPlay=${disabledByDiplay(context).sorted()}"
    }

    /** Runs on [worker]; synchronous so tests can call it. */
    internal fun apply(app: Context, mode: Mode, log: ((String) -> Unit)?) {
        val pm = app.packageManager
        if (mode != Mode.DISABLE) restore(app, pm, log)
        if (mode == Mode.OFF) return
        for (name in PACKAGES) {
            val state = enabledState(pm, name) ?: continue
            when (mode) {
                Mode.FORCE_STOP -> forceStop(app, name, log)
                Mode.DISABLE -> if (!isDisabled(state)) disable(app, pm, name, log)
                Mode.OFF -> Unit
            }
        }
    }

    private fun forceStop(app: Context, name: String, log: ((String) -> Unit)?) {
        val wasRunning = running(app, name)
        runCatching {
            val manager = app.getSystemService(Context.ACTIVITY_SERVICE) as ActivityManager
            manager.javaClass.getMethod("forceStopPackage", String::class.java).invoke(manager, name)
        }.onSuccess {
            report(log, "stock map $name force-stopped (was running=$wasRunning)")
        }.onFailure {
            Log.w(TAG, "force-stop of $name failed", it)
            report(log, "stock map $name: force-stop failed: $it")
        }
    }

    private fun disable(app: Context, pm: PackageManager, name: String, log: ((String) -> Unit)?) {
        // Recorded first: a process that dies right after the call still turns it back on later.
        val disabled = disabledByDiplay(app)
        if (name !in disabled) saveDisabledByDiplay(app, disabled + name)
        runCatching {
            // Flags 0: the package manager also stops the app's running process.
            pm.setApplicationEnabledSetting(name, PackageManager.COMPONENT_ENABLED_STATE_DISABLED, 0)
        }.onSuccess {
            report(log, "stock map $name disabled")
        }.onFailure {
            if (name !in disabled) saveDisabledByDiplay(app, disabled)
            Log.w(TAG, "disabling $name failed", it)
            report(log, "stock map $name: disable failed: $it")
        }
    }

    /** Turns back on the apps DiPlay disabled; the driver's own disables are not in the list. */
    private fun restore(app: Context, pm: PackageManager, log: ((String) -> Unit)?) {
        val disabled = disabledByDiplay(app)
        if (disabled.isEmpty()) return
        val left = disabled.toMutableSet()
        for (name in disabled) {
            val state = enabledState(pm, name)
            if (state == null || !isDisabled(state)) {
                left -= name
                continue
            }
            runCatching {
                pm.setApplicationEnabledSetting(name, PackageManager.COMPONENT_ENABLED_STATE_DEFAULT, 0)
            }.onSuccess {
                left -= name
                report(log, "stock map $name enabled again")
            }.onFailure {
                Log.w(TAG, "enabling $name failed", it)
                report(log, "stock map $name: enabling again failed: $it")
            }
        }
        saveDisabledByDiplay(app, left)
    }

    /** Null when the package is not installed. */
    private fun enabledState(pm: PackageManager, name: String): Int? = try {
        pm.getApplicationEnabledSetting(name)
    } catch (_: IllegalArgumentException) {
        null
    }

    private fun isDisabled(state: Int): Boolean =
        state == PackageManager.COMPONENT_ENABLED_STATE_DISABLED ||
            state == PackageManager.COMPONENT_ENABLED_STATE_DISABLED_USER

    private fun stateLabel(state: Int?): String = when (state) {
        null -> "absent"
        PackageManager.COMPONENT_ENABLED_STATE_DISABLED -> "disabled"
        PackageManager.COMPONENT_ENABLED_STATE_DISABLED_USER -> "disabled-user"
        PackageManager.COMPONENT_ENABLED_STATE_ENABLED -> "enabled"
        else -> "default"
    }

    private fun running(app: Context, name: String): Boolean = runCatching {
        val manager = app.getSystemService(Context.ACTIVITY_SERVICE) as ActivityManager
        manager.runningAppProcesses.orEmpty().any { process ->
            process.pkgList?.contains(name) == true || process.processName == name ||
                process.processName?.startsWith("$name:") == true
        }
    }.getOrDefault(false)

    private fun report(log: ((String) -> Unit)?, line: String) {
        Log.i(TAG, line)
        log?.invoke(line)
    }

    private fun disabledByDiplay(context: Context): Set<String> =
        prefs(context).getStringSet(KEY_DISABLED_BY_DIPLAY, null)?.toSet().orEmpty()

    private fun saveDisabledByDiplay(context: Context, names: Set<String>) {
        prefs(context).edit().putStringSet(KEY_DISABLED_BY_DIPLAY, names.toSet()).commit()
    }

    private fun prefs(context: Context) = context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
}
