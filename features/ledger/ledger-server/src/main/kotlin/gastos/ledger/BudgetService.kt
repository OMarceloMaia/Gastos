package gastos.ledger

import gastos.contracts.BudgetCategory
import gastos.contracts.BudgetInput
import gastos.contracts.BudgetView
import gastos.contracts.EntryKind
import gastos.model.Month
import gastos.server.ApiFailure
import gastos.server.Database
import gastos.server.execute
import gastos.server.query
import java.sql.Connection

/** Monthly limits by category. Whoever uses a space can see and change its budget. Callers must check access first. */
class BudgetService(private val database: Database) {

    suspend fun budget(spaceId: String, month: Month): BudgetView = database.transaction { c ->
        val limits = c.limits(spaceId, month)
        val previous = (AVERAGE_MONTHS downTo 1).map { month + -it }
        val spent = c.accruedExpenses(spaceId, previous.first(), previous.last()).groupBy { it.entry.categoryId }
        val received = c.entries(
            "e.space_id = ? AND e.kind = 'INCOME' AND e.occurred_on >= ? AND e.occurred_on < ?",
            spaceId, month.iso, month.next().iso,
        ).sumOf { it.amountCents }
        val expected = c.pendingEntries(spaceId, month).filter { it.entry.kind == EntryKind.INCOME }.sumOf { it.entry.amountCents }
        BudgetView(
            month = month.iso,
            incomeCents = received + expected,
            categories = c.query(
                """
                SELECT id, name, archived_at FROM category
                WHERE space_id = ? AND kind = 'EXPENSE' ORDER BY position, name
                """,
                spaceId,
            ) { Triple(it.getString(1), it.getString(2), it.getString(3)) }
                // An archived category stays while it has a limit, so it is still possible to remove it.
                .filter { (id, _, archivedAt) -> archivedAt == null || id in limits }
                .map { (id, name, _) ->
                    val months = previous.map { each -> spent[id].orEmpty().filter { it.date.month == each }.sumOf { it.cents } }
                    BudgetCategory(id, name, limits[id], months)
                },
        )
    }

    /** The new limits also replace the ones saved for later months, so what the person sees is what stays. */
    suspend fun saveBudget(spaceId: String, from: Month, input: BudgetInput) {
        requireValidMonth(from.iso)
        input.limits.forEach { requireValidAmount(it.limitCents) }
        if (input.limits.distinctBy { it.categoryId }.size != input.limits.size) throw ApiFailure(400, "Categoria repetida")
        database.transaction { c ->
            val categories = c.query("SELECT id FROM category WHERE space_id = ? AND kind = 'EXPENSE'", spaceId) { it.getString(1) }
            if (!categories.containsAll(input.limits.map { it.categoryId })) throw ApiFailure(400, "Escolha uma categoria deste espaço")
            c.execute("DELETE FROM budget WHERE space_id = ? AND from_month >= ?", spaceId, from.iso)
            c.execute("INSERT INTO budget (space_id, from_month) VALUES (?, ?)", spaceId, from.iso)
            input.limits.forEach {
                c.execute(
                    "INSERT INTO budget_limit (space_id, from_month, category_id, limit_cents) VALUES (?, ?, ?, ?)",
                    spaceId, from.iso, it.categoryId, it.limitCents,
                )
            }
        }
    }

    private companion object {
        const val AVERAGE_MONTHS = 3
    }
}

/** The limits in force in the month, by category id. */
internal fun Connection.limits(spaceId: String, month: Month): Map<String, Long> = query(
    """
    SELECT category_id, limit_cents FROM budget_limit WHERE space_id = ? AND from_month = (
        SELECT MAX(from_month) FROM budget WHERE space_id = ? AND from_month <= ?
    )
    """,
    spaceId, spaceId, month.iso,
) { it.getString(1) to it.getLong(2) }.toMap()

internal fun Connection.categoryNames(spaceId: String): Map<String, String> =
    query("SELECT id, name FROM category WHERE space_id = ?", spaceId) { it.getString(1) to it.getString(2) }.toMap()
