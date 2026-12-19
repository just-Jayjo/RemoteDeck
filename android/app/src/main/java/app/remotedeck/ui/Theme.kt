package app.remotedeck.ui

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.CutCornerShape
import androidx.compose.material3.*
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Shadow
import androidx.compose.ui.graphics.addOutline
import androidx.compose.ui.graphics.drawscope.drawIntoCanvas
import androidx.compose.ui.graphics.toArgb
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.Font
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontVariation
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import app.remotedeck.R

// ---- Palette: "terminal HUD" spectrum — cyan → blue → violet → rose. Rose means "needs you" / destructive. ----
val Ink = Color(0xFF05080D)          // app background: near-black (user: keep the background dark, decorate text/buttons)
val Panel = Color(0xFF0A1018)        // cards
val PanelHi = Color(0xFF111A26)      // raised / selected
val Line = Color(0xFF1B2A3B)         // hairlines
val Accent = Color(0xFF2CE5F5)       // cyan
val AccentDim = Color(0xFF1A8C98)
val Blue = Color(0xFF4D8DFF)
val Violet = Color(0xFF9D6BFF)
val Rose = Color(0xFFFF4D7E)
val Magenta = Color(0xFFFF3DCB)        // hot-pink neon tube (home tab, power panel)
val Coral = Color(0xFFFF8A5C)         // Claude tab (nods to Claude's own orange)
val Amber = Color(0xFFFFB238)         // 傳輸 tab (last): continues the bottom bar sweep after Coral
val Lime = Color(0xFFB6F36B)
val Signal = Rose                     // pending questions, alerts
/** Main gradient for primary actions and accents. */
val Spectrum = listOf(Accent, Violet, Magenta)
/** The hue each neon color fades into, for left-to-right gradients on buttons. */
fun gradPartner(c: Color): Color = when (c) {
    Accent -> Violet; Blue -> Violet; Violet -> Magenta; Magenta -> Violet
    Warn -> Coral; Coral -> Magenta; Lime -> Accent; Rose -> Violet; else -> Violet
}
/** Left-to-right neon gradient for a button's border. */
fun hGrad(c: Color, alpha: Float = 1f) = Brush.horizontalGradient(listOf(c.copy(alpha = alpha), gradPartner(c).copy(alpha = alpha)))
/** Each agent backend has its own hue so the two chat tabs are told apart at a glance. */
fun agentColor(backend: String): Color = when (backend) { "claude" -> Coral; "codex" -> Magenta; else -> Violet }
val Warn = Color(0xFFFFC53D)
val Danger = Color(0xFFFF5A6A)
val Text1 = Color(0xFFE4F1F6)
val Muted = Color(0xFF7D93A3)
val CodeBg = Color(0xFF030508)

// ---- Type: Chakra Petch for headings (Latin; CJK falls back to system), JetBrains Mono for numbers/code ----
val Display = FontFamily(Font(R.font.chakra_petch_semibold, FontWeight.SemiBold))
@OptIn(androidx.compose.ui.text.ExperimentalTextApi::class)
val Mono = FontFamily(
    Font(R.font.jetbrains_mono, FontWeight.Normal, variationSettings = FontVariation.Settings(FontVariation.weight(400))),
    Font(R.font.jetbrains_mono, FontWeight.Medium, variationSettings = FontVariation.Settings(FontVariation.weight(550))),
)

/** Chamfered corners: the shape language of the whole app (no round pills). */
fun chamfer(size: Int = 10) = CutCornerShape(topStart = size.dp, bottomEnd = size.dp)
val ChamferS = chamfer(6)
val ChamferM = chamfer(10)
val ChamferL = chamfer(16)
val DotShape = CutCornerShape(2.dp)
/** Buttons: near-square boxes (no cut corners) with a second, fainter frame around them. Panels keep the chamfer. */
val BtnShape = androidx.compose.foundation.shape.RoundedCornerShape(2.dp)

