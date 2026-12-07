package com.mcmobile.server.core.launch

import com.mcmobile.server.core.jre.JreManager
import com.mcmobile.server.data.ServerInstance
import com.mcmobile.server.data.ServerType
import java.io.File

/**
 * 由实例生成可执行的 LaunchSpec。
 * - Vanilla/Paper/Folia：server.jar 的 Manifest Main-Class
 * - Fabric：官方 bundle 启动器 fabric-server-launch.jar（旁边需有原版 server.jar，
 *   首次启动由启动器自行联网下载 libraries）
 * - Forge/NeoForge：解析 unix_args.txt / user_jvm_args.txt
 */
object LaunchSpecBuilder {

    data class Result(
        val spec: LaunchSpec? = null,
        val error: String? = null,
    )

    fun build(instance: ServerInstance, instanceDir: File, javaHome: File): Result {
        return try {
            Result(spec = buildOrThrow(instance, instanceDir, javaHome))
        } catch (t: Throwable) {
            Result(error = t.message ?: t.toString())
        }
    }

    private fun buildOrThrow(instance: ServerInstance, dir: File, javaHome: File): LaunchSpec {
        var argfileJvmOpts: List<String> = emptyList()
        fun confined(path: String): File = com.mcmobile.server.core.files.ManagedFiles(dir).checked(File(dir, path.removeSuffix("/*")))
        fun classpath(paths: List<String>): String = paths.flatMap { path ->
            val file = confined(path)
            require(file.exists()) { "缺少启动依赖：$path" }
            if (path.endsWith("/*")) {
                require(file.isDirectory) { "Classpath 通配符需指向目录：$path" }
                file.listFiles().orEmpty().filter { it.isFile && it.extension.equals("jar", true) }
                    .sortedBy { it.name }.map { confined(it.relativeTo(dir).invariantSeparatorsPath).absolutePath }
            } else listOf(file.absolutePath)
        }.joinToString(":")
        fun jarLaunch(jar: File): Triple<String, String, List<String>> {
            val safeJar = com.mcmobile.server.core.files.ManagedFiles(dir).checked(jar)
            val main = ManifestReader.readMainClass(safeJar) ?: error("无法读取 ${safeJar.name} 的 Main-Class")
            val dependencies = ManifestReader.readClassPath(safeJar).map { path ->
                val dependency = com.mcmobile.server.core.files.ManagedFiles(dir).checked(File(safeJar.parentFile, path))
                require(dependency.isFile && dependency.length() > 0L) { "缺少启动依赖：$path" }
                dependency.absolutePath
            }
            return Triple((listOf(safeJar.absolutePath) + dependencies).joinToString(":"), main, instance.programArgs)
        }
        fun argLaunch(file: File?): Triple<String, String, List<String>> {
            val parsed = LaunchArgfiles.parse(dir, file)
            argfileJvmOpts = parsed.unixJvmArgs + parsed.userJvmArgs
            val cp = classpath(parsed.classpathEntries)
            return Triple(cp, parsed.mainClass, parsed.programArgs + instance.programArgs.filter { it !in parsed.programArgs })
        }
        require(instance.minHeapMb > 0 && instance.maxHeapMb >= instance.minHeapMb) { "内存配置无效" }
        val (classpath, mainClass, args) = when {
            instance.launchMainClass != null -> Triple(classpath(instance.launchClasspath), instance.launchMainClass, instance.programArgs)
            instance.launchArgsFile != null -> argLaunch(confined(instance.launchArgsFile))
            instance.launchJar != null -> jarLaunch(confined(instance.launchJar))
            else -> when (instance.type) {
            ServerType.VANILLA, ServerType.PAPER, ServerType.FOLIA, ServerType.PURPUR -> {
                val jar = findCoreJar(dir)
                    ?: throw IllegalStateException("实例目录中没有服务器核心 jar（server.jar）")
                jarLaunch(jar)
            }
            ServerType.FABRIC -> {
                // 必须从 fabric-server-launch.jar 进入：走 server.jar 的话加载的是纯原版，
                // 服务器照常能玩但 mods/ 完全无效（安装时两个 jar 都已备好）
                val jar = File(dir, "fabric-server-launch.jar").takeIf { it.isFile }
                    ?: findCoreJar(dir)
                    ?: throw IllegalStateException("实例目录中没有服务器核心 jar（server.jar）")
                jarLaunch(jar)
            }
            ServerType.FORGE -> {
                val unixArgs = LaunchArgfiles.findUnixArgsFile(dir)
                if (unixArgs != null) {
                    argLaunch(unixArgs)
                } else {
                    val legacyJar = findLegacyForgeJar(dir, instance.mcVersion, instance.coreVersion)
                        ?: throw IllegalStateException("未找到与当前实例匹配的完整 Forge 启动文件（unix_args.txt 或 Forge 核心 JAR），请确认安装已完成")
                    jarLaunch(legacyJar)
                }
            }
            ServerType.NEOFORGE -> {
                argLaunch(null)
            }
        }
        }

        // Paper/Folia 启动时会校验 java.version 是否属于官方 GA 版本，而内置 JVM 是自编译的
        // 移动版 OpenJDK，运行时版本串形如 "25.0.5-internal"，会被判成 "non official version"
        // 直接拒绝启动。该校验针对上游 GA 构建，对随应用分发的 JVM 不适用，按官方支持的方式关掉。
        val coreJvmOpts = when (instance.type) {
            ServerType.PAPER, ServerType.FOLIA, ServerType.PURPUR -> listOf("-DPaper.IgnoreJavaVersion=true")
            else -> emptyList()
        }

        // 顺序：unix_args → 核心专用 → 实例自定义 → 堆参数（后者覆盖前者）
        val jvmOpts = buildList {
            addAll(argfileJvmOpts)
            addAll(coreJvmOpts)
            addAll(instance.extraJvmArgs)
            add("-Xms${instance.minHeapMb}M")
            add("-Xmx${instance.maxHeapMb}M")
        }

        return LaunchSpec(
            instanceId = instance.id,
            name = instance.name,
            workDir = dir.absolutePath,
            javaHome = javaHome.absolutePath,
            classpath = classpath,
            mainClass = mainClass,
            jvmOpts = jvmOpts,
            args = args,
            // 必须显式传：落到默认值会让 26.x 在 javaHome 指向 25 的情况下仍加载 21 的 libjvm，
            // HotSpot 按 libjvm 路径反推 java.home，结果整个服务器跑在 Java 21 上。
            javaMajor = instance.javaMajor,
        )
    }

