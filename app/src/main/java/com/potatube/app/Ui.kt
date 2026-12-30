package com.potatube.app

import androidx.compose.ui.layout.positionInRoot

import androidx.compose.foundation.layout.size
import androidx.compose.foundation.border
import androidx.compose.ui.draw.shadow
import androidx.compose.material3.IconButton
import androidx.compose.ui.geometry.RoundRect
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.drawscope.clipPath
import androidx.compose.ui.input.pointer.positionChange
import kotlin.math.abs
import android.content.Context
import android.content.Intent
import android.widget.Toast
import androidx.compose.animation.core.*
import androidx.compose.foundation.*
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.gestures.horizontalDrag
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.interaction.collectIsPressedAsState
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.GenericShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.Chat
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.input.pointer.PointerEventPass
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.layout.boundsInRoot
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import coil3.compose.AsyncImage
import kotlin.math.hypot

// Gaya DynaLock: warna, radius, pegas, dan kurva transisi
val CardShape = RoundedCornerShape(24.dp)
val SubShape = RoundedCornerShape(18.dp)
val RevealEase = CubicBezierEasing(0f, 0f, 0.58f, 1f)

// Posisi kapsul tombol chat: titik awal/akhir animasi layar chat
var chatButton = Rect.Zero
var chatOpen by mutableStateOf(false)

@Composable
fun PotaTheme(dark: Boolean = isSystemInDarkTheme(), content: @Composable () -> Unit) {
    val colors = if (dark) darkColorScheme(
        primary = Color(0xFFA8C7FA), onPrimary = Color(0xFF062E6F),
        secondaryContainer = Color(0xFF004A77), onSecondaryContainer = Color(0xFFC2E7FF),
        background = Color(0xFF131314), onBackground = Color(0xFFE3E3E3),
        surface = Color(0xFF1E1F20), onSurface = Color(0xFFE3E3E3), onSurfaceVariant = Color(0xFFC4C7C5),
        surfaceContainer = Color(0xFF1E1F20), surfaceContainerLow = Color(0xFF1E1F20),
    ) else lightColorScheme(
        primary = Color(0xFF0B57D0), onPrimary = Color.White,
        secondaryContainer = Color(0xFFD3E3FD), onSecondaryContainer = Color(0xFF041E49),
        background = Color(0xFFF8FAFD), onBackground = Color(0xFF1F1F1F),
        surface = Color.White, onSurface = Color(0xFF1F1F1F), onSurfaceVariant = Color(0xFF444746),
        surfaceContainer = Color.White, surfaceContainerLow = Color.White,
    )
    MaterialTheme(colorScheme = colors, content = content)
}

/** Selalu gelap dengan isi putih, untuk kontrol di atas video. */
@Composable
fun Dark(content: @Composable () -> Unit) = PotaTheme(dark = true) {
    CompositionLocalProvider(LocalContentColor provides Color.White, content = content)
}

/** Pendar radial biru (kiri atas) dan pink (kanan tengah). */
fun Modifier.glow() = drawBehind {
    if (size.width > 0f) {
        drawRect(Brush.radialGradient(listOf(Color(0x336C8CFF), Color.Transparent), Offset.Zero, size.width))
        drawRect(Brush.radialGradient(listOf(Color(0x29FF7AA8), Color.Transparent), Offset(size.width, size.height / 2), size.width * 0.9f))
    }
}

/** Circle reveal: lingkaran membesar dari titik (x, y), dalam pecahan ukuran layar. */
@Composable
fun Modifier.reveal(x: Float, y: Float): Modifier {
    val progress = remember { Animatable(0f) }
    LaunchedEffect(Unit) { progress.animateTo(1f, tween(450, easing = RevealEase)) }
    return graphicsLayer {
        val p = progress.value
        clip = p < 1f
        shape = GenericShape { s, _ -> addOval(Rect(Offset(s.width * x, s.height * y), p * hypot(s.width, s.height))) }
    }
}

/** Tombol kaca: gradien putih + rim terang; ditekan membesar dan tertarik ke jari. */
@Composable
fun Glass(onClick: () -> Unit, modifier: Modifier = Modifier, active: Boolean = false, content: @Composable RowScope.() -> Unit) {
    val colors = MaterialTheme.colorScheme
    Row(
        modifier
            .liquid()
            .glass(active = active)
            .clickable(remember { MutableInteractionSource() }, indication = null, onClick = onClick)
            .padding(horizontal = 11.dp, vertical = 7.dp),
        horizontalArrangement = Arrangement.spacedBy(6.dp, Alignment.CenterHorizontally),
        verticalAlignment = Alignment.CenterVertically,
        content = content,
    )
}

