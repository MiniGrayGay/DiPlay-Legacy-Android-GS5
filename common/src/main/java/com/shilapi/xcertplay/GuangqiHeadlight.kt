package com.shilapi.xcertplay

import android.os.Handler
import android.os.Looper
import android.os.Parcel
import android.util.Log
import com.shilapi.xcertplay.hud.GuangqiVehicleLog
import com.shilapi.xcertplay.hud.GuangqiVehicleUpdates
import java.util.concurrent.Executors
import java.util.concurrent.ScheduledExecutorService
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicInteger

/**
 * Ambient day/night for the Guangqi GS5, which has no [android.hardware.Sensor.TYPE_LIGHT].
 *
 * Subscribes to `ParkingLamp` (type 27). Night while the position lamps are on, which they are with
 * the headlights too. The ROM dims its own screen by the same packet. `LightStatus` (type 13) has the
 * low and high beam, but this car never sends it: on 2026-12-27 the lamps went on and off during a
 * drive, the ROM logged each `onParkingLamp Changed`, and type 13 stayed without a single packet.
 * A push is `[hasPacket][typeId][fields...]`; the one-shot current value still uses
 * `getDefinedPacket`. Subscription is on change, so after registering the current packet is read
 * once a second until a reading or a push arrives. If registration fails, this falls back to
 * reading that packet once a second. The packet does not tell the stalk position.
 *
 * [MISSES_BEFORE_LOG] failed reads in a row are logged once. Until a reading arrives nothing is
 * delivered, so the controller keeps DiPlay dark and sends no day/night to the iPhone.
 */
internal object GuangqiHeadlight : CarPlayNightModeController.LightSource {
    private const val TAG = "DiPlay-GQ-Light"
    internal const val TYPE_LIGHT = 27
    private const val POLL_MS = 1_000L
    internal const val MISSES_BEFORE_LOG = 5

    override val available: Boolean = true
    override val usesHeadlights: Boolean = true

    /** Last lamp state delivered to a listener. Null until the first packet. */
    @Volatile var lastNight: Boolean? = null
        private set

    private val generation = AtomicInteger()
    private val sawPush = AtomicBoolean(false)
    private val gotReading = AtomicBoolean(false)
    private val misses = MissedReadings(MISSES_BEFORE_LOG)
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
            GuangqiVehicleLog.w(TAG, "vehicle service not available; day/night not sent to the phone")
            return false
        }
        val gen = synchronized(gate) { generation.incrementAndGet() }
        this.onNight = onNight
        logged = false
        delivered = null
        sawPush.set(false)
        gotReading.set(false)
        misses.reset()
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
            if (subscribed) {
                GuangqiVehicleLog.i(TAG, "headlights subscribed")
            } else {
                GuangqiVehicleLog.w(TAG, "headlight subscribe failed, polling")
            }
            startPoll(gen, untilFirstReading = subscribed)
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

    /** With [untilFirstReading], stops once any reading or push has arrived; pushes carry on. */
    private fun startPoll(gen: Int, untilFirstReading: Boolean) {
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
            if (untilFirstReading && gotReading.get()) {
                running.shutdown()
                return@scheduleWithFixedDelay
            }
            val lampsOn = try {
                GuangqiVehicleUpdates.readPacket(vehicle, TYPE_LIGHT)?.let { lampsFromFields(it) }
            } catch (e: Exception) {
                Log.w(TAG, "headlight read failed", e)
                null
            }
            if (lampsOn == null) {
                if (gen == generation.get() && misses.miss()) GuangqiVehicleLog.w(TAG, missMessage(lastNight))
                return@scheduleWithFixedDelay
            }
            deliver(gen, lampsOn, unlessPushed = untilFirstReading)
            }, 0, POLL_MS, TimeUnit.MILLISECONDS)
        } catch (e: java.util.concurrent.RejectedExecutionException) {
            GuangqiVehicleLog.w(TAG, "headlight poll did not start", e)
        }
    }

    /** [unlessPushed]: a current-packet read that loses to a push already delivered is dropped. */
    private fun deliver(gen: Int, lampsOn: Boolean, unlessPushed: Boolean = false) {
        if (gen != generation.get()) return
        gotReading.set(true)
        misses.reading().takeIf { it > 0 }?.let { GuangqiVehicleLog.i(TAG, "headlight reading back after $it misses") }
        main.post {
            if (gen != generation.get() || (unlessPushed && sawPush.get()) || lampsOn == delivered) return@post
            delivered = lampsOn
            lastNight = lampsOn
            if (!logged) {
                logged = true
                GuangqiVehicleLog.i(TAG, "headlights ${if (lampsOn) "on" else "off"}")
            }
            onNight?.invoke(lampsOn)
        }
    }

    /**
     * The one log line for [MISSES_BEFORE_LOG] misses. With no reading yet nothing has gone to the
     * phone and DiPlay is dark; after one, the last reading stays and no change is sent.
     */
    internal fun missMessage(last: Boolean?): String =
        "no headlight reading in $MISSES_BEFORE_LOG tries in a row; " + if (last == null) {
            "none yet, so day/night is not sent to the phone and DiPlay stays dark"
        } else {
            "keeping the last one (headlights ${if (last) "on" else "off"}), nothing new is sent to the phone"
        }

    /** Fields: `m_bParkLightOn`, `m_bVehicleBreak`. */
    internal fun lampsFromFields(fields: IntArray): Boolean? {
        if (fields.size < 2) return null
        return fields[0] != 0
    }

    /** The position lamps from a `getDefinedPacket(27)` reply. */
    internal fun headlightsOn(reply: Parcel): Boolean? {
        if (reply.readInt() != 0) return null
        if (reply.readInt() == 0) return null
        if (reply.readInt() != TYPE_LIGHT) return null
        return lampsFromFields(IntArray(2) { reply.readInt() })
    }
}

/** Failed reads in a row. [miss] is true once per run, when it reaches [limit]. Thread-safe. */
internal class MissedReadings(private val limit: Int) {
    private var count = 0

    @Synchronized fun miss(): Boolean = ++count == limit

    /** A reading arrived. Returns the misses before it if that run was logged, else 0. */
    @Synchronized fun reading(): Int {
        val logged = if (count >= limit) count else 0
        count = 0
        return logged
    }

    @Synchronized fun reset() { count = 0 }
}
