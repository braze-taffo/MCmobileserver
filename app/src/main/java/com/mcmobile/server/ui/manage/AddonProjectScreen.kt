package com.mcmobile.server.ui.manage

import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.navigation.NavController
import com.mcmobile.server.core.manage.Addons
import com.mcmobile.server.data.ServerInstance
import com.mcmobile.server.ui.AppLinks
import com.mcmobile.server.ui.AppViewModel

/** 详情页：项目头部（图标 / 作者 / 统计 / 分类 / 简介）→ 版本列表 → 依赖预览 → 安装确认。安装本身归 [AddonsViewModel]，离开页面不取消。 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun AddonProjectScreen(
    vm: AppViewModel,
    addons: AddonsViewModel,
    instance: ServerInstance,
    projectId: String,
    title: String,
    author: String,
    nav: NavController,
) {
    val context = LocalContext.current
    val detail by addons.detail.collectAsState()
    val installState by addons.install.collectAsState()
    val installedProjects by addons.installed.collectAsState()
    val loader = Addons.loader(instance.type)

    LaunchedEffect(projectId) { addons.openProject(projectId, title, author, instance.type, instance.mcVersion) }
    DisposableEffect(projectId) { onDispose { addons.clearDetail() } }

    if (detail.plan != null || detail.planning || detail.planError != null) {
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

    Scaffold(topBar = {
        TopAppBar(
            title = { Text(detail.title.ifBlank { projectId }, maxLines = 1, overflow = TextOverflow.Ellipsis) },
            navigationIcon = {
                IconButton(onClick = { nav.popBackStack() }) { Icon(Icons.AutoMirrored.Filled.ArrowBack, "返回") }
            },
        )
    }) { padding ->
        Column(Modifier.fillMaxSize().padding(padding)) {
            if (installState.instanceId == instance.id) {
                AddonInstallStatus(installState, onDismiss = { addons.dismissInstallResult() })
            }
            LazyColumn(
                Modifier.weight(1f),
                contentPadding = PaddingValues(16.dp),
                verticalArrangement = Arrangement.spacedBy(12.dp),
            ) {
                item {
                    ProjectHeader(
                        detail = detail,
                        installed = projectId in installedProjects,
                        mc = instance.mcVersion,
                        loader = loader,
                        projectType = Addons.projectType(instance.type),
                        onOpen = { AppLinks.open(context, it) },
                    )
                }
                item {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Text("显示全部版本（不兼容的只能浏览）", Modifier.weight(1f), style = MaterialTheme.typography.bodySmall)
                        Switch(checked = detail.showAll, onCheckedChange = { addons.setShowAll(it, instance.type, instance.mcVersion) })
                    }
                }
                if (installState.running && installState.instanceId != instance.id) {
                    item {
                        Text(
                            "另一个实例正在安装，完成后才能在这里安装。",
                            color = MaterialTheme.colorScheme.error,
                            style = MaterialTheme.typography.bodySmall,
                        )
                    }
                }
                if (detail.loadingVersions) item { LinearProgressIndicator(Modifier.fillMaxWidth()) }
                detail.versionsError?.let {
                    item {
                        Text("版本列表读取失败：${it}", color = MaterialTheme.colorScheme.error, style = MaterialTheme.typography.bodySmall)
                    }
                }
                detail.changelogError?.let {
                    item {
                        Text("更新日志读取失败：${it}", color = MaterialTheme.colorScheme.error, style = MaterialTheme.typography.bodySmall)
                    }
                }
                if (!detail.loadingVersions && detail.versions.isEmpty() && detail.versionsError == null) {
                    item {
                        Text(
                            if (detail.showAll) "该项目没有任何版本。"
                            else "未找到可安装的兼容版本；打开「显示全部版本」可以浏览其他版本。",
                        )
                    }
                }
                items(detail.versions, key = { it.id }) { version ->
                    VersionCard(
                        version = version,
                        detail = detail,
                        installing = installState.running,
                        compatible = Addons.isCompatible(version, instance.type, instance.mcVersion),
                        onChangelog = { addons.loadChangelog(version.id) },
                        onPlan = { addons.plan(version, instance.type, instance.mcVersion) },
                    )
                }
            }
        }
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun ProjectHeader(
    detail: AddonDetailState,
    installed: Boolean,
    mc: String,
    loader: String?,
    projectType: String,
    onOpen: (String) -> Unit,
) {
    val project = detail.project
    Card(Modifier.fillMaxWidth()) {
        Column(Modifier.padding(14.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                AddonIcon(project?.iconUrl, size = 64.dp)
                Spacer(Modifier.width(12.dp))
                Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
                    Text(detail.title.ifBlank { detail.projectId }, style = MaterialTheme.typography.titleLarge)
                    if (detail.author.isNotBlank()) {
                        Text(
                            "作者 ${detail.author}",
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                    }
                    Text(
                        "MC ${mc} · ${loader?.let { loaderLabel(it) } ?: "不支持扩展"}",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
                if (installed) {
                    Text("已安装", color = MaterialTheme.colorScheme.primary, style = MaterialTheme.typography.labelMedium)
                }
            }
            val stats = listOfNotNull(
                project?.let { "${countLabel(it.downloads)} 次下载" },
                project?.follows?.takeIf { it > 0 }?.let { "${countLabel(it)} 人关注" },
                dateLabel(project?.updated.orEmpty()).takeIf { it.isNotBlank() }?.let { "更新于 ${it}" },
            )
            if (stats.isNotEmpty()) Text(stats.joinToString(" · "), style = MaterialTheme.typography.labelMedium)
            val tags = project?.categories.orEmpty().map { tagLabel(it) }.distinct()
            if (tags.isNotEmpty()) {
                FlowRow(
                    horizontalArrangement = Arrangement.spacedBy(6.dp),
                    verticalArrangement = Arrangement.spacedBy(4.dp),
                ) {
                    tags.forEach { TagChip(it) }
                }
            }
            if (detail.loadingProject) LinearProgressIndicator(Modifier.fillMaxWidth())
            detail.projectError?.let {
                Text("项目信息读取失败：${it}", color = MaterialTheme.colorScheme.error, style = MaterialTheme.typography.bodySmall)
            }
            project?.description?.takeIf { it.isNotBlank() }?.let {
                Text(it, style = MaterialTheme.typography.bodyMedium)
            }
            val links = listOfNotNull(
                project?.slug?.takeIf { it.isNotBlank() }?.let { "Modrinth 主页" to "https://modrinth.com/${projectType}/${it}" },
                project?.sourceUrl?.let { "源码" to it },
                project?.issuesUrl?.let { "问题反馈" to it },
                project?.wikiUrl?.let { "Wiki" to it },
                project?.discordUrl?.let { "Discord" to it },
            ).mapNotNull { (label, url) -> addonWebUrl(url)?.let { label to it } }
            if (links.isNotEmpty()) {
                FlowRow(horizontalArrangement = Arrangement.spacedBy(4.dp)) {
                    links.forEach { (label, url) -> TextButton(onClick = { onOpen(url) }) { Text(label) } }
                }
            }
            project?.license?.takeIf { it.isNotBlank() }?.let {
                Text("许可证：${it}", style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
            }
            val body = project?.body.orEmpty()
            if (body.isNotBlank()) {
                Text("简介", style = MaterialTheme.typography.titleSmall)
                AddonMarkdown(body, onLink = onOpen)
            }
        }
    }
}

@Composable
private fun VersionCard(
    version: Addons.Version,
    detail: AddonDetailState,
    installing: Boolean,
    compatible: Boolean,
    onChangelog: () -> Unit,
    onPlan: () -> Unit,
) {
    Card(Modifier.fillMaxWidth()) {
        Column(Modifier.padding(14.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
            Row {
                Text(version.number, Modifier.weight(1f), style = MaterialTheme.typography.titleMedium)
                Text(releaseLabel(version.releaseType), style = MaterialTheme.typography.bodySmall)
            }
            Text(
                listOfNotNull(
                    dateLabel(version.published).takeIf { it.isNotBlank() },
                    sizeLabel(version),
                    "${countLabel(version.downloads)} 次下载",
                ).joinToString(" · "),
                style = MaterialTheme.typography.bodySmall,
            )
            Text(
                "MC ${version.games.joinToString("、")} · ${loaderListLabel(version.loaders)}",
                maxLines = 2,
                overflow = TextOverflow.Ellipsis,
                style = MaterialTheme.typography.bodySmall,
            )
            if (!compatible) {
                Text("与当前实例不兼容，只能浏览。", color = MaterialTheme.colorScheme.error, style = MaterialTheme.typography.bodySmall)
            }
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                TextButton(enabled = version.id !in detail.changelogLoading, onClick = onChangelog) {
                    Text(if (version.id in detail.changelogs) "已显示更新日志" else "查看更新日志")
                }
                Button(enabled = compatible && !installing && !detail.planning, onClick = onPlan) {
                    Text("安装此版本")
                }
            }
            if (version.id in detail.changelogLoading) LinearProgressIndicator(Modifier.fillMaxWidth())
            detail.changelogs[version.id]?.let {
                Text(it, maxLines = 12, overflow = TextOverflow.Ellipsis, style = MaterialTheme.typography.bodySmall)
            }
        }
    }
}