/** Slider 6dp dengan knob berbentuk pil. */
@Composable
fun PillSlider(value: Float, onChange: (Float) -> Unit, onDone: () -> Unit) {
    val color = MaterialTheme.colorScheme.primary
    val change by rememberUpdatedState(onChange)
    val done by rememberUpdatedState(onDone)
    var dragging by remember { mutableStateOf(false) }
    var speed by remember { mutableFloatStateOf(0f) }
    val glass by animateFloatAsState(if (dragging) 1f else 0f, spring(0.55f, 600f), label = "glass")
    val stretch by animateFloatAsState(speed, spring(0.4f, 500f), label = "stretch")
    Canvas(
        Modifier.fillMaxWidth().height(40.dp).pointerInput(Unit) {
            fun at(x: Float) = change((x / size.width).coerceIn(0f, 1f))
            awaitEachGesture {
                val down = awaitFirstDown()
                down.consume()
                dragging = true
                at(down.position.x)
                horizontalDrag(down.id) {
                    speed = (abs(it.position.x - it.previousPosition.x) / 60f).coerceAtMost(0.35f)
                    at(it.position.x)
                    it.consume()
                }
                dragging = false
                speed = 0f
                done()
            }
        },
    ) {
        val x = size.width * value.coerceIn(0f, 1f)
        fun track(h: Float) {
            drawRoundRect(color.copy(alpha = 0.3f), Offset(0f, center.y - h / 2), Size(size.width, h), CornerRadius(h / 2))
            drawRoundRect(color, Offset(0f, center.y - h / 2), Size(x, h), CornerRadius(h / 2))
        }
        track(6.dp.toPx())
        // Pil putih saat diam, membesar menjadi lensa kaca saat ditahan
        val g = glass.coerceIn(0f, 1.2f)
        val w = (30 + 28 * g).dp.toPx() * (1f + stretch)
        val t = (20 + 16 * g).dp.toPx() * (1f - stretch * 0.4f)
        val lens = Path().apply {
            addRoundRect(RoundRect(Rect(Offset(x - w / 2, center.y - t / 2), Size(w, t)), CornerRadius(t / 2)))
        }
        clipPath(lens) { track((6 + 8 * g).dp.toPx()) }
        drawPath(lens, Color.White.copy(alpha = (1f - 0.88f * g).coerceIn(0f, 1f)))
        drawPath(
            lens,
            Brush.verticalGradient(
                listOf(Color.White, Color.White.copy(alpha = 0.2f), Color.White.copy(alpha = 0.8f)),
                center.y - t / 2, center.y + t / 2,
            ),
            style = Stroke(1.5.dp.toPx()),
        )
    }
}