/** The outer frame of a button: a thin line 4 dp outside the border, in the button's color, faint. */
fun Modifier.doubleFrame(color: Color, gap: Dp = 4.dp, alpha: Float = 0.45f): Modifier = this.drawBehind {
    val g = gap.toPx(); val w = 1.dp.toPx()
    drawRect(color.copy(alpha = alpha), topLeft = Offset(-g, -g),
        size = androidx.compose.ui.geometry.Size(size.width + 2 * g, size.height + 2 * g),
        style = androidx.compose.ui.graphics.drawscope.Stroke(w))
}

private val scheme = darkColorScheme(
    primary = Accent, onPrimary = Ink,
    secondary = Violet, onSecondary = Ink,
    secondaryContainer = PanelHi, onSecondaryContainer = Accent,
    tertiary = Rose,
    background = Ink, onBackground = Text1,
    surface = Panel, onSurface = Text1,
    surfaceVariant = PanelHi, onSurfaceVariant = Muted,
    surfaceContainer = Panel, surfaceContainerLow = Panel, surfaceContainerHigh = PanelHi, surfaceContainerHighest = PanelHi,
    outline = Line, outlineVariant = Line,
    error = Danger,
)

private val base = Typography()
private val typography = Typography(
    headlineMedium = base.headlineMedium.copy(fontFamily = Display, letterSpacing = 0.5.sp),
    headlineSmall = base.headlineSmall.copy(fontFamily = Display, letterSpacing = 0.5.sp),
    titleLarge = base.titleLarge.copy(fontFamily = Display, fontWeight = FontWeight.SemiBold, letterSpacing = 0.4.sp),
    titleMedium = base.titleMedium.copy(fontWeight = FontWeight.Medium),
    labelMedium = base.labelMedium.copy(fontFamily = Mono, letterSpacing = 0.6.sp),
    labelSmall = base.labelSmall.copy(fontFamily = Mono, letterSpacing = 0.6.sp),
)

private val shapes = Shapes(
    extraSmall = ChamferS, small = ChamferS, medium = ChamferM, large = ChamferL, extraLarge = ChamferL,
)

@Composable
fun DeckTheme(content: @Composable () -> Unit) =
    MaterialTheme(colorScheme = scheme, typography = typography, shapes = shapes, content = content)

// ---- Shared building blocks ----

/** Mono readout for numbers and measurements. */
val Readout = TextStyle(fontFamily = Mono, fontWeight = FontWeight.Medium, fontSize = 14.sp, letterSpacing = 0.3.sp)

/** Section heading: colored tick + title, with an optional mono index tag ("01") on the right. */
@Composable
fun SectionTitle(text: String, modifier: Modifier = Modifier, color: Color = Accent, index: String? = null, trailing: @Composable (() -> Unit)? = null) {
    Row(modifier, verticalAlignment = Alignment.CenterVertically) {
        Box(Modifier.size(width = 3.dp, height = 16.dp).neonGlow(color, androidx.compose.ui.graphics.RectangleShape, radius = 6.dp).background(color))
        Spacer(Modifier.width(8.dp))
        Text(text, style = MaterialTheme.typography.titleMedium.copy(shadow = neonShadow(color, 16f)), color = Text1, modifier = Modifier.weight(1f))
        trailing?.invoke()
        if (index != null) Text("// $index", style = MaterialTheme.typography.labelSmall, color = color.copy(alpha = 0.7f))
    }
}

/**
 * A HUD panel: dark glassy fill (the backdrop grid shows faintly through), a border that fades from the
 * panel's accent color into a hairline, and a small corner bracket at the top-right.
 */
