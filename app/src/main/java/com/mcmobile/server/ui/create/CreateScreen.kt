package com.mcmobile.server.ui.create

import android.Manifest
import android.app.ActivityManager
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.os.Build
import android.provider.OpenableColumns
import android.widget.Toast
import androidx.activity.compose.BackHandler
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.Checkbox
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.RadioButton
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Slider
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBar
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.navigation.NavController
import com.mcmobile.server.core.CoreInstaller
import com.mcmobile.server.core.CoreJarInspector
import com.mcmobile.server.core.McVersions
import com.mcmobile.server.core.launch.ManifestReader
import com.mcmobile.server.core.manage.Addons
import com.mcmobile.server.core.storage.StorageLocation
import com.mcmobile.server.data.ServerType
import com.mcmobile.server.data.StorageKind
import com.mcmobile.server.data.api.CoreApi
import com.mcmobile.server.ui.AppViewModel
import com.mcmobile.server.ui.Routes
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.File
import java.util.zip.ZipFile

private data class VersionListState(
    val loading: Boolean = false,
    val items: List<VersionItem> = emptyList(),
    val error: String? = null,
)

private data class VersionItem(
    val mcVersion: String,
    /** Forge / NeoForge 的核心版本号 */
    val coreVersion: String? = null,
    val label: String,
)

/** 合法的 MC 版本号形态（1.21.1 / 26.2 …） */
private val MC_VERSION_FORMAT = Regex("^\\d+(\\.\\d+)+$")

/** 文件名兜底用：要求至少一个点，挡掉 "server-64.jar" 这类把 build 号当版本的输入 */
private val FILENAME_VERSION = Regex("\\d+(?:\\.\\d+)+")

/** 从文件名猜 MC 版本（jar 内部读不出来时才用） */
private fun guessMcVersionFromName(fileName: String, type: ServerType?): String? {
    val raw = FILENAME_VERSION.find(fileName)?.value ?: return null
    if (type != ServerType.NEOFORGE && type != ServerType.FORGE) return raw
    return if (raw.startsWith("1.") && McVersions.isSupported(raw)) raw
    else McVersions.mcVersionOfNeoForge(raw) ?: raw
}

private fun kindLabel(kind: CoreJarInspector.Kind): String = when (kind) {
    CoreJarInspector.Kind.VANILLA -> "Vanilla 原版"
    CoreJarInspector.Kind.PAPER -> "Paper"
    CoreJarInspector.Kind.FOLIA -> "Folia"
    CoreJarInspector.Kind.PURPUR -> "Purpur"
    CoreJarInspector.Kind.FABRIC -> "Fabric"
    CoreJarInspector.Kind.FORGE -> "Forge"
    CoreJarInspector.Kind.NEOFORGE -> "NeoForge"
}

private fun kindMatchesType(kind: CoreJarInspector.Kind?, type: ServerType?): Boolean = when {
    kind == null || type == null -> true
    kind == CoreJarInspector.Kind.VANILLA -> type == ServerType.VANILLA
    kind == CoreJarInspector.Kind.PAPER -> type == ServerType.PAPER
    kind == CoreJarInspector.Kind.FOLIA -> type == ServerType.FOLIA
    kind == CoreJarInspector.Kind.PURPUR -> type == ServerType.PURPUR
    kind == CoreJarInspector.Kind.FABRIC -> type == ServerType.FABRIC
    kind == CoreJarInspector.Kind.FORGE -> type == ServerType.FORGE
    else -> type == ServerType.NEOFORGE
}

private const val MAX_IMPORT_JAR_BYTES = 512L * 1024 * 1024

private fun coreDescription(type: ServerType): String = when (type) {
    ServerType.VANILLA -> "Mojang 官方服务端，原汁原味"
    ServerType.PAPER -> "高性能，支持插件，大多数服务器的首选"
    ServerType.FOLIA -> "区域化多线程，高并发（Paper 分支）"
    ServerType.PURPUR -> "Paper 增强分支，更多可调配置与优化（兼容 Paper 插件）"
    ServerType.FABRIC -> "轻量模组加载器"
    ServerType.FORGE -> "老牌模组加载器（1.18+）"
    ServerType.NEOFORGE -> "新一代模组加载器（1.20.1+，含 26.x）"
}

