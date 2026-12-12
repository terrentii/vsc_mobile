package ru.mobile.mys.ui

import android.Manifest
import android.content.pm.PackageManager
import android.net.Uri
import androidx.activity.compose.BackHandler
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.PickVisualMediaRequest
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.expandVertically
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.shrinkVertically
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableLongStateOf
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
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.withContext
import ru.mobile.mys.AppGraph
import ru.mobile.mys.central.MAX_FILES
import ru.mobile.mys.central.Outgoing
import ru.mobile.mys.central.ReplyRef
import ru.mobile.mys.storage.Message

/** Что сейчас набирают в чате. */
internal class ComposerState(val conversationId: Long) {
    /** Черновик переживает уход с экрана (живёт, пока открыто хранилище). */
    var text by mutableStateOf(AppGraph.drafts[conversationId] ?: "")
        private set
    var reply by mutableStateOf<ReplyRef?>(null)
    var editing by mutableStateOf<Message?>(null)
        private set
    var panel by mutableStateOf<Panel?>(null)
    var pickPhotos: () -> Unit = {}
    var pickFiles: () -> Unit = {}

    fun type(value: String) {
        text = value
        if (editing != null) return
        if (value.isBlank()) AppGraph.drafts.remove(conversationId) else AppGraph.drafts[conversationId] = value
    }

    fun edit(m: Message) { reply = null; editing = m; text = m.body?.decodeToString() ?: "" }

    fun cancelEdit() { editing = null; text = AppGraph.drafts[conversationId] ?: "" }

    fun takeReply() = reply.also { reply = null }
}

internal sealed interface Panel {
    data object Menu : Panel
    data object Poll : Panel
    data object Gifs : Panel
    data object Later : Panel
    class Files(val uris: List<Uri>, val asFile: Boolean) : Panel
}

