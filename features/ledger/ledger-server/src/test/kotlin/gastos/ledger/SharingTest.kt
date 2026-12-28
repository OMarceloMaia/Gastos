package gastos.ledger

import gastos.contracts.AccountInput
import gastos.contracts.BalanceInput
import gastos.contracts.BudgetInput
import gastos.contracts.CardDays
import gastos.contracts.CategoryInput
import gastos.contracts.CategoryLimit
import gastos.contracts.EntryInput
import gastos.contracts.EntryKind
import gastos.contracts.RecurringInput
import gastos.contracts.TransferInput
import gastos.model.CalendarDate
import gastos.model.Month
import gastos.server.ApiFailure
import gastos.server.Database
import kotlinx.coroutines.runBlocking
import java.nio.file.Files
import java.util.UUID
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertTrue

/** Ana and Bia have a personal space each, and share "home". */
class SharingTest {
    private val database = Database.open(
        Files.createTempDirectory("gastos").resolve("test.db"), mapOf("ledger" to LedgerFeature.migrations),
    )
    private val ledger = LedgerService(database)
    private val overview = OverviewService(database)
    private val recurring = RecurringService(database)
    private val bills = BillService(database)
    private val december = Month(2026, 12)
    private val today = CalendarDate(december, 5)
    private val card = id()

    private fun id() = UUID.randomUUID().toString()

    private suspend fun input(
        space: String, cents: Long, category: String = "Mercado", shared: Boolean = true, onCard: Boolean = false, installments: Int = 1,
        date: String = today.iso,
    ): EntryInput {
        val options = ledger.options(space)
        return EntryInput(
            EntryKind.EXPENSE, cents, "Feira", date, if (onCard) card else options.accounts.first().id,
            options.categories.first { it.name == category }.id, installments, sharedWith = "home".takeIf { shared },
        )
    }

    /** What was spent and what is still to pay in the month. */
    private suspend fun numbers(space: String, month: Month = december) =
        overview.summary(space, month).run { expenseCents to pendingExpenseCents }

    private suspend fun match() = SharingService(database).matchCategories("home")

    @Test
    fun countsInBothSpacesAndHidesTheRest() = runBlocking {
        BalanceService(database).setBalance("ana", input("ana", 1).accountId, BalanceInput(50000, today.iso))
        val market = id()
        ledger.saveEntry("ana", "ana", market, input("ana", 10000))
        ledger.saveEntry("ana", "ana", id(), input("ana", 700, shared = false))
        ledger.saveEntry("bia", "bia", id(), input("bia", 4000))
        match()

        assertEquals(10700L to 0L, numbers("ana"))
        assertEquals(4000L to 0L, numbers("bia"))
        assertEquals(14000L to 0L, numbers("home"))
        // Both have a category with this name, and at home it is a single one.
        val category = overview.summary("home", december).categories.single()
        assertEquals("Mercado" to 14000L, category.name to category.amountCents)
        assertEquals(category.categoryId, ledger.options("home").categories.first { it.name == "Mercado" }.id)

        val seen = ledger.month("home", december).entries
        assertEquals(setOf("ana", "bia"), seen.map { it.createdBy }.toSet())
        assertTrue(seen.all { it.accountId.isEmpty() && it.accountName.isEmpty() && it.categoryId == category.categoryId })
        assertEquals("Conta corrente", ledger.entry("ana", market).accountName)
        assertFailsWith<ApiFailure> { ledger.entry("home", market) }
        // The name of the account cannot be found by searching for it either.
        assertEquals(2, overview.search("home", today, "feira").entries.size)
        assertTrue(overview.search("home", today, "corrente").entries.isEmpty())
        assertFalse("Conta corrente" in ledger.exportCsv("home"))
        assertEquals(null, overview.forecast("home", today, 30).balanceCents)

        // Only its owner can change it.
        assertFailsWith<ApiFailure> { ledger.deleteEntry("home", market) }
        assertFailsWith<ApiFailure> { ledger.saveEntry("home", "bia", market, input("home", 1, shared = false)) }
        ledger.saveEntry("ana", "ana", market, input("ana", 10000, shared = false))
        assertEquals(4000L to 0L, numbers("home"))
        assertEquals(10700L to 0L, numbers("ana"))
    }

