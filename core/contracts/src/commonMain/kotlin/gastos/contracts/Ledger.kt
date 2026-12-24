package gastos.contracts

import kotlinx.serialization.Serializable

@Serializable
enum class EntryKind { EXPENSE, INCOME }

@Serializable
data class Account(val id: String, val name: String)

@Serializable
data class Category(val id: String, val kind: EntryKind, val name: String)

/** What the entry form needs: the active accounts and categories of a space. */
@Serializable
data class LedgerOptions(val accounts: List<Account>, val categories: List<Category>)

@Serializable
data class AccountInput(val name: String)

@Serializable
data class CategoryInput(val kind: EntryKind, val name: String)

/** The amount is always positive, in cents. The date is ISO, such as 2026-12-24. */
@Serializable
data class EntryInput(
    val kind: EntryKind,
    val amountCents: Long,
    val description: String,
    val date: String,
    val accountId: String,
    val categoryId: String,
)

@Serializable
data class Entry(
    val id: String,
    val kind: EntryKind,
    val amountCents: Long,
    val description: String,
    val date: String,
    val accountId: String,
    val accountName: String,
    val categoryId: String,
    val categoryName: String,
    val createdBy: String,
)

@Serializable
data class CategoryTotal(val categoryId: String, val name: String, val amountCents: Long)

@Serializable
data class MonthView(
    val month: String,
    val incomeCents: Long,
    val expenseCents: Long,
    val expensesByCategory: List<CategoryTotal>,
    val entries: List<Entry>,
)
