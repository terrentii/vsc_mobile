package ru.mobile.mys

import android.os.Build
import androidx.test.platform.app.InstrumentationRegistry
import java.io.File
import kotlinx.coroutines.*
import org.junit.Test
import ru.mobile.mys.crypto.*
import ru.mobile.mys.mesh.*
import ru.mobile.mys.p2p.*
import ru.mobile.mys.radio.BleMesh

/** Строка: что, версия, номер, наносекунды. */
class Bench {
    private val args = InstrumentationRegistry.getArguments()
    private val ctx = InstrumentationRegistry.getInstrumentation().targetContext
    private val r = Ristretto(sodium)
    private val n = args.getString("n")?.toInt() ?: 50
    private val out = File(ctx.externalMediaDirs.first().apply { mkdirs() }, "${args.getString("out") ?: "cpu"}.csv").apply { writeText("") }
    private fun log(what: String, v: Int, i: Int, ns: Long) = out.appendText("$what,$v,$i,$ns\n")
    private inline fun time(what: String, v: Int, i: Int, f: () -> Unit) { val t = System.nanoTime(); f(); log(what, v, i, System.nanoTime() - t) }

    @Test fun cpu() {
        val phrase = "иметь навык абсурд тираж фигура жадный сугроб диван"
        for (i in 0 until n) {
            time("phrase", 1, i) { deriveRoomParams(phrase) }
            time("phrase", 2, i) { deriveChannel(phrase) }
        }
        val prs = ByteArray(32) { 3 }
        val mem = Memory(ByteArray(32) { 4 })
        for (i in -20 until n * 4) {
            time("login", 1, i) { v1(prs) }
            time("login", 2, i) { v2(prs, mem) }
        }
        val (a1, b1, tk) = v1(prs)
        val (a2, b2) = v2(prs, mem)
        open(b1, tk, seal(a1, tk, ByteArray(0)))
        b2.decrypt(a2.encrypt(ByteArray(0)))
        val text = ByteArray(101) { 1 }
        for (i in -20 until n * 4) {
            time("pair", 1, i) { open(a1, tk, seal(b1, tk, text)); open(b1, tk, seal(a1, tk, text)) }
            time("pair", 2, i) { a2.decrypt(b2.encrypt(text)); b2.decrypt(a2.encrypt(text)) }
        }
        val c1 = ByteArray(65536 + 21)
        val c2 = ByteArray(61440 + 21)
        for (i in -5 until n) {
            time("file1m", 1, i) { repeat(16) { open(b1, tk, seal(a1, tk, c1)) } }
            time("file1m", 2, i) { repeat(18) { b2.decrypt(a2.encrypt(c2)) } } // 17,07 куска, последний неполный
        }
    }

    private fun v1(prs: ByteArray): Triple<RatchetState, RatchetState, ByteArray> {
        val sid = deriveSid(prs)
        val (sa, ya) = cpaceMsg(r, prs, sid)
        val (sb, yb) = cpaceMsg(r, prs, sid)
        val (ia, ib) = cpaceFinish(r, sa, yb) to cpaceFinish(r, sb, ya)
        check(confirmMac(ia, ya, yb).contentEquals(confirmMac(ib, yb, ya)))
        val (ka, pa) = deriveSessionKeys(ia)
        val (kb, pb) = deriveSessionKeys(ib)
        return Triple(ratchetInitAlice(ka, pa.second), ratchetInitBob(kb, pb), deriveTransformKey(ka))
    }

    private fun v2(prs: ByteArray, m: Memory): Pair<PqRatchet, PqRatchet> {
        val a = Initiator(r, prs, m)
        val b = Responder(r, prs, a.hs1, m)
        val (hs3, ra) = a.finish(b.hs2)
        val rb = b.finish(hs3)
        return PqRatchet(ra.root, ra.xSeed, ra.mSeed, true, Entropy(r)) to PqRatchet(rb.root, rb.xSeed, rb.mSeed, false, Entropy(r))
    }

    private class Counter(val t: Transport) : Transport by t {
        var bytes = 0L
        override suspend fun send(data: ByteArray) { bytes += data.size; t.send(data) }
        override suspend fun recv() = t.recv().also { bytes += it.size }
    }

    /** Два телефона: входы и обмены сообщениями по очереди на одном соединении. path=ble или адрес wss. */
    @Test fun two() = runBlocking(Dispatchers.Default) {
        val prs = args.getString("prs")!!.let { s -> ByteArray(32) { s.substring(it * 2, it * 2 + 2).toInt(16).toByte() } }
        val path = args.getString("path")!!
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
        var ble: BleMesh? = null
        var node: MeshNode? = null
        try {
            val t0 = System.nanoTime()
            val (role, transport) = if (path == "ble") {
                node = MeshNode(LinkCrypto(sodium, sodium))
                ble = BleMesh(ctx, node, scope)
                check(ble.start()) { "Bluetooth выключен" }
                val (mr, route) = node.find(tagKey(prs), 180_000)
                (if (mr == MeshRole.INITIATOR) Role.INITIATOR else Role.RESPONDER) to MeshPathTransport(route)
            } else pair(defaultHttp(), path, null, prs, prs, 180_000).let { it.role to it.transport }
            log("find", 0, 0, System.nanoTime() - t0)
            val t = Counter(transport)
            val me = role == Role.INITIATOR
            val text = ByteArray(101) { 1 }
            for (i in -2 until n) for (v in 1..2) {
                // Начинаем вместе: отвечающий говорит, что готов
                if (me) { check(t.recv().size == 1) } else t.send(byteArrayOf(0))
                t.bytes = 0
                val s = System.nanoTime()
                val enc: (ByteArray) -> ByteArray
                val dec: (ByteArray) -> ByteArray
                if (v == 1) {
                    val h = handshake(t, prs, role, r)
                    val tk = deriveTransformKey(h.sk)
                    enc = { seal(h.ratchetState, tk, it) }; dec = { open(h.ratchetState, tk, it) }
                } else {
                    val l = login(t, prs, role, Memory(), mutableListOf(), r)
                    val q = PqRatchet(l.root, l.xSeed, l.mSeed, me, Entropy(r))
                    enc = q::encrypt; dec = q::decrypt
                }
                log("login-$role", v, i, System.nanoTime() - s)
                log("login-bytes", v, i, t.bytes)
                repeat(3) { k ->
                    t.bytes = 0
                    val m = System.nanoTime()
                    if (me) { t.send(enc(text)); dec(t.recv()) } else { dec(t.recv()); t.send(enc(text)) }
                    if (me) { log("round", v, i * 3 + k, System.nanoTime() - m); log("round-bytes", v, i * 3 + k, t.bytes) }
                }
            }
            delay(1_000)
            transport.close()
        } finally {
            ble?.stop(); node?.close(); scope.cancel()
        }
        Unit
    }
}
