package com.steptrackerpro.core

import java.util.TreeMap

/**
 * What the phone was doing according to Google's Activity Recognition, when
 * the host app ships Play Services and `fraudDetection.activityRecognition`
 * is on. [UNKNOWN] everywhere else, which is also what every step is tagged
 * with before the first transition arrives.
 */
enum class ActivityState(val jsValue: String) {
    UNKNOWN("unknown"),
    STILL("still"),
    WALKING("walking"),
    RUNNING("running"),
    ON_BICYCLE("on_bicycle"),
    IN_VEHICLE("in_vehicle");

    /** A machine is carrying the phone: the two states steps are held back in. See [VehicleGate]. */
    val carried: Boolean get() = this == IN_VEHICLE || this == ON_BICYCLE

    /** The user is walking or running. */
    val onFoot: Boolean get() = this == WALKING || this == RUNNING

    /**
     * The state once [event] has happened. Entering an activity is that
     * activity; leaving one is [UNKNOWN] only when it is the one the phone
     * was in - so "left the vehicle, entered walking" and "entered walking,
     * left the vehicle" both land on walking, and a late "left still" does
     * not wipe out the ride that began after it.
     */
    fun after(event: ActivityEvent): ActivityState = when {
        event.enter -> event.state
        this == event.state -> UNKNOWN
        else -> this
    }

    /**
     * The states [events], oldest first, lead through from this one, each
     * with when it began.
     *
     * "Left one activity, entered another" is one transition sent as two
     * events, and the state between them is nobody's: an exit followed at
     * once by an entry yields only the entry. Acting on the gap would end a
     * ride that merely changed its name - a bus read as a bicycle in slow
     * traffic - and would give back by halves what "walking" gives back
     * whole. An exit with nothing after it does yield [UNKNOWN]: that is
     * all that is known.
     */
    fun through(events: List<ActivityEvent>): List<Pair<ActivityState, Long>> {
        val out = ArrayList<Pair<ActivityState, Long>>(events.size)
        var state = this
        for ((index, event) in events.withIndex()) {
            val next = state.after(event)
            val pairedWithEntry = !event.enter && events.getOrNull(index + 1)?.enter == true
            if (!pairedWithEntry && next != state) out.add(next to event.atMillis)
            state = next
        }
        return out
    }

    companion object {
        fun from(value: String?): ActivityState =
            entries.firstOrNull { it.jsValue == value } ?: UNKNOWN
    }
}

/**
 * One Activity Recognition transition: the user began ([enter]) or stopped
 * [state] at [atMillis], epoch ms - when Play Services says it happened,
 * which can be some seconds before the broadcast carrying it arrives.
 */
data class ActivityEvent(val state: ActivityState, val enter: Boolean, val atMillis: Long)

/**
 * One minute of this device's own steps, as stored in `step_minute`. Only
 * minutes with steps exist; a missing minute is a minute with none.
 *
 * The tag counts are subsets of [totalSteps] and may overlap each other: a
 * step taken in a car while charging is in both [chargingSteps] and
 * [vehicleSteps].
 */
data class MinuteSample(
    /** Epoch ms of the minute's start, on a whole-minute boundary. */
    val minuteStart: Long,
    /** Steps whose timing is known to within this minute. */
    val steps: Int,
    /**
     * Steps whose minute is unknown: they arrived in one lump after a
     * silence - a sensor hub whose batch overflowed, or a process that was
     * dead - or in samples whose own timestamps were unusable. Parked at the
     * minute they arrived in, and never used for a cadence judgement.
     */
    val untimedSteps: Int = 0,
    /** Of [totalSteps], how many arrived while the phone was plugged in. */
    val chargingSteps: Int = 0,
    /** Of [totalSteps], how many arrived while Activity Recognition said still. */
    val stillSteps: Int = 0,
    /**
     * Of [totalSteps], how many arrived while Activity Recognition said the
     * phone was in a vehicle or on a bicycle. Both are one count: a bicycle
     * is a machine carrying the phone, and its frame feeds the step counter
     * the same false rhythm a bus does.
     */
    val vehicleSteps: Int = 0
) {
    val totalSteps: Int get() = steps + untimedSteps

    fun toMap(): Map<String, Any?> = mapOf(
        "minuteStart" to minuteStart,
        "steps" to steps,
        "untimedSteps" to untimedSteps,
        "chargingSteps" to chargingSteps,
        "stillSteps" to stillSteps,
        "vehicleSteps" to vehicleSteps
    )
}

