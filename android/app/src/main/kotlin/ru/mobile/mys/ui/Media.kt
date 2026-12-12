package ru.mobile.mys.ui

import android.content.ContentValues
import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.media.ExifInterface
import android.graphics.Matrix
import android.graphics.ImageDecoder
import android.graphics.SurfaceTexture
import android.graphics.drawable.AnimatedImageDrawable
import android.media.MediaMetadataRetriever
import android.media.MediaPlayer
import android.net.Uri
import android.os.Build
import android.os.Environment
import android.provider.MediaStore
import android.provider.OpenableColumns
import android.util.Base64
import android.util.LruCache
import android.view.Surface
import android.view.TextureView
import android.widget.FrameLayout
import android.widget.ImageView
import android.widget.MediaController
import android.widget.VideoView
import androidx.activity.compose.BackHandler
import androidx.annotation.RequiresApi
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.unit.dp
import androidx.compose.ui.viewinterop.AndroidView
import java.io.ByteArrayOutputStream
import java.io.OutputStream
import java.nio.ByteBuffer
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import ru.mobile.mys.AppGraph
import ru.mobile.mys.central.Attachment
import ru.mobile.mys.central.CentralService
import ru.mobile.mys.central.Outgoing

/** Распакованные картинки: без них лента мигала бы при прокрутке. */
private val bitmaps = object : LruCache<String, ImageBitmap>(48 * 1024 * 1024) {
    override fun sizeOf(key: String, value: ImageBitmap) = value.width * value.height * 4
}

/** Хранилище закрыли — картинкам в памяти тоже не место. */
internal fun forgetImages() = bitmaps.evictAll()

/** Не крупнее [side] по большей стороне (шаг — степень двойки). */
internal fun decode(bytes: ByteArray, side: Int): ImageBitmap? {
    val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
    BitmapFactory.decodeByteArray(bytes, 0, bytes.size, bounds)
    var sample = 1
    while (bounds.outWidth / sample > side || bounds.outHeight / sample > side) sample *= 2
    return BitmapFactory.decodeByteArray(bytes, 0, bytes.size, BitmapFactory.Options().apply { inSampleSize = sample })?.let { upright(it, bytes) }?.asImageBitmap()
}

/** Камера часто пишет снимок лежащим на боку, а как его держали, отмечает отдельно; BitmapFactory эту отметку не читает. */
internal fun upright(b: Bitmap, bytes: ByteArray): Bitmap {
    val tag = runCatching { ExifInterface(bytes.inputStream()).getAttributeInt(ExifInterface.TAG_ORIENTATION, 1) }.getOrDefault(1)
    val m = Matrix()
    when (tag) {
        2 -> m.setScale(-1f, 1f)
        3 -> m.setRotate(180f)
        4 -> m.setScale(1f, -1f)
        5 -> { m.setRotate(90f); m.postScale(-1f, 1f) }
        6 -> m.setRotate(90f)
        7 -> { m.setRotate(-90f); m.postScale(-1f, 1f) }
        8 -> m.setRotate(-90f)
        else -> return b
    }
    return Bitmap.createBitmap(b, 0, 0, b.width, b.height, m, true)
}

internal class Loaded(val image: ImageBitmap?)

/** null — ещё грузится, [Loaded.image] null — файла нет или он не открылся. */
@Composable
internal fun rememberImage(key: String, side: Int, load: suspend () -> ByteArray): Loaded? {
    val state by produceState(bitmaps.get("$key@$side")?.let { Loaded(it) }, key, side) {
        if (value == null) value = withContext(Dispatchers.IO) { Loaded(runCatching { decode(load(), side) }.getOrNull()?.also { bitmaps.put("$key@$side", it) }) }
    }
    return state
}

internal fun dataUrl(url: String): ByteArray = Base64.decode(url.substringAfter(','), Base64.DEFAULT)

