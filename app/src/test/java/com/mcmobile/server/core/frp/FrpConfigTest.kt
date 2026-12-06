package com.mcmobile.server.core.frp

import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.*
import org.junit.Assert.*
import org.junit.Test

class FrpConfigTest {
    @Test fun clientConfigurationPreservesSecretsAndUsesTcpLoopback() {
        val config = FrpConfig(server = "frp.example.com", token = "quote\"\\line\nsecret", localPort = "25566", remotePort = "30001")
        val json = Json.parseToJsonElement(config.clientJson()).jsonObject
        assertEquals(config.token, json["auth"]!!.jsonObject["token"]!!.jsonPrimitive.content)
        assertFalse(json["loginFailExit"]!!.jsonPrimitive.boolean)
        assertTrue(json["transport"]!!.jsonObject["tls"]!!.jsonObject["enable"]!!.jsonPrimitive.boolean)
        val proxy = json["proxies"]!!.jsonArray.single().jsonObject
        assertEquals("tcp", proxy["type"]!!.jsonPrimitive.content)
        assertEquals("127.0.0.1", proxy["localIP"]!!.jsonPrimitive.content)
        assertEquals(25566, proxy["localPort"]!!.jsonPrimitive.int)
        assertEquals(30001, proxy["remotePort"]!!.jsonPrimitive.int)
    }

    @Test fun savedConfigsDefaultToTcpAndPreserveSelectedUdp() {
        val oldConfig = Json.decodeFromString<FrpConfig>("""{"server":"frp.example.com"}""")
        assertEquals(FrpProxyType.TCP, oldConfig.proxyType)
        assertNull(oldConfig.secondProxy)

        val udpConfig = oldConfig.copy(proxyType = FrpProxyType.UDP)
        assertEquals(udpConfig, Json.decodeFromString<FrpConfig>(Json.encodeToString(udpConfig)))
    }

    @Test fun importsAndSavesTcpAndUdpForTheSamePort() {
        val ini = """
            [common]
            server_addr = frp.example.com
            [geyser-tcp]
            type = tcp
            local_port = 19132
            remote_port = 35129
            use_encryption = true
            [geyser-udp]
            type = udp
            local_port = 19132
            remote_port = 35129
            use_compression = true
        """.trimIndent()
        val toml = """
            serverAddr = "frp.example.com"
            start = ["geyser-tcp", "geyser-udp"]
            [[proxies]]
            name = "geyser-tcp"
            type = "tcp"
            localPort = 19132
            remotePort = 35129
            [proxies.transport]
            useEncryption = true
            [[proxies]]
            name = "geyser-udp"
            type = "udp"
            localPort = 19132
            remotePort = 35129
            [proxies.transport]
            useCompression = true
        """.trimIndent()
        val json = """
            {
              "serverAddr": "frp.example.com",
              "proxies": [
                {"name":"geyser-tcp","type":"tcp","localPort":19132,"remotePort":35129,"transport":{"useEncryption":true}},
                {"name":"geyser-udp","type":"udp","localPort":19132,"remotePort":35129,"transport":{"useCompression":true}}
              ]
            }
        """.trimIndent()

        listOf(ini, toml, json).forEach { input ->
            val config = FrpConfig.parse(input)
            val saved = Json.decodeFromString<FrpConfig>(Json.encodeToString(config))
            assertEquals(config, saved)
            assertEquals(
                listOf(
                    FrpProxy("geyser-tcp", FrpProxyType.TCP, "19132", "35129", encryption = true),
                    FrpProxy("geyser-udp", FrpProxyType.UDP, "19132", "35129", compression = true),
                ),
                saved.proxies,
            )
            val runtime = Json.parseToJsonElement(saved.clientJson()).jsonObject
            val proxies = runtime.getValue("proxies").jsonArray.map { it.jsonObject }
            assertEquals(listOf("tcp", "udp"), proxies.map { it.getValue("type").jsonPrimitive.content })
            assertEquals(listOf(19132, 19132), proxies.map { it.getValue("localPort").jsonPrimitive.int })
            assertEquals(listOf(35129, 35129), proxies.map { it.getValue("remotePort").jsonPrimitive.int })
            assertEquals(listOf(true, false), proxies.map { it.getValue("transport").jsonObject.getValue("useEncryption").jsonPrimitive.boolean })
            assertEquals(listOf(false, true), proxies.map { it.getValue("transport").jsonObject.getValue("useCompression").jsonPrimitive.boolean })
        }
    }

