package com.shilapi.xcertplay.orchestration

import android.app.Service
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.os.Binder
import android.os.IBinder
import android.os.Parcel
import android.util.Log

/**
 * Stands in for the stock voice assistant's SDK service while that assistant is disabled.
 *
 * The stock USB music (`gaei.usb.audio`), radio (`gaei.radio`) and voice adapter
 * (`com.gaei.speechadapter`) embed the WeCarSpeech SDK. Its keep-alive threads look for a service with
 * the action [ACTION] every 2 s, for ever, and start and bind it: with `com.tencent.wecarspeech`
 * disabled that is about 240 failures a minute, which push everything else out of the system log.
 * The SDK takes any package that has the action, so this service answers and the retries end.
 *
 * Every call gets an empty reply, the same null the SDK hands its callers while it is not connected.
 * The binding keeps DiPlay's main process running from boot on. The manifest leaves the service
 * disabled; [GuangqiSpeechStub] enables it only on this head unit, and never next to a working
 * assistant: with two services for the action the SDK would find neither.
 */
class GuangqiSpeechStubService : Service() {
    private val binder = EmptySpeechSdkBinder()

    override fun onBind(intent: Intent?): IBinder = binder

    /** The SDK both starts and binds; only the binding should keep the service. */
    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        stopSelf(startId)
        return START_NOT_STICKY
    }
}

/** `com.tencent.wecarspeech.sdk.IWeCarSpeechSdkService` with nothing behind it. */
internal class EmptySpeechSdkBinder : Binder() {
    override fun onTransact(code: Int, data: Parcel, reply: Parcel?, flags: Int): Boolean = when (code) {
        INTERFACE_TRANSACTION -> {
            reply?.writeString(DESCRIPTOR)
            true
        }
        SET_LISTENER -> {
            data.enforceInterface(DESCRIPTOR)
            reply?.writeNoException()
            true
        }
        ACTION_CALL -> {
            data.enforceInterface(DESCRIPTOR)
            reply?.writeNoException()
            reply?.writeByteArray(null)
            true
        }
        else -> super.onTransact(code, data, reply, flags)
    }

    companion object {
        const val DESCRIPTOR = "com.tencent.wecarspeech.sdk.IWeCarSpeechSdkService"
        const val SET_LISTENER = 1
        const val ACTION_CALL = 2
    }
}

/** Decides whether [GuangqiSpeechStubService] is there for the stock apps to find. */
object GuangqiSpeechStub {
    fun supported(): Boolean = GuangqiStandingMicrophone.supported()

    fun enabled(context: Context): Boolean = prefs(context).getBoolean(KEY_ENABLED, true)

    fun setEnabled(context: Context, on: Boolean) {
        prefs(context).edit().putBoolean(KEY_ENABLED, on).apply()
        start(context)
    }

    /** DiPlay's main process started, or the setting changed. */
    fun start(context: Context) {
        val app = context.applicationContext
        val on = supported() && enabled(app) && !assistantWorks(app.packageManager)
        runCatching { apply(app, on) }.onFailure { Log.w(TAG, "speech SDK stand-in not changed", it) }
    }

    internal fun apply(app: Context, on: Boolean) {
        val component = ComponentName(app, GuangqiSpeechStubService::class.java)
        val wanted = if (on) PackageManager.COMPONENT_ENABLED_STATE_ENABLED
            else PackageManager.COMPONENT_ENABLED_STATE_DEFAULT
        val pm = app.packageManager
        if (pm.getComponentEnabledSetting(component) == wanted) return
        pm.setComponentEnabledSetting(component, wanted, PackageManager.DONT_KILL_APP)
        Log.i(TAG, "speech SDK stand-in ${if (on) "on" else "off"}")
        if (!on) app.stopService(Intent().setComponent(component))
    }

    /** One line for the session log. */
    fun describe(context: Context): String {
        val pm = context.packageManager
        val state = runCatching {
            pm.getComponentEnabledSetting(ComponentName(context, GuangqiSpeechStubService::class.java))
        }.getOrNull()
        return "Speech SDK stand-in: setting=${if (enabled(context)) "on" else "off"} " +
            "active=${state == PackageManager.COMPONENT_ENABLED_STATE_ENABLED} stockAssistantWorks=${assistantWorks(pm)}"
    }

    /** False when the stock assistant is not installed or has been disabled. */
    internal fun assistantWorks(pm: PackageManager): Boolean = try {
        when (pm.getApplicationEnabledSetting(ASSISTANT_PACKAGE)) {
            PackageManager.COMPONENT_ENABLED_STATE_DEFAULT,
            PackageManager.COMPONENT_ENABLED_STATE_ENABLED -> true
            else -> false
        }
    } catch (_: IllegalArgumentException) {
        false
    }

    private fun prefs(context: Context) = context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)

    const val ACTION = "com.tencent.wecarspeech.WeCarSpeechSdkService"
    internal const val ASSISTANT_PACKAGE = "com.tencent.wecarspeech"
    private const val TAG = "DiPlay-GQ-SpeechStub"
    private const val PREFS = "guangqi_speech_stub"
    private const val KEY_ENABLED = "enabled"
}
