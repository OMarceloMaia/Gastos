package gastos.ledger

import gastos.contracts.AccountInput
import gastos.contracts.BalanceInput
import gastos.contracts.BudgetInput
import gastos.contracts.CardDays
import gastos.contracts.CategoryLimit
import gastos.contracts.ConfirmInput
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
import kotlin.test.assertNull
import kotlin.test.assertTrue

class OverviewServiceTest {
    private val database = Database.open(
        Files.createTempDirectory("gastos").resolve("test.db"), mapOf("ledger" to LedgerFeature.migrations),
    )
    private val ledger = LedgerService(database)
    private val balances = BalanceService(database)
    private val recurring = RecurringService(database)
    private val service = OverviewService(database)
    private val outlooks = OutlookService(database)
    private val budgets = BudgetService(database)
    private val card = id()
    private val december = Month(2026, 12)
    private val january = Month(2027, 1)
    private val today = checkNotNull(CalendarDate.parse("2026-12-24"))

    private fun id() = UUID.randomUUID().toString()

    private suspend fun bank(space: String = "home") = ledger.options(space).accounts.first { it.card == null }.id

    private suspend fun input(
        cents: Long, date: String = today.iso, onCard: Boolean = false, installments: Int = 1,
        kind: EntryKind = EntryKind.EXPENSE, description: String = "", category: Int = 0,
    ): EntryInput {
        val categoryId = ledger.options("home").categories.filter { it.kind == kind }[category].id
        return EntryInput(kind, cents, description, date, if (onCard) card else bank(), categoryId, installments)
    }

    private suspend fun save(input: EntryInput) = ledger.saveEntry("home", "ana", id(), input)

    /** Closes on the 3rd and is due on the 10th. */
    private suspend fun createCard() {
        ledger.options("home")
        ledger.saveAccount("home", card, AccountInput("Cartão", CardDays(3, 10)))
    }

    @Test
    fun countsOneInstallmentAMonth() = runBlocking {
        createCard()
        save(input(120000, date = "2026-11-30", onCard = true, installments = 10))
        save(input(5000))
        val summary = service.summary("home", december)
        assertEquals(17000L, summary.expenseCents)
        assertEquals(12000L, summary.installmentsCents)
        assertEquals(12000L, summary.dailyCents[0])
        assertEquals(listOf(0L, 0L, 0L, 0L, 12000L, 17000L), summary.categories.single().monthsCents)
        assertEquals(5000L, summary.dailyCents[23])
        assertEquals(31, summary.dailyCents.size)
        assertEquals(30, summary.previousDailyCents.size)
        assertEquals(12000L, summary.previousDailyCents[29])
        assertEquals(listOf(0L, 0L, 0L, 0L, 12000L, 17000L), summary.months.map { it.amountCents })
        assertEquals("2026-07", summary.months.first().month)
        assertEquals(12000L, service.summary("home", Month(2027, 2)).dailyCents[0])
        assertEquals(12000L, service.summary("home", Month(2027, 8)).expenseCents)
        assertEquals(0L, service.summary("home", Month(2027, 9)).expenseCents)
    }

    @Test
    fun summaryShowsWhatIsStillPending() = runBlocking {
        save(input(300000, kind = EntryKind.INCOME, date = "2026-12-05"))
        recurring.saveRule("home", id(), RecurringInput(input(11990, date = "2026-12-28"), 1))
        val summary = service.summary("home", december)
        assertEquals(300000L, summary.incomeCents)
        assertEquals(11990L, summary.pendingExpenseCents)
        assertEquals(0L, summary.expenseCents)
    }

