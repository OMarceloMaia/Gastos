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
        val installments = c.statementItems(
            "e.space_id = ? AND e.kind = 'EXPENSE' AND e.installments > 1 AND i.statement_month > ?", spaceId, current.iso,
        )
        val byMonth = installments.groupBy { it.statementMonth() }
        val recorded = c.entries("e.space_id = ? AND e.occurred_on >= ? AND e.installments = 1", spaceId, current.next().iso)
        val (estimate, estimateMonths) = c.estimate(spaceId, current)
        OutlookView(
            startCents = c.projection(spaceId, today, current.day(current.length)).run {
                balanceCents?.plus(changes.values.sum())
            },
            estimateCents = estimate,
            estimateMonths = estimateMonths,
            months = (1..MONTHS).map { current + it }.map { month ->
                val pending = c.pendingEntries(spaceId, month).map { it.entry }
                val inMonth = recorded.filter { it.date.startsWith(month.iso) }
                fun total(kind: EntryKind) =
                    pending.filter { it.kind == kind }.sumOf { it.amountCents } + inMonth.filter { it.kind == kind }.sumOf { it.amountCents }
                OutlookMonth(
                    month = month.iso,
                    incomeCents = total(EntryKind.INCOME),
                    fixedCents = total(EntryKind.EXPENSE),
                    installmentsCents = byMonth[month].orEmpty().sumOf { it.amountCents },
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

    /** The average of the closed months already in use, or the current month when it is the first one. */
    private fun Connection.estimate(spaceId: String, current: Month): Pair<Long, Int> {
        fun variable(from: Month, until: Month): Long =
            entries("e.space_id = ? AND e.occurred_on >= ? AND e.occurred_on < ?", spaceId, from.iso, until.iso)
                .filter(Entry::isVariable).sumOf { it.amountCents }

        val first = query("SELECT MIN(occurred_on) FROM entry WHERE space_id = ? AND deleted_at IS NULL", spaceId) { it.getString(1) }
            .single()?.let(CalendarDate::parse)?.month ?: return 0L to 0
        val from = maxOf(first, current + -ESTIMATE_MONTHS)
        val months = from.monthsUntil(current)
        return if (months > 0) variable(from, current) / months to months else variable(current, current.next()) to 0
    }

    private companion object {
        const val MONTHS = 12
        const val ESTIMATE_MONTHS = 3
    }
}

/** Neither a bill that repeats nor a purchase in installments. */
private val Entry.isVariable: Boolean get() = kind == EntryKind.EXPENSE && installments == 1 && !isRecurring

private fun StatementItem.statementMonth(): Month =
    checkNotNull(entry.statementMonth?.let(Month::parse)) + (installment - 1)
