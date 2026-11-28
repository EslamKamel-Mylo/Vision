package com.mylo.vision.a4

import com.mylo.vision.a4.model.DocumentOutputMode
import com.mylo.vision.a4.model.ImageFormat
import com.mylo.vision.a4.model.PageOrientation
import com.mylo.vision.a4.model.PageQuality
import com.mylo.vision.a4.model.TextLineDirection
import com.mylo.vision.a4.session.ContractSession
import com.mylo.vision.a4.session.NewPage
import com.mylo.vision.a4.session.SessionException
import kotlin.test.Test
import kotlin.test.assertContentEquals
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertNotEquals
import kotlin.test.assertTrue

class ContractSessionTest {
    private val q = PageQuality(1f, 1f, 1f, 1f, 1f, 1f, 1f, 1f, true, emptySet())
    private fun page(tag: Int) = NewPage(
        image = ByteArray(100) { tag.toByte() }, width = 10, height = 14, orientation = PageOrientation.PORTRAIT,
        quality = q, format = ImageFormat.JPEG, outputMode = DocumentOutputMode.COLOR, thumbnail = byteArrayOf(tag.toByte()),
        textLines = TextLineDirection.HORIZONTAL,
    )
    private fun session(max: Int = 100) = ContractSession(maxPages = max, clock = { 0L })

    @Test fun addRemoveReorderKeepsStableIds() {
        val s = session()
        val a = s.addPage(page(1)); val b = s.addPage(page(2)); val c = s.addPage(page(3))
        assertEquals(listOf(a.id, b.id, c.id), s.getPages().map { it.id })
        s.reorderPages(listOf(c.id, a.id, b.id))
        assertEquals(listOf(c.id, a.id, b.id), s.getPages().map { it.id })
        s.movePage(b.id, 0)
        assertEquals(listOf(b.id, c.id, a.id), s.getPages().map { it.id })
        s.removePage(c.id)
        assertEquals(listOf(b.id, a.id), s.getPages().map { it.id })
        assertContentEquals(ByteArray(100) { 1 }, s.getPage(a.id)!!.image)
        assertEquals(3, setOf(a.id, b.id, c.id).size)
    }

    @Test fun replaceKeepsPositionWithNewId() {
        val s = session()
        val a = s.addPage(page(1)); val b = s.addPage(page(2))
        val r = s.replacePage(a.id, page(9))
        assertEquals(listOf(r.id, b.id), s.getPages().map { it.id })
        assertNotEquals(a.id, r.id)
        assertContentEquals(ByteArray(100) { 9 }, r.image)
        assertTrue(runCatching { a.image }.isFailure, "old page data must be deleted")
    }

    @Test fun reorderRejectsNonPermutation() {
        val s = session()
        val a = s.addPage(page(1)); s.addPage(page(2))
        assertFailsWith<IllegalArgumentException> { s.reorderPages(listOf(a.id)) }
    }

    @Test fun maxPagesIsEnforced() {
        val s = session(max = 2)
        s.addPage(page(1)); s.addPage(page(2))
        assertTrue(s.isFull)
        assertFailsWith<SessionException> { s.addPage(page(3)) }
    }

    @Test fun completeKeepsPagesUntilRelease() {
        val s = session()
        val a = s.addPage(page(1))
        val contract = s.complete()
        assertEquals(1, contract.pageCount)
        assertContentEquals(ByteArray(100) { 1 }, contract.pages[0].image)
        assertFailsWith<SessionException> { s.addPage(page(2)) }
        contract.release()
        assertTrue(runCatching { a.image }.isFailure)
    }

    @Test fun cancelDeletesEverything() {
        val s = session()
        val a = s.addPage(page(1))
        s.cancel()
        assertEquals(0, s.pageCount)
        assertTrue(runCatching { a.image }.isFailure)
        assertFailsWith<SessionException> { s.addPage(page(2)) }
    }
}
