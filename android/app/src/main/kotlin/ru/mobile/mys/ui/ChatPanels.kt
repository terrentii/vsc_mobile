package ru.mobile.mys.ui

import android.app.DatePickerDialog
import android.app.TimePickerDialog
import android.content.Context
import android.os.Build
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateListOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import java.time.Instant
import java.time.LocalDateTime
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import ru.mobile.mys.AppGraph
import ru.mobile.mys.CENTRALIZED
import ru.mobile.mys.central.Gif
import ru.mobile.mys.central.Scheduled

private val CLOCK = DateTimeFormatter.ofPattern("HH:mm")

@Composable
internal fun ChatPanels(s: ComposerState) {
    when (val p = s.panel) {
        null -> Unit
        Panel.Menu -> BottomMenu(listOf(
            MenuAction(Ico.Image, "Фото или видео") { s.pickPhotos() },
            MenuAction(Ico.File, "Файл") { s.pickFiles() },
            MenuAction(Ico.Gif, "Мои GIF") { s.panel = Panel.Gifs },
            MenuAction(Ico.Poll, "Опрос") { s.panel = Panel.Poll },
            MenuAction(Ico.Clock, "Отправить позже") { s.panel = Panel.Later },
        ), onDismiss = { s.panel = null })
        is Panel.Files -> FilesPanel(s, p)
        Panel.Poll -> NewPoll(s)
        Panel.Gifs -> MyGifs(s)
        Panel.Later -> {
            val ctx = LocalContext.current
            LaunchedEffect(Unit) {
                s.panel = null
                val body = s.text.trim()
                if (body.isEmpty()) AppGraph.errors.tryEmit("Сначала напишите сообщение")
                else pickTime(ctx, null) { at ->
                    val r = s.takeReply()
                    s.type("")
                    AppGraph.run { AppGraph.central?.schedule(s.conversationId, body, at, r?.wire); AppGraph.errors.tryEmit("Сообщение отложено") }
                }
            }
        }
    }
}

/** Системные окна выбора даты, затем времени. */
internal fun pickTime(ctx: Context, at: Long?, done: (Long) -> Unit) {
    val zone = ZoneId.systemDefault()
    val start = at?.let { LocalDateTime.ofInstant(Instant.ofEpochMilli(it), zone) } ?: LocalDateTime.now().plusHours(1)
    DatePickerDialog(ctx, { _, y, m, d ->
        TimePickerDialog(ctx, { _, h, min ->
            val picked = LocalDateTime.of(y, m + 1, d, h, min).atZone(zone).toInstant().toEpochMilli()
            if (picked <= System.currentTimeMillis()) AppGraph.errors.tryEmit("Это время уже прошло") else done(picked)
        }, start.hour, start.minute, true).show()
    }, start.year, start.monthValue - 1, start.dayOfMonth).apply { datePicker.minDate = System.currentTimeMillis() - 1_000 }.show()
}

@Composable
private fun NewPoll(s: ComposerState) {
    var question by remember { mutableStateOf("") }
    val options = remember { mutableStateListOf("", "") }
    var multiple by remember { mutableStateOf(false) }
    Overlay("Опрос", onDismiss = { s.panel = null }) {
        BrutalField(question, { question = it.take(300) }, "Вопрос", Modifier.fillMaxWidth(), tag = "question")
        Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
            options.forEachIndexed { i, v ->
                BrutalField(v, {
                    options[i] = it.take(100)
                    if (i == options.lastIndex && it.isNotBlank() && options.size < 10) options += "" // новое поле появляется само
                }, "Вариант ${i + 1}", Modifier.fillMaxWidth(), tag = "option${i + 1}")
            }
        }
        Toggle("Можно выбрать несколько", multiple) { multiple = it }
        BrutalButton("Отправить", Modifier.fillMaxWidth(), Variant.Primary) {
            val texts = options.map { it.trim() }.filter { it.isNotEmpty() }
            if (question.isBlank() || texts.size < 2) { AppGraph.errors.tryEmit("Нужен вопрос и хотя бы два варианта"); return@BrutalButton }
            s.panel = null
            AppGraph.run { AppGraph.central?.sendPoll(s.conversationId, question.trim(), texts, multiple) }
        }
    }
}

