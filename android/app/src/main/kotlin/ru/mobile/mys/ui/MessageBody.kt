package ru.mobile.mys.ui

import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalUriHandler
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import kotlin.math.ln
import kotlin.math.max
import kotlin.math.roundToInt
import ru.mobile.mys.AppGraph
import ru.mobile.mys.central.Attachment
import ru.mobile.mys.central.LinkPreview
import ru.mobile.mys.central.Poll
import ru.mobile.mys.storage.Message

internal class MessageActions(
    val open: (Message, Attachment) -> Unit, val save: (Message, Attachment) -> Unit, val author: (String) -> String,
    /** Нажатие на содержимое; во время выбора вместо действия отмечает сообщение. */
    val tap: (Message, () -> Unit) -> Unit, val hold: (Message) -> Unit,
)

/** Нажимаемая часть сообщения. Без своего onLongClick она съела бы долгое нажатие, и меню не открылось бы. */
@Composable
internal fun Modifier.press(m: Message, act: MessageActions, onClick: () -> Unit) =
    combinedClickable(onClick = { act.tap(m, onClick) }, onLongClick = { act.hold(m) })

/** Ряды альбома: порядок фото сохраняем, высота альбома — около половины ширины экрана на ряд (как на сайте). */
internal fun arrange(ratios: List<Float>): List<List<Int>> {
    var best = listOf(ratios.indices.toList())
    var least = Double.MAX_VALUE
    for (cuts in 0 until (1 shl (ratios.size - 1))) { // до 10 файлов, это 512 вариантов
        val rows = mutableListOf(mutableListOf(0))
        for (i in 1 until ratios.size) if (cuts and (1 shl (i - 1)) != 0) rows += mutableListOf(i) else rows.last() += i
        val heights = rows.map { r -> 1.0 / r.sumOf { ratios[it].toDouble() } }
        val cost = heights.sumOf { ln(it / 0.5).let { x -> x * x } } / rows.size + 2 * max(0.0, heights.sum() - 1.25)
        if (cost < least) { least = cost; best = rows }
    }
    return best
}

internal fun duration(seconds: Double) = "${seconds.toInt() / 60}:${"%02d".format(seconds.toInt() % 60)}"

internal fun plural(n: Int, one: String, few: String, many: String): String {
    val d = n % 10
    val t = n % 100
    return "$n " + if (d == 1 && t != 11) one else if (d in 2..4 && t !in 12..14) few else many
}

/** Всё, кроме текста и времени. [bare] — фото занимает облачко целиком, без полей. */
@Composable
internal fun Attachments(m: Message, width: Dp, bare: Boolean, act: MessageActions) {
    val all = m.more.attachments
    val pics = all.filter { it.visual }
    if (pics.isNotEmpty()) Gallery(m, pics, width, bare, act)
    for (a in all) if (!a.visual) { if (a.kind == "voice" && !a.missing) Voice(m, a, act) else FileRow(a.name, if (a.missing) "Удалён с сервера" else fileSize(a.size), Modifier.press(m, act) { if (!a.missing && m.wireSeq != null) act.save(m, a) }) }
    m.more.poll?.let { PollView(m, it, act) }
}

@Composable
private fun Gallery(m: Message, pics: List<Attachment>, width: Dp, bare: Boolean, act: MessageActions) {
    val alone = pics.size == 1
    val ratios = remember(m.extra) {
        pics.map { a -> ((if (a.w > 0) a.w else 1200).toFloat() / (if (a.h > 0) a.h else 900)).let { if (alone) it.coerceIn(0.6f, 3f) else it.coerceIn(0.6f, 1.9f) } }
    }
    val rows = remember(ratios) { arrange(ratios) }
    val frame = if (bare) Modifier else Modifier.padding(vertical = 6.dp).border(EDGE, colors.ink)
    Column(Modifier.width(width).then(frame).background(colors.ink), verticalArrangement = Arrangement.spacedBy(3.dp)) {
        for (row in rows) {
            val h = (width - 3.dp * (row.size - 1)) / row.sumOf { ratios[it].toDouble() }.toFloat()
            Row(horizontalArrangement = Arrangement.spacedBy(3.dp)) {
                for (i in row) {
                    val a = pics[i]
                    // Слишком длинное фото показываем целиком, с полями
                    val whole = alone && a.w > 0 && a.h > 0 && a.w.toFloat() / a.h != ratios[0]
                    Picture(m.conversationId, a, if (whole) ContentScale.Fit else ContentScale.Crop,
                        Modifier.size(h * ratios[i], h).scanning(m.status == "pending").press(m, act) { if (m.wireSeq != null) act.open(m, a) })
                }
            }
        }
    }
}

@Composable
internal fun FileRow(name: String, note: String, press: Modifier = Modifier) {
    val c = colors
    Row(
        Modifier.padding(vertical = 6.dp).background(c.sheet).border(EDGE, c.ink).then(press)
            .padding(start = 12.dp, end = 16.dp, top = 8.dp, bottom = 8.dp),
        verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        Icon(Ico.File, size = 26.dp, color = c.blue)
        Column { T(name, maxLines = 2); T(note, size = 14, color = c.muted) }
    }
}

