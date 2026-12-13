package ru.mobile.mys.crypto

import com.goterl.lazysodium.LazySodiumJava
import com.goterl.lazysodium.SodiumJava
import java.security.MessageDigest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue
import org.json.JSONArray
import org.json.JSONObject

/** Те же примеры, что и core/tests/test_p2p_vectors.py: байты обязаны совпасть. */
class P2P2VectorsTest {
    private val r = Ristretto(LazySodiumJava(SodiumJava()))
    private fun load(name: String) = JSONObject(javaClass.getResource("/$name")!!.readText())
    private val v = load("p2p2.json")

    private inner class Replay(draws: JSONArray) : Entropy(r) {
        private val left = (0 until draws.length()).map { draws.getJSONArray(it) }.toMutableList()
        private fun next(name: String): List<ByteArray> {
            val d = left.removeAt(0)
            assertEquals(name, d.getString(0))
            return (1 until d.length()).map { d.getString(it).unhex() }
        }
        override fun random(size: Int) = next("random").single()
        override fun scalar() = next("scalar").single()
        override fun x25519() = x25519KeypairFromSeed(next("x25519").single())
        override fun kemSeed() = next("mlkem").single()
        override fun encaps(ek: ByteArray) = next("encaps").let { (ss, ct) -> ss to ct }
        fun done() = assertTrue(left.isEmpty())
    }

    private fun memory(a: JSONArray) =
        Memory(a.optString(0, null)?.unhex(), a.optString(1, null)?.unhex())

    private fun Memory.hexes() = listOf(rs1?.hex(), rs2?.hex())

    @Test fun phrases() {
        assertEquals(v.getString("words"), MessageDigest.getInstance("SHA-256").digest(WORDS.joinToString("\n").toByteArray()).hex())
        assertEquals(8, generatePhrase().split(" ").filter { it in WORDS }.size)
        for (p in v.getJSONArray("phrases").objects()) {
            assertEquals(p.getString("normalized"), normalizePhrase(p.getString("phrase")).hex())
            val c = deriveChannel(p.getString("phrase"))
            assertEquals(p.getString("room_id"), c.roomId.hex())
            assertEquals(p.getString("prs"), c.prs.hex())
        }
        val spaces = v.getJSONArray("spaces").map { (it as Int).toChar() }.toSet()
        for (n in 0..0xffff) {
            val ch = n.toChar()
            if (!ch.isSurrogate()) assertEquals(ch in spaces, normalizePhrase("a${ch}b").decodeToString() == "a b", "U+%04X".format(n))
        }
    }

    @Test fun logins() {
        for (l in v.getJSONArray("logins").objects()) {
            val e = Replay(l.getJSONArray("draws"))
            val i = Initiator(r, l.bytes("prs"), memory(l.getJSONArray("memory_i")), e)
            assertEquals(l.getString("hs1"), i.hs1.hex())
            val b = Responder(r, l.bytes("prs"), i.hs1, memory(l.getJSONArray("memory_r")), entropy = e)
            assertEquals(l.getString("hs2"), b.hs2.hex())
            val (hs3, ri) = i.finish(b.hs2)
            assertEquals(l.getString("hs3"), hs3.hex())
            val rr = b.finish(hs3)
            e.done()
            for ((side, res) in listOf("i" to ri, "r" to rr)) {
                assertEquals(l.getString("peer_$side"), res.peer.name.lowercase())
                assertEquals(memory(l.getJSONArray("new_memory_$side")).hexes(), res.memory.hexes())
                assertEquals(
                    listOf("root", "x_seed", "m_seed", "near").map(l::getString),
                    listOf(res.root, res.xSeed, res.mSeed, res.near).map { it.hex() },
                )
            }
        }
    }

    @Test fun ratchet() {
        val t = v.getJSONObject("ratchet")
        val e = Replay(t.getJSONArray("draws"))
        val sides = listOf("i", "r").associateWith { PqRatchet(t.bytes("root"), t.bytes("x_seed"), t.bytes("m_seed"), it == "i", e) }
        assertFalse(sides.getValue("r").canSend)
        val messages = t.getJSONArray("messages").objects()
        var sent = 0
        for (step in t.getJSONArray("steps")) {
            if (step is String) {
                val m = messages[sent++]
                assertEquals(step, m.getString("from"))
                assertEquals(m.getString("blob"), sides.getValue(step).encrypt(m.bytes("text")).hex())
            } else {
                val m = messages[step as Int]
                val to = if (m.getString("from") == "i") "r" else "i"
                assertEquals(m.getString("text"), sides.getValue(to).decrypt(m.bytes("blob")).hex())
            }
        }
        e.done()
    }

    @Test fun officialMlKem() {
        val k = load("mlkem768.json")
        for (t in k.getJSONArray("keygen").objects()) {
            val ek = Kem.publicKey(t.bytes("seed"))
            assertEquals(t.getString("ek_sha256"), MessageDigest.getInstance("SHA-256").digest(ek).hex())
        }
        for (t in k.getJSONArray("decaps").objects()) {
            assertEquals(t.getString("ss"), Kem.decaps(t.bytes("seed"), t.bytes("ct")).hex(), t.getString("comment"))
        }
    }
}
