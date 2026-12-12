package ru.mobile.mys.central

import java.io.IOException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import okhttp3.HttpUrl.Companion.toHttpUrl
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.MultipartBody
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import org.json.JSONArray
import org.json.JSONException
import org.json.JSONObject

/** HTTP-контракт сервера и маппинг статусов в ошибки. О хранилище не знает. */
class RestClient(baseUrl: String, var token: String? = null, private val http: OkHttpClient = OkHttpClient()) {
    val baseUrl = baseUrl.trimEnd('/')
    private val jsonType = "application/json; charset=utf-8".toMediaType()

    suspend fun register(username: String, password: String) = session(post("/api/auth/register", credentials(username, password), auth = false))
    suspend fun login(username: String, password: String) = session(post("/api/auth/login", credentials(username, password), auth = false))

    suspend fun logout() {
        try { post("/api/auth/logout", JSONObject()) } finally { token = null }
    }

    suspend fun listRooms(): List<Room> {
        val o = get("/api/rooms")
        return parse("rooms") {
            val arr = o.getJSONArray("rooms")
            List(arr.length()) { parseRoom(arr.getJSONObject(it)) }
        }
    }

    suspend fun createRoom(name: String): Room = post("/api/rooms", JSONObject().put("name", name)).let { parse("room") { parseRoom(it) } }

    /** Войти по 10-значному коду. ServerException: bad_request / not_found / forbidden. */
    suspend fun joinRoom(code: String): Room = post("/api/rooms/join", JSONObject().put("code", code)).let { parse("room") { parseRoom(it) } }

    /** (сообщения, next_cursor). */
    suspend fun getMessages(roomId: Long, after: Long? = null, limit: Int? = null): Pair<List<RemoteMessage>, Long?> {
        val u = "$baseUrl/api/rooms/$roomId/messages".toHttpUrl().newBuilder().apply {
            after?.let { addQueryParameter("after", it.toString()) }
            limit?.let { addQueryParameter("limit", it.toString()) }
        }.build()
        val o = json(call(Request.Builder().url(u)))
        return parse("messages") {
            o.objects("messages").map { parseMessage(it, roomId) } to
                (if (o.has("next_cursor") && !o.isNull("next_cursor")) o.getLong("next_cursor") else null)
        }
    }

    /** Последняя страница ленты: по ней видно, что изменили и стёрли без нас. */
    suspend fun latest(roomId: Long): List<RemoteMessage> = messages(get("/api/rooms/$roomId/messages?latest=true"), roomId)

    /** Тело — как у POST /api/messages; null — сообщение отложено. */
    suspend fun postMessage(payload: JSONObject): RemoteMessage? {
        val o = post("/api/messages", payload)
        return if (o.has("scheduled")) null else parse("message") { parseMessage(o, payload.getLong("room_id")) }
    }

    suspend fun editMessage(messageId: Long, body: String) { post("/api/messages/$messageId/edit", JSONObject().put("body", body)) }

    suspend fun deleteMessage(messageId: Long) { post("/api/messages/$messageId/delete", JSONObject()) }

    suspend fun forward(ids: List<Long>, roomId: Long): List<RemoteMessage> =
        messages(post("/api/messages/forward", JSONObject().put("ids", JSONArray(ids)).put("room_id", roomId)), roomId)

    suspend fun pinMessage(messageId: Long, on: Boolean) { post("/api/messages/$messageId/pin", JSONObject().put("pinned", on)) }

    suspend fun pins(roomId: Long): List<RemoteMessage> = messages(get("/api/rooms/$roomId/pins"), roomId)

    suspend fun vote(messageId: Long, options: Set<Int>): RemoteMessage =
        post("/api/messages/$messageId/vote", JSONObject().put("options", JSONArray(options.sorted()))).let { parse("message") { parseMessage(it, 0) } }

    suspend fun closePoll(messageId: Long): RemoteMessage =
        post("/api/messages/$messageId/close-poll", JSONObject()).let { parse("message") { parseMessage(it, 0) } }

    private fun messages(o: JSONObject, roomId: Long) = parse("messages") { o.objects("messages").map { parseMessage(it, roomId) } }

    // Мои GIF

    suspend fun gifs(): List<Gif> = get("/api/gifs").let { o -> parse("gifs") { o.objects("gifs").map { Gif(it.getLong("id"), parseAttachment(it)) } } }

