package gastos.ledger

import gastos.contracts.Entry
import gastos.contracts.EntryInput
import gastos.contracts.EntryKind
import gastos.model.CalendarDate
import gastos.server.ApiFailure
import gastos.server.execute
import gastos.server.query
import java.sql.Connection
import java.time.Instant

// Entry rules shared by the services of this feature. Each function runs inside the caller's transaction.

internal const val MAX_CENTS = 99_999_999_999
private val UUID_FORMAT = Regex("[0-9a-f]{8}(-[0-9a-f]{4}){3}-[0-9a-f]{12}")

internal fun requireUuid(id: String) {
    if (!UUID_FORMAT.matches(id)) throw ApiFailure(400, "Identificador inválido")
}

/** Checks everything that does not depend on the database. */
internal fun EntryInput.validated(): EntryInput {
    requireValidAmount(amountCents)
    requireValidDate(date)
    return copy(description = validDescription(description))
}

internal fun requireValidAmount(cents: Long) {
    if (cents !in 1..MAX_CENTS) throw ApiFailure(400, "Informe um valor maior que zero")
}

internal fun requireValidDate(date: String) {
    CalendarDate.parse(date)?.takeIf { it.month.year in 2000..2100 } ?: throw ApiFailure(400, "Data inválida")
}

internal fun validDescription(description: String): String =
    description.trim().takeIf { it.length <= 120 } ?: throw ApiFailure(400, "A descrição pode ter até 120 caracteres")

internal fun Connection.requireOwnAccount(spaceId: String, accountId: String) {
    if (query("SELECT 1 FROM account WHERE id = ? AND space_id = ?", accountId, spaceId) { true }.isEmpty()) {
        throw ApiFailure(400, "Escolha uma conta deste espaço")
    }
}

internal fun Connection.requireOwnAccountAndCategory(spaceId: String, input: EntryInput) {
    requireOwnAccount(spaceId, input.accountId)
    val kind = query("SELECT kind FROM category WHERE id = ? AND space_id = ?", input.categoryId, spaceId) { it.getString(1) }
    if (kind != listOf(input.kind.name)) throw ApiFailure(400, "Escolha uma categoria deste espaço")
}

/** Call it only when the id was not found in this space, so an existing row belongs to someone else. */
internal fun Connection.requireUnusedId(table: String, id: String) {
    if (query("SELECT 1 FROM $table WHERE id = ?", id) { true }.isNotEmpty()) throw ApiFailure(409, "Identificador já usado")
}

/** Expects an input that went through [validated]. */
internal fun Connection.putEntry(spaceId: String, userId: String, id: String, input: EntryInput) {
    requireOwnAccountAndCategory(spaceId, input)
    val now = Instant.now().toString()
    val updated = execute(
        """
        UPDATE entry SET kind = ?, amount_cents = ?, description = ?, occurred_on = ?, account_id = ?,
            category_id = ?, updated_at = ?, deleted_at = NULL
        WHERE id = ? AND space_id = ?
        """,
        input.kind.name, input.amountCents, input.description, input.date, input.accountId, input.categoryId, now, id, spaceId,
    )
    if (updated > 0) return
    requireUnusedId("entry", id)
    execute(
        """
        INSERT INTO entry (id, space_id, kind, amount_cents, description, occurred_on, account_id,
            category_id, created_by, created_at, updated_at)
        VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?)
        """,
        id, spaceId, input.kind.name, input.amountCents, input.description, input.date, input.accountId,
        input.categoryId, userId, now, now,
    )
}

internal fun Connection.entries(where: String, vararg values: Any?): List<Entry> = query(
    """
    SELECT e.id, e.kind, e.amount_cents, e.description, e.occurred_on, e.account_id, a.name AS account_name,
        e.category_id, c.name AS category_name, e.created_by
    FROM entry e JOIN account a ON a.id = e.account_id JOIN category c ON c.id = e.category_id
    WHERE e.deleted_at IS NULL AND $where
    ORDER BY e.occurred_on DESC, e.created_at DESC, e.id
    """,
    *values,
) {
    Entry(
        id = it.getString("id"),
        kind = EntryKind.valueOf(it.getString("kind")),
        amountCents = it.getLong("amount_cents"),
        description = it.getString("description"),
        date = it.getString("occurred_on"),
        accountId = it.getString("account_id"),
        accountName = it.getString("account_name"),
        categoryId = it.getString("category_id"),
        categoryName = it.getString("category_name"),
        createdBy = it.getString("created_by"),
    )
}
