package com.mcmobile.server.ui.files

import java.time.Instant
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import java.util.Locale

/**
 * 文件列表的文案：类型名、大小、时间、面包屑分段。
 * 全是纯函数，不依赖 Compose，方便单测。
 */
internal enum class FileKind(val label: String) {
    FOLDER("文件夹"),
    MOD("模组 / 插件"),
    CONFIG("配置"),
    TEXT("文本"),
    ARCHIVE("压缩包"),
    IMAGE("图片"),
    LOG("日志"),
    OTHER("文件"),
}

private val CONFIG_EXTENSIONS = setOf("properties", "json", "toml", "yaml", "yml", "cfg", "conf", "ini", "xml")
private val TEXT_EXTENSIONS = setOf("txt", "md", "csv")
private val ARCHIVE_EXTENSIONS = setOf("zip", "tar", "gz", "xz", "7z", "bz2")
private val IMAGE_EXTENSIONS = setOf("png", "jpg", "jpeg", "gif", "webp", "bmp")

/** 按扩展名判断类型；文件夹优先于扩展名 */
internal fun fileKind(name: String, isDirectory: Boolean): FileKind {
    if (isDirectory) return FileKind.FOLDER
    val lower = name.lowercase(Locale.ROOT)
    if (lower.endsWith(".log") || lower.endsWith(".log.gz")) return FileKind.LOG
    return when (val extension = lower.substringAfterLast('.', "")) {
        "jar" -> FileKind.MOD
        in CONFIG_EXTENSIONS -> FileKind.CONFIG
        in TEXT_EXTENSIONS -> FileKind.TEXT
        in ARCHIVE_EXTENSIONS -> FileKind.ARCHIVE
        in IMAGE_EXTENSIONS -> FileKind.IMAGE
        else -> FileKind.OTHER
    }
}

private fun trimmed(value: Double): String =
    String.format(Locale.US, "%.1f", value).removeSuffix(".0")

/** 0 → 0 B，1024 → 1 KB，30140037 → 28.7 MB */
internal fun sizeLabel(bytes: Long): String {
    val safe = bytes.coerceAtLeast(0L)
    return when {
        safe < 1024L -> "${safe} B"
        safe < 1024L * 1024 -> trimmed(safe / 1024.0) + " KB"
        safe < 1024L * 1024 * 1024 -> trimmed(safe / 1048576.0) + " MB"
        else -> trimmed(safe / 1073741824.0) + " GB"
    }
}

private val CLOCK: DateTimeFormatter = DateTimeFormatter.ofPattern("HH:mm")

/** 今天显示「今天 14:02」，其余显示 2026-12-05；没有时间返回空串 */
internal fun timeLabel(millis: Long, now: Long = System.currentTimeMillis()): String {
    if (millis <= 0L) return ""
    val zone = ZoneId.systemDefault()
    val time = Instant.ofEpochMilli(millis).atZone(zone)
    val today = Instant.ofEpochMilli(now).atZone(zone).toLocalDate()
    return if (time.toLocalDate() == today) "今天 " + time.format(CLOCK) else time.toLocalDate().toString()
}

/** "mods/1.21.1" → ["mods", "1.21.1"]；根目录（空串）→ 空列表 */
internal fun breadcrumbSegments(relativePath: String): List<String> =
    relativePath.split('/').filter { it.isNotEmpty() }
