package com.mcmobile.server.core.launch

import com.mcmobile.server.data.ServerInstance
import com.mcmobile.server.data.ServerType
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File
import java.util.jar.JarOutputStream
import java.util.zip.ZipEntry

class LaunchSpecBuilderTest {

    @get:Rule
    val tmp = TemporaryFolder()

    private fun jarWith(dir: File, name: String, mainClass: String) {
        JarOutputStream(File(dir, name).outputStream()).use { jos ->
            jos.putNextEntry(ZipEntry("META-INF/MANIFEST.MF"))
            jos.write("Manifest-Version: 1.0\r\nMain-Class: $mainClass\r\n\r\n".toByteArray())
            jos.closeEntry()
        }
    }

    private fun serverJar(dir: File, mainClass: String) = jarWith(dir, "server.jar", mainClass)

    private fun instance(type: ServerType, mcVersion: String, javaMajor: Int) = ServerInstance(
        id = "test",
        name = "test",
        type = type,
        mcVersion = mcVersion,
        dirName = "test",
        javaMajor = javaMajor,
        createdMs = 0L,
    )

    private fun build(type: ServerType, mcVersion: String, javaMajor: Int): LaunchSpec? {
        val dir = tmp.newFolder()
        serverJar(dir, "io.papermc.paperclip.Main")
        val home = File(tmp.root, "jre/arm64-v8a/$javaMajor").apply { mkdirs() }
        return LaunchSpecBuilder.build(instance(type, mcVersion, javaMajor), dir, home).spec
    }

    @Test
    fun javaMajorReachesLaunchSpec() {
        // 落到 LaunchSpec 的默认值 21 会让 26.x 在 javaHome 指向 25 时仍加载 21 的 libjvm
        val spec = build(ServerType.PAPER, "26.2", 25)
        assertNotNull(spec)
        assertEquals(25, spec!!.javaMajor)
        assertEquals("25", File(spec.javaHome).name)
    }

    @Test
    fun java21InstanceKeepsItsRuntime() {
        val spec = build(ServerType.PAPER, "1.21.1", 21)
        assertEquals(21, spec!!.javaMajor)
        assertEquals("21", File(spec.javaHome).name)
    }

    @Test
    fun foliaUsesTheSameJarLaunchPathAsPaper() {
        val spec = build(ServerType.FOLIA, "26.2", 25)
        assertNotNull(spec)
        assertEquals("io.papermc.paperclip.Main", spec!!.mainClass)
        assertEquals(listOf("nogui"), spec.args)
        assertEquals(25, spec.javaMajor)
    }

    @Test
    fun paperAndFoliaDisableTheOfficialJavaVersionCheck() {
        // 内置 JVM 的 java.version 是 "25.0.5-internal"，不关掉这个校验服务器会直接退出
        assertTrue(build(ServerType.PAPER, "26.2", 25)!!.jvmOpts.contains("-DPaper.IgnoreJavaVersion=true"))
        assertTrue(build(ServerType.FOLIA, "26.2", 25)!!.jvmOpts.contains("-DPaper.IgnoreJavaVersion=true"))
        assertTrue(build(ServerType.PURPUR, "1.21.4", 21)!!.jvmOpts.contains("-DPaper.IgnoreJavaVersion=true"))
        // 其余核心不该带这个 Paper 专有属性
        assertFalse(build(ServerType.VANILLA, "1.21.1", 21)!!.jvmOpts.contains("-DPaper.IgnoreJavaVersion=true"))
        assertFalse(build(ServerType.FABRIC, "1.21.1", 21)!!.jvmOpts.contains("-DPaper.IgnoreJavaVersion=true"))
    }

    @Test
    fun purpurUsesJarLaunchPath() {
        val spec = build(ServerType.PURPUR, "1.21.4", 21)
        assertNotNull(spec)
        assertEquals("io.papermc.paperclip.Main", spec!!.mainClass)
        assertEquals(listOf("nogui"), spec.args)
        assertEquals(21, spec.javaMajor)
    }

    @Test
    fun instanceJvmArgsCanOverrideCoreDefaults() {
        // 实例自定义参数排在核心默认值之后，所以玩家仍可自行关回该属性
        val dir = tmp.newFolder()
        serverJar(dir, "io.papermc.paperclip.Main")
        val home = File(tmp.root, "jre/arm64-v8a/25").apply { mkdirs() }
        val inst = instance(ServerType.PAPER, "26.2", 25)
            .copy(extraJvmArgs = listOf("-DPaper.IgnoreJavaVersion=false"))
        val opts = LaunchSpecBuilder.build(inst, dir, home).spec!!.jvmOpts
        assertTrue(opts.indexOf("-DPaper.IgnoreJavaVersion=false") > opts.indexOf("-DPaper.IgnoreJavaVersion=true"))
    }

