package ru.mobile.mys.ui

import android.graphics.Typeface
import android.graphics.fonts.Font as SystemFont
import android.graphics.fonts.FontFamily as SystemFontFamily
import android.os.Build
import androidx.activity.compose.BackHandler
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.animateDpAsState
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.tween
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.interaction.collectIsFocusedAsState
import androidx.compose.foundation.interaction.collectIsPressedAsState
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.RowScope
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.selection.toggleable
import androidx.compose.foundation.text.BasicText
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.ui.input.pointer.PointerEventPass
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.TextLayoutResult
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.Font
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.text.input.VisualTransformation
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.em
import androidx.compose.ui.unit.sp
import kotlin.math.roundToInt
import ru.mobile.mys.AppGraph
import ru.mobile.mys.R

/** ГОСТ типа B. Знаков вроде «·», «€» и украинских букв в нём нет, их берём из типа A. */
val Gost: FontFamily by lazy {
    if (Build.VERSION.SDK_INT < 29) return@lazy FontFamily(Font(R.font.gost_b))
    val res = AppGraph.appContext().resources
    fun family(id: Int) = SystemFontFamily.Builder(SystemFont.Builder(res, id).build()).build()
    FontFamily(Typeface.CustomFallbackBuilder(family(R.font.gost_b)).addCustomFallback(family(R.font.gost_a)).setSystemFallback("sans-serif").build())
}
val Mono = FontFamily(Font(R.font.cascadia_mono))

val LocalColors = staticCompositionLocalOf { Dark }

val colors: MysColors @Composable get() = LocalColors.current

@Composable
fun MysTheme(dark: Boolean, content: @Composable () -> Unit) =
    CompositionLocalProvider(LocalColors provides if (dark) Dark else Light, content = content)

val EDGE = 1.5.dp
private val SHADOW = 4.dp
val CONTROL = 46.dp

/** Карточки и окна на планшете не растягиваются во всю ширину. */
val MAX_CARD = 460.dp

private val PRESS = tween<Float>(80)
private val FADE = tween<Color>(150)

fun textStyle(size: Int, color: Color, spacing: Float = 0.02f) =
    TextStyle(color = color, fontSize = size.sp, fontFamily = Gost, letterSpacing = spacing.em, lineHeight = 1.35.em)

/** [upper] — подпись капсом с разрядкой. */
@Composable
fun T(
    text: String, modifier: Modifier = Modifier, size: Int = 17, color: Color = colors.ink,
    upper: Boolean = false, maxLines: Int = Int.MAX_VALUE, onLayout: ((TextLayoutResult) -> Unit)? = null,
) = BasicText(
    if (upper) text.uppercase() else text, modifier, onTextLayout = onLayout, maxLines = maxLines, overflow = TextOverflow.Ellipsis,
    style = textStyle(size, color, if (upper) 0.12f else 0.02f),
)

/** Подпись раздела с синим уголком. */
@Composable
fun Heading(text: String, modifier: Modifier = Modifier, color: Color = colors.ink, mark: Color = colors.blue) =
    Row(modifier, verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        Spacer(Modifier.size(11.dp).drawBehind {
            drawPath(Path().apply { moveTo(size.width, 0f); lineTo(size.width, size.height); lineTo(0f, size.height); close() }, mark)
        })
        T(text, size = 15, color = color, upper = true, maxLines = 1)
    }

/** Раздел в настройках: подпись и линия под ней. */
@Composable
fun Section(title: String) = Heading(title, Modifier.fillMaxWidth().padding(top = 14.dp).underline(colors.ink).padding(bottom = 8.dp))

fun Modifier.underline(color: Color, width: Dp = EDGE): Modifier =
    drawBehind { val w = width.toPx(); drawRect(color, Offset(0f, size.height - w), Size(size.width, w)) }

fun Modifier.overline(color: Color, width: Dp = EDGE): Modifier = drawBehind { drawRect(color, size = Size(size.width, width.toPx())) }

/** Тень без размытия. [press] 0…1 вдавливает блок на её место. */
fun Modifier.blockShadow(color: Color, press: Float = 0f, offset: Dp = SHADOW): Modifier =
    padding(end = offset, bottom = offset)
        .offset { IntOffset((offset.toPx() * press).roundToInt(), (offset.toPx() * press).roundToInt()) }
        .drawBehind { val d = offset.toPx() * (1 - press); drawRect(color, Offset(d, d), size) }

