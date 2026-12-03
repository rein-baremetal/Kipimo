package app.kipimo.ui

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.layout.size
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.StrokeJoin
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.vector.PathParser
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp

/** The prototype's 24x24 stroke icons, drawn from the same SVG path data. */
object IconData {
    val paths: Map<String, String> = mapOf(
        "person" to "M12 12a4 4 0 1 0 0-8a4 4 0 0 0 0 8zM4 20c0-4 4-6 8-6s8 2 8 6",
        "share" to "M12 3v12M8 7l4-4 4 4M5 12v7h14v-7",
        "sync" to "M20 11a8 8 0 0 0-14-4M4 4v4h4M4 13a8 8 0 0 0 14 4M20 20v-4h-4",
        "today" to "M3 11l9-7 9 7v9a1 1 0 01-1 1h-5v-6H9v6H4a1 1 0 01-1-1z",
        "measure" to "M3 12h4l3-8 4 16 3-8h4",
        "clock" to "M3 12a9 9 0 1 0 18 0a9 9 0 1 0 -18 0z M12 7v5l3 2",
        "pill" to "M10.5 20.5a5 5 0 01-7-7l10-10a5 5 0 017 7zM8.5 8.5l7 7",
        "phone" to "M9.5 2.5h5a2.5 2.5 0 0 1 2.5 2.5v14a2.5 2.5 0 0 1 -2.5 2.5h-5a2.5 2.5 0 0 1 -2.5 -2.5v-14a2.5 2.5 0 0 1 2.5 -2.5z M11 18.5h2",
        "drop" to "M12 3s6 6.5 6 11a6 6 0 01-12 0c0-4.5 6-11 6-11z",
        "wind" to "M3 8h10a3 3 0 10-3-3M3 12h15a3 3 0 11-3 3M3 16h7",
        "eye" to "M2 12s4-7 10-7 10 7 10 7-4 7-10 7S2 12 2 12z M9 12a3 3 0 1 0 6 0a3 3 0 1 0 -6 0z",
        "wave" to "M2 12c2-5 3-5 5 0s3 5 5 0 3-5 5 0 3 5 5 0",
        "walk" to "M11.4 4.5a1.6 1.6 0 1 0 3.2 0a1.6 1.6 0 1 0 -3.2 0z M11 9l-2 4 3 2 1 5M11 9l4 2 2 3M9 13l-3 3",
        "mic" to "M12 3h0a3 3 0 0 1 3 3v5a3 3 0 0 1 -3 3h-0a3 3 0 0 1 -3 -3v-5a3 3 0 0 1 3 -3z M5 11a7 7 0 0014 0M12 18v3",
        "gauge" to "M4 16a8 8 0 1116 0M12 16l4-5",
        "sun" to "M8 12a4 4 0 1 0 8 0a4 4 0 1 0 -8 0z M12 2v2M12 20v2M2 12h2M20 12h2M5 5l1.5 1.5M17.5 17.5L19 19M5 19l1.5-1.5M17.5 6.5L19 5",
        "hand" to "M8 21v-9a1.5 1.5 0 013 0V6a1.5 1.5 0 013 0v6a1.5 1.5 0 013 0v4c0 3-2 5-5 5z",
        "chev" to "M9 6l6 6-6 6",
        "back" to "M15 5l-7 7 7 7",
        "plus" to "M12 5v14M5 12h14",
        "check" to "M5 12.5l4.5 4.5L19 7.5",
        "bell" to "M6 17V11a6 6 0 1112 0v6l1.5 2h-15zM10 21h4",
        "bang" to "M12 6v8M12 18h.01",
        "info" to "M12 11v6M12 7.5h.01",
        "pin" to "M12 21s7-6.2 7-11.5A7 7 0 005 9.5C5 14.8 12 21 12 21z M9.5 9.5a2.5 2.5 0 1 0 5 0a2.5 2.5 0 1 0 -5 0z",
        "sliders" to "M4 7h9M19 7h1M4 17h1M11 17h9 M13.5 7a2.5 2.5 0 1 0 5 0a2.5 2.5 0 1 0 -5 0z M5.5 17a2.5 2.5 0 1 0 5 0a2.5 2.5 0 1 0 -5 0z",
        "warn" to "M12 3.5l9.5 16.5h-19zM12 10v4.5M12 17.2h.01",
        "chart" to "M4 20V11M10 20V4M16 20v-7M21 20H3",
        "down" to "M12 4v11M7 11l5 5 5-5M5 20h14",
        "lock" to "M7 11h10a2 2 0 0 1 2 2v5a2 2 0 0 1 -2 2h-10a2 2 0 0 1 -2 -2v-5a2 2 0 0 1 2 -2z M8 11V8a4 4 0 018 0v3",
        "globe" to "M3 12a9 9 0 1 0 18 0a9 9 0 1 0 -18 0z M3 12h18M12 3c3.2 3.6 3.2 14.4 0 18M12 3c-3.2 3.6-3.2 14.4 0 18",
        "text" to "M3 18L8.5 5l5.5 13M5.2 14h6.6M16 18l2.5-6 2.5 6",
        "copy" to "M11 9h7a2 2 0 0 1 2 2v7a2 2 0 0 1 -2 2h-7a2 2 0 0 1 -2 -2v-7a2 2 0 0 1 2 -2z M5 15V6a2 2 0 012-2h9",
    )
    private val cache = HashMap<String, Path>()
    fun path(name: String): Path = cache.getOrPut(name) { PathParser().parsePathString(paths[name] ?: "").toPath() }
}

@Composable
fun Ico(name: String, size: Dp = 22.dp, tint: Color, modifier: Modifier = Modifier, stroke: Float = 1.8f) {
    val p = remember(name) { IconData.path(name) }
    Canvas(modifier.size(size)) {
        val k = this.size.width / 24f
        val sc = androidx.compose.ui.graphics.Matrix().also { it.scale(k, k) }
        val q = Path(); q.addPath(p); q.transform(sc)
        drawPath(q, tint, style = Stroke(width = stroke * k, cap = StrokeCap.Round, join = StrokeJoin.Round))
    }
}
