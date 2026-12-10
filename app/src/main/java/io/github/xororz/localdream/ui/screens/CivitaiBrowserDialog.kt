package io.github.xororz.localdream.ui.screens

import android.app.DownloadManager
import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.os.Environment
import android.widget.Toast
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.foundation.lazy.grid.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.ArrowBack
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.CloudDownload
import androidx.compose.material.icons.filled.Download
import androidx.compose.material.icons.filled.Search
import androidx.compose.material.icons.filled.Settings
import androidx.compose.material.icons.filled.Star
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.FilterChip
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.RadioButton
import androidx.compose.material3.Surface
import androidx.compose.material3.Tab
import androidx.compose.material3.TabRow
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.text.input.VisualTransformation
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import androidx.core.content.FileProvider
import coil.compose.AsyncImage
import io.github.xororz.localdream.service.CivitaiClient
import io.github.xororz.localdream.service.CivitaiDownload
import io.github.xororz.localdream.service.CivitaiDownloadStatus
import io.github.xororz.localdream.service.CivitaiDownloads
import io.github.xororz.localdream.service.CivitaiFavorites
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.File

/**
 * Civitai browser: the Android counterpart of TurnipDream's online model
 * library. It intentionally only requests SFW results and drops every item
 * marked nsfw, so no adult cover can reach the grid.
 */
