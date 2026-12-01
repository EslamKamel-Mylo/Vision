package com.mylo.vision.a4.model

import com.mylo.vision.a4.storage.PageStore
import com.mylo.vision.model.Rect

/**
 * One scanned, processed page.
 *
 * Memory: only [thumbnail] is held in memory. [image] and [originalImage] are **read from the
 * session's page store on every access** (a file read for directory storage), so call them once
 * and keep the bytes only as long as needed. They are unavailable after the session is cancelled
 * or the contract is released.
 *
 * @property id stable identifier; survives reordering. A retaken page gets a new id.
 * @property width/height pixel size of [image].
 * @property quality measured on the capture before enhancement.
 * @property textLines direction of text lines on the page.
 * @property documentType recognised document (an id of the scanner's `DocumentTypeModel`, e.g.
 *   `ContractDocumentTypes.KYC`), or null when the page matches no known layout or recognition is off.
 * @property documentTypeScore correlation with the matched layout (0..1; diagnostics).
 * @property autoRotatedDegrees clockwise rotation applied to make a recognised page upright (0 if none).
 */
public class ScannedPage internal constructor(
    public val id: String,
    public val width: Int,
    public val height: Int,
    public val orientation: PageOrientation,
    public val quality: PageQuality,
    public val format: ImageFormat,
    public val outputMode: DocumentOutputMode,
    public val thumbnail: ByteArray,
    public val textLines: TextLineDirection,
    /** True when the page was captured manually and no page outline was found (full frame kept). */
    public val isUncropped: Boolean,
    internal val imageKey: String,
    internal val originalKey: String?,
    private val store: PageStore,
    /**
     * Where the page itself lies inside [image], in pixels. Smaller than the image when the output has
     * padding (real surroundings around the page, like the national-ID output); the whole image otherwise.
     */
    public val pageBounds: Rect = Rect(0f, 0f, width.toFloat(), height.toFloat()),
    public val documentType: String? = null,
    public val documentTypeScore: Float = 0f,
    public val autoRotatedDegrees: Int = 0,
) {
    /** Encoded page ([format]), read from the page store. */
    public val image: ByteArray get() = store.get(imageKey)

    /** The capture as taken by the camera (JPEG), if `keepOriginalImage` was enabled. */
    public val originalImage: ByteArray? get() = originalKey?.let(store::get)

    internal fun copy(
        id: String = this.id, width: Int = this.width, height: Int = this.height,
        orientation: PageOrientation = this.orientation, thumbnail: ByteArray = this.thumbnail,
        textLines: TextLineDirection = this.textLines, imageKey: String = this.imageKey, pageBounds: Rect = this.pageBounds,
    ): ScannedPage = ScannedPage(id, width, height, orientation, quality, format, outputMode, thumbnail, textLines, isUncropped, imageKey, originalKey, store, pageBounds, documentType, documentTypeScore, autoRotatedDegrees)

    override fun toString(): String = "ScannedPage(id=$id, ${width}x$height, $orientation, $format, $outputMode, type=$documentType)"
}

/**
 * A completed contract. Page images remain readable until [release] is called, which deletes the
 * session's stored pages (files for directory storage). Export or copy what you need first.
 */
public class ScannedContract internal constructor(
    public val id: String,
    public val pages: List<ScannedPage>,
    public val createdAt: Long,
    private val releaseAction: () -> Unit,
) {
    public val pageCount: Int get() = pages.size

    private var released = false

    /** Deletes the stored page images (wipes them for in-memory storage). Idempotent. */
    public fun release() {
        if (released) return
        released = true
        releaseAction()
    }
}
