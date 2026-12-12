package ru.mobile.mys.central

import java.time.LocalDateTime
import java.time.OffsetDateTime
import java.time.ZoneOffset
import org.json.JSONObject

open class CentralException(message: String, cause: Throwable? = null) : Exception(message, cause)

/** Неверные учётные данные или протухший токен (HTTP 401) — терминально. */
class AuthException(message: String = "unauthorized") : CentralException(message)

/** 4xx кроме 401; [code] — код ошибки сервера: not_found, forbidden, rate_limited… */
class ServerException(val code: String) : CentralException(code)

/** Сеть недоступна, обрыв, 5xx. */
class NetworkException(message: String, cause: Throwable? = null) : CentralException(message, cause)

/** Ответ сервера не по контракту. */
class ProtocolException(message: String, cause: Throwable? = null) : CentralException(message, cause)

class Session(val serverUrl: String, val username: String, val userId: Long, val token: String)

class Room(
    val id: Long, val name: String?, val isDirect: Boolean = false, val updatedAt: String? = null, val code: String? = null,
    val meta: RoomMeta? = null,
)

class Member(val login: String, val role: String)

/** Комната глазами пользователя (vsc_web/dialogs.py room_view): диалог, название, аватар, собеседник. */
data class RoomMeta(
    val id: Long, val code: String?, val name: String?, val isDirect: Boolean, val isOpen: Boolean,
    val isDialog: Boolean, val dialogProposedBy: String?, val pendingInvite: Boolean, val role: String?,
    val title: String?, val avatarRev: Int, val peer: String?, val peerRead: Long?, val peerOnline: Boolean?,
    val members: Int, val memberList: List<Member>? = null,
    val pinned: Boolean = false, val archived: Boolean = false,
    /** Имена тех, кто их задал: логин → имя. */
    val names: Map<String, String> = emptyMap(), val creator: String? = null, val lastRead: Long? = null,
    /** Фото людей: логин → версия. */
    val avatars: Map<String, Int> = emptyMap(),
    /** Картинку чата поставили сами, а не показываем фото собеседника. */
    val ownAvatar: Boolean = false,
)

/** Свой профиль; [avatarRev] 0 — фото нет. */
data class Me(val login: String, val name: String?, val avatarRev: Int, val shareRead: Boolean, val shareOnline: Boolean)

/** Готовая цитата от сервера: {id, sender, body ≤ 60}. */
class Reply(val id: Long, val sender: String, val body: String)

/** [extra] — всё, кроме текста: вложения, опрос, превью ссылки, закреп… (см. [Extra]). */
class RemoteMessage(
    val id: Long, val roomId: Long, val sender: String, val body: String, val createdAt: String,
    val clientMsgId: String? = null, val reply: Reply? = null, val extra: JSONObject = JSONObject(),
)

class Attachment(
    val file: String, val name: String, val mime: String, val size: Long, val kind: String, val w: Int = 0, val h: Int = 0,
    val blur: String? = null, val peaks: List<Int> = emptyList(), val duration: Double = 0.0, val missing: Boolean = false,
) {
    val visual get() = !missing && kind in VISUAL
    val video get() = mime.startsWith("video/")

    companion object { private val VISUAL = setOf("image", "gif", "video") }
}

class PollOption(val text: String, val votes: Int)
class Poll(val question: String, val multiple: Boolean, val closed: Boolean, val options: List<PollOption>, val voters: Int, val mine: Set<Int>)
class LinkPreview(val url: String, val site: String?, val title: String?, val description: String?, val image: String?)

/** Всё о сообщении, кроме текста. На телефоне лежит как JSON в том виде, в каком пришло с сервера. */
class Extra(
    val attachments: List<Attachment> = emptyList(), val poll: Poll? = null, val preview: LinkPreview? = null,
    val forwardedFrom: String? = null, val edited: Boolean = false, val pinned: Boolean = false, val replyId: Long? = null,
) {
    companion object {
        val EMPTY = Extra()

        fun parse(json: String?): Extra = if (json == null) EMPTY else runCatching {
            val o = JSONObject(json)
            Extra(
                o.objects("attachments").map(::parseAttachment),
                o.optJSONObject("poll")?.let { p ->
                    Poll(p.getString("question"), p.optBoolean("multiple"), p.optBoolean("closed"),
                        p.objects("options").map { PollOption(it.getString("text"), it.optInt("votes")) }, p.optInt("voters"), p.ints("mine").toSet())
                },
                o.optJSONObject("preview")?.let { LinkPreview(it.getString("url"), it.str("site"), it.str("title"), it.str("description"), it.str("image")) },
                o.str("forwarded_from"), o.optBoolean("edited"), o.optBoolean("pinned"), o.optJSONObject("reply_to")?.getLong("id"),
            )
        }.getOrDefault(EMPTY)
    }
}

fun parseAttachment(o: JSONObject) = Attachment(
    o.optString("file"), o.optString("name"), o.optString("mime"), o.optLong("size"), o.optString("kind", "file"),
    o.optInt("w"), o.optInt("h"), o.str("blur"), o.ints("peaks"), o.optDouble("duration", 0.0), o.optBoolean("missing"),
)

