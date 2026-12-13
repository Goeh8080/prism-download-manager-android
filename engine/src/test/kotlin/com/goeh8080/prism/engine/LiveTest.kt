package com.goeh8080.prism.engine

import org.junit.Assume.assumeTrue
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File
import java.nio.file.Files

/** Real-internet check, only with PRISM_LIVE=1. */
class LiveTest {
    @Test fun realServer() {
        assumeTrue(System.getenv("PRISM_LIVE") == "1")
        val url = System.getenv("PRISM_LIVE_URL") ?: "https://proof.ovh.net/files/10Mb.dat"
        val dir = Files.createTempDirectory("live").toFile()
        val client = PrismEngine.newClient()
        for (c in listOf(1, 16)) {
            val d = PrismDownload(client, DownloadSpec(url, File(dir, "f$c"), File(dir, "c$c"), c))
            val r = d.run()
            assertTrue("$r", r is DownloadResult.Completed)
            r as DownloadResult.Completed
            println("[PRISM-LIVE] connections=" + c + " bytes=" + r.bytes + " ms=" + r.millis + " MB/s=" + "%.1f".format(r.bytes / 1048576.0 / (r.millis / 1000.0)) + " maxActive=" + d.maxActiveConnections)
        }
        assertTrue(File(dir, "f1").readBytes().contentEquals(File(dir, "f16").readBytes()))
        println("[PRISM-LIVE] 1-conn and 16-conn files identical")
    }
}
