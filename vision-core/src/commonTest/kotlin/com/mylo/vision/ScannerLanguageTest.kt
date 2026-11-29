package com.mylo.vision

import com.mylo.vision.i18n.ScannerLanguage
import kotlin.test.Test
import kotlin.test.assertEquals

class ScannerLanguageTest {
    @Test
    fun mapsLanguageTags() {
        for (tag in listOf("ar", "AR", "ar-EG", "ar_EG", " ar ")) assertEquals(ScannerLanguage.ARABIC, ScannerLanguage.forTag(tag), tag)
        for (tag in listOf(null, "", "en", "en-US", "fr", "arn")) assertEquals(ScannerLanguage.ENGLISH, ScannerLanguage.forTag(tag), tag)
    }

    @Test
    fun formatsArabicIndicDigits() {
        assertEquals("١٢٠", ScannerLanguage.ARABIC.number(120))
        assertEquals("120", ScannerLanguage.ENGLISH.number(120))
    }
}
