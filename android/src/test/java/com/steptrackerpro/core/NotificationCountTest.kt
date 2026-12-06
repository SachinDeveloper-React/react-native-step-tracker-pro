package com.steptrackerpro.core

import org.junit.Assert.assertEquals
import org.junit.Test

/** The count the notification draws under `notificationCount: 'observed'`. */
class NotificationCountTest {

    private fun observed(
        steps: Int,
        recoveredSteps: Int = 0,
        suspectSteps: Int = 0,
        flagMode: Boolean = true,
        externalSource: Boolean = false,
        otherDevicesSteps: Int = 0
    ) = NotificationCount.observed(
        steps = steps,
        recoveredSteps = recoveredSteps,
        suspectSteps = suspectSteps,
        flagMode = flagMode,
        externalSource = externalSource,
        otherDevicesSteps = otherDevicesSteps
    )

    @Test
    fun `nothing to take off leaves the count alone`() {
        assertEquals(828, observed(828))
    }

    @Test
    fun `recovered steps come off`() {
        assertEquals(579, observed(828, recoveredSteps = 249))
    }

    @Test
    fun `flag mode takes the flagged steps off too`() {
        assertEquals(500, observed(828, recoveredSteps = 249, suspectSteps = 79, flagMode = true))
    }

    @Test
    fun `exclude mode does not take them off twice`() {
        // Exclude mode already took the 79 flagged steps out of the 828.
        assertEquals(579, observed(828, recoveredSteps = 249, suspectSteps = 79, flagMode = false))
    }

    @Test
    fun `a Health Connect source's count is left alone`() {
        assertEquals(
            828,
            observed(828, recoveredSteps = 249, suspectSteps = 79, externalSource = true)
        )
        assertEquals(
            1028,
            observed(828, recoveredSteps = 249, externalSource = true, otherDevicesSteps = 200)
        )
    }

    @Test
    fun `other devices' steps stay added`() {
        assertEquals(779, observed(828, recoveredSteps = 249, otherDevicesSteps = 200))
    }

    @Test
    fun `never below zero`() {
        assertEquals(0, observed(100, recoveredSteps = 150))
        assertEquals(0, observed(100, recoveredSteps = 60, suspectSteps = 60))
        // Other devices' steps are not eaten by this device's deficit.
        assertEquals(200, observed(100, recoveredSteps = 150, otherDevicesSteps = 200))
    }

    @Test
    fun `negative inputs take nothing off`() {
        assertEquals(828, observed(828, recoveredSteps = -5, suspectSteps = -5, otherDevicesSteps = -5))
    }
}
