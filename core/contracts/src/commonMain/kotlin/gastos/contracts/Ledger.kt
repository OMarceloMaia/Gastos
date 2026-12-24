package gastos.contracts

import kotlinx.serialization.Serializable

@Serializable
enum class EntryKind { EXPENSE, INCOME }

/** The days of the month when the statement closes and when it is due. */
@Serializable
data class CardDays(val closingDay: Int, val dueDay: Int)

/** A bank account or cash. When [card] is present, it is a credit card. */
@Serializable
data class Account(val id: String, val name: String, val card: CardDays? = null)

@Serializable
data class Category(val id: String, val kind: EntryKind, val name: String)

/** What the entry form needs: the active accounts and categories of a space. */
@Serializable
data class LedgerOptions(val accounts: List<Account>, val categories: List<Category>)

/** [card] creates a credit card, or changes its days. An account never turns into a card, nor the other way around. */
@Serializable
data class AccountInput(val name: String, val card: CardDays? = null)

@Serializable
data class CategoryInput(val kind: EntryKind, val name: String)

/**
 * The amount is always positive, in cents. The date is ISO, such as 2026-12-24.
 * The last three fields only matter on a credit card. [amountCents] is the full price, not the installment.
 */
@Serializable
data class EntryInput(
    val kind: EntryKind,
    val amountCents: Long,
    val description: String,
    val date: String,
    val accountId: String,
    val categoryId: String,
    val installments: Int = 1,
    /** Installments paid before the purchase was recorded here. They never show up on a statement. */
    val paidInstallments: Int = 0,
    /** Month of the statement with the first installment. When absent, it comes from the card days. */
    val statementMonth: String? = null,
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
    val onCard: Boolean,
    val installments: Int,
    val paidInstallments: Int,
    val statementMonth: String?,
)

@Serializable
data class CategoryTotal(val categoryId: String, val name: String, val amountCents: Long)

/**
 * Money moved between two accounts of the same space. It is neither an expense nor an income.
 * Moving money to a credit card pays the statement of [statementMonth].
 */
@Serializable
data class TransferInput(
    val amountCents: Long,
    val description: String,
    val date: String,
    val fromAccountId: String,
    val toAccountId: String,
    val statementMonth: String? = null,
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
    val statementMonth: String?,
)

/** A statement is named after the month in which it is due. */
@Serializable
data class StatementSummary(
    val cardId: String,
    val cardName: String,
    val month: String,
    val closingDate: String,
    val dueDate: String,
    val totalCents: Long,
    val paidCents: Long,
)

@Serializable
data class StatementItem(val entry: Entry, val installment: Int, val amountCents: Long)

@Serializable
data class StatementView(val summary: StatementSummary, val items: List<StatementItem>, val payments: List<Transfer>)

@Serializable
data class CardOverview(val card: Account, val statements: List<StatementSummary>)

/** Which month a card purchase counts in: when its installments are due, or when it was made. */
@Serializable
enum class CardView { STATEMENT, PURCHASE }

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
    val onCard: Boolean,
)

/** A recurring entry that is due in the month and was neither confirmed nor skipped. The date is the due date. */
@Serializable
data class PendingEntry(
    val ruleId: String,
    val entry: EntryInput,
    val accountName: String,
    val categoryName: String,
    val onCard: Boolean,
)

@Serializable
data class ConfirmInput(val entryId: String, val entry: EntryInput)

/** The totals follow the chosen [CardView]. The lists always show what was recorded with a date in the month. */
@Serializable
data class MonthView(
    val month: String,
    val incomeCents: Long,
    val expenseCents: Long,
    val expensesByCategory: List<CategoryTotal>,
    val entries: List<Entry>,
    val pending: List<PendingEntry>,
    val transfers: List<Transfer>,
    /** Statements due in the month. */
    val statements: List<StatementSummary>,
)
