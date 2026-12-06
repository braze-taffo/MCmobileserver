package com.mcmobile.server.ui.files

import androidx.activity.compose.BackHandler
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.clickable
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.filled.Check
import androidx.compose.material.icons.filled.Checklist
import androidx.compose.material.icons.filled.ChevronRight
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.CreateNewFolder
import androidx.compose.material.icons.filled.FolderOpen
import androidx.compose.material.icons.filled.MoreVert
import androidx.compose.material.icons.automirrored.filled.NoteAdd
import androidx.compose.material.icons.filled.Refresh
import androidx.compose.material.icons.filled.Search
import androidx.compose.material.icons.filled.UploadFile
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.navigation.NavController
import android.provider.OpenableColumns
import com.mcmobile.server.core.files.ManagedFiles
import com.mcmobile.server.data.ServerInstance
import com.mcmobile.server.ui.AppViewModel
import com.mcmobile.server.ui.manage.*
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withContext
import java.io.File

private val SORT_LABELS = listOf("名称", "修改时间", "大小")

private fun conflictLabel(conflict: ManagedFiles.Conflict): String = when (conflict) {
    ManagedFiles.Conflict.SKIP -> "跳过"
    ManagedFiles.Conflict.OVERWRITE -> "覆盖"
    ManagedFiles.Conflict.KEEP_BOTH -> "保留两份"
}

private fun nextConflict(conflict: ManagedFiles.Conflict): ManagedFiles.Conflict =
    ManagedFiles.Conflict.entries[(conflict.ordinal + 1) % ManagedFiles.Conflict.entries.size]

