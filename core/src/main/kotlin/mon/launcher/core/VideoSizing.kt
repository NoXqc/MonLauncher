package mon.launcher.core

/**
 * The biggest picture a live wallpaper may have: 4K, 3840 x 2160, either way round.
 *
 * TV boxes decode 4K as their largest everyday size. A video even a few rows past it (an encode at
 * 3840 x 2176 that was meant to be cropped, say) can make the box reset its decoder when the wallpaper
 * starts again, and the TV then blanks for a couple of seconds while it redoes its HDR handshake.
 */
val MAX_WALLPAPER_VIDEO = PixelSize(3840, 2160)

/**
 * The size a video shows at: its coded [width] x [height] less the crop rectangle, when the file has
 * one ([cropRight] and [cropBottom] are inclusive, as Android's MediaFormat gives them).
 */
fun shownVideoSize(
    width: Int,
    height: Int,
    cropLeft: Int? = null,
    cropTop: Int? = null,
    cropRight: Int? = null,
    cropBottom: Int? = null,
): PixelSize {
    val cropW = if (cropLeft != null && cropRight != null) cropRight - cropLeft + 1 else 0
    val cropH = if (cropTop != null && cropBottom != null) cropBottom - cropTop + 1 else 0
    return PixelSize(
        if (cropW in 1..width) cropW else width,
        if (cropH in 1..height) cropH else height,
    )
}

/** True if [size] is bigger than [MAX_WALLPAPER_VIDEO], whether the video is wide or upright. */
fun isTooBigForWallpaper(size: PixelSize): Boolean {
    val long = maxOf(size.width, size.height)
    val short = minOf(size.width, size.height)
    return long > MAX_WALLPAPER_VIDEO.width || short > MAX_WALLPAPER_VIDEO.height
}
