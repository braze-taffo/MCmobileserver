package com.mcmobile.server.core.manage

import com.mcmobile.server.core.files.ManagedFiles
import com.mcmobile.server.data.ServerType
import java.io.File
import java.nio.file.Files
import java.util.jar.JarFile

/** Downloads are fully verified before any installed JAR is replaced. */
object AddonInstall {
    fun install(root: File, type: ServerType, versions: List<Addons.Version>, previous: File?,
                progress: (String) -> Unit) = install(root, type, versions, previous, progress, Addons::download)

    internal fun install(
        root: File,
        type: ServerType,
        versions: List<Addons.Version>,
        previous: File?,
        progress: (String) -> Unit,
        download: (Addons.Version, File, (Long, Long) -> Unit) -> File,
    ) {
        val existing = Addons.local(root, type)
        val enabled = existing.filter { it.enabled }
        val hashes = mutableMapOf<Pair<File, String>, String>()
        val reused = mutableSetOf<File>()
        val pending = versions.filter { version ->
            // An explicit update still replaces the file the user selected.
            val installed = if (previous != null && version == versions.last()) null else enabled.firstOrNull { addon ->
                version.files.any { file ->
                    val expected = file.sha512 ?: file.sha1
                    val algorithm = if (file.sha512 != null) "SHA-512" else "SHA-1"
                    file.name.endsWith(".jar", true) && expected != null &&
                        hashes.getOrPut(addon.file to algorithm) { Addons.hash(addon.file, algorithm) }.equals(expected, true)
                }
            }
            if (installed != null) reused += installed.file
            installed == null
        }
        if (pending.isEmpty()) return

        val filenames = pending.map { Addons.installableJar(it).name }
        require(filenames.distinct().size == filenames.size) { "依赖使用了重复文件名，取消安装" }
        val destination = ManagedFiles(root).child(root, Addons.directory(type)).apply { mkdirs() }
        val staging = Files.createTempDirectory(root.parentFile!!.toPath(), ".addon-download-").toFile()
        try {
            val stagingDir = Files.createDirectory(File(staging, Addons.directory(type)).toPath()).toFile()
            val downloaded = pending.map { version ->
                download(version, stagingDir) { bytes, total ->
                    progress("${version.name}：${bytes / 1024} KB" + if (total > 0) " / ${total / 1024} KB" else "")
                }
            }
            downloaded.forEach { JarFile(it).use { jar -> require(jar.entries().hasMoreElements()) { "下载的 JAR 为空" } } }
            val newMetadata = Addons.local(staging, type).associateBy { it.file.name }
            val targets = downloaded.map { file ->
                val id = newMetadata[file.name]?.id
                val replaced = existing.filter { id != null && it.id == id }
                val selected = previous?.takeIf { file == downloaded.last() }
                val disabled = selected?.name?.endsWith(".disabled", true) == true || replaced.any { !it.enabled } ||
                    existing.any { !it.enabled && it.file.name.removeSuffix(".disabled") == file.name }
                val target = ManagedFiles(root).child(destination, file.name + if (disabled) ".disabled" else "")
                require(!target.isDirectory) { "目标是文件夹：${target.name}" }
                val obsolete = replaced.map { it.file }.toMutableSet()
                if (selected != null) obsolete += ManagedFiles(root).checked(selected)
                require(target !in reused && obsolete.none { it in reused }) { "扩展文件冲突：${file.name}" }
                Triple(file, target, obsolete)
            }
            val installedPaths = targets.map { it.second }.toSet()
            targets.forEach { (file, target, obsolete) ->
                ManagedFiles.replace(file, target)
                (obsolete - installedPaths).forEach { Files.deleteIfExists(it.toPath()) }
            }
        } finally {
            staging.deleteRecursively()
        }
    }
}
