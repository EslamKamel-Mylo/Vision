package com.clarivision.verify

import com.clarivision.verify.generated.model.SessionOut
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.booleanOrNull
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.doubleOrNull
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive

/** Where a verification session is. Unknown server values map to [UNKNOWN] instead of failing. */
public enum class VerificationStatus(public val wire: String) {
    AWAITING_IMAGES("awaiting_images"),
    PROCESSING("processing"),
    DONE("done"),
    FAILED("failed"),
    UNKNOWN("unknown");

    /** The server will not change it any more. */
    public val isFinal: Boolean get() = this == DONE || this == FAILED

    public companion object {
        public fun fromWire(value: String?): VerificationStatus = entries.firstOrNull { it.wire == value } ?: UNKNOWN
    }
}

public enum class VerifySide(public val wire: String) { FRONT("front"), BACK("back") }

/**
 * One verification session as the server returned it.
 *
 * [session] is the generated model (spec-typed core); [front] / [back] / [crossChecks] are read from
 * the raw JSON so OCR fields reach the app even before the spec (and so this client) is regenerated.
 */
public class VerificationResult internal constructor(
    public val id: String,
    public val status: VerificationStatus,
    /** The generated model, for anything not surfaced below (timestamps, upload sizes). */
    public val session: SessionOut?,
    public val front: SideResult?,
    public val back: SideResult?,
    /** `result.cross_checks` (front vs back consistency), as sent; null until the server adds it. */
    public val crossChecks: JsonObject?,
    public val error: VerifyError?,
    /** The whole response body. */
    public val raw: JsonObject,
) {
    public fun side(side: VerifySide): SideResult? = if (side == VerifySide.FRONT) front else back

    /** Fields read from [side], by name (`national_id`, `name`, `address`, `issue_date`, ...). */
    public fun fields(side: VerifySide): Map<String, VerifiedField> = side(side)?.fields.orEmpty()

    /** Any field (either side) the server flagged for a person to check. */
    public val needsReview: Boolean
        get() = listOfNotNull(front, back).any { s -> s.fields.values.any { it.needsReview } }

    override fun toString(): String = "VerificationResult(id=$id, status=$status, error=$error)"

    internal companion object {
        fun fromJson(json: JsonObject): VerificationResult {
            val session = runCatching { VerifyJson.decodeFromJsonElement(SessionOut.serializer(), json) }.getOrNull()
            val result = json["result"].objectOrNull()
            return VerificationResult(
                id = json["id"]?.jsonPrimitive?.contentOrNull ?: error("response has no session id"),
                status = VerificationStatus.fromWire(json["status"].stringOrNull()),
                session = session,
                front = result?.get("front").objectOrNull()?.let(SideResult::fromJson),
                back = result?.get("back").objectOrNull()?.let(SideResult::fromJson),
                crossChecks = result?.get("cross_checks").objectOrNull(),
                error = json["error"].objectOrNull()?.let {
                    VerifyError(
                        code = it["code"].stringOrNull() ?: "unknown",
                        message = it["message"].stringOrNull() ?: "",
                        side = it["side"].stringOrNull()?.let { s -> VerifySide.entries.firstOrNull { e -> e.wire == s } },
                    )
                },
                raw = json,
            )
        }
    }
}

/** What the server found on one side of the card. */
public class SideResult internal constructor(
    /** Side recognised from the card layout: `front`, `back` or `unknown`. */
    public val detectedSide: String?,
    /** 0..1, outline geometry and layout combined. */
    public val confidence: Double?,
    /** `contour` (card found and straightened) or `full_frame` (the photo was already the card). */
    public val method: String?,
    /** The card was upside down and has been turned. */
    public val flipped: Boolean,
    /** OCR fields by name, in server order. Empty until the server reads fields. */
    public val fields: Map<String, VerifiedField>,
    public val raw: JsonObject,
) {
    /** [fields] in server order (Swift dictionaries do not keep it). */
    public val fieldList: List<VerifiedField> get() = fields.values.toList()

    internal companion object {
        fun fromJson(json: JsonObject) = SideResult(
            detectedSide = json["side"].stringOrNull(),
            confidence = json["confidence"].doubleOrNull(),
            method = json["method"].stringOrNull(),
            flipped = json["flipped"].booleanOrNull() ?: false,
            fields = json["fields"].objectOrNull()?.entries?.mapNotNull { (name, value) ->
                value.objectOrNull()?.let { name to VerifiedField.fromJson(name, it) }
            }?.toMap().orEmpty(),
            raw = json,
        )
    }
}

/** One field read by the server's OCR (`ocr/field.py` there). */
public class VerifiedField internal constructor(
    public val name: String,
    /** Normalised text (Western digits for numbers, Arabic text as read); null when unreadable. */
    public val value: String?,
    /** 0..1 from the reader. */
    public val confidence: Double,
    /** null when the field has no rules; else whether they passed (e.g. ID number check digit). */
    public val valid: Boolean?,
    /** The server wants a person to check it (low confidence, failed rules or unreadable). */
    public val needsReview: Boolean,
    /** Field-specific extras (parsed birth date, per-check results, ...), as sent. */
    public val details: JsonObject,
) {
    override fun toString(): String = "VerifiedField($name=$value, confidence=$confidence, valid=$valid, needsReview=$needsReview)"

    internal companion object {
        fun fromJson(name: String, json: JsonObject): VerifiedField {
            val value = json["value"].stringOrNull()
            val confidence = json["confidence"].doubleOrNull() ?: 0.0
            val valid = json["valid"].booleanOrNull()
            return VerifiedField(
                name = name,
                value = value,
                confidence = confidence,
                valid = valid,
                needsReview = json["needs_review"].booleanOrNull() ?: (value == null || valid == false),
                details = json["details"].objectOrNull() ?: JsonObject(emptyMap()),
            )
        }
    }
}

/** Why the server could not verify the card (status `failed`). */
public data class VerifyError(val code: String, val message: String, val side: VerifySide?)

private fun JsonElement?.objectOrNull(): JsonObject? = this as? JsonObject
private fun JsonElement?.primitiveOrNull(): JsonPrimitive? = (this as? JsonPrimitive)?.takeUnless { it is JsonNull }
private fun JsonElement?.stringOrNull(): String? = primitiveOrNull()?.contentOrNull
private fun JsonElement?.doubleOrNull(): Double? = primitiveOrNull()?.doubleOrNull
private fun JsonElement?.booleanOrNull(): Boolean? = primitiveOrNull()?.booleanOrNull
