package com.mcmobile.server.core.manage

import com.mcmobile.server.data.ServerType
import org.junit.Assert.*
import org.junit.Test

class AddonAliasesTest {
    @Test fun wholeChineseNameBecomesItsEnglishName() {
        assertEquals("Create", AddonAliases.altQuery("机械动力", ServerType.FABRIC))
        assertEquals("Twilight Forest", AddonAliases.altQuery(" 暮色森林 ", ServerType.NEOFORGE))
        assertEquals("Sodium", AddonAliases.altQuery("钠", ServerType.FABRIC))
    }

    @Test fun separatorsAndSpacesDoNotMatter() {
        assertEquals("Create Crafts & Additions", AddonAliases.altQuery("机械动力：创想附加", ServerType.FABRIC))
        assertEquals("Create Crafts & Additions", AddonAliases.altQuery("机械动力 创想附加", ServerType.FABRIC))
        assertEquals("Create Crafts & Additions", AddonAliases.altQuery("机械动力:创想附加", ServerType.FABRIC))
    }

    @Test fun longestEntryWinsSoShorterNameDoesNotSwallowIt() {
        val alt = AddonAliases.altQuery("机械动力：创想附加 模组", ServerType.FABRIC)
        assertNotNull(alt)
        assertTrue(alt!!.startsWith("Create Crafts & Additions"))
        assertFalse(alt.contains("机械动力"))
    }

    @Test fun singleCharacterEntriesOnlyMatchTheWholeQuery() {
        assertEquals("Sodium", AddonAliases.altQuery("钠", ServerType.FABRIC))
        assertNull(AddonAliases.altQuery("钠合金", ServerType.FABRIC))
    }

    @Test fun englishBlankAndUnknownChineseKeepTheOriginalQuery() {
        assertNull(AddonAliases.altQuery("Create", ServerType.FABRIC))
        assertNull(AddonAliases.altQuery("", ServerType.FABRIC))
        assertNull(AddonAliases.altQuery("   ", ServerType.FABRIC))
        assertNull(AddonAliases.altQuery("某个没收录的模组", ServerType.FABRIC))
    }

    @Test fun pluginNamesDoNotLeakIntoModSearch() {
        assertEquals("WorldGuard", AddonAliases.altQuery("领地", ServerType.PAPER))
        assertEquals("EssentialsX", AddonAliases.altQuery("基础插件", ServerType.PURPUR))
        assertNull(AddonAliases.altQuery("领地", ServerType.FABRIC))
    }

    @Test fun pagingKeepsTheTermThatProducedTheCurrentResults() {
        val first = AddonAliases.resolve("机械动力", ServerType.FABRIC, null, 0)
        assertEquals("Create", first.term)
        assertEquals("Create", first.alias)
        assertSame(first, AddonAliases.resolve("机械动力", ServerType.FABRIC, first, Addons.PAGE_SIZE))
        val fallenBack = AddonAliases.Resolved("机械动力", null)
        assertSame(fallenBack, AddonAliases.resolve("机械动力", ServerType.FABRIC, fallenBack, Addons.PAGE_SIZE))
        assertEquals("Create", AddonAliases.resolve("机械动力", ServerType.FABRIC, fallenBack, 0).term)
        assertEquals("Create", AddonAliases.resolve("Create", ServerType.FABRIC, null, 0).term)
    }

    @Test fun tablesAreWellFormed() {
        // 条数与 docs/mod-search-install-plan.md 写的一致；加词条时两处一起改
        assertEquals(67, AddonAliases.table("mod").size)
        assertEquals(15, AddonAliases.table("plugin").size)
        listOf("mod", "plugin").forEach { type ->
            AddonAliases.table(type).forEach { (key, value) ->
                assertTrue("键应含中文：$key", AddonAliases.hasChinese(key))
                assertFalse("值应是英文名：$value", AddonAliases.hasChinese(value))
                assertTrue("键不应含空白或分隔符：$key", key.none { it.isWhitespace() || it in ":：()（）[]【】" })
            }
        }
    }

    @Test fun malformedLinesAreRejected() {
        assertThrows(IllegalArgumentException::class.java) { AddonAliases.parse("机械动力") }
        assertThrows(IllegalArgumentException::class.java) { AddonAliases.parse("=Create") }
        assertThrows(IllegalArgumentException::class.java) { AddonAliases.parse("机械动力=") }
        assertThrows(IllegalArgumentException::class.java) { AddonAliases.parse("机械动力=Create\n机械动力=Create 2") }
        assertEquals(mapOf("机械动力" to "Create"), AddonAliases.parse("# 注释\n机械动力=Create\n"))
    }
}
