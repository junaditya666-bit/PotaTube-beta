package com.potatube.app

import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.LinearEasing
import androidx.compose.animation.core.spring
import androidx.compose.animation.core.tween
import androidx.compose.ui.graphics.PathOperation
import androidx.compose.ui.graphics.TransformOrigin
import kotlinx.coroutines.delay
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.activity.compose.BackHandler
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.ArrowBack
import androidx.compose.material.icons.automirrored.rounded.Send
import androidx.compose.material.icons.rounded.PlayArrow
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.core.text.HtmlCompat
import androidx.compose.material.icons.automirrored.rounded.Chat
import androidx.compose.ui.draw.drawWithContent
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.geometry.RoundRect
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.geometry.lerp
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.drawscope.clipPath
import androidx.compose.ui.graphics.drawscope.translate
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.unit.IntSize
import androidx.compose.foundation.shape.CircleShape
import coil3.compose.AsyncImage
import kotlinx.coroutines.launch

/** Daftar pesan + kolom kirim. Dipakai Global Chat dan DM. */
@Composable
fun ChatList(path: String, onOpen: (String) -> Unit, modifier: Modifier) {
    val me = Cloud.me
    if (me == null) {
        Box(modifier) {
            Notice(if (Cloud.enabled) "Masuk di tab Pengguna untuk ikut chat." else "Aktif setelah google-services.json dipasang (lihat PROGRESS.md).")
        }
        return
    }
    var messages by remember(path) { mutableStateOf(emptyList<Msg>()) }
    var text by remember(path) { mutableStateOf("") }
    DisposableEffect(path) {
        val registration = Cloud.listen(path) { messages = it }
        onDispose { registration.remove() }
    }
    val colors = MaterialTheme.colorScheme
    // Gulir otomatis ke pesan terbaru + suara di chat global
    val scroll = rememberLazyListState()
    val context = LocalContext.current
    var last by remember(path) { mutableStateOf<String?>(null) }
    LaunchedEffect(Unit) { Sfx.load(context) }
    val scope = rememberCoroutineScope()
    val drop = remember { Animatable(1f) } // 0..1: tetesan membelah dua
    var before by remember(path) { mutableStateOf<Set<String>?>(null) } // id pesan sebelum mengirim
    LaunchedEffect(messages.firstOrNull()?.id) {
        val top = messages.firstOrNull() ?: return@LaunchedEffect
        if (last != null && last != top.id && path == "global") Sfx.play(top.uid == me.uid)
        last = top.id
        scroll.animateScrollToItem(0)
    }
    Column(modifier) {
        LazyColumn(
            Modifier.weight(1f).fillMaxWidth(),
            contentPadding = PaddingValues(16.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp),
            reverseLayout = true,
            state = scroll,
        ) {
            items(messages, key = { it.id }) { m ->
                val mine = m.uid == me.uid
                // Pesan yang baru dikirim tumbuh dari arah tombol kirim
                val fresh = mine && m.id == messages.firstOrNull()?.id && before?.contains(m.id) == false
                val pop = remember(m.id) { Animatable(if (fresh) 0f else 1f) }
                LaunchedEffect(m.id) {
                    if (pop.value < 1f) {
                        delay(220)
                        pop.animateTo(1f, spring(0.55f, 260f))
                        before = null
                    }
                }
                Column(
                    Modifier.fillMaxWidth().graphicsLayer {
                        val v = pop.value
                        transformOrigin = TransformOrigin(1f, 1f)
                        scaleX = 0.2f + 0.8f * v
                        scaleY = 0.2f + 0.8f * v
                        alpha = v.coerceIn(0f, 1f)
                    },
                    horizontalAlignment = if (mine) Alignment.End else Alignment.Start,
                ) {
                    Column(
                        Modifier.widthIn(max = 290.dp).clip(SubShape)
                            .background(if (mine) colors.secondaryContainer else colors.surface)
                            .padding(12.dp),
                        verticalArrangement = Arrangement.spacedBy(4.dp),
                    ) {
                        if (!mine) UserName(m.uid, m.name)
                        Text(m.text)
                        m.video?.let { link ->
                            Glass({ onOpen(link) }) {
                                Icon(Icons.Rounded.PlayArrow, null)
                                Text(m.title ?: "Tonton", Modifier.weight(1f, fill = false), maxLines = 1, overflow = TextOverflow.Ellipsis)
                            }
                        }
                    }
                }
            }
        }
        Row(Modifier.padding(horizontal = 12.dp, vertical = 8.dp), Arrangement.spacedBy(8.dp), Alignment.CenterVertically) {
            OutlinedTextField(text, { text = it.take(500) }, Modifier.weight(1f), placeholder = { Text("Tulis pesan") }, shape = SubShape, maxLines = 4)
            Box(Modifier.splitDrop(colors.primary) { drop.value }) {
                LiquidIconButton({
                    if (text.isNotBlank()) {
                        before = messages.map { it.id }.toSet()
                        Cloud.send(path, text.trim())
                        text = ""
                        scope.launch { drop.snapTo(0f); drop.animateTo(1f, tween(650, easing = LinearEasing)) }
                    }
                }) { Icon(Icons.AutoMirrored.Rounded.Send, "Kirim") }
            }
        }
    }
}

