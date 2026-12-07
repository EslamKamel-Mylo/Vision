package com.clarivision.verify

/**
 * What an Egyptian national ID number says about its holder, read on the device from the 14 digits:
 *
 * ```
 * 2 990115 01 2345 6
 * │ │      │  │  │ └ check digit
 * │ │      │  │  └── 13th digit: odd = male, even = female
 * │ │      │  └───── serial
 * │ │      └──────── governorate of birth registration
 * │ └─────────────── birth date YYMMDD
 * └───────────────── century (2 = 1900s, 3 = 2000s)
 * ```
 *
 * Use it to show what the server read in a readable form and to compare the number against the other
 * fields; the server's `national_id.valid` stays the authority on the check digit.
 * Swift: `EgyptianNationalId.companion.parse(value:)`.
 */
public class EgyptianNationalId private constructor(
    /** The 14 digits, Western numerals. */
    public val digits: String,
    public val birthYear: Int,
    public val birthMonth: Int,
    public val birthDay: Int,
    public val isMale: Boolean,
    /** Two-digit code, e.g. `01` for Cairo, `88` for births registered abroad. */
    public val governorateCode: String,
) {
    /** English governorate name, or null for a code this table does not know. */
    public val governorate: String? get() = GOVERNORATES[governorateCode]

    /** `2 990115 01 2345 6`: the groups above, for display. */
    public val formatted: String
        get() = "${digits[0]} ${digits.substring(1, 7)} ${digits.substring(7, 9)} ${digits.substring(9, 13)} ${digits[13]}"

    /** ISO date of birth, `1999-01-15`. */
    public val birthDateIso: String
        get() = "$birthYear-${birthMonth.pad()}-${birthDay.pad()}"

    /** Whole years on the given day (the caller supplies today, so this stays free of a clock). */
    public fun ageOn(year: Int, month: Int, day: Int): Int {
        val hadBirthday = month > birthMonth || (month == birthMonth && day >= birthDay)
        return year - birthYear - if (hadBirthday) 0 else 1
    }

    override fun toString(): String = "EgyptianNationalId(${digits.take(1)}…, born $birthYear, ${governorate ?: governorateCode})"

    public companion object {
        /**
         * Reads [value] (spaces, dashes and Arabic-Indic digits allowed). Null when it is not 14
         * digits, the century is not 2 or 3, or the birth date is not a real date.
         */
        public fun parse(value: String?): EgyptianNationalId? {
            val digits = value?.mapNotNull(::westernDigit)?.joinToString("") ?: return null
            if (digits.length != 14 || value.any { !it.isWhitespace() && it != '-' && westernDigit(it) == null }) return null
            val century = when (digits[0]) { '2' -> 1900; '3' -> 2000; else -> return null }
            val year = century + digits.substring(1, 3).toInt()
            val month = digits.substring(3, 5).toInt()
            val day = digits.substring(5, 7).toInt()
            if (month !in 1..12 || day !in 1..daysIn(year, month)) return null
            return EgyptianNationalId(
                digits = digits,
                birthYear = year,
                birthMonth = month,
                birthDay = day,
                isMale = digits[12].digitToInt() % 2 == 1,
                governorateCode = digits.substring(7, 9),
            )
        }

        private fun westernDigit(c: Char): Char? = when (c) {
            in '0'..'9' -> c
            in '٠'..'٩' -> '0' + (c - '٠') // Arabic-Indic
            in '۰'..'۹' -> '0' + (c - '۰') // Extended (Persian)
            else -> null
        }

        private fun daysIn(year: Int, month: Int) = when (month) {
            2 -> if (year % 4 == 0 && (year % 100 != 0 || year % 400 == 0)) 29 else 28
            4, 6, 9, 11 -> 30
            else -> 31
        }

        private fun Int.pad() = toString().padStart(2, '0')

        private val GOVERNORATES = mapOf(
            "01" to "Cairo", "02" to "Alexandria", "03" to "Port Said", "04" to "Suez",
            "11" to "Damietta", "12" to "Dakahlia", "13" to "Sharqia", "14" to "Qalyubia",
            "15" to "Kafr El Sheikh", "16" to "Gharbia", "17" to "Monufia", "18" to "Beheira",
            "19" to "Ismailia", "21" to "Giza", "22" to "Beni Suef", "23" to "Faiyum",
            "24" to "Minya", "25" to "Asyut", "26" to "Sohag", "27" to "Qena", "28" to "Aswan",
            "29" to "Luxor", "31" to "Red Sea", "32" to "New Valley", "33" to "Matrouh",
            "34" to "North Sinai", "35" to "South Sinai", "88" to "Outside Egypt",
        )
    }
}