@Composable
fun CivitaiBrowserDialog(
    onDismiss: () -> Unit,
    onDownloadEnqueued: () -> Unit = {},
) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val focus = LocalFocusManager.current
    var query by remember { mutableStateOf("") }
    var submitted by remember { mutableStateOf("") }
    var type by remember { mutableStateOf("LORA") }
    var baseFilter by remember { mutableStateOf<String?>(null) }
    var sort by remember { mutableStateOf("Most Downloaded") }
    var favoritesOnly by remember { mutableStateOf(false) }
    var items by remember { mutableStateOf<List<CivitaiClient.CivitaiModel>>(emptyList()) }
    var nextCursor by remember { mutableStateOf<String?>(null) }
    var loading by remember { mutableStateOf(false) }
    var loadingMore by remember { mutableStateOf(false) }
    var error by remember { mutableStateOf<String?>(null) }
    var refresh by remember { mutableIntStateOf(0) }
    var versionPicker by remember { mutableStateOf<CivitaiClient.CivitaiModel?>(null) }
    var sortMenu by remember { mutableStateOf(false) }
    var favoriteTick by remember { mutableIntStateOf(0) }
    var showSettings by remember { mutableStateOf(false) }
    var showDownloads by remember { mutableStateOf(false) }
    val favorites = remember(favoriteTick, items) { CivitaiFavorites.list(context) }
    val favoriteIds = favorites.map { it.id }.toSet()

    LaunchedEffect(submitted, type, baseFilter, sort, favoritesOnly, refresh) {
        if (favoritesOnly) {
            items = CivitaiFavorites.list(context)
            loading = false
            error = null
            nextCursor = null
            return@LaunchedEffect
        }
        loading = true
        error = null
        val result = withContext(Dispatchers.IO) {
            runCatching {
                CivitaiClient.search(
                    context = context,
                    query = submitted,
                    type = type,
                    baseModel = baseFilter,
                    sort = sort,
                )
            }
        }
        result.onSuccess {
            items = it.items
            nextCursor = it.nextCursor
            loading = false
        }.onFailure {
            items = emptyList()
            nextCursor = null
            loading = false
            error = "加载失败：${it.message ?: "网络不可达"}\n可在设置里换 Civitai 镜像地址。"
        }
    }

    fun loadMore() {
        val cursor = nextCursor ?: return
        if (loadingMore || loading) return
        loadingMore = true
        scope.launch {
            runCatching {
                withContext(Dispatchers.IO) {
                    CivitaiClient.search(
                        context = context,
                        query = submitted,
                        type = type,
                        baseModel = baseFilter,
                        sort = sort,
                        cursor = cursor,
                    )
                }
            }.onSuccess {
                items = items + it.items
                nextCursor = it.nextCursor
            }.onFailure {
                error = "加载更多失败：${it.message ?: "网络不可达"}"
            }
            loadingMore = false
        }
    }

    Dialog(
        onDismissRequest = onDismiss,
        properties = DialogProperties(usePlatformDefaultWidth = false),
    ) {
        Surface(
            modifier = Modifier
                .fillMaxSize()
                .statusBarsPadding(),
            color = MaterialTheme.colorScheme.background,
        ) {
            Column(Modifier.fillMaxSize()) {
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(horizontal = 8.dp, vertical = 6.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    IconButton(onClick = onDismiss) {
                        Icon(Icons.Default.ArrowBack, contentDescription = "返回")
                    }
                    Column(Modifier.weight(1f)) {
                        Text("Civitai 模型库", style = MaterialTheme.typography.titleMedium)
                        Text(
                            "LoRA / 检查点 · 仅显示 SFW 内容",
                            style = MaterialTheme.typography.labelSmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                    }
                    IconButton(onClick = { showDownloads = true }) {
                        Icon(Icons.Default.Download, contentDescription = "下载管理")
                    }
                    IconButton(onClick = { showSettings = true }) {
                        Icon(Icons.Default.Settings, contentDescription = "Civitai 设置")
                    }
                    IconButton(onClick = { refresh++ }) {
                        Icon(Icons.Default.CloudDownload, contentDescription = "刷新")
                    }
                }

                OutlinedTextField(
                    value = query,
                    onValueChange = { query = it },
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(horizontal = 12.dp),
                    placeholder = { Text("搜索 LoRA / 检查点") },
                    leadingIcon = { Icon(Icons.Default.Search, null) },
                    trailingIcon = {
                        Row {
                            if (query.isNotEmpty()) {
                                IconButton(onClick = { query = ""; submitted = "" }) {
                                    Icon(Icons.Default.Close, "清空")
                                }
                            }
                            IconButton(onClick = {
                                submitted = query.trim()
                                refresh++
                                focus.clearFocus()
                            }) {
                                Icon(Icons.Default.Search, "搜索")
                            }
                        }
                    },
                    singleLine = true,
                    keyboardOptions = androidx.compose.foundation.text.KeyboardOptions(
                        keyboardType = KeyboardType.Text,
                        imeAction = androidx.compose.ui.text.input.ImeAction.Search,
                    ),
                    keyboardActions = androidx.compose.foundation.text.KeyboardActions(
                        onSearch = {
                            submitted = query.trim()
                            refresh++
                            focus.clearFocus()
                        },
                    ),
                )

                TabRow(selectedTabIndex = if (type == "LORA") 0 else 1) {
                    Tab(
                        selected = type == "LORA",
                        onClick = { type = "LORA"; favoritesOnly = false },
                        text = { Text("LoRA") },
                    )
                    Tab(
                        selected = type == "Checkpoint",
                        onClick = { type = "Checkpoint"; favoritesOnly = false },
                        text = { Text("检查点") },
                    )
                }

                LazyRow(
                    contentPadding = PaddingValues(horizontal = 12.dp, vertical = 8.dp),
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    item {
                        FilterChip(
                            selected = favoritesOnly,
                            onClick = { favoritesOnly = !favoritesOnly },
                            label = { Text("收藏夹 ${favorites.size}") },
                        )
                    }
                    if (!favoritesOnly) {
                        val filters = listOf(
                            null to "全部",
                            "Anima" to "Anima",
                            "SDXL 1.0" to "SDXL",
                            "Illustrious" to "Illustrious",
                            "Pony" to "Pony",
                        )
                        filters.forEach { (value, label) ->
                            item {
                                FilterChip(
                                    selected = baseFilter == value,
                                    onClick = { baseFilter = value },
                                    label = { Text(label) },
                                )
                            }
                        }
                    }
                }

                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(horizontal = 12.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Box {
                        TextButton(onClick = { sortMenu = true }) {
                            Text("排序：${sortLabel(sort)}")
                        }
                        DropdownMenu(expanded = sortMenu, onDismissRequest = { sortMenu = false }) {
                            listOf("Most Downloaded", "Highest Rated", "Newest").forEach { s ->
                                DropdownMenuItem(
                                    text = { Text(sortLabel(s)) },
                                    onClick = {
                                        sort = s
                                        sortMenu = false
                                    },
                                )
                            }
                        }
                    }
                    Spacer(Modifier.weight(1f))
                    Text(
                        if (loading) "搜索中…" else "${items.size} 个结果",
                        style = MaterialTheme.typography.labelSmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }

                if (loading) {
                    LinearProgressIndicator(Modifier.fillMaxWidth())
                }

                error?.let {
                    Text(
                        text = it,
                        modifier = Modifier.padding(16.dp),
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.error,
                    )
                }

                if (!loading && items.isEmpty() && error == null) {
                    Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
                        Text(
                            if (favoritesOnly) "收藏夹还是空的，点卡片右上角星标收藏。" else "没有找到结果，换个关键词或筛选。",
                            style = MaterialTheme.typography.bodyMedium,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                    }
                } else {
                    LazyVerticalGrid(
                        columns = GridCells.Fixed(2),
                        modifier = Modifier.fillMaxSize(),
                        contentPadding = PaddingValues(12.dp),
                        verticalArrangement = Arrangement.spacedBy(10.dp),
                        horizontalArrangement = Arrangement.spacedBy(10.dp),
                    ) {
                        items(items, key = { it.id }) { model ->
                            CivitaiModelCard(
                                context = context,
                                model = model,
                                favorite = model.id in favoriteIds,
                                onFavorite = {
                                    CivitaiFavorites.toggle(context, model)
                                    favoriteTick++
                                    if (favoritesOnly) {
                                        items = CivitaiFavorites.list(context)
                                    }
                                },
                                onDownload = { versionPicker = model },
                            )
                        }
                        if (nextCursor != null && !favoritesOnly) {
                            item(span = { androidx.compose.foundation.lazy.grid.GridItemSpan(2) }) {
                                FilledTonalButton(
                                    onClick = { loadMore() },
                                    modifier = Modifier.fillMaxWidth(),
                                    enabled = !loadingMore,
                                ) {
                                    Text(if (loadingMore) "加载中…" else "加载更多")
                                }
                            }
                        }
                    }
                }
            }
        }
    }

    if (showSettings) {
        AlertDialog(
            onDismissRequest = { showSettings = false },
            title = { Text("Civitai 在线模型设置") },
            text = {
                Column(
                    modifier = Modifier
                        .fillMaxWidth()
                        .verticalScroll(rememberScrollState()),
                ) {
                    CivitaiSettingsCard()
                }
            },
            confirmButton = {
                TextButton(onClick = {
                    refresh++
                    showSettings = false
                }) { Text("完成") }
            },
        )
    }

    if (showDownloads) {
        CivitaiDownloadsDialog(
            onDismiss = { showDownloads = false },
            onChanged = {},
        )
    }

    versionPicker?.let { model ->
        VersionPickerDialog(
            model = model,
            onDismiss = { versionPicker = null },
            onPick = { version ->
                val record = enqueueCivitaiDownload(context, model, version)
                versionPicker = null
                if (record != null) {
                    Toast.makeText(
                        context,
                        "已交给系统下载：Download/${record.subdir}/",
                        Toast.LENGTH_LONG,
                    ).show()
                    onDownloadEnqueued()
                } else {
                    Toast.makeText(context, "下载失败：无法创建下载任务", Toast.LENGTH_LONG).show()
                }
            },
        )
    }
}

@Composable
private fun CivitaiModelCard(
    context: Context,
    model: CivitaiClient.CivitaiModel,
    favorite: Boolean,
    onFavorite: () -> Unit,
    onDownload: () -> Unit,
) {
    Card(
        colors = CardDefaults.cardColors(
            containerColor = MaterialTheme.colorScheme.surfaceContainer,
        ),
        shape = RoundedCornerShape(14.dp),
    ) {
        Box {
            val cover = CivitaiClient.coverUrl(context, model.coverUrl)
            if (cover.isNotBlank()) {
                AsyncImage(
                    model = cover,
                    contentDescription = model.name,
                    modifier = Modifier
                        .fillMaxWidth()
                        .height(150.dp)
                        .clip(RoundedCornerShape(topStart = 14.dp, topEnd = 14.dp)),
                    contentScale = ContentScale.Crop,
                )
            } else {
                Box(
                    modifier = Modifier
                        .fillMaxWidth()
                        .height(150.dp)
                        .background(
                            Brush.linearGradient(
                                listOf(Color(0xFF1B2B4A), Color(0xFF2A1840)),
                            ),
                        ),
                    contentAlignment = Alignment.Center,
                ) {
                    Text(model.displayType, color = Color.White.copy(alpha = .7f))
                }
            }
            IconButton(
                onClick = onFavorite,
                modifier = Modifier.align(Alignment.TopEnd),
            ) {
                Icon(
                    Icons.Default.Star,
                    contentDescription = "收藏",
                    tint = if (favorite) Color(0xFFFFC83D) else Color.White.copy(alpha = .85f),
                )
            }
        }
        Column(Modifier.padding(9.dp)) {
            Text(
                model.name,
                maxLines = 2,
                overflow = TextOverflow.Ellipsis,
                style = MaterialTheme.typography.labelLarge,
                fontWeight = FontWeight.SemiBold,
            )
            Spacer(Modifier.height(3.dp))
            Text(
                "${model.displayType} · ${model.versions.firstOrNull()?.baseModel.orEmpty()}",
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
                style = MaterialTheme.typography.labelSmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
            Spacer(Modifier.height(2.dp))
            Text(
                "↓ ${compact(model.downloads)} · ★ ${compact(model.thumbsUp)}",
                style = MaterialTheme.typography.labelSmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
            Spacer(Modifier.height(7.dp))
            FilledTonalButton(
                onClick = onDownload,
                modifier = Modifier.fillMaxWidth(),
                contentPadding = PaddingValues(vertical = 0.dp),
            ) {
                Icon(Icons.Default.CloudDownload, null, Modifier.size(16.dp))
                Spacer(Modifier.width(4.dp))
                Text("下载", fontSize = 12.sp)
            }
        }
    }
}

@Composable
private fun VersionPickerDialog(
    model: CivitaiClient.CivitaiModel,
    onDismiss: () -> Unit,
    onPick: (CivitaiClient.CivitaiVersion) -> Unit,
) {
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(model.name) },
        text = {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .verticalScroll(rememberScrollState()),
            ) {
                model.versions.forEachIndexed { index, v ->
                    if (index > 0) HorizontalDivider(Modifier.padding(vertical = 6.dp))
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .clickable { onPick(v) }
                            .padding(vertical = 6.dp),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Column(Modifier.weight(1f)) {
                            Text(
                                v.name.ifBlank { "版本 ${v.id}" },
                                style = MaterialTheme.typography.bodyMedium,
                            )
                            Text(
                                "${v.baseModel} · ${v.sizeText()} · ${v.files.firstOrNull()?.name.orEmpty()}",
                                style = MaterialTheme.typography.labelSmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                                maxLines = 2,
                                overflow = TextOverflow.Ellipsis,
                            )
                        }
                        FilledTonalButton(onClick = { onPick(v) }) { Text("下载") }
                    }
                }
            }
        },
        confirmButton = {},
        dismissButton = {
            TextButton(onClick = onDismiss) { Text("取消") }
        },
    )
}

