package com.potatube.app

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.ArrowBack
import androidx.compose.material.icons.rounded.Check
import androidx.compose.material.icons.rounded.PersonAdd
import androidx.compose.material.icons.rounded.Share
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import coil3.compose.AsyncImage
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.schabi.newpipe.extractor.ServiceList
import org.schabi.newpipe.extractor.channel.ChannelInfo
import org.schabi.newpipe.extractor.channel.tabs.ChannelTabs

@Composable
fun ChannelScreen(url: String, onOpen: (String) -> Unit) {
    val ctx = LocalContext.current
    var info by remember(url) { mutableStateOf<ChannelInfo?>(null) }
    var failed by remember(url) { mutableStateOf(false) }
    var tab by remember(url) { mutableIntStateOf(0) }
    var videos by remember(url) { mutableStateOf<List<Video>?>(null) }
    val tabs = listOf("Beranda" to ChannelTabs.VIDEOS, "Video" to ChannelTabs.VIDEOS, "Shorts" to ChannelTabs.SHORTS, "Live" to ChannelTabs.LIVESTREAMS, "Playlist" to ChannelTabs.PLAYLISTS)
    var playlist by remember(url) { mutableStateOf<Video?>(null) }
    BackHandler { if (playlist != null) playlist = null else channelPage = null }
    LaunchedEffect(url) {
        info = runCatching { withContext(Dispatchers.IO) { ChannelInfo.getInfo(ServiceList.YouTube, url) } }.getOrNull()
        failed = info == null
    }
    LaunchedEffect(url, tabs[tab].second, playlist) {
        videos = null
        val list = playlist
        videos = runCatching {
            if (tabs[tab].first != "Playlist") Yt.channel(url, tabs[tab].second)
            else if (list == null) Yt.playlists(url) else Yt.playlist(list.url)
        }.getOrDefault(emptyList())
    }
    Surface(Modifier.fillMaxSize(), color = MaterialTheme.colorScheme.background) {
        Column(Modifier.statusBarsPadding().navigationBarsPadding()) {
            Row(Modifier.padding(8.dp), verticalAlignment = Alignment.CenterVertically) {
                LiquidIconButton({ channelPage = null }) { Icon(Icons.Rounded.ArrowBack, "Kembali") }
                Text(info?.name.orEmpty(), Modifier.weight(1f).padding(horizontal = 12.dp), fontWeight = FontWeight.Bold, maxLines = 1)
                LiquidIconButton({ share(ctx, url) }) { Icon(Icons.Rounded.Share, "Bagikan") }
            }
            val c = info
            if (c == null) {
                if (failed) Notice("Profil channel gagal dimuat") else Loading()
                return@Column
            }
            LazyColumn {
                item {
                    Column(Modifier.fillMaxWidth(), horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.spacedBy(10.dp)) {
                        c.banners.best()?.let { AsyncImage(it, null, Modifier.fillMaxWidth().aspectRatio(4f), contentScale = ContentScale.Crop) }
                        AsyncImage(c.avatars.best(), null, Modifier.padding(top = 8.dp).size(72.dp).clip(CircleShape))
                        Text(c.name, fontWeight = FontWeight.Bold)
                        if (c.subscriberCount >= 0) Text("${compact(c.subscriberCount)} subscriber", style = MaterialTheme.typography.bodySmall)
                        Text(c.description.orEmpty(), Modifier.padding(horizontal = 24.dp), maxLines = 1, overflow = TextOverflow.Ellipsis, style = MaterialTheme.typography.bodySmall)
                        val me = Video(url, c.name, c.name, url, c.avatars.best())
                        SocialButton("subs", me, Icons.Rounded.PersonAdd, Icons.Rounded.Check, if (Cloud.has("subs", url)) "Disubscribe" else "Subscribe", modifier = Modifier.fillMaxWidth().padding(horizontal = 16.dp))
                        Row(Modifier.horizontalScroll(rememberScrollState()).padding(horizontal = 12.dp, vertical = 8.dp), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                            tabs.forEachIndexed { i, t -> Glass({ tab = i; playlist = null }, active = tab == i) { Text(t.first) } }
                        }
                    }
                }
                val list = videos
                if (list == null) item { Loading() }
                else if (list.isEmpty()) item { Notice("Belum ada video") }
                else {
                    if (tab == 0) item {
                        Text("Untuk Anda", Modifier.padding(16.dp), fontWeight = FontWeight.Bold)
                        LazyRow(horizontalArrangement = Arrangement.spacedBy(12.dp), contentPadding = PaddingValues(horizontal = 12.dp)) {
                            items(list.take(4)) { v -> Box(Modifier.width(300.dp)) { VideoCard(v) { onOpen(v.url) } } }
                        }
                        Text("Video", Modifier.padding(16.dp), fontWeight = FontWeight.Bold)
                    }
                    items(if (tab == 0) list.drop(4) else list) { v ->
                        Row(Modifier.fillMaxWidth().clickable { if (tabs[tab].first == "Playlist" && playlist == null) playlist = v else onOpen(v.url) }.padding(12.dp, 6.dp), horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                            Box(Modifier.width(160.dp).aspectRatio(16f / 9f).clip(RoundedCornerShape(10.dp)).glassSheen(10.dp, 0f)) {
                                AsyncImage(v.thumb, null, Modifier.fillMaxSize(), contentScale = ContentScale.Crop)
                                if (v.duration > 0) Text(clock(v.duration), Modifier.align(Alignment.BottomEnd).padding(4.dp).background(androidx.compose.ui.graphics.Color.Black.copy(alpha = 0.6f)).padding(horizontal = 4.dp), color = androidx.compose.ui.graphics.Color.White, style = MaterialTheme.typography.labelSmall)
                            }
                            Text(v.title, maxLines = 3, overflow = TextOverflow.Ellipsis)
                        }
                    }
                }
            }
        }
    }
}

private fun compact(n: Long) = when {
    n >= 1_000_000 -> "%.2f jt".format(n / 1e6)
    n >= 1_000 -> "%.1f rb".format(n / 1e3)
    else -> "$n"
}
