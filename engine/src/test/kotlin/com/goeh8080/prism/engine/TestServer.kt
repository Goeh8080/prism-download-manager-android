package com.goeh8080.prism.engine

import com.sun.net.httpserver.HttpServer
import java.net.InetSocketAddress
import java.util.concurrent.Executors
import java.util.concurrent.atomic.AtomicInteger
import java.util.concurrent.atomic.AtomicLong
import kotlin.random.Random

/** Local HTTP server: Range support, per-connection throttling, connection limit (503), random drops. */
class TestServer(
    @Volatile var payload: ByteArray,
    @Volatile var etag: String = "\"v1\"",
    val supportsRanges: Boolean = true,
    val bytesPerSecondPerConnection: Long = 0,
    val maxConcurrent: Int = 0,
    val dropProbability: Double = 0.0,
    val chunked: Boolean = false,
) : AutoCloseable {
    val active = AtomicInteger(0)
    val maxSeen = AtomicInteger(0)
    val bytesSent = AtomicLong(0)
    val rejected = AtomicInteger(0)
    val requests = AtomicInteger(0)
    private val server = HttpServer.create(InetSocketAddress("127.0.0.1", 0), 128)
    val url: String get() = "http://127.0.0.1:" + server.address.port + "/files/test%20payload.bin"

    init {
        server.executor = Executors.newCachedThreadPool()
        server.createContext("/") { ex ->
            requests.incrementAndGet()
            val now = active.incrementAndGet()
            maxSeen.accumulateAndGet(now) { a, b -> maxOf(a, b) }
            try {
                if (maxConcurrent > 0 && now > maxConcurrent) {
                    rejected.incrementAndGet()
                    ex.sendResponseHeaders(503, -1)
                    return@createContext
                }
                val data = payload
                val size = data.size.toLong()
                var start = 0L
                var end = size - 1
                var code = 200
                val range = ex.requestHeaders.getFirst("Range")
                if (supportsRanges && range != null) {
                    val m = Regex("bytes=(\\d+)-(\\d*)").find(range)!!
                    start = m.groupValues[1].toLong()
                    if (m.groupValues[2].isNotEmpty()) end = minOf(end, m.groupValues[2].toLong())
                    if (start >= size) {
                        ex.responseHeaders.add("Content-Range", "bytes */" + size)
                        ex.sendResponseHeaders(416, -1)
                        return@createContext
                    }
                    code = 206
                    ex.responseHeaders.add("Content-Range", "bytes " + start + "-" + end + "/" + size)
                }
                if (supportsRanges) ex.responseHeaders.add("Accept-Ranges", "bytes")
                ex.responseHeaders.add("ETag", etag)
                ex.responseHeaders.add("Content-Type", "application/octet-stream")
                val len = end - start + 1
                ex.sendResponseHeaders(code, if (chunked) 0 else len)
                val cut = if (dropProbability > 0 && Random.nextDouble() < dropProbability) start + Random.nextLong(len) else Long.MAX_VALUE
                val out = ex.responseBody
                var p = start
                val t0 = System.nanoTime()
                var sent = 0L
                while (p <= end) {
                    val n = minOf(16 * 1024L, end - p + 1, if (cut > p) cut - p else 0L).toInt()
                    if (n <= 0) { ex.close(); return@createContext }
                    out.write(data, p.toInt(), n)
                    p += n; sent += n
                    bytesSent.addAndGet(n.toLong())
                    if (bytesPerSecondPerConnection > 0) {
                        val due = sent * 1_000_000_000L / bytesPerSecondPerConnection
                        val el = System.nanoTime() - t0
                        if (due > el) Thread.sleep((due - el) / 1_000_000, ((due - el) % 1_000_000).toInt())
                    }
                }
                out.close()
            } catch (e: Exception) {
                try { ex.close() } catch (_: Exception) {}
            } finally {
                active.decrementAndGet()
            }
        }
        server.start()
    }

    override fun close() { server.stop(0) }
}
