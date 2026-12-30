package gastos.ledger

import gastos.contracts.CardDays
import gastos.contracts.EntryInput
import gastos.contracts.EntryKind
import gastos.model.Month
import gastos.server.ApiFailure
import gastos.server.SpaceBackup
import gastos.server.execute
import gastos.server.query
import kotlinx.serialization.SerializationException
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.decodeFromJsonElement
import kotlinx.serialization.json.encodeToJsonElement
import kotlinx.serialization.json.int
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import java.sql.Connection
import java.sql.ResultSet
import java.time.DateTimeException
import java.time.Instant

/**
 * Everything of a space, except what was deleted. Files are kept for years, so a released field never changes its name or
 * meaning. A new one needs a default value, for the files that do not have it, and a new [VERSION].
 */
object LedgerBackup : SpaceBackup {
    /** 2 added the bills, 3 what is shared and the amounts that vary, and 4 the day a bill was paid. */
    private const val VERSION = 4

    override fun export(connection: Connection, spaceId: String): JsonElement =
        Json.encodeToJsonElement(connection.read(spaceId))

    override fun describe(data: JsonElement): List<String> = with(parse(data)) {
        val (cards, others) = accounts.partition { it.closingDay != null }
        listOfNotNull(
            counted(entries.size, "lançamento", "lançamentos"),
            counted(transfers.size, "transferência", "transferências"),
            counted(bills.size, "conta avulsa a confirmar", "contas avulsas a confirmar"),
            counted(rules.count { it.lastMonth == null }, "recorrente", "recorrentes"),
            counted(others.size, "conta", "contas"),
            counted(cards.size, "cartão", "cartões"),
            counted(categories.size, "categoria", "categorias"),
        )
    }

    override fun restore(connection: Connection, spaceId: String, data: JsonElement, sharedSpaceId: String?, userId: (String) -> String) {
        val content = parse(data)
        connection.clear(spaceId)
        connection.write(spaceId, content, sharedSpaceId, userId)
    }

    private fun counted(count: Int, one: String, many: String): String? =
        if (count == 0) null else "$count ${if (count == 1) one else many}"

    private fun parse(data: JsonElement): Content = try {
        if (data.jsonObject.getValue("version").jsonPrimitive.int > VERSION) {
            throw ApiFailure(400, "Este backup é de uma versão mais nova do Gastos. Atualize o app antes de restaurar.")
        }
        Json.decodeFromJsonElement<Content>(data).also {
            try {
                it.check()
            } catch (_: ApiFailure) {
                // Those messages are about a form, and here there is none.
                throw damaged()
            }
        }
    } catch (_: SerializationException) {
        throw damaged()
    } catch (_: IllegalArgumentException) {
        throw damaged()
    } catch (_: NoSuchElementException) {
        throw damaged()
    } catch (_: DateTimeException) {
        throw damaged()
    }

    private fun damaged() = ApiFailure(400, "O arquivo está incompleto ou foi alterado, então nada mudou.")

