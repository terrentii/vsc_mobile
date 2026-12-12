package ru.mobile.mys.p2p

import java.nio.ByteBuffer
import java.security.MessageDigest
import java.util.concurrent.ConcurrentHashMap
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.channels.ClosedReceiveChannelException
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withTimeoutOrNull
import ru.mobile.mys.crypto.hmacSha256

/**
 * Канал к собеседнику, который рядом по радио. Радио рвётся молча, поэтому каждый кадр
 * подтверждается: нет ответа — исключение, и сессия отправит тот же кадр другим путём.
 * Кадр: вид (1) ‖ номер (4) ‖ часть данных.
 */
internal class NearTransport private constructor(private val inner: Transport, private val ackMs: Long) : Transport {
    private val inbox = Channel<ByteArray>(Channel.UNLIMITED)
    private val acks = ConcurrentHashMap<Int, CompletableDeferred<Unit>>()
    private val sending = Mutex()
    private var seq = 0
    private var pump: Job? = null

    /** Разбор отдельно от чтения сессии: она может ждать нашего же подтверждения. */
    private fun start(scope: CoroutineScope) {
        pump = scope.launch {
            var parts = ByteArray(0)
            try {
                while (true) {
                    val f = inner.recv()
                    if (f.size < HEAD) continue
                    val n = ByteBuffer.wrap(f, 1, 4).getInt()
                    when (f[0]) {
                        ACK -> acks.remove(n)?.complete(Unit)
                        MORE, LAST -> {
                            parts += f.copyOfRange(HEAD, f.size)
                            if (parts.size > MAX_FRAME) throw TransportException("слишком большой кадр")
                            if (f[0] == MORE) continue
                            inbox.trySend(parts)
                            parts = ByteArray(0)
                            inner.send(frame(ACK, n))
                        }
                    }
                }
            } catch (e: TransportException) {
            } finally {
                inbox.close()
                acks.values.forEach { it.cancel() }
            }
        }
    }

    override suspend fun send(data: ByteArray) = sending.withLock {
        val n = ++seq
        val ack = CompletableDeferred<Unit>()
        acks[n] = ack
        if (pump?.isActive != true) throw TransportException("собеседник уже не рядом")
        val parts = (data.indices step PART).map { data.copyOfRange(it, minOf(it + PART, data.size)) }
        parts.forEachIndexed { i, p -> inner.send(frame(if (i < parts.lastIndex) MORE else LAST, n, p)) }
        withTimeoutOrNull(ackMs) { ack.join() }
        if (!ack.isCompleted || ack.isCancelled) {
            close()
            throw TransportException("собеседник уже не рядом")
        }
    }

    override suspend fun recv(): ByteArray =
        try { inbox.receive() } catch (e: ClosedReceiveChannelException) { throw TransportException("собеседник уже не рядом") }

    override suspend fun close() {
        pump?.cancel()
        inner.close()
    }

    companion object {
        private const val ACK: Byte = 0
        private const val MORE: Byte = 1
        private const val LAST: Byte = 2
        private const val HEAD = 5
        private const val PART = 32 * 1024
        private const val MAX_FRAME = 128 * 1024

        private fun frame(kind: Byte, n: Int, data: ByteArray = ByteArray(0)) =
            ByteBuffer.allocate(HEAD + data.size).put(kind).putInt(n).put(data).array()

        /** Сначала оба доказывают, что знают ключ сессии: метку поиска слышат все вокруг. */
        suspend fun open(inner: Transport, key: ByteArray, initiator: Boolean, scope: CoroutineScope, helloMs: Long = 15_000, ackMs: Long = 10_000): NearTransport {
            fun hello(first: Boolean) = hmacSha256(key, "mys-near-${if (first) "a" else "b"}".toByteArray())
            try {
                inner.send(hello(initiator))
                val got = withTimeoutOrNull(helloMs) { inner.recv() } ?: throw TransportException("сосед не ответил")
                if (!MessageDigest.isEqual(got, hello(!initiator))) throw TransportException("это не собеседник")
            } catch (e: Throwable) {
                inner.close()
                throw e
            }
            return NearTransport(inner, ackMs).also { it.start(scope) }
        }
    }
}
