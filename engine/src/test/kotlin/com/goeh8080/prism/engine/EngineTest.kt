package com.goeh8080.prism.engine

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File
import java.nio.file.Files
import java.security.MessageDigest
import kotlin.random.Random

class EngineTest {
    private val client = PrismEngine.newClient()
    private val dir: File = Files.createTempDirectory("prism-test").toFile()

    private fun payload(mib: Int, seed: Int = 7) = Random(seed).nextBytes(mib * 1024 * 1024)
    private fun sha(b: ByteArray) = MessageDigest.getInstance("SHA-256").digest(b).joinToString("") { "%02x".format(it) }
    private fun sha(f: File) = sha(f.readBytes())
    private fun spec(url: String, name: String, conns: Int) =
        DownloadSpec(url, File(dir, "$name.part"), File(dir, "$name.ckpt"), conns, stallTimeoutMs = 30_000)

    private fun report(name: String, msg: String) = println("[PRISM-TEST] $name: $msg")

    @Test fun full16ConnectionsHashMatches() {
        val data = payload(16)
        TestServer(data, bytesPerSecondPerConnection = 4L * 1024 * 1024).use { srv ->
            val d = PrismDownload(client, spec(srv.url, "full", 16))
            val r = d.run()
            assertTrue("result=$r", r is DownloadResult.Completed)
            assertEquals(sha(data), sha(File(dir, "full.part")))
            assertTrue("parallel connections used: " + srv.maxSeen.get(), srv.maxSeen.get() >= 8)
            report("full16", "Completed, sha256=" + sha(data) + " match=true, server max concurrent=" + srv.maxSeen.get() + ", splits=" + d.totalSplits + ", ms=" + (r as DownloadResult.Completed).millis)
            assertEquals("test payload.bin", r.info.fileName)
        }
    }

    @Test fun multiConnectionSpeedup() {
        val data = payload(4)
        TestServer(data, bytesPerSecondPerConnection = 1024L * 1024).use { srv ->
            val t1 = System.currentTimeMillis()
            val r1 = PrismDownload(client, spec(srv.url, "one", 1)).run()
            val ms1 = System.currentTimeMillis() - t1
            val t16 = System.currentTimeMillis()
            val r16 = PrismDownload(client, spec(srv.url, "sixteen", 16)).run()
            val ms16 = System.currentTimeMillis() - t16
            assertTrue(r1 is DownloadResult.Completed && r16 is DownloadResult.Completed)
            assertEquals(sha(data), sha(File(dir, "one.part")))
            assertEquals(sha(data), sha(File(dir, "sixteen.part")))
            val speedup = ms1.toDouble() / ms16
            report("speedup", "1 conn=" + ms1 + "ms, 16 conn=" + ms16 + "ms, speedup=" + "%.1f".format(speedup) + "x (server throttles 1 MiB/s per connection, 4 MiB payload)")
            assertTrue("speedup $speedup", speedup >= 4.0)
        }
    }

    @Test fun pauseAndResumeHashMatches() {
        val data = payload(8)
        TestServer(data, bytesPerSecondPerConnection = 1024L * 1024).use { srv ->
            val sp = spec(srv.url, "pause", 8)
            lateinit var d: PrismDownload
            d = PrismDownload(client, sp, object : DownloadListener {
                override fun onProgress(progress: Progress) {
                    if (progress.downloaded > data.size * 0.4) d.pause()
                }
            })
            val r1 = d.run()
            assertTrue("r1=$r1", r1 is DownloadResult.Paused)
            assertTrue(sp.checkpoint.exists())
            val sentBefore = srv.bytesSent.get()
            val cp = Checkpoint.load(sp.checkpoint)!!
            val saved = cp.segments.sumOf { it.pos - it.start }
            val d2 = PrismDownload(client, sp)
            val r2 = d2.run()
            assertTrue("r2=$r2", r2 is DownloadResult.Completed)
            assertEquals(sha(data), sha(sp.target))
            assertTrue(!sp.checkpoint.exists())
            report("pause/resume", "paused with " + saved + " of " + data.size + " bytes durable in checkpoint (" + cp.segments.size + " segments); resume fetched " + d2.receivedBytes + " bytes; sha256 match=true")
            assertTrue("resume re-downloaded too much: " + d2.receivedBytes, d2.receivedBytes <= data.size - saved + 4L * 1024 * 1024)
            assertTrue(sentBefore > 0)
        }
    }

