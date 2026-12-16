package app.era.android

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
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
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.selection.toggleable
import androidx.compose.foundation.shape.GenericShape
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.CardColors
import androidx.compose.material3.Icon
import androidx.compose.material3.LocalContentColor
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.RectangleShape
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.StrokeJoin
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.drawOutline
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.graphics.vector.path
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp

/*
 * ERA's components in the Mono sunset style (docs/DESIGN-SYSTEM.md). Card, Switch, Button, OutlinedButton and
 * TextButton keep Material's names and the parameters the screens use, so every screen in this package takes the
 * square look without other changes: these declarations win over Material's once its import is left out.
 */

/** A slanted box: the top edge shifted right, the bottom edge left (buttons, the Ask field). */
fun slant(by: Float = 0.10f) = GenericShape { size, _ ->
    val d = size.height * by
    moveTo(d, 0f); lineTo(size.width, 0f); lineTo(size.width - d, size.height); lineTo(0f, size.height); close()
}

/** The faint sunset wash, perspective floor grid and scan lines behind every screen, at about 13% (the user asked 10–15%). */
fun Modifier.eraBackdrop(c: EraColors): Modifier = drawBehind {
    val a = 0.13f
    drawRect(Brush.linearGradient(listOf(Era.Peach, Era.Pink, Era.Lilac, Era.Cyan), Offset.Zero, Offset(size.width * .6f, size.height)), alpha = a)
    // floor grid: horizontal lines closer together towards the horizon, verticals meeting at a point above it
    val horizon = size.height * 0.48f
    val floor = size.height - horizon
    val gridAlpha = if (c.dark) 0.11f else 0.10f
    for (i in 1..14) {
        val t = i / 14f
        val y = horizon + floor * t * t
        drawLine(c.grid, Offset(0f, y), Offset(size.width, y), strokeWidth = 1f, alpha = gridAlpha * t)
    }
    val vx = size.width / 2
    for (i in -12..12) {
        val x = vx + i * size.width / 7
        drawLine(Brush.verticalGradient(listOf(Color.Transparent, c.grid), horizon, size.height), Offset(vx + (x - vx) * 0.12f, horizon), Offset(x, size.height),
            strokeWidth = 1f, alpha = gridAlpha)
    }
    var y = 0f
    while (y < size.height) { drawRect(Color(0x0F808080), Offset(0f, y + 3f), Size(size.width, 1f)); y += 4f }
}

/** A box (DESIGN-SYSTEM.md · Components): square, 2 dp outline, a solid left bar and a corner bracket. [hot]: the one that matters most. */
@Composable
fun Card(modifier: Modifier = Modifier, colors: CardColors? = null, hot: Boolean = false, content: @Composable ColumnScope.() -> Unit) {
    val c = Era.colors
    val fill = colors?.containerColor ?: c.card
    Box(modifier.drawBehind {
        val w = 2.dp.toPx(); val bar = 6.dp.toPx()
        if (hot) drawRect(Era.Pink, Offset(4.dp.toPx(), 4.dp.toPx()), size)
        drawRect(fill, size = size)
        if (hot) drawRect(Era.sunsetDown, size = Size(bar, size.height)) else drawRect(c.fg, size = Size(bar, size.height))
        drawRect(c.line, Offset(w / 2, w / 2), Size(size.width - w, size.height - w), style = Stroke(w))
        val b = 9.dp.toPx(); val m = 6.dp.toPx(); val r = size.width - m
        drawLine(c.fg, Offset(r - b, m), Offset(r, m), w); drawLine(c.fg, Offset(r, m - w / 2), Offset(r, m + b), w)
    }) {
        CompositionLocalProvider(LocalContentColor provides (colors?.contentColor?.takeIf { it != Color.Unspecified } ?: c.fg)) {
            Column(Modifier.padding(start = 6.dp), content = content)
        }
    }
}

