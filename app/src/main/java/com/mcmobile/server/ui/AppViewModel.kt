package com.mcmobile.server.ui

import android.app.Application
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import com.mcmobile.server.core.CoreInstaller
import com.mcmobile.server.core.Eula
import com.mcmobile.server.core.ServerController
import com.mcmobile.server.core.console.ConsoleSession
import com.mcmobile.server.core.console.StartConflict
import com.mcmobile.server.core.props.ServerProperties
import com.mcmobile.server.core.manage.Addons
import com.mcmobile.server.data.InstanceRepository
import com.mcmobile.server.data.ServerInstance
import com.mcmobile.server.data.ServerType
import com.mcmobile.server.data.StorageKind
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharedFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asSharedFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.File

sealed interface UiEvent {
    data class Error(val message: String) : UiEvent
    data class Info(val message: String) : UiEvent
    data class NeedEula(val instance: ServerInstance) : UiEvent
    data object NavigateConsole : UiEvent
}

class AppViewModel(app: Application) : AndroidViewModel(app) {

    private val repo = InstanceRepository.get(app)
    val controller = ServerController(app, repo)
    val installer = CoreInstaller(app, repo)

    val instances: StateFlow<List<ServerInstance>> = repo.instances

    /** 实例清单损坏等加载期问题，供首页提示 */
    val loadError: StateFlow<String?> = repo.loadError

    fun dismissLoadError() = repo.dismissLoadError()

    private val _consoleLines = MutableStateFlow<List<String>>(emptyList())
    val consoleLines: StateFlow<List<String>> = _consoleLines.asStateFlow()

    val consoleState = ConsoleSession.state

    private val _events = MutableSharedFlow<UiEvent>(extraBufferCapacity = 8)
    val events: SharedFlow<UiEvent> = _events.asSharedFlow()

    /** 正在运行/安装的实例 id（v1 同时只有一个） */
    private val _activeInstanceId = MutableStateFlow<String?>(null)
    val activeInstanceId: StateFlow<String?> = _activeInstanceId.asStateFlow()

    /** 正在通过安装器安装的实例 id */
    private val _installingId = MutableStateFlow<String?>(null)
    val installingId: StateFlow<String?> = _installingId.asStateFlow()

    /** 正在执行删除（含等待服务器停止）的实例 id */
    private val _deletingId = MutableStateFlow<String?>(null)
    val deletingId: StateFlow<String?> = _deletingId.asStateFlow()

    /** 当前实例的局域网地址（`ip:端口`），供玩家在电脑上连接；服务器未运行时为 null */
    private val _lanAddress = MutableStateFlow<String?>(null)
    val lanAddress: StateFlow<String?> = _lanAddress.asStateFlow()

    init {
        viewModelScope.launch { repo.load() }
        viewModelScope.launch {
            ConsoleSession.lines.collect { line ->
                _consoleLines.update { (it + line).takeLast(3000) }
            }
        }
        // 进程退出（含服务器自行 System.exit）→ 若在安装，校验安装结果
        viewModelScope.launch {
            ConsoleSession.state.collect { st ->
                when {
                    st.status == "EXITED" -> {
                        val active = _activeInstanceId.value
                        _activeInstanceId.value = null
                        _lanAddress.value = null
                        // JVM 初始化失败时 HotSpot 直接 exit，最后几行只在 jvm-init.log 里
                        if (active != null) appendJvmInitLog(active)
                        val installing = _installingId.value
                        if (installing != null) {
                            _installingId.value = null
                            repo.byId(installing)?.let { controller.verifyInstalled(it) }
                        }
                    }
                    // 连接不上 :server 进程：不会再有 EXITED 事件，这里兜底复位
                    st.status == "DISCONNECTED" && st.error != null -> {
                        _activeInstanceId.value = null
                        _installingId.value = null
                        _lanAddress.value = null
                    }
                    // 连上且服务器在跑 → 算一次局域网地址（枚举网卡 + 读文件，别放主线程）。
                    // 每次状态变化都重算：中途切 Wi-Fi/热点时 IP 会变，显示要跟着更新。
                    st.status == "CONNECTED" && StartConflict.isActive(st.serverStatus) -> {
                        if (st.instanceId != null && _activeInstanceId.value != st.instanceId) {
                            _activeInstanceId.value = st.instanceId
                            com.mcmobile.server.service.ManagementService.start(getApplication())
                        }
                        // 优先信状态帧报的实例：UI 重启后 _activeInstanceId 是空的，
                        // 但 :server 可能还在跑（此时局域网地址一样要显示出来）
                        (_activeInstanceId.value ?: st.instanceId)?.let { id ->
                            viewModelScope.launch { refreshLanAddress(id) }
                        }
                        val instanceId = st.instanceId
                        val startedAt = st.startedAtMs
                        if (instanceId != null && startedAt != null) {
                            try {
                                repo.recordServerStart(instanceId, startedAt)
                            } catch (e: java.io.IOException) {
                                android.util.Log.w("mcs", "Unable to persist server start time", e)
                            }
                        }
                    }
                }
            }
        }
    }

