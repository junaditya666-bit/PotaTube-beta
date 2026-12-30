package com.potatube.app

import androidx.compose.runtime.getValue
import androidx.compose.runtime.setValue
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.text.Html
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.*
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.media3.database.StandaloneDatabaseProvider
import androidx.media3.datasource.DataSpec
import androidx.media3.datasource.DefaultDataSource
import androidx.media3.datasource.DefaultHttpDataSource
import androidx.media3.datasource.cache.CacheDataSource
import androidx.media3.datasource.cache.CacheWriter
import androidx.media3.datasource.cache.LeastRecentlyUsedCacheEvictor
import androidx.media3.datasource.cache.SimpleCache
import androidx.media3.exoplayer.upstream.DefaultBandwidthMeter
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.schabi.newpipe.extractor.stream.StreamInfo
import java.io.File
import java.util.concurrent.Executors
import androidx.media3.datasource.HttpDataSource
import androidx.media3.datasource.cronet.CronetDataSource
import androidx.media3.datasource.cronet.CronetUtil

/** Batas resolusi; 0 = Auto, mengikuti perkiraan kecepatan internet. */
fun capFor(ctx: Context, quality: Int): Int {
    if (quality > 0) return quality
    val bps = DefaultBandwidthMeter.getSingletonInstance(ctx).bitrateEstimate
    return when {
        bps > 6_000_000 -> 1080
        bps > 3_000_000 -> 720
        bps > 1_500_000 -> 480
        bps > 700_000 -> 360
        else -> 240
    }
}

/** Cronet (HTTP/3 + QUIC, mesin jaringan Chrome/YouTube); HTTP biasa bila belum tersedia. */
object Net {
    private var cronet: HttpDataSource.Factory? = null

    @Synchronized
    fun http(ctx: Context): HttpDataSource.Factory {
        cronet?.let { return it }
        val engine = runCatching { CronetUtil.buildCronetEngine(ctx.applicationContext) }.getOrNull()
            ?: return DefaultHttpDataSource.Factory().setUserAgent(UA).setAllowCrossProtocolRedirects(true)
        val factory = CronetDataSource.Factory(engine, Executors.newFixedThreadPool(4))
            .setDefaultRequestProperties(mapOf("User-Agent" to UA))
        cronet = factory
        return factory
    }
}

object MediaCache {
    private var cache: SimpleCache? = null

    @Synchronized
    fun factory(ctx: Context): CacheDataSource.Factory {
        val app = ctx.applicationContext
        val store = cache ?: SimpleCache(
            File(app.cacheDir, "media"), LeastRecentlyUsedCacheEvictor(200L * 1024 * 1024), StandaloneDatabaseProvider(app),
        ).also { cache = it }
        return CacheDataSource.Factory().setCache(store)
            .setUpstreamDataSourceFactory(DefaultDataSource.Factory(app, Net.http(app)))
            .setFlags(CacheDataSource.FLAG_IGNORE_CACHE_ON_ERROR)
    }
}

/** Unduh awal video (sekitar 1 MB per trek) ke cache. */
suspend fun prebuffer(ctx: Context, info: StreamInfo, cap: Int) = withContext(Dispatchers.IO) {
    val q = info.qualities().pick(cap) ?: return@withContext
    listOfNotNull(q.stream.content, if (q.needsAudio) info.bestAudio()?.content else null).forEach {
        val spec = DataSpec.Builder().setUri(it).setLength(1_000_000).build()
        CacheWriter(MediaCache.factory(ctx).createDataSource(), spec, null, null).cache()
    }
}

var channelPage by androidx.compose.runtime.mutableStateOf<String?>(null)

fun openChannel(ctx: Context, url: String) {
    channelPage = url
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun DescriptionSheet(info: StreamInfo, onDismiss: () -> Unit) {
    ModalBottomSheet(onDismiss) {
        Column(Modifier.verticalScroll(rememberScrollState()).padding(20.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            Text(info.name, fontWeight = FontWeight.Bold)
            Text("${info.viewCount.coerceAtLeast(0)} x ditonton • ${info.likeCount.coerceAtLeast(0)} suka • ${info.textualUploadDate.orEmpty()}")
            Text(Html.fromHtml(info.description?.content.orEmpty(), Html.FROM_HTML_MODE_COMPACT).toString())
        }
    }
}