    @Test
    fun missingCoreJarReportsError() {
        val dir = tmp.newFolder()
        val home = File(tmp.root, "jre/arm64-v8a/21").apply { mkdirs() }
        val result = LaunchSpecBuilder.build(instance(ServerType.PAPER, "1.21.1", 21), dir, home)
        assertEquals(null, result.spec)
        assertNotNull(result.error)
    }

    @Test
    fun fabricLaunchesThroughServerLauncherNotVanilla() {
        // 安装时 server.jar 与 fabric-server-launch.jar 都在目录里；
        // 走 server.jar 起来的是纯原版：能玩、不报错，但 mods 完全无效
        val dir = tmp.newFolder()
        jarWith(
            dir, "fabric-server-launch.jar",
            "net.fabricmc.loader.impl.launch.server.FabricServerLauncher",
        )
        serverJar(dir, "net.minecraft.bundler.Main")
        val home = File(tmp.root, "jre/arm64-v8a/21").apply { mkdirs() }
        val spec = LaunchSpecBuilder.build(instance(ServerType.FABRIC, "1.21.1", 21), dir, home).spec
        assertNotNull(spec)
        assertEquals("net.fabricmc.loader.impl.launch.server.FabricServerLauncher", spec!!.mainClass)
        assertTrue(spec.classpath.endsWith("fabric-server-launch.jar"))
    }

    @Test
    fun fabricFallsBackToServerJarWhenLauncherMissing() {
        // 老实例/手动导入只有 server.jar 时仍可启动（vanilla 模式），不能直接报错
        val dir = tmp.newFolder()
        serverJar(dir, "net.minecraft.bundler.Main")
        val home = File(tmp.root, "jre/arm64-v8a/21").apply { mkdirs() }
        val spec = LaunchSpecBuilder.build(instance(ServerType.FABRIC, "1.21.1", 21), dir, home).spec
        assertNotNull(spec)
        assertEquals("net.minecraft.bundler.Main", spec!!.mainClass)
    }

    @Test fun forgeShimArgfileBuildsJniLaunchWithManifestClasspath() {
        val dir = tmp.newFolder("forge")
        val jar = File(dir, "forge-1.21.11-61.2.0-shim.jar")
        JarOutputStream(jar.outputStream()).use { out ->
            out.putNextEntry(ZipEntry("META-INF/MANIFEST.MF"))
            out.write(("Manifest-Version: 1.0\r\nMain-Class: net.minecraftforge.bootstrap.shim.Main\r\n" +
                "Class-Path: libraries/bootstrap.jar\r\n\r\n").toByteArray())
            out.closeEntry()
        }
        File(dir, "libraries/bootstrap.jar").apply { parentFile.mkdirs(); writeText("fixture") }
        val argfile = File(dir, "libraries/net/minecraftforge/forge/1.21.11-61.2.0/unix_args.txt").apply {
            parentFile.mkdirs()
            writeText("-Djava.net.preferIPv6Addresses=system -jar ${jar.name} --safeMode")
        }
        File(dir, "user_jvm_args.txt").writeText("-Dcustom=true")
        val home = File(tmp.root, "java21")
        for (selectedFile in listOf(null, argfile.relativeTo(dir).invariantSeparatorsPath)) {
            val result = LaunchSpecBuilder.build(instance(ServerType.FORGE, "1.21.11", 21).copy(launchArgsFile = selectedFile), dir, home)
            assertEquals(null, result.error)
            val spec = result.spec!!
            assertEquals("net.minecraftforge.bootstrap.shim.Main", spec.mainClass)
            assertEquals(listOf(jar.absolutePath, File(dir, "libraries/bootstrap.jar").absolutePath).joinToString(":"), spec.classpath)
            assertFalse(spec.jvmOpts.contains("-jar"))
            assertTrue(spec.jvmOpts.contains("-Djava.net.preferIPv6Addresses=system"))
            assertTrue(spec.jvmOpts.contains("-Dcustom=true"))
            assertEquals(listOf("--safeMode", "nogui"), spec.args)
        }
    }

    private fun jarWithClassPath(
        dir: File,
        name: String,
        mainClass: String,
        classPath: String,
        installer: Boolean = false,
        extraManifest: String = "",
    ): File {
        val f = File(dir, name).apply { parentFile?.mkdirs() }
        JarOutputStream(f.outputStream()).use { out ->
            out.putNextEntry(ZipEntry("META-INF/MANIFEST.MF"))
            out.write(("Manifest-Version: 1.0\r\nMain-Class: $mainClass\r\nClass-Path: $classPath\r\n$extraManifest\r\n").toByteArray())
            out.closeEntry()
            if (installer) {
                out.putNextEntry(ZipEntry("install_profile.json"))
                out.write("{}".toByteArray())
                out.closeEntry()
            }
        }
        return f
    }