    private fun appendJvmInitLog(instanceId: String) {
        val instance = repo.byId(instanceId) ?: return
        val initLog = File(repo.instanceDir(instance), "logs/jvm-init.log")
        val tail = runCatching { initLog.readLines().drop(1) }.getOrNull()
            ?.filter { it.isNotBlank() } ?: return
        if (tail.isEmpty()) return
        _consoleLines.update { (it + "[MC服务器] JVM 初始化输出：" + tail).takeLast(3000) }
    }

    /** 枚举网卡 + 读 server.properties，别放主线程 */
    private suspend fun refreshLanAddress(instanceId: String?) {
        if (instanceId == null) {
            _lanAddress.value = null
            return
        }
        withContext(Dispatchers.IO) {
            val instance = repo.byId(instanceId) ?: return@withContext
            _lanAddress.value = com.mcmobile.server.core.net.LanAddress.of(repo.instanceDir(instance))
        }
    }

    data class CreateWizardRequest(
        val name: String,
        val type: ServerType,
        val mcVersion: String,
        val coreVersion: String?,
        val heapMb: Int,
        val requiredJava: Int? = null,
        val storage: StorageKind = StorageKind.INTERNAL,
        val externalRoot: String? = null,
        val importFile: File? = null,
        val onlineMode: Boolean = true,
        val whiteList: Boolean = false,
        val addons: List<Pair<String, String>> = emptyList(),
    )

    data class CreateWizardResult(
        val instance: ServerInstance,
        val needsInstaller: Boolean,
        val addonOutcomes: List<CoreInstaller.AddonInstallOutcome>,
        val onlineMode: Boolean = true,
        val whiteList: Boolean = false,
    )

    sealed interface WizardCreateState {
        data object Idle : WizardCreateState
        data class Running(val request: CreateWizardRequest) : WizardCreateState
        data class Done(val result: CreateWizardResult) : WizardCreateState
        data class Error(val message: String) : WizardCreateState
    }

    private val _wizardCreateState = MutableStateFlow<WizardCreateState>(WizardCreateState.Idle)
    val wizardCreateState: StateFlow<WizardCreateState> = _wizardCreateState.asStateFlow()

    fun clearWizardCreateState() {
        if (_wizardCreateState.value !is WizardCreateState.Running) {
            _wizardCreateState.value = WizardCreateState.Idle
        }
    }

