package com.mcmobile.server.ui.manage

import com.mcmobile.server.data.ServerType
import org.junit.Assert.*
import org.junit.Test

class AddonLabelsTest {
    @Test fun everyModCategoryHasAChineseLabel() {
        val categories = listOf(
            "adventure", "cursed", "decoration", "economy", "equipment", "food", "game-mechanics",
            "library", "magic", "management", "minigame", "mobs", "optimization", "social", "storage",
            "technology", "transportation", "utility", "worldgen",
        )
        assertEquals(19, categories.size)
        categories.forEach { name ->
            val label = tagLabel(name)
            assertNotEquals("分类 $name 没有中文名", name, label)
            assertTrue("分类 $name 的显示名应是中文", label.any { it.code in 0x4E00..0x9FFF })
        }
    }

    @Test fun loadersUseTheirProperNamesAndUnknownOnesStayUntouched() {
        assertEquals("Fabric", loaderLabel("fabric"))
        assertEquals("NeoForge", loaderLabel("neoforge"))
        assertEquals("Paper", loaderLabel("paper"))
        assertEquals("Fabric", loaderLabel("FABRIC"))
        assertEquals("Fabric、Quilt", loaderListLabel(listOf("fabric", "quilt")))
        assertEquals("something-else", loaderLabel("something-else"))
    }

    @Test fun everyModrinthLoaderHasAProperDisplayName() {
        // /tag/loader 的全部标识；原样显示会露出 bungeecord 这种全小写的标识
        val loaders = listOf(
            "babric", "bta-babric", "bukkit", "bungeecord", "canvas", "datapack", "fabric", "folia", "forge",
            "geyser", "iris", "java-agent", "legacy-fabric", "liteloader", "minecraft", "modloader", "neoforge",
            "nilloader", "optifine", "ornithe", "paper", "purpur", "quilt", "rift", "spigot", "sponge", "vanilla",
            "velocity", "waterfall",
        )
        assertEquals(29, loaders.size)
        loaders.forEach { name ->
            assertNotEquals("加载器 $name 没有显示名", name, tagLabel(name))
        }
    }

    @Test fun countsUseChineseUnits() {
        assertEquals("0", countLabel(0))
        assertEquals("950", countLabel(950))
        assertEquals("1 万", countLabel(10_000))
        assertEquals("1.4 万", countLabel(14_316))
        assertEquals("1.2 亿", countLabel(123_456_789))
        assertEquals("0", countLabel(-5))
    }

    @Test fun datesKeepOnlyTheDay() {
        assertEquals("2026-04-25", dateLabel("2026-04-25T07:06:45.451900+00:00"))
        assertEquals("", dateLabel(""))
        assertEquals("", dateLabel("2026"))
    }

    @Test fun kindLabelFollowsProjectType() {
        assertEquals("模组", addonKindLabel(ServerType.FABRIC))
        assertEquals("模组", addonKindLabel(ServerType.NEOFORGE))
        assertEquals("插件", addonKindLabel(ServerType.PAPER))
        assertEquals("插件", addonKindLabel(ServerType.PURPUR))
    }
}
