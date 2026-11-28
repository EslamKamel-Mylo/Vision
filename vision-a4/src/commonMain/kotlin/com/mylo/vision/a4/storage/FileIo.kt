package com.mylo.vision.a4.storage

/** Sequential binary writer (used to stream PDFs to disk without holding them in memory). */
public interface ByteSink {
    public fun write(bytes: ByteArray, offset: Int = 0, length: Int = bytes.size - offset)
    public fun close()
}

/** Minimal local file access used by the page store and PDF export. Paths are absolute. */
public interface FileIo {
    public fun write(path: String, bytes: ByteArray)
    public fun read(path: String): ByteArray
    public fun exists(path: String): Boolean
    public fun delete(path: String): Boolean
    public fun mkdirs(path: String)
    /** Names (not paths) of the entries directly inside [path]; empty if it does not exist. */
    public fun list(path: String): List<String>
    public fun deleteRecursively(path: String)
    public fun openSink(path: String): ByteSink
    public fun size(path: String): Long
    /** Moves [from] to [to], replacing [to]. */
    public fun rename(from: String, to: String)
}

public expect fun platformFileIo(): FileIo

/** In-memory [ByteSink]. */
public class ByteArraySink(initialCapacity: Int = 64 * 1024) : ByteSink {
    private var buf = ByteArray(initialCapacity)
    public var size: Int = 0
        private set

    override fun write(bytes: ByteArray, offset: Int, length: Int) {
        if (size + length > buf.size) buf = buf.copyOf(maxOf(buf.size * 2, size + length))
        bytes.copyInto(buf, size, offset, offset + length)
        size += length
    }

    override fun close() {}

    public fun toByteArray(): ByteArray = buf.copyOf(size)
}
