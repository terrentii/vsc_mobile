package ru.mobile.mys.ui

import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxScope
import androidx.compose.foundation.layout.size
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import ru.mobile.mys.AppGraph

/** Первая буква в рамке — пока нет фото. */
@Composable
fun Monogram(name: String, size: Dp, content: @Composable BoxScope.() -> Unit = {}) =
    Box(Modifier.size(size).background(colors.paper).border(if (size < 30.dp) 1.dp else EDGE, colors.ink), contentAlignment = Alignment.Center) {
        T(name.trim().take(1).ifEmpty { "#" }.uppercase(), size = (size.value / 2.1f).toInt())
        content()
    }

/** Фото чата или первая буква; [avatarRev] 0 — фото нет. */
@Composable
fun RoomAvatar(conversationId: Long, avatarRev: Int, title: String, size: Dp) =
    Face("chat:${AppGraph.central?.session?.userId}:$conversationId:$avatarRev", avatarRev, title, size) { AppGraph.central!!.avatar(conversationId)!! }

@Composable
fun UserAvatar(login: String, avatarRev: Int, name: String, size: Dp) =
    Face("user:$login:$avatarRev", avatarRev, name, size) { AppGraph.central!!.api().userAvatar(login, avatarRev) }

@Composable
private fun Face(key: String, rev: Int, name: String, size: Dp, load: suspend () -> ByteArray) {
    val b = (if (rev == 0) null else rememberImage(key, 256, load)?.image) ?: return Monogram(name, size)
    Image(b, null, Modifier.size(size).border(if (size < 30.dp) 1.dp else EDGE, colors.ink), contentScale = ContentScale.Crop)
}
