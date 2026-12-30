package gastos.ledger

import gastos.contracts.BalancePoint
import gastos.contracts.CategorySummary
import gastos.contracts.EntryKind
import gastos.contracts.ForecastView
import gastos.contracts.MonthTotal
import gastos.contracts.PendingEntry
import gastos.contracts.SearchView
import gastos.contracts.SummaryView
import gastos.model.CalendarDate
import gastos.model.Money
import gastos.model.Month
import gastos.server.Database
import gastos.server.query
import java.sql.Connection

/** Reads that combine entries, recurring rules, balances and cards. Callers must check access to the space first. */
class OverviewService(private val database: Database) {

    suspend fun summary(spaceId: String, month: Month, today: CalendarDate): SummaryView = database.transaction { c ->
        val first = month + -(SUMMARY_MONTHS - 1)
        val months = (0 until SUMMARY_MONTHS).map { first + it }
        val expenses = c.accruedExpenses(spaceId, first, month)
        val current = expenses.filter { it.date.month == month }
        val pending = c.pendingEntries(spaceId, month).filterNot { it.onCard }
        SummaryView(
            month = month.iso,
            incomeCents = c.income(spaceId, month),
            expenseCents = current.sumOf { it.paidCents },
            pendingIncomeCents = pending.filter { it.entry.kind == EntryKind.INCOME }.sumOf { it.entry.amountCents },
            pendingExpenseCents = pending.filter { it.entry.kind == EntryKind.EXPENSE }.sumOf { it.entry.amountCents } +
                c.unpaidStatements(spaceId, month),
            cardCents = current.filter { it.onCard }.sumOf { it.paidCents },
            dailyCents = expenses.byDay(month),
            previousDailyCents = expenses.byDay(month.previous()),
            categories = c.categorySummaries(spaceId, month, months, expenses, pending),
            months = months.map { each -> MonthTotal(each.iso, expenses.filter { it.date.month == each }.sumOf { it.paidCents }) },
            balance = c.monthBalance(spaceId, month, today),
        )
    }

    suspend fun forecast(spaceId: String, today: CalendarDate, days: Int): ForecastView = database.transaction { c ->
        val end = today + days
        val projection = c.projection(spaceId, today, end)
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
            MonthTotal(month.iso, c.unpaidStatements(spaceId, month))
        }
        ForecastView(
            balanceCents = balance,
            points = points,
            pending = projection.pending,
            statements = projection.statements,
            sharedCards = generateSequence(today.month + -LATE_MONTHS) { it.next() }.takeWhile { it <= end.month }
                .flatMap { c.sharedCards(spaceId, it) }.filter { it.unpaidCents > 0 && it.dueDate <= end.iso }.toList(),
            // The current month only matters while there is something left to pay in it.
            upcomingStatements = (if (upcoming.first().amountCents > 0L) upcoming else upcoming.drop(1)).take(STATEMENT_MONTHS),
        )
    }

    /** Looks for every word in the description, category, account and amount, ignoring case and accents. */
    suspend fun search(spaceId: String, today: CalendarDate, text: String): SearchView {
        val words = text.normalized().split(' ').filter { it.isNotEmpty() }
        if (words.isEmpty()) return SearchView(emptyList(), emptyList())
        fun matches(description: String, category: String, account: String, cents: Long): Boolean {
            val content = "$description $category $account ${Money(cents).format()}".normalized()
            return words.all { it in content }
        }
        return database.transaction { c ->
            SearchView(
                entries = c.visibleEntries(spaceId, "1").asSequence()
                    .filter { matches(it.description, it.categoryName, it.accountName, it.amountCents) }.take(SEARCH_LIMIT).toList(),
                pending = c.pendingUntil(spaceId, today, today.month + SEARCH_MONTHS_AHEAD).distinctBy { it.id }
                    .filter { matches(it.entry.description, it.categoryName, it.accountName, it.entry.amountCents) },
            )
        }
    }

    /** What is missing from the statements due in the month. */
    private fun Connection.unpaidStatements(spaceId: String, month: Month): Long =
        statementsDue(spaceId, month).sumOf { (it.totalCents - it.paidCents).coerceAtLeast(0) } +
            sharedCards(spaceId, month).sumOf { it.unpaidCents }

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
                name = names[id] ?: query("SELECT name FROM category WHERE id = ?", id) { it.getString(1) }.single(),
                amountCents = history.last(),
                unpaidCardCents = spent[id].orEmpty().filter { it.date.month == month }.sumOf { it.cents - it.paidCents },
                pendingCents = expected[id].orEmpty().sumOf { it.entry.amountCents },
                limitCents = limits[id],
                monthsCents = history,
            )
        }.sortedWith(compareByDescending<CategorySummary> { it.amountCents }.thenBy { it.name })
    }

    private fun List<Accrual>.byDay(month: Month): List<Long> {
        val totals = filter { it.date.month == month }.groupBy { it.date.day }.mapValues { (_, items) -> items.sumOf { it.paidCents } }
        return (1..month.length).map { totals[it] ?: 0L }
    }

    private companion object {
        const val SUMMARY_MONTHS = 6
        const val STATEMENT_MONTHS = 6
        const val SEARCH_LIMIT = 100
        const val SEARCH_MONTHS_AHEAD = 12
    }
}
