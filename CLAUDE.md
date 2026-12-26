# CLAUDE.md

Guidance for Claude Code when working in this repository.

## What this is

SellerScope (`sellerscopeai.app`) — a multi-tenant order-management dashboard for small marketplace
sellers, built with [Kobweb](https://github.com/varabyte/kobweb) (Kotlin Multiplatform, Compose
HTML). Public marketing pages (`/`, `/about`), Firebase Auth sign-up/login (`/signup`, `/login`)
and the seller panel (`/admin`). One Gradle module: `:site`, package root `com.orderpanel`.

**Direction (ADR-0005):** the panel is being brought up to feature parity with the AhrarWood
`/panel` (sister repo `passmanagerapp/AhrarWood`), **without the Etsy API** — ShipEntegra is the
only integration. Work is phased; see "Port status" below.

## Commands

```bash
./gradlew :site:compileKotlinJs     # type-check the frontend after any jsMain change
./gradlew :site:compileKotlinJvm    # type-check the server after any jvmMain change
./gradlew :site:jvmJar              # build the API jar (site/build/libs/orderpanel.jar)
```

- No test suite exists. Don't invent one.
- Java 17 toolchain in Docker (21 works locally).
- In cloud sessions Maven Central sometimes answers 429 or a false 404 — rerun with `--max-workers=1`,
  or route through Google's Central mirror with a throwaway init script (`beforeSettings` adding
  `https://maven-central.storage-download.googleapis.com/maven2/` to both repository lists), never a
  committed repository change.
- The Kotlin/JS compile needs a big thread stack (`-Xss16m` in `gradle.properties`); without it a
  `--rerun-tasks` export can die with `StackOverflowError`.

## Deploy — read before touching `jsMain`

- Production runs on **Railway** from `Dockerfile` (`railway.toml`, health check `/api/ping`).
  The Docker build compiles **only the JVM side**; the frontend it serves is the **git-committed**
  export in `site/.kobweb/site/` (FULLSTACK layout: `pages/`, `system/`, `resources/`).
- A `jvmMain` change ships on push. **A `jsMain` change ships only after re-exporting and
  committing `site/.kobweb/site/`** — use the `deploy-frontend` skill
  (`.claude/skills/deploy-frontend/SKILL.md`). Never the bare `kobweb export` CLI (ADR-0004).
- Cutover steps (env vars, Firebase authorized domains, DNS) are in [SETUP-RAILWAY.md](SETUP-RAILWAY.md);
  `scripts/verify-deploy.sh <base-url>` checks a deployment (`/api/ping` also reports `configured`).
- `docs/` and `site/docs/` are the old GitHub Pages (STATIC) mirror. They stay until the
  `sellerscopeai.app` DNS points to Railway, then get deleted. Don't update them.
