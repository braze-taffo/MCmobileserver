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
            val main = ManifestReader.readMainClass(jar) ?: error("无法读取 ${jar.name} 的 Main-Class")
            val dependencies = ManifestReader.readClassPath(jar).map { path ->
                val dependency = com.mcmobile.server.core.files.ManagedFiles(dir).checked(File(jar.parentFile, path))
                require(dependency.exists()) { "缺少启动依赖：$path" }
                dependency.absolutePath
            }
            return Triple((listOf(jar.absolutePath) + dependencies).joinToString(":"), main, instance.programArgs)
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
            ServerType.FORGE, ServerType.NEOFORGE -> {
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

    /** 核心文件查找：约定名 server.jar，或目录里唯一的大 jar */
    fun findCoreJar(dir: File): File? {
        val preferred = File(dir, "server.jar")
        if (preferred.exists()) return preferred
        return dir.listFiles { f -> f.isFile && f.name.endsWith(".jar") }
            ?.filter { it.name !in setOf("cache/magma.log") }
            ?.maxByOrNull { it.length() }
    }
}
