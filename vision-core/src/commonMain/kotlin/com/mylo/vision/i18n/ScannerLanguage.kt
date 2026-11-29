package com.mylo.vision.i18n

/**
 * Language of the SDK's built-in UI texts (hints, buttons, messages). The SDK's views follow the app's
 * language by default ([system]); pass a value explicitly to override it.
 */
public enum class ScannerLanguage {
    ENGLISH,
    ARABIC;

    /** Arabic is written right to left: views lay out mirrored when they show it. */
    public val isRightToLeft: Boolean get() = this == ARABIC

    /** [n] in this language's digits (Arabic-Indic digits ٠١٢… for Arabic). */
    public fun number(n: Int): String {
        val s = n.toString()
        if (this != ARABIC) return s
        val out = StringBuilder(s.length)
        for (c in s) out.append(if (c in '0'..'9') ('٠' + (c - '0')) else c)
        return out.toString()
    }

    public companion object {
        /** Maps an ISO 639 / BCP 47 tag ("ar", "ar-EG", "en_US"...) to a supported language (English otherwise). */
        public fun forTag(tag: String?): ScannerLanguage =
            if (tag != null && tag.trim().lowercase().let { it == "ar" || it.startsWith("ar-") || it.startsWith("ar_") }) ARABIC else ENGLISH

        /**
         * The app's current UI language: Android follows the app locale (including per-app language
         * settings), iOS the app's preferred localization (Arabic only when the app ships an Arabic
         * localization, like the rest of its UI).
         */
        public fun system(): ScannerLanguage = forTag(platformLanguageTag())
    }
}

internal expect fun platformLanguageTag(): String?
