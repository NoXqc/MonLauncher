package mon.launcher.core

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

class VideoSizingTest {
    @Test
    fun `4K and smaller are fine, either way round`() {
        assertFalse(isTooBigForWallpaper(PixelSize(3840, 2160)))
        assertFalse(isTooBigForWallpaper(PixelSize(1920, 1080)))
        assertFalse(isTooBigForWallpaper(PixelSize(2160, 3840)))
        assertFalse(isTooBigForWallpaper(PixelSize(3840, 1600)))
    }

    @Test
    fun `a few rows past 4K is too big`() {
        assertTrue(isTooBigForWallpaper(PixelSize(3840, 2176)))
        assertTrue(isTooBigForWallpaper(PixelSize(4096, 2160)))
        assertTrue(isTooBigForWallpaper(PixelSize(2176, 3840)))
        assertTrue(isTooBigForWallpaper(PixelSize(7680, 4320)))
    }

    @Test
    fun `the crop rectangle is the size that counts`() {
        // An HEVC encode stored at 3840 x 2176 and cropped to 4K plays as 4K.
        val shown = shownVideoSize(3840, 2176, cropLeft = 0, cropTop = 0, cropRight = 3839, cropBottom = 2159)
        assertEquals(PixelSize(3840, 2160), shown)
        assertFalse(isTooBigForWallpaper(shown))
    }

    @Test
    fun `no crop, or a crop that makes no sense, keeps the coded size`() {
        assertEquals(PixelSize(3840, 2176), shownVideoSize(3840, 2176))
        assertEquals(PixelSize(3840, 2176), shownVideoSize(3840, 2176, cropLeft = 0, cropTop = 0, cropRight = 3839, cropBottom = 9999))
    }
}