enum class Variant { Default, Primary, Danger }

@Composable
fun BrutalButton(
    text: String, modifier: Modifier = Modifier, variant: Variant = Variant.Default,
    enabled: Boolean = true, small: Boolean = false, icon: Ico? = null, onClick: () -> Unit,
) {
    val c = colors
    val source = remember { MutableInteractionSource() }
    val pressed by source.collectIsPressedAsState()
    val press by animateFloatAsState(if (pressed && enabled) 1f else 0f, PRESS, label = "press")
    val fg = when (variant) { Variant.Primary -> Color.White; Variant.Danger -> c.warn; Variant.Default -> c.ink }
    val edge = if (variant == Variant.Danger) c.warn else c.ink
    Row(
        modifier.graphicsLayer { alpha = if (enabled) 1f else 0.5f }
            .blockShadow(edge, press, if (small) 3.dp else SHADOW)
            .heightIn(min = if (small) 36.dp else CONTROL)
            .background(if (variant == Variant.Primary) c.fill else c.sheet).border(EDGE, edge)
            .clickable(source, indication = null, enabled = enabled, role = Role.Button, onClick = onClick)
            .padding(horizontal = if (small) 12.dp else 16.dp, vertical = 6.dp),
        horizontalArrangement = Arrangement.spacedBy(8.dp, Alignment.CenterHorizontally), verticalAlignment = Alignment.CenterVertically,
    ) {
        icon?.let { Icon(it, color = fg) }
        T(text, size = if (small) 14 else 15, color = fg, upper = true, maxLines = 1)
    }
}

/** Квадратная кнопка со значком, рамкой и тенью или без неё. */
@Composable
fun SquareButton(
    icon: Ico, label: String, modifier: Modifier = Modifier, face: Color = colors.sheet, tint: Color = colors.ink,
    shadow: Color? = null, enabled: Boolean = true, onLongClick: (() -> Unit)? = null, onClick: () -> Unit,
) {
    val source = remember { MutableInteractionSource() }
    val pressed by source.collectIsPressedAsState()
    val press by animateFloatAsState(if (pressed && enabled) 1f else 0f, PRESS, label = "press")
    Box(
        modifier.graphicsLayer { alpha = if (enabled) 1f else 0.5f }
            .then(if (shadow != null) Modifier.blockShadow(shadow, press) else Modifier)
            .size(CONTROL).background(face).border(EDGE, colors.ink)
            .combinedClickable(source, indication = null, enabled = enabled, role = Role.Button, onLongClick = onLongClick, onClick = onClick)
            .semantics { contentDescription = label },
        contentAlignment = Alignment.Center,
    ) { Icon(icon, size = 24.dp, color = tint) }
}

/** Значок без рамки: шапки и строки. */
@Composable
fun IconButton(icon: Ico, label: String, modifier: Modifier = Modifier, color: Color = colors.ink, onClick: () -> Unit) = Box(
    modifier.size(44.dp).clickable(role = Role.Button, onClick = onClick).semantics { contentDescription = label },
    contentAlignment = Alignment.Center,
) { Icon(icon, color = color) }

/** Ссылка-действие. */
@Composable
fun PlainButton(text: String, modifier: Modifier = Modifier, color: Color = colors.blue, onClick: () -> Unit) = Box(
    modifier.heightIn(min = 44.dp).clickable(role = Role.Button, onClick = onClick), contentAlignment = Alignment.CenterStart,
) { T(text, Modifier.underline(color, 1.dp).padding(bottom = 2.dp), size = 14, color = color, upper = true) }

