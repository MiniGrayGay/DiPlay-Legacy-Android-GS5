package com.shilapi.xcertplay

import android.os.Handler
import android.os.IBinder
import android.os.Looper
import android.os.Parcel
import android.util.Log
import java.util.concurrent.Executors
import java.util.concurrent.ScheduledExecutorService
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger

/**
 * Ambient day/night for the Guangqi GS5, which has no [android.hardware.Sensor.TYPE_LIGHT].
 *
 * Polls `IVehicleManager.getDefinedPacket(13)` (`LightStatus`). Night while the low beam or the
 * high beam is on. The reply is `[noException][hasPacket][typeId]` and then the booleans in DEX
 * alphabetical order, each as an int. There is no stalk position in this packet.
 */
internal object GuangqiHeadlight : CarPlayNightModeController.LightSource {
    private const val TAG = "DiPlay-GQ-Light"
    private const val IFACE_VEHICLE = "android.vehicle.IVehicleManager"
    private const val CODE_GET_PACKET = 7
    internal const val TYPE_LIGHT = 13
    private const val POLL_MS = 1_000L

    override val available: Boolean = true
    override val usesHeadlights: Boolean = true

    /** Last lamp state delivered to a listener. Null until the first packet. */
    @Volatile var lastNight: Boolean? = null
        private set

    private val generation = AtomicInteger()
    private val main by lazy { Handler(Looper.getMainLooper()) }
    private var onNight: ((Boolean) -> Unit)? = null
    private var executor: ScheduledExecutorService? = null
    private var binder: IBinder? = null
    private var logged = false
    /** Reading already given to the current listener. Reset on start so a steady lamp state is sent again. */
    private var delivered: Boolean? = null

    override fun start(onLux: (Float) -> Unit): Boolean = false

    override fun startNight(onNight: (Boolean) -> Unit): Boolean {
        stop()
        val vehicle = vehicleBinder()
        if (vehicle == null) {
            Log.w(TAG, "vehicle service not available")
            return false
        }
        val gen = generation.incrementAndGet()
        binder = vehicle
        this.onNight = onNight
        logged = false
        delivered = null
        executor = Executors.newSingleThreadScheduledExecutor { runnable ->
            Thread(runnable, "diplay-gq-light").apply { isDaemon = true }
        }.also { it.scheduleWithFixedDelay({ poll(gen) }, 0, POLL_MS, TimeUnit.MILLISECONDS) }
        return true
    }

    override fun stop() {
        generation.incrementAndGet()
        onNight = null
        binder = null
        executor?.shutdown()
        executor = null
    }

    private fun poll(gen: Int) {
        val vehicle = binder ?: return
        val lampsOn = try {
            readHeadlights(vehicle)
        } catch (e: Exception) {
            Log.w(TAG, "headlight read failed", e)
            null
        } ?: return
        if (gen != generation.get()) return
        main.post {
            if (gen != generation.get() || lampsOn == delivered) return@post
            delivered = lampsOn
            lastNight = lampsOn
            if (!logged) {
                logged = true
                Log.i(TAG, "headlights ${if (lampsOn) "on" else "off"}")
            }
            onNight?.invoke(lampsOn)
        }
    }

    private fun readHeadlights(vehicle: IBinder): Boolean? {
        val data = Parcel.obtain()
        val reply = Parcel.obtain()
        try {
            data.writeInterfaceToken(IFACE_VEHICLE)
            data.writeInt(TYPE_LIGHT)
            vehicle.transact(CODE_GET_PACKET, data, reply, 0)
            return headlightsOn(reply)
        } finally {
            data.recycle()
            reply.recycle()
        }
    }

    private fun vehicleBinder(): IBinder? = try {
        val sm = Class.forName("android.os.ServiceManager")
        sm.getMethod("getService", String::class.java).invoke(null, "vehicle") as? IBinder
    } catch (e: Exception) {
        Log.w(TAG, "ServiceManager reflection failed", e)
        null
    }

    /**
     * Low beam or high beam from a `getDefinedPacket(13)` reply.
     * Fields: back fog, hazard, front fog, high beam, left cornering, low beam.
     */
    internal fun headlightsOn(reply: Parcel): Boolean? {
        if (reply.readInt() != 0) return null
        if (reply.readInt() == 0) return null
        if (reply.readInt() != TYPE_LIGHT) return null
        repeat(3) { reply.readInt() }
        val high = reply.readInt() != 0
        reply.readInt()
        val low = reply.readInt() != 0
        return high || low
    }
}
