package com.mylo.vision.a4.ui

import com.mylo.vision.a4.classification.ContractDocumentTypes
import com.mylo.vision.a4.model.ContractScannerError
import com.mylo.vision.a4.model.ContractScannerState
import com.mylo.vision.a4.model.ContractScannerStatus
import com.mylo.vision.a4.model.ScanHint
import com.mylo.vision.i18n.ScannerLanguage
import com.mylo.vision.ui.HintSeverity
import com.mylo.vision.ui.ScanHint as OverlayHint

/** Texts of the contract scanner screens in one [ScannerLanguage]. */
internal class A4Strings(val language: ScannerLanguage) {
    private val ar = language == ScannerLanguage.ARABIC
    private fun t(en: String, arabic: String) = if (ar) arabic else en
    private fun n(value: Int) = language.number(value)

    val cancel get() = t("Cancel", "إلغاء")
    val close get() = t("Close", "إغلاق")
    val flashOn get() = t("Flash on", "الفلاش مُشغّل")
    val flashOff get() = t("Flash off", "الفلاش مُطفأ")
    val review get() = t("Review", "مراجعة")
    val done get() = t("Done", "تم")
    val lastPage get() = t("Last page", "آخر صفحة")
    val discard get() = t("Discard", "تجاهل")
    val tapAgainToDiscard get() = t("Tap again to discard", "اضغط مرة أخرى للتجاهل")
    val finish get() = t("Finish", "إنهاء")
    val noPagesYet get() = t("No pages yet", "لا توجد صفحات بعد")
    val notCropped get() = t("Not cropped: no page outline was found", "لم يتم القص: لم يتم العثور على حدود الصفحة")
    val rotate get() = t("Rotate", "تدوير")
    val retake get() = t("Retake", "إعادة")
    val delete get() = t("Delete", "حذف")
    val add get() = t("Add page", "إضافة صفحة")
    val scan get() = t("Scan", "تصوير")
    val scanned get() = t("Scanned", "تم التصوير")
    val notScannedYet get() = t("Not scanned yet", "لم يتم التصوير بعد")
    val documents get() = t("Documents", "المستندات")
    val pagesTitle get() = t("Pages", "الصفحات")
    val contractTitle get() = t("Contract documents", "مستندات العقد")
    val allDone get() = t("All documents scanned", "تم تصوير كل المستندات")
    val autoRotated get() = t("Turned upright automatically", "تم تعديل الاتجاه تلقائيًا")
    val extraPage get() = t("Extra page", "صفحة إضافية")

    fun stepOf(step: Int, total: Int) = t("Step ${n(step)} of ${n(total)}", "الخطوة ${n(step)} من ${n(total)}")
    fun missing(count: Int) = t("${n(count)} still to scan", "متبقٍ ${n(count)} للتصوير")

    /** Name of a recognised document type (ids of `ContractDocumentTypes`; other ids are shown as is). */
    fun documentName(typeId: String?): String = when (typeId) {
        null -> t("Unrecognised page", "صفحة غير معروفة")
        ContractDocumentTypes.KYC -> t("KYC form", "نموذج اعرف عميلك")
        ContractDocumentTypes.CONTRACT_1 -> t("Contract, pages 1–2", "العقد، الصفحتان ${n(1)}–${n(2)}")
        ContractDocumentTypes.CONTRACT_2 -> t("Contract, pages 3–4", "العقد، الصفحتان ${n(3)}–${n(4)}")
        ContractDocumentTypes.PROMISSORY_NOTE -> t("Promissory note", "سند إذن")
        else -> typeId
    }

    /** Short label for step chips and thumbnails. */
    fun documentShort(typeId: String?): String = when (typeId) {
        null -> "?"
        ContractDocumentTypes.KYC -> "KYC"
        ContractDocumentTypes.CONTRACT_1 -> t("Contract 1–2", "العقد ${n(1)}–${n(2)}")
        ContractDocumentTypes.CONTRACT_2 -> t("Contract 3–4", "العقد ${n(3)}–${n(4)}")
        ContractDocumentTypes.PROMISSORY_NOTE -> t("Note", "سند إذن")
        else -> typeId
    }

