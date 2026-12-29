package com.vwillcox.mytv.music.sendspin

import kotlin.math.abs

/**
 * Decides, slice by slice, how to bring the sound to its time: silence or a skip to start in step, then single samples
 * added or dropped to stay there. Never more than one in a slice of 480, about 0.2%, well under what can be heard.
 */
class SyncPlan(private val rate: Int = SendspinClient.RATE) {
    sealed interface Step {
        /** Play this much silence. */
        data class Wait(val frames: Int) : Step
        /** Leave this much out. */
        data class Skip(val frames: Int) : Step
        /** Play the next slice with one sample more (1), one fewer (-1) or as it is (0). */
        data class Play(val adjust: Int) : Step
    }

    private var locked = false
    private var smooth = 0.0
    private var correcting = false

    /** After a jump or a gap: line up from scratch. */
    fun restart() { locked = false }

    /** @param earlyUs how long after the output would play it the next sample is due; negative when it's late. */
    fun next(earlyUs: Long): Step {
        val frames = earlyUs * rate / 1_000_000
        if (!locked) {
            if (earlyUs > NEAR_US) return Step.Wait(frames.coerceAtMost(rate.toLong()).toInt())
            if (earlyUs < -NEAR_US) return Step.Skip((-frames).coerceAtMost(rate.toLong()).toInt())
            locked = true; smooth = earlyUs.toDouble(); correcting = false
            return Step.Play(0)
        }
        // Far out, which no gentle correction mends: a stall, or the clocks were put right.
        if (abs(earlyUs) > JUMP_US) { locked = false; return next(earlyUs) }
        // The output's timestamps jitter from one to the next, so only a lasting difference counts.
        smooth += (earlyUs - smooth) * 0.05
        correcting = abs(smooth) > if (correcting) STOP_US else START_US
        if (!correcting) return Step.Play(0)
        // This slice's sample is already on its way to mending it.
        val adjust = if (smooth > 0) 1 else -1
        smooth -= adjust * 1_000_000.0 / rate
        return Step.Play(adjust)
    }

    private companion object {
        /** Close enough to begin, as nearer than this is lost in the jitter. */
        const val NEAR_US = 1_000L
        const val JUMP_US = 25_000L
        const val START_US = 400.0
        const val STOP_US = 80.0
    }
}
