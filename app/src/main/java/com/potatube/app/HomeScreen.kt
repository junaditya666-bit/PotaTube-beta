package com.potatube.app

import kotlinx.coroutines.delay
import androidx.compose.material.icons.rounded.NorthWest
import androidx.compose.material.icons.rounded.History
import androidx.compose.material.icons.rounded.Close
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.draw.blur
import androidx.activity.compose.BackHandler
import androidx.compose.material3.pulltorefresh.PullToRefreshBox
import android.content.Context
import android.content.SharedPreferences
import org.json.JSONArray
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

// Beranda terakhir disimpan, dipakai lagi bila Android mematikan proses tanpa app dihapus dari recents
private var kept by mutableStateOf<List<Video>?>(null)
private var store: SharedPreferences? = null

fun refreshFeed() {
    kept = null
    feedCache.clear()
    Yt.rotateQueries()
    feedRound++
}

/** [resumed] = app dibuka lagi tanpa dihapus dari recents. */
fun restoreFeed(ctx: Context, resumed: Boolean) {
    store = ctx.getSharedPreferences("feed", Context.MODE_PRIVATE)
    if (!resumed) {
        store?.edit()?.clear()?.apply()
        shortsCache.clear()
        refreshFeed()
    } else if (feedCache.isEmpty()) {
        kept = stored("videos")
        homeShorts = stored("shorts").orEmpty()
    }
}

private fun keep(name: String, list: List<Video>) {
    val rows = list.map { JSONArray(listOf<Any>(it.url, it.title, it.channel, it.channelUrl, it.thumb.orEmpty(), it.duration, it.avatar.orEmpty())) }
    store?.edit()?.putString(name, JSONArray(rows).toString())?.apply()
}

