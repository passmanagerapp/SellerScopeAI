# Railway cutover runbook (phase 6)

Moves `sellerscopeai.app` from the old GitHub Pages mirror (`docs/`, static, no server) to the Railway
server (frontend + `/api` + crons). Do the steps in order; nothing user-visible changes until step 6.

## 1. Secrets (once)

| Env var | Required | Value |
|---|---|---|
| `FIREBASE_SERVICE_ACCOUNT` | yes | Firebase console → Project settings → Service accounts → *Generate new private key*. Paste the whole JSON (raw or base64). |
| `CREDENTIALS_KEY` | yes | `openssl rand -base64 32`. Keep a copy in your password manager. **Never change it** once a user has connected ShipEntegra / Gmail — their stored secrets become unreadable. |
| `CRON_SECRET` | no | Any long random string. Only for `POST /api/cron-run?job=…&key=…`; the in-process scheduler doesn't need it. |
| `OPENAI_API_KEY` | no | Turns on the customs-reply summaries. Without it replies are stored unsummarised. |

Never set `FIRESTORE_EMULATOR_HOST` or `SHIPENTEGRA_API_BASE` on Railway (local test stand-ins).

## 2. Firebase

```bash
firebase deploy --only firestore:rules,storage
```

Firebase console → Authentication → Settings → **Authorized domains**: add the Railway domain
(`<service>.up.railway.app`) and keep `sellerscopeai.app`. Without it sign-in fails on that host.

## 3. Railway service

1. Merge the port branch into `master` (Railway deploys `master`).
2. Railway → New project → Deploy from GitHub repo → `SellerScopeAI`, branch `master`.
   `railway.toml` already selects the Dockerfile and the `/api/ping` health check.
3. Service → Variables: add the env vars from step 1.
4. Service → Settings → Networking → *Generate domain* (the `*.up.railway.app` address).

The startup log prints `[ServerEnv] MISSING env vars: …` if a required one is absent, and
`[CronScheduler] … started` once the crons run.

## 4. Verify on the Railway domain

```bash
scripts/verify-deploy.sh https://<service>.up.railway.app
```

All lines must say `ok`. Then sign in on that domain, open `/admin`, connect ShipEntegra on
App Info and press "run now" on the automation board.

## 5. DNS

1. Railway → Settings → Networking → *Custom domain* → `sellerscopeai.app` (and `www.` if used).
   Railway shows the records to create.
2. At the DNS provider: delete GitHub Pages' records for the apex (A `185.199.108.153`–`185.199.111.153`,
   AAAA `2606:50c0:8000::153`–`8003::153`, a `www` CNAME to `*.github.io`), then add Railway's
   records (apex as CNAME-flattening / ALIAS / ANAME, plus the TXT verification if shown).
3. Wait until Railway marks the domain verified and the certificate is issued.

## 6. Verify on the real domain, then retire GitHub Pages

```bash
scripts/verify-deploy.sh https://sellerscopeai.app
```

Then GitHub → repo Settings → Pages → *Unpublish* / source *None*, and delete `docs/` and
`site/docs/` from the repo (they are the old static mirror; CLAUDE.md "Deploy").

## Rollback

Until step 6's deletion, pointing the DNS records back to GitHub Pages restores the old static site.