class Gif(val id: Long, val file: Attachment)
class Scheduled(val id: Long, val sendAt: Long, val body: String, val attachments: Int, val poll: Boolean)

/** Файл, который отправляем; [open] вызывается заново после обрыва. [thumb] показываем, пока он уходит. */
class Outgoing(
    val name: String, val mime: String, val size: Long, val asFile: Boolean = false, val thumb: ByteArray? = null,
    val w: Int = 0, val h: Int = 0, val peaks: List<Int> = emptyList(), val duration: Double = 0.0, val open: () -> java.io.InputStream,
) {
    val kind get() = when {
        peaks.isNotEmpty() -> "voice"
        asFile -> "file"
        mime.startsWith("image/") && thumb != null -> "image"
        mime.startsWith("video/") -> "video"
        else -> "file"
    }
}

internal fun JSONObject.objects(key: String): List<JSONObject> = optJSONArray(key)?.let { a -> List(a.length()) { a.getJSONObject(it) } } ?: emptyList()
private fun JSONObject.ints(key: String): List<Int> = optJSONArray(key)?.let { a -> List(a.length()) { a.getInt(it) } } ?: emptyList()

internal fun JSONObject.str(key: String): String? = if (!has(key) || isNull(key)) null else getString(key)

fun parseRoom(o: JSONObject) =
    Room(o.getLong("id"), o.str("name"), o.optBoolean("is_direct", false), o.str("updated_at"), o.str("code"), parseMeta(o))

fun parseMeta(o: JSONObject) = RoomMeta(
    id = o.getLong("id"), code = o.str("code"), name = o.str("name"), isDirect = o.optBoolean("is_direct", false),
    isOpen = o.optBoolean("is_open", true), isDialog = o.optBoolean("is_dialog", false),
    dialogProposedBy = o.str("dialog_proposed_by"), pendingInvite = o.optBoolean("pending_invite", false),
    role = o.str("role"), title = o.str("title"), avatarRev = o.optInt("avatar_rev", 0), peer = o.str("peer"),
    peerRead = if (o.has("peer_read") && !o.isNull("peer_read")) o.getLong("peer_read") else null,
    peerOnline = if (o.has("peer_online") && !o.isNull("peer_online")) o.getBoolean("peer_online") else null,
    members = o.optInt("members", 0),
    memberList = o.optJSONArray("member_list")?.let { a -> List(a.length()) { Member(a.getJSONObject(it).getString("login"), a.getJSONObject(it).optString("role")) } },
    pinned = o.optBoolean("pinned", false), archived = o.optBoolean("archived", false),
    names = o.optJSONObject("names")?.let { n -> n.keys().asSequence().associateWith { n.getString(it) } } ?: emptyMap(),
    creator = o.str("creator"), lastRead = if (o.has("last_read") && !o.isNull("last_read")) o.getLong("last_read") else null,
    avatars = o.optJSONObject("avatars")?.let { n -> n.keys().asSequence().associateWith { n.getInt(it) } } ?: emptyMap(),
    ownAvatar = o.optBoolean("own_avatar", false),
)

fun parseMe(o: JSONObject) = Me(o.getString("login"), o.str("name"), o.optInt("avatar_rev"), o.optBoolean("share_read", true), o.optBoolean("share_online", true))

fun parseMessage(o: JSONObject, roomId: Long) = RemoteMessage(
    id = o.getLong("id"),
    roomId = if (o.has("room_id") && !o.isNull("room_id")) o.getLong("room_id") else roomId,
    sender = o.getString("sender"),
    body = o.str("body") ?: "",
    createdAt = o.getString("created_at"),
    clientMsgId = o.str("client_msg_id"),
    reply = o.optJSONObject("reply_to")?.let { Reply(it.getLong("id"), it.str("sender") ?: "", it.str("body") ?: "") },
    extra = JSONObject().apply {
        for (k in EXTRA) if (o.has(k) && !o.isNull(k) && o.get(k) != false && (o.get(k) as? org.json.JSONArray)?.length() != 0) put(k, o.get(k))
    },
)

private val EXTRA = listOf("attachments", "poll", "preview", "forwarded_from", "edited", "pinned", "reply_to")

/** `https://host` → `wss://host/ws`; нераспознанная схема — null (без live-канала). */
fun wsUrlFor(serverUrl: String): String? {
    for ((http, ws) in listOf("https://" to "wss://", "http://" to "ws://")) {
        if (serverUrl.startsWith(http)) return ws + serverUrl.removePrefix(http).trimEnd('/') + "/ws"
    }
    return null
}

/** Серверный ISO `created_at` (наивный = UTC) → epoch ms; непарсибельное — null. */
fun epochMs(createdAt: String): Long? =
    runCatching { OffsetDateTime.parse(createdAt).toInstant().toEpochMilli() }.getOrNull()
        ?: runCatching { LocalDateTime.parse(createdAt).toInstant(ZoneOffset.UTC).toEpochMilli() }.getOrNull()

const val MAX_FILES = 10
