package com.mcmobile.server.core.frp

import org.junit.Assert.assertEquals
import org.junit.Test

class FrpTunnelStatusTest {
    @Test fun eachProxyResponseUpdatesOnlyTheNamedTunnel() {
        val tcp = FrpTunnelStatus("geyser-tcp", FrpProxyType.TCP, "frp.example.com:35129")
        val udp = FrpTunnelStatus("geyser-udp", FrpProxyType.UDP, "frp.example.com:35129")
        val pending = listOf(tcp, udp)

        val first = pending.recordProxyResponse("[I] [client/control.go:160] [abcd] [geyser-tcp] start proxy success")
        assertEquals(listOf(FrpRegistration.REGISTERED, FrpRegistration.PENDING), first.map { it.registration })

        val partial = first.recordProxyResponse("[W] [client/control.go:158] [abcd] [geyser-udp] start error: port already used")
        assertEquals(listOf(FrpRegistration.REGISTERED, FrpRegistration.FAILED), partial.map { it.registration })
        assertEquals(partial, partial.recordProxyResponse("[I] [client/control.go:160] [abcd] [other] start proxy success"))

        val ready = partial.recordProxyResponse("[I] [client/control.go:160] [abcd] [geyser-udp] start proxy success")
        assertEquals(listOf(FrpRegistration.REGISTERED, FrpRegistration.REGISTERED), ready.map { it.registration })
    }
}