    @Test
    fun legacyForge1710And1165_installVerificationAndLaunchFallbackWork() {
        // 1.7.10：同时存在 installer.jar、无关 forge-tools.jar、minecraft_server.1.7.10.jar 与 forge universal jar
        val dir17 = tmp.newFolder("forge-1710")
        jarWithClassPath(dir17, "installer.jar", "net.minecraftforge.installer.SimpleInstaller", "x.jar", installer = true)
        File(dir17, "tool-dep.jar").writeText("fixture")
        jarWithClassPath(dir17, "forge-tools.jar", "com.example.ToolsMain", "tool-dep.jar")
        jarWith(dir17, "minecraft_server.1.7.10.jar", "net.minecraft.server.MinecraftServer")
        val universal = jarWithClassPath(
            dir17,
            "forge-1.7.10-10.13.4.1614-1.7.10-universal.jar",
            "cpw.mods.fml.relauncher.ServerLaunchWrapper",
            "libraries/net/minecraft/launchwrapper/1.12/launchwrapper-1.12.jar minecraft_server.1.7.10.jar",
        )
        // 无关 forge-tools.jar 和依赖缺失 / 零字节依赖绝不能误判为已安装
        assertFalse(LaunchSpecBuilder.isForgeFamilyInstalled(dir17, ServerType.FORGE, "1.7.10", "10.13.4.1614"))
        val lw = File(dir17, "libraries/net/minecraft/launchwrapper/1.12/launchwrapper-1.12.jar").apply {
            parentFile?.mkdirs(); writeText("")
        }
        assertFalse(LaunchSpecBuilder.isForgeFamilyInstalled(dir17, ServerType.FORGE, "1.7.10", "10.13.4.1614"))
        lw.writeText("fixture")

        assertTrue(LaunchSpecBuilder.isForgeFamilyInstalled(dir17, ServerType.FORGE, "1.7.10", "10.13.4.1614"))
        // 实例声明为不匹配的 MC 版本时绝不误用 1.7.10 JAR
        assertFalse(LaunchSpecBuilder.isForgeFamilyInstalled(dir17, ServerType.FORGE, "1.12.2", "14.23.5.2859"))
        assertFalse(LaunchSpecBuilder.isForgeFamilyInstalled(dir17, ServerType.NEOFORGE, "1.7.10", "10.13.4.1614"))
        val home8 = File(tmp.root, "jre/arm64-v8a/8").apply { mkdirs() }
        val built17 = LaunchSpecBuilder.build(instance(ServerType.FORGE, "1.7.10", 8).copy(coreVersion = "10.13.4.1614"), dir17, home8)
        assertEquals(null, built17.error)
        val spec17 = built17.spec!!
        assertEquals("cpw.mods.fml.relauncher.ServerLaunchWrapper", spec17.mainClass)
        assertEquals(8, spec17.javaMajor)
        assertEquals(
            listOf(universal.absolutePath, lw.absolutePath, File(dir17, "minecraft_server.1.7.10.jar").absolutePath).joinToString(":"),
            spec17.classpath,
        )
        assertEquals(listOf("nogui"), spec17.args)

        // 1.16.5：ServerMain 形态，缺 processor 生成的 patched server / universal jar 时不能算已安装
        val dir16 = tmp.newFolder("forge-1165")
        val extra = File(dir16, "libraries/net/minecraft/server/1.16.5/server-1.16.5-extra.jar").apply {
            parentFile?.mkdirs(); writeText("fixture")
        }
        val jar16 = jarWithClassPath(
            dir16,
            "forge-1.16.5-36.2.34.jar",
            "net.minecraftforge.server.ServerMain",
            "libraries/net/minecraft/server/1.16.5/server-1.16.5-extra.jar",
            extraManifest = "ServerLaunchArgs: --gameDir . --launchTarget fmlserver --fml.forgeVersion 36.2.34 --fml.mcVersion 1.16.5 --fml.forgeGroup net.minecraftforge\r\n",
        )
        assertFalse(LaunchSpecBuilder.isForgeFamilyInstalled(dir16, ServerType.FORGE, "1.16.5", "36.2.34"))
        File(dir16, "libraries/net/minecraftforge/forge/1.16.5-36.2.34/forge-1.16.5-36.2.34-universal.jar").apply {
            parentFile?.mkdirs(); writeText("fixture")
        }
        assertFalse(LaunchSpecBuilder.isForgeFamilyInstalled(dir16, ServerType.FORGE, "1.16.5", "36.2.34"))
        File(dir16, "libraries/net/minecraftforge/forge/1.16.5-36.2.34/forge-1.16.5-36.2.34-server.jar").apply {
            parentFile?.mkdirs(); writeText("fixture")
        }
        assertTrue(LaunchSpecBuilder.isForgeFamilyInstalled(dir16, ServerType.FORGE, "1.16.5", "36.2.34"))
        val built16 = LaunchSpecBuilder.build(instance(ServerType.FORGE, "1.16.5", 8).copy(coreVersion = "36.2.34"), dir16, home8)
        assertEquals(null, built16.error)
        assertEquals("net.minecraftforge.server.ServerMain", built16.spec!!.mainClass)
        assertEquals(listOf(jar16.absolutePath, extra.absolutePath).joinToString(":"), built16.spec!!.classpath)
    }
}
