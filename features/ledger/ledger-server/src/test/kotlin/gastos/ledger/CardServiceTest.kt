package gastos.ledger

import gastos.contracts.AccountInput
import gastos.contracts.BalanceInput
import gastos.contracts.CardDays
import gastos.contracts.ConfirmInput
import gastos.contracts.EntryInput
import gastos.contracts.EntryKind
import gastos.contracts.RecurringInput
import gastos.contracts.TransferInput
import gastos.model.Month
import gastos.server.ApiFailure
import gastos.server.Database
import kotlinx.coroutines.runBlocking
import java.nio.file.Files
import java.util.UUID
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertTrue

class CardServiceTest {
    private val database = Database.open(
        Files.createTempDirectory("gastos").resolve("test.db"), mapOf("ledger" to LedgerFeature.migrations),
    )
    private val ledger = LedgerService(database)
    private val balances = BalanceService(database)
    private val service = CardService(database)
    private val card = id()
    private val december = Month(2026, 12)
    private val january = Month(2027, 1)
    private val february = Month(2027, 2)

    private fun id() = UUID.randomUUID().toString()

    /** Closes on the 3rd and is due on the 10th, so a purchase on December 24 is due in January. */
    private suspend fun createCard(space: String = "home", id: String = card) =
        ledger.saveAccount(space, id, AccountInput("Cartão", CardDays(3, 10)))

    private suspend fun purchase(cents: Long, installments: Int = 1, paid: Int = 0, date: String = "2026-12-24"): EntryInput {
        val category = ledger.options("home").categories.first { it.kind == EntryKind.EXPENSE }.id
        return EntryInput(EntryKind.EXPENSE, cents, "Compra", date, card, category, installments, paid)
    }

    private suspend fun buy(input: EntryInput) = id().also { ledger.saveEntry("home", "ana", it, input) }

    private suspend fun bank() = ledger.options("home").accounts.first { it.card == null }.id

    private suspend fun payment(cents: Long, month: Month = january) =
        TransferInput(cents, "", "2027-01-10", bank(), card, month.iso)

    private suspend fun total(month: Month) = service.statement("home", card, month).summary.totalCents

    private fun failure(status: Int, block: suspend () -> Unit) =
        assertEquals(status, assertFailsWith<ApiFailure> { runBlocking { block() } }.status)

    @Test
    fun installmentsGoToTheNextStatements() = runBlocking {
        ledger.options("home")
        createCard()
        buy(purchase(10000, installments = 3))
        assertEquals(listOf(0L, 3334L, 3333L, 3333L, 0L), (0..4).map { total(december + it) })
        assertEquals("2027-01-10", service.statement("home", card, january).summary.dueDate)
        assertEquals(listOf(2), service.statement("home", card, february).items.map { it.installment })
    }

    @Test
    fun theMonthShowsAPurchaseOnlyInsideItsStatements() = runBlocking {
        ledger.options("home")
        createCard()
        buy(purchase(10000, installments = 2))
        val overview = OverviewService(database)
        assertTrue(ledger.month("home", december).run { entries.isEmpty() && statements.isEmpty() })
        for (month in listOf(january, february)) {
            val view = ledger.month("home", month)
            assertTrue(view.entries.isEmpty())
            assertEquals(listOf(5000L), view.statements.single().items.map { it.amountCents })
        }
        // A bill to pay until someone says it was paid.
        fun numbers() = runBlocking { (0..3).map { overview.summary("home", december + it).run { expenseCents to pendingExpenseCents } } }
        assertEquals(listOf(0L to 0L, 0L to 5000L, 0L to 5000L, 0L to 0L), numbers())
        balances.saveTransfer("home", "ana", id(), payment(5000))
        assertEquals(listOf(0L to 0L, 5000L to 0L, 0L to 5000L, 0L to 0L), numbers())
    }

    @Test
    fun payingIsNotAnExpenseAndLowersTheBank() = runBlocking {
        ledger.options("home")
        createCard()
        balances.setBalance("home", bank(), BalanceInput(50000, "2026-12-24"))
        buy(purchase(8000))
        assertEquals(50000L, balances.balances("home", "2027-01-31").first().balanceCents)

        balances.saveTransfer("home", "ana", id(), payment(5000))
        val summary = service.statement("home", card, january).summary
        assertEquals(8000L to 5000L, summary.totalCents to summary.paidCents)
        assertEquals(45000L, balances.balances("home", "2027-01-31").first().balanceCents)
        // Only what was paid counts as spent, and the rest is still to pay.
        assertEquals(5000L to 3000L, OverviewService(database).summary("home", january).run { expenseCents to pendingExpenseCents })
        // The payment stays with its statement.
        assertTrue(ledger.month("home", january).run { transfers.isEmpty() && statements.single().payments.size == 1 })
        assertTrue(balances.balances("home", "2027-01-31").none { it.id == card })
    }

