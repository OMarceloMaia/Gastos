package gastos.ledger

import gastos.contracts.CardDays
import gastos.contracts.EntryKind
import gastos.model.CalendarDate
import gastos.model.CardCycle
import gastos.model.Month
import java.sql.Connection

/** The part of an expense that counts on a date. Only [paidCents] was already spent. */
internal class Accrual(val categoryId: String, val date: CalendarDate, val cents: Long, val paidCents: Long, val onCard: Boolean)

/**
 * Expenses on the day they weigh on the month: the ones on a card when the statement is due, and the others when they
 * were made. It includes what will still repeat on the cards, because nobody confirms it.
 */
internal fun Connection.accruedExpenses(spaceId: String, from: Month, to: Month): List<Accrual> {
    val outside = visibleEntries(
        spaceId, "a.closing_day IS NULL AND e.kind = 'EXPENSE' AND e.occurred_on >= ? AND e.occurred_on < ?",
        from.iso, to.next().iso,
    ).map { Accrual(it.categoryId, checkNotNull(CalendarDate.parse(it.date)), it.amountCents, it.amountCents, onCard = false) }

    val months = generateSequence(from) { it.next() }.takeWhile { it <= to }.toList()
    val onCards = cardsBehind(spaceId).flatMap { card ->
        months.flatMap { month ->
            val due = checkNotNull(card.card).toCycle().dueDate(month)
            val statement = cardStatement(card, month).seenFrom(this, spaceId)
            statement.items.filter { it.entry.kind == EntryKind.EXPENSE }
                .map { Accrual(it.entry.categoryId, due, it.amountCents, it.paidCents, onCard = true) } +
                statement.expected.filter { it.entry.kind == EntryKind.EXPENSE }
                    .map { Accrual(it.entry.categoryId, due, it.entry.amountCents, it.paidCents, onCard = true) }
        }
    }
    return outside + onCards
}

/** What came in during the month. A refund on a card counts with the payment of its statement. */
internal fun Connection.income(spaceId: String, month: Month): Long = visibleEntries(
    spaceId, "a.closing_day IS NULL AND e.kind = 'INCOME' AND e.occurred_on >= ? AND e.occurred_on < ?", month.iso, month.next().iso,
).sumOf { it.amountCents } +
    cards(spaceId).sumOf { (card, _) ->
        cardStatement(card, month).items.filter { it.entry.kind == EntryKind.INCOME }.sumOf { it.paidCents }
    }

internal fun CardDays.toCycle() = CardCycle(closingDay, dueDay)
