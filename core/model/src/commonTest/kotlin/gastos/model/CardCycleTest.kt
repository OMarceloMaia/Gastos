package gastos.model

import kotlin.test.Test
import kotlin.test.assertEquals

class CardCycleTest {
    private fun date(iso: String) = checkNotNull(CalendarDate.parse(iso))

    @Test
    fun dueInTheMonthAfterClosing() {
        val cycle = CardCycle(closingDay = 28, dueDay = 5)
        assertEquals(Month(2027, 1), cycle.statementFor(date("2026-12-27")))
        assertEquals(Month(2027, 2), cycle.statementFor(date("2026-12-28")))
        assertEquals("2026-12-28", cycle.closingDate(Month(2027, 1)).iso)
        assertEquals("2027-01-05", cycle.dueDate(Month(2027, 1)).iso)
    }

    @Test
    fun dueInTheSameMonthAsClosing() {
        val cycle = CardCycle(closingDay = 3, dueDay = 10)
        assertEquals(Month(2026, 12), cycle.statementFor(date("2026-12-02")))
        assertEquals(Month(2027, 1), cycle.statementFor(date("2026-12-24")))
        assertEquals("2027-01-03", cycle.closingDate(Month(2027, 1)).iso)
    }

    @Test
    fun clampsDaysInShortMonths() {
        val cycle = CardCycle(closingDay = 31, dueDay = 10)
        assertEquals("2027-02-28", cycle.closingDate(Month(2027, 3)).iso)
        assertEquals(Month(2027, 3), cycle.statementFor(date("2027-02-27")))
        assertEquals(Month(2027, 4), cycle.statementFor(date("2027-02-28")))
    }

    @Test
    fun everyPurchaseFallsBeforeItsClosingDate() {
        for (closing in 1..31) for (due in 1..31) if (closing != due) {
            val cycle = CardCycle(closing, due)
            for (number in 1..12) for (day in 1..Month(2027, number).length) {
                val purchase = CalendarDate(Month(2027, number), day)
                val statement = cycle.statementFor(purchase)
                assertEquals(true, purchase < cycle.closingDate(statement))
                assertEquals(true, purchase >= cycle.closingDate(statement.previous()))
            }
        }
    }

    @Test
    fun addsMonths() {
        assertEquals(Month(2028, 1), Month(2026, 12) + 13)
        assertEquals(Month(2026, 11), Month(2026, 12) + -1)
    }
}
