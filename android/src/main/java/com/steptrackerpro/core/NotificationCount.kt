package com.steptrackerpro.core

/**
 * The count the notification draws under `notificationCount: 'observed'`:
 * the steps this device saw taken live, so the shade agrees with a server
 * that credits only those. Only the notification uses it; every JS read
 * keeps the full count.
 */
internal object NotificationCount {

    /**
     * @param steps the day's count as displayed, before other devices' steps
     *   are added: this device's own count less what the motion gate held
     *   back and, under exclude mode, the flagged steps - or a Health Connect
     *   source's count when one won the day.
     * @param recoveredSteps of [steps], what gap recovery credited in one go
     *   after the service was dead.
     * @param suspectSteps the steps the integrity checks flagged today.
     * @param flagMode the flagged steps are still inside [steps]. Under
     *   exclude mode they were already taken out and come off only once.
     * @param externalSource a Health Connect source won the day. Its count is
     *   not this device's, so nothing of this device's comes off it.
     * @param otherDevicesSteps what the app reports for the user's other
     *   devices; always added on top.
     */
    fun observed(
        steps: Int,
        recoveredSteps: Int,
        suspectSteps: Int,
        flagMode: Boolean,
        externalSource: Boolean,
        otherDevicesSteps: Int
    ): Int {
        val other = otherDevicesSteps.coerceAtLeast(0)
        if (externalSource) return steps + other
        val flagged = if (flagMode) suspectSteps.coerceAtLeast(0) else 0
        val own = (steps - recoveredSteps.coerceAtLeast(0) - flagged).coerceAtLeast(0)
        return own + other
    }
}