/** A square switch with a square knob. */
@Composable
fun Switch(checked: Boolean, onCheckedChange: ((Boolean) -> Unit)?, modifier: Modifier = Modifier, enabled: Boolean = true) {
    val c = Era.colors
    val alpha = if (enabled) 1f else 0.4f
    Box(modifier.size(46.dp, 26.dp)
        .then(if (onCheckedChange != null) Modifier.toggleable(checked, enabled = enabled, role = Role.Switch, onValueChange = onCheckedChange) else Modifier)
        .drawBehind {
            val s = 2.dp.toPx()
            drawRect(if (checked) c.fg.copy(alpha = alpha) else c.soft, size = size)
            drawRect(c.line.copy(alpha = alpha), topLeft = Offset(s / 2, s / 2), size = Size(size.width - s, size.height - s), style = Stroke(s))
            val k = size.height - 8.dp.toPx()
            val x = if (checked) size.width - k - 4.dp.toPx() else 4.dp.toPx()
            if (checked) drawRect(Era.sunset, Offset(x, 4.dp.toPx()), Size(k, k), alpha = alpha)
            else drawRect(c.fg.copy(alpha = alpha), Offset(x, 4.dp.toPx()), Size(k, k))
        })
}

private val buttonPad = PaddingValues(horizontal = 18.dp, vertical = 10.dp)

@Composable
fun Button(onClick: () -> Unit, modifier: Modifier = Modifier, enabled: Boolean = true, content: @Composable RowScope.() -> Unit) {
    val c = Era.colors
    androidx.compose.material3.Button(onClick, modifier, enabled, shape = slant(), contentPadding = buttonPad,
        colors = ButtonDefaults.buttonColors(containerColor = c.fg, contentColor = c.bg, disabledContainerColor = c.soft, disabledContentColor = c.muted),
        content = content)
}

@Composable
fun OutlinedButton(onClick: () -> Unit, modifier: Modifier = Modifier, enabled: Boolean = true, content: @Composable RowScope.() -> Unit) {
    val c = Era.colors
    androidx.compose.material3.OutlinedButton(onClick, modifier, enabled, shape = slant(), contentPadding = buttonPad,
        border = BorderStroke(2.dp, if (enabled) c.line else c.muted),
        colors = ButtonDefaults.outlinedButtonColors(containerColor = c.card, contentColor = c.fg), content = content)
}

@Composable
fun TextButton(onClick: () -> Unit, modifier: Modifier = Modifier, enabled: Boolean = true, content: @Composable RowScope.() -> Unit) {
    androidx.compose.material3.TextButton(onClick, modifier, enabled, shape = RectangleShape, contentPadding = PaddingValues(horizontal = 8.dp, vertical = 8.dp),
        colors = ButtonDefaults.textButtonColors(contentColor = Era.colors.fg), content = content)
}

/** The one main action on a screen: sunset-filled, dark outline, slanted. */
@Composable
fun GoButton(text: String, modifier: Modifier = Modifier, enabled: Boolean = true, onClick: () -> Unit) {
    val c = Era.colors
    val shape = slant()
    Box(modifier
        .drawBehind { if (enabled) drawOutline(shape.createOutline(size, layoutDirection, this), Era.sunset) else drawOutline(shape.createOutline(size, layoutDirection, this), c.soft) }
        .border(2.dp, c.fg, shape)
        .clickable(enabled = enabled, role = Role.Button, onClick = onClick)
        .padding(horizontal = 20.dp, vertical = 11.dp), contentAlignment = Alignment.Center) {
        Text(text.uppercase(), style = MaterialTheme.typography.labelLarge, color = if (enabled) Color(0xFF0E0E0E) else c.muted)
    }
}

/** Small square label: "SAVED · INSTAGRAM". */
@Composable
fun Tag(text: String, modifier: Modifier = Modifier) {
    val c = Era.colors
    Text(text.uppercase(), modifier.background(c.fg).padding(horizontal = 6.dp, vertical = 2.dp),
        style = MaterialTheme.typography.labelSmall.copy(fontSize = 9.sp), color = c.bg)
}

