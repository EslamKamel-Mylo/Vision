package com.mylo.vision.a4.pdf

import com.mylo.vision.a4.model.ScannedPage
import com.mylo.vision.a4.processing.DocumentEnhancer
import com.mylo.vision.a4.storage.ByteArraySink
import com.mylo.vision.a4.storage.ByteSink
import com.mylo.vision.a4.storage.FileIo
import com.mylo.vision.a4.storage.platformFileIo
import com.mylo.vision.image.ImageCodec
import com.mylo.vision.image.platformImageCodec
import com.mylo.vision.model.OutputFormat
import kotlin.math.min

/** Where the PDF goes. */
public sealed class PdfDestination {
    /** Returned as bytes ([PdfExportResult.bytes]); the whole PDF is held in memory. */
    public data object Memory : PdfDestination()
    /** Streamed to [path] (absolute); one page image in memory at a time. Recommended for large contracts. */
    public data class File(val path: String) : PdfDestination()
}

public data class PdfExportConfig(
    val destination: PdfDestination = PdfDestination.Memory,
    /**
     * Re-encode pages at [jpegQuality] (and [maxImageLongSide]). When false, JPEG pages are embedded
     * byte-for-byte (no quality loss, fastest); PNG pages are always converted to JPEG.
     */
    val recompress: Boolean = false,
    val jpegQuality: Int = 85,
    /** Downscale page images whose long side exceeds this (implies re-encoding). Null keeps the size. */
    val maxImageLongSide: Int? = null,
    /** PDF /Title. Default none: avoid putting contract metadata in the file. */
    val title: String? = null,
) {
    init {
        require(jpegQuality in 1..100) { "jpegQuality must be 1..100" }
        require(maxImageLongSide == null || maxImageLongSide >= 256) { "maxImageLongSide too small" }
    }
}

public data class PdfExportResult(
    val pageCount: Int,
    val byteCount: Long,
    /** Set for [PdfDestination.File]. */
    val filePath: String?,
    /** Set for [PdfDestination.Memory]. */
    val bytes: ByteArray?,
)

/**
 * Local multi-page PDF writer (PDF 1.4). One scanned page per PDF page; each page is ISO A4
 * (595.28 × 841.89 pt) in the page's own orientation, with the image fitted and centred, so the
 * aspect ratio is never changed. Images are embedded as JPEG (`/DCTDecode`), which PDF readers
 * decode natively, so JPEG pages need no decoding at all. No OCR, no network, no metadata except
 * an optional title and the producer.
 */
public class PdfExporter(
    private val codec: ImageCodec = platformImageCodec(),
    private val io: FileIo = platformFileIo(),
) {
    /** Blocking; run off the main thread. */
    public fun export(pages: List<ScannedPage>, config: PdfExportConfig = PdfExportConfig()): PdfExportResult {
        require(pages.isNotEmpty()) { "No pages to export" }
        return exportProducers(pages.map { p -> { toJpeg(p.image, config) } }, config)
    }

    /**
     * One PDF page per encoded image (JPEG or PNG, any source: your own camera, a gallery, the
     * `vision-documents` facade). JPEGs are embedded as-is unless [PdfExportConfig.recompress] or
     * [PdfExportConfig.maxImageLongSide] asks otherwise; PNGs are converted to JPEG. Blocking.
     */
    public fun exportImages(images: List<ByteArray>, config: PdfExportConfig = PdfExportConfig()): PdfExportResult {
        require(images.isNotEmpty()) { "No images to export" }
        return exportProducers(images.map { b -> { toJpeg(b, config, wipeInput = false) } }, config)
    }

    private fun exportProducers(producers: List<() -> ByteArray>, config: PdfExportConfig): PdfExportResult =
        when (val d = config.destination) {
            PdfDestination.Memory -> {
                val sink = ByteArraySink()
                write(producers, config, sink)
                val bytes = sink.toByteArray()
                PdfExportResult(producers.size, bytes.size.toLong(), null, bytes)
            }
            is PdfDestination.File -> {
                val tmp = d.path + ".part"
                val sink = io.openSink(tmp)
                try {
                    write(producers, config, sink)
                } catch (t: Throwable) {
                    sink.close(); io.delete(tmp); throw t
                }
                sink.close()
                io.rename(tmp, d.path)
                PdfExportResult(producers.size, io.size(d.path), d.path, null)
            }
        }

    /** Writes a PDF from lazily produced JPEG images (one in memory at a time). */
    public fun write(jpegs: List<() -> ByteArray>, config: PdfExportConfig, sink: ByteSink) {
        PdfWriter(sink).use { w ->
            w.begin()
            val catalog = 1; val pagesObj = 2; val info = 3
            val kids = ArrayList<Int>()
            var next = 4
            for (produce in jpegs) {
                val jpeg = produce()
                val info2 = JpegInfo.parse(jpeg) ?: error("Page is not a baseline/progressive JPEG")
                val landscape = info2.width > info2.height
                val pw = if (landscape) A4_H else A4_W; val ph = if (landscape) A4_W else A4_H
                val scale = min(pw / info2.width, ph / info2.height)
                val dw = info2.width * scale; val dh = info2.height * scale
                val dx = (pw - dw) / 2; val dy = (ph - dh) / 2
                val pageObj = next++; val imgObj = next++; val contentObj = next++
                val cs = when (info2.components) { 1 -> "/DeviceGray"; 4 -> "/DeviceCMYK"; else -> "/DeviceRGB" }
                val decode = if (info2.components == 4 && info2.adobeInverted) " /Decode [1 0 1 0 1 0 1 0]" else ""
                w.obj(imgObj, "<< /Type /XObject /Subtype /Image /Width ${info2.width} /Height ${info2.height} /ColorSpace $cs /BitsPerComponent 8 /Filter /DCTDecode$decode /Length ${jpeg.size} >>", jpeg)
                val content = "q ${n(dw)} 0 0 ${n(dh)} ${n(dx)} ${n(dy)} cm /Im0 Do Q\n".encodeToByteArray()
                w.obj(contentObj, "<< /Length ${content.size} >>", content)
                w.obj(pageObj, "<< /Type /Page /Parent $pagesObj 0 R /MediaBox [0 0 ${n(pw)} ${n(ph)}] /Resources << /XObject << /Im0 $imgObj 0 R >> >> /Contents $contentObj 0 R >>")
                kids += pageObj
            }
            w.obj(pagesObj, "<< /Type /Pages /Kids [${kids.joinToString(" ") { "$it 0 R" }}] /Count ${kids.size} >>")
            val title = config.title?.let { " /Title (${escape(it)})" }.orEmpty()
            w.obj(info, "<< /Producer (MyloVision A4 Contract Scanner)$title >>")
            w.obj(catalog, "<< /Type /Catalog /Pages $pagesObj 0 R >>")
            w.finish(next - 1, catalog, info)
        }
    }

    private fun toJpeg(bytes: ByteArray, config: PdfExportConfig, wipeInput: Boolean = true): ByteArray {
        val info = JpegInfo.parse(bytes)
        val needsResize = config.maxImageLongSide != null && info != null && maxOf(info.width, info.height) > config.maxImageLongSide
        if (info != null && !config.recompress && !needsResize) return bytes
        val img = codec.decode(bytes, Int.MAX_VALUE)
        if (wipeInput) bytes.fill(0)
        val fitted = config.maxImageLongSide?.let { DocumentEnhancer.fit(img, it) } ?: img
        val out = codec.encode(fitted, OutputFormat.JPEG, config.jpegQuality)
        img.wipe(); if (fitted !== img) fitted.wipe()
        return out
    }

    private fun n(v: Float): String {
        val r = kotlin.math.round(v * 100) / 100
        return if (r == r.toLong().toFloat()) r.toLong().toString() else r.toString()
    }

    private fun escape(s: String) = s.replace("\\", "\\\\").replace("(", "\\(").replace(")", "\\)")

    public companion object {
        /** ISO A4 in PostScript points. */
        public const val A4_W: Float = 595.28f
        public const val A4_H: Float = 841.89f
    }
}