    /** The same rules as when each item was saved, because the database alone does not stop a file changed by hand. */
    private fun Content.check() {
        val accountsById = accounts.associateBy { it.id }
        val categoriesById = categories.associateBy { it.id }
        val entryIds = entries.map { it.id }.toSet()
        for (ids in listOf(accounts.map { it.id }, categories.map { it.id }, entries.map { it.id }, transfers.map { it.id }, rules.map { it.id }, bills.map { it.id })) {
            ids.forEach(::requireUuid)
            require(ids.distinct().size == ids.size)
        }
        fun checkEntry(input: EntryInput) {
            input.validated()
            require(categoriesById.getValue(input.categoryId).kind == input.kind)
            require(accountsById.getValue(input.accountId).isCard || input.installments == 1)
        }

        accounts.forEach { account ->
            validName(account.name)
            account.archivedAt?.let(Instant::parse)
            require((account.closingDay == null) == (account.dueDay == null))
            if (account.closingDay != null && account.dueDay != null) requireValidDays(CardDays(account.closingDay, account.dueDay))
            require((account.openingBalanceCents ?: 0L) in -MAX_OPENING..MAX_OPENING)
        }
        categories.forEach { category ->
            validName(category.name)
            category.archivedAt?.let(Instant::parse)
        }
        entries.forEach { entry ->
            checkEntry(entry.toInput())
            require(!entry.shared || entry.kind == EntryKind.EXPENSE)
            require((entry.statementMonth != null) == accountsById.getValue(entry.accountId).isCard)
            require(entry.paidOn == null || entry.statementMonth == null)
            Instant.parse(entry.createdAt)
            Instant.parse(entry.updatedAt)
        }
        transfers.forEach { transfer ->
            requireValidAmount(transfer.amountCents)
            requireValidDate(transfer.date)
            validDescription(transfer.description)
            transfer.statementMonth?.let(::requireValidMonth)
            require(transfer.fromAccountId != transfer.toAccountId)
            require(!accountsById.getValue(transfer.fromAccountId).isCard)
            require((transfer.statementMonth != null) == accountsById.getValue(transfer.toAccountId).isCard)
            Instant.parse(transfer.createdAt)
            Instant.parse(transfer.updatedAt)
        }
        rules.forEach { rule ->
            checkEntry(EntryInput(rule.kind, rule.amountCents, rule.description, rule.firstDueOn, rule.accountId, rule.categoryId))
            require(rule.intervalMonths in 1..12)
            require(!rule.shared || (rule.kind == EntryKind.EXPENSE && rule.createdBy != null))
            (listOfNotNull(rule.lastMonth, rule.postedUntil) + rule.months.map { it.month }).forEach { requireNotNull(Month.parse(it)) }
            require(rule.months.distinctBy { it.month }.size == rule.months.size)
            require(rule.months.all { it.entryId == null || it.entryId in entryIds })
            require(rule.bills.distinctBy { it.month }.size == rule.bills.size)
            rule.bills.forEach { bill ->
                requireValidAmount(bill.cents)
                requireValidDate(bill.dueOn)
                require(bill.dueOn.startsWith("${bill.month}-"))
            }
        }
        bills.forEach { bill ->
            checkEntry(EntryInput(bill.kind, bill.amountCents, bill.description, bill.dueOn, bill.accountId, bill.categoryId))
            require(!accountsById.getValue(bill.accountId).isCard)
            require(!bill.shared || bill.kind == EntryKind.EXPENSE)
        }
        budgets.forEach { budget ->
            requireValidMonth(budget.from)
            require(budget.limits.distinctBy { it.categoryId }.size == budget.limits.size)
            budget.limits.forEach { limit ->
                requireValidAmount(limit.cents)
                require(categoriesById.getValue(limit.categoryId).kind == EntryKind.EXPENSE)
            }
        }
        require(budgets.distinctBy { it.from }.size == budgets.size)
    }

