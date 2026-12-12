package ru.mobile.mys.ui

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.layout.size
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.StrokeJoin
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.drawscope.scale
import androidx.compose.ui.graphics.vector.PathParser
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp

/** Значки сайта и программы для компьютера: линии на сетке 20×20. */
enum class Ico(val path: String) {
    Plus("M10 3v14M3 10h14"),
    Close("M4 4l12 12M16 4L4 16"),
    At("M8 7h4v6H8zM12 13h3l2-2V7l-4-4H7L3 7v6l4 4h7"),
    Back("M13 3l-7 7 7 7"),
    Next("M7 3l7 7-7 7"),
    Send("M3 10h14M11 4l6 6-6 6"),
    Down("M10 3v14M4 11l6 6 6-6"),
    Up("M10 17V3M4 9l6-6 6 6"),
    Reply("M8 4L3 9l5 5M3 9h11l3 3v4"),
    Forward("M12 4l5 5-5 5M17 9H6l-3 3v4"),
    Search("M6.5 3h4L14 6.5v4L10.5 14h-4L3 10.5v-4zM12.25 12.25L17 17"),
    More("M9.25 3.25h1.5v1.5h-1.5zM9.25 9.25h1.5v1.5h-1.5zM9.25 15.25h1.5v1.5h-1.5z"),
    Settings("M3 6h6M14 6h3M9 3.5h5v5H9zM3 14h3M11 14h6M6 11.5h5v5H6z"),
    Archive("M3 4h14v4H3zM4.5 8v9h11V8M8 11.5h4"),
    Clip("M14.5 6V14.364L11.864 17H8.136L5.5 14.364V4.757L7.257 3H9.743L11.5 4.757V13.121L10.621 14H9.379L8.5 13.121V6"),
    Mic("M8 3h4v8H8zM5 9v2l3 3h4l3-3V9M10 14v3M7 17h6"),
    Pin("M7 3h6v6l3 3H4l3-3zM10 12v5"),
    Edit("M3 17v-4L13 3l4 4L7 17zM10.5 5.5l4 4"),
    Copy("M7 7h10v10H7zM13 7V3H3v10h4"),
    Trash("M3 6h14M7 6V3h6v3M5 6v11h10V6M8.5 9.5v4M11.5 9.5v4"),
    Save("M10 3v9M6 8l4 4 4-4M3 13v4h14v-4"),
    Check("M3 10l5 5 9-9"),
    Checks("M1 10l4.5 4.5L13 7M10 14l.5.5L18 7"),
    Select("M3 3h14v14H3zM6 10l3 3 5-5"),
    File("M4 3h8l4 4v10H4zM12 3v4h4"),
    Image("M3 4h14v12H3zM3 13l4-4 4 4 2-2 4 4M12.5 6.5H14V8h-1.5z"),
    Gif("M3 4h14v12H3zM8 8H5.5v4H8v-2M10 8v4M12.5 12V8H15M12.5 10h2"),
    Camera("M3 6h3l2-2h4l2 2h3v10H3zM8.5 8.5h3L13 10v2l-1.5 1.5h-3L7 12v-2z"),
    Play("M7 3l7 7-7 7z"),
    Pause("M5 4h3v12H5zM12 4h3v12h-3z"),
    Poll("M4 17v-7M10 17V3M16 17V7"),
    Clock("M7 3h6l4 4v6l-4 4H7l-4-4V7zM10 6v4l3 3"),
    Info("M7 3h6l4 4v6l-4 4H7l-4-4V7zM10 9.5v4M10 6.5v.2"),
    User("M8 3h4l2 2v3l-2 2H8L6 8V5zM3 17v-2l2-2h10l2 2v2"),
    Sun("M8.5 6.5h3l2 2v3l-2 2h-3l-2-2v-3zM10 2v1.5M10 16.5V18M2 10h1.5M16.5 10H18M4.3 4.3l1 1M15.7 4.3l-1 1M4.3 15.7l1-1M15.7 15.7l-1-1"),
    Moon("M9 3H7L3 7v6l4 4h6l4-4v-2h-5L9 8z"),
    P2p("M3 3h5v5H3zM12 12h5v5h-5zM8 8l4 4"),
    Show("M2 10l4-4h8l4 4-4 4H6zM9 8.5h2l.5.5v2l-.5.5H9l-.5-.5V9z"),
    Hide("M2 10l4-4h8l4 4-4 4H6zM4 16L16 4"),
    Lock("M4 9h12v8H4zM7 9V5l2-2h2l2 2v4M10 12v2"),
}

@Composable
fun Icon(icon: Ico, modifier: Modifier = Modifier, size: Dp = 20.dp, color: Color = colors.ink) {
    val path = remember(icon) { PathParser().parsePathString(icon.path).toPath() }
    Canvas(modifier.size(size)) {
        val k = this.size.width / 20f
        // Толщина линии одна при любом размере значка
        scale(k, k, pivot = androidx.compose.ui.geometry.Offset.Zero) {
            drawPath(path, color, style = Stroke(1.5.dp.toPx() / k, cap = StrokeCap.Square, join = StrokeJoin.Miter))
        }
    }
}
