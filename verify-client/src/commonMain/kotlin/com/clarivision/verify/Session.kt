package com.clarivision.verify

import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.booleanOrNull
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.intOrNull

/** Where a verification session is. Unknown server values map to [UNKNOWN] instead of failing. */
public enum class VerificationStatus(public val wire: String, internal val progress: Int) {
    AWAITING_IMAGES("awaiting_images", 0),
    PROCESSING("processing", 1),
    /** A photo problem ([SessionState.error]): photograph [SessionState.retakeSides] again, same session. */
    RETAKE_REQUIRED("retake_required", 2),
    /** Verified. Your backend reads the result (and is charged for it). */
    DONE("done", 3),
    /** Final: card rejected, attempts used up, or an internal error. Your backend starts a new session. */
    FAILED("failed", 3),
    /** Final: not finished in time (30 minutes). Your backend starts a new session. */
    EXPIRED("expired", 3),
    UNKNOWN("unknown", 4); // a status newer than this client: taken as the latest news

    /** The server will not change it any more. */
    public val isFinal: Boolean get() = this == DONE || this == FAILED || this == EXPIRED

    public companion object {
        public fun fromWire(value: String?): VerificationStatus = entries.firstOrNull { it.wire == value } ?: UNKNOWN
    }
}

public enum class VerifySide(public val wire: String) {
    FRONT("front"),
    BACK("back");

    internal companion object {
        fun fromWire(value: String?): VerifySide? = entries.firstOrNull { it.wire == value }
    }
}

/**
 * What the app gets from its backend to run one verification: the session id and its upload token.
 * The token can only upload this session's images and read its status. Never put an API key in an app.
 */
public data class VerifySession(
    val sessionId: String,
    val uploadToken: String,
    /** ISO-8601; after it, uploads are refused with `session_expired`. */
    val expiresAt: String? = null,
    /** Processing runs allowed before photo problems end the session (4003). */
    val maxAttempts: Int? = null,
) {
    override fun toString(): String = "VerifySession($sessionId, expiresAt=$expiresAt)" // keeps the token out of logs
}

/**
 * Why the server could not verify the card, or asks for a retake. [code] is the Vlens-style number:
 * - retake (status `retake_required`): 3011 card not detected, 5007 wrong side, 5001 unreadable file,
 *   5009 cropped, 5006 blurred, 5100 glare, 6125 / 6126 front / back fields not readable;
 * - final (status `failed`): 4003 exceeded number of trials, 3010 document expired, 3101 ID number mismatch,
 *   5000 general error; status `expired`: 4008.
 *
 * [key] is the server's string code (`blurred_image`...), sent to your backend only.
 */
public data class VerifyError(val code: Int, val message: String, val side: VerifySide?, val key: String? = null)

/**
 * A session as the phone sees it: progress and an error code, never what was read from the card.
 */
public class SessionState internal constructor(
    public val sessionId: String,
    public val status: VerificationStatus,
    public val frontUploaded: Boolean,
    public val backUploaded: Boolean,
    /** Processing runs so far. */
    public val attempts: Int,
    public val attemptsLeft: Int,
    public val expiresAt: String?,
    public val error: VerifyError?,
) {
    /** With [VerificationStatus.RETAKE_REQUIRED]: the sides to photograph again (both when the server names none). */
    public val retakeSides: List<VerifySide>
        get() = when {
            status != VerificationStatus.RETAKE_REQUIRED -> emptyList()
            error?.side != null -> listOf(error.side)
            else -> VerifySide.entries
        }

    override fun toString(): String =
        "SessionState($sessionId, $status, attempts=$attempts/${attempts + attemptsLeft}, error=$error)"

    internal companion object {
        /** From the raw JSON (the generated `SessionStatusOut` documents it): unknown statuses stay readable. */
        fun fromJson(json: JsonObject): SessionState {
            fun str(key: String) = (json[key] as? JsonPrimitive)?.contentOrNull
            fun int(key: String) = (json[key] as? JsonPrimitive)?.intOrNull
            fun bool(key: String) = (json[key] as? JsonPrimitive)?.booleanOrNull ?: false
            return SessionState(
                sessionId = str("session_id") ?: error("response has no session_id"),
                status = VerificationStatus.fromWire(str("status")),
                frontUploaded = bool("front_uploaded"),
                backUploaded = bool("back_uploaded"),
                attempts = int("attempts") ?: 0,
                attemptsLeft = int("attempts_left") ?: 0,
                expiresAt = str("expires_at"),
                error = int("error_code")?.let { VerifyError(it, str("error_message").orEmpty(), VerifySide.fromWire(str("error_side"))) },
            )
        }
    }
}
