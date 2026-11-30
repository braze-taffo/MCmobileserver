package com.mcmobile.server.core

import android.content.Context
import com.mcmobile.server.core.console.ConsoleSession
import com.mcmobile.server.core.launch.ManifestReader
import com.mcmobile.server.core.manage.AddonInstall
import com.mcmobile.server.core.manage.Addons
import com.mcmobile.server.core.storage.StorageLocation
import com.mcmobile.server.data.InstanceRepository
import com.mcmobile.server.data.ServerInstance
import com.mcmobile.server.data.ServerType
import com.mcmobile.server.data.StorageKind
import com.mcmobile.server.data.api.CoreApi
import com.mcmobile.server.service.ServerForegroundService
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import java.io.File

/** 下载核心文件到实例目录（Vanilla/Paper/Folia/Purpur/Fabric 完成即用；Forge/NeoForge 还需跑安装器） */
class CoreInstaller(private val context: Context, private val repo: InstanceRepository) {

    enum class InstallOutcome { READY, NEED_INSTALLER, FAILED }

    data class AddonSearchState(
        val query: String = "",
        val hits: List<Addons.Hit> = emptyList(),
        val error: String? = null,
        val loading: Boolean = false,
    )

    data class AddonInstallOutcome(
        val projectId: String,
        val title: String,
        val success: Boolean,
        val message: String,
    )

    sealed interface Progress {
        data class Downloading(val message: String, val done: Long, val total: Long) : Progress
        data class Message(val message: String) : Progress
        data class Done(val installed: Boolean) : Progress
        data class Error(val message: String) : Progress
    }

    private val _progress = MutableStateFlow<Progress>(Progress.Message(""))
    val progress: StateFlow<Progress> = _progress.asStateFlow()

    /**
     * 每次操作前把进度复位。
     *
     * [progress] 是常驻的 StateFlow，下载完若不复位，最后一个"下载中 52/52MB"会一直留着，
     * 新建下一个实例时配置页会拿它冒充本次进度（真机复现：连续两次看到上一个已删除实例的体积）。
     */
    private fun resetProgress() {
        _progress.value = Progress.Message("")
    }

    private fun cacheDir(): File = File(context.filesDir, "api-cache")

    suspend fun install(instance: ServerInstance): Boolean =
        installWithOutcome(instance) == InstallOutcome.READY

    suspend fun installWithOutcome(instance: ServerInstance): InstallOutcome =
        installIntoDirectory(instance, repo.instanceDir(instance), persistReconcile = true).first

