package gastos.ledger

import gastos.contracts.Entry
import gastos.contracts.EntryKind
import gastos.contracts.InstallmentPlan
import gastos.contracts.OutlookMonth
import gastos.contracts.OutlookView
import gastos.contracts.StatementItem
import gastos.model.CalendarDate
import gastos.model.Month
import gastos.server.Database
import gastos.server.query
import java.sql.Connection

/** Looks a year ahead. Callers must check access to the space first. */
class OutlookService(private val database: Database) {

    suspend fun outlook(spaceId: String, today: CalendarDate): OutlookView = database.transaction { c ->
        val current = today.month
        val onCards = c.statementItems("e.space_id = ? AND i.statement_month > ?", spaceId, current.iso)
        val installments = onCards.filter { it.entry.installments > 1 && it.entry.kind == EntryKind.EXPENSE }
        val outside = c.entries("e.space_id = ? AND a.closing_day IS NULL AND e.occurred_on >= ?", spaceId, current.next().iso)
        val usual = c.usualSpending(spaceId, current, onCard = false)
        val usualOnCards = c.usualSpending(spaceId, current, onCard = true)
        OutlookView(
            // A statement paid ahead still counts in its month, so its payment cannot count before.
            startCents = c.projection(spaceId, today, current.day(current.length)).run {
                balanceCents?.plus(changes.values.sum())?.plus(c.paidAhead(spaceId, current))
            },
            estimateMonths = maxOf(usual.months, usualOnCards.months),
            months = (1..MONTHS).map { current + it }.map { month ->
                val expected = c.pendingEntries(spaceId, month).filterNot { it.onCard } +
                    c.cards(spaceId).flatMap { (card, _) -> c.expectedOnCard(spaceId, card, month) }
                val dated = outside.filter { it.date.startsWith(month.iso) }
                val statement = onCards.filter { it.statementMonth() == month }
                fun total(kind: EntryKind) = expected.filter { it.entry.kind == kind }.sumOf { it.entry.amountCents } +
                    dated.filter { it.kind == kind }.sumOf { it.amountCents }
                fun List<StatementItem>.spent() = filter { it.entry.kind == EntryKind.EXPENSE }.sumOf { it.amountCents }
                OutlookMonth(
                    month = month.iso,
                    incomeCents = total(EntryKind.INCOME) +
                        statement.filter { it.entry.kind == EntryKind.INCOME }.sumOf { it.amountCents },
                    fixedCents = total(EntryKind.EXPENSE) + statement.filter { it.entry.isRecurring }.spent(),
                    purchasesCents = statement.filterNot { it.entry.isRecurring }.spent(),
                    // The next statement may already have more than a usual one.
                    estimateCents = usual.cents +
                        maxOf(usualOnCards.cents - statement.filter { it.entry.isVariable }.spent(), 0L),
                )
            },
            installments = installments.groupBy { it.entry.id }.values.map { items ->
                val last = items.maxBy { it.installment }
                InstallmentPlan(
                    entryId = last.entry.id,
                    description = last.entry.description.ifEmpty { last.entry.categoryName },
                    installmentCents = last.amountCents,
                    remaining = items.size,
                    lastMonth = last.statementMonth().iso,
                )
            }.sortedWith(compareBy({ it.lastMonth }, { it.description })),
        )
    }

    /**
     * What usually goes out besides bills and installments: the average of the closed months already in use. The cards
     * have their own average, because their first statement comes after the first purchase.
     */
    private fun Connection.usualSpending(spaceId: String, current: Month, onCard: Boolean): Usual {
        val first = if (onCard) {
            query(
                """
                SELECT MIN(i.statement_month) FROM entry_installment i JOIN entry e ON e.id = i.entry_id
                WHERE e.space_id = ? AND e.deleted_at IS NULL
                """,
                spaceId,
            ) { it.getString(1) }.single()?.let(Month::parse)
        } else {
            query(
                """
                SELECT MIN(e.occurred_on) FROM entry e JOIN account a ON a.id = e.account_id
                WHERE e.space_id = ? AND a.closing_day IS NULL AND e.deleted_at IS NULL
                """,
                spaceId,
            ) { it.getString(1) }.single()?.let(CalendarDate::parse)?.month
        } ?: return Usual(0L, 0)

        fun variable(from: Month, until: Month): Long = if (onCard) {
            statementItems(
                "e.space_id = ? AND i.statement_month >= ? AND i.statement_month < ?", spaceId, from.iso, until.iso,
            ).filter { it.entry.isVariable }.sumOf { it.amountCents }
        } else {
            entries(
                "e.space_id = ? AND a.closing_day IS NULL AND e.occurred_on >= ? AND e.occurred_on < ?", spaceId, from.iso, until.iso,
            ).filter { it.isVariable }.sumOf { it.amountCents }
        }

        val from = maxOf(first, current + -ESTIMATE_MONTHS)
        val months = from.monthsUntil(current)
        return when {
            months > 0 -> Usual(variable(from, current) / months, months)
            // Nothing closed yet. The first statement may only be due next month.
            onCard -> Usual(maxOf(variable(current, current.next()), variable(current.next(), current + 2)), 0)
            else -> Usual(variable(current, current.next()), 0)
        }
    }

    private fun Connection.paidAhead(spaceId: String, current: Month): Long = transfers(
        "t.space_id = ? AND t.statement_month > ? AND t.occurred_on < ?", spaceId, current.iso, current.next().iso,
    ).sumOf { it.amountCents }

    private class Usual(val cents: Long, val months: Int)

    private companion object {
        const val MONTHS = 12
        const val ESTIMATE_MONTHS = 3
    }
}

/** Neither a bill that repeats nor a purchase in installments. */
private val Entry.isVariable: Boolean get() = kind == EntryKind.EXPENSE && installments == 1 && !isRecurring

