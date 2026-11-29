package mon.launcher

import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.composed
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.draw.drawWithContent
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.RoundRect
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ColorFilter
import androidx.compose.ui.graphics.ColorMatrix
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.drawscope.clipPath
import androidx.compose.ui.graphics.drawscope.drawIntoCanvas
import androidx.compose.ui.graphics.nativeCanvas
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.layout.positionInRoot
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.dp
import kotlin.math.roundToInt

private val NO_WALLPAPER_GLASS = Color(0xFF2A2B31)

private val vivid = ColorFilter.colorMatrix(ColorMatrix().apply { setToSaturation(1.1f) })

/** Reused across draws. See [shadowCard]. */
private val glassClip = Path()

/** Frosted glass: the blurred wallpaper, lined up with the screen behind this element. */
fun Modifier.dockGlass(
    backdrop: ImageBitmap?,
    screen: IntSize,
    corner: Dp,
    rimStrength: Float = 1f,
    tint: Float = 0.18f,
): Modifier = composed {
    var origin by remember { mutableStateOf(Offset.Zero) }
    onGloballyPositioned { origin = it.positionInRoot() }.drawBehind {
        val radius = CornerRadius(corner.toPx().coerceAtMost(size.height / 2))
        glassClip.reset()
        glassClip.addRoundRect(RoundRect(0f, 0f, size.width, size.height, radius))
        clipPath(glassClip) {
            if (backdrop != null && screen != IntSize.Zero) {
                drawImage(
                    backdrop,
                    dstOffset = IntOffset(-origin.x.toInt(), -origin.y.toInt()),
                    dstSize = screen,
                    colorFilter = vivid,
                )
            } else {
                // Opaque base, so content behind the glass doesn't show through.
                drawRect(NO_WALLPAPER_GLASS)
            }
            drawRect(Color.Black.copy(alpha = tint))
            drawRect(Brush.verticalGradient(0f to Color.White.copy(alpha = 0.07f), 0.35f to Color.Transparent))
        }
        val width = 1.dp.toPx()
        drawRoundRect(
            Brush.verticalGradient(0f to Color.White.copy(alpha = 0.22f * rimStrength), 1f to Color.White.copy(alpha = 0.10f * rimStrength)),
            topLeft = Offset(width / 2, width / 2),
            size = size.copy(width = size.width - width, height = size.height - width),
            cornerRadius = CornerRadius(radius.x - width / 2),
            style = Stroke(width),
        )
    }
}

// Slightly translucent so the dock shows through the tiles.
private val graphiteTop = Color(0xFF5C5C63).copy(alpha = 0.38f)
private val graphiteBottom = Color(0xFF3E3E44).copy(alpha = 0.38f)

/** [lit] goes from 0 (not focused) to 1 (focused). */
fun Modifier.tileSurface(lit: Float, corner: Dp, rimBright: Float = 0.32f): Modifier = drawWithContent {
    val radius = CornerRadius(corner.toPx())
    // The resting and focused shadows, crossfaded. Each is rendered once, see [shadowOutside].
    if (lit < 1f) shadowOutside(radius, blur = 10.dp.toPx(), dropY = 3.dp.toPx(), alpha = 0.32f * (1f - lit))
    if (lit > 0f) shadowOutside(radius, blur = 24.dp.toPx(), dropY = 10.dp.toPx(), alpha = 0.50f * lit)
    drawRoundRect(Brush.verticalGradient(0f to graphiteTop, 1f to graphiteBottom), cornerRadius = radius)
    drawContent()
    if (lit > 0f) {
        drawRoundRect(
            Brush.verticalGradient(0f to Color.White.copy(alpha = 0.07f * lit), 0.45f to Color.Transparent),
            cornerRadius = radius,
        )
        rim(radius, bright = rimBright * lit, dim = 0.10f * lit, width = 1.dp.toPx())
    }
}

// Shared so nothing is allocated per frame. Safe because drawing only runs on the main thread.
private val shadowDrawPaint = android.graphics.Paint(android.graphics.Paint.FILTER_BITMAP_FLAG)

/**
 * Pre-rendered shadows. A blur computed while drawing runs on the CPU, and focus animations used to
 * redo it on every frame for every tile. Few sizes exist (dock tile, grid tile, panel rows, button),
 * so a small cache covers them: a grid tile's focused shadow is about 140 KB (one byte per pixel).
 */
private val shadowMasks = object : android.util.LruCache<ShadowKey, ShadowMask>(2 * 1024 * 1024) {
    override fun sizeOf(key: ShadowKey, value: ShadowMask) = value.bitmap.allocationByteCount
}

private data class ShadowKey(val width: Int, val height: Int, val radius: Int, val blur: Int, val dropY: Int)

/** An alpha-only image of the shadow, with the card's own area cut out. [margin] pixels on each side. */
private class ShadowMask(val bitmap: android.graphics.Bitmap, val margin: Int)

