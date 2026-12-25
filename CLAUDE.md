# Oribu — CLAUDE.md

Native Android app (Kotlin + Jetpack Compose) for personal tracking of games, manga, webtoons, series, movies and books. No server of its own, no account. All data stays locally on the device.

> The project is called **Oribu** everywhere. Its earlier name must not appear in code, docs, commits or release notes — replace any leftover you find.

## Stack

Kotlin, Jetpack Compose, Room (KSP codegen), Gradle Kotlin DSL with plugins via `libs.versions.toml`, Compose Navigation, Gson, WorkManager. HTTP: OkHttp (`libs.okhttp`, `libs.okhttp.logging`), every `*Service.kt` uses `ApiHttp.client`, which paces the requests per server (add the limit of a new API there) and turns error answers into `ApiException` (`ApiHttp.text`); no Retrofit or Ktor.

## Code layout

Packages live under `app/src/main/kotlin/app/oribu/`: `data/` (Room `db/` with `dao/` and `entity/`, `repository/`, `backup/`), `model/`, `service/` (one `*Service.kt` per API; `*SearchService.kt` orchestrate the fallbacks; `sync/`), `worker/`, `util/` and `ui/` (`theme/`, `navigation/`, `components/`, `screens/<hobby>/`). Static datasets live in `app/src/main/assets/`.