    @Test
    fun projectsTheBalance() = runBlocking {
        createCard()
        balances.setBalance("home", bank(), BalanceInput(284510, today.iso))
        recurring.saveRule("home", id(), RecurringInput(input(11990, date = "2026-12-28"), 1))
        recurring.saveRule("home", id(), RecurringInput(input(620000, date = "2027-01-05", kind = EntryKind.INCOME), 1))
        recurring.saveRule("home", id(), RecurringInput(input(3990, date = "2026-12-29", onCard = true), 1))
        save(input(74230, onCard = true))
        save(input(1000, date = "2026-12-26"))

        recurring.postOnCards("home", "ana", december)

        val forecast = service.forecast("home", today, 30)
        assertEquals(284510L, forecast.balanceCents)
        assertEquals(
            listOf(
                "2026-12-24" to 284510L, "2026-12-26" to 283510L, "2026-12-28" to 271520L,
                "2027-01-05" to 891520L, "2027-01-10" to 813300L,
            ),
            forecast.points.map { it.date to it.balanceCents },
        )
        // What is on the card only shows up in its statement.
        assertEquals(listOf(11990L, 620000L), forecast.pending.map { it.entry.amountCents })
        assertEquals("2027-01-10", forecast.statements.single().dueDate)
        assertEquals(listOf(78220L, 3990L, 3990L, 3990L, 3990L, 3990L), forecast.upcomingStatements.map { it.amountCents })

        val summary = service.summary("home", january)
        assertEquals(3990L, summary.expenseCents)
        assertEquals(11990L, summary.pendingExpenseCents)
    }

    @Test
    fun lateItemsLeaveToday() = runBlocking {
        balances.setBalance("home", bank(), BalanceInput(100000, today.iso))
        val rent = id()
        recurring.saveRule("home", rent, RecurringInput(input(30000, date = "2026-11-10"), 1))
        recurring.confirm("home", "ana", rent, Month(2026, 11), ConfirmInput(id(), input(30000, date = "2026-11-10")))
        balances.setBalance("home", bank(), BalanceInput(100000, today.iso))

        val forecast = service.forecast("home", today, 30)
        assertEquals(listOf("2026-12-10", "2027-01-10"), forecast.pending.map { it.entry.date })
        assertEquals(listOf(70000L, 40000L), forecast.points.map { it.balanceCents })
        assertEquals(100000L, forecast.balanceCents)
    }

    @Test
    fun paidStatementsDisappear() = runBlocking {
        createCard()
        save(input(9000, onCard = true, installments = 3))
        balances.saveTransfer("home", "ana", id(), TransferInput(3000, "", today.iso, bank(), card, "2027-01"))
        val forecast = service.forecast("home", today, 60)
        assertEquals(listOf("2027-02"), forecast.statements.map { it.month })
        assertEquals(listOf(0L, 3000L, 3000L, 0L, 0L, 0L), forecast.upcomingStatements.map { it.amountCents })
        assertNull(forecast.balanceCents)
        assertTrue(forecast.points.isEmpty())
    }

    @Test
    fun searchIgnoresCaseAndAccents() = runBlocking {
        save(input(2590, description = "Pão de açúcar", date = "2025-03-01"))
        save(input(1000, description = "Cinema"))
        assertEquals(listOf("Pão de açúcar"), service.search("home", "ACUCAR pao").map { it.description })
        assertEquals(1, service.search("home", "25,90").size)
        assertEquals(2, service.search("home", "mercado").size)
        assertTrue(service.search("home", "  ").isEmpty())
        assertTrue(service.search("other", "cinema").isEmpty())
    }

    @Test
    fun limitsLastUntilTheNextBudget() = runBlocking {
        val categories = ledger.options("home").categories.filter { it.kind == EntryKind.EXPENSE }
        val (market, housing) = categories
        save(input(30000, date = "2026-09-10"))
        save(input(60000, date = "2026-11-10"))
        save(input(5000))
        budgets.saveBudget("home", Month(2026, 11), BudgetInput(listOf(CategoryLimit(market.id, 80000), CategoryLimit(housing.id, 150000))))
        budgets.saveBudget("home", Month(2027, 2), BudgetInput(listOf(CategoryLimit(market.id, 70000))))

        assertNull(budgets.budget("home", Month(2026, 10)).categories.first().limitCents)
        val view = budgets.budget("home", december)
        assertEquals(80000L, view.categories.first { it.categoryId == market.id }.limitCents)
        assertEquals(listOf(30000L, 0L, 60000L), view.categories.first { it.categoryId == market.id }.previousCents)
        assertEquals(70000L, budgets.budget("home", Month(2028, 1)).categories.first { it.categoryId == market.id }.limitCents)

        val summary = service.summary("home", december)
        assertEquals(listOf(market.id to 5000L, housing.id to 0L), summary.categories.map { it.categoryId to it.amountCents })
        assertEquals(listOf<Long?>(80000L, 150000L), summary.categories.map { it.limitCents })

        // Saving an earlier month replaces the later ones, and no limits means no budget.
        budgets.saveBudget("home", december, BudgetInput(emptyList()))
        assertTrue(service.summary("home", Month(2027, 3)).categories.isEmpty())
        assertEquals(80000L, service.summary("home", Month(2026, 11)).categories.first().limitCents)
    }

