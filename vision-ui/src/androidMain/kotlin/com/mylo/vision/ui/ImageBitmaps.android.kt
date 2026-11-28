package com.mylo.vision.ui

import android.graphics.Bitmap
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.asImageBitmap
import com.mylo.vision.image.RgbImage

internal actual fun RgbImage.toImageBitmap(): ImageBitmap {
    val opaque = IntArray(width * height) { pixels[it] or (0xFF shl 24) }
    return Bitmap.createBitmap(opaque, width, height, Bitmap.Config.ARGB_8888).asImageBitmap()
}
