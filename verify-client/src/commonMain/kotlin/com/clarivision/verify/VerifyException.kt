package com.clarivision.verify

import kotlin.time.Duration

/** A verification could not be completed (not a `failed` verdict: that is a normal [VerificationResult]). */
public sealed class VerifyException(message: String, cause: Throwable? = null) : Exception(message, cause) {
    /** The server answered with an error status; [code] is its `ErrorOut.code` (e.g. `not_jpeg`, `image_too_large`). */
    public class Http(public val status: Int, public val code: String, message: String) : VerifyException(message)

    /** The server could not be reached, or sent something unreadable. */
    public class Network(message: String, cause: Throwable?) : VerifyException(message, cause)

    /** The server did not finish within [VerifyOptions.timeout]; the session may still complete later. */
    public class Timeout(public val sessionId: String, public val after: Duration, public val lastStatus: VerificationStatus) :
        VerifyException("Verification $sessionId still $lastStatus after $after")
}
