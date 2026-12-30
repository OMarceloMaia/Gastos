# Gastos

A modular tracker for personal and household expenses, built with Kotlin Multiplatform to run on umbrelOS.
Code, comments and commits are in English. Text shown to the user is in Portuguese.

## Status

- **Phase 0, foundation:** running on Umbrel since version 0.1.0.
- **Phase 1, everyday use:** entries, accounts, categories, monthly summary, CSV export and invitations (0.2.0).
  The Android app is on hold.
- **Recurring entries:** rent, bills and subscriptions show up as pending every month or year until confirmed (0.3.0).
- **Balances and transfers:** each account shows how much it has, and money can move between accounts (0.4.0).
- **Credit cards:** installments, statements and payments (0.5.0).
- **New month (0.6.0):** Summary, Forecast and Entries tabs with animated charts, search and filters, a quick entry,
  monthly limits by category and a view of the next twelve months.
- **Backup (0.7.0):** everything goes to a file and comes back from it, in Settings.
- **Automatic copies (0.9.0):** the server copies its whole database every day, also to a folder of your choice.
- **Shared expenses (0.8.0):** a tag shows a personal expense in the Home space too, which gathers what everyone shares.
- **Bills that vary (0.8.0):** a monthly bill has a planned amount, and each month gets the real one when it arrives.
- **Balance at hand (0.10.0):** the Summary shows what the accounts have today and when each month ends, and
  choosing an account shows its balance. A bill paid ahead or late counts in the month it is due, and its money
  moves on the day of the payment.

## Running locally (Windows)

Requires JDK 21. The one bundled with Android Studio works.

    .\gradlew.bat test :core:model:jvmTest
    .\gradlew.bat :apps:web:wasmJsBrowserDistribution
    .\gradlew.bat :apps:server:run

Open http://localhost:8080. The setup code for the first account is printed in the terminal.

## Decisions

| Topic | Choice |
| --- | --- |
| Users | Two or more people, with a private Personal space and a shared Home space |
| Devices | Android and web |
| Offline | New entries can be added offline and are sent later; editing needs a connection |
| Web client | Compose (Wasm) |
| Database | SQLite |
| Credit card | A purchase counts in the month its statement is due, once the statement is paid |
| Typeface | Geist, under the SIL Open Font License, served by the app itself |
| Data entry | Manual only, so the Import feature left the plan |

## Project rules

- Money is always `Money`, in cents. Never `Double`.
- A feature never imports the internal code of another one.
- Each feature owns its tables. A released migration is never edited: add the next one.
- A transfer is never an expense or an income, and it never leaves its space.
- A credit card is an account with a closing day and a due day. A purchase is an entry on it, and its installments
  belong to statements. A statement is named after the month in which it is due. Paying it is a transfer to the card.
- A budget is a set of limits by category. It is valid from its month until the next one saved, so past months never change.
- The estimate for the next months is the average of the last three closed ones, leaving out recurring entries and installments.
  Cards are averaged by statement, and what is already on a statement counts as spent, not as an estimate.
- A card purchase counts in the month its statement is due, one installment at a time, in the Summary, the budget, the
  Entries and the Forecast. The purchase date only decides the statement.
- A statement is a bill to pay until someone registers its payment, and only then its purchases count as spent. A partial
  payment is split among them. The limits of the categories count the purchases right away.
- What repeats on a credit card is never confirmed by hand. It is recorded when its month begins, and until then it shows up
  only as expected inside the statements, so the same amount never appears twice.
- What has a future date on a bank account is not an entry yet. It is a bill, or the first month of a rule, and it only
  counts as spent or received when someone confirms it. Until then, the Entries show it apart, above what already happened.
- The amount of a rule is a plan. When the real bill of a month arrives, its amount and date are saved for that month alone,
  which stays pending until it is paid. Only a person changes the plan; the app just suggests the average.
- Deleting an entry that confirmed a recurring rule can put the month back as pending, close the month or end the rule.
- An entry id is created by the client, so sending the same entry twice never duplicates it.
- Every expense record belongs to a space, and the server checks access on every query.
- A shared expense stays in the personal space of whoever paid it and counts in both spaces. The shared space never gets the
  name or the id of the account, matches the categories by name, and only the owner can change the expense. Bills are paid in the
  personal space.
- A backup file holds the spaces that its owner can see, without logins or passwords. A restore replaces whole spaces in a
  single transaction, after checking the entire file. Old files must always open: a new field needs a default value.
- An automatic copy holds the database of everyone, so the app never offers it for download. Restoring from one reads only the
  chosen spaces of whoever asks. A copy is only kept after it is read back.

## Adding a feature

1. Create `features/<name>/<name>-server` and include the module in `settings.gradle.kts`.
2. Implement `ServerFeature`, with `id`, `migrations` and `routes`. If it keeps data inside a space, also implement `backup`,
   and the backup file will include it.
3. Add it to the `features` list in `apps/server/.../Application.kt`.

## Server configuration

| Variable | Default | Purpose |
| --- | --- | --- |
| `DB_PATH` | `data/gastos.db` | Database file |
| `WEB_DIR` | `web` | Web client folder |
| `PORT` | `8080` | Port |
| `APP_VERSION` | `dev` | Version shown in the app |
| `SETUP_CODE` | random, printed in the terminal | Authorizes creating the first account |
| `BACKUP_DIR` | none | Second folder for the automatic copies. Ignored while it does not exist |
| `TZ` | the one of the system | The copy of the day is made at 3 a.m. in this time zone |
| `SECURE_COOKIE` | `false` | Set to `true` once all access goes through HTTPS |

## Automatic copies

Every day at 3 a.m., or as soon as the server is on, it writes a copy to `backups`, next to the database, and to `BACKUP_DIR`.
There is another one before each update that changes the database, and before each restore. It keeps the last seven days, one
for each of the four weeks before them, and the last three of each other kind.

To bring the whole server back, with the logins, rename a copy to `restaurar.db`, leave it in either folder or next to the
database, and restart the app. What was there before becomes a copy too.

## Umbrel

1. Publish the image by pushing a tag, such as `v0.1.0`. GitHub Actions builds it for amd64 and arm64.
2. Update the version in the [Umbrel package](https://github.com/OMarceloMaia/umbrel-app-store), which has its own repository.
3. Umbrel offers the update in the App Store.

The image must be public on GitHub Packages so Umbrel can download it. It holds only the program, never your data.

## Phase 1 is done when

- [ ] Entries from the phone and from the web show up in the same month
- [ ] An entry made without a connection arrives later, only once
- [ ] A backup was restored at least once
- [ ] One full month was recorded only here