- Railway env vars (set in the Railway dashboard, never committed), read only in `api/ServerEnv.kt`:
  `FIREBASE_SERVICE_ACCOUNT` and `CREDENTIALS_KEY` (required since phase 1; a missing one is logged at
  startup and the route answers 503 naming it), `CRON_SECRET` (only for `/api/cron-run`; the in-process
  scheduler doesn't need it), optional `OPENAI_API_KEY` (customs-reply summaries).
  **Never change `CREDENTIALS_KEY`** once users have connected — their stored secrets become unreadable.

## Architecture

### Source sets (`site/src/`)

- `jsMain` — the whole UI. `@Page` composables in `pages/` become routes (`Admin.kt` → `/admin`).
  `AppEntry.kt` (`@App`) initialises Firebase and global CSS.
- `jvmMain/.../api/` — Kobweb `@Api` endpoints, one `suspend fun` per file; the kebab-case function
  name is the route under `/api/` (`fun ping` → `/api/ping`). `kobweb-api` is `compileOnly`, so no
  JSON library or Firebase SDK on the JVM side: use `MiniJson` / the regex readers in `HttpCommon.kt`
  and the Firestore REST helpers in `FirestoreRest.kt`.

### Server auth & tenancy (ADR-0005)

- **`/api/` is default-deny** (`api/ApiGuard.kt`, `@ApiInterceptor`). Every route not listed in its
  `OPEN_ROUTES` / `CRON_KEY_ROUTES` needs `Authorization: Bearer <Firebase ID token>`, verified locally
  against Google's signing keys (`api/FirebaseIdToken.kt`). A handler gets the caller with
  `ctx.requireUser()` and builds every Firestore path with `userPath(uid, …)` — never by hand.
- The browser calls the server only through `api/ServerApi.kt` → `serverCall(path, method, json)`,
  which attaches the token.
- Per-user third-party secrets live in `users/{uid}/private/integrations` (`api/UserIntegrations.kt`),
  encrypted with `CredentialCipher` (env `CREDENTIALS_KEY`, uid bound as AAD) and closed to clients by
  `firestore.rules`. `users/{uid}.hasShipEntegra` is the crons' work list.
- `ShipEntegraAuth.token(uid)` caches one ShipEntegra token per user for 20 min; on an upstream 401
  call `invalidate(uid)` and retry once. A handler for a user with no ShipEntegra connected throws
  `IntegrationMissingException` → 409 `integration_missing`.
- Server writes of user data use `fsWriteBlob` / `fsReadBlob` (`UserBlobCrypto`, the byte-compatible
  JVM twin of `crypto/Crypto.kt` — verified both ways against WebCrypto). Server-owned status docs
  (`app_config/automation_status`, sync cursors) are plain fields.

### Automation (phase 2)

- Jobs (`api/Jobs.kt`): `sync` (`JobOrderSync.kt`, ShipEntegra feed → `admin_orders` / `replacements`),
  `ship-sync` (`JobShippingSync.kt`, Shipped → Delivered), `price` (`JobPriceUpdate.kt`, billed shipping +
  customs onto accepted parcels, then `ShippingCostReport.kt`). Each runs per user under a per-user lock
  and stamps `app_config/automation_status` (`lastSyncAt`, `lastShipSyncAt`, `lastPriceAt` + `…Summary`;
  a summary containing "hata" is a failure).
- `api/CronScheduler.kt` (in-process, PROD only) runs them for every user with ShipEntegra connected:
  sync 08/12/18, ship-sync 16/22, price Mon–Sat 19:00 (TR). The panel's automation board must show the
  same schedule. `POST /api/cron-run?job=…&key=<CRON_SECRET>` runs one job for everyone;
  `POST /api/automation-run-now?job=…` runs it for the caller (once per 5 min per job).
- Pricing does **not** read e-mail (AhrarWood did): a parcel is accepted once ShipEntegra's
  `?filter=price` returns a price > 0.
- The sync never duplicates a seller's CSV / hand-entered orders: an open one with the same receiver is
  adopted, a closed one in the same month suppresses the insert. A user's first sync imports this and
  last month only.
- Local end-to-end runs: `FIRESTORE_EMULATOR_HOST=host:port` and `SHIPENTEGRA_API_BASE=http://…` point
  the server at stand-ins (the server logs a WARNING when either is set). Never set them on Railway.

### Orders tab (phase 3) — `pages/admin/`

Top to bottom: `AdminAutomationBoard.kt` (server schedule + last runs + per-user "run now"; twin of
`CronScheduler.kt` — keep in sync), `AdminOrdersToday.kt` (customs risk, labels due via the batch-day
rule, open shipping reports), then the ledger `AdminOrdersLedger.kt` (month stepper, one-line P&L with the editable
ads cell, stage pills, day-grouped table, print tools) with `AdminOrderDrawer.kt` beside it and
`AdminOrderEditDialog.kt` for changes. `AdminLabelDialog.kt` buys labels (quotes every service, cheapest
pre-selected incl. EU FedEx surcharges, never resends), `AdminShippingCalculatorDialog.kt`,
`AdminRemoteArea.kt`, `AdminPrintExport.kt` (A4 slips + Code 128 barcodes). Shared bits:
`AdminOrdersUi.kt` (palette `P`, stages, date helpers), `AdminOrderActions.kt` (price / tracking refresh,
`ShopSettings` load/save), data layer `AdminData.kt`. GTIP, label content, IOSS numbers and per-SKU
kg/desi are the seller's `ShopSettings`, never constants. `pages/Admin.kt` still hosts the page shell,
CSV import, new-order form, charts and the other tabs.

### Returns, expenses, damage, customs (phase 4) — `pages/admin/`

- **Returns & Exchanges tab** (`AdminReturnsTab.kt`, drawer `AdminReturnsDrawer.kt`, start dialog
  `AdminReturnsStart.kt`): refunds are `losses` with reason "Refund" (old Loss-tab entries saved as "İade"
  count too), replacements are `replacements/{seOrderId}` (encrypted, `AdminReturnsData.kt`). Deleting a
  replacement writes a `replacements_dismissed/{id}` tombstone that `JobOrderSync.kt` honours.
  A replacement for an order with a ShipEntegra id opens `AdminManualShipmentDialog.kt`: address read live
  (`/api/ship-entegra-order-detail`), `POST /orders` sent **once** (never retried), then the label in the
  same dialog. The AhrarWood-only bits it expected live in `AdminLabelCompat.kt` (GTIP / content / IOSS
  from ShopSettings, no EU PID table yet — PIDs are typed, no per-option kg/desi).
- **Expenses** (`AdminExpensesTabs.kt`, `monthly_expenses`): typed in TRY, stored in USD at
  `ShopSettings.usdTryRate`, set on the tab itself; no rate = no save.
- **Damage claims** (same file, `damaged_comps`) + **packaging photos** (`AdminPackagingPhotos.kt`,
  Storage `users/{uid}/packaging_photos/…`, rules in `storage.rules`). "New case" can drop a claim draft
  with photos into the seller's own Gmail (`/api/damage-claim-draft`, IMAP APPEND, 409 without Gmail).
- **Customs risk** (`AdminCustomsRiskPanel.kt`, a Today card): shipped ≥ 5 days (Sundays excluded) in the
  last 45 days and not delivered. "Mail" opens a Gmail compose tab and starts a follow-up
  (`users/{uid}/customs_followups/{tracking}`); `JobCustomsReplies.kt`, polled by the scheduler every
  10 min for Gmail users, finds ShipEntegra's reply and stores it encrypted (ADR-0007).
  "TSCA" (`AdminTscaDialog.kt` → `AdminTscaPdf.kt`) draws the form with the seller's own certifier
  details (`ShopSettings.tsca*`), prefilling FedEx's waybill from `lastMileTrackingNumber`, which
  `JobShippingSync.kt` stores.
- Gmail is connected per user on App Info (`GmailConnectionCard`, same card component as ShipEntegra).

### Analytics & settings (phase 5) — `pages/admin/`

- **Analytics summary** (`AdminAnalyticsSummary.kt` + `AdminAnalyticsShipping.kt`) closes the Orders tab, one
  month/year switch: where the earnings went (base = net + shipping + customs + product = `profit`, never
  `customValue`), the SKU table, countries, shipping times. It replaced Admin.kt's old distribution charts.
- **Analytics tab** (`AdminAnalyticsTab.kt`): the year's cost breakdown (`AdminAnalyticsCost.kt`), orders per month
  (`AdminMonthlyBarChart.kt`), then colour + destination-country analytics from **one** scan of the seller's whole
  ShipEntegra feed (`/api/order-history-analytics`, at most every 10 min per user server-side; the tab allows a
  refresh a week after the last one). The browser stores the result encrypted in `app_config/history_analytics`.
  A colour option is one whose name says colour / color / renk (engraving excluded).
- **Shop settings card** on App Info (`AdminShopSettingsCard.kt`): fee rates, first US tariff estimate, EUR/TRY rates,
  label content / GTIP / IOSS numbers, per-SKU kg/desi, TSCA certifier — every `ShopSettings` field in one place.
  Fee changes reach newly imported orders only (the sync reads them).

### Data — Firestore (project `sellerscopeai`)

- Every user's data lives under `users/{uid}/…` (`admin_orders`, `app_config/skus`,
  `monthly_snapshots`, `losses`, …). Rules in `firestore.rules`: only the signed-in owner;
  `users/{uid}/private/**` is server-only (encrypted third-party credentials).
