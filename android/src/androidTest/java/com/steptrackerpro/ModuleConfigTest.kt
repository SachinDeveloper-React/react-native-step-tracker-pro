package com.steptrackerpro

import android.content.Context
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
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith

/**
 * Options set the way JS sets them, through the native module. It copies
 * them one by one, so one it does not name is accepted and dropped, as
 * notificationCount and restartOnActivity were until 2.14.1, or left out of
 * getConfig(). That none is missing is packaging.test.ts's.
 */
@RunWith(AndroidJUnit4::class)
class ModuleConfigTest {

    private lateinit var context: Context
    private lateinit var core: StepTrackerCore
    private lateinit var module: StepTrackerProModule

    @Before
    fun setUp() = runBlocking {
        context = ApplicationProvider.getApplicationContext()
        core = StepTrackerCore.get(context)
        context.getSharedPreferences(StepStateStore.PREFS_NAME, Context.MODE_PRIVATE).edit().clear().commit()
        context.getSharedPreferences(ConfigStore.PREFS_NAME, Context.MODE_PRIVATE).edit().clear().commit()
        core.state.activeDate = DateKeys.today()
        core.clearHistory()
        core.updateConfig(StepTrackerConfig())
        SoLoader.init(context, OpenSourceMergedSoMapping)
        module = StepTrackerProModule(BridgeReactContext(context))
    }

    @After
    fun tearDown() {
        module.invalidate()
        core.updateConfig(StepTrackerConfig())
    }

    private fun call(method: (PromiseImpl) -> Unit): ReadableMap? {
        var result: ReadableMap? = null
        var failure: Any? = null
        method(PromiseImpl({ args -> result = args[0] as ReadableMap? }, { args -> failure = args[0] }))
        assertNull("rejected: $failure", failure)
        return result
    }

    @Test
    fun notificationCountChangesWhatTheNotificationDraws() {
        core.engine.seedActiveDay(DateKeys.today(), steps = 828, recoveredSteps = 249)
        assertEquals("all", call { module.getConfig(it) }!!.getString("notificationCount"))
        assertEquals(828, core.notificationSnapshot().steps)

        call { module.initialize(JavaOnlyMap.of("notificationCount", "observed"), it) }
        assertEquals(579, core.notificationSnapshot().steps)
        assertEquals(828, core.engine.snapshot().steps)

        // A patch of something else keeps it, and so does a new process.
        call { module.updateConfig(JavaOnlyMap.of("dailyGoal", 8_000), it) }
        assertEquals("observed", call { module.getConfig(it) }!!.getString("notificationCount"))
        assertEquals("observed", ConfigStore(context).get().notificationCount)

        call { module.updateConfig(JavaOnlyMap.of("notificationCount", "all"), it) }
        assertEquals(828, core.notificationSnapshot().steps)
    }

    @Test
    fun restartOnActivityCanBeTurnedOff() {
        assertTrue(call { module.getConfig(it) }!!.getBoolean("restartOnActivity"))

        // What ActivityTransitionReceiver asks before it starts the service.
        call { module.initialize(JavaOnlyMap.of("restartOnActivity", false), it) }
        assertFalse(core.config().restartOnActivity)

        call { module.updateConfig(JavaOnlyMap.of("dailyGoal", 8_000), it) }
        assertFalse(call { module.getConfig(it) }!!.getBoolean("restartOnActivity"))
        assertFalse(ConfigStore(context).get().restartOnActivity)

        call { module.updateConfig(JavaOnlyMap.of("restartOnActivity", true), it) }
        assertTrue(core.config().restartOnActivity)
    }

    @Test
    fun getConfigReturnsTheNotificationTextsAndTheThrottles() {
        val texts = listOf("notificationTitle", "notificationText", "notificationIcon", "notificationChannelName")
        val unset = call { module.getConfig(it) }!!
        // Null, like every other text no one set: the built-in one is used.
        texts.forEach { assertTrue(it, unset.hasKey(it) && unset.isNull(it)) }
        assertEquals(1_000, unset.getInt("notificationThrottleMs"))
        assertEquals(500, unset.getInt("eventThrottleMs"))
        assertEquals(10, unset.getInt("persistEveryNSteps"))

        // What was read can be passed back: a null leaves the option alone.
        val before = core.config()
        val some = JavaOnlyMap()
        texts.forEach { some.putNull(it) }
        call { module.updateConfig(some, it) }
        assertEquals(before, core.config())

        val set = JavaOnlyMap.of("notificationThrottleMs", 2_000.0, "eventThrottleMs", 250.0, "persistEveryNSteps", 25)
        texts.forEach { set.putString(it, "my $it") }
        call { module.initialize(set, it) }
        val read = call { module.getConfig(it) }!!
        texts.forEach { assertEquals("my $it", read.getString(it)) }
        assertEquals(2_000, read.getInt("notificationThrottleMs"))
        assertEquals(250, read.getInt("eventThrottleMs"))
        assertEquals(25, read.getInt("persistEveryNSteps"))
    }
}
