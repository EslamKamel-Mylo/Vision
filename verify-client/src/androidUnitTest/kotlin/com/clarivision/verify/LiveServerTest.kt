package com.clarivision.verify

import kotlinx.coroutines.runBlocking
import org.junit.Assume.assumeTrue
import org.junit.Test
import java.awt.Color
import java.awt.image.BufferedImage
import java.io.ByteArrayOutputStream
import javax.imageio.ImageIO
import kotlin.test.assertTrue

/**
 * End to end against a running clarivision-server (API + worker). Skipped unless a URL is given:
 *
 *   ./gradlew :verify-client:testDebugUnitTest --tests '*LiveServerTest*' -Pclarivision.live.url=http://localhost:8000
 *
 * Uploads a synthetic grey card (never a real ID), so the server is expected to finish with
 * `done` or `failed`; what is checked is the wire contract (multipart upload, polling, parsing).
 */
class LiveServerTest {
    @Test
    fun verifiesAgainstARunningServer() = runBlocking {
        val url = System.getProperty("clarivision.live.url").orEmpty()
        assumeTrue("set -Pclarivision.live.url to run", url.isNotBlank())
        val seen = mutableListOf<VerificationStatus>()
        val result = ClariVisionVerifyClient(url).use { it.verify(syntheticJpeg(), syntheticJpeg()) { s -> seen += s } }
        println("live: $result statuses=$seen front=${result.front?.raw} error=${result.error}")
        assertTrue(result.status.isFinal, "status ${result.status}")
        assertTrue(VerificationStatus.AWAITING_IMAGES in seen)
    }

    private fun syntheticJpeg(): ByteArray {
        val img = BufferedImage(1000, 631, BufferedImage.TYPE_INT_RGB)
        img.createGraphics().apply {
            color = Color(40, 40, 40); fillRect(0, 0, 1000, 631)
            color = Color(220, 220, 215); fillRoundRect(80, 60, 840, 511, 40, 40)
            dispose()
        }
        return ByteArrayOutputStream().also { ImageIO.write(img, "jpg", it) }.toByteArray()
    }
}
