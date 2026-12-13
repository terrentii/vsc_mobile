package ru.mobile.mys.ui

import kotlinx.coroutines.launch
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.width
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.ui.platform.LocalClipboardManager
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.draw.drawWithContent
import androidx.compose.ui.composed
import androidx.compose.animation.core.LinearEasing
import androidx.compose.animation.core.tween
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.rememberInfiniteTransition
import android.os.Build
import androidx.activity.compose.BackHandler
import androidx.compose.runtime.DisposableEffect
import androidx.compose.foundation.layout.height
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.expandVertically
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.shrinkVertically
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.RowScope
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.geometry.Size
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.layout.size
import androidx.compose.ui.unit.DpSize
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.layout.AlignmentLine
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.layout.LastBaseline
import androidx.compose.ui.layout.Layout
import androidx.compose.ui.text.TextLayoutResult
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.unit.dp
import java.time.Instant
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.withContext
import ru.mobile.mys.AppGraph
import ru.mobile.mys.DECENTRALIZED
import ru.mobile.mys.central.Attachment
import ru.mobile.mys.central.ReplyRef
import ru.mobile.mys.storage.Message

private val TIME = DateTimeFormatter.ofPattern("HH:mm").withZone(ZoneId.systemDefault())

@OptIn(ExperimentalFoundationApi::class)
@Composable
fun ChatScreen(conversationId: Long, mode: String, onBack: (() -> Unit)?, onOpen: (Long) -> Unit = {}, onRoomSettings: (() -> Unit)? = null,
    /** Сообщение, к которому прокрутить: пришли из поиска. */
    at: Long? = null, onSearch: () -> Unit = {},
) {
    val c = colors
    val vault = AppGraph.vault ?: return
    val ctx = LocalContext.current
    val p2p = mode == DECENTRALIZED
    val tick = AppGraph.tick.intValue
    var messages by remember { mutableStateOf(emptyList<Message>()) }
    var title by remember { mutableStateOf("") }
    val compose = remember(conversationId) { ComposerState(conversationId) }
    var menuFor by remember { mutableStateOf<Message?>(null) }
    var deleting by remember { mutableStateOf(emptyList<Message>()) }
    var viewing by remember { mutableStateOf<Pair<Message, Attachment?>?>(null) }
    var forwarding by remember { mutableStateOf(emptyList<Message>()) }
    var selected by remember { mutableStateOf<Set<Long>?>(null) } // null — не выбираем
    var chatMenu by remember { mutableStateOf(false) }
    var scheduled by remember { mutableStateOf(false) }
    var renewing by remember { mutableStateOf(false) }
    var flash by remember { mutableStateOf<Long?>(null) }
    val haptic = LocalHapticFeedback.current
    val clipboard = LocalClipboardManager.current
    val scope = rememberCoroutineScope()
    var saving by remember { mutableStateOf<(suspend (java.io.OutputStream) -> Unit)?>(null) }
    val list = rememberLazyListState()

    LaunchedEffect(conversationId, tick) {
        withContext(Dispatchers.IO) {
            title = vault.conversations.get(conversationId)?.title ?: ""
            messages = vault.messages.list(conversationId)
        }
    }
    // Правки и удаления, случившиеся без нас, видны только при сверке с сервером
    val live = !p2p && tick.let { AppGraph.central?.liveConnected == true }
    LaunchedEffect(conversationId, live) { if (live) { runCatching { AppGraph.central?.refresh(conversationId) }; AppGraph.changed() } }
    DisposableEffect(conversationId) { onDispose { VoicePlayer.stop() } }
    LaunchedEffect(conversationId, AppGraph.foreground) { ru.mobile.mys.Notifications.seen(ctx, conversationId) }
    // Список перевёрнут (reverseLayout): низ — новейшее, и докачка картинок выше его не сдвигает.
    // Новое сообщение: если были внизу — остаёмся внизу; к своему спускаемся всегда.
    LaunchedEffect(messages.lastOrNull()?.id) { if (list.firstVisibleItemIndex <= 1 || messages.lastOrNull()?.direction == "out") list.animateScrollToItem(0) }
    val entries = remember(messages) { chatEntries(messages).asReversed() }
    // «↓ вниз»: показываем, когда ушли от низа; счётчик — новые входящие с тех пор
    val away by remember { derivedStateOf { list.firstVisibleItemIndex > 2 } }
    var seenUpTo by remember { mutableLongStateOf(Long.MAX_VALUE) }
    LaunchedEffect(away, messages.lastOrNull()?.id) { if (!away) seenUpTo = messages.lastOrNull()?.id ?: 0L }
    val unread = if (away) messages.count { it.id > seenUpTo && it.direction == "in" } else 0
    fun jumpTo(target: Message) = scope.launch {
        val i = entries.indexOfFirst { it is MsgEntry && it.m.id == target.id }
        if (i < 0) return@launch
        list.animateScrollToItem(i)
        flash = target.id
        kotlinx.coroutines.delay(1_400)
        if (flash == target.id) flash = null
    }
    LaunchedEffect(messages.isEmpty()) { messages.find { it.id == at }?.let { jumpTo(it) } }
    // «Центр»: комната глазами пользователя (диалог, своё название, аватар, собеседник)
    val meta = if (p2p) null else AppGraph.central?.metas?.collectAsState()?.value?.get(conversationId)
    val dialog = meta?.isDialog == true
    var lastRead by remember { mutableLongStateOf(0L) }
    LaunchedEffect(messages.lastOrNull()?.id, meta?.id) {
        if (meta == null || meta.role == "invited" || !AppGraph.foreground) return@LaunchedEffect
        val wire = messages.filter { it.direction == "in" }.mapNotNull { it.wireSeq }.maxOrNull() ?: return@LaunchedEffect
        if (wire > lastRead) { lastRead = wire; AppGraph.central?.markRead(conversationId, wire) }
    }

    val session = AppGraph.central?.session
    val me = session?.username
    fun nameOf(login: String) = meta?.names?.get(login) ?: login
    val saveLauncher = rememberLauncherForActivityResult(ActivityResultContracts.CreateDocument("*/*")) { uri ->
        val write = saving
        saving = null
        if (uri != null && write != null) AppGraph.run { ctx.contentResolver.openOutputStream(uri)?.use { write(it) }; AppGraph.errors.tryEmit("Сохранено") }
    }
    fun save(name: String, mime: String, write: suspend (java.io.OutputStream) -> Unit) {
        if (Build.VERSION.SDK_INT >= 29) AppGraph.run { saveToDevice(ctx, name, mime, write); AppGraph.errors.tryEmit("Сохранено") }
        else { saving = write; saveLauncher.launch(name) }
    }
    fun save(m: Message, files: List<Attachment>) {
        if (files.isEmpty()) return m.body?.let { b -> save(m.filename ?: "file", m.mimeType ?: "application/octet-stream") { it.write(b) } } ?: Unit
        // До Android 10 место выбирает человек, поэтому альбом сохраняем по одному файлу через просмотр
        for (a in if (Build.VERSION.SDK_INT >= 29) files else files.take(1)) save(a.name, a.mime) { out ->
            AppGraph.central!!.run { api().download(mediaUrl(conversationId, a.file), out) }
        }
    }
    fun toggle(m: Message) { selected = selected?.let { if (m.id in it) it - m.id else it + m.id }?.ifEmpty { null } }
    val chosen = selected?.let { ids -> messages.filter { it.id in ids } }.orEmpty()
    fun hold(m: Message) {
        haptic.performHapticFeedback(HapticFeedbackType.LongPress)
        if (selected != null) toggle(m) else menuFor = m
    }
    val actions = MessageActions({ m, a -> viewing = m to a }, { m, a -> save(m, listOf(a)) }, ::nameOf,
        { m, run -> if (selected != null) toggle(m) else run() }, ::hold)
    val canPin = dialog || (meta?.creator != null && meta.creator == me)
    val pins = remember(messages) { if (p2p) emptyList() else messages.filter { it.pinned }.asReversed() }
    var pinAt by remember(pins.size) { mutableStateOf(0) }
    BackHandler(selected != null) { selected = null }

    Box(Modifier.fillMaxSize().background(c.sheet)) {
        // Только переписка: меню и просмотр фото поверх неё от клавиатуры не двигаются
        Column(Modifier.fillMaxSize().imePadding()) {
            val shownTitle = meta?.title ?: title.ifEmpty { if (p2p) "Канал" else "Комната" }
            if (selected != null) Row(
                Modifier.fillMaxWidth().background(c.tint).underline(c.ink).height(62.dp).padding(horizontal = 6.dp), verticalAlignment = Alignment.CenterVertically,
            ) {
                IconButton(Ico.Close, "Отменить") { selected = null }
                T(if (chosen.isEmpty()) "Выберите сообщения" else plural(chosen.size, "сообщение", "сообщения", "сообщений"), Modifier.weight(1f), size = 19, maxLines = 1)
                if (chosen.isNotEmpty()) IconButton(Ico.Forward, "Переслать") { forwarding = chosen }
                if (chosen.isNotEmpty() && chosen.all { it.direction == "out" }) IconButton(Ico.Trash, "Удалить", color = c.warn) { deleting = chosen }
            } else TopBar(
                shownTitle, onBack,
                subtitle = {
                    when {
                        p2p -> PeerStatus(conversationId)
                        dialog -> DialogStatus(conversationId, meta?.peerOnline == true)
                    }
                },
                leading = { if (p2p) Monogram(shownTitle, 40.dp) else RoomAvatar(conversationId, meta?.avatarRev ?: 0, shownTitle, 40.dp) },
                onTitle = onRoomSettings.takeIf { !p2p },
            ) {
                if (p2p) IconButton(Ico.Search, "Найти в переписке", onClick = onSearch)
                else if (onRoomSettings != null) IconButton(Ico.More, "Ещё") { chatMenu = true }
            }
            AnimatedVisibility(meta?.dialogProposedBy != null && !dialog, enter = expandVertically() + fadeIn(), exit = shrinkVertically() + fadeOut()) {
                val m = meta ?: return@AnimatedVisibility
                val mine = m.dialogProposedBy == AppGraph.central?.session?.username
                Bar {
                    T(
                        when {
                            mine && m.pendingInvite -> "Приглашение отправлено. Писать можно, когда его примут"
                            mine -> "Вы предложили сделать комнату диалогом"
                            m.role == "invited" -> "${m.dialogProposedBy} хочет написать вам"
                            else -> "${m.dialogProposedBy} предлагает сделать комнату диалогом"
                        },
                        Modifier.weight(1f), size = 16,
                    )
                    fun act(action: String) = AppGraph.run {
                        if (AppGraph.central?.roomOp(conversationId) { dialogAction(it, action) } == null) {
                            withContext(Dispatchers.Main) { onBack?.invoke() }
                        }
                    }
                    if (!mine) BrutalButton("Принять", small = true, variant = Variant.Primary) { act("accept") }
                    BrutalButton(if (mine) "Отозвать" else "Отклонить", small = true) { act("decline") }
                }
            }
            AnimatedVisibility(p2p && AppGraph.online[conversationId] != true, enter = expandVertically() + fadeIn(), exit = shrinkVertically() + fadeOut()) {
                ConnectBar(conversationId) { renewing = true }
            }
            pins.getOrNull(pinAt)?.let { pin ->
                Row(
                    Modifier.fillMaxWidth().background(panel).underline(c.ink, 1.dp).clickable { jumpTo(pin); pinAt = (pinAt + 1) % pins.size }.padding(horizontal = 18.dp, vertical = 10.dp),
                    verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(10.dp),
                ) {
                    Icon(Ico.Pin, size = 16.dp, color = c.blue)
                    T(preview(pin), Modifier.weight(1f), size = 16, maxLines = 1)
                    if (pins.size > 1) T("${pinAt + 1} из ${pins.size}", size = 14, color = c.muted)
                }
            }

            Box(Modifier.weight(1f).fillMaxWidth()) {
                val bubbles = p2p || dialog
                Desk(bubbles) {
                    LazyColumn(
                        Modifier.fillMaxSize().testTag("messages"), state = list, reverseLayout = true, contentPadding = PaddingValues(start = 14.dp, end = 14.dp, top = 8.dp, bottom = 16.dp),
                    ) {
                        items(entries, key = { it.key }) { e ->
                            when (e) {
                                is DayEntry -> DaySeparator(e.day)
                                is MsgEntry -> {
                                    val m = e.m
                                    val wire = m.wireSeq
                                    val hold = Modifier.combinedClickable(remember { MutableInteractionSource() }, null, onClick = { toggle(m) }, onLongClick = { hold(m) })
                                    val quote = {
                                        messages.find { it.wireSeq != null && it.wireSeq == m.more.replyId }?.let { jumpTo(it) } ?: AppGraph.errors.tryEmit("Сообщение удалено")
                                        Unit
                                    }
                                    val lit = flash == m.id || selected?.contains(m.id) == true
                                    Box(Modifier.animateItem()) {
                                        SwipeToReply(enabled = !p2p && wire != null && selected == null && meta?.pendingInvite != true, onReply = { compose.cancelEditIfAny(); compose.reply = replyTo(m) }) {
                                            if (bubbles) Bubble(m, e.first, read = dialog && wire != null && wire <= (meta?.peerRead ?: 0), lit, hold, quote, actions)
                                            else RoomMessage(m, e.first, meta, lit, hold, quote, actions)
                                        }
                                    }
                                }
                            }
                        }
                    }
                }
                ScrollDownButton(away, unread) { scope.launch { list.animateScrollToItem(0) } }
            }

            if (selected == null) Composer(compose, p2p, locked = meta?.pendingInvite == true, meta?.names.orEmpty()) { if (dialog) AppGraph.central?.typing(conversationId) }
        }

        menuFor?.let { m ->
            val wire = m.wireSeq
            val own = !p2p && m.direction == "out" && wire != null
            val files = m.more.attachments.filter { !it.missing }
            val gif = files.firstOrNull { it.kind in setOf("gif", "video") && it.size < 20 * 1024 * 1024 }
            val text = if (m.kind == "text") m.body?.decodeToString().orEmpty() else ""
            BottomMenu(buildList {
                if (!p2p && wire != null && meta?.pendingInvite != true) add(MenuAction(Ico.Reply, "Ответить") { compose.cancelEditIfAny(); compose.reply = replyTo(m) })
                if (own && m.more.poll == null) add(MenuAction(Ico.Edit, "Изменить") { compose.edit(m) })
                if (text.isNotEmpty()) add(MenuAction(Ico.Copy, "Копировать") { clipboard.setText(androidx.compose.ui.text.AnnotatedString(text)) })
                if (m.kind != "text" || (wire != null && files.isNotEmpty())) add(MenuAction(Ico.Save, if (files.size > 1) "Сохранить альбом" else "Сохранить") { save(m, files) })
                if (wire != null && gif != null) add(MenuAction(Ico.Gif, "Добавить в мои GIF") {
                    AppGraph.run { AppGraph.central?.api()?.saveGif(wire, gif.file); AppGraph.errors.tryEmit("Добавлено в «Мои GIF»") }
                })
                if (!p2p && wire != null) add(MenuAction(Ico.Forward, "Переслать") { forwarding = listOf(m) })
                if (!p2p && wire != null && canPin) add(MenuAction(Ico.Pin, if (m.pinned) "Открепить" else "Закрепить") { AppGraph.run { AppGraph.central?.api()?.pinMessage(wire, !m.pinned) } })
                if (own && m.more.poll?.closed == false) add(MenuAction(Ico.Poll, "Закрыть опрос") { AppGraph.run { AppGraph.central?.updatePoll(conversationId) { closePoll(wire!!) } } })
                if (!p2p && wire != null) add(MenuAction(Ico.Select, "Выбрать") { selected = setOf(m.id) })
                if (own) add(MenuAction(Ico.Trash, "Удалить", danger = true) { deleting = listOf(m) })
            }.ifEmpty { listOf(MenuAction(Ico.Close, "Закрыть") {}) }, onDismiss = { menuFor = null })
        }
        if (chatMenu) BottomMenu(listOf(
            MenuAction(Ico.User, "О чате") { onRoomSettings?.invoke() },
            MenuAction(Ico.Search, "Найти в переписке", run = onSearch),
            MenuAction(Ico.Select, "Выбрать сообщения") { selected = emptySet() },
            MenuAction(Ico.Clock, "Отложенные") { scheduled = true },
        ), onDismiss = { chatMenu = false })
        if (renewing) RenewChannel(conversationId) { renewing = false }
        if (scheduled) ScheduledPanel(conversationId) { scheduled = false }
        ChatPanels(compose)
        if (forwarding.isNotEmpty()) ChooseChat(onDismiss = { forwarding = emptyList() }) { to ->
            val wires = chosen.ifEmpty { forwarding }.mapNotNull { it.wireSeq }
            selected = null
            AppGraph.run { AppGraph.central?.forward(wires, to); withContext(Dispatchers.Main) { onOpen(to) } }
        }
        if (deleting.isNotEmpty()) {
            val all = deleting
            Confirm(if (all.size > 1) "Удалить " + plural(all.size, "сообщение", "сообщения", "сообщений") + "?" else "Удалить сообщение?", if (all.size > 1) "Они пропадут у всех." else "Оно пропадёт у всех.", "Удалить", { deleting = emptyList() }) {
                selected = null
                AppGraph.run { all.forEach { AppGraph.central?.delete(it.id) } }
            }
        }
        viewing?.let { (m, a) ->
            if (a?.video == true) VideoScreen(conversationId, a, onSave = { save(m, listOf(a)) }) { viewing = null }
            else PhotoViewer(m, a, onSave = { shown -> save(m, listOfNotNull(shown)) }, onDismiss = { viewing = null })
        }
    }
}