    @Test fun validatesBothTunnelNamesAndPorts() {
        val second = FrpProxy("geyser-udp", FrpProxyType.UDP, "19133", "35130")
        val config = FrpConfig(server = "frp.example.com", secondProxy = second)
        config.validate()
        listOf(
            second.copy(name = config.proxyName),
            second.copy(type = FrpProxyType.TCP),
            second.copy(localPort = "0"),
            second.copy(remotePort = "65536"),
        ).forEach { invalid ->
            assertThrows(IllegalArgumentException::class.java) { config.copy(secondProxy = invalid).validate() }
        }
    }

    @Test fun udpImportsPreserveTheProxyTypeInRuntimeConfig() {
        val inputs = listOf(
            """
            [common]
            server_addr = frp.example.com
            tls_enable = false
            [game]
            type = udp
            local_port = 19132
            remote_port = 40001
            """.trimIndent(),
            """
            serverAddr = "frp.example.com"
            transport.tls.enable = false
            [[proxies]]
            name = "game"
            type = "udp"
            localPort = 19132
            remotePort = 40001
            """.trimIndent(),
            """
            {
              "serverAddr": "frp.example.com",
              "transport": {"protocol": "tcp", "tls": {"enable": false}},
              "proxies": [{"name": "game", "type": "udp", "localPort": 19132, "remotePort": 40001}]
            }
            """.trimIndent(),
        )

        inputs.forEach { input ->
            val config = FrpConfig.parse(input)
            assertEquals(FrpProxyType.UDP, config.proxyType)
            val json = Json.parseToJsonElement(config.clientJson()).jsonObject
            assertFalse(json["transport"]!!.jsonObject["tls"]!!.jsonObject["enable"]!!.jsonPrimitive.boolean)
            val proxy = json["proxies"]!!.jsonArray.single().jsonObject
            assertEquals("udp", proxy["type"]!!.jsonPrimitive.content)
            assertEquals("127.0.0.1", proxy["localIP"]!!.jsonPrimitive.content)
            assertEquals(19132, proxy["localPort"]!!.jsonPrimitive.int)
            assertEquals(40001, proxy["remotePort"]!!.jsonPrimitive.int)
        }
    }

    @Test fun rejectsInvalidPortsAndHosts() {
        val valid = FrpConfig(server = "frp.example.com")
        listOf("0", "65536", "", "-1", "abc", "7000.0").forEach { bad ->
            listOf(valid.copy(serverPort = bad), valid.copy(localPort = bad), valid.copy(remotePort = bad)).forEach {
                assertThrows(IllegalArgumentException::class.java) { it.validate() }
            }
        }
        listOf("", "https://example.com", "host name", "example.com/path", "example.com:7000").forEach {
            assertThrows(IllegalArgumentException::class.java) { valid.copy(server = it).validate() }
        }
        assertThrows(IllegalArgumentException::class.java) { valid.copy(token = "{{ .Envs.SECRET }}").validate() }
    }

    @Test fun formatsPublicAddressAndIpv6() {
        assertEquals("frp.example.com:25565", FrpConfig(server = "frp.example.com").address)
        val config = FrpConfig(server = "::1", publicHost = "2001:db8::2", remotePort = "30000")
        config.validate()
        assertEquals("[2001:db8::2]:30000", config.address)
        assertEquals("play.example.com:30000", config.copy(publicHost = "play.example.com").address)
    }