    /**
     * 在指定目录准备服务端核心；[persistReconcile] 为 false 时仅返回校正后的 [ServerInstance] 而不提前写入清单，
     * 供向导在核心与配置全部就绪后再原子登记实例。
     */
    suspend fun installIntoDirectory(
        instance: ServerInstance,
        dir: File,
        persistReconcile: Boolean = false,
    ): Pair<InstallOutcome, ServerInstance> = withContext(Dispatchers.IO) {
        resetProgress()
        try {
            when (instance.type) {
                ServerType.VANILLA -> {
                    val versions = CoreApi.vanillaVersions()
                    val v = versions.firstOrNull { it.id == instance.mcVersion }
                        ?: error("Mojang 清单中找不到 ${instance.mcVersion}")
                    val detail = CoreApi.vanillaVersionDetail(v.id, v.url, cacheDir())
                    val url = detail.serverUrl ?: error("${instance.mcVersion} 无服务端下载")
                    _progress.value = Progress.Message("下载原版服务端 ${instance.mcVersion} …")
                    val jar = CoreApi.download(url, File(dir, "server.jar"), expectedSha1 = detail.serverSha1) { d, t ->
                        _progress.value = Progress.Downloading("原版服务端", d, t)
                    }
                    InstallOutcome.READY to reconcile(instance, jar, persist = persistReconcile)
                }

                ServerType.PAPER, ServerType.FOLIA -> {
                    val project = if (instance.type == ServerType.FOLIA) "folia" else "paper"
                    val dl = CoreApi.paperDownload(instance.mcVersion, project)
                    _progress.value = Progress.Message(
                        "下载 ${instance.type.label} ${instance.mcVersion} build ${dl.build} …",
                    )
                    val jar = CoreApi.download(dl.url, File(dir, "server.jar"), dl.sha256) { d, t ->
                        _progress.value = Progress.Downloading("${instance.type.label} 核心", d, t)
                    }
                    InstallOutcome.READY to reconcile(instance, jar, dl.build, persist = persistReconcile)
                }

                ServerType.PURPUR -> {
                    val dl = CoreApi.purpurDownload(instance.mcVersion)
                    _progress.value = Progress.Message(
                        "下载 Purpur ${instance.mcVersion} build ${dl.build} …",
                    )
                    val jar = CoreApi.download(
                        url = dl.url,
                        target = File(dir, "server.jar"),
                        expectedSha256 = dl.sha256,
                        expectedMd5 = dl.md5,
                    ) { d, t ->
                        _progress.value = Progress.Downloading("Purpur 核心", d, t)
                    }
                    check(ManifestReader.readMainClass(jar) != null) { "下载的 Purpur JAR 无效或缺少 Main-Class" }
                    InstallOutcome.READY to reconcile(instance, jar, dl.build, persist = persistReconcile)
                }

                ServerType.FABRIC -> {
                    // Fabric server launcher 需要旁边的原版 server.jar
                    val versions = CoreApi.vanillaVersions()
                    val v = versions.firstOrNull { it.id == instance.mcVersion }
                        ?: error("Mojang 清单中找不到 ${instance.mcVersion}")
                    val detail = CoreApi.vanillaVersionDetail(v.id, v.url, cacheDir())
                    val vanillaUrl = detail.serverUrl ?: error("${instance.mcVersion} 无服务端下载")
                    CoreApi.download(vanillaUrl, File(dir, "server.jar"), expectedSha1 = detail.serverSha1) { d, t ->
                        _progress.value = Progress.Downloading("原版服务端", d, t)
                    }
                    val loader = CoreApi.newestStable(CoreApi.fabricLoaderVersions())
                        ?: error("Fabric 没有可用的 loader 版本")
                    val installer = CoreApi.newestStable(CoreApi.fabricInstallerVersions())
                        ?: error("Fabric 没有可用的 installer 版本")
                    _progress.value = Progress.Message("下载 Fabric loader $loader …")
                    val launcher = CoreApi.download(
                        CoreApi.fabricServerJarUrl(instance.mcVersion, loader, installer),
                        File(dir, "fabric-server-launch.jar"),
                    ) { d, t ->
                        _progress.value = Progress.Downloading("Fabric 启动器", d, t)
                    }
                    InstallOutcome.READY to reconcile(instance, launcher, loader, persist = persistReconcile)
                }

                ServerType.FORGE, ServerType.NEOFORGE -> {
                    val coreVer = requireNotNull(instance.coreVersion?.takeIf { it.isNotBlank() }) {
                        "缺少 ${instance.type.label} 核心版本号"
                    }
                    val url = if (instance.type == ServerType.FORGE) {
                        CoreApi.forgeInstallerUrl(instance.mcVersion, coreVer)
                    } else {
                        CoreApi.neoForgeInstallerUrl(coreVer)
                    }
                    _progress.value = Progress.Message("下载 ${instance.type.label} 安装器 $coreVer …")
                    CoreApi.download(url, File(dir, "installer.jar")) { d, t ->
                        _progress.value = Progress.Downloading("安装器", d, t)
                    }
                    // 安装器通过 :server 进程里的 JVM 执行，见 ServerController.runInstallerInternal
                    InstallOutcome.NEED_INSTALLER to instance
                }
            }
        } catch (t: Throwable) {
            _progress.value = Progress.Error(t.message ?: t.toString())
            InstallOutcome.FAILED to instance
        }
    }

