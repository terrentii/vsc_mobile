package ru.mobile.mys.central

import java.util.UUID
import kotlin.test.assertContentEquals
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertNull
import kotlin.test.assertTrue
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.junit.Assume.assumeTrue
import org.junit.Test

/** Против запущенного сервера: MYS_SERVER=http://localhost:8000. */
class LiveServerTest {
    private val url: String? = System.getenv("MYS_SERVER")

    private suspend fun eventually(timeoutMs: Long = 10_000, check: suspend () -> Boolean) = withTimeout(timeoutMs) {
        while (!check()) delay(50)
    }

    private fun live(block: suspend () -> Unit) = runBlocking {
        assumeTrue("нужен MYS_SERVER", url != null)
        block()
    }

    private fun user() = "u" + UUID.randomUUID().toString().take(8)

    private suspend fun service(store: MemoryCentralStore = MemoryCentralStore(), name: String = user()) =
        CentralService(store, roomPollMs = 0).also { it.login(url!!, name, "pw-$name", register = true) } to store

    @Test fun dialogInviteAcceptTypingReadTitleLeave() = live {
        val nameB = user()
        val (a, sa) = service()
        val (b, sb) = service(name = nameB)
        eventually { a.liveConnected && b.liveConnected }
        val convA = a.invite(nameB)
        assertTrue(a.meta(convA)!!.pendingInvite)
        // приглашение долетает живьём (room_updated по /ws)
        eventually(20_000) { b.metas.value.values.any { it.role == "invited" } }
        val convB = b.metas.value.entries.first { it.value.role == "invited" }.key
        assertTrue(b.roomOp(convB) { dialogAction(it, "accept") }!!.isDialog)
        eventually(20_000) { a.meta(convA)?.isDialog == true }

        val typed = java.util.concurrent.atomic.AtomicBoolean(false)
        val watch = kotlinx.coroutines.GlobalScope.launch {
            a.events.collect { if (it is CentralEvent.Room && it.kind == "typing" && it.conversationId == convA) typed.set(true) }
        }
        b.typing(convB)
        eventually(20_000) { typed.get() }
        watch.cancel()

        b.send(convB, "привет")
        eventually(20_000) { sa.messages(convA).any { it.wireSeq != null } }
        val wire = sa.messages(convA).mapNotNull { it.wireSeq }.max()
        a.markRead(convA, wire)
        eventually(20_000) { b.meta(convB)?.peerRead == wire }

        assertEquals("Друг", a.roomOp(convA) { setTitle(it, "Друг") }!!.title)
        assertEquals(nameB, a.meta(convA)!!.peer)
        assertTrue(b.meta(convB)!!.title != "Друг")
        assertEquals(null, b.roomOp(convB) { leaveRoom(it) })
        assertTrue(sb.conversations().none { it == convB })
        eventually(20_000) { a.meta(convA)?.isDialog == false }
    }

    @Test fun createJoinSendLiveEditDelete() = live {
        val (a, sa) = service()
        val (b, sb) = service()
        val convA = a.createRoom("проект")
        val code = a.roomCode(convA)!!
        assertEquals(10, code.length)
        val convB = b.joinRoom(code)
        assertEquals(code, b.roomCode(convB))
        eventually { b.liveConnected }

        val idA = a.send(convA, "привет")
        val mine = sa.get(idA)!!
        assertEquals("sent", mine.status)
        eventually { sb.messages(convB).any { it.body?.decodeToString() == "привет" } }
        val got = sb.messages(convB).single { it.direction == "in" }
        assertEquals(mine.wireSeq, got.wireSeq)

        a.edit(idA, "привет!")
        eventually { sb.get(got.id)?.body?.decodeToString() == "привет!" }
        a.delete(idA)
        eventually { sb.get(got.id) == null }
        assertNull(sa.get(idA))

        assertEquals("not_found", assertFailsWith<ServerException> { b.joinRoom("0000000000") }.code)
        a.stop(); b.stop()
    }

