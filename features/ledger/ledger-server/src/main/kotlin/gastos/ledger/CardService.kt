package gastos.ledger

import gastos.contracts.Account
import gastos.contracts.CardDays
import gastos.contracts.CardOverview
import gastos.contracts.EntryKind
import gastos.contracts.PendingEntry
import gastos.contracts.StatementItem
import gastos.contracts.StatementSummary
import gastos.contracts.StatementView
import gastos.model.CalendarDate
import gastos.model.CardCycle
import gastos.model.Month
import gastos.server.ApiFailure
import gastos.server.Database
import gastos.server.query
import java.sql.Connection
import java.sql.ResultSet

/** Credit card statements. Callers must check access to the space first. */
class CardService(private val database: Database) {

    /**
     * Every active card with the statements that matter: all from the given month on, and older ones not fully paid.
     * An archived card stays in the list while it has any of them.
     */
    suspend fun overview(spaceId: String, from: Month): List<CardOverview> = database.transaction { c ->
        c.cards(spaceId).mapNotNull { (card, archived) ->
            val months = c.query(
                """
                SELECT i.statement_month FROM entry_installment i JOIN entry e ON e.id = i.entry_id
                WHERE e.account_id = ? AND e.deleted_at IS NULL
                UNION SELECT statement_month FROM transfer WHERE to_account_id = ? AND deleted_at IS NULL
                ORDER BY 1
                """,
                card.id, card.id,
            ) { checkNotNull(Month.parse(it.getString(1))) }
            // Recurring purchases go on forever, so only the next statements show them.
            val expected = (0 until EXPECTED_MONTHS).map { from + it }.filter { c.expectedOnCard(spaceId, card, it).isNotEmpty() }
            val statements = (months + expected).distinct().sorted().map { c.summary(spaceId, card, it) }
                .filter { it.month >= from.iso || it.totalCents > it.paidCents }
            CardOverview(card, statements).takeUnless { archived && statements.isEmpty() }
        }
    }

    suspend fun statement(spaceId: String, cardId: String, month: Month): StatementView = database.transaction { c ->
        val card = c.cards(spaceId).map { it.first }.find { it.id == cardId } ?: throw ApiFailure(404, "Cartão não encontrado")
        c.statementView(spaceId, card, month)
    }

    private companion object {
        const val EXPECTED_MONTHS = 6
    }
}

internal fun Connection.statementView(spaceId: String, card: Account, month: Month) = StatementView(
    summary = summary(spaceId, card, month),
    items = statementItems("e.account_id = ? AND i.statement_month = ?", card.id, month.iso),
    payments = transfers("t.to_account_id = ? AND t.statement_month = ?", card.id, month.iso),
    expected = expectedOnCard(spaceId, card, month),
)

/** The month in which the installment is due. */
internal fun StatementItem.statementMonth(): Month =
    checkNotNull(entry.statementMonth?.let(Month::parse)) + (installment - 1)

/** The statements due in the month. A card with nothing on it shows up only while it is active. */
internal fun Connection.statementsDue(spaceId: String, month: Month): List<StatementSummary> =
    cards(spaceId).map { (card, archived) -> summary(spaceId, card, month) to archived }
        .filterNot { (summary, archived) -> archived && summary.totalCents == 0L && summary.paidCents == 0L }
        .map { it.first }

internal fun Connection.statementItems(where: String, vararg values: Any?): List<StatementItem> = query(
    """
    SELECT $ENTRY_COLUMNS, i.number AS installment, i.amount_cents AS installment_cents, i.statement_month AS due_month,
        a.closing_day, a.due_day
    FROM $ENTRY_TABLES JOIN entry_installment i ON i.entry_id = e.id
    WHERE e.deleted_at IS NULL AND $where
    ORDER BY e.occurred_on DESC, e.created_at DESC, e.id
    """,
    *values,
) {
    val cycle = CardCycle(it.getInt("closing_day"), it.getInt("due_day"))
    val due = cycle.dueDate(checkNotNull(Month.parse(it.getString("due_month"))))
    StatementItem(it.toEntry(), it.getInt("installment"), it.getLong("installment_cents"), due.iso)
}

internal fun ResultSet.toAccount(): Account {
    val closingDay = getInt("closing_day")
    val card = if (wasNull()) null else CardDays(closingDay, getInt("due_day"))
    return Account(getString("id"), getString("name"), card)
}

/** Each card with whether it is archived. */
internal fun Connection.cards(spaceId: String): List<Pair<Account, Boolean>> = query(
    """
    SELECT id, name, closing_day, due_day, archived_at FROM account
    WHERE space_id = ? AND closing_day IS NOT NULL ORDER BY archived_at IS NOT NULL, position, name
    """,
    spaceId,
) { it.toAccount() to (it.getString("archived_at") != null) }

/** What repeats on the card and should be on the statement, although it was not recorded yet. */
internal fun Connection.expectedOnCard(spaceId: String, card: Account, statement: Month): List<PendingEntry> {
    val cycle = checkNotNull(card.card).let { CardCycle(it.closingDay, it.dueDay) }
    // A purchase is never due more than two months later.
    val expected = (2 downTo 0).flatMap { allPending(spaceId, statement + -it) }.filter {
        it.entry.accountId == card.id && cycle.statementFor(checkNotNull(CalendarDate.parse(it.entry.date))) == statement
    }
    return asSeenFrom(spaceId, expected)
}

private fun Connection.summary(spaceId: String, card: Account, month: Month): StatementSummary {
    val days = checkNotNull(card.card)
    val cycle = CardCycle(days.closingDay, days.dueDay)
    // An income on a card is a refund, so it lowers the statement.
    fun signed(kind: EntryKind, cents: Long) = if (kind == EntryKind.EXPENSE) cents else -cents
    val recorded = statementItems("e.account_id = ? AND i.statement_month = ?", card.id, month.iso)
        .sumOf { signed(it.entry.kind, it.amountCents) }
    val expected = expectedOnCard(spaceId, card, month).sumOf { signed(it.entry.kind, it.entry.amountCents) }
    val paid = transfers("t.to_account_id = ? AND t.statement_month = ?", card.id, month.iso).sumOf { it.amountCents }
    return StatementSummary(
        card.id, card.name, month.iso, cycle.closingDate(month).iso, cycle.dueDate(month).iso,
        totalCents = recorded + expected, paidCents = paid, expectedCents = expected,
    )
}