    /**
     * 用核心 jar 自带的权威版本信息校正实例元数据。
     * jar 内部（version.json / install.properties）一定有真实版本，用它兜住
     * "列表或文件名把版本给错"的情况——否则会一路错到用错 JRE。
     */
    private suspend fun reconcile(
        instance: ServerInstance,
        jar: File,
        buildVersion: String? = null,
        persist: Boolean = true,
    ): ServerInstance {
        val detected = CoreJarInspector.detect(jar)
        val mcVersion = detected?.mcVersion ?: instance.mcVersion
        val javaMajor = detected?.requiredJava?.let { McVersions.bundledJavaMajorFor(it) }
            ?: detected?.let { McVersions.bundledJavaMajor(it.mcVersion) }
            ?: instance.javaMajor
        val coreVersion = buildVersion?.takeIf { it.isNotBlank() } ?: instance.coreVersion
        if (mcVersion == instance.mcVersion && javaMajor == instance.javaMajor && coreVersion == instance.coreVersion) {
            return instance
        }
        val fixed = instance.copy(mcVersion = mcVersion, javaMajor = javaMajor, coreVersion = coreVersion)
        if (persist) repo.update(fixed)
        if (mcVersion != instance.mcVersion || javaMajor != instance.javaMajor) {
            _progress.value = Progress.Message(
                "核心实为 ${instance.type.label} $mcVersion（Java $javaMajor），已校正实例信息",
            )
        }
        return fixed
    }

    /** 从 SAF 导入的核心 jar 复制进实例目录；校验 Main-Class 并校正元数据后才算成功 */
    suspend fun importJar(instance: ServerInstance, source: File): Boolean =
        importJarIntoDirectory(instance, repo.instanceDir(instance), source, persistReconcile = true) != null

    suspend fun importJarIntoDirectory(
        instance: ServerInstance,
        dir: File,
        source: File,
        persistReconcile: Boolean = false,
    ): ServerInstance? = withContext(Dispatchers.IO) {
        resetProgress()
        try {
            check(ManifestReader.readMainClass(source) != null) { "所选文件不是有效的可执行 JAR（缺少 Main-Class）" }
            val target = File(dir, "server.jar")
            val tmp = File(dir, "server.jar.part")
            try {
                source.inputStream().use { input -> tmp.outputStream().use { input.copyTo(it) } }
                java.nio.file.Files.move(
                    tmp.toPath(),
                    target.toPath(),
                    java.nio.file.StandardCopyOption.REPLACE_EXISTING,
                )
            } catch (t: Throwable) {
                tmp.delete()
                throw t
            }
            val reconciled = reconcile(instance, target, persist = persistReconcile)
            _progress.value = Progress.Done(true)
            reconciled
        } catch (t: Throwable) {
            _progress.value = Progress.Error(t.message ?: t.toString())
            null
        }
    }

    /** SAF 导入的安装器 jar（Forge/NeoForge）：校验安装器元数据后再复制，真正的安装由 :server 进程跑 */
    suspend fun importInstaller(instance: ServerInstance, source: File): Boolean =
        importInstallerIntoDirectory(repo.instanceDir(instance), source)

    suspend fun importInstallerIntoDirectory(dir: File, source: File): Boolean = withContext(Dispatchers.IO) {
        resetProgress()
        try {
            check(ManifestReader.readMainClass(source) != null) { "所选安装器缺少 Main-Class" }
            val hasProfile = runCatching {
                java.util.zip.ZipFile(source).use { it.getEntry("install_profile.json") != null }
            }.getOrDefault(false)
            check(hasProfile) { "所选 JAR 缺少 install_profile.json，不是有效的 Forge / NeoForge 安装器" }
            val target = File(dir, "installer.jar")
            val tmp = File(dir, "installer.jar.part")
            try {
                source.inputStream().use { input -> tmp.outputStream().use { input.copyTo(it) } }
                java.nio.file.Files.move(
                    tmp.toPath(),
                    target.toPath(),
                    java.nio.file.StandardCopyOption.REPLACE_EXISTING,
                )
            } catch (t: Throwable) {
                tmp.delete()
                throw t
            }
            true
        } catch (t: Throwable) {
            _progress.value = Progress.Error(t.message ?: t.toString())
            false
        }
    }