private fun ComposerState.cancelEditIfAny() { if (editing != null) cancelEdit() }

private fun replyTo(m: Message) = ReplyRef(m.wireSeq!!, m.sender ?: AppGraph.central?.session?.username ?: "вы", preview(m).take(60))

/** Диалоги лежат на чертёжной сетке; в комнатах подложки нет, фон мешал бы читать. */
@Composable
private fun Desk(grid: Boolean, content: @Composable () -> Unit) =
    if (grid) Blueprint(Modifier.fillMaxSize(), content) else Box(Modifier.fillMaxSize()) { content() }

/** Диалог: «печатает…» пять секунд после сигнала или «в сети». */
@Composable
private fun DialogStatus(conversationId: Long, online: Boolean) {
    val until = AppGraph.typing[conversationId] ?: 0L
    var now by remember { mutableLongStateOf(System.currentTimeMillis()) }
    LaunchedEffect(until) { delay((until - System.currentTimeMillis()).coerceAtLeast(0)); now = System.currentTimeMillis() }
    if (now < until) T("печатает…", size = 14, color = colors.blue)
    else if (online) Status("в сети", true)
}

@Composable
private fun PeerStatus(conversationId: Long) {
    val on = AppGraph.online[conversationId] == true
    if (conversationId in AppGraph.strangers) return Status("не узнали собеседника", false)
    val path = when (AppGraph.path[conversationId]) { "direct" -> "напрямую"; "mesh" -> "через соседние телефоны"; else -> "через сервер" }
    Status(if (on) "на связи, $path" else "не на связи", on)
}

