package com.mcmobile.server.ui.manage

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.mcmobile.server.core.manage.AddonInstall
import com.mcmobile.server.core.manage.Addons
import com.mcmobile.server.data.ServerInstance
import com.mcmobile.server.data.ServerType
import com.mcmobile.server.ui.AppViewModel
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.File

/** 详情页状态：版本列表、依赖方案、更新日志 */
data class AddonDetailState(
    val projectId: String = "",
    val title: String = "",
    val author: String = "",
    val project: Addons.Project? = null,
    val loadingProject: Boolean = false,
    val projectError: String? = null,
    val versions: List<Addons.Version> = emptyList(),
    val showAll: Boolean = false,
    val loadingVersions: Boolean = false,
    val versionsError: String? = null,
    val selected: Addons.Version? = null,
    val planning: Boolean = false,
    val plan: List<Addons.Version>? = null,
    val planTitles: Map<String, Addons.Project> = emptyMap(),
    /** 显式更新时由安装流程替换掉的那个本地文件 */
    val planPrevious: File? = null,
    val planError: String? = null,
    val changelogs: Map<String, String> = emptyMap(),
    val changelogLoading: Set<String> = emptySet(),
    val changelogError: String? = null,
)

/** 安装是 Activity 级长操作：离开页面不取消，返回时仍显示进度与结果 */
data class AddonInstallState(
    /** 安装属于哪个实例：换实例后不显示上一个实例的进度与结果 */
    val instanceId: String? = null,
    val running: Boolean = false,
    val progress: AddonInstall.Progress? = null,
    val report: AddonInstall.Report? = null,
    val error: String? = null,
)

class AddonsViewModel : ViewModel() {
    private val _local = MutableStateFlow<List<Addons.Local>>(emptyList())
    val local: StateFlow<List<Addons.Local>> = _local.asStateFlow()
    private val _localInstance = MutableStateFlow<String?>(null)
    val localInstance: StateFlow<String?> = _localInstance.asStateFlow()
    private val _localError = MutableStateFlow<String?>(null)
    val localError: StateFlow<String?> = _localError.asStateFlow()

    /** 哈希核验过的已安装项目 id（POST /version_files）；JAR 里声明的 mod id 与 Modrinth project id 不是同一套标识 */
    private val _installed = MutableStateFlow<Set<String>>(emptySet())
    val installed: StateFlow<Set<String>> = _installed.asStateFlow()

    private val _detail = MutableStateFlow(AddonDetailState())
    val detail: StateFlow<AddonDetailState> = _detail.asStateFlow()

    private val _install = MutableStateFlow(AddonInstallState())
    val install: StateFlow<AddonInstallState> = _install.asStateFlow()

    private var localJob: Job? = null
    private var versionsJob: Job? = null
    private var planJob: Job? = null
    private var projectJob: Job? = null

    /** 文件签名 → Modrinth 项目 id；空串表示 Modrinth 未收录。缓存后再次进页面不必重算哈希、不必重发请求 */
    private val identified = mutableMapOf<String, String>()

    private fun signature(addon: Addons.Local): String =
        "${addon.file.name}:${addon.file.length()}:${addon.file.lastModified()}"

    /** 读本地列表，并用哈希把本地 JAR 映射到 Modrinth 项目（"已安装"标记的唯一依据） */
    fun refresh(instanceId: String, root: File, type: ServerType) {
        localJob?.cancel()
        localJob = viewModelScope.launch {
            if (_localInstance.value != instanceId) {
                _local.value = emptyList()
                _installed.value = emptySet()
                identified.clear()
                _localInstance.value = instanceId
            }
            val list = try {
                withContext(Dispatchers.IO) { Addons.local(root, type) }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                _localError.value = "列表读取失败：${e.message ?: e.javaClass.simpleName}"
                return@launch
            }
            _local.value = list
            _localError.value = null
            try {
                // 只对没见过的文件算哈希并发请求：从详情页返回、反复进页面都不必重查
                val pending = list.filter { signature(it) !in identified }
                if (pending.isNotEmpty()) {
                    val hashes = withContext(Dispatchers.IO) { pending.map { Addons.hash(it.file) } }
                    val mapped = withContext(Dispatchers.IO) { Addons.versionsFromHashes(hashes) }
                    pending.forEachIndexed { index, addon ->
                        identified[signature(addon)] = mapped[hashes[index]]?.project ?: ""
                    }
                }
                _installed.value = list.mapNotNull { identified[signature(it)]?.takeIf { id -> id.isNotEmpty() } }.toSet()
            } catch (e: CancellationException) {
                throw e
            } catch (_: Exception) {
                // 标记是尽力而为：哈希核验失败时保留上一次结果，下次进页面再试
            }
        }
    }

