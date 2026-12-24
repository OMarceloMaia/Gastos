package gastos.ledger

import gastos.contracts.Account
import gastos.contracts.AccountInput
import gastos.contracts.Category
import gastos.contracts.CardDays
import gastos.contracts.CardView
import gastos.contracts.CategoryInput
import gastos.contracts.CategoryTotal
import gastos.contracts.EntryInput
import gastos.contracts.EntryKind
import gastos.contracts.LedgerOptions
import gastos.contracts.MonthView
import gastos.contracts.RecurrenceAfterDelete
import gastos.model.CalendarDate
import gastos.model.Month
import gastos.server.ApiFailure
import gastos.server.Database
import gastos.server.execute
import gastos.server.query
import java.sql.Connection
import java.time.Instant
import java.util.UUID
import kotlin.math.abs

/** Callers must check access to the space first. Every query here is still limited to that space. */
class LedgerService(private val database: Database) {

    suspend fun options(spaceId: String): LedgerOptions = database.transaction { c ->
        c.createDefaults(spaceId)
        LedgerOptions(
            accounts = c.query(
                """
                SELECT id, name, closing_day, due_day FROM account
                WHERE space_id = ? AND archived_at IS NULL ORDER BY closing_day IS NOT NULL, position, name
                """,
                spaceId,
            ) { it.toAccount() },
            categories = c.query(
                "SELECT id, kind, name FROM category WHERE space_id = ? AND archived_at IS NULL ORDER BY position, name", spaceId,
            ) { Category(it.getString(1), EntryKind.valueOf(it.getString(2)), it.getString(3)) },
        )
    }

    suspend fun saveAccount(spaceId: String, id: String, input: AccountInput) {
        val name = validName(input.name)
        requireUuid(id)
        val days = input.card
        if (days != null) requireValidDays(days)
        database.transaction { c ->
            c.requireFreeName("account", spaceId, id, name)
            val updated = c.execute("UPDATE account SET name = ?, archived_at = NULL WHERE id = ? AND space_id = ?", name, id, spaceId)
            if (updated == 0) {
                c.requireUnusedId("account", id)
                c.execute(
                    "INSERT INTO account (id, space_id, name, position, closing_day, due_day) VALUES (?, ?, ?, 100, ?, ?)",
                    id, spaceId, name, days?.closingDay, days?.dueDay,
                )
            } else if (days != null) {
                if (c.cardCycle(id) == null) throw ApiFailure(400, "Uma conta não pode virar cartão")
                // Purchases already recorded stay on the statements they are in.
                c.execute("UPDATE account SET closing_day = ?, due_day = ? WHERE id = ?", days.closingDay, days.dueDay, id)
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
        val valid = input.validated()
        requireUuid(id)
        database.transaction { it.putEntry(spaceId, userId, id, valid) }
    }

    /** Both steps happen together, so the entry never disappears while the month comes back as pending. */
    suspend fun deleteEntry(spaceId: String, id: String, recurrence: RecurrenceAfterDelete = RecurrenceAfterDelete.PENDING) {
        val now = Instant.now().toString()
        database.transaction { c ->
            val entry = c.entries("e.id = ? AND e.space_id = ?", id, spaceId).firstOrNull()
                ?: throw ApiFailure(404, "Lançamento não encontrado")
            c.execute("UPDATE entry SET deleted_at = ?, updated_at = ? WHERE id = ?", now, now, id)
            val confirmed = entry.recurrence ?: return@transaction
            val month = checkNotNull(Month.parse(confirmed.month))
            when (recurrence) {
                RecurrenceAfterDelete.PENDING -> Unit
                RecurrenceAfterDelete.SKIP -> c.setOccurrence(confirmed.ruleId, month, null)
                RecurrenceAfterDelete.END -> c.endRule(spaceId, confirmed.ruleId, month)
            }
        }
    }

    suspend fun month(spaceId: String, month: Month, cardView: CardView = CardView.STATEMENT): MonthView {
        val range = arrayOf(spaceId, month.iso, month.next().iso)
        return database.transaction { c ->
            val entries = c.entries("e.space_id = ? AND e.occurred_on >= ? AND e.occurred_on < ?", *range)
            val counted = when (cardView) {
                CardView.PURCHASE -> entries.map { it to it.amountCents }
                CardView.STATEMENT -> entries.filterNot { it.onCard }.map { it to it.amountCents } +
                    c.statementItems("e.space_id = ? AND i.statement_month = ?", spaceId, month.iso).map { it.entry to it.amountCents }
            }
            val expenses = counted.filter { (entry, _) -> entry.kind == EntryKind.EXPENSE }
            MonthView(
                month = month.iso,
                incomeCents = counted.filter { (entry, _) -> entry.kind == EntryKind.INCOME }.sumOf { it.second },
                expenseCents = expenses.sumOf { it.second },
                expensesByCategory = expenses.groupBy { (entry, _) -> entry.categoryId }
                    .map { (id, items) -> CategoryTotal(id, items.first().first.categoryName, items.sumOf { it.second }) }
                    .sortedByDescending { it.amountCents },
                entries = entries,
                pending = c.pendingEntries(spaceId, month),
                transfers = c.transfers("t.space_id = ? AND t.occurred_on >= ? AND t.occurred_on < ?", *range),
                statements = c.statementsDue(spaceId, month),
            )
        }
    }

    /**
     * Opens directly in Excel in Portuguese: semicolons, decimal commas and a UTF-8 mark.
     * A transfer takes two rows, one leaving and one arriving, so the values always add up.
     */
    suspend fun exportCsv(spaceId: String): String {
        val (entries, transfers) = database.transaction { c ->
            c.entries("e.space_id = ?", spaceId) to c.transfers("t.space_id = ?", spaceId)
        }
        val entryRows = entries.reversed().map { e ->
            val isExpense = e.kind == EntryKind.EXPENSE
            val cents = if (isExpense) -e.amountCents else e.amountCents
            e.date to csvRow(e.date, if (isExpense) "Gasto" else "Receita", e.description, e.categoryName, e.accountName, cents)
        }
        val transferRows = transfers.reversed().flatMap { t ->
            listOf(
                t.date to csvRow(t.date, "Transferência", t.description, "", t.fromAccountName, -t.amountCents),
                t.date to csvRow(t.date, "Transferência", t.description, "", t.toAccountName, t.amountCents),
            )
        }
        val rows = (entryRows + transferRows).sortedBy { it.first }.map { it.second }
        return (listOf("\uFEFFData;Tipo;Descrição;Categoria;Conta;Valor") + rows).joinToString("\r\n", postfix = "\r\n")
    }

    private fun csvRow(date: String, type: String, description: String, category: String, account: String, cents: Long): String {
        val sign = if (cents < 0) "-" else ""
        val absolute = abs(cents)
        return listOf(
            CalendarDate.parse(date)?.format() ?: date,
            type,
            csvText(description),
            csvText(category),
            csvText(account),
            "$sign${absolute / 100},${(absolute % 100).toString().padStart(2, '0')}",
        ).joinToString(";")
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

    private fun requireValidDays(days: CardDays) {
        if (days.closingDay !in 1..31 || days.dueDay !in 1..31) throw ApiFailure(400, "Use dias de 1 a 31")
        if (days.closingDay == days.dueDay) throw ApiFailure(400, "Fechamento e vencimento precisam ser em dias diferentes")
    }

    private fun validName(name: String): String =
        name.trim().takeIf { it.length in 1..40 } ?: throw ApiFailure(400, "Use um nome de até 40 caracteres")

    private fun newId() = UUID.randomUUID().toString()

    private companion object {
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
