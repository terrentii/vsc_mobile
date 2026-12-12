package ru.mobile.mys

import android.annotation.SuppressLint
import android.app.AlarmManager
import android.app.PendingIntent
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.net.ConnectivityManager
import android.net.Network
import android.net.Uri
import android.os.PowerManager
import android.os.SystemClock
import android.provider.Settings
import kotlinx.coroutines.launch
import kotlinx.coroutines.withTimeoutOrNull

/**
 * Связь «Центра» без push-сервиса. При погасшем экране CPU засыпает: кадр /ws может
 * повиснуть необработанным, а тихо умершее соединение — не переподключиться до
 * пробуждения. Поэтому: короткий wakelock на каждый кадр, будильник раз в ~15 мин
 * (страховка от тихо умершего соединения) и досинхронизация при возврате сети.
 * Будильник переживает и убитый процесс, а после перезагрузки и обновления ставится заново.
 */
object KeepAlive {
    private const val INTERVAL_MS = 15 * 60_000L // реже — дешевле; живой /ws и так приносит всё сразу
    private const val KEY = "keepalive" // вне хранилища: будильнику нужно знать это, пока оно закрыто
    private var lock: PowerManager.WakeLock? = null
    private var netCallback: ConnectivityManager.NetworkCallback? = null

    /** Не спать [ms] — успеть разобрать кадр, записать и показать уведомление. */
    @Synchronized
    fun brief(ctx: Context, ms: Long = 5_000) {
        val l = lock ?: ctx.getSystemService(PowerManager::class.java)
            .newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, "mys:central").apply { setReferenceCounted(false) }
            .also { lock = it }
        l.acquire(ms) // с таймаутом: не держим дольше, даже если забыли отпустить
    }

    private fun prefs(ctx: Context) = ctx.getSharedPreferences("ui", Context.MODE_PRIVATE)

    fun start(ctx: Context) {
        prefs(ctx).edit().putBoolean(KEY, true).apply()
        schedule(ctx)
        if (netCallback != null) return
        val cb = object : ConnectivityManager.NetworkCallback() {
            private var first = true
            override fun onAvailable(network: Network) {
                if (first) first = false else wake(ctx) // первый вызов — о сети, которая уже была
            }
        }
        runCatching { ctx.getSystemService(ConnectivityManager::class.java).registerDefaultNetworkCallback(cb) }
            .onSuccess { netCallback = cb }
    }

    fun stop(ctx: Context) {
        prefs(ctx).edit().putBoolean(KEY, false).apply()
        ctx.getSystemService(AlarmManager::class.java).cancel(alarm(ctx))
        netCallback?.let { runCatching { ctx.getSystemService(ConnectivityManager::class.java).unregisterNetworkCallback(it) } }
        netCallback = null
    }

    private fun schedule(ctx: Context) {
        // неточный будильник, разрешённый в Doze: особого разрешения на точные не нужно
        ctx.getSystemService(AlarmManager::class.java).setAndAllowWhileIdle(
            AlarmManager.ELAPSED_REALTIME_WAKEUP, SystemClock.elapsedRealtime() + INTERVAL_MS, alarm(ctx),
        )
    }

    private fun alarm(ctx: Context): PendingIntent = PendingIntent.getBroadcast(
        ctx, 0, Intent(ctx, Receiver::class.java), PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT,
    )

    private fun wake(ctx: Context) { AppGraph.scope.launch { AppGraph.wake() } }

    /** Система усыпляет приложение вместе с сетью, пока человек не разрешил ему работать в фоне. */
    fun allowed(ctx: Context) = ctx.getSystemService(PowerManager::class.java).isIgnoringBatteryOptimizations(ctx.packageName)

    @SuppressLint("BatteryLife") // постоянная связь — как раз тот случай, ради которого это разрешение есть
    fun askAllowed(ctx: Context) {
        val uri = Uri.parse("package:" + ctx.packageName)
        runCatching { ctx.startActivity(Intent(Settings.ACTION_REQUEST_IGNORE_BATTERY_OPTIMIZATIONS, uri)) }
            .onFailure { runCatching { ctx.startActivity(Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS, uri)) } }
    }

    /** Будильник, перезагрузка, обновление приложения. */
    class Receiver : BroadcastReceiver() {
        override fun onReceive(ctx: Context, intent: Intent) {
            if (!prefs(ctx).getBoolean(KEY, false)) return
            schedule(ctx)
            val pending = goAsync()
            AppGraph.scope.launch {
                try {
                    // дольше система ждать приёмник не станет; начатое доделает служба
                    val opened = withTimeoutOrNull(9_000) { AppGraph.wake() }
                    if (opened == false) { stop(ctx); Notifications.locked(ctx) }
                } finally { pending.finish() }
            }
        }
    }
}
