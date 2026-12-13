package com.goeh8080.prism.android

import android.content.Context
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import java.io.File
import java.util.concurrent.Executors

/** Single source of truth for the download list, persisted atomically as JSON. */
object DownloadStore {
    private val _items = MutableStateFlow<List<DownloadItem>>(emptyList())
    val items: StateFlow<List<DownloadItem>> = _items
    private lateinit var file: File
    private val io = Executors.newSingleThreadExecutor()
    lateinit var appContext: Context
        private set

    fun init(context: Context) {
        appContext = context.applicationContext
        file = File(context.filesDir, "downloads.json")
        val loaded = runCatching { if (file.exists()) DownloadItem.listFromJson(file.readText()) else emptyList() }.getOrDefault(emptyList())
        _items.value = loaded
    }

    fun stagingFile(id: String) = File(appContext.filesDir, "staging/$id.part")
    fun checkpointFile(id: String) = File(appContext.filesDir, "checkpoints/$id.ckpt")

    fun get(id: String) = _items.value.firstOrNull { it.id == id }

    @Synchronized
    fun add(item: DownloadItem) {
        _items.value = listOf(item) + _items.value
        persist()
    }

    @Synchronized
    fun update(id: String, persistNow: Boolean = false, f: (DownloadItem) -> DownloadItem) {
        _items.value = _items.value.map { if (it.id == id) f(it) else it }
        if (persistNow) persist()
    }

    @Synchronized
    fun remove(id: String) {
        _items.value = _items.value.filterNot { it.id == id }
        stagingFile(id).delete()
        checkpointFile(id).delete()
        persist()
    }

    fun persist() {
        val snapshot = DownloadItem.listToJson(_items.value)
        io.execute {
            runCatching {
                val tmp = File(file.parentFile, file.name + ".tmp")
                tmp.writeText(snapshot)
                if (!tmp.renameTo(file)) { file.delete(); tmp.renameTo(file) }
            }
        }
    }
}
