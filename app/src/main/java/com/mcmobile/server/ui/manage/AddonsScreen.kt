package com.mcmobile.server.ui.manage

import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.navigation.NavController
import com.mcmobile.server.core.files.ManagedFiles
import com.mcmobile.server.core.manage.Addons
import com.mcmobile.server.data.ServerInstance
import com.mcmobile.server.ui.AppViewModel
import com.mcmobile.server.ui.Routes
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun AddonsScreen(
    vm: AppViewModel,
    addons: AddonsViewModel,
    search: AddonSearchViewModel,
    instance: ServerInstance,
    nav: NavController,
) {
    val root = vm.instanceDirOf(instance)
    val state = rememberPanelState()
    val installedScroll = rememberLazyListState()
    var tab by rememberSaveable(instance.id) { mutableIntStateOf(0) }
    var filter by rememberSaveable(instance.id) { mutableStateOf("") }
    var status by rememberSaveable(instance.id) { mutableIntStateOf(0) }
    var removing by remember { mutableStateOf<Addons.Local?>(null) }
    val loader = Addons.loader(instance.type)
    val local by addons.local.collectAsState()
    val localInstance by addons.localInstance.collectAsState()
    val localError by addons.localError.collectAsState()
    val installedProjects by addons.installed.collectAsState()
    val installState by addons.install.collectAsState()
    val detail by addons.detail.collectAsState()
    val searchState by search.state.collectAsState()
    // 列表归 Activity 级 ViewModel：切换实例时不能显示上一个实例的文件
    val visibleLocal = if (localInstance == instance.id) local else emptyList()

    LaunchedEffect(instance.id) {
        search.bind(instance.type, instance.mcVersion)
        addons.refresh(instance.id, root, instance.type)
    }

    removing?.let { addon ->
        Confirm("删除扩展？", "${addon.name}\n配置文件会保留。", { removing = null }) {
            state.work {
                requireStopped(vm, instance)
                ManagedFiles(root).delete(addon.file)
                addons.refresh(instance.id, root, instance.type)
                "已删除 ${addon.name}"
            }
        }
    }

    // 只有「更新」流程在这里弹确认（planPrevious 非空）；详情页的方案由详情页自己弹，避免跨页误显示
    if (detail.planPrevious != null && (detail.plan != null || detail.planning || detail.planError != null)) {
        AddonInstallDialog(
            detail = detail,
            mc = instance.mcVersion,
            loader = loader,
            installing = installState.running,
            onConfirm = {
                val plan = detail.plan
                if (plan != null && addons.install(vm, instance, plan, detail.planPrevious)) {
                    addons.dismissPlan()
                }
            },
            onDismiss = { addons.dismissPlan() },
        )
    }

    val displayed = remember(visibleLocal, filter, status) {
        visibleLocal.filter { addon ->
            (status == 0 || addon.enabled == (status == 1)) &&
                listOfNotNull(addon.name, addon.id, addon.file.name).any { it.contains(filter.trim(), true) }
        }
    }

    Scaffold(topBar = {
        TopAppBar(title = { Text("模组与插件") }, navigationIcon = {
            IconButton(enabled = !state.busy, onClick = { nav.popBackStack() }) {
                Icon(Icons.AutoMirrored.Filled.ArrowBack, "返回")
            }
        })
    }) { padding ->
        Column(Modifier.fillMaxSize().padding(padding)) {
            Text("${instance.type.label} · Minecraft ${instance.mcVersion}", Modifier.padding(16.dp), style = MaterialTheme.typography.bodySmall)
            TabRow(selectedTabIndex = tab) {
                Tab(selected = tab == 0, onClick = { tab = 0 }, text = { Text("已安装 · ${visibleLocal.size}") })
                Tab(selected = tab == 1, onClick = { tab = 1 }, text = { Text("下载模组 / 插件") })
            }
            if (state.busy) {
                LinearProgressIndicator(Modifier.fillMaxWidth())
                Text(state.progress.ifBlank { "正在处理…" }, Modifier.padding(12.dp))
            }
            if (state.message.isNotBlank()) Row(Modifier.padding(horizontal = 16.dp), verticalAlignment = Alignment.CenterVertically) {
                Text(state.message, Modifier.weight(1f), style = MaterialTheme.typography.bodySmall)
                TextButton(onClick = { state.message = "" }) { Text("关闭") }
            }
            localError?.let {
                Text(it, Modifier.padding(horizontal = 16.dp, vertical = 4.dp), color = MaterialTheme.colorScheme.error, style = MaterialTheme.typography.bodySmall)
            }
            if (installState.instanceId == instance.id) {
                AddonInstallStatus(installState, onDismiss = { addons.dismissInstallResult() })
            }
            if (tab == 0) {
                LazyColumn(
                    Modifier.weight(1f),
                    state = installedScroll,
                    contentPadding = PaddingValues(16.dp),
                    verticalArrangement = Arrangement.spacedBy(12.dp),
                ) {
                    item {
                        OutlinedTextField(filter, { filter = it }, singleLine = true, label = { Text("搜索已安装名称 / ID / 文件名") }, modifier = Modifier.fillMaxWidth())
                        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                            listOf("全部", "已启用", "已禁用").forEachIndexed { index, label ->
                                FilterChip(selected = status == index, onClick = { status = index }, label = { Text(label) })
                            }
                        }
                        Text("已启用 ${visibleLocal.count { it.enabled }} · 已禁用 ${visibleLocal.count { !it.enabled }}", style = MaterialTheme.typography.bodySmall)
                        Row {
                            TextButton(enabled = !state.busy, onClick = { addons.refresh(instance.id, root, instance.type) }) { Text("刷新") }
                            TextButton(enabled = !state.busy, onClick = {
                                state.work {
                                    val folder = ManagedFiles(root).child(root, Addons.directory(instance.type))
                                    if (!folder.isDirectory) {
                                        requireStopped(vm, instance)
                                        check(folder.mkdirs()) { "无法创建目录" }
                                    }
                                    withContext(Dispatchers.Main) { nav.navigate("files/${instance.id}?initial=${Addons.directory(instance.type)}") }
                                    ""
                                }
                            }) { Text("导入本地 JAR") }
                        }
                    }
                    if (displayed.isEmpty()) item {
                        Text(if (visibleLocal.isEmpty()) "尚未安装扩展，可在线搜索或导入本地 JAR。" else "没有匹配的本地扩展")
                        if (visibleLocal.isEmpty()) Button(onClick = { tab = 1 }) { Text("搜索下载") }
                    }
                    items(displayed, key = { it.file.absolutePath }) { addon ->
                        Card(Modifier.fillMaxWidth()) {
                            Column(Modifier.padding(14.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                                Row {
                                    Text(addon.name, Modifier.weight(1f), style = MaterialTheme.typography.titleMedium)
                                    Text(
                                        if (addon.enabled) "启用" else "禁用",
                                        color = if (addon.enabled) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.onSurfaceVariant,
                                    )
                                }
                                Text("${addon.version ?: "版本未知"}${addon.id?.let { " · $it" } ?: ""}", style = MaterialTheme.typography.bodySmall)
                                addon.description?.takeIf { it.isNotBlank() }?.let {
                                    Text(it, maxLines = 3, overflow = TextOverflow.Ellipsis, style = MaterialTheme.typography.bodySmall)
                                }
                                Text(addon.file.name, maxLines = 2, overflow = TextOverflow.Ellipsis, style = MaterialTheme.typography.bodySmall)
                                Row {
                                    TextButton(enabled = !state.busy, onClick = {
                                        state.work {
                                            requireStopped(vm, instance)
                                            ManagedFiles(root).rename(addon.file, if (addon.enabled) addon.file.name + ".disabled" else addon.file.name.removeSuffix(".disabled"))
                                            addons.refresh(instance.id, root, instance.type)
                                            "已${if (addon.enabled) "禁用" else "启用"} ${addon.name}，下次启动生效"
                                        }
                                    }) { Text(if (addon.enabled) "禁用" else "启用") }
                                    TextButton(enabled = !state.busy && loader != null, onClick = {
                                        state.work {
                                            val latest = Addons.update(addon.file, instance.type, instance.mcVersion)
                                            if (latest == null) "没有可匹配的兼容更新，可到下载页手动搜索"
                                            else {
                                                addons.plan(latest, instance.type, instance.mcVersion, previous = addon.file)
                                                ""
                                            }
                                        }
                                    }) { Text("更新") }
                                    TextButton(enabled = !state.busy, onClick = { removing = addon }) { Text("删除") }
                                }
                            }
                        }
                    }
                }
            } else {
                AddonSearchPanel(
                    state = searchState,
                    onInput = { search.setInput(it) },
                    onSubmit = { search.submit() },
                    onSort = { search.setSort(it) },
                    onCategory = { search.toggleCategory(it) },
                    onPrevious = { search.previousPage() },
                    onNext = { search.nextPage() },
                    modifier = Modifier.weight(1f),
                ) { hit ->
                    AddonHitCard(
                        hit = hit,
                        installed = hit.id in installedProjects,
                        onClick = { nav.navigate(Routes.addonProject(instance.id, hit.id, hit.title, hit.author)) },
                    )
                }
            }
        }
    }
}