@Composable
fun Panel(modifier: Modifier = Modifier, highlight: Boolean = false, accent: Color = Accent, content: @Composable ColumnScope.() -> Unit) {
    val c = if (highlight) Signal else accent
    Column(
        modifier.fillMaxWidth()
            .neonGlow(c, ChamferL, radius = 14.dp, alpha = if (highlight) 0.6f else 0.22f)
            .background(Brush.verticalGradient(listOf(PanelHi.copy(alpha = 0.92f), Panel.copy(alpha = 0.88f))), ChamferL)
            .border(BorderStroke(1.dp, Brush.linearGradient(listOf(c.copy(alpha = if (highlight) 0.9f else 0.55f), Line, Line))), ChamferL)
            .drawBehind {
                val k = 12.dp.toPx(); val inset = 6.dp.toPx(); val w = 1.5.dp.toPx()
                val x = size.width - inset; val y = inset
                drawLine(c.copy(alpha = 0.8f), Offset(x - k, y), Offset(x, y), w)
                drawLine(c.copy(alpha = 0.8f), Offset(x, y), Offset(x, y + k), w)
            }
            .padding(16.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp),
        content = content,
    )
}

/** Screen backdrop: faint 28 dp grid plus two soft color glows (cyan top-left, violet bottom-right). */
fun Modifier.deckBackdrop(top: Color = Accent, bottom: Color = Magenta): Modifier = this.drawBehind {
    drawRect(Ink)
    drawRect(Brush.radialGradient(listOf(top.copy(alpha = 0.07f), Color.Transparent), center = Offset(0f, 0f), radius = size.maxDimension * 0.75f))
    drawRect(Brush.radialGradient(listOf(bottom.copy(alpha = 0.06f), Color.Transparent), center = Offset(size.width, size.height), radius = size.maxDimension * 0.75f))
    // No white scanlines: user asked for every white decorative line to go (v0.8.2).
    val step = 28.dp.toPx(); val grid = Line.copy(alpha = 0.22f)
    var x = 0f; while (x < size.width) { drawLine(grid, Offset(x, 0f), Offset(x, size.height), 1f); x += step }
    var y = 0f; while (y < size.height) { drawLine(grid, Offset(0f, y), Offset(size.width, y), 1f); y += step }
}

/** Big heading painted with a color gradient. */
@Composable
fun GradientTitle(text: String, colors: List<Color> = listOf(Accent, Violet, Magenta), modifier: Modifier = Modifier, size: Int = 26) {
    Text(text, modifier = modifier, maxLines = 1, softWrap = false, overflow = androidx.compose.ui.text.style.TextOverflow.Ellipsis, style = TextStyle(fontFamily = Display, fontWeight = FontWeight.SemiBold, fontSize = size.sp, letterSpacing = 0.5.sp, brush = Brush.linearGradient(colors), shadow = neonShadow(colors.first(), 22f)))
}

@Composable
fun Glyph(id: Int, tint: Color = LocalContentColorOr(), size: Int = 20) {
    Icon(painterResource(id), contentDescription = null, tint = tint, modifier = Modifier.size(size.dp))
}

@Composable
private fun LocalContentColorOr(): Color = LocalContentColor.current

/**
 * Neon glow: strokes the shape's outline with a blurred shadow of the same color, like a lit tube.
 * Drawn behind the content, so put it before background/border in the modifier chain.
 */
fun Modifier.neonGlow(color: Color, shape: androidx.compose.ui.graphics.Shape = ChamferM, radius: Dp = 10.dp, alpha: Float = 0.75f): Modifier = this.drawBehind {
    val outline = shape.createOutline(size, layoutDirection, this)
    val path = androidx.compose.ui.graphics.Path().apply { addOutline(outline) }
    drawIntoCanvas { canvas ->
        val paint = androidx.compose.ui.graphics.Paint()
        paint.asFrameworkPaint().apply {
            isAntiAlias = true
            style = android.graphics.Paint.Style.STROKE
            strokeWidth = 1.5.dp.toPx()
            this.color = color.copy(alpha = alpha).toArgb()
            setShadowLayer(radius.toPx(), 0f, 0f, color.copy(alpha = alpha).toArgb())
        }
        canvas.drawPath(path, paint)
    }
}

/** Soft glow for neon text. */
/**
 * Neon decoration for buttons: two short bright ticks on the square corners (top-right, bottom-left), sitting
 * 3 dp outside the border like HUD brackets. The chamfered corners stay clean.
 */
