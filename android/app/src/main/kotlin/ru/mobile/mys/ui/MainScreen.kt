package ru.mobile.mys.ui

import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.combinedClickable
import android.os.Build
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import ru.mobile.mys.radio.BleMesh
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxScope
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.RowScope
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import ru.mobile.mys.AppGraph
import ru.mobile.mys.CENTRALIZED
import ru.mobile.mys.DECENTRALIZED
import ru.mobile.mys.central.AuthException
import ru.mobile.mys.central.RoomMeta
import ru.mobile.mys.crypto.MIN_OWN
import ru.mobile.mys.crypto.generatePhrase
import ru.mobile.mys.p2p.WeakPhrase
import ru.mobile.mys.storage.Conversation
import ru.mobile.mys.storage.Message

/** Что нужно списку: беседы, последние сообщения и непрочитанные. */
private class Chats(val list: List<Conversation>, val last: Map<Long, Message>, val unread: Map<Long, Int>)

@Composable
private fun chats(mode: String, metas: Map<Long, RoomMeta>): Chats? {
    val vault = AppGraph.vault ?: return null
    var chats by remember(mode) { mutableStateOf<Chats?>(null) }
    LaunchedEffect(mode, AppGraph.tick.intValue, metas) {
        chats = withContext(Dispatchers.IO) {
            val last = vault.messages.lastByConversation(mode)
            val fresh = compareByDescending<Conversation> { c -> last[c.id]?.let { it.sentAt ?: it.receivedAt } ?: c.createdAt }.thenByDescending { it.id }
            Chats(
                vault.conversations.list(mode).sortedWith(compareByDescending<Conversation> { it.pinned }.then(fresh)), last,
                vault.messages.unread(metas.mapNotNull { (id, m) -> m.lastRead?.let { id to it } }.toMap()),
            )
        }
    }
    return chats
}

@Composable
private fun BarIcon(icon: Ico, label: String, onClick: () -> Unit) = Box(
    Modifier.size(48.dp).clickable(role = Role.Button, onClick = onClick).semantics { contentDescription = label }, contentAlignment = Alignment.Center,
) { Icon(icon, size = 26.dp, color = colors.barInk) }

/** «Центр»: вход или список чатов. */
@Composable
fun CenterScreen(onOpen: (Long) -> Unit, onSearch: () -> Unit, onSettings: () -> Unit, onP2P: () -> Unit, onRoomSettings: (Long) -> Unit, selected: Long? = null) {
    val c = colors
    val central = AppGraph.central
    AppGraph.tick.intValue // вход, выход и связь меняются без состояния Compose
    val me = central?.session
    @Composable
    fun Bar() = MenuBar {
        if (me != null) BarButton(Ico.P2p, "P2P", onP2P)
        if (me != null) BarIcon(Ico.Search, "Поиск", onSearch)
        BarIcon(Ico.Settings, "Настройки", onSettings)
    }
    if (me != null) return ChatList({ Bar() }, onOpen, onRoomSettings, selected)
    Column(Modifier.fillMaxSize().background(c.paper)) {
        Bar()
        if (central?.hasSavedSession() == true) Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) { T("Подключаемся…", color = c.muted) }
        else LoginForm(onP2P)
    }
}