private fun sortLabel(value: String): String = when (value) {
    "Highest Rated" -> "评分最高"
    "Newest" -> "最新"
    else -> "下载最多"
}

private fun compact(value: Long): String = when {
    value >= 1_000_000 -> "%.1fM".format(value / 1_000_000f)
    value >= 1_000 -> "%.1fK".format(value / 1_000f)
    else -> value.toString()
}

private fun civitaiSubdir(context: Context, model: CivitaiClient.CivitaiModel): String =
    if (model.type.equals("LORA", ignoreCase = true)) {
        CivitaiClient.loraDir(context)
    } else {
        "LocalDream/models"
    }

/**
 * Enqueue through Android's DownloadManager so multi-GB checkpoints survive
 * the dialog closing and show a normal system notification. Files land in
 * Download/<chosen dir>, matching the path shown in the UI and in TurnipDream.
 */
private fun enqueueCivitaiDownload(
    context: Context,
    model: CivitaiClient.CivitaiModel,
    version: CivitaiClient.CivitaiVersion,
): CivitaiDownload? = runCatching {
    val dm = context.getSystemService(Context.DOWNLOAD_SERVICE) as DownloadManager
    val rawName = version.files.firstOrNull()?.name
        ?.takeIf { it.isNotBlank() }
        ?: ("${model.name}-${version.id}.safetensors")
    val name = rawName.replace(Regex("[\\\\/:*?\"<>|]"), "_")
    val subdir = civitaiSubdir(context, model)
    val url = CivitaiClient.downloadUrl(context, version.id)
    val request = DownloadManager.Request(Uri.parse(url))
        .setTitle(model.name)
        .setDescription("${model.displayType} · ${version.baseModel} · ${version.sizeText()}")
        .setNotificationVisibility(DownloadManager.Request.VISIBILITY_VISIBLE_NOTIFY_COMPLETED)
        .setDestinationInExternalPublicDir(
            Environment.DIRECTORY_DOWNLOADS,
            "$subdir/$name",
        )
        .setAllowedOverMetered(true)
        .setAllowedOverRoaming(false)
    // Security: DownloadManager follows the same rule as search. Only the
    // official civitai.com host may receive the personal API key; Xget /
    // civitai.work / user proxies must never see it.
    if (url.startsWith("https://civitai.com/") || url.startsWith("https://www.civitai.com/")) {
        CivitaiClient.apiKey(context).takeIf { it.isNotBlank() }?.let {
            request.addRequestHeader("Authorization", "Bearer $it")
        }
    }
    val id = dm.enqueue(request)
    if (id <= 0L) return@runCatching null
    val record = CivitaiDownload(
        id = id,
        title = model.name,
        fileName = name,
        subdir = subdir,
        url = url,
        mime = "application/octet-stream",
        totalBytes = (version.files.firstOrNull()?.sizeKb ?: 0.0).toLong() * 1024L,
        addedAt = System.currentTimeMillis(),
    )
    CivitaiDownloads.add(context, record)
    record
}.getOrNull()

