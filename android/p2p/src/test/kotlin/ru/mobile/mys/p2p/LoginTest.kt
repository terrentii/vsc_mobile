package ru.mobile.mys.p2p

import java.io.DataInputStream
import java.io.DataOutputStream
import java.io.File
import java.util.concurrent.TimeUnit
import kotlin.random.Random
import kotlin.test.assertContentEquals
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertIs
import kotlin.test.assertTrue
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeout
import org.junit.Assume.assumeTrue
import org.junit.Test
import ru.mobile.mys.crypto.Entropy
import ru.mobile.mys.crypto.Memory
import ru.mobile.mys.crypto.Peer
import ru.mobile.mys.crypto.PqRatchet

class LoginTest {
    private val prs = ByteArray(32) { it.toByte() }

    private fun both(ownA: MutableList<ByteArray>, ownB: MutableList<ByteArray>, prsB: ByteArray = prs) = runBlocking {
        val (ta, tb) = InMemoryTransport.pair()
        suspend fun side(t: Transport, key: ByteArray, role: Role, own: MutableList<ByteArray>) =
            runCatching { login(t, key, role, Memory(), own, ristretto) }.also { t.close() }
        withTimeout(5_000) {
            listOf(async { side(ta, prs, Role.INITIATOR, ownA) }, async { side(tb, prsB, Role.RESPONDER, ownB) }).awaitAll()
        }
    }

    @Test fun agreesAndForgetsOwnPoint() {
        val own = mutableListOf<ByteArray>()
        val (a, b) = both(own, mutableListOf()).map { it.getOrThrow() }
        assertContentEquals(a.root, b.root)
        assertTrue(own.isEmpty())
    }

    @Test fun refusesOtherPhraseAndItself() {
        assertIs<PakeException>(both(mutableListOf(), mutableListOf(), ByteArray(32))[0].exceptionOrNull())
        val own = mutableListOf<ByteArray>()
        assertIs<PakeException>(both(own, own)[1].exceptionOrNull())
    }

    /** Посредник возвращает устройству его же кадры: в версии 1 такой вход принимался. */
    @Test fun refusesMirror() = runBlocking {
        val (t, mirror) = InMemoryTransport.pair()
        val reflect = launch { while (true) mirror.send(mirror.recv()) }
        assertFailsWith<PakeException> {
            withTimeout(5_000) { login(t, prs, Role.INITIATOR, Memory(), mutableListOf(), ristretto) }
        }
        reflect.cancel()
    }

    /** Нужен DESKTOP_PYTHON, иначе пропуск. */
    @Test fun talksToPythonInBothRoles() = runBlocking {
        val python = System.getenv("DESKTOP_PYTHON")
        assumeTrue("нужен DESKTOP_PYTHON", python != null)
        val root = File(System.getProperty("mys.root"))
        var memory = Memory()
        // Роли меняются, память переходит из входа в вход
        for ((n, role) in listOf(Role.INITIATOR, Role.RESPONDER, Role.INITIATOR).withIndex()) {
            val log = File.createTempFile("login-peer", ".log")
            val peer = ProcessBuilder(
                python, root.resolve("tools/login_peer.py").path, root.resolve("../core/src").canonicalPath,
                prs.hex(), "${1 - role.ordinal}", memory.rs1?.hex() ?: "-",
            ).redirectError(log).start()
            try {
                val t = ProcessTransport(peer)
                withTimeout(30_000) {
                    val res = login(t, prs, role, memory, mutableListOf(), ristretto)
                    assertEquals(if (n == 0) Peer.NEW else Peer.SAME, res.peer)
                    val ratchet = PqRatchet(res.root, res.xSeed, res.mSeed, role == Role.INITIATOR, Entropy(ristretto))
                    if (role == Role.INITIATOR) t.send(ratchet.encrypt(ByteArray(0)))
                    else assertEquals(0, ratchet.decrypt(t.recv()).size)
                    for (size in listOf(1, 100, 61_440)) {
                        val text = Random(size).nextBytes(size)
                        t.send(ratchet.encrypt(text))
                        assertContentEquals(text.reversedArray(), ratchet.decrypt(t.recv()))
                    }
                    t.send(ratchet.encrypt(ByteArray(0)))
                    assertTrue(peer.waitFor(10, TimeUnit.SECONDS))
                    assertEquals("${res.peer.name.lowercase()} ${res.memory.rs1!!.hex()}", log.readLines().last())
                    memory = res.memory
                }
            } catch (e: Throwable) {
                throw AssertionError("Python:\n${log.readText()}", e)
            } finally {
                peer.destroy()
                log.delete()
            }
        }
    }

    private class ProcessTransport(p: Process) : Transport {
        private val input = DataInputStream(p.inputStream)
        private val output = DataOutputStream(p.outputStream)
        override suspend fun send(data: ByteArray) = withContext(Dispatchers.IO) {
            output.writeInt(data.size); output.write(data); output.flush()
        }
        override suspend fun recv() = withContext(Dispatchers.IO) { ByteArray(input.readInt()).also(input::readFully) }
        override suspend fun close() = Unit
    }
}
