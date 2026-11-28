package com.mylo.vision.a4.storage

import java.io.File
import java.io.FileOutputStream

private object JavaFileIo : FileIo {
    override fun write(path: String, bytes: ByteArray) {
        val f = File(path)
        f.parentFile?.mkdirs()
        // Write to a temp file then rename: a crash never leaves a half-written page behind.
        val tmp = File(f.parentFile, f.name + ".tmp")
        tmp.writeBytes(bytes)
        if (!tmp.renameTo(f)) { f.delete(); check(tmp.renameTo(f)) { "Cannot write $path" } }
    }
    override fun read(path: String): ByteArray = File(path).readBytes()
    override fun exists(path: String): Boolean = File(path).exists()
    override fun delete(path: String): Boolean = File(path).delete()
    override fun mkdirs(path: String) { File(path).mkdirs() }
    override fun list(path: String): List<String> = File(path).list()?.toList().orEmpty()
    override fun deleteRecursively(path: String) { File(path).deleteRecursively() }
    override fun size(path: String): Long = File(path).length()
    override fun rename(from: String, to: String) {
        val dst = File(to)
        if (dst.exists()) dst.delete()
        check(File(from).renameTo(dst)) { "Cannot move $from to $to" }
    }
    override fun openSink(path: String): ByteSink {
        File(path).parentFile?.mkdirs()
        val out = FileOutputStream(path).buffered(64 * 1024)
        return object : ByteSink {
            override fun write(bytes: ByteArray, offset: Int, length: Int) = out.write(bytes, offset, length)
            override fun close() = out.close()
        }
    }
}

public actual fun platformFileIo(): FileIo = JavaFileIo
