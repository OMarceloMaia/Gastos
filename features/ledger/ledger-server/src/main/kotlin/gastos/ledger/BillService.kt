package gastos.ledger

import gastos.contracts.EntryInput
import gastos.contracts.EntryKind
import gastos.contracts.PendingEntry
import gastos.model.Month
import gastos.server.ApiFailure
import gastos.server.Database
import gastos.server.execute
import gastos.server.query
import java.sql.Connection
import java.time.Instant

/**
 * Something to pay or to receive once, on a date. It only becomes an entry, with the same id, when someone confirms it.
 * Until then it changes neither the spending nor the balances. Callers must check access to the space first.
 */
class BillService(private val database: Database) {

    /** Creates or replaces a bill. An entry with the same id goes back to being a bill, because it was not paid after all. */
    suspend fun save(spaceId: String, userId: String, id: String, input: EntryInput) {
        val bill = input.validated()
        requireUuid(id)
        database.transaction { c ->
            c.requireOwnAccountAndCategory(spaceId, bill)
            if (c.cardCycle(bill.accountId) != null) throw ApiFailure(400, "Uma compra no cartão já entra na fatura")
            c.returnToBill(spaceId, id)
            val updated = c.execute(
                """
                UPDATE bill SET kind = ?, amount_cents = ?, description = ?, due_on = ?, account_id = ?, category_id = ?, shared_with = ?
                WHERE id = ? AND space_id = ?
                """,
                bill.kind.name, bill.amountCents, bill.description, bill.date, bill.accountId, bill.categoryId, bill.sharedWith, id, spaceId,
            )
            if (updated == 0) {
                c.requireUnusedId("bill", id)
                c.execute(
                    """
                    INSERT INTO bill (id, space_id, kind, amount_cents, description, due_on, account_id, category_id, shared_with, created_by)
                    VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?, ?)
                    """,
                    id, spaceId, bill.kind.name, bill.amountCents, bill.description, bill.date, bill.accountId, bill.categoryId,
                    bill.sharedWith, userId,
                )
            }
        }
    }

    private fun Connection.returnToBill(spaceId: String, id: String) {
        val entry = entries("e.id = ? AND e.space_id = ?", id, spaceId).firstOrNull() ?: return
        // That one goes back to its month by being deleted.
        if (entry.recurrence != null) throw ApiFailure(400, "Este lançamento se repete")
        val now = Instant.now().toString()
        execute("UPDATE entry SET deleted_at = ?, updated_at = ? WHERE id = ?", now, now, id)
    }

    suspend fun delete(spaceId: String, id: String) {
        val deleted = database.transaction { it.execute("DELETE FROM bill WHERE id = ? AND space_id = ?", id, spaceId) }
        if (deleted == 0) throw notFound()
    }

    /** Creates the entry and removes the bill, both or neither. */
    suspend fun confirm(spaceId: String, userId: String, id: String, input: EntryInput) {
        val entry = input.validated()
        database.transaction { c ->
            if (c.execute("DELETE FROM bill WHERE id = ? AND space_id = ?", id, spaceId) == 0) {
                // Someone else confirmed first, or this is a retry after a lost connection.
                if (c.entries("e.id = ? AND e.space_id = ?", id, spaceId).isEmpty()) throw notFound()
                return@transaction
            }
            c.putEntry(spaceId, userId, id, entry)
        }
    }

    private fun notFound() = ApiFailure(404, "Esta conta não está mais pendente")
}

/** Also the ones shared with the space. */
internal fun Connection.bills(spaceId: String, month: Month): List<PendingEntry> = query(
    """
    SELECT b.*, a.name AS account_name, c.name AS category_name
    FROM bill b JOIN account a ON a.id = b.account_id JOIN category c ON c.id = b.category_id
    WHERE (b.space_id = ? OR b.shared_with = ?) AND b.due_on >= ? AND b.due_on < ?
    ORDER BY b.due_on, b.description
    """,
    spaceId, spaceId, month.iso, month.next().iso,
) {
    PendingEntry(
        id = it.getString("id"),
        spaceId = it.getString("space_id"),
        repeats = false,
        entry = EntryInput(
            kind = EntryKind.valueOf(it.getString("kind")),
            amountCents = it.getLong("amount_cents"),
            description = it.getString("description"),
            date = it.getString("due_on"),
            accountId = it.getString("account_id"),
            categoryId = it.getString("category_id"),
            sharedWith = it.getString("shared_with"),
        ),
        accountName = it.getString("account_name"),
        categoryName = it.getString("category_name"),
        onCard = false,
        createdBy = it.getString("created_by"),
    )
}