    /**
     * 在 [viewModelScope] 内持有向导创建状态：
     * 1. Activity 重建时新页面仍能观察到进行中/已完成/报错状态，防止重复提交；
     * 2. 先在未登记的暂存目录下载/导入核心并写入 server.properties，全部就绪后再原子写入 instances.json，
     *    首页绝不会看到半成品实例，进程被杀也不会留下损坏的清单项。
     */
    fun launchWizardCreate(request: CreateWizardRequest) {
        if (_wizardCreateState.value is WizardCreateState.Running) return
        val trimmedName = request.name.trim().ifBlank { "${request.type.label} ${request.mcVersion}" }
        _wizardCreateState.value = WizardCreateState.Running(request.copy(name = trimmedName))
        viewModelScope.launch(Dispatchers.IO) {
            val importSource = request.importFile
            var stagingDir: File? = null
            var committed = false
            try {
                require(request.storage != StorageKind.EXTERNAL || !request.externalRoot.isNullOrBlank()) {
                    "请先选择外部存储文件夹"
                }
                if (importSource != null) {
                    require(importSource.isFile) { "所选本地 JAR 文件已失效，请重新选择" }
                }
                val javaMajor = request.requiredJava?.let { com.mcmobile.server.core.McVersions.bundledJavaMajorFor(it) }
                    ?: com.mcmobile.server.core.McVersions.bundledJavaMajor(request.mcVersion)
                val (staged, dir) = repo.allocateStaging(
                    name = trimmedName,
                    type = request.type,
                    mcVersion = request.mcVersion,
                    coreVersion = request.coreVersion,
                    maxHeapMb = request.heapMb,
                    javaMajor = javaMajor,
                    storage = request.storage,
                    externalRoot = request.externalRoot,
                )
                stagingDir = dir
                val finalInstance = if (importSource != null) {
                    if (staged.needsInstaller) {
                        val ok = installer.importInstallerIntoDirectory(dir, importSource)
                        if (!ok) {
                            val why = (installer.progress.value as? CoreInstaller.Progress.Error)?.message
                            error("导入失败：${why ?: "复制文件出错"}")
                        }
                        staged
                    } else {
                        installer.importJarIntoDirectory(staged, dir, importSource, persistReconcile = false)
                            ?: run {
                                val why = (installer.progress.value as? CoreInstaller.Progress.Error)?.message
                                error("导入失败：${why ?: "复制文件出错"}")
                            }
                    }
                } else {
                    val (outcome, reconciled) = installer.installIntoDirectory(staged, dir, persistReconcile = false)
                    if (outcome == CoreInstaller.InstallOutcome.FAILED) {
                        val why = (installer.progress.value as? CoreInstaller.Progress.Error)?.message
                        error("核心下载失败：${why ?: "未知错误"}")
                    }
                    reconciled
                }
                writeInitialServerProperties(
                    dir = dir,
                    onlineMode = request.onlineMode,
                    whiteList = request.whiteList,
                )
                val persisted = repo.commitNewInstance(finalInstance)
                committed = true

                val addonOutcomes = if (request.addons.isNotEmpty() && Addons.loader(persisted.type) != null) {
                    installer.installAddons(persisted, request.addons, backupsDir(persisted))
                } else {
                    emptyList()
                }
                _wizardCreateState.value = WizardCreateState.Done(
                    CreateWizardResult(
                        instance = persisted,
                        needsInstaller = persisted.needsInstaller,
                        addonOutcomes = addonOutcomes,
                        onlineMode = request.onlineMode,
                        whiteList = request.whiteList,
                    ),
                )
            } catch (t: Throwable) {
                if (!committed) {
                    withContext(NonCancellable) {
                        stagingDir?.let { runCatching { repo.discardStaging(it) } }
                    }
                }
                _wizardCreateState.value = WizardCreateState.Error(t.message ?: "创建失败")
            } finally {
                importSource?.delete()
            }
        }
    }

    suspend fun createInstance(
        name: String,
        type: ServerType,
        mcVersion: String,
        coreVersion: String?,
        heapMb: Int,
        /** 核心 jar 内声明的 Java 要求（若有）：比版本号启发式更权威 */
        requiredJava: Int? = null,
        storage: StorageKind = StorageKind.INTERNAL,
        /** EXTERNAL 时为用户所选目录的绝对路径 */
        externalRoot: String? = null,
    ): ServerInstance = repo.create(
        name = name,
        type = type,
        mcVersion = mcVersion,
        coreVersion = coreVersion,
        maxHeapMb = heapMb,
        javaMajor = requiredJava?.let { com.mcmobile.server.core.McVersions.bundledJavaMajorFor(it) }
            ?: com.mcmobile.server.core.McVersions.bundledJavaMajor(mcVersion),
        storage = storage,
        externalRoot = externalRoot,
    )

    private fun writeInitialServerProperties(dir: File, onlineMode: Boolean, whiteList: Boolean) {
        val file = File(dir, "server.properties")
        val props = ServerProperties.load(file) ?: ServerProperties.default()
        props["online-mode"] = if (onlineMode) "true" else "false"
        props["white-list"] = if (whiteList) "true" else "false"
        file.writeText(props.toText())
    }

    fun start(instance: ServerInstance) {
        // 乐观置位：controller.start 内的探测可达数秒，期间用户删除实例时
        // wasActive 必须为 true 才会先停服再删，否则可能删出幽灵服务器
        _activeInstanceId.value = instance.id
        viewModelScope.launch {
            when (val r = controller.start(instance)) {
                is ServerController.StartResult.Started -> {
                    com.mcmobile.server.service.ManagementService.start(getApplication())
                    // 换实例就必须换一份日志：控制台缓冲是全局的，
                    // 不清掉的话新实例的控制台里会混着上一个实例（甚至已被删除的实例）的输出
                    _consoleLines.value = emptyList()
                    // :server 进程同时只跑一个实例。若它已经在跑别的实例，本次启动会被服务端拒绝，
                    // 这里必须说清楚，否则用户看到旧实例的日志会以为新实例起来了。
                    val running = ConsoleSession.activeServer()
                    val conflict = running?.let {
                        StartConflict.describe(it.status, it.instanceId, it.name, instance.id)
                    }
                    if (running != null && conflict != null) {
                        // 界面对齐真实情况：把"正在跑的那个"标成活动实例，用户才能从控制台停掉它
                        _activeInstanceId.value = running.instanceId
                        refreshLanAddress(running.instanceId)
                        _events.emit(UiEvent.Error(conflict))
                        _events.emit(UiEvent.NavigateConsole)
                        return@launch
                    }
                    if (!instance.installed) _installingId.value = instance.id
                    ConsoleSession.connect()
                    _events.emit(UiEvent.NavigateConsole)
                }

                is ServerController.StartResult.NeedEula -> {
                    _activeInstanceId.value = null
                    _events.emit(UiEvent.NeedEula(r.instance))
                }

                is ServerController.StartResult.Error -> {
                    _activeInstanceId.value = null
                    _events.emit(UiEvent.Error(r.message))
                }
            }
        }
    }

