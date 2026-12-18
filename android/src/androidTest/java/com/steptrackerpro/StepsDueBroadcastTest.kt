package com.steptrackerpro

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.facebook.react.bridge.BridgeReactContext
import com.facebook.react.bridge.JavaOnlyMap
import com.facebook.react.bridge.PromiseImpl
import com.facebook.react.bridge.ReadableMap
import com.facebook.react.soloader.OpenSourceMergedSoMapping
import com.facebook.soloader.SoLoader
import com.steptrackerpro.core.ConfigStore
import com.steptrackerpro.core.DateKeys
import com.steptrackerpro.core.StepStateStore
import com.steptrackerpro.core.StepTrackerConfig
import com.steptrackerpro.core.StepTrackerCore
import com.steptrackerpro.core.StepsDue
import com.steptrackerpro.core.TrackingState
import kotlinx.coroutines.delay
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import java.util.concurrent.LinkedBlockingQueue
import java.util.concurrent.TimeUnit

/** A host app's receiver, declared in the test APK's manifest with `exported="false"`. */
class StepsDueTestReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        received += intent
    }

    companion object {
        val received = LinkedBlockingQueue<Intent>()
    }
}

/**
 * `stepsDueBroadcast` through the real core, database and system broadcast
 * queue: what arrives, that the day is stored before it leaves, and what
 * resets, pauses and failures do to it. When one is due is StepsDueTest's.
 */
@RunWith(AndroidJUnit4::class)
class StepsDueBroadcastTest {

    private lateinit var context: Context
    private lateinit var core: StepTrackerCore
    private val received get() = StepsDueTestReceiver.received

    @Before
    fun setUp() = runBlocking {
        context = ApplicationProvider.getApplicationContext()
        core = StepTrackerCore.get(context)
        context.getSharedPreferences(StepStateStore.PREFS_NAME, Context.MODE_PRIVATE).edit().clear().commit()
        context.getSharedPreferences(ConfigStore.PREFS_NAME, Context.MODE_PRIVATE).edit().clear().commit()
        core.state.activeDate = DateKeys.today()
        core.clearHistory()
        core.state.shouldAutoStart = true
        core.state.trackingState = TrackingState.RUNNING
        core.updateConfig(StepTrackerConfig(stepsDueEnabled = true, stepsDueMinGapMinutes = 0))
        core.stepsDueRetryAt = StepTrackerCore.NEVER
        received.clear()
    }

    @After
    fun tearDown() {
        core.state.shouldAutoStart = false
        core.state.trackingState = TrackingState.IDLE
        core.sendStepsDue = { context.sendBroadcast(it) }
        core.updateConfig(StepTrackerConfig())
    }

    /** [steps] more steps, taken the way the service hands them on. */
    private fun walk(steps: Int) {
        core.engine.onDetectorSample(steps, System.currentTimeMillis())?.let { core.onStepsChanged(it) }
    }

    private fun next(): Intent? = received.poll(10, TimeUnit.SECONDS)

    /** Long enough for a broadcast that should not come. */
    private fun nothing() = assertNull(received.poll(1_500, TimeUnit.MILLISECONDS))

    private fun assertTold(intent: Intent?, steps: Int, newSteps: Int) {
        assertNotNull("no broadcast arrived", intent)
        assertEquals(setOf("date", "steps", "newSteps"), intent!!.extras!!.keySet())
        assertEquals(DateKeys.today(), intent.getStringExtra("date"))
        assertEquals(steps, intent.getIntExtra("steps", -1))
        assertEquals(newSteps, intent.getIntExtra("newSteps", -1))
    }

    /** Waits for the mark, which is stored just after the broadcast leaves. */
    private fun awaitMark(steps: Int) = runBlocking {
        repeat(100) { if (core.state.stepsDueMark?.steps != steps) delay(50) }
        assertEquals(steps, core.state.stepsDueMark?.steps)
    }

    @Test
    fun aManifestReceiverIsToldOfNewStepsOnceEach() {
        walk(120)
        assertTold(next(), steps = 120, newSteps = 120)
        awaitMark(120)

        walk(499)
        nothing()
        walk(1)
        assertTold(next(), steps = 620, newSteps = 500)
        awaitMark(620)

        // Nothing new: the heartbeat's question gets no second broadcast.
        core.checkStepsDue()
        nothing()
    }

    @Test
    fun theDayIsStoredBeforeTheBroadcastLeaves() = runBlocking {
        val stored = LinkedBlockingQueue<Int>()
        core.sendStepsDue = { intent ->
            stored += runBlocking { core.repository.getDay(intent.getStringExtra("date")!!).steps }
        }
        // Three steps: far short of the commit every ten makes by itself.
        walk(3)
        assertEquals(3, stored.poll(10, TimeUnit.SECONDS))
    }