@Composable
fun BrutalField(
    value: String, onChange: (String) -> Unit, placeholder: String, modifier: Modifier = Modifier,
    password: Boolean = false, singleLine: Boolean = true, digits: Boolean = false, tag: String? = null,
    /** Видимый текст, но клавиатура «как для пароля»: без подсказок и запоминания слов (секретная фраза). */
    secret: Boolean = false,
    enabled: Boolean = true,
) {
    val c = colors
    val source = remember { MutableInteractionSource() }
    val focused by source.collectIsFocusedAsState()
    val lift by animateDpAsState(if (focused) SHADOW else 0.dp, tween(100), label = "lift")
    var shown by remember { mutableStateOf(false) }
    Row(
        // Тень рисуется поверх отступов: поле не сдвигает соседей, когда в него встали
        modifier.keepsKeyboard().drawBehind { val d = lift.toPx(); drawRect(c.blue, Offset(d, d), size) }
            .heightIn(min = CONTROL).background(c.sheet).border(EDGE, c.ink),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        BasicTextField(
            value, onChange, Modifier.weight(1f).padding(horizontal = 12.dp, vertical = 10.dp).then(if (tag != null) Modifier.testTag(tag) else Modifier),
            textStyle = textStyle(17, c.ink),
            singleLine = singleLine,
            visualTransformation = if (password && !shown) PasswordVisualTransformation() else VisualTransformation.None,
            keyboardOptions = KeyboardOptions(keyboardType = when {
                password && digits -> KeyboardType.NumberPassword
                password || secret -> KeyboardType.Password
                digits -> KeyboardType.Number
                else -> KeyboardType.Text
            }, autoCorrectEnabled = !(password || secret)),
            interactionSource = source,
            cursorBrush = SolidColor(c.blue),
            enabled = enabled,
            decorationBox = { inner ->
                Box(contentAlignment = Alignment.CenterStart) { if (value.isEmpty()) T(placeholder, color = c.muted, maxLines = 1); inner() }
            },
        )
        if (password) IconButton(if (shown) Ico.Hide else Ico.Show, if (shown) "Скрыть" else "Показать", color = c.muted) { shown = !shown }
    }
}

private var keepKeyboard = false

/** Нажатие мимо поля ввода закрывает клавиатуру. Прокрутка и жесты её не трогают. */
@Composable
fun Modifier.closesKeyboard(): Modifier {
    val focus = LocalFocusManager.current
    return pointerInput(focus) {
        awaitEachGesture {
            val down = awaitFirstDown(requireUnconsumed = false, pass = PointerEventPass.Initial)
            keepKeyboard = false // вложенный keepsKeyboard получит это же нажатие позже и поправит
            var tap = true
            do {
                val e = awaitPointerEvent(PointerEventPass.Final)
                if (e.changes.any { (it.position - down.position).getDistance() > viewConfiguration.touchSlop }) tap = false
            } while (e.changes.any { it.pressed })
            if (tap && !keepKeyboard) focus.clearFocus()
        }
    }
}

/** Поле и кнопки рядом с ним: после «Отправить» печатают дальше. */
fun Modifier.keepsKeyboard() = pointerInput(Unit) {
    awaitPointerEventScope { while (true) { awaitPointerEvent(PointerEventPass.Initial); keepKeyboard = true } }
}

/** Поле с подписью над ним. */
@Composable
fun Labelled(label: String, hint: String? = null, content: @Composable () -> Unit) = Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
    Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
        T(label, size = 14, upper = true)
        hint?.let { T(it, size = 14, color = colors.muted) }
    }
    content()
}

/** Верхняя строка приложения: тёмная в обеих темах, как на сайте. */
@Composable
fun MenuBar(actions: @Composable RowScope.() -> Unit) = Row(
    Modifier.fillMaxWidth().background(colors.bar).height(72.dp).padding(start = 18.dp, end = 8.dp),
    verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp),
) {
    Image(painterResource(R.drawable.mys), null, Modifier.size(32.dp))
    T("МЫС", Modifier.weight(1f).padding(start = 6.dp), size = 25, color = colors.barInk, upper = true)
    actions()
}

@Composable
fun BarButton(icon: Ico, text: String, onClick: () -> Unit) = Row(
    Modifier.heightIn(min = 40.dp).background(colors.barFill).border(1.dp, colors.barInk)
        .clickable(role = Role.Button, onClick = onClick).padding(horizontal = 10.dp),
    verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp),
) {
    Icon(icon, size = 18.dp, color = colors.barInk)
    T(text, size = 15, color = colors.barInk, maxLines = 1)
}

