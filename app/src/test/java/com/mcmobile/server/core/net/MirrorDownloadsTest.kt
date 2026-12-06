package com.mcmobile.server.core.net

import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Protocol
import okhttp3.Request
import okhttp3.RequestBody
import okhttp3.RequestBody.Companion.toRequestBody
import okhttp3.Response
import okhttp3.ResponseBody.Companion.toResponseBody
import okio.Buffer
import okio.BufferedSink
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

    @Test fun routesTheChineseNameLookupThroughTheMirror() {
        val lookup = Request.Builder()
            .url("https://mcmod-api.zkitefly.eu.org/s/key=%E7%B2%BE%E5%A6%99%E8%83%8C%E5%8C%85").build()
        assertEquals(
            "https://$mirrorHost/mc-mirror/v1/mcmod-api.zkitefly.eu.org/s/key=%E7%B2%BE%E5%A6%99%E8%83%8C%E5%8C%85",
            MirrorDownloads.mirrorUrl(lookup.url, lookup.method).toString(),
        )
        // 名字里带 / 时编码成 %2F：镜像原样转交，由中转上的 nginx 决定放不放行。
        val slash = Request.Builder().url("https://mcmod-api.zkitefly.eu.org/s/key=a%2Fb").build()
        assertTrue(MirrorDownloads.mirrorUrl(slash.url, slash.method).toString().endsWith("/s/key=a%2Fb"))
        val lookalike = Request.Builder().url("https://mcmod-api.zkitefly.eu.org.example.org/s/key=x").build()
        assertNull(MirrorDownloads.mirrorUrl(lookalike.url, lookalike.method))
        assertNull(MirrorDownloads.mirrorUrl(lookup.url, "POST"))
    }

    private fun client(seen: MutableList<Request>, mirrorStatus: Int) = OkHttpClient.Builder()
        .addInterceptor { chain ->
            val request = chain.request()
            seen += request
            Response.Builder().request(request).protocol(Protocol.HTTP_1_1)
                .code(if (request.url.host == mirrorHost) mirrorStatus else 200)
                .message("test").body(request.url.host.toResponseBody()).build()
        }.build()

    @Test fun routesTheTwoModrinthPostsThroughThePostChannel() {
        val hash = "a".repeat(128)
        val batch = Request.Builder().url("https://api.modrinth.com/v2/version_files")
            .post("""{"hashes":["$hash"],"algorithm":"sha512"}""".toRequestBody("application/json".toMediaType())).build()
        assertEquals(
            "https://$mirrorHost/mc-mirror/v1-post/api.modrinth.com/v2/version_files",
            MirrorDownloads.mirrorUrl(batch.url, batch.method).toString(),
        )
        val update = Request.Builder().url("https://api.modrinth.com/v2/version_file/$hash/update?algorithm=sha512")
            .post("""{"loaders":["fabric"],"game_versions":["1.21.1"]}""".toRequestBody("application/json".toMediaType())).build()
        assertEquals(
            "https://$mirrorHost/mc-mirror/v1-post/api.modrinth.com/v2/version_file/$hash/update?algorithm=sha512",
            MirrorDownloads.mirrorUrl(update.url, update.method).toString(),
        )
        // 其它 POST 一律不走镜像
        for (url in listOf(
            "https://api.modrinth.com/v2/version_file/$hash",
            "https://api.modrinth.com/v2/version_file/abc/update",
            "https://api.modrinth.com/v2/version_files/extra",
            "https://api.modrinth.com/v2/search?query=x",
            "https://cdn.modrinth.com/data/x/versions/y/z.jar",
            "http://api.modrinth.com/v2/version_files",
        )) {
            val request = Request.Builder().url(url).build()
            assertNull(MirrorDownloads.mirrorUrl(request.url, "POST"))
        }
    }

    @Test fun keepsThePostMethodAndBodyOnTheMirror() {
        val seen = mutableListOf<Request>()
        val bodies = mutableListOf<String>()
        val client = OkHttpClient.Builder().addInterceptor { chain ->
            val request = chain.request()
            seen += request
            bodies += request.body?.let { body ->
                val buffer = Buffer()
                body.writeTo(buffer)
                buffer.readUtf8()
            }.orEmpty()
            Response.Builder().request(request).protocol(Protocol.HTTP_1_1).code(200).message("ok")
                .body("{}".toResponseBody()).build()
        }.build()
        val request = Request.Builder().url("https://api.modrinth.com/v2/version_files")
            .header("Cookie", "private")
            .post("""{"hashes":["a"]}""".toRequestBody("application/json".toMediaType())).build()
        assertEquals("{}", MirrorDownloads.read(client, request) { it.body!!.string() })
        val mirrored = seen.single()
        assertEquals("POST", mirrored.method)
        assertEquals(mirrorHost, mirrored.url.host)
        assertEquals("/mc-mirror/v1-post/api.modrinth.com/v2/version_files", mirrored.url.encodedPath)
        assertEquals("""{"hashes":["a"]}""", bodies.single())
        assertEquals("application", mirrored.body?.contentType()?.type)

        assertEquals("json", mirrored.body?.contentType()?.subtype)
        assertNull(mirrored.header("Cookie"))
    }

    @Test fun repeatsFailedPostsFromTheirOriginalSource() {
        val seen = mutableListOf<Request>()
        val request = Request.Builder().url("https://api.modrinth.com/v2/version_files")
            .post("""{"hashes":["a"]}""".toRequestBody("application/json".toMediaType())).build()
        val body = MirrorDownloads.read(client(seen, mirrorStatus = 403), request) { it.body!!.string() }
        assertEquals("api.modrinth.com", body)
        assertEquals(listOf(mirrorHost, "api.modrinth.com"), seen.map { it.url.host })
        assertEquals(listOf("POST", "POST"), seen.map { it.method })
    }

    @Test fun doesNotMirrorOneShotBodies() {
        val seen = mutableListOf<Request>()
        val request = Request.Builder().url("https://api.modrinth.com/v2/version_files").post(OneShotBody()).build()
        val body = MirrorDownloads.read(client(seen, mirrorStatus = 200), request) { it.body!!.string() }
        assertEquals("api.modrinth.com", body)
        assertEquals(listOf("api.modrinth.com"), seen.map { it.url.host })
    }

    private class OneShotBody : RequestBody() {
        private var written = false
        override fun contentType() = "application/json".toMediaType()
        override fun isOneShot() = true
        override fun writeTo(sink: BufferedSink) {
            check(!written) { "一次性请求体被写了两次" }
            written = true
            sink.writeUtf8("{}")
        }
    }
}
