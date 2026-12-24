package com.steptrackerpro.core

import kotlin.math.floor

/**
 * Where the app's server stood on a day, as the app last said - see
 * [StepTrackerCore.setServerSteps]. Under `notificationCount: 'observed'`
 * the notification draws from it: the server's figure, and on top of it
 * only what this device has counted since the upload the server answered.
 *
 * @property steps the day as the server credits it, every device included.
 * @property deviceSteps of this device's count - its own, other devices
 *   aside - what the server already holds: the count at that upload.
 * @property suspectSteps the steps the integrity checks had flagged at that
 *   upload, so only the ones flagged since come off what is added.
 * @property recoveredSteps what gap recovery had credited at that upload,
 *   likewise.
 * @property rate what the server credits of each step counted since, from
 *   0 to 1: the share of the day it verified. 0 holds the drawn number at
 *   [steps] until the app sends a new figure.
 */
internal data class ServerSteps(
    val steps: Int,
    val deviceSteps: Int,
    val suspectSteps: Int = 0,
    val recoveredSteps: Int = 0,
    val rate: Double = 1.0
) {

    /**
     * The count the notification draws: [steps], plus this device's count
     * past [deviceSteps] less what was flagged (flag mode only - exclude mode
     * took them out of [ownSteps] already) and recovered since, at [rate].
     * Never below [steps]: a count that went back against the upload - a
     * reset, a day started over - adds nothing, and the next figure settles
     * it.
     *
     * @param ownSteps this device's count as displayed, other devices aside.
     * @param suspectSteps the steps flagged today so far.
     * @param recoveredSteps what gap recovery credited today so far.
     */
    fun drawn(ownSteps: Int, suspectSteps: Int, recoveredSteps: Int, flagMode: Boolean): Int {
        val flagged = if (flagMode) (suspectSteps - this.suspectSteps).coerceAtLeast(0) else 0
        val recovered = (recoveredSteps - this.recoveredSteps).coerceAtLeast(0)
        val since = (ownSteps.toLong() - deviceSteps - flagged - recovered).coerceAtLeast(0L)
        // Rounded half up, as JavaScript's Math.round is, so an app working
        // the same figure out for its own screen gets the same whole number.
        val added = floor(since * rate.coerceIn(0.0, 1.0) + 0.5).toLong()
        return (steps.toLong() + added).coerceAtMost(Int.MAX_VALUE.toLong()).toInt()
    }

    companion object {

        /** The most any count in it may be - the same bound as other devices' steps. */
        const val MAX_STEPS = StepTrackerCore.MAX_OTHER_DEVICES_STEPS

        /**
         * `day=steps,deviceSteps,suspectSteps,recoveredSteps,rate` entries
         * joined by `;`, the way [StepStateStore.encodeLateSteps] joins its
         * days.
         */
        fun encode(byDate: Map<String, ServerSteps>): String =
            byDate.entries.joinToString(";") { (day, server) ->
                "$day=${server.steps},${server.deviceSteps},${server.suspectSteps}," +
                    "${server.recoveredSteps},${server.rate}"
            }

        /** [encode] read back; an entry that does not read whole is dropped. */
        fun decode(text: String?): Map<String, ServerSteps> {
            if (text.isNullOrEmpty()) return emptyMap()
            val out = LinkedHashMap<String, ServerSteps>()
            for (entry in text.split(';')) {
                val day = entry.substringBefore('=', "")
                val parts = entry.substringAfter('=', "").split(',')
                if (day.length != 10 || parts.size != 5) continue
                val counts = parts.take(4).map { it.toIntOrNull() }
                val rate = parts[4].toDoubleOrNull()
                if (counts.any { it == null || it < 0 || it > MAX_STEPS }) continue
                if (rate == null || !(rate >= 0.0 && rate <= 1.0)) continue
                out[day] = ServerSteps(counts[0]!!, counts[1]!!, counts[2]!!, counts[3]!!, rate)
            }
            return out
        }

        /**
         * [byDate] as it is kept: the same days as other devices' steps -
         * see [StepStateStore.keptOtherDevices]. Only today's is drawn.
         */
        fun kept(byDate: Map<String, ServerSteps>, today: String): Map<String, ServerSteps> {
            val first = DateKeys.minusDays(today, StepStateStore.OTHER_DEVICES_DAYS)
            val last = DateKeys.minusDays(today, -1)
            return byDate.filterKeys { it in first..last }.toSortedMap().let { LinkedHashMap(it) }
        }
    }
}
