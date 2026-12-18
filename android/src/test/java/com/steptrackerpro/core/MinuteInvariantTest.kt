package com.steptrackerpro.core

import android.content.Context
import android.content.ContextWrapper
import android.content.SharedPreferences
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Before
import org.junit.Test

/**
 * Every step of a day's count is in a minute, in `recoveredSteps` or in
 * `gatedSteps`, and a process death between a sample and the next commit
 * does not change that once the restart has squared the minutes - see
 * [MinuteReconcile]. Runs the real engine and timeline over an in-memory
 * SharedPreferences, so the counter state survives the "kill" exactly as it
 * does on a phone and the timeline's pending minutes do not.
 */
class MinuteInvariantTest {

    private val today = DateKeys.today()
    private val dayStart = DateKeys.startOfDayMillis(today)
    private fun at(hour: Int, minute: Int, second: Int = 0) =
        dayStart + ((hour * 60L + minute) * 60L + second) * 1000L

    private val prefs = MemoryPrefs()
    private val context = object : ContextWrapper(null) {
        override fun getApplicationContext(): Context = this
        override fun getSharedPreferences(name: String?, mode: Int): SharedPreferences = prefs
    }
    private val state = StepStateStore(context)
    private val metrics = MetricsCalculator(StepTrackerConfig())

    /** The phone booted early today and has not since. */
    private val bootId = at(1, 0)
    private var now = at(9, 0)

    /** `step_minute`: what the write lane has committed. */
    private val stored = ArrayList<MinuteSample>()

    /** What the motion gate holds of a sample, by the sample's end time. */
    private var ride: LongRange = LongRange.EMPTY

    private lateinit var engine: StepCounterEngine
    private lateinit var timeline: StepTimeline

    /** A process: a fresh engine over the persisted state and an empty timeline. */
    private fun startProcess() {
        timeline = StepTimeline()
        engine = StepCounterEngine(
            state, metrics,
            elapsedProvider = { now - bootId },
            bootIdProvider = { bootId },
            clockProvider = { now }
        ).apply {
            onObserved = { from, to, steps, timed ->
                timeline.record(from, to, steps, charging = false, activity = ActivityState.UNKNOWN, timed = timed)
            }
            gate = { _, to, steps, _ -> if (to in ride) steps else 0 }
        }
        engine.reconcile()
    }

    /** One counter reading, committed the way the core commits: every ten steps. */
    private fun sample(raw: Int, atMillis: Long) {
        now = atMillis
        engine.onCounterSample(raw.toFloat(), atMillis)
        if (engine.shouldCommit(PERSIST_EVERY)) {
            engine.consumeCommit()
            stored += timeline.drain()
        }
    }

    /** Walks [steps] steps from [raw], five every three seconds from [from]; returns the reading after. */
    private fun walk(raw: Int, from: Long, steps: Int): Int {
        var reading = raw
        var t = from
        var left = steps
        while (left > 0) {
            val n = minOf(5, left)
            t += 3_000
            reading += n
            left -= n
            sample(reading, t)
        }
        return reading
    }

    /** What the restart does: whatever is in memory goes first, then the shortfall, untimed. */
    private fun restartAndReconcile(): MinuteSample? {
        startProcess()
        val day = engine.snapshot()
        stored += timeline.drain()
        val missing = MinuteReconcile.missing(
            day.date, day.steps, day.recoveredSteps, day.gatedSteps, stored.sumOf { it.totalSteps }, now
        )
        if (missing != null) stored += missing
        return missing
    }

    private fun assertInvariant() {
        val day = engine.snapshot()
        assertEquals(
            "sum(steps + untimedSteps) + recoveredSteps + gatedSteps == stepsToday",
            day.steps,
            stored.filter { DateKeys.of(it.minuteStart) == day.date }.sumOf { it.totalSteps } +
                day.recoveredSteps + day.gatedSteps
        )
    }

    @Before
    fun setUp() {
        state.activeDate = today
        startProcess()
    }

    @Test
    fun `a walk, a lump after a silence and a ride all add up`() {
        // First reading ever: everything since boot is claimed in one go.
        sample(400, at(9, 0))
        assertEquals(400, engine.snapshot().recoveredSteps)
        var raw = walk(400, at(9, 0), 75)
        // Screen off, the hub sends nothing for 78 s, then one lump.
        raw += 95
        sample(raw, at(9, 1, 3) + 78_000)
        // A ride the gate holds back.
        ride = at(9, 10)..at(9, 20)
        raw = walk(raw, at(9, 10), 40)
        ride = LongRange.EMPTY
        raw = walk(raw, at(9, 30), 60)
        engine.consumeCommit()
        stored += timeline.drain()

        assertEquals(40, engine.snapshot().gatedSteps)
        assertEquals(95, stored.sumOf { it.untimedSteps })
        assertInvariant()
    }

