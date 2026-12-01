package nz.bushline.app.photos

import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.geometry.Size
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class PhotoMathsTest {
    private val phone = Rect(0f, 0f, 1080f, 2400f)
    private val guide = Size(1200f, 783f)

    private fun assertRect(expected: Rect, actual: Rect) {
        assertEquals(expected.left, actual.left, 0.5f); assertEquals(expected.top, actual.top, 0.5f)
        assertEquals(expected.right, actual.right, 0.5f); assertEquals(expected.bottom, actual.bottom, 0.5f)
    }

    @Test fun `a landscape photo fits the width of a portrait screen, centred`() {
        val r = PhotoMaths.fit(guide, phone)
        assertRect(Rect(0f, 1200f - 704.7f / 2, 1080f, 1200f + 704.7f / 2), r)
    }

    @Test fun `a landscape photo fits the height of a landscape screen`() {
        val r = PhotoMaths.fit(guide, Rect(0f, 0f, 2400f, 1080f))
        assertEquals(1080f, r.height, 0.5f)
        assertEquals(1200f, r.center.x, 0.5f)
    }

    @Test fun `cover fills a thumbnail and crops the long side evenly`() {
        val tile = Rect(100f, 200f, 300f, 400f)
        val r = PhotoMaths.cover(guide, tile)
        assertEquals(200f, r.height, 0.5f)
        assertEquals(tile.center.x, r.center.x, 0.5f)
        assertTrue(r.left < tile.left && r.right > tile.right)
    }

    @Test fun `an empty photo or box leaves the box as it is`() {
        assertEquals(phone, PhotoMaths.fit(Size.Zero, phone))
        assertEquals(Rect.Zero, PhotoMaths.cover(guide, Rect.Zero))
    }

    @Test fun `transform scales about the pivot then moves`() {
        val r = PhotoMaths.transform(Rect(0f, 0f, 100f, 100f), Offset(50f, 50f), 0.5f, Offset(10f, 20f))
        assertRect(Rect(35f, 45f, 85f, 95f), r)
    }

    @Test fun `zoom reaches three photo pixels a screen pixel when the photo starts smaller than its pixels`() {
        val z = PhotoMaths.zoom(fit = 0.9f)
        assertEquals(3f, z.max, 0f)
        assertEquals(2.25f, z.doubleTap, 0.001f)
    }

    @Test fun `zoom still goes two and a half times past a photo enlarged to fit`() {
        val z = PhotoMaths.zoom(fit = 1.38f)
        assertEquals(3.45f, z.max, 0.001f)
        assertEquals(3.45f, z.doubleTap, 0.001f)
    }

    @Test fun `double tap on a tiny fitted photo still reaches its own pixels`() {
        assertEquals(1f, PhotoMaths.zoom(fit = 0.2f).doubleTap, 0f)
    }

    @Test fun `guide photos decode at their own width`() {
        assertEquals(1200, PhotoMaths.decodeWidth(1200, 783, 8L * 1024 * 1024))
        assertEquals(1200, PhotoMaths.decodeWidth(1200, 1200, 8L * 1024 * 1024))
    }

    @Test fun `a photo past the budget decodes smaller, keeping under it`() {
        val budget = 8L * 1024 * 1024
        val w = PhotoMaths.decodeWidth(4000, 3000, budget)
        val h = 3000L * w / 4000
        assertTrue(w < 4000)
        assertTrue(w.toLong() * h * 4 <= budget)
        assertTrue(w > 1600)
    }

    @Test fun `decode width never drops to nothing`() {
        assertEquals(1, PhotoMaths.decodeWidth(0, 10, 100))
        assertEquals(1, PhotoMaths.decodeWidth(10_000, 10_000, 1))
    }

    @Test fun `drag fraction is a share of half the screen, either way`() {
        assertEquals(0.5f, PhotoMaths.dragFraction(Offset(0f, 600f), 2400f), 0.001f)
        assertEquals(0.5f, PhotoMaths.dragFraction(Offset(30f, -600f), 2400f), 0.001f)
        assertEquals(1f, PhotoMaths.dragFraction(Offset(0f, 5000f), 2400f), 0f)
        assertEquals(0f, PhotoMaths.dragFraction(Offset(0f, 100f), 0f), 0f)
    }

    @Test fun `a long drag closes, a short slow one springs back`() {
        assertTrue(PhotoMaths.closes(Offset(0f, 400f), 0f, distance = 290f, fling = 2600f))
        assertFalse(PhotoMaths.closes(Offset(0f, 100f), 300f, distance = 290f, fling = 2600f))
    }

    @Test fun `a short fling closes the way it was thrown`() {
        assertTrue(PhotoMaths.closes(Offset(0f, 80f), 3000f, distance = 290f, fling = 2600f))
        assertTrue(PhotoMaths.closes(Offset(0f, -80f), -3000f, distance = 290f, fling = 2600f))
    }

    @Test fun `flinging back towards the middle keeps the photo open, even from far`() {
        assertFalse(PhotoMaths.closes(Offset(0f, 400f), -2000f, distance = 290f, fling = 2600f))
        assertFalse(PhotoMaths.closes(Offset(0f, 80f), -3000f, distance = 290f, fling = 2600f))
    }
}