@Composable
private fun Status(text: String, on: Boolean) = Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(7.dp)) {
    Box(Modifier.size(7.dp).background(if (on) colors.green else colors.muted))
    T(text, size = 14, color = colors.muted, maxLines = 1)
}

/** Полоса под шапкой: текст слева, кнопки справа. */
@Composable
private fun Bar(content: @Composable RowScope.() -> Unit) = Row(
    Modifier.fillMaxWidth().background(colors.tint).underline(colors.ink).heightIn(min = 56.dp).padding(horizontal = 16.dp, vertical = 10.dp),
    verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(12.dp), content = content,
)

/** Нет канала: «Выйти на связь» или окно ожидания пира с обратным отсчётом. */
@Composable
private fun ConnectBar(conversationId: Long, onPhrase: () -> Unit) {
    if (conversationId in AppGraph.strangers) return StrangerBar(conversationId)
    val old = remember(conversationId, AppGraph.tick.intValue) { AppGraph.vault?.conversations?.get(conversationId)?.p2pVersion == 1 }
    val deadline = AppGraph.waiting[conversationId]
    var now by remember { mutableLongStateOf(System.currentTimeMillis()) }
    LaunchedEffect(deadline) { while (deadline != null) { now = System.currentTimeMillis(); delay(1_000) } }
    Bar {
        if (deadline != null) {
            val left = ((deadline - now) / 1000).coerceAtLeast(0)
            T("Ждём собеседника ${left / 60}:${"%02d".format(left % 60)}", Modifier.weight(1f))
            BrutalButton("Отмена", small = true) { AppGraph.cancelConnect(conversationId) }
        } else if (old) {
            T("Шифрование обновилось. Введите фразу ещё раз, и собеседник пусть сделает то же", Modifier.weight(1f), size = 16)
            BrutalButton("Ввести", small = true, variant = Variant.Primary, onClick = onPhrase)
        } else {
            T("Собеседник не на связи", Modifier.weight(1f))
            BrutalButton("Выйти на связь", small = true, variant = Variant.Primary) { AppGraph.connectP2P(conversationId) }
        }
    }
}

