package ru.mobile.mys.ui

import java.time.LocalDate
import java.time.ZoneOffset
import kotlin.test.assertEquals
import org.junit.Test
import ru.mobile.mys.storage.Message

class ChatExtrasTest {
    private fun msg(id: Long, at: Long, body: String = "т$id", dir: String = "in", sender: String? = "bob",
                    replyAuthor: String? = null, replySnippet: String? = null, kind: String = "text") =
        Message(id, 1, dir, body.toByteArray(), "received", kind, null, null, sender, id, null, at, at, null, replyAuthor, replySnippet)

    private val day = 86_400_000L

    @Test fun dayHeadersBeforeFirstMessageOfEachDay() {
        val e = chatEntries(listOf(msg(1, 0), msg(2, 1000), msg(3, day + 5)), ZoneOffset.UTC)
        assertEquals(listOf("day-1970-01-01", 1L, 2L, "day-1970-01-02", 3L), e.map { it.key })
    }

    @Test fun dayLabels() {
        val today = LocalDate.of(2026, 10, 24)
        assertEquals("Сегодня", dayLabel(today, today))
        assertEquals("Вчера", dayLabel(today.minusDays(1), today))
        assertEquals("12 октября", dayLabel(LocalDate.of(2026, 10, 12), today))
        assertEquals("31 декабря 2025", dayLabel(LocalDate.of(2025, 12, 31), today))
    }

    @Test fun previewNamesContent() {
        fun of(extra: String, body: String = "") = preview(Message(1, 1, "in", body.toByteArray(), "received", "text", null, null, "bob", 1, null, 0, 0, null, null, null, extra))
        fun file(kind: String) = """{"file":"f","name":"имя.pdf","kind":"$kind"}"""
        assertEquals("Голосовое сообщение", of("""{"attachments":[${file("voice")}]}"""))
        assertEquals("имя.pdf", of("""{"attachments":[${file("file")}]}"""))
        assertEquals("Альбом, 2", of("""{"attachments":[${file("image")},${file("image")}]}"""))
        assertEquals("подпись", of("""{"attachments":[${file("image")}]}""", "подпись"))
        assertEquals("Опрос: Когда?", of("""{"poll":{"question":"Когда?","options":[]}}""", "Опрос: Когда?\n1. Да"))
    }

    @Test fun albumKeepsOrderAndSplitsRows() {
        assertEquals(listOf(listOf(0)), arrange(listOf(1.5f)))
        val five = arrange(List(5) { 1.5f })
        assertEquals(listOf(0, 1, 2, 3, 4), five.flatten())
        assertEquals(true, five.size in 2..3)
    }

    @Test fun waveKeepsPeaks() {
        assertEquals(listOf(1, 2), squeeze(listOf(1, 2)))
        val long = squeeze(List(1000) { if (it == 777) 100 else 5 })
        assertEquals(48, long.size)
        assertEquals(1, long.count { it == 100 })
    }

    @Test fun linksAndCodeInsideText() {
        assertEquals(listOf('t' to "см. ", 'l' to "https://a.ru/x?y=1", 't' to "), ", 'c' to "git log", 't' to "."), inline("см. https://a.ru/x?y=1), `git log`."))
    }

    @Test fun plurals() = assertEquals(listOf("1 голос", "3 голоса", "11 голосов", "22 голоса"), listOf(1, 3, 11, 22).map { plural(it, "голос", "голоса", "голосов") })

    @Test fun foundTextKeepsWordsAround() {
        assertEquals(Triple("", "При", "вет"), around("Привет", "при"))
        val (before, hit, _) = around("Очень длинное начало сообщения, а потом нужное слово", "НУЖНОЕ")!!
        assertEquals("нужное", hit)
        assertEquals(true, before.startsWith("…") && before.length < 30)
        assertEquals(null, around("Привет", "пока"))
    }

    @Test fun cropFollowsFingers() {
        fun crop(zoom: Float, x: Float, y: Float) = cropSquare(2000, 1000, 500f, zoom, androidx.compose.ui.geometry.Offset(x, y)).let { (at, side) -> listOf(at.x, at.y, side) }
        assertEquals(listOf(500, 0, 1000), crop(1f, 0f, 0f))
        assertEquals(listOf(0, 0, 1000), crop(1f, 250f, 0f)) // потянули вправо — видно левый край
        assertEquals(listOf(750, 250, 500), crop(2f, 0f, 0f))
        assertEquals(listOf(1000, 0, 1000), crop(1f, -9999f, 0f)) // за край не выходим
    }
}