- Documents are `EncryptedPayload(enc)` blobs: AES-GCM with a key derived from the uid
  (`crypto/Crypto.kt`). Legacy plaintext docs are migrated on read. Data classes must keep default
  values for every field and be decoded with `ignoreUnknownKeys` so old blobs still open.
- Firebase web config (`firebase/FirebaseConfig.kt`) is public by design and committed.
- Order dates: ISO `yyyy-MM-dd[ HH:mm:ss]` is canonical, legacy `MM/DD/YY` is still read — always go
  through the date helpers (ADR-0006).

### ShipEntegra

`publicapi.shipentegra.com/v1`. Reference + hard-won quirks: [SHIPENTEGRA-API.md](SHIPENTEGRA-API.md).
Always read `creationDate` through `correctSeCreationDate()` (ADR-0003). Server HTTP clients use
HTTP/1.1 + explicit connect/request timeouts + one retry (never retry `POST /orders`).

## Conventions

- Work on the branch the session was given; don't push elsewhere without being asked.
- User-facing text goes through `public/resources/strings_{en,tr}.xml` — no bare string literals in the
  DOM. New (ported) admin text uses `tr("admin_…")` from `strings/StringsProvider.kt`, with keys named
  as in AhrarWood; the older `AboutStrings` fields stay for the existing pages.