/** "FOR YOU ─────": Audiowide, letter-spaced, a line to the edge. */
@Composable
fun SectionLabel(text: String, modifier: Modifier = Modifier) {
    val c = Era.colors
    Row(modifier.fillMaxWidth().padding(top = 6.dp), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        Text(text.uppercase(), style = MaterialTheme.typography.labelMedium.copy(letterSpacing = 1.6.sp), color = c.fg)
        Box(Modifier.weight(1f).height(2.dp).background(c.line))
    }
}

/** For You's greeting: HEY over THERE in outline, a pink sparkle. */
@Composable
fun Greeting(first: String = "HEY", second: String = "THERE", sub: String? = null) {
    val c = Era.colors
    Column {
        Row(verticalAlignment = Alignment.Top) {
            Column(Modifier.weight(1f)) {
                Text(first, style = TextStyle(fontFamily = Era.Bungee, fontSize = 34.sp, lineHeight = 34.sp), color = c.fg)
                Text(second, style = TextStyle(fontFamily = Era.BungeeOutline, fontSize = 34.sp, lineHeight = 36.sp), color = c.fg)
            }
            Icon(EraIcons.Sparkle, null, Modifier.padding(top = 6.dp).size(18.dp), tint = Era.Pink)
        }
        sub?.let {
            Row(Modifier.padding(top = 6.dp), verticalAlignment = Alignment.CenterVertically) {
                Icon(EraIcons.Sparkle, null, Modifier.size(10.dp), tint = Era.Pink); Spacer(Modifier.width(6.dp))
                Text(it, style = MaterialTheme.typography.bodySmall, color = c.muted)
            }
        }
    }
}

/** A square icon button with a 2 dp outline (You, back). */
@Composable
fun SquareIcon(icon: ImageVector, label: String, onClick: () -> Unit) {
    val c = Era.colors
    Box(Modifier.size(36.dp).background(c.card).border(2.dp, c.line, RectangleShape).clickable(role = Role.Button, onClickLabel = label, onClick = onClick),
        contentAlignment = Alignment.Center) { Icon(icon, label, Modifier.size(18.dp), tint = c.fg) }
}

/** The racing-style bottom bar: always dark, a sunset line on top, Audiowide labels, the current tab in pink. */
@Composable
fun <T> EraNavBar(items: List<T>, selected: T, icon: (T) -> ImageVector, label: (T) -> String, onSelect: (T) -> Unit) {
    val c = Era.colors
    Column(Modifier.fillMaxWidth().background(c.bar).navigationBarsPadding()) {
        Box(Modifier.fillMaxWidth().height(3.dp).background(Era.sunset))
        Row(Modifier.fillMaxWidth().height(62.dp), horizontalArrangement = Arrangement.SpaceAround, verticalAlignment = Alignment.CenterVertically) {
            items.forEach { t ->
                val on = t == selected
                val tint = if (on) Era.Pink else Color.White.copy(alpha = 0.55f)
                Column(Modifier.weight(1f).fillMaxHeight().clickable(role = Role.Tab, onClickLabel = label(t)) { onSelect(t) },
                    horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.Center) {
                    Icon(icon(t), null, Modifier.size(21.dp), tint = tint)
                    Spacer(Modifier.height(4.dp))
                    Text(label(t).uppercase(), style = TextStyle(fontFamily = Era.Audiowide, fontSize = 8.5.sp, letterSpacing = 0.6.sp), color = tint, maxLines = 1)
                    Spacer(Modifier.height(4.dp))
                    Box(Modifier.size(16.dp, 3.dp).background(if (on) Era.sunset else SolidColor(Color.Transparent)))
                }
            }
        }
    }
}

