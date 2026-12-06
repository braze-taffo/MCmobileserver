package com.mcmobile.server.core.manage

import com.mcmobile.server.data.ServerType
import kotlinx.serialization.json.*
import org.junit.Assert.*
import org.junit.Test

class AddonSearchTest {
    @Test fun searchAlwaysConstrainsGameLoaderServerAndProjectType() {
        val args = Addons.searchParameters("  中文 mod  ", ServerType.NEOFORGE, "1.21.1", 20, Addons.Sort.UPDATED)
        assertEquals("中文 mod", args["query"]); assertEquals("updated", args["index"]); assertEquals("20", args["offset"])
        val facets = Json.parseToJsonElement(args.getValue("facets")).jsonArray.map { it.jsonArray.single().jsonPrimitive.content }.toSet()
        assertEquals(setOf("project_type:mod", "categories:neoforge", "versions:1.21.1", "server_side!=unsupported"), facets)
    }
    @Test fun paginationUsesTotalRatherThanFullPageHeuristic() {
        val page = Addons.parseSearch(Json.parseToJsonElement("""{"hits":[{"project_id":"id","title":"Test","description":"desc","downloads":3}],"total_hits":22,"offset":20}""").jsonObject)
        assertTrue(page.hasNext)
        assertFalse(page.copy(total = 21).hasNext)
        assertEquals("id", page.hits.single().id)
    }
    @Test fun vanillaCannotSearchInstallableMods() {
        assertThrows(IllegalStateException::class.java) { Addons.searchParameters("", ServerType.VANILLA, "1.21.1", 0, Addons.Sort.RELEVANCE) }
    }
    @Test fun purpurUsesPurpurAndPaperLoadersAndPluginsDirectory() {
        assertEquals(listOf("purpur", "paper"), Addons.loaders(ServerType.PURPUR))
        assertEquals("plugins", Addons.directory(ServerType.PURPUR))
        assertEquals("plugin", Addons.projectType(ServerType.PURPUR))
        assertEquals("plugin", Addons.projectType(ServerType.PAPER))
        assertEquals("plugin", Addons.projectType(ServerType.FOLIA))
        assertEquals("mod", Addons.projectType(ServerType.FABRIC))
        val args = Addons.searchParameters("EssentialsX", ServerType.PURPUR, "1.21.4", 0, Addons.Sort.RELEVANCE)
        val facetGroups = Json.parseToJsonElement(args.getValue("facets")).jsonArray.map { group ->
            group.jsonArray.map { it.jsonPrimitive.content }.toSet()
        }.toSet()
        assertTrue(setOf("project_type:plugin") in facetGroups)
        assertTrue(setOf("categories:purpur", "categories:paper") in facetGroups)
        assertTrue(setOf("versions:1.21.4") in facetGroups)
    }

    @Test fun pluginsReuseModCategoriesBecauseModrinthHasNoPluginCategories() {
        assertEquals("mod", Addons.categoryProjectType(ServerType.PAPER))
        assertEquals("mod", Addons.categoryProjectType(ServerType.FOLIA))
        assertEquals("mod", Addons.categoryProjectType(ServerType.PURPUR))
        assertEquals("mod", Addons.categoryProjectType(ServerType.FABRIC))
    }

    @Test fun pageSizeIsOneConstantSharedByLimitAndOffset() {
        assertEquals(40, Addons.PAGE_SIZE)
        val first = Addons.searchParameters("", ServerType.FABRIC, "1.21.1", 0, Addons.Sort.RELEVANCE)
        assertEquals(Addons.PAGE_SIZE.toString(), first["limit"])
        val second = Addons.searchParameters("", ServerType.FABRIC, "1.21.1", Addons.PAGE_SIZE, Addons.Sort.RELEVANCE)
        assertEquals("40", second["offset"])
        assertEquals(Addons.PAGE_SIZE.toString(), second["limit"])
    }

