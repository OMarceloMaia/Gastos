package gastos.ledger

import gastos.contracts.AccountInput
import gastos.contracts.CategoryInput
import gastos.contracts.EntryInput
import gastos.contracts.EntryKind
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

class LedgerServiceTest {
    private val database = Database.open(
        Files.createTempDirectory("gastos").resolve("test.db"), mapOf("ledger" to LedgerFeature.migrations),
    )
    private val service = LedgerService(database)
    private val december = Month(2026, 12)

    private fun id() = UUID.randomUUID().toString()

    private suspend fun input(
        space: String,
        cents: Long,
        date: String = "2026-12-24",
        kind: EntryKind = EntryKind.EXPENSE,
        description: String = "",
        category: Int = 0,
    ): EntryInput {
        val options = service.options(space)
        val categoryId = options.categories.filter { it.kind == kind }[category].id
        return EntryInput(kind, cents, description, date, options.accounts.first().id, categoryId)
    }

    @Test
    fun totalsTheMonth() = runBlocking {
        service.saveEntry("home", "ana", id(), input("home", 1050))
        service.saveEntry("home", "ana", id(), input("home", 2000, "2026-12-01"))
        service.saveEntry("home", "bia", id(), input("home", 5000, "2026-12-31", category = 1))
        service.saveEntry("home", "ana", id(), input("home", 300000, kind = EntryKind.INCOME))
        service.saveEntry("home", "ana", id(), input("home", 777, "2026-11-30"))
        service.saveEntry("home", "ana", id(), input("home", 888, "2027-01-01"))

        val month = service.month("home", december)
        val summary = OverviewService(database).summary("home", december)
        assertEquals(300000L, summary.incomeCents)
        assertEquals(8050L, summary.expenseCents)
        assertEquals(listOf(5000L, 3050L), summary.categories.map { it.amountCents })
        assertEquals(4, month.entries.size)
        assertEquals("2026-12-31", month.entries.first().date)
        assertEquals("bia", month.entries.first().createdBy)
    }

    @Test
    fun sendingTwiceDoesNotDuplicateAndDeletedEntriesComeBack() = runBlocking {
        val entry = id()
        service.saveEntry("home", "ana", entry, input("home", 1000))
        service.saveEntry("home", "bia", entry, input("home", 1500))
        assertEquals(listOf(1500L), service.month("home", december).entries.map { it.amountCents })
        assertEquals("ana", service.month("home", december).entries.single().createdBy)

        service.deleteEntry("home", entry)
        assertTrue(service.month("home", december).entries.isEmpty())
        assertEquals(404, assertFailsWith<ApiFailure> { service.deleteEntry("home", entry) }.status)

        service.saveEntry("home", "ana", entry, input("home", 1500))
        assertEquals(1, service.month("home", december).entries.size)
    }

    @Test
    fun spacesNeverMix() = runBlocking {
        val entry = id()
        val mine = input("ana", 1000)
        service.saveEntry("ana", "ana", entry, mine)

        assertTrue(service.month("bia", december).entries.isEmpty())
        assertEquals(400, assertFailsWith<ApiFailure> { service.saveEntry("bia", "bia", id(), mine) }.status)
        assertEquals(409, assertFailsWith<ApiFailure> { service.saveEntry("bia", "bia", entry, input("bia", 1)) }.status)
        assertEquals(404, assertFailsWith<ApiFailure> { service.deleteEntry("bia", entry) }.status)
        assertEquals(404, assertFailsWith<ApiFailure> { service.archiveAccount("bia", mine.accountId) }.status)
        assertEquals(1000L, service.month("ana", december).entries.sumOf { it.amountCents })
    }

    @Test
    fun rejectsInvalidEntries() = runBlocking {
        val valid = input("home", 1000)
        val income = service.options("home").categories.first { it.kind == EntryKind.INCOME }.id
        listOf(
            valid.copy(amountCents = 0), valid.copy(amountCents = -5), valid.copy(date = "2026-02-30"),
            valid.copy(date = "1999-12-31"), valid.copy(description = "x".repeat(121)), valid.copy(categoryId = income),
        ).forEach { bad -> assertEquals(400, assertFailsWith<ApiFailure> { service.saveEntry("home", "ana", id(), bad) }.status) }
        assertFailsWith<ApiFailure> { service.saveEntry("home", "ana", "not-a-uuid", valid) }
        Unit
    }

    @Test
    fun archivedCategoryStaysOnPastEntries() = runBlocking {
        val category = id()
        service.options("home")
        service.saveCategory("home", category, CategoryInput(EntryKind.EXPENSE, "Gatos"))
        assertEquals(
            409, assertFailsWith<ApiFailure> { service.saveCategory("home", id(), CategoryInput(EntryKind.EXPENSE, "gatos")) }.status,
        )
        service.saveEntry("home", "ana", id(), input("home", 1000).copy(categoryId = category))
        service.archiveCategory("home", category)

        assertTrue(service.options("home").categories.none { it.id == category })
        assertEquals("Gatos", service.month("home", december).entries.single().categoryName)
    }

    @Test
    fun archivingEverythingDoesNotBringDefaultsBack() = runBlocking {
        service.options("home").accounts.forEach { service.archiveAccount("home", it.id) }
        assertTrue(service.options("home").accounts.isEmpty())
        service.saveAccount("home", id(), AccountInput(" Banco "))
        assertEquals(listOf("Banco"), service.options("home").accounts.map { it.name })
    }

    @Test
    fun exportsCsvSafely() = runBlocking {
        service.saveEntry("home", "ana", id(), input("home", 123456, description = "=1+1;\"oi\""))
        val lines = service.exportCsv("home").lines()
        assertEquals("\uFEFFData;Tipo;Descrição;Categoria;Conta;Valor", lines[0])
        assertEquals("24/12/2026;Gasto;\"'=1+1;\"\"oi\"\"\";\"Mercado\";\"Conta corrente\";-1234,56", lines[1])
    }
}
