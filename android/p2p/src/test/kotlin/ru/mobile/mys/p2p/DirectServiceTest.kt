package ru.mobile.mys.p2p

import java.io.File
import java.util.concurrent.CopyOnWriteArrayList
import kotlin.test.assertTrue
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.async
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.collect
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import org.junit.Test

/**
 * Два Kotlin-сервиса через настоящий сервер встреч: сигналинг прямого канала
 * идёт настоящим E2E-путём, а «WebRTC» подменён in-memory парой.
 */
class DirectServiceTest {
    private class Hub { val pair = InMemoryTransport.pair() }

    private class FakeLink(private val hub: Hub) : DirectLink {
        private lateinit var signal: (String) -> Unit
        private lateinit var opened: (Transport) -> Unit
        override fun start(initiator: Boolean, signal: (String) -> Unit, opened: (Transport) -> Unit, closed: () -> Unit) {
            this.signal = signal
            this.opened = opened
            if (initiator) signal("""{"t":"offer","sdp":"fake"}""")
        }
        override fun onSignal(json: String) {
            if ("offer" in json) { signal("""{"t":"answer","sdp":"fake"}"""); opened(hub.pair.second) }
            if ("answer" in json) opened(hub.pair.first)
        }
        override fun restart() {}
        override fun close() {}
    }

    @Test fun twoPeersUpgradeToDirectAndTalk() = runBlocking {
        val log = File.createTempFile("mys-direct", ".log")
        val (server, url) = Core.rendezvous(log)
        val hub = Hub()
        val (sa, sb) = MemoryStore() to MemoryStore()
        val a = P2PService(sa, url, ristretto, connectTimeoutMs = 30_000, directLinks = { FakeLink(hub) })
        val b = P2PService(sb, url, ristretto, connectTimeoutMs = 30_000, directLinks = { FakeLink(hub) })
        val paths = CopyOnWriteArrayList<Boolean>()
        val watcher = CoroutineScope(SupervisorJob() + Dispatchers.Default)
        watcher.launch { a.events.collect { if (it is P2PEvent.Path) paths += it.direct } }
        try {
            val ca = async(Dispatchers.IO) { a.startSession("прямой канал") }
            val cb = async(Dispatchers.IO) { b.startSession("прямой канал") }
            val (ia, ib) = ca.await() to cb.await()
            eventually { a.isDirect(ia) && b.isDirect(ib) }
            a.send(ia, "привет по прямому")
            b.send(ib, "ответ по прямому")
            eventually {
                sb.messages(ib).any { it.direction == "in" && it.body.decodeToString() == "привет по прямому" } &&
                    sa.messages(ia).any { it.direction == "in" && it.body.decodeToString() == "ответ по прямому" }
            }
            eventually { paths.contains(true) }
            assertTrue(a.isDirect(ia))
        } catch (e: Throwable) {
            throw AssertionError("rendezvous:\n" + log.readText().takeLast(2000), e)
        } finally {
            a.stop(); b.stop(); watcher.cancel(); server.destroy()
        }
    }
}
