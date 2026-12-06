package com.mcmobile.server.ui.manage

import android.content.Context
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.Extension
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import coil.ImageLoader
import coil.compose.AsyncImage
import com.mcmobile.server.core.net.MirrorDownloads
import okhttp3.HttpUrl
import okhttp3.Interceptor
import okhttp3.OkHttpClient
import okhttp3.Response
import java.io.IOException
import java.util.concurrent.TimeUnit

/**
 * 图标来自 cdn.modrinth.com，与模组 JAR 一样先走加速镜像，镜像不可用再直连。
 * 镜像证书只对 114.66.37.16 做了信任锚（network_security_config），所以必须复用 [MirrorDownloads.mirrorUrl]。
 */
private object MirrorInterceptor : Interceptor {
    override fun intercept(chain: Interceptor.Chain): Response {
        val request = chain.request()
        val mirror = MirrorDownloads.mirrorUrl(request.url, request.method) ?: return chain.proceed(request)
        val mirrored = request.newBuilder().url(mirror).header("User-Agent", MirrorDownloads.USER_AGENT).build()
        val response = try {
            chain.proceed(mirrored)
        } catch (_: IOException) {
            return chain.proceed(request)
        }
        if (response.isSuccessful) return response
        response.close()
        return chain.proceed(request)
    }
}

/**
 * 镜像不代理的主机（imgur、shields 等）国内多半连不上：连接 3 秒、读取 5 秒就放弃，
 * 好让正文图片尽快换成可点的兜底链接。镜像能代理的主机（cdn.modrinth.com 等）保持默认超时。
 */
internal fun imageTimeouts(url: HttpUrl): Pair<Int, Int>? =
    if (MirrorDownloads.mirrorUrl(url, "GET") == null) 3_000 to 5_000 else null

/** 必须在 [MirrorInterceptor] 之前：它按原始主机判断，镜像重写后的地址不算 */
internal object SlowHostInterceptor : Interceptor {
    override fun intercept(chain: Interceptor.Chain): Response {
        val request = chain.request()
        val timeouts = imageTimeouts(request.url) ?: return chain.proceed(request)
        return chain.withConnectTimeout(timeouts.first, TimeUnit.MILLISECONDS)
            .withReadTimeout(timeouts.second, TimeUnit.MILLISECONDS)
            .proceed(request)
    }
}

object AddonIcons {
    @Volatile
    private var instance: ImageLoader? = null

    fun loader(context: Context): ImageLoader = instance ?: synchronized(this) {
        instance ?: ImageLoader.Builder(context.applicationContext)
            .okHttpClient(
                OkHttpClient.Builder()
                    .addInterceptor(SlowHostInterceptor)
                    .addInterceptor(MirrorInterceptor)
                    .build()
            )
            .crossfade(true)
            .build()
            .also { instance = it }
    }
}

/** 模组图标；没有图标时显示占位方块，不留空洞 */
@Composable
fun AddonIcon(url: String?, modifier: Modifier = Modifier, size: Dp = 56.dp) {
    val shape = RoundedCornerShape(8.dp)
    val base = modifier.size(size).clip(shape).background(MaterialTheme.colorScheme.surfaceVariant)
    val webUrl = addonWebUrl(url)
    if (webUrl == null) {
        Box(base, contentAlignment = Alignment.Center) {
            Icon(Icons.Outlined.Extension, contentDescription = null, tint = MaterialTheme.colorScheme.onSurfaceVariant)
        }
        return
    }
    AsyncImage(
        model = webUrl,
        contentDescription = null,
        imageLoader = AddonIcons.loader(LocalContext.current),
        modifier = base,
        contentScale = ContentScale.Crop,
    )
}