/** Фраза верна, но раньше собеседник был другим. До ответа его сообщения не показываем. */
@Composable
private fun StrangerBar(conversationId: Long) = Column(
    Modifier.fillMaxWidth().background(colors.tint).underline(colors.ink).padding(16.dp), verticalArrangement = Arrangement.spacedBy(12.dp),
) {
    T("Не узнали собеседника", size = 19, color = colors.warn)
    T("Он ввёл верную фразу, но раньше был другой телефон или компьютер. Если он сменил устройство или переустановил МЫС, продолжайте. Если нет, фразу мог узнать кто-то ещё.", size = 16)
    Row(horizontalArrangement = Arrangement.spacedBy(12.dp)) {
        BrutalButton("Отключиться", Modifier.weight(1f), small = true) { AppGraph.run { AppGraph.p2p?.stopSession(conversationId) } }
        BrutalButton("Продолжить", Modifier.weight(1f), small = true, variant = Variant.Primary) { AppGraph.run { AppGraph.p2p?.acceptPeer(conversationId) } }
    }
}

/** Старый канал: та же фраза переводит его на новое шифрование, переписка остаётся. */
@Composable
private fun RenewChannel(conversationId: Long, onClose: () -> Unit) {
    var error by remember { mutableStateOf<String?>(null) }
    TextPrompt("Шифрование обновилось", "Фраза этого канала", okLabel = "Выйти на связь", secret = true, singleLine = false,
        text = "Введите фразу ещё раз точно так же, как раньше, и собеседник пусть сделает то же. Переписка останется.", error = error, onDone = { phrase ->
            error = null
            if (phrase == null) onClose() else AppGraph.run {
                if (AppGraph.p2p?.renew(conversationId, phrase) != true) error = "Это другая фраза. Введите ту же, что и раньше"
                else {
                    AppGraph.connectP2P(conversationId)
                    onClose()
                }
            }
        })
}