    @Test
    fun onlyThisDevicesOwnCountIsTold() = runBlocking {
        core.setOtherDevicesSteps(DateKeys.today(), 4_000)
        core.checkStepsDue()
        nothing()
        walk(7)
        assertTold(next(), steps = 7, newSteps = 7)
    }

    @Test
    fun nothingIsToldWhilePausedStoppedOrOff() {
        core.state.trackingState = TrackingState.PAUSED
        walk(600)
        nothing()
        core.state.trackingState = TrackingState.RUNNING
        core.state.shouldAutoStart = false
        core.checkStepsDue()
        nothing()
        core.state.shouldAutoStart = true
        core.updateConfig(core.config().copy(stepsDueEnabled = false))
        walk(600)
        nothing()
        assertNull(core.state.stepsDueMark)

        // What was counted meanwhile is still waiting.
        core.updateConfig(core.config().copy(stepsDueEnabled = true))
        core.checkStepsDue()
        assertTold(next(), steps = 1_200, newSteps = 1_200)
    }

    @Test
    fun aResetAClearAndARestartingCountFromForgetTheMark() = runBlocking {
        walk(800)
        assertTold(next(), steps = 800, newSteps = 800)
        awaitMark(800)
        core.resetToday()
        assertNull(core.state.stepsDueMark)
        walk(20)
        assertTold(next(), steps = 20, newSteps = 20)
        awaitMark(20)

        // Its days are gone and today's count is not: all of it is new again.
        core.clearHistory()
        assertNull(core.state.stepsDueMark)
        core.checkStepsDue()
        assertTold(next(), steps = 20, newSteps = 20)
        awaitMark(20)
        assertEquals(20, core.repository.getDay(DateKeys.today()).steps)

        // A countFrom that leaves today's count alone leaves the mark too.
        core.setCountFrom(DateKeys.startOfDayMillis(DateKeys.today()) - 1_000L)
        assertEquals(20, core.state.stepsDueMark?.steps)
        core.setCountFrom(System.currentTimeMillis())
        assertNull(core.state.stepsDueMark)
        assertEquals(0, core.engine.snapshot().steps)
    }

    @Test
    fun aFailedSendLeavesTheStepsWaitingAndCountingAlone() = runBlocking {
        var attempts = 0
        core.sendStepsDue = { attempts++; throw IllegalStateException("no broadcasts today") }
        walk(30)
        repeat(100) { if (core.stepsDueRetryAt == StepTrackerCore.NEVER) delay(50) }
        // Held for a minute, not tried again with every step.
        repeat(5) { walk(10) }
        delay(500)
        assertEquals(1, attempts)
        assertEquals(80, core.engine.snapshot().steps)
        assertNull(core.state.stepsDueMark)

        core.sendStepsDue = { context.sendBroadcast(it) }
        core.stepsDueRetryAt = StepTrackerCore.NEVER
        core.checkStepsDue()
        assertTold(next(), steps = 80, newSteps = 80)
    }

    @Test
    fun theModulePatchesTheOptionKeyByKeyAndReadsItBack() {
        core.state.shouldAutoStart = false
        SoLoader.init(context, OpenSourceMergedSoMapping)
        val module = StepTrackerProModule(BridgeReactContext(context))
        fun call(method: (PromiseImpl) -> Unit): ReadableMap? {
            var result: ReadableMap? = null
            var failure: Any? = null
            method(PromiseImpl({ args -> result = args[0] as ReadableMap? }, { args -> failure = args[0] }))
            assertNull("rejected: $failure", failure)
            return result
        }
        try {
            core.updateConfig(StepTrackerConfig())
            val full = JavaOnlyMap.of("enabled", true, "everySteps", 250, "everyMinutes", 45, "minGapMinutes", 0)
            call { module.updateConfig(JavaOnlyMap.of("stepsDueBroadcast", full), it) }
            assertEquals(StepsDue.Rules(true, 250, 45, 0), core.config().stepsDueRules())

            val one = JavaOnlyMap.of("everyMinutes", 20)
            call { module.updateConfig(JavaOnlyMap.of("stepsDueBroadcast", one), it) }
            assertEquals(StepsDue.Rules(true, 250, 20, 0), core.config().stepsDueRules())
            call { module.updateConfig(JavaOnlyMap.of("dailyGoal", 8_000), it) }
            assertEquals(StepsDue.Rules(true, 250, 20, 0), core.config().stepsDueRules())

            val read = call { module.getConfig(it) }!!.getMap("stepsDueBroadcast")!!
            assertTrue(read.getBoolean("enabled"))
            assertEquals(250, read.getInt("everySteps"))
            assertEquals(20, read.getInt("everyMinutes"))
            assertEquals(0, read.getInt("minGapMinutes"))
            // What a new process rebuilds it from.
            assertEquals(StepsDue.Rules(true, 250, 20, 0), ConfigStore(context).get().stepsDueRules())
        } finally {
            module.invalidate()
        }
    }
}
