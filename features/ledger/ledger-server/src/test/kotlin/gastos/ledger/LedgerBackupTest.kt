package gastos.ledger

import gastos.contracts.AccountInput
import gastos.contracts.BalanceInput
import gastos.contracts.BudgetInput
import gastos.contracts.CardDays
import gastos.contracts.CategoryLimit
import gastos.contracts.ConfirmInput
import gastos.contracts.EntryInput
import gastos.contracts.EntryKind
import gastos.contracts.MonthBillInput
import gastos.contracts.RecurringInput
import gastos.contracts.TransferInput
import gastos.model.Month
import gastos.server.ApiFailure
import gastos.server.Database
import gastos.server.query
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonElement
import java.nio.file.Files
import java.util.UUID
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertTrue

class LedgerBackupTest {
    private val database = newDatabase()
    private val december = Month(2026, 12)
    private val card = id()

    private fun newDatabase() = Database.open(
        Files.createTempDirectory("gastos").resolve("test.db"), mapOf("ledger" to LedgerFeature.migrations),
    )

    private fun id() = UUID.randomUUID().toString()

    private suspend fun fill(space: String = "home", card: String = this.card) {
        val ledger = LedgerService(database)
        val balances = BalanceService(database)
        val recurring = RecurringService(database)
        val options = ledger.options(space)
        val (bank, cash) = options.accounts.map { it.id }
        val category = options.categories.first { it.kind == EntryKind.EXPENSE }.id
        fun input(cents: Long, account: String = bank, installments: Int = 1, paid: Int = 0) =
            EntryInput(EntryKind.EXPENSE, cents, "Pão \"francês\"", "2026-12-20", account, category, installments, paid)

        ledger.saveAccount(space, card, AccountInput("Cartão", CardDays(3, 10)))
        ledger.saveEntry(space, "ana", id(), input(1990).copy(sharedWith = "shared"))
        ledger.saveEntry(space, "bia", id(), input(10000, card, installments = 7, paid = 2).copy(statementMonth = "2026-11"))
        ledger.saveEntry(space, "ana", id(), input(777).copy(description = "Apagado").also { deleted ->
            val gone = id()
            ledger.saveEntry(space, "ana", gone, deleted)
            ledger.deleteEntry(space, gone)
        })
        // Changing the days keeps old purchases on their statements, and so must a backup.
        ledger.saveAccount(space, card, AccountInput("Cartão", CardDays(28, 5)))
        ledger.archiveAccount(space, cash)
        balances.setBalance(space, bank, BalanceInput(-5000, "2026-12-24"))
        balances.saveTransfer(space, "ana", id(), TransferInput(300, "", "2026-12-24", bank, card, "2026-12"))

        val (rent, internet, music) = List(3) { id() }
        listOf(rent to bank, internet to bank, music to card).forEach { (rule, account) ->
            recurring.saveRule(space, "ana", rule, RecurringInput(input(5000, account).copy(sharedWith = "shared"), 1, varies = true))
        }
        recurring.confirm(space, "ana", rent, december, ConfirmInput(id(), input(5100).copy(paidOn = "2026-12-22")))
        recurring.skip(space, internet, december)
        recurring.saveBill(space, rent, december.next(), MonthBillInput(5300, "2027-01-22"))
        recurring.endRule(space, internet, Month(2027, 2))
        recurring.postOnCards(space, "ana", december)
        BillService(database).save(space, "bia", id(), input(4200).copy(date = "2026-12-30", sharedWith = "shared"))
        BudgetService(database).saveBudget(space, december, BudgetInput(listOf(CategoryLimit(category, 80000))))
        BudgetService(database).saveBudget(space, Month(2027, 3), BudgetInput(emptyList()))
    }

    /** Every row that is not deleted, straight from the tables. */
    private suspend fun rows(database: Database, space: String): Map<String, List<String>> = database.transaction { c ->
        val tables = c.query("SELECT name FROM sqlite_master WHERE type = 'table'") { it.getString(1) } - "schema_migration"
        tables.associateWith { table ->
            val where = when (table) {
                "entry_installment" -> "entry_id IN (SELECT id FROM entry WHERE space_id = ? AND deleted_at IS NULL)"
                "recurring_occurrence", "recurring_bill" -> "rule_id IN (SELECT id FROM recurring_rule WHERE space_id = ?)"
                "entry", "transfer" -> "space_id = ? AND deleted_at IS NULL"
                else -> "space_id = ?"
            }
            c.query("SELECT * FROM $table WHERE $where", space) { row ->
                (1..row.metaData.columnCount).filter { row.metaData.getColumnName(it) != "space_id" }.joinToString("|") { row.getString(it) ?: "null" }
            }.sorted()
        }
    }

    private suspend fun export(space: String = "home") = database.transaction { LedgerBackup.export(it, space) }

    private suspend fun restore(data: JsonElement, target: Database = database, space: String = "home", userId: (String) -> String = { it }) =
        target.transaction { LedgerBackup.restore(it, space, data, "shared", userId) }

