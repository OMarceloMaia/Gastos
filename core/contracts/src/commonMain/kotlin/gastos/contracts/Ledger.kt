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
    /** The shared space in which this expense also shows up. Null keeps it private. */
    val sharedWith: String? = null,
    /** The day the money moved, when it is not [date]. A bill counts in the month it is due, even when paid before or after. */
    val paidOn: String? = null,
)

/** In a shared space, the account of what comes from another space is empty. */
@Serializable
data class Entry(
    val id: String,
    val spaceId: String,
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
    /** What this entry confirmed, when it came from a recurring rule such as rent. */
    val recurrence: Recurrence? = null,
    val sharedWith: String? = null,
    /** Null when the money moved on [date], and on a card. */
    val paidOn: String? = null,
) {
    val isRecurring: Boolean get() = recurrence != null
}

/** One month of a recurring rule. */
@Serializable
data class Recurrence(val ruleId: String, val month: String)

/** What happens to the rule when a confirmed entry is deleted. */
@Serializable
enum class RecurrenceAfterDelete {
    /** The month becomes pending again. */
    PENDING,

    /** The month is over, and the next ones stay as they are. */
    SKIP,

    /** Nothing else is expected from that month on. */
    END,
}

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
    /** The part of [totalCents] that comes from recurring purchases of the next months. */
    val expectedCents: Long = 0,
)

@Serializable
data class StatementItem(
    val entry: Entry,
    val installment: Int,
    val amountCents: Long,
    val dueDate: String,
    /** The part of [amountCents] that the payments of the statement already cover. Only this part was spent. */
    val paidCents: Long = 0,
)

@Serializable
data class StatementView(
    val summary: StatementSummary,
    val items: List<StatementItem>,
    val payments: List<Transfer>,
    /** Recurring purchases that will be on this statement. */
    val expected: List<PendingEntry> = emptyList(),
)

@Serializable
data class CardOverview(val card: Account, val statements: List<StatementSummary>)

/** The balance is null until someone tells how much the account really has. */
@Serializable
data class AccountBalance(val id: String, val name: String, val archived: Boolean, val balanceCents: Long?)

/** How much the account has at the end of the given date, as the bank shows it. It may be negative. */
@Serializable
data class BalanceInput(val balanceCents: Long, val date: String)

/**
 * Something that repeats every [intervalMonths] months. The date in [entry] is the first due date. When the amount
 * [varies], as in a power bill, the one in [entry] is only a plan for the months whose bill did not arrive yet.
 */
@Serializable
data class RecurringInput(val entry: EntryInput, val intervalMonths: Int, val varies: Boolean = false)

/** The real amount and due date of a single month, before it is paid. The other months keep the plan. */
@Serializable
data class MonthBillInput(val amountCents: Long, val date: String)

@Serializable
data class RecurringRule(
    val id: String,
    val entry: EntryInput,
    val intervalMonths: Int,
    val accountName: String,
    val categoryName: String,
    val onCard: Boolean,
    val varies: Boolean,
    /** The last three amounts that were confirmed, the most recent first. */
    val recentCents: List<Long> = emptyList(),
)

/**
 * What should happen on a date and nobody confirmed yet. The [id] is the one of a recurring rule when it [repeats],
 * and otherwise the one of a bill.
 */
@Serializable
data class PendingEntry(
    val id: String,
    val spaceId: String,
    val repeats: Boolean,
    val entry: EntryInput,
    val accountName: String,
    val categoryName: String,
    val onCard: Boolean,
    /** Always present in what is shared. */
    val createdBy: String?,
    /** The amount is still a plan, because the bill of the month did not arrive yet. */
    val isEstimate: Boolean = false,
    /** What the rule expected, when someone already informed the real bill of this month. */
    val plannedCents: Long? = null,
    /** The same as in [StatementItem], when a statement is paid before the purchase shows up on it. */
    val paidCents: Long = 0,
)

/** What one person shares from a card, on the statement due in a month. It says nothing about the rest of the statement. */
@Serializable
data class SharedCard(
    val createdBy: String,
    val dueDate: String,
    val items: List<StatementItem>,
    /** Recurring purchases that will be on that statement. */
    val expected: List<PendingEntry>,
) {
    val totalCents: Long get() = items.sumOf { it.amountCents } + expected.sumOf { it.entry.amountCents }

    /** Until the owner of the card pays the statement. */
    val unpaidCents: Long get() = totalCents - items.sumOf { it.paidCents } - expected.sumOf { it.paidCents }
}

@Serializable
data class ConfirmInput(val entryId: String, val entry: EntryInput)

@Serializable
data class MonthTotal(val month: String, val amountCents: Long)

/**
 * The month at a glance. What was bought on a card counts when its statement is due, one installment at a time,
 * no matter when the purchase was made.
 */
