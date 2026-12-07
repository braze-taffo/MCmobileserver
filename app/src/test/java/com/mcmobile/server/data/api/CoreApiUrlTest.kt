package com.mcmobile.server.data.api

import org.junit.Assert.assertEquals
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test

/** URL 拼接是纯字符串逻辑，但错一段就 404，值得锁死 */
class CoreApiUrlTest {

    @Test
    fun fabricServerJarUrl_containsInstallerSegment() {
        // meta 只提供 /{game}/{loader}/{installer}/server/jar；缺 installer 段的旧路径实测 404
        val url = CoreApi.fabricServerJarUrl("1.21.1", "0.19.5", "1.1.2")
        assertEquals(
            "https://meta.fabricmc.net/v2/versions/loader/1.21.1/0.19.5/1.1.2/server/jar",
            url,
        )
        assertTrue(url.endsWith("/0.19.5/1.1.2/server/jar"))
    }

    @Test
    fun installerUrls() {
        assertEquals(
            "https://maven.neoforged.net/releases/net/neoforged/neoforge/26.2.0.88/neoforge-26.2.0.88-installer.jar",
            CoreApi.neoForgeInstallerUrl("26.2.0.88"),
        )
        assertEquals(
            "https://maven.minecraftforge.net/net/minecraftforge/forge/1.21.1-52.0.1/forge-1.21.1-52.0.1-installer.jar",
            CoreApi.forgeInstallerUrl("1.21.1", "52.0.1"),
        )
        assertEquals(
            "https://maven.minecraftforge.net/net/minecraftforge/forge/1.12.2-14.23.5.2859/forge-1.12.2-14.23.5.2859-installer.jar",
            CoreApi.forgeInstallerUrl("1.12.2", "14.23.5.2859"),
        )
        assertEquals(
            "https://maven.minecraftforge.net/net/minecraftforge/forge/1.7.10-10.13.4.1614-1.7.10/forge-1.7.10-10.13.4.1614-1.7.10-installer.jar",
            CoreApi.forgeInstallerUrl("1.7.10", "10.13.4.1614"),
        )
        assertEquals(
            "https://maven.minecraftforge.net/net/minecraftforge/forge/1.7.10-10.13.4.1614-1.7.10/forge-1.7.10-10.13.4.1614-1.7.10-installer.jar",
            CoreApi.forgeInstallerUrl("1.7.10", "10.13.4.1614-1.7.10"),
        )
        assertEquals(
            "https://maven.minecraftforge.net/net/minecraftforge/forge/1.7.10-10.13.4.1614-1.7.10/forge-1.7.10-10.13.4.1614-1.7.10-installer.jar",
            CoreApi.forgeInstallerUrl("1.7.10", "1.7.10-10.13.4.1614-1.7.10"),
        )
        // 早期无分支后缀的 1.7.10 / 1.8.9 旧构建不应误拼后缀
        assertEquals(
            "https://maven.minecraftforge.net/net/minecraftforge/forge/1.7.10-10.13.0.1174/forge-1.7.10-10.13.0.1174-installer.jar",
            CoreApi.forgeInstallerUrl("1.7.10", "10.13.0.1174"),
        )
        assertEquals(
            "https://maven.minecraftforge.net/net/minecraftforge/forge/1.8.9-11.15.1.1747/forge-1.8.9-11.15.1.1747-installer.jar",
            CoreApi.forgeInstallerUrl("1.8.9", "11.15.1.1747"),
        )
        assertEquals(
            "https://maven.minecraftforge.net/net/minecraftforge/forge/1.8.9-11.15.1.2318-1.8.9/forge-1.8.9-11.15.1.2318-1.8.9-installer.jar",
            CoreApi.forgeInstallerUrl("1.8.9", "11.15.1.2318"),
        )
        assertEquals(
            "https://maven.minecraftforge.net/net/minecraftforge/forge/1.9.4-12.17.0.2317-1.9.4/forge-1.9.4-12.17.0.2317-1.9.4-installer.jar",
            CoreApi.forgeInstallerUrl("1.9.4", "12.17.0.2317"),
        )
        assertEquals(
            "https://maven.minecraftforge.net/net/minecraftforge/forge/1.10-12.18.0.2000-1.10.0/forge-1.10-12.18.0.2000-1.10.0-installer.jar",
            CoreApi.forgeInstallerUrl("1.10", "12.18.0.2000"),
        )
        assertEquals(
            "https://maven.minecraftforge.net/net/minecraftforge/forge/1.9-12.16.1.1887/forge-1.9-12.16.1.1887-installer.jar",
            CoreApi.forgeInstallerUrl("1.9", "12.16.1.1887"),
        )
        assertEquals(
            "https://maven.minecraftforge.net/net/minecraftforge/forge/1.9-12.16.1.1938-1.9.0/forge-1.9-12.16.1.1938-1.9.0-installer.jar",
            CoreApi.forgeInstallerUrl("1.9", "12.16.1.1938"),
        )
    }

