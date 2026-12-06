package com.mcmobile.server.core.manage

import com.mcmobile.server.core.files.ManagedFiles
import com.mcmobile.server.core.net.MirrorDownloads
import com.mcmobile.server.data.ServerType
import kotlinx.serialization.json.*
import okhttp3.HttpUrl.Companion.toHttpUrl
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import java.io.File
import java.io.IOException
import java.security.MessageDigest
import java.util.concurrent.TimeUnit
import java.util.jar.JarFile

object Addons {
    data class Local(val file: File, val id: String?, val name: String, val version: String?, val enabled: Boolean, val description: String? = null)

    data class Hit(
        val id: String,
        val title: String,
        val description: String,
        val downloads: Long,
        val author: String = "",
        val iconUrl: String? = null,
        val categories: List<String> = emptyList(),
        val follows: Long = 0,
        val dateModified: String = "",
        val slug: String = "",
    )

    data class SearchPage(val hits: List<Hit>, val total: Int, val offset: Int) {
        val hasNext: Boolean get() = offset + hits.size < total
    }

    enum class Sort(val api: String, val label: String) {
        RELEVANCE("relevance", "相关度"),
        DOWNLOADS("downloads", "下载量"),
        UPDATED("updated", "最近更新"),
        FOLLOWS("follows", "关注数"),
        NEWEST("newest", "最新发布"),
    }

    data class Download(val name: String, val url: String, val sha512: String?, val sha1: String?, val size: Long = 0)

    data class Version(
        val id: String,
        val project: String,
        val name: String,
        val number: String,
        val loaders: List<String>,
        val games: List<String>,
        val files: List<Download>,
        val dependencies: List<Pair<String?, String?>>,
        val releaseType: String = "release",
        val published: String = "",
        val incompatibilities: List<Pair<String?, String?>> = emptyList(),
        val optional: List<Pair<String?, String?>> = emptyList(),
        val downloads: Long = 0,
        val changelog: String? = null,
    )

    /** 项目摘要：批量取依赖标题与详情页头部用（GET /projects?ids=） */
    data class Project(
        val id: String,
        val title: String,
        val description: String = "",
        val iconUrl: String? = null,
        val slug: String = "",
        val body: String = "",
        val downloads: Long = 0,
        val follows: Long = 0,
        val categories: List<String> = emptyList(),
        val updated: String = "",
        val license: String = "",
        val sourceUrl: String? = null,
        val issuesUrl: String? = null,
        val wikiUrl: String? = null,
        val discordUrl: String? = null,
    )

    /** Modrinth 分类标签（GET /tag/category） */
    data class Category(val name: String, val header: String)

    /** 每页条数：搜索请求、页码与翻页偏移都只用这一个值 */
    const val PAGE_SIZE = 40

    private const val CACHE_TTL_MS = 5 * 60 * 1000L
    private const val CACHE_MAX = 32

    private val json = Json { ignoreUnknownKeys = true }
    private val client = OkHttpClient.Builder().connectTimeout(30, TimeUnit.SECONDS).readTimeout(60, TimeUnit.SECONDS).build()
    private val searchCache = LinkedHashMap<String, Pair<Long, SearchPage>>()

    fun loaders(type: ServerType): List<String> = when (type) {
        ServerType.FABRIC -> listOf("fabric")
        ServerType.FORGE -> listOf("forge")
        ServerType.NEOFORGE -> listOf("neoforge")
        ServerType.PAPER -> listOf("paper")
        ServerType.FOLIA -> listOf("folia")
        // Purpur 兼容 Paper 插件，同时保留 Purpur 专属插件版本匹配
        ServerType.PURPUR -> listOf("purpur", "paper")
        ServerType.VANILLA -> emptyList()
    }
    fun loader(type: ServerType): String? = loaders(type).firstOrNull()
    fun projectType(type: ServerType): String = if (type in setOf(ServerType.PAPER, ServerType.FOLIA, ServerType.PURPUR)) "plugin" else "mod"
    fun directory(type: ServerType): String = if (type in setOf(ServerType.PAPER, ServerType.FOLIA, ServerType.PURPUR)) "plugins" else "mods"