    fun acceptEula(instance: ServerInstance) {
        viewModelScope.launch {
            Eula.accept(repo.instanceDir(instance))
            start(instance)
        }
    }

    fun stopServer(force: Boolean) {
        if (force) ConsoleSession.requestKill() else ConsoleSession.requestStop()
    }

    fun instanceDirOf(instance: ServerInstance) = repo.instanceDir(instance)

    fun instanceById(id: String) = repo.byId(id)

    fun isRunning(id: String): Boolean = _activeInstanceId.value == id ||
        (consoleState.value.instanceId == id && consoleState.value.status == "CONNECTED" && StartConflict.isActive(consoleState.value.serverStatus))

    suspend fun registerPrepared(instance: ServerInstance) = repo.registerPrepared(instance)
    suspend fun relocate(instance: ServerInstance, storage: com.mcmobile.server.data.StorageKind, parent: File,
                         progress: (com.mcmobile.server.core.files.ManagedFiles.Progress) -> Unit) = repo.relocate(instance, storage, parent, progress)

    fun backupsDir(instance: ServerInstance): File =
        com.mcmobile.server.core.manage.Backups.directory(getApplication<Application>().filesDir, instance, repo.instanceDir(instance))

    fun taskStore() = com.mcmobile.server.core.manage.TaskStore(File(getApplication<Application>().filesDir, "server-tasks.json"))

    /**
     * 更新实例设置（内存等）。只改清单，不动正在运行的服务器：
     * 新配置在下次启动时由 LaunchSpecBuilder 读清单生效。
     */
    fun updateInstance(instance: ServerInstance) {
        viewModelScope.launch {
            try { repo.update(instance) }
            catch (e: Exception) { _events.emit(UiEvent.Error("实例设置保存失败：${e.message}")) }
        }
    }

    /**
     * 删除实例。运行中的实例必须先停服：:server 进程持着实例目录作为工作目录，
     * 目录被删掉之后进程还会继续占着 25565 端口跑（"幽灵服务器"），
     * 列表里看不到、日志还在、之后启动任何实例都会被它顶掉。
     *
     * @param deleteFiles false 表示只从列表里移除（外部目录里的实例，用户可能想自己留着文件）
     */
    fun delete(instance: ServerInstance, deleteFiles: Boolean = true) {
        viewModelScope.launch {
            _deletingId.value = instance.id
            try {
                val wasActive = _activeInstanceId.value == instance.id
                // UI 进程重启后 _activeInstanceId 是空的，但 :server 可能还在跑，
                // 所以向进程本身问一句"现在在跑哪个实例"
                val runningId = ConsoleSession.activeServer(attempts = 4)?.instanceId
                if (wasActive || runningId == instance.id) {
                    if (!controller.stopAndWait()) {
                        _events.emit(UiEvent.Error("服务器没有停下来，已取消删除；可在控制台强制结束后重试"))
                        return@launch
                    }
                }
                if (wasActive) {
                    _activeInstanceId.value = null
                    _lanAddress.value = null
                    // 控制台缓冲属于被删掉的那个实例，留着只会让人以为它还在
                    _consoleLines.value = emptyList()
                }
                if (!repo.delete(instance, deleteFiles = deleteFiles)) {
                    _events.emit(UiEvent.Error("实例已从列表移除，但目录未能完全删除"))
                } else if (!deleteFiles) {
                    // 只移出列表时磁盘文件还在，必须给个回执，否则用户会以为文件被删了
                    _events.emit(
                        UiEvent.Info(
                            "已从列表移除；文件仍保留在 ${repo.instanceDir(instance).absolutePath}",
                        ),
                    )
                }
            } finally {
                _deletingId.value = null
            }
        }
    }

    fun clearConsole() {
        _consoleLines.value = emptyList()
    }
}
