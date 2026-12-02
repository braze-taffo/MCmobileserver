package com.mcmobile.server.core.manage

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
}
