package gastos.model

/**
 * When a credit card statement closes and when it is due. A statement is named after the month in which it is due.
 * Days past the end of a short month move to its last day.
 */
data class CardCycle(val closingDay: Int, val dueDay: Int) {
    private val isDueInClosingMonth get() = dueDay > closingDay

    /** A purchase made on the closing day already goes to the next statement. */
    fun statementFor(purchase: CalendarDate): Month {
        val closingMonth = if (purchase < purchase.month.day(closingDay)) purchase.month else purchase.month.next()
        return if (isDueInClosingMonth) closingMonth else closingMonth.next()
    }

    fun closingDate(statement: Month): CalendarDate =
        (if (isDueInClosingMonth) statement else statement.previous()).day(closingDay)

    fun dueDate(statement: Month): CalendarDate = statement.day(dueDay)
}
