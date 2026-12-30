package com.potatube.app

import android.Manifest
import android.app.job.JobInfo
import android.app.job.JobParameters
import android.app.job.JobScheduler
import android.app.job.JobService
import android.content.ComponentName
import com.google.firebase.auth.FirebaseAuth
import com.google.firebase.firestore.FirebaseFirestore
import com.google.firebase.firestore.Query
import kotlinx.coroutines.Job
import kotlinx.coroutines.tasks.await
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

private fun show(ctx: Context, id: Int, title: String, text: String, photo: ByteArray?, room: String? = null, name: String? = null, video: String? = null) {
    val manager = ctx.getSystemService(NotificationManager::class.java)
    val channel = NotificationChannel("potatube", "Chat dan video baru", NotificationManager.IMPORTANCE_HIGH)
    channel.setSound(
        Uri.parse("android.resource://${ctx.packageName}/${R.raw.notif}"),
        AudioAttributes.Builder().setUsage(AudioAttributes.USAGE_NOTIFICATION).build(),
    )
    manager.createNotificationChannel(channel)
    val intent = Intent(ctx, MainActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_SINGLE_TOP)
        .putExtra("room", room).putExtra("name", name).putExtra("video", video)
    val builder = Notification.Builder(ctx, "potatube").setSmallIcon(android.R.drawable.stat_notify_chat)
        .setContentTitle(title).setContentText(text).setAutoCancel(true)
        .setContentIntent(PendingIntent.getActivity(ctx, id, intent, PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT))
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
                        show(ctx, room.hashCode(), "@$name", m.text, runCatching { Cloud.photo(m.uid) }.getOrNull(), room = room, name = name)
                    }
                    first = false
                    last = m?.id
                    m?.let { ctx.getSharedPreferences("bell", Context.MODE_PRIVATE).edit().putString(room, it.id).apply() }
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
                if (old != null && old != latest.url) show(ctx, followed.url.hashCode(), latest.channel, latest.title, null, video = latest.url)
                seen.edit().putString(followed.url, latest.url).apply()
            }
            delay(600_000)
        }
    }
}

/** Cek berkala (±15 menit) walau aplikasi ditutup, tanpa server. */
class NotifyJob : JobService() {
    private var job: Job? = null

    override fun onStartJob(params: JobParameters): Boolean {
        job = MainScope().launch {
            runCatching { check(applicationContext) }
            jobFinished(params, false)
        }
        return true
    }

    override fun onStopJob(params: JobParameters): Boolean {
        job?.cancel()
        return true
    }

    private suspend fun check(ctx: Context) {
        val uid = FirebaseAuth.getInstance().currentUser?.uid ?: return
        val db = FirebaseFirestore.getInstance()
        val seen = ctx.getSharedPreferences("bell", Context.MODE_PRIVATE)
        db.collection("dms").whereArrayContains("members", uid).get().await().documents.forEach { room ->
            val m = db.collection("dms/${room.id}/messages").orderBy("ts", Query.Direction.DESCENDING).limit(1)
                .get().await().documents.firstOrNull() ?: return@forEach
            val sender = m.getString("uid").orEmpty()
            val old = seen.getString(room.id, null)
            if (old != null && old != m.id && sender != uid) {
                val name = m.getString("name").orEmpty()
                show(ctx, room.id.hashCode(), "@$name", m.getString("text").orEmpty(), runCatching { Cloud.photo(sender) }.getOrNull(), room = room.id, name = name)
            }
            seen.edit().putString(room.id, m.id).apply()
        }
        db.collection("users/$uid/bell").get().await().documents.forEach { followed ->
            val url = followed.getString("url") ?: return@forEach
            val latest = runCatching { Yt.channel(url).firstOrNull() }.getOrNull() ?: return@forEach
            val old = seen.getString(url, null)
            if (old != null && old != latest.url) show(ctx, url.hashCode(), latest.channel, latest.title, null, video = latest.url)
            seen.edit().putString(url, latest.url).apply()
        }
    }

    companion object {
        fun schedule(ctx: Context) {
            val scheduler = ctx.getSystemService(JobScheduler::class.java)
            if (scheduler.getPendingJob(7) != null) return
            scheduler.schedule(
                JobInfo.Builder(7, ComponentName(ctx, NotifyJob::class.java))
                    .setRequiredNetworkType(JobInfo.NETWORK_TYPE_ANY).setPeriodic(15 * 60_000L).setPersisted(true).build(),
            )
        }
    }
}