    @Test fun serverConnectionLimit503() {
        val data = payload(8)
        TestServer(data, bytesPerSecondPerConnection = 4L * 1024 * 1024, maxConcurrent = 4).use { srv ->
            val sp = spec(srv.url, "limit", 16)
            val r = PrismDownload(client, sp).run()
            assertTrue("r=$r", r is DownloadResult.Completed)
            assertEquals(sha(data), sha(sp.target))
            report("503-limit", "Completed despite " + srv.rejected.get() + " x 503 responses (limit 4); sha256 match=true")
        }
    }

    @Test fun randomDropsRecovered() {
        val data = payload(8)
        TestServer(data, bytesPerSecondPerConnection = 8L * 1024 * 1024, dropProbability = 0.35).use { srv ->
            val sp = spec(srv.url, "drops", 16)
            val r = PrismDownload(client, sp).run()
            assertTrue("r=$r", r is DownloadResult.Completed)
            assertEquals(sha(data), sha(sp.target))
            report("random-drops", "Completed with 35% of responses cut mid-stream (" + srv.requests.get() + " requests); sha256 match=true")
        }
    }

    @Test fun noRangeServerSingleStream() {
        val data = payload(3)
        TestServer(data, supportsRanges = false).use { srv ->
            val sp = spec(srv.url, "norange", 16)
            val r = PrismDownload(client, sp).run()
            assertTrue("r=$r", r is DownloadResult.Completed)
            assertEquals(sha(data), sha(sp.target))
            assertEquals(1, srv.maxSeen.get())
            report("no-range", "fell back to single stream; sha256 match=true")
        }
    }

    @Test fun chunkedUnknownLength() {
        val data = payload(2)
        TestServer(data, supportsRanges = false, chunked = true).use { srv ->
            val sp = spec(srv.url, "chunked", 16)
            val r = PrismDownload(client, sp).run()
            assertTrue("r=$r", r is DownloadResult.Completed)
            assertEquals(sha(data), sha(sp.target))
            report("unknown-length", "chunked stream without Content-Length; sha256 match=true")
        }
    }

    @Test fun changedFileRestartsInsteadOfCorrupting() {
        val data = payload(8)
        TestServer(data, bytesPerSecondPerConnection = 1024L * 1024).use { srv ->
            val sp = spec(srv.url, "etag", 8)
            lateinit var d: PrismDownload
            d = PrismDownload(client, sp, object : DownloadListener {
                override fun onProgress(progress: Progress) { if (progress.downloaded > data.size * 0.3) d.pause() }
            })
            assertTrue(d.run() is DownloadResult.Paused)
            val newData = payload(8, seed = 99)
            srv.payload = newData
            srv.etag = "\"v2\""
            assertTrue(PrismDownload(client, sp).run() is DownloadResult.Completed)
            assertEquals(sha(newData), sha(sp.target))
            report("etag-change", "server file changed while paused -> restarted cleanly; sha256 matches new file")
        }
    }

    @Test fun cancelDeletesFiles() {
        val data = payload(8)
        TestServer(data, bytesPerSecondPerConnection = 512L * 1024).use { srv ->
            val sp = spec(srv.url, "cancel", 4)
            lateinit var d: PrismDownload
            d = PrismDownload(client, sp, object : DownloadListener {
                override fun onProgress(progress: Progress) { if (progress.downloaded > 0) d.cancel() }
            })
            assertTrue(d.run() is DownloadResult.Cancelled)
            assertTrue(!sp.target.exists() && !sp.checkpoint.exists())
        }
    }
}