    /** 在 Modrinth 上按关键词搜索兼容该核心与 MC 版本的插件/模组 */
    suspend fun searchAddons(query: String, type: ServerType, mcVersion: String): AddonSearchState =
        withContext(Dispatchers.IO) {
            if (Addons.loader(type) == null) {
                return@withContext AddonSearchState(query = query, error = "原版服务端不支持加载模组或插件")
            }
            if (mcVersion.isBlank()) {
                return@withContext AddonSearchState(query = query, error = "请先确定 Minecraft 版本")
            }
            try {
                val page = Addons.searchPage(query, type, mcVersion)
                AddonSearchState(query = query, hits = page.hits)
            } catch (e: Exception) {
                AddonSearchState(query = query, error = e.message ?: e.toString())
            }
        }

    /**
     * 复用 [Addons.plan] 与 [AddonInstall.install] 批量安装向导中选中的扩展：
     * 先跨批次合并依赖约束并拒绝冲突项，再一次性原子提交所有兼容版本，防止后装项覆盖前装项的固定依赖。
     */
    suspend fun installAddons(
        instance: ServerInstance,
        selected: List<Pair<String, String>>,
        backupsDir: File,
    ): List<AddonInstallOutcome> = withContext(Dispatchers.IO) {
        if (selected.isEmpty()) return@withContext emptyList()
        if (Addons.loader(instance.type) == null) {
            return@withContext selected.map { (id, title) ->
                AddonInstallOutcome(id, title, false, "原版服务端不支持扩展")
            }
        }
        val dir = repo.instanceDir(instance)
        val resolvedPlans = mutableListOf<BatchAddonPlan>()
        val preFailures = mutableMapOf<String, AddonInstallOutcome>()
        for ((projectId, title) in selected) {
            try {
                _progress.value = Progress.Message("解析依赖：$title …")
                val versions = Addons.versions(projectId, instance.type, instance.mcVersion)
                val chosen = versions.firstOrNull { it.releaseType == "release" } ?: versions.firstOrNull()
                    ?: error("未找到兼容 MC ${instance.mcVersion} 的可安装 JAR")
                val plan = Addons.plan(chosen, instance.type, instance.mcVersion)
                resolvedPlans.add(BatchAddonPlan(projectId, title, chosen.number, plan))
            } catch (e: Exception) {
                preFailures[projectId] = AddonInstallOutcome(projectId, title, false, e.message ?: "解析失败")
            }
        }

        val merged = mergeBatchAddonPlans(resolvedPlans)
        val outcomeById = preFailures.toMutableMap()
        merged.conflicts.forEach { outcomeById[it.projectId] = it }

        if (merged.versionsToInstall.isNotEmpty()) {
            try {
                AddonInstall.install(
                    root = dir,
                    type = instance.type,
                    versions = merged.versionsToInstall,
                    previous = null,
                    history = backupsDir,
                ) { detail ->
                    _progress.value = Progress.Message("下载安装扩展：$detail")
                }
                merged.accepted.forEach { item ->
                    val depNote = if (item.plan.size > 1) "（含 ${item.plan.size - 1} 个必需依赖）" else ""
                    outcomeById[item.projectId] = AddonInstallOutcome(
                        item.projectId,
                        item.title,
                        true,
                        "已安装 ${item.versionNumber}$depNote",
                    )
                }
            } catch (e: Exception) {
                val reason = e.message ?: "批量安装失败"
                merged.accepted.forEach { item ->
                    outcomeById[item.projectId] = AddonInstallOutcome(item.projectId, item.title, false, reason)
                }
            }
        }

        selected.map { (id, title) ->
            outcomeById[id] ?: AddonInstallOutcome(id, title, false, "未执行安装")
        }
    }

    internal data class BatchAddonPlan(
        val projectId: String,
        val title: String,
        val versionNumber: String,
        val plan: List<Addons.Version>,
    )

    internal data class MergedBatchPlan(
        val accepted: List<BatchAddonPlan>,
        val conflicts: List<AddonInstallOutcome>,
        val versionsToInstall: List<Addons.Version>,
    )