    /** How to present [typeId] to the camera. */
    private fun placement(typeId: String): String = when (typeId) {
        ContractDocumentTypes.KYC -> t("Open the KYC form flat and fit the whole sheet in view.", "افتح نموذج اعرف عميلك على سطح مستوٍ وأظهر الورقة كاملة.")
        ContractDocumentTypes.CONTRACT_1 -> t("Open the contract at pages 1–2 and fit the whole sheet in view.", "افتح العقد على الصفحتين ${n(1)}–${n(2)} وأظهر الورقة كاملة.")
        ContractDocumentTypes.CONTRACT_2 -> t("Turn to pages 3–4 (signatures and stamp) and fit the whole sheet in view.", "انتقل إلى الصفحتين ${n(3)}–${n(4)} (التوقيعات والختم) وأظهر الورقة كاملة.")
        ContractDocumentTypes.PROMISSORY_NOTE -> t("Place the promissory note flat. Any orientation works.", "ضع سند الإذن على سطح مستوٍ. أي اتجاه مقبول.")
        else -> t("Fit the whole page in view.", "أظهر الصفحة كاملة.")
    }

    private fun scanTitle(typeId: String) = t("Scan the ${documentNameLower(typeId)}", "صوّر ${documentName(typeId)}")

    /**
     * The descriptive hint for the overlay capsule: what is happening or wrong, and what to do. A recent
     * capture rejection ([rejection]) or the confirmation of a capture ([captured]) takes precedence.
     */
    fun hint(status: ContractScannerStatus, rejection: ContractScannerError?, captured: CapturedNotice?): OverlayHint {
        val expected = status.expectedDocument
        fun info(title: String, detail: String? = null) = OverlayHint(title, detail, HintSeverity.INFO)
        fun warn(title: String, detail: String? = null) = OverlayHint(title, detail, HintSeverity.WARNING)
        fun err(title: String, detail: String? = null) = OverlayHint(title, detail, HintSeverity.ERROR)
        if (rejection != null) return when (rejection) {
            is ContractScannerError.WrongDocument -> rejection.found.let { found ->
                if (found != null) err(t("That was the ${documentNameLower(found)}", "هذا ${documentName(found)}"), t("It wasn't saved. Scan the ${documentNameLower(rejection.expected)} now.", "لم يتم حفظه. صوّر ${documentName(rejection.expected)} الآن."))
                else err(t("This page isn't the ${documentNameLower(rejection.expected)}", "هذه الصفحة ليست ${documentName(rejection.expected)}"), t("It wasn't recognised and wasn't saved. ", "لم يتم التعرّف عليها ولم تُحفظ. ") + placement(rejection.expected)) }
            ContractScannerError.BlurryPhoto -> warn(t("The photo was blurry", "الصورة غير واضحة"), t("Hold the phone still. It will be taken again.", "ثبّت الهاتف وسيُعاد التصوير تلقائيًا."))
            else -> err(t("Couldn't save the page", "تعذّر حفظ الصفحة"), error(rejection))
        }
        if (captured != null && status.state != ContractScannerState.CAPTURING) {
            val next = expected?.let { t("Next: ${documentName(it)}", "التالي: ${documentName(it)}") }
            return info(t("${documentName(captured.typeId)} saved", "تم حفظ ${documentName(captured.typeId)}"), next)
        }
        return when (status.state) {
            ContractScannerState.INITIALIZING -> info(t("Starting camera…", "جارٍ تشغيل الكاميرا…"))
            ContractScannerState.CAPTURING -> info(t("Capturing…", "جارٍ التصوير…"), t("Keep the phone still.", "ثبّت الهاتف."))
            ContractScannerState.PROCESSING -> info(t("Processing…", "جارٍ المعالجة…"))
            ContractScannerState.PAGE_CAPTURED -> info(t("Page captured", "تم تصوير الصفحة"), expected?.let { t("Next: ${documentName(it)}", "التالي: ${documentName(it)}") })
            ContractScannerState.ERROR -> err(t("Scanner error", "خطأ في الماسح"), status.error?.let(::error))
            ContractScannerState.READY_TO_CAPTURE -> info(t("Hold still…", "ثبّت الهاتف…"))
            else -> when (status.hint) {
                ScanHint.WRONG_DOCUMENT -> {
                    val inView = status.documentInView
                    err(
                        if (inView != null) t("This is the ${documentNameLower(inView)}", "هذا ${documentName(inView)}") else t("Wrong document", "مستند غير مطلوب"),
                        expected?.let { t("Put it aside and scan the ${documentNameLower(it)}.", "ضعه جانبًا وصوّر ${documentName(it)}.") },
                    )
                }
                ScanHint.ALL_DOCUMENTS_CAPTURED -> info(allDone, t("Tap Review to check and finish.", "اضغط مراجعة للتحقق والإنهاء."))
                ScanHint.POINT_AT_PAGE, ScanHint.NONE ->
                    if (expected != null) info(scanTitle(expected), placement(expected))
                    else info(t("Point the camera at a page", "وجّه الكاميرا نحو الصفحة"), t("Fit the whole page in view.", "أظهر الصفحة كاملة."))
                ScanHint.HOLD_STILL -> info(t("Hold still", "ثبّت الهاتف"), expected?.let { t("Scanning the ${documentNameLower(it)}…", "جارٍ تصوير ${documentName(it)}…") })
                ScanHint.MOVE_CLOSER -> warn(t("Move closer", "اقترب أكثر"), t("The sheet should fill more of the screen.", "يجب أن تملأ الورقة مساحة أكبر من الشاشة."))
                ScanHint.SHOW_WHOLE_PAGE -> warn(t("Part of the sheet is cut off", "جزء من الورقة خارج الشاشة"), t("Keep all four corners inside the screen.", "اجعل الأركان الأربعة داخل الشاشة."))
                ScanHint.IMPROVE_FOCUS -> warn(t("The text is blurry", "النص غير واضح"), t("Hold steady, or move back a little so the camera can focus.", "ثبّت الهاتف، أو ابتعد قليلًا حتى تتمكن الكاميرا من التركيز."))
                ScanHint.MORE_LIGHT -> warn(t("Too dark", "الإضاءة ضعيفة"), t("Move somewhere brighter, or turn on the flash.", "انتقل إلى مكان أكثر إضاءة، أو شغّل الفلاش."))
                ScanHint.LESS_LIGHT -> warn(t("Too bright", "الإضاءة قوية جدًا"), t("Keep direct light off the page.", "أبعد الضوء المباشر عن الصفحة."))
                ScanHint.AVOID_GLARE -> warn(t("Glare on the page", "انعكاس ضوء على الصفحة"), t("Tilt the phone slightly or move away from the lamp.", "أمِل الهاتف قليلًا أو ابتعد عن مصدر الضوء."))
                ScanHint.AVOID_SHADOW -> warn(t("Shadow on the page", "ظل على الصفحة"), t("Change the angle so your phone doesn't shade the page.", "غيّر الزاوية حتى لا يُلقي الهاتف ظلًا على الصفحة."))
                ScanHint.NEXT_PAGE -> info(t("Page saved", "تم حفظ الصفحة"), expected?.let { t("Now place the ${documentNameLower(it)}.", "ضع الآن ${documentName(it)}.") } ?: t("Place the next page.", "ضع الصفحة التالية."))
                ScanHint.MAX_PAGES_REACHED -> warn(t("Maximum number of pages reached", "تم الوصول إلى الحد الأقصى لعدد الصفحات"))
            }
        }
    }