    fun local(root: File, type: ServerType): List<Local> {
        val dir = ManagedFiles(root).child(root, directory(type))
        return dir.listFiles().orEmpty().filter { it.isFile && (it.name.endsWith(".jar", true) || it.name.endsWith(".jar.disabled", true)) }.map { file ->
            ManagedFiles(root).checked(file)
            var id: String? = null; var name = file.name.removeSuffix(".disabled").removeSuffix(".jar"); var version: String? = null; var description: String? = null
            runCatching { JarFile(file).use { jar ->
                fun read(path: String): String? = jar.getJarEntry(path)?.takeIf { it.size <= 1048576 }?.let { entry ->
                    jar.getInputStream(entry).use { input ->
                        val output = java.io.ByteArrayOutputStream()
                        val buffer = ByteArray(8192)
                        while (true) {
                            val count = input.read(buffer)
                            if (count < 0) break
                            if (output.size() + count > 1048576) return@use null
                            output.write(buffer, 0, count)
                        }
                        ModMetadataText.decode(output.toByteArray())
                    }
                }
                fun JsonObject.string(key: String): String? = (this[key] as? JsonPrimitive)?.contentOrNull?.takeIf { it.isNotBlank() }
                fun readObject(path: String): JsonObject? = runCatching {
                    read(path)?.let { json.parseToJsonElement(it) as? JsonObject }
                }.getOrNull()
                val fabric = readObject("fabric.mod.json")
                val quiltLoader = if (fabric == null) (readObject("quilt.mod.json")?.get("quilt_loader") as? JsonObject)
                    ?.takeIf { it.string("id") != null } else null
                if (fabric != null) {
                    id = fabric.string("id"); name = fabric.string("name") ?: name
                    version = fabric.string("version"); description = fabric.string("description")
                } else if (quiltLoader != null) {
                    val meta = quiltLoader["metadata"] as? JsonObject
                    id = quiltLoader.string("id"); name = meta?.string("name") ?: name
                    version = quiltLoader.string("version"); description = meta?.string("description")
                } else {
                    val toml = read("META-INF/neoforge.mods.toml") ?: read("META-INF/mods.toml")
                    val yaml = read("paper-plugin.yml") ?: read("plugin.yml")
                    fun field(text: String?, key: String, separator: String, topLevel: Boolean = false): String? = text?.let {
                        val indent = if (topLevel) "" else "[ \\t]*"
                        Regex("(?m)^$indent$key[ \\t]*$separator[ \\t]*[\"']?([^\"'\\r\\n]+)").find(it)?.groupValues?.get(1)?.trim()
                    }
                    id = field(toml, "modId", "=") ?: field(yaml, "name", ":")
                    name = field(toml, "displayName", "=") ?: field(yaml, "name", ":") ?: name
                    version = field(toml, "version", "=")?.takeUnless { it.contains('$') } ?: field(yaml, "version", ":")
                    description = AddonMetadataFields.tomlString(toml, "description") ?: field(yaml, "description", ":", topLevel = true)
                }
                version = version ?: jar.manifest?.mainAttributes?.getValue("Implementation-Version")
            } }
            Local(file, id, name, version, !file.name.endsWith(".disabled", true), description)
        }.sortedBy { it.name.lowercase() }
    }

    private fun get(path: String, query: Map<String, String> = emptyMap(), allowMissing: Boolean = false): JsonElement? {
        val url = "https://api.modrinth.com/v2/$path".toHttpUrl().newBuilder()
        query.forEach { (key, value) -> url.addQueryParameter(key, value) }
        val request = Request.Builder().url(url.build()).header("User-Agent", MirrorDownloads.USER_AGENT).build()
        return MirrorDownloads.read(client, request) { response ->
            if (allowMissing && response.code == 404) return@read null
            check(response.isSuccessful) { "Modrinth 请求失败：HTTP ${response.code} ${response.body?.string()?.take(500)}" }
            json.parseToJsonElement(response.body?.string() ?: error("响应为空"))
        }
    }

