package gastos.ledger

import gastos.contracts.BalanceInput
import gastos.contracts.EntryInput
import gastos.contracts.EntryKind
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

class BalanceServiceTest {
    private val database = Database.open(
        Files.createTempDirectory("gastos").resolve("test.db"), mapOf("ledger" to LedgerFeature.migrations),
    )
    private val ledger = LedgerService(database)
    private val service = BalanceService(database)
    private val today = "2026-12-24"
    private val december = Month(2026, 12)

    private fun id() = UUID.randomUUID().toString()

    private suspend fun accounts(space: String = "home") = ledger.options(space).accounts.map { it.id }

    private suspend fun balances(date: String = today) = service.balances("home", date).map { it.balanceCents }

    private suspend fun spend(cents: Long, date: String = today, kind: EntryKind = EntryKind.EXPENSE, account: Int = 0): String {
        val category = ledger.options("home").categories.first { it.kind == kind }.id
        return id().also { ledger.saveEntry("home", "ana", it, EntryInput(kind, cents, "", date, accounts()[account], category)) }
    }

    private suspend fun transfer(cents: Long, from: String = "", to: String = "", date: String = today): TransferInput {
        val (bank, cash) = accounts()
        return TransferInput(cents, "Saque", date, from.ifEmpty { bank }, to.ifEmpty { cash })
    }

    private fun failure(status: Int, block: suspend () -> Unit) =
        assertEquals(status, assertFailsWith<ApiFailure> { runBlocking { block() } }.status)

    @Test
    fun balanceIsUnknownUntilInformed() = runBlocking {
        spend(1000)
        assertEquals(listOf<Long?>(null, null), balances())
        service.setBalance("home", accounts()[0], BalanceInput(50000, today))
        assertEquals(listOf(50000L, null), balances())
    }

    @Test
    fun followsEntriesAfterBeingInformed() = runBlocking {
        val bank = accounts()[0]
        spend(1000)
        service.setBalance("home", bank, BalanceInput(50000, today))

        val lunch = spend(2500)
        spend(100000, kind = EntryKind.INCOME)
        spend(7000, date = "2026-12-28")
        assertEquals(147500L, balances()[0])
        assertEquals(140500L, balances("2026-12-31")[0])

        ledger.deleteEntry("home", lunch)
        assertEquals(150000L, balances()[0])

        service.setBalance("home", bank, BalanceInput(-300, today))
        assertEquals(-300L, balances()[0])
    }

    @Test
    fun transferMovesMoneyWithoutBeingAnExpense() = runBlocking {
        accounts().forEach { service.setBalance("home", it, BalanceInput(10000, today)) }
        val withdrawal = id()
        service.saveTransfer("home", "ana", withdrawal, transfer(3000))
        service.saveTransfer("home", "ana", withdrawal, transfer(4000))
        assertEquals(listOf<Long?>(6000, 14000), balances())

        val month = ledger.month("home", december)
        assertEquals(0L, month.expenseCents)
        assertEquals(0L, month.incomeCents)
        assertEquals(listOf(4000L), month.transfers.map { it.amountCents })
        assertTrue(ledger.month("home", december.next()).transfers.isEmpty())

        service.deleteTransfer("home", withdrawal)
        assertEquals(listOf<Long?>(10000, 10000), balances())
        failure(404) { service.deleteTransfer("home", withdrawal) }
        service.saveTransfer("home", "ana", withdrawal, transfer(4000))
        assertEquals(listOf<Long?>(6000, 14000), balances())
    }

    @Test
    fun rejectsInvalidTransfersAndBalances() = runBlocking {
        val (bank, cash) = accounts()
        failure(400) { service.saveTransfer("home", "ana", id(), transfer(100, from = bank, to = bank)) }
        failure(400) { service.saveTransfer("home", "ana", id(), transfer(0)) }
        failure(400) { service.saveTransfer("home", "ana", id(), transfer(100, date = "2026-02-30")) }
        failure(400) { service.balances("home", "") }
        failure(404) { service.setBalance("home", id(), BalanceInput(1, today)) }
        assertEquals(2, listOf(bank, cash).distinct().size)
    }

    @Test
    fun spacesNeverMix() = runBlocking {
        val theirs = accounts("other")[0]
        val withdrawal = id()
        service.saveTransfer("home", "ana", withdrawal, transfer(100))
        failure(400) { service.saveTransfer("home", "ana", id(), transfer(100, to = theirs)) }
        failure(404) { service.setBalance("home", theirs, BalanceInput(1, today)) }
        failure(404) { service.deleteTransfer("other", withdrawal) }
        assertTrue(ledger.month("other", december).transfers.isEmpty())
        assertTrue(service.balances("home", today).none { it.id == theirs })
    }

    @Test
    fun archivedAccountShowsWhileItHoldsMoney() = runBlocking {
        val (bank, cash) = accounts()
        service.setBalance("home", bank, BalanceInput(500, today))
        ledger.archiveAccount("home", bank)
        ledger.archiveAccount("home", cash)
        assertEquals(listOf(bank), service.balances("home", today).map { it.id })
        service.setBalance("home", bank, BalanceInput(0, today))
        assertTrue(service.balances("home", today).isEmpty())
    }

    @Test
    fun transfersAddUpToZeroInTheCsv() = runBlocking {
        service.saveTransfer("home", "ana", id(), transfer(123456))
        val lines = ledger.exportCsv("home").lines()
        assertEquals("24/12/2026;Transferência;\"Saque\";\"\";\"Conta corrente\";-1234,56", lines[1])
        assertEquals("24/12/2026;Transferência;\"Saque\";\"\";\"Dinheiro\";1234,56", lines[2])
    }
}