    @Test
    fun bringsEverythingBack() = runBlocking {
        fill()
        val before = rows(database, "home")
        // A new table must be part of the backup too.
        assertTrue(before.values.all { it.isNotEmpty() }, before.filterValues { it.isEmpty() }.keys.toString())
        val file = Json.parseToJsonElement(export().toString())

        fill("other", id())
        val others = rows(database, "other")
        val ledger = LedgerService(database)
        val first = ledger.month("home", december).entries.first()
        ledger.deleteEntry("home", first.id)
        ledger.saveAccount("home", id(), AccountInput("Conta nova"))

        restore(file)
        assertEquals(before, rows(database, "home"))
        assertEquals(others, rows(database, "other"))
        restore(file)
        assertEquals(before, rows(database, "home"))

        // On a new server the space has another id.
        val server = newDatabase()
        LedgerService(server).options("new")
        restore(file, server, "new")
        assertEquals(before, rows(server, "new"))
        assertEquals(file, server.transaction { LedgerBackup.export(it, "new") })
        restore(file, server, "new") { "eve" }
        assertTrue(LedgerService(server).month("shared", december).run { entries.size == 1 && pending.size == 1 })
        assertEquals(setOf("eve"), LedgerService(server).month("new", december).entries.map { it.createdBy }.toSet())
    }

    @Test
    fun deletedEntriesStayDeleted() = runBlocking {
        fill()
        val ledger = LedgerService(database)
        fun List<String?>.sortedNames() = sortedBy { it }
        val confirmed = ledger.month("home", december).entries.single { it.recurrence != null }
        val onCard = database.transaction { c -> c.entries("e.space_id = 'home' AND e.account_id = ?", card) }.single { it.recurrence != null }
        ledger.deleteEntry("home", confirmed.id)
        ledger.deleteEntry("home", onCard.id)
        suspend fun pending() = database.transaction { c -> c.pendingEntries("home", december).map { it.id } }
        val before = pending()
        restore(export())
        assertTrue(before.size == 2 && confirmed.recurrence?.ruleId in before)
        assertEquals(before.sortedNames(), pending().sortedNames())
        // On the card nothing comes back by itself.
        RecurringService(database).postOnCards("home", "ana", december)
        assertEquals(0, database.transaction { c -> c.entries("e.space_id = 'home'") }.count { it.recurrence != null })
    }

    @Test
    fun opensAFileFromBeforeTheBills() = runBlocking {
        fill()
        val old = export().toString().replace(Regex(",\"bills\":\\[[^]]*]"), "").replace("\"version\":4", "\"version\":1")
        assertTrue("bills" !in old)
        restore(Json.parseToJsonElement(old))
        assertEquals(5, database.transaction { c -> c.entries("e.space_id = 'home'") }.size)
        assertTrue(rows(database, "home").getValue("bill").isEmpty())
    }

    @Test
    fun listsWhatIsInside() = runBlocking {
        fill()
        assertEquals(
            listOf("5 lançamentos", "1 transferência", "1 conta avulsa a confirmar", "2 recorrentes", "2 contas", "1 cartão", "12 categorias"),
            LedgerBackup.describe(export()),
        )
        assertTrue(LedgerBackup.describe(export("empty")).isEmpty())
    }

    @Test
    fun aBrokenFileChangesNothing() = runBlocking {
        fill()
        val before = rows(database, "home")
        val good = export().toString()
        val bad = listOf(
            "{}", "[]", "{\"version\":1}",
            good.replace("\"amountCents\":1990", "\"amountCents\":-1990"),
            good.replace("\"date\":\"2026-12-20\"", "\"date\":\"2026-02-30\""),
            good.replace("\"cents\":5300", "\"cents\":0"),
            good.replaceFirst("\"kind\":\"INCOME\"", "\"kind\":\"OTHER\""),
            good.replace("\"accounts\":[", "\"accounts\":[],\"unknown\":["),
            // An account that the file does not have could belong to another space.
            good.replaceFirst(Regex("\"accountId\":\"[^\"]+\""), "\"accountId\":\"${id()}\""),
        )
        bad.forEach { text ->
            assertTrue(text != good)
            val data = Json.parseToJsonElement(text)
            assertEquals(400, assertFailsWith<ApiFailure>(text.take(80)) { LedgerBackup.describe(data) }.status)
            assertEquals(400, assertFailsWith<ApiFailure> { restore(data) }.status)
        }
        val newer = Json.parseToJsonElement(good.replace("\"version\":4", "\"version\":5"))
        assertTrue("versão mais nova" in assertFailsWith<ApiFailure> { LedgerBackup.describe(newer) }.message)
        assertEquals(before, rows(database, "home"))
    }

    @Test
    fun neverTakesDataFromAnotherSpace() = runBlocking {
        fill()
        val before = rows(database, "home")
        assertEquals(409, assertFailsWith<ApiFailure> { restore(export(), space = "other") }.status)
        assertEquals(before, rows(database, "home"))
        assertTrue(rows(database, "other").values.all { it.isEmpty() })
    }
}