@Composable
private fun Voice(m: Message, a: Attachment, act: MessageActions) {
    val c = colors
    val ctx = LocalContext.current
    val on = VoicePlayer.key == a.file
    val playing = on && VoicePlayer.playing
    val now = if (on) VoicePlayer.position else 0f
    val total = a.duration.toFloat()
    val peaks = a.peaks.ifEmpty { List(40) { 20 } }
    Row(Modifier.padding(vertical = 4.dp).width(270.dp), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(12.dp)) {
        Box(
            Modifier.size(42.dp).background(c.fill).border(EDGE, c.ink).press(m, act) {
                if (m.wireSeq != null) VoicePlayer.toggle(ctx, a.file) { source { mediaUrl(m.conversationId, a.file) } }
            }.semantics { contentDescription = if (playing) "Пауза" else "Слушать" },
            contentAlignment = Alignment.Center,
        ) { Icon(if (playing) Ico.Pause else Ico.Play, color = Color.White) }
        Box(Modifier.weight(1f).height(34.dp).pointerInput(a.file) { detectTapGestures(onLongPress = { act.hold(m) }) { at -> act.tap(m) { VoicePlayer.seek(a.file, at.x / size.width * total) } } }
            .drawBehind {
                val step = size.width / peaks.size
                peaks.forEachIndexed { i, p ->
                    val h = max(3.dp.toPx(), size.height * p.coerceIn(0, 100) / 100f)
                    val lit = on && total > 0 && i < now / total * peaks.size
                    drawRect(if (lit) c.blue else c.ink.copy(alpha = 0.35f), androidx.compose.ui.geometry.Offset(i * step, (size.height - h) / 2), Size((step - 1.dp.toPx()).coerceAtLeast(1f), h))
                }
            })
        T(duration((if (now > 0) now.toDouble() else a.duration)), size = 15, maxLines = 1)
    }
}

@Composable
private fun PollView(m: Message, p: Poll, act: MessageActions) {
    val c = colors
    val show = p.mine.isNotEmpty() || p.closed
    Column(Modifier.padding(vertical = 4.dp).widthIn(max = 300.dp).fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(8.dp)) {
        T(p.question, size = 18)
        p.options.forEachIndexed { i, o ->
            val share = if (show && p.voters > 0) o.votes.toFloat() / p.voters else 0f // доля людей, а не галочек
            Row(
                Modifier.fillMaxWidth().background(c.sheet).drawBehind { drawRect(c.blue.copy(alpha = 0.22f), size = Size(size.width * share, size.height)) }.border(EDGE, c.ink)
                    .press(m, act) {
                        if (p.closed || m.wireSeq == null) return@press
                        val picked = if (p.multiple) p.mine.toMutableSet() else p.mine.filter { it == i }.toMutableSet()
                        if (!picked.remove(i)) picked += i
                        AppGraph.run { AppGraph.central?.updatePoll(m.conversationId) { vote(m.wireSeq!!, picked) } }
                    }.padding(horizontal = 10.dp, vertical = 9.dp),
                verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                T(o.text, Modifier.weight(1f))
                if (i in p.mine) Icon(Ico.Check, size = 16.dp, color = c.blue)
                if (show) T("${(share * 100).roundToInt()}%")
            }
        }
        T(listOfNotNull(
            "Опрос закрыт".takeIf { p.closed }, "Можно выбрать несколько".takeIf { p.multiple && !p.closed },
            if (p.voters == 0) "Голосов пока нет" else if (p.multiple) "Проголосовали: ${p.voters}" else plural(p.voters, "голос", "голоса", "голосов"),
        ).joinToString(" · "), size = 14, color = c.muted)
    }
}

@Composable
internal fun LinkCard(m: Message, p: LinkPreview, act: MessageActions) {
    val c = colors
    val uri = LocalUriHandler.current
    Column(
        Modifier.padding(top = 8.dp, bottom = 4.dp).widthIn(max = 300.dp).fillMaxWidth().background(c.paper).border(EDGE, c.ink)
            .drawBehind { drawRect(c.blue, size = Size(4.dp.toPx(), size.height)) }.press(m, act) { runCatching { uri.openUri(p.url) } },
    ) {
        p.image?.takeIf { it.startsWith("data:") }?.let { src ->
            rememberImage("link:" + p.url, 720) { dataUrl(src) }?.image?.let { Image(it, null, Modifier.fillMaxWidth().padding(start = 4.dp).height(150.dp), contentScale = ContentScale.Crop) }
        }
        Column(Modifier.padding(start = 16.dp, end = 12.dp, top = 8.dp, bottom = 10.dp), verticalArrangement = Arrangement.spacedBy(2.dp)) {
            p.site?.let { T(it, size = 14, color = c.muted, maxLines = 1) }
            p.title?.let { T(it, size = 16, maxLines = 2) }
            p.description?.let { T(it, size = 15, color = c.muted, maxLines = 3) }
        }
    }
}

/** Сколько отправлено и кнопка «остановить»; если не ушло — что с этим сделать. */
@Composable
internal fun SendState(m: Message) {
    val c = colors
    if (m.status == "pending" && m.more.attachments.isNotEmpty()) {
        val share = AppGraph.central?.uploads?.get(m.id) ?: 0f
        Row(Modifier.width(270.dp), verticalAlignment = Alignment.CenterVertically) {
            Box(Modifier.weight(1f).height(8.dp).background(c.hairline)) { Box(Modifier.fillMaxHeight().fillMaxWidth(share).background(c.fill)) }
            IconButton(Ico.Close, "Отменить отправку") { AppGraph.run { AppGraph.central?.discard(m.id) } }
        }
    }
    if (m.status == "failed" && m.wireSeq == null) Row(horizontalArrangement = Arrangement.spacedBy(16.dp)) {
        // Файл после перезапуска приложения уже недоступен, поэтому повторить можно только текст
        if (m.more.attachments.isEmpty()) PlainButton("Повторить", color = c.warn) { AppGraph.run { AppGraph.central?.retry(m.id) } }
        PlainButton("Убрать", color = c.warn) { AppGraph.run { AppGraph.central?.discard(m.id) } }
    }
}
