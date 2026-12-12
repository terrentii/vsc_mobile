package ru.mobile.mys.ui

import android.content.ClipData
import android.content.ClipDescription
import android.content.ClipboardManager
import android.os.Build
import android.os.PersistableBundle
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.BasicText
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.TextLayoutResult
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.LinkAnnotation
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.TextLinkStyles
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.style.TextDecoration
import androidx.compose.ui.text.withLink
import androidx.compose.ui.text.withStyle
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import kotlinx.coroutines.delay

private val FENCE = Regex("```([\\s\\S]*?)```")

/**
 * Текст → чередование (код?, фрагмент) по ```фенсам```, как на сайте
 * и в программе для компьютера: незакрытый фенс — обычный текст; у кода срезан один перевод строки по краям.
 */
fun splitCode(text: String): List<Pair<Boolean, String>> {
    val out = mutableListOf<Pair<Boolean, String>>()
    var pos = 0
    for (m in FENCE.findAll(text)) {
        if (m.range.first > pos) out += false to text.substring(pos, m.range.first)
        out += true to m.groupValues[1].removePrefix("\r\n").removePrefix("\n").removeSuffix("\n").removeSuffix("\r")
        pos = m.range.last + 1
    }
    if (pos < text.length) out += false to text.substring(pos)
    return out.ifEmpty { listOf(false to text) }
}

/** Тело сообщения: обычный текст и блоки кода. [onLayout] вызывается, только если кода нет. */
@Composable
fun MessageText(text: String, color: Color, onLayout: ((TextLayoutResult) -> Unit)? = null) {
    val parts = remember(text) { splitCode(text) }
    if (parts.size == 1 && !parts[0].first) return Rich(text, color, onLayout)
    Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
        for ((code, part) in parts) {
            if (code) CodeBlock(part) else part.trim('\n').takeIf { it.isNotEmpty() }?.let { Rich(it, color) }
        }
    }
}

/** Куски обычного текста: ссылка, `код` или просто слова. */
internal fun inline(text: String): List<Pair<Char, String>> {
    val out = mutableListOf<Pair<Char, String>>()
    var pos = 0
    for (m in INLINE.findAll(text)) {
        if (m.range.first > pos) out += 't' to text.substring(pos, m.range.first)
        if (m.value[0] == '`') { out += 'c' to m.value.trim('`'); pos = m.range.last + 1 }
        else { val url = m.value.trimEnd(*".,;:!?)]}»".toCharArray()); out += 'l' to url; pos = m.range.first + url.length }
    }
    if (pos < text.length) out += 't' to text.substring(pos)
    return out
}

private val INLINE = Regex("`[^`\n]+`|https?://[^\\s<>\"'`]+", RegexOption.IGNORE_CASE)

@Composable
private fun Rich(text: String, color: Color, onLayout: ((TextLayoutResult) -> Unit)? = null) {
    val c = colors
    val line = remember(text, c) {
        buildAnnotatedString {
            for ((kind, part) in inline(text)) when (kind) {
                'l' -> withLink(LinkAnnotation.Url(part, TextLinkStyles(SpanStyle(color = c.blue, textDecoration = TextDecoration.Underline)))) { append(part) }
                'c' -> withStyle(SpanStyle(fontFamily = Mono, fontSize = 15.sp, background = c.paper2)) { append(part) }
                else -> append(part)
            }
        }
    }
    BasicText(line, style = textStyle(18, color), onTextLayout = onLayout)
}

private val LANG = Regex("^([\\w+#-]+)\n")

/** Блок кода: шапка с языком и «Копировать», сам код прокручивается вбок. */
@Composable
private fun CodeBlock(source: String) {
    val lang = LANG.find(source)?.groupValues?.get(1)
    val code = if (lang == null) source else source.substring(lang.length + 1)
    val c = colors
    val ctx = LocalContext.current
    var copied by remember { mutableStateOf(false) }
    LaunchedEffect(copied) { if (copied) { delay(1_500); copied = false } }
    Column(Modifier.border(EDGE, c.ink).background(c.paper2)) {
        Row(Modifier.fillMaxWidth().background(if (c === Dark) c.bar else c.paper).underline(c.ink).padding(start = 10.dp), verticalAlignment = Alignment.CenterVertically) {
            T(lang ?: "код", Modifier.weight(1f), size = 14, upper = true)
            T(if (copied) "Скопировано" else "Копировать", Modifier.clickable {
                ctx.getSystemService(ClipboardManager::class.java).setPrimaryClip(ClipData.newPlainText("code", code).apply {
                    // Android 13+: не показывать содержимое во всплывающем превью буфера
                    if (Build.VERSION.SDK_INT >= 33) description.extras = PersistableBundle().apply { putBoolean(ClipDescription.EXTRA_IS_SENSITIVE, true) }
                })
                copied = true
            }.padding(horizontal = 10.dp, vertical = 8.dp), size = 14, color = c.muted)
        }
        BasicText(
            code, Modifier.horizontalScroll(rememberScrollState()).padding(horizontal = 12.dp, vertical = 10.dp),
            style = TextStyle(color = c.ink, fontSize = 14.sp, fontFamily = Mono, lineHeight = 21.sp),
            softWrap = false,
        )
    }
}