    @Test
    fun cardsWeighWhenTheStatementIsDue() = runBlocking {
        ledger.options("ana")
        ledger.saveAccount("ana", card, AccountInput("Nubank", CardDays(3, 10)))
        ledger.saveEntry("ana", "ana", id(), input("ana", 9000, onCard = true, installments = 3))
        ledger.saveEntry("ana", "ana", id(), input("ana", 500, onCard = true, shared = false))
        recurring.saveRule("ana", "ana", id(), RecurringInput(input("ana", 2000, "Assinaturas", onCard = true, date = "2027-01-20"), 1))
        recurring.postOnCards("ana", "ana", december)
        match()

        val (january, february) = december.next() to december + 2
        assertEquals(0L to 0L, numbers("home"))
        assertEquals(0L to 3000L, numbers("home", january))
        assertEquals(0L to 3500L, numbers("ana", january))
        assertEquals(0L to 5000L, numbers("home", february))

        val view = ledger.month("home", february)
        assertTrue(view.entries.isEmpty() && view.statements.isEmpty() && view.pending.isEmpty())
        val shared = view.sharedCards.single()
        assertEquals(Triple("ana", "2027-02-10", 5000L), Triple(shared.createdBy, shared.dueDate, shared.totalCents))
        assertEquals(listOf(2), shared.items.map { it.installment })
        assertTrue(shared.items.all { it.entry.accountId.isEmpty() } && shared.expected.single().entry.accountId.isEmpty())

        val forecast = overview.forecast("home", today, 90)
        assertEquals(listOf("2027-01-10", "2027-02-10"), forecast.sharedCards.map { it.dueDate })
        assertEquals(listOf(3000L, 5000L, 5000L), forecast.upcomingStatements.take(3).map { it.amountCents })
        val outlook = OutlookService(database).outlook("home", today)
        assertEquals(listOf(3000L, 3000L, 3000L, 0L), outlook.months.take(4).map { it.purchasesCents })
        assertEquals(listOf(0L, 2000L, 2000L), outlook.months.take(3).map { it.fixedCents })
        assertEquals(3, outlook.installments.single().remaining)

        // When Ana pays her statement, her part is paid at home too.
        val payment = TransferInput(3500, "", "2027-01-08", ledger.options("ana").accounts.first { it.card == null }.id, card, january.iso)
        BalanceService(database).saveTransfer("ana", "ana", id(), payment)
        assertEquals(3500L to 0L, numbers("ana", january))
        assertEquals(3000L to 0L, numbers("home", january))
        assertEquals(0L, ledger.month("home", january).sharedCards.single().unpaidCents)
        assertEquals(listOf("2027-02-10"), overview.forecast("home", today, 90).sharedCards.map { it.dueDate })

        // In a personal space nothing changes.
        assertTrue(ledger.month("ana", february).run { sharedCards.isEmpty() && statements.single().items.single().entry.accountName == "Nubank" })
        assertTrue(ledger.month("bia", february).run { sharedCards.isEmpty() && statements.isEmpty() })
    }

    @Test
    fun billsAndRulesWaitInBothSpaces() = runBlocking {
        val bill = id()
        val rule = id()
        bills.save("ana", "ana", bill, input("ana", 8000, date = "2026-12-20"))
        recurring.saveRule("bia", "bia", rule, RecurringInput(input("bia", 150000, "Moradia", date = "2026-12-10"), 1))
        match()
        assertEquals(0L to 158000L, numbers("home"))
        assertEquals(0L to 8000L, numbers("ana"))
        val pending = ledger.month("home", december).pending
        assertEquals(listOf("bia" to "bia", "ana" to "ana"), pending.map { it.spaceId to it.createdBy })
        assertTrue(pending.all { it.accountName.isEmpty() && it.entry.accountId.isEmpty() })

        assertFailsWith<ApiFailure> { bills.confirm("home", "bia", bill, input("home", 8000, shared = false)) }
        assertFailsWith<ApiFailure> { recurring.skip("home", rule, december) }
        bills.confirm("ana", "ana", bill, input("ana", 8000, date = "2026-12-20"))
        assertEquals(8000L to 150000L, numbers("home"))
    }

    @Test
    fun theSharedSpaceHasItsOwnBudgetAndGetsMissingCategories() = runBlocking {
        ledger.options("ana")
        ledger.saveCategory("ana", id(), CategoryInput(EntryKind.EXPENSE, "Jardim"))
        ledger.saveEntry("ana", "ana", id(), input("ana", 6000, "Jardim"))
        assertFailsWith<ApiFailure> { ledger.saveEntry("ana", "ana", id(), input("ana", 100).copy(kind = EntryKind.INCOME)) }
        match()
        match()
        val garden = ledger.options("home").categories.single { it.name == "Jardim" }.id
        BudgetService(database).saveBudget("home", december, BudgetInput(listOf(CategoryLimit(garden, 10000))))
        val category = overview.summary("home", december).categories.single()
        assertEquals(Triple("Jardim", 6000L, 10000L), Triple(category.name, category.amountCents, category.limitCents))
        assertEquals(null, overview.summary("ana", december).categories.single().limitCents)
    }
}
