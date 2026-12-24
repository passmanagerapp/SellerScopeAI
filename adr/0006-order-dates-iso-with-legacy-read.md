# 0006 — Order dates are stored as ISO; the legacy MM/DD/YY is still read

- **Status:** Accepted
- **Date:** 2026-12-24

## Context

SellerScope's panel stored every order date as `MM/DD/YY` (CSV import, hand entry, `normalizeCsvDate`),
and its month filter (`orderMonthKey`) recognised nothing else. The ShipEntegra sync ported from
AhrarWood (phase 2) writes ShipEntegra's corrected `creationDate` — `yyyy-MM-dd HH:mm:ss`, ADR-0003 —
and the AhrarWood panel features being ported (label batch days, "Today" cards, shipping times) depend
on the time of day, which `MM/DD/YY` throws away. Synced orders would have vanished from every month
view.

## Decision

- The canonical stored shape of `orderDate` is ISO: `yyyy-MM-dd HH:mm:ss` when the time is known,
  `yyyy-MM-dd` otherwise. `shippingDate` / `deliveryDate` written by the server are `yyyy-MM-dd`.
- Every reader accepts both shapes: the panel's `orderMonthKey`, `orderDateSortKey` and `parseDateMs`
  normalise first; the server's `monthKeyOf()` / `isoDay()` do the same.
- Existing `MM/DD/YY` documents are left as they are for now; phase 3 (when the orders UI is replaced)
  writes ISO for new hand-entered orders and migrates old ones on save.

## Consequences

- Until phase 3, the old orders table shows two date formats side by side. Accepted, short-lived.
- New code must never compare raw date strings across the two shapes — go through the helpers.