    companion object {
        /** 跨批次共享项目版本与互斥约束：先检查单计划内部互斥，再检查跨批次版本冲突与互斥，绝不覆盖先装项的固定依赖。 */
        internal fun mergeBatchAddonPlans(plans: List<BatchAddonPlan>): MergedBatchPlan {
            val pinnedByProject = linkedMapOf<String, Addons.Version>()
            val accepted = mutableListOf<BatchAddonPlan>()
            val conflicts = mutableListOf<AddonInstallOutcome>()
            for (item in plans) {
                var internalIncompatible: Pair<Addons.Version, Addons.Version>? = null
                outer@ for (i in item.plan.indices) {
                    for (j in i + 1 until item.plan.size) {
                        if (Addons.areIncompatible(item.plan[i], item.plan[j])) {
                            internalIncompatible = item.plan[i] to item.plan[j]
                            break@outer
                        }
                    }
                }
                if (internalIncompatible != null) {
                    val (a, b) = internalIncompatible
                    conflicts.add(
                        AddonInstallOutcome(
                            item.projectId,
                            item.title,
                            false,
                            "其依赖「${a.name}」与「${b.name}」互斥（不兼容）",
                        ),
                    )
                    continue
                }
                val versionConflict = item.plan.firstOrNull { dep ->
                    val existing = pinnedByProject[dep.project]
                    existing != null && existing.id != dep.id
                }
                if (versionConflict != null) {
                    val existing = pinnedByProject[versionConflict.project]!!
                    conflicts.add(
                        AddonInstallOutcome(
                            item.projectId,
                            item.title,
                            false,
                            "依赖版本冲突：需要 ${versionConflict.name}（${versionConflict.number}），但本批次已选 ${existing.number}",
                        ),
                    )
                    continue
                }
                val incompatiblePair = item.plan.firstNotNullOfOrNull { dep ->
                    pinnedByProject.values.firstOrNull { existing -> Addons.areIncompatible(dep, existing) }
                        ?.let { existing -> dep to existing }
                }
                if (incompatiblePair != null) {
                    val (_, existing) = incompatiblePair
                    conflicts.add(
                        AddonInstallOutcome(
                            item.projectId,
                            item.title,
                            false,
                            "与本批次已选组件「${existing.name}」互斥（不兼容）",
                        ),
                    )
                    continue
                }
                item.plan.forEach { dep -> pinnedByProject.putIfAbsent(dep.project, dep) }
                accepted.add(item)
            }
            return MergedBatchPlan(
                accepted = accepted,
                conflicts = conflicts,
                versionsToInstall = pinnedByProject.values.toList(),
            )
        }
    }
}

/** UI 进程的启动/停止控制 + EULA + Forge/NeoForge 安装编排 */
class ServerController(private val context: Context, private val repo: InstanceRepository) {

    sealed interface StartResult {
        data object Started : StartResult
        data class NeedEula(val instance: ServerInstance) : StartResult
        data class Error(val message: String) : StartResult
    }

    suspend fun start(instance: ServerInstance): StartResult {
        val dir = repo.instanceDir(instance)
        // 「所有文件访问权限」被撤销后，外部目录连 stat 都会被拒，看起来就像"目录不存在"。
        // 这是可恢复的（重新授权即可），必须说清楚而不是让用户去找目录。
        if (instance.storage == StorageKind.EXTERNAL && !StorageLocation.hasWriteAccess(context)) {
            return StartResult.Error(
                "没有「所有文件访问权限」，无法访问外部目录：${dir.absolutePath}\n" +
                        "可在设置页重新授予该权限，或把实例建在应用内部存储。",
            )
        }
        // 外部目录还可能被用户移走/改名，或所在存储卷没挂载；在启动前说清楚，
        // 好过把 :server 进程拉起来再报一句"实例目录不存在"
        if (!dir.isDirectory) {
            return StartResult.Error(
                if (instance.storage == StorageKind.EXTERNAL) {
                    "实例目录不存在：${dir.absolutePath}\n" +
                            "外部目录可能已被移动或改名，或所在存储未挂载。"
                } else {
                    "实例目录不存在：${dir.absolutePath}"
                },
            )
        }
        if (instance.needsInstaller && !instance.installed) {
            // 安装产物（unix_args.txt）可能已经在了，只是上次没来得及回写 installed
            // （安装器跑完进程被强制结束、App 被杀等）。这种情况直接自愈，别白白再装一遍。
            if (verifyInstalled(instance)) {
                return start(instance.copy(installed = true))
            }
            // 需要（重新）跑安装器：下载好了 installer.jar 才会走到这里
            val installer = File(dir, "installer.jar")
            if (!installer.exists()) return StartResult.Error("缺少 installer.jar，请先重建/下载核心")
            return runInstallerInternal(instance)
        }

        if (!Eula.isAccepted(dir)) return StartResult.NeedEula(instance)

        // JRE 由 :server 进程在启动时保证解压
        val home = com.mcmobile.server.core.jre.JreManager.javaHomeDir(context, instance.javaMajor)
        val built = com.mcmobile.server.core.launch.LaunchSpecBuilder.build(instance, dir, home)
        val spec = built.spec ?: return StartResult.Error(built.error ?: "构建启动参数失败")

        ServerForegroundService.start(context, spec)
        return StartResult.Started
    }

