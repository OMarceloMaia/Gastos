package gastos.ledger

import gastos.contracts.AccountInput
import gastos.contracts.BalanceInput
import gastos.contracts.CardDays
import gastos.contracts.CardView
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
    fun countsByStatementOrByPurchase() = runBlocking {
        ledger.options("home")
        createCard()
        buy(purchase(10000, installments = 2))
        assertEquals(0L, ledger.month("home", december, CardView.STATEMENT).expenseCents)
        assertEquals(5000L, ledger.month("home", january, CardView.STATEMENT).expenseCents)
        assertEquals(10000L, ledger.month("home", december, CardView.PURCHASE).expenseCents)
        assertEquals(0L, ledger.month("home", january, CardView.PURCHASE).expenseCents)
        assertEquals(5000L, ledger.month("home", january).expensesByCategory.single().amountCents)
        assertEquals(1, ledger.month("home", december).entries.size)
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
        assertEquals(8000L, ledger.month("home", january).expenseCents)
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
        assertEquals(9000L, ledger.month("home", december).expenseCents)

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
    fun subscriptionOnTheCardGoesToTheStatement() = runBlocking {
        ledger.options("home")
        createCard()
        val rule = id()
        val recurring = RecurringService(database)
        recurring.saveRule("home", rule, RecurringInput(purchase(3990), 1))
        val pending = ledger.month("home", december).pending.single()
        assertTrue(pending.onCard)
        recurring.confirm("home", "ana", rule, december, ConfirmInput(id(), pending.entry))
        assertEquals(3990L, total(january))
        failure(400) { recurring.saveRule("home", id(), RecurringInput(purchase(3990, installments = 2), 1)) }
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
        assertEquals(0L, ledger.month("other", january).expenseCents)
        assertTrue(service.overview("other", december).single().statements.isEmpty())
        failure(404) { service.statement("other", card, january) }
        failure(400) { buy(purchase(1000).copy(accountId = theirs)) }
        failure(400) { balances.saveTransfer("home", "ana", id(), payment(100).copy(toAccountId = theirs)) }
    }
}