@Composable
private fun ChatList(bar: @Composable () -> Unit, onOpen: (Long) -> Unit, onRoomSettings: (Long) -> Unit, selected: Long?) {
    val c = colors
    val central = AppGraph.central ?: return
    val metas by central.metas.collectAsState()
    val chats = chats(CENTRALIZED, metas)
    var archiveOpen by remember { mutableStateOf(false) }
    var menuFor by remember { mutableStateOf<Conversation?>(null) }
    var naming by remember { mutableStateOf(false) }
    var joining by remember { mutableStateOf(false) }

    val (invites, joined) = chats?.list.orEmpty().partition { metas[it.id]?.role == "invited" }
    val (archived, visible) = joined.partition { it.archived }
    Box(Modifier.fillMaxSize().background(c.paper)) {
        Column(Modifier.fillMaxSize()) {
            bar()
            Box(Modifier.weight(1f).fillMaxWidth()) {
                LazyColumn(Modifier.fillMaxSize(), contentPadding = UNDER_CORNER) {
                    fun rows(list: List<Conversation>) = items(list, key = { it.id }) { conv ->
                        val meta = metas[conv.id]
                        ConversationRow(
                            meta?.title ?: conv.title ?: "Комната", subtitle(conv, chats?.last?.get(conv.id), meta), listTime(chats?.last?.get(conv.id)),
                            { title -> RoomAvatar(conv.id, meta?.avatarRev ?: 0, title, ROW_AVATAR) }, Modifier.animateItem(),
                            selected = conv.id == selected, mark = meta?.role == "invited" || meta?.isDirect == true, online = meta?.peerOnline == true,
                            pinned = conv.pinned, badge = if (meta?.role == "invited") "новое" else chats?.unread?.get(conv.id)?.takeIf { it > 0 }?.let { if (it > 99) "99+" else "$it" },
                            onClick = { onOpen(conv.id) }, onLongClick = { menuFor = conv },
                        )
                    }
                    if (invites.isNotEmpty()) {
                        item(key = "h:invites") { GroupLabel("Приглашения") }
                        rows(invites)
                        item(key = "h:all") { GroupLabel("Все чаты") }
                    }
                    rows(visible)
                    if (archived.isNotEmpty()) {
                        item(key = "archive") {
                            ArchiveRow(archived.size, archived.count { (chats?.unread?.get(it.id) ?: 0) > 0 }, archiveOpen, Modifier.animateItem()) { archiveOpen = !archiveOpen }
                        }
                        if (archiveOpen) rows(archived)
                    }
                    if (chats != null && chats.list.isEmpty()) item(key = "empty") {
                        T("Чатов пока нет. Создайте комнату или напишите человеку по логину.", Modifier.padding(16.dp), color = c.muted)
                    }
                }
                Corner {
                    SquareButton(Ico.At, "Логин или код комнаты", shadow = c.ink) { joining = true }
                    SquareButton(Ico.Plus, "Новая комната", face = c.fill, tint = Color.White, shadow = c.ink) { naming = true }
                }
            }
            Row(
                Modifier.fillMaxWidth().background(c.paper2).overline(c.ink).heightIn(min = 26.dp).padding(horizontal = 16.dp, vertical = 4.dp),
                verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(9.dp),
            ) {
                AppGraph.tick.intValue
                Spacer(Modifier.size(7.dp).background(if (central.liveConnected) c.green else c.warn))
                T(if (central.liveConnected) "Подключено" else "Подключение…", size = 13, color = c.muted, upper = true)
            }
        }

        menuFor?.let { conv ->
            val meta = metas[conv.id]
            BottomMenu(buildList {
                add(MenuAction(Ico.Pin, if (conv.pinned) "Открепить" else "Закрепить") { AppGraph.run { central.roomOp(conv.id) { setPinned(it, !conv.pinned) } } })
                add(MenuAction(Ico.User, "О чате") { onRoomSettings(conv.id) })
                if (meta?.role != "invited") add(MenuAction(Ico.Archive, if (conv.archived) "Вернуть из архива" else "В архив") {
                    AppGraph.run { central.roomOp(conv.id) { setArchived(it, !conv.archived) } }
                })
            }, onDismiss = { menuFor = null }) { T(meta?.title ?: conv.title ?: "Комната", size = 19, maxLines = 1) }
        }
        if (joining) TextPrompt("Открыть чат", "Логин или код комнаты", okLabel = "Открыть", onDone = { to ->
            joining = false
            val who = to?.trim().orEmpty()
            if (who.isNotEmpty()) AppGraph.run {
                // Логин из ровно 10 цифр отсюда не найти: он выглядит как код
                val id = if (who.length == 10 && who.all(Char::isDigit)) central.joinRoom(who) else central.invite(who)
                withContext(Dispatchers.Main) { onOpen(id) }
            }
        })
        if (naming) TextPrompt("Новая комната", "Название", okLabel = "Создать", onDone = { name ->
            naming = false
            if (name != null) AppGraph.run { central.createRoom(name.trim()).let { withContext(Dispatchers.Main) { onOpen(it) } } }
        })
    }
}

