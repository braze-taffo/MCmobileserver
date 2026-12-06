package com.mcmobile.server.core.jre

import kotlinx.coroutines.CancellationException
import java.io.File
import java.io.IOException
import java.io.InputStream
import java.util.zip.ZipEntry
import java.util.zip.ZipFile

/**
 * 读取打包在 APK 中的内嵌运行时压缩包（`assets/jre/<abi>/<major>.zip`）。
 *
 * 优先通过 Java [ZipFile] 直接从 APK（含 split APK）读取，避开 Android 原生 `AssetManager`
 * 的 `StreamingZipInflater` 在读取大体积压缩资产时偶尔抛出空消息 `IOException` 的问题；
 * 若直读找不到或失败，再回退到 `AssetManager.open`，并在全部失败时保留具体错误与字节计数。
 */
internal object BundledJreArchive {
    private const val COPY_BUFFER_BYTES = 64 * 1024

    fun copyTo(
        apkPaths: List<String>,
        assetPath: String,
        destination: File,
        openAssetFallback: () -> InputStream,
    ) {
        val entryName = "assets/$assetPath"
        var apkFailure: Throwable? = null
        var apkDiagnostic: String? = null

        for (path in apkPaths.distinct()) {
            if (path.isBlank()) continue
            val apkFile = File(path)
            if (!apkFile.isFile) continue
            var entryMeta = "apk=${apkFile.name} (${apkFile.length()}B)"
            var copied = 0L
            try {
                ZipFile(apkFile).use { zf ->
                    val entry = zf.getEntry(entryName) ?: return@use
                    val method = if (entry.method == ZipEntry.STORED) "STORED" else "DEFLATED"
                    entryMeta = "apk=${apkFile.name} (${apkFile.length()}B), entry=$entryName ($method, expected=${entry.size}B)"
                    destination.parentFile?.mkdirs()
                    zf.getInputStream(entry).use { input ->
                        destination.outputStream().use { output ->
                            copied = copyCounting(input, output)
                        }
                    }
                    if (entry.size >= 0 && copied != entry.size) {
                        throw IOException("读取字节数不完整：实际 $copied 字节，预期 ${entry.size} 字节")
                    }
                    if (copied <= 0L) {
                        throw IOException("读取到空压缩包（0 字节）")
                    }
                    return
                }
            } catch (cancelled: CancellationException) {
                destination.delete()
                throw cancelled
            } catch (t: Throwable) {
                destination.delete()
                apkFailure = t
                apkDiagnostic = "$entryMeta, read=${copied}B"
            }
        }

        try {
            destination.parentFile?.mkdirs()
            val copied = openAssetFallback().use { input ->
                destination.outputStream().use { output -> copyCounting(input, output) }
            }
            if (copied <= 0L) {
                throw IOException("AssetManager 返回空数据（$assetPath）")
            }
        } catch (cancelled: CancellationException) {
            destination.delete()
            throw cancelled
        } catch (assetError: Throwable) {
            destination.delete()
            val primary = apkFailure
            if (primary != null) {
                val primaryDetail = describeCause(primary)
                val fallbackDetail = describeCause(assetError)
                val summary = "APK 直读失败（$primaryDetail；$apkDiagnostic），AssetManager 回退亦失败（$fallbackDetail）；安装包可能下载不完整或经第三方重签损坏，请重新下载官方安装包"
                throw IOException(summary, primary).apply { addSuppressed(assetError) }
            }
            if (assetError.message.isNullOrBlank()) {
                throw IOException(
                    "AssetManager 读取 $assetPath 失败（${assetError.javaClass.name} 未提供详情）；安装包可能不完整或已损坏",
                    assetError,
                )
            }
            throw assetError
        }
    }

    private fun copyCounting(input: InputStream, output: java.io.OutputStream): Long {
        val buffer = ByteArray(COPY_BUFFER_BYTES)
        var total = 0L
        while (true) {
            val read = input.read(buffer)
            if (read < 0) break
            output.write(buffer, 0, read)
            total += read
        }
        return total
    }

    private fun describeCause(t: Throwable): String {
        val msg = t.message?.takeIf { it.isNotBlank() }
        return if (msg != null) "${t.javaClass.simpleName}: $msg" else "${t.javaClass.simpleName}（无详情）"
    }
}