    suspend fun saveGif(messageId: Long, file: String) { post("/api/gifs", JSONObject().put("message_id", messageId).put("file", file)) }

    suspend fun uploadGif(name: String, data: ByteArray) {
        val form = MultipartBody.Builder().setType(MultipartBody.FORM).addFormDataPart("file", name, data.toRequestBody("application/octet-stream".toMediaType())).build()
        call(Request.Builder().url("$baseUrl/api/gifs/upload").post(form))
    }

    suspend fun deleteGif(id: Long) { call(Request.Builder().url("$baseUrl/api/gifs/$id").delete()) }

    // Отложенные

    suspend fun scheduled(roomId: Long): List<Scheduled> = get("/api/rooms/$roomId/scheduled").let { o ->
        parse("scheduled") {
            o.objects("scheduled").map { Scheduled(it.getLong("id"), epochMs(it.getString("send_at")) ?: 0, it.optString("body"), it.optInt("attachments"), it.optBoolean("poll")) }
        }
    }

    suspend fun editScheduled(id: Long, body: String? = null, sendAt: Long? = null) {
        send("PATCH", "/api/scheduled/$id", JSONObject().apply { body?.let { put("body", it) }; sendAt?.let { put("send_at", java.time.Instant.ofEpochMilli(it).toString()) } })
    }

    suspend fun cancelScheduled(id: Long) { call(Request.Builder().url("$baseUrl/api/scheduled/$id").delete()) }

    // Файлы

    /** Загрузить кусками; после обрыва продолжаем с принятого места. → имя файла на сервере. */
    suspend fun upload(roomId: Long, f: Outgoing, onProgress: (Float) -> Unit = {}): String {
        val start = post("/api/rooms/$roomId/uploads", JSONObject().put("name", f.name).put("size", f.size).put("as_file", f.asFile).apply {
            if (f.peaks.isNotEmpty()) put("peaks", JSONArray(f.peaks)).put("duration", f.duration)
            if (f.w in 1..16384 && f.h in 1..16384) put("w", f.w).put("h", f.h)
        })
        val id = start.getString("id")
        val chunk = start.getInt("chunk")
        var offset = 0L
        var fails = 0
        try {
            while (offset < f.size) {
                try {
                    offset = f.open().use { input -> sendChunks(input, id, offset, chunk, f.size) { offset = it; fails = 0; onProgress(it.toFloat() / f.size) } }
                } catch (e: NetworkException) {
                    if (++fails > 5) throw e
                    kotlinx.coroutines.delay(2_000L * fails)
                    runCatching { offset = get("/api/uploads/$id").getLong("offset") }
                }
            }
            return post("/api/uploads/$id/finish", JSONObject()).getString("file")
        } catch (e: kotlinx.coroutines.CancellationException) {
            withContext(kotlinx.coroutines.NonCancellable) { runCatching { call(Request.Builder().url("$baseUrl/api/uploads/$id").delete()) } }
            throw e
        }
    }

    /** → позиция, с которой продолжать: конец файла или место, которое назвал сервер. */
    private suspend fun sendChunks(input: java.io.InputStream, id: String, from: Long, chunk: Int, size: Long, onOffset: (Long) -> Unit): Long {
        var offset = from
        withContext(Dispatchers.IO) {
            var skip = from
            while (skip > 0) skip -= input.skip(skip).also { if (it <= 0) throw IOException("файл стал короче") }
        }
        while (offset < size) {
            val part = withContext(Dispatchers.IO) {
                val buf = ByteArray(minOf(chunk.toLong(), size - offset).toInt())
                var n = 0
                while (n < buf.size) n += input.read(buf, n, buf.size - n).also { if (it < 0) throw IOException("файл стал короче") }
                buf
            }
            val now = json(call(Request.Builder().url("$baseUrl/api/uploads/$id?offset=$offset").put(part.toRequestBody("application/octet-stream".toMediaType())))).getLong("offset")
            onOffset(now)
            if (now != offset + part.size) return now
            offset = now
        }
        return offset
    }

    fun mediaUrl(roomId: Long, file: String) = "$baseUrl/api/rooms/$roomId/media/".toHttpUrl().newBuilder().addPathSegment(file).build().toString()

    fun gifUrl(id: Long) = "$baseUrl/api/gifs/$id/file"

