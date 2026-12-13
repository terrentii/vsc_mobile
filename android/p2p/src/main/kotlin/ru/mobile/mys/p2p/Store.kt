package ru.mobile.mys.p2p

import ru.mobile.mys.crypto.Memory

/** Канал в хранилище. [version] меньше 2 — прежнее шифрование, нужно ввести фразу ещё раз. */
class StoredChannel(val roomId: ByteArray, val prs: ByteArray?, val version: Int)

/** Хранилище бесед P2P-режима (vault в :app, память в тестах). */
interface P2PStore {
    fun find(roomId: ByteArray): Long?
    fun add(roomId: ByteArray): Long
    fun channel(conversationId: Long): StoredChannel?
    /** Записать канал версии 2. */
    fun setChannel(conversationId: Long, roomId: ByteArray, prs: ByteArray)
    fun loadMemory(conversationId: Long): Memory
    fun saveMemory(conversationId: Long, memory: Memory)
    fun session(conversationId: Long): SessionStore
}

/** Хранилище одной беседы для [Session]. */
interface SessionStore {
    fun addOutgoing(body: ByteArray, status: String, kind: String = "text", filename: String? = null, mimeType: String? = null): Long
    fun setStatus(messageId: Long, status: String)
    /** → id сообщения. */
    fun receive(body: ByteArray, kind: String, filename: String?, mimeType: String?): Long
}