/** Streams objects and builds the cross-reference table. */
internal class PdfWriter(private val sink: ByteSink) {
    private var offset = 0L
    private val offsets = HashMap<Int, Long>()

    fun begin() {
        // Binary comment marks the file as binary for transfer tools.
        raw("%PDF-1.4\n".encodeToByteArray())
        raw(byteArrayOf('%'.code.toByte(), 0xE2.toByte(), 0xE3.toByte(), 0xCF.toByte(), 0xD3.toByte(), '\n'.code.toByte()))
    }

    fun obj(num: Int, dict: String, stream: ByteArray? = null) {
        offsets[num] = offset
        text("$num 0 obj\n$dict\n")
        if (stream != null) {
            text("stream\n"); raw(stream); text("\nendstream\n")
        }
        text("endobj\n")
    }

    fun finish(maxObj: Int, root: Int, info: Int) {
        val xref = offset
        val sb = StringBuilder()
        sb.append("xref\n0 ${maxObj + 1}\n0000000000 65535 f \n")
        for (i in 1..maxObj) {
            val o = offsets[i] ?: error("Object $i was never written")
            sb.append(o.toString().padStart(10, '0')).append(" 00000 n \n")
        }
        sb.append("trailer\n<< /Size ${maxObj + 1} /Root $root 0 R /Info $info 0 R >>\nstartxref\n$xref\n%%EOF\n")
        text(sb.toString())
    }

    private fun text(s: String) = raw(s.encodeToByteArray())
    private fun raw(b: ByteArray) { sink.write(b, 0, b.size); offset += b.size }

    inline fun <T> use(block: (PdfWriter) -> T): T = block(this)
}

/** Minimal JPEG header parser: size and component count from the SOF segment. */
public data class JpegInfo(val width: Int, val height: Int, val components: Int, val adobeInverted: Boolean) {
    public companion object {
        public fun parse(b: ByteArray): JpegInfo? {
            if (b.size < 4 || (b[0].toInt() and 0xFF) != 0xFF || (b[1].toInt() and 0xFF) != 0xD8) return null
            var i = 2
            var adobe = false
            while (i + 4 <= b.size) {
                if ((b[i].toInt() and 0xFF) != 0xFF) return null
                var marker = b[i + 1].toInt() and 0xFF
                while (marker == 0xFF && i + 2 < b.size) { i++; marker = b[i + 1].toInt() and 0xFF }
                if (marker == 0xD8 || marker in 0xD0..0xD7 || marker == 0x01) { i += 2; continue }
                val len = ((b[i + 2].toInt() and 0xFF) shl 8) or (b[i + 3].toInt() and 0xFF)
                if (marker == 0xEE && len >= 12) adobe = true
                val isSof = marker in 0xC0..0xCF && marker != 0xC4 && marker != 0xC8 && marker != 0xCC
                if (isSof && i + 9 < b.size) {
                    val h = ((b[i + 5].toInt() and 0xFF) shl 8) or (b[i + 6].toInt() and 0xFF)
                    val w = ((b[i + 7].toInt() and 0xFF) shl 8) or (b[i + 8].toInt() and 0xFF)
                    val c = b[i + 9].toInt() and 0xFF
                    return if (w > 0 && h > 0) JpegInfo(w, h, c, adobe) else null
                }
                if (marker == 0xDA || marker == 0xD9) return null
                i += 2 + len
            }
            return null
        }
    }
}
