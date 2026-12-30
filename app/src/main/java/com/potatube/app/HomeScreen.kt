package com.potatube.app

import androidx.compose.material3.pulltorefresh.PullToRefreshBox
import coil3.compose.AsyncImage
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.draw.shadow
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.tween
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.lerp
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.layout.positionInRoot
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.IntOffset
import kotlinx.coroutines.launch
import kotlin.math.PI
import kotlin.math.roundToInt
import kotlin.math.sin
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Search
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import kotlinx.coroutines.CancellationException

// Di luar composable agar daftar tidak diacak ulang tiap pindah tab
private val feedCache = mutableStateMapOf<String, List<Video>>()
private var feedRound by mutableIntStateOf(0)

private var homeShorts by mutableStateOf(emptyList<Video>())

@Composable
private fun ShortsGrid(shorts: List<Video>) {
    Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
        shorts.chunked(2).forEach { pair ->
            Row(horizontalArrangement = Arrangement.spacedBy(4.dp)) {
                pair.forEach { short ->
                    Box(
                        Modifier.weight(1f).aspectRatio(2f / 3f).glassShadow(18.dp).clip(SubShape).glassSheen(18.dp, 0f).clickable { openShort(short) },
                    ) {
                        AsyncImage(short.thumb, null, Modifier.fillMaxSize(), contentScale = ContentScale.Crop)
                        Text(
                            short.title,
                            Modifier.align(Alignment.BottomStart).fillMaxWidth()
                                .background(Brush.verticalGradient(listOf(Color.Transparent, Color.Black.copy(alpha = 0.8f))))
                                .padding(10.dp),
                            color = Color.White, fontSize = 14.sp, fontWeight = FontWeight.SemiBold, maxLines = 2,
                        )
                    }
                }
            }
        }
    }
}

fun refreshFeed() { feedCache.clear(); feedRound++ }

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun HomeScreen(onChat: () -> Unit, open: (String) -> Unit) {
    var text by rememberSaveable { mutableStateOf("") }
    var query by rememberSaveable { mutableStateOf("") }
    var error by remember { mutableStateOf<String?>(null) }
    var attempt by remember { mutableIntStateOf(0) }
    val subs = Cloud.library["subs"].orEmpty().map { it.url }
    val liked = Cloud.liked
    val key = "$query|$feedRound|${subs.size}|${liked.isEmpty()}"
    val videos = feedCache[key]
    val list = rememberLazyListState()
    val scope = rememberCoroutineScope()
    val away by remember { derivedStateOf { list.canScrollBackward } }
    val melt by animateFloatAsState(if (away) 1f else 0f, tween(550), label = "melt")
    var root by remember { mutableStateOf(Offset.Zero) }
    var from by remember { mutableStateOf(Offset.Zero) }
    var to by remember { mutableStateOf(Offset.Zero) }

    var pulling by remember { mutableStateOf(false) }
    LaunchedEffect(videos, error) { if (videos != null || error != null) pulling = false }

    LaunchedEffect(key, attempt) {
        if (feedCache[key] != null) return@LaunchedEffect
        error = null
        try {
            feedCache[key] = if (query.isEmpty()) Yt.feed(subs, liked) else Yt.search(query)
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            error = e.message ?: e.javaClass.simpleName
        }
    }

    LaunchedEffect(feedRound, subs.size) { runCatching { Yt.shorts(subs, liked) }.onSuccess { homeShorts = it } }

    Box(Modifier.fillMaxSize().onGloballyPositioned { root = it.positionInRoot() }) {
    Column(Modifier.fillMaxSize()) {
        TopBar("PotaTube", onChat) {
            Box(Modifier.size(48.dp, 44.dp).onGloballyPositioned { to = it.positionInRoot() })
        }
        PullToRefreshBox(pulling, { pulling = true; refreshFeed() }, Modifier.weight(1f).fillMaxWidth()) {
        LazyColumn(
            state = list,
            contentPadding = PaddingValues(start = 16.dp, end = 16.dp, bottom = 180.dp),
            verticalArrangement = Arrangement.spacedBy(14.dp),
        ) {
            item {
                OutlinedTextField(
                    text, { text = it }, Modifier.fillMaxWidth().graphicsLayer { alpha = 1f - melt },
                    placeholder = { Text("Cari video") },
                    leadingIcon = {
                        Box(Modifier.size(24.dp).onGloballyPositioned { if (!list.canScrollBackward) from = it.positionInRoot() })
                    },
                    singleLine = true,
                    shape = SubShape,
                    keyboardOptions = KeyboardOptions(imeAction = ImeAction.Search),
                    keyboardActions = KeyboardActions(onSearch = { query = text.trim() }),
                )
            }
            item {
                Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                    val heading = if (query.isNotEmpty()) "Hasil pencarian" else if (subs.isEmpty() && liked.isEmpty()) "Populer" else "Untukmu"
                    Text(heading, Modifier.weight(1f), fontSize = 20.sp, fontWeight = FontWeight.Bold)
                }
            }
            when {
                videos != null -> videos.chunked(3).forEachIndexed { i, group ->
                    items(group) { VideoCard(it) { open(it.url) } }
                    val four = homeShorts.drop(i * 4).take(4)
                    if (query.isEmpty() && four.size == 4) item { ShortsGrid(four) }
                }
                error != null -> item { Notice("Gagal memuat: $error", "Coba lagi") { attempt++ } }
                else -> item { Loading() }
            }
        }
        }
    }

    if (from != Offset.Zero && to != Offset.Zero) {
        val wet = sin(melt * PI.toFloat()) // 0 saat diam, 1 di tengah perjalanan
        fun Modifier.at(q: Float, w: Dp, h: Dp) = offset {
            val start = from + Offset(12.dp.toPx(), 12.dp.toPx())
            val end = to + Offset(24.dp.toPx(), 22.dp.toPx())
            val c = lerp(start, end, q) - root
            IntOffset((c.x - w.toPx() / 2).roundToInt(), (c.y - h.toPx() / 2).roundToInt())
        }
        // Tetesan ekor memberi kesan ikon mencair
        for (i in 1..2) {
            val d = (14 - 4 * i).dp
            Box(
                Modifier.at((melt - 0.1f * i * wet).coerceIn(0f, 1f), d, d).size(d).alpha(wet)
                    .background(MaterialTheme.colorScheme.primary, CircleShape),
            )
        }
        val w = (24 + 24 * melt).dp
        val h = (24 + 20 * melt).dp
        Box(
            Modifier.at(melt, w, h).size(w, h)
                .graphicsLayer { scaleX = 1f - 0.25f * wet; scaleY = 1f + 0.45f * wet }
                .then(if (away) Modifier.glass(fill = 0.3f).clickable { scope.launch { list.animateScrollToItem(0) } } else Modifier),
            Alignment.Center,
        ) { Icon(Icons.Rounded.Search, "Cari video") }
    }
    }
}
