package com.mylo.vision.a4.ui

import com.mylo.vision.a4.classification.ContractDocumentTypes
import com.mylo.vision.a4.model.ContractScannerError
import com.mylo.vision.a4.model.ContractScannerState
import com.mylo.vision.a4.model.ContractScannerStatus
import com.mylo.vision.a4.model.ScanHint
import com.mylo.vision.i18n.ScannerLanguage

/** Texts of the contract scanner screens in one [ScannerLanguage]. */
internal class A4Strings(val language: ScannerLanguage) {
    private val ar = language == ScannerLanguage.ARABIC
    private fun t(en: String, arabic: String) = if (ar) arabic else en
    private fun n(value: Int) = language.number(value)

    val cancel get() = t("Cancel", "إلغاء")
    val flashOn get() = t("Flash on", "الفلاش مُشغّل")
    val flashOff get() = t("Flash off", "الفلاش مُطفأ")
    val review get() = t("Review", "مراجعة")
    val lastPage get() = t("Last page", "آخر صفحة")
    val discard get() = t("Discard", "تجاهل")
    val tapAgainToDiscard get() = t("Tap again to discard", "اضغط مرة أخرى للتجاهل")
    val finish get() = t("Finish", "إنهاء")
    val noPagesYet get() = t("No pages yet", "لا توجد صفحات بعد")
    val notCropped get() = t("Not cropped: no page outline was found", "لم يتم القص: لم يتم العثور على حدود الصفحة")
    val rotate get() = t("Rotate", "تدوير")
    val retake get() = t("Retake", "إعادة التصوير")
    val delete get() = t("Delete", "حذف")
    val add get() = t("+ Add", "+ إضافة")

    /** Name of a recognised document type (ids of `ContractDocumentTypes`; other ids are shown as is). */
    fun documentName(typeId: String?): String = when (typeId) {
        null -> t("Unrecognised page", "صفحة غير معروفة")
        ContractDocumentTypes.KYC -> t("KYC form", "نموذج اعرف عميلك")
        ContractDocumentTypes.CONTRACT_1 -> t("Contract p. 1–2", "العقد ص ${n(1)}–${n(2)}")
        ContractDocumentTypes.CONTRACT_2 -> t("Contract p. 3–4", "العقد ص ${n(3)}–${n(4)}")
        ContractDocumentTypes.PROMISSORY_NOTE -> t("Promissory note", "سند إذن")
        else -> typeId
    }

    /** Short label for thumbnails and checklist chips. */
    fun documentShort(typeId: String?): String = when (typeId) {
        null -> "?"
        ContractDocumentTypes.KYC -> "KYC"
        ContractDocumentTypes.CONTRACT_1 -> t("Contract 1", "العقد ${n(1)}")
        ContractDocumentTypes.CONTRACT_2 -> t("Contract 2", "العقد ${n(2)}")
        ContractDocumentTypes.PROMISSORY_NOTE -> t("Note", "سند إذن")
        else -> typeId
    }

    fun captured(typeId: String?) =
        if (typeId == null) t("Page captured (not recognised)", "تم تصوير الصفحة (غير معروفة)")
        else t("Captured: ${documentName(typeId)}", "تم تصوير: ${documentName(typeId)}")

    val autoRotated get() = t("Turned upright automatically", "تم تعديل الاتجاه تلقائيًا")

    fun number(value: Int) = n(value)
    fun page(index: Int) = t("Page ${n(index)}", "صفحة ${n(index)}")
    fun retaking(index: Int) = t("Retaking page ${n(index)}", "إعادة تصوير الصفحة ${n(index)}")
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

    fun quality(issues: Collection<Any>): String =
        t("Quality: ${issues.joinToString { it.toString().lowercase().replace('_', ' ') }}", "الجودة منخفضة")

    fun guidance(status: ContractScannerStatus): String = when (status.state) {
        ContractScannerState.INITIALIZING -> t("Starting camera…", "جارٍ تشغيل الكاميرا…")
        ContractScannerState.CAPTURING -> t("Capturing…", "جارٍ التصوير…")
        ContractScannerState.PROCESSING -> t("Processing page…", "جارٍ معالجة الصفحة…")
        ContractScannerState.PAGE_CAPTURED -> t("Page captured. Place the next page.", "تم تصوير الصفحة. ضع الصفحة التالية.")
        ContractScannerState.READY_TO_CAPTURE -> t("Hold still…", "ثبّت الهاتف…")
        ContractScannerState.ERROR -> t("Scanner error", "خطأ في الماسح")
        else -> when (status.hint) {
            ScanHint.POINT_AT_PAGE, ScanHint.NONE -> t("Point the camera at an A4 page", "وجّه الكاميرا نحو صفحة A4")
            ScanHint.MOVE_CLOSER -> t("Move closer to the page", "اقترب أكثر من الصفحة")
            ScanHint.SHOW_WHOLE_PAGE -> t("Show the whole page, including all four corners", "أظهر الصفحة كاملة بأركانها الأربعة")
            ScanHint.HOLD_STILL -> t("Hold still", "ثبّت الهاتف")
            ScanHint.IMPROVE_FOCUS -> t("Hold steady so the text is sharp", "ثبّت الهاتف حتى يظهر النص بوضوح")
            ScanHint.MORE_LIGHT -> t("More light needed", "يلزم ضوء أكثر")
            ScanHint.LESS_LIGHT -> t("Too bright: reduce the light", "الإضاءة قوية جدًا: قلّل الضوء")
            ScanHint.AVOID_GLARE -> t("Glare on the page: tilt the phone slightly", "انعكاس ضوء على الصفحة: أمِل الهاتف قليلًا")
            ScanHint.AVOID_SHADOW -> t("Shadow on the page: change the angle or light", "ظل على الصفحة: غيّر الزاوية أو الإضاءة")
            ScanHint.NEXT_PAGE -> t("Page captured. Turn to the next page.", "تم تصوير الصفحة. انتقل إلى الصفحة التالية.")
            ScanHint.MAX_PAGES_REACHED -> t("Maximum number of pages reached", "تم الوصول إلى الحد الأقصى لعدد الصفحات")
        }
    }

    /** User-facing text for [error] ([ContractScannerError.message] stays English, for logs). */
    fun error(error: ContractScannerError): String = if (!ar) error.message else when (error) {
        ContractScannerError.PermissionDenied -> "لم يتم السماح باستخدام الكاميرا"
        is ContractScannerError.CameraUnavailable -> "الكاميرا غير متاحة"
        is ContractScannerError.CaptureFailed -> "تعذّر التقاط الصورة"
        is ContractScannerError.ProcessingFailed -> "تعذّرت معالجة الصفحة"
        is ContractScannerError.StorageFailed -> "تعذّر حفظ الصفحة"
        ContractScannerError.MaxPagesReached -> "تم الوصول إلى الحد الأقصى لعدد الصفحات"
        ContractScannerError.SessionClosed -> "انتهت جلسة المسح"
    }
}
