package com.mcmobile.server.core.manage

import com.mcmobile.server.data.ServerType

/**
 * 中文名 → Modrinth 英文名 的离线词表。
 *
 * Modrinth 的标题与简介以英文为主，直接用中文搜往往只能命中带中文副标题的少数项目。
 * 这里把常见中文名换成 Modrinth 上的英文名再搜；词表里没有的词交给 [AddonAliasLookup] 查 MC 百科接口，再不行才按原词搜。
 *
 * 不抓取 MC 百科：`www.mcmod.cn/s` 会 302 到 `search.mcmod.cn/s`，而后者在 robots.txt 里对所有 UA 写着 `Disallow: /s`。
 */
object AddonAliases {
    /** 模组词表：中文名=Modrinth 英文名。每条都对着 Modrinth 搜索结果核对过，前三名结果里没有对应主项目的没有收录。 */
    private val MOD_ENTRIES = """
        机械动力=Create
        机械动力：创想附加=Create Crafts & Additions
        机械动力：航空学=Create: Aeronautics
        机械动力：汽鸣铁道=Create: Steam 'n' Rails
        机械动力：柴油动力=Create Diesel Generators
        机械动力：中央厨房=Create: Central Kitchen
        机械动力：附魔工业=Create: Enchantment Industry
        瓦尔基里天空=Valkyrien Skies
        应用能源2=Applied Energistics 2
        应用能源=Applied Energistics
        热力膨胀=Thermal Expansion
        热力基本=Thermal Foundation
        匠魂=Tinkers' Construct
        沉浸工程=Immersive Engineering
        植物魔法=Botania
        等价交换=Equivalent Exchange
        通用机械=Mekanism
        通用机械发电机=Mekanism Generators
        精制存储=Refined Storage
        存储抽屉=Storage Drawers
        超级工厂管理器=Super Factory Manager
        连锁采集=VeinMiner
        暮色森林=Twilight Forest
        冰与火之歌=Ice and Fire
        拔刀剑=SlashBlade
        启示录=Apotheosis
        农夫乐事=Farmer's Delight
        更好的下界=BetterNether
        更好的末地=BetterEnd
        血魔法=Blood Magic
        沉浸式飞机=Immersive Aircraft
        永恒枪械工坊=TaCZ
        建筑手杖=Building Wand
        鼠标手势=Mouse Tweaks
        旅行地图=JourneyMap
        世界地图=Xaero's World Map
        小地图=Xaero's Minimap
        钠=Sodium
        锂=Lithium
        磷=Phosphor
        铁氧体磁芯=FerriteCore
        铁氧体=FerriteCore
        星光=Starlight
        铱=Iridium
        实体剔除=Entity Culling
        动态光源=Dynamic Lights
        虹膜=Iris
        光影=Iris
        织物接口=Fabric API
        背包整理=Inventory Sorting
        一键整理=Inventory Profiles Next
        饥饿显示=AppleSkin
        饰品栏=Curios
        林业=Forestry
        吸血鬼=Vampirism
        灾厄=Cataclysm
        无中生有=Ex Nihilo
        幸运方块=Lucky Block
        墓碑=Universal Graves
        砍树=Tree Harvester
        合成表=JEI
        物品管理=JEI
        起源=Origins
        新生魔艺=Ars Nouveau
        Alex的生物=Alex's Mobs
        遥远地平线=Distant Horizons
        模组菜单=Mod Menu
    """.trimIndent()

    /** 插件词表：模组与插件分开，避免「领地」在模组搜索里命中 WorldGuard */
    private val PLUGIN_ENTRIES = """
        基础插件=EssentialsX
        创世神=WorldEdit
        世界编辑=WorldEdit
        领地=WorldGuard
        世界保护=WorldGuard
        权限=LuckPerms
        经济=Vault
        多世界=Multiverse-Core
        卫星地图=Dynmap
        蓝图地图=BlueMap
        粘液科技=Slimefun
        商店=ChestShop
        核心保护=CoreProtect
        跨版本=ViaVersion
        城镇=Towny
    """.trimIndent()

    /** 匹配时忽略的字符：写「机械动力：创想附加」或「机械动力 创想附加」都能命中 */
    private val SEPARATORS = charArrayOf(':', '：', '(', ')', '（', '）', '[', ']', '【', '】')
    private const val SEPARATOR_PATTERN = "[\\s:：()（）\\[\\]【】]*"

    private val mods = parse(MOD_ENTRIES)
    private val plugins = parse(PLUGIN_ENTRIES)
    private val modKeys = mods.keys.sortedByDescending { it.length }
    private val pluginKeys = plugins.keys.sortedByDescending { it.length }

    /** 实际发给 Modrinth 的词，以及它来自词表的哪个英文名（按原词搜时为 null） */
    data class Resolved(val term: String, val alias: String?)

    internal fun parse(raw: String): Map<String, String> {
        val table = LinkedHashMap<String, String>()
        raw.lineSequence().map { it.trim() }.filter { it.isNotEmpty() && !it.startsWith("#") }.forEach { line ->
            val at = line.indexOf('=')
            require(at > 0 && at < line.lastIndex) { "词表行应为「中文名=英文名」：$line" }
            val key = normalize(line.substring(0, at))
            val value = line.substring(at + 1).trim()
            require(key.isNotEmpty() && value.isNotEmpty()) { "词表行缺中文名或英文名：$line" }
            require(table.put(key, value) == null) { "词表里重复的中文名：$key" }
        }
        return table
    }

    private fun normalize(text: String): String = text.filterNot { it.isWhitespace() || it in SEPARATORS }

    fun hasChinese(text: String): Boolean = text.any { it.code in 0x4E00..0x9FFF || it.code in 0x3400..0x4DBF }

    internal fun table(projectType: String): Map<String, String> = if (projectType == "plugin") plugins else mods

    private fun keys(projectType: String): List<String> = if (projectType == "plugin") pluginKeys else modKeys

    /** 命中词表时返回改写后的查询；没命中返回 null，调用方按原词搜 */
    fun altQuery(query: String, type: ServerType): String? = altQuery(query, Addons.projectType(type))

    internal fun altQuery(query: String, projectType: String): String? {
        if (!hasChinese(query)) return null
        val table = table(projectType)
        table[normalize(query)]?.let { return it }
        var alt = query.trim()
        var hit = false
        for (key in keys(projectType)) {
            // 单字键只做整词匹配：避免把「钠合金」这类词拆坏
            if (key.length < 2) continue
            val regex = Regex(key.map { Regex.escape(it.toString()) }.joinToString(SEPARATOR_PATTERN))
            if (!regex.containsMatchIn(alt)) continue
            alt = regex.replaceFirst(alt, Regex.escapeReplacement(table.getValue(key)))
            hit = true
        }
        return if (hit) alt.trim().ifEmpty { null } else null
    }

    /**
     * 第一页按词表解析；翻页沿用上一次实际发出的词，
     * 否则「别名零结果后回退原词」再翻页会又切回别名。
     */
    fun resolve(query: String, type: ServerType, previous: Resolved?, offset: Int): Resolved {
        if (offset > 0 && previous != null) return previous
        val alias = altQuery(query, type)
        return Resolved(alias ?: query.trim(), alias)
    }
}