    @Test
    fun purchaseInProgressSkipsPaidInstallments() = runBlocking {
        ledger.options("home")
        createCard()
        buy(purchase(12000, installments = 12, paid = 4, date = "2026-08-20"))
        assertEquals(0L, total(december))
        assertEquals(listOf(5), service.statement("home", card, january).items.map { it.installment })
        assertEquals(1000L, total(Month(2027, 8)))
        assertEquals(0L, total(Month(2027, 9)))
    }

    @Test
    fun editingRebuildsTheInstallments() = runBlocking {
        ledger.options("home")
        createCard()
        val id = buy(purchase(10000, installments = 5))
        ledger.saveEntry("home", "ana", id, purchase(9000, installments = 2).copy(statementMonth = february.iso))
        assertEquals(listOf(0L, 4500L, 4500L, 0L), (1..4).map { total(december + it) })

        ledger.saveEntry("home", "ana", id, purchase(9000).copy(accountId = bank()))
        assertEquals(0L, total(february))
        assertEquals(9000L, ledger.month("home", december).entries.sumOf { it.amountCents })

        ledger.saveEntry("home", "ana", id, purchase(9000))
        ledger.deleteEntry("home", id)
        assertEquals(0L, total(january))
    }

    @Test
    fun refundLowersTheStatement() = runBlocking {
        ledger.options("home")
        createCard()
        buy(purchase(10000))
        val income = ledger.options("home").categories.first { it.kind == EntryKind.INCOME }.id
        buy(purchase(2500).copy(kind = EntryKind.INCOME, categoryId = income))
        assertEquals(7500L, total(january))
        val overview = OverviewService(database)
        assertEquals(0L, overview.summary("home", december).incomeCents)
        fun numbers() = runBlocking { overview.summary("home", january).run { Triple(expenseCents, incomeCents, pendingExpenseCents) } }
        assertEquals(Triple(0L, 0L, 7500L), numbers())
        balances.saveTransfer("home", "ana", id(), payment(7500))
        assertEquals(Triple(10000L, 2500L, 0L), numbers())
    }

    @Test
    fun aPartialPaymentIsSplitWithoutLosingCents() {
        assertEquals(listOf(0L, 0L), paidParts(listOf(500, 700), 0))
        assertEquals(listOf(500L, 700L), paidParts(listOf(500, 700), 1200))
        assertEquals(listOf(500L, 700L), paidParts(listOf(500, 700), 9999))
        val amounts = listOf(3333L, 3333L, 3334L, -1000L, 1L)
        for (paid in listOf(1L, 777L, 5000L, 9000L)) assertEquals(paid, paidParts(amounts, paid).sum())
        // Nothing to pay when the refunds are larger.
        assertEquals(listOf(100L, -300L), paidParts(listOf(100, -300), 0))
    }

    @Test
    fun changingTheDaysKeepsOldPurchasesInPlace() = runBlocking {
        ledger.options("home")
        createCard()
        buy(purchase(1000))
        ledger.saveAccount("home", card, AccountInput("Cartão", CardDays(28, 5)))
        assertEquals(1000L, total(january))
        assertEquals("2027-01-05", service.statement("home", card, january).summary.dueDate)
        buy(purchase(500, date = "2026-12-29"))
        assertEquals(500L, total(february))
    }

    @Test
    fun overviewShowsNextAndUnpaidStatements() = runBlocking {
        ledger.options("home")
        createCard()
        buy(purchase(3000, installments = 3))
        assertEquals(listOf("2027-01", "2027-02", "2027-03"), service.overview("home", december).single().statements.map { it.month })

        balances.saveTransfer("home", "ana", id(), payment(1000))
        assertEquals(listOf("2027-02", "2027-03"), service.overview("home", Month(2027, 3)).single().statements.map { it.month })

        ledger.archiveAccount("home", card)
        assertEquals(1, service.overview("home", december).size)
        assertEquals(0, ledger.month("home", december).statements.size)
        assertEquals(1, ledger.month("home", january).statements.size)
    }

