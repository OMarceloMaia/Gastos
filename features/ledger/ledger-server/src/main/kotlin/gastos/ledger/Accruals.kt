package gastos.ledger

import gastos.contracts.Entry
import gastos.model.CalendarDate
import gastos.model.Money
import gastos.model.Month
import java.sql.Connection

/** The part of an expense that counts on a date. */
internal class Accrual(val entry: Entry, val date: CalendarDate, val cents: Long, val isLaterInstallment: Boolean)

/** Expenses with a purchase in installments spread over the months. Later installments are known from the start of the month. */
internal fun Connection.accruedExpenses(spaceId: String, from: Month, to: Month): List<Accrual> = entries(
    "e.space_id = ? AND e.kind = 'EXPENSE' AND e.occurred_on < ? AND (e.occurred_on >= ? OR e.installments > 1)",
    spaceId, to.next().iso, from.iso,
).flatMap { entry ->
    val purchase = checkNotNull(CalendarDate.parse(entry.date))
    Money(entry.amountCents).split(entry.installments).mapIndexed { index, amount ->
        val date = if (index == 0) purchase else (purchase.month + index).day(1)
        Accrual(entry, date, amount.cents, isLaterInstallment = index > 0)
    }.filter { it.date.month in from..to }
}
