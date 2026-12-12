package ru.mobile.mys.ui

import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import ru.mobile.mys.AppGraph
import ru.mobile.mys.central.CentralService
import ru.mobile.mys.central.Member
import ru.mobile.mys.central.RoomMeta

private const val AVATAR_MAX = 5 * 1024 * 1024

/** О чате «Центра»: что показать, зависит от роли и от того, диалог это или комната. */
@Composable
fun RoomSettingsScreen(conversationId: Long, onBack: () -> Unit, onGone: () -> Unit) {
    val c = colors
    val ctx = LocalContext.current
    val central = AppGraph.central ?: return
    var meta by remember { mutableStateOf(central.meta(conversationId)) }
    var members by remember { mutableStateOf<List<Member>>(emptyList()) }
    val clipboard = androidx.compose.ui.platform.LocalClipboardManager.current
    var busy by remember { mutableStateOf(true) }
    val me = central.session?.username

    fun op(block: suspend CentralService.() -> RoomMeta?) {
        busy = true
        AppGraph.scope.launch {
            try {
                val m = central.block()
                withContext(Dispatchers.Main) {
                    if (m == null) onGone() else { meta = m; m.memberList?.let { members = it } }
                }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                AppGraph.errors.tryEmit(AppGraph.centralMessage(e))
            } finally {
                busy = false
            }
        }
    }

    fun roomOp(action: suspend ru.mobile.mys.central.RestClient.(Long) -> RoomMeta?) = op { roomOp(conversationId, action) }

    LaunchedEffect(conversationId) {
        op { loadRoom(conversationId) }
    }
    var photo by remember { mutableStateOf<android.net.Uri?>(null) }
    val pick = rememberLauncherForActivityResult(ActivityResultContracts.GetContent()) { photo = it }

    var deleting by remember { mutableStateOf(false) }
    var removing by remember { mutableStateOf<Member?>(null) }
    var leaving by remember { mutableStateOf(false) }
    Box(Modifier.fillMaxSize()) {
        Column(Modifier.fillMaxSize()) {
            TopBar("О чате", onBack)
            Page {
                val m = meta
                if (m == null) { T(if (busy) "Загружаем…" else "Чат недоступен", Modifier.padding(top = 12.dp), color = c.muted); return@Page }
                val creator = m.role == "godfather"
                val title = m.title ?: m.name ?: "Комната"
                Row(Modifier.padding(top = 12.dp), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(16.dp)) {
                    RoomAvatar(conversationId, m.avatarRev, title, 72.dp)
                    Column {
                        T(title, size = 20, maxLines = 2)
                        if ((m.isDialog || m.pendingInvite) && m.peer != null && m.peer != title) T("Логин: ${m.peer}", size = 14, color = c.muted, maxLines = 1)
                        if (m.isDialog || creator) {
                            PlainButton(if (m.ownAvatar) "Сменить фото" else "Поставить фото") { if (!busy) pick.launch("image/*") }
                            if (m.ownAvatar) PlainButton("Убрать фото") { if (!busy) roomOp { deleteAvatar(it) } }
                        }
                    }
                }
                if (!m.isDialog && !m.isDirect && m.code != null) Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                    Column(Modifier.weight(1f)) { T("Код комнаты", size = 14, color = c.muted); T(m.code!!, size = 21) }
                    fun copy(text: String, done: String) { clipboard.setText(androidx.compose.ui.text.AnnotatedString(text)); AppGraph.errors.tryEmit(done) }
                    BrutalButton("Код", small = true, icon = Ico.Copy) { copy(m.code!!, "Код скопирован") }
                    BrutalButton("Ссылка", small = true, icon = Ico.Copy) { copy("${central.session?.serverUrl}/room/${m.code}", "Ссылка скопирована") }
                }

                val proposed = m.dialogProposedBy
                if (proposed != null && !m.isDialog) {
                    T(when {
                        proposed == me -> "Вы предложили сделать комнату диалогом. Ждём ответа."
                        m.role == "invited" -> "$proposed хочет написать вам."
                        else -> "$proposed предлагает сделать комнату диалогом."
                    })
                    Row(horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                        if (proposed != me) BrutalButton("Принять", variant = Variant.Primary, enabled = !busy) { roomOp { dialogAction(it, "accept") } }
                        BrutalButton(if (proposed == me) "Отозвать" else "Отклонить", enabled = !busy) { roomOp { dialogAction(it, "decline") } }
                    }
                }

                if (m.isDialog || (creator && !m.isDirect)) {
                    Section("Название")
                    if (m.isDialog) T("Видите только вы", size = 14, color = c.muted)
                    var name by remember(m.title, m.name) { mutableStateOf(if (!m.isDialog) m.name ?: "" else if (m.title != m.peer) m.title ?: "" else "") }
                    BrutalField(name, { name = it }, if (m.isDialog) m.peer ?: "Название" else "Название", Modifier.fillMaxWidth(), tag = if (m.isDialog) "room_title" else "room_name")
                    BrutalButton("Сохранить", Modifier.fillMaxWidth(), enabled = !busy) { roomOp { if (m.isDialog) setTitle(it, name.trim()) else updateRoom(it, name.trim(), null) } }
                    if (!m.isDialog) Toggle("Вход по коду", m.isOpen, "Если выключить, новых людей добавляете только вы") { open -> roomOp { updateRoom(it, null, open) } }
                }

                if (!m.isDialog && !m.isDirect) {
                    Section("Участники: ${members.size}")
                    members.forEach { mem ->
                        val name = m.names[mem.login] ?: mem.login
                        Row(Modifier.fillMaxWidth().heightIn(min = 48.dp), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                            UserAvatar(mem.login, m.avatars[mem.login] ?: 0, name, 36.dp)
                            Column(Modifier.weight(1f)) {
                                T(name, maxLines = 1)
                                val role = when (mem.role) { "godfather" -> "создатель"; "invited" -> "приглашение отправлено"; else -> null }
                                listOfNotNull(mem.login.takeIf { it != name }, role).takeIf { it.isNotEmpty() }?.let { T(it.joinToString(", "), size = 14, color = c.muted, maxLines = 1) }
                            }
                            if (creator && mem.login != me) IconButton(Ico.Close, "Убрать ${mem.login}", color = c.warn) { if (!busy) removing = mem }
                        }
                    }
                    if (creator) {
                        var add by remember { mutableStateOf("") }
                        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                            BrutalField(add, { add = it }, "Добавить по логину", Modifier.weight(1f), tag = "add_member", secret = true)
                            SquareButton(Ico.Plus, "Добавить", face = c.ink, tint = c.paper, enabled = !busy && add.isNotBlank()) { val who = add.trim(); add = ""; roomOp { addMember(it, who) } }
                        }
                    }
                }

                if (m.isDialog) {
                    Section("Диалог")
                    T("Если сделать его обычной комнатой, пропадут отметки о прочтении и «в сети», зато можно будет добавить людей.", size = 14, color = c.muted)
                    BrutalButton("Сделать комнатой", Modifier.fillMaxWidth(), enabled = !busy) { roomOp { dialogAction(it, "disable") } }
                } else if (!m.isDirect && members.size == 2 && proposed == null && members.none { it.role == "invited" }) {
                    Section("Диалог")
                    T("Вас двое. Можно сделать комнату диалогом, если собеседник согласится: появятся отметки о прочтении и «в сети».", size = 14, color = c.muted)
                    BrutalButton("Предложить диалог", Modifier.fillMaxWidth(), enabled = !busy) { roomOp { dialogAction(it, "propose") } }
                }
                if (creator && !m.isDirect) BrutalButton("Удалить чат", Modifier.fillMaxWidth().padding(top = 12.dp), Variant.Danger, enabled = !busy) { deleting = true }
                if (!creator && !m.isDirect) BrutalButton("Выйти из чата", Modifier.fillMaxWidth().padding(top = 12.dp), Variant.Danger, enabled = !busy) { leaving = true }
            }
        }
        if (leaving) Confirm("Выйти из чата?", "Он пропадёт из списка. Вернуться можно по коду или приглашению.", "Выйти", { leaving = false }) { roomOp { leaveRoom(it) } }
        if (deleting) Confirm("Удалить чат?", "Переписка пропадёт у всех, вернуть её не получится.", "Удалить", { deleting = false }) { roomOp { deleteRoom(it) } }
        removing?.let { who -> Confirm("Убрать ${who.login} из комнаты?", "Переписку этот человек больше не увидит.", "Убрать", { removing = null }) { roomOp { removeMember(it, who.login) } } }
        photo?.let { uri -> CropPhoto(uri, { photo = null }) { data -> photo = null; roomOp { putAvatar(it, data) } } }
    }
}
