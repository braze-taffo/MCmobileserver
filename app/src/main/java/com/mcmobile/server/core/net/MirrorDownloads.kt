package com.mcmobile.server.core.net

import okhttp3.HttpUrl
import okhttp3.HttpUrl.Companion.toHttpUrl
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.Response
import java.io.IOException
import java.util.concurrent.TimeUnit

/** Shared route for the public version lists and files that the app downloads. */
internal object MirrorDownloads {
    private val base = "https://114.66.37.16/mc-mirror/v1/".toHttpUrl()
    /** POST 走独立通道：响应取决于请求体，不能和按 URL 缓存的 GET 混在一起 */
    private val postBase = "https://114.66.37.16/mc-mirror/v1-post/".toHttpUrl()
    /** 只有这两个 Modrinth 接口允许 POST 走镜像：批量哈希识别与检查更新 */
    private val modrinthUpdatePath = Regex("^/v2/version_file/[a-f0-9]{128}/update$")
    private val hosts = setOf(
        "piston-meta.mojang.com", "piston-data.mojang.com",
        "launchermeta.mojang.com", "launcher.mojang.com",
        "fill.papermc.io", "fill-data.papermc.io", "api.purpurmc.org",
        "meta.fabricmc.net", "files.minecraftforge.net",
        "maven.minecraftforge.net", "maven.neoforged.net",
        "api.modrinth.com", "cdn.modrinth.com", "github.com",
        "mcmod-api.zkitefly.eu.org",
    )

    const val USER_AGENT = "MC-Mobile-Server/Android (https://github.com/braze-taffo/MCmobileserver)"

    internal fun mirrorUrl(url: HttpUrl, method: String): HttpUrl? {
        if (!url.isHttps || url.port != 443 || url.encodedUsername.isNotEmpty() ||
            url.encodedPassword.isNotEmpty() || url.host !in hosts
        ) return null
        if (method == "POST") return postMirrorUrl(url)
        if (method != "GET") return null
        if (url.host == "github.com" &&
            !url.encodedPath.startsWith("/AngelAuraMC/angelauramc-openjdk-build/releases/download/")
        ) return null

        return base.newBuilder()
            .addPathSegment(url.host)
            .addEncodedPathSegments(url.encodedPath.removePrefix("/"))
            .encodedQuery(url.encodedQuery)
            .build()
    }

    private fun postMirrorUrl(url: HttpUrl): HttpUrl? {
        if (url.host != "api.modrinth.com") return null
        val path = url.encodedPath
        if (path != "/v2/version_files" && !modrinthUpdatePath.matches(path)) return null
        return postBase.newBuilder()
            .addPathSegment(url.host)
            .addEncodedPathSegments(path.removePrefix("/"))
            .encodedQuery(url.encodedQuery)
            .build()
    }

    fun <T> read(
        client: OkHttpClient,
        request: Request,
        readResponse: (Response) -> T,
    ): T {
        // 一次性请求体没法在镜像失败后重发，这种请求不走镜像
        val mirror = mirrorUrl(request.url, request.method)
            ?.takeIf { request.method == "GET" || request.body?.isOneShot() == false }
            ?: return client.newCall(request).execute().use(readResponse)
        // Public mirror requests carry no upstream cookies or credentials.
        val mirrorRequest = if (request.method == "GET") {
            Request.Builder().url(mirror).header("User-Agent", USER_AGENT).build()
        } else {
            request.newBuilder().url(mirror).header("User-Agent", USER_AGENT)
                .removeHeader("Cookie").removeHeader("Authorization").build()
        }
        val mirrorClient = client.newBuilder().connectTimeout(5, TimeUnit.SECONDS)
            .readTimeout(20, TimeUnit.SECONDS)
            .cookieJar(okhttp3.CookieJar.NO_COOKIES)
            .followRedirects(false).followSslRedirects(false).build()
        val mirrorError = try {
            mirrorClient.newCall(mirrorRequest).execute().use { response ->
                if (!response.isSuccessful) throw IOException("镜像 HTTP ${response.code}")
                return readResponse(response)
            }
        } catch (e: IOException) {
            e
        }
        try {
            return client.newCall(request).execute().use(readResponse)
        } catch (e: Exception) {
            e.addSuppressed(mirrorError)
            throw e
        }
    }
}
