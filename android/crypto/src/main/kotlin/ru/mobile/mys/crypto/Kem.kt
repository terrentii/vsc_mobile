package ru.mobile.mys.crypto

import java.security.SecureRandom
import org.bouncycastle.pqc.crypto.mlkem.MLKEMExtractor
import org.bouncycastle.pqc.crypto.mlkem.MLKEMGenerator
import org.bouncycastle.pqc.crypto.mlkem.MLKEMParameters
import org.bouncycastle.pqc.crypto.mlkem.MLKEMPrivateKeyParameters
import org.bouncycastle.pqc.crypto.mlkem.MLKEMPublicKeyParameters

/** ML-KEM-768. Закрытый ключ храним зерном из 64 байт, как в FIPS 203. */
object Kem {
    const val SEED = 64
    const val EK = 1184
    const val CT = 1088
    private const val Q = 3329
    private val params = MLKEMParameters.ml_kem_768

    private fun private(seed: ByteArray): MLKEMPrivateKeyParameters {
        require(seed.size == SEED) { "зерно ML-KEM — 64 байта" }
        return MLKEMPrivateKeyParameters(params, seed)
    }

    fun publicKey(seed: ByteArray): ByteArray = private(seed).publicKey

    /** → (секрет, шифротекст). IllegalArgumentException, если ключ неверный. */
    fun encaps(ek: ByteArray, rng: SecureRandom): Pair<ByteArray, ByteArray> {
        require(ek.size == EK && reduced(ek)) { "неверный ключ ML-KEM" }
        val out = MLKEMGenerator(rng).generateEncapsulated(MLKEMPublicKeyParameters(params, ek))
        return out.secret to out.encapsulation
    }

    fun decaps(seed: ByteArray, ct: ByteArray): ByteArray {
        require(ct.size == CT) { "неверный шифротекст ML-KEM" }
        return MLKEMExtractor(private(seed)).extractSecret(ct)
    }

    /** Проверка ключа из FIPS 203, 7.2: все 12-битные числа меньше q. Последние 32 байта — rho. */
    private fun reduced(ek: ByteArray): Boolean = (0 until EK - 32 step 3).all { i ->
        val a = ek[i].toInt() and 0xff
        val b = ek[i + 1].toInt() and 0xff
        val c = ek[i + 2].toInt() and 0xff
        (a or ((b and 0x0f) shl 8)) < Q && ((b ushr 4) or (c shl 4)) < Q
    }
}

/** Всё случайное, что нужно входу и переписке. Тесты подставляют значения из общего файла примеров. */
open class Entropy(private val ristretto: Ristretto) {
    private val rng = SecureRandom()
    open fun random(size: Int): ByteArray = ByteArray(size).also(rng::nextBytes)
    open fun scalar(): ByteArray = ristretto.scalarRandom()
    open fun x25519(): KeyPair = generateX25519Keypair()
    open fun kemSeed(): ByteArray = random(Kem.SEED)
    open fun encaps(ek: ByteArray): Pair<ByteArray, ByteArray> = Kem.encaps(ek, rng)
}
