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

/** Money moved between two accounts of the same space. It is neither an expense nor an income. */
@Serializable
data class TransferInput(
    val amountCents: Long,
    val description: String,
    val date: String,
    val fromAccountId: String,
    val toAccountId: String,
)

@Serializable
data class Transfer(
    val id: String,
    val amountCents: Long,
    val description: String,
    val date: String,
    val fromAccountId: String,
    val fromAccountName: String,
    val toAccountId: String,
    val toAccountName: String,
    val createdBy: String,
)

/** The balance is null until someone tells how much the account really has. */
@Serializable
data class AccountBalance(val id: String, val name: String, val archived: Boolean, val balanceCents: Long?)

/** How much the account has at the end of the given date, as the bank shows it. It may be negative. */
@Serializable
data class BalanceInput(val balanceCents: Long, val date: String)

/** Something that repeats every [intervalMonths] months. The date in [entry] is the first due date. */
@Serializable
data class RecurringInput(val entry: EntryInput, val intervalMonths: Int)

@Serializable
data class RecurringRule(
    val id: String,
    val entry: EntryInput,
    val intervalMonths: Int,
    val accountName: String,
    val categoryName: String,
)

/** A recurring entry that is due in the month and was neither confirmed nor skipped. The date is the due date. */
@Serializable
data class PendingEntry(val ruleId: String, val entry: EntryInput, val accountName: String, val categoryName: String)

@Serializable
data class ConfirmInput(val entryId: String, val entry: EntryInput)

@Serializable
data class MonthView(
    val month: String,
    val incomeCents: Long,
    val expenseCents: Long,
    val expensesByCategory: List<CategoryTotal>,
    val entries: List<Entry>,
    val pending: List<PendingEntry>,
    val transfers: List<Transfer>,
)
