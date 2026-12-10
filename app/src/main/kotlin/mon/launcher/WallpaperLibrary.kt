package mon.launcher

import android.content.ContentValues
import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.media.MediaExtractor
import android.media.MediaFormat
import android.os.Build
import android.os.Environment
import android.provider.MediaStore
import android.util.LruCache
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.asAndroidBitmap
import androidx.compose.ui.graphics.asImageBitmap
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.withContext
import mon.launcher.core.MAX_WALLPAPER_VIDEO
import mon.launcher.core.PixelSize
import mon.launcher.core.isTooBigForWallpaper
import mon.launcher.core.shownVideoSize
import java.io.File
import java.io.InputStream

/** The permission that lets the launcher read images in Download. It was renamed in Android 13. */
val photoPermission: String =
    if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) android.Manifest.permission.READ_MEDIA_IMAGES
    else android.Manifest.permission.READ_EXTERNAL_STORAGE

/**
 * What the launcher asks for to list wallpapers in Download. Android 13 split photos and videos into two
 * permissions; before that [photoPermission] covers both.
 */
val mediaPermissions: Array<String> =
    if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
        arrayOf(android.Manifest.permission.READ_MEDIA_IMAGES, android.Manifest.permission.READ_MEDIA_VIDEO)
    } else {
        arrayOf(photoPermission)
    }

private val VIDEO_EXTENSIONS = setOf("mp4", "webm", "mkv")

/** A live wallpaper: a video that loops behind the home screen. Decided by the file name, like photos. */
fun isVideoWallpaper(file: File): Boolean = file.extension.lowercase() in VIDEO_EXTENSIONS

/**
 * Wallpapers live in app storage, so deleting needs no extra permission.
 * Uninstalling the launcher removes them.
 */
class WallpaperLibrary(private val context: Context) {
    val folder = File(context.filesDir, "wallpapers")
    // Deprecated, but reading files directly with the photo permission needs the real path.
    // A hardcoded /sdcard/Download is wrong on some devices.
    @Suppress("DEPRECATION")
    private val downloads = Environment.getExternalStoragePublicDirectory(Environment.DIRECTORY_DOWNLOADS)
    private val prefs = context.getSharedPreferences("wallpapers", Context.MODE_PRIVATE)
    private val thumbDir = File(context.cacheDir, "wallpaper-thumbs")
    /** Limited by memory, not count. A 480-wide thumbnail is about 0.5 MB, so this holds about 24. */
    private val thumbs = object : LruCache<String, ImageBitmap>(12 * 1024) {
        override fun sizeOf(key: String, value: ImageBitmap) = value.asAndroidBitmap().allocationByteCount / 1024
    }

    /** Only runs once, so a deleted default doesn't come back. */
    fun seedDefault() {
        if (prefs.getBoolean(SEEDED, false)) return
        if (list().isEmpty()) {
            runCatching {
                folder.mkdirs()
                context.resources.openRawResource(R.raw.default_wallpaper).use { input ->
                    File(folder, DEFAULT_NAME).outputStream().use { input.copyTo(it) }
                }
            }.onFailure { logProblem("Couldn't add the default wallpaper", it) }
        }
        prefs.edit().putBoolean(SEEDED, true).apply()
    }

    /** Newest first. */
    fun list(): List<File> = images(folder, depth = 1).sortedByDescending { it.lastModified() }

    /** Skips images already in the library (same name and size). */
    fun inDownloads(): List<File> {
        val have = list().map { it.name to it.length() }.toSet()
        return images(downloads, depth = 3)
            .filter { (it.name to it.length()) !in have }
            .sortedByDescending { it.lastModified() }
    }

    fun import(file: File): File = file.inputStream().use { save(file.name, it) }

