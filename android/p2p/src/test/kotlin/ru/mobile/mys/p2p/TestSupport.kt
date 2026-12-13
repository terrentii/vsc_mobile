package ru.mobile.mys.p2p

import com.goterl.lazysodium.LazySodiumJava
import com.goterl.lazysodium.SodiumJava
import java.io.File
import java.net.ServerSocket
import kotlin.random.Random
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.channels.ClosedReceiveChannelException
import kotlinx.coroutines.channels.ClosedSendChannelException
import kotlinx.coroutines.delay
import kotlinx.coroutines.withTimeout
import org.json.JSONObject
import org.junit.Assume.assumeTrue
import ru.mobile.mys.crypto.Entropy
import ru.mobile.mys.crypto.Memory
import ru.mobile.mys.crypto.PqRatchet
import ru.mobile.mys.crypto.Ristretto

object Vectors {
    val root: JSONObject by lazy { JSONObject(Vectors::class.java.getResource("/vectors.json")!!.readText()) }
}

val ristretto by lazy { Ristretto(LazySodiumJava(SodiumJava())) }

fun String.unhex(): ByteArray = ByteArray(length / 2) { substring(it * 2, it * 2 + 2).toInt(16).toByte() }
fun ByteArray.hex(): String = joinToString("") { "%02x".format(it) }
fun JSONObject.bytes(key: String): ByteArray = getString(key).unhex()

/** Дуплекс без сети: close() одной стороны обрывает recv() другой (как у десктопа). */
class InMemoryTransport private constructor(
    private val inbox: Channel<ByteArray>,
    private val outbox: Channel<ByteArray>,
) : Transport {
    override suspend fun send(data: ByteArray) {
        try { outbox.send(data) } catch (e: ClosedSendChannelException) { throw TransportException("send в закрытый транспорт") }
    }

    override suspend fun recv(): ByteArray =
        try { inbox.receive() } catch (e: ClosedReceiveChannelException) { throw TransportException("транспорт закрыт") }

    override suspend fun close() {
        outbox.close()
        inbox.close()
    }

    companion object {
        fun pair(): kotlin.Pair<InMemoryTransport, InMemoryTransport> {
            val ab = Channel<ByteArray>(Channel.UNLIMITED)
            val ba = Channel<ByteArray>(Channel.UNLIMITED)
            return InMemoryTransport(ba, ab) to InMemoryTransport(ab, ba)
        }
    }
}

class MemoryStore : P2PStore {
    class Stored(val id: Long, val direction: String, val body: ByteArray, var status: String, val kind: String, val filename: String?)
    class Conv(val id: Long, var roomId: ByteArray) {
        var prs: ByteArray? = null
        var version = 1
        var memory = Memory()
        val messages = mutableListOf<Stored>()
    }

    private var nextId = 1L
    private val convs = mutableListOf<Conv>()

    @Synchronized fun conv(id: Long) = convs.first { it.id == id }
    @Synchronized fun messages(id: Long) = conv(id).messages.toList()
    @Synchronized override fun find(roomId: ByteArray) = convs.find { it.roomId.contentEquals(roomId) }?.id
    @Synchronized override fun add(roomId: ByteArray) = Conv(nextId++, roomId).also { convs += it }.id
    @Synchronized override fun channel(conversationId: Long) = conv(conversationId).let { StoredChannel(it.roomId, it.prs, it.version) }
    @Synchronized override fun setChannel(conversationId: Long, roomId: ByteArray, prs: ByteArray) {
        conv(conversationId).let { it.roomId = roomId; it.prs = prs; it.version = 2 }
    }
    @Synchronized override fun loadMemory(conversationId: Long) = conv(conversationId).memory
    @Synchronized override fun saveMemory(conversationId: Long, memory: Memory) { conv(conversationId).memory = memory }

    @Synchronized private fun add(conv: Long, direction: String, body: ByteArray, status: String, kind: String, filename: String?): Long {
        val m = Stored(nextId++, direction, body, status, kind, filename)
        conv(conv).messages += m
        return m.id
    }

    override fun session(conversationId: Long): SessionStore = object : SessionStore {
        override fun addOutgoing(body: ByteArray, status: String, kind: String, filename: String?, mimeType: String?) =
            add(conversationId, "out", body, status, kind, filename)
        override fun setStatus(messageId: Long, status: String) =
            synchronized(this@MemoryStore) { conv(conversationId).messages.first { it.id == messageId }.status = status }
        override fun receive(body: ByteArray, kind: String, filename: String?, mimeType: String?) =
            add(conversationId, "in", body, "received", kind, filename)
    }
}

/** Ключи переписки, как после входа: сначала инициатор. */
fun ratchets(): List<PqRatchet> {
    val (root, x) = List(2) { Random.nextBytes(32) }
    val m = Random.nextBytes(64)
    return listOf(true, false).map { PqRatchet(root, x, m, it, Entropy(ristretto)) }
}

/** Python ядра; нет DESKTOP_PYTHON — тест пропускается. */
object Core {
    private val root = File(System.getProperty("mys.root"))

    fun start(tool: String, vararg args: String, log: File, env: Map<String, String> = emptyMap()): Process {
        val python = System.getenv("DESKTOP_PYTHON")
        assumeTrue("нужен DESKTOP_PYTHON", python != null)
        return ProcessBuilder(python, root.resolve("tools/$tool").path, root.resolve("../core/src").canonicalPath, *args)
            .redirectErrorStream(true).redirectOutput(log).apply { environment() += env }.start()
    }

    /** → (процесс, адрес). */
    suspend fun rendezvous(log: File): kotlin.Pair<Process, String> {
        val port = ServerSocket(0).use { it.localPort }
        val p = start("rendezvous.py", "$port", log = log)
        eventually(30_000) { "ready" in log.readText() }
        return p to "ws://127.0.0.1:$port/p2p"
    }
}

/** Ждать условия (сеть/корутины асинхронны). */
suspend fun eventually(timeoutMs: Long = 10_000, check: () -> Boolean) = withTimeout(timeoutMs) {
    while (!check()) delay(20)
}
