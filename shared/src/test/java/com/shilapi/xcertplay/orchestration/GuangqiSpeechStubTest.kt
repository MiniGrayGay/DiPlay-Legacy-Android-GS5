package com.shilapi.xcertplay.orchestration

import android.content.ComponentName
import android.content.Context
import android.content.pm.PackageInfo
import android.content.pm.PackageManager
import android.os.Parcel
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [29], manifest = Config.NONE)
class GuangqiSpeechStubTest {
    private val app: Context get() = RuntimeEnvironment.getApplication()

    /** What the SDK's own proxy sends and reads. */
    private fun call(code: Int, write: (Parcel) -> Unit, read: (Parcel) -> Unit) {
        val data = Parcel.obtain()
        val reply = Parcel.obtain()
        try {
            data.writeInterfaceToken(EmptySpeechSdkBinder.DESCRIPTOR)
            write(data)
            data.setDataPosition(0)
            assertTrue(EmptySpeechSdkBinder().transact(code, data, reply, 0))
            reply.setDataPosition(0)
            reply.readException()
            read(reply)
        } finally {
            data.recycle()
            reply.recycle()
        }
    }

    @Test fun anActionGetsAnEmptyReply() = call(EmptySpeechSdkBinder.ACTION_CALL, {
        it.writeString("gaei.radio")
        it.writeString("tas.action.config.init")
        it.writeByteArray(byteArrayOf(1, 2))
    }) { assertNull(it.createByteArray()) }

    @Test fun theListenerIsAccepted() =
        call(EmptySpeechSdkBinder.SET_LISTENER, { it.writeStrongBinder(null) }) { }

    @Test fun aMissingOrDisabledAssistantDoesNotWork() {
        val pm = app.packageManager
        assertFalse(GuangqiSpeechStub.assistantWorks(pm))
        shadowOf(pm).installPackage(PackageInfo().apply { packageName = GuangqiSpeechStub.ASSISTANT_PACKAGE })
        assertTrue(GuangqiSpeechStub.assistantWorks(pm))
        pm.setApplicationEnabledSetting(GuangqiSpeechStub.ASSISTANT_PACKAGE,
            PackageManager.COMPONENT_ENABLED_STATE_DISABLED, 0)
        assertFalse(GuangqiSpeechStub.assistantWorks(pm))
    }

    @Test fun theServiceIsSwitchedOnAndBack() {
        val component = ComponentName(app, GuangqiSpeechStubService::class.java)
        GuangqiSpeechStub.apply(app, true)
        assertEquals(PackageManager.COMPONENT_ENABLED_STATE_ENABLED,
            app.packageManager.getComponentEnabledSetting(component))
        GuangqiSpeechStub.apply(app, false)
        assertEquals(PackageManager.COMPONENT_ENABLED_STATE_DEFAULT,
            app.packageManager.getComponentEnabledSetting(component))
    }
}
