package com.shilapi.xcertplay

import android.os.Handler
import android.os.Looper
import android.os.Parcel
import android.util.Log
import com.shilapi.xcertplay.hud.GuangqiVehicleUpdates
import java.util.concurrent.Executors
import java.util.concurrent.ScheduledExecutorService
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicInteger

/**
 * Ambient day/night for the Guangqi GS5, which has no [android.hardware.Sensor.TYPE_LIGHT].
 *
 * Subscribes to `LightStatus` (type 13). Night while the low beam or the high beam is on.
 * A push is `[hasPacket][typeId][fields...]`; the one-shot current value still uses
 * `getDefinedPacket`. Subscription is on change, so the current packet is read once after
 * registering. If registration fails, this falls back to reading that packet once a second.
 * There is no stalk position in this packet.
 */
internal object GuangqiHeadlight : CarPlayNightModeController.LightSource {
    private const val TAG = "DiPlay-GQ-Light"
    internal const val TYPE_LIGHT = 13
    private const val POLL_MS = 1_000L

    override val available: Boolean = true
    override val usesHeadlights: Boolean = true

    /** Last lamp state delivered to a listener. Null until the first packet. */
    @Volatile var lastNight: Boolean? = null
        private set

    private val generation = AtomicInteger()
    private val sawPush = AtomicBoolean(false)
    private val gate = Any()
    private val main by lazy { Handler(Looper.getMainLooper()) }
    private var onNight: ((Boolean) -> Unit)? = null
    private var updates: GuangqiVehicleUpdates? = null
    private var executor: ScheduledExecutorService? = null
    private var logged = false
    /** Reading already given to the current listener. Reset on start so a steady lamp state is sent again. */
    private var delivered: Boolean? = null

    override fun start(onLux: (Float) -> Unit): Boolean = false

    override fun startNight(onNight: (Boolean) -> Unit): Boolean {
        stop()
        if (GuangqiVehicleUpdates.service() == null) {
            Log.w(TAG, "vehicle service not available")
            return false
        }
        val gen = synchronized(gate) { generation.incrementAndGet() }
        this.onNight = onNight
        logged = false
        delivered = null
        sawPush.set(false)
        val created = GuangqiVehicleUpdates(intArrayOf(TYPE_LIGHT)) { type, fields ->
            if (type != TYPE_LIGHT || gen != generation.get()) return@GuangqiVehicleUpdates
            val lampsOn = lampsFromFields(fields) ?: return@GuangqiVehicleUpdates
            sawPush.set(true)
            deliver(gen, lampsOn)
        }
        updates = created
        Thread({
            val subscribed = created.start()
            if (gen != generation.get()) {
                created.stop()
                return@Thread
            }
            if (!subscribed) {
                Log.w(TAG, "headlight subscribe failed, polling")
                startPoll(gen)
                return@Thread
            }
            val initial = created.read(TYPE_LIGHT)?.let { lampsFromFields(it) }
            main.post {
                if (gen != generation.get() || sawPush.get() || initial == null) return@post
                deliver(gen, initial)
            }
        }, "diplay-gq-light").apply { isDaemon = true }.start()
        return true
    }

    override fun stop() {
        val created: GuangqiVehicleUpdates?
        val running: ScheduledExecutorService?
        synchronized(gate) {
            generation.incrementAndGet()
            onNight = null
            created = updates
            updates = null
            running = executor
            executor = null
        }
        created?.stop()
        running?.shutdown()
    }

    private fun startPoll(gen: Int) {
        val vehicle = GuangqiVehicleUpdates.service() ?: return
        val running = Executors.newSingleThreadScheduledExecutor { runnable ->
            Thread(runnable, "diplay-gq-light-poll").apply { isDaemon = true }
        }
        synchronized(gate) {
            if (gen != generation.get()) {
                running.shutdown()
                return
            }
            executor = running
        }
        try {
            running.scheduleWithFixedDelay({
            val lampsOn = try {
                GuangqiVehicleUpdates.readPacket(vehicle, TYPE_LIGHT)?.let { lampsFromFields(it) }
            } catch (e: Exception) {
                Log.w(TAG, "headlight read failed", e)
                null
            } ?: return@scheduleWithFixedDelay
            deliver(gen, lampsOn)
            }, 0, POLL_MS, TimeUnit.MILLISECONDS)
        } catch (e: java.util.concurrent.RejectedExecutionException) {
            Log.w(TAG, "headlight poll did not start", e)
        }
    }

    private fun deliver(gen: Int, lampsOn: Boolean) {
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

    /**
     * Low beam or high beam. Fields: back fog, hazard, front fog, high beam, left cornering, low beam.
     */
    internal fun lampsFromFields(fields: IntArray): Boolean? {
        if (fields.size <= 5) return null
        return fields[3] != 0 || fields[5] != 0
    }

    /**
     * Low beam or high beam from a `getDefinedPacket(13)` reply.
     */
    internal fun headlightsOn(reply: Parcel): Boolean? {
        if (reply.readInt() != 0) return null
        if (reply.readInt() == 0) return null
        if (reply.readInt() != TYPE_LIGHT) return null
        return lampsFromFields(IntArray(6) { reply.readInt() })
    }
}
