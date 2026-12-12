package ru.mobile.mys.central

class NewMessage(
    val conversationId: Long, val direction: String, val body: ByteArray, val status: String,
    val sender: String? = null, val wireSeq: Long? = null, val clientMsgId: String? = null,
    val replyAuthor: String? = null, val replySnippet: String? = null,
    /** Серверное время (epoch ms); null — локальные часы. */
    val timestamp: Long? = null,
    /** JSON для [Extra]. */
    val extra: String? = null,
)

class StoredMessage(
    val id: Long, val conversationId: Long, val direction: String, val body: ByteArray?,
    val status: String, val wireSeq: Long?, val sender: String?, val clientMsgId: String?, val extra: String?,
)

/** Хранилище «Центра» (vault в :app, память в тестах). Беседы режима "centralized". */
interface CentralStore {
    fun setting(key: String): String?
    fun setSetting(key: String, value: String)
    fun deleteSetting(key: String)
    fun deleteSettings(prefix: String)

    /** Беседа комнаты (room_id = строка серверного id); create=false — только найти. */
    fun conversationForRoom(roomId: Long, title: String?, create: Boolean = true): Long?
    fun roomOf(conversationId: Long): Long
    /** Закрепление и архив с сервера: запоминаем, чтобы список был тем же и без сети. */
    fun setListed(conversationId: Long, pinned: Boolean, archived: Boolean)
    /** Стереть все беседы «Центра» с сообщениями. */
    fun wipeConversations()

    fun add(m: NewMessage): Long
    fun get(messageId: Long): StoredMessage?
    fun findByWire(conversationId: Long, wireSeq: Long): StoredMessage?
    fun findOutByClientId(conversationId: Long, clientMsgId: String): StoredMessage?
    fun findUnconfirmedOutByBody(conversationId: Long, body: ByteArray): StoredMessage?
    fun markSent(messageId: Long, wireSeq: Long)
    fun setStatus(messageId: Long, status: String)
    /** Текст и всё остальное — как сейчас на сервере. */
    fun update(messageId: Long, body: ByteArray, extra: String?)
    fun delete(messageId: Long)
    /** Серверные id сохранённых сообщений. */
    fun wires(conversationId: Long): List<Long>
    /** Приложение закрыли посреди отправки: такие сообщения уже никто не отправляет. */
    fun failPending()

    /** Скачанные файлы и превью. */
    fun file(ref: String): ByteArray?
    fun putFile(ref: String, data: ByteArray)

    /** Свои сообщения, сохранённые «входящими» (до переустановки, из веба) → исходящие. Логин на сервере уникален. */
    fun claimOwn(username: String)

    /** Комнаты у нас больше нет (вышли, выгнали, приглашение отклонено): беседа с сообщениями — прочь. */
    fun forgetConversation(conversationId: Long)
}