/** Каналы P2P по общей фразе. */
@Composable
fun P2PScreen(onBack: () -> Unit, onOpen: (Long) -> Unit, onMesh: () -> Unit, selected: Long? = null) {
    val c = colors
    val vault = AppGraph.vault ?: return
    val chats = chats(DECENTRALIZED, emptyMap())
    var asking by remember { mutableStateOf(false) }
    var error by remember { mutableStateOf<String?>(null) }
    var menuFor by remember { mutableStateOf<Conversation?>(null) }
    var renaming by remember { mutableStateOf<Conversation?>(null) }
    var deleting by remember { mutableStateOf<Conversation?>(null) }
    Box(Modifier.fillMaxSize().background(c.paper)) {
        Column(Modifier.fillMaxSize()) {
            TopBar("P2P", onBack) { IconButton(Ico.Settings, "Настройки P2P", onClick = onMesh) }
            Box(Modifier.weight(1f).fillMaxWidth()) { LazyColumn(Modifier.fillMaxSize(), contentPadding = UNDER_CORNER) {
                items(chats?.list.orEmpty(), key = { it.id }) { conv ->
                    val on = AppGraph.online[conv.id] == true
                    ConversationRow(
                        conv.title ?: "Канал ${conv.id}", subtitle(conv, chats?.last?.get(conv.id), null), listTime(chats?.last?.get(conv.id)),
                        { title -> Monogram(title, ROW_AVATAR) }, Modifier.animateItem(), selected = conv.id == selected, online = on, pinned = conv.pinned,
                        onClick = { onOpen(conv.id) }, onLongClick = { menuFor = conv },
                    )
                }
                if (chats != null && chats.list.isEmpty()) item(key = "empty") {
                    T("Договоритесь с собеседником о фразе и введите её оба. Переписка пойдёт напрямую, без аккаунтов, а сообщения останутся только на ваших устройствах.",
                        Modifier.padding(16.dp), color = c.muted)
                }
            }
            Corner { SquareButton(Ico.Plus, "Новый канал", face = c.fill, tint = Color.White, shadow = c.ink) { asking = true } } }
        }
        menuFor?.let { conv ->
            BottomMenu(listOf(
                MenuAction(Ico.Pin, if (conv.pinned) "Открепить" else "Закрепить") { AppGraph.run { vault.conversations.setPinned(conv.id, !conv.pinned) } },
                MenuAction(Ico.Edit, "Переименовать") { renaming = conv },
                MenuAction(Ico.Trash, "Удалить", danger = true) { deleting = conv },
            ), onDismiss = { menuFor = null }) { T(conv.title ?: "Канал ${conv.id}", size = 19, maxLines = 1) }
        }
        renaming?.let { conv ->
            TextPrompt("Переименовать", "Название", initial = conv.title ?: "", onDone = { title ->
                renaming = null
                if (title != null) AppGraph.run { vault.conversations.rename(conv.id, title.trim()) }
            })
        }
        deleting?.let { conv ->
            Confirm("Удалить канал?", "Переписка сотрётся с этого телефона. У собеседника она останется.", "Удалить", { deleting = null }) {
                AppGraph.run { AppGraph.p2p?.stopSession(conv.id); vault.conversations.delete(conv.id) }
            }
        }
        if (asking) TextPrompt("Новый канал", "Общая фраза", okLabel = "Открыть канал", secret = true, singleLine = false,
            text = "Собеседник вводит у себя такую же фразу. Надёжнее всего та, которую придумает приложение. Передайте её лично, а не в чате.",
            error = error, suggest = "Придумать фразу" to ::generatePhrase, onDone = { phrase ->
                error = null
                if (phrase == null) asking = false else AppGraph.run {
                    try {
                        val id = AppGraph.p2p!!.resolveConversation(phrase)
                        AppGraph.connectP2P(id)
                        withContext(Dispatchers.Main) { asking = false; onOpen(id) }
                    } catch (e: WeakPhrase) {
                        error = "Фраза короче $MIN_OWN знаков, её легко подобрать. Добавьте слов"
                    }
                }
            })
        NearOffer()
    }
}