    /** 运行 Forge/NeoForge 安装器（同样走 :server 进程的 JVM） */
    private fun runInstallerInternal(instance: ServerInstance): StartResult {
        val dir = repo.instanceDir(instance)
        val installer = File(dir, "installer.jar")
        val mainClass = com.mcmobile.server.core.launch.ManifestReader.readMainClass(installer)
            ?: return StartResult.Error("无法读取安装器 Main-Class")
        val spec = com.mcmobile.server.core.launch.LaunchSpec(
            instanceId = instance.id,
            name = "${instance.name}（安装中）",
            workDir = dir.absolutePath,
            javaHome = com.mcmobile.server.core.jre.JreManager.javaHomeDir(context, instance.javaMajor).absolutePath,
            classpath = installer.absolutePath,
            mainClass = mainClass,
            jvmOpts = listOf("-Xms128M", "-Xmx768M"),
            args = listOf("--installServer"),
            javaMajor = instance.javaMajor,
            // 安装器是"跑完即止"的工具类：main 返回就代表装完了。
            // 它跑完会残留一个停住的非守护线程，若等 DestroyJavaVM 会永远等下去，
            // 进程不退、UI 一直卡在"安装中"。
            waitForNonDaemonThreads = false,
        )
        ServerForegroundService.start(context, spec)
        return StartResult.Started
    }

    /** 安装器跑完后调用：检测 unix_args.txt → 标记 installed */
    suspend fun verifyInstalled(instance: ServerInstance): Boolean {
        val dir = repo.instanceDir(instance)
        val ok = com.mcmobile.server.core.launch.LaunchArgfiles.findUnixArgsFile(dir) != null
        if (ok && !instance.installed) repo.update(instance.copy(installed = true))
        return ok
    }

    fun stop(force: Boolean) = ServerForegroundService.requestStop(context, force)

    /**
     * 停止当前服务器并等 :server 进程真的退出。
     *
     * 删除实例前必须先走这一步：进程的运行目录就是实例目录，目录删掉后它不会自己退出，
     * 会继续监听 25565 并持续写日志（真机复现过：列表已空、端口仍在监听，Server List Ping 还能连上）。
     *
     * @return true 表示确认已停（或本来就没在跑）；false 表示超时仍在跑
     */
    suspend fun stopAndWait(gracefulMs: Long = 12_000, forceMs: Long = 8_000, forceOnTimeout: Boolean = true): Boolean {
        // 连不上 ≠ 没在跑：:server 冷启动到 socket bind 有数秒窗口（UI 重启后、
        // 或刚点启动还没起完）。短轮询盖住这个窗口再下结论；进程真不在时
        // abstract socket 立即拒连，正常删除最多多等约 2 秒。
        if (!ConsoleSession.isConnected()) ConsoleSession.connect(attempts = 4)
        if (!ConsoleSession.isConnected()) {
            for (i in 1..4) {
                delay(500)
                ConsoleSession.connect(attempts = 1)
                if (ConsoleSession.isConnected()) break
            }
        }
        if (!ConsoleSession.isConnected()) return true
        stop(force = false)
        if (awaitExit(gracefulMs)) return true
        if (!forceOnTimeout) return false
        stop(force = true)
        return awaitExit(forceMs)
    }

    /** 等 :server 进程断开连接（socket 关闭即代表进程收尾退出） */
    private suspend fun awaitExit(timeoutMs: Long): Boolean = withTimeoutOrNull(timeoutMs) {
        ConsoleSession.state.first { it.status == "EXITED" }
    } != null
}