    /** 低版本 Forge（1.7.10–1.16.5）的已知服务端启动主类 */
    private const val FORGE_SERVER_MAIN = "net.minecraftforge.server.ServerMain"
    private val LEGACY_FORGE_MAIN_CLASSES = setOf(
        "cpw.mods.fml.relauncher.ServerLaunchWrapper",
        "net.minecraftforge.fml.relauncher.ServerLaunchWrapper",
        FORGE_SERVER_MAIN,
    )

    internal data class LegacyForgeMetadata(
        val mcVersion: String?,
        val forgeVersion: String?,
        val forgeGroup: String?,
    )

    internal fun parseServerLaunchArgs(raw: String?): LegacyForgeMetadata? {
        if (raw.isNullOrBlank()) return null
        val tokens = runCatching { LaunchArgfiles.tokenize(raw) }.getOrNull() ?: return null
        fun argOf(flag: String): String? {
            val idx = tokens.indexOf(flag)
            return if (idx >= 0 && idx + 1 < tokens.size) tokens[idx + 1].takeIf { it.isNotBlank() } else null
        }
        val mc = argOf("--fml.mcVersion")
        val forge = argOf("--fml.forgeVersion")
        val group = argOf("--fml.forgeGroup")
        return if (mc != null || forge != null || group != null) LegacyForgeMetadata(mc, forge, group) else null
    }

    internal fun detectLegacyForgeMetadata(jar: File): LegacyForgeMetadata {
        val fromLaunchArgs = parseServerLaunchArgs(ManifestReader.readAttribute(jar, "ServerLaunchArgs"))
        if (fromLaunchArgs != null && fromLaunchArgs.mcVersion != null) return fromLaunchArgs
        val cp = ManifestReader.readClassPath(jar)
        val mcFromCp = cp.firstNotNullOfOrNull { entry ->
            Regex("(?:^|/)minecraft_server\\.(\\d+(?:\\.\\d+)+)\\.jar$", RegexOption.IGNORE_CASE)
                .find(entry)?.groupValues?.get(1)
        }
        val nameMatch = Regex("forge-(\\d+(?:\\.\\d+)+)-([0-9][0-9A-Za-z._-]*?)(?:-(?:universal|server|shim))?\\.jar$", RegexOption.IGNORE_CASE)
            .find(jar.name)
        return LegacyForgeMetadata(
            mcVersion = fromLaunchArgs?.mcVersion ?: mcFromCp ?: nameMatch?.groupValues?.get(1),
            forgeVersion = fromLaunchArgs?.forgeVersion ?: nameMatch?.groupValues?.get(2),
            forgeGroup = fromLaunchArgs?.forgeGroup,
        )
    }