    /**
     * Throws and keeps nothing if [data] is over the size limit (bigger for videos), isn't a readable
     * image or video, or ends before [expectedBytes] (an upload that was cut off).
     */
    fun save(name: String, data: InputStream, expectedBytes: Long? = null): File {
        folder.mkdirs()
        val target = uniqueName(safeName(name))
        val video = isVideoWallpaper(target)
        val limitBytes = if (video) MAX_VIDEO_BYTES else MAX_BYTES
        try {
            target.outputStream().use { out ->
                val buffer = ByteArray(64 * 1024)
                var total = 0L
                while (true) {
                    val n = data.read(buffer)
                    if (n < 0) break
                    total += n
                    if (total > limitBytes) {
                        throw IllegalArgumentException("${if (video) "Video" else "Image"} is larger than ${limitBytes / 1_000_000} MB")
                    }
                    out.write(buffer, 0, n)
                }
                if (expectedBytes != null && total != expectedBytes) throw IllegalArgumentException("The upload was cut off")
            }
            if (if (video) !isVideo(target) else !isImage(target)) {
                throw IllegalArgumentException(if (video) "Not a video the TV can play" else "Not an image the TV can read")
            }
            if (video) {
                val size = videoSize(target)
                if (size != null && isTooBigForWallpaper(size)) {
                    throw IllegalArgumentException(
                        "This video is ${size.width} x ${size.height}. Make it ${MAX_WALLPAPER_VIDEO.width} x " +
                            "${MAX_WALLPAPER_VIDEO.height} or smaller: bigger videos can make the TV go black for a few seconds " +
                            "when you come back to Home.",
                    )
                }
            }
            return target
        } catch (e: Exception) {
            target.delete()
            throw e
        }
    }

    enum class Export { Saved, AlreadyThere, Failed }

    /** A copy in Download survives uninstalling the launcher. */
    fun exportToDownloads(file: File): Export {
        if (File(downloads, file.name).let { it.exists() && it.length() == file.length() }) return Export.AlreadyThere
        return if (copyToDownloads(file)) Export.Saved else Export.Failed
    }

    private fun copyToDownloads(file: File): Boolean = runCatching {
        val resolver = context.contentResolver
        val values = ContentValues().apply {
            put(MediaStore.Downloads.DISPLAY_NAME, file.name)
            put(MediaStore.Downloads.MIME_TYPE, mimeType(file))
            put(MediaStore.Downloads.IS_PENDING, 1)
        }
        val uri = resolver.insert(MediaStore.Downloads.EXTERNAL_CONTENT_URI, values) ?: return@runCatching false
        try {
            resolver.openOutputStream(uri)?.use { out -> file.inputStream().use { it.copyTo(out) } }
                ?: error("couldn't open $uri")
            resolver.update(uri, ContentValues().apply { put(MediaStore.Downloads.IS_PENDING, 0) }, null, null)
            true
        } catch (e: Exception) {
            resolver.delete(uri, null, null)
            throw e
        }
    }.onFailure { logProblem("Couldn't save ${file.name} to Download", it) }.getOrDefault(false)

    private fun mimeType(file: File) = when (file.extension.lowercase()) {
        "png" -> "image/png"
        "webp" -> "image/webp"
        "mp4" -> "video/mp4"
        "webm" -> "video/webm"
        "mkv" -> "video/x-matroska"
        else -> "image/jpeg"
    }

    /** Only deletes files in the library folder. Returns true if the file is gone. */
    fun delete(file: File): Boolean = file.parentFile == folder && (file.delete() || !file.exists())

    /** Drops the in-memory thumbnails. They come back quickly from the disk cache. */
    fun clearThumbnails() = thumbs.evictAll()

    /** Cached on disk and in memory. */
    suspend fun thumbnail(file: File): ImageBitmap? = try {
        loadThumbnail(file)
    } catch (e: CancellationException) {
        throw e
    } catch (e: Throwable) {
        logProblem("Couldn't make a thumbnail for ${file.name}", e)
        null
    }

    private suspend fun loadThumbnail(file: File): ImageBitmap? {
        val key = wallpaperVersion(file)
        thumbs.get(key)?.let { return it }
        return withContext(THUMBNAIL_DECODER) {
            // "#2": made with ImageDecoder, so phone photos are upright. Older thumbnails are made again.
            val cached = File(thumbDir, Integer.toHexString("$key#2".hashCode()) + ".jpg")
            val bitmap = (if (cached.exists()) BitmapFactory.decodeFile(cached.path) else null)
                ?: decodeSmall(file)?.also { small ->
                    runCatching {
                        thumbDir.mkdirs()
                        cached.outputStream().use { small.compress(Bitmap.CompressFormat.JPEG, 88, it) }
                    }
                }
            bitmap?.drawOnly()?.asImageBitmap()?.also { it.prepareToDraw(); thumbs.put(key, it) }
        }
    }