    suspend fun bytes(url: String): ByteArray = call(Request.Builder().url(url))

    /** Скачать файл любого размера, не держа его в памяти. */
    suspend fun download(url: String, out: java.io.OutputStream) = withContext(Dispatchers.IO) {
        val b = Request.Builder().url(url).apply { token?.let { header("Authorization", "Bearer $it") } }
        try {
            http.newCall(b.build()).execute().use { r ->
                if (!r.isSuccessful) throw if (r.code == 404) ServerException("file_gone") else NetworkException("server status ${r.code}")
                r.body!!.byteStream().copyTo(out)
            }
        } catch (e: IOException) { throw NetworkException(e.message ?: "сеть недоступна", e) }
        Unit
    }

    // -- настройки комнат, диалоги, аватарки (vsc_web/dialogs.py) --------------

    suspend fun getRoom(roomId: Long): RoomMeta = meta(get("/api/rooms/$roomId"))

    suspend fun updateRoom(roomId: Long, name: String?, isOpen: Boolean?): RoomMeta =
        meta(send("PATCH", "/api/rooms/$roomId", JSONObject().apply { name?.let { put("name", it) }; isOpen?.let { put("is_open", it) } }))

    suspend fun addMember(roomId: Long, login: String): RoomMeta = meta(post("/api/rooms/$roomId/members", JSONObject().put("login", login)))

    suspend fun removeMember(roomId: Long, login: String): RoomMeta =
        meta(send("DELETE", "/api/rooms/$roomId/members/" + java.net.URLEncoder.encode(login, "UTF-8").replace("+", "%20"), null))

    /** Выйти; null — комнаты у нас больше нет (как и у прочих операций, удаливших её). */
    suspend fun leaveRoom(roomId: Long): RoomMeta? {
        call(Request.Builder().url("$baseUrl/api/rooms/$roomId/leave").post(ByteArray(0).toRequestBody(jsonType)))
        return null
    }

    /** Удалить комнату у всех; может только тот, кто её создал. */
    suspend fun deleteRoom(roomId: Long): RoomMeta? {
        call(Request.Builder().url("$baseUrl/api/rooms/$roomId").delete())
        return null
    }

    /** propose/accept/decline/disable; null — отклонённое приглашение удалило комнату. */
    suspend fun dialogAction(roomId: Long, action: String): RoomMeta? {
        val o = post("/api/rooms/$roomId/dialog", JSONObject().put("action", action))
        return if (o.optBoolean("deleted", false)) null else meta(o)
    }

    suspend fun invite(login: String): RoomMeta = meta(post("/api/dialogs", JSONObject().put("login", login)))

    suspend fun setTitle(roomId: Long, title: String): RoomMeta = meta(send("PATCH", "/api/rooms/$roomId/me", JSONObject().put("title", title)))

    /** Закрепление и архив хранит сервер: они одинаковы на всех устройствах. */
    suspend fun setPinned(roomId: Long, on: Boolean): RoomMeta = meta(send("PATCH", "/api/rooms/$roomId/me", JSONObject().put("pinned", on)))

    suspend fun setArchived(roomId: Long, on: Boolean): RoomMeta = meta(send("PATCH", "/api/rooms/$roomId/me", JSONObject().put("archived", on)))

    private fun photo(data: ByteArray) = MultipartBody.Builder().setType(MultipartBody.FORM)
        .addFormDataPart("file", "avatar", data.toRequestBody("application/octet-stream".toMediaType())).build()

    suspend fun putAvatar(roomId: Long, data: ByteArray): RoomMeta =
        meta(json(call(Request.Builder().url("$baseUrl/api/rooms/$roomId/avatar").put(photo(data)))))

    suspend fun deleteAvatar(roomId: Long): RoomMeta = meta(send("DELETE", "/api/rooms/$roomId/avatar", null))

    /** PNG аватарки глазами пользователя; null — её нет. */
    suspend fun getAvatar(roomId: Long): ByteArray? = try {
        call(Request.Builder().url("$baseUrl/api/rooms/$roomId/avatar"))
    } catch (e: ServerException) {
        if (e.code == "not_found") null else throw e
    }

    suspend fun markRead(roomId: Long, messageId: Long) {
        call(Request.Builder().url("$baseUrl/api/rooms/$roomId/read").post(JSONObject().put("message_id", messageId).toString().toRequestBody(jsonType)))
    }