    /** POST 走镜像的 POST 通道（/mc-mirror/v1-post/），镜像与直连都不可用时由调用方用 GET 兜底。 */
    private fun post(path: String, body: JsonObject): JsonElement {
        val request = Request.Builder()
            .url("https://api.modrinth.com/v2/$path".toHttpUrl())
            .header("User-Agent", MirrorDownloads.USER_AGENT)
            .post(body.toString().toRequestBody("application/json".toMediaType()))
            .build()
        return MirrorDownloads.read(client, request) { response ->
            check(response.isSuccessful) { "Modrinth 请求失败：HTTP ${response.code} ${response.body?.string()?.take(500)}" }
            json.parseToJsonElement(response.body?.string() ?: error("响应为空"))
        }
    }

    private fun JsonObject.stringOrNull(key: String): String? = (this[key] as? JsonPrimitive)?.contentOrNull
    private fun JsonObject.longOrZero(key: String): Long = (this[key] as? JsonPrimitive)?.longOrNull ?: 0L
    private fun JsonObject.strings(key: String): List<String> =
        (this[key] as? JsonArray)?.mapNotNull { (it as? JsonPrimitive)?.contentOrNull }.orEmpty()

    fun search(query: String, type: ServerType, mc: String, offset: Int = 0): List<Hit> =
        searchPage(query, type, mc, offset).hits

    internal fun searchParameters(
        query: String,
        type: ServerType,
        mc: String,
        offset: Int,
        sort: Sort,
        categories: List<String> = emptyList(),
        limit: Int = PAGE_SIZE,
    ): Map<String, String> {
        val supported = loaders(type)
        check(supported.isNotEmpty()) { "原版服务端不支持加载模组或插件" }
        require(offset >= 0)
        val facets = buildJsonArray {
            add(buildJsonArray { add("project_type:${projectType(type)}") })
            add(buildJsonArray { supported.forEach { add("categories:$it") } })
            add(buildJsonArray { add("versions:$mc") })
            add(buildJsonArray { add("server_side!=unsupported") })
            // 分类筛选是额外的一组 AND：与类型、加载器、版本同时成立
            if (categories.isNotEmpty()) add(buildJsonArray { categories.forEach { add("categories:$it") } })
        }
        return mapOf(
            "query" to query.trim(), "facets" to facets.toString(),
            "limit" to limit.toString(), "offset" to offset.toString(), "index" to sort.api,
        )
    }

    fun searchPage(
        query: String,
        type: ServerType,
        mc: String,
        offset: Int = 0,
        sort: Sort = Sort.RELEVANCE,
        categories: List<String> = emptyList(),
    ): SearchPage {
        val key = listOf(query.trim(), type.name, mc, offset.toString(), sort.api, categories.sorted().joinToString(",")).joinToString("|")
        synchronized(searchCache) {
            searchCache[key]?.takeIf { System.currentTimeMillis() - it.first < CACHE_TTL_MS }?.let { return it.second }
        }
        val page = parseSearch(get("search", searchParameters(query, type, mc, offset, sort, categories))!!.jsonObject)
        synchronized(searchCache) {
            searchCache[key] = System.currentTimeMillis() to page
            while (searchCache.size > CACHE_MAX) searchCache.remove(searchCache.keys.first())
        }
        return page
    }

    internal fun parseSearch(obj: JsonObject): SearchPage {
        val hits = obj["hits"]!!.jsonArray.map { item ->
            val hit = item.jsonObject
            Hit(
                id = hit["project_id"]!!.jsonPrimitive.content,
                title = hit["title"]!!.jsonPrimitive.content,
                description = hit["description"]!!.jsonPrimitive.content,
                downloads = hit["downloads"]!!.jsonPrimitive.long,
                author = hit.stringOrNull("author") ?: "",
                iconUrl = hit.stringOrNull("icon_url"),
                categories = hit.strings("display_categories"),
                follows = hit.longOrZero("follows"),
                dateModified = hit.stringOrNull("date_modified") ?: "",
                slug = hit.stringOrNull("slug") ?: "",
            )
        }
        return SearchPage(hits, obj["total_hits"]!!.jsonPrimitive.int, obj["offset"]!!.jsonPrimitive.int)
    }

