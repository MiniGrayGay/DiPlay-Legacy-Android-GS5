package com.shilapi.xcertplay.hud

import android.os.Binder
import android.os.IBinder
import android.os.Parcel
import android.util.Log

/**
 * One `IVehicleManager` subscription.
 *
 * `requestVehicleUpdates` (transact 1) pushes `onPacketUpdate`. After the interface token that
 * parcel is `[hasPacket][typeId][fields...]`. `getPacketDither` (transport transact 2) must list
 * the types; an empty reply subscribes to nothing. `getDefinedPacket` (transact 7) is only the
 * current value: `[noException][hasPacket][typeId][fields...]`.
 *
 * Callbacks run on a binder thread. [start] does not hold a lock that [onPacket] needs, so a
 * push during registration cannot deadlock it.
 */
class GuangqiVehicleUpdates(
    private val types: IntArray,
    private val onPacket: (type: Int, fields: IntArray) -> Unit,
) {
    private val gate = Any()
    private var vehicle: IBinder? = null
    private val transport = object : Binder() {
        init { attachInterface(null, IFACE_TRANSPORT) }

        override fun onTransact(code: Int, data: Parcel, reply: Parcel?, flags: Int): Boolean {
            when (code) {
                CODE_PACKET -> {
                    try {
                        data.enforceInterface(IFACE_TRANSPORT)
                        if (data.readInt() != 0) {
                            val type = data.readInt()
                            val fields = readFields(data)
                            onPacket(type, fields)
                        }
                    } catch (e: Exception) {
                        Log.w(TAG, "packet callback failed", e)
                    }
                    reply?.writeNoException()
                    return true
                }
                CODE_DITHER -> {
                    try {
                        data.enforceInterface(IFACE_TRANSPORT)
                    } catch (e: Exception) {
                        Log.w(TAG, "dither callback failed", e)
                        return false
                    }
                    reply?.writeNoException()
                    reply?.writeList(ArrayList<Int>(types.size).also { list -> types.forEach { list.add(it) } })
                    return true
                }
            }
            return super.onTransact(code, data, reply, flags)
        }
    }

    /** Registers this listener. False when the vehicle service is missing or rejects the call. */
    fun start(): Boolean = synchronized(gate) {
        val service = service() ?: return false
        val data = Parcel.obtain()
        val reply = Parcel.obtain()
        try {
            data.writeInterfaceToken(IFACE_VEHICLE)
            data.writeStrongBinder(transport)
            if (!service.transact(CODE_SUBSCRIBE, data, reply, 0)) return false
            reply.readException()
            vehicle = service
            true
        } catch (e: Exception) {
            GuangqiVehicleLog.w(TAG, "subscribe failed", e)
            vehicle = service
            unsubscribe()
            false
        } finally {
            data.recycle()
            reply.recycle()
        }
    }

    fun stop() = synchronized(gate) { unsubscribe() }

    /** Current packet fields, or null when the service has none. */
    fun read(type: Int): IntArray? = synchronized(gate) {
        val service = vehicle ?: return null
        readPacket(service, type)
    }

    private fun unsubscribe() {
        val service = vehicle ?: return
        vehicle = null
        val data = Parcel.obtain()
        val reply = Parcel.obtain()
        try {
            data.writeInterfaceToken(IFACE_VEHICLE)
            data.writeStrongBinder(transport)
            service.transact(CODE_UNSUBSCRIBE, data, reply, 0)
            reply.readException()
        } catch (e: Exception) {
            Log.w(TAG, "unsubscribe failed", e)
        } finally {
            data.recycle()
            reply.recycle()
        }
    }

    companion object {
        private const val TAG = "DiPlay-GQ-Vehicle"
        private const val IFACE_VEHICLE = "android.vehicle.IVehicleManager"
        private const val IFACE_TRANSPORT = "android.vehicle.IInfoListenerTransport"
        private const val CODE_SUBSCRIBE = 1
        private const val CODE_UNSUBSCRIBE = 2
        private const val CODE_GET_PACKET = 7
        private const val CODE_PACKET = 1
        private const val CODE_DITHER = 2

        fun service(): IBinder? = try {
            val sm = Class.forName("android.os.ServiceManager")
            sm.getMethod("getService", String::class.java).invoke(null, "vehicle") as? IBinder
        } catch (e: Exception) {
            Log.w(TAG, "ServiceManager reflection failed", e)
            null
        }

        fun readPacket(vehicle: IBinder, type: Int): IntArray? {
            val data = Parcel.obtain()
            val reply = Parcel.obtain()
            try {
                data.writeInterfaceToken(IFACE_VEHICLE)
                data.writeInt(type)
                if (!vehicle.transact(CODE_GET_PACKET, data, reply, 0)) return null
                if (reply.readInt() != 0) return null
                if (reply.readInt() == 0) return null
                if (reply.readInt() != type) return null
                return readFields(reply)
            } catch (e: Exception) {
                Log.w(TAG, "packet $type read failed", e)
                return null
            } finally {
                data.recycle()
                reply.recycle()
            }
        }

        internal fun readFields(parcel: Parcel, max: Int = 32): IntArray {
            val values = ArrayList<Int>(8)
            repeat(max) {
                try {
                    values.add(parcel.readInt())
                } catch (e: Exception) {
                    return values.toIntArray()
                }
            }
            return values.toIntArray()
        }
    }
}
