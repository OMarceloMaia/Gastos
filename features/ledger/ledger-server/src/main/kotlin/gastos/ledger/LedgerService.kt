package gastos.ledger

import gastos.contracts.Account
import gastos.contracts.AccountInput
import gastos.contracts.Category
import gastos.contracts.CategoryInput
import gastos.contracts.CategoryTotal
import gastos.contracts.Entry
import gastos.contracts.EntryInput
import gastos.contracts.EntryKind
import gastos.contracts.LedgerOptions
import gastos.contracts.MonthView
import gastos.model.CalendarDate
import gastos.model.Month
import gastos.server.ApiFailure
import gastos.server.Database
import gastos.server.execute
import gastos.server.query
import java.sql.Connection
import java.time.Instant
import java.util.UUID

/** Callers must check access to the space first. Every query here is still limited to that space. */
class LedgerService(private val database: Database) {

    suspend fun options(spaceId: String): LedgerOptions = database.transaction { c ->
        c.createDefaults(spaceId)
        LedgerOptions(
            accounts = c.query(
                "SELECT id, name FROM account WHERE space_id = ? AND archived_at IS NULL ORDER BY position, name", spaceId,
            ) { Account(it.getString(1), it.getString(2)) },
            categories = c.query(
                "SELECT id, kind, name FROM category WHERE space_id = ? AND archived_at IS NULL ORDER BY position, name", spaceId,
            ) { Category(it.getString(1), EntryKind.valueOf(it.getString(2)), it.getString(3)) },
        )
    }

    suspend fun saveAccount(spaceId: String, id: String, input: AccountInput) {
        val name = validName(input.name)
        requireUuid(id)
        database.transaction { c ->
            c.requireFreeName("account", spaceId, id, name)
            if (c.execute("UPDATE account SET name = ?, archived_at = NULL WHERE id = ? AND space_id = ?", name, id, spaceId) == 0) {
                c.requireUnusedId("account", id)
                c.execute("INSERT INTO account (id, space_id, name, position) VALUES (?, ?, ?, 100)", id, spaceId, name)
            }
        }
    }

    /** The kind of an existing category never changes, because past entries depend on it. */
    suspend fun saveCategory(spaceId: String, id: String, input: CategoryInput) {
        val name = validName(input.name)
        requireUuid(id)
        database.transaction { c ->
            c.requireFreeName("category", spaceId, id, name, input.kind)
            if (c.execute("UPDATE category SET name = ?, archived_at = NULL WHERE id = ? AND space_id = ?", name, id, spaceId) == 0) {
                c.requireUnusedId("category", id)
                c.execute(
                    "INSERT INTO category (id, space_id, kind, name, position) VALUES (?, ?, ?, ?, 100)",
                    id, spaceId, input.kind.name, name,
                )
            }
        }
    }

    /** Archived items leave the form but stay on past entries. */
    suspend fun archiveAccount(spaceId: String, id: String) = archive("account", spaceId, id)

    suspend fun archiveCategory(spaceId: String, id: String) = archive("category", spaceId, id)

    /**
     * Creates or replaces an entry. The client chooses the id, so sending the same entry twice
     * is harmless. Saving a deleted entry brings it back.
     */
    suspend fun saveEntry(spaceId: String, userId: String, id: String, input: EntryInput) {
        requireUuid(id)
        val description = input.description.trim()
        if (input.amountCents !in 1..MAX_CENTS) throw ApiFailure(400, "Informe um valor maior que zero")
        if (description.length > 120) throw ApiFailure(400, "A descrição pode ter até 120 caracteres")
        val date = CalendarDate.parse(input.date)?.takeIf { it.month.year in 2000..2100 } ?: throw ApiFailure(400, "Data inválida")

        database.transaction { c ->
            if (c.query("SELECT 1 FROM account WHERE id = ? AND space_id = ?", input.accountId, spaceId) { true }.isEmpty()) {
                throw ApiFailure(400, "Escolha uma conta deste espaço")
            }
            val categoryKind = c.query("SELECT kind FROM category WHERE id = ? AND space_id = ?", input.categoryId, spaceId) { it.getString(1) }
            if (categoryKind != listOf(input.kind.name)) throw ApiFailure(400, "Escolha uma categoria deste espaço")

            val now = Instant.now().toString()
            val updated = c.execute(
                """
                UPDATE entry SET kind = ?, amount_cents = ?, description = ?, occurred_on = ?, account_id = ?,
                    category_id = ?, updated_at = ?, deleted_at = NULL
                WHERE id = ? AND space_id = ?
                """,
                input.kind.name, input.amountCents, description, date.iso, input.accountId, input.categoryId, now, id, spaceId,
            )
            if (updated == 0) {
                c.requireUnusedId("entry", id)
                c.execute(
                    """
                    INSERT INTO entry (id, space_id, kind, amount_cents, description, occurred_on, account_id,
                        category_id, created_by, created_at, updated_at)
                    VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?)
                    """,
                    id, spaceId, input.kind.name, input.amountCents, description, date.iso, input.accountId,
                    input.categoryId, userId, now, now,
                )
            }
        }
    }

    suspend fun deleteEntry(spaceId: String, id: String) {
        val now = Instant.now().toString()
        val deleted = database.transaction { c ->
            c.execute(
                "UPDATE entry SET deleted_at = ?, updated_at = ? WHERE id = ? AND space_id = ? AND deleted_at IS NULL",
                now, now, id, spaceId,
            )
        }
        if (deleted == 0) throw ApiFailure(404, "Lançamento não encontrado")
    }