    @Test
    fun `a kill between a sample and the next commit is squared on restart`() {
        sample(400, at(9, 0))
        var raw = walk(400, at(9, 0), 100)
        // Seven steps past the last commit, then SIGKILL: the count kept
        // them, the minutes did not.
        raw = walk(raw, at(9, 5), 7)
        val countedBeforeKill = engine.snapshot().steps

        now = at(9, 12, 30)
        val missing = restartAndReconcile()

        assertEquals(countedBeforeKill, engine.snapshot().steps)
        assertEquals(7, missing?.untimedSteps)
        assertEquals(0, missing?.steps)
        assertEquals(MinuteAttribution.minuteOf(at(9, 12, 30)), missing?.minuteStart)
        assertInvariant()

        // Walking on after the restart: what the counter moved while the
        // process was dead comes in as one lump, and nothing is lost or
        // counted twice.
        raw += 30
        sample(raw, at(9, 13))
        raw = walk(raw, at(9, 13), 50)
        engine.consumeCommit()
        stored += timeline.drain()
        assertInvariant()

        // A second restart with everything written finds nothing missing.
        now = at(9, 30)
        assertNull(restartAndReconcile())
        assertInvariant()
    }

    @Test
    fun `steps recorded by the new process before the check are not taken for missing`() {
        sample(400, at(9, 0))
        var raw = walk(400, at(9, 0), 100)
        raw = walk(raw, at(9, 5), 4)

        // The new process counts six steps before the check reaches the lane.
        startProcess()
        sample(raw + 6, at(9, 6))
        val day = engine.snapshot()
        stored += timeline.drain()
        val missing = MinuteReconcile.missing(
            day.date, day.steps, day.recoveredSteps, day.gatedSteps, stored.sumOf { it.totalSteps }, at(9, 6)
        )

        assertEquals(4, missing?.untimedSteps)
        stored += missing!!
        assertInvariant()
    }

    @Test
    fun `steps held on a ride and given back are placed, not reconciled`() {
        sample(400, at(9, 0))
        ride = at(9, 0)..at(9, 2)
        var raw = walk(400, at(9, 0), 30)
        ride = LongRange.EMPTY
        // The gate gives the ride back as a walk; the caller places it.
        engine.releaseGated(30) { released ->
            timeline.record(at(9, 0), at(9, 1, 30), released, charging = false, activity = ActivityState.WALKING)
        }
        raw = walk(raw, at(9, 3), 20)
        engine.consumeCommit()
        stored += timeline.drain()

        assertEquals(0, engine.snapshot().gatedSteps)
        assertInvariant()
        now = at(9, 10)
        assertNull(restartAndReconcile())
    }

    private companion object {
        const val PERSIST_EVERY = 10
    }
}

/** SharedPreferences in a map, applied at once: what a phone's file holds after a kill. */
internal class MemoryPrefs : SharedPreferences {
    private val values = HashMap<String, Any?>()

    override fun getAll(): MutableMap<String, *> = HashMap(values)
    override fun getString(key: String?, defValue: String?): String? = values[key] as String? ?: defValue
    @Suppress("UNCHECKED_CAST")
    override fun getStringSet(key: String?, defValues: MutableSet<String>?): MutableSet<String>? =
        values[key] as MutableSet<String>? ?: defValues
    override fun getInt(key: String?, defValue: Int): Int = values[key] as Int? ?: defValue
    override fun getLong(key: String?, defValue: Long): Long = values[key] as Long? ?: defValue
    override fun getFloat(key: String?, defValue: Float): Float = values[key] as Float? ?: defValue
    override fun getBoolean(key: String?, defValue: Boolean): Boolean = values[key] as Boolean? ?: defValue
    override fun contains(key: String?): Boolean = values.containsKey(key)
    override fun registerOnSharedPreferenceChangeListener(l: SharedPreferences.OnSharedPreferenceChangeListener?) = Unit
    override fun unregisterOnSharedPreferenceChangeListener(l: SharedPreferences.OnSharedPreferenceChangeListener?) = Unit

    override fun edit(): SharedPreferences.Editor = object : SharedPreferences.Editor {
        private val changes = HashMap<String, Any?>()
        private val removed = HashSet<String>()
        private var clear = false

        override fun putString(key: String, value: String?) = apply { changes[key] = value }
        override fun putStringSet(key: String, values: MutableSet<String>?) = apply { changes[key] = values }
        override fun putInt(key: String, value: Int) = apply { changes[key] = value }
        override fun putLong(key: String, value: Long) = apply { changes[key] = value }
        override fun putFloat(key: String, value: Float) = apply { changes[key] = value }
        override fun putBoolean(key: String, value: Boolean) = apply { changes[key] = value }
        override fun remove(key: String) = apply { removed += key }
        override fun clear() = apply { clear = true }
        override fun commit(): Boolean {
            if (clear) values.clear()
            removed.forEach { values.remove(it) }
            changes.forEach { (key, value) -> if (value == null) values.remove(key) else values[key] = value }
            return true
        }
        override fun apply() {
            commit()
        }
    }
}