private fun stored(name: String): List<Video>? = runCatching {
    val rows = JSONArray(store!!.getString(name, null)!!)
    List(rows.length()) { i ->
        val r = rows.getJSONArray(i)
        Video(r.getString(0), r.getString(1), r.getString(2), r.getString(3), r.getString(4).ifEmpty { null }, r.getLong(5), r.getString(6).ifEmpty { null })
    }
}.getOrNull()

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
    val videos = kept?.takeIf { query.isEmpty() } ?: feedCache[key]
    val list = rememberLazyListState()
    val scope = rememberCoroutineScope()
    val away by remember { derivedStateOf { list.canScrollBackward } }
    val melt by animateFloatAsState(if (away) 1f else 0f, tween(550), label = "melt")
    var root by remember { mutableStateOf(Offset.Zero) }
    var from by remember { mutableStateOf(Offset.Zero) }
    var to by remember { mutableStateOf(Offset.Zero) }

    var pulling by remember { mutableStateOf(false) }
    var searching by remember { mutableStateOf(false) }
    val focus = LocalFocusManager.current
    val ctx = LocalContext.current
    val prefs = remember { ctx.getSharedPreferences("search", Context.MODE_PRIVATE) }
    var history by remember { mutableStateOf(prefs.getString("history", "").orEmpty().split("\n").filter { it.isNotBlank() }) }
    var suggestions by remember { mutableStateOf(emptyList<String>()) }
    LaunchedEffect(text, searching) {
        if (!searching || text.isBlank()) suggestions = emptyList()
        else {
            delay(200)
            runCatching { Yt.suggest(text) }.onSuccess { suggestions = it }
        }
    }
    fun submit(value: String) {
        val term = value.trim()
        if (term.isEmpty()) return
        history = (listOf(term) + history.filterNot { it.equals(term, true) }).take(10)
        prefs.edit().putString("history", history.joinToString("\n")).apply()
        Cloud.recordSearch(term)
        text = term
        query = term
        searching = false
        focus.clearFocus()
        scope.launch { list.scrollToItem(0) }
    }
    fun cancel() {
        text = ""
        query = ""
        searching = false
        focus.clearFocus()
    }
    BackHandler(searching) { searching = false; text = query }
    LaunchedEffect(videos, error) { if (videos != null || error != null) pulling = false }

    var loadingMore by remember { mutableStateOf(false) }

    LaunchedEffect(key, attempt) {
        if (feedCache[key] != null || (query.isEmpty() && kept != null)) return@LaunchedEffect
        error = null
        try {
            val result = if (query.isEmpty()) Yt.feed(subs, liked) else Yt.search(query)
            val clean = result.distinctBy { Cloud.key(it.url) }
            feedCache[key] = clean
            if (query.isEmpty()) keep("videos", clean)
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            error = e.message ?: e.javaClass.simpleName
        }
    }

    // Infinite scroll pagination untuk beranda FYP dengan penyaringan anti-duplikat ketat
    val nearBottom by remember {
        derivedStateOf {
            val total = list.layoutInfo.totalItemsCount
            val last = list.layoutInfo.visibleItemsInfo.lastOrNull()?.index ?: 0
            total > 6 && last >= total - 4
        }
    }
    LaunchedEffect(nearBottom, query, key) {
        if (!nearBottom || query.isNotEmpty() || loadingMore) return@LaunchedEffect
        val currentList = videos ?: return@LaunchedEffect
        if (currentList.isEmpty()) return@LaunchedEffect
        loadingMore = true
        try {
            val shownIds = currentList.map { Cloud.key(it.url) }.toSet()
            val more = Yt.feedMore(subs, liked, shownIds)
                .filter { Cloud.key(it.url) !in shownIds }
                .distinctBy { Cloud.key(it.url) }
            if (more.isNotEmpty()) {
                val merged = (currentList + more).distinctBy { Cloud.key(it.url) }
                kept = null
                feedCache[key] = merged
                keep("videos", merged)
            }
        } catch (e: CancellationException) {
            throw e
        } catch (_: Exception) {
            // Biarkan feed yang sudah ada tetap tampil jika muat halaman lanjutan gagal
        } finally {
            loadingMore = false
        }
    }

    LaunchedEffect(feedRound, subs.size) {
        if (kept == null) runCatching { Yt.shorts(subs, liked) }.onSuccess { homeShorts = it; keep("shorts", it) }
    }

    Box(Modifier.fillMaxSize().onGloballyPositioned { root = it.positionInRoot() }) {
    Column(Modifier.fillMaxSize().then(if (searching) Modifier.blur(18.dp) else Modifier)) {
        TopBar("FurinPlay", onChat) {
            Box(Modifier.size(46.dp, 38.dp).onGloballyPositioned { to = it.positionInRoot() })
        }
        PullToRefreshBox(pulling, { pulling = true; refreshFeed() }, Modifier.weight(1f).fillMaxWidth()) {
        LazyColumn(
            state = list,
            contentPadding = PaddingValues(start = 16.dp, end = 16.dp, bottom = 180.dp),
            verticalArrangement = Arrangement.spacedBy(14.dp),
        ) {
            item {
                Box(Modifier.graphicsLayer { alpha = 1f - melt }) {
                    OutlinedTextField(
                        query, {}, Modifier.fillMaxWidth(), readOnly = true,
                        placeholder = { Text("Cari video") },
                        leadingIcon = {
                            Box(Modifier.size(24.dp).onGloballyPositioned { if (!list.canScrollBackward) from = it.positionInRoot() })
                        },
                        singleLine = true,
                        shape = SubShape,
                    )
                    Box(Modifier.matchParentSize().clickable(interactionSource = null, indication = null) { text = query; searching = true })
                    if (query.isNotEmpty()) IconButton({ cancel() }, Modifier.align(Alignment.CenterEnd)) { Icon(Icons.Rounded.Close, "Batalkan pencarian") }
                }
            }
            item {
                Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                    val heading = if (query.isNotEmpty()) "Hasil pencarian" else if (subs.isEmpty() && liked.isEmpty()) "Populer" else "Untukmu"
                    Text(heading, Modifier.weight(1f), fontSize = 20.sp, fontWeight = FontWeight.Bold)
                }
            }
            when {
                videos != null -> {
                    videos.chunked(4).forEachIndexed { i, group ->
                        items(group, key = { Cloud.key(it.url) }) { VideoCard(it, preview = true) { open(it.url) } }
                        val four = homeShorts.drop(i * 4).take(4)
                        if (query.isEmpty() && group.size == 4 && four.size == 4) item { ShortsGrid(four) }
                    }
                    if (loadingMore) item { Loading() }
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
            val end = to + Offset(23.dp.toPx(), 19.dp.toPx())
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
        // Ukuran akhir sama dengan kapsul tombol lain (ikon 24 + padding 11x7)
        val w = (24 + 22 * melt).dp
        val h = (24 + 14 * melt).dp
        Box(
            Modifier.at(melt, w, h).size(w, h)
                .graphicsLayer { scaleX = 1f - 0.25f * wet; scaleY = 1f + 0.45f * wet }
                .then(
                    if (away) Modifier.liquid().glass().clickable(interactionSource = null, indication = null) { scope.launch { list.animateScrollToItem(0) } }
                    else Modifier,
                ),
            Alignment.Center,
        ) { Icon(Icons.Rounded.Search, "Cari video") }
    }
    if (searching) {
        val typed = text.trim()
        val rows = if (typed.isEmpty()) history else (history.filter { it.startsWith(typed, true) }.take(3) + suggestions).distinct()
        SearchPanel(text, { text = it }, rows, history, { submit(it) }, { cancel() })
    }
    }
}

@Composable
private fun SearchPanel(text: String, onText: (String) -> Unit, rows: List<String>, history: List<String>, onSubmit: (String) -> Unit, onCancel: () -> Unit) {
    val focus = remember { FocusRequester() }
    LaunchedEffect(Unit) { focus.requestFocus() }
    Column(
        Modifier.fillMaxSize().background(MaterialTheme.colorScheme.background.copy(alpha = 0.7f))
            .clickable(interactionSource = null, indication = null) {}
            .statusBarsPadding().imePadding().padding(16.dp),
    ) {
        OutlinedTextField(
            text, onText, Modifier.fillMaxWidth().focusRequester(focus),
            placeholder = { Text("Cari video") },
            leadingIcon = { Icon(Icons.Rounded.Search, null) },
            trailingIcon = { IconButton(onCancel) { Icon(Icons.Rounded.Close, "Batalkan pencarian") } },
            singleLine = true,
            shape = SubShape,
            keyboardOptions = KeyboardOptions(imeAction = ImeAction.Search),
            keyboardActions = KeyboardActions(onSearch = { onSubmit(text) }),
        )
        LazyColumn {
            items(rows) { row ->
                Row(
                    Modifier.fillMaxWidth().clickable { onSubmit(row) }.padding(horizontal = 8.dp, vertical = 14.dp),
                    Arrangement.spacedBy(16.dp), Alignment.CenterVertically,
                ) {
                    Icon(if (row in history) Icons.Rounded.History else Icons.Rounded.Search, null)
                    Text(row, Modifier.weight(1f), maxLines = 1)
                    Icon(Icons.Rounded.NorthWest, "Isi ke kolom pencarian", Modifier.clickable { onText(row) })
                }
            }
        }
    }
}