    @Test
    fun rejectsLimitsFromAnotherSpace() {
        runBlocking {
            val other = ledger.options("other").categories.first { it.kind == EntryKind.EXPENSE }.id
            val income = ledger.options("home").categories.first { it.kind == EntryKind.INCOME }.id
            for (id in listOf(other, income)) {
                assertFailsWith<ApiFailure> { budgets.saveBudget("home", december, BudgetInput(listOf(CategoryLimit(id, 100)))) }
            }
            assertFailsWith<ApiFailure> {
                val mine = ledger.options("home").categories.first { it.kind == EntryKind.EXPENSE }.id
                budgets.saveBudget("home", december, BudgetInput(listOf(CategoryLimit(mine, 100), CategoryLimit(mine, 200))))
            }
        }
    }

    @Test
    fun looksAYearAhead() = runBlocking {
        createCard()
        balances.setBalance("home", bank(), BalanceInput(284510, today.iso))
        val rent = id()
        recurring.saveRule("home", rent, RecurringInput(input(150000, date = "2026-11-05"), 1))
        recurring.confirm("home", "ana", rent, Month(2026, 11), ConfirmInput(id(), input(150000, date = "2026-11-05")))
        recurring.confirm("home", "ana", rent, december, ConfirmInput(id(), input(150000, date = "2026-12-05")))
        recurring.saveRule("home", id(), RecurringInput(input(620000, date = "2027-01-05", kind = EntryKind.INCOME), 1))
        recurring.saveRule("home", id(), RecurringInput(input(96000, date = "2026-04-10"), 12))
        recurring.saveRule("home", id(), RecurringInput(input(11990, date = "2026-12-28"), 1))
        save(input(40000, date = "2026-10-10"))
        save(input(20000, date = "2026-11-11"))
        save(input(99900, onCard = true, installments = 3, description = "Tênis"))
        save(input(7000, date = "2027-02-10"))
        balances.setBalance("home", bank(), BalanceInput(284510, today.iso))

        val outlook = outlooks.outlook("home", today)
        assertEquals(30000L, outlook.estimateCents)
        assertEquals(2, outlook.estimateMonths)
        assertEquals(12, outlook.months.size)
        assertEquals("2027-01", outlook.months.first().month)
        assertEquals(List(12) { 620000L }, outlook.months.map { it.incomeCents })
        assertEquals(listOf(161990L, 168990L, 161990L, 257990L), outlook.months.take(4).map { it.fixedCents })
        assertEquals(listOf(33300L, 33300L, 33300L, 0L), outlook.months.take(4).map { it.installmentsCents })
        val plan = outlook.installments.single()
        assertEquals(listOf("Tênis", 33300L, 3, "2027-03"), listOf(plan.description, plan.installmentCents, plan.remaining, plan.lastMonth))
        // Internet and the yearly bill that nobody confirmed in April leave before January.
        assertEquals(284510L - 11990 - 96000, outlook.startCents)
    }

    @Test
    fun outlookOfANewSpaceIsEmpty() = runBlocking {
        val outlook = outlooks.outlook("home", today)
        assertNull(outlook.startCents)
        assertEquals(0L, outlook.estimateCents)
        assertTrue(outlook.months.all { it.incomeCents == 0L && it.fixedCents == 0L })
        save(input(5000))
        assertEquals(5000L to 0, outlooks.outlook("home", today).let { it.estimateCents to it.estimateMonths })
    }
}
