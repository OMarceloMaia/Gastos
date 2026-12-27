package gastos.ledger

import gastos.contracts.AccountInput
import gastos.contracts.BalanceInput
import gastos.contracts.CardDays
import gastos.contracts.ConfirmInput
import gastos.contracts.EntryInput
import gastos.contracts.EntryKind
import gastos.contracts.RecurringInput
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
import kotlin.test.assertTrue

class BillServiceTest {
    private val database = Database.open(
        Files.createTempDirectory("gastos").resolve("test.db"), mapOf("ledger" to LedgerFeature.migrations),
    )
    private val ledger = LedgerService(database)
    private val service = BillService(database)
    private val overview = OverviewService(database)
    private val december = Month(2026, 12)
    private val today = CalendarDate(december, 26)
    private val bill = id()

    private fun id() = UUID.randomUUID().toString()

    private suspend fun input(cents: Long = 8000, date: String = "2026-12-30", kind: EntryKind = EntryKind.EXPENSE): EntryInput {
        val options = ledger.options("home")
        return EntryInput(kind, cents, "Presente", date, options.accounts.first().id, options.categories.first { it.kind == kind }.id)
    }

    /** What was spent and what is still to pay in December, and the balance of today and of the end of the year. */
    private suspend fun numbers(): List<Long?> {
        val summary = overview.summary("home", december)
        val projection = database.transaction { it.projection("home", today, CalendarDate(december, 31)) }
        val balance = projection.balanceCents
        return listOf(summary.expenseCents, summary.pendingExpenseCents, balance, balance?.plus(projection.changes.values.sum()))
    }

    private fun failure(status: Int, block: suspend () -> Unit) =
        assertEquals(status, assertFailsWith<ApiFailure> { runBlocking { block() } }.status)

    @Test
    fun waitsUntilSomeoneConfirms() = runBlocking {
        BalanceService(database).setBalance("home", input().accountId, BalanceInput(100000, today.iso))
        service.save("home", "ana", bill, input())
        assertEquals(listOf<Long?>(0, 8000, 100000, 92000), numbers())
        // The list of the month shows it apart from the entries, and the search finds it in any month.
        assertTrue(ledger.month("home", december).entries.isEmpty())
        assertEquals(listOf(bill), ledger.month("home", december).pending.map { it.id })
        assertEquals(listOf(bill), overview.search("home", today, "presente").pending.map { it.id })
        val expected = overview.forecast("home", today, 30).pending.single()
        assertEquals(Triple(bill, false, "2026-12-30"), Triple(expected.id, expected.repeats, expected.entry.date))

        // Late, it keeps waiting.
        assertEquals(listOf(bill), overview.forecast("home", CalendarDate(december.next(), 15), 30).pending.map { it.id })

        val real = input(cents = 8500, date = today.iso)
        service.confirm("home", "ana", bill, real)
        service.confirm("home", "ana", bill, real)
        assertEquals(listOf<Long?>(8500, 0, 91500, 91500), numbers())
        assertEquals(listOf(bill), ledger.month("home", december).entries.map { it.id })
        assertTrue(ledger.month("home", december).pending.isEmpty())
        assertTrue(overview.search("home", today, "presente").run { entries.size == 1 && pending.isEmpty() })
    }

    @Test
    fun aPaidOneCanGoBack() = runBlocking {
        // It also works for an entry that was never a bill.
        ledger.saveEntry("home", "ana", bill, input())
        assertEquals(listOf(8000L, 0L), numbers().take(2))
        service.save("home", "ana", bill, input())
        assertEquals(listOf(0L, 8000L), numbers().take(2))
        service.confirm("home", "ana", bill, input())
        assertEquals(listOf(8000L, 0L), numbers().take(2))
        assertEquals(1, ledger.month("home", december).entries.size)
    }

    @Test
    fun changesAndDeletes() = runBlocking {
        service.save("home", "ana", bill, input())
        service.save("home", "bia", bill, input(cents = 9000))
        assertEquals(listOf(0L, 9000L), numbers().take(2))
        val salary = id()
        service.save("home", "ana", salary, input(cents = 500000, kind = EntryKind.INCOME))
        assertEquals(500000L, overview.summary("home", december).pendingIncomeCents)
        assertEquals(9000L, overview.summary("home", december).pendingExpenseCents)
        service.delete("home", bill)
        assertEquals(listOf(0L, 0L), numbers().take(2))
        failure(404) { service.delete("home", bill) }
        failure(404) { service.confirm("home", "ana", bill, input()) }
    }

    @Test
    fun rejectsWhatIsNotABill() = runBlocking {
        val card = id()
        ledger.options("home")
        ledger.saveAccount("home", card, AccountInput("Cartão", CardDays(3, 10)))
        failure(400) { service.save("home", "ana", bill, input().copy(accountId = card)) }
        failure(400) { service.save("home", "ana", bill, input(cents = 0)) }
        failure(400) { service.save("home", "ana", "oi", input()) }

        service.save("home", "ana", bill, input())
        ledger.options("other")
        failure(400) { service.save("other", "eve", bill, input()) }
        failure(404) { service.delete("other", bill) }
        failure(404) { service.confirm("other", "eve", bill, input()) }

        val rule = id()
        val entry = id()
        val recurring = RecurringService(database)
        recurring.saveRule("home", "ana", rule, RecurringInput(input(), 1))
        recurring.confirm("home", "ana", rule, december, ConfirmInput(entry, input()))
        failure(400) { service.save("home", "ana", entry, input()) }
        assertEquals(listOf(8000L, 8000L), numbers().take(2))
    }
}
