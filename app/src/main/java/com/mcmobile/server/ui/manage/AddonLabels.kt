package com.mcmobile.server.ui.manage

import com.mcmobile.server.core.manage.Addons
import com.mcmobile.server.data.ServerType
import java.util.Locale

/**
 * 界面文案：Modrinth 的分类与加载器都是英文标识，直接显示会让界面"看起来没有中文"。
 * 未知标识原样返回，不猜。
 */
private val LABELS: Map<String, String> = mapOf(
    // /tag/category 里 project_type=mod 的 19 个分类
    "adventure" to "冒险",
    "cursed" to "猎奇",
    "decoration" to "装饰",
    "economy" to "经济",
    "equipment" to "装备",
    "food" to "食物",
    "game-mechanics" to "游戏机制",
    "library" to "前置库",
    "magic" to "魔法",
    "management" to "管理",
    "minigame" to "小游戏",
    "mobs" to "生物",
    "optimization" to "优化",
    "social" to "社交",
    "storage" to "存储",
    "technology" to "科技",
    "transportation" to "交通",
    "utility" to "实用",
    "worldgen" to "世界生成",
    // 加载器：搜索结果的 display_categories 里与分类混在一起
    "fabric" to "Fabric",
    "forge" to "Forge",
    "neoforge" to "NeoForge",
    "quilt" to "Quilt",
    "paper" to "Paper",
    "folia" to "Folia",
    "purpur" to "Purpur",
    "bukkit" to "Bukkit",
    "spigot" to "Spigot",
    "sponge" to "Sponge",
    "velocity" to "Velocity",
    "waterfall" to "Waterfall",
    "liteloader" to "LiteLoader",
    "rift" to "Rift",
    "modloader" to "ModLoader",
    "datapack" to "数据包",
    // /tag/loader 里其余的加载器：模组与插件的 display_categories 同样会带上它们
    "bungeecord" to "BungeeCord",
    "geyser" to "Geyser",
    "babric" to "Babric",
    "bta-babric" to "BTA Fabric",
    "legacy-fabric" to "Legacy Fabric",
    "ornithe" to "Ornithe",
    "nilloader" to "NilLoader",
    "java-agent" to "Java Agent",
    "canvas" to "Canvas",
    "iris" to "Iris",
    "optifine" to "OptiFine",
    "minecraft" to "Minecraft",
    "vanilla" to "原版",
)

/** 分类或加载器标识的显示名 */
internal fun tagLabel(name: String): String = LABELS[name.lowercase(Locale.ROOT)] ?: name

internal fun loaderLabel(name: String): String = tagLabel(name)

/** 加载器列表的显示名，用顿号连接 */
internal fun loaderListLabel(loaders: List<String>): String = loaders.joinToString("、") { loaderLabel(it) }

/** 下载量 / 关注数：950 → 950，14316 → 1.4 万，123456789 → 1.2 亿 */
internal fun countLabel(value: Long): String = when {
    value >= 100_000_000L -> trimmed(value / 100_000_000.0) + " 亿"
    value >= 10_000L -> trimmed(value / 10_000.0) + " 万"
    else -> value.coerceAtLeast(0L).toString()
}

private fun trimmed(value: Double): String =
    String.format(Locale.US, "%.1f", value).removeSuffix(".0")

/** ISO 时间戳 → 2026-04-25；没有时间戳返回空串 */
internal fun dateLabel(iso: String): String =
    iso.take(10).takeIf { it.length == 10 && it[4] == '-' && it[7] == '-' } ?: ""

/** 模组 / 插件 */
internal fun addonKindLabel(type: ServerType): String =
    if (Addons.projectType(type) == "plugin") "插件" else "模组"
