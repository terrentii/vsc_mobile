package ru.mobile.mys.storage

import ru.mobile.mys.crypto.Memory
import ru.mobile.mys.p2p.P2PStore
import ru.mobile.mys.p2p.SessionStore
import ru.mobile.mys.p2p.StoredChannel

/** P2P-беседы в зашифрованном vault (режим "decentralized", как у десктопа). */
class VaultP2PStore(private val vault: Vault) : P2PStore {
    override fun find(roomId: ByteArray) = vault.conversations.getByRoomId(roomId, MODE)?.id
    override fun add(roomId: ByteArray) = vault.conversations.add(MODE, roomId)

    override fun channel(conversationId: Long): StoredChannel? {
        val c = vault.conversations.get(conversationId) ?: return null
        return StoredChannel(c.roomId ?: return null, c.p2pPrs, c.p2pVersion)
    }

    override fun setChannel(conversationId: Long, roomId: ByteArray, prs: ByteArray) = vault.conversations.setChannel(conversationId, roomId, prs)
    override fun loadMemory(conversationId: Long) = vault.peerMemory.load(conversationId)
    override fun saveMemory(conversationId: Long, memory: Memory) = vault.peerMemory.save(conversationId, memory)

    override fun session(conversationId: Long): SessionStore = object : SessionStore {
        override fun addOutgoing(body: ByteArray, status: String, kind: String, filename: String?, mimeType: String?) =
            vault.messages.add(conversationId, "out", body, status, kind, filename, mimeType)
        override fun setStatus(messageId: Long, status: String) = vault.messages.setStatus(messageId, status)
        override fun receive(body: ByteArray, kind: String, filename: String?, mimeType: String?) =
            vault.messages.add(conversationId, "in", body, "received", kind, filename, mimeType)
    }

    private companion object {
        const val MODE = "decentralized"
    }
}