    private fun parse(element: JsonElement): Version {
        val obj = element.jsonObject
        val deps = obj["dependencies"]!!.jsonArray.map { it.jsonObject }
        fun of(type: String): List<Pair<String?, String?>> = deps
            .filter { it["dependency_type"]?.jsonPrimitive?.content == type }
            .map { it["version_id"]?.jsonPrimitive?.contentOrNull to it["project_id"]?.jsonPrimitive?.contentOrNull }
        val files = obj["files"]!!.jsonArray.map { it.jsonObject }
            .sortedByDescending { it["primary"]?.jsonPrimitive?.booleanOrNull == true }
            .map { file ->
                Download(
                    name = file["filename"]!!.jsonPrimitive.content,
                    url = file["url"]!!.jsonPrimitive.content,
                    sha512 = file["hashes"]?.jsonObject?.get("sha512")?.jsonPrimitive?.content,
                    sha1 = file["hashes"]?.jsonObject?.get("sha1")?.jsonPrimitive?.content,
                    size = file.longOrZero("size"),
                )
            }
        return Version(
            id = obj["id"]!!.jsonPrimitive.content,
            project = obj["project_id"]!!.jsonPrimitive.content,
            name = obj["name"]!!.jsonPrimitive.content,
            number = obj["version_number"]!!.jsonPrimitive.content,
            loaders = obj["loaders"]!!.jsonArray.map { it.jsonPrimitive.content },
            games = obj["game_versions"]!!.jsonArray.map { it.jsonPrimitive.content },
            files = files,
            dependencies = of("required"),
            releaseType = obj["version_type"]?.jsonPrimitive?.content ?: "release",
            published = obj["date_published"]?.jsonPrimitive?.content ?: "",
            incompatibilities = of("incompatible"),
            optional = of("optional"),
            downloads = obj.longOrZero("downloads"),
            changelog = obj.stringOrNull("changelog"),
        )
    }

    /**
     * 项目的版本列表。默认只返回当前实例能装的版本（Modrinth 侧按加载器与 MC 版本过滤后，再本地筛一遍）；
     * [all] 为 true 时返回全部版本，由调用方用 [isCompatible] 决定能否安装。
     */
    fun versions(project: String, type: ServerType, mc: String, all: Boolean = false): List<Version> {
        val supported = loaders(type)
        check(supported.isNotEmpty()) { "核心不支持扩展" }
        val query = buildMap {
            // 列表不拉更新日志：Modrinth 明确建议只有需要时才取
            put("include_changelog", "false")
            if (!all) {
                put("loaders", JsonArray(supported.map { JsonPrimitive(it) }).toString())
                put("game_versions", JsonArray(listOf(JsonPrimitive(mc))).toString())
            }
        }
        val list = get("project/$project/version", query)!!.jsonArray.map(::parse).sortedByDescending { it.published }
        return if (all) list else list.filter { isCompatible(it, type, mc) }
    }

    /** 当前实例的核心与 MC 版本能不能装这个版本；服务端支持与依赖冲突由 [plan] 负责 */
    fun isCompatible(version: Version, type: ServerType, mc: String): Boolean =
        mc in version.games && version.loaders.any { it in loaders(type) } && version.files.any { it.name.endsWith(".jar", true) }

    fun changelog(versionId: String): String? = parse(get("version/$versionId")!!).changelog

    /** 批量取项目摘要（一次请求），用于给依赖显示标题与详情页头部 */
    fun projects(ids: List<String>): Map<String, Project> {
        val unique = ids.distinct()
        if (unique.isEmpty()) return emptyMap()
        val query = mapOf("ids" to JsonArray(unique.map { JsonPrimitive(it) }).toString())
        return get("projects", query)!!.jsonArray.map { parseProject(it.jsonObject) }.associateBy { it.id }
    }

