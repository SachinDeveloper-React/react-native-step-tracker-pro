package com.steptrackerpro.core

import org.junit.Assert.assertEquals
import org.junit.Test

/**
 * The count the notification draws under `notificationCount: 'observed'`
 * once the app has said where its server stands - see
 * [StepTrackerCore.setServerSteps] - and how that is kept.
 */
class ServerStepsTest {

    private fun drawn(
        server: ServerSteps,
        own: Int,
        suspect: Int = server.suspectSteps,
        recovered: Int = server.recoveredSteps,
        flagMode: Boolean = true
    ) = server.drawn(own, suspect, recovered, flagMode)

    @Test
    fun `a server that took steps off is drawn as it credits them`() {
        // The phone counted 6,733; the server cut a shaken minute and
        // verified 6,643. The shade said 6,733 and the app 6,643.
        val server = ServerSteps(steps = 6643, deviceSteps = 6733, rate = 6643.0 / 6733)
        assertEquals(6643, drawn(server, own = 6733))
        // 500 more steps, at the share of the day the server verified - the
        // app's dashboard works out the same 493.
        assertEquals(6643 + 493, drawn(server, own = 7233))
    }

    @Test
    fun `a server that credited more is drawn as it credits them too`() {
        // The phone counted 16,114 and flagged 2,743 of them on a charger,
        // so 'observed' alone drew 13,364; the server credited 16,122.
        val server = ServerSteps(
            steps = 16_122, deviceSteps = 16_114, suspectSteps = 2743, recoveredSteps = 7
        )
        assertEquals(16_122, drawn(server, own = 16_114))
        // 200 more, 50 of them flagged as they were walked: 150 are added.
        assertEquals(16_272, drawn(server, own = 16_314, suspect = 2793))
    }

    @Test
    fun `only what was flagged or recovered since the upload comes off`() {
        val server = ServerSteps(steps = 1000, deviceSteps = 1000, suspectSteps = 80, recoveredSteps = 40)
        assertEquals(1300, drawn(server, own = 1300))
        assertEquals(1200, drawn(server, own = 1300, suspect = 180))
        assertEquals(1150, drawn(server, own = 1300, suspect = 180, recovered = 90))
    }

    @Test
    fun `exclude mode does not take flagged steps off twice`() {
        // Exclude mode already took them out of the device's own count.
        val server = ServerSteps(steps = 1000, deviceSteps = 1000, suspectSteps = 80)
        assertEquals(1300, drawn(server, own = 1300, suspect = 180, flagMode = false))
    }

    @Test
    fun `a count that went back adds nothing and takes nothing`() {
        val server = ServerSteps(steps = 4200, deviceSteps = 4000)
        assertEquals(4200, drawn(server, own = 0))
        assertEquals(4200, drawn(server, own = 4100, suspect = 500))
    }

    @Test
    fun `rate 0 holds the server's figure`() {
        val server = ServerSteps(steps = 0, deviceSteps = 900, rate = 0.0)
        assertEquals(0, drawn(server, own = 2500))
    }

    @Test
    fun `the added steps are rounded half up, as JavaScript's Math round is`() {
        val half = ServerSteps(steps = 100, deviceSteps = 0, rate = 0.5)
        assertEquals(101, drawn(half, own = 1))
        assertEquals(102, drawn(half, own = 3))
        assertEquals(102, drawn(half, own = 4))
    }

    @Test
    fun `what is kept reads back as it was written`() {
        val kept = mapOf(
            "2026-12-23" to ServerSteps(9000, 9100, 12, 0, 0.989),
            "2026-12-24" to ServerSteps(16_122, 16_114, 2743, 7, 1.0)
        )
        assertEquals(kept, ServerSteps.decode(ServerSteps.encode(kept)))
        assertEquals(emptyMap<String, ServerSteps>(), ServerSteps.decode(ServerSteps.encode(emptyMap())))
    }

    @Test
    fun `an entry that does not read whole is dropped, and the rest kept`() {
        val text = listOf(
            "2026-12-24=6643,6733,0,0,0.98",
            "2026-12-23=-90,6733,0,0,1.0",
            "2026-12-22=100,100,0,0,1.5",
            "2026-12-21=100,100,0,1.0",
            "garbage",
            "2026-12-20=100,abc,0,0,1.0"
        ).joinToString(";")
        assertEquals(
            mapOf("2026-12-24" to ServerSteps(6643, 6733, 0, 0, 0.98)),
            ServerSteps.decode(text)
        )
    }

    @Test
    fun `a week of days is kept, as for other devices, and nothing older or past tomorrow`() {
        val server = ServerSteps(100, 100)
        val byDate = (0 until 40).associate { DateKeys.minusDays("2027-01-10", it) to server }
        val kept = ServerSteps.kept(byDate, "2026-12-24")
        assertEquals(DateKeys.rangeOf("2026-12-17", "2026-12-25"), kept.keys.toList())
    }
}
