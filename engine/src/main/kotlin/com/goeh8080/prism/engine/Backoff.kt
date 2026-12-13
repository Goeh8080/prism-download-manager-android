package com.goeh8080.prism.engine

import kotlin.math.min
import kotlin.math.pow
import kotlin.random.Random

/**
 * Exponential backoff with "equal jitter": 0.5 s * 2^n capped at 30 s, result in [d/2, d).
 * Direct port of prism-engine's backoff.rs.
 */
class Backoff(private val baseMs: Long = 500, private val capMs: Long = 30_000) {
    var attempt = 0
        private set

    fun nextDelayMs(): Long {
        val d = delayFor(attempt, baseMs, capMs, Random.nextDouble())
        if (attempt < Int.MAX_VALUE) attempt++
        return d
    }

    fun reset() { attempt = 0 }

    companion object {
        fun delayFor(attempt: Int, baseMs: Long, capMs: Long, r: Double): Long {
            val exp = baseMs * 2.0.pow(min(attempt, 30))
            val d = min(exp, capMs.toDouble())
            return (d / 2.0 + d / 2.0 * r.coerceIn(0.0, 1.0)).toLong()
        }
    }
}
