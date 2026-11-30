package com.mcmobile.server.core.net

import okhttp3.OkHttpClient
import okhttp3.Protocol
import okhttp3.Request
import okhttp3.Response
import okhttp3.ResponseBody.Companion.toResponseBody
import org.junit.Assert.*
import org.junit.Test
import java.io.IOException

class MirrorDownloadsTest {
    private val mirrorHost = "114.66.37.16"
    private val query = "https://api.modrinth.com/v2/search?query=%E4%B8%AD%20text&index=relevance"

    @Test fun preservesEncodedPathsAndQueries() {
        val request = Request.Builder().url(query).build()
        assertEquals(
            "https://$mirrorHost/mc-mirror/v1/api.modrinth.com/v2/search?query=%E4%B8%AD%20text&index=relevance",
            MirrorDownloads.mirrorUrl(request.url, request.method).toString(),
        )
        val filename = Request.Builder().url("https://cdn.modrinth.com/data/project/versions/version/a%20b+1.jar").build()
        assertTrue(MirrorDownloads.mirrorUrl(filename.url, filename.method).toString().endsWith("/a%20b+1.jar"))
    }

    @Test fun doesNotRouteOtherServicesOrPostRequests() {
        for (url in listOf(
            "http://api.modrinth.com/v2/search",
            "https://api.modrinth.com:8443/v2/search",
            "https://api.modrinth.com.example.org/v2/search",
            "https://github.com/braze-taffo/MCmobileserver/releases/download/v1.1.0/app.apk",
        )) {
            val req = Request.Builder().url(url).build()
            assertNull(MirrorDownloads.mirrorUrl(req.url, "GET"))
        }
        assertNull(MirrorDownloads.mirrorUrl(Request.Builder().url(query).build().url, "POST"))
    }

    @Test fun cacheResponseIsReadWithoutContactingUpstream() {
        val seen = mutableListOf<Request>()
        val client = client(seen, mirrorStatus = 200)
        val request = Request.Builder().url(query).header("Cookie", "private").build()
        assertEquals(mirrorHost, MirrorDownloads.read(client, request) { it.body!!.string() })
        assertEquals(1, seen.size)
        assertNull(seen.single().header("Cookie"))
    }

    @Test fun repeatsFailedOrCorruptDownloadsFromTheirOriginalSource() {
        for (status in listOf(502, 200)) {
            val seen = mutableListOf<Request>()
            val request = Request.Builder().url(query).build()
            val body = MirrorDownloads.read(client(seen, mirrorStatus = status), request) {
                val text = it.body!!.string()
                if (text == mirrorHost) throw IOException("checksum mismatch")
                text
            }
            assertEquals("api.modrinth.com", body)
            assertEquals(listOf(mirrorHost, "api.modrinth.com"), seen.map { it.url.host })
        }
    }

    private fun client(seen: MutableList<Request>, mirrorStatus: Int) = OkHttpClient.Builder()
        .addInterceptor { chain ->
            val request = chain.request()
            seen += request
            Response.Builder().request(request).protocol(Protocol.HTTP_1_1)
                .code(if (request.url.host == mirrorHost) mirrorStatus else 200)
                .message("test").body(request.url.host.toResponseBody()).build()
        }.build()
}
