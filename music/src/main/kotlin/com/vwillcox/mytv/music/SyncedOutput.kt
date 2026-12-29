package com.vwillcox.mytv.music

import android.media.AudioAttributes
import android.media.AudioFormat
import android.media.AudioTimestamp
import android.media.AudioTrack
import android.os.Process
import com.vwillcox.mytv.music.sendspin.SendspinClient
import com.vwillcox.mytv.music.sendspin.SyncPlan
import java.util.concurrent.locks.ReentrantLock
import kotlin.concurrent.withLock
import kotlin.math.pow

/**
 * Plays timed sound through the TV so each sample is heard when the server says, in step with other speakers. It
 * works out from the output's own timestamps when the next sample written will be heard, and [SyncPlan] decides what
 * to do about the difference.
 *
 * @param toClient turns the server's time into this device's, in microseconds.
 */
class SyncedOutput(private val toClient: (Long) -> Long, volume: Int, muted: Boolean, private val delayMs: () -> Int) {
    private class Chunk(val serverUs: Long, val data: ByteArray, var offset: Int)

    private val lock = ReentrantLock()
    private val arrived = lock.newCondition()
    private val queue = ArrayDeque<Chunk>()
    private var flush = false
    @Volatile private var running = true
    @Volatile private var gain = gainOf(volume, muted)
    /** Quieter while something else on the TV speaks, silent while it plays. */
    @Volatile var duck = 1f

    private val thread = Thread(::play, "sendspin-output").apply { start() }

    fun add(serverUs: Long, data: ByteArray, offset: Int) = lock.withLock { queue.addLast(Chunk(serverUs, data, offset)); arrived.signal() }

    fun clear(fromServerUs: Long?) = lock.withLock {
        if (fromServerUs == null) { queue.clear(); flush = true } else queue.removeAll { it.serverUs >= fromServerUs }
        arrived.signal()
    }

    fun volume(volume: Int, muted: Boolean) { gain = gainOf(volume, muted) }

    fun stop() {
        running = false
        lock.withLock { arrived.signal() }
        thread.interrupt()
    }

    private fun play() {
        Process.setThreadPriority(Process.THREAD_PRIORITY_AUDIO)
        val format = AudioFormat.Builder().setSampleRate(RATE).setEncoding(AudioFormat.ENCODING_PCM_16BIT).setChannelMask(AudioFormat.CHANNEL_OUT_STEREO).build()
        val least = AudioTrack.getMinBufferSize(RATE, AudioFormat.CHANNEL_OUT_STEREO, AudioFormat.ENCODING_PCM_16BIT)
        val track = AudioTrack.Builder()
            .setAudioAttributes(AudioAttributes.Builder().setUsage(AudioAttributes.USAGE_MEDIA).setContentType(AudioAttributes.CONTENT_TYPE_MUSIC).build())
            .setAudioFormat(format)
            .setBufferSizeInBytes(maxOf(least * 2, RATE * FRAME / 5))
            .build()
        val silence = ByteArray(SLICE * FRAME)
        val out = ByteArray((SLICE + 1) * FRAME)
        val stamp = AudioTimestamp()
        val plan = SyncPlan()
        var written = 0L
        var underruns = 0
        var applied = -1f
        try {
            track.play()
            while (running) {
                val want = gain * duck
                if (want != applied) { track.setVolume(want); applied = want }

                val flushed = lock.withLock { flush.also { flush = false } }
                if (flushed) {
                    // A jump: what's in the output already belongs to the song that was left.
                    track.pause(); track.flush(); track.play()
                    written = 0
                    plan.restart()
                }
                if (track.underrunCount != underruns) { underruns = track.underrunCount; plan.restart() }

                val head = lock.withLock { queue.firstOrNull() }
                // When the next sample written will be heard, once the output can say. Until then it's fed silence.
                val heard = if (track.getTimestamp(stamp) && stamp.framePosition in 1..written) {
                    stamp.nanoTime / 1000 + (written - stamp.framePosition) * 1_000_000 / RATE
                } else null

                if (head == null || heard == null) {
                    if (head == null) plan.restart()
                    written += write(track, silence, silence.size)
                    continue
                }
                val due = toClient(head.serverUs) - delayMs() * 1000L
                when (val step = plan.next(due - heard)) {
                    is SyncPlan.Step.Wait -> written += write(track, silence, minOf(step.frames, SLICE) * FRAME)
                    is SyncPlan.Step.Skip -> skip(step.frames)
                    is SyncPlan.Step.Play -> {
                        val frames = take(out, step.adjust)
                        written += write(track, out, frames * FRAME)
                    }
                }
            }
        } catch (_: InterruptedException) {
        } catch (e: IllegalStateException) {
            android.util.Log.w("myTvMusic", "Output: $e")
        } finally {
            runCatching { track.pause(); track.flush() }
            track.release()
        }
    }

    private fun write(track: AudioTrack, data: ByteArray, bytes: Int): Int {
        val n = track.write(data, 0, bytes, AudioTrack.WRITE_BLOCKING)
        check(n >= 0) { "write failed: $n" }
        return n / FRAME
    }

    /** Drops [frames] from the front of the queue, which are too late to be heard. */
    private fun skip(frames: Int) = lock.withLock {
        var left = frames
        while (left > 0) {
            val head = queue.firstOrNull() ?: return
            val here = (head.data.size - head.offset) / FRAME
            if (here <= left) { queue.removeFirst(); left -= here } else { advance(left); left = 0 }
        }
    }

    /**
     * Fills [out] with the next slice, one sample longer or shorter when [adjust] is 1 or -1, which moves the rest by a
     * fiftieth of a millisecond without being heard. Returns its length in samples.
     */
    private fun take(out: ByteArray, adjust: Int): Int = lock.withLock {
        val head = queue.firstOrNull() ?: return 0
        val here = minOf((head.data.size - head.offset) / FRAME, SLICE)
        val bytes = here * FRAME
        System.arraycopy(head.data, head.offset, out, 0, bytes)
        advance(here)
        when {
            adjust > 0 && here > 1 -> { System.arraycopy(out, bytes - FRAME, out, bytes, FRAME); here + 1 }
            adjust < 0 && here > 1 -> here - 1
            else -> here
        }
    }

    /** Moves the front chunk's start on. Its time moves with it. */
    private fun advance(frames: Int) {
        val head = queue.removeFirst()
        val offset = head.offset + frames * FRAME
        if (offset + FRAME <= head.data.size) queue.addFirst(Chunk(head.serverUs + frames * 1_000_000L / RATE, head.data, offset))
    }

    private companion object {
        const val RATE = SendspinClient.RATE
        const val FRAME = 4
        /** Ten milliseconds, so a jump or a change of volume is never kept waiting. */
        const val SLICE = RATE / 100

        /** Sendspin's volume is how loud it seems, not how large the wave is. */
        fun gainOf(volume: Int, muted: Boolean) = if (muted) 0f else (volume / 100f).pow(1.5f)
    }
}