    @Test fun noDuplicatesAfterResyncAndOwnEcho() = live {
        val (a, sa) = service()
        val conv = a.createRoom("эхо")
        eventually { a.liveConnected }
        repeat(3) { a.send(conv, "сообщение $it") }
        delay(500) // эхо по /ws успевает прийти
        a.resync()
        a.resync()
        assertEquals(3, sa.messages(conv).size)
        assertTrue(sa.messages(conv).all { it.direction == "out" && it.status == "sent" && it.wireSeq != null })
        a.stop()
    }

    private val png = java.util.Base64.getDecoder().decode("iVBORw0KGgoAAAANSUhEUgAAAAEAAAABCAYAAAAfFcSJAAAADUlEQVR42mP8z8BQDwAEhQGAhKmMIQAAAABJRU5ErkJggg==")

    private fun file(name: String, mime: String, data: ByteArray, peaks: List<Int> = emptyList()) =
        Outgoing(name, mime, data.size.toLong(), thumb = data.takeIf { mime.startsWith("image/") }, peaks = peaks, duration = 2.0) { data.inputStream() }

    @Test fun profilePhotoPasswordSessions() = live {
        val name = user()
        val (a, _) = service(name = name)
        val (b, _) = service()
        val room = a.createRoom("люди")
        val roomB = b.joinRoom(a.roomCode(room)!!)
        eventually { b.liveConnected }
        assertEquals("Мария", a.api().setMe(name = "Мария").name)
        val rev = a.api().putMyAvatar(png).avatarRev
        assertTrue(rev > 0)
        eventually { b.meta(roomB)?.let { it.names[name] == "Мария" && it.avatars[name] == rev } == true }
        assertTrue(b.api().userAvatar(name, rev).isNotEmpty())
        assertEquals(0, a.api().deleteMyAvatar().avatarRev)
        assertEquals(null, a.api().setMe(name = "").name)
        assertEquals(false, a.api().setMe(shareRead = false).shareRead)

        val other = RestClient(url!!).also { it.login(name, "pw-$name") }
        assertEquals("wrong_password", runCatching { a.api().changePassword("не тот", "новый-пароль") }.exceptionOrNull().let { (it as ServerException).code })
        a.api().changePassword("pw-$name", "новый-пароль")
        assertTrue(runCatching { other.me() }.exceptionOrNull() is AuthException)
        assertEquals(name, a.api().me().login) // здесь остались в аккаунте
        eventually { a.liveConnected }
        val again = RestClient(url).also { it.login(name, "новый-пароль") }
        a.api().logoutOthers()
        assertTrue(runCatching { again.me() }.exceptionOrNull() is AuthException)
        a.stop(); b.stop()
    }

