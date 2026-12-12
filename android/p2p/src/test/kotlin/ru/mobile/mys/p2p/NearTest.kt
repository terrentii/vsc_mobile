package ru.mobile.mys.p2p

import com.goterl.lazysodium.LazySodiumJava
import com.goterl.lazysodium.SodiumJava
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicInteger
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.async
import kotlinx.coroutines.cancel
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Test
import ru.mobile.mys.mesh.LinkCrypto
import ru.mobile.mys.mesh.MemoryWire
import ru.mobile.mys.mesh.MeshConfig
import ru.mobile.mys.mesh.MeshNode
import ru.mobile.mys.mesh.MeshRole
import ru.mobile.mys.mesh.Wire
import ru.mobile.mys.mesh.tagKey

/** Собеседник рядом по радио: сообщения переходят на ближний канал и не теряются, когда он пропадает. */
class NearTest {
    private val sodium = LazySodiumJava(SodiumJava())
    private val crypto = LinkCrypto(sodium, sodium)
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
    private val silent = AtomicBoolean(false)
    private val nodes = List(2) { MeshNode(crypto, MeshConfig(rreqRetryMs = 100)) }

    /** Радио, которое может замолчать, не сообщив об этом. */
    private inner class Radio(private val w: Wire) : Wire by w {
        override suspend fun send(frame: ByteArray) { if (!silent.get()) w.send(frame) }
    }

    private class Side(val store: MemoryStore, val conv: Long, val session: Session, val relayed: AtomicInteger, val relay: Transport) {
        val down = AtomicBoolean(false)
        fun incoming() = store.messages(conv).filter { it.direction == "in" }.map { it.body.decodeToString() }
    }

    @After fun stop() = runBlocking { nodes.forEach { it.close() }; scope.cancel() }

    private suspend fun connect(near: Boolean = true) {
        val (x, y) = MemoryWire.pair()
        scope.launch { nodes[0].serve(Radio(x), near) }
        scope.launch { nodes[1].serve(Radio(y), near) }
        while (nodes.any { it.stats()["neighbors"] != 1L }) kotlinx.coroutines.delay(10)
    }

    private fun sides(): Pair<List<Side>, ByteArray> = runBlocking {
        val prs = deriveRoomParams("рядом").second
        val (ta, tb) = InMemoryTransport.pair()
        val hs = listOf(async { handshake(ta, prs, Role.INITIATOR, ristretto) }, async { handshake(tb, prs, Role.RESPONDER, ristretto) }).map { it.await() }
        val list = listOf(ta, tb).mapIndexed { i, t ->
            val sent = AtomicInteger()
            val relay = object : Transport by t { override suspend fun send(data: ByteArray) { sent.incrementAndGet(); t.send(data) } }
            val store = MemoryStore()
            val conv = store.conversationFor(byteArrayOf(1))
            lateinit var side: Side
            val session = openSession(store.session(conv), relay, hs[i].sk, hs[i].ratchetState, onDisconnect = { side.down.set(true) })
            side = Side(store, conv, session, sent, relay)
            session.start(scope)
            side
        }
        list[0].session.sendPrime()
        eventually { list[1].session.canSend }
        list to hs[0].sk
    }

    private suspend fun goNear(list: List<Side>, sk: ByteArray) {
        list.mapIndexed { i, s ->
            scope.async {
                val (role, route) = nodes[i].find(tagKey(sk), 10_000, near = true)
                s.session.attachNear(NearTransport.open(MeshPathTransport(route), sk, role == MeshRole.INITIATOR, scope, ackMs = 500))
            }
        }.forEach { it.await() }
    }

    @Test fun messagesGoNearAndFilesByInternet() = runBlocking {
        val (list, sk) = sides()
        val (a, b) = list
        connect()
        goNear(list, sk)
        val before = a.relayed.get()
        // Навстречу друг другу: подтверждения не должны ждать чужой отправки
        val many = (1..50).map { "n$it" }
        listOf(a, b).map { s -> async(Dispatchers.Default) { many.forEach { s.session.send(it) } } }.forEach { it.await() }
        eventually { a.incoming() == many && b.incoming() == many }
        assertEquals(before, a.relayed.get())
        a.session.sendFile("f.bin", "application/octet-stream", ByteArray(200_000))
        eventually { b.incoming().size == 51 }
        assertTrue(a.relayed.get() > before, "файл пошёл по радио при живом интернете")
    }

    @Test fun survivesWithoutInternet() = runBlocking {
        val (list, sk) = sides()
        val (a, b) = list
        connect()
        goNear(list, sk)
        a.relay.close()
        a.session.send("без интернета")
        a.session.sendFile("f.bin", "application/octet-stream", ByteArray(200_000) { it.toByte() })
        eventually { b.incoming().size == 2 }
        assertFalse(a.down.get() || b.down.get())
    }

    @Test fun silentRadioLosesNothing() = runBlocking {
        val (list, sk) = sides()
        val (a, b) = list
        connect()
        goNear(list, sk)
        a.session.send("раз")
        silent.set(true)
        a.session.send("два")
        b.session.send("три")
        eventually { b.incoming() == listOf("раз", "два") && a.incoming() == listOf("три") }
        assertFalse(a.session.isNear || a.down.get())
    }

    @Test fun strangerNearbyIsRejected() = runBlocking {
        val (x, y) = InMemoryTransport.pair()
        val other = async { runCatching { NearTransport.open(y, ByteArray(32) { 1 }, false, scope) } }
        assertTrue(runCatching { NearTransport.open(x, ByteArray(32), true, scope) }.exceptionOrNull() is TransportException)
        assertTrue(other.await().isFailure)
    }

    /** Сосед через интернет «рядом» не считается. */
    @Test fun internetNeighbourIsNotNear() = runBlocking {
        connect(near = false)
        val found = nodes.map { n -> async { runCatching { n.find(tagKey(ByteArray(32)), 1_000, near = true) } } }.map { it.await() }
        assertTrue(found.all { it.isFailure })
    }
}
