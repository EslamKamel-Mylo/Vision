package com.mylo.vision.a4.storage

import kotlinx.cinterop.ExperimentalForeignApi
import kotlinx.cinterop.addressOf
import kotlinx.cinterop.convert
import kotlinx.cinterop.usePinned
import platform.Foundation.NSData
import platform.Foundation.NSFileManager
import platform.Foundation.NSFileSize
import platform.Foundation.NSNumber
import platform.Foundation.NSDataWritingAtomic
import platform.Foundation.create
import platform.Foundation.dataWithContentsOfFile
import platform.Foundation.writeToFile
import platform.posix.fclose
import platform.posix.fopen
import platform.posix.fwrite
import platform.posix.memcpy

@OptIn(ExperimentalForeignApi::class)
private object IosFileIo : FileIo {
    private val fm get() = NSFileManager.defaultManager

    override fun write(path: String, bytes: ByteArray) {
        mkdirs(path.substringBeforeLast('/'))
        val data = if (bytes.isEmpty()) NSData() else bytes.usePinned { NSData.create(bytes = it.addressOf(0), length = bytes.size.convert()) }
        // Atomic write (temp file + rename) and complete file protection is left to the app's entitlement.
        check(data.writeToFile(path, NSDataWritingAtomic, null)) { "Cannot write $path" }
    }

    override fun read(path: String): ByteArray {
        val data = NSData.dataWithContentsOfFile(path) ?: error("Cannot read $path")
        val out = ByteArray(data.length.toInt())
        if (out.isNotEmpty()) out.usePinned { memcpy(it.addressOf(0), data.bytes, data.length) }
        return out
    }

    override fun exists(path: String): Boolean = fm.fileExistsAtPath(path)
    override fun delete(path: String): Boolean = fm.removeItemAtPath(path, null)
    override fun mkdirs(path: String) { fm.createDirectoryAtPath(path, withIntermediateDirectories = true, attributes = null, error = null) }
    override fun list(path: String): List<String> =
        fm.contentsOfDirectoryAtPath(path, null)?.map { it.toString() }.orEmpty()
    override fun deleteRecursively(path: String) { if (exists(path)) fm.removeItemAtPath(path, null) }
    override fun size(path: String): Long =
        (fm.attributesOfItemAtPath(path, null)?.get(NSFileSize) as? NSNumber)?.longLongValue ?: 0L

    override fun rename(from: String, to: String) {
        if (exists(to)) fm.removeItemAtPath(to, null)
        check(fm.moveItemAtPath(from, toPath = to, error = null)) { "Cannot move $from to $to" }
    }

    override fun openSink(path: String): ByteSink {
        mkdirs(path.substringBeforeLast('/'))
        val file = fopen(path, "wb") ?: error("Cannot open $path")
        return object : ByteSink {
            override fun write(bytes: ByteArray, offset: Int, length: Int) {
                if (length == 0) return
                bytes.usePinned { pinned ->
                    val n = fwrite(pinned.addressOf(offset), 1u, length.convert(), file)
                    check(n.toInt() == length) { "Short write to $path" }
                }
            }
            override fun close() { fclose(file) }
        }
    }
}

public actual fun platformFileIo(): FileIo = IosFileIo
