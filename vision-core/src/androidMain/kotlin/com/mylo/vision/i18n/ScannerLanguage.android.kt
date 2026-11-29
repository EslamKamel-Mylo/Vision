package com.mylo.vision.i18n

import java.util.Locale

// Per-app languages (AppCompatDelegate.setApplicationLocales / Android 13 app language) update the default locale.
internal actual fun platformLanguageTag(): String? = Locale.getDefault().language