/**
 * Download ledger: progress, cancel and "open" for files that DownloadManager
 * completed. The dialog is intentionally explicit about the final path, so a
 * user who wants to use the LoRA in another local engine can find it without
 * guessing whether it went to Download/LocalDream or the app sandbox.
 */
@Composable
private fun CivitaiDownloadsDialog(
    onDismiss: () -> Unit,
    onChanged: () -> Unit,
) {
    val context = LocalContext.current
    var records by remember { mutableStateOf(CivitaiDownloads.list(context)) }
    var statuses by remember { mutableStateOf<Map<Long, CivitaiDownloadStatus>>(emptyMap()) }

    LaunchedEffect(records) {
        while (true) {
            statuses = records.mapNotNull { r ->
                CivitaiDownloads.status(context, r.id)?.let { r.id to it }
            }.toMap()
            delay(1000)
        }
    }

    AlertDialog(
        onDismissRequest = onDismiss,
        title = {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text("下载管理", modifier = Modifier.weight(1f))
                TextButton(onClick = {
                    val done = statuses.filterValues { it.success || it.failed }.keys
                    CivitaiDownloads.clearFinished(context, done)
                    records = CivitaiDownloads.list(context)
                    statuses = statuses - done
                    onChanged()
                }) { Text("清除已完成") }
            }
        },
        text = {
            if (records.isEmpty()) {
                Text("还没有 Civitai 下载任务。", style = MaterialTheme.typography.bodyMedium)
            } else {
                Column(
                    modifier = Modifier
                        .fillMaxWidth()
                        .heightIn(max = 520.dp)
                        .verticalScroll(rememberScrollState()),
                ) {
                    records.forEach { record ->
                        val status = statuses[record.id]
                        val downloaded = status?.downloaded ?: 0L
                        val total = status?.total?.takeIf { it > 0 } ?: record.totalBytes
                        val progress = if (total > 0) (downloaded.toFloat() / total).coerceIn(0f, 1f) else 0f
                        Column(Modifier.fillMaxWidth().padding(vertical = 8.dp)) {
                            Text(record.title, style = MaterialTheme.typography.titleSmall, maxLines = 1, overflow = TextOverflow.Ellipsis)
                            Text(
                                "${record.fileName} · ${record.subdir}",
                                style = MaterialTheme.typography.labelSmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                                maxLines = 2,
                                overflow = TextOverflow.Ellipsis,
                            )
                            Spacer(Modifier.height(4.dp))
                            if (status == null) {
                                Text("任务已丢失，可重新下载", style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.error)
                            } else {
                                LinearProgressIndicator(
                                    progress = { if (status.success) 1f else progress },
                                    modifier = Modifier.fillMaxWidth(),
                                )
                                Text(
                                    when {
                                        status.success -> "已完成 · ${formatDownloadBytes(total)}"
                                        status.failed -> "失败（${status.reason}）"
                                        status.running -> "${formatDownloadBytes(downloaded)} / ${formatDownloadBytes(total)} · ${(progress * 100).toInt()}%"
                                        else -> "等待中"
                                    },
                                    style = MaterialTheme.typography.labelSmall,
                                    color = if (status.failed) MaterialTheme.colorScheme.error else MaterialTheme.colorScheme.onSurfaceVariant,
                                )
                                Row(horizontalArrangement = Arrangement.spacedBy(4.dp)) {
                                    if (status.running) {
                                        TextButton(onClick = {
                                            val dm = context.getSystemService(Context.DOWNLOAD_SERVICE) as DownloadManager
                                            dm.remove(record.id)
                                            CivitaiDownloads.remove(context, record.id)
                                            records = CivitaiDownloads.list(context)
                                            statuses = statuses - record.id
                                            onChanged()
                                        }) { Text("取消") }
                                    }
                                    if (status.success) {
                                        TextButton(onClick = { openCivitaiDownload(context, record) }) { Text("打开") }
                                        TextButton(onClick = { copyCivitaiPath(context, record) }) { Text("复制路径") }
                                        TextButton(onClick = {
                                            CivitaiDownloads.remove(context, record.id)
                                            records = CivitaiDownloads.list(context)
                                            statuses = statuses - record.id
                                            onChanged()
                                        }) { Text("移除记录") }
                                    }
                                    if (status.failed) {
                                        TextButton(onClick = {
                                            CivitaiDownloads.remove(context, record.id)
                                            records = CivitaiDownloads.list(context)
                                            statuses = statuses - record.id
                                            onChanged()
                                        }) { Text("移除") }
                                    }
                                }
                            }
                            HorizontalDivider(Modifier.padding(top = 6.dp))
                        }
                    }
                }
            }
        },
        confirmButton = { TextButton(onClick = onDismiss) { Text("关闭") } },
    )
}

