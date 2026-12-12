package ru.mobile.mys.ui

import androidx.activity.compose.BackHandler
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.animate
import androidx.compose.animation.core.spring
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.scaleIn
import androidx.compose.animation.scaleOut
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.Orientation
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.gestures.calculatePan
import androidx.compose.foundation.gestures.calculateZoom
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.gestures.draggable
import androidx.compose.foundation.gestures.rememberDraggableState
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxScope
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.input.pointer.positionChanged
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.dp
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneId
import kotlin.math.abs
import kotlin.math.roundToInt
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch
import ru.mobile.mys.AppGraph
import ru.mobile.mys.central.Attachment
import ru.mobile.mys.storage.Message
import androidx.compose.runtime.LaunchedEffect

internal sealed interface ChatEntry { val key: Any }
/** [first] — начало группы: сменился автор, день или прошло больше пяти минут. */
internal class MsgEntry(val m: Message, val first: Boolean = true) : ChatEntry { override val key: Any get() = m.id }
internal class DayEntry(val day: LocalDate) : ChatEntry { override val key: Any get() = "day-$day" }

private fun timeOf(m: Message) = m.sentAt ?: m.receivedAt ?: 0

internal fun dayOf(m: Message, zone: ZoneId): LocalDate =
    Instant.ofEpochMilli(m.sentAt ?: m.receivedAt ?: 0).atZone(zone).toLocalDate()

/** Сообщения по времени → с заголовком дня перед первым сообщением каждого дня. */
internal fun chatEntries(messages: List<Message>, zone: ZoneId = ZoneId.systemDefault()): List<ChatEntry> {
    val out = ArrayList<ChatEntry>(messages.size + 8)
    var last: LocalDate? = null
    var prev: Message? = null
    for (m in messages) {
        val d = dayOf(m, zone)
        val newDay = d != last
        if (newDay) { out += DayEntry(d); last = d }
        val p = prev
        out += MsgEntry(m, newDay || p == null || p.direction != m.direction || p.sender != m.sender || timeOf(m) - timeOf(p) > 300_000)
        prev = m
    }
    return out
}

private val MONTHS = listOf("января", "февраля", "марта", "апреля", "мая", "июня", "июля", "августа", "сентября", "октября", "ноября", "декабря")

internal fun dayLabel(day: LocalDate, today: LocalDate = LocalDate.now()): String = when (day) {
    today -> "Сегодня"
    today.minusDays(1) -> "Вчера"
    else -> "${day.dayOfMonth} ${MONTHS[day.monthValue - 1]}" + if (day.year != today.year) " ${day.year}" else ""
}

@Composable
internal fun DaySeparator(day: LocalDate) = Row(
    Modifier.fillMaxWidth().padding(top = 18.dp, bottom = 10.dp), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(14.dp),
) {
    val line = Modifier.weight(1f).height(1.dp).background(colors.hairline)
    Box(line)
    T(dayLabel(day), size = 14, color = colors.muted, upper = true)
    Box(line)
}

/** Короткое содержание для списка, цитаты и ответа. */
internal fun preview(m: Message): String {
    if (m.kind == "image") return "Изображение"
    if (m.kind == "file") return m.filename ?: "Файл"
    m.more.poll?.let { return "Опрос: ${it.question}" }
    val text = m.body?.decodeToString().orEmpty().replace("```", "").replace('\n', ' ').trim()
    val files = m.more.attachments
    if (text.isNotEmpty() || files.isEmpty()) return text
    if (files.size > 1) return "Альбом, ${files.size}"
    return when (files[0].kind) { "image" -> "Изображение"; "gif" -> "GIF"; "voice" -> "Голосовое сообщение"; "video" -> "Видео"; else -> files[0].name }
}

/** Сдвинуть сообщение влево до порога — ответ (с вибрацией на пороге). */
@Composable
internal fun SwipeToReply(enabled: Boolean, onReply: () -> Unit, content: @Composable BoxScope.() -> Unit) {
    if (!enabled) { Box(Modifier.fillMaxWidth(), content = content); return }
    val c = colors
    val haptic = LocalHapticFeedback.current
    val scope = rememberCoroutineScope()
    val limit = with(LocalDensity.current) { 64.dp.toPx() }
    var shift by remember { mutableFloatStateOf(0f) }
    var back by remember { mutableStateOf<Job?>(null) }
    var armed by remember { mutableStateOf(false) }
    Box(
        Modifier.fillMaxWidth().draggable(
            rememberDraggableState { d ->
                shift = (shift + d).coerceIn(-limit * 1.4f, 0f)
                val now = shift <= -limit
                if (now && !armed) haptic.performHapticFeedback(HapticFeedbackType.SegmentTick)
                armed = now
            },
            Orientation.Horizontal,
            onDragStarted = { back?.cancel() },
            onDragStopped = {
                // Ответ открывает клавиатуру и перестраивает ленту, поэтому возврат живёт отдельно от жеста
                back = scope.launch { animate(shift, 0f, animationSpec = spring(dampingRatio = 0.6f)) { v, _ -> shift = v } }
                if (armed) onReply()
                armed = false
            },
        ),
    ) {
        val progress = (-shift / limit).coerceIn(0f, 1f)
        Icon(Ico.Reply, Modifier.align(Alignment.CenterEnd).padding(end = 8.dp)
            .graphicsLayer { alpha = progress; val k = 0.6f + 0.4f * progress; scaleX = k; scaleY = k }, size = 24.dp, color = c.blue)
        Box(Modifier.fillMaxWidth().offset { IntOffset(shift.roundToInt(), 0) }, content = content)
    }
}

