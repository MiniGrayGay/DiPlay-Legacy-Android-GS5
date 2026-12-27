package com.shilapi.xcertplay.orchestration

import android.content.Context
import android.os.Handler
import android.os.IBinder
import android.os.Looper
import android.os.Message
import com.shilapi.xcertplay.media.CarPromptLevel
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNotSame
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.shadows.ShadowSystemProperties
import java.util.concurrent.CopyOnWriteArrayList

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [28], manifest = Config.NONE)
class GuangqiVolumeHookTest {
    private val pass = GuangqiVolumeHook.KIND_PASS
    private val media = GuangqiVolumeHook.KIND_MEDIA
    private val navi = GuangqiVolumeHook.KIND_NAVI

    private fun decide(
        on: Boolean = true, alive: Boolean = true, rvc: Int = 0, naviState: Int = 0, policy: Int = 0,
    ) = GuangqiVolumeHook.decide(on, alive, rvc, naviState, policy)

    @Test fun mediaKeysAreTakenInEveryMediaPolicy() {
        for (policy in listOf(0, 2, 4)) assertEquals("policy $policy", media, decide(policy = policy))
    }

    @Test fun theCarKeepsItsOwnCases() {
        assertEquals("setting off", pass, decide(on = false))
        assertEquals("DiPlay gone", pass, decide(alive = false))
        assertEquals("reversing", pass, decide(rvc = 2))
        assertEquals("reversing outranks the navigation mode", pass, decide(rvc = 2, naviState = 1))
        // -1 is the DSP's "none yet": setVolumeByFlag would only store the value there.
        for (policy in listOf(-1, 1, 3, 5, 6, 7, 8)) assertEquals("policy $policy", pass, decide(policy = policy))
    }

    @Test fun inTheCarsNavigationModeTheKeysSetTheNavigationVolume() {
        // The car's doAdjustVolume sets the navigation volume then, whatever the policy is.
        for (policy in listOf(-1, 0, 1, 2, 3, 4)) assertEquals("policy $policy", navi, decide(naviState = 1, policy = policy))
        assertEquals("setting off", pass, decide(on = false, naviState = 1))
        assertEquals("DiPlay gone", pass, decide(alive = false, naviState = 1))
    }

    @Test fun passReasonsNameTheCase() {
        assertEquals("setting off", GuangqiVolumeHook.passReason(false, true, 0, 0, 0))
        assertEquals("reversing (rvc 2)", GuangqiVolumeHook.passReason(true, true, 2, 0, 0))
        assertEquals("car policy 3 has its own volume", GuangqiVolumeHook.passReason(true, true, 0, 0, 3))
    }

    @Test fun theVolumeStaysInTheCarRange() {
        assertEquals(12, GuangqiVolumeHook.nextVolume(10, 2))
        assertEquals(30, GuangqiVolumeHook.nextVolume(29, 5))
        assertEquals(0, GuangqiVolumeHook.nextVolume(1, -3))
    }

    @Test fun aMissingOrForeignProcessIsNotDiPlay() {
        assertFalse(GuangqiVolumeHook.diplayAlive("com.shihab.diplay", ""))
        assertFalse(GuangqiVolumeHook.diplayAlive("com.shihab.diplay", "0"))
        assertFalse(GuangqiVolumeHook.diplayAlive("com.shihab.diplay", "not a pid"))
        // This JVM is alive but is not DiPlay.
        assertFalse(GuangqiVolumeHook.diplayAlive("com.shihab.diplay", android.os.Process.myPid().toString()))
    }

    @Test fun outsideSystemServerNothingIsInstalled() {
        assertFalse(GuangqiVolumeHook.inSystemServer())
    }

    @Test fun everyMessageTheHookDoesNotTakeReachesTheCarHandler() {
        val (policy, targets) = fakeTargets()
        val original = policy.mHandler as RecordingHandler
        GuangqiVolumeHook.swap(app, targets, "test")
        val hooked = policy.mHandler
        assertNotSame(original, hooked)

        // The setting is off in this process, so even a volume message goes to the car.
        hooked.sendMessage(Message.obtain(hooked, GuangqiVolumeHook.MSG_VOLUME_SET_DELAY, 2, -1))
        hooked.sendMessage(Message.obtain(hooked, 7, 1, 0))
        var ran = false
        hooked.post { ran = true }
        shadowOf(Looper.getMainLooper()).idle()

        assertEquals(listOf("19:2", "7:1"), original.seen)
        assertTrue(ran)
        assertEquals("nothing set on the DSP", emptyList<String>(), (targets.dsp as FakeDsp).calls)
    }

