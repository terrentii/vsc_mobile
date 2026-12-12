package ru.mobile.mys

import android.content.Context
import com.google.android.gms.tasks.Task
import com.google.firebase.FirebaseApp
import com.google.firebase.FirebaseOptions
import com.google.firebase.messaging.FirebaseMessaging
import com.google.firebase.messaging.FirebaseMessagingService
import com.google.firebase.messaging.RemoteMessage
import kotlin.coroutines.resume
import kotlin.coroutines.resumeWithException
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.withTimeout
import kotlinx.coroutines.withTimeoutOrNull
import org.json.JSONObject
import ru.mobile.mys.central.RestClient

/**
 * Будильник через Google. Сигнал пустой: текст и отправителя Google не получает, сообщение
 * приложение забирает само. Данные проекта Firebase выдаёт сервер, поэтому свой сервер работает со своими.
 */
object Push {
    private const val KEY = "push"
    private fun prefs(ctx: Context) = ctx.getSharedPreferences("ui", Context.MODE_PRIVATE)

    private fun saved(ctx: Context) = prefs(ctx).getString(KEY, null)

    /** Телефон зарегистрирован у Google, и сервер знает его адрес. */
    fun ready(ctx: Context) = saved(ctx) != null

    /** До первого сигнала: он может прийти, когда приложение ещё не открывали. */
    fun init(ctx: Context) { saved(ctx)?.let { start(ctx, JSONObject(it)) } }

    private fun start(ctx: Context, c: JSONObject) {
        val options = FirebaseOptions.Builder().setProjectId(c.getString("project_id")).setGcmSenderId(c.getString("sender_id"))
            .setApplicationId(c.getString("app_id")).setApiKey(c.getString("api_key")).build()
        FirebaseApp.getApps(ctx).firstOrNull()?.let { if (it.options == options) return else it.delete() }
        FirebaseApp.initializeApp(ctx, options)
    }

    /** Бросает исключение, если сервер не подключён к Google или на телефоне нет его сервисов. */
    suspend fun register(ctx: Context, api: RestClient) {
        val config = api.pushConfig()
        start(ctx, config)
        api.setPushToken(withTimeout(30_000) { FirebaseMessaging.getInstance().token.wait() })
        prefs(ctx).edit().putString(KEY, config.toString()).apply()
    }

    suspend fun forget(ctx: Context, api: RestClient?) {
        if (!ready(ctx)) return
        api?.setPushToken(null)
        runCatching { withTimeoutOrNull(10_000) { FirebaseMessaging.getInstance().deleteToken().wait() } }
        prefs(ctx).edit().remove(KEY).apply()
    }

    private suspend fun <T> Task<T>.wait(): T = suspendCancellableCoroutine { c ->
        addOnCompleteListener { t -> t.exception?.let { c.resumeWithException(it) } ?: c.resume(t.result) }
    }

    class Receiver : FirebaseMessagingService() {
        /** Google даёт на работу около 20 секунд, и только пока этот вызов не вернулся. */
        override fun onMessageReceived(message: RemoteMessage) = wake()

        /** Телефон долго был без сети, и часть сигналов Google выбросил. */
        override fun onDeletedMessages() = wake()

        private fun wake() {
            if (AppGraph.foreground) return
            val opened = runBlocking { withTimeoutOrNull(18_000) { AppGraph.wake(asleep = false) } }
            if (opened == false) Notifications.newMessage(this) // закрыто ПИНом: известно только, что сообщение есть
        }

        override fun onNewToken(token: String) {
            AppGraph.scope.launch { if (AppGraph.wake(asleep = false)) AppGraph.registerPush() }
        }
    }
}
