package com.mcmobile.server.core.frp

import kotlinx.serialization.Serializable
import kotlinx.serialization.json.*

@Serializable
enum class FrpProxyType(val configValue: String) {
    TCP("tcp"),
    UDP("udp"),
}

@Serializable
data class FrpProxy(
    val name: String,
    val type: FrpProxyType = FrpProxyType.TCP,
    val localPort: String = "",
    val remotePort: String = "",
    val publicHost: String = "",
    val encryption: Boolean = false,
    val compression: Boolean = false,
) {
    fun address(server: String): String {
        val host = publicHost.ifBlank { server }
        return (if (':' in host) "[$host]" else host) + ":$remotePort"
    }
}

@Serializable
data class FrpConfig(
    val server: String = "",
    val serverPort: String = "7000",
    val token: String = "",
    val user: String = "",
    val proxyName: String = "minecraft",
    val localPort: String = "25565",
    val remotePort: String = "25565",
    val publicHost: String = "",
    /** 默认启用 TLS；导入像 ChmlFrp 等默认关闭 TLS 的配置时可保留其真实设置 */
    val tlsEnable: Boolean = true,
    /** 代理级传输加密/压缩（如 ChmlFrp v0.8.0 的 [proxies.transport]） */
    val proxyEncryption: Boolean = false,
    val proxyCompression: Boolean = false,
    val proxyType: FrpProxyType = FrpProxyType.TCP,
    val secondProxy: FrpProxy? = null,
) {
    val proxies: List<FrpProxy> get() = listOfNotNull(
        FrpProxy(proxyName, proxyType, localPort, remotePort, publicHost, proxyEncryption, proxyCompression),
        secondProxy,
    )

    fun validate() {
        fun host(value: String) = value.isNotBlank() &&
            value.none { it.isWhitespace() || it in "/\\\"[]?#@" } &&
            (':' !in value || value.count { it == ':' } >= 2)
        require(host(server)) { "节点地址只填写域名或 IP，不带协议、端口或方括号" }
        require(serverPort.toIntOrNull() in 1..65535) { "节点端口必须在 1–65535 之间" }
        require(listOf(server, token, user).none { "{{" in it }) { "配置不能包含 FRP 模板表达式" }
        val tunnels = proxies
        require(tunnels.map { it.type }.distinct().size == tunnels.size) { "双通道需要一条 TCP 和一条 UDP 隧道" }
        require(tunnels.map { it.name }.distinct().size == tunnels.size) { "两条隧道需要使用不同的名称" }
        tunnels.forEach { proxy ->
            require(proxy.publicHost.isBlank() || host(proxy.publicHost)) { "公网地址只填写域名或 IP" }
            require(proxy.localPort.toIntOrNull() in 1..65535) { "${proxy.type.name} 本地端口必须在 1–65535 之间" }
            require(proxy.remotePort.toIntOrNull() in 1..65535) { "${proxy.type.name} 远程端口必须在 1–65535 之间" }
            require(proxy.name.matches(Regex("[a-zA-Z0-9_-]{1,64}"))) { "隧道名称请使用 1–64 位字母、数字、下划线或短横线" }
            require("{{" !in proxy.publicHost) { "配置不能包含 FRP 模板表达式" }
        }
    }

    val address: String get() = proxies.first().address(server)

    fun clientJson(): String {
        validate()
        return buildJsonObject {
            put("serverAddr", server)
            put("serverPort", serverPort.toInt())
            put("user", user)
            put("loginFailExit", false)
            putJsonObject("auth") { put("method", "token"); put("token", token) }
            putJsonObject("log") {
                put("to", "console"); put("level", "info"); put("disablePrintColor", true)
            }
            putJsonObject("transport") {
                putJsonObject("tls") { put("enable", tlsEnable) }
                put("heartbeatInterval", 10)
                put("heartbeatTimeout", 30)
            }
            putJsonArray("proxies") {
                proxies.forEach { proxy ->
                    addJsonObject {
                        put("name", proxy.name); put("type", proxy.type.configValue)
                        put("localIP", "127.0.0.1"); put("localPort", proxy.localPort.toInt())
                        put("remotePort", proxy.remotePort.toInt())
                        if (proxy.encryption || proxy.compression) {
                            putJsonObject("transport") {
                                put("useEncryption", proxy.encryption)
                                put("useCompression", proxy.compression)
                            }
                        }
                    }
                }
            }
        }.toString()
    }

    companion object {
        // clientJson() 固定输出 localIP = "127.0.0.1"，因此仅允许 IPv4 回环
        private val SUPPORTED_LOCAL_HOSTS = setOf("127.0.0.1", "localhost")

        private val UNSUPPORTED_TLS_FILE_FIELDS = setOf(
            "trustedcafile", "tls_trusted_ca_file",
            "certfile", "tls_cert_file",
            "keyfile", "tls_key_file",
            "servername", "tls_server_name",
        )

        private val UNSUPPORTED_TLS_BOOL_FIELDS = setOf(
            "disablecustomtlsfirstbyte", "disable_custom_tls_first_byte",
        )

        private val UNSUPPORTED_AUTH_SCOPE_FIELDS = setOf(
            "additionalscopes", "authenticate_heartbeats", "authenticate_new_work_conns",
        )

        /**
         * 严格解析面板导出的 frpc 配置文件（INI / TOML / JSON），支持各一条 TCP 和 UDP 隧道。
         * - 要求隧道已启用、未被 `start` 排除（精确匹配），并显式提供本地和远程端口。
         * - 保留 `tls_enable`/`transport.tls.enable` 与代理级 `useEncryption`/`useCompression`。
         * - 明确拒绝任何自定义 TLS 证书/CA 参数（即便文件名为 "false"）、附加认证范围（`additionalScopes`）、
         *   模板表达式、外部 `includes`、插件、非 TCP 的 frpc/frps 传输、非 Token 认证、
         *   非 `127.0.0.1` 转发、管理面板及专有参数。
         */
        fun parse(text: String): FrpConfig {
            val raw = text.trim()
            require(raw.isNotEmpty()) { "请粘贴非空的 FRP 配置文件" }
            require("{{" !in raw) { "配置不能包含 FRP 模板表达式" }
            val parsed = if (raw.startsWith("{")) parseJson(raw) else parseTomlOrIni(raw)
            parsed.validate()
            return parsed
        }

        private fun parseJson(raw: String): FrpConfig {
            val root = try {
                Json.parseToJsonElement(raw).jsonObject
            } catch (e: Exception) {
                throw IllegalArgumentException("JSON 配置格式无效：${e.message}")
            }
            checkForbiddenJsonRootKeys(root)
            val server = root.stringValueCI("serverAddr", "server_addr").orEmpty()
            val serverPort = root.portStringCI("serverPort", "server_port") ?: "7000"

            val authEl = root.entryCI("auth")
            if (authEl != null) {
                require(authEl is JsonObject) { "auth 必须为 JSON 对象" }
                val method = authEl.stringValueCI("method")
                require(method.isNullOrBlank() || method.equals("token", ignoreCase = true)) {
                    "内置 FRP 仅支持 token 认证，不支持 auth.method=$method"
                }
                val scopesEl = authEl.entryCI("additionalScopes")
                if (scopesEl != null) {
                    require(scopesEl is JsonArray && scopesEl.isEmpty()) {
                        "内置 FRP 暂不支持附加认证范围（auth.additionalScopes）"
                    }
                }
            }
            val authObj = authEl as? JsonObject
            val token = authObj?.stringValueCI("token") ?: root.stringValueCI("token").orEmpty()
            val user = root.stringValueCI("user").orEmpty()
            val publicHost = root.stringValueCI("publicHost", "public_host").orEmpty().trim()
            var tlsEnable = true

            val transportEl = root.entryCI("transport")
            if (transportEl != null) {
                require(transportEl is JsonObject) { "transport 必须为 JSON 对象" }
                val proto = transportEl.stringValueCI("protocol")
                require(proto.isNullOrBlank() || proto.equals("tcp", ignoreCase = true)) {
                    "内置 FRP 仅支持标准 TCP 传输协议，不支持 transport.protocol=$proto"
                }
                val tlsEl = transportEl.entryCI("tls")
                if (tlsEl != null) {
                    require(tlsEl is JsonObject) { "transport.tls 必须为 JSON 对象" }
                    checkUnsupportedJsonTlsKeys(tlsEl)
                    tlsEl.boolValueCI("enable")?.let { tlsEnable = it }
                }
            }
            val rootProto = root.stringValueCI("protocol")
            require(rootProto.isNullOrBlank() || rootProto.equals("tcp", ignoreCase = true)) {
                "内置 FRP 仅支持标准 TCP 传输协议，不支持 protocol=$rootProto"
            }
            root.boolValueCI("tls_enable", "tlsEnable")?.let { tlsEnable = it }

            // 上游 frp 对 start 按精确字符串匹配，绝不做 trim
            val startFilter: Set<String>? = root.entryCI("start")?.let { el ->
                when (el) {
                    is JsonArray -> el.map { item ->
                        (item as? JsonPrimitive)?.contentOrNull
                            ?: throw IllegalArgumentException("start 数组元素必须为字符串")
                    }.toSet().takeIf { it.isNotEmpty() }
                    is JsonPrimitive -> el.contentOrNull?.takeIf { it.isNotEmpty() }
                        ?.split(',')?.toSet()?.takeIf { it.isNotEmpty() }
                    else -> throw IllegalArgumentException("start 字段格式无效")
                }
            }

            val proxiesEl = root.entryCI("proxies")
                ?: throw IllegalArgumentException("配置缺少 proxies 隧道定义")
            require(proxiesEl is JsonArray) { "proxies 必须为数组" }
            require(proxiesEl.size in 1..2) {
                if (proxiesEl.isEmpty()) "配置未包含任何隧道（proxies 为空）"
                else "最多可导入一条 TCP 和一条 UDP 隧道（检测到 ${proxiesEl.size} 条）"
            }
            val proxies = proxiesEl.map { item ->
                val proxy = item as? JsonObject ?: throw IllegalArgumentException("隧道配置项格式无效")
                parseJsonProxy(proxy, publicHost, startFilter)
            }
            return FrpConfig(
                server = server.trim(),
                serverPort = serverPort.trim(),
                token = token,
                user = user.trim(),
                tlsEnable = tlsEnable,
            ).withProxies(proxies)
        }

        private fun parseJsonProxy(p: JsonObject, defaultPublicHost: String, startFilter: Set<String>?): FrpProxy {
            checkForbiddenProxyKeys(p.keys)
            require(p.boolValueCI("enabled") != false) { "该隧道已设为禁用（enabled=false），请启用后再导入" }
            val proxyType = p.stringValueCI("type")?.let(::parseProxyType) ?: FrpProxyType.TCP
            val localIp = p.stringValueCI("localIP", "local_ip")?.trim()
            validateLocalIp(localIp)

            val proxyName = p.stringValueCI("name")?.takeIf { it.isNotBlank() }
                ?: throw IllegalArgumentException("隧道缺少名称（name）")
            if (startFilter != null) {
                require(proxyName in startFilter) { "隧道「$proxyName」未包含在 start 启用列表中" }
            }
            val localPort = p.portStringCI("localPort", "local_port")
                ?: throw IllegalArgumentException("隧道缺少本地端口（localPort）")
            val remotePort = p.portStringCI("remotePort", "remote_port", "publicPort", "public_port")
                ?: throw IllegalArgumentException("隧道缺少远程端口（remotePort）")
            val publicHost = defaultPublicHost.ifBlank { p.stringValueCI("publicHost", "public_host").orEmpty().trim() }

            var proxyEncryption = p.boolValueCI("use_encryption", "useEncryption") ?: false
            var proxyCompression = p.boolValueCI("use_compression", "useCompression") ?: false
            val proxyTransportEl = p.entryCI("transport")
            if (proxyTransportEl != null) {
                require(proxyTransportEl is JsonObject) { "proxies.transport 必须为 JSON 对象" }
                proxyTransportEl.boolValueCI("useEncryption", "use_encryption")?.let { proxyEncryption = it }
                proxyTransportEl.boolValueCI("useCompression", "use_compression")?.let { proxyCompression = it }
            }

            return FrpProxy(
                name = proxyName.trim(),
                type = proxyType,
                localPort = localPort.trim(),
                remotePort = remotePort.trim(),
                publicHost = publicHost,
                encryption = proxyEncryption,
                compression = proxyCompression,
            )
        }

        private fun parseTomlOrIni(raw: String): FrpConfig {
            var server = ""
            var serverPort = "7000"
            var token = ""
            var user = ""
            var publicHost = ""
            var tlsEnable = true
            var startFilter: Set<String>? = null

            // section: "common", "auth", "transport", "transport.tls", "maybe_log", "proxy", "proxy_transport", "proxy_sub"
            var section = "common"
            var pendingSectionHeader = ""
            val proxies = mutableListOf<FrpProxy>()
            val seenKeysBySection = mutableMapOf<String, MutableSet<String>>()
            var currentSectionId = "common"

            fun recordKey(canonical: String, display: String) {
                val set = seenKeysBySection.getOrPut(currentSectionId) { mutableSetOf() }
                require(set.add(canonical)) { "配置包含重复字段：$display" }
            }

            fun enterProxySection(nameHint: String?) {
                require(proxies.size < 2) { "最多可导入一条 TCP 和一条 UDP 隧道" }
                proxies += FrpProxy(nameHint.orEmpty())
                section = "proxy"
                currentSectionId = "proxy#${proxies.size}"
            }

            fun updateProxy(update: (FrpProxy) -> FrpProxy) {
                proxies[proxies.lastIndex] = update(proxies.last())
            }

            fun applyAuthField(fieldLower: String, rawVal: String, rawName: String) {
                recordKey("auth.$fieldLower", rawName)
                if (fieldLower in UNSUPPORTED_AUTH_SCOPE_FIELDS) {
                    val items = parseStringListExact(rawVal)
                    val isTruthyBool = rawVal.trim().equals("true", ignoreCase = true)
                    if (!items.isNullOrEmpty() || isTruthyBool) {
                        throw IllegalArgumentException("内置 FRP 暂不支持附加认证范围（$rawName）")
                    }
                    return
                }
                val value = parseScalarValue(rawVal)
                when (fieldLower) {
                    "method" -> require(value.isBlank() || value.equals("token", ignoreCase = true)) {
                        "内置 FRP 仅支持 token 认证，不支持 auth.method=$value"
                    }
                    "token" -> token = value
                    else -> {
                        if (fieldLower.contains("oidc")) {
                            throw IllegalArgumentException("内置 FRP 仅支持 token 认证，不支持 OIDC 配置")
                        }
                    }
                }
            }

            fun applyTransportField(fieldLower: String, value: String, rawName: String) {
                recordKey("transport.$fieldLower", rawName)
                val leaf = fieldLower.substringAfterLast('.')
                if (fieldLower.startsWith("tls.")) {
                    if (leaf in UNSUPPORTED_TLS_FILE_FIELDS && value.isNotEmpty()) {
                        throw IllegalArgumentException("内置 FRP 暂不支持自定义 TLS 证书/CA 校验参数（$rawName）")
                    }
                    if (leaf in UNSUPPORTED_TLS_BOOL_FIELDS && parseBooleanStrict(value, rawName)) {
                        throw IllegalArgumentException("内置 FRP 暂不支持自定义 TLS 握手参数（$rawName）")
                    }
                }
                when (fieldLower) {
                    "protocol" -> require(value.isBlank() || value.equals("tcp", ignoreCase = true)) {
                        "内置 FRP 仅支持标准 TCP 传输协议，不支持 transport.protocol=$value"
                    }
                    "tls.enable" -> {
                        tlsEnable = parseBooleanStrict(value, rawName)
                    }
                }
            }

            fun applyProxyTransportField(fieldLower: String, value: String, rawName: String) {
                recordKey("proxy.transport.$fieldLower", rawName)
                when (fieldLower) {
                    "useencryption", "use_encryption" -> updateProxy { it.copy(encryption = parseBooleanStrict(value, rawName)) }
                    "usecompression", "use_compression" -> updateProxy { it.copy(compression = parseBooleanStrict(value, rawName)) }
                }
            }

            for (rawLine in raw.lineSequence()) {
                val trimmed = rawLine.trim()
                if (trimmed.isEmpty() || trimmed.startsWith("#") || trimmed.startsWith(";")) continue

                val headerLine = stripHeaderComment(trimmed)
                if (headerLine.startsWith("[[") && headerLine.endsWith("]]")) {
                    val segments = parseKeySegments(headerLine.substring(2, headerLine.length - 2))
                    val joined = segments.joinToString(".") { it.lowercase() }
                    when {
                        joined == "proxies" -> enterProxySection(null)
                        joined.contains("plugin") -> throw IllegalArgumentException("不支持含 FRP 插件的配置")
                        else -> throw IllegalArgumentException("不支持的配置段：[[${segments.joinToString(".")}]]")
                    }
                    continue
                }

                if (headerLine.startsWith("[") && headerLine.endsWith("]")) {
                    val inner = headerLine.substring(1, headerLine.length - 1).trim()
                    val segments = parseKeySegments(inner)
                    val joined = segments.joinToString(".") { it.lowercase() }
                    when {
                        joined == "common" -> {
                            section = "common"; currentSectionId = "common"
                        }
                        joined == "auth" -> {
                            section = "auth"; currentSectionId = "common"
                        }
                        joined == "transport" -> {
                            section = "transport"; currentSectionId = "common"
                        }
                        joined == "transport.tls" -> {
                            section = "transport.tls"; currentSectionId = "common"
                        }
                        joined == "webserver" || joined.startsWith("webserver.") -> {
                            throw IllegalArgumentException("不支持管理面板配置（webServer）")
                        }
                        joined.contains("plugin") -> {
                            throw IllegalArgumentException("不支持含 FRP 插件的配置")
                        }
                        joined == "proxies.transport" -> {
                            require(proxies.isNotEmpty()) { "检测到无效的代理子表：[$inner]" }
                            section = "proxy_transport"
                            currentSectionId = "proxy#${proxies.size}"
                        }
                        joined.startsWith("proxies.") -> {
                            require(proxies.isNotEmpty()) { "检测到无效的代理子表：[$inner]" }
                            section = "proxy_sub"
                            currentSectionId = "proxy#${proxies.size}.$joined"
                        }
                        joined == "log" || joined.startsWith("log.") -> {
                            section = "maybe_log"
                            pendingSectionHeader = inner
                            currentSectionId = "maybe_log"
                        }
                        else -> enterProxySection(inner)
                    }
                    continue
                }

                val eqIdx = findAssignmentOperator(trimmed)
                require(eqIdx > 0) { "无法识别的配置行：$trimmed" }
                val rawKey = trimmed.substring(0, eqIdx).trim()
                val rawVal = trimmed.substring(eqIdx + 1).trim()
                val keySegments = parseKeySegments(rawKey)
                val keyJoined = keySegments.joinToString(".") { it.lowercase() }

                checkForbiddenTextKey(keySegments, rawKey)

                if (section == "maybe_log" && keyJoined in setOf(
                        "type", "local_ip", "localip", "local_port", "localport",
                        "remote_port", "remoteport", "public_port", "publicport",
                    )
                ) {
                    enterProxySection(pendingSectionHeader)
                }

                if (rawVal.startsWith("{")) {
                    val tableEntries = parseInlineTableRaw(rawVal)
                    when {
                        section == "common" && keyJoined == "auth" -> {
                            for ((subK, subRawV) in tableEntries) {
                                applyAuthField(subK.lowercase(), subRawV, "auth.$subK")
                            }
                            continue
                        }
                        section == "common" && keyJoined == "transport" -> {
                            for ((subK, subRawV) in tableEntries) {
                                applyTransportField(subK.lowercase(), parseScalarValue(subRawV), "transport.$subK")
                            }
                            continue
                        }
                        section == "transport" && keyJoined == "tls" -> {
                            for ((subK, subRawV) in tableEntries) {
                                applyTransportField("tls.${subK.lowercase()}", parseScalarValue(subRawV), "transport.tls.$subK")
                            }
                            continue
                        }
                        section == "proxy" && keyJoined == "transport" -> {
                            for ((subK, subRawV) in tableEntries) {
                                applyProxyTransportField(subK.lowercase(), parseScalarValue(subRawV), "proxies.transport.$subK")
                            }
                            continue
                        }
                        else -> throw IllegalArgumentException("不支持的内联表字段：$rawKey")
                    }
                }

                if (section == "common" && keyJoined == "proxies") {
                    throw IllegalArgumentException("不支持内联数组 proxies = [...]，请使用标准 [[proxies]] 配置段")
                }

                if (section == "common" && keyJoined == "start") {
                    recordKey("start", rawKey)
                    startFilter = parseStringListExact(rawVal)
                    continue
                }

                if (section == "common" && (keyJoined == "auth.additionalscopes" || keyJoined in UNSUPPORTED_AUTH_SCOPE_FIELDS)) {
                    applyAuthField(keyJoined.removePrefix("auth."), rawVal, rawKey)
                    continue
                }
                if (section == "auth" && keyJoined in UNSUPPORTED_AUTH_SCOPE_FIELDS) {
                    applyAuthField(keyJoined, rawVal, rawKey)
                    continue
                }

                val value = parseScalarValue(rawVal)

                when (section) {
                    "common" -> {
                        val lastSeg = keySegments.lastOrNull()?.lowercase().orEmpty()
                        if ((lastSeg in UNSUPPORTED_TLS_FILE_FIELDS || keyJoined in UNSUPPORTED_TLS_FILE_FIELDS) && value.isNotEmpty()) {
                            throw IllegalArgumentException("内置 FRP 暂不支持自定义 TLS 证书/CA 校验参数（$rawKey）")
                        }
                        if ((lastSeg in UNSUPPORTED_TLS_BOOL_FIELDS || keyJoined in UNSUPPORTED_TLS_BOOL_FIELDS) && parseBooleanStrict(value, rawKey)) {
                            throw IllegalArgumentException("内置 FRP 暂不支持自定义 TLS 握手参数（$rawKey）")
                        }
                        when (keyJoined) {
                            "serveraddr", "server_addr" -> { recordKey("server", rawKey); server = value }
                            "serverport", "server_port" -> { recordKey("serverPort", rawKey); serverPort = value }
                            "token", "auth.token" -> applyAuthField("token", rawVal, rawKey)
                            "auth.method", "authentication_method" -> applyAuthField("method", rawVal, rawKey)
                            "user" -> { recordKey("user", rawKey); user = value }
                            "publichost", "public_host" -> { recordKey("publicHost", rawKey); publicHost = value }
                            "protocol", "transport.protocol" -> applyTransportField("protocol", value, rawKey)
                            "tls_enable", "transport.tls.enable" -> applyTransportField("tls.enable", value, rawKey)
                            else -> {
                                if (keyJoined.startsWith("auth.oidc") || keyJoined.startsWith("oidc_")) {
                                    throw IllegalArgumentException("内置 FRP 仅支持 token 认证，不支持 OIDC 配置")
                                }
                                if (keyJoined.startsWith("admin_") || keyJoined.startsWith("webserver.")) {
                                    throw IllegalArgumentException("不支持管理面板配置（$rawKey）")
                                }
                                recordKey(keyJoined, rawKey)
                            }
                        }
                    }

                    "auth" -> applyAuthField(keyJoined, rawVal, rawKey)
                    "transport" -> applyTransportField(keyJoined, value, rawKey)
                    "transport.tls" -> applyTransportField("tls.$keyJoined", value, rawKey)
                    "maybe_log" -> recordKey("log.$keyJoined", rawKey)
                    "proxy_transport" -> applyProxyTransportField(keyJoined, value, rawKey)
                    "proxy_sub" -> recordKey(keyJoined, rawKey)

                    "proxy" -> when (keyJoined) {
                        "name" -> { recordKey("name", rawKey); updateProxy { it.copy(name = value) } }
                        "enabled" -> {
                            recordKey("enabled", rawKey)
                            require(parseBooleanStrict(value, rawKey)) {
                                "该隧道已设为禁用（enabled=false），请启用后再导入"
                            }
                        }
                        "type" -> {
                            recordKey("type", rawKey)
                            updateProxy { it.copy(type = parseProxyType(value)) }
                        }
                        "localip", "local_ip" -> {
                            recordKey("localIp", rawKey)
                            validateLocalIp(value)
                        }
                        "localport", "local_port" -> { recordKey("localPort", rawKey); updateProxy { it.copy(localPort = value) } }
                        "remoteport", "remote_port", "publicport", "public_port" -> {
                            recordKey("remotePort", rawKey)
                            updateProxy { it.copy(remotePort = value) }
                        }
                        "publichost", "public_host" -> {
                            recordKey("publicHost", rawKey)
                            updateProxy { it.copy(publicHost = value) }
                        }
                        "use_encryption", "useencryption", "transport.useencryption" ->
                            applyProxyTransportField("useencryption", value, rawKey)
                        "use_compression", "usecompression", "transport.usecompression" ->
                            applyProxyTransportField("usecompression", value, rawKey)
                        else -> recordKey(keyJoined, rawKey)
                    }
                }
            }

            require(server.isNotBlank()) {
                "未能识别节点地址（serverAddr / server_addr），请粘贴完整配置"
            }
            require(proxies.isNotEmpty()) { "配置未包含有效隧道（缺少 [[proxies]] 或 INI 隧道段）" }
            val parsedProxies = proxies.map { proxy ->
                require(proxy.name.isNotBlank()) { "隧道缺少名称（name）" }
                startFilter?.let { require(proxy.name in it) { "隧道「${proxy.name}」未包含在 start 启用列表中" } }
                require(proxy.localPort.isNotBlank()) { "隧道缺少本地端口（localPort / local_port）" }
                require(proxy.remotePort.isNotBlank()) { "隧道缺少远程端口（remotePort / remote_port）" }
                proxy.copy(
                    name = proxy.name.trim(),
                    localPort = proxy.localPort.trim(),
                    remotePort = proxy.remotePort.trim(),
                    publicHost = publicHost.ifBlank { proxy.publicHost }.trim(),
                )
            }

            return FrpConfig(
                server = server.trim(),
                serverPort = serverPort.trim(),
                token = token,
                user = user.trim(),
                tlsEnable = tlsEnable,
            ).withProxies(parsedProxies)
        }

        private fun FrpConfig.withProxies(proxies: List<FrpProxy>): FrpConfig {
            val first = proxies.first()
            return copy(
                proxyName = first.name,
                proxyType = first.type,
                localPort = first.localPort,
                remotePort = first.remotePort,
                publicHost = first.publicHost,
                proxyEncryption = first.encryption,
                proxyCompression = first.compression,
                secondProxy = proxies.getOrNull(1),
            )
        }

        private fun parseProxyType(value: String): FrpProxyType =
            FrpProxyType.entries.firstOrNull { it.configValue.equals(value, ignoreCase = true) }
                ?: throw IllegalArgumentException("内置 FRP 支持 TCP 或 UDP 隧道，无法导入 type=$value")

        private fun parseBooleanStrict(value: String, field: String): Boolean = when (value.lowercase()) {
            "true" -> true
            "false" -> false
            else -> throw IllegalArgumentException("字段 $field 需要布尔值 true / false，收到：$value")
        }

        /** 解析 TOML 数组或 INI 逗号列表；对引号内字符串保留精确空格（与 frp 上游 FilterClientConfigurers 一致）。 */
        private fun parseStringListExact(rawVal: String): Set<String>? {
            val clean = stripHeaderComment(rawVal).trim()
            if (clean.isEmpty()) return null
            val items = if (clean.startsWith("[") && clean.endsWith("]")) {
                val inner = clean.substring(1, clean.length - 1).trim()
                if (inner.isEmpty()) emptyList()
                else splitTopLevelComma(inner).map { parseScalarValue(it) }
            } else {
                splitTopLevelComma(clean).map { token ->
                    val t = token.trim()
                    if (t.startsWith("\"") || t.startsWith("'")) parseScalarValue(t) else t
                }
            }
            return items.toSet().takeIf { it.isNotEmpty() }
        }

        private fun splitTopLevelComma(body: String): List<String> {
            val parts = mutableListOf<String>()
            val cur = StringBuilder()
            var inDouble = false
            var inSingle = false
            var escaped = false
            var depth = 0
            for (ch in body) {
                if (escaped) {
                    cur.append(ch)
                    escaped = false
                    continue
                }
                when {
                    inDouble && ch == '\\' -> { cur.append(ch); escaped = true }
                    inDouble && ch == '"' -> { cur.append(ch); inDouble = false }
                    inSingle && ch == '\'' -> { cur.append(ch); inSingle = false }
                    !inDouble && !inSingle && ch == '"' -> { cur.append(ch); inDouble = true }
                    !inDouble && !inSingle && ch == '\'' -> { cur.append(ch); inSingle = true }
                    !inDouble && !inSingle && (ch == '{' || ch == '[') -> { cur.append(ch); depth++ }
                    !inDouble && !inSingle && (ch == '}' || ch == ']') -> { cur.append(ch); depth-- }
                    !inDouble && !inSingle && depth == 0 && ch == ',' -> {
                        parts.add(cur.toString().trim())
                        cur.clear()
                    }
                    else -> cur.append(ch)
                }
            }
            if (cur.isNotBlank()) parts.add(cur.toString().trim())
            return parts
        }

        private fun validateLocalIp(localIp: String?) {
            if (localIp.isNullOrBlank()) return
            require(localIp.lowercase() in SUPPORTED_LOCAL_HOSTS) {
                "内置 FRP 固定转发到本机 127.0.0.1，不支持 localIP=$localIp"
            }
        }

        private fun checkForbiddenJsonRootKeys(root: JsonObject) {
            for ((k, v) in root) {
                val lower = k.lowercase()
                require(lower != "includes") { "不支持引用外部配置文件（includes）" }
                require(lower != "webserver" && !lower.startsWith("admin_")) { "不支持管理面板配置（$k）" }
                require(lower != "sakura_mode" && !lower.startsWith("sakura_")) {
                    "内置为标准 frpc，不支持 SakuraFrp 专有参数（$k）"
                }
                if (lower in UNSUPPORTED_TLS_FILE_FIELDS) {
                    val str = (v as? JsonPrimitive)?.contentOrNull.orEmpty()
                    require(str.isEmpty()) { "内置 FRP 暂不支持自定义 TLS 证书/CA 校验参数（$k）" }
                }
                if (lower in UNSUPPORTED_TLS_BOOL_FIELDS) {
                    require((v as? JsonPrimitive)?.booleanOrNull != true) { "内置 FRP 暂不支持自定义 TLS 握手参数（$k）" }
                }
                if (lower in UNSUPPORTED_AUTH_SCOPE_FIELDS) {
                    require((v as? JsonPrimitive)?.booleanOrNull != true) { "内置 FRP 暂不支持附加认证范围（$k）" }
                }
            }
        }

        private fun checkUnsupportedJsonTlsKeys(tls: JsonObject) {
            for ((k, v) in tls) {
                val lower = k.lowercase()
                if (lower in UNSUPPORTED_TLS_FILE_FIELDS) {
                    val str = (v as? JsonPrimitive)?.contentOrNull.orEmpty()
                    require(str.isEmpty()) { "内置 FRP 暂不支持自定义 TLS 证书/CA 校验参数（transport.tls.$k）" }
                }
                if (lower in UNSUPPORTED_TLS_BOOL_FIELDS) {
                    require((v as? JsonPrimitive)?.booleanOrNull != true) {
                        "内置 FRP 暂不支持自定义 TLS 握手参数（transport.tls.$k）"
                    }
                }
            }
        }

        private fun checkForbiddenProxyKeys(keys: Set<String>) {
            for (k in keys) {
                val lower = k.lowercase()
                require(lower != "plugin" && !lower.startsWith("plugin.")) { "不支持含 FRP 插件的配置" }
            }
        }

        private fun checkForbiddenTextKey(segments: List<String>, rawKey: String) {
            val lowers = segments.map { it.lowercase() }
            require(lowers.none { it == "includes" }) { "不支持引用外部配置文件（includes）" }
            require(lowers.none { it == "plugin" || it.startsWith("plugin_") }) { "不支持含 FRP 插件的配置" }
            require(lowers.none { it == "sakura_mode" || it.startsWith("sakura_") }) {
                "内置为标准 frpc，不支持 SakuraFrp 专有参数（$rawKey）"
            }
            require(lowers.none { it == "webserver" || it.startsWith("admin_") }) {
                "不支持管理面板配置（$rawKey）"
            }
        }

        private fun stripHeaderComment(line: String): String {
            var inDouble = false
            var inSingle = false
            var escaped = false
            for (i in line.indices) {
                val ch = line[i]
                if (escaped) {
                    escaped = false
                    continue
                }
                when {
                    inDouble && ch == '\\' -> escaped = true
                    inDouble && ch == '"' -> inDouble = false
                    inSingle && ch == '\'' -> inSingle = false
                    !inDouble && !inSingle && ch == '"' -> inDouble = true
                    !inDouble && !inSingle && ch == '\'' -> inSingle = true
                    !inDouble && !inSingle && (ch == '#' || ch == ';') -> return line.substring(0, i).trim()
                }
            }
            return line
        }

        private fun findAssignmentOperator(line: String): Int {
            var inDouble = false
            var inSingle = false
            var escaped = false
            for (i in line.indices) {
                val ch = line[i]
                if (escaped) {
                    escaped = false
                    continue
                }
                when {
                    inDouble && ch == '\\' -> escaped = true
                    inDouble && ch == '"' -> inDouble = false
                    inSingle && ch == '\'' -> inSingle = false
                    !inDouble && !inSingle && ch == '"' -> inDouble = true
                    !inDouble && !inSingle && ch == '\'' -> inSingle = true
                    !inDouble && !inSingle && ch == '=' -> return i
                }
            }
            return -1
        }

        private fun parseKeySegments(rawKey: String): List<String> {
            val out = mutableListOf<String>()
            val cur = StringBuilder()
            var inDouble = false
            var inSingle = false
            var escaped = false
            for (ch in rawKey.trim()) {
                if (escaped) {
                    cur.append(ch)
                    escaped = false
                    continue
                }
                when {
                    inDouble && ch == '\\' -> escaped = true
                    inDouble && ch == '"' -> inDouble = false
                    inSingle && ch == '\'' -> inSingle = false
                    !inDouble && !inSingle && ch == '"' -> inDouble = true
                    !inDouble && !inSingle && ch == '\'' -> inSingle = true
                    !inDouble && !inSingle && ch == '.' -> {
                        out.add(cur.toString().trim())
                        cur.clear()
                    }
                    else -> cur.append(ch)
                }
            }
            out.add(cur.toString().trim())
            return out.filter { it.isNotEmpty() }
        }

        private fun parseInlineTableRaw(raw: String): List<Pair<String, String>> {
            val clean = stripHeaderComment(raw)
            require(clean.startsWith("{") && clean.endsWith("}")) { "内联表语法无效：$raw" }
            val body = clean.substring(1, clean.length - 1).trim()
            if (body.isEmpty()) return emptyList()
            val parts = splitTopLevelComma(body)
            val result = mutableListOf<Pair<String, String>>()
            for (part in parts) {
                val idx = findAssignmentOperator(part)
                require(idx > 0) { "内联表条目无效：$part" }
                val k = parseKeySegments(part.substring(0, idx)).joinToString(".")
                val vRaw = part.substring(idx + 1).trim()
                if (vRaw.startsWith("{")) {
                    for ((nk, nv) in parseInlineTableRaw(vRaw)) {
                        result.add("$k.$nk" to nv)
                    }
                } else {
                    result.add(k to vRaw)
                }
            }
            return result
        }

        private fun parseScalarValue(rawValue: String): String {
            val s = rawValue.trim()
            if (s.isEmpty()) return ""
            if (s.startsWith("\"")) {
                val sb = StringBuilder()
                var i = 1
                while (i < s.length) {
                    val ch = s[i]
                    if (ch == '\\' && i + 1 < s.length) {
                        val next = s[i + 1]
                        when (next) {
                            'n' -> { sb.append('\n'); i += 2 }
                            'r' -> { sb.append('\r'); i += 2 }
                            't' -> { sb.append('\t'); i += 2 }
                            'b' -> { sb.append('\b'); i += 2 }
                            'f' -> { sb.append('\u000C'); i += 2 }
                            '"' -> { sb.append('"'); i += 2 }
                            '\\' -> { sb.append('\\'); i += 2 }
                            'u' -> {
                                require(i + 6 <= s.length) { "字符串 Unicode 转义不完整" }
                                val code = s.substring(i + 2, i + 6).toInt(16)
                                sb.append(code.toChar())
                                i += 6
                            }
                            'U' -> {
                                require(i + 10 <= s.length) { "字符串 Unicode 转义不完整" }
                                val codePoint = s.substring(i + 2, i + 10).toInt(16)
                                sb.append(Character.toChars(codePoint))
                                i += 10
                            }
                            else -> { sb.append(next); i += 2 }
                        }
                    } else if (ch == '"') {
                        val trailing = s.substring(i + 1).trim()
                        require(trailing.isEmpty() || trailing.startsWith("#") || trailing.startsWith(";")) {
                            "字符串结尾存在多余内容：$trailing"
                        }
                        return sb.toString()
                    } else {
                        sb.append(ch)
                        i++
                    }
                }
                throw IllegalArgumentException("字符串缺少闭合双引号")
            }
            if (s.startsWith("'")) {
                val end = s.indexOf('\'', startIndex = 1)
                require(end > 0) { "字符串缺少闭合单引号" }
                val trailing = s.substring(end + 1).trim()
                require(trailing.isEmpty() || trailing.startsWith("#") || trailing.startsWith(";")) {
                    "字符串结尾存在多余内容：$trailing"
                }
                return s.substring(1, end)
            }
            val commentIdx = Regex("\\s+[#;]").find(s)?.range?.first
            return (if (commentIdx != null) s.substring(0, commentIdx) else s).trim()
        }

        private fun JsonObject.entryCI(vararg names: String): JsonElement? {
            for (n in names) {
                this[n]?.let { return it }
            }
            val lowerNames = names.map { it.lowercase() }.toSet()
            val match = keys.firstOrNull { it.lowercase() in lowerNames }
            return match?.let { this[it] }
        }

        private fun JsonObject.stringValueCI(vararg names: String): String? =
            (entryCI(*names) as? JsonPrimitive)?.contentOrNull

        private fun JsonObject.boolValueCI(vararg names: String): Boolean? =
            (entryCI(*names) as? JsonPrimitive)?.booleanOrNull

        private fun JsonObject.portStringCI(vararg names: String): String? {
            val prim = entryCI(*names) as? JsonPrimitive ?: return null
            return prim.intOrNull?.toString() ?: prim.contentOrNull?.trim()?.takeIf { it.isNotEmpty() }
        }
    }
}
