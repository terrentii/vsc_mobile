package ru.mobile.mys.ui

import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.Crossfade
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.slideInHorizontally
import androidx.compose.animation.slideInVertically
import androidx.compose.animation.slideOutHorizontally
import androidx.compose.animation.slideOutVertically
import androidx.compose.animation.togetherWith
import android.Manifest
import android.os.Build
import androidx.activity.compose.BackHandler
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.width
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.systemBarsPadding
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.withContext
import ru.mobile.mys.AppGraph
import ru.mobile.mys.CENTRALIZED
import ru.mobile.mys.DECENTRALIZED
import ru.mobile.mys.R
import androidx.compose.foundation.Image
import androidx.compose.foundation.layout.size
import androidx.compose.ui.res.painterResource

private const val TWO_PANE_DP = 600
private val LIST_PANE = 360.dp

private sealed interface Screen {
    /** Насколько экран далеко от главного: от этого зависит, в какую сторону он въезжает. */
    val depth: Int get() = when (this) { Main -> 0; P2P, Settings -> 1; is Search -> if (conversationId == null) 1 else 3; is Chat, Mesh -> 2; is RoomSettings -> 3 }

    data object Main : Screen
    data object P2P : Screen
    /** [at] — сообщение, к которому прокрутить; [found] — открыли из общего поиска, туда и вернёмся. */
    data class Chat(val conversationId: Long, val mode: String, val at: Long? = null, val found: Boolean = false) : Screen
    data class Search(val mode: String, val conversationId: Long? = null) : Screen
    data object Settings : Screen
    data object Mesh : Screen
    data class RoomSettings(val conversationId: Long, val fromChat: Boolean) : Screen
}

@Composable
fun Root() {
    Box(Modifier.fillMaxSize().background(colors.bar).systemBarsPadding().closesKeyboard()) {
        var tried by remember { mutableStateOf(false) }
        LaunchedEffect(Unit) {
            withContext(Dispatchers.IO) { AppGraph.openWithoutPin() }
            tried = true
        }
        // Пока хранилище открывается само, экран пустой: иначе мелькнул бы вопрос про ПИН
        if (tried || AppGraph.vault != null) {
            Crossfade(AppGraph.vault == null, label = "lock") { locked -> if (locked) UnlockScreen() else Unlocked() }
        }
        ErrorBanner(Modifier.align(Alignment.BottomCenter).imePadding())
    }
}

@Composable
private fun Unlocked() {
    var screen by remember { mutableStateOf<Screen>(Screen.Main) }
    var query by remember { mutableStateOf("") }
    fun search(where: Screen.Search) { query = ""; screen = where }
    fun back() {
        screen = when (val s = screen) {
            is Screen.RoomSettings -> if (s.fromChat) Screen.Chat(s.conversationId, CENTRALIZED) else Screen.Main
            is Screen.Search -> if (s.conversationId == null) Screen.Main else Screen.Chat(s.conversationId, s.mode)
            is Screen.Chat -> if (s.found) Screen.Search(s.mode) else if (s.mode == DECENTRALIZED) Screen.P2P else Screen.Main
            Screen.Mesh -> Screen.P2P
            else -> Screen.Main
        }
    }
    BackHandler(screen != Screen.Main) { back() }
    BiometricOffer()
    BatteryOffer()
    // Скриншоты — только по настройке и только пока хранилище открыто (замок вернёт FLAG_SECURE)
    val window = androidx.activity.compose.LocalActivity.current?.window
    androidx.compose.runtime.DisposableEffect(AppGraph.screenshots) {
        val secure = android.view.WindowManager.LayoutParams.FLAG_SECURE
        if (AppGraph.screenshots) window?.clearFlags(secure) else window?.addFlags(secure)
        onDispose { window?.addFlags(secure) }
    }
    val focus = androidx.compose.ui.platform.LocalFocusManager.current
    LaunchedEffect(AppGraph.opening) {
        val id = AppGraph.opening ?: return@LaunchedEffect
        focus.clearFocus()
        AppGraph.opening = null
        withContext(Dispatchers.IO) { AppGraph.vault?.conversations?.get(id) }?.let { screen = Screen.Chat(id, it.mode) }
    }
    val notify = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) {}
    LaunchedEffect(Unit) { if (Build.VERSION.SDK_INT >= 33) notify.launch(Manifest.permission.POST_NOTIFICATIONS) }
    val inP2P = screen.let { it == Screen.P2P || it == Screen.Mesh || (it is Screen.Chat && it.mode == DECENTRALIZED) || (it is Screen.Search && it.mode == DECENTRALIZED) }
    val selected = (screen as? Screen.Chat)?.conversationId

    @Composable
    fun Lists(p2p: Boolean) = if (p2p) P2PScreen({ screen = Screen.Main }, { screen = Screen.Chat(it, DECENTRALIZED) }, { screen = Screen.Mesh }, selected)
    else CenterScreen({ screen = Screen.Chat(it, CENTRALIZED) }, { search(Screen.Search(CENTRALIZED)) }, { screen = Screen.Settings }, { screen = Screen.P2P }, { screen = Screen.RoomSettings(it, false) }, selected)

    @Composable
    fun Content(s: Screen, wide: Boolean) = when (s) {
        Screen.Main, Screen.P2P -> if (wide) EmptyPane() else Lists(s == Screen.P2P) // по самому экрану, а не по текущему: уходящий дорисовывается прежним
        is Screen.Chat -> ChatScreen(s.conversationId, s.mode, onBack = if (wide) null else ({ back() }), onOpen = { screen = Screen.Chat(it, CENTRALIZED) },
            onRoomSettings = { screen = Screen.RoomSettings(s.conversationId, true) }, at = s.at, onSearch = { search(Screen.Search(s.mode, s.conversationId)) })
        is Screen.Search -> SearchScreen(s.mode, s.conversationId, query, { query = it }, { back() }) { id, at -> screen = Screen.Chat(id, s.mode, at, found = s.conversationId == null) }
        Screen.Settings -> SettingsScreen { back() }
        Screen.Mesh -> MeshScreen { back() }
        is Screen.RoomSettings -> RoomSettingsScreen(s.conversationId, onBack = { back() }, onGone = { screen = Screen.Main })
    }
    // Планшет, развёрнутый складной, альбомная ориентация: список слева, чат справа
    if (LocalConfiguration.current.screenWidthDp >= TWO_PANE_DP) {
        Row(Modifier.fillMaxSize()) {
            Box(Modifier.width(LIST_PANE).fillMaxHeight()) { Lists(inP2P) }
            Box(Modifier.width(EDGE).fillMaxHeight().background(colors.ink))
            AnimatedContent(screen, Modifier.weight(1f), transitionSpec = { fadeIn(tween(180)) togetherWith fadeOut(tween(120)) }, label = "pane") { Content(it, true) }
        }
        return
    }
    // Вглубь — въезд справа, назад — слева; прежний экран слегка сдвигается и гаснет
    AnimatedContent(screen, transitionSpec = {
        val dir = if (targetState.depth >= initialState.depth) 1 else -1
        (slideInHorizontally(tween(240)) { it * dir / 4 } + fadeIn(tween(240))) togetherWith
            (slideOutHorizontally(tween(200)) { -it * dir / 8 } + fadeOut(tween(160)))
    }, label = "screen") { Content(it, false) }
}

