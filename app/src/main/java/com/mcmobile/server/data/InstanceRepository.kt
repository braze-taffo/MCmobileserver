package com.mcmobile.server.data

import android.content.Context
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import java.io.File
import java.util.UUID

/**
 * 服务器实例仓库：JSON 清单存 files/instances.json，
 * 实例本体在内部 files/servers/<dirName>/，或用户选择的外部目录 <externalRoot>/<dirName>/。
 */
class InstanceRepository(private val context: Context) {

    private val mutex = Mutex()

    private val _instances = MutableStateFlow<List<ServerInstance>>(emptyList())
    val instances: StateFlow<List<ServerInstance>> = _instances.asStateFlow()

    /** 加载期问题（清单损坏等），供 UI 提示；正常为 null */
    private val _loadError = MutableStateFlow<String?>(null)
    val loadError: StateFlow<String?> = _loadError.asStateFlow()

    fun serversRoot(): File = InstancePaths.internalRoot(context.filesDir)

    fun instanceDir(instance: ServerInstance): File = InstancePaths.resolve(
        filesDir = context.filesDir,
        storage = instance.storage,
        dirName = instance.dirName,
        externalRoot = instance.externalRoot,
    )

    suspend fun load() = mutex.withLock { withContext(Dispatchers.IO) {
        val f = manifestFile()
        if (!f.exists()) {
            _instances.value = emptyList()
            _loadError.value = null
            cleanupAbandonedStaging(emptyList())
            return@withContext
        }
        val text = runCatching { f.readText() }.getOrNull()
        if (text == null) {
            _instances.value = emptyList()
            _loadError.value = "无法读取实例清单 ${f.name}，实例列表暂不可用"
            return@withContext
        }
        val parsed = InstanceManifest.decode(text)
        if (parsed != null) {
            _instances.value = parsed
            _loadError.value = null
            cleanupAbandonedStaging(parsed)
            return@withContext
        }
        // 清单是存档目录的唯一索引：损坏时只备份、不静默清空后覆盖
        val backup = InstanceManifest.backupCorrupt(f)
        _instances.value = emptyList()
        _loadError.value = if (backup != null) {
            "实例清单已损坏，原文件已备份为 ${backup.name}"
        } else {
            "实例清单已损坏且备份失败，请勿在此设备继续新建实例"
        }
    }

    }

    fun dismissLoadError() {
        _loadError.value = null
    }

    private fun manifestFile(): File = File(context.filesDir, "instances.json")

    private suspend fun persist() = withContext(Dispatchers.IO) {
        InstanceManifest.writeAtomically(manifestFile(), InstanceManifest.encode(_instances.value))
    }

    /**
     * 分配不冲突的新实例目录（暂不写入 instances.json，供向导在核心和属性准备完成后再原子登记）。
     */
    suspend fun allocateStaging(
        name: String,
        type: ServerType,
        mcVersion: String,
        coreVersion: String?,
        maxHeapMb: Int,
        javaMajor: Int,
        storage: StorageKind = StorageKind.INTERNAL,
        externalRoot: String? = null,
    ): Pair<ServerInstance, File> = mutex.withLock {
        withContext(Dispatchers.IO) {
            require(storage != StorageKind.EXTERNAL || !externalRoot.isNullOrBlank()) { "外部存储必须选择有效目录" }
            val resolvedExternalRoot = externalRoot?.takeIf { storage == StorageKind.EXTERNAL }
            val existingNames = _instances.value.map { it.dirName.lowercase() }.toSet()
            var uid = UUID.randomUUID().toString()
            var dirName = sanitize("$type-$mcVersion-${uid.take(8)}").lowercase()
            var dir = InstancePaths.resolve(context.filesDir, storage, dirName, resolvedExternalRoot)
            var attempts = 0
            while ((dir.exists() || dirName in existingNames) && attempts < 16) {
                uid = UUID.randomUUID().toString()
                dirName = sanitize("$type-$mcVersion-${uid.take(8)}").lowercase()
                dir = InstancePaths.resolve(context.filesDir, storage, dirName, resolvedExternalRoot)
                attempts++
            }
            check(!dir.exists()) { "无法分配不冲突的实例目录：${dir.absolutePath}" }
            val instance = ServerInstance(
                id = uid,
                name = name.ifBlank { "$type-$mcVersion" },
                type = type,
                mcVersion = mcVersion,
                coreVersion = coreVersion,
                dirName = dirName,
                storage = storage,
                externalRoot = resolvedExternalRoot,
                maxHeapMb = maxHeapMb,
                javaMajor = javaMajor,
                createdMs = System.currentTimeMillis(),
                installed = type != ServerType.FORGE && type != ServerType.NEOFORGE,
            )
            check(dir.mkdirs()) { "无法创建实例目录：${dir.absolutePath}" }
            File(dir, STAGING_MARKER).writeText(uid)
            recordPendingStaging(dir)
            File(dir, "mods").mkdirs()
            File(dir, "config").mkdirs()
            instance to dir
        }
    }

