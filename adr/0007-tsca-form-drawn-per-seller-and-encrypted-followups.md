# 7. TSCA form is drawn per seller; customs follow-ups keep personal data encrypted

Status: Accepted

## Context

AhrarWood fills a flattened copy of the carrier's TSCA certificate (`public/forms/tsca-template.pdf`)
that has its owner's certifier name, phone, e-mail and signature baked in. Its customs-reply follow-up
reads one Gmail inbox from env vars and keeps the receiver, ShipEntegra's reply and the AI summary as
plain fields on `customs_followups/{tracking}`.

SellerScope has many sellers: a template carrying one person's identity cannot be reused, there is no
shared inbox, and every other piece of user data is an encrypted blob (ADR-0005).

## Decision

- **TSCA:** `AdminTscaPdf.kt` draws the whole one-page form (the carrier's public wording, Negative
  Certification ticked) as a small hand-written PDF 1.4 with the three standard Helvetica fonts. The
  certifier block comes from the seller's `ShopSettings.tsca*` fields, asked for in the TSCA dialog the
  first time and saved; the signature line is the certifier's typed name. No template file is shipped.
- **Follow-ups:** `users/{uid}/customs_followups/{tracking}` keeps only scheduling fields in plain text
  (`tracking`, `sentAt`, `status`, `nextCheckAt`, `checks`, `lastError`, `autoAckSeen`, `replyAt`) because
  the server queries `status`. The receiver goes into `enc` (written by the browser) and everything about
  the reply into `replyEnc` (written by `JobCustomsReplies.kt` with `UserBlobCrypto`), both under the
  user's key. The receiver's name is never sent to OpenAI.
- Replies are read from the seller's own Gmail (`UserIntegrations.gmail`, app password, encrypted with
  `CredentialCipher`). `OPENAI_API_KEY` is optional: without it a reply is stored unsummarised.

## Consequences

- The TSCA output looks plainer than the carrier's scanned sample, but it carries the same fields and
  wording, and each seller signs as themselves.
- Changing the form wording means editing `formOps()` in `AdminTscaPdf.kt`, not a template.
- A follow-up's reply can't be read in the Firebase console; that is the point.