@Composable
internal fun Composer(s: ComposerState, p2p: Boolean, locked: Boolean, names: Map<String, String>, onTyping: () -> Unit) {
    val c = colors
    val ctx = LocalContext.current
    val haptic = LocalHapticFeedback.current
    var recorder by remember { mutableStateOf<VoiceRecorder?>(null) }
    var lastTyping by remember { mutableLongStateOf(0L) }

    fun chosen(uris: List<Uri>, asFile: Boolean) {
        if (uris.size > MAX_FILES) AppGraph.errors.tryEmit("За раз можно отправить до 10 файлов")
        if (uris.isNotEmpty()) s.panel = Panel.Files(uris.take(MAX_FILES), asFile)
    }
    val photos = rememberLauncherForActivityResult(ActivityResultContracts.PickMultipleVisualMedia(MAX_FILES)) { chosen(it, false) }
    val files = rememberLauncherForActivityResult(ActivityResultContracts.OpenMultipleDocuments()) { chosen(it, true) }
    val one = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
        if (uri != null) AppGraph.run { sendP2PFile(ctx, uri, s.conversationId) }
    }
    fun record() {
        VoicePlayer.stop()
        recorder = runCatching { VoiceRecorder(ctx) }.onFailure { AppGraph.errors.tryEmit("Не получилось включить микрофон") }.getOrNull()
    }
    val mic = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) { ok ->
        if (ok) record() else AppGraph.errors.tryEmit("Разрешите доступ к микрофону в настройках телефона")
    }
    DisposableEffect(Unit) { onDispose { recorder?.finish(false) } }

    fun send() {
        val body = s.text.trim()
        val m = s.editing
        if (body.isEmpty()) return
        haptic.performHapticFeedback(HapticFeedbackType.Confirm)
        if (m != null) {
            s.cancelEdit()
            if (body != m.body?.decodeToString()) AppGraph.run { AppGraph.central?.edit(m.id, body) }
            return
        }
        s.type("")
        val r = s.takeReply()
        AppGraph.run {
            if (p2p) {
                val p = AppGraph.p2p ?: return@run
                if (!p.hasSession(s.conversationId)) error("Собеседник не на связи. Нажмите «Выйти на связь»")
                p.send(s.conversationId, body)
            } else AppGraph.central?.send(s.conversationId, body, r)
        }
    }

    BackHandler(s.editing != null) { s.cancelEdit() }
    AnimatedVisibility(s.reply != null || s.editing != null, enter = expandVertically() + fadeIn(), exit = shrinkVertically() + fadeOut()) {
        var last by remember { mutableStateOf("" to "") }
        val edit = s.editing
        s.reply?.let { last = (names[it.sender] ?: it.sender) to it.snippet }
        edit?.let { last = "Изменить сообщение" to preview(it) }
        Row(Modifier.keepsKeyboard().fillMaxWidth().background(c.paper2).overline(c.ink).padding(start = 18.dp, end = 6.dp, top = 4.dp, bottom = 4.dp),
            verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(12.dp)) {
            Icon(if (edit != null) Ico.Edit else Ico.Reply, color = c.blue)
            Column(Modifier.weight(1f)) {
                T(last.first, size = 15, color = c.blue, maxLines = 1)
                T(last.second, size = 15, color = c.muted, maxLines = 1)
            }
            IconButton(Ico.Close, "Отменить") { if (edit != null) s.cancelEdit() else s.reply = null }
        }
    }
    // Многострочный текст растёт вверх, кнопки остаются внизу
    Row(
        Modifier.keepsKeyboard().fillMaxWidth().background(panel).overline(c.ink).padding(10.dp),
        verticalAlignment = Alignment.Bottom, horizontalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        recorder?.let { rec ->
            Recording(rec, onDrop = { rec.finish(false); recorder = null }) {
                recorder = null
                val voice = rec.finish(true)
                if (voice == null) AppGraph.errors.tryEmit("Запись слишком короткая")
                else { val r = s.takeReply(); AppGraph.run { AppGraph.central?.send(s.conversationId, "", r, listOf(voice)) } }
            }
            return@Row
        }
        val typed = s.text.isNotBlank()
        if (s.editing == null) SquareButton(Ico.Clip, "Прикрепить", Modifier.padding(bottom = 4.dp), enabled = !locked) { if (p2p) one.launch(arrayOf("*/*")) else s.panel = Panel.Menu }
        BrutalField(s.text, {
            s.type(it)
            val now = System.currentTimeMillis()
            if (it.isNotBlank() && s.editing == null && now - lastTyping > 2_500) { lastTyping = now; onTyping() }
        }, if (locked) "Приглашение ещё не приняли" else "Сообщение…", Modifier.weight(1f).padding(bottom = 4.dp).heightIn(max = 160.dp), singleLine = false, tag = "message", enabled = !locked)
        when {
            s.editing != null -> SquareButton(Ico.Check, "Сохранить", face = c.fill, tint = Color.White, shadow = c.ink, enabled = typed) { send() }
            typed || p2p -> SquareButton(Ico.Send, "Отправить", face = c.fill, tint = Color.White, shadow = c.ink, enabled = typed && !locked,
                onLongClick = if (p2p) null else ({ haptic.performHapticFeedback(HapticFeedbackType.LongPress); s.panel = Panel.Later })) { send() }
            else -> SquareButton(Ico.Mic, "Голосовое сообщение", face = c.fill, tint = Color.White, shadow = c.ink, enabled = !locked) {
                if (ctx.checkSelfPermission(Manifest.permission.RECORD_AUDIO) == PackageManager.PERMISSION_GRANTED) record() else mic.launch(Manifest.permission.RECORD_AUDIO)
            }
        }
    }
    // Меню рисует ChatPanels поверх экрана; выбор файлов живёт здесь, потому что ответ приходит в этот экран
    s.pickPhotos = { photos.launch(PickVisualMediaRequest(ActivityResultContracts.PickVisualMedia.ImageAndVideo)) }
    s.pickFiles = { files.launch(arrayOf("*/*")) }
}

