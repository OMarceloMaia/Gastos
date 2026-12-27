package gastos.ledger

import gastos.contracts.Account
import gastos.contracts.Entry
import gastos.contracts.EntryKind
import gastos.contracts.PendingEntry
import gastos.contracts.SharedCard
import gastos.contracts.StatementItem
import gastos.model.Month
import gastos.server.Database
import gastos.server.execute
import gastos.server.query
import java.sql.Connection
import java.text.Normalizer
import java.util.UUID

/*
 * An expense stays in the space of whoever paid it, and it can also show up in the space that everyone shares. There,
 * nobody sees the account or the card, and the category is the one that has the same name in that space.
 */

/** Creates the categories that a space still needs to show what the others share with it. */
class SharingService(private val database: Database) {

    suspend fun matchCategories(spaceId: String) = database.transaction { c ->
        val shared = c.query(
            """
            SELECT DISTINCT c.name FROM category c JOIN (
                SELECT category_id FROM entry WHERE shared_with = ? AND deleted_at IS NULL
                UNION SELECT category_id FROM recurring_rule WHERE shared_with = ?
                UNION SELECT category_id FROM bill WHERE shared_with = ?
            ) s ON s.category_id = c.id
            """,
            spaceId, spaceId, spaceId,
        ) { it.getString(1) }
        if (shared.isEmpty()) return@transaction
        c.createDefaults(spaceId)
        val known = c.expenseCategories(spaceId).keys
        shared.distinctBy { it.normalized() }.filter { it.normalized() !in known }.forEach { name ->
            c.execute(
                "INSERT INTO category (id, space_id, kind, name, position) VALUES (?, ?, ?, ?, 100)",
                UUID.randomUUID().toString(), spaceId, EntryKind.EXPENSE.name, name,
            )
        }
    }
}

/** Every category by its name, the active ones first in case of a tie. */
private fun Connection.expenseCategories(spaceId: String): Map<String, String> = query(
    "SELECT name, id FROM category WHERE space_id = ? AND kind = 'EXPENSE' ORDER BY archived_at IS NULL, position DESC", spaceId,
) { it.getString(1).normalized() to it.getString(2) }.toMap()

/** How a space sees what comes from the others. Its own items stay as they are. */
private class SharedView(connection: Connection, private val spaceId: String) {
    private val categories by lazy { connection.expenseCategories(spaceId) }

    private fun category(id: String, name: String) = categories[name.normalized()] ?: id

    fun of(entry: Entry): Entry = if (entry.spaceId == spaceId) {
        entry
    } else {
        entry.copy(accountId = "", accountName = "", categoryId = category(entry.categoryId, entry.categoryName))
    }

    fun of(pending: PendingEntry): PendingEntry = if (pending.spaceId == spaceId) {
        pending
    } else {
        pending.copy(
            entry = pending.entry.copy(accountId = "", categoryId = category(pending.entry.categoryId, pending.categoryName)),
            accountName = "",
        )
    }
}

internal fun Connection.asSeenFrom(spaceId: String, pending: List<PendingEntry>): List<PendingEntry> =
    SharedView(this, spaceId).let { view -> pending.map(view::of) }

/** The entries of a space and the ones shared with it. */
internal fun Connection.visibleEntries(spaceId: String, where: String, vararg values: Any?): List<Entry> {
    val view = SharedView(this, spaceId)
    return entries("(e.space_id = ? OR e.shared_with = ?) AND $where", spaceId, spaceId, *values).map(view::of)
}

/** The same as [visibleEntries], for each installment on the cards. */
internal fun Connection.visibleItems(spaceId: String, where: String, vararg values: Any?): List<StatementItem> {
    val view = SharedView(this, spaceId)
    return statementItems("(e.space_id = ? OR e.shared_with = ?) AND $where", spaceId, spaceId, *values)
        .map { it.copy(entry = view.of(it.entry)) }
}

/** The cards of the others that have something shared with the space. Their names must never leave the server. */
private fun Connection.cardsOfOthers(spaceId: String): List<Account> = query(
    """
    SELECT id, name, closing_day, due_day FROM account
    WHERE closing_day IS NOT NULL AND space_id <> ? AND id IN (
        SELECT account_id FROM entry WHERE shared_with = ? AND deleted_at IS NULL
        UNION SELECT account_id FROM recurring_rule WHERE shared_with = ?
    ) ORDER BY id
    """,
    spaceId, spaceId, spaceId,
) { it.toAccount() }

/** The cards that weigh on the spending of a space: its own, and the ones behind what is shared with it. */
internal fun Connection.cardsBehind(spaceId: String): List<Account> = cards(spaceId).map { it.first } + cardsOfOthers(spaceId)

/** What the others share from their cards and is due in the month, one item for each card. */
internal fun Connection.sharedCards(spaceId: String, month: Month): List<SharedCard> {
    val view = SharedView(this, spaceId)
    return cardsOfOthers(spaceId).mapNotNull { card ->
        val items = statementItems(
            "e.shared_with = ? AND e.account_id = ? AND i.statement_month = ?", spaceId, card.id, month.iso,
        ).map { it.copy(entry = view.of(it.entry)) }
        val expected = expectedOnCard(spaceId, card, month)
        val owner = items.firstOrNull()?.entry?.createdBy ?: expected.firstOrNull()?.createdBy ?: return@mapNotNull null
        SharedCard(owner, checkNotNull(card.card).toCycle().dueDate(month).iso, items, expected)
    }.sortedBy { it.dueDate }
}

internal fun String.normalized(): String =
    Normalizer.normalize(lowercase(), Normalizer.Form.NFD).replace(Regex("\\p{M}+"), "").replace('\u00A0', ' ')
