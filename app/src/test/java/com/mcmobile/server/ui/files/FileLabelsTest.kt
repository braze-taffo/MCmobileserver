package com.mcmobile.server.ui.files

import org.junit.Assert.*
import org.junit.Test
import java.time.LocalDateTime
import java.time.ZoneId

class FileLabelsTest {
    @Test fun sizesUseReadableUnits() {
        assertEquals("0 B", sizeLabel(0))
        assertEquals("512 B", sizeLabel(512))
        assertEquals("1 KB", sizeLabel(1024))
        assertEquals("1.2 KB", sizeLabel(1234))
        assertEquals("28.7 MB", sizeLabel(30_140_037))
        assertEquals("1 GB", sizeLabel(1024L * 1024 * 1024))
        assertEquals("0 B", sizeLabel(-5))
    }

    @Test fun unknownTimeStaysBlank() {
        assertEquals("", timeLabel(0, 1))
        assertEquals("", timeLabel(-1, 1))
    }

    @Test fun todayShowsClockAndOtherDaysShowDate() {
        val zone = ZoneId.systemDefault()
        val now = LocalDateTime.of(2026, 12, 5, 14, 2).atZone(zone).toInstant().toEpochMilli()
        val today = LocalDateTime.of(2026, 12, 5, 9, 30).atZone(zone).toInstant().toEpochMilli()
        val yesterday = LocalDateTime.of(2026, 12, 4, 9, 30).atZone(zone).toInstant().toEpochMilli()
        assertEquals("今天 09:30", timeLabel(today, now))
        assertEquals("2026-12-04", timeLabel(yesterday, now))
    }

    @Test fun kindsFollowExtension() {
        assertEquals(FileKind.MOD, fileKind("fabric-api-0.116.19+1.21.1.jar", false))
        assertEquals(FileKind.CONFIG, fileKind("server.properties", false))
        assertEquals(FileKind.CONFIG, fileKind("config.json", false))
        assertEquals(FileKind.TEXT, fileKind("notes.txt", false))
        assertEquals(FileKind.ARCHIVE, fileKind("backup.zip", false))
        assertEquals(FileKind.IMAGE, fileKind("icon.PNG", false))
        assertEquals(FileKind.LOG, fileKind("latest.log", false))
        assertEquals(FileKind.LOG, fileKind("2026-12-05-1.log.gz", false))
        assertEquals(FileKind.OTHER, fileKind("server", false))
    }

    @Test fun foldersWinOverExtension() {
        assertEquals(FileKind.FOLDER, fileKind("mods.jar", true))
        assertEquals(FileKind.FOLDER, fileKind("config", true))
    }

    @Test fun everyKindHasALabel() {
        FileKind.entries.forEach { kind -> assertTrue(kind.label.isNotBlank()) }
    }

    @Test fun breadcrumbsSplitOnSlash() {
        assertEquals(emptyList<String>(), breadcrumbSegments(""))
        assertEquals(listOf("mods"), breadcrumbSegments("mods"))
        assertEquals(listOf("mods", "1.21.1"), breadcrumbSegments("mods/1.21.1"))
        assertEquals(listOf("mods", "1.21.1"), breadcrumbSegments("/mods/1.21.1/"))
    }
}
