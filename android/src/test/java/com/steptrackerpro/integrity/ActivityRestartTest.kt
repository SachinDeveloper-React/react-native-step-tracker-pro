package com.steptrackerpro.integrity

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** When an Activity Recognition transition brings a killed service back. */
class ActivityRestartTest {

    private fun decide(
        initialized: Boolean = true,
        restartOnActivity: Boolean = true,
        serviceLooksDead: Boolean = true,
        canStartTracking: Boolean = true
    ) = ActivityTransitionReceiver.shouldRestartService(
        initialized = initialized,
        restartOnActivity = restartOnActivity,
        serviceLooksDead = serviceLooksDead,
        canStartTracking = canStartTracking
    )

    @Test
    fun `a dead service the user wants running is started`() {
        assertTrue(decide())
    }

    @Test
    fun `a live service is left alone`() {
        assertFalse(decide(serviceLooksDead = false))
    }

    @Test
    fun `nothing starts before the app initialised the tracker`() {
        assertFalse(decide(initialized = false))
    }

    @Test
    fun `the app can turn it off`() {
        assertFalse(decide(restartOnActivity = false))
    }

    @Test
    fun `nothing starts without the permissions to count`() {
        assertFalse(decide(canStartTracking = false))
    }

    @Test
    fun `every condition is required`() {
        for (mask in 0 until 16) {
            val expected = mask == 15
            assertEquals(
                "mask $mask",
                expected,
                decide(
                    initialized = mask and 1 != 0,
                    restartOnActivity = mask and 2 != 0,
                    serviceLooksDead = mask and 4 != 0,
                    canStartTracking = mask and 8 != 0
                )
            )
        }
    }

    @Test
    fun `a recovery from a transition is named activity`() {
        assertEquals("activity", ActivityTransitionReceiver.RECOVERED_BY)
    }
}
