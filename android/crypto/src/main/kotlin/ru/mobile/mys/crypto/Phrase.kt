package ru.mobile.mys.crypto

import java.security.SecureRandom
import java.text.Normalizer

/* Общая фраза канала → номер комнаты и секрет входа (docs/protocol-v2.md, раздел 4). Порт mys_crypto/phrase.py. */

// Список явный: Char.isWhitespace не считает пробелом U+0085, а Python считает
private val SPACES = Regex("[\\t-\\r\\u001c- \\u0085\\u00a0\\u1680\\u2000-\\u200a\\u2028\\u2029\\u202f\\u205f\\u3000]+")

fun normalizePhrase(phrase: String): ByteArray =
    Normalizer.normalize(phrase, Normalizer.Form.NFKC).lowercase().replace('ё', 'е')
        .split(SPACES).filter { it.isNotEmpty() }.joinToString(" ").toByteArray()

/** Знаков в фразе, которую человек придумал сам. */
const val MIN_OWN = 12

/** Восемь случайных слов, 85 бит. */
fun generatePhrase(): String {
    val rng = SecureRandom()
    return List(8) { WORDS[rng.nextInt(WORDS.size)] }.joinToString(" ")
}

class Channel(val roomId: ByteArray, val prs: ByteArray)

/** Занимает 64 МБ памяти и заметное время: не вызывать в потоке интерфейса. */
fun deriveChannel(phrase: String): Channel {
    val seed = argon2id(normalizePhrase(phrase), "mys-p2p-phrase-2".toByteArray(), 32, 3, 64 * 1024, 1)
    return Channel(hkdf(seed, 32, EMPTY, "mys2-room-id".toByteArray()), hkdf(seed, 32, EMPTY, "mys2-prs".toByteArray()))
}
