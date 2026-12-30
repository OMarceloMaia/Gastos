package gastos.ledger

import gastos.contracts.ConfirmInput
import gastos.contracts.EntryInput
import gastos.contracts.RecurrenceAfterDelete
import gastos.contracts.RecurringInput
import gastos.contracts.SpaceKind
import gastos.contracts.User
import gastos.model.CalendarDate
import gastos.model.Month
import gastos.server.ApiFailure
import gastos.server.Migration
import gastos.server.ServerContext
import gastos.server.ServerFeature
import gastos.server.requireSpace
import gastos.server.requireUser
import io.ktor.http.ContentType
import io.ktor.http.HttpHeaders
import io.ktor.http.HttpStatusCode
import io.ktor.http.withCharset
import io.ktor.server.application.ApplicationCall
import io.ktor.server.request.receive
import io.ktor.server.response.header
import io.ktor.server.response.respond
import io.ktor.server.response.respondText
import io.ktor.server.routing.Route
import io.ktor.server.routing.delete
import io.ktor.server.routing.get
import io.ktor.server.routing.put
import io.ktor.server.routing.route
import java.time.YearMonth

object LedgerFeature : ServerFeature {
    override val id = "ledger"

    override val migrations = listOf(
        Migration(
            1,
            """
            CREATE TABLE account (
                id TEXT PRIMARY KEY,
                space_id TEXT NOT NULL,
                name TEXT NOT NULL,
                position INTEGER NOT NULL,
                archived_at TEXT
            )
            """,
            """
            CREATE TABLE category (
                id TEXT PRIMARY KEY,
                space_id TEXT NOT NULL,
                kind TEXT NOT NULL CHECK (kind IN ('EXPENSE', 'INCOME')),
                name TEXT NOT NULL,
                position INTEGER NOT NULL,
                archived_at TEXT
            )
            """,
            """
            CREATE TABLE entry (
                id TEXT PRIMARY KEY,
                space_id TEXT NOT NULL,
                kind TEXT NOT NULL CHECK (kind IN ('EXPENSE', 'INCOME')),
                amount_cents INTEGER NOT NULL CHECK (amount_cents > 0),
                description TEXT NOT NULL,
                occurred_on TEXT NOT NULL,
                account_id TEXT NOT NULL REFERENCES account(id),
                category_id TEXT NOT NULL REFERENCES category(id),
                created_by TEXT NOT NULL,
                created_at TEXT NOT NULL,
                updated_at TEXT NOT NULL,
                deleted_at TEXT
            )
            """,
            "CREATE INDEX entry_by_month ON entry (space_id, occurred_on)",
            "CREATE INDEX account_by_space ON account (space_id)",
            "CREATE INDEX category_by_space ON category (space_id)",
        ),
        Migration(
            2,
            """
            CREATE TABLE recurring_rule (
                id TEXT PRIMARY KEY,
                space_id TEXT NOT NULL,
                kind TEXT NOT NULL CHECK (kind IN ('EXPENSE', 'INCOME')),
                amount_cents INTEGER NOT NULL CHECK (amount_cents > 0),
                description TEXT NOT NULL,
                first_due_on TEXT NOT NULL,
                interval_months INTEGER NOT NULL CHECK (interval_months > 0),
                last_month TEXT,
                account_id TEXT NOT NULL REFERENCES account(id),
                category_id TEXT NOT NULL REFERENCES category(id)
            )
            """,
            """
            CREATE TABLE recurring_occurrence (
                rule_id TEXT NOT NULL REFERENCES recurring_rule(id),
                month TEXT NOT NULL,
                entry_id TEXT REFERENCES entry(id),
                PRIMARY KEY (rule_id, month)
            )
            """,
            "CREATE INDEX recurring_rule_by_space ON recurring_rule (space_id)",
        ),
        Migration(
            3,
            // Null means that nobody told the balance yet.
            "ALTER TABLE account ADD COLUMN opening_balance_cents INTEGER",
            """
            CREATE TABLE transfer (
                id TEXT PRIMARY KEY,
                space_id TEXT NOT NULL,
                amount_cents INTEGER NOT NULL CHECK (amount_cents > 0),
                description TEXT NOT NULL,
                occurred_on TEXT NOT NULL,
                from_account_id TEXT NOT NULL REFERENCES account(id),
                to_account_id TEXT NOT NULL REFERENCES account(id),
                created_by TEXT NOT NULL,
                created_at TEXT NOT NULL,
                updated_at TEXT NOT NULL,
                deleted_at TEXT,
                CHECK (from_account_id <> to_account_id)
            )
            """,
            "CREATE INDEX transfer_by_month ON transfer (space_id, occurred_on)",
        ),
        Migration(
            4,
            // Both days are null, except on a credit card.
            "ALTER TABLE account ADD COLUMN closing_day INTEGER",
            "ALTER TABLE account ADD COLUMN due_day INTEGER",
            "ALTER TABLE entry ADD COLUMN installments INTEGER NOT NULL DEFAULT 1",
            "ALTER TABLE entry ADD COLUMN paid_installments INTEGER NOT NULL DEFAULT 0",
            "ALTER TABLE entry ADD COLUMN statement_month TEXT",
            "ALTER TABLE transfer ADD COLUMN statement_month TEXT",
            """
            CREATE TABLE entry_installment (
                entry_id TEXT NOT NULL REFERENCES entry(id),
                number INTEGER NOT NULL,
                statement_month TEXT NOT NULL,
                amount_cents INTEGER NOT NULL,
                PRIMARY KEY (entry_id, number)
            )
            """,
            "CREATE INDEX installment_by_statement ON entry_installment (statement_month)",
        ),
        Migration(
            5,
            // A budget is valid from its month until the next one. One with no limits means that there is no budget.
            """
            CREATE TABLE budget (
                space_id TEXT NOT NULL,
                from_month TEXT NOT NULL,
                PRIMARY KEY (space_id, from_month)
            )
            """,
            """
            CREATE TABLE budget_limit (
                space_id TEXT NOT NULL,
                from_month TEXT NOT NULL,
                category_id TEXT NOT NULL REFERENCES category(id),
                limit_cents INTEGER NOT NULL CHECK (limit_cents > 0),
                PRIMARY KEY (space_id, from_month, category_id),
                FOREIGN KEY (space_id, from_month) REFERENCES budget(space_id, from_month) ON DELETE CASCADE
            )
            """,
        ),
        // The last month whose purchases were already put on the card. Only matters for rules on a card.
        Migration(6, "ALTER TABLE recurring_rule ADD COLUMN posted_until TEXT"),
        Migration(
            7,
            """
            CREATE TABLE bill (
                id TEXT PRIMARY KEY,
                space_id TEXT NOT NULL,
                kind TEXT NOT NULL CHECK (kind IN ('EXPENSE', 'INCOME')),
                amount_cents INTEGER NOT NULL CHECK (amount_cents > 0),
                description TEXT NOT NULL,
                due_on TEXT NOT NULL,
                account_id TEXT NOT NULL REFERENCES account(id),
                category_id TEXT NOT NULL REFERENCES category(id),
                created_by TEXT NOT NULL
            )
            """,
            "CREATE INDEX bill_by_month ON bill (space_id, due_on)",
        ),
        Migration(
            8,
            // Another space in which the expense also shows up. Null keeps it private.
            "ALTER TABLE entry ADD COLUMN shared_with TEXT",
            "ALTER TABLE recurring_rule ADD COLUMN shared_with TEXT",
            "ALTER TABLE bill ADD COLUMN shared_with TEXT",
            // Null in the rules that were saved before this column. Sharing one means saving it again.
            "ALTER TABLE recurring_rule ADD COLUMN created_by TEXT",
            "CREATE INDEX entry_by_sharing ON entry (shared_with, occurred_on)",
        ),
        Migration(
            9,
            "ALTER TABLE recurring_rule ADD COLUMN varies INTEGER NOT NULL DEFAULT 0",
            // The real bill of a month that is not paid yet.
            """
            CREATE TABLE recurring_bill (
                rule_id TEXT NOT NULL REFERENCES recurring_rule(id),
                month TEXT NOT NULL,
                amount_cents INTEGER NOT NULL CHECK (amount_cents > 0),
                due_on TEXT NOT NULL,
                PRIMARY KEY (rule_id, month)
            )
            """,
        ),
        Migration(
            10,
            // The day the money moved, when it is not occurred_on, which says the month where the entry counts.
            "ALTER TABLE entry ADD COLUMN paid_on TEXT",
        ),
    )