fun Modifier.cornerTicks(color: Color, len: Dp = 7.dp): Modifier = this.drawBehind {
    val k = len.toPx(); val o = 3.dp.toPx(); val w = 1.5.dp.toPx()
    val r = size.width + o; val b = size.height + o
    drawLine(color, Offset(r - k, -o), Offset(r, -o), w); drawLine(color, Offset(r, -o), Offset(r, -o + k), w)
    drawLine(color, Offset(-o, b - k), Offset(-o, b), w); drawLine(color, Offset(-o, b), Offset(-o + k, b), w)
}

fun neonShadow(color: Color, blur: Float = 18f) = Shadow(color = color.copy(alpha = 0.85f), offset = Offset.Zero, blurRadius = blur)

/**
 * Primary action: an outlined neon box (no fill) — thin lit border, faint tint inside, glowing label.
 * `colors.first()` is the tube color; a second color, if given, tints the border into a gradient.
 */
@Composable
fun PrimaryButton(
    text: String, onClick: () -> Unit, modifier: Modifier = Modifier, enabled: Boolean = true, icon: Int? = null,
    colors: List<Color> = listOf(Accent, Violet),
    /** Square box + outer frame, for standalone buttons in a header. Default: slanted single-border button. */
    framed: Boolean = false,
    /** Smaller version for crowded header rows (e.g. 新對話 next to the list title; user found the full size too big). */
    compact: Boolean = false,
) {
    val c = colors.first()
    val borderBrush = if (colors.size > 1) Brush.horizontalGradient(colors) else hGrad(c)
    OutlinedButton(
        onClick = onClick, enabled = enabled, shape = if (framed) BtnShape else ChamferM,
        modifier = modifier.then(if (framed) Modifier.padding(4.dp) else Modifier).heightIn(min = if (compact) 34.dp else 44.dp)
            .then(if (enabled) (if (framed) Modifier.doubleFrame(c) else Modifier).neonGlow(c, if (framed) BtnShape else ChamferM)
                .background(Brush.horizontalGradient(listOf(c.copy(alpha = 0.16f), (colors.getOrNull(1) ?: gradPartner(c)).copy(alpha = 0.05f))), if (framed) BtnShape else ChamferM) else Modifier),
        border = if (enabled) BorderStroke(1.5.dp, borderBrush) else BorderStroke(1.dp, Line),
        colors = ButtonDefaults.outlinedButtonColors(containerColor = Color.Transparent, contentColor = c, disabledContentColor = Muted),
        contentPadding = if (compact) PaddingValues(horizontal = 10.dp, vertical = 0.dp) else PaddingValues(horizontal = 16.dp),
    ) {
        if (icon != null) { Glyph(icon, size = if (compact) 15 else 18); Spacer(Modifier.width(if (compact) 5.dp else 8.dp)) }
        Text(text, fontWeight = FontWeight.SemiBold, style = (if (compact) MaterialTheme.typography.labelLarge else LocalTextStyle.current).copy(shadow = if (enabled) neonShadow(c, 12f) else null))
    }
}

/** Secondary action: outlined hairline. */
@Composable
fun GhostButton(text: String, onClick: () -> Unit, modifier: Modifier = Modifier, enabled: Boolean = true, icon: Int? = null, color: Color = Accent) {
    OutlinedButton(
        onClick = onClick, enabled = enabled, modifier = modifier.heightIn(min = 44.dp), shape = ChamferM,
        border = BorderStroke(1.dp, if (enabled) color.copy(alpha = 0.6f) else Line),
        colors = ButtonDefaults.outlinedButtonColors(contentColor = color, containerColor = color.copy(alpha = 0.08f)),
        contentPadding = PaddingValues(horizontal = 14.dp),
    ) {
        if (icon != null) { Glyph(icon, size = 18); Spacer(Modifier.width(8.dp)) }
        Text(text)
    }
}
