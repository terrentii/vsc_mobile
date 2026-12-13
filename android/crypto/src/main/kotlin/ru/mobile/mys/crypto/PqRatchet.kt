package ru.mobile.mys.crypto

import org.bouncycastle.crypto.InvalidCipherTextException

/*
 * Double Ratchet, где каждая смена ключей идёт через X25519 и ML-KEM-768 вместе.
 * Порт mys_crypto/pqratchet.py. Формат: docs/protocol-v2.md, раздел 7. Состояние живёт только в памяти.
 */

/** Сообщение повреждено, подделано или уже было прочитано. */
class DecryptException(message: String, cause: Throwable? = null) : Exception(message, cause)

private const val KEYS = 32 + Kem.EK + Kem.CT
private const val HEADER = KEYS + 8
const val RATCHET_OVERHEAD = HEADER + 16

const val MAX_SKIP = 1000
const val MAX_SKIP_SESSION = 2000

/** Ключ пропущенного сообщения. Сравнение по содержимому массива. */
private class SkippedId(val a: ByteArray, val n: Int) {
    override fun equals(other: Any?) = other is SkippedId && n == other.n && a.contentEquals(other.a)
    override fun hashCode() = 31 * a.contentHashCode() + n
}

/** Массивы внутри не меняются, только заменяются, поэтому копия поверхностная. */
private data class State(
    var rk: ByteArray,
    var a: ByteArray,
    var dk: ByteArray,
    var ek: ByteArray,
    var keys: ByteArray = EMPTY,
    var peer: ByteArray = EMPTY,
    var cks: ByteArray? = null,
    var ckr: ByteArray? = null,
    var ns: Int = 0,
    var nr: Int = 0,
    var pn: Int = 0,
    val skipped: LinkedHashMap<SkippedId, ByteArray> = LinkedHashMap(),
)

private fun kdf(rk: ByteArray, dh: ByteArray, ss: ByteArray, ctx: ByteArray): Pair<ByteArray, ByteArray> {
    val out = hkdf(lv(dh) + lv(ss), 64, rk, "mys2-ratchet".toByteArray() + sha512(ctx))
    return out.copyOf(32) to out.copyOfRange(32, 64)
}

private fun messageKey(ck: ByteArray) = hmacSha256(ck, byteArrayOf(1))
private fun nextChain(ck: ByteArray) = hmacSha256(ck, byteArrayOf(2))

class PqRatchet(root: ByteArray, xSeed: ByteArray, mSeed: ByteArray, initiator: Boolean, private val entropy: Entropy) {
    private var s: State

    init {
        val (a, pub) = x25519KeypairFromSeed(xSeed)
        val ek = Kem.publicKey(mSeed)
        s = State(root, a, mSeed, ek)
        if (initiator) sendStep(s, pub, ek)
    }

    /** Отвечающий пишет только после первого сообщения инициатора. */
    val canSend: Boolean get() = s.cks != null

    fun encrypt(text: ByteArray): ByteArray {
        val ck = checkNotNull(s.cks) { "первое сообщение отправляет инициатор" }
        val header = s.keys + s.pn.u32be() + s.ns.u32be()
        val k = hkdf(messageKey(ck), 44, EMPTY, "mys2-message".toByteArray())
        val blob = header + aeadEncrypt(k.copyOf(32), k.copyOfRange(32, 44), text, "mys2-data".toByteArray() + header)
        s.cks = nextChain(ck)
        s.ns += 1
        return blob
    }

    /** DecryptException не меняет состояние: следующее верное сообщение прочитается. */
    fun decrypt(blob: ByteArray): ByteArray {
        if (blob.size < RATCHET_OVERHEAD) throw DecryptException("сообщение короче заголовка")
        val work = s.copy(skipped = LinkedHashMap(s.skipped))
        val text = try {
            open(work, blob.copyOf(HEADER), blob.copyOfRange(HEADER, blob.size))
        } catch (e: InvalidCipherTextException) {
            throw DecryptException("сообщение не расшифровано", e)
        } catch (e: IllegalArgumentException) {
            throw DecryptException("сообщение не расшифровано", e)
        }
        s = work
        return text
    }

    private fun open(s: State, header: ByteArray, body: ByteArray): ByteArray {
        val a = header.copyOf(32)
        val ek = header.copyOfRange(32, 32 + Kem.EK)
        val ct = header.copyOfRange(32 + Kem.EK, KEYS)
        val pn = header.u32be(KEYS)
        val n = header.u32be(KEYS + 4)
        if (pn < 0 || n < 0) throw DecryptException("неверный номер сообщения")
        val mk = s.skipped.remove(SkippedId(a, n)) ?: run {
            if (!a.contentEquals(s.peer)) {
                skip(s, pn)
                val (rk, ck) = kdf(s.rk, x25519Shared(s.a, a), Kem.decaps(s.dk, ct), header.copyOf(KEYS) + s.ek)
                s.rk = rk; s.ckr = ck; s.peer = a; s.nr = 0
                sendStep(s, a, ek)
            } else if (n < s.nr) {
                throw DecryptException("сообщение уже прочитано")
            }
            skip(s, n)
            val ck = s.ckr!!
            s.ckr = nextChain(ck)
            s.nr = n + 1
            messageKey(ck)
        }
        val k = hkdf(mk, 44, EMPTY, "mys2-message".toByteArray())
        return aeadDecrypt(k.copyOf(32), k.copyOfRange(32, 44), body, "mys2-data".toByteArray() + header)
    }

    private fun sendStep(s: State, peerA: ByteArray, peerEk: ByteArray) {
        val (a, pub) = entropy.x25519()
        s.a = a
        s.dk = entropy.kemSeed()
        s.ek = Kem.publicKey(s.dk)
        val (ss, ct) = entropy.encaps(peerEk)
        s.keys = pub + s.ek + ct
        val (rk, ck) = kdf(s.rk, x25519Shared(a, peerA), ss, s.keys + peerEk)
        s.rk = rk; s.cks = ck
        s.pn = s.ns; s.ns = 0
    }

    private fun skip(s: State, until: Int) {
        var ck = s.ckr ?: return
        if (until - s.nr > MAX_SKIP) throw DecryptException("пропущено слишком много сообщений")
        while (s.nr < until) {
            s.skipped[SkippedId(s.peer, s.nr)] = messageKey(ck)
            ck = nextChain(ck)
            s.nr += 1
        }
        s.ckr = ck
        val old = s.skipped.keys.iterator()
        while (s.skipped.size > MAX_SKIP_SESSION) { old.next(); old.remove() }
    }
}
