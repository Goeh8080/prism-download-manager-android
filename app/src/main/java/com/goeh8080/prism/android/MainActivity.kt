package com.goeh8080.prism.android

import android.Manifest
import android.content.ActivityNotFoundException
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.widget.Toast
import androidx.activity.ComponentActivity
import androidx.activity.SystemBarStyle
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.outlined.InsertDriveFile
import androidx.compose.material.icons.filled.Add
import androidx.compose.material.icons.outlined.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.input.nestedscroll.nestedScroll
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalClipboardManager
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.core.content.ContextCompat
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.goeh8080.prism.android.ui.Mono
import com.goeh8080.prism.android.ui.PrismTheme
import com.goeh8080.prism.android.ui.PrismTeal
import com.goeh8080.prism.android.ui.PrismViolet
import com.goeh8080.prism.engine.FileNames
import com.goeh8080.prism.engine.MAX_CONNECTIONS
import com.goeh8080.prism.engine.SegmentView
import java.util.UUID

const val SPEED_TEST_URL = "https://proof.ovh.net/files/100Mb.dat"

class MainActivity : ComponentActivity() {
    private val sharedUrl = mutableStateOf<String?>(null)

    override fun onCreate(savedInstanceState: Bundle?) {
        enableEdgeToEdge(
            statusBarStyle = SystemBarStyle.auto(android.graphics.Color.TRANSPARENT, android.graphics.Color.TRANSPARENT),
            navigationBarStyle = SystemBarStyle.auto(android.graphics.Color.TRANSPARENT, android.graphics.Color.TRANSPARENT),
        )
        super.onCreate(savedInstanceState)
        sharedUrl.value = extractUrl(intent)
        val prefs = getSharedPreferences("prism", Context.MODE_PRIVATE)
        setContent {
            val systemDark = androidx.compose.foundation.isSystemInDarkTheme()
            var dark by remember { mutableStateOf(if (prefs.contains("dark")) prefs.getBoolean("dark", true) else systemDark) }
            PrismTheme(dark) {
                PrismScreen(
                    dark = dark,
                    onToggleTheme = { dark = !dark; prefs.edit().putBoolean("dark", dark).apply() },
                    sharedUrl = sharedUrl,
                )
            }
        }
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        extractUrl(intent)?.let { sharedUrl.value = it }
    }

    private fun extractUrl(intent: Intent?): String? {
        intent ?: return null
        return when (intent.action) {
            Intent.ACTION_SEND -> findUrl(intent.getStringExtra(Intent.EXTRA_TEXT))
            Intent.ACTION_VIEW -> intent.dataString?.takeIf { it.startsWith("http://") || it.startsWith("https://") }
            else -> null
        }
    }
}

