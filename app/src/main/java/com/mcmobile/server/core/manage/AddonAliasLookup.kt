package com.mcmobile.server.core.manage

import com.mcmobile.server.core.net.MirrorDownloads
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.contentOrNull
import okhttp3.HttpUrl.Companion.toHttpUrl
import okhttp3.OkHttpClient
import okhttp3.Request
import java.net.URLEncoder
import java.util.concurrent.TimeUnit

/**
 * 词表之外的中文名：查第三方非官方接口拿英文名（数据来自 MC 百科）。
 *
 * 接口自身抓取 MC 百科的搜索页，是非官方服务：只在词表没解决且搜索零结果时调用一次，
 * 查到的名字缓存 30 分钟（失败不记，免得一次抖动让这个词一直查不到）；
 * 任何失败都返回空列表，由调用方回退到原词搜索。
 *
 * 请求和应用的其它下载走同一条路：先经中转镜像，镜像不可用才回退直连。
 */
object AddonAliasLookup {
    internal const val ENDPOINT = "https://mcmod-api.zkitefly.eu.org/s/key="
    private const val TTL_MS = 30 * 60 * 1000L
    private const val CACHE_MAX = 64

    private val json = Json { ignoreUnknownKeys = true }
    private val http = OkHttpClient.Builder()
        .connectTimeout(8, TimeUnit.SECONDS)
        .readTimeout(12, TimeUnit.SECONDS)
        .build()
    private val cache = LinkedHashMap<String, Pair<Long, List<String>>>()

    /** 英文名候选：按接口给出的相关度顺序，去掉含中文与重复的；[limit] 是最多取几个 */
    fun englishNames(query: String, limit: Int = 2, endpoint: String = ENDPOINT): List<String> =
        englishNames(query, limit, endpoint, http)

    internal fun englishNames(query: String, limit: Int, endpoint: String, client: OkHttpClient): List<String> {
        val key = query.trim()
        if (key.isEmpty()) return emptyList()
        synchronized(cache) {
            cache[key]?.takeIf { System.currentTimeMillis() - it.first < TTL_MS }?.let { return it.second }
        }
        val names = runCatching {
            val encoded = URLEncoder.encode(key, "UTF-8").replace("+", "%20")
            val request = Request.Builder()
                .url((endpoint + encoded).toHttpUrl())
                .header("User-Agent", MirrorDownloads.USER_AGENT)
                .build()
            // 与其它下载同一条路：先走中转镜像，镜像不可用才回退直连。
            MirrorDownloads.read(client, request) { response ->
                if (!response.isSuccessful) emptyList() else parseNames(response.body?.string().orEmpty(), limit)
            }
        }.getOrDefault(emptyList())
        // 只记住查到的名字：一次中转抖动不该让这个词在缓存期内一直查不到。
        if (names.isNotEmpty()) synchronized(cache) {
            cache[key] = System.currentTimeMillis() to names
            while (cache.size > CACHE_MAX) cache.remove(cache.keys.first())
        }
        return names
    }

    internal fun parseNames(body: String, limit: Int): List<String> {
        val array = runCatching { json.parseToJsonElement(body) as? JsonArray }.getOrNull() ?: return emptyList()
        fun text(value: JsonElement?): String = (value as? JsonPrimitive)?.contentOrNull?.trim().orEmpty()
        val names = mutableListOf<String>()
        for (item in array) {
            val obj = item as? JsonObject ?: continue
            val data = obj["data"] as? JsonObject
            val candidate = text(data?.get("sub_name")).ifBlank { text(data?.get("abbr")) }
                .ifBlank { englishFromTitle(text(obj["title"])) }
            if (candidate.isBlank() || AddonAliases.hasChinese(candidate) || candidate in names) continue
            names += candidate
            if (names.size >= limit) break
        }
        return names
    }

    /** 标题形如「[SBP] 精妙背包 (Sophisticated Backpacks)」：取最后一对括号里的内容 */
    private fun englishFromTitle(title: String): String {
        val open = title.lastIndexOf('(')
        val close = title.lastIndexOf(')')
        return if (open >= 0 && close > open) title.substring(open + 1, close).trim() else ""
    }
}