    private fun documentNameLower(id: String) = if (ar) documentName(id) else when (id) {
        ContractDocumentTypes.KYC -> "KYC form"
        else -> documentName(id).replaceFirstChar { it.lowercase() }
    }

    fun number(value: Int) = n(value)
    fun page(index: Int) = t("Page ${n(index)}", "صفحة ${n(index)}")
    fun retaking(name: String) = t("Retaking: $name", "إعادة تصوير: $name")
    fun retakingPage(index: Int) = t("Retaking page ${n(index)}", "إعادة تصوير الصفحة ${n(index)}")
    fun pagesCounter(count: Int, pending: Int) =
        if (pending > 0) t("Pages: ${n(count)} (+${n(pending)} processing)", "الصفحات: ${n(count)} (+${n(pending)} قيد المعالجة)")
        else t("Pages: ${n(count)}", "الصفحات: ${n(count)}")

    /** "3 pages" with Arabic plural forms (صفحة واحدة، صفحتان، ٣ صفحات، ١١ صفحة). */
    fun pageCount(count: Int): String = if (!ar) "$count page${if (count == 1) "" else "s"}" else when {
        count == 0 -> "لا توجد صفحات"
        count == 1 -> "صفحة واحدة"
        count == 2 -> "صفحتان"
        count % 100 in 3..10 -> "${n(count)} صفحات"
        else -> "${n(count)} صفحة"
    }