private fun openCivitaiDownload(context: Context, record: CivitaiDownload) {
    val file = record.localFile()
    if (!file.isFile) {
        copyCivitaiPath(context, record)
        Toast.makeText(context, "文件尚未落盘，已复制路径", Toast.LENGTH_SHORT).show()
        return
    }
    runCatching {
        val uri = FileProvider.getUriForFile(
            context,
            "${context.packageName}.fileprovider",
            file,
        )
        val intent = Intent(Intent.ACTION_VIEW).apply {
            setDataAndType(uri, record.mime)
            addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_ACTIVITY_NEW_TASK)
        }
        context.startActivity(intent)
    }.onFailure {
        copyCivitaiPath(context, record)
        Toast.makeText(context, "没有可打开此文件的应用，已复制路径", Toast.LENGTH_LONG).show()
    }
}

private fun copyCivitaiPath(context: Context, record: CivitaiDownload) {
    val cm = context.getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager
    cm.setPrimaryClip(ClipData.newPlainText("Civitai download path", record.localFile().absolutePath))
    Toast.makeText(context, record.localFile().absolutePath, Toast.LENGTH_LONG).show()
}

private fun formatDownloadBytes(bytes: Long): String = when {
    bytes >= 1_000_000_000 -> "%.1fGB".format(bytes / 1_000_000_000.0)
    bytes >= 1_000_000 -> "%.0fMB".format(bytes / 1_000_000.0)
    bytes >= 1_000 -> "%.0fKB".format(bytes / 1_000.0)
    else -> "$bytes B"
}