@Composable
internal fun BoxScope.ScrollDownButton(visible: Boolean, unread: Int, onClick: () -> Unit) {
    val c = colors
    AnimatedVisibility(visible, Modifier.align(Alignment.BottomEnd).padding(16.dp), enter = scaleIn() + fadeIn(), exit = scaleOut() + fadeOut()) {
        Box {
            SquareButton(Ico.Down, "К последним сообщениям", shadow = c.ink, onClick = onClick)
            if (unread > 0) T(if (unread > 99) "99+" else "$unread",
                Modifier.align(Alignment.TopStart).offset((-8).dp, (-8).dp).background(c.fill).padding(horizontal = 6.dp, vertical = 1.dp), size = 13, color = Color.White)
        }
    }
}

/** Просмотр фото сообщения, начиная с [start]: щипок и двойное нажатие — масштаб, вбок — следующее, вниз или вверх — закрыть. */
@Composable
internal fun PhotoViewer(m: Message, start: Attachment?, onSave: (Attachment?) -> Unit, onDismiss: () -> Unit) {
    val photos = remember(m.id) { m.more.attachments.filter { it.visual && !it.video } }
    var at by remember { mutableStateOf(photos.indexOfFirst { it.file == start?.file }.coerceAtLeast(0)) }
    val photo = photos.getOrNull(at)
    val loaded = rememberImage("full:" + (photo?.file ?: "p2p${m.id}"), 4096) { if (photo == null) m.body!! else AppGraph.central!!.media(m.conversationId, photo.file) }
    val bitmap = loaded?.image
    var side by remember { mutableStateOf(0f) }
    val scope = rememberCoroutineScope()
    val scale = remember { Animatable(1f) }
    var pan by remember { mutableStateOf(Offset.Zero) }
    val drag = remember { Animatable(0f) }
    var chrome by remember { mutableStateOf(true) }
    val closeAt = with(LocalDensity.current) { 120.dp.toPx() }
    LaunchedEffect(at) { scale.snapTo(1f); pan = Offset.Zero }
    BackHandler(onBack = onDismiss)
    val fade = (1f - abs(drag.value) / (closeAt * 3)).coerceIn(0.3f, 1f)
    Box(Modifier.fillMaxSize().background(Color(0xFF03081A).copy(alpha = fade)).clickable(remember { MutableInteractionSource() }, null) {}) {
        if (loaded == null) Box(Modifier.fillMaxSize().scanning(true))
        if (loaded != null && bitmap == null) T("Не удалось загрузить", Modifier.align(Alignment.Center), color = colors.barInk)
        bitmap?.let { b ->
            Image(
                b, photo?.name ?: m.filename, contentScale = ContentScale.Fit,
                modifier = Modifier.fillMaxSize()
                    .pointerInput(Unit) {
                        detectTapGestures(
                            onTap = { chrome = !chrome },
                            onDoubleTap = { scope.launch { if (scale.value > 1.01f) { pan = Offset.Zero; scale.animateTo(1f) } else scale.animateTo(2.5f) } },
                        )
                    }
                    .pointerInput(Unit) {
                        awaitEachGesture {
                            awaitFirstDown(requireUnconsumed = false)
                            do {
                                val event = awaitPointerEvent()
                                val zoom = event.calculateZoom()
                                val move = event.calculatePan()
                                if (scale.value > 1.01f || zoom != 1f) {
                                    val s = (scale.value * zoom).coerceIn(1f, 5f)
                                    scope.launch { scale.snapTo(s) }
                                    val maxX = size.width * (s - 1) / 2
                                    val maxY = size.height * (s - 1) / 2
                                    pan = Offset((pan.x + move.x).coerceIn(-maxX, maxX), (pan.y + move.y).coerceIn(-maxY, maxY))
                                } else {
                                    side += move.x
                                    if (abs(side) < closeAt / 4) scope.launch { drag.snapTo(drag.value + move.y) }
                                }
                                event.changes.forEach { if (it.positionChanged()) it.consume() }
                            } while (event.changes.any { it.pressed })
                            val step = if (abs(side) > closeAt / 2 && abs(side) > abs(drag.value)) (if (side < 0) 1 else -1) else 0
                            side = 0f
                            if (step != 0) at = (at + step).coerceIn(0, maxOf(0, photos.lastIndex))
                            if (step == 0 && abs(drag.value) > closeAt) onDismiss()
                            else scope.launch { drag.animateTo(0f, spring()) }
                            if (scale.value <= 1.01f) pan = Offset.Zero
                        }
                    }
                    .graphicsLayer {
                        scaleX = scale.value; scaleY = scale.value
                        translationX = pan.x; translationY = pan.y + drag.value
                    },
            )
        }
        AnimatedVisibility(chrome, Modifier.align(Alignment.TopCenter), enter = fadeIn(), exit = fadeOut()) {
            Row(Modifier.fillMaxWidth().padding(10.dp), horizontalArrangement = Arrangement.spacedBy(10.dp), verticalAlignment = Alignment.CenterVertically) {
                T(if (photos.size > 1) "${at + 1} из ${photos.size}" else "", Modifier.weight(1f).padding(start = 8.dp), color = colors.barInk)
                ViewerButton(Ico.Save, "Сохранить") { onSave(photo) }
                ViewerButton(Ico.Close, "Закрыть", onDismiss)
            }
        }
    }
}

@Composable
internal fun ViewerButton(icon: Ico, label: String, onClick: () -> Unit) =
    IconButton(icon, label, Modifier.background(colors.bar).border(EDGE, colors.barInk), color = colors.barInk, onClick = onClick)
