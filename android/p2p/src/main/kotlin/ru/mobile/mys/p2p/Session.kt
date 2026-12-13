package ru.mobile.mys.p2p

import java.io.ByteArrayOutputStream
import java.nio.ByteBuffer
import java.security.MessageDigest
import java.security.SecureRandom
import java.util.concurrent.atomic.AtomicBoolean
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import ru.mobile.mys.crypto.DecryptException
import ru.mobile.mys.crypto.PqRatchet

/** Сколько байт от неузнанного собеседника ждёт ответа человека: один самый большой файл с запасом. */
internal const val MAX_HELD = 64 * 1024 * 1024

/**
 * Переписка поверх готового входа — порт mys_decentralized/session.py.
 *
 * Битый/повторный кадр отбрасывается, сессия жива. RESPONDER до prime-кадра
 * копит исходящие в очереди. Ключи живут только в памяти: новое подключение — новый вход.
 * Если собеседника не узнали, до ответа человека ничего не уходит, а пришедшее ждёт.
 */
class Session internal constructor(
    private val transport: Transport,
    private val ratchet: PqRatchet,
    private val store: SessionStore,
    private val onMessage: (Long) -> Unit = {},
    private val onDisconnect: () -> Unit = {},
    private val onSignal: (String) -> Unit = {},
    /** Прямой или ближний канал закрылся, а сессия жива. */
    private val onDirectClosed: () -> Unit = {},
    @Volatile private var trusted: Boolean = true,
) {
    private class PendingFile {
        var meta: FileMeta? = null
        val chunks = HashMap<Int, ByteArray>()
    }

    private class Incoming(val kind: String, val filename: String?, val mimeType: String?, val body: ByteArray)

    private val mutex = Mutex()
    private var recvJob: Job? = null
    private var scope: CoroutineScope? = null

    /** Прямой канал (WebRTC), если открыт: отправка идёт по нему, приём — с обоих. */
    @Volatile private var direct: Transport? = null
    private var directJob: Job? = null
    /** Собеседник рядом по радио. Сообщения идут так в первую очередь, файлы — только если других путей нет: радио медленное. */
    @Volatile private var near: Transport? = null
    private var nearJob: Job? = null
    @Volatile private var relayAlive = true
    private val disconnected = AtomicBoolean(false)
    private val outbox = ArrayDeque<kotlin.Pair<Long, ByteArray>>()
    private val held = ArrayDeque<ByteArray>()
    private var heldSize = 0
    private val pendingFiles = HashMap<ByteBuffer, PendingFile>()

    /** RESPONDER пишет только после первого входящего, никто — до [approve]. */
    val canSend: Boolean get() = trusted && ratchet.canSend

    val isDirect: Boolean get() = direct != null
    val isNear: Boolean get() = near != null

    fun start(scope: CoroutineScope) {
        this.scope = scope
        if (recvJob == null) recvJob = scope.launch { recvLoop() }
    }

    /** Человек ответил «Продолжить»: показать пришедшее и отправить накопленное. */
    suspend fun approve() {
        val shown = mutex.withLock {
            trusted = true
            held.mapNotNull(::receiveLocked).also { held.clear(); flushOutboxLocked() }
        }
        shown.forEach { it() }
    }

    /** Подключить прямой канал (вызывать после [start]). */
    fun attachDirect(t: Transport) {
        val old = direct
        direct = t
        directJob = listen(t)
        if (old != null) scope?.launch { runCatching { old.close() } }
    }

    /** → задача приёма: закончится вместе с каналом. */
    fun attachNear(t: Transport): Job {
        near = t
        return listen(t).also { nearJob = it }
    }

    private fun listen(t: Transport) = checkNotNull(scope) { "сессия не запущена" }.launch {
        try {
            while (true) handleFrame(t.recv())
        } catch (e: TransportException) {
            detach(t)
        }
    }

    /** Канал умер: сессия живёт на оставшихся, а если их нет — разрыв. */
    private suspend fun detach(t: Transport) {
        when {
            direct === t -> direct = null
            near === t -> near = null
            else -> return
        }
        runCatching { t.close() }
        if (relayAlive || direct != null || near != null) runCatching { onDirectClosed() } else disconnectOnce()
    }

    private fun disconnectOnce() {
        if (disconnected.compareAndSet(false, true)) runCatching { onDisconnect() }
    }

    /**
     * Сигналинг WebRTC внутри E2E — не персистится и не показывается. Идёт через
     * relay: пир ещё не слушает прямой канал, пока не получит наш answer.
     */
    suspend fun sendSignal(json: String) = mutex.withLock {
        if (canSend) sealSend(byteArrayOf(KIND_SIGNAL) + json.toByteArray(), viaRelay = relayAlive)
    }

    suspend fun send(text: String) {
        val data = text.toByteArray()
        if (data.isEmpty()) return // пустой payload зарезервирован под prime
        val payload = byteArrayOf(KIND_TEXT) + data
        mutex.withLock {
            if (!canSend) {
                outbox.addLast(store.addOutgoing(data, "pending") to payload)
                return
            }
            sealSend(payload)
            store.addOutgoing(data, "sent")
        }
    }

    /** META + чанки; требует [canSend] (файл в очередь не ставится — как в десктопе). */
    suspend fun sendFile(filename: String, mimeType: String, data: ByteArray): Long {
        require(data.size <= MAX_FILE_SIZE) { "файл превышает лимит $MAX_FILE_SIZE байт" }
        return mutex.withLock {
            check(canSend) { "канал ещё не готов для отправки файла (примите первое сообщение)" }
            val id = ByteArray(TRANSFER_ID_LEN).also { SecureRandom().nextBytes(it) }
            val chunks = splitChunks(data)
            val sha = MessageDigest.getInstance("SHA-256").digest(data)
            sealSend(byteArrayOf(KIND_FILE_META) + encodeFileMeta(FileMeta(id, data.size.toLong(), CHUNK_SIZE, chunks.size, sha, mimeType, filename)))
            chunks.forEachIndexed { i, c -> sealSend(byteArrayOf(KIND_FILE_CHUNK) + encodeFileChunk(FileChunk(id, i, c)), file = true) }
            store.addOutgoing(data, "sent", kindForFilename(filename), filename, mimeType)
        }
    }

    /** INITIATOR после подключения: пустой кадр даёт RESPONDER'у отправляющую цепочку. */
    suspend fun sendPrime() = mutex.withLock { if (canSend) sealSend(ByteArray(0)) }

    private suspend fun sealSend(payload: ByteArray, viaRelay: Boolean = false, file: Boolean = false) {
        val frame = encodeMessage(Msg.Data(ratchet.encrypt(payload)))
        if (!viaRelay) for (t in if (file) listOf(direct, near.takeIf { !relayAlive }) else listOf(near, direct)) {
            try {
                return (t ?: continue).send(frame)
            } catch (e: TransportException) {
                detach(t!!) // следующий путь
            }
        }
        if (!relayAlive) throw TransportException("нет живого канала к собеседнику")
        transport.send(frame)
    }

    private suspend fun flushOutboxLocked() {
        while (outbox.isNotEmpty() && canSend) {
            val (id, payload) = outbox.removeFirst()
            sealSend(payload)
            store.setStatus(id, "sent")
        }
    }

    private suspend fun recvLoop() {
        try {
            while (true) handleFrame(transport.recv())
        } catch (e: TransportException) {
            // Обрыв relay сам по себе (close() отменяет задачу и сюда не попадает).
            relayAlive = false
            runCatching { transport.close() }
            if (direct == null && near == null) disconnectOnce() // иначе живём на прямом или ближнем
        }
    }

    private suspend fun handleFrame(frame: ByteArray) {
        val msg = try { decodeMessage(frame) } catch (e: TransportException) { return }
        if (msg !is Msg.Data) return
        val shown = mutex.withLock {
            if (!trusted) {
                held += msg.sealed
                heldSize += msg.sealed.size
                if (heldSize > MAX_HELD) throw TransportException("собеседник прислал слишком много до ответа")
                return
            }
            receiveLocked(msg.sealed).also { flushOutboxLocked() }
        }
        shown?.invoke()
    }

    /** → что показать, когда отпустим замок. */
    private fun receiveLocked(sealed: ByteArray): (() -> Unit)? {
        val plaintext = try { ratchet.decrypt(sealed) } catch (e: DecryptException) { return null }
        if (plaintext.isEmpty()) return null
        if (plaintext[0] == KIND_SIGNAL) {
            val signal = plaintext.copyOfRange(1, plaintext.size).decodeToString()
            return { runCatching { onSignal(signal) } }
        }
        val m = runCatching { dispatch(plaintext) }.getOrNull() ?: return null // неверная или не последняя часть файла
        val id = store.receive(m.body, m.kind, m.filename, m.mimeType)
        return { onMessage(id) }
    }

    private fun dispatch(plaintext: ByteArray): Incoming? {
        val body = plaintext.copyOfRange(1, plaintext.size)
        return when (plaintext[0]) {
            KIND_TEXT -> Incoming("text", null, null, body)
            KIND_FILE_META -> decodeFileMeta(body).let { validateMeta(it); entry(it.transferId).meta = it; complete(it.transferId) }
            KIND_FILE_CHUNK -> decodeFileChunk(body).let { entry(it.transferId).chunks[it.index] = it.data; complete(it.transferId) }
            else -> null // неизвестный kind (напр. сигналинг WebRTC новых версий) — тихо отбросить
        }
    }

    private fun entry(id: ByteArray) = pendingFiles.getOrPut(ByteBuffer.wrap(id)) { PendingFile() }

    private fun complete(id: ByteArray): Incoming? {
        val key = ByteBuffer.wrap(id)
        val e = pendingFiles[key] ?: return null
        val meta = e.meta ?: return null
        if (e.chunks.size < meta.chunkCount) return null
        val out = ByteArrayOutputStream(meta.totalSize.toInt())
        for (i in 0 until meta.chunkCount) out.write(e.chunks[i] ?: return null)
        pendingFiles.remove(key)
        val full = out.toByteArray()
        if (!MessageDigest.isEqual(MessageDigest.getInstance("SHA-256").digest(full), meta.sha256)) return null
        return Incoming(kindForFilename(meta.filename), meta.filename, meta.mimeType, full)
    }

    suspend fun close() {
        directJob?.cancelAndJoin()
        nearJob?.cancelAndJoin()
        recvJob?.cancelAndJoin()
        recvJob = null
        pendingFiles.clear()
        direct?.let { runCatching { it.close() } }
        direct = null
        near?.let { runCatching { it.close() } }
        near = null
        transport.close()
    }
}