    /** 项目对象里没有 author / follows / date_modified：关注数是 followers，更新时间是 updated */
    internal fun parseProject(obj: JsonObject): Project = Project(
        id = obj["id"]!!.jsonPrimitive.content,
        title = obj["title"]!!.jsonPrimitive.content,
        description = obj.stringOrNull("description") ?: "",
        iconUrl = obj.stringOrNull("icon_url"),
        slug = obj.stringOrNull("slug") ?: "",
        body = obj.stringOrNull("body") ?: "",
        downloads = obj.longOrZero("downloads"),
        follows = obj.longOrZero("followers"),
        categories = obj.strings("categories"),
        updated = obj.stringOrNull("updated") ?: obj.stringOrNull("date_modified") ?: "",
        license = (obj["license"] as? JsonObject)?.stringOrNull("name") ?: "",
        sourceUrl = obj.stringOrNull("source_url"),
        issuesUrl = obj.stringOrNull("issues_url"),
        wikiUrl = obj.stringOrNull("wiki_url"),
        discordUrl = obj.stringOrNull("discord_url"),
    )

    /**
     * 批量把本地 JAR 的 SHA-512 映射到 Modrinth 版本（POST /version_files）。
     * "已安装"标记只能靠它：JAR 里声明的 mod id 与 Modrinth 的 project id 不是同一套标识。
     * Modrinth 未收录的哈希不会出现在结果里。
     */
    fun versionsFromHashes(hashes: List<String>): Map<String, Version> {
        val unique = hashes.distinct()
        if (unique.isEmpty()) return emptyMap()
        val body = buildJsonObject {
            put("hashes", buildJsonArray { unique.forEach { add(it) } })
            put("algorithm", "sha512")
        }
        val batch = try {
            parseVersionFiles(post("version_files", body).jsonObject)
        } catch (_: IOException) {
            null
        } catch (_: IllegalStateException) {
            null
        }
        if (batch != null) return batch
        // 镜像与直连都失败时，逐个用 GET /version_file/{hash} 识别
        val result = linkedMapOf<String, Version>()
        unique.forEach { hash -> versionFromHash(hash)?.let { result[hash] = it } }
        return result
    }

    internal fun parseVersionFiles(obj: JsonObject): Map<String, Version> = obj.mapValues { (_, value) -> parse(value) }

    /**
     * 当前项目类型可选的分类标签。
     * Modrinth 的 /tag/category 没有 plugin 分类，而插件项目实际带着模组分类（实测 19 个分类都有插件命中），所以插件沿用模组分类。
     */
    fun categories(type: ServerType): List<Category> {
        val wanted = categoryProjectType(type)
        return get("tag/category")!!.jsonArray.map { it.jsonObject }
            .filter { it.stringOrNull("project_type") == wanted }
            .map { Category(it["name"]!!.jsonPrimitive.content, it.stringOrNull("header") ?: "") }
    }

    internal fun categoryProjectType(type: ServerType): String =
        if (projectType(type) == "plugin") "mod" else projectType(type)

    fun hash(file: File, algorithm: String = "SHA-512"): String {
        val digest = MessageDigest.getInstance(algorithm)
        file.inputStream().use { input -> val buffer = ByteArray(64 * 1024); while (true) { val n = input.read(buffer); if (n < 0) break; digest.update(buffer, 0, n) } }
        return digest.digest().joinToString("") { "%02x".format(it) }
    }
    fun identified(file: File): Version? = versionFromHash(hash(file))

    /** 单个哈希识别（GET，镜像可转发）；Modrinth 未收录时返回 null */
    private fun versionFromHash(hash: String): Version? =
        get("version_file/$hash", mapOf("algorithm" to "sha512"), true)?.let(::parse)

