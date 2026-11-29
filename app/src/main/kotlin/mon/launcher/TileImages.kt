package mon.launcher

import android.util.LruCache
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.asAndroidBitmap
import androidx.compose.ui.graphics.asImageBitmap
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import mon.launcher.core.Logo
import mon.launcher.core.PixelSize
import mon.launcher.core.Tile
import kotlin.math.ceil

/** [fill] images (banners) cover the whole tile. Others get padding. */
class TileArt(val image: ImageBitmap, val fill: Boolean)

/**
 * The pixel sizes tile art is reduced to before it's cached: what the grid tile (the larger tile)
 * shows when focused, at this screen's density.
 */
class TileArtSizes(density: Float) {
    private val width = GRID_TILE.width.value * density * (1 + FOCUS_GROWTH)
    private val height = GRID_TILE.height.value * density * (1 + FOCUS_GROWTH)

    /** Banners, cropped to fill the tile. */
    val fill = PixelSize(ceil(width).toInt(), ceil(height).toInt())

    /** Logos, shown whole inside the tile's padding. */
    val onCard = PixelSize(ceil(width * (1 - 2 * ART_PAD_X)).toInt(), ceil(height * (1 - 2 * ART_PAD_Y)).toInt())
}

/**
 * With an icon pack: pack image, else icon foreground, else TV banner, else full icon.
 * Without a pack: TV banner, else full icon.
 */
class TileImages(private val apps: AppSource, private val iconPacks: IconPacks, private val sizes: TileArtSizes) {
    /** Limited by memory, not count: banners and logos differ a lot in size. */
    private val cache = object : LruCache<String, TileArt>(CACHE_KB) {
        override fun sizeOf(key: String, value: TileArt) = value.image.asAndroidBitmap().allocationByteCount / 1024
    }

    var pack: String? = null
        set(value) {
            if (value != field) cache.evictAll()
            field = value
        }

    /** Lets tiles draw on their first frame. */
    fun peek(tile: Tile): TileArt? = cache.get(key(tile))

    /** Call early, so opening the grid doesn't wait on disk reads. */
    suspend fun preload(tiles: List<Tile>) = tiles.forEach { get(it) }

    suspend fun get(tile: Tile): TileArt? {
        val key = key(tile)
        cache.get(key)?.let { return it }
        val art = withContext(Dispatchers.IO) {
            runCatching {
                val logo = (tile.logo as? Logo.Asset)?.let { asset -> pack?.let { iconPacks.load(it, asset.name, sizes.onCard) } }
                fun onCard(bitmap: android.graphics.Bitmap?) = bitmap?.let { TileArt(it.asImageBitmap(), fill = false) }
                fun banner() = apps.banner(tile.packageName, sizes.fill)?.let { TileArt(it.asImageBitmap(), fill = true) }
                if (pack != null) {
                    onCard(logo) ?: onCard(apps.iconArtwork(tile.packageName, sizes.onCard, transparentOnly = true)) ?: banner()
                        ?: onCard(apps.iconArtwork(tile.packageName, sizes.onCard))
                } else {
                    banner() ?: onCard(apps.iconArtwork(tile.packageName, sizes.onCard))
                }
            }.onFailure { logProblem("Couldn't load tile picture for ${tile.packageName}", it) }.getOrNull()
        } ?: return null
        return art.also { it.image.prepareToDraw(); cache.put(key, it) }
    }

    private fun key(tile: Tile) = "$pack|${tile.packageName}|${tile.logo}"

    private companion object {
        /** About 16 MB. At tile size a banner is about 240 KB, so this holds 60+ apps. */
        const val CACHE_KB = 16 * 1024
    }
}