    @Test fun parsesIniTomlAndJsonConfigsIntoValidatedTcpConfig() {
        val ini = """
            # ChmlFrp style INI
            [common]
            server_addr = frp-node.example.com
            server_port = 7000
            token = my#secret
            user = player1

            [mc_survival]
            type = tcp
            local_ip = 127.0.0.1
            local_port = 25566
            remote_port = 31234
        """.trimIndent()
        val fromIni = FrpConfig.parse(ini)
        assertEquals("frp-node.example.com", fromIni.server)
        assertEquals("7000", fromIni.serverPort)
        assertEquals("my#secret", fromIni.token)
        assertEquals("player1", fromIni.user)
        assertEquals("mc_survival", fromIni.proxyName)
        assertEquals("25566", fromIni.localPort)
        assertEquals("31234", fromIni.remotePort)

        val toml = """
            serverAddr = "frp.toml.example.com"
            serverPort = 7443 # custom port
            user = "u2"
            auth = { method = "token", token = "tok#en\"1\u0062" }

            [[proxies]] # export note
            name = "world_1"
            type = "tcp"
            localIP = "127.0.0.1"
            localPort = 25567
            remotePort = 40001
        """.trimIndent()
        val fromToml = FrpConfig.parse(toml)
        assertEquals("frp.toml.example.com", fromToml.server)
        assertEquals("7443", fromToml.serverPort)
        assertEquals("tok#en\"1b", fromToml.token)
        assertEquals("world_1", fromToml.proxyName)
        assertEquals("25567", fromToml.localPort)
        assertEquals("40001", fromToml.remotePort)

        val iniLogProxy = """
            [common]
            server_addr = frp.example.com
            server_port = 7000

            [log]
            type = tcp
            local_port = 25565
            remote_port = 31000
        """.trimIndent()
        val fromIniLog = FrpConfig.parse(iniLogProxy)
        assertEquals("log", fromIniLog.proxyName)
        assertEquals("31000", fromIniLog.remotePort)

        val json = """
            {
              "serverAddr": "frp.json.example.com",
              "serverPort": 7001,
              "auth": { "method": "token", "token": "json-secret" },
              "proxies": [
                { "name": "json_mc", "type": "tcp", "localIP": "127.0.0.1", "localPort": 25568, "remotePort": 45000 }
              ]
            }
        """.trimIndent()
        val fromJson = FrpConfig.parse(json)
        assertEquals("frp.json.example.com", fromJson.server)
        assertEquals("7001", fromJson.serverPort)
        assertEquals("json-secret", fromJson.token)
        assertEquals("json_mc", fromJson.proxyName)
        assertEquals("25568", fromJson.localPort)
        assertEquals("45000", fromJson.remotePort)
        assertTrue(fromJson.tlsEnable)

        // ChmlFrp v0.7.5 INI（默认 tls_enable = false）与 v0.8.0 TOML（含 [proxies.transport] 子表）
        val chmlIni = """
            [common]
            server_addr = chml.example.com
            server_port = 7000
            tls_enable = false
            user = chml_user
            token = chml_token

            [mc_chml]
            type = tcp
            local_ip = 127.0.0.1
            local_port = 25565
            remote_port = 32100
        """.trimIndent()
        val fromChmlIni = FrpConfig.parse(chmlIni)
        assertFalse(fromChmlIni.tlsEnable)
        val chmlIniJson = Json.parseToJsonElement(fromChmlIni.clientJson()).jsonObject
        assertFalse(chmlIniJson["transport"]!!.jsonObject["tls"]!!.jsonObject["enable"]!!.jsonPrimitive.boolean)

        val chmlToml = """
            serverAddr = "chml.example.com"
            serverPort = 7000
            user = "chml_user"
            auth.method = "token"
            auth.token = "chml_token"
            transport.tls.enable = false
            start = ["mc_chml"]

            [[proxies]]
            name = "mc_chml"
            type = "tcp"
            localIP = "127.0.0.1"
            localPort = 25565
            remotePort = 32101

            [proxies.transport]
            useEncryption = true
            useCompression = true
        """.trimIndent()
        val fromChmlToml = FrpConfig.parse(chmlToml)
        assertEquals("mc_chml", fromChmlToml.proxyName)
        assertEquals("32101", fromChmlToml.remotePort)
        assertFalse(fromChmlToml.tlsEnable)
        assertTrue(fromChmlToml.proxyEncryption)
        assertTrue(fromChmlToml.proxyCompression)
        val chmlTomlJson = Json.parseToJsonElement(fromChmlToml.clientJson()).jsonObject
        val chmlProxyTransport = chmlTomlJson["proxies"]!!.jsonArray.single().jsonObject["transport"]!!.jsonObject
        assertTrue(chmlProxyTransport["useEncryption"]!!.jsonPrimitive.boolean)
        assertTrue(chmlProxyTransport["useCompression"]!!.jsonPrimitive.boolean)
    }

