package com.shilapi.xcertplay.hud

import android.os.Parcel
import android.os.SystemClock
import com.shilapi.xcertplay.transport.VehicleGear
import com.shilapi.xcertplay.transport.VehicleSpeedReading
import com.shilapi.xcertplay.transport.VehicleSpeedSample
import com.shilapi.xcertplay.transport.VehicleSpeedSource
import java.util.concurrent.Executors
import java.util.concurrent.ScheduledExecutorService
import java.util.concurrent.TimeUnit

/**
 * Reads vehicle speed and gear from the Guangqi GS5 head unit via IVehicleManager.
 *
 * Subscribes to SpeedInfo (type 5) and PowerInfo (type 10). Pushes carry the fields in DEX
 * alphabetical order, already decoded by the framework. The current packets are read once after
 * registering, because a subscription reports changes. If registration fails, this falls back to
 * polling at 4 Hz.
 *
 * `$PASCD` is sent once a second. A steady speed produces no further push, so [drain] repeats the
 * last speed when nothing newer arrived.
 *
 * - SpeedInfo: `m_nSpeed` (km/h).
 * - PowerInfo: `m_bEngineTemAlarmShowReq`, then `m_byteGear`
 *   (11 S, 12 D, 13 P, 14 R, 15 N; S, D and N seen on the car, P and R from the framework).
 */
object GuangqiVehicleSpeedSource : VehicleSpeedSource {
    private const val TAG = "DiPlay-GQ-Speed"
    private const val TYPE_SPEED = 5
    private const val TYPE_POWER = 10
    private const val POLL_MS = 250L
    private const val GEAR_EVERY = 4
    private const val MAX_SAMPLES = 40

    private var updates: GuangqiVehicleUpdates? = null
    private var executor: ScheduledExecutorService? = null
    private val samples = ArrayList<VehicleSpeedSample>()
    private var gear: VehicleGear? = null
    private var lastMps: Double? = null
    private var polls = 0
    private var firstSampleLogged = false
    private var sawSpeed = false
    private var sawGear = false
    private var session = 0

    override fun start() {
        val current = synchronized(this) {
            if (updates != null || executor != null) return
            samples.clear()
            gear = null
            lastMps = null
            polls = 0
            firstSampleLogged = false
            sawSpeed = false
            sawGear = false
            session
        }
        val created = GuangqiVehicleUpdates(intArrayOf(TYPE_SPEED, TYPE_POWER)) { type, fields ->
            synchronized(this) {
                if (session != current) return@synchronized
                when (type) {
                    TYPE_SPEED -> speedKmh(fields)?.let {
                        sawSpeed = true
                        noteSpeedLocked(it)
                    }
                    TYPE_POWER -> gear(fields)?.let {
                        sawGear = true
                        noteGearLocked(it)
                    }
                }
            }
        }
        if (!created.start()) {
            GuangqiVehicleLog.w(TAG, "speed subscribe failed, polling")
            synchronized(this) {
                if (session != current) return
                startPollLocked()
            }
            return
        }
        val speedFields = created.read(TYPE_SPEED)
        val powerFields = created.read(TYPE_POWER)
        synchronized(this) {
            if (session != current) {
                created.stop()
                return
            }
            updates = created
            if (!sawGear) powerFields?.let { gear(it) }?.let { noteGearLocked(it) }
            if (!sawSpeed) speedFields?.let { speedKmh(it) }?.let { noteSpeedLocked(it) }
            GuangqiVehicleLog.i(TAG, "vehicle speed subscribed")
        }
    }

    override fun stop() {
        val (created, running) = synchronized(this) {
            session++
            val created = updates
            val running = executor
            updates = null
            executor = null
            created to running
        }
        created?.stop()
        running?.shutdown()
        GuangqiVehicleLog.i(TAG, "vehicle speed stopped")
    }

