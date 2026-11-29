package com.mylo.vision.i18n

import platform.Foundation.NSBundle

// The localization the app's own UI uses (Bundle.main.preferredLocalizations), not just the device language.
internal actual fun platformLanguageTag(): String? = NSBundle.mainBundle.preferredLocalizations.firstOrNull() as? String
