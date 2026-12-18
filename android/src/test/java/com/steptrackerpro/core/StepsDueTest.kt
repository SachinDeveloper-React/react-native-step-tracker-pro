package com.steptrackerpro.core

import android.content.Context
import android.content.ContextWrapper
import android.content.SharedPreferences
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Test

/**
 * When the host is told that steps are waiting - see [StepsDue] - and what
 * the mark of the last broadcast keeps across a process death. The sending
 * itself is in the instrumented StepsDueBroadcastTest.
 */
class StepsDueTest {

    private val rules = StepsDue.Rules(enabled = true, everySteps = 500, everyMinutes = 30, minGapMinutes = 10)
    private val day = "2026-12-18"
    private val sentAt = 1_797_600_000_000L
    private val mark = StepsDue.Mark(day, 2_000, sentAt)
    private fun after(minutes: Int) = sentAt + minutes * 60_000L

    private fun due(
        steps: Int,
        now: Long,
        mark: StepsDue.Mark? = this.mark,
        date: String = day,
        rules: StepsDue.Rules = this.rules,
        running: Boolean = true
    ) = StepsDue.newSteps(rules, running, mark, date, steps, now)

    @Test
    fun `one step short of everySteps waits, and everySteps is due`() {
        assertEquals(0, due(steps = 2_499, now = after(15)))
        assertEquals(500, due(steps = 2_500, now = after(15)))
        assertEquals(731, due(steps = 2_731, now = after(15)))
    }

    @Test
    fun `minGapMinutes holds everySteps back until it has passed`() {
        assertEquals(0, due(steps = 4_000, now = after(10) - 1))
        assertEquals(2_000, due(steps = 4_000, now = after(10)))
        // Zero holds nothing back.
        assertEquals(500, due(steps = 2_500, now = sentAt, rules = rules.copy(minGapMinutes = 0)))
    }

    @Test
    fun `a walk that stopped short is due after everyMinutes`() {
        assertEquals(0, due(steps = 2_001, now = after(30) - 1))
        assertEquals(1, due(steps = 2_001, now = after(30)))
        // minGapMinutes is everySteps' own wait, even when it is the longer.
        assertEquals(1, due(steps = 2_001, now = after(30), rules = rules.copy(minGapMinutes = 60)))
    }

    @Test
    fun `no new steps are never due`() {
        assertEquals(0, due(steps = 2_000, now = after(24 * 60)))
        assertEquals(0, due(steps = 0, now = after(0), mark = null))
        // A verdict under exclude mode can take steps back out of the count.
        assertEquals(0, due(steps = 1_900, now = after(24 * 60)))
    }

    @Test
    fun `a new day counts from zero, and its waits from the last broadcast`() {
        val next = "2026-12-19"
        assertEquals(0, due(steps = 499, now = after(15), date = next))
        assertEquals(500, due(steps = 500, now = after(15), date = next))
        assertEquals(0, due(steps = 500, now = after(5), date = next))
        assertEquals(12, due(steps = 12, now = after(8 * 60), date = next))
    }

    @Test
    fun `with no broadcast yet, or after a reset, the first steps are due at once`() {
        assertEquals(1, due(steps = 1, now = sentAt, mark = null))
        assertEquals(3_000, due(steps = 3_000, now = sentAt, mark = null))
    }

    @Test
    fun `a clock set back does not hold a broadcast until it catches up`() {
        val threeHoursBack = sentAt - 3 * 60 * 60_000L
        assertEquals(40, due(steps = 2_040, now = threeHoursBack))
        assertEquals(0, due(steps = 2_000, now = threeHoursBack))
        // The broadcast that follows is marked on the new clock, and the
        // waits run on it as usual.
        val remarked = StepsDue.Mark(day, 2_040, threeHoursBack)
        assertEquals(0, due(steps = 2_600, now = threeHoursBack + 5 * 60_000L, mark = remarked))
        assertEquals(560, due(steps = 2_600, now = threeHoursBack + 10 * 60_000L, mark = remarked))
    }

    @Test
    fun `nothing is due while off, paused or stopped`() {
        assertEquals(0, due(steps = 9_000, now = after(600), rules = rules.copy(enabled = false)))
        assertEquals(0, due(steps = 9_000, now = after(600), running = false))
    }

    @Test
    fun `a restarted process repeats nothing and forgets nothing`() {
        val prefs = MemoryPrefs()
        val context = object : ContextWrapper(null) {
            override fun getApplicationContext(): Context = this
            override fun getSharedPreferences(name: String?, mode: Int): SharedPreferences = prefs
        }
        assertNull(StepStateStore(context).stepsDueMark)
        StepStateStore(context).stepsDueMark = mark

        // A new process: only what was stored is left.
        val restored = StepStateStore(context).stepsDueMark
        assertEquals(mark, restored)
        assertEquals(0, due(steps = 2_000, now = after(60), mark = restored))
        assertEquals(120, due(steps = 2_120, now = after(60), mark = restored))
        // What the counter moved while the process was dead is new as well.
        assertEquals(900, due(steps = 2_900, now = after(15), mark = restored))

        StepStateStore(context).stepsDueMark = null
        assertNull(StepStateStore(context).stepsDueMark)
        assertFalse(prefs.all.keys.any { it.startsWith("steps_due") })
    }

    @Test
    fun `the option is off by default and survives the persisted JSON`() {
        val defaults = StepTrackerConfig()
        assertEquals(StepsDue.Rules(false, 500, 30, 10), defaults.stepsDueRules())

        val config = StepTrackerConfig(
            stepsDueEnabled = true, stepsDueEverySteps = 250, stepsDueEveryMinutes = 45, stepsDueMinGapMinutes = 0
        )
        assertEquals(config, StepTrackerConfig.fromJson(config.toJson()))

        // Written by 2.13 and earlier: off, with the defaults.
        val old = defaults.toJson().apply {
            listOf("stepsDueEnabled", "stepsDueEverySteps", "stepsDueEveryMinutes", "stepsDueMinGapMinutes")
                .forEach { remove(it) }
        }
        assertEquals(defaults, StepTrackerConfig.fromJson(old))
    }

    @Test
    fun `values out of range are clamped`() {
        val clamped = StepTrackerConfig(
            stepsDueEverySteps = 0, stepsDueEveryMinutes = -3, stepsDueMinGapMinutes = -1
        ).sanitised()
        assertEquals(StepsDue.Rules(false, 1, 1, 0), clamped.stepsDueRules())
    }
}
