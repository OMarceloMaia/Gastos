package gastos.ledger

import gastos.contracts.ConfirmInput
import gastos.contracts.EntryInput
import gastos.contracts.EntryKind
import gastos.contracts.Recurrence
import gastos.contracts.RecurrenceAfterDelete
import gastos.contracts.MonthBillInput
import gastos.contracts.RecurringInput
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

class RecurringServiceTest {
    private val database = Database.open(
        Files.createTempDirectory("gastos").resolve("test.db"), mapOf("ledger" to LedgerFeature.migrations),
    )
    private val ledger = LedgerService(database)
    private val service = RecurringService(database)
    private val december = Month(2026, 12)
    private val january = Month(2027, 1)
    private val february = Month(2027, 2)
    private val rent = id()

    private fun id() = UUID.randomUUID().toString()

    private suspend fun input(space: String = "home", cents: Long = 180000, date: String = "2026-12-31"): EntryInput {
        val options = ledger.options(space)
        val category = options.categories.first { it.kind == EntryKind.EXPENSE }.id
        return EntryInput(EntryKind.EXPENSE, cents, "Aluguel", date, options.accounts.first().id, category)
    }

    private suspend fun pending(month: Month, space: String = "home") = database.transaction { it.pendingEntries(space, month) }

    private suspend fun pendingDates(month: Month) = pending(month).map { it.entry.date }

    private fun failure(status: Int, block: suspend () -> Unit) =
        assertEquals(status, assertFailsWith<ApiFailure> { runBlocking { block() } }.status)

    @Test
    fun repeatsFromTheFirstDueDateAndClampsTheDay() = runBlocking {
        service.saveRule("home", "ana", rent, RecurringInput(input(), 1))
        assertEquals(emptyList(), pendingDates(Month(2026, 11)))
        assertEquals(listOf("2026-12-31"), pendingDates(december))
        assertEquals(listOf("2027-02-28"), pendingDates(february))
        assertTrue(ledger.month("home", december).entries.isEmpty())
    }

    @Test
    fun yearlyRuleSkipsOtherMonths() = runBlocking {
        service.saveRule("home", "ana", rent, RecurringInput(input(date = "2027-01-15"), 12))
        assertEquals(listOf("2027-01-15"), pendingDates(january))
        assertEquals(emptyList(), pendingDates(february))
        assertEquals(listOf("2028-01-15"), pendingDates(Month(2028, 1)))
        failure(400) { service.confirm("home", "ana", rent, february, ConfirmInput(id(), input())) }
    }

    @Test
    fun confirmingCreatesTheEntryOnce() = runBlocking {
        service.saveRule("home", "ana", rent, RecurringInput(input(), 1))
        val entry = id()
        val real = ConfirmInput(entry, input(cents = 185000, date = "2026-12-30"))
        service.confirm("home", "ana", rent, december, real)
        service.confirm("home", "ana", rent, december, real)

        val month = ledger.month("home", december)
        assertEquals(listOf(185000L), month.entries.map { it.amountCents })
        assertTrue(pendingDates(december).isEmpty())
        assertEquals(1, pendingDates(january).size)

        failure(409) { service.confirm("home", "bia", rent, december, real.copy(entryId = id())) }
        failure(409) { service.skip("home", rent, december) }
        assertEquals(1, ledger.month("home", december).entries.size)
    }

    @Test
    fun deletingTheEntryMakesItPendingAgain() = runBlocking {
        service.saveRule("home", "ana", rent, RecurringInput(input(), 1))
        val entry = id()
        service.confirm("home", "ana", rent, december, ConfirmInput(entry, input()))
        ledger.deleteEntry("home", entry)
        assertEquals(1, pendingDates(december).size)

        ledger.saveEntry("home", "ana", entry, input())
        assertEquals(0, pendingDates(december).size)

        ledger.deleteEntry("home", entry)
        service.confirm("home", "ana", rent, december, ConfirmInput(id(), input()))
        assertEquals(1, ledger.month("home", december).entries.size)
    }

    @Test
    fun deletingCanLeaveTheMonthDone() = runBlocking {
        service.saveRule("home", "ana", rent, RecurringInput(input(), 1))
        val entry = id()
        val confirmation = ConfirmInput(entry, input())
        service.confirm("home", "ana", rent, december, confirmation)
        assertEquals(Recurrence(rent, "2026-12"), ledger.month("home", december).entries.single().recurrence)

        ledger.deleteEntry("home", entry, RecurrenceAfterDelete.SKIP)
        assertEquals(0, pendingDates(december).size)
        assertEquals(1, pendingDates(january).size)
        assertTrue(ledger.month("home", december).entries.isEmpty())

        // Undo.
        service.confirm("home", "ana", rent, december, confirmation)
        assertEquals(Recurrence(rent, "2026-12"), ledger.month("home", december).entries.single().recurrence)
    }

    @Test
    fun deletingCanEndTheRule() = runBlocking {
        val rule = RecurringInput(input(), 1)
        service.saveRule("home", "ana", rent, rule)
        val confirmation = ConfirmInput(id(), input())
        service.confirm("home", "ana", rent, december, confirmation)
        service.confirm("home", "ana", rent, january, ConfirmInput(id(), input(date = "2027-01-31")))

        ledger.deleteEntry("home", confirmation.entryId, RecurrenceAfterDelete.END)
        assertEquals(0, pendingDates(december).size)
        assertEquals(0, pendingDates(february).size)
        assertTrue(service.rules("home").isEmpty())
        // What was confirmed in other months stays.
        assertEquals(1, ledger.month("home", january).entries.size)

        // Ending again from a later month never brings months back.
        service.endRule("home", rent, february)
        assertEquals(0, pendingDates(december).size)

        // Undo.
        service.saveRule("home", "ana", rent, rule)
        service.confirm("home", "ana", rent, december, confirmation)
        assertEquals(1, ledger.month("home", december).entries.size)
        assertEquals(1, pendingDates(february).size)
    }

