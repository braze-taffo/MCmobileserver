package com.mcmobile.server.ui.frp

import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.content.Intent
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.text.input.VisualTransformation
import androidx.compose.ui.unit.dp
import androidx.navigation.NavController
import com.mcmobile.server.core.frp.FrpConfig
import com.mcmobile.server.core.frp.FrpProxyType
import com.mcmobile.server.core.frp.FrpStore
import com.mcmobile.server.service.FrpService
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun FrpScreen(nav: NavController) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val state by FrpService.state.collectAsState()
    var config by remember { mutableStateOf(FrpConfig()) }
    var loaded by remember { mutableStateOf(false) }
    var busy by remember { mutableStateOf(false) }
    var message by remember { mutableStateOf<String?>(null) }
    var showPasteDialog by remember { mutableStateOf(false) }
    val supported = remember { java.io.File(context.applicationInfo.nativeLibraryDir, "libfrpc.so").canExecute() }
    LaunchedEffect(Unit) {
        try { config = withContext(Dispatchers.IO) { FrpStore.load(context) } }
        catch (e: Exception) { message = "读取配置失败：${e.message}" }
        loaded = true
    }
    fun save(start: Boolean) {
        busy = true
        scope.launch {
            try {
                withContext(Dispatchers.IO) { FrpStore.save(context, config) }
                if (start) context.startForegroundService(Intent(context, FrpService::class.java))
                message = if (start) null else "配置已保存"
            } catch (e: Exception) { message = e.message ?: "操作失败" }
            finally { busy = false }
        }
    }
    Scaffold(topBar = {
        TopAppBar(title = { Text("FRP 内网穿透") }, navigationIcon = {
            IconButton(onClick = { nav.popBackStack() }) { Icon(Icons.AutoMirrored.Filled.ArrowBack, "返回") }
        })
    }) { padding ->
        Column(Modifier.fillMaxSize().padding(padding).verticalScroll(rememberScrollState()).padding(16.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp)) {
            Text("连接自建或服务商提供的 frps 节点，将本地端口映射到公网。")
            Text("Java 版 Minecraft 联机请选择 TCP，本地端口填写 server.properties 中的 server-port（默认 25565）。穿透独立运行，结束联机后请单独停止。",
                style = MaterialTheme.typography.bodySmall)
            if (!supported) Text("内置 FRP 仅支持 ARM64 设备，当前设备不可启动。", color = MaterialTheme.colorScheme.error)
            val editable = loaded && !busy && !state.running
            OutlinedButton(
                onClick = { showPasteDialog = true },
                modifier = Modifier.fillMaxWidth(),
                enabled = editable,
            ) {
                Text("粘贴配置文件自动填入（INI / TOML / JSON）")
            }
            FrpField("节点地址（域名或 IP）", config.server, editable) { config = config.copy(server = it.trim()) }
            FrpField("节点端口", config.serverPort, editable, number = true) { config = config.copy(serverPort = it) }
            FrpField("Token（节点无认证时留空）", config.token, editable, secret = true) { config = config.copy(token = it) }
            FrpField("用户前缀 user（可选）", config.user, editable) { config = config.copy(user = it.trim()) }
            FrpField("隧道名称（同节点需唯一）", config.proxyName, editable) { config = config.copy(proxyName = it.trim()) }
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalAlignment = androidx.compose.ui.Alignment.CenterVertically) {
                Text("转发协议", style = MaterialTheme.typography.bodyLarge)
                FrpProxyType.entries.forEach { type ->
                    FilterChip(
                        selected = config.proxyType == type,
                        onClick = { config = config.copy(proxyType = type) },
                        label = { Text(type.name) },
                        enabled = editable,
                    )
                }
            }
            FrpField("本地端口", config.localPort, editable, number = true) { config = config.copy(localPort = it) }
            FrpField("远程端口（节点允许的端口）", config.remotePort, editable, number = true) { config = config.copy(remotePort = it) }
            FrpField("玩家连接域名 / IP（可选，默认节点地址）", config.publicHost, editable) { config = config.copy(publicHost = it.trim()) }
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = androidx.compose.ui.Alignment.CenterVertically,
            ) {
                Column(Modifier.weight(1f)) {
                    Text("启用 TLS 加密传输", style = MaterialTheme.typography.bodyLarge)
                    Text("默认开启；部分面板（如 ChmlFrp）默认配置关闭 TLS 时可在此关闭", style = MaterialTheme.typography.bodySmall)
                }
                Switch(checked = config.tlsEnable, onCheckedChange = { config = config.copy(tlsEnable = it) }, enabled = editable)
            }
            Text("状态：${state.message}", style = MaterialTheme.typography.titleMedium)
            message?.let { Text(it) }
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                OutlinedButton(onClick = { save(false) }, enabled = editable) { Text("保存") }
                if (state.running) {
                    Button(onClick = { context.startService(Intent(context, FrpService::class.java).setAction(FrpService.STOP)) }) { Text("停止穿透") }
                } else {
                    Button(onClick = { save(true) }, enabled = editable && supported) { Text("启动穿透") }
                }
            }
            if (state.connected) {
                Card(Modifier.fillMaxWidth()) {
                    Column(Modifier.padding(16.dp)) {
                        Text("公网联机地址：${state.address}")
                        Text("隧道已注册。本地服务需要正在监听，节点防火墙也需要放行对应协议的远程端口。", style = MaterialTheme.typography.bodySmall)
                        TextButton(onClick = {
                            context.getSystemService(ClipboardManager::class.java)
                                .setPrimaryClip(ClipData.newPlainText("Minecraft 公网地址", state.address))
                            message = "联机地址已复制"
                        }) { Text("复制地址") }
                    }
                }
            }
            Text("FRP 日志（最近 300 行）", style = MaterialTheme.typography.titleSmall)
            androidx.compose.foundation.text.selection.SelectionContainer {
                Text(state.logs.joinToString("\n").ifBlank { "暂无日志" }, style = MaterialTheme.typography.bodySmall)
            }
            Text("内置 frpc 0.71.0 · fatedier/frp · Apache-2.0\n支持 TCP / UDP 转发和 Token 认证，TLS 默认开启。",
                style = MaterialTheme.typography.bodySmall)
        }
    }
    if (showPasteDialog) {
        val canImport = loaded && !busy && !state.running
        PasteFrpConfigDialog(
            canImport = canImport,
            onImport = { parsed ->
                if (!canImport) return@PasteFrpConfigDialog
                config = parsed
                showPasteDialog = false
                message = "已解析并替换表单内容（未保存），请核对后点击「保存」或「启动穿透」"
            },
            onDismiss = { showPasteDialog = false },
        )
    }
}