    suspend fun month(spaceId: String, month: Month): MonthView {
        val entries = database.transaction { c ->
            c.entries("e.space_id = ? AND e.occurred_on >= ? AND e.occurred_on < ?", spaceId, month.iso, month.next().iso)
        }
        val expenses = entries.filter { it.kind == EntryKind.EXPENSE }
        return MonthView(
            month = month.iso,
            incomeCents = entries.filter { it.kind == EntryKind.INCOME }.sumOf { it.amountCents },
            expenseCents = expenses.sumOf { it.amountCents },
            expensesByCategory = expenses.groupBy { it.categoryId }
                .map { (id, items) -> CategoryTotal(id, items.first().categoryName, items.sumOf { it.amountCents }) }
                .sortedByDescending { it.amountCents },
            entries = entries,
        )
    }

    /** Opens directly in Excel in Portuguese: semicolons, decimal commas and a UTF-8 mark. */
    suspend fun exportCsv(spaceId: String): String {
        val entries = database.transaction { c -> c.entries("e.space_id = ?", spaceId) }.reversed()
        val rows = entries.map { e ->
            val sign = if (e.kind == EntryKind.EXPENSE) "-" else ""
            listOf(
                CalendarDate.parse(e.date)?.format() ?: e.date,
                if (e.kind == EntryKind.EXPENSE) "Gasto" else "Receita",
                csvText(e.description),
                csvText(e.categoryName),
                csvText(e.accountName),
                "$sign${e.amountCents / 100},${(e.amountCents % 100).toString().padStart(2, '0')}",
            ).joinToString(";")
        }
        return (listOf("\uFEFFData;Tipo;Descrição;Categoria;Conta;Valor") + rows).joinToString("\r\n", postfix = "\r\n")
    }

    /** The leading apostrophe stops a spreadsheet from running text that looks like a formula. */
    private fun csvText(text: String): String {
        val safe = if (text.firstOrNull() in listOf('=', '+', '-', '@', '\t', '\r')) "'$text" else text
        return "\"${safe.replace("\"", "\"\"")}\""
    }

    private suspend fun archive(table: String, spaceId: String, id: String) {
        val archived = database.transaction { c ->
            c.execute(
                "UPDATE $table SET archived_at = ? WHERE id = ? AND space_id = ? AND archived_at IS NULL",
                Instant.now().toString(), id, spaceId,
            )
        }
        if (archived == 0) throw ApiFailure(404, "Item não encontrado")
    }

    private fun Connection.entries(where: String, vararg values: Any?): List<Entry> = query(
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

    private fun Connection.createDefaults(spaceId: String) {
        if (query("SELECT 1 FROM account WHERE space_id = ? LIMIT 1", spaceId) { true }.isNotEmpty()) return
        DEFAULT_ACCOUNTS.forEachIndexed { i, name ->
            execute("INSERT INTO account (id, space_id, name, position) VALUES (?, ?, ?, ?)", newId(), spaceId, name, i)
        }
        DEFAULT_CATEGORIES.forEach { (kind, names) ->
            names.forEachIndexed { i, name ->
                execute(
                    "INSERT INTO category (id, space_id, kind, name, position) VALUES (?, ?, ?, ?, ?)",
                    newId(), spaceId, kind.name, name, i,
                )
            }
        }
    }

    private fun Connection.requireFreeName(table: String, spaceId: String, id: String, name: String, kind: EntryKind? = null) {
        val names = if (kind == null) {
            query("SELECT name FROM $table WHERE space_id = ? AND id <> ? AND archived_at IS NULL", spaceId, id) { it.getString(1) }
        } else {
            query(
                "SELECT name FROM $table WHERE space_id = ? AND id <> ? AND archived_at IS NULL AND kind = ?", spaceId, id, kind.name,
            ) { it.getString(1) }
        }
        if (names.any { it.equals(name, ignoreCase = true) }) throw ApiFailure(409, "Já existe um item com este nome")
    }

    /** Reached only when the id is not in this space, so an existing row belongs to someone else. */
    private fun Connection.requireUnusedId(table: String, id: String) {
        if (query("SELECT 1 FROM $table WHERE id = ?", id) { true }.isNotEmpty()) throw ApiFailure(409, "Identificador já usado")
    }

    private fun validName(name: String): String =
        name.trim().takeIf { it.length in 1..40 } ?: throw ApiFailure(400, "Use um nome de até 40 caracteres")

    private fun requireUuid(id: String) {
        if (!UUID_FORMAT.matches(id)) throw ApiFailure(400, "Identificador inválido")
    }

    private fun newId() = UUID.randomUUID().toString()

    private companion object {
        const val MAX_CENTS = 99_999_999_999
        val UUID_FORMAT = Regex("[0-9a-f]{8}(-[0-9a-f]{4}){3}-[0-9a-f]{12}")
        val DEFAULT_ACCOUNTS = listOf("Conta corrente", "Dinheiro")
        val DEFAULT_CATEGORIES = mapOf(
            EntryKind.EXPENSE to listOf(
                "Mercado", "Moradia", "Contas da casa", "Transporte", "Restaurantes",
                "Saúde", "Lazer", "Assinaturas", "Educação", "Outros gastos",
            ),
            EntryKind.INCOME to listOf("Salário", "Outras receitas"),
        )
    }
}