    @Test fun albumPollPinForwardSchedule() = live {
        val (a, sa) = service()
        val (b, sb) = service()
        val convA = a.createRoom("новое")
        val convB = b.joinRoom(a.roomCode(convA)!!)
        eventually { a.liveConnected && b.liveConnected }
        fun last() = sb.messages(convB).lastOrNull()?.let { Extra.parse(it.extra) }

        val big = ByteArray(5_000_000) { (it * 31).toByte() } // больше одного куска
        val album = a.send(convA, "подпись", files = listOf(file("ф.png", "image/png", png), file("большой.bin", "application/octet-stream", big)))
        eventually { last()?.attachments?.size == 2 }
        val got = sb.messages(convB).last()
        assertEquals("подпись", got.body!!.decodeToString())
        assertEquals(listOf("image", "file"), last()!!.attachments.map { it.kind })
        assertContentEquals(big, b.media(convB, last()!!.attachments[1].file))
        assertTrue(a.uploads.isEmpty())

        a.send(convA, "", files = listOf(file("Голосовое.m4a", "audio/mp4", ByteArray(5_000), listOf(5, 90, 10))))
        eventually { last()?.attachments?.singleOrNull()?.kind == "voice" }
        assertEquals(listOf(5, 90, 10), last()!!.attachments[0].peaks)

        a.sendPoll(convA, "Когда?", listOf("Сегодня", "Завтра"), false)
        eventually { last()?.poll != null }
        val poll = sb.messages(convB).last()
        b.updatePoll(convB) { vote(poll.wireSeq!!, setOf(1)) }
        assertEquals(setOf(1), last()!!.poll!!.mine)
        a.updatePoll(convA) { closePoll(poll.wireSeq!!) }
        eventually { last()?.poll?.closed == true }
        assertEquals(setOf(1), last()!!.poll!!.mine) // в рассылке моего голоса нет, но он не теряется

        a.api().pinMessage(got.wireSeq!!, true)
        eventually { Extra.parse(sb.get(got.id)!!.extra).pinned }
        assertEquals(listOf(got.wireSeq), b.api().pins(b.roomOf(convB)).map { it.id })

        val other = b.createRoom("куда")
        b.forward(listOf(got.wireSeq!!), other)
        assertEquals(sa.get(album)!!.sender ?: a.session!!.username, Extra.parse(sb.messages(other).single { it.wireSeq != null }.extra).forwardedFrom)

        repeat(30) { b.forward(listOf(got.wireSeq!!), other) }
        delay(500)
        assertEquals(sb.messages(other).size, sb.messages(other).distinctBy { it.wireSeq }.size)

        a.schedule(convA, "потом", System.currentTimeMillis() + 3_600_000, null)
        val s = a.api().scheduled(a.roomOf(convA)).single()
        assertEquals("потом", s.body)
        a.api().editScheduled(s.id, body = "позже")
        assertEquals("позже", a.api().scheduled(a.roomOf(convA)).single().body)
        a.api().cancelScheduled(s.id)
        assertTrue(a.api().scheduled(a.roomOf(convA)).isEmpty())
        a.stop(); b.stop()
    }

    @Test fun offlineEditsAndDeletesAreCaughtUp() = live {
        val name = user()
        val (a, sa) = service(name = name)
        val conv = a.createRoom("без сети")
        val (one, two) = a.send(conv, "первое") to a.send(conv, "второе")
        val (w1, w2) = sa.get(one)!!.wireSeq!! to sa.get(two)!!.wireSeq!!
        a.stop()
        val other = CentralService(MemoryCentralStore(), roomPollMs = 0).also { it.login(url!!, name, "pw-$name") }
        other.api().editMessage(w1, "исправлено")
        other.api().deleteMessage(w2)
        other.stop()

        val back = CentralService(sa, roomPollMs = 0).also { it.resume() }
        back.refresh(conv)
        assertEquals(listOf("исправлено"), sa.messages(conv).map { it.body!!.decodeToString() })
        assertTrue(Extra.parse(sa.get(one)!!.extra).edited)
        back.stop()
    }

    @Test fun resumeLogoutAndDeadToken() = live {
        val store = MemoryCentralStore()
        val name = user()
        val (a, _) = service(store, name)
        a.setWipeOnLogout(true)
        val conv = a.createRoom("комната")
        a.stop()

        val resumed = CentralService(store, roomPollMs = 0)
        assertEquals(name, resumed.resume()!!.username)
        assertTrue(conv in store.conversations()) // плюс личная комната, созданная регистрацией
        resumed.logout()
        assertNull(store.setting("central.token"))
        assertTrue(store.conversations().isEmpty()) // wipe_on_logout
        resumed.stop()

        store.setSetting("central.server_url", url!!)
        store.setSetting("central.username", name)
        store.setSetting("central.user_id", "1")
        store.setSetting("central.token", "deadbeef") // протухший токен
        val dead = CentralService(store, roomPollMs = 0)
        assertFailsWith<AuthException> { dead.resume() }
        assertNull(store.setting("central.token"))
        dead.stop()
    }
}
