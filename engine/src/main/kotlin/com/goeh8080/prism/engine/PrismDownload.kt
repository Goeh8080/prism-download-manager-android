package com.goeh8080.prism.engine

import okhttp3.Call
import okhttp3.ConnectionPool
import okhttp3.OkHttpClient
import okhttp3.Protocol
import okhttp3.Request
import okhttp3.Response
import java.io.IOException
import java.io.RandomAccessFile
import java.nio.ByteBuffer
import java.nio.channels.FileChannel
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.LinkedBlockingQueue
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger
import kotlin.math.max
import kotlin.math.min

object PrismEngine {
    const val USER_AGENT = "Prism-Android/1.0 (+https://github.com/Goeh8080/prism-download-manager-android)"

    /**
     * HTTP/1.1 only: OkHttp would multiplex every HTTP/2 request to one host over a single TCP
     * connection, which defeats the whole point of parallel connections.
     */
    fun newClient(): OkHttpClient = OkHttpClient.Builder()
        .protocols(listOf(Protocol.HTTP_1_1))
        .connectionPool(ConnectionPool(MAX_CONNECTIONS * 2, 5, TimeUnit.MINUTES))
        .connectTimeout(20, TimeUnit.SECONDS)
        .readTimeout(30, TimeUnit.SECONDS)
        .writeTimeout(30, TimeUnit.SECONDS)
        .followRedirects(true)
        .followSslRedirects(true)
        .retryOnConnectionFailure(true)
        .build()

    internal fun request(url: String, headers: Map<String, String>, range: String?): Request {
        val b = Request.Builder().url(url).get()
            .header("User-Agent", USER_AGENT)
            // Never let OkHttp transparently gunzip: byte ranges must map 1:1 to the file.
            .header("Accept-Encoding", "identity")
        for ((k, v) in headers) b.header(k, v)
        if (range != null) b.header("Range", range)
        return b.build()
    }

    class ProbeResult(val info: RemoteInfo, val response: Response?)

    /** Range probe: GET with Range bytes=0-; 206 means segmentable, 200 means single stream. */
    fun probe(client: OkHttpClient, url: String, headers: Map<String, String> = emptyMap(), onCall: (Call) -> Unit = {}): ProbeResult {
        val call = client.newCall(request(url, headers, "bytes=0-"))
        onCall(call)
        val resp = call.execute()
        val finalUrl = resp.request.url.toString()
        val ct = resp.header("Content-Type")
        val name = FileNames.detect(finalUrl, resp.header("Content-Disposition"), ct)
        val etag = resp.header("ETag")
        val lm = resp.header("Last-Modified")
        return when (resp.code) {
            206 -> {
                val cr = resp.header("Content-Range") ?: ""
                val total = cr.substringAfter('/', "").trim().toLongOrNull()
                val start = Regex("bytes\\s+(\\d+)-").find(cr)?.groupValues?.get(1)?.toLongOrNull()
                if (start != 0L) {
                    resp.close()
                    throw IOException("bad Content-Range in probe: " + cr)
                }
                ProbeResult(RemoteInfo(finalUrl, total, total != null, etag, lm, name, ct), resp)
            }
            200 -> {
                val len = resp.body?.contentLength() ?: -1
                ProbeResult(RemoteInfo(finalUrl, if (len >= 0) len else null, false, etag, lm, name, ct), resp)
            }
            416 -> {
                resp.close()
                ProbeResult(RemoteInfo(finalUrl, 0, false, etag, lm, name, ct), null)
            }
            else -> {
                resp.close()
                throw HttpStatusException(resp.code, "HTTP " + resp.code + " from server")
            }
        }
    }
}

/**
 * One download: a port of prism-engine's segmented engine (probe, dynamic work-stealing
 * segment table, racing of slow tails, positioned writes, connection-limit learning with
 * probe-up, equal-jitter backoff, crash-safe checkpoints).
 *
 * run() blocks the calling thread; pause()/cancel() may be called from any thread.
 */