    fun update(file: File, type: ServerType, mc: String): Version? {
        val fileHash = hash(file)
        val current = versionFromHash(fileHash) ?: return null
        val supported = loaders(type)
        check(supported.isNotEmpty()) { "不支持" }
        val body = buildJsonObject { put("loaders", buildJsonArray { supported.forEach { add(it) } }); put("game_versions", buildJsonArray { add(mc) }) }
        val req = Request.Builder().url("https://api.modrinth.com/v2/version_file/$fileHash/update?algorithm=sha512")
            .header("User-Agent", MirrorDownloads.USER_AGENT).post(body.toString().toRequestBody("application/json".toMediaType())).build()
        val latest = try {
            MirrorDownloads.read(client, req) { response ->
                check(response.isSuccessful) { "检查更新失败：HTTP ${response.code}" }
                parse(json.parseToJsonElement(response.body!!.string()))
            }
        } catch (_: IOException) {
            null
        } catch (_: IllegalStateException) {
            null
        } ?: versions(current.project, type, mc).firstOrNull()
        return latest?.takeIf { it.id != current.id }
    }
    fun plan(version: Version, type: ServerType, mc: String): List<Version> {
        val supported = loaders(type)
        val result = linkedMapOf<String, Version>()
        val visiting = hashSetOf<String>()
        fun visit(v: Version) {
            if (result.containsKey(v.project)) { require(result[v.project]?.id == v.id) { "依赖版本冲突，请手动选择兼容版本" }; return }
            require(visiting.add(v.id)) { "发现循环依赖，请手动处理" }
            require(result.size + visiting.size <= 40) { "依赖过多，请手动处理" }
            require(mc in v.games && v.loaders.any { it in supported }) { "依赖 ${v.name} 与当前 MC 版本或加载器不匹配" }
            val project = get("project/${v.project}")!!.jsonObject
            require(project["server_side"]?.jsonPrimitive?.content != "unsupported") { "${v.name} 是仅客户端扩展" }
            v.dependencies.forEach { (id, projectId) ->
                val dependency = if (id != null) parse(get("version/$id")!!) else if (projectId != null) {
                    val compatible = versions(projectId, type, mc)
                    compatible.firstOrNull { it.releaseType == "release" } ?: compatible.firstOrNull() ?: error("依赖缺少兼容版本：$projectId")
                } else error("依赖未提供项目或版本 ID")
                visit(dependency)
            }
            visiting.remove(v.id); result[v.project] = v
        }
        visit(version)
        val ordered = result.values.toList()
        for (i in ordered.indices) {
            for (j in i + 1 until ordered.size) {
                val a = ordered[i]
                val b = ordered[j]
                require(!areIncompatible(a, b)) { "依赖 ${a.name} 与 ${b.name} 声明互斥（不兼容），请手动处理" }
            }
        }
        return ordered
    }

    internal fun areIncompatible(a: Version, b: Version): Boolean {
        fun matches(spec: Pair<String?, String?>, target: Version): Boolean {
            val (verId, projId) = spec
            return when {
                verId != null -> verId == target.id
                projId != null -> projId == target.project
                else -> false
            }
        }
        return a.incompatibilities.any { matches(it, b) } || b.incompatibilities.any { matches(it, a) }
    }

    internal fun installableJar(version: Version): Download =
        version.files.firstOrNull { it.name.endsWith(".jar", true) } ?: error("没有可安装的 JAR 文件")

    fun download(version: Version, directory: File, progress: (Long, Long) -> Unit): File {
        val file = installableJar(version)
        require(file.url.toHttpUrl().scheme == "https") { "下载地址必须使用 HTTPS" }
        require(file.sha512 != null || file.sha1 != null) { "下载缺少校验值" }
        val target = ManagedFiles(directory).child(directory, file.name)
        val request = Request.Builder().url(file.url).header("User-Agent", MirrorDownloads.USER_AGENT).build()
        val part = File.createTempFile("addon-", ".part", directory)
        try {
            MirrorDownloads.read(client, request) { response ->
                check(response.isSuccessful) { "下载失败：HTTP ${response.code}" }
                val body = response.body ?: throw IOException("下载内容为空")
                val max = 1024L * 1024 * 1024
                val total = body.contentLength()
                var bytes = 0L
                body.byteStream().use { input ->
                    part.outputStream().use { output ->
                        val buffer = ByteArray(64 * 1024)
                        while (true) {
                            val count = input.read(buffer)
                            if (count < 0) break
                            bytes += count
                            if (bytes > max) throw IOException("文件大小异常")
                            output.write(buffer, 0, count)
                            progress(bytes, total)
                        }
                    }
                }
                val valid = if (file.sha512 != null) hash(part) == file.sha512 else hash(part, "SHA-1") == file.sha1
                if (!valid) throw IOException("下载校验失败")
            }
            ManagedFiles.replace(part, target)
            return target
        } finally {
            part.delete()
        }
    }
}
