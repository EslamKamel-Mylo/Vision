package com.mylo.vision

import com.mylo.vision.image.RgbImage
import com.mylo.vision.processing.ImageEnhancer
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

class EnhancerTest {
    private fun img(f: (Int, Int) -> Int): RgbImage {
        val w = 64; val h = 40
        return RgbImage(w, h, IntArray(w * h) { f(it % w, it / w) })
    }
    private fun rgb(r: Int, g: Int, b: Int) = (0xFF shl 24) or (r shl 16) or (g shl 8) or b

    @Test fun whiteBalanceNeutralizesColorCast() {
        val warm = img { x, _ -> if (x < 32) rgb(230, 200, 170) else rgb(240, 210, 180) }
        val out = ImageEnhancer.whiteBalance(warm)
        val p = out.pixels[10]
        val r = (p shr 16) and 0xFF; val b = p and 0xFF
        assertTrue(r - b < 60 - 20, "cast reduced: r=$r b=$b")
    }

    @Test fun contrastStretchExpandsRange() {
        val flat = img { x, _ -> val v = 100 + x / 2; rgb(v, v, v) }
        val out = ImageEnhancer.stretchContrast(flat, 0.5f)
        val lumas = out.pixels.map { RgbImage.luma(it) }
        assertTrue(lumas.max() - lumas.min() > 31 * 1.4)
    }

    @Test fun sharpenKeepsSizeAndFlatAreas() {
        val flat = img { _, _ -> rgb(128, 128, 128) }
        val out = ImageEnhancer.unsharp(flat, 0.5f)
        assertEquals(flat.width, out.width)
        assertEquals(rgb(128, 128, 128), out.pixels[100])
    }
}