/** Фото, GIF или видео в ленте: сначала размытая заглушка, потом само изображение. */
@Composable
internal fun Picture(conversationId: Long, a: Attachment, fit: ContentScale, modifier: Modifier) {
    val c = colors
    Box(modifier.semantics { contentDescription = a.name }.background(c.paper2), contentAlignment = Alignment.Center) {
        val blur = remember(a.blur) { a.blur?.let { runCatching { decode(dataUrl(it), 32) }.getOrNull() } }
        blur?.let { Image(it, null, Modifier.fillMaxSize(), contentScale = ContentScale.Crop) }
        val local = !a.file.contains('_') // ещё не на сервере: есть только своё превью
        when {
            a.video && a.kind == "gif" && !local -> source { mediaUrl(conversationId, a.file) }?.let { LoopingVideo(it) }
            a.video -> Row(Modifier.padding(8.dp), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                Box(Modifier.background(c.fill).border(EDGE, c.ink).padding(12.dp)) { Icon(Ico.Play, size = 24.dp, color = Color.White) }
                T(a.name, Modifier.weight(1f, fill = false), size = 14, color = c.muted, maxLines = 2)
            }
            a.mime == "image/gif" && !local && Build.VERSION.SDK_INT >= 28 -> Animated(a.file) { AppGraph.central!!.media(conversationId, a.file) }
            else -> {
                val got = rememberImage(a.file, 1024) { AppGraph.central!!.media(conversationId, a.file, thumb = !local) }
                got?.image?.let { Image(it, null, Modifier.fillMaxSize(), contentScale = fit) }
                if (got == null && blur == null) Box(Modifier.fillMaxSize().scanning(true))
                if (got != null && got.image == null) T("Не удалось загрузить", Modifier.padding(8.dp), size = 14, color = c.muted)
            }
        }
    }
}

@RequiresApi(28)
@Composable
internal fun Animated(key: String, load: suspend () -> ByteArray) {
    val drawable by produceState<android.graphics.drawable.Drawable?>(null, key) {
        value = withContext(Dispatchers.IO) { runCatching { ImageDecoder.decodeDrawable(ImageDecoder.createSource(ByteBuffer.wrap(load()))) }.getOrNull() }
    }
    if (drawable == null) return Box(Modifier.fillMaxSize().scanning(true))
    AndroidView({ ImageView(it).apply { scaleType = ImageView.ScaleType.CENTER_CROP } }, Modifier.fillMaxSize().clipToBounds(), // системная картинка рисует и за своими границами
        onRelease = { (it.drawable as? AnimatedImageDrawable)?.stop() }) { v ->
        if (v.drawable !== drawable) { v.setImageDrawable(drawable); (drawable as? AnimatedImageDrawable)?.start() }
    }
}

internal class Source(val uri: Uri, val headers: Map<String, String>)

/** Адрес и вход для системного плеера; null — сейчас нет связи. */
internal fun source(url: CentralService.() -> String): Source? = runCatching {
    val central = AppGraph.central!!
    Source(Uri.parse(central.url()), mapOf("Authorization" to "Bearer ${central.api().token}"))
}.getOrNull()

/** GIF, который на самом деле видео: крутится без звука и без кнопок. */
@Composable
internal fun LoopingVideo(from: Source) = AndroidView({ ctx ->
    TextureView(ctx).apply {
        surfaceTextureListener = object : TextureView.SurfaceTextureListener {
            private var player: MediaPlayer? = null

            override fun onSurfaceTextureAvailable(t: SurfaceTexture, w: Int, h: Int) {
                player = MediaPlayer().apply {
                    setSurface(Surface(t))
                    setVolume(0f, 0f)
                    isLooping = true
                    setOnPreparedListener { it.start() }
                    setOnErrorListener { _, _, _ -> true }
                    runCatching { setDataSource(ctx, from.uri, from.headers); prepareAsync() }
                }
            }

            override fun onSurfaceTextureDestroyed(t: SurfaceTexture): Boolean { player?.release(); player = null; return true }
            override fun onSurfaceTextureSizeChanged(t: SurfaceTexture, w: Int, h: Int) = Unit
            override fun onSurfaceTextureUpdated(t: SurfaceTexture) = Unit
        }
    }
}, Modifier.fillMaxSize())

/** Видео на весь экран; играет с сервера по частям, целиком не скачивается. */
@Composable
internal fun VideoScreen(conversationId: Long, a: Attachment, onSave: () -> Unit, onDismiss: () -> Unit) {
    val from = remember(a.file) { source { mediaUrl(conversationId, a.file) } }
    if (from == null) return LaunchedEffect(Unit) { AppGraph.errors.tryEmit("Нет связи с сервером"); onDismiss() }
    BackHandler(onBack = onDismiss)
    Box(Modifier.fillMaxSize().background(Color(0xFF03081A))) {
        AndroidView({ ctx ->
            FrameLayout(ctx).apply {
                addView(VideoView(ctx).apply {
                    setMediaController(MediaController(ctx).also { it.setAnchorView(this) })
                    setVideoURI(from.uri, from.headers)
                    setOnPreparedListener { start() }
                    setOnErrorListener { _, _, _ -> AppGraph.errors.tryEmit("Не получилось открыть видео. Его можно сохранить"); true }
                }, FrameLayout.LayoutParams(-1, -1, android.view.Gravity.CENTER))
            }
        }, Modifier.fillMaxSize().padding(vertical = 60.dp), onRelease = { (it.getChildAt(0) as VideoView).stopPlayback() })
        Row(Modifier.align(Alignment.TopEnd).padding(10.dp), horizontalArrangement = Arrangement.spacedBy(10.dp)) {
            ViewerButton(Ico.Save, "Сохранить", onSave)
            ViewerButton(Ico.Close, "Закрыть", onDismiss)
        }
    }
}