/** 卡片副标题：类型 · 大小 · 修改时间 */
private fun fileSubtitle(file: File, kind: FileKind): String = buildList {
    add(kind.label)
    if (file.isFile) add(sizeLabel(file.length()))
    timeLabel(file.lastModified()).takeIf { it.isNotBlank() }?.let { add(it) }
}.joinToString(" · ")

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun FileBrowserScreen(vm: AppViewModel, instance: ServerInstance, nav: NavController, initial: String = "") {
    val context = LocalContext.current
    val root = vm.instanceDirOf(instance)
    val ops = remember(root) { ManagedFiles(root) }
    val state = rememberPanelState()
    var cwd by remember(instance.id) { mutableStateOf(File(root, initial).takeIf { it.isDirectory } ?: root) }
    var files by remember { mutableStateOf<List<File>>(emptyList()) }
    var query by remember { mutableStateOf("") }
    var recursive by remember { mutableStateOf(false) }
    var sort by remember { mutableStateOf(0) }
    var selected by remember { mutableStateOf<Set<File>>(emptySet()) }
    var clipboard by remember { mutableStateOf<List<File>>(emptyList()) }
    var moving by remember { mutableStateOf(false) }
    var conflict by remember { mutableStateOf(ManagedFiles.Conflict.SKIP) }
    var dialog by remember { mutableStateOf<String?>(null) }
    var value by remember { mutableStateOf("") }
    var editor by remember { mutableStateOf<File?>(null) }
    var text by remember { mutableStateOf("") }
    var original by remember { mutableStateOf("") }
    var modified by remember { mutableLongStateOf(0) }
    var size by remember { mutableLongStateOf(0) }
    var unsaved by remember { mutableStateOf(false) }
    var extractFile by remember { mutableStateOf<File?>(null) }
    var exportSource by remember { mutableStateOf<File?>(null) }
    // 只影响外观的状态：选择模式、搜索框展开、两个下拉菜单
    var selecting by remember { mutableStateOf(false) }
    var searching by remember { mutableStateOf(false) }
    var sortMenu by remember { mutableStateOf(false) }
    var moreMenu by remember { mutableStateOf(false) }

    LaunchedEffect(cwd, query, recursive, sort, state.revision) {
        selected = emptySet()
        try {
            files = withContext(Dispatchers.IO) {
                ops.checked(cwd, true)
                val candidates = if (recursive && query.isNotBlank()) cwd.walkTopDown().onEnter {
                    ops.checked(it, true); !it.name.startsWith(".mcs-")
                }.filter { it != cwd }.take(50_000).toList() else cwd.listFiles().orEmpty().toList()
                candidates.filter { !it.name.startsWith(".mcs-write-") && it.name != ".mcs-instance.json" && it.name.contains(query, true) }
                    .sortedWith(compareBy<File> { !it.isDirectory }.thenComparator { a, b ->
                        when (sort) { 1 -> b.lastModified().compareTo(a.lastModified()); 2 -> b.length().compareTo(a.length()); else -> a.name.lowercase().compareTo(b.name.lowercase()) }
                    })
            }
        } catch (e: CancellationException) { throw e }
        catch (e: Exception) { state.message = "读取失败：${e.message}"; files = emptyList() }
    }
    // 换目录或操作完成后退出选择模式；改排序 / 同名策略不会
    LaunchedEffect(cwd, state.revision) { selecting = false }
    // 换目录时清掉上一个目录的操作提示，否则提示卡会跨目录残留
    LaunchedEffect(cwd) { state.message = "" }

    suspend fun guardMutation(targets: List<File>) {
        if (vm.isRunning(instance.id)) {
            val level = com.mcmobile.server.core.manage.Backups.worldName(root)
            val worlds = com.mcmobile.server.core.manage.Backups.worlds(root).map { it.name }.toSet() +
                setOf(level, "${level}_nether", "${level}_the_end")
            targets.forEach { file ->
                val path = file.relativeTo(root).invariantSeparatorsPath
                val editable = file.isFile && file.extension.lowercase() in setOf("txt", "properties", "json", "toml", "yaml", "yml", "cfg", "conf", "ini", "xml") &&
                    path.substringBefore('/') !in worlds + setOf("libraries", "mods", "plugins")
                require(editable) { "请先停服再修改、替换或移动核心、模组和世界文件" }
            }
        }
    }
    val importer = rememberLauncherForActivityResult(ActivityResultContracts.OpenMultipleDocuments()) { uris ->
        if (uris.isNotEmpty()) {
            val destination = cwd
            val policy = conflict
            state.work {
                var written = 0; var skipped = 0
                uris.forEach { uri ->
                    val name = context.contentResolver.query(uri, arrayOf(OpenableColumns.DISPLAY_NAME), null, null, null)
                        ?.use { if (it.moveToFirst()) it.getString(0) else null } ?: error("无法读取文件名")
                    val target = ops.child(destination, name)
                    guardMutation(listOf(target))
                    context.contentResolver.openInputStream(uri)?.use { if (ops.write(target, it, policy)) written++ else skipped++ }
                        ?: error("无法读取 $name")
                }
                "已导入 $written 个文件，跳过 $skipped 个同名文件"
            }
        }
    }
    val exporter = rememberLauncherForActivityResult(ActivityResultContracts.CreateDocument("application/octet-stream")) { uri ->
        val source = exportSource
        exportSource = null
        if (uri != null && source != null) state.work {
            context.contentResolver.openOutputStream(uri, "wt")?.use { output -> source.inputStream().use { it.copyTo(output) } }
                ?: error("无法写入导出文件")
            if (source.parentFile == context.cacheDir) source.delete()
            "已导出 ${source.name}"
        } else if (source != null) {
            // 取消导出：多项导出时打包出来的临时 ZIP 不能留在缓存目录
            if (source.parentFile == context.cacheDir) source.delete()
            state.message = "已取消导出"
        }
    }
    fun goBack() {
        if (editor != null) { if (text != original) unsaved = true else editor = null }
        else if (selecting) { selecting = false; selected = emptySet() }
        else if (cwd != root) { cwd = cwd.parentFile ?: root; query = "" }
        else nav.popBackStack()
    }
    BackHandler { if (!state.busy) goBack() }
    if (unsaved) Confirm("放弃未保存的修改？", "当前编辑内容尚未保存。", { unsaved = false }) { editor = null }
    if (dialog != null) {
        val action = dialog!!
        AlertDialog(onDismissRequest = { dialog = null }, title = { Text(action) }, text = {
            Column {
                if (action == "删除") Text("将删除 ${selected.size} 项及其目录内容，此操作无法撤销。")
                else OutlinedTextField(value, { value = it }, label = { Text(if (action == "解压 ZIP") "目标子目录名称（留空为当前目录）" else "名称") })
                if (action == "解压 ZIP") Text("同名策略：${conflict.name}；会保留压缩包内目录结构。")
            }
        }, confirmButton = { TextButton(onClick = {
            val name = value; val picks = selected.toList(); val archive = extractFile; dialog = null
            state.work {
                val job = kotlin.coroutines.coroutineContext
                val report: (ManagedFiles.Progress) -> Unit = { p -> job.ensureActive(); state.progress = "${p.files} 项 · ${p.bytes / 1048576} MB · ${p.path}" }
                when (action) {
                    "新建文件", "新建文件夹" -> { val target = ops.child(cwd, name); guardMutation(listOf(target)); ops.create(cwd, name, action == "新建文件夹") }
                    "重命名" -> { requireStopped(vm, instance); ops.rename(picks.single(), name) }
                    "删除" -> { requireStopped(vm, instance); picks.forEach(ops::delete) }
                    "压缩 ZIP" -> { require(name.endsWith(".zip", true)) { "文件名应以 .zip 结尾" }; val target = ops.child(cwd, name); guardMutation(listOf(target)); require(!target.exists()) { "已有同名文件" }; ops.compress(picks, target, report) }
                    "解压 ZIP" -> { requireStopped(vm, instance); val target = if (name.isBlank()) cwd else ops.child(cwd, name).apply { mkdirs() }; ops.extract(archive!!, target, conflict, report) }
                }
                "操作完成"
            }
        }) { Text("确认") } }, dismissButton = { TextButton(onClick = { dialog = null }) { Text("取消") } })
    }

    val segments = remember(cwd, root) { breadcrumbSegments(cwd.relativeTo(root).invariantSeparatorsPath) }
    val crumbState = rememberLazyListState()
    LaunchedEffect(segments) { crumbState.scrollToItem(segments.size) }

    Scaffold(
        topBar = {
            TopAppBar(
                title = {
                    Text(
                        when {
                            editor != null -> editor!!.name
                            selecting -> "已选 ${selected.size} 项"
                            else -> "${instance.name} · 文件"
                        },
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                },
                navigationIcon = {
                    IconButton(enabled = !state.busy, onClick = ::goBack) {
                        Icon(
                            if (selecting) Icons.Default.Close else Icons.AutoMirrored.Filled.ArrowBack,
                            if (selecting) "退出选择" else "返回",
                        )
                    }
                },
                actions = {
                    if (editor == null) {
                        if (selecting) {
                            TextButton(onClick = { selected = if (selected.size == files.size) emptySet() else files.toSet() }) {
                                Text(if (files.isNotEmpty() && selected.size == files.size) "清空" else "全选")
                            }
                        } else {
                            IconButton(onClick = { searching = !searching; if (!searching) query = "" }) {
                                Icon(Icons.Default.Search, if (searching) "收起搜索" else "搜索")
                            }
                            Box {
                                IconButton(onClick = { moreMenu = true }) { Icon(Icons.Default.MoreVert, "更多") }
                                DropdownMenu(expanded = moreMenu, onDismissRequest = { moreMenu = false }) {
                                    DropdownMenuItem(
                                        text = { Text("刷新") },
                                        leadingIcon = { Icon(Icons.Default.Refresh, null) },
                                        onClick = { moreMenu = false; state.revision++ },
                                    )
                                    DropdownMenuItem(
                                        text = { Text("新建文件夹") },
                                        leadingIcon = { Icon(Icons.Default.CreateNewFolder, null) },
                                        onClick = { moreMenu = false; value = ""; dialog = "新建文件夹" },
                                    )
                                    DropdownMenuItem(
                                        text = { Text("新建文件") },
                                        leadingIcon = { Icon(Icons.AutoMirrored.Filled.NoteAdd, null) },
                                        onClick = { moreMenu = false; value = ""; dialog = "新建文件" },
                                    )
                                    DropdownMenuItem(
                                        text = { Text("选择") },
                                        leadingIcon = { Icon(Icons.Default.Checklist, null) },
                                        onClick = { moreMenu = false; selecting = true },
                                    )
                                    DropdownMenuItem(
                                        text = { Text("同名：${conflictLabel(conflict)}") },
                                        onClick = { moreMenu = false; conflict = nextConflict(conflict) },
                                    )
                                }
                            }
                        }
                    }
                },
            )
        },
        bottomBar = {
            if (editor == null && (selecting || clipboard.isNotEmpty())) {
                Surface(tonalElevation = 3.dp) {
                    Column(Modifier.fillMaxWidth().padding(horizontal = 8.dp, vertical = 6.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                        if (clipboard.isNotEmpty()) {
                            Row(verticalAlignment = Alignment.CenterVertically) {
                                Text("${if (moving) "移动" else "复制"} ${clipboard.size} 项", Modifier.weight(1f))
                                Button(enabled = !state.busy, onClick = { val picks = clipboard; val move = moving; val destination = cwd; val policy = conflict
                                    state.work { requireStopped(vm, instance); val job = kotlin.coroutines.coroutineContext; val result = ops.transfer(picks, destination, move, policy) { job.ensureActive(); state.progress = it.path }; clipboard = emptyList(); "完成 ${result.written} 项，跳过 ${result.skipped} 项" }
                                }) { Text("粘贴到此处") }
                                TextButton(onClick = { clipboard = emptyList() }) { Text("取消") }
                            }
                        }
                        if (selecting) {
                            Row(Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()), horizontalArrangement = Arrangement.spacedBy(2.dp)) {
                                TextButton(enabled = selected.isNotEmpty(), onClick = { clipboard = selected.toList(); moving = false; selected = emptySet(); selecting = false }) { Text("复制") }
                                TextButton(enabled = selected.isNotEmpty(), onClick = { clipboard = selected.toList(); moving = true; selected = emptySet(); selecting = false }) { Text("移动") }
                                TextButton(enabled = selected.size == 1, onClick = { value = selected.single().name; dialog = "重命名" }) { Text("重命名") }
                                TextButton(enabled = selected.isNotEmpty(), onClick = { value = "files.zip"; dialog = "压缩 ZIP" }) { Text("压缩") }
                                TextButton(enabled = !state.busy && selected.isNotEmpty(), onClick = {
                                    val picks = selected.toList()
                                    if (picks.size == 1 && picks.single().isFile) { exportSource = picks.single(); exporter.launch(picks.single().name) }
                                    else state.work { val out = File.createTempFile("export-", ".zip", context.cacheDir); ops.compress(picks, out) { state.progress = it.path }; withContext(Dispatchers.Main) { exportSource = out; exporter.launch("${instance.name}-files.zip") }; "请选择导出位置" }
                                }) { Text("导出") }
                                TextButton(enabled = selected.isNotEmpty(), colors = ButtonDefaults.textButtonColors(contentColor = MaterialTheme.colorScheme.error), onClick = { dialog = "删除" }) { Text("删除") }
                            }
                        }
                    }
                }
            }
        },
        floatingActionButton = {
            if (editor == null && !selecting && !state.busy) {
                FloatingActionButton(onClick = { importer.launch(arrayOf("*/*")) }) { Icon(Icons.Default.UploadFile, "导入") }
            }
        },
    ) { padding ->
        Column(Modifier.fillMaxSize().padding(padding).padding(horizontal = 12.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
            if (state.busy) { LinearProgressIndicator(Modifier.fillMaxWidth()); Text(state.progress.ifBlank { "正在处理…" }, style = MaterialTheme.typography.bodySmall) }
            if (state.message.isNotBlank()) {
                Card(Modifier.fillMaxWidth()) {
                    Row(Modifier.padding(12.dp), verticalAlignment = Alignment.CenterVertically) {
                        SelectionText(state.message, Modifier.weight(1f))
                        TextButton(onClick = { state.message = "" }) { Text("关闭") }
                    }
                }
            }
            if (editor != null) {
                Text("UTF-8 文本；运行中修改配置后，请按对应配置要求重载或重启。", style = MaterialTheme.typography.bodySmall)
                OutlinedTextField(text, { text = it }, Modifier.weight(1f).fillMaxWidth(), textStyle = androidx.compose.ui.text.TextStyle(fontFamily = androidx.compose.ui.text.font.FontFamily.Monospace))
                Row {
                    Button(enabled = !state.busy && text != original, onClick = {
                        val file = editor!!; val content = text
                        state.work { guardMutation(listOf(file)); ops.saveText(file, content, modified, size); original = content; modified = file.lastModified(); size = file.length(); "保存成功；生效方式由该配置所属服务端或模组决定" }
                    }) { Text("保存") }
                    TextButton(enabled = !state.busy, onClick = { val file = editor!!; state.work { text = ops.readText(file); original = text; modified = file.lastModified(); size = file.length(); "已重新加载" } }) { Text("重新加载") }
                }
            } else {
                LazyRow(state = crumbState, modifier = Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                    item {
                        TextButton(onClick = { cwd = root; query = "" }) { Text("根目录") }
                    }
                    itemsIndexed(segments) { index, segment ->
                        Row(verticalAlignment = Alignment.CenterVertically) {
                            Icon(Icons.Default.ChevronRight, null, Modifier.size(16.dp), tint = MaterialTheme.colorScheme.onSurfaceVariant)
                            TextButton(onClick = { cwd = File(root, segments.take(index + 1).joinToString("/")); query = "" }) { Text(segment, maxLines = 1) }
                        }
                    }
                }
                if (searching) {
                    OutlinedTextField(query, { query = it }, Modifier.fillMaxWidth(), label = { Text("搜索文件名") }, singleLine = true)
                }
                Row(horizontalArrangement = Arrangement.spacedBy(6.dp), verticalAlignment = Alignment.CenterVertically) {
                    FileChip("搜索子目录", recursive) { recursive = !recursive }
                    Box {
                        FileChip("排序：${SORT_LABELS[sort]}") { sortMenu = true }
                        DropdownMenu(expanded = sortMenu, onDismissRequest = { sortMenu = false }) {
                            SORT_LABELS.forEachIndexed { index, label ->
                                DropdownMenuItem(
                                    text = { Text(label) },
                                    onClick = { sort = index; sortMenu = false },
                                    leadingIcon = { if (sort == index) Icon(Icons.Default.Check, null) },
                                )
                            }
                        }
                    }
                    FileChip("同名：${conflictLabel(conflict)}", conflict == ManagedFiles.Conflict.OVERWRITE) { conflict = nextConflict(conflict) }
                }
                LazyColumn(Modifier.weight(1f), contentPadding = PaddingValues(top = 4.dp, bottom = 88.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                    if (files.isEmpty()) item { EmptyHint(if (query.isBlank()) "这个文件夹是空的" else "没有匹配的文件") }
                    items(files, key = { it.absolutePath }) { file ->
                        val kind = fileKind(file.name, file.isDirectory)
                        FileCard(
                            file = file,
                            kind = kind,
                            subtitle = if (recursive && query.isNotEmpty()) file.relativeTo(root).path else fileSubtitle(file, kind),
                            selecting = selecting,
                            checked = selected.contains(file),
                            enabled = !state.busy,
                            canExtract = file.extension.equals("zip", true),
                            onClick = {
                                if (selecting) selected = if (selected.contains(file)) selected - file else selected + file
                                else if (file.isDirectory) { cwd = file; query = "" }
                                else state.work { text = ops.readText(file); original = text; modified = file.lastModified(); size = file.length(); editor = file; "" }
                            },
                            onLongClick = { selecting = true; selected = selected + file },
                            onExtract = { extractFile = file; value = file.nameWithoutExtension; dialog = "解压 ZIP" },
                        )
                    }
                }
            }
        }
    }
}

/** 筛选条上的小标签：外观与模组页的 TagChip 同一套配色，但可点 */
@Composable
private fun FileChip(text: String, selected: Boolean = false, onClick: () -> Unit) {
    Surface(
        color = if (selected) MaterialTheme.colorScheme.secondaryContainer else MaterialTheme.colorScheme.surfaceVariant,
        shape = RoundedCornerShape(6.dp),
        modifier = Modifier.clickable(onClick = onClick),
    ) {
        Text(
            text,
            Modifier.padding(horizontal = 8.dp, vertical = 4.dp),
            style = MaterialTheme.typography.labelMedium,
            color = if (selected) MaterialTheme.colorScheme.onSecondaryContainer else MaterialTheme.colorScheme.onSurfaceVariant,
        )
    }
}

@Composable
private fun EmptyHint(text: String) {
    Column(Modifier.fillMaxWidth().padding(vertical = 40.dp), horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.spacedBy(8.dp)) {
        Icon(Icons.Default.FolderOpen, null, Modifier.size(36.dp), tint = MaterialTheme.colorScheme.onSurfaceVariant)
        Text(text, style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
    }
}

@OptIn(ExperimentalFoundationApi::class)
@Composable
private fun FileCard(
    file: File,
    kind: FileKind,
    subtitle: String,
    selecting: Boolean,
    checked: Boolean,
    enabled: Boolean,
    canExtract: Boolean,
    onClick: () -> Unit,
    onLongClick: () -> Unit,
    onExtract: () -> Unit,
) {
    Card(
        Modifier.fillMaxWidth().combinedClickable(enabled = enabled, onClick = onClick, onLongClick = onLongClick),
        colors = CardDefaults.cardColors(
            containerColor = if (checked) MaterialTheme.colorScheme.secondaryContainer else MaterialTheme.colorScheme.surfaceContainerLow,
        ),
    ) {
        Row(Modifier.padding(12.dp), verticalAlignment = Alignment.CenterVertically) {
            if (selecting) {
                Checkbox(checked = checked, onCheckedChange = null, enabled = enabled)
                Spacer(Modifier.width(4.dp))
            }
            Surface(
                color = if (checked) MaterialTheme.colorScheme.surfaceContainerLowest else MaterialTheme.colorScheme.secondaryContainer,
                shape = CircleShape,
                modifier = Modifier.size(36.dp),
            ) {
                Box(contentAlignment = Alignment.Center) {
                    Icon(fileIcon(kind), kind.label, Modifier.size(20.dp), tint = MaterialTheme.colorScheme.onSecondaryContainer)
                }
            }
            Spacer(Modifier.width(12.dp))
            Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
                Text(file.name, style = MaterialTheme.typography.titleMedium, maxLines = 1, overflow = TextOverflow.Ellipsis)
                Text(subtitle, style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurfaceVariant, maxLines = 1, overflow = TextOverflow.Ellipsis)
            }
            if (canExtract) {
                Spacer(Modifier.width(8.dp))
                TextButton(enabled = enabled, onClick = onExtract) { Text("解压") }
            }
        }
    }
}