fun findUrl(text: String?): String? = text?.let { Regex("https?://[^\\s<>\"]+").find(it)?.value?.trimEnd('.', ',', ')', ']') }

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun PrismScreen(dark: Boolean, onToggleTheme: () -> Unit, sharedUrl: MutableState<String?>) {
    val context = LocalContext.current
    val items by DownloadStore.items.collectAsStateWithLifecycle()
    val prefs = remember { context.getSharedPreferences("prism", Context.MODE_PRIVATE) }
    var defaultConns by remember { mutableIntStateOf(prefs.getInt("conns", 16)) }
    var showAdd by remember { mutableStateOf(false) }
    var addPrefill by remember { mutableStateOf("") }
    var showSettings by remember { mutableStateOf(false) }
    var showSpeedTest by remember { mutableStateOf(false) }
    var confirmDelete by remember { mutableStateOf<DownloadItem?>(null) }

    val notifLauncher = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) {}
    val storageLauncher = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) {}
    LaunchedEffect(Unit) {
        if (Build.VERSION.SDK_INT >= 33 && ContextCompat.checkSelfPermission(context, Manifest.permission.POST_NOTIFICATIONS) != PackageManager.PERMISSION_GRANTED) {
            notifLauncher.launch(Manifest.permission.POST_NOTIFICATIONS)
        }
    }
    LaunchedEffect(sharedUrl.value) {
        sharedUrl.value?.let { addPrefill = it; showAdd = true; sharedUrl.value = null }
    }

    fun startNew(url: String, name: String?, conns: Int, speedTest: Boolean = false) {
        if (Build.VERSION.SDK_INT < 29 && !speedTest && ContextCompat.checkSelfPermission(context, Manifest.permission.WRITE_EXTERNAL_STORAGE) != PackageManager.PERMISSION_GRANTED) {
            storageLauncher.launch(Manifest.permission.WRITE_EXTERNAL_STORAGE)
        }
        val id = UUID.randomUUID().toString()
        val guessed = if (speedTest) "Speed test" else (name?.takeIf { it.isNotBlank() }?.let { FileNames.sanitize(it) } ?: FileNames.detect(url, null, null))
        DownloadStore.add(DownloadItem(id, url, guessed, conns, Status.QUEUED, speedTest = speedTest, userNamed = !name.isNullOrBlank()))
        DownloadService.send(context, DownloadService.ACTION_START, id)
    }

    val active = items.filter { it.isActive }
    val totalSpeed = active.sumOf { it.speed }
    val scroll = TopAppBarDefaults.pinnedScrollBehavior()

    Scaffold(
        modifier = Modifier.fillMaxSize().nestedScroll(scroll.nestedScrollConnection),
        topBar = {
            TopAppBar(
                scrollBehavior = scroll,
                title = {
                    Column {
                        Text("Prism", style = MaterialTheme.typography.titleLarge, maxLines = 1)
                        Text(
                            if (active.isEmpty()) "Multi-connection downloader" else active.size.toString() + " active \u00b7 " + Format.speed(totalSpeed),
                            style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant, maxLines = 1, overflow = TextOverflow.Ellipsis,
                        )
                    }
                },
                actions = {
                    IconButton(onClick = { showSpeedTest = true }) { Icon(Icons.Outlined.Speed, "Speed test") }
                    IconButton(onClick = onToggleTheme) { Icon(if (dark) Icons.Outlined.LightMode else Icons.Outlined.DarkMode, "Toggle theme") }
                    IconButton(onClick = { showSettings = true }) { Icon(Icons.Outlined.Tune, "Settings") }
                },
                colors = TopAppBarDefaults.topAppBarColors(
                    containerColor = MaterialTheme.colorScheme.background,
                    scrolledContainerColor = MaterialTheme.colorScheme.surfaceContainer,
                ),
            )
        },
        floatingActionButton = {
            ExtendedFloatingActionButton(
                onClick = { addPrefill = ""; showAdd = true },
                icon = { Icon(Icons.Filled.Add, null) },
                text = { Text("Add download") },
                containerColor = MaterialTheme.colorScheme.primary,
                contentColor = MaterialTheme.colorScheme.onPrimary,
            )
        },
    ) { inner ->
        if (items.isEmpty()) {
            EmptyState(Modifier.padding(inner).fillMaxSize(), onAdd = { addPrefill = ""; showAdd = true }, onSpeedTest = { showSpeedTest = true })
        } else {
            LazyColumn(
                modifier = Modifier.fillMaxSize(),
                contentPadding = PaddingValues(
                    start = 16.dp, end = 16.dp,
                    top = inner.calculateTopPadding() + 8.dp,
                    bottom = inner.calculateBottomPadding() + 96.dp,
                ),
                verticalArrangement = Arrangement.spacedBy(12.dp),
            ) {
                items(items, key = { it.id }) { item ->
                    DownloadCard(item, onDelete = { confirmDelete = item }, onRetry = {
                        DownloadService.send(context, DownloadService.ACTION_START, item.id)
                    })
                }
            }
        }
    }

    if (showAdd) AddDownloadDialog(addPrefill, defaultConns, onDismiss = { showAdd = false }) { url, name, conns ->
        showAdd = false
        startNew(url, name, conns)
    }
    if (showSpeedTest) SpeedTestDialog(defaultConns, onDismiss = { showSpeedTest = false }) { url, conns ->
        showSpeedTest = false
        startNew(url, null, conns, speedTest = true)
    }
    if (showSettings) SettingsDialog(defaultConns, onDismiss = { showSettings = false }) {
        defaultConns = it; prefs.edit().putInt("conns", it).apply(); showSettings = false
    }
    confirmDelete?.let { item ->
        AlertDialog(
            onDismissRequest = { confirmDelete = null },
            title = { Text("Remove from list?") },
            text = { Text(if (item.status == Status.COMPLETED && !item.speedTest) "The saved file stays in Downloads/Prism." else "Partial data will be deleted.") },
            confirmButton = {
                TextButton(onClick = {
                    if (item.isActive) DownloadService.send(context, DownloadService.ACTION_CANCEL, item.id)
                    DownloadStore.remove(item.id); confirmDelete = null
                }) { Text("Remove") }
            },
            dismissButton = { TextButton(onClick = { confirmDelete = null }) { Text("Keep") } },
        )
    }
}


