package ru.mobile.mys.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.text.BasicText
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.text.withStyle
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.withContext
import ru.mobile.mys.AppGraph
import ru.mobile.mys.CENTRALIZED
import ru.mobile.mys.central.RoomMeta
import ru.mobile.mys.storage.Message

/** Кусок текста вокруг найденного: до совпадения, оно само, после. */
internal fun around(text: String, query: String): Triple<String, String, String>? {
    val at = text.indexOf(query, ignoreCase = true)
    if (at < 0) return null
    val from = if (at > 24) text.lastIndexOf(' ', at - 12).coerceAtLeast(at - 24) + 1 else 0
    fun String.flat() = replace('\n', ' ')
    return Triple((if (from > 0) "…" else "") + text.substring(from, at).flat(), text.substring(at, at + query.length).flat(), text.substring(at + query.length).take(120).flat())
}

/** Поиск по переписке на телефоне: по всем чатам или в одном. */
@Composable
internal fun SearchScreen(mode: String, conversationId: Long?, query: String, onQuery: (String) -> Unit, onBack: () -> Unit, onOpen: (Long, Long?) -> Unit) {
    val c = colors
    val vault = AppGraph.vault ?: return
    val metas = if (mode == CENTRALIZED) AppGraph.central?.metas?.collectAsState()?.value.orEmpty() else emptyMap()
    val q = query.trim()
    val titles by produceState(emptyMap<Long, String>(), metas) {
        value = withContext(Dispatchers.IO) { vault.conversations.list(mode).associate { it.id to (metas[it.id]?.title ?: it.title ?: "Комната") } }
    }
    val found by produceState<Pair<String, List<Message>>?>(null, q) {
        if (q.length < 2) { value = null; return@produceState }
        delay(200) // пока печатают, не ищем на каждую букву
        value = q to withContext(Dispatchers.IO) { vault.messages.search(q, mode, conversationId) }
    }
    val focus = remember { FocusRequester() }
    LaunchedEffect(Unit) { if (query.isEmpty()) focus.requestFocus() }
    Column(Modifier.fillMaxSize().background(c.paper).imePadding()) {
        Row(Modifier.keepsKeyboard().fillMaxWidth().background(panel).underline(c.ink).padding(start = 4.dp, end = 12.dp, top = 8.dp, bottom = 8.dp), verticalAlignment = Alignment.CenterVertically) {
            IconButton(Ico.Back, "Назад", onClick = onBack)
            BrutalField(query, onQuery, if (conversationId == null) "Чаты и сообщения" else "Найти в переписке", Modifier.weight(1f).focusRequester(focus), tag = "search")
            if (query.isNotEmpty()) IconButton(Ico.Close, "Очистить") { onQuery(""); focus.requestFocus() }
        }
        val chats = if (conversationId != null || q.isEmpty()) emptyList() else titles.filterValues { it.contains(q, ignoreCase = true) }.toList()
        val messages = found?.second.orEmpty()
        LazyColumn(Modifier.weight(1f).fillMaxWidth()) {
            if (chats.isNotEmpty()) item { GroupLabel("Чаты") }
            items(chats, key = { "c${it.first}" }) { (id, title) ->
                Row(Modifier.fillMaxWidth().clickable { onOpen(id, null) }.underline(c.hairline2, 1.dp).padding(horizontal = 16.dp, vertical = 9.dp),
                    verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                    RoomAvatar(id, metas[id]?.avatarRev ?: 0, title, 40.dp)
                    T(title, Modifier.weight(1f), maxLines = 1)
                }
            }
            if (messages.isNotEmpty()) item { GroupLabel(plural(messages.size, "сообщение", "сообщения", "сообщений")) }
            items(messages, key = { it.id }) { m -> Found(m, found!!.first, metas[m.conversationId], titles[m.conversationId] ?: "Комната", conversationId != null) { onOpen(m.conversationId, m.id) } }
            if (chats.isEmpty() && messages.isEmpty() && found?.first == q) item { T("Ничего не нашлось", Modifier.padding(16.dp), color = c.muted) }
        }
    }
}

@Composable
private fun Found(m: Message, query: String, meta: RoomMeta?, chat: String, inChat: Boolean, onClick: () -> Unit) {
    val c = colors
    val login = m.sender.orEmpty()
    val author = if (m.direction == "out") "Вы" else meta?.names?.get(login) ?: m.sender ?: chat
    Row(Modifier.fillMaxWidth().clickable(onClick = onClick).underline(c.hairline2, 1.dp).padding(horizontal = 16.dp, vertical = 9.dp),
        verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(12.dp)) {
        if (inChat && m.sender != null) UserAvatar(login, meta?.avatars?.get(login) ?: 0, meta?.names?.get(login) ?: login, 40.dp)
        else RoomAvatar(m.conversationId, meta?.avatarRev ?: 0, chat, 40.dp)
        Column(Modifier.weight(1f)) {
            Row(horizontalArrangement = Arrangement.spacedBy(7.dp)) {
                T(if (inChat) author else chat, Modifier.weight(1f), maxLines = 1)
                T(listTime(m), size = 14, color = c.muted)
            }
            val text = m.body?.decodeToString().orEmpty().replace("```", " ")
            val (before, hit, after) = around(text, query)
                ?: (listOfNotNull(m.filename) + m.more.attachments.map { it.name }).firstNotNullOfOrNull { around(it, query) } ?: Triple(preview(m), "", "")
            BasicText(buildAnnotatedString {
                if (!inChat && meta?.isDirect != true) append("$author: ")
                append(before)
                withStyle(SpanStyle(color = c.ink, background = c.blue.copy(alpha = 0.25f))) { append(hit) }
                append(after)
            }, style = textStyle(15, c.muted), maxLines = 2, overflow = TextOverflow.Ellipsis)
        }
    }
}
