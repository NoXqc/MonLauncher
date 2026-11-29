package mon.launcher.core

import kotlin.math.ceil
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt

data class PixelSize(val width: Int, val height: Int)

/**
 * The smallest size, keeping the aspect ratio, that still covers [target] on both sides.
 * For pictures cropped to fill a tile. Never larger than [source], so small pictures aren't enlarged.
 */
fun coverSize(source: PixelSize, target: PixelSize): PixelSize {
    val scale = max(target.width.toDouble() / source.width, target.height.toDouble() / source.height)
    if (scale >= 1.0) return source
    // Rounded up, so cropping never leaves a gap at the edge.
    return PixelSize(
        ceilTolerant(source.width * scale).coerceIn(1, source.width),
        ceilTolerant(source.height * scale).coerceIn(1, source.height),
    )
}

/** Rounds up, but treats 318.00000000000006 as 318. */
private fun ceilTolerant(value: Double) = ceil(value - 1e-6).toInt()

/**
 * The largest size, keeping the aspect ratio, that fits inside [target].
 * For pictures shown whole inside a tile. Never larger than [source].
 */
fun fitSize(source: PixelSize, target: PixelSize): PixelSize {
    val scale = min(target.width.toDouble() / source.width, target.height.toDouble() / source.height)
    if (scale >= 1.0) return source
    return PixelSize(
        (source.width * scale).roundToInt().coerceIn(1, source.width),
        (source.height * scale).roundToInt().coerceIn(1, source.height),
    )
}