// Выбранные файлы

private fun describe(ctx: Context, uri: Uri): Triple<String, Long, String> {
    val r = ctx.contentResolver
    var name = "Файл"
    var size = -1L
    r.query(uri, arrayOf(OpenableColumns.DISPLAY_NAME, OpenableColumns.SIZE), null, null, null)?.use { cur ->
        if (cur.moveToFirst()) { name = cur.getString(0) ?: name; if (!cur.isNull(1)) size = cur.getLong(1) }
    }
    if (size < 0) size = r.openInputStream(uri)?.use { s -> val buf = ByteArray(65536); var n = 0L; while (true) { val k = s.read(buf); if (k < 0) break; n += k }; n } ?: 0
    return Triple(name, size, r.getType(uri) ?: "application/octet-stream")
}

/** Файл с телефона: в память не читаем, только превью для ленты. */
internal fun outgoing(ctx: Context, uri: Uri, asFile: Boolean): Outgoing {
    val (name, size, mime) = describe(ctx, uri)
    var thumb: ByteArray? = null
    var w = 0
    var h = 0
    if (mime.startsWith("image/")) runCatching {
        ctx.contentResolver.openInputStream(uri)?.use { s ->
            val bytes = if (size < 60_000_000) s.readBytes() else return@use
            val small = if (Build.VERSION.SDK_INT >= 28) ImageDecoder.decodeBitmap(ImageDecoder.createSource(ByteBuffer.wrap(bytes))) { d, info, _ ->
                val k = maxOf(1, maxOf(info.size.width, info.size.height) / 720)
                d.setTargetSampleSize(k)
                d.allocator = ImageDecoder.ALLOCATOR_SOFTWARE
            } else BitmapFactory.decodeByteArray(bytes, 0, bytes.size, BitmapFactory.Options().apply { inSampleSize = maxOf(1, bytes.size / 1_000_000) })!!.let { upright(it, bytes) }
            w = small.width
            h = small.height
            thumb = ByteArrayOutputStream().also { small.compress(Bitmap.CompressFormat.JPEG, 80, it) }.toByteArray()
        }
    }
    if (mime.startsWith("video/")) runCatching {
        val m = MediaMetadataRetriever()
        try {
            m.setDataSource(ctx, uri)
            fun int(k: Int) = m.extractMetadata(k)?.toIntOrNull() ?: 0
            w = int(MediaMetadataRetriever.METADATA_KEY_VIDEO_WIDTH)
            h = int(MediaMetadataRetriever.METADATA_KEY_VIDEO_HEIGHT)
            if (int(MediaMetadataRetriever.METADATA_KEY_VIDEO_ROTATION) % 180 != 0) { val t = w; w = h; h = t }
        } finally { m.release() }
    }
    return Outgoing(name, mime, size, asFile, thumb, w, h) { ctx.contentResolver.openInputStream(uri) ?: throw java.io.IOException("Не удалось прочитать файл") }
}

/** Сохранить в галерею или «Загрузки» без вопросов; до Android 10 для этого нужен был бы доступ ко всем файлам. */
@RequiresApi(29)
internal suspend fun saveToDevice(ctx: Context, name: String, mime: String, write: suspend (OutputStream) -> Unit) {
    val (where, dir) = when {
        mime.startsWith("image/") -> MediaStore.Images.Media.EXTERNAL_CONTENT_URI to Environment.DIRECTORY_PICTURES
        mime.startsWith("video/") -> MediaStore.Video.Media.EXTERNAL_CONTENT_URI to Environment.DIRECTORY_MOVIES
        else -> MediaStore.Downloads.EXTERNAL_CONTENT_URI to Environment.DIRECTORY_DOWNLOADS
    }
    val r = ctx.contentResolver
    val uri = r.insert(where, ContentValues().apply {
        put(MediaStore.MediaColumns.DISPLAY_NAME, name)
        put(MediaStore.MediaColumns.MIME_TYPE, mime)
        put(MediaStore.MediaColumns.RELATIVE_PATH, "$dir/МЫС")
        put(MediaStore.MediaColumns.IS_PENDING, 1)
    }) ?: error("Не удалось сохранить файл")
    try {
        r.openOutputStream(uri)!!.use { write(it) }
        r.update(uri, ContentValues().apply { put(MediaStore.MediaColumns.IS_PENDING, 0) }, null, null)
    } catch (e: Throwable) {
        r.delete(uri, null, null)
        throw e
    }
}
