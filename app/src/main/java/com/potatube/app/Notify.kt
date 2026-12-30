package com.potatube.app

import android.Manifest
import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.graphics.BitmapFactory
import android.media.AudioAttributes
import android.net.Uri
import android.os.Build
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.runtime.*
import androidx.compose.ui.platform.LocalContext
import kotlinx.coroutines.MainScope
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch

var dmTarget by mutableStateOf<Pair<String, String>?>(null)
var goShorts by mutableStateOf(false)

private fun show(ctx: Context, id: Int, title: String, text: String, photo: ByteArray?) {
    val manager = ctx.getSystemService(NotificationManager::class.java)
    val channel = NotificationChannel("potatube", "Chat dan video baru", NotificationManager.IMPORTANCE_HIGH)
    channel.setSound(
        Uri.parse("android.resource://${ctx.packageName}/${R.raw.notif}"),
        AudioAttributes.Builder().setUsage(AudioAttributes.USAGE_NOTIFICATION).build(),
    )
    manager.createNotificationChannel(channel)
    val intent = Intent(ctx, MainActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_SINGLE_TOP)
    val builder = Notification.Builder(ctx, "potatube").setSmallIcon(android.R.drawable.stat_notify_chat)
        .setContentTitle(title).setContentText(text).setAutoCancel(true)
        .setContentIntent(PendingIntent.getActivity(ctx, id, intent, PendingIntent.FLAG_IMMUTABLE))
    photo?.let { builder.setLargeIcon(BitmapFactory.decodeByteArray(it, 0, it.size)) }
    runCatching { manager.notify(id, builder.build()) }
}

/** Notifikasi pesan pribadi dan video baru, selama aplikasi masih hidup. */
@Composable
fun Notifier() {
    val ctx = LocalContext.current.applicationContext
    val ask = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) {}
    LaunchedEffect(Unit) { if (Build.VERSION.SDK_INT >= 33) ask.launch(Manifest.permission.POST_NOTIFICATIONS) }
    val me = Cloud.me ?: return

    var rooms by remember(me.uid) { mutableStateOf(emptyList<Pair<String, String>>()) }
    DisposableEffect(me.uid) {
        val registration = Cloud.dms { rooms = it }
        onDispose { registration.remove() }
    }
    rooms.forEach { (room, name) ->
        key(room) {
            DisposableEffect(room) {
                val scope = MainScope()
                var first = true
                var last: String? = null
                val registration = Cloud.listen("dms/$room/messages") { list ->
                    val m = list.firstOrNull()
                    if (!first && m != null && m.id != last && m.uid != me.uid) scope.launch {
                        show(ctx, room.hashCode(), "@$name", m.text, runCatching { Cloud.photo(m.uid) }.getOrNull())
                    }
                    first = false
                    last = m?.id
                }
                onDispose { registration.remove(); scope.cancel() }
            }
        }
    }

    val bells by rememberUpdatedState(Cloud.library["bell"].orEmpty())
    LaunchedEffect(me.uid) {
        val seen = ctx.getSharedPreferences("bell", Context.MODE_PRIVATE)
        while (true) {
            delay(15_000)
            bells.forEach { followed ->
                val latest = runCatching { Yt.channel(followed.url).firstOrNull() }.getOrNull() ?: return@forEach
                val old = seen.getString(followed.url, null)
                if (old != null && old != latest.url) show(ctx, followed.url.hashCode(), latest.channel, latest.title, null)
                seen.edit().putString(followed.url, latest.url).apply()
            }
            delay(600_000)
        }
    }
}