    /** 将核心与配置均已就绪的新实例原子写入标记与清单，使其对首页可见。 */
    suspend fun commitNewInstance(instance: ServerInstance): ServerInstance = mutex.withLock {
        withContext(Dispatchers.IO) {
            val dir = instanceDir(instance)
            require(dir.isDirectory) { "实例目录不存在：${dir.absolutePath}" }
            InstanceMarkers.write(dir, instance)
            val next = _instances.value + instance
            InstanceManifest.writeAtomically(manifestFile(), InstanceManifest.encode(next))
            _instances.value = next
            File(dir, STAGING_MARKER).delete()
            removePendingStaging(dir)
            instance
        }
    }

    suspend fun discardStaging(dir: File) = mutex.withLock {
        withContext(Dispatchers.IO) {
            runCatching { dir.deleteRecursively() }
            removePendingStaging(dir)
        }
    }

    private fun pendingStagingFile(): File = File(context.filesDir, ".mcs-pending-staging")

    private fun recordPendingStaging(dir: File) {
        runCatching {
            val f = pendingStagingFile()
            val existing = if (f.isFile) f.readLines().filter { it.isNotBlank() }.toMutableSet() else mutableSetOf()
            existing.add(dir.absolutePath)
            f.writeText(existing.joinToString("\n"))
        }
    }

    private fun removePendingStaging(dir: File) {
        runCatching {
            val f = pendingStagingFile()
            if (!f.isFile) return
            val remaining = f.readLines().filter { it.isNotBlank() && it != dir.absolutePath }
            if (remaining.isEmpty()) f.delete() else f.writeText(remaining.joinToString("\n"))
        }
    }

    /** 启动时清理因进程被强杀而遗留的未登记暂存目录（仅清理带有 .mcs-staging 标记且不在清单中的目录）。 */
    private fun cleanupAbandonedStaging(known: List<ServerInstance>) {
        val knownPaths = known.mapNotNull { runCatching { instanceDir(it).canonicalPath }.getOrNull() }.toSet()
        val candidates = linkedSetOf<File>()
        serversRoot().listFiles()?.filter { it.isDirectory }?.forEach { candidates.add(it) }
        val pendingFile = pendingStagingFile()
        if (pendingFile.isFile) {
            runCatching { pendingFile.readLines() }.getOrNull()
                ?.filter { it.isNotBlank() }
                ?.forEach { candidates.add(File(it)) }
        }
        val stillPending = mutableListOf<String>()
        for (dir in candidates) {
            val canonical = runCatching { dir.canonicalPath }.getOrNull() ?: continue
            if (canonical in knownPaths) continue
            val marker = File(dir, STAGING_MARKER)
            if (marker.isFile) {
                val deleted = runCatching { dir.deleteRecursively() }.getOrDefault(false)
                if (!deleted && dir.exists()) stillPending.add(dir.absolutePath)
            }
        }
        if (pendingFile.isFile) {
            runCatching {
                if (stillPending.isEmpty()) pendingFile.delete()
                else pendingFile.writeText(stillPending.joinToString("\n"))
            }
        }
    }