/**
 * Places a counter delta on the minutes it was taken in. Pure, so the rules
 * are pinned by JVM tests.
 *
 * The engine hands over "these many steps arrived between the previous
 * sample and this one". With the hardware counter reporting on every change
 * that interval is well under a second while walking, and each batched
 * sample keeps its own timestamp when the hub buffers them with the screen
 * off - [SensorEventTime] reads it back, however late the batch arrived - so
 * almost every delta has an exact time. Three cases do not:
 *
 *  - **An untimed sample.** Its own timestamp was unusable, so only its
 *    arrival is known. Its steps are parked, untimed, at the minute they
 *    arrived in, however few: a batch of them arriving together would
 *    otherwise read as a whole walk taken in that one minute.
 *  - **A lump.** More than [LUMP_STEPS] steps after more than
 *    [MAX_TIMED_GAP_MS] of silence: the hub's FIFO overflowed and only the
 *    latest reading survived, or the process was dead and the first sample
 *    after the restart carries everything since. When those steps were taken
 *    is unknown. They are parked, untimed, at the minute they arrived in -
 *    never spread across the gap, which would invent a perfectly steady
 *    cadence for a detector to find.
 *  - **The first step after a rest.** A few steps after a long silence are
 *    simply the walk starting; they belong to the minute they arrived in.
 *
 * Everything else is split across the minutes the interval overlaps, in
 * proportion to the overlap, with the remainder handled so the shares always
 * sum to the delta.
 */
object MinuteAttribution {

    const val MINUTE_MS = 60_000L

    /** Longest silence a delta can follow and still count as timed. */
    const val MAX_TIMED_GAP_MS = 60_000L

    /** More than this many steps after a long silence is a lump, not a walk starting. */
    const val LUMP_STEPS = 20

    data class Share(val minuteStart: Long, val timed: Int, val untimed: Int)

    fun minuteOf(epochMs: Long): Long = Math.floorDiv(epochMs, MINUTE_MS) * MINUTE_MS

    /** @param timed false when [toMs] is only when the sample arrived. */
    fun attribute(fromMs: Long, toMs: Long, steps: Int, timed: Boolean = true): List<Share> {
        if (steps <= 0 || toMs <= 0L) return emptyList()
        val arrival = minuteOf(toMs)
        if (!timed) return listOf(Share(arrival, 0, steps))
        val gap = toMs - fromMs
        if (fromMs <= 0L || gap <= 0L) {
            // No previous sample to measure from, or a clock that moved
            // backwards between the two: only the arrival time is known.
            return listOf(park(arrival, steps))
        }
        if (gap > MAX_TIMED_GAP_MS) return listOf(park(arrival, steps))

        val first = minuteOf(fromMs)
        if (first == arrival) return listOf(Share(arrival, steps, 0))
        val shares = ArrayList<Share>(2)
        var minute = first
        var coveredMs = 0L
        var assigned = 0
        while (minute <= arrival) {
            val overlap = minOf(toMs, minute + MINUTE_MS) - maxOf(fromMs, minute)
            coveredMs += overlap.coerceAtLeast(0L)
            // Cumulative rounding: the running total is rounded, not each
            // share, so the shares always add back up to the delta.
            val upTo = if (minute == arrival) steps else ((steps.toLong() * coveredMs + gap / 2) / gap).toInt()
            val share = (upTo - assigned).coerceAtLeast(0)
            if (share > 0) shares.add(Share(minute, share, 0))
            assigned += share
            minute += MINUTE_MS
        }
        return shares
    }

    private fun park(minute: Long, steps: Int): Share =
        if (steps <= LUMP_STEPS) Share(minute, steps, 0) else Share(minute, 0, steps)

    /**
     * Where a delta's steps go for Health Connect's per-minute records -
     * `healthConnectWriteGranularity: 'minute'`. As [attribute], except a
     * lump is spread over the interval it arrived after rather than parked:
     * for a cadence judgement, steps whose minute is unknown must not invent
     * a steady walk, but a record of when steps were taken is best served
     * by "somewhere in this window", evenly, which is also how every reader
     * of an interval record reads it. A few steps after a rest are still the
     * walk starting, in the minute they arrived in; an untimed sample still
     * has only its arrival. Returns minute start -> steps, summing to
     * [steps].
     */
    fun spread(fromMs: Long, toMs: Long, steps: Int, timed: Boolean = true): Map<Long, Int> {
        if (steps <= 0 || toMs <= 0L) return emptyMap()
        val arrival = minuteOf(toMs)
        val gap = toMs - fromMs
        if (!timed || fromMs <= 0L || gap <= 0L) return mapOf(arrival to steps)
        if (gap > MAX_TIMED_GAP_MS && steps <= LUMP_STEPS) return mapOf(arrival to steps)
        val out = LinkedHashMap<Long, Int>()
        var minute = minuteOf(fromMs)
        var coveredMs = 0L
        var assigned = 0
        while (minute <= arrival) {
            val overlap = minOf(toMs, minute + MINUTE_MS) - maxOf(fromMs, minute)
            coveredMs += overlap.coerceAtLeast(0L)
            val upTo = if (minute == arrival) steps else ((steps.toLong() * coveredMs + gap / 2) / gap).toInt()
            val share = (upTo - assigned).coerceAtLeast(0)
            if (share > 0) out[minute] = share
            assigned += share
            minute += MINUTE_MS
        }
        return out
    }
}