@Composable
fun TopBar(title: String, onChat: (() -> Unit)? = null, extra: @Composable () -> Unit = {}) {
    Row(
        Modifier.fillMaxWidth().statusBarsPadding().padding(horizontal = 20.dp, vertical = 8.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Text(title, Modifier.weight(1f), fontSize = 32.sp, fontWeight = FontWeight.ExtraBold)
        Box(Modifier.padding(end = 8.dp)) { extra() }
        if (onChat != null) Glass(
            onChat,
            Modifier.onGloballyPositioned { chatButton = it.boundsInRoot() }.graphicsLayer { alpha = if (chatOpen) 0f else 1f },
        ) { Icon(Icons.AutoMirrored.Rounded.Chat, "Chat") }
    }
}

@Composable
fun Notice(text: String, action: String? = null, onAction: () -> Unit = {}) {
    Column(
        Modifier.fillMaxWidth().padding(32.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
    ) {
        Text(text, textAlign = TextAlign.Center)
        if (action != null) Glass(onAction) { Text(action) }
    }
}

@Composable
fun Loading() {
    Box(Modifier.fillMaxWidth().padding(40.dp), Alignment.Center) { CircularProgressIndicator() }
}

fun clock(seconds: Long): String =
    if (seconds >= 3600) "%d:%02d:%02d".format(seconds / 3600, seconds / 60 % 60, seconds % 60)
    else "%d:%02d".format(seconds / 60, seconds % 60)

@Composable
fun VideoCard(video: Video, preview: Boolean = false, onClick: () -> Unit) {
    Column(
        Modifier.fillMaxWidth().glass(24.dp)
            .clickable(onClick = onClick)
            .padding(8.dp),
    ) {
        var centered by remember { mutableStateOf(false) }
        val screen = androidx.compose.ui.platform.LocalView.current
        Box(Modifier.onGloballyPositioned {
            val top = it.positionInRoot().y
            centered = screen.height / 2f >= top && screen.height / 2f < top + it.size.height
        }) {
            AsyncImage(video.thumb, null, Modifier.fillMaxWidth().aspectRatio(16f / 9f).clip(SubShape).glassSheen(18.dp, 0f), contentScale = ContentScale.Crop)
            if (preview && previewOn && centered) Preview(video.url)
            if (video.duration > 0) Text(
                clock(video.duration), color = Color.White, fontSize = 12.sp,
                modifier = Modifier.align(Alignment.BottomEnd).padding(8.dp).clip(CircleShape)
                    .background(Color.Black.copy(alpha = 0.7f)).padding(horizontal = 8.dp, vertical = 2.dp),
            )
        }
        Text(video.title, Modifier.padding(start = 8.dp, top = 10.dp, end = 8.dp), fontWeight = FontWeight.SemiBold, maxLines = 2, overflow = TextOverflow.Ellipsis)
        val ctx = LocalContext.current
        Row(Modifier.padding(horizontal = 8.dp, vertical = 4.dp), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            AsyncImage(
                video.avatar, "Profil channel",
                Modifier.size(28.dp).clip(CircleShape).background(Color.Gray)
                    .clickable(enabled = video.channelUrl.isNotEmpty()) { openChannel(ctx, video.channelUrl) },
                contentScale = ContentScale.Crop,
            )
            Text(video.channel, color = MaterialTheme.colorScheme.onSurfaceVariant, fontSize = 13.sp, maxLines = 1)
        }
    }
}

fun toast(ctx: Context, message: String) {
    Toast.makeText(ctx, message, Toast.LENGTH_SHORT).show()
}

fun share(ctx: Context, url: String) {
    val send = Intent(Intent.ACTION_SEND).setType("text/plain").putExtra(Intent.EXTRA_TEXT, url)
    ctx.startActivity(Intent.createChooser(send, "Bagikan"))
}

/** Subscribe / Like / Simpan. [kind] = "subs", "likes", atau "saved". */
@Composable
fun SocialButton(kind: String, video: Video, icon: ImageVector, iconOn: ImageVector, label: String, iconOnly: Boolean = false, modifier: Modifier = Modifier) {
    val ctx = LocalContext.current
    val on = Cloud.has(kind, video.url)
    Glass(
        {
            if (!Cloud.enabled) toast(ctx, "Firebase belum dipasang (lihat PROGRESS.md)")
            else if (Cloud.me == null) toast(ctx, "Masuk dulu di tab Pengguna")
            else Cloud.toggle(kind, video)
        },
        modifier = modifier,
        active = on,
    ) {
        Icon(if (on) iconOn else icon, label)
        if (!iconOnly) Text(label, fontSize = 13.sp)
    }
}

// Efek liquid glass ala DynaLock: membesar saat ditahan, tertarik dan melar mengikuti jari, lalu memantul
@Composable
fun Modifier.liquid(): Modifier {
    var down by remember { mutableStateOf(false) }
    var pull by remember { mutableStateOf(Offset.Zero) }
    val lift by animateFloatAsState(if (down) 1f else 0f, spring(0.45f, 700f), label = "lift")
    val shift by animateOffsetAsState(pull, spring(0.5f, 500f), label = "shift")
    return pointerInput(Unit) {
        // Tarikan karet: makin jauh makin berat
        fun rubber(d: Float, max: Float) = max * d / (abs(d) + max)
        awaitEachGesture {
            val start = awaitFirstDown(requireUnconsumed = false).position
            down = true
            while (true) {
                val change = awaitPointerEvent(PointerEventPass.Final).changes.first()
                if (!change.pressed || change.isConsumed) break
                val d = change.position - start
                pull = Offset(rubber(d.x, 12.dp.toPx()), rubber(d.y, 6.dp.toPx()))
            }
            down = false
            pull = Offset.Zero
        }
    }.graphicsLayer {
        val ax = abs(shift.x)
        val ay = abs(shift.y)
        translationX = shift.x * 0.6f
        translationY = shift.y * 0.6f
        scaleX = 1f + (lift * 9.dp.toPx() + ax * 1.4f - ay * 0.4f) / size.width.coerceAtLeast(1f)
        scaleY = 1f + (lift * 4.dp.toPx() + ay - ax * 0.3f) / size.height.coerceAtLeast(1f)
    }
}

@Composable
fun LiquidIconButton(onClick: () -> Unit, modifier: Modifier = Modifier, content: @Composable () -> Unit) {
    // Bukan IconButton: Material menggambarnya minimal 48 dp sehingga kebesaran dan dempet
    Box(modifier.size(38.dp).liquid().glass().clip(CircleShape).clickable(onClick = onClick), Alignment.Center) { content() }
}

/** Foto profil asli akun YouTube; huruf awal nama tampil selama foto belum termuat. */
@Composable
fun Avatar(name: String, url: String?, channel: String?, size: Dp) {
    var photo by remember(url, channel) { mutableStateOf(url) }
    LaunchedEffect(url, channel) {
        if (url.isNullOrEmpty() && !channel.isNullOrEmpty()) photo = Yt.avatar(channel)
    }
    Box(Modifier.size(size).clip(CircleShape).background(Color.Gray), Alignment.Center) {
        Text(name.removePrefix("@").take(1).uppercase(), color = Color.White, fontSize = 13.sp, fontWeight = FontWeight.Bold)
        AsyncImage(photo, "Foto profil", Modifier.fillMaxSize(), contentScale = ContentScale.Crop)
    }
}
