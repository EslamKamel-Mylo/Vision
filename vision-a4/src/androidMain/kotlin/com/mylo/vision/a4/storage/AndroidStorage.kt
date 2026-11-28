package com.mylo.vision.a4.storage

import android.content.Context
import java.io.File

/** App-private, non-backed-up storage for scanned pages: `cacheDir/a4-contracts`. */
public fun PageStorage.Companion.cacheDirectory(context: Context, deleteStaleSessions: Boolean = true): PageStorage.Directory =
    PageStorage.Directory(File(context.cacheDir, "a4-contracts").absolutePath, deleteStaleSessions)
