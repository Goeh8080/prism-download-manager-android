package com.goeh8080.prism.engine

import java.io.File

data class DownloadSpec(
    val url: String,
    /** Staging file receiving positioned writes. */
    val target: File,
    /** Crash-safe resume metadata. */
    val checkpoint: File,
    /** Parallel connections (1..32). */
    val connections: Int = 16,
    /** Minimum split size; a segment is split only if at least 2 * minSplit remains. */
    val minSplit: Long = 512L * 1024,
    val headers: Map<String, String> = emptyMap(),
    /** Give up when no byte arrived for this long while errors keep happening. */
    val stallTimeoutMs: Long = 90_000,
)

data class RemoteInfo(
    val finalUrl: String,
    val total: Long?,
    val acceptsRanges: Boolean,
    val etag: String?,
    val lastModified: String?,
    val fileName: String,
    val contentType: String?,
)

data class Progress(
    val downloaded: Long,
    val total: Long?,
    val bytesPerSecond: Double,
    val etaSeconds: Long?,
    val activeConnections: Int,
    val connectionTarget: Int,
    val segments: List<SegmentView>,
    val resumable: Boolean,
    val splits: Int,
)

sealed class DownloadResult {
    data class Completed(val bytes: Long, val millis: Long, val info: RemoteInfo) : DownloadResult()
    object Paused : DownloadResult()
    object Cancelled : DownloadResult()
    data class Failed(val message: String, val resumable: Boolean) : DownloadResult()
}

interface DownloadListener {
    fun onInfo(info: RemoteInfo) {}
    fun onProgress(progress: Progress) {}
}

class HttpStatusException(val code: Int, message: String) : java.io.IOException(message)

const val MAX_CONNECTIONS = 32