private val STEP_TITLES = listOf(
    "选择核心类型",
    "选择版本或导入",
    "名称、内存与存储",
    "世界基础设置",
    "可选附加组件",
    "确认与创建",
    "创建完成",
)

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun CreateScreen(vm: AppViewModel, nav: NavController) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()

    // 使用 rememberSaveable 跨 Activity 重建（含 SAF 文件选择器返回）保留向导上下文
    var step by rememberSaveable { mutableIntStateOf(0) }
    var versionRetryKey by remember { mutableIntStateOf(0) }
    var type by rememberSaveable { mutableStateOf<ServerType?>(null) }
    var useImport by rememberSaveable { mutableStateOf(false) }
    var selectedMc by rememberSaveable { mutableStateOf<String?>(null) }
    var selectedCore by rememberSaveable { mutableStateOf<String?>(null) }
    var selectedLabel by rememberSaveable { mutableStateOf<String?>(null) }
    val selected = selectedMc?.let { VersionItem(it, selectedCore, selectedLabel ?: it) }
    fun setSelected(value: VersionItem?) {
        selectedMc = value?.mcVersion
        selectedCore = value?.coreVersion
        selectedLabel = value?.label
    }
    var name by rememberSaveable { mutableStateOf("") }
    var userEditedName by rememberSaveable { mutableStateOf(false) }

    // 本地 JAR 导入状态
    var importFilePath by rememberSaveable { mutableStateOf<String?>(null) }
    val importFile = importFilePath?.let { File(it) }?.takeIf { it.isFile }
    var importName by rememberSaveable { mutableStateOf("") }
    var mcVersionInput by rememberSaveable { mutableStateOf("") }
    var detectedJava by rememberSaveable { mutableStateOf<Int?>(null) }
    var detectedCore by rememberSaveable { mutableStateOf<String?>(null) }
    var typeHint by rememberSaveable { mutableStateOf<String?>(null) }
    var importOwnedByViewModel by rememberSaveable { mutableStateOf(false) }

    // 设备总内存与安全堆上限（至少 512MB，默认 30% 并对齐 256MB 档位）
    val totalRamMb = remember {
        val am = context.getSystemService(Context.ACTIVITY_SERVICE) as ActivityManager
        val mi = ActivityManager.MemoryInfo()
        am.getMemoryInfo(mi)
        (mi.totalMem / (1024 * 1024)).toInt()
    }
    val heapMax = remember(totalRamMb) {
        (((totalRamMb * 0.55).toInt() / 256) * 256).coerceAtLeast(512)
    }
    var heapMb by rememberSaveable(totalRamMb) {
        val suggested = (((totalRamMb * 0.3).toInt() / 256) * 256).coerceIn(256, heapMax)
        mutableIntStateOf(suggested)
    }

    // 存储位置
    var storage by rememberSaveable { mutableStateOf(StorageKind.INTERNAL) }
    var externalRootPath by rememberSaveable { mutableStateOf<String?>(null) }
    val externalRoot = externalRootPath?.let { File(it) }

    // 世界基础设置
    var onlineMode by rememberSaveable { mutableStateOf(true) }
    var whiteList by rememberSaveable { mutableStateOf(false) }

    // 可选附加组件（Modrinth）：projectId -> title
    var addonQuery by remember { mutableStateOf("") }
    var addonSearchState by remember { mutableStateOf(CoreInstaller.AddonSearchState()) }
    var addonSearching by remember { mutableStateOf(false) }
    var selectedAddons by remember { mutableStateOf<Map<String, String>>(emptyMap()) }
    var addonSearchJob by remember { mutableStateOf<Job?>(null) }
    var addonSearchEpoch by remember { mutableIntStateOf(0) }

    val progress by vm.installer.progress.collectAsState()
    val wizardState by vm.wizardCreateState.collectAsState()
    var importBusy by remember { mutableStateOf(false) }
    val busy = importBusy || wizardState is AppViewModel.WizardCreateState.Running
    var createError by remember { mutableStateOf<String?>(null) }
    var createdResult by remember { mutableStateOf<AppViewModel.CreateWizardResult?>(null) }

    fun toast(message: String) {
        Toast.makeText(context, message, Toast.LENGTH_LONG).show()
    }

    LaunchedEffect(wizardState) {
        when (val st = wizardState) {
            is AppViewModel.WizardCreateState.Running -> {
                if (step != 5) step = 5
            }

            is AppViewModel.WizardCreateState.Done -> {
                importFilePath = null
                importOwnedByViewModel = false
                createdResult = st.result
                if (st.result.needsInstaller && st.result.addonOutcomes.isEmpty()) {
                    vm.clearWizardCreateState()
                    nav.popBackStack(Routes.CREATE, inclusive = true)
                    vm.start(st.result.instance)
                } else {
                    step = 6
                }
            }

            is AppViewModel.WizardCreateState.Error -> {
                if (importOwnedByViewModel) {
                    importFilePath = null
                    importName = ""
                    importOwnedByViewModel = false
                }
                createError = st.message
                toast("创建失败：${st.message}")
                vm.clearWizardCreateState()
            }

            AppViewModel.WizardCreateState.Idle -> Unit
        }
    }

    DisposableEffect(Unit) {
        onDispose {
            addonSearchJob?.cancel()
            if (!importOwnedByViewModel) importFilePath?.let { File(it).delete() }
        }
    }

    fun clearImportState() {
        if (!importOwnedByViewModel) importFilePath?.let { File(it).delete() }
        importFilePath = null
        importName = ""
        mcVersionInput = ""
        detectedJava = null
        detectedCore = null
        typeHint = null
        importOwnedByViewModel = false
    }

    fun clearAddonState() {
        addonSearchJob?.cancel()
        addonSearchJob = null
        addonSearchEpoch++
        addonSearching = false
        addonQuery = ""
        addonSearchState = CoreInstaller.AddonSearchState()
        selectedAddons = emptyMap()
    }

    val mcText = if (useImport) mcVersionInput.trim() else selected?.mcVersion.orEmpty()
    val supportsAddons = type != null && Addons.loader(type!!) != null

    // 切换核心类型或 MC 版本时，清空已失效的附加组件搜索与勾选
    LaunchedEffect(type, mcText) {
        clearAddonState()
    }

    val treeLauncher = rememberLauncherForActivityResult(
        ActivityResultContracts.OpenDocumentTree(),
    ) { uri ->
        if (uri == null) return@rememberLauncherForActivityResult
        runCatching {
            context.contentResolver.takePersistableUriPermission(
                uri,
                Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_GRANT_WRITE_URI_PERMISSION,
            )
        }
        when (val picked = StorageLocation.resolvePicked(uri)) {
            is StorageLocation.Resolution.Ok -> {
                val problem = StorageLocation.checkWritable(picked.dir)
                if (problem == null) {
                    externalRootPath = picked.dir.absolutePath
                } else {
                    externalRootPath = null
                    toast(problem)
                }
            }

            is StorageLocation.Resolution.Rejected -> {
                externalRootPath = null
                toast(picked.reason)
            }
        }
    }

    val legacyPermissionLauncher = rememberLauncherForActivityResult(
        ActivityResultContracts.RequestPermission(),
    ) { granted ->
        if (granted) treeLauncher.launch(null)
        else toast("没有存储写权限，无法在共享存储里创建实例")
    }

    val allFilesLauncher = rememberLauncherForActivityResult(
        ActivityResultContracts.StartActivityForResult(),
    ) {
        if (StorageLocation.hasWriteAccess(context)) {
            treeLauncher.launch(null)
        } else {
            toast("没有「所有文件访问权限」，无法在共享存储里创建实例")
        }
    }

    fun pickDirectory() {
        when {
            StorageLocation.hasWriteAccess(context) -> treeLauncher.launch(null)
            Build.VERSION.SDK_INT >= Build.VERSION_CODES.R ->
                allFilesLauncher.launch(StorageLocation.permissionSettingsIntent(context))

            else -> legacyPermissionLauncher.launch(Manifest.permission.WRITE_EXTERNAL_STORAGE)
        }
    }

    fun displayNameOf(uri: Uri): String? =
        context.contentResolver.query(uri, arrayOf(OpenableColumns.DISPLAY_NAME), null, null, null)
            ?.use { cursor -> if (cursor.moveToFirst()) cursor.getString(0) else null }
            ?: uri.lastPathSegment?.substringAfterLast('/')

    val importLauncher = rememberLauncherForActivityResult(
        ActivityResultContracts.OpenDocument(),
    ) { uri ->
        if (uri == null) return@rememberLauncherForActivityResult
        val t = type
        if (t == null) {
            toast("请先选择服务端核心类型后再导入 JAR")
            return@rememberLauncherForActivityResult
        }
        importBusy = true
        scope.launch {
            var createdTmp: File? = null
            var committed = false
            try {
                val picked = displayNameOf(uri) ?: "imported.jar"
                val (copiedFile, detected) = withContext(Dispatchers.IO) {
                    val file = File.createTempFile("import-core-", ".jar", context.cacheDir)
                    createdTmp = file
                    val input = context.contentResolver.openInputStream(uri)
                        ?: error("无法打开所选文件")
                    input.use { src ->
                        file.outputStream().use { dst ->
                            val buf = ByteArray(64 * 1024)
                            var total = 0L
                            while (true) {
                                kotlin.coroutines.coroutineContext.ensureActive()
                                val n = src.read(buf)
                                if (n < 0) break
                                total += n
                                require(total <= MAX_IMPORT_JAR_BYTES) { "JAR 文件过大（超过 512 MB）" }
                                dst.write(buf, 0, n)
                            }
                        }
                    }
                    kotlin.coroutines.coroutineContext.ensureActive()
                    check(ManifestReader.readMainClass(file) != null) {
                        "所选文件不是有效的可执行 JAR（缺少 Main-Class）"
                    }
                    val info = CoreJarInspector.detect(file)
                    if (t == ServerType.FORGE || t == ServerType.NEOFORGE) {
                        val hasProfile = runCatching {
                            ZipFile(file).use { it.getEntry("install_profile.json") != null }
                        }.getOrDefault(false)
                        check(hasProfile) {
                            "Forge / NeoForge 本地导入仅支持官方安装器 JAR；完整服务端包请使用「导入服务端包」"
                        }
                    } else if (t == ServerType.FABRIC && info?.kind == CoreJarInspector.Kind.VANILLA) {
                        error("这是 Vanilla 原版 JAR，缺少 Fabric 启动器（模组不会生效）；请选择 Fabric 启动器 JAR 或改选 Vanilla")
                    }
                    kotlin.coroutines.coroutineContext.ensureActive()
                    file to info
                }
                val mc = detected?.mcVersion ?: guessMcVersionFromName(picked, t)

                if (!importOwnedByViewModel) importFilePath?.let { File(it).delete() }
                importOwnedByViewModel = false
                importFilePath = copiedFile.absolutePath
                committed = true
                importName = picked
                mcVersionInput = mc ?: ""
                detectedJava = detected?.requiredJava
                detectedCore = detected?.coreVersion
                typeHint = detected?.kind?.takeIf { !kindMatchesType(it, t) }
                    ?.let { "注意：这个 jar 是 ${kindLabel(it)}，与所选类型 ${t.label} 不一致，请确认" }
                if (!userEditedName || name.isBlank()) name = picked.removeSuffix(".jar")
                if (mc == null) toast("无法从 jar 或文件名识别 MC 版本，请手动填写")
            } catch (ce: CancellationException) {
                if (!committed) createdTmp?.delete()
                throw ce
            } catch (e: Exception) {
                if (!committed) createdTmp?.delete()
                toast("读取 jar 失败：${e.message}")
            } finally {
                importBusy = false
            }
        }
    }

    val formatOk = MC_VERSION_FORMAT.matches(mcText)
    val detectedJavaMajor = detectedJava?.let { req ->
        runCatching { McVersions.bundledJavaMajorFor(req) }.getOrNull()
    }
    val versionError = when {
        !useImport -> null
        detectedJava != null && detectedJavaMajor == null ->
            "该 JAR 声明需要 Java $detectedJava，超出内置运行时支持范围（Java 8–25）"
        mcText.isBlank() -> "未能识别 MC 版本，请手动填写（如 1.21.1 / 26.2）"
        !formatOk -> "版本号格式不对，应形如 1.21.1 / 26.2"
        !McVersions.isSupported(mcText) -> "内置运行时跑不了 MC $mcText（需要 Java ${McVersions.requiredJava(mcText)}）"
        else -> null
    }
    val mcPreviewJava = if (formatOk) {
        detectedJavaMajor ?: runCatching {
            McVersions.bundledJavaMajorFor(McVersions.requiredJava(mcText))
        }.getOrNull()
    } else null
    val importReady = !useImport || importFile != null
    val storageReady = storage == StorageKind.INTERNAL || externalRoot != null
    val configStepValid =
        name.isNotBlank() &&
            (if (useImport) importFile != null && versionError == null else selected != null) &&
            storageReady

    val versions = produceVersionList(type, versionRetryKey)

    fun navigateBack() {
        if (busy) return
        when (step) {
            0, 6 -> {
                vm.clearWizardCreateState()
                nav.popBackStack(Routes.CREATE, inclusive = true)
            }
            5 -> step = if (supportsAddons) 4 else 3
            else -> step--
        }
    }

    fun navigateNext() {
        if (busy) return
        when (step) {
            3 -> step = if (supportsAddons) 4 else 5
            in 0..4 -> step++
        }
    }

    BackHandler(enabled = busy || step > 0) {
        navigateBack()
    }

    val totalDisplaySteps = if (supportsAddons) 7 else 6
    val currentDisplayStep = when {
        !supportsAddons && step >= 5 -> step // 跳过步骤 4 后序号连续
        else -> step + 1
    }

    Scaffold(
        topBar = {
            TopAppBar(
                title = { Text(STEP_TITLES.getOrElse(step) { "新建服务器" }) },
                navigationIcon = {
                    TextButton(onClick = ::navigateBack, enabled = !busy) {
                        Text(if (step == 6) "关闭" else "返回")
                    }
                },
            )
        },
        bottomBar = {
            if (step in 0..4) {
                val canAdvance = !busy && when (step) {
                    0 -> type != null
                    1 -> useImport || selected != null
                    2 -> configStepValid
                    3, 4 -> true
                    else -> false
                }
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .navigationBarsPadding()
                        .imePadding()
                        .padding(horizontal = 16.dp, vertical = 12.dp),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    if (step > 0) {
                        OutlinedButton(onClick = ::navigateBack, enabled = !busy) {
                            Text("上一步")
                        }
                    } else {
                        Spacer(Modifier.width(1.dp))
                    }
                    Button(onClick = ::navigateNext, enabled = canAdvance) {
                        Text(
                            if (step == 4 && selectedAddons.isEmpty()) "跳过，去确认"
                            else "下一步",
                        )
                    }
                }
            }
        },
    ) { padding ->
        Column(
            modifier = Modifier
                .fillMaxSize()
                .padding(padding),
        ) {
            // 紧凑型步骤进度条：适配窄屏手机，不挤叠
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 16.dp, vertical = 8.dp),
                verticalArrangement = Arrangement.spacedBy(6.dp),
            ) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Text(
                        "步骤 $currentDisplayStep / $totalDisplaySteps",
                        style = MaterialTheme.typography.labelMedium,
                        color = MaterialTheme.colorScheme.primary,
                    )
                    Text(
                        STEP_TITLES.getOrElse(step) { "" },
                        style = MaterialTheme.typography.labelMedium,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
                LinearProgressIndicator(
                    progress = { (currentDisplayStep.toFloat() / totalDisplaySteps).coerceIn(0f, 1f) },
                    modifier = Modifier.fillMaxWidth(),
                )
            }

            when (step) {
                0 -> TypeStep(
                    selected = type,
                    onPick = { t ->
                        if (type != t) {
                            type = t
                            useImport = false
                            setSelected(null)
                            clearImportState()
                            clearAddonState()
                        }
                        step = 1
                    },
                )

                1 -> VersionStep(
                    state = versions,
                    pickedMc = selected?.mcVersion,
                    onPick = { item ->
                        useImport = false
                        clearImportState()
                        setSelected(item)
                        if (!userEditedName || name.isBlank()) {
                            name = "${type!!.label} ${item.mcVersion}"
                        }
                        step = 2
                    },
                    onImport = {
                        if (!useImport) {
                            useImport = true
                            setSelected(null)
                            clearImportState()
                            if (!userEditedName) name = ""
                        }
                        step = 2
                    },
                    onRetry = { versionRetryKey++ },
                )

                2 -> BasicConfigStep(
                    typeLabel = type?.label.orEmpty(),
                    selected = selected,
                    isImport = useImport,
                    importReady = importReady,
                    importedName = importName,
                    mcVersion = mcText,
                    onMcVersion = { mcVersionInput = it },
                    mcPreview = mcPreviewJava,
                    versionError = versionError,
                    typeHint = typeHint,
                    name = name,
                    onName = {
                        name = it
                        userEditedName = it.isNotBlank()
                    },
                    totalRamMb = totalRamMb,
                    heapMb = heapMb,
                    heapMax = heapMax,
                    onHeap = { heapMb = it },
                    storage = storage,
                    onStorage = { storage = it },
                    externalRoot = externalRoot,
                    onPickDirectory = ::pickDirectory,
                    busy = busy,
                    onPickFile = {
                        importLauncher.launch(
                            arrayOf("application/java-archive", "application/octet-stream"),
                        )
                    },
                )

                3 -> WorldSettingsStep(
                    onlineMode = onlineMode,
                    onOnlineMode = { onlineMode = it },
                    whiteList = whiteList,
                    onWhiteList = { whiteList = it },
                )

                4 -> AddonsStep(
                    typeLabel = type?.label.orEmpty(),
                    mcVersion = mcText,
                    query = addonQuery,
                    onQueryChange = { addonQuery = it },
                    searchState = addonSearchState,
                    searching = addonSearching,
                    selectedAddons = selectedAddons,
                    onToggle = { hit ->
                        selectedAddons = if (hit.id in selectedAddons) {
                            selectedAddons - hit.id
                        } else {
                            selectedAddons + (hit.id to hit.title)
                        }
                    },
                    onSearch = {
                        val t = type ?: return@AddonsStep
                        val queryNow = addonQuery
                        val mcNow = mcText
                        if (queryNow.isNotBlank() && !addonSearching) {
                            addonSearchJob?.cancel()
                            val epoch = ++addonSearchEpoch
                            addonSearching = true
                            addonSearchJob = scope.launch {
                                try {
                                    val state = vm.installer.searchAddons(queryNow, t, mcNow)
                                    if (addonSearchEpoch == epoch) {
                                        addonSearchState = state
                                    }
                                } finally {
                                    if (addonSearchEpoch == epoch) {
                                        addonSearching = false
                                    }
                                }
                            }
                        }
                    },
                )

                5 -> {
                    val runningReq = (wizardState as? AppViewModel.WizardCreateState.Running)?.request
                    ConfirmStep(
                        name = runningReq?.name ?: name.trim(),
                        typeLabel = runningReq?.type?.label ?: type?.label.orEmpty(),
                        mcVersion = runningReq?.mcVersion ?: mcText,
                        coreVersion = if (runningReq != null) runningReq.coreVersion
                        else if (useImport) detectedCore else selected?.coreVersion,
                        importedName = if (runningReq != null) {
                            runningReq.importFile?.let { importName.ifBlank { it.name } }
                        } else if (useImport) importName else null,
                        heapMb = runningReq?.heapMb ?: heapMb,
                        storageLabel = if (runningReq != null) {
                            if (runningReq.storage == StorageKind.EXTERNAL) {
                                "外部目录：${runningReq.externalRoot ?: "未选择"}"
                            } else {
                                StorageKind.INTERNAL.label
                            }
                        } else if (storage == StorageKind.EXTERNAL) {
                            "外部目录：${externalRoot?.absolutePath ?: "未选择"}"
                        } else {
                            StorageKind.INTERNAL.label
                        },
                        onlineMode = runningReq?.onlineMode ?: onlineMode,
                        whiteList = runningReq?.whiteList ?: whiteList,
                        selectedAddonTitles = runningReq?.addons?.map { it.second } ?: selectedAddons.values.toList(),
                        canCreate = configStepValid && !busy,
                        busy = busy,
                        progress = progress.takeIf { busy },
                        errorMessage = createError,
                        onCreate = {
                            val t = type ?: return@ConfirmStep
                            if (!configStepValid || busy) return@ConfirmStep
                            createError = null
                            val importSnapshot = if (useImport) importFile else null
                            if (importSnapshot != null) importOwnedByViewModel = true
                            vm.launchWizardCreate(
                                AppViewModel.CreateWizardRequest(
                                    name = name.trim().ifBlank {
                                        if (useImport) importName.removeSuffix(".jar") else "${t.label} $mcText"
                                    },
                                    type = t,
                                    mcVersion = mcText,
                                    coreVersion = if (useImport) detectedCore else selected?.coreVersion,
                                    heapMb = heapMb,
                                    requiredJava = if (useImport) detectedJava else null,
                                    storage = storage,
                                    externalRoot = externalRoot?.absolutePath,
                                    importFile = importSnapshot,
                                    onlineMode = onlineMode,
                                    whiteList = whiteList,
                                    addons = selectedAddons.entries.map { it.key to it.value },
                                ),
                            )
                        },
                    )
                }

                6 -> {
                    val result = createdResult
                    if (result != null) {
                        DoneStep(
                            result = result,
                            onlineMode = result.onlineMode,
                            whiteList = result.whiteList,
                            onStart = {
                                val latest = vm.instanceById(result.instance.id) ?: result.instance
                                vm.clearWizardCreateState()
                                nav.popBackStack(Routes.CREATE, inclusive = true)
                                vm.start(latest)
                            },
                            onManage = {
                                val id = result.instance.id
                                vm.clearWizardCreateState()
                                nav.navigate(Routes.manage(id)) {
                                    popUpTo(Routes.CREATE) { inclusive = true }
                                }
                            },
                            onBackHome = {
                                vm.clearWizardCreateState()
                                nav.popBackStack(Routes.CREATE, inclusive = true)
                            },
                        )
                    }
                }
            }
        }
    }
}

