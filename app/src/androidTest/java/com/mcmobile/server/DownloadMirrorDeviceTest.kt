package com.mcmobile.server

import androidx.test.platform.app.InstrumentationRegistry
import com.mcmobile.server.core.net.MirrorDownloads
import com.mcmobile.server.data.api.CoreApi
import okhttp3.Request
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assume.assumeTrue
import org.junit.Test

class DownloadMirrorDeviceTest {
    @Test fun androidTrustsTheMirrorAndUsesItsCache() {
        assumeTrue(InstrumentationRegistry.getArguments().getString("mirrorLive") == "true")
        val request = Request.Builder()
            .url("https://piston-meta.mojang.com/mc/game/version_manifest_v2.json")
            .build()

        repeat(2) { attempt ->
            MirrorDownloads.read(CoreApi.http, request) { response ->
                assertEquals("114.66.37.16", response.request.url.host)
                assertEquals(200, response.code)
                if (attempt == 1) assertEquals("HIT", response.header("X-Mirror-Cache"))
                assertNotNull(CoreApi.json.parseToJsonElement(response.body!!.string()))
            }
        }
    }
}
