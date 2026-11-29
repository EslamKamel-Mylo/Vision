package com.mylo.vision.i18n

import java.util.Locale

internal actual fun platformLanguageTag(): String? = Locale.getDefault().language
