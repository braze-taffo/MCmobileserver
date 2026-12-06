package com.mcmobile.server.core.manage

import com.mcmobile.server.core.files.ManagedFiles
import com.mcmobile.server.data.ServerType
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File
import java.io.IOException
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream

class AddonInstallTest {
    @get:Rule val temp = TemporaryFolder()

    private class Fixture(val version: Addons.Version, val jar: File) {
        val filename get() = version.files.single().name
    }

    private fun fixture(id: String, number: String = "1", vararg dependencies: Fixture): Fixture {
        val jar = temp.newFile()
        ZipOutputStream(jar.outputStream()).use { zip ->
            zip.putNextEntry(ZipEntry("fabric.mod.json"))
            zip.write("""{"id":"$id","version":"$number"}""".toByteArray())
            zip.closeEntry()
        }
        val version = Addons.Version(
            "$id-$number", id, id, number, listOf("fabric"), listOf("1.21.1"),
            listOf(Addons.Download("$id-$number.jar", "https://unused.invalid", Addons.hash(jar), null)),
            dependencies.map { it.version.id to it.version.project },
        )
        return Fixture(version, jar)
    }

    private fun install(root: File, vararg plan: Fixture, previous: File? = null): List<String> {
        val requested = mutableListOf<String>()
        AddonInstall.install(root, ServerType.FABRIC, plan.map { it.version }, previous, {}) { version, destination, _ ->
            requested += version.project
            val fixture = plan.single { it.version.id == version.id }
            fixture.jar.copyTo(File(destination, fixture.filename))
        }
        return requested
    }

    @Test fun reusesMatchingParentAndStillDownloadsMissingTransitiveDependency() {
        val depot = temp.newFolder()
        val root = File(depot, "server").apply { mkdir() }
        val mods = File(root, "mods").apply { mkdir() }
        val leaf = fixture("leaf")
        val parent = fixture("parent", "1", leaf)
        val first = fixture("first", "1", parent)
        val second = fixture("second", "1", parent)
        val renamed = parent.jar.copyTo(File(mods, "renamed-parent.jar"))
        assertTrue(renamed.setLastModified(946684800000L))
        val modified = renamed.lastModified()

        assertEquals(listOf("leaf", "first"), install(root, leaf, parent, first))
        assertEquals(listOf("second"), install(root, leaf, parent, second))
        assertEquals(modified, renamed.lastModified())
        assertEquals(Addons.hash(parent.jar), Addons.hash(renamed))
        assertEquals(setOf(leaf.filename, renamed.name, first.filename, second.filename), mods.list()!!.toSet())
        assertEquals(listOf("server"), depot.list()!!.toList())
        assertEquals(listOf("mods"), root.list()!!.toList())
    }

    @Test fun replacesAnActualOldVersionWithoutLeavingAnArchive() {
        val depot = temp.newFolder()
        val root = File(depot, "server").apply { mkdir() }
        val mods = File(root, "mods").apply { mkdir() }
        val old = fixture("parent")
        val newer = fixture("parent", "2")
        val previous = old.jar.copyTo(File(mods, "${old.filename}.disabled"))

        assertEquals(listOf("parent"), install(root, newer, previous = previous))
        assertFalse(previous.exists())
        assertEquals(listOf("${newer.filename}.disabled"), mods.list()!!.toList())
        assertEquals(listOf("server"), depot.list()!!.toList())
    }

    @Test fun failedDownloadLeavesInstalledFilesInPlaceAndClearsPartialFiles() {
        val depot = temp.newFolder()
        val root = File(depot, "server").apply { mkdir() }
        val mods = File(root, "mods").apply { mkdir() }
        val old = fixture("parent")
        val newer = fixture("parent", "2")
        val downstream = fixture("downstream", "1", newer)
        val previous = old.jar.copyTo(File(mods, old.filename))

        assertThrows(IOException::class.java) {
            AddonInstall.install(root, ServerType.FABRIC, listOf(newer.version, downstream.version), null, {}) { version, destination, _ ->
                if (version == newer.version) {
                    newer.jar.copyTo(File(destination, newer.filename))
                } else {
                    File(destination, "downstream.part").writeText("incomplete")
                    throw IOException("download stopped")
                }
            }
        }
        assertEquals(Addons.hash(old.jar), Addons.hash(previous))
        assertEquals(listOf(old.filename), mods.list()!!.toList())
        assertEquals(listOf("server"), depot.list()!!.toList())
    }

    private fun installDetailed(
        root: File,
        vararg plan: Fixture,
        previous: File? = null,
        onProgress: (AddonInstall.Progress) -> Unit = {},
    ): AddonInstall.Report = AddonInstall.installDetailed(
        root, ServerType.FABRIC, plan.map { it.version }, previous, onProgress,
    ) { version, destination, progress ->
        val fixture = plan.single { it.version.id == version.id }
        val downloaded = File(destination, fixture.filename)
        fixture.jar.copyTo(downloaded)
        progress(fixture.jar.length(), fixture.jar.length())
        downloaded
    }

