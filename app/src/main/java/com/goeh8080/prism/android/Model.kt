package com.goeh8080.prism.android

import com.goeh8080.prism.engine.SegmentView
import org.json.JSONArray
import org.json.JSONObject

enum class Status { QUEUED, CONNECTING, DOWNLOADING, PAUSED, SAVING, COMPLETED, FAILED, CANCELLED }

data class DownloadItem(
    val id: String,
    val url: String,
    val fileName: String,
    val connections: Int,
    val status: Status,
    val downloaded: Long = 0,
    val total: Long? = null,
    val speed: Double = 0.0,
    val etaSeconds: Long? = null,
    val activeConnections: Int = 0,
    val connectionTarget: Int = 0,
    val segments: List<SegmentView> = emptyList(),
    val resumable: Boolean = true,
    val error: String? = null,
    val createdAt: Long = System.currentTimeMillis(),
    val finishedAt: Long? = null,
    val avgSpeed: Double? = null,
    val savedUri: String? = null,
    val mimeType: String? = null,
    val speedTest: Boolean = false,
    val userNamed: Boolean = false,
) {
    val isActive get() = status == Status.QUEUED || status == Status.CONNECTING || status == Status.DOWNLOADING || status == Status.SAVING
    val fraction: Float? get() = total?.let { if (it > 0) (downloaded.toFloat() / it).coerceIn(0f, 1f) else 1f }

    fun toJson(): JSONObject = JSONObject()
        .put("id", id).put("url", url).put("fileName", fileName).put("connections", connections)
        .put("status", status.name).put("downloaded", downloaded).put("total", total ?: -1L)
        .put("resumable", resumable).put("error", error).put("createdAt", createdAt)
        .put("finishedAt", finishedAt ?: -1L).put("avgSpeed", avgSpeed ?: -1.0)
        .put("savedUri", savedUri).put("mimeType", mimeType).put("speedTest", speedTest).put("userNamed", userNamed)

    companion object {
        fun fromJson(o: JSONObject): DownloadItem {
            var st = Status.valueOf(o.optString("status", "PAUSED"))
            // The process died while it was running: show it as paused, resumable from its checkpoint.
            if (st == Status.QUEUED || st == Status.CONNECTING || st == Status.DOWNLOADING || st == Status.SAVING) st = Status.PAUSED
            return DownloadItem(
                id = o.getString("id"), url = o.getString("url"), fileName = o.getString("fileName"),
                connections = o.optInt("connections", 16), status = st,
                downloaded = o.optLong("downloaded"), total = o.optLong("total", -1).takeIf { it >= 0 },
                resumable = o.optBoolean("resumable", true), error = o.optString("error").takeIf { it.isNotEmpty() && it != "null" },
                createdAt = o.optLong("createdAt"), finishedAt = o.optLong("finishedAt", -1).takeIf { it >= 0 },
                avgSpeed = o.optDouble("avgSpeed", -1.0).takeIf { it >= 0 },
                savedUri = o.optString("savedUri").takeIf { it.isNotEmpty() && it != "null" },
                mimeType = o.optString("mimeType").takeIf { it.isNotEmpty() && it != "null" },
                speedTest = o.optBoolean("speedTest"), userNamed = o.optBoolean("userNamed"),
            )
        }

        fun listToJson(items: List<DownloadItem>): String = JSONArray().apply { items.forEach { put(it.toJson()) } }.toString()
        fun listFromJson(s: String): List<DownloadItem> {
            val a = JSONArray(s)
            return (0 until a.length()).mapNotNull { runCatching { fromJson(a.getJSONObject(it)) }.getOrNull() }
        }
    }
}