    private fun Connection.read(spaceId: String) = Content(
        version = VERSION,
        accounts = query("SELECT * FROM account WHERE space_id = ? ORDER BY position, name", spaceId) {
            SavedAccount(
                it.getString("id"), it.getString("name"), it.getInt("position"), it.getString("archived_at"),
                it.longOrNull("opening_balance_cents"), it.longOrNull("closing_day")?.toInt(), it.longOrNull("due_day")?.toInt(),
            )
        },
        categories = query("SELECT * FROM category WHERE space_id = ? ORDER BY kind, position, name", spaceId) {
            SavedCategory(
                it.getString("id"), EntryKind.valueOf(it.getString("kind")), it.getString("name"), it.getInt("position"),
                it.getString("archived_at"),
            )
        },
        entries = query("SELECT * FROM entry WHERE space_id = ? AND deleted_at IS NULL ORDER BY occurred_on, created_at, id", spaceId) {
            SavedEntry(
                it.getString("id"), EntryKind.valueOf(it.getString("kind")), it.getLong("amount_cents"), it.getString("description"),
                it.getString("occurred_on"), it.getString("account_id"), it.getString("category_id"),
                it.getString("created_by"), it.getString("created_at"), it.getString("updated_at"),
                it.getInt("installments"), it.getInt("paid_installments"), it.getString("statement_month"),
                it.getString("shared_with") != null, it.getString("paid_on"),
            )
        },
        transfers = query("SELECT * FROM transfer WHERE space_id = ? AND deleted_at IS NULL ORDER BY occurred_on, created_at, id", spaceId) {
            SavedTransfer(
                it.getString("id"), it.getLong("amount_cents"), it.getString("description"), it.getString("occurred_on"),
                it.getString("from_account_id"), it.getString("to_account_id"), it.getString("created_by"),
                it.getString("created_at"), it.getString("updated_at"), it.getString("statement_month"),
            )
        },
        rules = occurrences(spaceId).let { months ->
            val bills = monthBills(spaceId)
            query("SELECT * FROM recurring_rule WHERE space_id = ? ORDER BY first_due_on, id", spaceId) {
                SavedRule(
                    it.getString("id"), EntryKind.valueOf(it.getString("kind")), it.getLong("amount_cents"), it.getString("description"),
                    it.getString("first_due_on"), it.getInt("interval_months"), it.getString("account_id"), it.getString("category_id"),
                    it.getString("last_month"), it.getString("posted_until"), months[it.getString("id")].orEmpty(),
                    it.getString("shared_with") != null, it.getString("created_by"),
                    it.getInt("varies") == 1, bills[it.getString("id")].orEmpty(),
                )
            }
        },
        budgets = query("SELECT from_month, category_id, limit_cents FROM budget_limit WHERE space_id = ?", spaceId) {
            it.getString(1) to SavedLimit(it.getString(2), it.getLong(3))
        }.groupBy({ it.first }, { it.second }).let { limits ->
            query("SELECT from_month FROM budget WHERE space_id = ? ORDER BY from_month", spaceId) { it.getString(1) }
                .map { SavedBudget(it, limits[it].orEmpty()) }
        },
        bills = query("SELECT * FROM bill WHERE space_id = ? ORDER BY due_on, id", spaceId) {
            SavedBill(
                it.getString("id"), EntryKind.valueOf(it.getString("kind")), it.getLong("amount_cents"), it.getString("description"),
                it.getString("due_on"), it.getString("account_id"), it.getString("category_id"), it.getString("created_by"),
                it.getString("shared_with") != null,
            )
        },
    )

    /** A deleted entry is not in the file. On an account its month is pending again, and on a card it stays done. */
    private fun Connection.occurrences(spaceId: String): Map<String, List<SavedMonth>> = query(
        """
        SELECT o.rule_id, o.month, CASE WHEN e.deleted_at IS NULL THEN o.entry_id END AS entry_id
        FROM recurring_occurrence o JOIN recurring_rule r ON r.id = o.rule_id JOIN account a ON a.id = r.account_id
            LEFT JOIN entry e ON e.id = o.entry_id
        WHERE r.space_id = ? AND (e.deleted_at IS NULL OR a.closing_day IS NOT NULL)
        ORDER BY o.month
        """,
        spaceId,
    ) { it.getString("rule_id") to SavedMonth(it.getString("month"), it.getString("entry_id")) }.groupBy({ it.first }, { it.second })

    private fun Connection.monthBills(spaceId: String): Map<String, List<SavedMonthBill>> = query(
        """
        SELECT b.rule_id, b.month, b.amount_cents, b.due_on FROM recurring_bill b JOIN recurring_rule r ON r.id = b.rule_id
        WHERE r.space_id = ? ORDER BY b.month
        """,
        spaceId,
    ) { it.getString(1) to SavedMonthBill(it.getString(2), it.getLong(3), it.getString(4)) }.groupBy({ it.first }, { it.second })

    private fun Connection.clear(spaceId: String) {
        execute("DELETE FROM recurring_bill WHERE rule_id IN (SELECT id FROM recurring_rule WHERE space_id = ?)", spaceId)
        execute("DELETE FROM recurring_occurrence WHERE rule_id IN (SELECT id FROM recurring_rule WHERE space_id = ?)", spaceId)
        execute("DELETE FROM entry_installment WHERE entry_id IN (SELECT id FROM entry WHERE space_id = ?)", spaceId)
        // The order matters: each table points to the next ones.
        for (table in listOf("budget_limit", "budget", "recurring_rule", "bill", "transfer", "entry", "category", "account")) {
            execute("DELETE FROM $table WHERE space_id = ?", spaceId)
        }
    }

