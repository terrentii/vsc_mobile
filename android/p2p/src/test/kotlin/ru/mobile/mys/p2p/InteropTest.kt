package ru.mobile.mys.p2p

import java.io.File
import java.security.MessageDigest
import java.util.concurrent.TimeUnit
import kotlin.io.path.createTempDirectory
import kotlin.random.Random
import kotlin.test.assertEquals
import kotlin.test.assertTrue
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.delay
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.junit.Test

/** Kotlin ↔ настоящий P2PService на Python через настоящий сервер встреч. Нужен DESKTOP_PYTHON, иначе пропуск. */
class InteropTest {
    @Test fun kotlinJoinsSecond() = interop(kotlinFirst = false)

    @Test fun kotlinJoinsFirst() = interop(kotlinFirst = true)

    private fun interop(kotlinFirst: Boolean) = runBlocking {
        val tmp = createTempDirectory("mys-interop").toFile()
        val (server, url) = Core.rendezvous(tmp.resolve("server.log"))
        val phrase = "интероп ${System.nanoTime()}"
        fun startPeer() = Core.start("desktop_peer.py", url, phrase, tmp.path, log = tmp.resolve("peer.log"))
        val store = MemoryStore()
        val service = P2PService(store, url, ristretto, connectTimeoutMs = 60_000)
        var peer: Process? = null
        try {
            if (!kotlinFirst) { peer = startPeer(); delay(2_000) }
            val conv = async(Dispatchers.IO) { service.startSession(phrase) }
            if (kotlinFirst) { delay(2_000); peer = startPeer() }
            val id = withTimeout(90_000) { conv.await() }
            assertEquals(if (kotlinFirst) Role.INITIATOR else Role.RESPONDER, service.roleOf(id))

            service.send(id, "привет")
            awaitReply(store, id, "echo: привет")
            val file = Random(42).nextBytes(200_000)
            service.sendFile(id, "data.bin", "application/octet-stream", file)
            awaitReply(store, id, "sha256:" + MessageDigest.getInstance("SHA-256").digest(file).hex())
            service.send(id, "bye")
            assertTrue(peer!!.waitFor(30, TimeUnit.SECONDS), "десктоп-пир не завершился")
            assertEquals(0, peer!!.exitValue())
        } catch (e: Throwable) {
            throw AssertionError("peer.log:\n${tmp.resolve("peer.log").readTextOrEmpty()}\nserver.log:\n${tmp.resolve("server.log").readTextOrEmpty().takeLast(3000)}", e)
        } finally {
            service.stop()
            peer?.destroy()
            server.destroy()
        }
    }

    private suspend fun awaitReply(store: MemoryStore, id: Long, text: String) = eventually(30_000) {
        store.messages(id).any { it.direction == "in" && it.body.decodeToString() == text }
    }

    private fun File.readTextOrEmpty() = if (exists()) readText() else ""
}