    fun openProject(projectId: String, title: String, author: String, type: ServerType, mc: String) {
        _detail.value = AddonDetailState(projectId = projectId, title = title, author = author, loadingProject = true)
        loadVersions(type, mc)
        projectJob?.cancel()
        projectJob = viewModelScope.launch {
            try {
                val project = withContext(Dispatchers.IO) { Addons.projects(listOf(projectId))[projectId] }
                if (_detail.value.projectId != projectId) return@launch
                if (project == null) {
                    _detail.update { it.copy(loadingProject = false, projectError = "Modrinth 未收录该项目") }
                } else {
                    _detail.update { it.copy(loadingProject = false, project = project, title = it.title.ifBlank { project.title }) }
                }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                _detail.update { it.copy(loadingProject = false, projectError = e.message ?: "项目信息读取失败") }
            }
        }
    }

    fun clearDetail() {
        versionsJob?.cancel()
        planJob?.cancel()
        projectJob?.cancel()
        _detail.value = AddonDetailState()
    }

    fun setShowAll(all: Boolean, type: ServerType, mc: String) {
        if (all == _detail.value.showAll) return
        _detail.update { it.copy(showAll = all) }
        loadVersions(type, mc)
    }

    /** 版本列表默认只取当前实例能装的；[AddonDetailState.showAll] 打开后不兼容的版本只可浏览 */
    private fun loadVersions(type: ServerType, mc: String) {
        val projectId = _detail.value.projectId
        if (projectId.isBlank()) return
        versionsJob?.cancel()
        versionsJob = viewModelScope.launch {
            _detail.update { it.copy(loadingVersions = true, versionsError = null, versions = emptyList()) }
            try {
                val list = withContext(Dispatchers.IO) {
                    Addons.versions(projectId, type, mc, _detail.value.showAll)
                }
                _detail.update { it.copy(versions = list, loadingVersions = false) }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                _detail.update { it.copy(loadingVersions = false, versionsError = e.message ?: "版本列表读取失败") }
            }
        }
    }

    /** 解析必需依赖，并一次批量取回项目标题（GET /projects?ids=） */
    fun plan(version: Addons.Version, type: ServerType, mc: String, previous: File? = null) {
        planJob?.cancel()
        planJob = viewModelScope.launch {
            _detail.update {
                it.copy(selected = version, planning = true, plan = null, planTitles = emptyMap(), planPrevious = previous, planError = null)
            }
            try {
                val resolved = withContext(Dispatchers.IO) { Addons.plan(version, type, mc) }
                val titles = try {
                    withContext(Dispatchers.IO) { Addons.projects(resolved.map { it.project }) }
                } catch (e: CancellationException) {
                    throw e
                } catch (_: Exception) {
                    emptyMap()
                }
                _detail.update { it.copy(planning = false, plan = resolved, planTitles = titles) }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                _detail.update { it.copy(planning = false, planError = e.message ?: "依赖解析失败") }
            }
        }
    }

    fun dismissPlan() {
        planJob?.cancel()
        _detail.update {
            it.copy(selected = null, planning = false, plan = null, planTitles = emptyMap(), planPrevious = null, planError = null)
        }
    }

    /** 更新日志按需单取：版本列表本身不带 changelog */
    fun loadChangelog(versionId: String) {
        val current = _detail.value
        if (versionId in current.changelogs || versionId in current.changelogLoading) return
        viewModelScope.launch {
            _detail.update { it.copy(changelogLoading = it.changelogLoading + versionId, changelogError = null) }
            try {
                val text = withContext(Dispatchers.IO) { Addons.changelog(versionId) }
                _detail.update {
                    it.copy(
                        changelogLoading = it.changelogLoading - versionId,
                        changelogs = it.changelogs + (versionId to (text ?: "该版本没有更新日志")),
                    )
                }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                _detail.update { it.copy(changelogLoading = it.changelogLoading - versionId, changelogError = e.message ?: "更新日志读取失败") }
            }
        }
    }

    /** 安装任务被接受后在 [viewModelScope] 中执行，离开页面仍可继续。 */
    fun install(
        vm: AppViewModel,
        instance: ServerInstance,
        versions: List<Addons.Version>,
        previous: File?,
    ): Boolean {
        if (_install.value.running) return false
        val instanceId = instance.id
        val root = vm.instanceDirOf(instance)
        val type = instance.type
        _install.value = AddonInstallState(instanceId = instanceId, running = true)
        viewModelScope.launch {
            try {
                var last = 0L
                val report = vm.controller.withAddonInstall(instanceId) {
                    withContext(Dispatchers.IO) {
                        // 给刚收到启动命令的 :server 进程留出绑定控制台的时间。
                        requireStopped(vm, instance, attempts = 8)
                        AddonInstall.installDetailed(root, type, versions, previous) { progress ->
                            val now = System.nanoTime()
                            if (now - last > 100_000_000L) {
                                last = now
                                _install.update { it.copy(progress = progress) }
                            }
                        }
                    }
                }
                _install.value = AddonInstallState(instanceId = instanceId, report = report)
                if (_localInstance.value == instanceId) refresh(instanceId, root, type)
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                _install.value = AddonInstallState(instanceId = instanceId, error = e.message ?: e.javaClass.simpleName)
            }
        }
        return true
    }

    fun dismissInstallResult() {
        if (!_install.value.running) _install.value = AddonInstallState()
    }
}
