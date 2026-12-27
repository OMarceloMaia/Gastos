package gastos.ledger

import gastos.contracts.CardDays
import gastos.contracts.EntryKind
import gastos.model.CalendarDate
import gastos.model.CardCycle
import gastos.model.Month
import java.sql.Connection

/** The part of an expense that counts on a date. */
internal class Accrual(val categoryId: String, val date: CalendarDate, val cents: Long, val onCard: Boolean)

/**
 * Expenses on the day they weigh on the month: the ones on a card when the statement is due, and the others when they
 * were made. It includes what will still repeat on the cards, because nobody confirms it.
 */
internal fun Connection.accruedExpenses(spaceId: String, from: Month, to: Month): List<Accrual> {
    val outside = visibleEntries(
        spaceId, "a.closing_day IS NULL AND e.kind = 'EXPENSE' AND e.occurred_on >= ? AND e.occurred_on < ?",
        from.iso, to.next().iso,
    ).map { Accrual(it.categoryId, checkNotNull(CalendarDate.parse(it.date)), it.amountCents, onCard = false) }

    val recorded = visibleItems(
        spaceId, "e.kind = 'EXPENSE' AND i.statement_month >= ? AND i.statement_month <= ?", from.iso, to.iso,
    ).map { Accrual(it.entry.categoryId, checkNotNull(CalendarDate.parse(it.dueDate)), it.amountCents, onCard = true) }
    val months = generateSequence(from) { it.next() }.takeWhile { it <= to }.toList()
    val expected = cardsBehind(spaceId).flatMap { card ->
        months.flatMap { month ->
            val due = checkNotNull(card.card).toCycle().dueDate(month)
            expectedOnCard(spaceId, card, month).filter { it.entry.kind == EntryKind.EXPENSE }
                .map { Accrual(it.entry.categoryId, due, it.entry.amountCents, onCard = true) }
        }
    }
    return outside + recorded + expected
}

/** What came in during the month. A refund on a card counts when its statement is due. */
internal fun Connection.income(spaceId: String, month: Month): Long = visibleEntries(
    spaceId, "a.closing_day IS NULL AND e.kind = 'INCOME' AND e.occurred_on >= ? AND e.occurred_on < ?", month.iso, month.next().iso,
).sumOf { it.amountCents } +
    visibleItems(spaceId, "e.kind = 'INCOME' AND i.statement_month = ?", month.iso).sumOf { it.amountCents }

internal fun CardDays.toCycle() = CardCycle(closingDay, dueDay)