    @Test fun rejectsUnsafeOrInvalidPastedFrpConfigs() {
        val badConfigs = listOf(
            "",
            "hello world",
            """{"broken":""",
            // JSON 零代理 / 缺远程端口 / OIDC / 非回环大小写变体
            """{"serverAddr":"frp.example.com","proxies":[]}""",
            """{"serverAddr":"frp.example.com","proxies":[{"name":"mc","type":"tcp","localPort":25565}]}""",
            """{"serverAddr":"frp.example.com","auth":{"method":"oidc"},"proxies":[{"name":"mc","type":"tcp","localPort":25565,"remotePort":25565}]}""",
            """{"serverAddr":"frp.example.com","proxies":[{"name":"mc","type":"tcp","localIp":"192.168.1.5","localPort":25565,"remotePort":25565}]}""",
            // 模板注入
            "[common]\nserver_addr = frp.example.com\ntoken = {{ .Envs.SECRET }}\n[mc]\ntype = tcp\nlocal_port = 25565\nremote_port = 25565",
            // 不支持的代理类型 / 非 TCP 传输 / 自定义 CA 证书验证 / 禁用隧道 / start 排除 / SakuraFrp 专有参数
            "serverAddr = \"frp.example.com\"\n[[proxies]]\nname = \"mc\"\ntype = \"http\"\nlocalPort = 25565\nremotePort = 25565",
            """{"serverAddr":"frp.example.com","proxies":[{"name":"mc","type":"sudp","localPort":25565,"remotePort":25565}]}""",
            "serverAddr = \"frp.example.com\"\ntransport.protocol = \"quic\"\n[[proxies]]\nname = \"mc\"\ntype = \"tcp\"\nlocalPort = 25565\nremotePort = 25565",
            "serverAddr = \"frp.example.com\"\ntransport.tls.trustedCaFile = \"/etc/ca.pem\"\n[[proxies]]\nname = \"mc\"\ntype = \"tcp\"\nlocalPort = 25565\nremotePort = 25565",
            "serverAddr = \"frp.example.com\"\ntransport.tls.trustedCaFile = \"false\"\n[[proxies]]\nname = \"mc\"\ntype = \"tcp\"\nlocalPort = 25565\nremotePort = 25565",
            """{"serverAddr":"frp.example.com","transport":{"tls":{"enable":true,"trustedCaFile":"/etc/ca.pem"}},"proxies":[{"name":"mc","type":"tcp","localPort":25565,"remotePort":25565}]}""",
            "serverAddr = \"frp.example.com\"\nauth.additionalScopes = [\"NewWorkConns\"]\n[[proxies]]\nname = \"mc\"\ntype = \"tcp\"\nlocalPort = 25565\nremotePort = 25565",
            "serverAddr = \"frp.example.com\"\n[[proxies]]\nname = \"mc\"\nenabled = false\ntype = \"tcp\"\nlocalPort = 25565\nremotePort = 25565",
            "serverAddr = \"frp.example.com\"\nstart = [\"other\"]\n[[proxies]]\nname = \"mc\"\ntype = \"tcp\"\nlocalPort = 25565\nremotePort = 25565",
            "serverAddr = \"frp.example.com\"\nstart = [\" mc \"]\n[[proxies]]\nname = \"mc\"\ntype = \"tcp\"\nlocalPort = 25565\nremotePort = 25565",
            "[common]\nserver_addr = frp.example.com\nsakura_mode = true\n[mc]\ntype = tcp\nlocal_port = 25565\nremote_port = 25565",
            // 非 127.0.0.1 本机回环（含 ::1）
            "serverAddr = \"frp.example.com\"\n[[proxies]]\nname = \"mc\"\ntype = \"tcp\"\nlocalIP = \"192.168.1.5\"\nlocalPort = 25565\nremotePort = 25565",
            "serverAddr = \"frp.example.com\"\n[[proxies]]\nname = \"mc\"\ntype = \"tcp\"\nlocalIP = \"::1\"\nlocalPort = 25565\nremotePort = 25565",
            // 包含插件（裸键与引号键）
            "serverAddr = \"frp.example.com\"\n[[proxies]]\nname = \"mc\"\ntype = \"tcp\"\nplugin.type = \"static_file\"\nlocalPort = 25565\nremotePort = 25565",
            "serverAddr = \"frp.example.com\"\n[[proxies]]\nname = \"mc\"\ntype = \"tcp\"\n'plugin' = { type = 'http_proxy' }\nlocalPort = 25565\nremotePort = 25565",
            // includes 外部引用（裸键与引号键）
            "serverAddr = \"frp.example.com\"\nincludes = [\"/etc/passwd\"]\n[[proxies]]\nname = \"mc\"\ntype = \"tcp\"\nlocalPort = 25565\nremotePort = 25565",
            "serverAddr = \"frp.example.com\"\n'includes' = ['more.toml']\n[[proxies]]\nname = \"mc\"\ntype = \"tcp\"\nlocalPort = 25565\nremotePort = 25565",
            // 内联数组代理 / 多条隧道 / 缺远程端口 / 重复键
            "serverAddr = \"frp.example.com\"\nproxies = [{ name = \"a\", type = \"tcp\", localPort = 25565, remotePort = 30001 }]",
            "serverAddr = \"frp.example.com\"\n[[proxies]]\nname = \"a\"\ntype = \"tcp\"\nlocalPort = 25565\nremotePort = 25565\n[[proxies]]\nname = \"b\"\ntype = \"tcp\"\nlocalPort = 25565\nremotePort = 25566",
            "serverAddr = \"frp.example.com\"\n[[proxies]]\nname = \"mc\"\ntype = \"tcp\"\nlocalPort = 25565",
            "serverAddr = \"frp.example.com\"\nserverPort = 7000\nserverPort = 7001\n[[proxies]]\nname = \"mc\"\ntype = \"tcp\"\nlocalPort = 25565\nremotePort = 30001",
        )
        badConfigs.forEach { bad ->
            assertThrows("Expected failure for:\n$bad", IllegalArgumentException::class.java) {
                FrpConfig.parse(bad)
            }
        }
    }
}