    @Test fun aSecondInstallKeepsTheFirstHook() {
        val (policy, targets) = fakeTargets()
        val original = policy.mHandler
        GuangqiVolumeHook.swap(app, targets, "first")
        val hooked = policy.mHandler
        GuangqiVolumeHook.swap(app, targets, "second")
        assertSame(hooked, policy.mHandler)
        assertSame(original, (hooked as GuangqiVolumeHook.VolumeHandler).original)
    }

    @Test fun aTakenStepUnmutesSetsTheVolumeAndTellsDiPlay() {
        val (policy, targets) = fakeTargets()
        targets.apply(GuangqiVolumeHook.KIND_NAVI, GuangqiVolumeHook.DSP_FLAG_NAVI, 2, true, "car navigation mode", policy.mHandler)
        assertEquals(listOf("unmute", "get 2", "set 12 2"), (targets.dsp as FakeDsp).calls)
        val shadow = shadowOf(app as android.app.Application)
        val sent = (shadow.broadcastIntents + shadow.getBroadcastIntentsForUser(android.os.Process.myUserHandle()))
            .last { it.action == GuangqiVolumeHook.ACTION_CAR_VOLUME }
        assertEquals(app.packageName, sent.`package`)
        assertEquals(GuangqiVolumeHook.KIND_NAVI, sent.getIntExtra(GuangqiVolumeHook.EXTRA_KIND, -1))
        assertEquals(12, sent.getIntExtra(GuangqiVolumeHook.EXTRA_VALUE, -1))
    }

    @Test fun theEndOfTheRangeStillUnmutesAndShowsTheBar() {
        val (policy, targets) = fakeTargets()
        targets.apply(GuangqiVolumeHook.KIND_MEDIA, GuangqiVolumeHook.DSP_FLAG_MEDIA, 25, true, "media policy 0", policy.mHandler)
        assertEquals(listOf("unmute", "get 0", "set 30 0"), (targets.dsp as FakeDsp).calls)
        shadowOf(Looper.getMainLooper()).idle()
        assertEquals("a handled step does not reach the car too", emptyList<String>(), (policy.mHandler as RecordingHandler).seen)
    }

    @Test fun aStepWhoseDspCallFailsIsHandledByTheCar() {
        val (policy, targets) = fakeTargets()
        val original = policy.mHandler as RecordingHandler
        GuangqiVolumeHook.swap(app, targets, "test")
        (targets.dsp as FakeDsp).broken = true
        targets.apply(GuangqiVolumeHook.KIND_MEDIA, GuangqiVolumeHook.DSP_FLAG_MEDIA, 2, true, "media policy 0", original)
        shadowOf(Looper.getMainLooper()).idle()
        assertEquals(listOf("19:2"), original.seen)
    }

    @Test fun duringAPromptTheKeysSetTheNavigationVolume() {
        assertEquals(navi, GuangqiVolumeHook.duringPrompt(media, true, 0))
        assertEquals("no prompt", media, GuangqiVolumeHook.duringPrompt(media, false, 0))
        assertEquals("the radio's own volume", media, GuangqiVolumeHook.duringPrompt(media, true, 2))
        assertEquals("the car's cases stay the car's", pass, GuangqiVolumeHook.duringPrompt(pass, true, 0))
    }

    @Test fun aKeyForThePromptLeavesTheMuteAloneAndReachesThePrompt() {
        ShadowSystemProperties.override(GuangqiVolumeHook.PROP_SWITCH, "1")
        val dsp = FullDsp()
        val (policy, targets) = fakeTargets(dsp)
        GuangqiVolumeHook.swap(app, targets, "test")
        val levels = mutableListOf<Int>()
        GuangqiPromptLevelClient(targets.promptLevel).hold(12, 0, 20, object : CarPromptLevel.Listener {
            override fun onLost(reason: String) = Unit
            override fun onNavigationLevel(level: Int) { levels += level }
            override fun onMute(muted: Boolean) = Unit
        })
        assertTrue(targets.promptLevel.held())
        targets.apply(navi, GuangqiVolumeHook.DSP_FLAG_NAVI, 1, false, "DiPlay guidance", policy.mHandler)
        assertEquals(listOf("get 2", "set 11 2"), dsp.calls)
        assertEquals(listOf(11), levels)
    }

    @Test fun theBinderComesWithTheStateAndStaysTheSame() {
        val (_, targets) = fakeTargets(FullDsp())
        GuangqiVolumeHook.swap(app, targets, "first")
        val first = sentPromptLevel()
        assertNotNull(first)
        GuangqiVolumeHook.swap(app, targets, "second")
        assertSame(first, sentPromptLevel())
    }

