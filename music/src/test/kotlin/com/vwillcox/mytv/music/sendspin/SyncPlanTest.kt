package com.vwillcox.mytv.music.sendspin

import com.vwillcox.mytv.music.sendspin.SyncPlan.Step
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import kotlin.math.abs
import kotlin.random.Random

class SyncPlanTest {
    /**
     * An output whose clock runs [ppm] fast and whose timestamps jitter by [jitter] µs, fed ten milliseconds at a
     * time. Returns how far out each slice really was, and the most samples corrected in any 150 ms.
     */
    private fun run(ppm: Double, jitter: Int, startEarly: Double, slices: Int = 12_000, stallAt: Int = -1): Pair<List<Double>, Int> {
        val plan = SyncPlan()
        val random = Random(7)
        var early = startEarly
        val errors = ArrayList<Double>()
        var stalled = false
        val adjusted = ArrayList<Int>()
        while (errors.size < slices) {
            if (errors.size == stallAt && !stalled) { early -= 60_000; stalled = true }
            when (val step = plan.next((early + random.nextInt(-jitter, jitter + 1)).toLong())) {
                is Step.Wait -> early -= minOf(step.frames, 480) * 1e6 / 48_000
                is Step.Skip -> early += step.frames * 1e6 / 48_000
                is Step.Play -> { early += 10_000 * ppm * 1e-6 - step.adjust * 1e6 / 48_000; errors += early; adjusted += abs(step.adjust) }
            }
        }
        return errors to adjusted.windowed(15).maxOf { it.sum() }
    }

    @Test fun staysWithinAMillisecondOfADriftingOutput() {
        for (ppm in listOf(-150.0, 0.0, 80.0)) {
            val (errors, most) = run(ppm, jitter = 300, startEarly = 700_000.0)
            // Ten seconds to settle, as the specification allows.
            val worst = errors.drop(1000).maxOf { abs(it) }
            assertTrue("$ppm ppm: $worst µs out", worst < 1000)
            // At most half a percent faster or slower over 150 ms, which is 36 samples.
            assertTrue("$most samples", most <= 36)
        }
    }

    @Test fun leavesASteadyOutputAlone() {
        val (_, most) = run(0.0, jitter = 100, startEarly = 0.0)
        assertEquals(0, most)
    }

    @Test fun catchesUpAfterAStall() {
        val (errors, _) = run(20.0, jitter = 200, startEarly = 50_000.0, stallAt = 3000)
        assertTrue(errors.drop(4000).all { abs(it) < 1000 })
    }

    @Test fun lateSoundIsSkippedNotPlayed() {
        assertEquals(Step.Skip(4800), SyncPlan().next(-100_000))
        assertEquals(Step.Wait(4800), SyncPlan().next(100_000))
    }
}