/**
 * Settings card: mirror, optional API key, and where LoRA files are saved.
 * The card is deliberately compact; it lives in the existing settings list.
 */
@Composable
fun CivitaiSettingsCard() {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    var base by remember { mutableStateOf(CivitaiClient.baseUrl(context)) }
    var key by remember { mutableStateOf(CivitaiClient.apiKey(context)) }
    var loraDir by remember { mutableStateOf(CivitaiClient.loraDir(context)) }
    var showKey by remember { mutableStateOf(false) }
    var testing by remember { mutableStateOf(false) }
    var status by remember { mutableStateOf<String?>(null) }

    Column(Modifier.fillMaxWidth()) {
        Text("Civitai 在线模型库", style = MaterialTheme.typography.titleMedium)
        Text(
            "搜索 LoRA / 检查点并交给系统下载。官方 civitai.com 与 civitai.work 的文件 CDN 在国内经常不可达，默认使用 Xget 加速节点（可下载文件）；也可以填自己的代理。只显示 SFW 内容；为防止泄露，API Key 只会发给 civitai.com，不会发给公共镜像。",
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            modifier = Modifier.padding(top = 4.dp, bottom = 8.dp),
        )
        OutlinedTextField(
            value = base,
            onValueChange = { base = it },
            label = { Text("Civitai API / 镜像地址") },
            placeholder = { Text(CivitaiClient.DEFAULT_BASE) },
            modifier = Modifier.fillMaxWidth(),
            singleLine = true,
        )
        Spacer(Modifier.height(8.dp))
        OutlinedTextField(
            value = key,
            onValueChange = { key = it },
            label = { Text("Civitai API Key（可选）") },
            modifier = Modifier.fillMaxWidth(),
            singleLine = true,
            visualTransformation = if (showKey) VisualTransformation.None else PasswordVisualTransformation(),
            trailingIcon = {
                TextButton(onClick = { showKey = !showKey }) {
                    Text(if (showKey) "隐藏" else "显示")
                }
            },
        )
        Spacer(Modifier.height(8.dp))
        Text("LoRA 下载目录", style = MaterialTheme.typography.labelLarge)
        listOf(
            "LocalDream/lora" to "Download/LocalDream/lora（推荐，与 TurnipDream 共用）",
            "NightmareRoad-ET/lora" to "Download/NightmareRoad-ET/lora（本项目独立）",
        ).forEach { (value, label) ->
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .clickable { loraDir = value },
                verticalAlignment = Alignment.CenterVertically,
            ) {
                RadioButton(
                    selected = loraDir == value,
                    onClick = { loraDir = value },
                )
                Text(label, style = MaterialTheme.typography.bodySmall)
            }
        }
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            Button(
                onClick = {
                    CivitaiClient.saveBaseUrl(context, base)
                    CivitaiClient.saveApiKey(context, key)
                    CivitaiClient.saveLoraDir(context, loraDir)
                    status = "已保存"
                },
            ) { Text("保存") }
            FilledTonalButton(
                enabled = !testing,
                onClick = {
                    CivitaiClient.saveBaseUrl(context, base)
                    CivitaiClient.saveApiKey(context, key)
                    CivitaiClient.saveLoraDir(context, loraDir)
                    testing = true
                    status = "测试中…"
                    scope.launch {
                        val r = withContext(Dispatchers.IO) {
                            runCatching {
                                CivitaiClient.clearMemoryCache()
                                CivitaiClient.search(
                                    context, "", "LORA", null, "Most Downloaded", limit = 3,
                                )
                            }
                        }
                        status = r.fold(
                            onSuccess = { "连接正常，返回 ${it.items.size} 条 SFW 结果" },
                            onFailure = { "连接失败：${it.message}" },
                        )
                        testing = false
                    }
                },
            ) { Text(if (testing) "测试中…" else "测试连接") }
        }
        status?.let {
            Text(
                it,
                style = MaterialTheme.typography.labelSmall,
                color = if (it.startsWith("连接失败")) {
                    MaterialTheme.colorScheme.error
                } else {
                    MaterialTheme.colorScheme.primary
                },
                modifier = Modifier.padding(top = 4.dp),
            )
        }
    }
}