- Data classes stored in Firestore live in `pages/admin/AdminModel.kt`; see its header for the
  compatibility rules (defaults on every field, append-only, never rename — the server writes them).
- Source files are capped at **1500 lines** (ADR-0002). `pages/Admin.kt` is the known exception
  and is being split into `pages/admin/*` during the port.
- Decisions live in [`adr/`](adr/README.md); add one when you make a non-obvious call.

## Port status (AhrarWood → SellerScope, ShipEntegra only)

- [x] Phase 0 — Kobweb server enabled, Railway Dockerfile, FULLSTACK RELEASE export, Firestore
      rules, docs/ADRs.
- [x] Phase 1 — Firebase-ID-token API guard, per-user encrypted ShipEntegra credentials
      (`/api/integrations-status|save|delete` + the settings card), JVM twin of `Crypto.kt`,
      Firestore REST helpers, extended order model.
- [x] Phase 2 — ShipEntegra proxies (orders, detail, create order, label, price, tracking,
      calculate) and multi-tenant jobs + scheduler (sync, shipping sync, price update, shipping report).
      Customs-reply follow-up (Gmail + OpenAI) moved to phase 4 with the customs-risk panel it serves.
- [x] Phase 3 — data layer split out of `Admin.kt`; Orders tab (automation board, Today, ledger, drawer,
      edit dialog, label dialog, shipping calculator, remote-area warning, print slips + barcodes);
      signed-out `/admin` redirects to `/login`. Left out: AhrarWood's AI orders assistant and decorative
      analog clock.
- [x] Phase 4 — Returns & exchanges tab + manual replacement shipment, expenses, damage claims (Gmail
      draft, packaging photos), customs risk + TSCA (per-seller form) + customs-reply follow-up (per-user
      Gmail, optional `OPENAI_API_KEY`). Left out: AhrarWood's EU PID CSV table, per-option kg/desi rules.
- [x] Phase 5 — Analytics summary + tab (cost breakdown, colour, country from one ShipEntegra history scan),
      shop settings card, i18n audit. Left out: AhrarWood's Etsy SKU performance / review analysis.
- [ ] Phase 6 — Railway env + DNS cutover, delete `docs/`.

Out of scope: anything using the Etsy API, AI listing/review tools, AhrarWood's book covers,
nameplates, custom designs, software costs, Q4 goal bar.