/** Время и отметки: часы — отправляется, одна галка — на сервере, две — прочитано. */
@Composable
private fun Meta(m: Message, read: Boolean, modifier: Modifier = Modifier) = Row(
    modifier, verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(4.dp),
) {
    val c = colors
    if (m.pinned) Icon(Ico.Pin, size = 14.dp, color = c.muted)
    if (m.status == "failed") T("не отправлено", size = 14, color = c.warn)
    if (m.more.edited) T("изменено", size = 14, color = c.muted)
    (m.sentAt ?: m.receivedAt)?.let { T(TIME.format(Instant.ofEpochMilli(it)), size = 14, color = c.muted) }
    if (m.direction == "out" && m.status != "failed") {
        Icon(if (m.status == "pending") Ico.Clock else if (read) Ico.Checks else Ico.Check, size = 14.dp, color = if (read) c.blue else c.muted)
    }
}

@Composable
private fun flashing(on: Boolean): Color {
    val color by androidx.compose.animation.animateColorAsState(if (on) colors.blue.copy(alpha = 0.24f) else Color.Transparent, tween(400), label = "flash")
    return color
}

/** Лист с блочной тенью: диалоги и P2P. */
@Composable
private fun Bubble(m: Message, first: Boolean, read: Boolean, highlight: Boolean, hold: Modifier, onQuote: () -> Unit, act: MessageActions) {
    val c = colors
    val out = m.direction == "out"
    val x = m.more
    // Одни фото, без подписи и цитаты: рамкой служит само облачко
    val bare = x.attachments.isNotEmpty() && x.attachments.all { it.visual } && m.body?.isEmpty() != false && m.replyAuthor == null && x.forwardedFrom == null && m.wireSeq != null
    Box(Modifier.fillMaxWidth().padding(top = if (first) 12.dp else 5.dp, bottom = 5.dp), contentAlignment = if (out) Alignment.CenterEnd else Alignment.CenterStart) {
        Column(
            hold.widthIn(min = 70.dp, max = 330.dp).blockShadow(if (out) c.blue else c.ink, offset = 3.dp)
                .background(if (out) c.mine else c.paper).background(flashing(highlight)).border(EDGE, c.ink).then(if (bare) Modifier.padding(EDGE) else Modifier.padding(start = 12.dp, end = 10.dp, top = 6.dp, bottom = 8.dp)),
        ) {
            if (bare) {
                Box {
                    Attachments(m, 290.dp, true, act)
                    Meta(m, read, Modifier.align(Alignment.BottomEnd).background(c.paper).padding(horizontal = 7.dp, vertical = 2.dp))
                }
                return@Column
            }
            Forwarded(x.forwardedFrom, act)
            Quote(m, act, onQuote)
            Content(m, act, inline = true) { Meta(m, read) }
        }
    }
}