@Composable
private fun androidx.compose.foundation.layout.RowScope.Recording(rec: VoiceRecorder, onDrop: () -> Unit, onSend: () -> Unit) {
    val c = colors
    var seconds by remember { mutableStateOf(0.0) }
    LaunchedEffect(rec) { while (true) { delay(100); runCatching { rec.measure() }; seconds = rec.seconds } }
    BackHandler(onBack = onDrop)
    SquareButton(Ico.Trash, "Отменить запись", Modifier.padding(bottom = 4.dp), onClick = onDrop)
    Row(Modifier.weight(1f).height(CONTROL), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(10.dp)) {
        Box(Modifier.size(10.dp).background(c.warn))
        T(duration(seconds), size = 16, maxLines = 1)
        val levels = rec.levels.toList()
        Box(Modifier.weight(1f).height(34.dp).drawBehind {
            val step = 5.dp.toPx()
            levels.takeLast((size.width / step).toInt()).asReversed().forEachIndexed { i, p ->
                val h = maxOf(3.dp.toPx(), size.height * p / 100f)
                drawRect(c.blue, Offset(size.width - (i + 1) * step, (size.height - h) / 2), Size(3.dp.toPx(), h))
            }
        })
    }
    SquareButton(Ico.Send, "Отправить", face = c.fill, tint = Color.White, shadow = c.ink, onClick = onSend)
}

/** Окно перед отправкой: что уйдёт, подпись, сжимать ли. */
@Composable
internal fun FilesPanel(s: ComposerState, p: Panel.Files) {
    val c = colors
    val ctx = LocalContext.current
    var asFile by remember { mutableStateOf(p.asFile) }
    var list by remember { mutableStateOf<List<Outgoing>?>(null) }
    LaunchedEffect(Unit) {
        val got = withContext(Dispatchers.IO) { p.uris.mapNotNull { u -> runCatching { outgoing(ctx, u, p.asFile) }.getOrNull()?.takeIf { it.size > 0 } } }
        if (got.isEmpty()) { AppGraph.errors.tryEmit("Файл пустой или не открылся"); s.panel = null } else list = got
    }
    Overlay("Отправить", onDismiss = { s.panel = null }) {
        val items = list
        if (items == null) { T("Открываем…", color = c.muted); return@Overlay }
        Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
            for (f in items) Row(Modifier.fillMaxWidth().border(EDGE, c.ink).padding(6.dp), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                Box(Modifier.size(48.dp), contentAlignment = Alignment.Center) {
                    val image = remember(f) { f.thumb?.let { decode(it, 256) } }
                    if (image != null) Image(image, null, Modifier.fillMaxSize(), contentScale = ContentScale.Crop) else Icon(if (f.mime.startsWith("video/")) Ico.Play else Ico.File, size = 26.dp, color = c.blue)
                }
                Column(Modifier.weight(1f)) { T(f.name, maxLines = 1); T(fileSize(f.size), size = 14, color = c.muted) }
                IconButton(Ico.Close, "Убрать") { list = (items - f).also { if (it.isEmpty()) s.panel = null } }
            }
        }
        if (items.any { it.thumb != null }) Toggle("Отправить как файл", asFile, "Без сжатия") { asFile = it }
        BrutalField(s.text, { s.type(it) }, "Подпись", Modifier.fillMaxWidth().heightIn(max = 130.dp), singleLine = false, tag = "caption")
        BrutalButton("Отправить", Modifier.fillMaxWidth(), Variant.Primary) {
            val body = s.text.trim()
            val r = s.takeReply()
            s.type("")
            s.panel = null
            val out = items.map { if (it.asFile == asFile) it else Outgoing(it.name, it.mime, it.size, asFile, it.thumb, it.w, it.h, open = it.open) }
            AppGraph.run { AppGraph.central?.send(s.conversationId, body, r, out) }
        }
    }
}

private const val MAX_P2P_FILE = 50 * 1024 * 1024 // по P2P файл уходит целиком из памяти

private suspend fun sendP2PFile(ctx: android.content.Context, uri: Uri, conversationId: Long) {
    val f = outgoing(ctx, uri, true)
    require(f.size <= MAX_P2P_FILE) { "Файл больше 50 МБ" }
    AppGraph.p2p?.sendFile(conversationId, f.name, f.mime, f.open().use { it.readBytes() })
}
