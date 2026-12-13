package ru.mobile.mys.crypto

import com.goterl.lazysodium.LazySodiumJava
import com.goterl.lazysodium.SodiumJava
import kotlin.random.Random
import kotlin.test.Test
import kotlin.test.assertContentEquals
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertTrue

/** То же, что core/tests/test_login.py и test_pqratchet.py: вмешательство, память, потери. */
class PqTest {
    private val r = Ristretto(LazySodiumJava(SodiumJava()))
    private val prs = ByteArray(32) { it.toByte() }
    private fun flip(b: ByteArray, pos: Int) = b.copyOf().also { it[pos] = (it[pos].toInt() xor 1).toByte() }
    private fun refused(block: () -> Unit) { assertFailsWith<LoginException> { block() } }
    private fun unread(block: () -> Unit) { assertFailsWith<DecryptException> { block() } }

    private fun enter(a: Memory = Memory(), b: Memory = Memory()): Pair<LoginResult, LoginResult> {
        val i = Initiator(r, prs, a)
        val p = Responder(r, prs, i.hs1, b)
        val (hs3, res) = i.finish(p.hs2)
        return res to p.finish(hs3)
    }

    @Test fun everyFieldIsProtected() {
        val i = Initiator(r, prs)
        for (pos in listOf(0, 1, 33, 33 + Kem.EK, 33 + Kem.EK + 16)) refused { i.finish(Responder(r, prs, flip(i.hs1, pos)).hs2) }
        val p = Responder(r, prs, i.hs1)
        for (pos in listOf(0, 1, 33, 33 + Kem.CT, 33 + Kem.CT + 16)) refused { i.finish(flip(p.hs2, pos)) }
        val (hs3, _) = i.finish(p.hs2)
        for (bad in listOf(ByteArray(32), hs3.copyOf(31), EMPTY)) refused { p.finish(bad) }
    }

    @Test fun refusals() {
        val i = Initiator(r, prs)
        refused { i.finish(i.hs1) }
        refused { Responder(r, prs, i.hs1, own = listOf(i.point.copyOf())) }
        refused { i.finish(Responder(r, ByteArray(32), i.hs1).hs2) }
        val zero = i.hs1.copyOf().also { it.fill(0, 1, 33) }
        val badKey = i.hs1.copyOf().also { it.fill(-1, 33, 33 + Kem.EK) }
        for (hs1 in listOf(zero, badKey, i.hs1.copyOf(i.hs1.size - 1), i.hs1 + 0, EMPTY)) refused { Responder(r, prs, hs1) }
    }

    @Test fun memory() {
        val (a, b) = enter()
        assertEquals(Peer.NEW, a.peer)
        var lost = a.memory
        repeat(2) {
            val i = Initiator(r, prs, lost)
            lost = i.finish(Responder(r, prs, i.hs1, b.memory).hs2).second.memory // HS3 не дошёл
        }
        for ((x, y) in listOf(enter(lost, b.memory), enter(b.memory, lost))) {
            assertEquals(Peer.SAME to Peer.SAME, x.peer to y.peer)
            assertContentEquals(x.memory.rs1, y.memory.rs1)
        }
        val (x, y) = enter(Memory(), b.memory)
        assertEquals(Peer.NEW to Peer.CHANGED, x.peer to y.peer)
    }

    private fun pair(): Pair<PqRatchet, PqRatchet> {
        val (a, b) = enter()
        val ra = PqRatchet(a.root, a.xSeed, a.mSeed, true, Entropy(r))
        val rb = PqRatchet(b.root, b.xSeed, b.mSeed, false, Entropy(r))
        assertFailsWith<IllegalStateException> { rb.encrypt(EMPTY) }
        assertEquals(0, rb.decrypt(ra.encrypt(EMPTY)).size)
        return ra to rb
    }

    @Test fun randomOrderLossAndReplay() {
        val rnd = Random(7)
        val (a, b) = pair()
        val flight = mutableListOf<Triple<PqRatchet, ByteArray, String>>()
        var sent = 0
        var read = 0
        repeat(400) {
            if (rnd.nextBoolean() || flight.isEmpty()) {
                val (src, dst) = if (rnd.nextBoolean()) a to b else b to a
                val text = "${sent++}"
                flight += Triple(dst, src.encrypt(text.toByteArray()), text)
            } else {
                val (dst, blob, text) = flight.removeAt(rnd.nextInt(flight.size))
                if (rnd.nextDouble() < 0.15) return@repeat
                assertEquals(text, dst.decrypt(blob).decodeToString())
                read++
                unread { dst.decrypt(blob) }
            }
        }
        assertTrue(read > 100)
    }

    @Test fun tamperingKeepsTheSession() {
        val (a, b) = pair()
        a.decrypt(b.encrypt(EMPTY))
        val blob = a.encrypt("текст".toByteArray())
        val header = RATCHET_OVERHEAD - 16
        for (pos in listOf(0, 32, 32 + Kem.EK, header - 8, header - 4, header - 1, header, blob.size - 1)) unread { b.decrypt(flip(blob, pos)) }
        val badKey = blob.copyOf().also { it.fill(-1, 32, 32 + Kem.EK) }
        for (bad in listOf(EMPTY, blob.copyOf(header), ByteArray(blob.size), ByteArray(blob.size) { -1 }, badKey)) unread { b.decrypt(bad) }
        assertEquals("текст", b.decrypt(blob).decodeToString())
        unread { b.decrypt(flip(a.encrypt(EMPTY), 40)) }
    }

    @Test fun skipLimit() {
        val (a, b) = pair()
        repeat(MAX_SKIP) { a.encrypt(EMPTY) }
        val last = a.encrypt("да".toByteArray())
        val tooFar = a.encrypt("нет".toByteArray())
        unread { b.decrypt(tooFar) }
        assertEquals("да", b.decrypt(last).decodeToString())
        assertEquals("нет", b.decrypt(tooFar).decodeToString())
    }
}
