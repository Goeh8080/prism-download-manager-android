package com.goeh8080.prism.engine

import kotlin.math.max
import kotlin.math.min

/** Split points are aligned to this many bytes (same as prism-engine). */
const val SPLIT_ALIGN = 4096L

/** End marker of a segment whose size is unknown (no Content-Length). */
const val UNKNOWN_END = Long.MAX_VALUE

/** Minimum tail worth racing with a second connection. */
const val MIN_RACE_BYTES = 128L * 1024

data class SegmentState(val start: Long, val pos: Long, val end: Long)

data class SegmentView(val start: Long, val pos: Long, val end: Long, val active: Boolean, val racing: Boolean)

class Assignment(val seg: Int, val cursor: Long, val race: Boolean)

/**
 * Dynamic work-stealing segmentation of one file - a port of prism-engine's segmented/table.rs.
 *
 * The file [0, total) is always partitioned into segments [start, end). Bytes [start, pos) of a
 * segment are written to the file.
 *
 *  * An idle worker first takes an unowned unfinished segment; otherwise it splits the owned
 *    segment with the largest remainder (if at least 2 * minSplit remains) at its 4 KiB aligned
 *    midpoint. The victim's end shrinks; it notices on its next chunk.
 *  * When nothing can be split, an idle worker may race a slow tail segment: it downloads the same
 *    bytes from the current frontier. Both write identical bytes to the same offsets, the frontier
 *    is the maximum of both and whoever reaches end first finishes the segment.
 *
 * One monitor protects the table; it is taken once per received network chunk.
 */
class SegmentTable private constructor(
    private val segs: MutableList<Seg>,
    minSplit: Long,
    val splittable: Boolean,
) {
    private class Seg(val start: Long, var pos: Long, var end: Long) {
        var owner: Int? = null
        var racer: Int? = null
        /** The owner's in-flight frontier: bytes below it are already claimed by the owner. */
        var reserved: Long = pos

        fun unknown() = end == UNKNOWN_END
        fun done() = !unknown() && pos >= end
        fun splitRemaining(): Long = if (unknown()) 0 else max(0L, end - max(pos, reserved))
    }

    val minSplit: Long = max(minSplit, SPLIT_ALIGN)

    @Volatile
    var splits = 0
        private set

    @Volatile
    var races = 0
        private set

    companion object {
        fun fresh(total: Long?, minSplit: Long, splittable: Boolean): SegmentTable {
            val list = mutableListOf<Seg>()
            if (total == null || total > 0) list += Seg(0, 0, total ?: UNKNOWN_END)
            return SegmentTable(list, minSplit, splittable && total != null)
        }

        fun fromStates(states: List<SegmentState>, minSplit: Long): SegmentTable =
            SegmentTable(states.sortedBy { it.start }.map { Seg(it.start, it.pos, it.end) }.toMutableList(), minSplit, true)

        fun alignDown(v: Long) = v / SPLIT_ALIGN * SPLIT_ALIGN
    }

    @Synchronized
    fun acquire(worker: Int, allowRace: Boolean): Assignment? {
        // 1. An unowned unfinished segment.
        for (i in segs.indices) {
            val s = segs[i]
            if (!s.done() && s.owner == null) {
                s.owner = worker
                s.racer = null
                s.reserved = s.pos
                return Assignment(i, s.pos, false)
            }
        }
        if (!splittable) return null
        // 2. Split the largest owned remainder.
        val victim = splitCandidate()
        if (victim >= 0) {
            val s = segs[victim]
            val f = max(s.pos, s.reserved)
            val at = alignDown(f + (s.end - f) / 2)
            if (at > f && at < s.end) {
                val piece = Seg(at, at, s.end)
                s.end = at
                piece.owner = worker
                segs += piece
                splits++
                return Assignment(segs.size - 1, at, false)
            }
        }
        // 3. Race a slow tail.
        if (allowRace) {
            val i = raceCandidate(worker)
            if (i >= 0) {
                val s = segs[i]
                s.racer = worker
                races++
                return Assignment(i, s.pos, true)
            }
        }
        return null
    }

    /** True when acquire() would hand out work (no mutation). */
    @Synchronized
    fun canAssign(allowRace: Boolean): Boolean {
        if (segs.any { !it.done() && it.owner == null }) return true
        if (!splittable) return false
        if (splitCandidate() >= 0) return true
        return allowRace && raceCandidate(-1) >= 0
    }

    private fun splitCandidate(): Int {
        var best = -1
        var bestRem = -1L
        for (i in segs.indices) {
            val s = segs[i]
            if (s.owner != null && s.racer == null) {
                val r = s.splitRemaining()
                if (r >= 2 * minSplit && r > bestRem) {
                    best = i; bestRem = r
                }
            }
        }
        return best
    }

    private fun raceCandidate(worker: Int): Int {
        var best = -1
        var bestRem = MIN_RACE_BYTES - 1
        for (i in segs.indices) {
            val s = segs[i]
            if (s.owner != null && s.owner != worker && s.racer == null && !s.done() && !s.unknown()) {
                val r = s.end - s.pos
                if (r > bestRem) { best = i; bestRem = r }
            }
        }
        return best
    }

    /**
     * Claims up to [n] bytes at [cursor] for [worker]. Returns how many bytes may be written
     * (0 = the segment shrank below the cursor, finished, or the worker lost its role).
     */
    @Synchronized
    fun reserve(seg: Int, worker: Int, cursor: Long, n: Int): Int {
        val s = segs[seg]
        if (s.owner != worker && s.racer != worker) return 0
        if (s.unknown()) {
            if (s.owner == worker) s.reserved = cursor + n
            return n
        }
        if (cursor >= s.end) return 0
        val a = min(n.toLong(), s.end - cursor).toInt()
        if (s.owner == worker) s.reserved = max(s.reserved, cursor + a)
        return a
    }

    /** Records that bytes up to [newCursor] were written. Returns true when the segment is finished. */
    @Synchronized
    fun commit(seg: Int, newCursor: Long): Boolean {
        val s = segs[seg]
        s.pos = max(s.pos, min(newCursor, s.end))
        if (s.done()) {
            s.owner = null
            s.racer = null
            return true
        }
        return false
    }

    @Synchronized
    fun release(seg: Int, worker: Int) {
        val s = segs[seg]
        if (s.owner == worker) {
            s.owner = s.racer
            s.racer = null
            s.reserved = s.pos
        } else if (s.racer == worker) {
            s.racer = null
        }
    }

    /** A non-range server restarted from byte 0: rewind the (only) segment. */
    @Synchronized
    fun rewind(seg: Int) {
        val s = segs[seg]
        s.pos = s.start
        s.reserved = s.start
    }

    /** End of stream reached on a segment of unknown size. */
    @Synchronized
    fun finishUnknown(seg: Int, pos: Long) {
        val s = segs[seg]
        s.pos = pos
        s.end = pos
        s.owner = null
    }

    @Synchronized
    fun endOf(seg: Int): Long = segs[seg].end

    @Synchronized
    fun isUnknown(seg: Int): Boolean = segs[seg].unknown()

    @Synchronized
    fun allDone(): Boolean = segs.all { it.done() }

    @Synchronized
    fun downloaded(): Long = segs.sumOf { it.pos - it.start }

    @Synchronized
    fun states(): List<SegmentState> = segs.map { SegmentState(it.start, it.pos, it.end) }

    @Synchronized
    fun views(): List<SegmentView> = segs.sortedBy { it.start }
        .map { SegmentView(it.start, it.pos, it.end, it.owner != null, it.racer != null) }
}
