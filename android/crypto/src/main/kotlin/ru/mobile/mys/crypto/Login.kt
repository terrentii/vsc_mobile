package ru.mobile.mys.crypto

import java.security.MessageDigest

/*
 * Вход по общей фразе: CPace вместе с ML-KEM-768 и память о собеседнике.
 * Порт mys_crypto/login.py. Формат и обоснование: docs/protocol-v2.md, разделы 5 и 6.
 */

/** Другая фраза, повреждённое сообщение или вмешательство: причину узнать нельзя. */
class LoginException(message: String, cause: Throwable? = null) : Exception(message, cause)

enum class Peer {
    /** Раньше ни с кем не связывались. */
    NEW,
    /** Тот же, что в прошлый раз. */
    SAME,
    /** Фраза верна, но общего прошлого нет: спросить человека. */
    CHANGED,
}

/** Секреты двух последних входов. Второй нужен, если связь оборвалась перед HS3. */
class Memory(val rs1: ByteArray? = null, val rs2: ByteArray? = null) {
    internal val secrets get() = listOfNotNull(rs1, rs2)
}

/** [memory] при [Peer.CHANGED] сохранять только с согласия человека. */
class LoginResult(
    val peer: Peer, val memory: Memory,
    val root: ByteArray, val xSeed: ByteArray, val mSeed: ByteArray, val near: ByteArray,
)

private val VERSION = byteArrayOf(2)
private const val HS1 = 1 + 32 + Kem.EK + 16 + 16
private const val HS2 = 1 + 32 + Kem.CT + 16 + 32

private fun hash(vararg parts: ByteArray) = sha512(parts.fold(EMPTY) { all, p -> all + lv(p) })

private fun same(a: ByteArray, b: ByteArray) = MessageDigest.isEqual(a, b)

private fun Ristretto.point(prs: ByteArray, y: ByteArray) =
    scalarmult(y, fromHash(hash("mys2-cpace-gen".toByteArray(), prs)))

private fun Ristretto.shared(y: ByteArray, peer: ByteArray) =
    try { scalarmult(y, peer) } catch (e: RistrettoException) { throw LoginException("неверная точка", e) }

private fun tagI(rs: ByteArray, yi: ByteArray) =
    hmacSha256(rs, "mys2-memory-i".toByteArray() + yi).copyOf(16)

private fun tagR(rs: ByteArray, yi: ByteArray, yr: ByteArray) =
    hmacSha256(rs, "mys2-memory-r".toByteArray() + yi + yr).copyOf(16)

private class Keys(
    hs1: ByteArray, hs2Open: ByteArray, yi: ByteArray, yr: ByteArray, k: ByteArray,
    ss: ByteArray, private val rs: ByteArray?, prs: ByteArray,
) {
    private val master: ByteArray
    val macR: ByteArray
    val macI: ByteArray

    init {
        val th = hash("mys-p2p-2".toByteArray(), hs1, hs2Open)
        val isk = hash("mys2-cpace-isk".toByteArray(), yi, yr, k)
        master = hkdf(lv(isk) + lv(ss) + lv(rs ?: EMPTY) + lv(prs), 32, th, "mys2-master".toByteArray())
        macR = hmacSha256(out("confirm-r"), th)
        macI = hmacSha256(out("confirm-i"), th + macR)
    }

    private fun out(label: String, size: Int = 32) = hkdf(master, size, EMPTY, "mys2-$label".toByteArray())

    fun result(before: Memory) = LoginResult(
        if (rs != null) Peer.SAME else if (before.secrets.isNotEmpty()) Peer.CHANGED else Peer.NEW,
        Memory(out("memory"), rs), out("root"), out("ratchet-x25519"), out("ratchet-mlkem", 64), out("near"),
    )
}

class Initiator(
    private val r: Ristretto, private val prs: ByteArray,
    private val memory: Memory = Memory(), entropy: Entropy = Entropy(r),
) {
    private val y = entropy.scalar()
    val point: ByteArray = r.point(prs, y)
    private val dk = entropy.kemSeed()
    val hs1: ByteArray = listOf(memory.rs1, memory.rs2)
        .fold(VERSION + point + Kem.publicKey(dk)) { all, rs -> all + (rs?.let { tagI(it, point) } ?: entropy.random(16)) }

    /** HS2 → (HS3, итог). */
    fun finish(hs2: ByteArray): Pair<ByteArray, LoginResult> {
        if (hs2.size != HS2 || hs2[0] != VERSION[0]) throw LoginException("неверный HS2")
        val yr = hs2.copyOfRange(1, 33)
        val ct = hs2.copyOfRange(33, 33 + Kem.CT)
        val tag = hs2.copyOfRange(HS2 - 48, HS2 - 32)
        val rs = memory.secrets.firstOrNull { same(tag, tagR(it, point, yr)) }
        val keys = Keys(hs1, hs2.copyOf(HS2 - 32), point, yr, r.shared(y, yr), Kem.decaps(dk, ct), rs, prs)
        if (!same(hs2.copyOfRange(HS2 - 32, HS2), keys.macR)) throw LoginException("подтверждение не сошлось")
        return keys.macI to keys.result(memory)
    }
}

/** [own] — точки незаконченных входов этого же устройства: с самим собой не связываемся. */
class Responder(
    r: Ristretto, prs: ByteArray, hs1: ByteArray,
    private val memory: Memory = Memory(), own: Collection<ByteArray> = emptyList(), entropy: Entropy = Entropy(r),
) {
    private val keys: Keys
    val hs2: ByteArray

    init {
        if (hs1.size != HS1 || hs1[0] != VERSION[0]) throw LoginException("неверный HS1")
        val yi = hs1.copyOfRange(1, 33)
        val ek = hs1.copyOfRange(33, 33 + Kem.EK)
        val ids = listOf(hs1.copyOfRange(HS1 - 32, HS1 - 16), hs1.copyOfRange(HS1 - 16, HS1))
        if (own.any { it.contentEquals(yi) }) throw LoginException("это же устройство")
        val y = entropy.scalar()
        val yr = r.point(prs, y)
        val k = r.shared(y, yi)
        val (ss, ct) = try {
            entropy.encaps(ek)
        } catch (e: IllegalArgumentException) {
            throw LoginException("неверный ключ ML-KEM", e)
        }
        val rs = memory.secrets.firstOrNull { rs -> ids.any { same(it, tagI(rs, yi)) } }
        val open = VERSION + yr + ct + (rs?.let { tagR(it, yi, yr) } ?: entropy.random(16))
        keys = Keys(hs1, open, yi, yr, k, ss, rs, prs)
        hs2 = open + keys.macR
    }

    fun finish(hs3: ByteArray): LoginResult {
        if (!same(hs3, keys.macI)) throw LoginException("подтверждение не сошлось")
        return keys.result(memory)
    }
}