/** Время встаёт в конец последней строки, а если не помещается или там код — под текст. */
@Composable
private fun TextWithMeta(text: String, fill: Boolean = false, meta: @Composable () -> Unit) {
    val lines = remember(text) { arrayOfNulls<TextLayoutResult>(1) }
    Layout({ Box { MessageText(text, colors.ink) { lines[0] = it } }; Box { meta() } }) { (body, side), limits ->
        val loose = limits.copy(minWidth = 0, minHeight = 0)
        val s = side.measure(loose)
        val b = body.measure(loose)
        val end = lines[0]?.let { it.getLineRight(it.lineCount - 1).toInt() + 12.dp.roundToPx() + s.width }?.takeIf { it <= limits.maxWidth }
        val w = if (fill) limits.maxWidth else maxOf(b.width, end ?: s.width, limits.minWidth)
        val h = if (end != null) maxOf(b.height, s.height) else b.height + s.height
        // На одной строке с текстом время стоит с ним на одной базовой линии
        val lift = if (end != null && b[LastBaseline] != AlignmentLine.Unspecified) b[LastBaseline] - s[LastBaseline] else h - s.height
        layout(w, h) { b.place(0, 0); s.place(w - s.width, lift) }
    }
}

/** Строка комнаты: автор с фото, под ним его сообщения подряд. */
@Composable
private fun RoomMessage(
    m: Message, first: Boolean, meta: ru.mobile.mys.central.RoomMeta?, highlight: Boolean, hold: Modifier, onQuote: () -> Unit, act: MessageActions,
) {
    val c = colors
    val out = m.direction == "out"
    val login = m.sender ?: if (out) AppGraph.central?.session?.username.orEmpty() else "?"
    val name = meta?.names?.get(login) ?: login
    Row(
        hold.fillMaxWidth().background(flashing(highlight))
            .then(if (first) Modifier.padding(top = 10.dp).overline(c.hairline2, 1.dp).padding(top = 14.dp) else Modifier).padding(vertical = 3.dp),
        horizontalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        Box(Modifier.width(34.dp)) { if (first) UserAvatar(login, meta?.avatars?.get(login) ?: 0, name, 34.dp) }
        Column(Modifier.weight(1f)) {
            if (first) Row(Modifier.padding(bottom = 3.dp), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                T(name, Modifier.weight(1f, fill = false), size = 18, color = if (out) c.blue else c.ink, maxLines = 1)
                if (login == meta?.creator) T("создатель", Modifier.background(c.tint).border(1.dp, c.blue.copy(alpha = 0.35f)).padding(horizontal = 6.dp, vertical = 1.dp), size = 12, color = c.blue, upper = true)
                Meta(m, false)
            }
            Forwarded(m.more.forwardedFrom, act)
            Quote(m, act, onQuote)
            Content(m, act, inline = !first, fill = true) { Meta(m, false) }
        }
    }
}