    private fun Connection.write(spaceId: String, content: Content, sharedSpaceId: String?, userId: (String) -> String) {
        content.accounts.forEach {
            requireFreeId("account", it.id)
            execute(
                """
                INSERT INTO account (id, space_id, name, position, archived_at, opening_balance_cents, closing_day, due_day)
                VALUES (?, ?, ?, ?, ?, ?, ?, ?)
                """,
                it.id, spaceId, it.name, it.position, it.archivedAt, it.openingBalanceCents, it.closingDay, it.dueDay,
            )
        }
        content.categories.forEach {
            requireFreeId("category", it.id)
            execute(
                "INSERT INTO category (id, space_id, kind, name, position, archived_at) VALUES (?, ?, ?, ?, ?, ?)",
                it.id, spaceId, it.kind.name, it.name, it.position, it.archivedAt,
            )
        }
        content.entries.forEach {
            requireFreeId("entry", it.id)
            execute(
                """
                INSERT INTO entry (id, space_id, kind, amount_cents, description, occurred_on, account_id, category_id,
                    installments, paid_installments, statement_month, shared_with, paid_on, created_by, created_at, updated_at)
                VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?)
                """,
                it.id, spaceId, it.kind.name, it.amountCents, it.description, it.date, it.accountId, it.categoryId,
                it.installments, it.paidInstallments, it.statementMonth, sharedSpaceId.takeIf { _ -> it.shared },
                it.paidOn, userId(it.createdBy), it.createdAt, it.updatedAt,
            )
            it.statementMonth?.let(Month::parse)?.let { month -> addInstallments(it.id, it.toInput(), month) }
        }
        content.transfers.forEach {
            requireFreeId("transfer", it.id)
            execute(
                """
                INSERT INTO transfer (id, space_id, amount_cents, description, occurred_on, from_account_id, to_account_id,
                    statement_month, created_by, created_at, updated_at)
                VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?)
                """,
                it.id, spaceId, it.amountCents, it.description, it.date, it.fromAccountId, it.toAccountId,
                it.statementMonth, userId(it.createdBy), it.createdAt, it.updatedAt,
            )
        }
        content.rules.forEach { rule ->
            requireFreeId("recurring_rule", rule.id)
            execute(
                """
                INSERT INTO recurring_rule (id, space_id, kind, amount_cents, description, first_due_on, interval_months,
                    account_id, category_id, last_month, posted_until, shared_with, created_by, varies)
                VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?)
                """,
                rule.id, spaceId, rule.kind.name, rule.amountCents, rule.description, rule.firstDueOn, rule.intervalMonths,
                rule.accountId, rule.categoryId, rule.lastMonth, rule.postedUntil,
                sharedSpaceId.takeIf { rule.shared }, rule.createdBy?.let(userId), rule.varies,
            )
            rule.months.forEach { setOccurrence(rule.id, checkNotNull(Month.parse(it.month)), it.entryId) }
            rule.bills.forEach {
                execute(
                    "INSERT INTO recurring_bill (rule_id, month, amount_cents, due_on) VALUES (?, ?, ?, ?)",
                    rule.id, it.month, it.cents, it.dueOn,
                )
            }
        }
        content.bills.forEach {
            requireFreeId("bill", it.id)
            execute(
                """
                INSERT INTO bill (id, space_id, kind, amount_cents, description, due_on, account_id, category_id,
                    shared_with, created_by)
                VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?, ?)
                """,
                it.id, spaceId, it.kind.name, it.amountCents, it.description, it.dueOn, it.accountId, it.categoryId,
                sharedSpaceId.takeIf { _ -> it.shared }, userId(it.createdBy),
            )
        }
        content.budgets.forEach { budget ->
            execute("INSERT INTO budget (space_id, from_month) VALUES (?, ?)", spaceId, budget.from)
            budget.limits.forEach {
                execute(
                    "INSERT INTO budget_limit (space_id, from_month, category_id, limit_cents) VALUES (?, ?, ?, ?)",
                    spaceId, budget.from, it.categoryId, it.cents,
                )
            }
        }
    }

