package gastos.ledger

import gastos.contracts.ConfirmInput
import gastos.contracts.EntryInput
import gastos.contracts.EntryKind
import gastos.contracts.PendingEntry
import gastos.contracts.RecurringInput
import gastos.contracts.RecurringRule
import gastos.model.CalendarDate
import gastos.model.Month
import gastos.server.ApiFailure
import gastos.server.Database
import gastos.server.execute
import gastos.server.query
import java.sql.Connection

/**
 * Entries that repeat. A rule never creates an entry by itself: it only makes one pending in each
 * month, until someone confirms it with the real amount or skips it.
 * Callers must check access to the space first.
 */
class RecurringService(private val database: Database) {

    /** The rules that are still active. */
    suspend fun rules(spaceId: String): List<RecurringRule> = database.transaction { c ->
        c.rules("r.space_id = ? AND r.last_month IS NULL", spaceId)
    }

    /** Creates or replaces a rule. Saving an ended rule makes it active again. Confirmed entries never change. */
    suspend fun saveRule(spaceId: String, id: String, input: RecurringInput) {
        val entry = input.entry.validated()
        requireUuid(id)
        if (entry.installments > 1) throw ApiFailure(400, "Uma recorrência não pode ser parcelada")
        if (input.intervalMonths !in 1..12) throw ApiFailure(400, "Repetição inválida")
        database.transaction { c ->
            c.requireOwnAccountAndCategory(spaceId, entry)
            val updated = c.execute(
                """
                UPDATE recurring_rule SET kind = ?, amount_cents = ?, description = ?, first_due_on = ?,
                    interval_months = ?, account_id = ?, category_id = ?, last_month = NULL
                WHERE id = ? AND space_id = ?
                """,
                entry.kind.name, entry.amountCents, entry.description, entry.date,
                input.intervalMonths, entry.accountId, entry.categoryId, id, spaceId,
            )
            if (updated == 0) {
                c.requireUnusedId("recurring_rule", id)
                c.execute(
                    """
                    INSERT INTO recurring_rule (id, space_id, kind, amount_cents, description, first_due_on,
                        interval_months, account_id, category_id)
                    VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?)
                    """,
                    id, spaceId, entry.kind.name, entry.amountCents, entry.description, entry.date,
                    input.intervalMonths, entry.accountId, entry.categoryId,
                )
            }
        }
    }

    suspend fun endRule(spaceId: String, id: String, from: Month) {
        val ended = database.transaction { c ->
            c.endRule(spaceId, id, from)
        }
        if (ended == 0) throw notFound()
    }

    /** Creates the entry and marks the month as done, both or neither. */
    suspend fun confirm(spaceId: String, userId: String, ruleId: String, month: Month, input: ConfirmInput) {
        val entry = input.entry.validated()
        requireUuid(input.entryId)
        database.transaction { c ->
            c.requireDue(spaceId, ruleId, month)
            val confirmed = c.query(
                """
                SELECT e.id FROM recurring_occurrence o JOIN entry e ON e.id = o.entry_id
                WHERE o.rule_id = ? AND o.month = ? AND e.deleted_at IS NULL
                """,
                ruleId, month.iso,
            ) { it.getString(1) }.firstOrNull()
            // The same entry again is a retry. A different one means that someone else confirmed first.
            if (confirmed != null && confirmed != input.entryId) throw ApiFailure(409, "Este lançamento já foi confirmado")

            c.putEntry(spaceId, userId, input.entryId, entry)
            c.setOccurrence(ruleId, month, input.entryId)
        }
    }

    suspend fun skip(spaceId: String, ruleId: String, month: Month) = database.transaction { c ->
        c.requireDue(spaceId, ruleId, month)
        if (c.pendingEntries(spaceId, month).none { it.ruleId == ruleId }) {
            throw ApiFailure(409, "Este lançamento não está mais pendente")
        }
        c.setOccurrence(ruleId, month, null)
    }

