package ru.mobile.mys

import android.content.Intent
import android.os.Bundle
import android.view.WindowManager
import androidx.activity.SystemBarStyle
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.compose.foundation.isSystemInDarkTheme
import androidx.fragment.app.FragmentActivity
import ru.mobile.mys.ui.MysTheme
import ru.mobile.mys.ui.Root

/** FragmentActivity — для BiometricPrompt. FLAG_SECURE: нет скриншотов и превью в «Недавних». */
class MainActivity : FragmentActivity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        // До Android 15 система иначе сжимает окно под клавиатуру сама, рывком. Полосы тёмные в обеих темах
        SystemBarStyle.dark(android.graphics.Color.TRANSPARENT).let { enableEdgeToEdge(it, it) }
        super.onCreate(savedInstanceState)
        if (savedInstanceState == null) openChat(intent) // при пересоздании экрана намерение прежнее
        window.setFlags(WindowManager.LayoutParams.FLAG_SECURE, WindowManager.LayoutParams.FLAG_SECURE)
        setContent {
            AppGraph.systemDark = isSystemInDarkTheme()
            MysTheme(AppGraph.dark) { Root() }
        }
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        openChat(intent)
    }

    private fun openChat(intent: Intent) {
        intent.getLongExtra(Notifications.EXTRA_CHAT, 0).takeIf { it != 0L }?.let { AppGraph.opening = it }
    }

    override fun onStart() {
        super.onStart()
        AppGraph.checkAutoLock()
        AppGraph.foreground = true
        AppGraph.returned()
    }

    override fun onStop() {
        AppGraph.foreground = false
        AppGraph.touch() // отсчёт автоблокировки — с момента ухода с экрана
        super.onStop()
    }

    override fun onUserInteraction() {
        super.onUserInteraction()
        AppGraph.touch()
    }
}