@Composable
private fun MyGifs(s: ComposerState) {
    val c = colors
    val ctx = LocalContext.current
    var version by remember { mutableStateOf(0) }
    val gifs by produceState<List<Gif>?>(null, version) {
        value = runCatching { AppGraph.central!!.api().gifs() }.onFailure { AppGraph.errors.tryEmit(AppGraph.centralMessage(it)) }.getOrDefault(emptyList())
    }
    val pick = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
        if (uri != null) AppGraph.run {
            val f = outgoing(ctx, uri, true)
            require(f.size <= 20 * 1024 * 1024) { "Нужен GIF, MP4 или WebM не больше 20 МБ" }
            AppGraph.central?.api()?.uploadGif(f.name, f.open().use { it.readBytes() })
            withContext(Dispatchers.Main) { version++ }
        }
    }
    Overlay("Мои GIF", onDismiss = { s.panel = null }) {
        val list = gifs
        if (list == null) T("Загружаем…", color = c.muted)
        else if (list.isEmpty()) T("Пока пусто. Загрузите GIF с телефона или добавьте из переписки через меню сообщения.", color = c.muted)
        else FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            for (g in list) Box(Modifier.size(92.dp).background(c.paper2).border(EDGE, c.ink).clickable {
                s.panel = null
                val r = s.takeReply()
                AppGraph.run { AppGraph.central?.sendGif(s.conversationId, g.id, r?.wire) }
            }) {
                if (g.file.video) source { api().gifUrl(g.id) }?.let { LoopingVideo(it) }
                else if (Build.VERSION.SDK_INT >= 28) Animated("gif${g.id}") { AppGraph.central!!.api().run { bytes(gifUrl(g.id)) } }
                else rememberImage("gif${g.id}", 300) { AppGraph.central!!.api().run { bytes(gifUrl(g.id)) } }?.image?.let { androidx.compose.foundation.Image(it, g.file.name, Modifier.fillMaxSize(), contentScale = ContentScale.Crop) }
                Box(Modifier.align(Alignment.TopEnd).size(30.dp).background(c.sheet).border(EDGE, c.ink).clickable {
                    AppGraph.run { AppGraph.central?.api()?.deleteGif(g.id); withContext(Dispatchers.Main) { version++ } }
                }, contentAlignment = Alignment.Center) { Icon(Ico.Close, size = 14.dp) }
            }
        }
        BrutalButton("Загрузить", Modifier.fillMaxWidth()) { pick.launch(arrayOf("image/gif", "video/mp4", "video/webm")) }
    }
}

@Composable
internal fun ScheduledPanel(conversationId: Long, onDismiss: () -> Unit) {
    val c = colors
    val ctx = LocalContext.current
    var version by remember { mutableStateOf(0) }
    var editing by remember { mutableStateOf<Scheduled?>(null) }
    val list by produceState<List<Scheduled>?>(null, version) {
        value = runCatching { AppGraph.central!!.run { api().scheduled(roomOf(conversationId)) } }
            .onFailure { AppGraph.errors.tryEmit(AppGraph.centralMessage(it)) }.getOrDefault(emptyList())
    }
    fun change(op: suspend ru.mobile.mys.central.RestClient.() -> Unit) = AppGraph.run { AppGraph.central?.api()?.op(); withContext(Dispatchers.Main) { version++ } }
    editing?.let { e ->
        TextPrompt("Текст сообщения", "Текст", initial = e.body, okLabel = "Сохранить", singleLine = false, onDone = { body ->
            editing = null
            if (body != null) change { editScheduled(e.id, body = body.trim()) }
        })
        return
    }
    Overlay("Отложенные", onDismiss) {
        val items = list
        if (items == null) T("Загружаем…", color = c.muted)
        else if (items.isEmpty()) T("Отложенных сообщений нет.", color = c.muted)
        else for (e in items) Row(Modifier.fillMaxWidth().underline(c.hairline, 1.dp).padding(bottom = 8.dp), verticalAlignment = Alignment.CenterVertically) {
            Column(Modifier.weight(1f)) {
                val at = Instant.ofEpochMilli(e.sendAt).atZone(ZoneId.systemDefault())
                T("${dayLabel(at.toLocalDate())}, ${CLOCK.format(at)}", size = 14, color = c.muted)
                T(if (e.poll) "Опрос" else e.body.ifEmpty { if (e.attachments > 0) "Вложение" else "" }, maxLines = 3)
            }
            IconButton(Ico.Clock, "Изменить время") { pickTime(ctx, e.sendAt) { at -> change { editScheduled(e.id, sendAt = at) } } }
            if (!e.poll) IconButton(Ico.Edit, "Изменить текст") { editing = e }
            IconButton(Ico.Trash, "Отменить отправку") { change { cancelScheduled(e.id) } }
        }
    }
}

/** Выбор чата, куда переслать. */
@Composable
internal fun ChooseChat(onDismiss: () -> Unit, onPick: (Long) -> Unit) {
    val metas = AppGraph.central?.metas?.collectAsState()?.value ?: return
    var query by remember { mutableStateOf("") }
    val chats by produceState(emptyList<Long>(), metas) {
        value = withContext(Dispatchers.IO) {
            val v = AppGraph.vault ?: return@withContext emptyList()
            val last = v.messages.lastByConversation(CENTRALIZED)
            v.conversations.list(CENTRALIZED).filter { metas[it.id]?.let { m -> !m.pendingInvite && m.role != "invited" } == true }
                .sortedWith(compareByDescending<ru.mobile.mys.storage.Conversation> { it.pinned }.thenByDescending { last[it.id]?.id ?: 0L }).map { it.id }
        }
    }
    Overlay("Переслать", onDismiss) {
        BrutalField(query, { query = it }, "Найти чат", Modifier.fillMaxWidth())
        Column {
            for (id in chats) {
                val meta = metas[id] ?: continue
                val title = meta.title ?: "Комната"
                if (!title.contains(query.trim(), ignoreCase = true)) continue
                Row(Modifier.fillMaxWidth().clickable { onDismiss(); onPick(id) }.underline(colors.hairline2, 1.dp).padding(vertical = 8.dp),
                    verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                    RoomAvatar(id, meta.avatarRev, title, 36.dp)
                    T(title, Modifier.weight(1f), maxLines = 1)
                }
            }
        }
    }
}