@Composable
private fun Quote(m: Message, act: MessageActions, onClick: () -> Unit) {
    val author = m.replyAuthor ?: return
    val c = colors
    Row(
        Modifier.padding(top = 2.dp, bottom = 6.dp).background(c.tint).drawBehind { drawRect(c.blue, size = Size(3.dp.toPx(), size.height)) }
            .press(m, act, onClick).padding(start = 14.dp, end = 12.dp, top = 4.dp, bottom = 4.dp),
        horizontalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        T(act.author(author), size = 15, color = c.blue, maxLines = 1)
        T(m.replySnippet ?: "", Modifier.weight(1f, fill = false), size = 15, color = c.muted, maxLines = 1)
    }
}

@Composable
private fun Forwarded(from: String?, act: MessageActions) {
    if (from != null) Row { T("Переслано от ", size = 15, color = colors.muted); T(act.author(from), size = 15, color = colors.blue, maxLines = 1) }
}

/** Вложения, текст, превью ссылки. [inline] — время ставим здесь же, иначе оно уже есть в строке автора. */
@Composable
private fun androidx.compose.foundation.layout.ColumnScope.Content(m: Message, act: MessageActions, inline: Boolean, fill: Boolean = false, meta: @Composable () -> Unit) {
    // У P2P файл лежит прямо в сообщении
    if (m.kind != "text") {
        if (m.kind == "image") MediaImage(m, act) else FileRow(m.filename ?: "Файл", fileSize(m.body?.size?.toLong() ?: 0))
        if (inline) Box(Modifier.align(Alignment.End)) { meta() }
        return
    }
    val text = if (m.more.poll != null) "" else m.body?.decodeToString().orEmpty() // у опроса в тексте то же самое для старых приложений
    Attachments(m, 286.dp, false, act)
    if (text.isNotEmpty()) if (inline && m.more.preview == null) TextWithMeta(text, fill, meta) else MessageText(text, colors.ink)
    m.more.preview?.let { LinkCard(m, it, act) }
    if (inline && (text.isEmpty() || m.more.preview != null)) Box(Modifier.align(Alignment.End)) { meta() }
    SendState(m)
}

