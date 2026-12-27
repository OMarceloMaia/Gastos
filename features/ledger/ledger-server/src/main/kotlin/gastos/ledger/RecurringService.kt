package gastos.ledger

import gastos.contracts.ConfirmInput
import gastos.contracts.EntryInput
import gastos.contracts.EntryKind
import gastos.contracts.MonthBillInput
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
import java.util.UUID

/**
 * Entries that repeat. A rule never creates an entry by itself: it only makes one pending in each
 * month, until someone confirms it with the real amount or skips it.
 * Callers must check access to the space first.
 */
class RecurringService(private val database: Database) {

    /** The rules that are still active. */
    suspend fun rules(spaceId: String): List<RecurringRule> = database.transaction { c ->
        c.rules("r.space_id = ? AND r.last_month IS NULL", spaceId).map { it.copy(recentCents = c.recentAmounts(it.id)) }
    }

    /** Creates or replaces a rule. Saving an ended rule makes it active again. Confirmed entries never change. */
    suspend fun saveRule(spaceId: String, userId: String, id: String, input: RecurringInput) {
        val entry = input.entry.validated()
        requireUuid(id)
        if (entry.installments > 1) throw ApiFailure(400, "Uma recorrência não pode ser parcelada")
        if (input.intervalMonths !in 1..12) throw ApiFailure(400, "Repetição inválida")
        database.transaction { c ->
            c.requireOwnAccountAndCategory(spaceId, entry)
            val updated = c.execute(
                """
                UPDATE recurring_rule SET kind = ?, amount_cents = ?, description = ?, first_due_on = ?,
                    interval_months = ?, account_id = ?, category_id = ?, shared_with = ?, created_by = ?, varies = ?, last_month = NULL
                WHERE id = ? AND space_id = ?
                """,
                entry.kind.name, entry.amountCents, entry.description, entry.date,
                input.intervalMonths, entry.accountId, entry.categoryId, entry.sharedWith, userId, input.varies, id, spaceId,
            )
            if (updated == 0) {
                c.requireUnusedId("recurring_rule", id)
                c.execute(
                    """
                    INSERT INTO recurring_rule (id, space_id, kind, amount_cents, description, first_due_on,
                        interval_months, account_id, category_id, shared_with, created_by, varies)
                    VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?)
                    """,
                    id, spaceId, entry.kind.name, entry.amountCents, entry.description, entry.date,
                    input.intervalMonths, entry.accountId, entry.categoryId, entry.sharedWith, userId, input.varies,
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

    /**
     * Nobody confirms a purchase that repeats on a card, because the card charges it alone. This records the ones
     * of the current month, and of previous months in which the app was not opened.
     */
    suspend fun postOnCards(spaceId: String, userId: String, current: Month) {
        database.transaction { c ->
            c.rules(
                "r.space_id = ? AND a.closing_day IS NOT NULL AND a.archived_at IS NULL AND (r.posted_until IS NULL OR r.posted_until < ?)",
                spaceId, current.iso,
            ).forEach { rule -> c.post(rule, spaceId, userId, current) }
        }
    }

    private fun Connection.post(rule: RecurringRule, spaceId: String, userId: String, current: Month) {
        val (posted, ended) = query("SELECT posted_until, last_month FROM recurring_rule WHERE id = ?", rule.id) {
            it.getString(1) to it.getString(2)
        }.single()
        // A rule that is new here starts now, even when its first date is old: nobody expects past statements to change.
        val done = posted ?: query("SELECT MAX(month) FROM recurring_occurrence WHERE rule_id = ? AND month <= ?", rule.id, current.iso) {
            it.getString(1)
        }.single() ?: current.previous().iso
        val author = query(
            """
            SELECT e.created_by FROM recurring_occurrence o JOIN entry e ON e.id = o.entry_id
            WHERE o.rule_id = ? ORDER BY o.month DESC LIMIT 1
            """,
            rule.id,
        ) { it.getString(1) }.firstOrNull() ?: userId

        generateSequence(checkNotNull(Month.parse(done)).next()) { it.next() }.takeWhile { it <= current }
            .filter { rule.isDueIn(it) && (ended == null || it.iso <= ended) }
            .filter { query("SELECT 1 FROM recurring_occurrence WHERE rule_id = ? AND month = ?", rule.id, it.iso) { true }.isEmpty() }
            .forEach { month ->
                val id = UUID.randomUUID().toString()
                putEntry(spaceId, author, id, rule.entry.copy(date = month.day(rule.firstDue().day).iso))
                setOccurrence(rule.id, month, id)
            }
        execute("UPDATE recurring_rule SET posted_until = ? WHERE id = ?", current.iso, rule.id)
    }

    /** Keeps the month pending, with the real amount instead of the plan. */
    suspend fun saveBill(spaceId: String, ruleId: String, month: Month, input: MonthBillInput) {
        requireValidAmount(input.amountCents)
        requireValidDate(input.date)
        if (CalendarDate.parse(input.date)?.month != month) throw ApiFailure(400, "Use uma data de ${month.label}")
        database.transaction { c ->
            c.requireDue(spaceId, ruleId, month)
            val pending = c.pendingEntries(spaceId, month).find { it.id == ruleId } ?: throw ApiFailure(409, "Este lançamento não está mais pendente")
            if (pending.onCard) throw ApiFailure(400, "No cartão, corrija o valor direto na fatura")
            c.execute(
                """
                INSERT INTO recurring_bill (rule_id, month, amount_cents, due_on) VALUES (?, ?, ?, ?)
                ON CONFLICT (rule_id, month) DO UPDATE SET amount_cents = excluded.amount_cents, due_on = excluded.due_on
                """,
                ruleId, month.iso, input.amountCents, input.date,
            )
        }
    }

    suspend fun deleteBill(spaceId: String, ruleId: String, month: Month) {
        database.transaction { c ->
            c.requireDue(spaceId, ruleId, month)
            c.execute("DELETE FROM recurring_bill WHERE rule_id = ? AND month = ?", ruleId, month.iso)
        }
    }

    suspend fun skip(spaceId: String, ruleId: String, month: Month) = database.transaction { c ->
        c.requireDue(spaceId, ruleId, month)
        if (c.pendingEntries(spaceId, month).none { it.id == ruleId }) {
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

/** What is due in the month and was not confirmed yet: the bills, and the rules that were not skipped. */
internal fun Connection.pendingEntries(spaceId: String, month: Month): List<PendingEntry> =
    asSeenFrom(spaceId, allPending(spaceId, month))

/** With the accounts of everyone, so it stays inside the server. */
internal fun Connection.allPending(spaceId: String, month: Month): List<PendingEntry> =
    (pendingRules(spaceId, month) + bills(spaceId, month)).sortedBy { it.entry.date }

/**
 * Deleting a confirmed entry makes it pending again, except on a card. There, only the months that were not recorded
 * yet are expected.
 */
private fun Connection.pendingRules(spaceId: String, month: Month): List<PendingEntry> {
    val bills = monthBills(month)
    return savedRules(
        """
        (r.space_id = ? OR r.shared_with = ?) AND (r.last_month IS NULL OR r.last_month >= ?) AND NOT EXISTS (
            SELECT 1 FROM recurring_occurrence o LEFT JOIN entry e ON e.id = o.entry_id
            WHERE o.rule_id = r.id AND o.month = ? AND (o.entry_id IS NULL OR e.deleted_at IS NULL OR a.closing_day IS NOT NULL)
        ) AND (a.closing_day IS NULL OR (a.archived_at IS NULL AND r.posted_until < ?))
        """,
        spaceId, spaceId, month.iso, month.iso, month.iso,
    ).filter { it.rule.isDueIn(month) }.map { saved ->
        val rule = saved.rule
        val bill = if (rule.onCard) null else bills[rule.id]
        PendingEntry(
            rule.id, saved.spaceId, repeats = true,
            rule.entry.copy(
                amountCents = bill?.amountCents ?: rule.entry.amountCents, date = bill?.date ?: month.day(rule.firstDue().day).iso,
            ),
            rule.accountName, rule.categoryName, rule.onCard, saved.createdBy,
            isEstimate = rule.varies && !rule.onCard && bill == null,
            plannedCents = bill?.let { rule.entry.amountCents },
        )
    }
}

/** By rule id. */
private fun Connection.monthBills(month: Month): Map<String, MonthBillInput> =
    query("SELECT rule_id, amount_cents, due_on FROM recurring_bill WHERE month = ?", month.iso) {
        it.getString(1) to MonthBillInput(it.getLong(2), it.getString(3))
    }.toMap()

private const val RECENT_MONTHS = 3

private fun Connection.recentAmounts(ruleId: String): List<Long> = query(
    """
    SELECT e.amount_cents FROM recurring_occurrence o JOIN entry e ON e.id = o.entry_id
    WHERE o.rule_id = ? AND e.deleted_at IS NULL ORDER BY o.month DESC LIMIT $RECENT_MONTHS
    """,
    ruleId,
) { it.getLong(1) }

private fun RecurringRule.firstDue(): CalendarDate = checkNotNull(CalendarDate.parse(entry.date))

private fun RecurringRule.isDueIn(month: Month): Boolean {
    val elapsed = firstDue().month.monthsUntil(month)
    return elapsed >= 0 && elapsed % intervalMonths == 0
}

/** A rule from before the sharing has nobody in [createdBy]. */
private class SavedRule(val rule: RecurringRule, val spaceId: String, val createdBy: String?)

private fun Connection.rules(where: String, vararg values: Any?): List<RecurringRule> = savedRules(where, *values).map { it.rule }

private fun Connection.savedRules(where: String, vararg values: Any?): List<SavedRule> = query(
    """
    SELECT r.id, r.space_id, r.shared_with, r.created_by, r.kind, r.amount_cents, r.description, r.first_due_on, r.interval_months, r.varies,
        r.account_id, a.name AS account_name, r.category_id, c.name AS category_name, a.closing_day IS NOT NULL AS on_card
    FROM recurring_rule r JOIN account a ON a.id = r.account_id JOIN category c ON c.id = r.category_id
    WHERE $where
    ORDER BY r.kind, substr(r.first_due_on, 9), r.description
    """,
    *values,
) {
    val rule = RecurringRule(
        id = it.getString("id"),
        entry = EntryInput(
            kind = EntryKind.valueOf(it.getString("kind")),
            amountCents = it.getLong("amount_cents"),
            description = it.getString("description"),
            date = it.getString("first_due_on"),
            accountId = it.getString("account_id"),
            categoryId = it.getString("category_id"),
            sharedWith = it.getString("shared_with"),
        ),
        intervalMonths = it.getInt("interval_months"),
        accountName = it.getString("account_name"),
        categoryName = it.getString("category_name"),
        onCard = it.getInt("on_card") == 1,
        varies = it.getInt("varies") == 1,
    )
    SavedRule(rule, it.getString("space_id"), it.getString("created_by"))
}
