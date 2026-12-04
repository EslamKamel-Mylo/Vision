package com.clarivision.verify

import kotlinx.cinterop.ExperimentalForeignApi
import kotlinx.cinterop.addressOf
import kotlinx.cinterop.usePinned
import platform.Foundation.NSData
import platform.posix.memcpy

/** Swift: `ClariVisionVerifyClient_iosKt.createVerifyClient(baseUrl:)`, default [VerifyOptions] (Swift has no default arguments). */
public fun createVerifyClient(baseUrl: String): ClariVisionVerifyClient = ClariVisionVerifyClient(baseUrl)

/**
 * Swift entry point: `try await client.verify(frontJpeg: data, backJpeg: data) { status in ... }`.
 * [onStatus] may be called off the main thread.
 */
@Throws(VerifyException::class, kotlin.coroutines.cancellation.CancellationException::class)
public suspend fun ClariVisionVerifyClient.verify(
    frontJpeg: NSData,
    backJpeg: NSData,
    onStatus: (VerificationStatus) -> Unit,
): VerificationResult = verify(frontJpeg.toByteArray(), backJpeg.toByteArray(), onStatus)

@OptIn(ExperimentalForeignApi::class)
internal fun NSData.toByteArray(): ByteArray {
    val size = length.toInt()
    val out = ByteArray(size)
    if (size > 0) out.usePinned { memcpy(it.addressOf(0), bytes, length) }
    return out
}
