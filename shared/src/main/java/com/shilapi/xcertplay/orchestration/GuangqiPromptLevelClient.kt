// SPDX-License-Identifier: AGPL-3.0-only
package com.shilapi.xcertplay.orchestration

import android.os.Binder
import android.os.IBinder
import android.os.Parcel
import android.util.Log
import com.shilapi.xcertplay.media.CarPromptLevel

/**
 * DiPlay's end of [GuangqiPromptLevel]. Its own [token] stands for this process: system_server sees it
 * die with DiPlay and puts the level back. Used on one thread; the token's calls come on Binder threads.
 */
internal class GuangqiPromptLevelClient(private val service: IBinder) : CarPromptLevel {
    @Volatile private var listener: CarPromptLevel.Listener? = null

    private val token = object : Binder() {
        override fun onTransact(code: Int, data: Parcel, reply: Parcel?, flags: Int): Boolean {
            if (code !in GuangqiPromptLevel.TELL_LOST..GuangqiPromptLevel.TELL_MUTE) {
                return super.onTransact(code, data, reply, flags)
            }
            data.enforceInterface(GuangqiPromptLevel.DESCRIPTOR)
            val reason = data.readString().orEmpty()
            val level = data.readInt()
            when (code) {
                GuangqiPromptLevel.TELL_LOST -> listener?.onLost(reason)
                GuangqiPromptLevel.TELL_NAVIGATION -> listener?.onNavigationLevel(level)
                else -> listener?.onMute(level != 0)
            }
            return true
        }
    }

    override fun hold(level: Int, delayMillis: Long, stepMillis: Long, listener: CarPromptLevel.Listener): CarPromptLevel.Answer {
        this.listener = listener
        return call(GuangqiPromptLevel.CALL_HOLD, {
            writeInt(level)
            writeLong(delayMillis)
            writeLong(stepMillis)
        }) {
            val refusal = readString().orEmpty()
            CarPromptLevel.Answer(refusal.ifEmpty { null }, readInt(), readInt() != 0)
        } ?: CarPromptLevel.Answer("no answer from the system process", 0)
    }

    override fun renew(): Boolean = call(GuangqiPromptLevel.CALL_RENEW, {}) { readInt() != 0 } ?: false

    override fun release(delayMillis: Long) {
        call(GuangqiPromptLevel.CALL_RELEASE, { writeLong(delayMillis) }) {}
    }

    /** Null when the call did not get through. */
    private fun <T> call(code: Int, arguments: Parcel.() -> Unit, result: Parcel.() -> T): T? {
        val data = Parcel.obtain()
        val reply = Parcel.obtain()
        return try {
            data.writeInterfaceToken(GuangqiPromptLevel.DESCRIPTOR)
            data.writeStrongBinder(token)
            data.arguments()
            if (!service.transact(code, data, reply, 0)) return null
            reply.readException()
            reply.result()
        } catch (error: Exception) {
            Log.w("DiPlay-PromptLevel", "call $code failed", error)
            null
        } finally {
            reply.recycle()
            data.recycle()
        }
    }
}