/** ПИН только что поставили и есть датчик — предложить вход по отпечатку (один раз). */
@Composable
private fun BiometricOffer() {
    if (!AppGraph.offerBiometric) return
    val activity = androidx.activity.compose.LocalActivity.current as androidx.fragment.app.FragmentActivity
    Overlay("Вход по отпечатку", onDismiss = { AppGraph.offerBiometric = false }) {
        T("Открывать приложение отпечатком? ПИН-код тоже будет подходить.", color = colors.muted)
        BrutalButton("Включить", Modifier.fillMaxWidth(), Variant.Primary) {
            AppGraph.offerBiometric = false
            enableBiometric(activity) { err -> if (err != null) AppGraph.errors.tryEmit(err) }
        }
    }
}

@Composable
private fun BatteryOffer() {
    if (!AppGraph.askBattery) return
    val ctx = androidx.compose.ui.platform.LocalContext.current
    Overlay("Работа в фоне", onDismiss = { AppGraph.batteryAnswered() }) {
        T("Телефон усыпляет приложения, и сообщения приходят с опозданием. Разрешите МЫСу работать в фоне, и они будут приходить сразу.", color = colors.muted)
        BrutalButton("Разрешить", Modifier.fillMaxWidth(), Variant.Primary) { AppGraph.batteryAnswered(); ru.mobile.mys.KeepAlive.askAllowed(ctx) }
    }
}

/** Правая панель, пока ничего не открыто. */
@Composable
private fun EmptyPane() = Blueprint(Modifier.fillMaxSize().background(colors.sheet)) {
    Column(Modifier.fillMaxSize(), verticalArrangement = Arrangement.spacedBy(12.dp, Alignment.CenterVertically), horizontalAlignment = Alignment.CenterHorizontally) {
        Image(painterResource(R.drawable.mys), null, Modifier.size(72.dp))
        T("Выберите чат", size = 22, upper = true)
    }
}

/** Последняя ошибка на 4 с внизу экрана. */
@Composable
private fun ErrorBanner(modifier: Modifier) {
    var text by remember { mutableStateOf<String?>(null) }
    LaunchedEffect(Unit) { AppGraph.errors.collect { text = it } }
    LaunchedEffect(text) { if (text != null) { delay(4_000); text = null } }
    var last by remember { mutableStateOf("") }
    text?.let { last = it }
    AnimatedVisibility(text != null, modifier, enter = slideInVertically { it } + fadeIn(), exit = slideOutVertically { it } + fadeOut()) {
        Box(Modifier.padding(start = 16.dp, end = 16.dp, bottom = 90.dp).blockShadow(colors.fill).background(colors.bar).border(EDGE, colors.barInk).padding(horizontal = 18.dp, vertical = 10.dp)) {
            T(last, color = colors.barInk)
        }
    }
}