private fun renderShadow(key: ShadowKey): ShadowMask {
    val margin = key.blur * 2 + key.dropY
    val bitmap = android.graphics.Bitmap.createBitmap(
        key.width + margin * 2,
        key.height + margin * 2,
        android.graphics.Bitmap.Config.ALPHA_8,
    )
    val canvas = android.graphics.Canvas(bitmap)
    val m = margin.toFloat()
    val r = key.radius.toFloat()
    val paint = android.graphics.Paint(android.graphics.Paint.ANTI_ALIAS_FLAG)
    // BlurMaskFilter rejects a radius of 0.
    paint.maskFilter = android.graphics.BlurMaskFilter(key.blur.coerceAtLeast(1).toFloat(), android.graphics.BlurMaskFilter.Blur.NORMAL)
    canvas.drawRoundRect(m, m + key.dropY, m + key.width, m + key.height + key.dropY, r, r, paint)
    // Cut the card out, so the shadow doesn't show through translucent tiles.
    val clear = android.graphics.Paint(android.graphics.Paint.ANTI_ALIAS_FLAG).apply {
        xfermode = android.graphics.PorterDuffXfermode(android.graphics.PorterDuff.Mode.CLEAR)
    }
    canvas.drawRoundRect(m, m, m + key.width, m + key.height, r, r, clear)
    bitmap.prepareToDraw()
    return ShadowMask(bitmap, margin)
}

/** A soft black shadow below the card, only outside it. Drawn from a cached image. */
private fun DrawScope.shadowOutside(radius: CornerRadius, blur: Float, dropY: Float, alpha: Float) {
    if (alpha <= 0f) return
    val key = ShadowKey(
        size.width.roundToInt(),
        size.height.roundToInt(),
        radius.x.roundToInt(),
        blur.roundToInt(),
        dropY.roundToInt(),
    )
    if (key.width <= 0 || key.height <= 0) return
    val mask = shadowMasks.get(key) ?: renderShadow(key).also { shadowMasks.put(key, it) }
    // An ALPHA_8 image is drawn in the paint's color: black at the given alpha.
    shadowDrawPaint.alpha = (alpha * 255).roundToInt().coerceIn(0, 255)
    drawIntoCanvas {
        it.nativeCanvas.drawBitmap(mask.bitmap, -mask.margin.toFloat(), -mask.margin.toFloat(), shadowDrawPaint)
    }
}

/** Only drawn when focused, e.g. panel rows. */
fun Modifier.focusSurface(lit: Float, corner: Dp): Modifier = drawWithContent {
    if (lit > 0f) {
        val radius = CornerRadius(corner.toPx())
        // Fades in at full size, so it's rendered once. See [shadowOutside].
        shadowOutside(radius, blur = 12.dp.toPx(), dropY = 5.dp.toPx(), alpha = 0.38f * lit)
        drawRoundRect(
            Brush.verticalGradient(0f to graphiteTop.copy(alpha = 0.75f * lit), 1f to graphiteBottom.copy(alpha = 0.75f * lit)),
            cornerRadius = radius,
        )
        drawContent()
        drawRoundRect(
            Brush.verticalGradient(0f to Color.White.copy(alpha = 0.08f * lit), 0.45f to Color.Transparent),
            cornerRadius = radius,
        )
        rim(radius, bright = 0.32f * lit, dim = 0.10f * lit, width = 1.dp.toPx())
    } else {
        drawContent()
    }
}

fun Modifier.buttonGlass(backdrop: ImageBitmap?, screen: IntSize, lit: Float, corner: Dp): Modifier =
    drawWithContent {
        val radius = CornerRadius(corner.toPx())
        if (lit > 0f) {
            shadowOutside(radius, blur = 14.dp.toPx(), dropY = 7.dp.toPx(), alpha = 0.45f * lit)
        }
        drawContent()
        if (lit > 0f) {
            drawRoundRect(Color.White.copy(alpha = 0.10f * lit), cornerRadius = radius)
            rim(radius, bright = 0.32f * lit, dim = 0.10f * lit, width = 1.dp.toPx())
        }
    }.dockGlass(backdrop, screen, corner, rimStrength = 1.6f) // brighter rim: it sits alone on the wallpaper

/** Rim highlight, brightest at the top-left. */
private fun DrawScope.rim(radius: CornerRadius, bright: Float, dim: Float, width: Float) {
    val inset = width / 2
    drawRoundRect(
        brush = Brush.linearGradient(
            0f to Color.White.copy(alpha = bright),
            0.5f to Color.White.copy(alpha = dim),
            1f to Color.White.copy(alpha = (bright + dim) / 2.5f),
            start = Offset.Zero,
            end = Offset(size.width, size.height),
        ),
        topLeft = Offset(inset, inset),
        size = size.copy(width = size.width - width, height = size.height - width),
        cornerRadius = CornerRadius(radius.x - inset, radius.y - inset),
        style = Stroke(width),
    )
}