    @Test fun categoryFilterIsAnExtraAndGroupWhereAnySelectedCategoryMatches() {
        fun groups(categories: List<String>): Set<Set<String>> =
            Json.parseToJsonElement(Addons.searchParameters("x", ServerType.FABRIC, "1.21.1", 0, Addons.Sort.RELEVANCE, categories).getValue("facets"))
                .jsonArray.map { group -> group.jsonArray.map { it.jsonPrimitive.content }.toSet() }.toSet()
        val plain = groups(emptyList())
        assertEquals(4, plain.size)
        val filtered = groups(listOf("optimization", "utility"))
        assertEquals(5, filtered.size)
        // 选中的分类在同一个 OR 组里，这一组再与类型 / 加载器 / 版本 / 服务端支持同时成立
        assertTrue(setOf("categories:optimization", "categories:utility") in filtered)
        assertTrue(plain.all { it in filtered })
    }

    @Test fun newSortsMapToModrinthIndexes() {
        assertEquals("follows", Addons.searchParameters("", ServerType.FABRIC, "1.21.1", 0, Addons.Sort.FOLLOWS)["index"])
        assertEquals("newest", Addons.searchParameters("", ServerType.FABRIC, "1.21.1", 0, Addons.Sort.NEWEST)["index"])
        assertEquals("downloads", Addons.searchParameters("", ServerType.FABRIC, "1.21.1", 0, Addons.Sort.DOWNLOADS)["index"])
        assertEquals("relevance", Addons.searchParameters("", ServerType.FABRIC, "1.21.1", 0, Addons.Sort.RELEVANCE)["index"])
    }

    @Test fun parseSearchReadsAuthorIconCategoriesFollowsAndSlug() {
        val page = Addons.parseSearch(Json.parseToJsonElement(
            """{"hits":[{"project_id":"id","title":"Test","description":"desc","downloads":3,"author":"someone","icon_url":"https://cdn.modrinth.com/data/x/icon.png","display_categories":["fabric","optimization"],"follows":12,"date_modified":"2026-01-02T03:04:05.000Z","slug":"test-mod"}],"total_hits":1,"offset":0}"""
        ).jsonObject)
        val hit = page.hits.single()
        assertEquals("someone", hit.author)
        assertEquals("https://cdn.modrinth.com/data/x/icon.png", hit.iconUrl)
        assertEquals(listOf("fabric", "optimization"), hit.categories)
        assertEquals(12L, hit.follows)
        assertEquals("2026-01-02T03:04:05.000Z", hit.dateModified)
        assertEquals("test-mod", hit.slug)
    }

    @Test fun parseSearchToleratesMissingOptionalFields() {
        val hit = Addons.parseSearch(Json.parseToJsonElement(
            """{"hits":[{"project_id":"id","title":"Test","description":"desc","downloads":3}],"total_hits":1,"offset":0}"""
        ).jsonObject).hits.single()
        assertEquals("", hit.author)
        assertNull(hit.iconUrl)
        assertTrue(hit.categories.isEmpty())
        assertEquals(0L, hit.follows)
        assertEquals("", hit.dateModified)
        assertEquals("", hit.slug)
    }

    @Test fun compatibilityNeedsGameVersionLoaderAndJar() {
        fun version(games: List<String>, loaders: List<String>, file: String) = Addons.Version(
            id = "v", project = "p", name = "P", number = "1", loaders = loaders, games = games,
            files = listOf(Addons.Download(file, "https://unused.invalid", "hash", null)), dependencies = emptyList(),
        )
        assertTrue(Addons.isCompatible(version(listOf("1.21.1"), listOf("fabric"), "p-1.jar"), ServerType.FABRIC, "1.21.1"))
        assertFalse(Addons.isCompatible(version(listOf("1.20.1"), listOf("fabric"), "p-1.jar"), ServerType.FABRIC, "1.21.1"))
        assertFalse(Addons.isCompatible(version(listOf("1.21.1"), listOf("neoforge"), "p-1.jar"), ServerType.FABRIC, "1.21.1"))
        assertFalse(Addons.isCompatible(version(listOf("1.21.1"), listOf("fabric"), "p-1.zip"), ServerType.FABRIC, "1.21.1"))
        // Purpur 实例同时接受 purpur 与 paper 插件
        assertTrue(Addons.isCompatible(version(listOf("1.21.4"), listOf("paper"), "p-1.jar"), ServerType.PURPUR, "1.21.4"))
    }