    override val backup = LedgerBackup

    override fun Route.routes(context: ServerContext) {
        val service = LedgerService(context.database)
        val recurring = RecurringService(context.database)
        val bills = BillService(context.database)
        val balances = BalanceService(context.database)
        val cards = CardService(context.database)
        val overview = OverviewService(context.database)
        val outlook = OutlookService(context.database)
        val budgets = BudgetService(context.database)
        val sharing = SharingService(context.database)

        suspend fun ApplicationCall.space(): String = requireSpace(context, requireUser(context))

        /** For reads that depend on the cards. The recurring purchases of the month are recorded on the first one. */
        suspend fun ApplicationCall.updatedSpace(): String {
            val user = requireUser(context)
            return requireSpace(context, user).also { recurring.postOnCards(it, user.id, YearMonth.now().let { now -> Month(now.year, now.monthValue) }) }
                .also { sharing.matchCategories(it) }
        }

        /** An expense can only be shared with a shared space of the same person. */
        suspend fun requireShareable(user: User, space: String, input: EntryInput): EntryInput {
            val target = input.sharedWith ?: return input
            val isShared = context.spaceAccess.spacesOf(user.id).any { it.id == target && it.kind == SpaceKind.SHARED }
            if (!isShared || target == space) throw ApiFailure(400, "Não é possível compartilhar com este espaço")
            return input
        }
        fun ApplicationCall.itemId(): String = parameters["id"].orEmpty()
        fun dateOf(text: String?): CalendarDate = CalendarDate.parse(text.orEmpty()) ?: throw ApiFailure(400, "Data inválida")
        fun monthOf(text: String?): Month = Month.parse(text.orEmpty()) ?: throw ApiFailure(400, "Mês inválido")

        route("/{spaceId}") {
            get("/options") { call.respond(service.options(call.space())) }

            put("/accounts/{id}") {
                service.saveAccount(call.space(), call.itemId(), call.receive())
                call.respond(HttpStatusCode.NoContent)
            }
            delete("/accounts/{id}") {
                service.archiveAccount(call.space(), call.itemId())
                call.respond(HttpStatusCode.NoContent)
            }
            put("/categories/{id}") {
                service.saveCategory(call.space(), call.itemId(), call.receive())
                call.respond(HttpStatusCode.NoContent)
            }
            delete("/categories/{id}") {
                service.archiveCategory(call.space(), call.itemId())
                call.respond(HttpStatusCode.NoContent)
            }

            get("/entries") {
                val space = call.updatedSpace()
                call.respond(service.month(space, monthOf(call.request.queryParameters["month"])))
            }
            get("/entries/{id}") { call.respond(service.entry(call.space(), call.itemId())) }
            put("/entries/{id}") {
                val user = call.requireUser(context)
                val space = call.requireSpace(context, user)
                service.saveEntry(space, user.id, call.itemId(), requireShareable(user, space, call.receive<EntryInput>()))
                call.respond(HttpStatusCode.NoContent)
            }
            delete("/entries/{id}") {
                val recurring = when (call.request.queryParameters["recurring"]) {
                    null -> RecurrenceAfterDelete.PENDING
                    "skip" -> RecurrenceAfterDelete.SKIP
                    "end" -> RecurrenceAfterDelete.END
                    else -> throw ApiFailure(400, "Opção inválida")
                }
                service.deleteEntry(call.space(), call.itemId(), recurring)
                call.respond(HttpStatusCode.NoContent)
            }

            get("/summary") {
                val today = dateOf(call.request.queryParameters["today"])
                call.respond(overview.summary(call.updatedSpace(), monthOf(call.request.queryParameters["month"]), today))
            }
            get("/outlook") { call.respond(outlook.outlook(call.updatedSpace(), dateOf(call.request.queryParameters["today"]))) }
            get("/budget") { call.respond(budgets.budget(call.updatedSpace(), monthOf(call.request.queryParameters["month"]))) }
            put("/budget") {
                budgets.saveBudget(call.space(), monthOf(call.request.queryParameters["from"]), call.receive())
                call.respond(HttpStatusCode.NoContent)
            }
            get("/forecast") {
                val today = dateOf(call.request.queryParameters["today"])
                val days = call.request.queryParameters["days"]?.toIntOrNull()?.takeIf { it in 1..120 } ?: throw ApiFailure(400, "Período inválido")
                call.respond(overview.forecast(call.updatedSpace(), today, days))
            }
            get("/search") {
                val today = dateOf(call.request.queryParameters["today"])
                call.respond(overview.search(call.updatedSpace(), today, call.request.queryParameters["text"].orEmpty()))
            }

            get("/cards") {
                call.respond(cards.overview(call.updatedSpace(), monthOf(call.request.queryParameters["from"])))
            }
            get("/cards/{id}/statements/{month}") {
                call.respond(cards.statement(call.updatedSpace(), call.itemId(), monthOf(call.parameters["month"])))
            }

            get("/balances") {
                call.respond(balances.balances(call.updatedSpace(), call.request.queryParameters["date"].orEmpty()))
            }
            put("/accounts/{id}/balance") {
                balances.setBalance(call.space(), call.itemId(), call.receive())
                call.respond(HttpStatusCode.NoContent)
            }
            put("/transfers/{id}") {
                val user = call.requireUser(context)
                val space = call.requireSpace(context, user)
                balances.saveTransfer(space, user.id, call.itemId(), call.receive())
                call.respond(HttpStatusCode.NoContent)
            }
            delete("/transfers/{id}") {
                balances.deleteTransfer(call.space(), call.itemId())
                call.respond(HttpStatusCode.NoContent)
            }

            get("/recurring") { call.respond(recurring.rules(call.updatedSpace())) }
            put("/recurring/{id}") {
                val user = call.requireUser(context)
                val space = call.requireSpace(context, user)
                val input = call.receive<RecurringInput>()
                requireShareable(user, space, input.entry)
                recurring.saveRule(space, user.id, call.itemId(), input)
                call.respond(HttpStatusCode.NoContent)
            }
            // Ends the rule: nothing is due from this month on. What was confirmed stays.
            delete("/recurring/{id}") {
                recurring.endRule(call.space(), call.itemId(), monthOf(call.request.queryParameters["from"]))
                call.respond(HttpStatusCode.NoContent)
            }
            put("/recurring/{id}/{month}") {
                val user = call.requireUser(context)
                val space = call.requireSpace(context, user)
                val input = call.receive<ConfirmInput>()
                requireShareable(user, space, input.entry)
                recurring.confirm(space, user.id, call.itemId(), monthOf(call.parameters["month"]), input)
                call.respond(HttpStatusCode.NoContent)
            }
            put("/recurring/{id}/{month}/bill") {
                recurring.saveBill(call.space(), call.itemId(), monthOf(call.parameters["month"]), call.receive())
                call.respond(HttpStatusCode.NoContent)
            }
            // The month goes back to the plan.
            delete("/recurring/{id}/{month}/bill") {
                recurring.deleteBill(call.space(), call.itemId(), monthOf(call.parameters["month"]))
                call.respond(HttpStatusCode.NoContent)
            }
            put("/recurring/{id}/{month}/skip") {
                recurring.skip(call.space(), call.itemId(), monthOf(call.parameters["month"]))
                call.respond(HttpStatusCode.NoContent)
            }
            delete("/recurring/{id}/{month}/skip") {
                recurring.unskip(call.space(), call.itemId(), monthOf(call.parameters["month"]))
                call.respond(HttpStatusCode.NoContent)
            }

            put("/bills/{id}") {
                val user = call.requireUser(context)
                val space = call.requireSpace(context, user)
                bills.save(space, user.id, call.itemId(), requireShareable(user, space, call.receive<EntryInput>()))
                call.respond(HttpStatusCode.NoContent)
            }
            delete("/bills/{id}") {
                bills.delete(call.space(), call.itemId())
                call.respond(HttpStatusCode.NoContent)
            }
            put("/bills/{id}/confirm") {
                val user = call.requireUser(context)
                val space = call.requireSpace(context, user)
                bills.confirm(space, user.id, call.itemId(), requireShareable(user, space, call.receive<EntryInput>()))
                call.respond(HttpStatusCode.NoContent)
            }

            get("/export.csv") {
                val csv = service.exportCsv(call.updatedSpace())
                call.response.header(HttpHeaders.ContentDisposition, "attachment; filename=\"gastos.csv\"")
                call.respondText(csv, ContentType.Text.CSV.withCharset(Charsets.UTF_8))
            }
        }
    }
}