    @Test
    fun subscriptionOnTheCardOnlyLivesInTheStatements() = runBlocking {
        ledger.options("home")
        createCard()
        val recurring = RecurringService(database)
        val rule = id()
        val first = purchase(3990)
        recurring.saveRule("home", "ana", rule, RecurringInput(first, 1))
        recurring.confirm("home", "ana", rule, december, ConfirmInput(id(), first))
        recurring.postOnCards("home", "bia", december)
        recurring.postOnCards("home", "bia", december)

        // December 24 is on the January statement, January 24 on the February one, and so on.
        assertEquals(listOf(0L, 3990L, 3990L, 3990L), (0..3).map { total(december + it) })
        assertEquals(1, service.statement("home", card, january).items.size)
        val next = service.statement("home", card, february)
        assertTrue(next.items.isEmpty())
        assertEquals(listOf("2027-01-24"), next.expected.map { it.entry.date })
        assertEquals(3990L, next.summary.expectedCents)
        assertEquals(6, service.overview("home", january).single().statements.size)

        // The month turns and it becomes a purchase, without anyone confirming it.
        recurring.postOnCards("home", "bia", january)
        val posted = service.statement("home", card, february)
        assertTrue(posted.expected.isEmpty())
        assertEquals(listOf("2027-01-24" to "ana"), posted.items.map { it.entry.date to it.entry.createdBy })
        assertEquals(3990L, posted.summary.totalCents)

        // Deleted ones do not come back.
        ledger.deleteEntry("home", posted.items.single().entry.id)
        recurring.postOnCards("home", "bia", january)
        assertEquals(0L, total(february))
        assertEquals(3990L, total(Month(2027, 3)))
        failure(400) { recurring.saveRule("home", "ana", id(), RecurringInput(purchase(3990, installments = 2), 1)) }
    }

    @Test
    fun catchesUpWithMonthsInWhichNobodyOpenedTheApp() = runBlocking {
        ledger.options("home")
        createCard()
        val recurring = RecurringService(database)
        recurring.saveRule("home", "ana", id(), RecurringInput(purchase(3990), 1))
        recurring.postOnCards("home", "ana", december)
        recurring.postOnCards("home", "ana", Month(2027, 3))
        assertEquals(listOf(0, 1, 1, 1, 1, 0), (0..5).map { service.statement("home", card, december + it).items.size })
    }

    @Test
    fun anOldFirstDateDoesNotFillPastStatements() = runBlocking {
        ledger.options("home")
        createCard()
        val recurring = RecurringService(database)
        val rule = id()
        recurring.saveRule("home", "ana", rule, RecurringInput(purchase(3990, date = "2025-01-15"), 1))
        recurring.postOnCards("home", "ana", december)
        assertTrue(service.statement("home", card, december).items.isEmpty())
        assertEquals(listOf("2026-12-15"), service.statement("home", card, january).items.map { it.entry.date })

        recurring.endRule("home", rule, january)
        recurring.postOnCards("home", "ana", february)
        assertEquals(0L, total(february))
        assertEquals(0L, total(Month(2027, 3)))
    }

    @Test
    fun rejectsWhatMakesNoSense() = runBlocking {
        ledger.options("home")
        createCard()
        val bank = bank()
        failure(400) { buy(purchase(1000, installments = 2).copy(accountId = bank)) }
        failure(400) { buy(purchase(1000, installments = 49)) }
        failure(400) { buy(purchase(1000, installments = 3, paid = 3)) }
        failure(400) { buy(purchase(2, installments = 3)) }
        failure(400) { buy(purchase(1000).copy(statementMonth = "2027-13")) }
        failure(400) { ledger.saveAccount("home", bank, AccountInput("Banco", CardDays(3, 10))) }
        failure(400) { ledger.saveAccount("home", id(), AccountInput("Outro", CardDays(5, 5))) }
        failure(400) { balances.saveTransfer("home", "ana", id(), payment(100).copy(statementMonth = null)) }
        failure(400) { balances.saveTransfer("home", "ana", id(), payment(100).copy(fromAccountId = card, toAccountId = bank)) }
        failure(404) { balances.setBalance("home", card, BalanceInput(1, "2026-12-24")) }
    }

    @Test
    fun spacesNeverMix() = runBlocking {
        ledger.options("home")
        ledger.options("other")
        createCard()
        val theirs = id()
        createCard("other", theirs)
        buy(purchase(1000))
        assertTrue(ledger.month("other", january).statements.isEmpty())
        assertTrue(service.overview("other", december).single().statements.isEmpty())
        failure(404) { service.statement("other", card, january) }
        failure(400) { buy(purchase(1000).copy(accountId = theirs)) }
        failure(400) { balances.saveTransfer("home", "ana", id(), payment(100).copy(toAccountId = theirs)) }
    }
}