    @Test fun aRomWithoutThePartsStillGetsTheKeys() {
        val (policy, targets) = fakeTargets()
        GuangqiVolumeHook.swap(app, targets, "test")
        assertTrue(policy.mHandler is GuangqiVolumeHook.VolumeHandler)
        assertNull(targets.promptLevel)
        assertNull(sentPromptLevel())
        assertTrue(lastState().getStringExtra(GuangqiVolumeHook.EXTRA_DETAIL)!!.contains("no prompt level"))
    }

    @Test fun theRaiseIsNeitherSavedNorShown() {
        ShadowSystemProperties.override(GuangqiVolumeHook.PROP_SWITCH, "1")
        val dsp = FullDsp()
        val car = GuangqiVolumeHook.DspCar(fakeTargets(dsp).second)
        assertNull(car.refusal())
        assertEquals(7, car.ownLevel())
        assertTrue(car.set(12))
        car.putBack(7)
        assertEquals(listOf("volume 0 12 0", "volume 0 7 0"), dsp.native)
        assertEquals("the call that saves the volume and clears the mute is not used", emptyList<String>(), dsp.calls)
        assertEquals(7, dsp.mPolicyVolumes[0].curValue)
    }

    @Test fun volumeFollowingSpeedIsPartOfTheCarsOwnLevel() {
        val dsp = FullDsp()
        val car = GuangqiVolumeHook.DspCar(fakeTargets(dsp).second)
        dsp.mSvcOffsetVolumeDb = 4
        assertEquals("not while it is off", 7, car.ownLevel())
        dsp.mSVCOpen = true
        assertEquals(9, car.ownLevel())
    }

    @Test fun theCarsOwnCasesAreNotRaised() {
        val dsp = FullDsp()
        val (policy, targets) = fakeTargets(dsp)
        val car = GuangqiVolumeHook.DspCar(targets)
        ShadowSystemProperties.override(GuangqiVolumeHook.PROP_SWITCH, "0")
        assertEquals("setting off", car.refusal())
        ShadowSystemProperties.override(GuangqiVolumeHook.PROP_SWITCH, "1")
        policy.mRvcAvmState.state = 2
        assertEquals("reversing (rvc 2)", car.refusal())
        policy.mRvcAvmState.state = 0
        dsp.mNaviState = 1
        assertEquals("car navigation mode", car.refusal())
        dsp.mNaviState = 0
        for (other in listOf(-1, 1, 2, 3, 4, 5, 6, 8)) {
            dsp.mPolicy = other
            assertEquals("car policy $other", car.refusal())
            assertFalse(car.set(12))
            assertFalse(car.open())
            // That source has set its own level when it took over.
            car.putBack(7)
        }
        assertEquals(emptyList<String>(), dsp.native)
    }

    @Test fun aMutedCarIsOpenedForThePromptAndClosedAfterIt() {
        ShadowSystemProperties.override(GuangqiVolumeHook.PROP_SWITCH, "1")
        val dsp = FullDsp()
        val car = GuangqiVolumeHook.DspCar(fakeTargets(dsp).second)
        assertFalse("nothing to open", car.open())
        dsp.isMediaMute = true
        assertTrue(car.muted())
        assertTrue(car.open())
        assertTrue("the mute itself stays on", dsp.isMediaMute)
        car.close()
        assertEquals(listOf("stream 30", "mute 0 false", "stream 0", "mute 0 true"), dsp.native)
        dsp.native.clear()

        // Another source took over meanwhile: its channel is its own, only Android's stream goes back to 0.
        dsp.mPolicy = 5
        car.close()
        assertEquals(listOf("stream 0"), dsp.native)
        dsp.native.clear()

        // The driver unmuted: nothing to close.
        dsp.mPolicy = 0
        dsp.isMediaMute = false
        car.close()
        assertEquals(emptyList<String>(), dsp.native)
    }

    @Test fun anErrorFromTheDspLibraryIsNotTakenForDone() {
        ShadowSystemProperties.override(GuangqiVolumeHook.PROP_SWITCH, "1")
        val dsp = FullDsp()
        val car = GuangqiVolumeHook.DspCar(fakeTargets(dsp).second)
        dsp.answer = -1
        dsp.isMediaMute = true
        for (call in listOf<() -> Unit>({ car.set(12) }, { car.putBack(7) }, { car.open() }, { car.close() })) {
            val error = runCatching { call() }.exceptionOrNull()
            assertTrue("$error", error!!.message!!.endsWith("_native returned -1"))
        }
        assertEquals("the music stream is silent even though the channel did not close", "stream 0", dsp.native[dsp.native.size - 2])
    }

