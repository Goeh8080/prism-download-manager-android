package com.goeh8080.prism.engine

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.nio.file.Files

class TableTest {
    private val MIB = 1L shl 20

    @Test fun splitsLargestRemainderAtAlignedMidpoint() {
        val t = SegmentTable.fresh(10 * MIB, 512 * 1024, true)
        val a0 = t.acquire(0, true)!!
        assertEquals(0L, a0.cursor)
        val a1 = t.acquire(1, true)!!
        assertEquals(5 * MIB, a1.cursor)
        val a2 = t.acquire(2, true)!!
        assertEquals(0L, a2.cursor % SPLIT_ALIGN)
        assertEquals(3, t.views().size)
        // partition invariant
        var e = 0L
        for (v in t.views()) { assertEquals(e, v.start); e = v.end }
        assertEquals(10 * MIB, e)
    }

    @Test fun victimNoticesShrink() {
        val t = SegmentTable.fresh(4 * MIB, 512 * 1024, true)
        val a0 = t.acquire(0, true)!!
        val a1 = t.acquire(1, true)!!
        assertEquals(2 * MIB, a1.cursor)
        // worker 0 tries to write past its new end
        assertEquals(0, t.reserve(a0.seg, 0, 2 * MIB, 100))
        assertEquals(100, t.reserve(a0.seg, 0, 2 * MIB - 100, 1000))
    }

    @Test fun noSplitBelowTwiceMinSplitThenRace() {
        val t = SegmentTable.fresh(900 * 1024, 512 * 1024, true)
        t.acquire(0, true)
        val race = t.acquire(1, true)!!
        assertTrue(race.race)
        assertNull(t.acquire(2, true))
        // racer finishes the segment first
        assertEquals(900 * 1024, t.reserve(race.seg, 1, 0, 900 * 1024))
        assertTrue(t.commit(race.seg, 900L * 1024))
        assertTrue(t.allDone())
    }

    @Test fun backoffMatchesUpstream() {
        assertEquals(250L, Backoff.delayFor(0, 500, 30_000, 0.0))
        assertEquals(500L, Backoff.delayFor(0, 500, 30_000, 1.0))
        assertEquals(4000L, Backoff.delayFor(3, 500, 30_000, 1.0))
        assertEquals(30_000L, Backoff.delayFor(20, 500, 30_000, 1.0))
    }

    @Test fun checkpointRoundTripAndValidation() {
        val f = Files.createTempFile("ck", ".ckpt").toFile()
        val c = Checkpoint("http://x/y", 100, "\"e\"", "lm", listOf(SegmentState(0, 10, 50), SegmentState(50, 60, 100)))
        c.save(f)
        assertEquals(c, Checkpoint.load(f))
        Checkpoint("http://x/y", 100, null, null, listOf(SegmentState(0, 10, 40))).save(f)
        assertNull(Checkpoint.load(f))
    }

    @Test fun fileNames() {
        assertEquals("r\u00e9sum\u00e9.pdf", FileNames.detect("http://a/b", "attachment; filename*=UTF-8''r%C3%A9sum%C3%A9.pdf", null))
        assertEquals("a b.zip", FileNames.detect("http://a/x/a%20b.zip?q=1", null, null))
        assertEquals("download.pdf", FileNames.detect("http://a/", null, "application/pdf"))
        assertEquals("x.bin", FileNames.detect("http://a/", "attachment; filename=\"x.bin\"", null))
    }
}
