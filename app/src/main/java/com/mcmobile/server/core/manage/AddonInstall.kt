package com.mcmobile.server.core.manage

import com.mcmobile.server.core.files.ManagedFiles
import com.mcmobile.server.data.ServerType
import java.io.File
import java.nio.file.Files
import java.util.jar.JarFile

/** Downloads are fully verified before any installed JAR is replaced. */
object AddonInstall {

    /** 当前正在下载的版本：[doneFiles] 是已完成的文件数，[totalFiles] 是本次要下载的文件总数 */
    data class Progress(
        val name: String,
        val file: String,
        val bytes: Long,
        val total: Long,
        val doneFiles: Int,
        val totalFiles: Int,
    ) {
        val text: String get() = "$name：${bytes / 1024} KB" + if (total > 0) " / ${total / 1024} KB" else ""
    }

    data class Installed(val name: String, val number: String, val fileName: String, val replaced: List<String>, val disabled: Boolean)
    data class Reused(val name: String, val number: String, val fileName: String)

    /** 复用 / 新增 / 替换都在安装时才算数：预览阶段（[Addons.plan]）并不知道会不会复用 */
    data class Report(val installed: List<Installed>, val reused: List<Reused>)

    private data class Target(val version: Addons.Version, val file: File, val target: File, val obsolete: Set<File>)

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
        installDetailed(root, type, versions, previous, { progress(it.text) }, download)
    }

    /** 结构化进度 + 结果报告；[install] 保留旧签名，行为不变 */
    fun installDetailed(
        root: File,
        type: ServerType,
        versions: List<Addons.Version>,
        previous: File?,
        onProgress: (Progress) -> Unit,
    ): Report = installDetailed(root, type, versions, previous, onProgress, Addons::download)

    internal fun installDetailed(
        root: File,
        type: ServerType,
        versions: List<Addons.Version>,
        previous: File?,
        onProgress: (Progress) -> Unit,
        download: (Addons.Version, File, (Long, Long) -> Unit) -> File,
    ): Report = installDetailed(root, type, versions, previous, onProgress, download, ManagedFiles::replace)

    internal fun installDetailed(
        root: File,
        type: ServerType,
        versions: List<Addons.Version>,
        previous: File?,
        onProgress: (Progress) -> Unit,
        download: (Addons.Version, File, (Long, Long) -> Unit) -> File,
        /** 只为测试「替换阶段中途失败」留的接缝；正式流程传的就是 [ManagedFiles.replace] */
        replace: (File, File) -> Unit,
    ): Report {
        val existing = Addons.local(root, type)
        val enabled = existing.filter { it.enabled }
        val hashes = mutableMapOf<Pair<File, String>, String>()
        val reused = mutableSetOf<File>()
        val reusedItems = mutableListOf<Reused>()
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
            if (installed != null) {
                reused += installed.file
                reusedItems += Reused(version.name, version.number, installed.file.name)
            }
            installed == null
        }
        if (pending.isEmpty()) return Report(emptyList(), reusedItems)

        val filenames = pending.map { Addons.installableJar(it).name }
        require(filenames.distinct().size == filenames.size) { "依赖使用了重复文件名，取消安装" }
        val destination = ManagedFiles(root).child(root, Addons.directory(type)).apply { mkdirs() }
        val staging = Files.createTempDirectory(root.parentFile!!.toPath(), ".addon-download-").toFile()
        try {
            val stagingDir = Files.createDirectory(File(staging, Addons.directory(type)).toPath()).toFile()
            val downloaded = pending.mapIndexed { index, version ->
                download(version, stagingDir) { bytes, total ->
                    onProgress(Progress(version.name, Addons.installableJar(version).name, bytes, total, index, pending.size))
                }
            }
            downloaded.forEach { JarFile(it).use { jar -> require(jar.entries().hasMoreElements()) { "下载的 JAR 为空" } } }
            val newMetadata = Addons.local(staging, type).associateBy { it.file.name }
            val targets = pending.zip(downloaded).map { (version, file) ->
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
                Target(version, file, target, obsolete)
            }
            val installedPaths = targets.map { it.target }.toSet()
            val installed = targets.map { item ->
                val removed = (item.obsolete - installedPaths).map { it.name }
                replace(item.file, item.target)
                (item.obsolete - installedPaths).forEach { Files.deleteIfExists(it.toPath()) }
                Installed(item.version.name, item.version.number, item.target.name, removed, item.target.name.endsWith(".disabled", true))
            }
            return Report(installed, reusedItems)
        } finally {
            staging.deleteRecursively()
        }
    }
}
