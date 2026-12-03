package com.mylo.vision.a4

import com.mylo.vision.a4.processing.A4PageProcessor
import com.mylo.vision.a4.processing.PageOutputConfig
import com.mylo.vision.a4.processing.PageProcessingResult
import com.mylo.vision.image.RgbImage
import com.mylo.vision.image.platformImageCodec
import com.mylo.vision.model.OutputFormat
import java.io.File
import kotlin.random.Random
import kotlin.test.Test
import kotlin.test.assertIs
import kotlin.test.assertTrue

/** The page size ceiling (`PageOutputConfig.maxBytes`). With `-Pa4.holdout.dir`, also prints real page sizes. */
class PageSizeBudgetTest {
    @Test fun pageFitsTheBudget() {
        // Textured page (8 px blocks of random grey: compresses like busy print, unlike pure noise).
        val rnd = Random(7)
        val img = RgbImage(2400, 1800)
        val blocks = IntArray((img.width / 8 + 1) * (img.height / 8 + 1)) { 120 + rnd.nextInt(136) }
        for (y in 0 until img.height) for (x in 0 until img.width) {
            val v = (blocks[(y / 8) * (img.width / 8 + 1) + x / 8] + rnd.nextInt(-6, 7)).coerceIn(0, 255)
            img.pixels[y * img.width + x] = (0xFF shl 24) or (v shl 16) or (v shl 8) or v
        }
        val bytes = platformImageCodec().encode(img, OutputFormat.PNG, 100)
        val unbounded = (A4PageProcessor(output = PageOutputConfig(maxBytes = null)).process(bytes, hint = null, manual = true) as PageProcessingResult.Success).page.image.size
        val budget = (unbounded * 0.6).toInt().coerceAtLeast(50_000)
        println("textured page without a budget: ${unbounded / 1024} KB")
        val r = A4PageProcessor(output = PageOutputConfig(maxBytes = budget)).process(bytes, hint = null, manual = true)
        val page = assertIs<PageProcessingResult.Success>(r).page
        println("textured page with the budget: ${page.width}x${page.height}, ${page.image.size / 1024} KB (budget ${budget / 1024} KB)")
        assertTrue(page.image.size <= budget, "page ${page.image.size} B over the $budget B budget")
    }

    @Test fun realPageSizes() {
        val dir = System.getProperty("a4.holdout.dir")?.takeIf { it.isNotBlank() }?.let(::File)?.takeIf { it.isDirectory }
            ?: run { println("a4.holdout.dir not set; skipping"); return }
        val before = A4PageProcessor(output = PageOutputConfig(quality = 95, maxLongSide = 2480, maxBytes = null))
        val after = A4PageProcessor()
        for (f in dir.walkTopDown().filter { it.isFile && it.extension.lowercase() in setOf("jpg", "jpeg", "png") }.sortedBy { it.path }) {
            val a = before.process(f.readBytes(), null, manual = true); val b = after.process(f.readBytes(), null, manual = true)
            fun d(r: PageProcessingResult) = (r as? PageProcessingResult.Success)?.page?.let { "${it.width}x${it.height} ${it.image.size / 1024} KB" } ?: "failed"
            println("${f.name}: before ${d(a)}, now ${d(b)}")
        }
    }
}
