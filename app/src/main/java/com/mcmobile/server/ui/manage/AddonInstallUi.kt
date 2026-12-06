package com.mcmobile.server.ui.manage

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Card
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import com.mcmobile.server.core.manage.Addons

internal fun releaseLabel(type: String): String = when (type) {
    "release" -> "正式版"
    "beta" -> "测试版"
    else -> "预览版"
}

internal fun sizeLabel(version: Addons.Version): String {
    val size = version.files.firstOrNull { it.name.endsWith(".jar", true) }?.size ?: 0L
    return when {
        size <= 0L -> "大小未知"
        size >= 1048576L -> "%.1f MB".format(size / 1048576.0)
        else -> "${size / 1024} KB"
    }
}

/**
 * 安装确认：写明需要先停服，并把主模组与必需依赖分开列。
 * 这里**不承诺复用**——已安装文件是否复用由安装时的哈希校验决定，在结果里报告。
 */
@Composable
fun AddonInstallDialog(
    detail: AddonDetailState,
    mc: String,
    loader: String?,
    installing: Boolean,
    onConfirm: () -> Unit,
    onDismiss: () -> Unit,
) {
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text("安装预览") },
        text = {
            Column(
                Modifier.heightIn(max = 360.dp).verticalScroll(rememberScrollState()),
                verticalArrangement = Arrangement.spacedBy(6.dp),
            ) {
                Text("MC $mc · ${loader.orEmpty()}\n需要先停止服务器。")
                if (installing) Text("已有模组安装任务，请等待完成。")
                if (detail.planning) {
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                    ) {
                        CircularProgressIndicator(Modifier.size(18.dp))
                        Text("正在解析必需依赖…")
                    }
                }
                detail.planError?.let {
                    Text("依赖解析失败：$it", color = MaterialTheme.colorScheme.error)
                }
                val plan = detail.plan
                val selected = detail.selected
                if (plan != null && selected != null) {
                    val deps = plan.filter { it.project != selected.project }
                    Text(
                        if (deps.isEmpty()) "没有必需依赖。" else "将解析 ${deps.size} 个必需依赖。",
                        style = MaterialTheme.typography.bodySmall,
                    )
                    Text("主模组", style = MaterialTheme.typography.labelMedium)
                    Text("${detail.planTitles[selected.project]?.title ?: selected.name} · ${selected.number} · ${releaseLabel(selected.releaseType)}")
                    if (deps.isNotEmpty()) {
                        Text("必需依赖（${deps.size}）", style = MaterialTheme.typography.labelMedium)
                        deps.forEach { dep ->
                            Text("${detail.planTitles[dep.project]?.title ?: dep.name} · ${dep.number} · ${releaseLabel(dep.releaseType)}")
                        }
                    }
                    Text(
                        "已安装的文件是否复用由安装时的哈希校验决定，结果里会报告。",
                        style = MaterialTheme.typography.bodySmall,
                    )
                }
            }
        },
        confirmButton = {
            TextButton(enabled = detail.plan != null && !detail.planning && !installing, onClick = onConfirm) {
                Text("下载安装")
            }
        },
        dismissButton = { TextButton(onClick = onDismiss) { Text("取消") } },
    )
}

/** 安装进度与结果：长操作归 Activity 级，所以离开页面再回来仍能看到 */
@Composable
fun AddonInstallStatus(state: AddonInstallState, onDismiss: () -> Unit, modifier: Modifier = Modifier) {
    if (state.running) {
        Column(
            modifier.padding(horizontal = 16.dp, vertical = 8.dp),
            verticalArrangement = Arrangement.spacedBy(4.dp),
        ) {
            LinearProgressIndicator(Modifier.fillMaxWidth())
            val progress = state.progress
            Text(
                if (progress == null) "正在准备安装…"
                else "文件 ${progress.doneFiles + 1} / ${progress.totalFiles} · ${progress.text}",
                style = MaterialTheme.typography.bodySmall,
            )
        }
        return
    }
    val report = state.report
    val error = state.error
    if (report == null && error == null) return
    Card(modifier.padding(horizontal = 16.dp, vertical = 8.dp)) {
        Column(Modifier.padding(12.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
            if (error != null) {
                Text("安装失败：$error", color = MaterialTheme.colorScheme.error, style = MaterialTheme.typography.bodySmall)
            } else if (report != null) {
                Text(
                    "安装完成：新增 / 替换 ${report.installed.size} 项，复用 ${report.reused.size} 项。下次启动生效；请核对加载日志。",
                    style = MaterialTheme.typography.bodySmall,
                )
                report.installed.forEach { item ->
                    val replaced = if (item.replaced.isEmpty()) "" else "（替换 ${item.replaced.joinToString("、")}）"
                    Text("· ${item.name} ${item.number} → ${item.fileName}$replaced", style = MaterialTheme.typography.bodySmall)
                }
                report.reused.forEach { item ->
                    Text("· 复用 ${item.name} ${item.number}（${item.fileName}）", style = MaterialTheme.typography.bodySmall)
                }
            }
            TextButton(onClick = onDismiss, modifier = Modifier.align(Alignment.End)) { Text("关闭") }
        }
    }
}