@Composable
fun EmptyState(modifier: Modifier, onAdd: () -> Unit, onSpeedTest: () -> Unit) {
    Column(
        modifier.verticalScroll(rememberScrollState()).padding(horizontal = 32.dp, vertical = 24.dp),
        horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.Center,
    ) {
        Canvas(Modifier.size(96.dp)) {
            val p = androidx.compose.ui.graphics.Path().apply {
                moveTo(size.width / 2, size.height * 0.1f); lineTo(size.width * 0.95f, size.height * 0.88f); lineTo(size.width * 0.05f, size.height * 0.88f); close()
            }
            drawPath(p, androidx.compose.ui.graphics.Brush.linearGradient(listOf(PrismViolet, PrismTeal)))
        }
        Spacer(Modifier.height(20.dp))
        Text("Fast downloads, up to 32 connections", style = MaterialTheme.typography.titleMedium, textAlign = androidx.compose.ui.text.style.TextAlign.Center)
        Spacer(Modifier.height(8.dp))
        Text(
            "Paste a link, or share one from Chrome to Prism. Files are saved to Downloads/Prism.",
            style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant,
            textAlign = androidx.compose.ui.text.style.TextAlign.Center,
        )
        Spacer(Modifier.height(24.dp))
        Button(onClick = onAdd, modifier = Modifier.fillMaxWidth().heightIn(min = 52.dp)) {
            Icon(Icons.Outlined.Link, null); Spacer(Modifier.width(8.dp)); Text("Paste a link")
        }
        Spacer(Modifier.height(12.dp))
        OutlinedButton(onClick = onSpeedTest, modifier = Modifier.fillMaxWidth().heightIn(min = 52.dp)) {
            Icon(Icons.Outlined.Speed, null); Spacer(Modifier.width(8.dp)); Text("Run a speed test")
        }
    }
}