    @Test
    fun skipsOneMonthAndUndoes() = runBlocking {
        service.saveRule("home", "ana", rent, RecurringInput(input(), 1))
        service.skip("home", rent, december)
        assertEquals(0, pendingDates(december).size)
        assertEquals(1, pendingDates(january).size)
        service.unskip("home", rent, december)
        assertEquals(1, pendingDates(december).size)
    }

    @Test
    fun editingAndEndingKeepWhatWasConfirmed() = runBlocking {
        service.saveRule("home", "ana", rent, RecurringInput(input(), 1))
        service.confirm("home", "ana", rent, december, ConfirmInput(id(), input()))

        service.saveRule("home", "ana", rent, RecurringInput(input(cents = 200000), 1))
        assertEquals(180000L, ledger.month("home", december).entries.sumOf { it.amountCents })
        assertEquals(200000L, pending(january).single().entry.amountCents)

        service.endRule("home", rent, february)
        assertEquals(1, pendingDates(january).size)
        assertEquals(0, pendingDates(february).size)
        assertTrue(service.rules("home").isEmpty())
        assertEquals(180000L, ledger.month("home", december).entries.sumOf { it.amountCents })

        service.saveRule("home", "ana", rent, RecurringInput(input(), 1))
        assertEquals(1, pendingDates(february).size)
    }

    @Test
    fun anAmountThatVariesHasAPlanAndTheRealBill() = runBlocking {
        val rule = RecurringInput(input(cents = 20000), 1, varies = true)
        service.saveRule("home", "ana", rent, rule)
        suspend fun amounts() = listOf(december, january, february).map { pending(it).single().run { entry.amountCents to isEstimate } }
        assertEquals(listOf(20000L to true, 20000L to true, 20000L to true), amounts())

        // The bill of January arrived, and the other months keep the plan.
        service.saveBill("home", rent, january, MonthBillInput(23740, "2027-01-20"))
        assertEquals(listOf(20000L to true, 23740L to false, 20000L to true), amounts())
        val bill = pending(january).single()
        assertEquals("2027-01-20" to 20000L, bill.entry.date to bill.plannedCents)
        assertEquals(23740L, OverviewService(database).summary("home", january).pendingExpenseCents)
        assertTrue(ledger.month("home", january).entries.isEmpty())

        // A new plan does not change the bill that is already known.
        service.saveRule("home", "ana", rent, rule.copy(entry = input(cents = 22000)))
        assertEquals(listOf(22000L to true, 23740L to false, 22000L to true), amounts())
        service.deleteBill("home", rent, january)
        assertEquals(22000L to true, amounts()[1])
        service.saveBill("home", rent, january, MonthBillInput(23740, "2027-01-20"))

        val entry = id()
        service.confirm("home", "ana", rent, january, ConfirmInput(entry, bill.entry))
        assertEquals(listOf(23740L), ledger.month("home", january).entries.map { it.amountCents })
        failure(409) { service.saveBill("home", rent, january, MonthBillInput(1000, "2027-01-20")) }
        // Not paid after all, but the bill is still the same.
        ledger.deleteEntry("home", entry)
        assertEquals(23740L to false, amounts()[1])

        failure(400) { service.saveBill("home", rent, january, MonthBillInput(0, "2027-01-20")) }
        failure(400) { service.saveBill("home", rent, january, MonthBillInput(1000, "2027-02-01")) }
        failure(404) { service.saveBill("other", rent, january, MonthBillInput(1000, "2027-01-20")) }
    }

    @Test
    fun remembersTheLastThreeAmounts() = runBlocking {
        service.saveRule("home", "ana", rent, RecurringInput(input(), 1))
        assertTrue(service.rules("home").single().run { recentCents.isEmpty() && !varies })
        listOf(100L, 200L, 300L, 400L).forEachIndexed { index, cents ->
            val month = december + index
            service.confirm("home", "ana", rent, month, ConfirmInput(id(), input(cents = cents, date = month.day(10).iso)))
        }
        assertEquals(listOf(400L, 300L, 200L), service.rules("home").single().recentCents)
        ledger.deleteEntry("home", ledger.month("home", december + 3).entries.single().id)
        assertEquals(listOf(300L, 200L, 100L), service.rules("home").single().recentCents)
    }

    @Test
    fun spacesNeverMix() = runBlocking {
        val mine = input("home")
        val theirs = input("other")
        service.saveRule("home", "ana", rent, RecurringInput(mine, 1))
        assertTrue(service.rules("other").isEmpty())
        assertTrue(pending(december, "other").isEmpty())
        failure(409) { service.saveRule("other", "ana", rent, RecurringInput(theirs, 1)) }
        failure(400) { service.saveRule("other", "ana", id(), RecurringInput(mine, 1)) }
        failure(404) { service.endRule("other", rent, december) }
        failure(404) { service.skip("other", rent, december) }
        failure(404) { service.confirm("other", "eve", rent, december, ConfirmInput(id(), theirs)) }
        failure(400) { service.saveRule("home", "ana", id(), RecurringInput(mine, 0)) }
        assertEquals(1, pendingDates(december).size)
    }
}
