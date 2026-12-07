package com.clarivision.verify

import kotlinx.cinterop.ExperimentalForeignApi
import kotlinx.cinterop.addressOf
import kotlinx.cinterop.usePinned
import platform.Foundation.NSData
import platform.posix.memcpy

/** Swift: `ClariVisionVerifyClient_iosKt.createVerifyClient(baseUrl:)`, default [VerifyOptions] (Swift has no default arguments). */
public fun createVerifyClient(baseUrl: String): ClariVisionVerifyClient = ClariVisionVerifyClient(baseUrl)

/**
 * Swift: `ClariVisionVerifyClient_iosKt.createCompanyClient(baseUrl:apiKey:)`. Debug/demo stand-in for a
 * backend only: never ship an API key in an app.
 */
public fun createCompanyClient(baseUrl: String, apiKey: String): ClariVisionCompanyClient = ClariVisionCompanyClient(baseUrl, apiKey)

/**
 * Swift entry point: `try await client.verify(session: s, frontJpeg: data, backJpeg: data) { status in ... }`.
 * [onStatus] may be called off the main thread.
 */
@Throws(VerifyException::class, kotlin.coroutines.cancellation.CancellationException::class)
public suspend fun ClariVisionVerifyClient.verify(
    session: VerifySession,
    frontJpeg: NSData,
    backJpeg: NSData,
    onStatus: (VerificationStatus) -> Unit,
): SessionState = verify(session, frontJpeg.toByteArray(), backJpeg.toByteArray(), onStatus)

/** Swift: `try await client.retake(session: s, side: .front, jpegData: data) { status in ... }`. */
@Throws(VerifyException::class, kotlin.coroutines.cancellation.CancellationException::class)
public suspend fun ClariVisionVerifyClient.retake(
    session: VerifySession,
    side: VerifySide,
    jpegData: NSData,
    onStatus: (VerificationStatus) -> Unit,
): SessionState = retake(session, side, jpegData.toByteArray(), onStatus)

@OptIn(ExperimentalForeignApi::class)
internal fun NSData.toByteArray(): ByteArray {
    val size = length.toInt()
    val out = ByteArray(size)
    if (size > 0) out.usePinned { memcpy(it.addressOf(0), bytes, length) }
    return out
}