@Composable
fun StatusBadge(item: DownloadItem) {
    val cs = MaterialTheme.colorScheme
    val (label, bg, fg) = when (item.status) {
        Status.QUEUED -> Triple("Queued", cs.surfaceVariant, cs.onSurfaceVariant)
        Status.CONNECTING -> Triple("Connecting", cs.primaryContainer, cs.onPrimaryContainer)
        Status.DOWNLOADING -> Triple("Downloading", cs.primaryContainer, cs.onPrimaryContainer)
        Status.SAVING -> Triple("Saving", cs.primaryContainer, cs.onPrimaryContainer)
        Status.PAUSED -> Triple("Paused", cs.surfaceVariant, cs.onSurfaceVariant)
        Status.COMPLETED -> Triple(if (item.speedTest) "Test done" else "Completed", cs.secondaryContainer, cs.onSecondaryContainer)
        Status.FAILED -> Triple("Failed", cs.errorContainer, cs.onErrorContainer)
        Status.CANCELLED -> Triple("Cancelled", cs.surfaceVariant, cs.onSurfaceVariant)
    }
    Surface(color = bg, contentColor = fg, shape = RoundedCornerShape(50)) {
        Text(label, style = MaterialTheme.typography.labelMedium, maxLines = 1, modifier = Modifier.padding(horizontal = 10.dp, vertical = 4.dp))
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
fun DownloadCard(item: DownloadItem, onDelete: () -> Unit, onRetry: () -> Unit) {
    val context = LocalContext.current
    val cs = MaterialTheme.colorScheme
    Card(
        modifier = Modifier.fillMaxWidth(),
        shape = RoundedCornerShape(20.dp),
        colors = CardDefaults.cardColors(containerColor = cs.surfaceContainer),
        border = androidx.compose.foundation.BorderStroke(1.dp, cs.outlineVariant),
    ) {
        Column(Modifier.padding(16.dp)) {
            Row(verticalAlignment = Alignment.Top) {
                Box(Modifier.size(40.dp).background(cs.primaryContainer, RoundedCornerShape(12.dp)), contentAlignment = Alignment.Center) {
                    Icon(if (item.speedTest) Icons.Outlined.Speed else Icons.AutoMirrored.Outlined.InsertDriveFile, null, tint = cs.onPrimaryContainer)
                }
                Spacer(Modifier.width(12.dp))
                Column(Modifier.weight(1f)) {
                    Text(item.fileName, style = MaterialTheme.typography.titleMedium, maxLines = 2, overflow = TextOverflow.Ellipsis)
                    Spacer(Modifier.height(2.dp))
                    Text(Uri.parse(item.url).host ?: item.url, style = MaterialTheme.typography.bodySmall, color = cs.onSurfaceVariant, maxLines = 1, overflow = TextOverflow.Ellipsis)
                }
                Spacer(Modifier.width(8.dp))
                StatusBadge(item)
            }
            Spacer(Modifier.height(14.dp))

            val frac = item.fraction
            if (item.status == Status.DOWNLOADING && item.segments.size > 1 && item.total != null) {
                SegmentBar(item.segments, item.total)
            } else if (item.status == Status.CONNECTING || item.status == Status.SAVING || (item.isActive && frac == null)) {
                LinearProgressIndicator(Modifier.fillMaxWidth().height(8.dp), strokeCap = androidx.compose.ui.graphics.StrokeCap.Round)
            } else {
                LinearProgressIndicator(
                    progress = { frac ?: 0f }, modifier = Modifier.fillMaxWidth().height(8.dp),
                    color = if (item.status == Status.COMPLETED) cs.secondary else cs.primary, trackColor = cs.surfaceVariant,
                    strokeCap = androidx.compose.ui.graphics.StrokeCap.Round, gapSize = 0.dp, drawStopIndicator = {},
                )
            }
            Spacer(Modifier.height(10.dp))

            Row(verticalAlignment = Alignment.CenterVertically) {
                val sizeText = when {
                    item.total != null && item.status != Status.COMPLETED -> Format.bytes(item.downloaded) + " / " + Format.bytes(item.total) + (frac?.let { " \u00b7 " + (it * 100).toInt() + "%" } ?: "")
                    item.total != null -> Format.bytes(item.total)
                    else -> Format.bytes(item.downloaded)
                }
                Text(sizeText, style = MaterialTheme.typography.bodyMedium.merge(Mono), modifier = Modifier.weight(1f), maxLines = 1, overflow = TextOverflow.Ellipsis)
                if (item.status == Status.DOWNLOADING) {
                    Text(Format.speed(item.speed), style = MaterialTheme.typography.bodyMedium.merge(Mono), fontWeight = FontWeight.SemiBold, color = cs.primary, maxLines = 1)
                } else if (item.status == Status.COMPLETED && item.avgSpeed != null) {
                    Text("avg " + Format.speed(item.avgSpeed), style = MaterialTheme.typography.bodyMedium.merge(Mono), color = cs.secondary, maxLines = 1)
                }
            }
            if (item.status == Status.DOWNLOADING) {
                Spacer(Modifier.height(4.dp))
                Text(
                    listOfNotNull(item.etaSeconds?.let { Format.eta(it) + " left" }, item.activeConnections.toString() + "/" + item.connectionTarget + " connections",
                        if (!item.resumable) "no resume support" else null).joinToString(" \u00b7 "),
                    style = MaterialTheme.typography.bodySmall, color = cs.onSurfaceVariant, maxLines = 2,
                )
            }
            if (item.speedTest && item.status == Status.COMPLETED && item.avgSpeed != null) {
                Spacer(Modifier.height(6.dp))
                Text("Average " + String.format(java.util.Locale.US, "%.1f Mbit/s", item.avgSpeed * 8 / 1_000_000) + " with " + item.connections + " connections",
                    style = MaterialTheme.typography.bodyMedium, color = cs.secondary)
            }
            item.error?.takeIf { item.status == Status.FAILED }?.let {
                Spacer(Modifier.height(6.dp))
                Text(it, style = MaterialTheme.typography.bodySmall, color = cs.error, maxLines = 3, overflow = TextOverflow.Ellipsis)
            }

            Spacer(Modifier.height(12.dp))
            FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalArrangement = Arrangement.spacedBy(8.dp), modifier = Modifier.fillMaxWidth()) {
                val btnMod = Modifier.heightIn(min = 48.dp)
                when (item.status) {
                    Status.QUEUED, Status.CONNECTING, Status.DOWNLOADING -> {
                        FilledTonalButton(onClick = { DownloadService.send(context, DownloadService.ACTION_PAUSE, item.id) }, modifier = btnMod) {
                            Icon(Icons.Outlined.Pause, null, Modifier.size(18.dp)); Spacer(Modifier.width(6.dp)); Text("Pause")
                        }
                        OutlinedButton(onClick = { DownloadService.send(context, DownloadService.ACTION_CANCEL, item.id) }, modifier = btnMod) {
                            Icon(Icons.Outlined.Close, null, Modifier.size(18.dp)); Spacer(Modifier.width(6.dp)); Text("Cancel")
                        }
                    }
                    Status.PAUSED, Status.FAILED, Status.CANCELLED -> {
                        FilledTonalButton(onClick = onRetry, modifier = btnMod) {
                            Icon(if (item.status == Status.PAUSED) Icons.Outlined.PlayArrow else Icons.Outlined.Refresh, null, Modifier.size(18.dp))
                            Spacer(Modifier.width(6.dp)); Text(if (item.status == Status.PAUSED) "Resume" else "Retry")
                        }
                        OutlinedButton(onClick = onDelete, modifier = btnMod) {
                            Icon(Icons.Outlined.Delete, null, Modifier.size(18.dp)); Spacer(Modifier.width(6.dp)); Text("Remove")
                        }
                    }
                    Status.COMPLETED -> {
                        if (!item.speedTest && item.savedUri != null) {
                            FilledTonalButton(onClick = { openFile(context, item) }, modifier = btnMod) {
                                Icon(Icons.Outlined.FolderOpen, null, Modifier.size(18.dp)); Spacer(Modifier.width(6.dp)); Text("Open")
                            }
                            OutlinedButton(onClick = { shareFile(context, item) }, modifier = btnMod) {
                                Icon(Icons.Outlined.Share, null, Modifier.size(18.dp)); Spacer(Modifier.width(6.dp)); Text("Share")
                            }
                        }
                        if (item.speedTest) {
                            FilledTonalButton(onClick = { DownloadStore.update(item.id, true) { it.copy(status = Status.PAUSED, downloaded = 0, avgSpeed = null) }; onRetry() }, modifier = btnMod) {
                                Icon(Icons.Outlined.Refresh, null, Modifier.size(18.dp)); Spacer(Modifier.width(6.dp)); Text("Run again")
                            }
                        }
                        IconButton(onClick = onDelete, modifier = Modifier.size(48.dp)) { Icon(Icons.Outlined.Delete, "Remove") }
                    }
                    Status.SAVING -> {}
                }
            }
        }
    }
}

@Composable
fun SegmentBar(segments: List<SegmentView>, total: Long) {
    val cs = MaterialTheme.colorScheme
    val track = cs.surfaceVariant
    val done = cs.primary
    val activeHead = cs.secondary
    Canvas(Modifier.fillMaxWidth().height(10.dp)) {
        val w = size.width
        val h = size.height
        drawRoundRect(track, size = Size(w, h), cornerRadius = CornerRadius(h / 2, h / 2))
        for (s in segments) {
            if (total <= 0) continue
            val x0 = s.start.toFloat() / total * w
            val x1 = s.pos.toFloat() / total * w
            if (x1 > x0) drawRect(done, topLeft = Offset(x0, 0f), size = Size(x1 - x0, h))
            if (s.active && s.pos < s.end) drawRect(activeHead, topLeft = Offset((x1 - 2f).coerceAtLeast(0f), 0f), size = Size(3f, h))
        }
    }
}

fun openFile(context: Context, item: DownloadItem) {
    val uri = Uri.parse(item.savedUri ?: return)
    val i = Intent(Intent.ACTION_VIEW).setDataAndType(uri, item.mimeType ?: "*/*").addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
    try { context.startActivity(Intent.createChooser(i, item.fileName)) } catch (e: ActivityNotFoundException) {
        Toast.makeText(context, "No app can open this file type", Toast.LENGTH_SHORT).show()
    }
}

fun shareFile(context: Context, item: DownloadItem) {
    val uri = Uri.parse(item.savedUri ?: return)
    val i = Intent(Intent.ACTION_SEND).setType(item.mimeType ?: "*/*").putExtra(Intent.EXTRA_STREAM, uri).addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
    context.startActivity(Intent.createChooser(i, "Share " + item.fileName))
}

@Composable
fun ConnectionPicker(value: Int, onChange: (Int) -> Unit) {
    Column {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Text("Connections", style = MaterialTheme.typography.labelLarge, modifier = Modifier.weight(1f))
            Text(value.toString(), style = MaterialTheme.typography.titleMedium.merge(Mono), color = MaterialTheme.colorScheme.primary)
        }
        Slider(value = value.toFloat(), onValueChange = { onChange(it.toInt().coerceIn(1, MAX_CONNECTIONS)) }, valueRange = 1f..MAX_CONNECTIONS.toFloat(), steps = MAX_CONNECTIONS - 2)
        Text("More connections = faster on throttled servers. 8\u201316 suits most sites.", style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
    }
}

@Composable
fun AddDownloadDialog(prefill: String, defaultConns: Int, onDismiss: () -> Unit, onStart: (String, String?, Int) -> Unit) {
    val clipboard = LocalClipboardManager.current
    var url by remember { mutableStateOf(prefill) }
    var name by remember { mutableStateOf("") }
    var conns by remember { mutableIntStateOf(defaultConns) }
    val valid = url.trim().let { (it.startsWith("http://") || it.startsWith("https://")) && it.length > 10 }
    val detected = remember(url) { if (valid) FileNames.detect(url.trim(), null, null) else "" }
    AlertDialog(
        onDismissRequest = onDismiss,
        modifier = Modifier.imePadding(),
        title = { Text("New download") },
        text = {
            Column(Modifier.verticalScroll(rememberScrollState())) {
                OutlinedTextField(
                    value = url, onValueChange = { url = it }, label = { Text("Link (http / https)") },
                    singleLine = true, modifier = Modifier.fillMaxWidth(),
                    keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Uri, imeAction = ImeAction.Next),
                    trailingIcon = {
                        IconButton(onClick = { findUrl(clipboard.getText()?.text)?.let { url = it } }) { Icon(Icons.Outlined.ContentPaste, "Paste") }
                    },
                    isError = url.isNotBlank() && !valid,
                )
                Spacer(Modifier.height(12.dp))
                OutlinedTextField(
                    value = name, onValueChange = { name = it }, label = { Text("File name (optional)") },
                    placeholder = { Text(detected.ifEmpty { "Auto-detected from server" }, maxLines = 1, overflow = TextOverflow.Ellipsis) },
                    singleLine = true, modifier = Modifier.fillMaxWidth(),
                    keyboardOptions = KeyboardOptions(imeAction = ImeAction.Done),
                )
                Spacer(Modifier.height(16.dp))
                ConnectionPicker(conns) { conns = it }
            }
        },
        confirmButton = {
            Button(enabled = valid, onClick = { onStart(url.trim(), name.trim().ifBlank { null }, conns) }, modifier = Modifier.heightIn(min = 48.dp)) { Text("Start") }
        },
        dismissButton = { TextButton(onClick = onDismiss, modifier = Modifier.heightIn(min = 48.dp)) { Text("Cancel") } },
    )
}