@Composable
private fun PasteFrpConfigDialog(
    canImport: Boolean,
    onImport: (FrpConfig) -> Unit,
    onDismiss: () -> Unit,
) {
    var input by remember { mutableStateOf("") }
    val parsedResult = remember(input) {
        if (input.isBlank()) null else runCatching { FrpConfig.parse(input) }
    }
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text("粘贴 FRP 配置文件") },
        text = {
            Column(
                modifier = Modifier.verticalScroll(rememberScrollState()),
                verticalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                Text(
                    "粘贴服务商面板（如 ChmlFrp）导出的完整配置，可将单条 TCP 或 UDP 隧道填入表单。",
                    style = MaterialTheme.typography.bodySmall,
                )
                if (!canImport) {
                    Text(
                        "FRP 当前正在运行或处理中，请先停止后再导入。",
                        color = MaterialTheme.colorScheme.error,
                        style = MaterialTheme.typography.bodySmall,
                    )
                }
                OutlinedTextField(
                    value = input,
                    onValueChange = { input = it },
                    label = { Text("配置文件内容（INI / TOML / JSON）") },
                    modifier = Modifier.fillMaxWidth().height(200.dp),
                    minLines = 6,
                    maxLines = 18,
                )
                parsedResult?.fold(
                    onSuccess = { p ->
                        Card(Modifier.fillMaxWidth()) {
                            Column(Modifier.padding(12.dp), verticalArrangement = Arrangement.spacedBy(2.dp)) {
                                Text("解析预览（确认后将替换当前表单）：", style = MaterialTheme.typography.labelMedium)
                                Text("节点：${p.server}:${p.serverPort}", style = MaterialTheme.typography.bodySmall)
                                Text(
                                    "Token：${if (p.token.isNotEmpty()) "已识别（已隐藏）" else "未设置"}",
                                    style = MaterialTheme.typography.bodySmall,
                                )
                                Text(
                                    "用户前缀：${p.user.ifBlank { "未设置" }}",
                                    style = MaterialTheme.typography.bodySmall,
                                )
                                Text("隧道名：${p.proxyName}", style = MaterialTheme.typography.bodySmall)
                                Text("转发协议：${p.proxyType.name}", style = MaterialTheme.typography.bodySmall)
                                Text("端口映射：127.0.0.1:${p.localPort} → ${p.address}", style = MaterialTheme.typography.bodySmall)
                                Text("TLS 加密：${if (p.tlsEnable) "开启" else "关闭"}", style = MaterialTheme.typography.bodySmall)
                                if (p.proxyEncryption || p.proxyCompression) {
                                    Text(
                                        "代理传输：${listOfNotNull(if (p.proxyEncryption) "加密" else null, if (p.proxyCompression) "压缩" else null).joinToString(" + ")}",
                                        style = MaterialTheme.typography.bodySmall,
                                    )
                                }
                                Text(
                                    "公网域名：${p.publicHost.ifBlank { "留空（默认节点地址）" }}",
                                    style = MaterialTheme.typography.bodySmall,
                                )
                            }
                        }
                    },
                    onFailure = { err ->
                        Text(
                            err.message ?: "配置解析失败",
                            color = MaterialTheme.colorScheme.error,
                            style = MaterialTheme.typography.bodySmall,
                        )
                    },
                )
            }
        },
        confirmButton = {
            val valid = parsedResult?.getOrNull()
            Button(
                onClick = { valid?.let(onImport) },
                enabled = canImport && valid != null,
            ) { Text("填入表单") }
        },
        dismissButton = {
            TextButton(onClick = onDismiss) { Text("取消") }
        },
    )
}

@Composable
private fun FrpField(label: String, value: String, enabled: Boolean, number: Boolean = false,
    secret: Boolean = false, onChange: (String) -> Unit) {
    OutlinedTextField(value = value, onValueChange = onChange, label = { Text(label) },
        enabled = enabled, singleLine = true, modifier = Modifier.fillMaxWidth(),
        keyboardOptions = KeyboardOptions(keyboardType = when { number -> KeyboardType.Number; secret -> KeyboardType.Password; else -> KeyboardType.Text }),
        visualTransformation = if (secret) PasswordVisualTransformation() else VisualTransformation.None)
}
