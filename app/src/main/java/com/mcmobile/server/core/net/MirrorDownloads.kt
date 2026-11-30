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
    private val hosts = setOf(
        "piston-meta.mojang.com", "piston-data.mojang.com",
        "launchermeta.mojang.com", "launcher.mojang.com",
        "fill.papermc.io", "fill-data.papermc.io", "api.purpurmc.org",
        "meta.fabricmc.net", "files.minecraftforge.net",
        "maven.minecraftforge.net", "maven.neoforged.net",
        "api.modrinth.com", "cdn.modrinth.com", "github.com",
    )

    const val USER_AGENT = "MC-Mobile-Server/Android (https://github.com/braze-taffo/MCmobileserver)"

    internal fun mirrorUrl(url: HttpUrl, method: String): HttpUrl? {
        if (method != "GET" || !url.isHttps || url.port != 443 ||
            url.encodedUsername.isNotEmpty() || url.encodedPassword.isNotEmpty() || url.host !in hosts
        ) return null
        if (url.host == "github.com" &&
            !url.encodedPath.startsWith("/AngelAuraMC/angelauramc-openjdk-build/releases/download/")
        ) return null

        return base.newBuilder()
            .addPathSegment(url.host)
            .addEncodedPathSegments(url.encodedPath.removePrefix("/"))
            .encodedQuery(url.encodedQuery)
            .build()
    }

    fun <T> read(
        client: OkHttpClient,
        request: Request,
        readResponse: (Response) -> T,
    ): T {
        val mirror = mirrorUrl(request.url, request.method)
            ?: return client.newCall(request).execute().use(readResponse)
        // Public mirror requests carry no upstream cookies or credentials.
        val mirrorRequest = Request.Builder().url(mirror).header("User-Agent", USER_AGENT).build()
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