@Composable
private fun TypeStep(
    selected: ServerType?,
    onPick: (ServerType) -> Unit,
) {
    LazyColumn(
        modifier = Modifier.fillMaxSize(),
        contentPadding = PaddingValues(16.dp),
        verticalArrangement = Arrangement.spacedBy(10.dp),
    ) {
        items(ServerType.entries.toList()) { t ->
            Card(onClick = { onPick(t) }, modifier = Modifier.fillMaxWidth()) {
                Row(
                    modifier = Modifier.padding(16.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    RadioButton(selected = selected == t, onClick = { onPick(t) })
                    Spacer(Modifier.width(8.dp))
                    Column(Modifier.weight(1f)) {
                        Text(t.label, style = MaterialTheme.typography.titleMedium)
                        Text(
                            coreDescription(t),
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                    }
                }
            }
        }
    }
}

@Composable
private fun VersionStep(
    state: VersionListState,
    pickedMc: String?,
    onPick: (VersionItem) -> Unit,
    onImport: () -> Unit,
    onRetry: () -> Unit,
) {
    Column(Modifier.fillMaxSize()) {
        OutlinedButton(
            onClick = onImport,
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 16.dp, vertical = 8.dp),
        ) { Text("导入已下载的 JAR / 安装器文件") }

        when {
            state.loading -> Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(24.dp),
                horizontalArrangement = Arrangement.Center,
                verticalAlignment = Alignment.CenterVertically,
            ) {
                CircularProgressIndicator()
                Spacer(Modifier.width(12.dp))
                Text("加载版本列表…")
            }

            state.error != null -> Column(
                modifier = Modifier.padding(24.dp),
                verticalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                Text("加载失败：${state.error}", color = MaterialTheme.colorScheme.error)
                OutlinedButton(onClick = onRetry) { Text("点击重试") }
            }

            else -> LazyColumn(
                modifier = Modifier.weight(1f),
                contentPadding = PaddingValues(horizontal = 16.dp, vertical = 4.dp),
                verticalArrangement = Arrangement.spacedBy(6.dp),
            ) {
                items(state.items, key = { it.mcVersion }) { v ->
                    Card(onClick = { onPick(v) }, modifier = Modifier.fillMaxWidth()) {
                        Row(
                            modifier = Modifier.padding(horizontal = 16.dp, vertical = 12.dp),
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            RadioButton(
                                selected = pickedMc == v.mcVersion,
                                onClick = { onPick(v) },
                            )
                            Column {
                                Text(v.label, fontWeight = FontWeight.Medium)
                                if (v.coreVersion != null) {
                                    Text(
                                        v.coreVersion,
                                        style = MaterialTheme.typography.bodySmall,
                                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                                    )
                                }
                            }
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun BasicConfigStep(
    typeLabel: String,
    selected: VersionItem?,
    isImport: Boolean,
    importReady: Boolean,
    importedName: String,
    mcVersion: String,
    onMcVersion: (String) -> Unit,
    mcPreview: Int?,
    versionError: String?,
    typeHint: String?,
    name: String,
    onName: (String) -> Unit,
    totalRamMb: Int,
    heapMb: Int,
    heapMax: Int,
    onHeap: (Int) -> Unit,
    storage: StorageKind,
    onStorage: (StorageKind) -> Unit,
    externalRoot: File?,
    onPickDirectory: () -> Unit,
    busy: Boolean,
    onPickFile: () -> Unit,
) {
    val sliderSteps = ((heapMax - 256) / 256 - 1).coerceAtLeast(0)
    Column(
        modifier = Modifier
            .fillMaxSize()
            .verticalScroll(rememberScrollState())
            .padding(16.dp),
        verticalArrangement = Arrangement.spacedBy(14.dp),
    ) {
        Text(
            "$typeLabel${if (isImport) "（本地导入）" else selected?.let { " · MC ${it.mcVersion}" } ?: ""}",
            style = MaterialTheme.typography.titleMedium,
        )
        if (!isImport && selected?.coreVersion != null) {
            Text("核心版本：${selected.coreVersion}", style = MaterialTheme.typography.bodyMedium)
        }

        if (isImport) {
            OutlinedButton(
                onClick = onPickFile,
                enabled = !busy,
                modifier = Modifier.fillMaxWidth(),
            ) {
                Text(if (importReady) "已选：$importedName（点击重新选择）" else "选择本地 JAR 文件")
            }
            OutlinedTextField(
                value = mcVersion,
                onValueChange = onMcVersion,
                label = { Text("MC 版本") },
                modifier = Modifier.fillMaxWidth(),
                singleLine = true,
                isError = versionError != null,
                supportingText = {
                    Text(
                        versionError ?: mcPreview?.let { "将使用内置 Java $it" } ?: "",
                        color = if (versionError != null) MaterialTheme.colorScheme.error
                        else MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                },
            )
            if (typeHint != null) {
                Text(
                    typeHint,
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.tertiary,
                )
            }
        }

        OutlinedTextField(
            value = name,
            onValueChange = onName,
            label = { Text("服务器名称") },
            placeholder = { Text("例如：我的生存世界") },
            modifier = Modifier.fillMaxWidth(),
            singleLine = true,
        )

        Text("最大堆内存：${heapMb}MB", style = MaterialTheme.typography.titleSmall)
        Text(
            "设备总内存 ${totalRamMb}MB；建议留足系统余量，避免被后台查杀。",
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
        Slider(
            value = heapMb.coerceIn(256, heapMax).toFloat(),
            onValueChange = { raw ->
                val snapped = (kotlin.math.round(raw / 256f).toInt() * 256).coerceIn(256, heapMax)
                onHeap(snapped)
            },
            valueRange = 256f..heapMax.toFloat(),
            steps = sliderSteps,
        )
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.SpaceBetween,
        ) {
            Text("256MB", style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
            Text("${heapMax}MB（建议上限）", style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
        }

        Text("存储位置", style = MaterialTheme.typography.titleSmall)
        StorageOption(
            selected = storage == StorageKind.INTERNAL,
            title = StorageKind.INTERNAL.label,
            detail = "无需任何权限，读写最快；卸载应用时实例会一并删除",
            onClick = { onStorage(StorageKind.INTERNAL) },
        )
        StorageOption(
            selected = storage == StorageKind.EXTERNAL,
            title = StorageKind.EXTERNAL.label,
            detail = "文件管理器和电脑都能直接读写实例文件；需要「所有文件访问权限」，读写较慢",
            onClick = { onStorage(StorageKind.EXTERNAL) },
        )
        if (storage == StorageKind.EXTERNAL) {
            if (externalRoot == null) {
                OutlinedButton(onClick = onPickDirectory, modifier = Modifier.fillMaxWidth()) {
                    Text("选择存放文件夹")
                }
                Text(
                    "还没有选择文件夹，无法进入下一步",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.error,
                )
            } else {
                Text(
                    "实例目录：${externalRoot.absolutePath}",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
                TextButton(onClick = onPickDirectory) { Text("重新选择文件夹") }
            }
        }
    }
}

@Composable
private fun WorldSettingsStep(
    onlineMode: Boolean,
    onOnlineMode: (Boolean) -> Unit,
    whiteList: Boolean,
    onWhiteList: (Boolean) -> Unit,
) {
    Column(
        modifier = Modifier
            .fillMaxSize()
            .verticalScroll(rememberScrollState())
            .padding(16.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        Text(
            "这些选项会在创建时写入 server.properties，之后随时可在「服务器配置」里修改。",
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
        SettingSwitchRow(
            title = "正版验证（online-mode）",
            desc = "开启后仅正版 Minecraft 账号可加入；关闭后允许离线模式进入。",
            checked = onlineMode,
            onCheckedChange = onOnlineMode,
        )
        SettingSwitchRow(
            title = "白名单（white-list）",
            desc = "开启后只有被添加到白名单的玩家才能加入服务器。",
            checked = whiteList,
            onCheckedChange = onWhiteList,
        )
    }
}

@Composable
private fun SettingSwitchRow(
    title: String,
    desc: String,
    checked: Boolean,
    onCheckedChange: (Boolean) -> Unit,
) {
    Card(
        onClick = { onCheckedChange(!checked) },
        modifier = Modifier.fillMaxWidth(),
    ) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(14.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Column(Modifier.weight(1f)) {
                Text(title, style = MaterialTheme.typography.bodyLarge, fontWeight = FontWeight.Medium)
                Spacer(Modifier.height(2.dp))
                Text(desc, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
            }
            Spacer(Modifier.width(12.dp))
            Switch(checked = checked, onCheckedChange = onCheckedChange)
        }
    }
}

@Composable
private fun AddonsStep(
    typeLabel: String,
    mcVersion: String,
    query: String,
    onQueryChange: (String) -> Unit,
    searchState: CoreInstaller.AddonSearchState,
    searching: Boolean,
    selectedAddons: Map<String, String>,
    onToggle: (Addons.Hit) -> Unit,
    onSearch: () -> Unit,
) {
    Column(
        modifier = Modifier
            .fillMaxSize()
            .padding(16.dp),
        verticalArrangement = Arrangement.spacedBy(10.dp),
    ) {
        Text(
            "从 Modrinth 搜索适配 $typeLabel · MC $mcVersion 的插件/模组（可选，安装时会自动拉取必需依赖）。",
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
        if (selectedAddons.isNotEmpty()) {
            Text(
                "已勾选 ${selectedAddons.size} 项：${selectedAddons.values.joinToString("、")}",
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.primary,
                maxLines = 2,
                overflow = TextOverflow.Ellipsis,
            )
        }
        Row(
            horizontalArrangement = Arrangement.spacedBy(8.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            OutlinedTextField(
                value = query,
                onValueChange = onQueryChange,
                label = { Text("名称或关键词（推荐英文）") },
                modifier = Modifier.weight(1f),
                singleLine = true,
            )
            Button(onClick = onSearch, enabled = query.isNotBlank() && !searching) {
                Text(if (searching) "…" else "搜索")
            }
        }
        if (searchState.error != null) {
            Text("搜索出错：${searchState.error}", color = MaterialTheme.colorScheme.error, style = MaterialTheme.typography.bodySmall)
        }
        if (searching) {
            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.Center) {
                CircularProgressIndicator()
            }
        } else if (searchState.hits.isNotEmpty()) {
            LazyColumn(
                modifier = Modifier.weight(1f),
                verticalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                items(searchState.hits, key = { it.id }) { hit ->
                    val checked = hit.id in selectedAddons
                    Card(onClick = { onToggle(hit) }, modifier = Modifier.fillMaxWidth()) {
                        Row(
                            modifier = Modifier.padding(12.dp),
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            Checkbox(checked = checked, onCheckedChange = null)
                            Spacer(Modifier.width(8.dp))
                            Column(Modifier.weight(1f)) {
                                Text(hit.title, fontWeight = FontWeight.Medium)
                                Text(
                                    hit.description.ifBlank { "ID: ${hit.id}" },
                                    style = MaterialTheme.typography.bodySmall,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                                    maxLines = 2,
                                    overflow = TextOverflow.Ellipsis,
                                )
                                Text(
                                    "${hit.downloads} 次下载",
                                    style = MaterialTheme.typography.labelSmall,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                                )
                            }
                        }
                    }
                }
            }
        } else if (searchState.query.isNotBlank()) {
            Text(
                "没有找到兼容的结果，可尝试英文名称或创建后再到「模组与插件」页浏览。",
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        } else {
            Text(
                "可直接点右下角跳过，创建完成后也能在管理页随时安装或更新。",
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }
    }
}

@Composable
private fun ConfirmStep(
    name: String,
    typeLabel: String,
    mcVersion: String,
    coreVersion: String?,
    importedName: String?,
    heapMb: Int,
    storageLabel: String,
    onlineMode: Boolean,
    whiteList: Boolean,
    selectedAddonTitles: List<String>,
    canCreate: Boolean,
    busy: Boolean,
    progress: CoreInstaller.Progress?,
    errorMessage: String?,
    onCreate: () -> Unit,
) {
    Column(
        modifier = Modifier
            .fillMaxSize()
            .navigationBarsPadding()
            .padding(16.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        Column(
            modifier = Modifier
                .weight(1f)
                .verticalScroll(rememberScrollState()),
            verticalArrangement = Arrangement.spacedBy(10.dp),
        ) {
            Card(Modifier.fillMaxWidth()) {
                Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    SummaryRow("服务器名称", name)
                    SummaryRow("核心类型", typeLabel)
                    SummaryRow("MC 版本", mcVersion)
                    if (!coreVersion.isNullOrBlank()) SummaryRow("核心版本", coreVersion)
                    SummaryRow("核心来源", importedName?.let { "本地导入：$it" } ?: "在线下载官方核心")
                    SummaryRow("最大堆内存", "$heapMb MB")
                    SummaryRow("存储位置", storageLabel)
                    SummaryRow("正版验证", if (onlineMode) "开启" else "关闭（离线模式）")
                    SummaryRow("白名单", if (whiteList) "开启" else "关闭")
                    SummaryRow(
                        "预装附加组件",
                        if (selectedAddonTitles.isEmpty()) "无"
                        else "${selectedAddonTitles.size} 项（${selectedAddonTitles.joinToString("、")}）",
                    )
                }
            }
            Text(
                "说明：首次启动服务器时会弹出 Mojang EULA 确认，同意后才会正式开服。",
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }

        // 进度与错误固定在底部操作区上方，绝不会被内容区挤出屏幕
        when (progress) {
            is CoreInstaller.Progress.Downloading -> {
                Text(
                    "${progress.message}：${progress.done / 1048576}/${if (progress.total > 0) "${progress.total / 1048576}MB" else "?"}",
                    style = MaterialTheme.typography.bodySmall,
                )
                if (progress.total > 0) {
                    LinearProgressIndicator(
                        progress = { (progress.done.toFloat() / progress.total).coerceIn(0f, 1f) },
                        modifier = Modifier.fillMaxWidth(),
                    )
                } else {
                    LinearProgressIndicator(modifier = Modifier.fillMaxWidth())
                }
            }

            is CoreInstaller.Progress.Message -> if (progress.message.isNotBlank()) {
                Text(progress.message, style = MaterialTheme.typography.bodySmall)
                LinearProgressIndicator(modifier = Modifier.fillMaxWidth())
            }

            is CoreInstaller.Progress.Error -> Text(
                "出错：${progress.message}",
                color = MaterialTheme.colorScheme.error,
                style = MaterialTheme.typography.bodySmall,
            )

            else -> Unit
        }
        if (errorMessage != null && progress !is CoreInstaller.Progress.Error) {
            Text(
                errorMessage,
                color = MaterialTheme.colorScheme.error,
                style = MaterialTheme.typography.bodySmall,
            )
        }

        if (busy) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.Center,
            ) {
                CircularProgressIndicator(Modifier.height(24.dp).width(24.dp))
                Spacer(Modifier.width(10.dp))
                Text("正在创建并准备文件…")
            }
        } else {
            Button(
                onClick = onCreate,
                enabled = canCreate,
                modifier = Modifier.fillMaxWidth(),
            ) {
                Text(if (importedName != null) "创建并导入核心" else "立即创建并下载核心")
            }
        }
    }
}

@Composable
private fun DoneStep(
    result: AppViewModel.CreateWizardResult,
    onlineMode: Boolean,
    whiteList: Boolean,
    onStart: () -> Unit,
    onManage: () -> Unit,
    onBackHome: () -> Unit,
) {
    val inst = result.instance
    Column(
        modifier = Modifier
            .fillMaxSize()
            .navigationBarsPadding()
            .verticalScroll(rememberScrollState())
            .padding(16.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.spacedBy(14.dp),
    ) {
        Text("创建完成", style = MaterialTheme.typography.headlineSmall, fontWeight = FontWeight.SemiBold)
        Text(
            if (result.needsInstaller) "${inst.type.label} 安装器已就绪，点击下方按钮即可运行安装。"
            else "实例已就绪，可以直接启动或进入管理页做更多配置。",
            style = MaterialTheme.typography.bodyMedium,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
        Card(modifier = Modifier.fillMaxWidth()) {
            Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                SummaryRow("名称", inst.name)
                SummaryRow("核心", inst.type.label)
                SummaryRow("MC 版本", inst.mcVersion)
                SummaryRow("最大堆内存", "${inst.maxHeapMb} MB（Java ${inst.javaMajor}）")
                SummaryRow("正版验证", if (onlineMode) "开启" else "关闭")
                SummaryRow("白名单", if (whiteList) "开启" else "关闭")
            }
        }
        if (result.addonOutcomes.isNotEmpty()) {
            Card(modifier = Modifier.fillMaxWidth()) {
                Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                    Text("附加组件安装结果", style = MaterialTheme.typography.titleSmall)
                    result.addonOutcomes.forEach { item ->
                        Text(
                            "${if (item.success) "✓" else "✗"} ${item.title}：${item.message}",
                            style = MaterialTheme.typography.bodySmall,
                            color = if (item.success) MaterialTheme.colorScheme.onSurfaceVariant
                            else MaterialTheme.colorScheme.error,
                        )
                    }
                }
            }
        }
        Button(onClick = onStart, modifier = Modifier.fillMaxWidth()) {
            Text(if (result.needsInstaller) "运行安装器" else "启动服务器")
        }
        OutlinedButton(onClick = onManage, modifier = Modifier.fillMaxWidth()) {
            Text("进入实例管理页")
        }
        TextButton(onClick = onBackHome, modifier = Modifier.fillMaxWidth()) {
            Text("返回首页")
        }
    }
}

@Composable
private fun SummaryRow(label: String, value: String) {
    Row(
        modifier = Modifier.fillMaxWidth(),
        horizontalArrangement = Arrangement.SpaceBetween,
    ) {
        Text(
            label,
            style = MaterialTheme.typography.bodyMedium,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
        Spacer(Modifier.width(12.dp))
        Text(
            value,
            style = MaterialTheme.typography.bodyMedium,
            fontWeight = FontWeight.Medium,
        )
    }
}

@Composable
private fun StorageOption(
    selected: Boolean,
    title: String,
    detail: String,
    onClick: () -> Unit,
) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .clickable(onClick = onClick),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        RadioButton(selected = selected, onClick = onClick)
        Column(Modifier.weight(1f)) {
            Text(title, style = MaterialTheme.typography.bodyLarge)
            Text(
                detail,
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }
    }
}

@Composable
private fun produceVersionList(type: ServerType?, retryKey: Int): VersionListState =
    produceState(
        initialValue = VersionListState(loading = type != null),
        key1 = type,
        key2 = retryKey,
    ) {
        if (type == null) {
            value = VersionListState()
            return@produceState
        }
        value = VersionListState(loading = true)
        value = try {
            val items = when (type) {
                ServerType.VANILLA -> CoreApi.vanillaVersions()
                    .map { it.id }
                    .filter { McVersions.isSupported(it) }
                    .map { VersionItem(it, label = "Minecraft $it") }

                ServerType.PAPER -> CoreApi.paperVersions()
                    .map { VersionItem(it, label = "Paper $it") }

                ServerType.FOLIA -> CoreApi.paperVersions("folia")
                    .map { VersionItem(it, label = "Folia $it") }

                ServerType.PURPUR -> CoreApi.purpurVersions()
                    .map { VersionItem(it, label = "Purpur $it") }

                ServerType.FABRIC -> CoreApi.fabricGameVersions()
                    .filter { McVersions.isRelease(it) && McVersions.isSupported(it) }
                    .map { VersionItem(it, label = "Fabric $it") }

                ServerType.NEOFORGE -> CoreApi.neoForgeVersions()
                    .asSequence()
                    .filter {
                        Regex("^\\d+\\.\\d+\\.\\d+").matches(it) ||
                            Regex("^\\d+\\.\\d+\\.\\d+\\.\\d+(-beta)?$").matches(it)
                    }
                    // "21.1.219" ↔ MC 1.21.1；"26.2.0.88" ↔ MC 26.2（2026 日期式）
                    .mapNotNull { v -> McVersions.mcVersionOfNeoForge(v)?.let { it to v } }
                    .filter { (mc, _) -> McVersions.isSupported(mc) }
                    .groupBy({ it.first }, { it.second })
                    .map { (mc, vers) ->
                        val best = vers.lastOrNull { !it.endsWith("-beta") } ?: vers.last()
                        VersionItem(mc, coreVersion = best, label = "NeoForge · MC $mc")
                    }

                ServerType.FORGE -> CoreApi.forgePromos()
                    .filterKeys { McVersions.isSupported(it) && McVersions.compare(it, "1.18") >= 0 }
                    .map { (mc, pair) ->
                        val v = pair.first.ifBlank { pair.second }
                        VersionItem(mc, coreVersion = v, label = "Forge · MC $mc（$v）")
                    }
            }.sortedWith { a, b -> McVersions.compare(b.mcVersion, a.mcVersion) }
            VersionListState(items = items)
        } catch (e: Exception) {
            VersionListState(error = e.message ?: e.toString())
        }
    }.value
