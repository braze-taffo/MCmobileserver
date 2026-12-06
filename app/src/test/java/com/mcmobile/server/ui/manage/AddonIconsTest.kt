package com.mcmobile.server.ui.manage

import okhttp3.HttpUrl.Companion.toHttpUrl
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.IOException
import java.util.concurrent.TimeUnit

class AddonIconsTest {
    @Test fun shortensWaitsOnlyForHostsTheMirrorCannotServe() {
        assertEquals(3_000 to 5_000, imageTimeouts("https://i.imgur.com/abc.png".toHttpUrl()))
        assertEquals(3_000 to 5_000, imageTimeouts("https://img.shields.io/badge/x.svg".toHttpUrl()))
        assertNull(imageTimeouts("https://cdn.modrinth.com/data/abc/versions/def/ghi.png".toHttpUrl()))
        assertNull(imageTimeouts("https://api.modrinth.com/v2/search".toHttpUrl()))
    }

    /** 镜像不代理的主机：5 秒读取超时必须真的生效（默认是 10 秒） */
    @Test fun givesUpOnAnUnreachableHostWithinSeconds() {
        MockWebServer().use { server ->
            server.enqueue(MockResponse().setHeadersDelay(8, TimeUnit.SECONDS).setBody("x"))
            val client = OkHttpClient.Builder().addInterceptor(SlowHostInterceptor).build()
            val started = System.nanoTime()
            val failed = try {
                client.newCall(Request.Builder().url(server.url("/i.png")).build()).execute().close()
                false
            } catch (_: IOException) {
                true
            }
            val elapsed = (System.nanoTime() - started) / 1_000_000
            assertTrue("请求没有失败", failed)
            assertTrue("等了 ${elapsed}ms，读取超时应当是 5 秒", elapsed < 7_000)
        }
    }
}