    @Test fun versionFilesMapHashesToParsedVersionsWithPrimaryFileFirst() {
        val mapped = Addons.parseVersionFiles(Json.parseToJsonElement(
            """{"abc123":{"id":"v1","project_id":"p1","name":"Parent","version_number":"1.2.3","loaders":["fabric"],"game_versions":["1.21.1"],"version_type":"release","date_published":"2026-01-02T03:04:05.000Z","downloads":42,"dependencies":[{"version_id":"dep-v","project_id":"dep","dependency_type":"required"},{"project_id":"opt","dependency_type":"optional"},{"project_id":"bad","dependency_type":"incompatible"}],"files":[{"filename":"p1-1.2.3-sources.jar","url":"https://cdn.modrinth.com/data/p1/versions/v1/p1-1.2.3-sources.jar","hashes":{"sha512":"s512-src","sha1":"s1-src"},"primary":false,"size":2048},{"filename":"p1-1.2.3.jar","url":"https://cdn.modrinth.com/data/p1/versions/v1/p1-1.2.3.jar","hashes":{"sha512":"s512","sha1":"s1"},"primary":true,"size":1048576}]}}"""
        ).jsonObject)
        val version = mapped.getValue("abc123")
        assertEquals("p1", version.project)
        assertEquals("1.2.3", version.number)
        assertEquals("release", version.releaseType)
        assertEquals(42L, version.downloads)
        assertNull(version.changelog)
        assertEquals(listOf("dep-v" to "dep"), version.dependencies)
        assertEquals(listOf(null to "opt"), version.optional)
        assertEquals(listOf(null to "bad"), version.incompatibilities)
        assertEquals("p1-1.2.3.jar", version.files.first().name)
        assertEquals(1048576L, version.files.first().size)
        assertEquals("s512", version.files.first().sha512)
        assertEquals("s1", version.files.first().sha1)
        assertEquals("p1-1.2.3-sources.jar", version.files.last().name)
        assertEquals("p1-1.2.3.jar", Addons.installableJar(version).name)
    }

    @Test fun emptyBatchLookupsNeverTouchTheNetwork() {
        assertEquals(emptyMap<String, Addons.Version>(), Addons.versionsFromHashes(emptyList()))
        assertEquals(emptyMap<String, Addons.Project>(), Addons.projects(emptyList()))
    }

    @Test fun parseProjectReadsDetailFields() {
        val project = Addons.parseProject(Json.parseToJsonElement(
            """{"id":"p1","slug":"veinminer","title":"VeinMiner","description":"desc","body":"# Body","downloads":110392824,"followers":7255,"categories":["equipment","utility"],"updated":"2026-04-25T07:06:45.451900+00:00","license":{"id":"AGPL-3.0-only","name":"GNU Affero General Public License v3.0 only"},"icon_url":"https://cdn.modrinth.com/data/x/icon.png","source_url":"https://github.com/MiraculixxT/Veinminer","issues_url":null,"wiki_url":"https://example.invalid/wiki","discord_url":"https://dc.mutils.net"}"""
        ).jsonObject)
        assertEquals("p1", project.id)
        assertEquals("veinminer", project.slug)
        assertEquals("VeinMiner", project.title)
        assertEquals("# Body", project.body)
        assertEquals(110392824L, project.downloads)
        assertEquals(7255L, project.follows)
        assertEquals(listOf("equipment", "utility"), project.categories)
        assertEquals("2026-04-25T07:06:45.451900+00:00", project.updated)
        assertEquals("GNU Affero General Public License v3.0 only", project.license)
        assertEquals("https://github.com/MiraculixxT/Veinminer", project.sourceUrl)
        assertNull(project.issuesUrl)
        assertEquals("https://example.invalid/wiki", project.wikiUrl)
        assertEquals("https://dc.mutils.net", project.discordUrl)
    }

    @Test fun parseProjectToleratesMissingOptionalFields() {
        val project = Addons.parseProject(Json.parseToJsonElement("""{"id":"p1","title":"T"}""").jsonObject)
        assertEquals("", project.description)
        assertEquals("", project.body)
        assertEquals(0L, project.downloads)
        assertEquals(0L, project.follows)
        assertTrue(project.categories.isEmpty())
        assertEquals("", project.updated)
        assertEquals("", project.license)
        assertNull(project.iconUrl)
        assertNull(project.sourceUrl)
    }
}
