package com.clarivision.verify

import kotlinx.coroutines.runBlocking
import org.junit.Assume.assumeTrue
import org.junit.Test
import java.awt.Color
import java.awt.image.BufferedImage
import java.io.ByteArrayOutputStream
import javax.imageio.ImageIO
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

/**
 * End to end against a running clarivision-server (API + worker). Skipped unless a URL and a company
 * API key are given (`make company NAME=live-test CREDIT=10` on the server prints one):
 *
 *   ./gradlew :verify-client:testDebugUnitTest --tests '*LiveServerTest*' \
 *       -Pclarivision.live.url=http://localhost:8000 -Pclarivision.live.key=cvk_...
 *
 * Uploads a synthetic grey card (never a real ID), so the server is expected to ask for a retake (no card
 * text to read); what is checked is the wire contract: create, multipart upload with the token, waiting,
 * parsing, and that the phone's view carries no card data.
 */
class LiveServerTest {
    @Test
    fun verifiesAgainstARunningServer() = runBlocking {
        val url = System.getProperty("clarivision.live.url").orEmpty()
        val key = System.getProperty("clarivision.live.key").orEmpty()
        assumeTrue("set -Pclarivision.live.url and -Pclarivision.live.key to run", url.isNotBlank() && key.isNotBlank())

        val session = ClariVisionCompanyClient(url, key).use { it.createSession() }
        val seen = mutableListOf<VerificationStatus>()
        val state = ClariVisionVerifyClient(url).use { it.verify(session, syntheticJpeg(), syntheticJpeg()) { s -> seen += s } }
        println("live: $state statuses=$seen")
        assertFalse(state.status == VerificationStatus.PROCESSING, "status ${state.status}")
        assertEquals(1, state.attempts)

        val result = ClariVisionCompanyClient(url, key).use { it.session(session.sessionId) }
        println("live company view: $result error=${result.error}")
        assertEquals(state.status, result.status)
        assertTrue(result.raw.containsKey("result"))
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