/** Every screen's base: the background colour and the faint backdrop. */
@Composable
fun EraSurface(modifier: Modifier = Modifier, content: @Composable () -> Unit) {
    val c = Era.colors
    Box(modifier.fillMaxSize().background(c.bg).eraBackdrop(c)) {
        CompositionLocalProvider(LocalContentColor provides c.fg) { content() }
    }
}

/** Square line icons in ERA's style (24 × 24). */
object EraIcons {
    private fun icon(name: String, block: androidx.compose.ui.graphics.vector.PathBuilder.() -> Unit, fill: Boolean = false) =
        ImageVector.Builder(name, 24.dp, 24.dp, 24f, 24f).path(
            fill = if (fill) SolidColor(Color.Black) else null, stroke = if (fill) null else SolidColor(Color.Black),
            strokeLineWidth = 2f, strokeLineCap = StrokeCap.Square, strokeLineJoin = StrokeJoin.Miter, pathBuilder = block).build()

    val Home = icon("home", { moveTo(3f, 11f); lineTo(12f, 4f); lineTo(21f, 11f); verticalLineTo(20f); horizontalLineTo(15f); verticalLineTo(14f); horizontalLineTo(9f); verticalLineTo(20f); horizontalLineTo(3f); close() })
    val Ask = icon("ask", { moveTo(10.5f, 3.5f); lineTo(17.5f, 10.5f); lineTo(10.5f, 17.5f); lineTo(3.5f, 10.5f); close(); moveTo(15.5f, 15.5f); lineTo(21f, 21f) })
    val Wallet = icon("wallet", { moveTo(3f, 6f); horizontalLineTo(21f); verticalLineTo(19f); horizontalLineTo(3f); close(); moveTo(3f, 10f); horizontalLineTo(21f); moveTo(15f, 14.5f); horizontalLineTo(18f) })
    val Trees = icon("trees", { moveTo(10f, 2.5f); horizontalLineTo(14f); verticalLineTo(6.5f); horizontalLineTo(10f); close(); moveTo(3f, 17.5f); horizontalLineTo(7f); verticalLineTo(21.5f); horizontalLineTo(3f); close()
        moveTo(17f, 17.5f); horizontalLineTo(21f); verticalLineTo(21.5f); horizontalLineTo(17f); close(); moveTo(12f, 6.5f); verticalLineTo(12f); moveTo(12f, 12f); lineTo(5f, 17.5f); moveTo(12f, 12f); lineTo(19f, 17.5f) })
    val Tasks = icon("tasks", { moveTo(3f, 3f); horizontalLineTo(21f); verticalLineTo(21f); horizontalLineTo(3f); close(); moveTo(7.5f, 12f); lineTo(10.5f, 15f); lineTo(16.5f, 8.5f) })
    val User = icon("user", { moveTo(8f, 3f); horizontalLineTo(16f); verticalLineTo(11f); horizontalLineTo(8f); close(); moveTo(4f, 21f); verticalLineTo(18f); lineTo(7f, 15f); horizontalLineTo(17f); lineTo(20f, 18f); verticalLineTo(21f) })
    val Back = icon("back", { moveTo(20f, 12f); horizontalLineTo(5f); moveTo(11f, 5f); lineTo(4f, 12f); lineTo(11f, 19f) })
    val Scan = icon("scan", { moveTo(3f, 8f); verticalLineTo(3f); horizontalLineTo(8f); moveTo(16f, 3f); horizontalLineTo(21f); verticalLineTo(8f); moveTo(21f, 16f); verticalLineTo(21f); horizontalLineTo(16f)
        moveTo(8f, 21f); horizontalLineTo(3f); verticalLineTo(16f); moveTo(7f, 12f); horizontalLineTo(17f) })
    val Sparkle = icon("sparkle", { moveTo(12f, 0f); curveTo(13f, 8f, 16f, 11f, 24f, 12f); curveTo(16f, 13f, 13f, 16f, 12f, 24f); curveTo(11f, 16f, 8f, 13f, 0f, 12f); curveTo(8f, 11f, 11f, 8f, 12f, 0f); close() }, fill = true)
}

