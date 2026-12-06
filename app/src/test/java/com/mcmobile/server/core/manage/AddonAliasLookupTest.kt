package com.mcmobile.server.core.manage

import okhttp3.OkHttpClient
import okhttp3.Protocol
import okhttp3.Response
import okhttp3.ResponseBody.Companion.toResponseBody
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class AddonAliasLookupTest {
    private val body = """
        [
          {"address":"https://www.mcmod.cn/class/3739.html","data":{"abbr":"SBP","category":"23","chinese_name":"精妙背包","mcmod_id":"3739","sub_name":"Sophisticated Backpacks"},"title":"[SBP] 精妙背包 (Sophisticated Backpacks)"},
          {"address":"https://www.mcmod.cn/class/1.html","data":{"abbr":null,"category":"23","chinese_name":"精妙背包（附属）","mcmod_id":"1","sub_name":null},"title":"精妙背包（附属） (Backpack Addon)"},
          {"address":"https://www.mcmod.cn/class/2.html","data":{"abbr":null,"category":"23","chinese_name":"重复项","mcmod_id":"2","sub_name":"Sophisticated Backpacks"},"title":"重复项 (Sophisticated Backpacks)"},
          {"address":"https://www.mcmod.cn/class/3.html","data":{"abbr":null,"category":"23","chinese_name":"英文名也是中文","mcmod_id":"3","sub_name":"某个中文名"},"title":"英文名也是中文 (某个中文名)"}
        ]
    """.trimIndent()

    @Test fun takesEnglishNamesInRelevanceOrderAndSkipsDuplicatesAndChinese() {
        assertEquals(listOf("Sophisticated Backpacks", "Backpack Addon"), AddonAliasLookup.parseNames(body, 2))
        assertEquals(listOf("Sophisticated Backpacks"), AddonAliasLookup.parseNames(body, 1))
    }

    @Test fun malformedOrUnexpectedBodiesGiveNoNames() {
        assertTrue(AddonAliasLookup.parseNames("not json", 2).isEmpty())
        assertTrue(AddonAliasLookup.parseNames("""{"data":[]}""", 2).isEmpty())
        assertTrue(AddonAliasLookup.parseNames("[]", 2).isEmpty())
    }

    @Test fun asksTheServiceOnceAndCachesTheAnswer() {
        MockWebServer().use { server ->
            server.enqueue(MockResponse().setBody(body))
            val endpoint = server.url("/s/key=").toString()
            val expected = listOf("Sophisticated Backpacks", "Backpack Addon")
            assertEquals(expected, AddonAliasLookup.englishNames("精妙背包", 2, endpoint))
            assertEquals(expected, AddonAliasLookup.englishNames("精妙背包", 2, endpoint))
            assertEquals(1, server.requestCount)
            assertTrue(server.takeRequest().path!!.startsWith("/s/key=%E7%B2%BE"))
        }
    }

    @Test fun serviceFailuresGiveNoNames() {
        MockWebServer().use { server ->
            server.enqueue(MockResponse().setResponseCode(500))
            assertTrue(AddonAliasLookup.englishNames("服务失败", 2, server.url("/s/key=").toString()).isEmpty())
        }
        MockWebServer().use { server ->
            server.enqueue(MockResponse().setBody("oops"))
            assertTrue(AddonAliasLookup.englishNames("解析失败", 2, server.url("/s/key=").toString()).isEmpty())
        }
    }

    @Test fun asksTheMirrorBeforeTheServiceItself() {
        val seen = mutableListOf<String>()
        val client = OkHttpClient.Builder().addInterceptor { chain ->
            val request = chain.request()
            seen += request.url.toString()
            Response.Builder().request(request).protocol(Protocol.HTTP_1_1).code(200).message("ok")
                .body(body.toResponseBody()).build()
        }.build()
        assertEquals(
            listOf("Sophisticated Backpacks", "Backpack Addon"),
            AddonAliasLookup.englishNames("镜像优先", 2, AddonAliasLookup.ENDPOINT, client),
        )
        assertEquals(
            listOf("https://114.66.37.16/mc-mirror/v1/mcmod-api.zkitefly.eu.org/s/key=%E9%95%9C%E5%83%8F%E4%BC%98%E5%85%88"),
            seen,
        )
    }

    @Test fun doesNotRememberAFailedLookup() {
        MockWebServer().use { server ->
            server.enqueue(MockResponse().setResponseCode(500))
            server.enqueue(MockResponse().setBody(body))
            val endpoint = server.url("/s/key=").toString()
            assertTrue(AddonAliasLookup.englishNames("中转抖动", 2, endpoint).isEmpty())
            assertEquals(
                listOf("Sophisticated Backpacks", "Backpack Addon"),
                AddonAliasLookup.englishNames("中转抖动", 2, endpoint),
            )
            assertEquals(2, server.requestCount)
        }
    }
}
