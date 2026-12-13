package ru.mobile.mys.crypto

internal val EMPTY = ByteArray(0)

internal fun Int.u32be(): ByteArray = byteArrayOf(
    (this ushr 24).toByte(), (this ushr 16).toByte(), (this ushr 8).toByte(), this.toByte(),
)

internal fun ByteArray.u32be(off: Int): Int =
    ((this[off].toInt() and 0xff) shl 24) or
        ((this[off + 1].toInt() and 0xff) shl 16) or
        ((this[off + 2].toInt() and 0xff) shl 8) or
        (this[off + 3].toInt() and 0xff)

/** Поле с длиной впереди: части нельзя перекроить так, чтобы склейка совпала. */
internal fun lv(chunk: ByteArray): ByteArray {
    require(chunk.size <= 0xFFFF) { "поле длиннее 65535 байт" }
    return byteArrayOf((chunk.size ushr 8).toByte(), chunk.size.toByte()) + chunk
}
