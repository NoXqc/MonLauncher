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

/**
 * How to decode a picture straight into a [target]-shaped image: scale it to [scaled] (never up, and
 * never past [maxPixels]), then keep the centered [crop] of that, which has the target's aspect ratio.
 * Decoders can do both while decoding, so the full-size picture is never in memory.
 * The crop can come out smaller than [target] (small or extreme pictures); the caller scales it up.
 */
data class DecodePlan(val scaled: PixelSize, val cropLeft: Int, val cropTop: Int, val crop: PixelSize)

fun decodePlan(source: PixelSize, target: PixelSize, maxPixels: Long): DecodePlan {
    var scale = max(target.width.toDouble() / source.width, target.height.toDouble() / source.height).coerceAtMost(1.0)
    val pixels = source.width.toDouble() * source.height * scale * scale
    if (pixels > maxPixels) scale *= kotlin.math.sqrt(maxPixels / pixels)
    val scaled = PixelSize(
        (source.width * scale).roundToInt().coerceIn(1, source.width),
        (source.height * scale).roundToInt().coerceIn(1, source.height),
    )
    // The largest centered area with the target's aspect ratio.
    val cropWidth = min(scaled.width.toLong(), scaled.height.toLong() * target.width / target.height).toInt().coerceAtLeast(1)
    val cropHeight = min(scaled.height.toLong(), scaled.width.toLong() * target.height / target.width).toInt().coerceAtLeast(1)
    return DecodePlan(scaled, (scaled.width - cropWidth) / 2, (scaled.height - cropHeight) / 2, PixelSize(cropWidth, cropHeight))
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
