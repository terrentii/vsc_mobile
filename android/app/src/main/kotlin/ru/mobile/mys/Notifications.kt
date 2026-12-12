package ru.mobile.mys

import android.Manifest
import android.annotation.SuppressLint
import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import androidx.core.app.NotificationCompat
import androidx.core.app.NotificationManagerCompat
import androidx.core.content.ContextCompat

/**
 * По умолчанию уведомления без содержимого — только факт. С настройкой «текст в
 * уведомлениях» — беседа и сообщение; на экране блокировки всё равно только факт.
 */
object Notifications {
    private const val CH_SERVICE = "service"
    private const val CH_MESSAGES = "messages"
    const val ID_SERVICE = 1
    private const val ID_MESSAGE = 2
    private const val ID_LOCKED = 3
    const val EXTRA_CHAT = "chat"

    fun init(ctx: Context) {
        val nm = ctx.getSystemService(NotificationManager::class.java)
        nm.createNotificationChannel(NotificationChannel(CH_SERVICE, "Связь", NotificationManager.IMPORTANCE_MIN))
        nm.createNotificationChannel(NotificationChannel(CH_MESSAGES, "Сообщения", NotificationManager.IMPORTANCE_DEFAULT))
    }

    fun service(ctx: Context): Notification = NotificationCompat.Builder(ctx, CH_SERVICE)
        .setSmallIcon(R.drawable.ic_stat)
        .setContentTitle("МЫС на связи")
        .setOngoing(true)
        .setContentIntent(openApp(ctx))
        .build()

    class Preview(val title: String, val text: String)

    private fun denied(ctx: Context) = android.os.Build.VERSION.SDK_INT >= 33 &&
        ContextCompat.checkSelfPermission(ctx, Manifest.permission.POST_NOTIFICATIONS) != PackageManager.PERMISSION_GRANTED

    /** Телефон перезагрузили, а хранилище закрыто ПИНом: без него сообщения не забрать. */
    @SuppressLint("MissingPermission")
    fun locked(ctx: Context) {
        if (denied(ctx)) return
        NotificationManagerCompat.from(ctx).notify(ID_LOCKED, NotificationCompat.Builder(ctx, CH_MESSAGES).setSmallIcon(R.drawable.ic_stat)
            .setContentTitle("МЫС закрыт").setContentText("Введите ПИН-код, чтобы получать сообщения").setAutoCancel(true).setContentIntent(openApp(ctx)).build())
    }

    /** Открыли приложение — просьба ввести ПИН больше не нужна; открыли чат — его уведомление тоже. */
    fun seen(ctx: Context, conversationId: Long? = null) = NotificationManagerCompat.from(ctx).run {
        cancel(ID_LOCKED)
        if (conversationId != null) { cancel(ID_MESSAGE); cancel(idOf(conversationId)) }
    }

    private fun idOf(conversationId: Long) = ID_MESSAGE + 1000 + (conversationId % 100_000).toInt()

    @SuppressLint("MissingPermission")
    fun newMessage(ctx: Context, conversationId: Long? = null, preview: Preview? = null) {
        if (denied(ctx)) return
        val bare = NotificationCompat.Builder(ctx, CH_MESSAGES)
            .setSmallIcon(R.drawable.ic_stat)
            .setContentTitle("Новое сообщение")
            .setAutoCancel(true)
            .setVisibility(NotificationCompat.VISIBILITY_PUBLIC) // содержимого нет — скрывать нечего
            .setContentIntent(openApp(ctx, conversationId))
            .build()
        if (preview == null || conversationId == null) {
            NotificationManagerCompat.from(ctx).notify(ID_MESSAGE, bare)
            return
        }
        val n = NotificationCompat.Builder(ctx, CH_MESSAGES)
            .setSmallIcon(R.drawable.ic_stat)
            .setContentTitle(preview.title)
            .setContentText(preview.text)
            .setStyle(NotificationCompat.BigTextStyle().bigText(preview.text))
            .setAutoCancel(true)
            .setVisibility(NotificationCompat.VISIBILITY_PRIVATE)
            .setPublicVersion(bare) // экран блокировки — без текста
            .setContentIntent(openApp(ctx, conversationId))
            .build()
        // своё уведомление на беседу: новое сообщение заменяет прежнее из той же беседы
        NotificationManagerCompat.from(ctx).notify(idOf(conversationId), n)
    }

    private fun openApp(ctx: Context, conversationId: Long? = null): PendingIntent = PendingIntent.getActivity(
        ctx, conversationId?.let(::idOf) ?: 0,
        Intent(ctx, MainActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_SINGLE_TOP).apply { conversationId?.let { putExtra(EXTRA_CHAT, it) } },
        PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT,
    )
}
