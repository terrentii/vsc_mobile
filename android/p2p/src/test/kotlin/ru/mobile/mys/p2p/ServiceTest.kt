package ru.mobile.mys.p2p

import java.io.File
import java.util.concurrent.CopyOnWriteArrayList
import kotlin.test.Test
import kotlin.test.assertContentEquals
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertTrue
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.async
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import ru.mobile.mys.crypto.Memory
import ru.mobile.mys.crypto.deriveChannel
import ru.mobile.mys.crypto.generatePhrase

class ServiceTest {
    @Test fun strangerIsAccepted() = stranger(accept = true)
    @Test fun strangerIsRefused() = stranger(accept = false)

    /** У собеседника новый телефон: фраза верна, но памяти нет. */
    private fun stranger(accept: Boolean) = runBlocking {
        val (server, url) = Core.rendezvous(File.createTempFile("mys-service", ".log"))
        val (sa, sb) = MemoryStore() to MemoryStore()
        val (a, b) = listOf(sa, sb).map { P2PService(it, url, ristretto, connectTimeoutMs = 30_000) }
        val seen = CopyOnWriteArrayList<P2PEvent>()
        val watcher = CoroutineScope(SupervisorJob() + Dispatchers.Unconfined)
        watcher.launch { b.events.collect { seen += it } }
        val old = Memory(ByteArray(32) { 1 })
        fun received(s: MemoryStore, id: Long) = s.messages(id).filter { it.direction == "in" }.map { it.body.decodeToString() }
        try {
            val phrase = generatePhrase()
            val ib = b.resolveConversation(phrase)
            sb.saveMemory(ib, old)
            val ca = async(Dispatchers.IO) { a.startSession(phrase) }
            async(Dispatchers.IO) { b.reconnect(ib) }.await()
            val ia = ca.await()
            assertTrue(seen.single() is P2PEvent.Stranger && b.hasSession(ib))
            a.send(ia, "это я")
            delay(200)
            assertTrue(received(sb, ib).isEmpty() && sb.loadMemory(ib) === old)
            if (accept) {
                b.acceptPeer(ib)
                eventually { received(sb, ib) == listOf("это я") }
                b.send(ib, "узнал")
                eventually { received(sa, ia) == listOf("узнал") }
                assertContentEquals(sa.loadMemory(ia).rs1, sb.loadMemory(ib).rs1)
                assertTrue(seen.any { it is P2PEvent.State && it.connected })
            } else {
                b.stopSession(ib)
                eventually { !a.hasSession(ia) }
                assertTrue(received(sb, ib).isEmpty() && sb.loadMemory(ib) === old)
            }
        } finally {
            a.stop(); b.stop(); watcher.cancel(); server.destroy()
        }
    }

    @Test fun oldChannelIsRenewedNotDuplicated() = runBlocking {
        val store = MemoryStore()
        val s = P2PService(store, "ws://unused", ristretto)
        val (first, second) = listOf("Кот", "Старая фраза").map { store.add(legacyRoomId(it)) }
        assertFailsWith<PhraseNeeded> { s.reconnect(first) }
        assertFalse(s.renew(first, "другая фраза"))
        assertTrue(s.renew(first, "Кот"))
        assertEquals(second, s.resolveConversation("Старая фраза"))
        for ((id, phrase) in listOf(first to "Кот", second to "Старая фраза")) {
            assertEquals(2, store.channel(id).version)
            assertContentEquals(deriveChannel(phrase).roomId, store.channel(id).roomId)
        }
        assertEquals(first, s.resolveConversation("кот")) // регистр теперь не важен
        assertFailsWith<WeakPhrase> { s.resolveConversation("короткая") }
        s.stop()
    }
}