@Composable
fun ChatScreen(onClose: () -> Unit, onOpen: (String) -> Unit) {
    var direct by rememberSaveable { mutableStateOf(false) }
    var room by remember { mutableStateOf<Pair<String, String>?>(null) }
    LaunchedEffect(dmTarget) { dmTarget?.let { room = it; direct = true; dmTarget = null } }
    var name by remember { mutableStateOf("") }
    var contacts by remember { mutableStateOf(emptyList<Pair<String, String>>()) }
    val scope = rememberCoroutineScope()
    val ctx = LocalContext.current
    BackHandler { if (room != null) { room = null } else { onClose() } }
    DisposableEffect(Cloud.me) {
        val registration = if (Cloud.me != null) Cloud.dms { contacts = it } else null
        onDispose { registration?.remove() }
    }

    fun start() {
        val user = name.trim().lowercase().removePrefix("@")
        if (!Regex("[a-z0-9_]{3,20}").matches(user)) {
            toast(ctx, "Username tidak valid")
            return
        }
        scope.launch {
            try {
                val found = Cloud.openDm(user)
                if (found != null) {
                    room = found
                } else {
                    toast(ctx, "Username tidak ditemukan")
                }
            } catch (e: Exception) {
                toast(ctx, "Gagal: ${e.message}")
            }
        }
    }

    Surface(Modifier.fillMaxSize(), color = MaterialTheme.colorScheme.background) {
        Column(Modifier.glow().systemBarsPadding().imePadding()) {
            Row(Modifier.padding(horizontal = 8.dp, vertical = 4.dp), Arrangement.spacedBy(10.dp), Alignment.CenterVertically) {
                LiquidIconButton({ if (room != null) { room = null } else { onClose() } }) {
                    Icon(Icons.AutoMirrored.Rounded.ArrowBack, "Kembali")
                }
                Text(room?.let { "@${it.second}" } ?: "Chat", fontSize = 32.sp, fontWeight = FontWeight.ExtraBold)
            }
            if (room == null) Row(Modifier.padding(horizontal = 16.dp, vertical = 6.dp), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                Glass({ direct = false }, active = !direct) { Text("Global") }
            }
            val opened = room
            if (!direct) ChatList("global", onOpen, Modifier.weight(1f))
            else if (opened != null) ChatList("dms/${opened.first}/messages", onOpen, Modifier.weight(1f))
            else {
                Row(Modifier.padding(16.dp), horizontalArrangement = Arrangement.spacedBy(8.dp), verticalAlignment = Alignment.CenterVertically) {
                    OutlinedTextField(name, { name = it }, Modifier.weight(1f), placeholder = { Text("Cari username") }, singleLine = true, shape = SubShape)
                    Glass({ start() }) { Text("Chat") }
                }
                LazyColumn(Modifier.weight(1f)) {
                    items(contacts) { contact ->
                        Text(
                            "@${contact.second}",
                            Modifier.padding(horizontal = 16.dp, vertical = 5.dp).fillMaxWidth().glass(18.dp).clickable { room = contact }.padding(16.dp),
                            fontWeight = FontWeight.SemiBold,
                        )
                    }
                }
            }
        }
    }
}