/** Шапка экрана: назад, заголовок, действия справа. */
@Composable
fun TopBar(
    title: String, onBack: (() -> Unit)? = null,
    subtitle: (@Composable () -> Unit)? = null, leading: (@Composable () -> Unit)? = null, onTitle: (() -> Unit)? = null,
    actions: @Composable RowScope.() -> Unit = {},
) = Row(
    Modifier.fillMaxWidth().background(panel).underline(colors.ink).height(62.dp).padding(start = if (onBack == null) 16.dp else 4.dp, end = 6.dp),
    verticalAlignment = Alignment.CenterVertically,
) {
    onBack?.let { IconButton(Ico.Back, "Назад", onClick = it) }
    Row(
        Modifier.weight(1f).fillMaxHeight().then(if (onTitle == null) Modifier else Modifier.clickable(onClickLabel = "О чате", role = Role.Button, onClick = onTitle)),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        leading?.let { it(); Spacer(Modifier.size(12.dp)) }
        Column(Modifier.weight(1f)) {
            T(title, size = 19, maxLines = 1)
            subtitle?.invoke()
        }
    }
    actions()
}

/** Фон шапок и строки ввода. */
val panel: Color @Composable get() = if (LocalColors.current === Dark) colors.paper2 else colors.paper

/** ПИН-код: сначала цифровая клавиатура, «АБВ» открывает буквенную. */
@Composable
fun PinField(value: String, onChange: (String) -> Unit, placeholder: String, modifier: Modifier = Modifier, tag: String? = null) {
    var letters by remember { mutableStateOf(false) }
    Row(modifier, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        BrutalField(value, onChange, placeholder, Modifier.weight(1f), password = true, digits = !letters, tag = tag)
        Box(Modifier.size(58.dp, CONTROL).border(EDGE, colors.ink).clickable(role = Role.Button) { letters = !letters }, contentAlignment = Alignment.Center) {
            T(if (letters) "123" else "АБВ", size = 14)
        }
    }
}

/** Настройка с флажком: нажимается вся строка. */
@Composable
fun Toggle(label: String, on: Boolean, hint: String? = null, onChange: (Boolean) -> Unit) = Row(
    Modifier.fillMaxWidth().toggleable(on, role = Role.Checkbox, onValueChange = onChange).padding(vertical = 10.dp),
    horizontalArrangement = Arrangement.spacedBy(12.dp),
) {
    val c = colors
    val mark by animateFloatAsState(if (on) 1f else 0f, tween(100), label = "mark")
    Box(Modifier.size(22.dp).background(c.sheet).border(EDGE, c.ink), contentAlignment = Alignment.Center) {
        Box(Modifier.size(12.dp).graphicsLayer { scaleX = mark; scaleY = mark }.background(c.fill))
    }
    Column(Modifier.weight(1f)) {
        T(label)
        hint?.let { T(it, size = 14, color = c.muted) }
    }
}

/** Один из нескольких вариантов: значение и подпись. */
@Composable
fun Choice(options: List<Pair<String, String>>, now: String, onChange: (String) -> Unit) = Row(Modifier.fillMaxWidth().border(EDGE, colors.ink)) {
    for ((value, label) in options) {
        val on = value == now
        Box(Modifier.weight(1f).heightIn(min = CONTROL).background(if (on) colors.fill else colors.sheet).selectable(on, role = Role.RadioButton) { onChange(value) }, contentAlignment = Alignment.Center) {
            T(label, size = 16, color = if (on) Color.White else colors.ink, maxLines = 1)
        }
    }
}

/**
 * Окно поверх экрана. Системный Dialog — отдельное окно, и защита от скриншотов на него
 * не распространяется: фразу и пароли можно было бы заснять.
 */
@Composable
fun Overlay(title: String, onDismiss: () -> Unit, content: @Composable ColumnScope.() -> Unit) {
    val c = colors
    val shown = remember { Animatable(0f) }
    LaunchedEffect(Unit) { shown.animateTo(1f, tween(160)) }
    BackHandler(onBack = onDismiss)
    Box(
        Modifier.fillMaxSize().graphicsLayer { alpha = shown.value }.background(SCRIM).clickable(remember { MutableInteractionSource() }, null, onClick = onDismiss).imePadding(),
        contentAlignment = Alignment.Center,
    ) {
        Column(
            Modifier.padding(16.dp).widthIn(max = MAX_CARD).fillMaxWidth()
                .graphicsLayer { translationY = (1 - shown.value) * 12.dp.toPx() }
                .blockShadow(c.fill, offset = 8.dp).background(c.sheet).border(2.dp, c.ink)
                .clickable(remember { MutableInteractionSource() }, null) {}, // нажатие внутри окна его не закрывает
        ) {
            Row(Modifier.fillMaxWidth().background(c.bar).underline(c.ink, 2.dp).padding(start = 20.dp, end = 4.dp), verticalAlignment = Alignment.CenterVertically) {
                Heading(title, Modifier.weight(1f), c.barInk, c.barBlue)
                IconButton(Ico.Close, "Закрыть", color = c.barInk, onClick = onDismiss)
            }
            Column(Modifier.verticalScroll(rememberScrollState()).padding(20.dp), verticalArrangement = Arrangement.spacedBy(16.dp), content = content)
        }
    }
}

