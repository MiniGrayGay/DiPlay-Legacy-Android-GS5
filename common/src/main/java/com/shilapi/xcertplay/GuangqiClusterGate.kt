package com.shilapi.xcertplay

import android.content.Context
import android.os.Handler
import android.os.IBinder
import android.os.Looper
import android.os.Parcel
import android.util.Log
import com.shilapi.xcertplay.hud.GuangqiVehicleUpdates
import java.util.concurrent.atomic.AtomicBoolean

/**
 * Closes the cluster's picture channel while DiPlay's still placeholder shows on the cluster.
 *
 * The GS5's SurfaceFlinger shares its composition rounds between the two screens with one counter:
 * two for the centre screen, one for the cluster, and in the cluster's round the centre screen's
 * frame is dropped, even when nothing on the cluster changed. That is a visible stutter. Only
 * `blockClusterDisplay(true)` gives the centre screen every round. `gaei.cluster.service` opens and
 * closes the channel by the cluster's mode alone: open in 1 and 8 (navigation), 5 (media),
 * 6 (phone) and 7, closed in the others.
 *
 * So once the placeholder has been composed ([SETTLE_MS]), DiPlay closes the channel; the cluster
 * should keep scanning out the last picture. The service calls SurfaceFlinger only when its own
 * wish changes, so it does not know about this: on leaving navigation for another open mode DiPlay
 * opens the channel again, or that mode's picture would stand still. Going to a closed mode it
 * leaves the channel alone. Main thread, except for the vehicle callbacks, which post to it.
 */
internal class GuangqiClusterGate(
    private val context: Context,
    private val log: (String) -> Unit,
    private val source: ModeSource = VehicleModeSource(),
    private val block: (Boolean) -> Boolean = ::blockClusterDisplay,
) {
    /** The cluster's mode, `IcmInfo.mIcmDisplayId`. */
    interface ModeSource {
        fun start(onMode: (Int) -> Unit)
        fun stop()
        /** The current mode, or null when the vehicle service has none. */
        fun read(): Int?
    }

    private val main = Handler(Looper.getMainLooper())
    private var active = false
    private var generation = 0
    private var mode: Int? = null
    private var held = false
    private val close = Runnable {
        if (!active || held || mode !in NAVIGATION_MODES) return@Runnable
        // Stored first: if the process dies from here on, the next start opens the channel again.
        remember(true)
        if (block(true)) {
            held = true
            log("Cluster map: placeholder composed; cluster channel closed so the centre screen gets every frame (mode $mode)")
        } else {
            remember(false)
            log("Cluster map: closing the cluster channel failed")
        }
    }

    /** The placeholder shows. */
    fun start() {
        if (active) return
        active = true
        mode = null
        val gen = ++generation
        source.start { value -> main.post { if (gen == generation) onMode(value) } }
    }

    /** The placeholder goes away. */
    fun stop() {
        if (!active) return
        active = false
        generation++
        main.removeCallbacks(close)
        source.stop()
        if (held) open("placeholder closed")
    }

    /** Opens the channel an earlier process closed and never opened, for example when it was updated. */
    fun recover() {
        if (held || !prefs().getBoolean(KEY_HELD, false)) return
        val current = source.read()
        if (current == null || current in OPEN_MODES) open("left closed by an earlier run") else remember(false)
    }

    private fun onMode(value: Int) {
        if (!active || value == mode) return
        mode = value
        main.removeCallbacks(close)
        if (held) {
            if (value in OPEN_MODES) {
                open("mode $value")
            } else {
                // The service closes the channel for this mode itself.
                held = false
                remember(false)
            }
        }
        if (value in NAVIGATION_MODES) main.postDelayed(close, SETTLE_MS)
    }

    private fun open(why: String) {
        held = false
        if (block(false)) {
            remember(false)
            log("Cluster map: cluster channel open again ($why)")
        } else {
            log("Cluster map: opening the cluster channel failed ($why)")
        }
    }

    private fun remember(value: Boolean) {
        prefs().edit().putBoolean(KEY_HELD, value).apply()
    }

    private fun prefs() = context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)

    /** Pushes of `IcmInfo`, and a read once a second until the first mode is known. */
    private class VehicleModeSource : ModeSource {
        @Volatile private var updates: GuangqiVehicleUpdates? = null

        override fun start(onMode: (Int) -> Unit) {
            val known = AtomicBoolean(false)
            val created = GuangqiVehicleUpdates(intArrayOf(TYPE_ICM_INFO)) { type, fields ->
                if (type == TYPE_ICM_INFO) modeOf(fields)?.let { known.set(true); onMode(it) }
            }
            updates = created
            Thread({
                if (!created.start()) Log.w(TAG, "cluster mode subscribe failed; reading it once")
                if (updates !== created) created.stop()
                var tries = 0
                while (updates === created && !known.get() && tries++ < MAX_READS) {
                    read()?.let { if (known.compareAndSet(false, true)) onMode(it) }
                    if (!known.get()) try { Thread.sleep(1_000L) } catch (_: InterruptedException) { return@Thread }
                }
            }, "diplay-gq-cluster-mode").apply { isDaemon = true }.start()
        }

        override fun stop() {
            val created = updates ?: return
            updates = null
            created.stop()
        }

        override fun read(): Int? =
            GuangqiVehicleUpdates.service()?.let { GuangqiVehicleUpdates.readPacket(it, TYPE_ICM_INFO) }?.let(::modeOf)
    }

    companion object {
        private const val TAG = "DiPlay-ClusterGate"
        private const val TYPE_ICM_INFO = 131
        private const val MAX_READS = 30
        private const val PREFS = "diplay_cluster_gate"
        private const val KEY_HELD = "channel_closed"
        /** The service itself waits 0.8 s before it syncs the layer after a mode change. */
        internal const val SETTLE_MS = 2_000L
        internal val NAVIGATION_MODES = setOf(1, 8)
        internal val OPEN_MODES = setOf(1, 5, 6, 7, 8)

        /** Fields: theme, mode, drive mode, wheel button, cluster type. */
        internal fun modeOf(fields: IntArray): Int? = fields.getOrNull(1)

        /** What the ROM's `android.view.SurfaceFlingerProxy.blockClusterDisplay` sends. */
        private const val TRANSACTION_BLOCK_CLUSTER_DISPLAY = 15

        private fun blockClusterDisplay(blocked: Boolean): Boolean {
            val data = Parcel.obtain()
            val reply = Parcel.obtain()
            return try {
                val service = Class.forName("android.os.ServiceManager")
                    .getMethod("getService", String::class.java).invoke(null, "SurfaceFlinger") as? IBinder
                    ?: return false
                // Another ROM may use this number for something else: only where the ROM declares it.
                Class.forName("android.view.ISurfaceFlinger").getMethod("blockClusterDisplay", Boolean::class.javaPrimitiveType)
                data.writeInterfaceToken("android.ui.ISurfaceComposer")
                data.writeInt(if (blocked) 1 else 0)
                service.transact(TRANSACTION_BLOCK_CLUSTER_DISPLAY, data, reply, 0)
            } catch (e: Exception) {
                Log.w(TAG, "blockClusterDisplay($blocked) failed", e)
                false
            } finally {
                data.recycle()
                reply.recycle()
            }
        }
    }
}
