package ru.mobile.mys.p2p

import java.util.concurrent.atomic.AtomicBoolean
import kotlin.random.Random
import kotlin.test.Test
import kotlin.test.assertContentEquals
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.runBlocking
import ru.mobile.mys.crypto.PqRatchet

class SessionTest {
    private class Side(val store: MemoryStore, val conv: Long, val session: Session, val transport: InMemoryTransport)

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
    private val disconnected = AtomicBoolean(false)

    private fun pair(bobTrusts: Boolean = true): kotlin.Pair<Side, Side> {
        val (ta, tb) = InMemoryTransport.pair()
        val (a, b) = ratchets()
        fun side(t: InMemoryTransport, r: PqRatchet, trusted: Boolean): Side {
            val store = MemoryStore()
            val conv = store.add(byteArrayOf(1))
            val s = Session(t, r, store.session(conv), onDisconnect = { disconnected.set(true) }, trusted = trusted)
            s.start(scope)
            return Side(store, conv, s, t)
        }
        return side(ta, a, true) to side(tb, b, bobTrusts)
    }

    private fun Side.incoming() = store.messages(conv).filter { it.direction == "in" }

    @Test fun responderQueuesUntilPrimeThenBothWays() = runBlocking {
        val (alice, bob) = pair()
        bob.session.send("рано")
        assertEquals("pending", bob.store.messages(bob.conv).single().status)
        alice.session.sendPrime()
        eventually { alice.incoming().size == 1 }
        assertEquals("рано", alice.incoming()[0].body.decodeToString())
        assertEquals("sent", bob.store.messages(bob.conv).single().status)
        alice.session.send("привет")
        eventually { bob.incoming().size == 1 }
        assertEquals("привет", bob.incoming()[0].body.decodeToString())
        scope.cancel()
    }

    @Test fun fileArrivesWhole() = runBlocking {
        val (alice, bob) = pair()
        alice.session.sendPrime()
        eventually { bob.session.canSend }
        val data = Random(7).nextBytes(200_000)
        alice.session.sendFile("снимок.png", "image/png", data)
        eventually { bob.incoming().size == 1 }
        val got = bob.incoming()[0]
        assertContentEquals(data, got.body)
        assertEquals(listOf("image", "снимок.png"), listOf(got.kind, got.filename))
        scope.cancel()
    }

    @Test fun garbageIsDroppedSessionSurvives() = runBlocking {
        val (alice, bob) = pair()
        alice.transport.send(byteArrayOf(1, 2, 3))
        alice.transport.send(encodeMessage(Msg.Data(Random(1).nextBytes(80))))
        alice.transport.send(encodeMessage(Msg.Hs3(ByteArray(32))))
        alice.session.send("живой")
        eventually { bob.incoming().size == 1 }
        assertEquals("живой", bob.incoming()[0].body.decodeToString())
        scope.cancel()
    }

    @Test fun strangerWaitsForTheAnswer() = runBlocking {
        val (alice, bob) = pair(bobTrusts = false)
        alice.session.sendPrime()
        alice.session.send("это я")
        bob.session.send("кто это?")
        delay(200)
        assertTrue(bob.incoming().isEmpty() && alice.incoming().isEmpty() && !bob.session.canSend)
        bob.session.approve()
        eventually { alice.incoming().size == 1 }
        assertEquals(listOf("это я"), bob.incoming().map { it.body.decodeToString() })
        alice.session.send("дальше")
        eventually { bob.incoming().size == 2 }
        scope.cancel()
    }

    @Test fun strangerCannotFillMemory() = runBlocking {
        val (alice, _) = pair(bobTrusts = false)
        val frame = encodeMessage(Msg.Data(ByteArray(1 shl 20)))
        repeat(MAX_HELD shr 20) { alice.transport.send(frame) }
        delay(200)
        assertFalse(disconnected.get())
        alice.transport.send(frame)
        eventually { disconnected.get() }
        scope.cancel()
    }

    @Test fun peerCloseNotifiesDisconnect() = runBlocking {
        val (alice, _) = pair()
        alice.session.close()
        eventually { disconnected.get() }
        scope.cancel()
    }
}
