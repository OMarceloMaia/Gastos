package gastos.ledger

import gastos.contracts.CardDays
import gastos.contracts.Entry
import gastos.contracts.EntryInput
import gastos.contracts.EntryKind
import gastos.contracts.Recurrence
import gastos.model.CalendarDate
import gastos.model.CardCycle
import gastos.model.Money
import gastos.model.Month
import gastos.server.ApiFailure
import gastos.server.execute
import gastos.server.query
import java.sql.Connection
import java.sql.ResultSet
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
    paidOn?.let(::requireValidDate)
    if (installments !in 1..48) throw ApiFailure(400, "Use de 1 a 48 parcelas")
    if (paidInstallments !in 0 until installments) throw ApiFailure(400, "As parcelas já pagas precisam ser menos que o total")
    if (amountCents < installments) throw ApiFailure(400, "Valor baixo demais para tantas parcelas")
    statementMonth?.let(::requireValidMonth)
    if (sharedWith != null && kind != EntryKind.EXPENSE) throw ApiFailure(400, "Só um gasto pode ser compartilhado")
    return copy(description = validDescription(description))
}

internal fun requireValidAmount(cents: Long) {
    if (cents !in 1..MAX_CENTS) throw ApiFailure(400, "Informe um valor maior que zero")
}

internal fun requireValidDate(date: String) {
    CalendarDate.parse(date)?.takeIf { it.month.year in 2000..2100 } ?: throw ApiFailure(400, "Data inválida")
}

internal fun requireValidMonth(month: String) {
    Month.parse(month)?.takeIf { it.year in 2000..2105 } ?: throw ApiFailure(400, "Mês inválido")
}

internal fun validDescription(description: String): String =
    description.trim().takeIf { it.length <= 120 } ?: throw ApiFailure(400, "A descrição pode ter até 120 caracteres")

internal fun validName(name: String): String =
    name.trim().takeIf { it.length in 1..40 } ?: throw ApiFailure(400, "Use um nome de até 40 caracteres")

internal fun requireValidDays(days: CardDays) {
    if (days.closingDay !in 1..31 || days.dueDay !in 1..31) throw ApiFailure(400, "Use dias de 1 a 31")
    if (days.closingDay == days.dueDay) throw ApiFailure(400, "Fechamento e vencimento precisam ser em dias diferentes")
}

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

/** The cycle of a credit card, or null for any other account. */
internal fun Connection.cardCycle(accountId: String): CardCycle? =
    query("SELECT closing_day, due_day FROM account WHERE id = ? AND closing_day IS NOT NULL", accountId) {
        CardCycle(it.getInt(1), it.getInt(2))
    }.firstOrNull()

/** Expects an input that went through [validated]. */
internal fun Connection.putEntry(spaceId: String, userId: String, id: String, input: EntryInput) {
    requireOwnAccountAndCategory(spaceId, input)
    val cycle = cardCycle(input.accountId)
    if (cycle == null && input.installments > 1) throw ApiFailure(400, "Só compras no cartão podem ser parceladas")
    val firstStatement = cycle?.let {
        input.statementMonth?.let(Month::parse) ?: it.statementFor(checkNotNull(CalendarDate.parse(input.date)))
    }

    // A statement has its own payment.
    val paidOn = input.paidOn.takeIf { cycle == null && it != input.date }

    val now = Instant.now().toString()
    val updated = execute(
        """
        UPDATE entry SET kind = ?, amount_cents = ?, description = ?, occurred_on = ?, account_id = ?, category_id = ?,
            installments = ?, paid_installments = ?, statement_month = ?, shared_with = ?, paid_on = ?,
            updated_at = ?, deleted_at = NULL
        WHERE id = ? AND space_id = ?
        """,
        input.kind.name, input.amountCents, input.description, input.date, input.accountId, input.categoryId,
        input.installments, input.paidInstallments, firstStatement?.iso, input.sharedWith, paidOn, now, id, spaceId,
    )
    if (updated == 0) {
        requireUnusedId("entry", id)
        execute(
            """
            INSERT INTO entry (id, space_id, kind, amount_cents, description, occurred_on, account_id, category_id,
                installments, paid_installments, statement_month, shared_with, paid_on, created_by, created_at, updated_at)
            VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?)
            """,
            id, spaceId, input.kind.name, input.amountCents, input.description, input.date, input.accountId, input.categoryId,
            input.installments, input.paidInstallments, firstStatement?.iso, input.sharedWith, paidOn, userId, now, now,
        )
    }

    execute("DELETE FROM entry_installment WHERE entry_id = ?", id)
    if (firstStatement != null) addInstallments(id, input, firstStatement)
}

/** Puts each installment that is not paid yet on its statement. */
internal fun Connection.addInstallments(id: String, input: EntryInput, firstStatement: Month) {
    Money(input.amountCents).split(input.installments).forEachIndexed { index, amount ->
        if (index < input.paidInstallments) return@forEachIndexed
        execute(
            "INSERT INTO entry_installment (entry_id, number, statement_month, amount_cents) VALUES (?, ?, ?, ?)",
            id, index + 1, (firstStatement + index).iso, amount.cents,
        )
    }
}

internal const val ENTRY_COLUMNS = """
    e.id, e.space_id, e.shared_with, e.kind, e.amount_cents, e.description, e.occurred_on, e.account_id, a.name AS account_name,
    e.category_id, c.name AS category_name, e.created_by, a.closing_day IS NOT NULL AS on_card,
    e.installments, e.paid_installments, e.statement_month, e.paid_on,
    (SELECT o.rule_id FROM recurring_occurrence o WHERE o.entry_id = e.id LIMIT 1) AS rule_id,
    (SELECT o.month FROM recurring_occurrence o WHERE o.entry_id = e.id LIMIT 1) AS rule_month
"""

internal const val ENTRY_TABLES =
    "entry e JOIN account a ON a.id = e.account_id JOIN category c ON c.id = e.category_id"

internal fun ResultSet.toEntry() = Entry(
    id = getString("id"),
    spaceId = getString("space_id"),
    kind = EntryKind.valueOf(getString("kind")),
    amountCents = getLong("amount_cents"),
    description = getString("description"),
    date = getString("occurred_on"),
    accountId = getString("account_id"),
    accountName = getString("account_name"),
    categoryId = getString("category_id"),
    categoryName = getString("category_name"),
    createdBy = getString("created_by"),
    onCard = getInt("on_card") == 1,
    installments = getInt("installments"),
    paidInstallments = getInt("paid_installments"),
    statementMonth = getString("statement_month"),
    recurrence = getString("rule_id")?.let { Recurrence(it, getString("rule_month")) },
    sharedWith = getString("shared_with"),
    paidOn = getString("paid_on"),
)

/** When the money of an entry moves. Everything about balances uses it, and everything about spending uses occurred_on. */
internal const val MOVED_ON = "COALESCE(paid_on, occurred_on)"

internal fun Connection.entries(where: String, vararg values: Any?): List<Entry> = query(
    """
    SELECT $ENTRY_COLUMNS FROM $ENTRY_TABLES
    WHERE e.deleted_at IS NULL AND $where
    ORDER BY e.occurred_on DESC, e.created_at DESC, e.id
    """,
    *values,
) { it.toEntry() }