    /** Thumbnails are shown at 16:9, so they're decoded straight to that shape: nothing visible is lost. */
    private fun decodeSmall(file: File): Bitmap? {
        val target = PixelSize(THUMB_WIDTH, THUMB_WIDTH * 9 / 16)
        return if (isVideoWallpaper(file)) videoStill(file, target) else decodeScreenSized(file, target, MAX_DECODE_PIXELS)
    }

    private fun images(dir: File, depth: Int): List<File> {
        if (depth <= 0) return emptyList()
        return dir.listFiles().orEmpty().flatMap {
            when {
                it.isDirectory && !it.name.startsWith(".") -> images(it, depth - 1)
                it.isFile && it.extension.lowercase() in EXTENSIONS -> listOf(it)
                else -> emptyList()
            }
        }
    }

    private fun isImage(file: File): Boolean {
        val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
        BitmapFactory.decodeFile(file.path, bounds)
        return bounds.outWidth > 0 && bounds.outHeight > 0
    }

    /** Has a picture Android can decode a frame from. Says nothing about smooth playback. */
    private fun isVideo(file: File): Boolean = videoStill(file, PixelSize(64, 36)) != null

    /** The size the video track shows at (crop applied), or null if the file doesn't say. */
    private fun videoSize(file: File): PixelSize? {
        val extractor = MediaExtractor()
        return try {
            extractor.setDataSource(file.path)
            (0 until extractor.trackCount).asSequence()
                .map { extractor.getTrackFormat(it) }
                .firstOrNull { it.getString(MediaFormat.KEY_MIME)?.startsWith("video/") == true }
                ?.let { format ->
                    fun int(key: String) = if (format.containsKey(key)) format.getInteger(key) else null
                    val width = int(MediaFormat.KEY_WIDTH) ?: return@let null
                    val height = int(MediaFormat.KEY_HEIGHT) ?: return@let null
                    shownVideoSize(width, height, int("crop-left"), int("crop-top"), int("crop-right"), int("crop-bottom"))
                }
        } catch (e: Exception) {
            logProblem("Couldn't read the size of ${file.name}", e)
            null
        } finally {
            extractor.release()
        }
    }

    private fun safeName(name: String): String {
        val base = name.substringAfterLast('/').substringAfterLast('\\')
            .replace(Regex("[^A-Za-z0-9._ -]"), "_").trim().trimStart('.')
        val ext = base.substringAfterLast('.', "").lowercase()
        return when {
            base.isEmpty() -> "wallpaper.jpg"
            ext in EXTENSIONS -> base
            else -> "$base.jpg"
        }
    }

    private fun uniqueName(name: String): File {
        var file = File(folder, name)
        var n = 2
        while (file.exists()) {
            file = File(folder, "${name.substringBeforeLast('.')}-$n.${name.substringAfterLast('.')}")
            n++
        }
        return file
    }

    private companion object {
        /**
         * Thumbnails decode two at a time. Plain IO allows 64 at once, so opening the wallpaper page
         * with many photos decoded every visible one together: a burst of CPU and memory.
         */
        @OptIn(ExperimentalCoroutinesApi::class)
        val THUMBNAIL_DECODER = Dispatchers.IO.limitedParallelism(2)
        val EXTENSIONS = setOf("jpg", "jpeg", "png", "webp") + VIDEO_EXTENSIONS
        const val THUMB_WIDTH = 480
        const val MAX_BYTES = 60_000_000L
        /** About 4 minutes of 1080p H.264 at a high bitrate. A loop rarely needs more. */
        const val MAX_VIDEO_BYTES = 400_000_000L
        const val SEEDED = "seeded_default"
        const val DEFAULT_NAME = "default.jpg"
    }
}
