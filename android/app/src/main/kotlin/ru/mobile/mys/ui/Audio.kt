package ru.mobile.mys.ui

import android.content.Context
import android.media.MediaPlayer
import android.media.MediaRecorder
import android.os.Build
import android.os.SystemClock
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateListOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import java.io.File
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import ru.mobile.mys.AppGraph
import ru.mobile.mys.central.Outgoing

/** Голосовые: играет одно за раз. */
internal object VoicePlayer {
    /** Имя файла, который играет или стоит на паузе. */
    var key by mutableStateOf<String?>(null)
        private set
    var playing by mutableStateOf(false)
        private set
    var position by mutableStateOf(0f) // секунды
        private set
    private var player: MediaPlayer? = null
    private var ticker: Job? = null

    fun toggle(ctx: Context, file: String, from: () -> Source?) {
        val p = player
        if (key == file && p != null) {
            if (playing) p.pause() else { p.start(); tick() }
            playing = !playing
            return
        }
        stop()
        val source = from() ?: return Unit.also { AppGraph.errors.tryEmit("Нет связи с сервером") }
        key = file
        playing = true
        player = MediaPlayer().apply {
            setOnPreparedListener { if (player === it) { it.start(); tick() } }
            setOnCompletionListener { if (player === it) VoicePlayer.stop() }
            setOnErrorListener { mp, _, _ -> if (player === mp) { AppGraph.errors.tryEmit("Не получилось включить запись"); VoicePlayer.stop() }; true }
            setDataSource(ctx, source.uri, source.headers)
            prepareAsync()
        }
    }

    fun seek(file: String, seconds: Float) {
        if (key == file) { player?.seekTo((seconds * 1000).toInt()); position = seconds }
    }

    fun stop() {
        ticker?.cancel()
        player?.release()
        player = null
        key = null
        playing = false
        position = 0f
    }

    private fun tick() {
        ticker?.cancel()
        ticker = AppGraph.scope.launch(Dispatchers.Main) {
            while (true) { position = (player ?: break).currentPosition / 1000f; delay(100) }
        }
    }
}

/** Запись голосового; громкость меряем каждые 100 мс, из неё потом рисуется волна. */
class VoiceRecorder(ctx: Context) {
    private val file = File.createTempFile("voice", ".m4a", ctx.cacheDir)
    private val started = SystemClock.elapsedRealtime()
    val levels = mutableStateListOf<Int>()
    val seconds get() = (SystemClock.elapsedRealtime() - started) / 1000.0

    @Suppress("DEPRECATION") // конструктор без контекста — до Android 12
    private val recorder = (if (Build.VERSION.SDK_INT >= 31) MediaRecorder(ctx) else MediaRecorder()).apply {
        try {
            setAudioSource(MediaRecorder.AudioSource.MIC)
            setOutputFormat(MediaRecorder.OutputFormat.MPEG_4)
            setAudioEncoder(MediaRecorder.AudioEncoder.AAC)
            setAudioSamplingRate(44_100)
            setAudioEncodingBitRate(64_000)
            setOutputFile(file.path)
            prepare()
            start()
        } catch (e: Exception) {
            release()
            file.delete()
            throw e
        }
    }

    // Амплитуда 0…32767; корень поднимает тихую речь, иначе волна почти плоская
    fun measure() { levels += (kotlin.math.sqrt(recorder.maxAmplitude / 32767f) * 100).toInt().coerceIn(0, 100) }

    /** null — запись бросили или она слишком короткая. */
    fun finish(send: Boolean): Outgoing? {
        val length = seconds
        val ok = runCatching { recorder.stop() }.isSuccess && send && length >= 0.7
        recorder.release()
        val bytes = if (ok) file.readBytes() else null
        file.delete()
        return bytes?.let { b -> Outgoing("Голосовое.m4a", "audio/mp4", b.size.toLong(), peaks = squeeze(levels.ifEmpty { listOf(20) }), duration = length) { b.inputStream() } }
    }
}

/** Волна не длиннее [max] столбиков: в каждом — самое громкое место своего отрезка. */
internal fun squeeze(levels: List<Int>, max: Int = 48): List<Int> =
    if (levels.size <= max) levels.toList() else List(max) { i -> levels.subList(i * levels.size / max, (i + 1) * levels.size / max).max() }
