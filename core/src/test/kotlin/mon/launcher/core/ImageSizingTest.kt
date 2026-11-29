package mon.launcher.core

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

class ImageSizingTest {
    private val tile = PixelSize(318, 187)

    @Test
    fun `cover shrinks a huge banner to just cover the tile`() {
        val size = coverSize(PixelSize(2560, 1440), tile)
        assertTrue(size.width >= tile.width && size.height >= tile.height, "covers: $size")
        assertTrue(size.width <= tile.width + 2 || size.height <= tile.height + 2, "no bigger than needed: $size")
        assertEquals(2560.0 / 1440, size.width.toDouble() / size.height, 0.02)
    }

    @Test
    fun `cover keeps pictures that are already small`() {
        assertEquals(PixelSize(320, 180), coverSize(PixelSize(320, 180), tile))
        assertEquals(PixelSize(100, 50), coverSize(PixelSize(100, 50), tile))
    }

    @Test
    fun `cover uses the side that needs the larger scale`() {
        // Tall picture: width decides, height ends up taller than the tile.
        val size = coverSize(PixelSize(1000, 2000), tile)
        assertEquals(tile.width, size.width)
        assertEquals(636, size.height)
    }

    @Test
    fun `fit shrinks a large logo to fit inside the box`() {
        val box = PixelSize(223, 112)
        val size = fitSize(PixelSize(1024, 1024), box)
        assertEquals(PixelSize(112, 112), size)
    }

    @Test
    fun `fit keeps the aspect ratio of wide logos`() {
        val size = fitSize(PixelSize(1280, 320), PixelSize(223, 112))
        assertEquals(223, size.width)
        assertEquals(56, size.height)
    }

    @Test
    fun `fit never enlarges`() {
        assertEquals(PixelSize(64, 64), fitSize(PixelSize(64, 64), PixelSize(223, 112)))
    }

    @Test
    fun `sizes never reach zero`() {
        assertEquals(1, fitSize(PixelSize(10000, 1), PixelSize(100, 100)).height)
        assertEquals(1, coverSize(PixelSize(1, 10000), PixelSize(1, 1)).width)
    }
}