@Serializable
data class SummaryView(
    val month: String,
    val incomeCents: Long,
    val expenseCents: Long,
    val pendingIncomeCents: Long,
    /** What still leaves the accounts, with what is missing from the statements due in the month. */
    val pendingExpenseCents: Long,
    /** The part of [expenseCents] that comes from the statements due in the month. */
    val cardCents: Long,
    /** What was spent on each day of the month, starting on the 1st. */
    val dailyCents: List<Long>,
    val previousDailyCents: List<Long>,
    /** Categories with something spent, pending or limited this month. */
    val categories: List<CategorySummary>,
    /** This month and the five before it, oldest first. */
    val months: List<MonthTotal>,
    /** Null when no balance was informed, before the first entry and in a shared space. */
    val balance: MonthBalance?,
)

/** What the accounts have when a month starts and when it ends. The end of a month is the start of the next one. */
@Serializable
data class MonthBalance(
    /** In the current month it is the balance of today. */
    val startCents: Long,
    /** From the current month on, it counts what is already recorded or planned, without any estimate. */
    val endCents: Long,
)

@Serializable
data class CategorySummary(
    val categoryId: String,
    val name: String,
    /** With the purchases of a statement that is not paid yet, because they already use the limit. */
    val amountCents: Long,
    /** The part of [amountCents] that waits for the payment of a statement. */
    val unpaidCardCents: Long,
    /** Bills to pay, which are not in [amountCents]. */
    val pendingCents: Long,
    val limitCents: Long?,
    /** What was spent in this month and in the five before it, oldest first. */
    val monthsCents: List<Long>,
)

@Serializable
data class CategoryLimit(val categoryId: String, val limitCents: Long)

/** Replaces every limit from a month on. Previous months keep the limits they had. */
@Serializable
data class BudgetInput(val limits: List<CategoryLimit>)

@Serializable
data class BudgetCategory(
    val categoryId: String,
    val name: String,
    val limitCents: Long?,
    /** What was spent in each of the three previous months, oldest first. */
    val previousCents: List<Long>,
)

@Serializable
data class BudgetView(
    val month: String,
    /** Already received or still expected this month. */
    val incomeCents: Long,
    val categories: List<BudgetCategory>,
)

@Serializable
data class OutlookMonth(
    val month: String,
    val incomeCents: Long,
    /** Recurring expenses and what was already recorded with a date in the month. */
    val fixedCents: Long,
    /** What was already bought on the cards for the statements due in the month, in installments or not. */
    val purchasesCents: Long,
    /** What is still missing to reach what usually goes out in a month besides bills and installments. */
    val estimateCents: Long,
)

/** A purchase in installments that is still being paid. */
@Serializable
data class InstallmentPlan(
    val entryId: String,
    val description: String,
    val installmentCents: Long,
    /** Statements still ahead, and the last one. */
    val remaining: Int,
    val lastMonth: String,
)

/** The next twelve months, after the current one. */
@Serializable
data class OutlookView(
    /** How much the accounts should have when the current month ends, or null when no balance was informed. */
    val startCents: Long?,
    /** How many closed months the estimate is based on. Zero means that only the current month was available. */
    val estimateMonths: Int,
    val months: List<OutlookMonth>,
    val installments: List<InstallmentPlan>,
)

@Serializable
data class BalancePoint(val date: String, val balanceCents: Long)

/** What is expected to happen from today on. */
@Serializable
data class ForecastView(
    /** How much the accounts have today, or null when no balance was informed. */
    val balanceCents: Long?,
    /** The balance at the end of each day on which it changes, starting today. What is late counts as leaving today. */
    val points: List<BalancePoint>,
    /** Late items first. What is on a card stays out, because it is already in [statements]. */
    val pending: List<PendingEntry>,
    val statements: List<StatementSummary>,
    /** What is already committed on the cards for the next six statements, all cards together. */
    val upcomingStatements: List<MonthTotal>,
    /** Only in a shared space. */
    val sharedCards: List<SharedCard>,
)

/** What counts in the month. A card purchase is here through the statement due in it, one installment at a time. */
@Serializable
data class MonthView(
    val month: String,
    /** Recorded with a date in the month, outside the cards. */
    val entries: List<Entry>,
    /** Between accounts. Payments stay with their statements. */
    val transfers: List<Transfer>,
    val statements: List<StatementView>,
    /** Due in the month and not confirmed yet, outside the cards. It is not part of the spending. */
    val pending: List<PendingEntry>,
    /** Only in a shared space. */
    val sharedCards: List<SharedCard>,
)

/** What a search found in every month. */
@Serializable
data class SearchView(
    /** The most recent ones come first. */
    val entries: List<Entry>,
    /** Only the next one of each rule. */
    val pending: List<PendingEntry>,
)
