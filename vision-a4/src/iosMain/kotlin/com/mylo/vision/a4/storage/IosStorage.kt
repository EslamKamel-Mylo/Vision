package com.mylo.vision.a4.storage

import platform.Foundation.NSCachesDirectory
import platform.Foundation.NSSearchPathForDirectoriesInDomains
import platform.Foundation.NSUserDomainMask

/** App-private, non-backed-up storage for scanned pages: `Library/Caches/a4-contracts`. */
public fun PageStorage.Companion.cachesDirectory(deleteStaleSessions: Boolean = true): PageStorage.Directory {
    val caches = NSSearchPathForDirectoriesInDomains(NSCachesDirectory, NSUserDomainMask, true).first() as String
    return PageStorage.Directory("$caches/a4-contracts", deleteStaleSessions)
}