    suspend fun unskip(spaceId: String, ruleId: String, month: Month) {
        database.transaction { c ->
            c.requireDue(spaceId, ruleId, month)
            c.execute("DELETE FROM recurring_occurrence WHERE rule_id = ? AND month = ? AND entry_id IS NULL", ruleId, month.iso)
        }
    }

    private fun Connection.requireDue(spaceId: String, ruleId: String, month: Month) {
        val rule = rules("r.id = ? AND r.space_id = ?", ruleId, spaceId).firstOrNull() ?: throw notFound()
        if (!rule.isDueIn(month)) throw ApiFailure(400, "Nada previsto neste mês")
    }

    private fun notFound() = ApiFailure(404, "Recorrência não encontrada")
}

/** Links the month to the entry that confirmed it. No entry means that the month was skipped. */
internal fun Connection.setOccurrence(ruleId: String, month: Month, entryId: String?) {
    execute(
        """
        INSERT INTO recurring_occurrence (rule_id, month, entry_id) VALUES (?, ?, ?)
        ON CONFLICT (rule_id, month) DO UPDATE SET entry_id = excluded.entry_id
        """,
        ruleId, month.iso, entryId,
    )
}

/** A rule that ended before stays as it is. Returns how many rules were found. */
internal fun Connection.endRule(spaceId: String, id: String, from: Month): Int = execute(
    "UPDATE recurring_rule SET last_month = MIN(COALESCE(last_month, '9999-12'), ?) WHERE id = ? AND space_id = ?",
    from.previous().iso, id, spaceId,
)

/** What is due in the month and was neither confirmed nor skipped. Deleting a confirmed entry makes it pending again. */
internal fun Connection.pendingEntries(spaceId: String, month: Month): List<PendingEntry> = rules(
    """
    r.space_id = ? AND (r.last_month IS NULL OR r.last_month >= ?) AND NOT EXISTS (
        SELECT 1 FROM recurring_occurrence o LEFT JOIN entry e ON e.id = o.entry_id
        WHERE o.rule_id = r.id AND o.month = ? AND (o.entry_id IS NULL OR e.deleted_at IS NULL)
    )
    """,
    spaceId, month.iso, month.iso,
).filter { it.isDueIn(month) }.map { rule ->
    val due = month.day(rule.firstDue().day)
    PendingEntry(rule.id, rule.entry.copy(date = due.iso), rule.accountName, rule.categoryName, rule.onCard)
}.sortedBy { it.entry.date }

private fun RecurringRule.firstDue(): CalendarDate = checkNotNull(CalendarDate.parse(entry.date))

private fun RecurringRule.isDueIn(month: Month): Boolean {
    val elapsed = firstDue().month.monthsUntil(month)
    return elapsed >= 0 && elapsed % intervalMonths == 0
}

private fun Connection.rules(where: String, vararg values: Any?): List<RecurringRule> = query(
    """
    SELECT r.id, r.kind, r.amount_cents, r.description, r.first_due_on, r.interval_months,
        r.account_id, a.name AS account_name, r.category_id, c.name AS category_name, a.closing_day IS NOT NULL AS on_card
    FROM recurring_rule r JOIN account a ON a.id = r.account_id JOIN category c ON c.id = r.category_id
    WHERE $where
    ORDER BY r.kind, substr(r.first_due_on, 9), r.description
    """,
    *values,
) {
    RecurringRule(
        id = it.getString("id"),
        entry = EntryInput(
            kind = EntryKind.valueOf(it.getString("kind")),
            amountCents = it.getLong("amount_cents"),
            description = it.getString("description"),
            date = it.getString("first_due_on"),
            accountId = it.getString("account_id"),
            categoryId = it.getString("category_id"),
        ),
        intervalMonths = it.getInt("interval_months"),
        accountName = it.getString("account_name"),
        categoryName = it.getString("category_name"),
        onCard = it.getInt("on_card") == 1,
    )
}