    suspend fun create(
        name: String,
        type: ServerType,
        mcVersion: String,
        coreVersion: String?,
        maxHeapMb: Int,
        javaMajor: Int,
        storage: StorageKind = StorageKind.INTERNAL,
        /** EXTERNAL 时为用户所选目录的绝对路径 */
        externalRoot: String? = null,
    ): ServerInstance = mutex.withLock {
        withContext(Dispatchers.IO) {
            require(storage != StorageKind.EXTERNAL || !externalRoot.isNullOrBlank()) { "外部存储必须选择有效目录" }
            val resolvedExternalRoot = externalRoot?.takeIf { storage == StorageKind.EXTERNAL }
            val existingNames = _instances.value.map { it.dirName.lowercase() }.toSet()
            var uid = UUID.randomUUID().toString()
            var dirName = sanitize("$type-$mcVersion-${uid.take(8)}").lowercase()
            var dir = InstancePaths.resolve(context.filesDir, storage, dirName, resolvedExternalRoot)
            var attempts = 0
            while ((dir.exists() || dirName in existingNames) && attempts < 16) {
                uid = UUID.randomUUID().toString()
                dirName = sanitize("$type-$mcVersion-${uid.take(8)}").lowercase()
                dir = InstancePaths.resolve(context.filesDir, storage, dirName, resolvedExternalRoot)
                attempts++
            }
            check(!dir.exists()) { "无法分配不冲突的实例目录：${dir.absolutePath}" }
            val instance = ServerInstance(
                id = uid,
                name = name.ifBlank { "$type-$mcVersion" },
                type = type,
                mcVersion = mcVersion,
                coreVersion = coreVersion,
                dirName = dirName,
                storage = storage,
                externalRoot = resolvedExternalRoot,
                maxHeapMb = maxHeapMb,
                javaMajor = javaMajor,
                createdMs = System.currentTimeMillis(),
                installed = type != ServerType.FORGE && type != ServerType.NEOFORGE,
            )
            // 外部目录可能因权限/拔卡/只读卷建不出来；且持久化失败时回滚新建目录，不留脏状态
            check(dir.mkdirs()) { "无法创建实例目录：${dir.absolutePath}" }
            try {
                File(dir, "mods").mkdirs()
                File(dir, "config").mkdirs()
                InstanceMarkers.write(dir, instance)
                val next = _instances.value + instance
                InstanceManifest.writeAtomically(manifestFile(), InstanceManifest.encode(next))
                _instances.value = next
                instance
            } catch (t: Throwable) {
                runCatching { dir.deleteRecursively() }
                throw t
            }
        }
    }

    suspend fun update(instance: ServerInstance) = mutex.withLock {
        withContext(Dispatchers.IO) {
            val current = requireNotNull(byId(instance.id)) { "实例已被移除" }
            val updated = instance.copy(lastStartedMs = current.lastStartedMs)
            val next = _instances.value.map { if (it.id == updated.id) updated else it }
            InstanceManifest.writeAtomically(manifestFile(), InstanceManifest.encode(next))
            _instances.value = next
        }
    }

    suspend fun recordServerStart(id: String, startedAtMs: Long) = mutex.withLock {
        val current = byId(id) ?: return@withLock
        if (current.lastStartedMs == startedAtMs || (current.needsInstaller && !current.installed)) return@withLock
        withContext(Dispatchers.IO) {
            val next = _instances.value.map { if (it.id == id) it.copy(lastStartedMs = startedAtMs) else it }
            InstanceManifest.writeAtomically(manifestFile(), InstanceManifest.encode(next))
            _instances.value = next
        }
    }

