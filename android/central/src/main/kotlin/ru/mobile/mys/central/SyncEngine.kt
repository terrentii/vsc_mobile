package ru.mobile.mys.central

import java.util.UUID
import org.json.JSONArray
import org.json.JSONObject

/** Ссылка на сообщение, на которое отвечаем: серверный id + готовая цитата. */
class ReplyRef(val wire: Long, val sender: String, val snippet: String)

/**
 * Синк «Центра» — порт mys_centralized/sync.py: комнаты ↔ беседы, история по
 * курсору, дедуп (серверный id → client_msg_id → тело собственного эха),
 * оптимистичная отправка, правка/удаление, файлы по требованию.
 * Курсор двигает только [syncHistory]; live-кадры лишь персистятся.
 */
class SyncEngine(
    private val store: CentralStore,
    private val rest: RestClient,
    private val onMessage: (conversationId: Long, messageId: Long) -> Unit = { _, _ -> },
    private val pageLimit: Int = 200,
    private val ownUsername: String? = null,
    private val onRoom: (conversationId: Long, meta: RoomMeta) -> Unit = { _, _ -> },
) {
    suspend fun syncRooms(): Map<Long, Long> = rest.listRooms().associate { it.id to remember(it) }

    suspend fun createRoom(name: String): Long = remember(rest.createRoom(name))

    suspend fun joinRoom(code: String): Long = remember(rest.joinRoom(code))

    private fun remember(room: Room): Long {
        room.code?.let { store.setSetting(Account.CODE_PREFIX + room.id, it) }
        return store.conversationForRoom(room.id, room.name)!!.also { conv ->
            room.meta?.let {
                store.setListed(conv, it.pinned, it.archived)
                onRoom(conv, it)
            }
        }
    }

    /** Ответ сервера о комнате → беседа (заведётся при нужде) + мета. */
    fun rememberMeta(m: RoomMeta): Long = remember(Room(m.id, m.name, m.isDirect, null, m.code, m))

    suspend fun syncHistory(roomId: Long): Long {
        val conv = store.conversationForRoom(roomId, null)!!
        var cursor = store.setting(Account.CURSOR_PREFIX + roomId)?.toLongOrNull()
        while (true) {
            val (msgs, next) = rest.getMessages(roomId, cursor, pageLimit)
            if (msgs.isEmpty()) break
            var high = cursor ?: 0
            for (m in msgs) {
                ingest(conv, m)
                high = maxOf(high, m.id)
            }
            if (high > 0) store.setSetting(Account.CURSOR_PREFIX + roomId, high.toString())
            cursor = next ?: break
        }
        return conv
    }

    suspend fun syncAll(): Map<Long, Long> = syncRooms().also { rooms -> rooms.keys.forEach { syncHistory(it) } }

    fun ingestWs(frame: JSONObject): Long? {
        val roomId = frame.getLong("room_id")
        return ingest(store.conversationForRoom(roomId, null)!!, parseMessage(frame, roomId))
    }

    /** Live-правка: тело по серверному id. → conv или null. */
    fun applyWsEdit(frame: JSONObject): Long? {
        val conv = store.conversationForRoom(frame.getLong("room_id"), null, create = false) ?: return null
        val row = store.findByWire(conv, frame.getLong("id")) ?: return null
        val extra = JSONObject(row.extra ?: "{}").put("edited", true)
        store.update(row.id, (frame.str("body") ?: "").toByteArray(), extra.toString())
        return conv
    }

    /** Изменилось не только тело: закреп, опрос, превью ссылки. */
    fun applyWsUpdate(message: JSONObject): Long? {
        val conv = store.conversationForRoom(message.getLong("room_id"), null, create = false) ?: return null
        apply(store.findByWire(conv, message.getLong("id")) ?: return null, parseMessage(message, 0))
        return conv
    }

    /** Ответ сервера о сообщении, которое у нас уже есть (голос, закрытый опрос). */
    fun applyReply(conv: Long, msg: RemoteMessage) { store.findByWire(conv, msg.id)?.let { apply(it, msg) } }

    /** Сверить конец ленты с сервером: правки и удаления, случившиеся без нас, по курсору не приходят. */
    suspend fun refresh(conv: Long) {
        val had = store.wires(conv) // до запроса: отправленное во время него в странице может не оказаться
        val page = rest.latest(store.roomOf(conv))
        page.forEach { ingest(conv, it) }
        val ids = page.mapTo(HashSet()) { it.id }
        val from = if (page.size < 200) 0 else page.first().id // короткая страница — это вся комната
        had.filter { it >= from && it !in ids }.forEach { w -> store.findByWire(conv, w)?.let { store.delete(it.id) } }
    }

    fun applyWsDelete(frame: JSONObject): Long? {
        val conv = store.conversationForRoom(frame.getLong("room_id"), null, create = false) ?: return null
        val row = store.findByWire(conv, frame.getLong("id")) ?: return null
        store.delete(row.id)
        return conv
    }

    /** pending → файлы → POST (идемпотентно по client_msg_id) → sent / failed; UI оповещается на каждом шаге. */
    suspend fun send(conv: Long, body: String, reply: ReplyRef? = null, files: List<Outgoing> = emptyList(), onProgress: (messageId: Long, share: Float) -> Unit = { _, _ -> }): Long {
        val cid = newClientId()
        val extra = JSONObject()
        reply?.let { extra.put("reply_to", JSONObject().put("id", it.wire)) }
        if (files.isNotEmpty()) extra.put("attachments", JSONArray(files.mapIndexed { i, f ->
            f.thumb?.let { store.putFile("$cid-$i", it) }
            JSONObject().put("file", "$cid-$i").put("name", f.name).put("mime", f.mime).put("size", f.size).put("kind", f.kind)
                .put("w", f.w).put("h", f.h).put("peaks", JSONArray(f.peaks)).put("duration", f.duration)
        }))
        val id = store.add(NewMessage(conv, "out", body.toByteArray(), "pending", clientMsgId = cid,
            replyAuthor = reply?.sender, replySnippet = reply?.snippet, extra = extra.toString()))
        onMessage(conv, id)
        if (files.isNotEmpty()) onProgress(id, 0f)
        val total = files.sumOf { it.size }.coerceAtLeast(1)
        var done = 0L
        return deliver(id) {
            val names = files.map { f -> rest.upload(store.roomOf(conv), f) { onProgress(id, (done + it * f.size) / total) }.also { done += f.size } }
            payload(conv, body, cid, reply?.wire).apply { if (names.isNotEmpty()) put("attachments", JSONArray(names)) }
        }
    }

    /** Ещё раз отправить текст, который не ушёл. */
    suspend fun retry(messageId: Long) {
        val m = store.get(messageId) ?: return
        store.setStatus(messageId, "pending")
        onMessage(m.conversationId, messageId)
        deliver(messageId) { payload(m.conversationId, m.body?.decodeToString() ?: "", m.clientMsgId ?: newClientId(), Extra.parse(m.extra).replyId) }
    }

    private suspend fun deliver(id: Long, payload: suspend () -> JSONObject): Long {
        val conv = store.get(id)!!.conversationId
        try {
            val msg = rest.postMessage(payload())!!
            store.markSent(id, msg.id)
            store.get(id)?.let { apply(it, msg) }
        } catch (e: Throwable) { // и отмена тоже
            if (store.get(id)?.wireSeq == null) store.setStatus(id, "failed")
            onMessage(conv, id)
            throw e
        }
        onMessage(conv, id)
        return id
    }

    private fun payload(conv: Long, body: String, cid: String, replyTo: Long?) =
        JSONObject().put("room_id", store.roomOf(conv)).put("body", body).put("client_msg_id", cid).apply { replyTo?.let { put("reply_to", it) } }

    /** Опрос, GIF или отложенное: до ответа сервера в ленте ничего нет. [fill] дополняет запрос. */
    suspend fun post(conv: Long, body: String = "", replyTo: Long? = null, files: List<Outgoing> = emptyList(), fill: JSONObject.() -> Unit = {}) {
        val names = files.map { rest.upload(store.roomOf(conv), it) }
        rest.postMessage(payload(conv, body, newClientId(), replyTo).apply { if (names.isNotEmpty()) put("attachments", JSONArray(names)); fill() })?.let { ingest(conv, it) }
    }

    suspend fun forward(wires: List<Long>, to: Long) = rest.forward(wires, store.roomOf(to)).forEach { ingest(to, it) }

    suspend fun edit(messageId: Long, body: String) {
        val row = store.get(messageId) ?: throw IllegalArgumentException("сообщение не найдено")
        rest.editMessage(row.wireSeq ?: throw IllegalStateException("сообщение ещё не подтверждено сервером"), body)
        store.update(messageId, body.toByteArray(), JSONObject(row.extra ?: "{}").put("edited", true).toString())
    }

    suspend fun delete(messageId: Long) {
        val row = store.get(messageId) ?: return
        row.wireSeq?.let { rest.deleteMessage(it) } // без серверного id сообщение есть только на этом телефоне
        store.delete(messageId)
    }

    /** Файл или его превью: из хранилища либо с сервера, тогда запоминаем. */
    suspend fun media(conv: Long, file: String, thumb: Boolean): ByteArray {
        val ref = if (thumb) "$file?thumb" else file
        store.file(ref)?.let { return it }
        val url = rest.mediaUrl(store.roomOf(conv), file)
        return rest.bytes(if (thumb) "$url?thumb=1" else url).also { store.putFile(ref, it) }
    }

    /** Записать, как сообщение выглядит на сервере. В рассылке нет моего голоса, его берём из прежней записи. */
    private fun apply(row: StoredMessage, msg: RemoteMessage) {
        msg.extra.optJSONObject("poll")?.takeIf { !it.has("mine") }?.let { poll ->
            row.extra?.let { JSONObject(it).optJSONObject("poll")?.optJSONArray("mine") }?.let { poll.put("mine", it) }
        }
        store.update(row.id, msg.body.toByteArray(), msg.extra.toString())
    }

    /** Ответ на запрос и кадр /ws о том же сообщении приходят одновременно: без блокировки оно записалось бы дважды. */
    @Synchronized
    private fun ingest(conv: Long, msg: RemoteMessage): Long? {
        store.findByWire(conv, msg.id)?.let { apply(it, msg); return null }
        val own = ownUsername != null && msg.sender == ownUsername
        val pending = msg.clientMsgId?.let { store.findOutByClientId(conv, it) }
            ?: if (own && msg.clientMsgId == null) store.findUnconfirmedOutByBody(conv, msg.body.toByteArray()) else null
        if (pending != null) {
            if (pending.wireSeq == null) { store.markSent(pending.id, msg.id); apply(pending, msg) }
            return null
        }
        // Своё сообщение без локальной копии (другое устройство, веб, переустановка) — тоже исходящее
        val id = store.add(NewMessage(conv, if (own) "out" else "in", msg.body.toByteArray(), if (own) "sent" else "received", msg.sender, msg.id,
            replyAuthor = msg.reply?.sender, replySnippet = msg.reply?.body, timestamp = epochMs(msg.createdAt), extra = msg.extra.toString()))
        onMessage(conv, id)
        return id
    }

    private fun newClientId() = UUID.randomUUID().toString().replace("-", "")
}
