package com.mcmobile.server.core.frp

enum class FrpRegistration(val label: String) {
    PENDING("等待注册"),
    REGISTERED("已注册"),
    FAILED("注册失败"),
}

data class FrpTunnelStatus(
    val name: String,
    val type: FrpProxyType,
    val address: String,
    val registration: FrpRegistration = FrpRegistration.PENDING,
)

private val proxyResponse = Regex("""\[([a-zA-Z0-9_-]+)] (start proxy success$|start error:)""")

internal fun List<FrpTunnelStatus>.recordProxyResponse(line: String): List<FrpTunnelStatus> {
    val response = proxyResponse.find(line) ?: return this
    val (name, result) = response.destructured
    val registration = if (result == "start proxy success") FrpRegistration.REGISTERED else FrpRegistration.FAILED
    return map { tunnel -> if (tunnel.name == name) tunnel.copy(registration = registration) else tunnel }
}