private val NO_FILE = Attachment("", "", "", 0, "image")

internal fun fileSize(bytes: Long): String = when {
    bytes < 1024 * 1024 -> "${(bytes + 1023) / 1024} КБ"
    bytes < 1024 * 1024 * 1024 -> "%.1f МБ".format(java.util.Locale.forLanguageTag("ru"), bytes / 1048576.0)
    else -> "%.1f ГБ".format(java.util.Locale.forLanguageTag("ru"), bytes / 1073741824.0)
}

/** Картинка из P2P. */
@Composable
private fun MediaImage(m: Message, act: MessageActions) {
    val bytes = m.body ?: return
    val bitmap by produceState<ImageBitmap?>(null, m.id, bytes.size) { value = withContext(Dispatchers.Default) { decode(bytes, 1024) } }
    // плашка → картинка с проявлением; своё фото, пока уходит, — с бегущей полосой
    androidx.compose.animation.Crossfade(bitmap, animationSpec = tween(320), label = "photo") { b ->
        if (b == null) LoadingPlate()
        else Image(b, m.filename, Modifier.size(imageSize(b.width, b.height)).border(EDGE, colors.ink).scanning(m.status == "pending").press(m, act) { act.open(m, NO_FILE) }, contentScale = ContentScale.Crop)
    }
}

/** Место под фото, пока оно качается: поле с бегущей полосой. */
@Composable
private fun LoadingPlate() = Box(Modifier.size(PLATE).background(colors.paper2).border(EDGE, colors.ink).scanning(true))

/** Полоса, бегущая слева направо, — идёт загрузка или отправка. */
internal fun Modifier.scanning(on: Boolean): Modifier = if (!on) this else composed {
    val accent = colors.blue
    val x by rememberInfiniteTransition(label = "scan")
        .animateFloat(-0.4f, 1.4f, infiniteRepeatable(tween(1100, easing = LinearEasing)), label = "x")
    drawWithContent {
        drawContent()
        val band = size.width * 0.4f
        val start = x * size.width - band / 2
        drawRect(Brush.horizontalGradient(
            listOf(Color.Transparent, accent.copy(alpha = 0.28f), Color.Transparent), startX = start, endX = start + band,
        ))
    }
}

private val PLATE = DpSize(220.dp, 160.dp)

private val IMAGE_MAX_W = 280.dp
private val IMAGE_MAX_H = 360.dp
private val IMAGE_MIN_W = 160.dp // уже — не видно, что на фото

/** Размер превью по пропорциям картинки: пузырь облегает её, без полос по краям. */
internal fun imageSize(w: Int, h: Int): DpSize {
    if (w <= 0 || h <= 0) return DpSize(IMAGE_MAX_W, IMAGE_MAX_W)
    val aspect = w.toFloat() / h
    return if (aspect >= IMAGE_MAX_W / IMAGE_MAX_H) DpSize(IMAGE_MAX_W, IMAGE_MAX_W / aspect)
    else DpSize(maxOf(IMAGE_MAX_H * aspect, IMAGE_MIN_W), IMAGE_MAX_H) // очень узкие — лёгкая обрезка по высоте
}