/**
 * Squares a day's stored minutes with its count after a process death.
 *
 * Every step of a day's count is in exactly one of three places: a minute
 * of `step_minute` (timed or untimed), the day's `recoveredSteps` - credited
 * in one go, so no minute holds them - or its `gatedSteps` - held back by
 * the motion gate, which no minute holds either. So for every day
 *
 *     sum(steps + untimedSteps) + recoveredSteps + gatedSteps == stepsToday
 *
 * The count is persisted with every sample; the minutes wait in
 * [StepTimeline] for the next commit. A process killed between the two -
 * an OEM task killer, a swipe from Recents - keeps the steps and loses their
 * minutes. On the next start they are put back untimed, since their minute
 * is not known any more, in the minute the restart found them missing.
 *
 * Days the equation does not have to hold for, and that nothing here
 * touches: a day on which `fraudDetection.enabled` changed while it had
 * steps, or whose minutes `clearHistory()` deleted under a running count -
 * see [StepStateStore.minutesPartialDate]; and a closed day that late steps
 * are still owed to, whose minutes run ahead of its stored total until the
 * steps are added to it. Minutes that hold more than the count are left as
 * they are. Only the day the last process left off on is checked: a process
 * killed in the moment between a day's end and its close's write - the
 * day's final minutes are drained a moment after midnight, on the lane -
 * leaves that closed day short, and nothing puts it back.
 */
object MinuteReconcile {

    /** Steps the day's minutes should hold and do not; 0 when they hold all of them, or more. */
    fun shortfall(steps: Int, recoveredSteps: Int, gatedSteps: Int, minuteSteps: Int): Int =
        (steps - recoveredSteps.coerceAtLeast(0) - gatedSteps.coerceAtLeast(0) -
            minuteSteps.coerceAtLeast(0)).coerceAtLeast(0)

    /**
     * The minute a shortfall is parked in: [now]'s, kept inside [date]. A
     * restart after midnight finds the closed day's steps missing at its
     * last minute; a clock set back, at its first.
     */
    fun parkingMinute(date: String, now: Long): Long =
        MinuteAttribution.minuteOf(now.coerceIn(DateKeys.startOfDayMillis(date), DateKeys.endOfDayMillis(date)))

    /** The untimed minute that squares [date] again, or null when nothing is missing. */
    fun missing(
        date: String,
        steps: Int,
        recoveredSteps: Int,
        gatedSteps: Int,
        minuteSteps: Int,
        now: Long
    ): MinuteSample? {
        val short = shortfall(steps, recoveredSteps, gatedSteps, minuteSteps)
        if (short <= 0) return null
        return MinuteSample(parkingMinute(date, now), steps = 0, untimedSteps = short)
    }
}

/**
 * Per-minute increments waiting to be written to `step_minute`. The sensor
 * thread records into it on every changed total; the core's write lane
 * drains it on every commit. In memory only for the seconds between the two,
 * and bounded, so a database that keeps failing costs integrity minutes and
 * never the count or the heap. What a process death takes out of it is put
 * back, untimed, on the next start - see [MinuteReconcile].
 */
class StepTimeline {

    private class Pending {
        var timed = 0
        var untimed = 0
        var charging = 0
        var still = 0
        var vehicle = 0
    }

    private val pending = TreeMap<Long, Pending>()

    @Synchronized
    fun record(
        fromMs: Long,
        toMs: Long,
        steps: Int,
        charging: Boolean,
        activity: ActivityState,
        timed: Boolean = true
    ) {
        for (share in MinuteAttribution.attribute(fromMs, toMs, steps, timed)) {
            val entry = pending.getOrPut(share.minuteStart) { Pending() }
            val total = share.timed + share.untimed
            entry.timed += share.timed
            entry.untimed += share.untimed
            if (charging) entry.charging += total
            when (activity) {
                ActivityState.STILL -> entry.still += total
                // A bicycle counts as a vehicle here: it is a machine
                // carrying the phone, its frame buzzes the counter the same
                // way, and before 2.8.0 these steps were tagged nowhere at
                // all - the transition was requested from Play Services and
                // then dropped on the floor, so no flag could ever cover a
                // ride.
                ActivityState.IN_VEHICLE, ActivityState.ON_BICYCLE -> entry.vehicle += total
                ActivityState.UNKNOWN, ActivityState.WALKING, ActivityState.RUNNING -> Unit
            }
        }
        while (pending.size > MAX_PENDING_MINUTES) pending.pollFirstEntry()
    }

    /** Everything recorded since the last drain, oldest first, and forgets it. */
    @Synchronized
    fun drain(): List<MinuteSample> {
        if (pending.isEmpty()) return emptyList()
        val out = pending.map { (minute, p) ->
            MinuteSample(minute, p.timed, p.untimed, p.charging, p.still, p.vehicle)
        }
        pending.clear()
        return out
    }

    /** Drops anything pending - a reset or a history clear made it moot. */
    @Synchronized
    fun clear() = pending.clear()

    @Synchronized
    fun isEmpty(): Boolean = pending.isEmpty()

    companion object {
        /** Two days of minutes; the write lane drains every few seconds of walking. */
        const val MAX_PENDING_MINUTES = 2 * 24 * 60
    }
}