@Composable
private fun NearOffer() {
    var shown by remember { mutableStateOf(AppGraph.shouldAskNear()) }
    val ask = rememberLauncherForActivityResult(ActivityResultContracts.RequestMultiplePermissions()) { AppGraph.startBle() }
    if (!shown) return
    fun answered() { shown = false; AppGraph.nearAnswered() }
    Overlay("Связь рядом", onDismiss = ::answered) {
        T("Когда собеседник рядом, сообщения P2P могут идти по Bluetooth, даже без интернета. Для этого телефону нужно разрешение искать устройства поблизости.", color = colors.muted)
        if (Build.VERSION.SDK_INT < 31) T("Android назовёт его доступом к местоположению. Где вы находитесь, приложение не узнаёт.", color = colors.muted)
        BrutalButton("Разрешить", Modifier.fillMaxWidth(), Variant.Primary) { answered(); ask.launch(BleMesh.permissions()) }
    }
}

/** Квадраты в углу поверх списка; у списка снизу оставлено место под них. */
@Composable
private fun BoxScope.Corner(content: @Composable RowScope.() -> Unit) =
    Row(Modifier.align(Alignment.BottomEnd).padding(end = 20.dp, bottom = 20.dp), horizontalArrangement = Arrangement.spacedBy(14.dp), content = content)

private val UNDER_CORNER = PaddingValues(bottom = 86.dp)
private val ROW_AVATAR = 52.dp

@Composable
internal fun GroupLabel(text: String) = T(text, Modifier.padding(start = 16.dp, end = 16.dp, top = 12.dp, bottom = 6.dp), size = 13, color = colors.blue, upper = true)

@Composable
private fun ArchiveRow(count: Int, unread: Int, open: Boolean, modifier: Modifier, onClick: () -> Unit) = Row(
    modifier.fillMaxWidth().clickable(onClickLabel = if (open) "Свернуть" else "Показать", onClick = onClick)
        .underline(colors.hairline2, 1.dp).heightIn(min = 56.dp).padding(horizontal = 16.dp),
    verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(12.dp),
) {
    Icon(Ico.Archive, size = 18.dp, color = colors.muted)
    T("Архив", Modifier.weight(1f), size = 15, color = colors.muted)
    T(if (unread > 0) "$unread / $count" else "$count", size = 14, color = colors.muted)
    Icon(if (open) Ico.Up else Ico.Down, size = 14.dp, color = colors.muted)
}

@OptIn(ExperimentalFoundationApi::class)
@Composable
private fun ConversationRow(
    title: String, subtitle: String, time: String, avatar: @Composable (String) -> Unit, modifier: Modifier,
    selected: Boolean = false, mark: Boolean = false, online: Boolean = false, pinned: Boolean = false, badge: String? = null,
    onClick: () -> Unit, onLongClick: () -> Unit,
) {
    val c = colors
    val haptic = LocalHapticFeedback.current
    val ink = if (selected) c.barInk else c.ink
    val soft = if (selected) c.barMuted else c.muted
    Row(
        modifier.fillMaxWidth().background(if (selected) c.active else Color.Transparent)
            .combinedClickable(onClick = onClick, onLongClick = { haptic.performHapticFeedback(HapticFeedbackType.LongPress); onLongClick() })
            .drawBehind {
                if (mark || selected) drawRect(if (selected) c.barInk else c.blue, size = Size(3.dp.toPx(), size.height))
                drawRect(c.hairline2, Offset(0f, size.height - 1.dp.toPx()), Size(size.width, 1.dp.toPx()))
            }
            .heightIn(min = 82.dp).padding(horizontal = 16.dp, vertical = 13.dp),
        verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(14.dp),
    ) {
        avatar(title)
        Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(3.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(7.dp)) {
                Row(Modifier.weight(1f), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(7.dp)) {
                    T(title, Modifier.weight(1f, fill = false), size = 20, color = if (mark && !selected) c.blue else ink, maxLines = 1)
                    if (online) Spacer(Modifier.size(8.dp).background(c.green))
                    if (pinned) Icon(Ico.Pin, size = 14.dp, color = soft)
                }
                T(time, size = 14, color = soft)
            }
            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(7.dp)) {
                T(subtitle, Modifier.weight(1f), size = 17, color = soft, maxLines = 1)
                badge?.let { T(it, Modifier.background(if (selected) c.barInk else c.fill).padding(horizontal = 6.dp, vertical = 1.dp), size = 13, color = if (selected) c.bar else Color.White, upper = true) }
            }
        }
    }
}