    /**
     * 查找已安装完整的低版本 Forge（1.7.10–1.16.5）服务端核心 JAR。
     *
     * 安全与完整性约束：
     * 1. 读取前先经 [ManagedFiles.checked] 校验，拒绝指向实例目录外的符号链接；
     * 2. 仅接受已知低版本 Forge 启动主类（拒绝无关工具 JAR）；
     * 3. 校验 Manifest `Class-Path` 中所有依赖均在实例目录内且非空（>0 字节）；
     * 4. 对 1.13–1.16.5（`ServerMain`），额外校验安装器 processor 生成的 patched server/universal JAR；
     * 5. 按 [expectedMc] / [expectedCore] 消歧，存在版本不符或多候选冲突时返回 null。
     */
    fun findLegacyForgeJar(
        dir: File,
        expectedMc: String? = null,
        expectedCore: String? = null,
    ): File? {
        if (!dir.isDirectory) return null
        val ops = com.mcmobile.server.core.files.ManagedFiles(dir)
        val rawCandidates = dir.listFiles { f -> f.isFile && f.extension.equals("jar", ignoreCase = true) }
            .orEmpty()
            .mapNotNull { jar ->
                val safeJar = runCatching { ops.checked(jar) }.getOrNull() ?: return@mapNotNull null
                val lower = safeJar.name.lowercase()
                if (lower == "installer.jar" ||
                    lower == "server.jar" ||
                    lower.startsWith("minecraft_server") ||
                    hasInstallProfile(safeJar)
                ) return@mapNotNull null
                val main = ManifestReader.readMainClass(safeJar)?.takeIf { it.isNotBlank() } ?: return@mapNotNull null
                if (main !in LEGACY_FORGE_MAIN_CLASSES) return@mapNotNull null
                val deps = ManifestReader.readClassPath(safeJar)
                if (deps.isEmpty()) return@mapNotNull null
                val allDepsReady = deps.all { rel ->
                    runCatching {
                        val dep = ops.checked(File(safeJar.parentFile, rel))
                        dep.isFile && dep.length() > 0L
                    }.getOrDefault(false)
                }
                if (!allDepsReady) return@mapNotNull null
                val meta = detectLegacyForgeMetadata(safeJar)
                if (main == FORGE_SERVER_MAIN && !hasPatchedForgeServerArtifacts(dir, ops, meta)) {
                    return@mapNotNull null
                }
                safeJar to meta
            }

        if (rawCandidates.isEmpty()) return null
        val cleanMc = expectedMc?.trim()?.takeIf { it.isNotBlank() }
        val mcMatched = if (cleanMc != null) {
            rawCandidates.filter { (_, meta) -> meta.mcVersion == null || meta.mcVersion == cleanMc }
        } else {
            rawCandidates
        }
        if (mcMatched.isEmpty()) return null
        if (mcMatched.size == 1) return mcMatched.single().first

        val cleanCore = expectedCore?.trim()?.takeIf { it.isNotBlank() }
        if (cleanCore != null) {
            val coreMatched = mcMatched.filter { (jar, meta) ->
                meta.forgeVersion == cleanCore ||
                    meta.forgeVersion?.substringBefore('-') == cleanCore.substringBefore('-') ||
                    jar.name.contains(cleanCore, ignoreCase = true)
            }
            if (coreMatched.size == 1) return coreMatched.single().first
        }
        // 多候选无法消歧时不盲选
        return null
    }

    /** 1.13–1.16.5 ServerMain 依赖安装器 processor 在 libraries 下生成的 patched server 与 universal JAR */
    private fun hasPatchedForgeServerArtifacts(
        dir: File,
        ops: com.mcmobile.server.core.files.ManagedFiles,
        meta: LegacyForgeMetadata,
    ): Boolean {
        val groupPath = (meta.forgeGroup ?: "net.minecraftforge").replace('.', '/')
        val mc = meta.mcVersion
        val forge = meta.forgeVersion
        if (mc != null && forge != null) {
            val coord = "$mc-$forge"
            val serverJar = runCatching {
                ops.checked(File(dir, "libraries/$groupPath/forge/$coord/forge-$coord-server.jar"))
            }.getOrNull() ?: return false
            val universalJar = runCatching {
                ops.checked(File(dir, "libraries/$groupPath/forge/$coord/forge-$coord-universal.jar"))
            }.getOrNull() ?: return false
            return serverJar.isFile && serverJar.length() > 0L &&
                universalJar.isFile && universalJar.length() > 0L
        }
        val forgeLibDir = runCatching { ops.checked(File(dir, "libraries/$groupPath/forge"), true) }.getOrNull()
            ?: return false
        if (!forgeLibDir.isDirectory) return false
        return forgeLibDir.walkTopDown().any { f ->
            f.isFile && f.length() > 0L && f.name.endsWith("-server.jar", ignoreCase = true)
        }
    }

    /** 检查 Forge / NeoForge 实例目录是否已生成可启动的安装产物 */
    fun isForgeFamilyInstalled(
        dir: File,
        type: ServerType,
        mcVersion: String? = null,
        coreVersion: String? = null,
    ): Boolean = when (type) {
        ServerType.NEOFORGE -> LaunchArgfiles.findUnixArgsFile(dir) != null
        ServerType.FORGE -> LaunchArgfiles.findUnixArgsFile(dir) != null ||
            findLegacyForgeJar(dir, mcVersion, coreVersion) != null
        else -> true
    }

    private fun hasInstallProfile(jar: File): Boolean = runCatching {
        java.util.zip.ZipFile(jar).use { it.getEntry("install_profile.json") != null }
    }.getOrDefault(false)

    /** 核心文件查找：约定名 server.jar，或目录里唯一的大 jar */
    fun findCoreJar(dir: File): File? {
        val preferred = File(dir, "server.jar")
        if (preferred.exists()) return preferred
        return dir.listFiles { f -> f.isFile && f.name.endsWith(".jar") }
            ?.filter { it.name !in setOf("cache/magma.log") }
            ?.maxByOrNull { it.length() }
    }
}