    @Test fun reportSeparatesReusedFilesFromNewlyInstalledOnes() {
        val depot = temp.newFolder()
        val root = File(depot, "server").apply { mkdir() }
        val mods = File(root, "mods").apply { mkdir() }
        val leaf = fixture("leaf")
        val parent = fixture("parent", "1", leaf)
        val first = fixture("first", "1", parent)
        val second = fixture("second", "1", parent)
        parent.jar.copyTo(File(mods, "renamed-parent.jar"))

        val firstReport = installDetailed(root, leaf, parent, first)
        assertEquals(listOf("leaf", "first"), firstReport.installed.map { it.name })
        assertEquals(listOf("leaf-1.jar", "first-1.jar"), firstReport.installed.map { it.fileName })
        assertTrue(firstReport.installed.all { it.replaced.isEmpty() && !it.disabled })
        assertEquals(listOf("parent"), firstReport.reused.map { it.name })
        assertEquals("renamed-parent.jar", firstReport.reused.single().fileName)

        val secondReport = installDetailed(root, leaf, parent, second)
        assertEquals(listOf("second"), secondReport.installed.map { it.name })
        assertEquals(setOf("leaf", "parent"), secondReport.reused.map { it.name }.toSet())
        assertEquals(setOf("leaf-1.jar", "renamed-parent.jar"), secondReport.reused.map { it.fileName }.toSet())
    }

    @Test fun progressCarriesFinishedFileCountAndTotalFiles() {
        val depot = temp.newFolder()
        val root = File(depot, "server").apply { mkdir() }
        File(root, "mods").mkdir()
        val leaf = fixture("leaf")
        val first = fixture("first")
        val seen = mutableListOf<AddonInstall.Progress>()

        installDetailed(root, leaf, first, onProgress = { seen += it })
        assertEquals(listOf(0 to 2, 1 to 2), seen.map { it.doneFiles to it.totalFiles })
        assertEquals(listOf("leaf", "first"), seen.map { it.name })
        assertEquals(listOf("leaf-1.jar", "first-1.jar"), seen.map { it.file })
        assertTrue(seen.all { it.total > 0 && it.bytes == it.total })
        assertTrue(seen.first().text.contains("leaf"))
    }

    @Test fun replacingAnOldVersionReportsTheRemovedFileAndKeepsItDisabled() {
        val depot = temp.newFolder()
        val root = File(depot, "server").apply { mkdir() }
        val mods = File(root, "mods").apply { mkdir() }
        val old = fixture("parent")
        val newer = fixture("parent", "2")
        val previous = old.jar.copyTo(File(mods, "${old.filename}.disabled"))

        val report = installDetailed(root, newer, previous = previous)
        val installed = report.installed.single()
        assertEquals("parent", installed.name)
        assertEquals("2", installed.number)
        assertEquals("${newer.filename}.disabled", installed.fileName)
        assertEquals(listOf("${old.filename}.disabled"), installed.replaced)
        assertTrue(installed.disabled)
        assertTrue(report.reused.isEmpty())
        assertFalse(previous.exists())
    }

    @Test fun aDirectoryInTheWayAbortsBeforeAnyFileIsReplaced() {
        val depot = temp.newFolder()
        val root = File(depot, "server").apply { mkdir() }
        val mods = File(root, "mods").apply { mkdir() }
        val leaf = fixture("leaf")
        val first = fixture("first")
        assertTrue(File(mods, first.filename).mkdir())

        val failure = assertThrows(IllegalArgumentException::class.java) { installDetailed(root, leaf, first) }
        assertTrue(failure.message!!.contains(first.filename))
        // 预检在替换任何文件之前失败：已装的文件与挡住去路的目录都原样保留，暂存目录已清掉
        assertEquals(listOf(first.filename), mods.list()!!.toList())
        assertEquals(listOf("server"), depot.list()!!.toList())
    }

    @Test fun failureWhileReplacingKeepsWhatWasAlreadyReplacedAndClearsStaging() {
        val depot = temp.newFolder()
        val root = File(depot, "server").apply { mkdir() }
        val mods = File(root, "mods").apply { mkdir() }
        val first = fixture("first")
        val second = fixture("second")

        val failure = assertThrows(IOException::class.java) {
            AddonInstall.installDetailed(
                root, ServerType.FABRIC, listOf(first.version, second.version), null, {},
                download = { version, destination, _ ->
                    val fixture = if (version.id == first.version.id) first else second
                    File(destination, fixture.filename).also { fixture.jar.copyTo(it) }
                },
                replace = { source, target ->
                    if (target.name == second.filename) throw IOException("replace stopped")
                    ManagedFiles.replace(source, target)
                },
            )
        }
        assertEquals("replace stopped", failure.message)
        // 替换阶段中途失败：已替换的留在原地，没轮到的还没动，暂存目录已清掉；没有回滚，这是现有语义
        assertEquals(listOf(first.filename), mods.list()!!.toList())
        assertEquals(listOf("server"), depot.list()!!.toList())
    }
}
