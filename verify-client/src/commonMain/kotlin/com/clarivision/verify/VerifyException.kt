package com.clarivision.verify

import kotlin.time.Duration

/**
 * A request could not be completed. Not a verdict: `failed`, `retake_required` and `expired` are normal
 * [SessionState]s.
 */
public sealed class VerifyException(message: String, cause: Throwable? = null) : Exception(message, cause) {
    /**
     * The server answered with an error status. [code] is its string code (`invalid_upload_token`,
     * `session_expired`, `session_closed`, `not_jpeg`, `image_too_large`...), [errorCode] the Vlens-style
     * number (4001, 4008, 4011, 5001, 5002...) when the server sent one.
     */
    public class Http(
        public val status: Int,
        public val code: String,
        public val errorCode: Int?,
        message: String,
    ) : VerifyException(message) {
        /** The session cannot be used any more (expired, finished, or the token is wrong): start a new one. */
        public val sessionUnusable: Boolean get() = status == 401 || status == 409
    }

    /** The server could not be reached, or sent something unreadable. */
    public class Network(message: String, cause: Throwable?) : VerifyException(message, cause)

    /** The server did not answer within [VerifyOptions.timeout]; the session may still complete later. */
    public class Timeout(public val sessionId: String, public val after: Duration, public val lastStatus: VerificationStatus) :
        VerifyException("Verification $sessionId still $lastStatus after $after")
}
