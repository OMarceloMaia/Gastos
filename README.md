# Gastos

A modular tracker for personal and household expenses, built with Kotlin Multiplatform to run on umbrelOS.
Code, comments and commits are in English. Text shown to the user is in Portuguese.

## Status

Phase 0 (foundation): accounts, sessions, SQLite with per-feature migrations, and the web client.
Not tested yet: the Docker image and the Umbrel installation.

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
| Credit card | Keeps both the purchase month and the statement month |
| Data entry | Manual only, so the Import feature left the plan |

## Project rules

- Money is always `Money`, in cents. Never `Double`.
- A feature never imports the internal code of another one.
- Each feature owns its tables. A released migration is never edited: add the next one.
- Every expense record belongs to a space, and the server checks access on every query.

## Adding a feature

1. Create `features/<name>/<name>-server` and include the module in `settings.gradle.kts`.
2. Implement `ServerFeature`, with `id`, `migrations` and `routes`.
3. Add it to the `features` list in `apps/server/.../Application.kt`.

## Server configuration

| Variable | Default | Purpose |
| --- | --- | --- |
| `DB_PATH` | `data/gastos.db` | Database file |
| `WEB_DIR` | `web` | Web client folder |
| `PORT` | `8080` | Port |
| `APP_VERSION` | `dev` | Version shown in the app |
| `SETUP_CODE` | random, printed in the terminal | Authorizes creating the first account |
| `SECURE_COOKIE` | `false` | Set to `true` once all access goes through HTTPS |

## Umbrel

1. Replace `SEU_USUARIO` in the files under `deploy/umbrel`.
2. Publish the image by pushing a tag, such as `v0.1.0`. GitHub Actions builds it for amd64 and arm64.
3. Copy the contents of `deploy/umbrel` to the root of its own repository and add that URL as a Community App Store.

The image must be public on GitHub Packages so Umbrel can download it. It holds only the program, never your data.

## Phase 0 is done when

- [ ] `gradlew test` passes
- [ ] The app creates an account, logs out and logs back in on the computer
- [ ] The app installs on Umbrel and opens on a phone through Tailscale
- [ ] The account survives an app update
- [ ] `/api/status` answers without asking for the Umbrel password