    /**
     * 删除实例：目录 + 清单项。
     *
     * @param deleteFiles false 表示只把实例移出列表、磁盘目录原样保留（外部目录里的实例，
     *   用户可能想自己留着文件）。
     * @return 实例目录是否已确认删除干净（目录不存在、或本来就要求保留时也算）。清单项无论如何
     *   都会移除，否则操作失败的实例会永远留在列表里删不掉。
     */
    suspend fun delete(instance: ServerInstance, deleteFiles: Boolean = true): Boolean = mutex.withLock {
        val dir = instanceDir(instance)
        val removed = !deleteFiles || !dir.exists() || dir.deleteRecursively()
        _instances.value = _instances.value.filterNot { it.id == instance.id }
        persist()
        removed
    }

    fun byId(id: String): ServerInstance? = _instances.value.firstOrNull { it.id == id }

    /** Register only a fully prepared directory; no core download or installer is triggered. */
    suspend fun registerPrepared(instance: ServerInstance): ServerInstance = mutex.withLock {
        withContext(Dispatchers.IO) {
            val directory = instanceDir(instance)
            require(directory.isDirectory) { "服务端目录不存在" }
            val path = directory.canonicalFile.toPath()
            require(_instances.value.none {
                val existing = instanceDir(it).canonicalFile.toPath()
                path.startsWith(existing) || existing.startsWith(path)
            }) { "这个目录已被管理，或与现有实例目录重叠" }
            com.mcmobile.server.core.files.ServerPack.verify(instance, directory)
            val previous = _instances.value
            val marker = File(directory, ".mcs-instance.json")
            val oldMarker = marker.takeIf { it.isFile }?.readBytes()
            try {
                InstanceMarkers.write(directory, instance)
                val updated = previous + instance
                InstanceManifest.writeAtomically(manifestFile(), InstanceManifest.encode(updated))
                _instances.value = updated
            } catch (t: Throwable) {
                if (oldMarker != null) marker.writeBytes(oldMarker) else marker.delete()
                throw t
            }
            instance
        }
    }

    /** Copy first, switch the durable index, then remove the previous tree. */
    suspend fun relocate(instance: ServerInstance, storage: StorageKind, parent: File,
                         progress: (com.mcmobile.server.core.files.ManagedFiles.Progress) -> Unit): Boolean = mutex.withLock {
        withContext(Dispatchers.IO) {
            val current = byId(instance.id) ?: error("实例已移除")
            val source = instanceDir(current)
            val next = current.copy(storage = storage, externalRoot = parent.absolutePath.takeIf { storage == StorageKind.EXTERNAL },
                backupRoot = com.mcmobile.server.core.manage.Backups.directory(context.filesDir, current, source).absolutePath)
            val target = instanceDir(next)
            val oldPath = source.canonicalFile.toPath(); val newPath = target.canonicalFile.toPath()
            require(oldPath != newPath) { "已经位于这个目录" }
            require(!newPath.startsWith(oldPath) && !oldPath.startsWith(newPath)) { "新旧服务端目录不能相互包含" }
            require(!target.exists()) { "目标已有同名目录，请选择其他位置" }
            require(_instances.value.filterNot { it.id == current.id }.none {
                val existing = instanceDir(it).canonicalFile.toPath()
                newPath.startsWith(existing) || existing.startsWith(newPath)
            }) { "目标与现有实例目录重叠" }
            parent.mkdirs()
            try {
                com.mcmobile.server.core.files.ServerPack.copy(source, target, progress)
                InstanceMarkers.write(target, next)
                val updated = _instances.value.map { if (it.id == current.id) next else it }
                InstanceManifest.writeAtomically(manifestFile(), InstanceManifest.encode(updated))
                _instances.value = updated
            } catch (t: Throwable) { target.deleteRecursively(); throw t }
            source.deleteRecursively()
        }
    }

    private fun sanitize(s: String): String = s.replace(Regex("[^A-Za-z0-9._-]"), "-")

    companion object {
        private const val STAGING_MARKER = ".mcs-staging"

        @Volatile
        private var instance: InstanceRepository? = null

        fun get(context: Context): InstanceRepository =
            instance ?: synchronized(this) {
                instance ?: InstanceRepository(context.applicationContext).also { instance = it }
            }
    }
}