    @Test
    fun supportedForgePromos_includes1710UpwardsAndSortsDescending() {
        val promos = mapOf(
            "1.6.4" to ("9.11.1.1345" to "9.11.1.1345"),
            "1.7.2" to ("10.12.2.1161" to "10.12.2.1161"),
            "1.7.10" to ("10.13.4.1614" to "10.13.4.1614"),
            "1.12.2" to ("14.23.5.2859" to "14.23.5.2860"),
            "1.16.5" to ("36.2.34" to "36.2.42"),
            "1.17.1" to ("" to "37.1.1"),
            "1.21.1" to ("52.1.20" to "52.1.20"),
            "26.3" to ("" to "66.1.9"),
            "1.21.4-rc1" to ("54.0.0" to "54.0.0"),
            "26.3-beta" to ("66.1.0" to "66.1.0"),
        )
        val filtered = CoreApi.supportedForgePromos(promos)
        assertEquals(
            listOf(
                "26.3" to "66.1.9",
                "1.21.1" to "52.1.20",
                "1.17.1" to "37.1.1",
                "1.16.5" to "36.2.34",
                "1.12.2" to "14.23.5.2859",
                "1.7.10" to "10.13.4.1614",
            ),
            filtered,
        )
    }

    @Test
    fun newestStable_prefersStableAndFallsBackToFirst() {
        val mixed = listOf(
            CoreApi.FabricArtifact("0.19.5", stable = true),
            CoreApi.FabricArtifact("0.20.0-beta", stable = false),
        )
        assertEquals("0.19.5", CoreApi.newestStable(mixed))

        val allUnstable = listOf(
            CoreApi.FabricArtifact("0.20.0", stable = false),
            CoreApi.FabricArtifact("0.19.9", stable = false),
        )
        assertEquals("0.20.0", CoreApi.newestStable(allUnstable))
        assertEquals(null, CoreApi.newestStable(emptyList()))
    }

    @Test
    fun purpurDownloadUrl_andMetadataParsing() {
        assertEquals(
            "https://api.purpurmc.org/v2/purpur/1.21.4/2416/download",
            CoreApi.purpurDownloadUrl("1.21.4", "2416"),
        )
        val versions = CoreApi.parsePurpurVersions(
            """{"project":"purpur","versions":["1.14.1","1.21.1","1.21.4-rc1","25w02a","1.21.4","1.21.1"]}""",
        )
        assertEquals(listOf("1.21.4", "1.21.1", "1.14.1"), versions)

        val dl = CoreApi.parsePurpurLatestBuild(
            "1.21.4",
            """{"project":"purpur","version":"1.21.4","build":"2416","result":"SUCCESS","md5":"0123456789abcdef0123456789abcdef"}""",
        )
        assertEquals("2416", dl.build)
        assertEquals("0123456789abcdef0123456789abcdef", dl.md5)
        assertEquals("https://api.purpurmc.org/v2/purpur/1.21.4/2416/download", dl.url)

        assertThrows(IllegalStateException::class.java) {
            CoreApi.parsePurpurLatestBuild(
                "1.21.4",
                """{"build":"2417","result":"FAILURE","md5":"deadbeef"}""",
            )
        }
    }
}