class PrismDownload(
    private val client: OkHttpClient,
    private val spec: DownloadSpec,
    private val listener: DownloadListener? = null,
) {
    private val stopFlag = AtomicInteger(STOP_NONE)
    @Volatile private var workersStop = false
    private val calls = ConcurrentHashMap<Int, Call>()
    private val speed = SpeedMeter()
    private lateinit var table: SegmentTable
    private lateinit var channel: FileChannel
    private var raceAllowed = false

    /** Bytes received over the network during this run (for tests / stats). */
    val receivedBytes: Long get() = speed.totalBytes()
    @Volatile var maxActiveConnections = 0
        private set
    @Volatile var totalSplits = 0
        private set

    fun pause() {
        stopFlag.compareAndSet(STOP_NONE, STOP_PAUSE)
        cancelCalls()
    }

    fun cancel() {
        stopFlag.set(STOP_CANCEL)
        cancelCalls()
    }

    private fun cancelCalls() { for (c in calls.values) c.cancel() }

    private fun stopping() = workersStop || stopFlag.get() != STOP_NONE

    fun run(): DownloadResult {
        val started = System.currentTimeMillis()
        var raf: RandomAccessFile? = null
        try {
            val probe = probeWithRetry() ?: return finishStopped(null)
            val info = probe.info
            infoRef = info
            listener?.onInfo(info)
            spec.target.parentFile?.mkdirs()
            raf = RandomAccessFile(spec.target, "rw")
            channel = raf.channel
            val total = info.total
            val resumable = info.acceptsRanges && total != null && total > 0
            val cp = Checkpoint.load(spec.checkpoint)
            var initial: Response? = probe.response
            if (cp != null && resumable && cp.total == total && validatorsMatch(cp, info) && raf.length() == total) {
                table = SegmentTable.fromStates(cp.segments, spec.minSplit)
                initial?.close()
                initial = null
            } else {
                raf.setLength(0)
                if (total != null && total > 0) raf.setLength(total)
                table = SegmentTable.fresh(total, spec.minSplit, info.acceptsRanges)
            }
            raceAllowed = table.splittable
            if (total == 0L || table.allDone()) {
                initial?.close()
                return complete(raf, info, started)
            }
            val outcome = supervise(info, initial)
            return when {
                outcome == null && table.allDone() -> complete(raf, info, started)
                stopFlag.get() == STOP_CANCEL -> {
                    raf.close(); raf = null
                    spec.target.delete(); spec.checkpoint.delete()
                    DownloadResult.Cancelled
                }
                stopFlag.get() == STOP_PAUSE -> {
                    saveCheckpoint(info)
                    DownloadResult.Paused
                }
                else -> {
                    if (resumable) saveCheckpoint(info)
                    DownloadResult.Failed(outcome ?: "download failed", resumable)
                }
            }
        } catch (e: Exception) {
            return when (stopFlag.get()) {
                STOP_CANCEL -> { try { raf?.close() } catch (_: Exception) {}; raf = null; spec.target.delete(); spec.checkpoint.delete(); DownloadResult.Cancelled }
                STOP_PAUSE -> DownloadResult.Paused
                else -> DownloadResult.Failed(describe(e), spec.checkpoint.exists())
            }
        } finally {
            try { raf?.close() } catch (_: Exception) {}
        }
    }

    private fun finishStopped(raf: RandomAccessFile?): DownloadResult {
        raf?.close()
        return if (stopFlag.get() == STOP_CANCEL) {
            spec.target.delete(); spec.checkpoint.delete(); DownloadResult.Cancelled
        } else DownloadResult.Paused
    }

    private fun complete(raf: RandomAccessFile, info: RemoteInfo, started: Long): DownloadResult {
        channel.force(true)
        val size = raf.length()
        raf.close()
        spec.checkpoint.delete()
        emitProgress(info, 0.0, 0)
        return DownloadResult.Completed(size, System.currentTimeMillis() - started, info)
    }

    private fun validatorsMatch(cp: Checkpoint, info: RemoteInfo): Boolean {
        if (cp.etag != null && info.etag != null && cp.etag != info.etag) return false
        if (cp.lastModified != null && info.lastModified != null && cp.lastModified != info.lastModified) return false
        return true
    }

    private fun probeWithRetry(): PrismEngine.ProbeResult? {
        val backoff = Backoff()
        var attempts = 0
        while (true) {
            if (stopFlag.get() != STOP_NONE) return null
            try {
                return PrismEngine.probe(client, spec.url, spec.headers) { calls[PROBE_ID] = it }
            } catch (e: IOException) {
                if (stopFlag.get() != STOP_NONE) return null
                val retryable = e !is HttpStatusException || e.code == 408 || e.code == 429 || e.code >= 500
                if (!retryable || ++attempts >= 6) throw e
                sleepInterruptibly(backoff.nextDelayMs())
            } finally {
                calls.remove(PROBE_ID)
            }
        }
    }

    private fun sleepInterruptibly(ms: Long) {
        val until = System.currentTimeMillis() + ms
        while (System.currentTimeMillis() < until && stopFlag.get() == STOP_NONE) Thread.sleep(min(50L, ms))
    }

    private sealed class Exit {
        object NoWork : Exit()
        object Stopped : Exit()
        class Limited(val retryAfterMs: Long?) : Exit()
        class Failed(val message: String, val fatal: Boolean) : Exit()
    }

    /** Returns null on completion or stop, otherwise an error message. */
    private fun supervise(info: RemoteInfo, initial: Response?): String? {
        val exits = LinkedBlockingQueue<Pair<Int, Exit>>()
        val active = HashMap<Int, Thread>()
        var nextId = 0
        val requested = spec.connections.coerceIn(1, MAX_CONNECTIONS)
        val capBase = if (table.splittable) requested else 1
        var learned: Int? = null
        var probeBackoff = PROBE_UP_FIRST
        var probeUpAt = Long.MAX_VALUE
        val backoff = Backoff()
        var nextSpawnAt = 0L
        var lastError: String? = null
        var fatal: String? = null
        var lastDownloaded = table.downloaded()
        var lastProgressAt = System.currentTimeMillis()
        var lastEmit = 0L
        var lastCheckpoint = System.currentTimeMillis()
        var target = capBase

        fun spawn(first: Assignment?, resp: Response?) {
            val id = nextId++
            val t = Thread({
                val exit = try { worker(id, first, resp) } catch (e: Throwable) { Exit.Failed(describe(e), false) }
                exits.put(id to exit)
            }, "prism-worker-$id")
            t.isDaemon = true
            active[id] = t
            t.start()
        }

        if (initial != null) {
            val a = table.acquire(0, false)
            if (a != null && a.cursor == 0L) spawn(a, initial) else initial.close()
        }

        while (true) {
            val now = System.currentTimeMillis()
            if (stopFlag.get() != STOP_NONE) break
            if (table.allDone()) break
            if (fatal != null) break

            if (learned != null && now >= probeUpAt && learned < capBase) {
                learned += 1
                probeBackoff = min(probeBackoff * 2, PROBE_UP_MAX)
                probeUpAt = now + probeBackoff
            }
            target = min(capBase, learned ?: Int.MAX_VALUE).coerceAtLeast(1)
            while (active.size < target && now >= nextSpawnAt && table.canAssign(raceAllowed)) spawn(null, null)
            maxActiveConnections = max(maxActiveConnections, active.size)

            var ev = exits.poll(TICK_MS, TimeUnit.MILLISECONDS)
            while (ev != null) {
                val (id, exit) = ev
                active.remove(id)
                when (exit) {
                    is Exit.Limited -> {
                        learned = max(1, min(learned ?: Int.MAX_VALUE, active.size))
                        probeBackoff = if (exit.retryAfterMs != null) RATE_LIMITED_PROBE else PROBE_UP_FIRST
                        probeUpAt = System.currentTimeMillis() + probeBackoff
                        val d = exit.retryAfterMs ?: backoff.nextDelayMs()
                        nextSpawnAt = max(nextSpawnAt, System.currentTimeMillis() + d)
                        lastError = "server limited connections"
                    }
                    is Exit.Failed -> {
                        lastError = exit.message
                        if (exit.fatal) fatal = exit.message
                        nextSpawnAt = max(nextSpawnAt, System.currentTimeMillis() + backoff.nextDelayMs())
                    }
                    else -> {}
                }
                ev = exits.poll()
            }

            val t2 = System.currentTimeMillis()
            val dl = table.downloaded()
            if (dl > lastDownloaded) {
                lastDownloaded = dl
                lastProgressAt = t2
                backoff.reset()
            } else if (lastError != null && t2 - lastProgressAt > spec.stallTimeoutMs) {
                fatal = lastError
            }
            if (t2 - lastEmit >= TICK_MS) {
                lastEmit = t2
                emitProgress(info, speed.sample(t2), active.size, target)
            }
            if (info.acceptsRanges && t2 - lastCheckpoint >= CHECKPOINT_MS) {
                lastCheckpoint = t2
                try { saveCheckpoint(info) } catch (_: IOException) {}
            }
        }

        workersStop = true
        cancelCalls()
        for (t in active.values) t.join(5000)
        totalSplits = table.splits
        if (table.allDone()) return null
        if (stopFlag.get() != STOP_NONE) return null
        return fatal ?: lastError
    }

    private fun emitProgress(info: RemoteInfo, bps: Double, activeCount: Int, target: Int = activeCount) {
        val l = listener ?: return
        val dl = table.downloaded()
        val total = info.total
        val eta = if (total != null && bps > 1) ((total - dl) / bps).toLong() else null
        l.onProgress(Progress(dl, total, bps, eta, activeCount, target, table.views(), info.acceptsRanges, table.splits))
    }

    private fun saveCheckpoint(info: RemoteInfo) {
        val total = info.total ?: return
        if (!info.acceptsRanges) return
        channel.force(false)
        Checkpoint(spec.url, total, info.etag, info.lastModified, table.states()).save(spec.checkpoint)
    }

    private fun worker(id: Int, firstAssign: Assignment?, firstResp: Response?): Exit {
        var assign = firstAssign
        var pending = firstResp
        val buf = ByteArray(BUF_SIZE)
        try {
            while (true) {
                if (stopping()) return Exit.Stopped
                val a = assign ?: table.acquire(id, raceAllowed) ?: return Exit.NoWork
                assign = null
                var cursor = a.cursor
                try {
                    val resp = pending ?: run {
                        val end = table.endOf(a.seg)
                        val range = if (end == UNKNOWN_END) (if (cursor > 0) "bytes=$cursor-" else null) else "bytes=$cursor-" + (end - 1)
                        val call = client.newCall(PrismEngine.request(info().finalUrl, spec.headers, range))
                        calls[id] = call
                        if (stopping()) call.cancel()
                        call.execute()
                    }
                    pending = null
                    resp.use { r ->
                        val code = r.code
                        if (code == 429 || code == 503) {
                            table.release(a.seg, id)
                            return Exit.Limited(retryAfter(r))
                        }
                        if (code !in 200..299) {
                            table.release(a.seg, id)
                            val fatal = code in 400..499 && code != 408 && code != 425 && code != 416
                            return Exit.Failed("HTTP $code from server", fatal)
                        }
                        if (code == 200 && cursor > 0) {
                            if (!table.splittable && !a.race) {
                                table.rewind(a.seg)
                                cursor = 0
                            } else {
                                table.release(a.seg, id)
                                return Exit.Failed("server stopped honouring byte ranges", true)
                            }
                        }
                        if (code == 206) {
                            val cr = r.header("Content-Range") ?: ""
                            val start = Regex("bytes\\s+(\\d+)-").find(cr)?.groupValues?.get(1)?.toLongOrNull()
                            if (start != cursor) {
                                table.release(a.seg, id)
                                return Exit.Failed("unexpected Content-Range: " + cr, false)
                            }
                        }
                        val input = r.body!!.byteStream()
                        while (true) {
                            if (stopping()) {
                                table.release(a.seg, id)
                                return Exit.Stopped
                            }
                            val n = input.read(buf)
                            if (n < 0) {
                                if (table.isUnknown(a.seg)) {
                                    table.finishUnknown(a.seg, cursor)
                                    return Exit.NoWork
                                }
                                if (cursor >= table.endOf(a.seg)) break
                                throw IOException("connection closed early at byte $cursor")
                            }
                            if (n == 0) continue
                            val allowed = table.reserve(a.seg, id, cursor, n)
                            if (allowed <= 0) break
                            writeFully(buf, allowed, cursor)
                            cursor += allowed
                            speed.add(allowed)
                            val finished = table.commit(a.seg, cursor)
                            if (finished || allowed < n) break
                        }
                    }
                    table.release(a.seg, id)
                } catch (e: IOException) {
                    table.release(a.seg, id)
                    pending?.close()
                    pending = null
                    if (stopping()) return Exit.Stopped
                    return Exit.Failed(describe(e), false)
                } finally {
                    calls.remove(id)
                }
            }
        } finally {
            pending?.close()
        }
    }

    @Volatile private var infoRef: RemoteInfo? = null
    private fun info(): RemoteInfo = infoRef!!

    private fun writeFully(buf: ByteArray, len: Int, pos: Long) {
        val bb = ByteBuffer.wrap(buf, 0, len)
        var p = pos
        while (bb.hasRemaining()) p += channel.write(bb, p)
    }

    private fun retryAfter(r: Response): Long? {
        val v = r.header("Retry-After")?.trim() ?: return null
        val s = v.toLongOrNull() ?: return null
        return min(s, 60L) * 1000
    }

    private fun describe(e: Throwable): String = when (e) {
        is java.net.UnknownHostException -> "No internet / unknown host: " + (e.message ?: "")
        is java.net.SocketTimeoutException -> "Connection timed out"
        is javax.net.ssl.SSLException -> "Secure connection failed: " + (e.message ?: "")
        else -> e.message ?: e.javaClass.simpleName
    }

    companion object {
        private const val STOP_NONE = 0
        private const val STOP_PAUSE = 1
        private const val STOP_CANCEL = 2
        private const val PROBE_ID = -1
        private const val BUF_SIZE = 64 * 1024
        private const val TICK_MS = 250L
        private const val CHECKPOINT_MS = 2000L
        private const val PROBE_UP_FIRST = 20_000L
        private const val RATE_LIMITED_PROBE = 300_000L
        private const val PROBE_UP_MAX = 300_000L
    }
}