    /** The space is empty by now, so an id in use belongs to another one. */
    private fun Connection.requireFreeId(table: String, id: String) {
        if (query("SELECT 1 FROM $table WHERE id = ?", id) { true }.isNotEmpty()) {
            throw ApiFailure(409, "Este backup é de outra pessoa, que ainda usa estes dados aqui. Nada mudou.")
        }
    }

    private fun ResultSet.longOrNull(column: String): Long? = getLong(column).takeUnless { wasNull() }

    /** An opening balance can be larger than any single amount, because it makes up for everything that came later. */
    private const val MAX_OPENING = MAX_CENTS * 1000

    private fun SavedEntry.toInput() = EntryInput(
        kind, amountCents, description, date, accountId, categoryId, installments, paidInstallments, statementMonth,
        paidOn = paidOn,
    )

    @Serializable
    private class Content(
        val version: Int,
        val accounts: List<SavedAccount>,
        val categories: List<SavedCategory>,
        val entries: List<SavedEntry>,
        val transfers: List<SavedTransfer>,
        val rules: List<SavedRule>,
        val budgets: List<SavedBudget>,
        val bills: List<SavedBill> = emptyList(),
    )

    @Serializable
    private class SavedAccount(
        val id: String,
        val name: String,
        val position: Int,
        val archivedAt: String? = null,
        val openingBalanceCents: Long? = null,
        val closingDay: Int? = null,
        val dueDay: Int? = null,
    ) {
        val isCard: Boolean get() = closingDay != null
    }

    @Serializable
    private class SavedCategory(
        val id: String,
        val kind: EntryKind,
        val name: String,
        val position: Int,
        val archivedAt: String? = null,
    )

    @Serializable
    private class SavedEntry(
        val id: String,
        val kind: EntryKind,
        val amountCents: Long,
        val description: String,
        val date: String,
        val accountId: String,
        val categoryId: String,
        val createdBy: String,
        val createdAt: String,
        val updatedAt: String,
        val installments: Int = 1,
        val paidInstallments: Int = 0,
        val statementMonth: String? = null,
        val shared: Boolean = false,
        val paidOn: String? = null,
    )

    @Serializable
    private class SavedTransfer(
        val id: String,
        val amountCents: Long,
        val description: String,
        val date: String,
        val fromAccountId: String,
        val toAccountId: String,
        val createdBy: String,
        val createdAt: String,
        val updatedAt: String,
        val statementMonth: String? = null,
    )

    @Serializable
    private class SavedRule(
        val id: String,
        val kind: EntryKind,
        val amountCents: Long,
        val description: String,
        val firstDueOn: String,
        val intervalMonths: Int,
        val accountId: String,
        val categoryId: String,
        val lastMonth: String? = null,
        val postedUntil: String? = null,
        val months: List<SavedMonth> = emptyList(),
        val shared: Boolean = false,
        val createdBy: String? = null,
        val varies: Boolean = false,
        val bills: List<SavedMonthBill> = emptyList(),
    )

    @Serializable
    private class SavedBill(
        val id: String,
        val kind: EntryKind,
        val amountCents: Long,
        val description: String,
        val dueOn: String,
        val accountId: String,
        val categoryId: String,
        val createdBy: String,
        val shared: Boolean = false,
    )

    /** A month without an entry was skipped. */
    @Serializable
    private class SavedMonth(val month: String, val entryId: String? = null)

    /** The real bill of a month, informed before it was paid. */
    @Serializable
    private class SavedMonthBill(val month: String, val cents: Long, val dueOn: String)

    @Serializable
    private class SavedBudget(val from: String, val limits: List<SavedLimit>)

    @Serializable
    private class SavedLimit(val categoryId: String, val cents: Long)
}
