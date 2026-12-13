package com.goeh8080.prism.engine

import java.util.ArrayDeque
import java.util.concurrent.atomic.AtomicLong

/** Sliding window transfer-rate meter (bytes received by all connections). */
class SpeedMeter(private val windowMs: Long = 3000) {
    private val total = AtomicLong(0)
    private val samples = ArrayDeque<LongArray>()

    fun add(bytes: Int) { total.addAndGet(bytes.toLong()) }

    fun totalBytes() = total.get()

    /** Samples the counter; call periodically from one thread. Returns bytes per second. */
    @Synchronized
    fun sample(nowMs: Long = System.currentTimeMillis()): Double {
        val t = total.get()
        samples.addLast(longArrayOf(nowMs, t))
        while (samples.size > 2 && nowMs - samples.peekFirst()[0] > windowMs) samples.removeFirst()
        val first = samples.peekFirst()
        val dt = nowMs - first[0]
        return if (dt <= 0) 0.0 else (t - first[1]) * 1000.0 / dt
    }
}