    // Свой профиль и аккаунт

    suspend fun me(): Me = me(get("/api/me"))

    /** null — не менять; пустое имя убирает его. */
    suspend fun setMe(name: String? = null, shareRead: Boolean? = null, shareOnline: Boolean? = null): Me = me(send("PATCH", "/api/me", JSONObject().apply {
        name?.let { put("name", it) }
        shareRead?.let { put("share_read", it) }
        shareOnline?.let { put("share_online", it) }
    }))

    suspend fun putMyAvatar(data: ByteArray): Me = me(json(call(Request.Builder().url("$baseUrl/api/me/avatar").put(photo(data)))))

    suspend fun deleteMyAvatar(): Me = me(send("DELETE", "/api/me/avatar", null))

    /** Фото человека, с которым есть общий чат; [rev] — чтобы не получить прежнее из кэша. */
    suspend fun userAvatar(login: String, rev: Int): ByteArray =
        bytes(baseUrl.toHttpUrl().newBuilder().addPathSegments("api/users").addPathSegment(login).addPathSegment("avatar").addQueryParameter("rev", "$rev").build().toString())

    /** На других устройствах после этого нужно войти заново. */
    suspend fun changePassword(current: String, new: String) {
        call(Request.Builder().url("$baseUrl/api/me/password").post(JSONObject().put("current", current).put("new", new).toString().toRequestBody(jsonType)))
    }

    suspend fun logoutOthers() { call(Request.Builder().url("$baseUrl/api/auth/logout-others").post(ByteArray(0).toRequestBody(jsonType))) }

    /** Данные для регистрации у Google; сервер без них отвечает 404. */
    suspend fun pushConfig(): JSONObject = get("/api/push/config")

    /** Адрес этого телефона у Google; null — больше не будить. */
    suspend fun setPushToken(token: String?) {
        call(Request.Builder().url("$baseUrl/api/push/token").put(JSONObject().put("token", token ?: JSONObject.NULL).toString().toRequestBody(jsonType)))
    }

    private fun me(o: JSONObject): Me = parse("me") { parseMe(o) }

    private fun meta(o: JSONObject): RoomMeta = parse("room") { parseMeta(o) }

    private suspend fun send(method: String, path: String, body: JSONObject?) =
        json(call(Request.Builder().url(baseUrl + path).method(method, (body ?: JSONObject()).toString().toRequestBody(jsonType))))

    private fun credentials(u: String, p: String) = JSONObject().put("username", u).put("password", p)

    private fun session(o: JSONObject): Session = parse("auth") {
        val user = o.getJSONObject("user")
        Session(baseUrl, user.getString("username"), user.getLong("id"), o.getString("token")).also { token = it.token }
    }

    private suspend fun get(path: String) = json(call(Request.Builder().url(baseUrl + path)))

    private suspend fun post(path: String, body: JSONObject, auth: Boolean = true) =
        json(call(Request.Builder().url(baseUrl + path).post(body.toString().toRequestBody(jsonType)), auth))

    // блокирующий execute на Dispatchers.IO — отмена корутины не рвёт запрос;
    // при нужде — okhttp Call.enqueue + suspendCancellableCoroutine.
    private suspend fun call(b: Request.Builder, auth: Boolean = true): ByteArray = withContext(Dispatchers.IO) {
        if (auth) token?.let { b.header("Authorization", "Bearer $it") }
        val resp = try { http.newCall(b.build()).execute() } catch (e: IOException) {
            throw NetworkException(e.message ?: "сеть недоступна", e)
        }
        resp.use { r ->
            val bytes = r.body?.bytes() ?: ByteArray(0)
            when {
                r.code == 401 -> throw AuthException()
                r.code >= 500 -> throw NetworkException("server status ${r.code}")
                r.code >= 400 -> throw ServerException(runCatching { JSONObject(bytes.decodeToString()).str("error") }.getOrNull() ?: "http ${r.code}")
            }
            bytes
        }
    }

    private fun json(b: ByteArray): JSONObject =
        try { JSONObject(b.decodeToString()) } catch (e: JSONException) { throw ProtocolException("invalid json in response", e) }

    private inline fun <T> parse(what: String, block: () -> T): T =
        try { block() } catch (e: JSONException) { throw ProtocolException("malformed $what response", e) }
}