@Composable
fun SpeedTestDialog(defaultConns: Int, onDismiss: () -> Unit, onStart: (String, Int) -> Unit) {
    var custom by remember { mutableStateOf("") }
    var conns by remember { mutableIntStateOf(defaultConns) }
    AlertDialog(
        onDismissRequest = onDismiss,
        modifier = Modifier.imePadding(),
        title = { Text("Speed test") },
        text = {
            Column(Modifier.verticalScroll(rememberScrollState())) {
                Text("Downloads a 100 MB test file (OVH) and shows the average speed. Nothing is saved.", style = MaterialTheme.typography.bodyMedium)
                Spacer(Modifier.height(12.dp))
                OutlinedTextField(value = custom, onValueChange = { custom = it }, label = { Text("Own test link (optional)") }, singleLine = true,
                    modifier = Modifier.fillMaxWidth(), keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Uri, imeAction = ImeAction.Done))
                Spacer(Modifier.height(16.dp))
                ConnectionPicker(conns) { conns = it }
            }
        },
        confirmButton = {
            Button(onClick = { onStart(findUrl(custom) ?: SPEED_TEST_URL, conns) }, modifier = Modifier.heightIn(min = 48.dp)) { Text("Run test") }
        },
        dismissButton = { TextButton(onClick = onDismiss, modifier = Modifier.heightIn(min = 48.dp)) { Text("Close") } },
    )
}

@Composable
fun SettingsDialog(current: Int, onDismiss: () -> Unit, onSave: (Int) -> Unit) {
    var conns by remember { mutableIntStateOf(current) }
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text("Settings") },
        text = {
            Column(Modifier.verticalScroll(rememberScrollState())) {
                Text("Default for new downloads", style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
                Spacer(Modifier.height(8.dp))
                ConnectionPicker(conns) { conns = it }
                Spacer(Modifier.height(16.dp))
                Text("Saved to: Downloads/Prism\nEngine: Prism dynamic segmentation (port of FortoGraphy/prism-download-manager)\nVersion " + BuildConfig.VERSION_NAME,
                    style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
            }
        },
        confirmButton = { Button(onClick = { onSave(conns) }, modifier = Modifier.heightIn(min = 48.dp)) { Text("Save") } },
        dismissButton = { TextButton(onClick = onDismiss, modifier = Modifier.heightIn(min = 48.dp)) { Text("Cancel") } },
    )
}