    @Synchronized
    override fun drain(): VehicleSpeedReading? {
        val g = gear ?: return null
        val last = lastMps ?: return null
        if (samples.isEmpty()) samples += VehicleSpeedSample(SystemClock.elapsedRealtime(), last)
        return VehicleSpeedReading(g, samples.toList()).also { samples.clear() }
    }

    private fun startPollLocked() {
        val vehicle = GuangqiVehicleUpdates.service()
        if (vehicle == null) {
            GuangqiVehicleLog.w(TAG, "vehicle service not available")
            return
        }
        executor = Executors.newSingleThreadScheduledExecutor { runnable ->
            Thread(runnable, "diplay-gq-speed").apply { isDaemon = true }
        }.also { it.scheduleWithFixedDelay({ poll(vehicle) }, 0, POLL_MS, TimeUnit.MILLISECONDS) }
        GuangqiVehicleLog.i(TAG, "vehicle speed polling")
    }

    private fun poll(vehicle: android.os.IBinder) {
        if (polls++ % GEAR_EVERY == 0) {
            GuangqiVehicleUpdates.readPacket(vehicle, TYPE_POWER)?.let { gear(it) }?.let { next ->
                synchronized(this) {
                    if (executor == null) return@synchronized
                    noteGearLocked(next)
                }
            }
        }
        val before = SystemClock.elapsedRealtime()
        val kmh = GuangqiVehicleUpdates.readPacket(vehicle, TYPE_SPEED)?.let { speedKmh(it) } ?: return
        val at = (before + SystemClock.elapsedRealtime()) / 2
        synchronized(this) {
            if (executor == null) return
            noteSpeedLocked(kmh, at)
        }
    }

    private fun noteGearLocked(next: VehicleGear): Boolean {
        val changed = gear != next
        gear = next
        if (changed) GuangqiVehicleLog.i(TAG, "gear $next")
        return changed
    }

    private fun noteSpeedLocked(kmh: Int, at: Long = SystemClock.elapsedRealtime()) {
        lastMps = kmh / 3.6
        if (samples.size == MAX_SAMPLES) samples.removeAt(0)
        samples += VehicleSpeedSample(at, lastMps!!)
        if (!firstSampleLogged) {
            firstSampleLogged = true
            GuangqiVehicleLog.i(TAG, "first speed $kmh km/h")
        }
    }

    /** km/h from a `getDefinedPacket(5)` reply, or null when there is none or it is out of range. */
    internal fun speedKmh(reply: Parcel): Int? {
        if (!packetHeader(reply, TYPE_SPEED)) return null
        return speedKmh(intArrayOf(reply.readInt()))
    }

    /** km/h from SpeedInfo fields. `m_nSpeed` is first. */
    internal fun speedKmh(fields: IntArray): Int? = fields.firstOrNull()?.takeIf { it in 0..300 }

    /** The gear from a `getDefinedPacket(10)` reply, or null when there is none or it is not known. */
    internal fun gear(reply: Parcel): VehicleGear? {
        if (!packetHeader(reply, TYPE_POWER)) return null
        return gear(intArrayOf(reply.readInt(), reply.readInt()))
    }

    /**
     * Gear from PowerInfo fields. The alarm flag sorts before `m_byteGear`. The GS5 lever is P R N D S,
     * with no L: 10 shows for about 100 ms while the lever moves (captures 2026-10, N→10→D, N→10→R),
     * so it reads as unknown and the last gear is kept.
     */
    internal fun gear(fields: IntArray): VehicleGear? {
        if (fields.size < 2) return null
        return when (fields[1]) {
            13 -> VehicleGear.PARK
            14 -> VehicleGear.REVERSE
            15 -> VehicleGear.NEUTRAL
            11, 12 -> VehicleGear.DRIVE // S, D
            else -> null
        }
    }

    /** Reads `[noException] [hasPacket] [typeId]`; true when a packet of [type] follows. */
    private fun packetHeader(reply: Parcel, type: Int): Boolean {
        if (reply.readInt() != 0) return false
        if (reply.readInt() == 0) return false
        return reply.readInt() == type
    }
}
