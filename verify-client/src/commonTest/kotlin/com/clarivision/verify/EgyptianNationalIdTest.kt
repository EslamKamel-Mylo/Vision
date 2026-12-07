package com.clarivision.verify

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

// Synthetic numbers only (made up for the layout, not real people).
class EgyptianNationalIdTest {
    @Test
    fun readsTheEncodedFields() {
        val id = assertNotNull(EgyptianNationalId.parse("29901150123456"))
        assertEquals(1999, id.birthYear)
        assertEquals(1, id.birthMonth)
        assertEquals(15, id.birthDay)
        assertEquals("1999-01-15", id.birthDateIso)
        assertEquals("Cairo", id.governorate)
        assertTrue(id.isMale) // 13th digit 5 is odd
    }

    @Test
    fun genderComesFromThe13thDigit() {
        assertTrue(assertNotNull(EgyptianNationalId.parse("29901150123416")).isMale)  // 13th digit 1
        assertFalse(assertNotNull(EgyptianNationalId.parse("29901150123426")).isMale) // 13th digit 2
    }

    @Test
    fun acceptsSpacesDashesAndArabicDigits() {
        assertEquals("30501012101234", EgyptianNationalId.parse("3 050101 21 0123 4")?.digits)
        assertEquals("30501012101234", EgyptianNationalId.parse("305-0101-2101234")?.digits)
        assertEquals("30501012101234", EgyptianNationalId.parse("٣٠٥٠١٠١٢١٠١٢٣٤")?.digits)
        assertEquals(2005, EgyptianNationalId.parse("30501012101234")?.birthYear)
        assertEquals("Giza", EgyptianNationalId.parse("30501012101234")?.governorate)
    }

    @Test
    fun formatsInGroups() {
        assertEquals("2 990115 01 2345 6", EgyptianNationalId.parse("29901150123456")?.formatted)
    }

    @Test
    fun rejectsWhatIsNotAnIdNumber() {
        assertNull(EgyptianNationalId.parse(null))
        assertNull(EgyptianNationalId.parse("2990115012345"))   // 13 digits
        assertNull(EgyptianNationalId.parse("19901150123456"))  // century 1
        assertNull(EgyptianNationalId.parse("29913150123456"))  // month 13
        assertNull(EgyptianNationalId.parse("29902300123456"))  // 30 Feb
        assertNull(EgyptianNationalId.parse("2990115012345a"))
        assertNotNull(EgyptianNationalId.parse("30002290123456")) // 2000 is a leap year
    }

    @Test
    fun ageCountsTheBirthday() {
        val id = assertNotNull(EgyptianNationalId.parse("29901150123456"))
        assertEquals(26, id.ageOn(2025, 1, 15))
        assertEquals(25, id.ageOn(2025, 1, 14))
    }

    @Test
    fun unknownGovernorateKeepsTheCode() {
        val id = assertNotNull(EgyptianNationalId.parse("29901159923456"))
        assertEquals("99", id.governorateCode)
        assertNull(id.governorate)
    }
}
