package gastos.ledger

import gastos.contracts.EntryKind
import gastos.contracts.MonthBalance
import gastos.contracts.PendingEntry
import gastos.contracts.StatementSummary
import gastos.model.CalendarDate
import gastos.model.Month
import gastos.server.query
import java.sql.Connection
import java.util.SortedMap

/** How far back something not confirmed or not paid still counts as late. */
internal const val LATE_MONTHS = 12

/** What should happen to the money of a space until a date. */
internal class Projection(
    /** How much the accounts have today, or null when no balance was informed. */
    val balanceCents: Long?,
    /** How much each day changes the balance. What is late counts today. */
    val changes: SortedMap<String, Long>,
    val pending: List<PendingEntry>,
    val statements: List<StatementSummary>,
)

internal fun Connection.projection(spaceId: String, today: CalendarDate, end: CalendarDate): Projection {
    val months = generateSequence(today.month + -LATE_MONTHS) { it.next() }.takeWhile { it <= end.month }.toList()
    val pending = pendingUntil(spaceId, today, end.month).filter { it.entry.date <= end.iso }
    val statements = months.flatMap { statementsDue(spaceId, it) }
        .filter { it.totalCents > it.paidCents && it.dueDate <= end.iso }.sortedBy { it.dueDate }

    val changes = sortedMapOf<String, Long>()
    fun change(date: String, cents: Long) {
        changes.merge(maxOf(date, today.iso), cents, Long::plus)
    }
    pending.forEach {
        change(it.entry.date, if (it.entry.kind == EntryKind.INCOME) it.entry.amountCents else -it.entry.amountCents)
    }
    statements.forEach { change(it.dueDate, it.paidCents - it.totalCents) }

    val accounts = informedAccounts(spaceId)
    accounts.forEach { (id, _) -> changesAfter(id, today, end).forEach { (date, cents) -> change(date, cents) } }
    val balance = accounts.balance(this, today)
    return Projection(balance.takeIf { accounts.isNotEmpty() }, changes, pending, statements)
}

internal fun Connection.monthBalance(spaceId: String, month: Month, today: CalendarDate): MonthBalance? {
    if (month >= today.month) {
        val projection = projection(spaceId, today, month.day(month.length))
        val balance = projection.balanceCents ?: return null
        val before = if (month == today.month) 0L else projection.changes.headMap(month.day(1).iso).values.sum()
        return MonthBalance(balance + before, balance + projection.changes.values.sum())
    }
    val accounts = informedAccounts(spaceId)
    // Nobody knows what the accounts had before the first entry.
    val first = accounts.mapNotNull { (id, _) -> firstMovement(id) }.minOrNull() ?: return null
    if (month.day(month.length).iso < first) return null
    val previous = month.previous()
    return MonthBalance(accounts.balance(this, previous.day(previous.length)), accounts.balance(this, month.day(month.length)))
}

/** The accounts whose balance someone informed, with the opening one. */
private fun Connection.informedAccounts(spaceId: String): List<Pair<String, Long>> = query(
    "SELECT id, opening_balance_cents FROM account WHERE space_id = ? AND opening_balance_cents IS NOT NULL", spaceId,
) { it.getString(1) to it.getLong(2) }

private fun List<Pair<String, Long>>.balance(connection: Connection, date: CalendarDate): Long =
    sumOf { (id, opening) -> opening + connection.movements(id, date.iso) }

private fun Connection.firstMovement(accountId: String): String? = query(
    """
    SELECT MIN(occurred_on) FROM (
        SELECT $MOVED_ON AS occurred_on FROM entry WHERE account_id = ? AND deleted_at IS NULL
        UNION ALL
        SELECT occurred_on FROM transfer WHERE (from_account_id = ? OR to_account_id = ?) AND deleted_at IS NULL
    )
    """,
    accountId, accountId, accountId,
) { it.getString(1) }.single()

/** What nobody confirmed yet, from what is late on. A purchase on a card stays out, because its statement counts it. */
internal fun Connection.pendingUntil(spaceId: String, today: CalendarDate, last: Month): List<PendingEntry> =
    generateSequence(today.month + -LATE_MONTHS) { it.next() }.takeWhile { it <= last }
        .flatMap { pendingEntries(spaceId, it) }.filterNot { it.onCard }.sortedBy { it.entry.date }.toList()

/** Entries and transfers already recorded with a future date. */
private fun Connection.changesAfter(accountId: String, today: CalendarDate, end: CalendarDate): List<Pair<String, Long>> = query(
    """
    SELECT $MOVED_ON, CASE kind WHEN 'INCOME' THEN amount_cents ELSE -amount_cents END FROM entry
    WHERE account_id = ? AND $MOVED_ON > ? AND $MOVED_ON <= ? AND deleted_at IS NULL
    UNION ALL
    SELECT occurred_on, CASE WHEN to_account_id = ? THEN amount_cents ELSE -amount_cents END FROM transfer
    WHERE (from_account_id = ? OR to_account_id = ?) AND occurred_on > ? AND occurred_on <= ? AND deleted_at IS NULL
    """,
    accountId, today.iso, end.iso, accountId, accountId, accountId, today.iso, end.iso,
) { it.getString(1) to it.getLong(2) }
