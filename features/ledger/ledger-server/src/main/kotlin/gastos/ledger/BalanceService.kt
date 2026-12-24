package gastos.ledger

import gastos.contracts.AccountBalance
import gastos.contracts.BalanceInput
import gastos.contracts.Transfer
import gastos.contracts.TransferInput
import gastos.server.ApiFailure
import gastos.server.Database
import gastos.server.execute
import gastos.server.query
import java.sql.Connection
import java.time.Instant

/**
 * How much each account has, and transfers between accounts.
 * Callers must check access to the space first.
 */
class BalanceService(private val database: Database) {

    /** Balances at the end of the date. Credit cards are left out, because they hold debts, not money. An archived account shows up only while it still holds money. */
    suspend fun balances(spaceId: String, date: String): List<AccountBalance> {
        requireValidDate(date)
        return database.transaction { c ->
            c.query(
                """
                SELECT id, name, archived_at IS NOT NULL, opening_balance_cents
                FROM account WHERE space_id = ? AND closing_day IS NULL ORDER BY archived_at IS NOT NULL, position, name
                """,
                spaceId,
            ) {
                val opening = it.getLong(4).takeUnless { _ -> it.wasNull() }
                AccountBalance(it.getString(1), it.getString(2), it.getInt(3) == 1, opening)
            }.map { account ->
                account.copy(balanceCents = account.balanceCents?.let { it + c.movements(account.id, date) })
            }.filterNot { it.archived && (it.balanceCents ?: 0L) == 0L }
        }
    }

    /** Stores the opening balance that makes the account match what the bank shows on that date. */
    suspend fun setBalance(spaceId: String, accountId: String, input: BalanceInput) {
        requireValidDate(input.date)
        if (input.balanceCents !in -MAX_CENTS..MAX_CENTS) throw ApiFailure(400, "Saldo inválido")
        val updated = database.transaction { c ->
            c.execute(
                "UPDATE account SET opening_balance_cents = ? WHERE id = ? AND space_id = ? AND closing_day IS NULL",
                input.balanceCents - c.movements(accountId, input.date), accountId, spaceId,
            )
        }
        if (updated == 0) throw ApiFailure(404, "Conta não encontrada")
    }

    /** Creates or replaces a transfer. Works like an entry: the client chooses the id, and saving a deleted one restores it. */
    suspend fun saveTransfer(spaceId: String, userId: String, id: String, input: TransferInput) {
        requireUuid(id)
        requireValidAmount(input.amountCents)
        requireValidDate(input.date)
        val description = validDescription(input.description)
        input.statementMonth?.let(::requireValidMonth)
        if (input.fromAccountId == input.toAccountId) throw ApiFailure(400, "Escolha duas contas diferentes")

        database.transaction { c ->
            c.requireOwnAccount(spaceId, input.fromAccountId)
            c.requireOwnAccount(spaceId, input.toAccountId)
            if (c.cardCycle(input.fromAccountId) != null) throw ApiFailure(400, "Escolha uma conta, não um cartão, para o dinheiro sair")
            val paysCard = c.cardCycle(input.toAccountId) != null
            if (paysCard && input.statementMonth == null) throw ApiFailure(400, "Escolha a fatura que está sendo paga")
            if (!paysCard && input.statementMonth != null) throw ApiFailure(400, "Só cartões têm fatura")
            val now = Instant.now().toString()
            val updated = c.execute(
                """
                UPDATE transfer SET amount_cents = ?, description = ?, occurred_on = ?, from_account_id = ?,
                    to_account_id = ?, statement_month = ?, updated_at = ?, deleted_at = NULL
                WHERE id = ? AND space_id = ?
                """,
                input.amountCents, description, input.date, input.fromAccountId, input.toAccountId, input.statementMonth,
                now, id, spaceId,
            )
            if (updated == 0) {
                c.requireUnusedId("transfer", id)
                c.execute(
                    """
                    INSERT INTO transfer (id, space_id, amount_cents, description, occurred_on, from_account_id,
                        to_account_id, statement_month, created_by, created_at, updated_at)
                    VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?)
                    """,
                    id, spaceId, input.amountCents, description, input.date, input.fromAccountId, input.toAccountId,
                    input.statementMonth, userId, now, now,
                )
            }
        }
    }

    suspend fun deleteTransfer(spaceId: String, id: String) {
        val now = Instant.now().toString()
        val deleted = database.transaction { c ->
            c.execute(
                "UPDATE transfer SET deleted_at = ?, updated_at = ? WHERE id = ? AND space_id = ? AND deleted_at IS NULL",
                now, now, id, spaceId,
            )
        }
        if (deleted == 0) throw ApiFailure(404, "Transferência não encontrada")
    }

    /** Everything that entered the account minus everything that left it, up to the end of the date. */
    private fun Connection.movements(accountId: String, date: String): Long = query(
        """
        SELECT
            (SELECT COALESCE(SUM(CASE kind WHEN 'INCOME' THEN amount_cents ELSE -amount_cents END), 0)
                FROM entry WHERE account_id = ? AND occurred_on <= ? AND deleted_at IS NULL)
            + (SELECT COALESCE(SUM(CASE WHEN to_account_id = ? THEN amount_cents ELSE -amount_cents END), 0)
                FROM transfer WHERE (from_account_id = ? OR to_account_id = ?) AND occurred_on <= ? AND deleted_at IS NULL)
        """,
        accountId, date, accountId, accountId, accountId, date,
    ) { it.getLong(1) }.single()
}

internal fun Connection.transfers(where: String, vararg values: Any?): List<Transfer> = query(
    """
    SELECT t.id, t.amount_cents, t.description, t.occurred_on, t.from_account_id, f.name AS from_name,
        t.to_account_id, d.name AS to_name, t.created_by, t.statement_month
    FROM transfer t JOIN account f ON f.id = t.from_account_id JOIN account d ON d.id = t.to_account_id
    WHERE t.deleted_at IS NULL AND $where
    ORDER BY t.occurred_on DESC, t.created_at DESC, t.id
    """,
    *values,
) {
    Transfer(
        id = it.getString("id"),
        amountCents = it.getLong("amount_cents"),
        description = it.getString("description"),
        date = it.getString("occurred_on"),
        fromAccountId = it.getString("from_account_id"),
        fromAccountName = it.getString("from_name"),
        toAccountId = it.getString("to_account_id"),
        toAccountName = it.getString("to_name"),
        createdBy = it.getString("created_by"),
        statementMonth = it.getString("statement_month"),
    )
}
