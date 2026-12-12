package ru.mobile.mys.ui

import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Canvas
import android.graphics.ImageDecoder
import android.graphics.Paint
import android.graphics.Rect
import android.net.Uri
import android.os.Build
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.border
import androidx.compose.foundation.gestures.detectTransformGestures
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.round
import java.io.ByteArrayOutputStream
import java.nio.ByteBuffer
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

private const val AVATAR_SIDE = 512

/** Какой квадрат картинки [w]×[h] виден в окне стороной [side]: левый верхний угол и сторона, в точках картинки. */
internal fun cropSquare(w: Int, h: Int, side: Float, zoom: Float, pan: Offset): Pair<IntOffset, Int> {
    val scale = side / minOf(w, h) * zoom
    val size = (side / scale).toInt().coerceIn(1, minOf(w, h))
    return IntOffset(((w - size) / 2f - pan.x / scale).toInt().coerceIn(0, w - size), ((h - size) / 2f - pan.y / scale).toInt().coerceIn(0, h - size)) to size
}

/** Выбор квадрата из фото. Отдаёт PNG: снимок с телефона целиком мог бы не пройти по размеру или формату. */
@Composable
internal fun CropPhoto(uri: Uri, onDismiss: () -> Unit, onDone: (ByteArray) -> Unit) {
    val ctx = LocalContext.current
    val photo by produceState<Result<Bitmap>?>(null, uri) { value = withContext(Dispatchers.IO) { runCatching { openPhoto(ctx, uri) } } }
    var zoom by remember { mutableStateOf(1f) }
    var pan by remember { mutableStateOf(Offset.Zero) }
    var side by remember { mutableStateOf(1f) }
    Overlay("Фото", onDismiss) {
        val bitmap = photo?.getOrNull()
        if (bitmap == null) {
            T(if (photo == null) "Загружаем…" else "Не получилось открыть картинку. Попробуйте другую", color = colors.muted)
            return@Overlay
        }
        val image = remember(bitmap) { bitmap.asImageBitmap() }
        T("Сдвиньте или увеличьте двумя пальцами.", size = 15, color = colors.muted)
        Canvas(Modifier.fillMaxWidth().aspectRatio(1f).border(EDGE, colors.ink).clipToBounds().testTag("crop").pointerInput(bitmap) {
            detectTransformGestures { _, move, by, _ ->
                zoom = (zoom * by).coerceIn(1f, 6f)
                val scale = size.width.toFloat() / minOf(bitmap.width, bitmap.height) * zoom
                val x = (bitmap.width * scale - size.width) / 2
                val y = (bitmap.height * scale - size.width) / 2
                pan = Offset((pan.x + move.x).coerceIn(-x, x), (pan.y + move.y).coerceIn(-y, y))
            }
        }) {
            side = size.width
            val scale = side / minOf(bitmap.width, bitmap.height) * zoom
            val shown = IntSize((bitmap.width * scale).toInt(), (bitmap.height * scale).toInt())
            drawImage(image, dstOffset = (Offset((side - shown.width) / 2, (side - shown.height) / 2) + pan).round(), dstSize = shown)
        }
        BrutalButton("Готово", Modifier.fillMaxWidth(), Variant.Primary) {
            val (at, length) = cropSquare(bitmap.width, bitmap.height, side, zoom, pan)
            val out = Bitmap.createBitmap(AVATAR_SIDE, AVATAR_SIDE, Bitmap.Config.ARGB_8888)
            Canvas(out).drawBitmap(bitmap, Rect(at.x, at.y, at.x + length, at.y + length), Rect(0, 0, AVATAR_SIDE, AVATAR_SIDE), Paint(Paint.FILTER_BITMAP_FLAG))
            onDone(ByteArrayOutputStream().also { out.compress(Bitmap.CompressFormat.PNG, 100, it) }.toByteArray())
        }
    }
}

private fun openPhoto(ctx: Context, uri: Uri): Bitmap {
    val bytes = ctx.contentResolver.openInputStream(uri)!!.use { it.readBytes() }
    // ImageDecoder сам поворачивает снимок, как его держали
    if (Build.VERSION.SDK_INT >= 28) return ImageDecoder.decodeBitmap(ImageDecoder.createSource(ByteBuffer.wrap(bytes))) { d, info, _ ->
        d.setTargetSampleSize(maxOf(1, minOf(info.size.width, info.size.height) / 1024))
        d.allocator = ImageDecoder.ALLOCATOR_SOFTWARE
    }
    val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
    BitmapFactory.decodeByteArray(bytes, 0, bytes.size, bounds)
    return BitmapFactory.decodeByteArray(bytes, 0, bytes.size, BitmapFactory.Options().apply { inSampleSize = maxOf(1, minOf(bounds.outWidth, bounds.outHeight) / 1024) })!!.let { upright(it, bytes) }
}