    /** Short, human description of a page's quality problems ("Low resolution, glare"). */
    fun quality(issues: Collection<com.mylo.vision.a4.model.PageQualityIssue>): String = issues.joinToString(if (ar) "، " else ", ") { issue ->
        when (issue) {
            com.mylo.vision.a4.model.PageQualityIssue.BLURRY -> t("Blurry", "غير واضحة")
            com.mylo.vision.a4.model.PageQualityIssue.TOO_DARK -> t("Too dark", "مظلمة")
            com.mylo.vision.a4.model.PageQualityIssue.TOO_BRIGHT -> t("Too bright", "ساطعة جدًا")
            com.mylo.vision.a4.model.PageQualityIssue.LOW_CONTRAST -> t("Faint", "باهتة")
            com.mylo.vision.a4.model.PageQualityIssue.GLARE -> t("Glare", "انعكاس ضوء")
            com.mylo.vision.a4.model.PageQualityIssue.SHADOW -> t("Shadow", "ظل")
            com.mylo.vision.a4.model.PageQualityIssue.INCOMPLETE -> t("Page cut off", "الصفحة غير كاملة")
            com.mylo.vision.a4.model.PageQualityIssue.LOW_RESOLUTION -> t("Low resolution", "دقة منخفضة")
        }
    }

    /** One-line guidance (kept for the public `guidance()` helper). */
    fun guidance(status: ContractScannerStatus): String = hint(status, null, null).let { h -> h.title }

    /** User-facing text for [error] ([ContractScannerError.message] stays English, for logs). */
    fun error(error: ContractScannerError): String = when (error) {
        is ContractScannerError.WrongDocument -> error.found.let { found ->
            if (found != null) t("That was the ${documentNameLower(found)}, not the ${documentNameLower(error.expected)}.", "هذا ${documentName(found)} وليس ${documentName(error.expected)}.")
            else t("The page isn't the ${documentNameLower(error.expected)}.", "الصفحة ليست ${documentName(error.expected)}.") }
        else -> if (!ar) error.message else when (error) {
            ContractScannerError.PermissionDenied -> "لم يتم السماح باستخدام الكاميرا"
            is ContractScannerError.CameraUnavailable -> "الكاميرا غير متاحة"
            is ContractScannerError.CaptureFailed -> "تعذّر التقاط الصورة"
            is ContractScannerError.ProcessingFailed -> "تعذّرت معالجة الصفحة"
            ContractScannerError.BlurryPhoto -> "الصورة غير واضحة، ثبّت الهاتف"
            is ContractScannerError.StorageFailed -> "تعذّر حفظ الصفحة"
            ContractScannerError.MaxPagesReached -> "تم الوصول إلى الحد الأقصى لعدد الصفحات"
            ContractScannerError.SessionClosed -> "انتهت جلسة المسح"
            else -> error.message
        }
    }
}

/** A page that was just saved (shown briefly in the capsule). */
internal class CapturedNotice(val typeId: String?)
