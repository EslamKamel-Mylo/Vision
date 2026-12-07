package com.mylo.vision.sample.nid

import com.clarivision.verify.EgyptianNationalId
import com.clarivision.verify.VerificationResult
import com.clarivision.verify.VerificationStatus
import com.clarivision.verify.VerifiedField
import com.clarivision.verify.VerifySide
import java.util.Calendar

/** The overall answer, most severe last. */
internal enum class Verdict { VERIFIED, REVIEW, REJECTED }

/** One line of the checklist: passed, failed, or not checked (server did not say). */
internal data class NidCheck(val title: String, val passed: Boolean?, val detail: String)

internal enum class FieldFlag { OK, REVIEW, INVALID, UNREADABLE }

internal data class NidField(val side: VerifySide, val label: String, val value: String?, val confidence: Float, val flag: FieldFlag)

/**
 * A finished verification in the form the result screen shows: verdict, who the card belongs to (with
 * what the ID number itself encodes), a checklist, and every field read. Built once, off the UI.
 */
internal data class NidReport(
    val sessionId: String,
    val verdict: Verdict,
    val headline: String,
    val message: String,
    val holderName: String?,
    val nationalId: EgyptianNationalId?,
    /** The number as read, when it could not be decoded. */
    val rawNationalId: String?,
    val age: Int?,
    val checks: List<NidCheck>,
    val fields: List<NidField>,
) {
    companion object {
        /** A session that ended without a verdict (failed / expired): the phone knows only why. */
        fun rejected(sessionId: String, message: String) = NidReport(
            sessionId = sessionId, verdict = Verdict.REJECTED, headline = "Not verified", message = message,
            holderName = null, nationalId = null, rawNationalId = null, age = null, checks = emptyList(), fields = emptyList(),
        )

        /** From the full result, which only the company backend can read (here: DemoBackend). */
        fun from(r: VerificationResult): NidReport {
            if (r.status != VerificationStatus.DONE) {
                val reason = r.error?.let { e -> e.message.ifBlank { "Error ${e.code}" } }
                return rejected(r.id, reason ?: "The server could not process this card.")
            }

            val idField = r.fields(VerifySide.FRONT)["national_id"] ?: r.fields(VerifySide.BACK)["national_id"]
            val id = EgyptianNationalId.parse(idField?.value)
            val fields = VerifySide.entries.flatMap { side -> r.fields(side).values.map { it.toUi(side) } }
            val checks = buildList {
                add(sideCheck(r, VerifySide.FRONT))
                add(sideCheck(r, VerifySide.BACK))
                add(
                    when {
                        idField?.value == null -> NidCheck("ID number", if (fields.isEmpty()) null else false, if (fields.isEmpty()) "Not read by this server" else "Could not be read")
                        idField.valid == false -> NidCheck("ID number", false, "Check digit does not match")
                        id == null -> NidCheck("ID number", false, "Not a valid 14-digit number")
                        else -> NidCheck("ID number", true, if (idField.valid == true) "Valid, check digit matches" else "Well-formed")
                    },
                )
                if (fields.isNotEmpty()) {
                    val weak = fields.count { it.flag != FieldFlag.OK }
                    add(NidCheck("Text fields", weak == 0, if (weak == 0) "All ${fields.size} read with confidence" else "$weak of ${fields.size} need a look"))
                }
            }
            val verdict = when {
                checks.any { it.passed == false } || r.needsReview -> Verdict.REVIEW
                else -> Verdict.VERIFIED
            }
            return NidReport(
                sessionId = r.id,
                verdict = verdict,
                headline = if (verdict == Verdict.VERIFIED) "Identity verified" else "Needs review",
                message = if (verdict == Verdict.VERIFIED) "" else "A person should look at the highlighted items.",
                holderName = r.fields(VerifySide.FRONT)["name"]?.value,
                nationalId = id,
                rawNationalId = idField?.value?.takeIf { id == null },
                age = id?.let { today().let { (y, m, d) -> it.ageOn(y, m, d) } },
                checks = checks,
                fields = fields,
            )
        }

        private fun sideCheck(r: VerificationResult, side: VerifySide): NidCheck {
            val name = if (side == VerifySide.FRONT) "Front side" else "Back side"
            val s = r.side(side) ?: return NidCheck(name, null, "Not reported")
            return when (s.detectedSide) {
                side.wire -> NidCheck(name, true, "Recognised")
                null, "unknown" -> NidCheck(name, false, "Layout not recognised")
                else -> NidCheck(name, false, "Looks like the ${s.detectedSide} side")
            }
        }

        private fun VerifiedField.toUi(side: VerifySide) = NidField(
            side = side,
            label = fieldLabel(name),
            value = value,
            confidence = confidence.toFloat(),
            flag = when {
                value == null -> FieldFlag.UNREADABLE
                valid == false -> FieldFlag.INVALID
                needsReview -> FieldFlag.REVIEW
                else -> FieldFlag.OK
            },
        )

        private fun today(): Triple<Int, Int, Int> = Calendar.getInstance().let {
            Triple(it.get(Calendar.YEAR), it.get(Calendar.MONTH) + 1, it.get(Calendar.DAY_OF_MONTH))
        }
    }
}

private val FIELD_LABELS = mapOf(
    "national_id" to "National ID", "name" to "Name", "address" to "Address", "issue_date" to "Issue date",
    "expiry_date" to "Expiry date", "job" to "Job", "gender" to "Gender", "religion" to "Religion",
    "marital_status" to "Marital status", "birth_date" to "Birth date",
)

internal fun fieldLabel(name: String) = FIELD_LABELS[name] ?: name.replace('_', ' ').replaceFirstChar { it.uppercase() }
