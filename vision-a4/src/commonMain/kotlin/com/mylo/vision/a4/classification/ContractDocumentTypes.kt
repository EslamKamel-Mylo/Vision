package com.mylo.vision.a4.classification

/**
 * The built-in model: the four documents of a Mylo consumer contract pack.
 *
 * | id | Document | Sheet |
 * |---|---|---|
 * | [KYC] | Know-your-customer form (نموذج اعرف عميلك) | A3 spread, pages 1–2 |
 * | [CONTRACT_1] | Murabaha financing contract, pages 1–2 | A3 spread |
 * | [CONTRACT_2] | Murabaha financing contract, pages 3–4 (signatures, stamp) | A3 spread |
 * | [PROMISSORY_NOTE] | Promissory note (سند إذن) | A4 portrait |
 *
 * Trained by `ContractModelTrainer` (vision-a4 jvmTest) on 84 labelled photos of 20 consumers;
 * leave-one-consumer-out it recognised 84/84 types and 84/84 orientations. Correct pages scored
 * 0.56–0.95 (median 0.95), the closest other type was ≥ 0.15 behind; non-contract pages (a generic
 * letter, one half of a spread, a blank sheet) scored ≤ 0.32. The thresholds sit between the two. A second
 * print run (shaded panels, blank) scored 0.51–0.62 and is confirmed via [EXPECTED_MARGIN] in guided scanning.
 * Retrain (see the trainer's doc) when a form's printed layout changes.
 */
public object ContractDocumentTypes {
    public const val KYC: String = "KYC"
    public const val PROMISSORY_NOTE: String = "PN"
    public const val CONTRACT_1: String = "C1"
    public const val CONTRACT_2: String = "C2"

    /** The order a complete pack is filed in. */
    public val ALL: List<String> = listOf(KYC, CONTRACT_1, CONTRACT_2, PROMISSORY_NOTE)

    public const val MIN_SCORE: Float = 0.45f
    public const val MIN_MARGIN: Float = 0.10f
    /**
     * Lead that suffices to confirm the document the user was asked for. A second print run of the forms
     * (shaded panels, blank fields) scored 0.50–0.62 with leads of 0.07–0.53 over the next type.
     */
    public const val EXPECTED_MARGIN: Float = 0.03f

    public val model: DocumentTypeModel by lazy {
        DocumentTypeModel.decode(MyloContractModelData.TEMPLATES, MIN_SCORE, MIN_MARGIN, EXPECTED_MARGIN)
    }
}
