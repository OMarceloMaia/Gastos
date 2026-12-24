package gastos.ledger

import gastos.contracts.BalancePoint
import gastos.contracts.CategorySummary
import gastos.contracts.Entry
import gastos.contracts.EntryKind
import gastos.contracts.ForecastView
import gastos.contracts.MonthTotal
import gastos.contracts.PendingEntry
import gastos.contracts.SummaryView
import gastos.model.CalendarDate
import gastos.model.Money
import gastos.model.Month
import gastos.server.Database
import java.sql.Connection
import java.text.Normalizer

/** Reads that combine entries, recurring rules, balances and cards. Callers must check access to the space first. */
class OverviewService(private val database: Database) {

    suspend fun summary(spaceId: String, month: Month): SummaryView = database.transaction { c ->
        val first = month + -(SUMMARY_MONTHS - 1)
        val months = (0 until SUMMARY_MONTHS).map { first + it }
        val expenses = c.accruedExpenses(spaceId, first, month) + c.expectedCardExpenses(spaceId, months)
        val current = expenses.filter { it.date.month == month }
        val pending = c.pendingEntries(spaceId, month).filterNot { it.onCard && it.entry.kind == EntryKind.EXPENSE }
        SummaryView(
            month = month.iso,
            incomeCents = c.entries(
                "e.space_id = ? AND e.kind = 'INCOME' AND e.occurred_on >= ? AND e.occurred_on < ?",
                spaceId, month.iso, month.next().iso,
            ).sumOf { it.amountCents },
            expenseCents = current.sumOf { it.cents },
            pendingIncomeCents = pending.filter { it.entry.kind == EntryKind.INCOME }.sumOf { it.entry.amountCents },
            pendingExpenseCents = pending.filter { it.entry.kind == EntryKind.EXPENSE }.sumOf { it.entry.amountCents },
            installmentsCents = current.filter { it.isLaterInstallment }.sumOf { it.cents },
            dailyCents = expenses.byDay(month),
            previousDailyCents = expenses.byDay(month.previous()),
            categories = c.categorySummaries(spaceId, month, months, expenses, pending),
            months = months.map { each -> MonthTotal(each.iso, expenses.filter { it.date.month == each }.sumOf { it.cents }) },
        )
    }

    suspend fun forecast(spaceId: String, today: CalendarDate, days: Int): ForecastView = database.transaction { c ->
        val projection = c.projection(spaceId, today, today + days)
        val balance = projection.balanceCents
        val points = if (balance == null) {
            emptyList()
        } else {
            val first = BalancePoint(today.iso, balance + (projection.changes[today.iso] ?: 0L))
            projection.changes.filterKeys { it > today.iso }.entries.runningFold(first) { last, (date, cents) ->
                BalancePoint(date, last.balanceCents + cents)
            }
        }
        val upcoming = (0..STATEMENT_MONTHS).map { today.month + it }.map { month ->
            MonthTotal(month.iso, c.statementsDue(spaceId, month).sumOf { (it.totalCents - it.paidCents).coerceAtLeast(0) })
        }
        ForecastView(
            balanceCents = balance,
            points = points,
            pending = projection.pending,
            statements = projection.statements,
            // The current month only matters while there is something left to pay in it.
            upcomingStatements = (if (upcoming.first().amountCents > 0L) upcoming else upcoming.drop(1)).take(STATEMENT_MONTHS),
        )
    }

    /** Looks for every word in the description, category, account and amount, ignoring case and accents. */
    suspend fun search(spaceId: String, text: String): List<Entry> {
        val words = text.normalized().split(' ').filter { it.isNotEmpty() }
        if (words.isEmpty()) return emptyList()
        return database.transaction { c -> c.entries("e.space_id = ?", spaceId) }.asSequence().filter { entry ->
            val content = "${entry.description} ${entry.categoryName} ${entry.accountName} ${Money(entry.amountCents).format()}".normalized()
            words.all { it in content }
        }.take(SEARCH_LIMIT).toList()
    }

    private fun Connection.categorySummaries(
        spaceId: String,
        month: Month,
        months: List<Month>,
        expenses: List<Accrual>,
        pending: List<PendingEntry>,
    ): List<CategorySummary> {
        val limits = limits(spaceId, month)
        val expected = pending.filter { it.entry.kind == EntryKind.EXPENSE }.groupBy { it.entry.categoryId }
        val spent = expenses.groupBy { it.categoryId }
        val shown = limits.keys + expected.keys + expenses.filter { it.date.month == month }.map { it.categoryId }
        val names = categoryNames(spaceId)
        return shown.map { id ->
            val history = months.map { each -> spent[id].orEmpty().filter { it.date.month == each }.sumOf { it.cents } }
            CategorySummary(
                categoryId = id,
                name = names.getValue(id),
                amountCents = history.last(),
                pendingCents = expected[id].orEmpty().sumOf { it.entry.amountCents },
                limitCents = limits[id],
                monthsCents = history,
            )
        }.sortedWith(compareByDescending<CategorySummary> { it.amountCents }.thenBy { it.name })
    }

    private fun List<Accrual>.byDay(month: Month): List<Long> {
        val totals = filter { it.date.month == month }.groupBy { it.date.day }.mapValues { (_, items) -> items.sumOf { it.cents } }
        return (1..month.length).map { totals[it] ?: 0L }
    }

    private fun String.normalized(): String =
        Normalizer.normalize(lowercase(), Normalizer.Form.NFD).replace(Regex("\\p{M}+"), "").replace('\u00A0', ' ')

    private companion object {
        const val SUMMARY_MONTHS = 6
        const val STATEMENT_MONTHS = 6
        const val SEARCH_LIMIT = 100
    }
}