/** Komentar asli YouTube beserta balasannya (hanya baca). */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun CommentsSheet(url: String, onDismiss: () -> Unit) {
    var youtube by remember(url) { mutableStateOf<Result<List<Comment>>?>(null) }
    LaunchedEffect(url) { youtube = runCatching { Yt.comments(url) } }
    val scope = rememberCoroutineScope()
    val ctx = LocalContext.current
    fun load(c: Comment) {
        val page = c.next ?: return
        c.busy = true
        scope.launch {
            runCatching { Yt.replies(url, page) }
                .onSuccess { c.replies += it.first; c.next = it.second }
                .onFailure { toast(ctx, "Balasan gagal dimuat") }
            c.busy = false
        }
    }
    ModalBottomSheet(onDismissRequest = onDismiss) {
        Text("Komentar", Modifier.padding(horizontal = 16.dp), fontSize = 18.sp, fontWeight = FontWeight.Bold)
        val body = Modifier.fillMaxWidth().height(460.dp)
        val list = youtube?.getOrNull().orEmpty()
        if (youtube == null) Box(body) { Loading() }
        else if (list.isEmpty()) Box(body) { Notice("Tidak ada komentar yang bisa dimuat.") }
        else LazyColumn(body, contentPadding = PaddingValues(16.dp), verticalArrangement = Arrangement.spacedBy(14.dp)) {
            items(list) { c ->
                CommentRow(c)
                if (c.thread != null) Column(Modifier.padding(start = 40.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
                    val visible = minOf(c.shown, c.replies.size)
                    if (c.open) c.replies.take(c.shown).forEach { CommentRow(it) }
                    Row(horizontalArrangement = Arrangement.spacedBy(24.dp)) {
                        when {
                            c.busy -> ReplyAction("Memuat balasan…") {}
                            !c.open -> ReplyAction(if (c.count > 0) "▾ ${c.count} balasan" else "▾ Lihat balasan") { c.open = true; if (c.replies.isEmpty()) load(c) }
                            else -> {
                                if (c.next != null || c.replies.size > c.shown) ReplyAction("Balasan lainnya") { c.shown += 6; if (c.replies.size < c.shown) load(c) }
                                if (visible > 6) ReplyAction("Lebih sedikit") { c.shown = maxOf(6, visible - 3) }
                                else ReplyAction("Sembunyikan") { c.open = false; c.shown = 6 }
                            }
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun CommentRow(c: Comment) {
    Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
        Avatar(c.name, c.avatar, c.channel, 32.dp)
        Column {
            Text(c.name, fontWeight = FontWeight.Bold, fontSize = 13.sp)
            Text(plain(c.text))
        }
    }
}

/** Kapsul tombol chat meluncur ke tengah sambil membesar menjadi layar chat, dan sebaliknya. */
@Composable
fun ChatMorph(progress: () -> Float, content: @Composable () -> Unit) {
    val background = MaterialTheme.colorScheme.background
    val tint = MaterialTheme.colorScheme.onBackground
    var full by remember { mutableStateOf(IntSize.Zero) }
    Box(Modifier.fillMaxSize().onSizeChanged { full = it }) {
        Box(
            Modifier.fillMaxSize().drawWithContent {
                val p = progress().coerceIn(0f, 1f)
                if (p >= 1f) {
                    drawContent()
                    return@drawWithContent
                }
                val from = if (chatButton.isEmpty) Rect(Offset(size.width - 66.dp.toPx(), 48.dp.toPx()), Size(46.dp.toPx(), 38.dp.toPx())) else chatButton
                val r = lerp(from, Rect(Offset.Zero, size), p)
                val corner = CornerRadius(minOf(r.width, r.height) / 2 * (1f - p))
                clipPath(Path().apply { addRoundRect(RoundRect(r, corner)) }) {
                    drawRect(background)
                    translate(r.center.x - size.width / 2, r.center.y - size.height / 2) { this@drawWithContent.drawContent() }
                }
                drawRoundRect(Color.Gray.copy(alpha = 0.6f * (1f - p)), r.topLeft, r.size, corner, Stroke(1.5.dp.toPx()))
            },
        ) {
            Box(Modifier.graphicsLayer { alpha = ((progress() - 0.2f) / 0.6f).coerceIn(0f, 1f) }) { content() }
        }
        Icon(
            Icons.AutoMirrored.Rounded.Chat, null,
            Modifier.align(Alignment.Center).graphicsLayer {
                val p = progress().coerceIn(0f, 1f)
                if (!chatButton.isEmpty) {
                    translationX = (chatButton.center.x - full.width / 2f) * (1f - p)
                    translationY = (chatButton.center.y - full.height / 2f) * (1f - p)
                }
                scaleX = 1f + p * 1.5f
                scaleY = 1f + p * 1.5f
                alpha = (1f - p * 1.8f).coerceIn(0f, 1f)
            },
            tint = tint,
        )
    }
}

private fun plain(text: String) =
    if ('<' in text || '&' in text) HtmlCompat.fromHtml(text, HtmlCompat.FROM_HTML_MODE_COMPACT).toString().trim() else text

@Composable
private fun ReplyAction(label: String, onClick: () -> Unit) = Text(
    label, Modifier.clickable(onClick = onClick).padding(vertical = 8.dp),
    color = MaterialTheme.colorScheme.primary, fontSize = 13.sp, fontWeight = FontWeight.Bold,
)

/** Animasi seperti buka/tutup chat: kotak membulat menyusut menuju [target]; p 0 = penuh, 1 = di tujuan. */
fun Modifier.morphTo(background: Color, p: () -> Float, target: DrawScope.() -> Rect) = drawWithContent {
    val t = p().coerceIn(0f, 1f)
    val r = lerp(Rect(Offset.Zero, size), target(), t)
    val corner = CornerRadius(12.dp.toPx() * t)
    clipPath(Path().apply { addRoundRect(RoundRect(r, corner)) }) {
        drawRect(background)
        this@drawWithContent.drawContent()
    }
    if (t > 0f) drawRoundRect(Color.Gray.copy(alpha = 0.6f * t), r.topLeft, r.size, corner, Stroke(1.5.dp.toPx()))
}

/** Tetesan air di tombol kirim yang membelah dua; satu tetes naik menjadi pesan. */
private fun Modifier.splitDrop(color: Color, progress: () -> Float) = drawWithContent {
    drawContent()
    val p = progress()
    if (p <= 0f || p >= 1f) return@drawWithContent
    val r = size.minDimension / 2
    val move = 1f - (1f - p) * (1f - p)
    val a = center
    val b = a + Offset(-28.dp.toPx() * move, -96.dp.toPx() * move)
    val ra = r * (1f - 0.25f * p)
    val rb = r * (0.8f - 0.2f * p)
    val fade = ((1f - p) / 0.35f).coerceAtMost(1f)
    var water = Path.combine(PathOperation.Union, Path().apply { addOval(Rect(a, ra)) }, Path().apply { addOval(Rect(b, rb)) })
    // Leher air yang menipis lalu putus
    val d = (b - a).getDistance()
    val neck = 1f - d / (r * 3.2f)
    if (neck > 0f && d > 1f) {
        val n = Offset(-(b.y - a.y) / d, (b.x - a.x) / d)
        val mid = (a + b) / 2f
        val w = n * (rb * neck * 0.7f)
        val a1 = a + n * ra
        val a2 = a - n * ra
        val b1 = b + n * rb
        val b2 = b - n * rb
        val link = Path().apply {
            moveTo(a1.x, a1.y)
            quadraticTo(mid.x + w.x, mid.y + w.y, b1.x, b1.y)
            lineTo(b2.x, b2.y)
            quadraticTo(mid.x - w.x, mid.y - w.y, a2.x, a2.y)
            close()
        }
        water = Path.combine(PathOperation.Union, water, link)
    }
    drawPath(water, color.copy(alpha = 0.5f * fade))
    drawPath(water, Color.White.copy(alpha = 0.8f * fade), style = Stroke(1.5.dp.toPx()))
    drawCircle(Color.White.copy(alpha = 0.7f * fade), ra * 0.16f, a - Offset(ra, ra) * 0.38f)
    drawCircle(Color.White.copy(alpha = 0.7f * fade), rb * 0.18f, b - Offset(rb, rb) * 0.38f)
}