`PsnService.kt` is unfinished/unwired: it needs a real account session token and nothing calls `ApiServices.setPsnToken()`. Intentionally NOT finished (account-login integrations are out of scope — see the website's privacy page).

## Database (Room)

Current schema and migration history: `AppDatabase.kt`. Entities live in `data/db/entity/`, DAOs in `data/db/dao/`; access items through `MediaRepository` and the details cache through `MediaCacheRepository`.

### Tracking sync (`service/sync/`)

`TrackingIntegration` lists the account integrations (Steam, RetroAchievements, AniList), which
library items each one covers and its hobby section in Settings → Tracking. Each has an "update
automatically" switch (`TrackingPreferences`, on by default): with it off, the daily refresh
skips that integration and `MediaCacheService` keeps what it synced last. "Sync now"
(`SyncService`) takes a pre-sync backup, then refreshes the covered items with the integration
forced on. **All merges go through `SyncMerge`**: the local library is the source of truth —
progress and status only move forward, user ratings and dates are never replaced. New
integrations (imports included) must use it too.

### Imports (`service/importer/`)

`ImportService` previews a file (MyAnimeList, IMDb, Goodreads, StoryGraph) or the Steam library and
then applies the plan. Entries are matched by id only (MAL, IMDb, ISBN, Steam app id), never by
title; what can't be matched for certain goes to `ImportPlan.pending`. Merges follow `SyncMerge`,
and `CacheUpdateWorker.runNow` fetches the details afterwards. No screen uses it yet.

### Local backups (`data/backup/`)

Modelled on Rokku's backups. `BackupService` writes JSON files into the folder chosen in
onboarding / Settings → Data (`StoragePreferences`), via `DocumentsContract` — no DocumentFile
dependency. What goes in is a `BackupOptions` checklist shown on manual backups (library items,
watched episodes, previous reviews, book quotes, playthroughs, movie lists, app settings, and
opt-in sensitive data = `api_key_prefs`); automatic and pre-sync backups use the defaults
(everything but sensitive data). Library tables are read/written row by row through SQLite rather
than the DAOs, so older-schema backups restore (missing columns take their defaults) and
newer-schema ones are refused (`BackupCodec`). Settings are whole DataStore files (base64) plus the
AppCompat language tag; restoring them requires `BackupService.restartApp`, since DataStore keeps
loaded stores in memory. Onboarding, backup-folder and update-check stores are never restored.
Restore replaces only the tables present in the file; caches are never backed up — "Update all"
rebuilds them. Frequency: manual only, daily, every 2 days or weekly (Rokku's list without its
6h/12h options), keeping 1–5 automatic files (`BackupPreferences`).

**When adding a table that holds user data, map it in `BackupService.tablesFor` (and a `BackupOptions` entry if it's
optional); when adding a DataStore, decide whether it belongs in `SETTINGS_STORES`, `SENSITIVE_STORES` or neither.**

### ⚠️ Cardinal rule: existing migrations are IMMUTABLE

**Never edit an already-existing migration — only add a new one.** Each
`Migration` is a historical fact: on upgrade, Room only runs the migrations
between the installed `version` and the new one — it never re-applies the old
ones. Editing an already-published migration only changes the result for a
fresh install, and diverges from anyone who already has the app with that
schema applied. Any schema change is always a **new** `Migration`, never an
edit to an existing one.

Room exports every schema version to `app/schemas/`: commit the new JSON with
the migration. CI fails a push to `master` (before the nightly is built) or a PR
that changes or removes an existing schema JSON.

### After any change to entities/DAOs

Increment `AppDatabase.VERSION` and add a new `Migration` in the companion object following the existing pattern (`MIGRATION_N_N+1`), registering it when `Room.databaseBuilder` is created. Also add the statements that undo it to `SchemaDowngrades.scripts`: they are stored in the database so an older app can open it, and once released they are immutable too. Test upgrade and downgrade on an emulator with data in every changed table. There's no manual build_runner/codegen — Room uses KSP automatically during the Gradle build.

## Main models

Models live in `model/`. `MediaType.dbValue` keeps the original Portuguese names (`jogo`, `manga`, `webtoon`, `serie`, `filme`, `livro`) for compatibility with the schema migrated from Flutter/Drift; `ANIME` is `anime`.

**Anime vs. animation (same split as Tonkatsu Box):** `ANIME` is its own type backed by AniList (Kitsu
fallback), tracked by episode on the manga screens (`ProgressVocabulary`) and synced with the user's
AniList anime list. Western animation stays `MOVIE`/`SERIES` from TMDB with `isAnimation = true`,
filterable in its tab and counted apart in stats.

**Series tab scope** (`SeriesScopePreferences`): series only, anime only or both. Asked on the tab's
first access (no default), changeable in Settings → General. Each item keeps its own type, so
tracking always follows the item, not the tab.

The statuses each type/platform offers come from the `for*()` lists in the `MediaStatus` companion object.

`MediaItem` is a Kotlin data class — use `.copy()` for immutable updates. The `idExterno` and `fonteApi` fields identify the origin in the API.

## Cache and data refresh

### Mandatory pattern on every detail screen

Load the cache from the database immediately (sync/local) and trigger a background check via `MediaCacheService` (`doubleCheck()`), without blocking the UI.

### When adding an item to the library
Call `MediaCacheService` to populate the cache immediately after saving the item to the database (`MediaRepository`), using the id generated by Room.

### Daily routine (WorkManager)
`CacheUpdateWorker` runs periodically and triggers the refresh of every item via `MediaCacheService`:
1. Picks the items with `idExterno` that are due, oldest check first (finished ones weekly, the others daily)
2. Fetches the matching API by type
3. Compares against the current cache (hash/JSON comparison)
4. Only persists if something changed
5. Checks for status changes in series (see "Series-specific logic")

**Background code changes an item with `MediaRepository.modify`, never `update`:** the copy read before
the network call may miss what the user edited meanwhile. `update` is for the user's own edits and
records them as activity: `lastActivityDate`, used by the home screen, and a row in
`historico_atividade`, which no screen reads yet. Background code sets `lastActivityDate` itself when
the change came from the user (AniList progress).

**When changing any detail screen:** verify that the JSON generated in `MediaCacheService` reflects the newly displayed fields.

### Manga progress sync via AniList
If `anilist_username` is set in `secrets.json`, every cache update for a manga/webtoon added via AniList (`apiSource == "anilist"`) queries the user's public AniList list (`AniListService.getUserProgress`) and only advances `currentProgress` when the remote value is greater than the local one — it never regresses a more recent manual edit. No OAuth required (same static-credential logic already used by Steam/PSN); only works if the user's AniList profile isn't private.

## APIs per media type

| Type | Main service | Fallback |
|---|---|---|
| Movies | TMDB (`TmdbService`) | — |
| Series | TMDB (`TmdbService`) | — |
| Games | IGDB (`IgdbService`, requires a Twitch token); ITAD (`ItadService`) for prices; SteamGridDB (`SteamGridDbService`) for a cover when none is found; Steam / RetroAchievements (`RetroAchievementsService`, retro consoles only) for achievements | Local dataset (`GameDatasetImporter`); for its games missing from IGDB, the Steam store (`SteamStoreService`, no key), Wikipedia for the synopsis (`WikipediaService`, always shown with its credit and link) or the dataset's own facts, never a lookup by name |
| Anime | AniList (`AniListService.searchAnime`/`getAnimeDetailsById`) | Kitsu (`KitsuService`) via `AnimeSearchService` |
| Manga/Webtoons | AniList (`AniListService`, GraphQL) | MangaDex (`MangaDexService`) — only triggered when AniList returns no results (see `MangaSearchService.kt`); also provides the latest chapter count for ongoing series via the `/aggregate` endpoint. Then MangaBaka (`MangaBakaService`) when MangaDex also finds nothing |
| Books | Google Books (`GoogleBooksService`) | Open Library (`OpenLibraryService`), then Hardcover (`HardcoverService`, only when a token is configured) |

### Credits (required attribution)

Settings → About → Credits and licenses (`CreditsScreen`, route `about/credits`) lists every data
provider with its logo, the hobbies it covers and an attribution line, in Tonkatsu Box's format.
TMDB's line is the exact notice its API terms require ("This product uses the TMDB API but is not
endorsed or certified by TMDB.") and stays in English in every language. **When adding a data
source, add it to `providers` in `CreditsScreen.kt`** (and a `ServiceLogo` if it has a logo).

Availability flags (`tmdbConfigurado`, `igdbConfigurado`, `steamConfigurado`, `itadConfigurado`…) live in `Secrets` (`app/src/main/kotlin/app/oribu/service/Secrets.kt`), loaded once (singleton) from `secrets.json`; check them before using a service and show an error when missing.

### Built-in keys vs. user keys

Same model as Tonkatsu Box: CI (`build_push.yml`, step "Write built-in API keys") writes
`secrets.json` from GitHub Actions secrets before every build, so search and metadata work out of
the box in nightly/beta/stable APKs. A key the user types in Settings → Integrations
(`ApiKeyPreferences`) always overrides the bundled one (`Secrets.merge`).

- **Bundled search/metadata keys** (Actions secrets `TMDB_BEARER_TOKEN`, `IGDB_CLIENT_ID`,
  `IGDB_CLIENT_SECRET`, `GOOGLE_BOOKS_API_KEY`, `ITAD_API_KEY`, `STEAMGRIDDB_API_KEY`). In
  Settings → Integrations the bundled key is never shown: the field stays empty with a
  "built-in key" placeholder, the test button still works, and a reset button appears once the
  user replaces it with their own key.
- **Where a credential lives:** if any search uses it, it lives in Settings → Integrations
  (`ServiceCredentialsList`), even when an account feature reuses it later (Hardcover's token);
  otherwise it lives in Settings → Tracking (`TrackingAccountsList`), grouped by hobby. Never ask
  for the same credential in both places.
- **Never bundled** — account integrations always use the user's own credentials, same as
  Tonkatsu Box: Steam (`steam_api_key` + `steam_id`), RetroAchievements
  (`retroachievements_username` + `retroachievements_api_key`), Hardcover
  (`hardcover_api_token`) and `anilist_username`. `Secrets.merge` still reads them from a local
  `secrets.json` for dev builds, but CI never writes them.

Bundled keys ship inside a public APK and can be extracted — register them on a dedicated project
account (not a personal one) so they can be rotated without touching anyone's own keys.

### secrets.json (`app/src/main/assets/secrets.json`, never commit)
Keys are the ones parsed in `Secrets.kt` (`tmdb_bearer_token`, `igdb_client_id`/`igdb_client_secret`, `google_books_api_key`, `anilist_client_id`, `anilist_username`, `steam_api_key`, `steam_id`, `itad_api_key`, `steamgriddb_api_key`, `retroachievements_username`/`retroachievements_api_key`, `hardcover_api_token`).

## Routes and colors

Routes are defined in `Routes.kt` and wired in `MainNavGraph.kt`. Passing an object between screens: follow the existing NavGraph pattern (savedStateHandle / route arguments), check `MainNavGraph.kt` for the mechanism in use before adding new routes with complex parameters.

Colors per media type and platform, and the app themes (`appThemes`), live in `ui/theme/Color.kt`.

## Settings design system

`docs/design-system-settings.md` fixes the spacing/typography conventions every Settings screen
follows (screen shell, section headers, switch/click rows), with the reusable Compose building
blocks in `ui/screens/settings/SettingsComponents.kt`. Use those components instead of ad hoc
`Scaffold`/`ListItem`/`Switch` when touching any Settings screen. Currently scoped to Settings
only — other parts of the app aren't covered by this doc.

## Localization

English is the project's primary language, to match the rest of the ecosystem (repo names,
commits, PR descriptions, CHANGELOG, code comments, docs). Portuguese is a translation, not the
source of truth.

- **In-app language/date format**: `app/oribu/ui/locale/AppLocale.kt` (`AppLocaleController`)
  exposes `languageMode` (System/English/Português, applied via
  `AppCompatDelegate.setApplicationLocales` — persisted automatically by AppCompat, see the
  `AppLocalesMetadataHolderService` entry in `AndroidManifest.xml`) and `dateFormatMode`
  (System/Day-Month-Year/Month-Day-Year/ISO, persisted via `LocalePreferences` DataStore and
  applied through the `formatDate()` helper in the same file). Configurable from Settings >
  General > Locale (`SettingsGeneralScreen.kt`).
- **Status of the conversion (in progress)**: Settings and many other screens use string
  resources; some Composables still hardcode Portuguese. Check the screen before assuming
  either; when touching one, convert its hardcoded strings to English (extracting to `res/values/strings.xml` as the default,
  `res/values-pt-rBR/strings.xml` for the Portuguese translation) rather than adding more
  hardcoded Portuguese text.

## Code conventions

### Comments

Follow the global comment rules. A good example of a "why" comment in this
repo: the `commitCount` comment in `app/build.gradle.kts` (explaining the
fallback outside a git repo).

### Lists and grids
`LazyVerticalGrid` with 3 columns and a portrait cover ratio (~0.56), unless the current Compose implementation already diverges — check the list `*Screen.kt` files before assuming.

### Grid cards
Portrait cover + title below. No status, rating or any other info on the card. Status and details live on the detail screen.

### Persistence on detail screens
Always persist via `MediaRepository`/`MediaCacheRepository` (never just local in-memory state). `MediaRepository.delete` also removes everything attached to the item: a new table with a `media_item_id` must be added to `MediaItemDao.deleteAttached`.

### Duplicate detection in search
Search must identify items whose `idExterno` already exists in the library (`existingIds`) and flag duplicates in the results UI.

## Series-specific logic

Series get automatic status transitions based on TMDB:

- **TMDB status `Ended`/`Canceled`** → `HISTORY`, but never while there is something left to watch:
  `WATCHING` moves only when every episode is marked, the waiting statuses unless marked episodes show
  some are left, `REWATCHING` never
- **TMDB status `Returning Series`** on a series in `HISTORY` → `WAITING_RELEASE`

The check runs on every cache refresh (`MediaCacheService.checkSeriesStatus`): opening the detail
screen and `CacheUpdateWorker`'s daily routine.

## Quick test APK (for chat delivery — overrides the `test-apk` skill defaults)

When asked to build an APK just for the user to test (not a tagged release),
build the **`nightly`** build type and send the **`armeabi-v7a`** ABI split —
this is the combination that reliably fits the ~30 MB chat upload limit:

```bash
./gradlew assembleNightly
```

APK: `app/build/outputs/apk/nightly/app-armeabi-v7a-nightly.apk`.

Why this combination and not another build type/ABI:
- **`qa`** (`isDebuggable = true`) keeps unstripped native debug symbols, so
  every ABI split lands around 35-40 MB — too big to attach in chat.
- **`debug`** is even larger for the same reason, and unsigned with a
  throwaway per-machine keystore.
- **`nightly`** (`isDebuggable = false`, same as `release`) gets native libs
  stripped by AGP — same build type the CI nightly workflow (`build_push.yml`)
  produces.
- **`armeabi-v7a`** installs fine via ARM translation on arm64 devices too. The
  app bundles almost no native code, so the other ABI splits are about the same
  size.

If the resulting APK still doesn't fit in chat (e.g. after the app grows
further), report the size and ask before trying another build type or ABI.

## Definition of done

Before reporting a task as complete, follow this order:

1. **Lint** — `./gradlew lintKotlin` (the same check CI runs in
   `.github/workflows/lint.yml`).
2. **Tests** — `./gradlew test`.
3. **Schema migration, if the change touched an entity/DAO** — check the
   migration cardinal rule above (new `Migration`, never edit an existing
   one) and that the `@Database` `version` was incremented.
4. **Manual verification** — install (`./gradlew installDebug`) and exercise
   the changed flow on a device/emulator before reporting it done, especially
   for detail screens (the cache-first + `doubleCheck()` pattern described
   above).
5. **CHANGELOG**, if the change is user-visible — use the project's
   simplified format (`Additions`/`Changes`/`Fixes`/`Other`) in the
   `[Unreleased]` section of `CHANGELOG.md`.

If lint or tests fail, fix and repeat from step 1 — don't skip steps or
report the task done with a red gate.

## What NOT to do

- Don't commit `secrets.json` (`app/src/main/assets/secrets.json`)
- Don't fetch from an API directly in detail screens (Composables) — use `MediaCacheService`
- Don't change the serializers in `MediaCacheService` without reflecting the new fields on the screens
