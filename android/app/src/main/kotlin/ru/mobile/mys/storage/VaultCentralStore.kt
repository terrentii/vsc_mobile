package ru.mobile.mys.storage

import ru.mobile.mys.central.CentralStore
import ru.mobile.mys.central.NewMessage
import ru.mobile.mys.central.StoredMessage

/** «Центр» в зашифрованном vault: беседы режима "centralized", room_id = строка серверного id. */
class VaultCentralStore(private val vault: Vault) : CentralStore {
    override fun setting(key: String) = vault.settings.get(key)
    override fun setSetting(key: String, value: String) = vault.settings.set(key, value)
    override fun deleteSetting(key: String) = vault.settings.delete(key)
    override fun deleteSettings(prefix: String) = vault.settings.deletePrefix(prefix)

    override fun conversationForRoom(roomId: Long, title: String?, create: Boolean): Long? {
        val key = roomId.toString().toByteArray()
        return vault.conversations.getByRoomId(key, MODE)?.id ?: if (create) vault.conversations.add(MODE, key, title) else null
    }

    override fun roomOf(conversationId: Long): Long =
        vault.conversations.get(conversationId)!!.roomId!!.decodeToString().toLong()

    override fun setListed(conversationId: Long, pinned: Boolean, archived: Boolean) = vault.conversations.setListed(conversationId, pinned, archived)

    override fun wipeConversations() = vault.conversations.list(MODE).forEach { vault.conversations.delete(it.id) }

    override fun add(m: NewMessage): Long = vault.messages.add(
        m.conversationId, m.direction, m.body, m.status, sender = m.sender, wireSeq = m.wireSeq, clientMsgId = m.clientMsgId,
        replyAuthor = m.replyAuthor, replySnippet = m.replySnippet, timestamp = m.timestamp, extra = m.extra,
    )

    override fun claimOwn(username: String) = vault.messages.claimOwn(MODE, username)

    override fun forgetConversation(conversationId: Long) = vault.conversations.delete(conversationId) // с сообщениями

    override fun get(messageId: Long) = vault.messages.get(messageId)?.stored()
    override fun findByWire(conversationId: Long, wireSeq: Long) = vault.messages.findByWire(conversationId, wireSeq)?.stored()
    override fun findOutByClientId(conversationId: Long, clientMsgId: String) = vault.messages.findOutByClientId(conversationId, clientMsgId)?.stored()
    override fun findUnconfirmedOutByBody(conversationId: Long, body: ByteArray) = vault.messages.findUnconfirmedOutByBody(conversationId, body)?.stored()
    override fun markSent(messageId: Long, wireSeq: Long) = vault.messages.markSent(messageId, wireSeq)
    override fun setStatus(messageId: Long, status: String) = vault.messages.setStatus(messageId, status)
    override fun update(messageId: Long, body: ByteArray, extra: String?) = vault.messages.update(messageId, body, extra)
    override fun wires(conversationId: Long) = vault.messages.wires(conversationId)
    override fun failPending() = vault.messages.failPending(MODE)
    override fun file(ref: String) = vault.messages.file(ref)
    override fun putFile(ref: String, data: ByteArray) = vault.messages.putFile(ref, data)
    override fun delete(messageId: Long) = vault.messages.delete(messageId)

    private fun Message.stored() = StoredMessage(id, conversationId, direction, body, status, wireSeq, sender, clientMsgId, extra)

    private companion object {
        const val MODE = "centralized"
    }
}