    private fun lastState(): android.content.Intent {
        val shadow = shadowOf(app as android.app.Application)
        return (shadow.broadcastIntents + shadow.getBroadcastIntentsForUser(android.os.Process.myUserHandle()))
            .last { it.action == GuangqiVolumeHook.ACTION_HOOK_STATE }
    }

    private fun sentPromptLevel(): IBinder? =
        lastState().getBundleExtra(GuangqiVolumeHook.EXTRA_PROMPT_LEVEL)?.getBinder(GuangqiVolumeHook.EXTRA_PROMPT_LEVEL)

    @Test fun theStateNamesTheHookInPlaceNotThisDiPlays() {
        val (_, targets) = fakeTargets()
        GuangqiVolumeHook.swap(app, targets, "first")
        GuangqiVolumeHook.swap(app, targets, "second")
        val shadow = shadowOf(app as android.app.Application)
        val state = (shadow.broadcastIntents + shadow.getBroadcastIntentsForUser(android.os.Process.myUserHandle()))
            .last { it.action == GuangqiVolumeHook.ACTION_HOOK_STATE }
        assertEquals(GuangqiVolumeHook.VERSION, state.getIntExtra(GuangqiVolumeHook.EXTRA_VERSION, -1))
        assertTrue(state.getStringExtra(GuangqiVolumeHook.EXTRA_DETAIL)!!.startsWith("already installed v${GuangqiVolumeHook.VERSION}"))
    }

    private val app: Context get() = RuntimeEnvironment.getApplication()

    class RecordingHandler : Handler(Looper.getMainLooper()) {
        val seen = mutableListOf<String>()
        override fun handleMessage(msg: Message) {
            seen += "${msg.what}:${msg.arg1}"
        }
    }

    class FakeRvc { @JvmField var state = 0 }

    class FakePolicy {
        @JvmField var mHandler: Handler = RecordingHandler()
        @JvmField var mRvcAvmState = FakeRvc()
    }

    open class FakeDsp {
        @JvmField var mPolicy = 0
        @JvmField var mNaviState = 0
        val calls = mutableListOf<String>()
        var broken = false
        fun getVolumeByFlag(flag: Int): Int {
            check(!broken) { "DSP gone" }
            return 10.also { calls += "get $flag" }
        }
        fun setVolumeByFlag(vol: Int, flag: Int): Int = 0.also { calls += "set $vol $flag" }
        fun setUnmute(): Int = 0.also { calls += "unmute" }
    }

    class FakeVolume(@JvmField var curValue: Int)

    /** With the parts of `DspService` that [GuangqiPromptLevel] needs too. */
    class FullDsp : FakeDsp() {
        /** Written on the hook's thread as well. */
        val native = CopyOnWriteArrayList<String>()
        private val mLock = Any()
        @JvmField var isMediaMute = false
        @JvmField var mPolicyVolumes = arrayOf(FakeVolume(7), FakeVolume(16))
        @JvmField var mSVCOpen = false
        @JvmField var mSvcOffsetVolumeDb = 0
        @JvmField var mMusicMaxVolSw = 30
        private fun getGainVolumeIndex(level: Int, offsetDb: Int): Int = level + offsetDb / 2
        /** What the DSP library answers; 0 is done. */
        @Volatile var answer = 0
        private fun setVolume_native(channel: Int, level: Int, user: Int): Int = answer.also { native += "volume $channel $level $user" }
        private fun setMute_native(channel: Int, muted: Boolean): Int = answer.also { native += "mute $channel $muted" }
        private fun setSwMediaVol(volume: Int) { native += "stream $volume" }
    }

    private fun fakeTargets(dsp: FakeDsp = FakeDsp()): Pair<FakePolicy, GuangqiVolumeHook.Targets> {
        val policy = FakePolicy()
        fun field(type: Class<*>, name: String) = type.getDeclaredField(name).apply { isAccessible = true }
        val constructor = GuangqiVolumeHook.Targets::class.java.declaredConstructors.single().apply { isAccessible = true }
        val targets = constructor.newInstance(
            app, policy, field(FakePolicy::class.java, "mHandler"), field(FakePolicy::class.java, "mRvcAvmState"),
            dsp, field(FakeDsp::class.java, "mPolicy"), field(FakeDsp::class.java, "mNaviState"),
            FakeDsp::class.java.getMethod("getVolumeByFlag", Int::class.javaPrimitiveType),
            FakeDsp::class.java.getMethod("setVolumeByFlag", Int::class.javaPrimitiveType, Int::class.javaPrimitiveType),
            FakeDsp::class.java.getMethod("setUnmute"),
        ) as GuangqiVolumeHook.Targets
        return policy to targets
    }
}