private val HOURS = DateTimeFormatter.ofPattern("HH:mm")
private val DATE = DateTimeFormatter.ofPattern("dd.MM")

/** Сегодня — часы, раньше — дата. */
internal fun listTime(m: Message?): String {
    val at = Instant.ofEpochMilli(m?.sentAt ?: m?.receivedAt ?: return "").atZone(ZoneId.systemDefault())
    return (if (at.toLocalDate() == LocalDate.now()) HOURS else DATE).format(at)
}

/** Вторая строка чата: «печатает…», приглашение, черновик или последнее сообщение. */
@Composable
private fun subtitle(conv: Conversation, last: Message?, meta: RoomMeta?): String {
    val until = AppGraph.typing[conv.id] ?: 0L
    var now by remember { mutableStateOf(System.currentTimeMillis()) }
    LaunchedEffect(until) { delay((until - System.currentTimeMillis()).coerceAtLeast(0)); now = System.currentTimeMillis() }
    val draft = AppGraph.drafts[conv.id]
    return when {
        now < until -> "печатает…"
        meta?.role == "invited" -> "хочет написать вам"
        meta?.pendingInvite == true -> "приглашение отправлено"
        !draft.isNullOrBlank() -> "Черновик: " + draft.replace('\n', ' ')
        last != null -> (if (last.direction == "out") "Вы: " else if (meta == null || meta.isDialog || meta.isDirect) "" else last.sender?.let { "${meta.names[it] ?: it}: " } ?: "") + preview(last)
        meta?.isDirect == true -> "заметки для себя"
        else -> "сообщений пока нет"
    }
}

@Composable
private fun LoginForm(onP2P: () -> Unit) {
    val c = colors
    var creating by remember { mutableStateOf(false) }
    var user by remember { mutableStateOf("") }
    var pw by remember { mutableStateOf("") }
    var again by remember { mutableStateOf("") }
    var busy by remember { mutableStateOf(false) }
    var error by remember { mutableStateOf<String?>(null) }

    fun go() {
        error = when {
            user.isBlank() || pw.isEmpty() -> "Введите логин и пароль"
            creating && pw != again -> "Пароли не совпадают"
            else -> null
        }
        if (error != null) return
        busy = true
        AppGraph.scope.launch {
            try {
                AppGraph.central?.login(AppGraph.serverUrl(), user.trim(), pw, creating)
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                error = if (e is AuthException) "Неверный логин или пароль" else AppGraph.centralMessage(e)
            } finally {
                busy = false
                AppGraph.changed()
            }
        }
    }

    Box(Modifier.fillMaxSize().background(c.sheet).imePadding().verticalScroll(rememberScrollState()).padding(20.dp), contentAlignment = Alignment.TopCenter) {
        Column(Modifier.padding(top = 12.dp).widthIn(max = MAX_CARD).fillMaxWidth().blockShadow(c.fill, offset = 8.dp).background(c.paper).border(2.dp, c.ink).padding(22.dp),
            verticalArrangement = Arrangement.spacedBy(16.dp)) {
            Heading(if (creating) "Новый аккаунт" else "Вход")
            Labelled("Логин") { BrutalField(user, { user = it }, "", Modifier.fillMaxWidth(), tag = "username", secret = true) }
            Labelled("Пароль", if (creating) "от 4 символов" else null) { BrutalField(pw, { pw = it }, "", Modifier.fillMaxWidth(), password = true, tag = "central_password") }
            if (creating) Labelled("Ещё раз") { BrutalField(again, { again = it }, "", Modifier.fillMaxWidth(), password = true, tag = "central_password2") }
            error?.let { T(it, color = c.warn) }
            T("Почта и телефон не нужны. Восстановить забытый пароль не получится.", size = 14, color = c.muted)
            BrutalButton(if (busy) "Подождите…" else if (creating) "Создать аккаунт" else "Войти", Modifier.fillMaxWidth(), Variant.Primary, enabled = !busy) { go() }
            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
                PlainButton(if (creating) "Уже есть аккаунт" else "Создать аккаунт") { creating = !creating; error = null }
                PlainButton("Открыть P2P", onClick = onP2P)
            }
        }
    }
}
