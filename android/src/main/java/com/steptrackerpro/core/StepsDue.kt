package com.steptrackerpro.core

/**
 * When `stepsDueBroadcast` tells the host app that enough new steps are
 * waiting to be uploaded. The decision only, so it can be tested without a
 * clock or a service; [StepTrackerCore.checkStepsDue] asks it and sends.
 */
internal object StepsDue {

    /** Sent with the host app's own package set, so no other app can receive it. */
    const val ACTION = "com.steptrackerpro.action.STEPS_DUE"

    /** The day the steps were counted on, `yyyy-MM-dd`. */
    const val EXTRA_DATE = "date"

    /** This device's own count for that day, as stored when this was sent. */
    const val EXTRA_STEPS = "steps"

    /** Of those, how many no earlier broadcast has told of. */
    const val EXTRA_NEW_STEPS = "newSteps"

    const val DEFAULT_EVERY_STEPS = 500
    const val DEFAULT_EVERY_MINUTES = 30
    const val DEFAULT_MIN_GAP_MINUTES = 10

    data class Rules(
        val enabled: Boolean,
        val everySteps: Int,
        val everyMinutes: Int,
        val minGapMinutes: Int
    )

    /** The last broadcast: the day and count it told of, and when, epoch ms. */
    data class Mark(val date: String, val steps: Int, val at: Long)

    /**
     * How many new steps to tell the host about now; 0 for none.
     *
     * Two waits run from the last broadcast. `everySteps` new steps are due
     * once `minGapMinutes` have passed. Fewer are due once `everyMinutes`
     * have, which is what tells of a walk that stopped short. Neither holds
     * anything back before the first broadcast, nor after a reset forgot it.
     *
     * @param running tracking is on and not paused.
     * @param mark the last broadcast, or null when there is none to count
     *   from. One from another day still says when, but not how many: the
     *   count starts at zero every day.
     * @param steps this device's own count for [date].
     */
    fun newSteps(rules: Rules, running: Boolean, mark: Mark?, date: String, steps: Int, now: Long): Int {
        if (!rules.enabled || !running) return 0
        val told = if (mark?.date == date) mark.steps else 0
        val fresh = steps - told
        if (fresh < 1) return 0
        // A broadcast in the future means the wall clock was set back since.
        // How long ago it really was is unknown, and waiting for the clock to
        // catch up could take days, so the waits count as over.
        val waited = if (mark == null || now < mark.at) Long.MAX_VALUE else now - mark.at
        val enough = fresh >= rules.everySteps && waited >= rules.minGapMinutes * MINUTE_MS
        return if (enough || waited >= rules.everyMinutes * MINUTE_MS) fresh else 0
    }

    private const val MINUTE_MS = 60_000L
}