private val SCRIM = Color(0x9906112A)

class MenuAction(val icon: Ico, val label: String, val danger: Boolean = false, val run: () -> Unit)

/** Меню снизу экрана. */
@Composable
fun BottomMenu(actions: List<MenuAction>, onDismiss: () -> Unit, header: (@Composable () -> Unit)? = null) {
    val c = colors
    val shown = remember { Animatable(0f) }
    val focus = LocalFocusManager.current
    LaunchedEffect(Unit) { focus.clearFocus(); shown.animateTo(1f, tween(180)) } // клавиатура закрыла бы пол-экрана
    BackHandler(onBack = onDismiss)
    Box(
        Modifier.fillMaxSize().graphicsLayer { alpha = shown.value }.background(SCRIM).clickable(remember { MutableInteractionSource() }, null, onClick = onDismiss),
        contentAlignment = Alignment.BottomCenter,
    ) {
        Column(
            Modifier.widthIn(max = 600.dp).fillMaxWidth().graphicsLayer { translationY = (1 - shown.value) * size.height }
                .background(c.paper).overline(c.ink, 2.dp).padding(top = 2.dp).verticalScroll(rememberScrollState()),
        ) {
            header?.let { Box(Modifier.fillMaxWidth().underline(c.hairline, 1.dp).padding(horizontal = 20.dp, vertical = 12.dp)) { it() } }
            actions.forEach { a ->
                val color = if (a.danger) c.warn else c.ink
                Row(
                    Modifier.fillMaxWidth().heightIn(min = 52.dp).clickable(role = Role.Button) { onDismiss(); a.run() }.underline(c.hairline2, 1.dp).padding(horizontal = 20.dp),
                    verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(14.dp),
                ) { Icon(a.icon, color = color); T(a.label, color = color) }
            }
        }
    }
}

/** Ввод одной строки; null в [onDone] — отмена. */
@Composable
fun TextPrompt(
    title: String, placeholder: String, onDone: (String?) -> Unit,
    initial: String = "", okLabel: String = "Готово", secret: Boolean = false, singleLine: Boolean = true, text: String? = null,
    /** Пустое значение тоже ответ. */
    blank: Boolean = false,
    /** Почему прошлый ввод не подошёл. */
    error: String? = null,
    /** Предложить готовое значение: подпись кнопки и откуда его взять. */
    suggest: Pair<String, () -> String>? = null,
) {
    var value by remember { mutableStateOf(initial) }
    Overlay(title, onDismiss = { onDone(null) }) {
        text?.let { T(it, color = colors.muted) }
        BrutalField(value, { value = it }, placeholder, Modifier.fillMaxWidth(), tag = "prompt", secret = secret, singleLine = singleLine)
        error?.let { T(it, color = colors.warn) }
        suggest?.let { (label, make) -> BrutalButton(label, Modifier.fillMaxWidth()) { value = make() } }
        BrutalButton(okLabel, Modifier.fillMaxWidth(), Variant.Primary, enabled = blank || value.isNotBlank()) { onDone(value) }
    }
}

/** Вопрос перед тем, что не вернуть. */
@Composable
fun Confirm(title: String, text: String, okLabel: String, onDismiss: () -> Unit, onOk: () -> Unit) = Overlay(title, onDismiss) {
    T(text, color = colors.muted)
    BrutalButton(okLabel, Modifier.fillMaxWidth(), Variant.Danger) { onDismiss(); onOk() }
}

/** Страница с прокруткой: настройки и подобное. */
@Composable
fun Page(content: @Composable ColumnScope.() -> Unit) = Box(Modifier.fillMaxSize().background(colors.paper).imePadding().verticalScroll(rememberScrollState()), contentAlignment = Alignment.TopCenter) {
    Column(Modifier.widthIn(max = 600.dp).fillMaxWidth().padding(PaddingValues(16.dp, 8.dp, 16.dp, 28.dp)), verticalArrangement = Arrangement.spacedBy(12.dp), content = content)
}
