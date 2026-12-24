package gastos.model

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull

class DatesTest {

    @Test
    fun movesAcrossYears() {
        assertEquals(Month(2027, 1), Month(2026, 12).next())
        assertEquals(Month(2025, 12), Month(2026, 1).previous())
        assertEquals("dezembro de 2026", Month(2026, 12).label)
    }

    @Test
    fun knowsMonthLengths() {
        assertEquals(29, Month(2028, 2).length)
        assertEquals(28, Month(2026, 2).length)
        assertEquals(28, Month(2100, 2).length)
        assertEquals(29, Month(2000, 2).length)
    }

    @Test
    fun countsMonthsAndClampsDays() {
        assertEquals(2, Month(2026, 12).monthsUntil(Month(2027, 2)))
        assertEquals(-1, Month(2027, 1).monthsUntil(Month(2026, 12)))
        assertEquals("2027-02-28", Month(2027, 2).day(31).iso)
        assertEquals(true, Month(2026, 12).day(31) < Month(2027, 1).day(1))
    }

    @Test
    fun movesAndCountsDays() {
        val start = checkNotNull(CalendarDate.parse("2026-12-24"))
        assertEquals("2027-01-23", (start + 30).iso)
        for (days in 0..800) assertEquals(days, start.daysUntil(start + days))
        assertEquals(0, (start + 5).daysUntil(start))
    }

    @Test
    fun knowsTheWeekday() {
        assertEquals(4, CalendarDate.parse("2026-12-24")?.weekday)
        assertEquals(2, CalendarDate.parse("2026-12-01")?.weekday)
        assertEquals(2, CalendarDate.parse("2028-02-29")?.weekday)
        assertEquals("dez", Month(2026, 12).shortName)
        assertEquals("24 de dezembro", CalendarDate.parse("2026-12-24")?.dayAndMonth)
    }

    @Test
    fun parsesAndFormatsDates() {
        assertEquals("2026-12-24", CalendarDate.parseTyped("24/12/2026")?.iso)
        assertEquals("2026-03-05", CalendarDate.parseTyped(" 5/3/2026 ")?.iso)
        assertEquals("05/03/2026", CalendarDate.parse("2026-03-05")?.format())
        assertEquals("2028-02-29", CalendarDate.parse("2028-03-01")?.previousDay()?.iso)
    }

    @Test
    fun rejectsDatesThatDoNotExist() {
        listOf("31/02/2026", "00/01/2026", "1/13/2026", "1/1/26", "").forEach { assertNull(CalendarDate.parseTyped(it), it) }
        listOf("2026-02-29", "2026-13-01", "2026-1-1").forEach { assertNull(CalendarDate.parse(it), it) }
        assertNull(Month.parse("2026-00"))
    }
}
