package com.orderpanel.pages.admin

import kotlinx.serialization.Serializable

/*
 * Data stored under users/{uid}/… — each document is an EncryptedPayload whose plaintext is one of these
 * classes as JSON (crypto/Crypto.kt; the server's twin is jvmMain ServerCrypto.kt).
 *
 * Compatibility rules (old blobs must keep opening, and the server writes the same JSON by hand):
 *  - every field has a default, new fields are only ever appended;
 *  - decode with `ignoreUnknownKeys = true`;
 *  - never rename a field — the server cron (phase 2) writes these names verbatim.
 * Firestore/JS has no Long: numeric ids (ShipEntegra item ids) are Double.
 */

@Serializable
data class AdminOrder(
    val id: String             = "",
    val orderDate: String      = "",
    val orderQuantity: Int     = 1,
    val receiverName: String   = "",
    val trackingNumber: String = "",
    val shippingDate: String   = "",
    val country: String        = "Other",
    val customValue: Double    = 0.0,  // customs declaration value — never revenue
    val profit: Double         = 0.0,  // marketplace earnings (formula estimate from ShipEntegra totalPrice/tax)
    val shippingCost: Double   = 0.0,
    val tariffCost: Double     = 0.0,
    val productCost: Double    = 0.0,
    val netProfit: Double      = 0.0,
    val status: String         = "Processing", // Processing → Shipped → Delivered (never moves backwards)
    val sku: String            = "",
    val cargoCompany: String   = "",
    // ── Ported from AhrarWood (ShipEntegra sync; Etsy-only fields deliberately left out) ──
    val deliveryDate: String   = "",   // YYYY-MM-DD, stamped when status first becomes Delivered; blank for EPP
    val countryCode: String    = "",   // ISO 3166-1 alpha-2 from ShipEntegra (blank for CSV / manual orders)
    val isOffsideAd: Boolean   = false, // order came through the marketplace's off-site ads (thinner margin is expected)
    val isRefunded: Boolean    = false,
    val isEpp: Boolean         = false, // marketplace purchase protection paid the customer; forces status = Delivered
    val source: String         = "",   // "api" = ShipEntegra sync, "" / "manual" / "csv" = entered by the seller
    val seOrderId: String      = "",   // ShipEntegra order id — fallback tracking number
    val purchaseOption: String = "",   // ShipEntegra item "Purchase Options" selection (e.g. "Large 1") — drives kg/desi
    val items: List<AdminOrderItem> = emptyList(), // ShipEntegra line items, reused when creating a label
    val marketplaceOrderId: String = "", // ShipEntegra item.marketplaceOrderId (e.g. the Etsy receipt id) — display only
    val labelCarrier: String   = "",   // ShipEntegra special service the label was created with; blank = no label yet
    val shipToPhone: String    = "",
    val shipToEmail: String    = "",
    val kgDesi: Double         = 0.0,  // billed kg/desi from ShipEntegra priceInfo; 0 = not priced yet
    // ── Customs risk (phase 4) ──
    val lastMileCarrier: String = "",        // "UPS" / "FedEx" from ShipEntegra's tracking feed; blank = unknown
    val lastMileTrackingNumber: String = "", // that carrier's own waybill (the TSCA form wants FedEx's)
)

@Serializable
data class AdminOrderItem(
    val itemId: Double = 0.0,        // ShipEntegra item id (Long isn't safe through Firestore/JS)
    val declaredPrice: Double = 0.0,
    val declaredQuantity: Int = 1,
    val sku: String = "",
    val options: List<AdminOrderItemOption> = emptyList(),
    val imageUrl: String = "",
)

@Serializable
data class AdminOrderItemOption(
    val name: String = "",
    val value: String = "",
)

@Serializable
data class SkuConfig(
    val skus: Map<String, Double> = emptyMap(),
    val shopName: String    = "",
    val shopLogoUrl: String = "",
    val skuDeliveryDays: Map<String, Int> = emptyMap(),
    val monthlyAdSpend: Map<String, Double> = emptyMap()
)

@Serializable
data class MonthlySnapshot(
    val month: String = "",
    val orderCount: Int = 0,
    val totalShippingCost: Double = 0.0,
    val totalTariffCost: Double = 0.0,
    val totalAdExpense: Double = 0.0,
    val totalNetIncome: Double = 0.0,
    val crossFit: Double = 0.0,
    val totalProductCost: Double = 0.0,
    val countryBreakdown: Map<String, Int> = emptyMap(),
    val skuBreakdown: Map<String, Int> = emptyMap()
)

@Serializable
data class LossEntry(
    val id: String     = "",
    val date: String   = "",
    val reason: String = "",
    val name: String   = "",
    val sku: String    = "",
    val cost: Double   = 0.0,
    // ── Returns tab (phase 4) ──
    val month: String  = "",           // YYYY-MM — which month view a refund shows under ("" = from `date`)
    val isFreightReturn: Boolean = false, // freight billed back (parcel returned from customs / undelivered), not a product refund
)

@Serializable
data class EncryptedPayload(val enc: String = "")

/**
 * Per-user money settings (`app_config/settings`). The server reads these when it creates orders from
 * ShipEntegra: `profit` = marketplace earnings estimated from the order total with these fee rates
 * (defaults = Etsy US published rates, as AhrarWood used), and a first US tariff estimate that the
 * price update later replaces with the customs charges ShipEntegra actually billed.
 */
@Serializable
data class ShopSettings(
    val transactionFeePct: Double = 6.5,   // % of subtotal
    val paymentFeePct: Double = 6.5,       // % of order total
    val regulatoryFeePct: Double = 1.67,   // % of subtotal
    val usTariffPct: Double = 10.0,        // % of declared value, US orders, until real charges arrive
    val usdPerEur: Double = 0.0,           // 1 EUR = X USD — converts EUR customs charges; 0 = leave as-is
    // ── Create Label defaults (AhrarWood hard-coded these for its own products) ──
    val labelContent: String = "",         // customs content description, e.g. "wooden bookstand"
    val labelGtip: String = "",            // HS / GTIP tariff code sent on every label item
    val iossEu: String = "",               // IOSS number for EU destinations (e.g. the marketplace's)
    val iossUk: String = "",               // UK VAT number
    val iossSg: String = "",               // Singapore GST number
    val skuKgDesi: Map<String, Double> = emptyMap(), // billable kg/desi of one piece, per SKU
    val usdTryRate: Double = 0.0,          // 1 USD = X TRY — expenses entered in TRY are converted; 0 = none
    // ── TSCA certification (customs risk, phase 4): the seller signs their own form ──
    val tscaCompany: String = "",
    val tscaAddress: String = "",
    val tscaName: String = "",
    val tscaTitle: String = "",
    val tscaPhone: String = "",
    val tscaEmail: String = "",
)

/**
 * A free replacement shipment for a damaged / lost order (`replacements/{seOrderId}` or a hand-entered
 * id). Never changes the original order's netProfit. The ShipEntegra sync creates one for every shipment
 * in the "Manuel Orders" store and afterwards only refreshes `deliveryStatus`; the price update fills
 * `shippingCost` / `tariffCost`. Deleting one leaves a `replacements_dismissed/{id}` tombstone so the sync
 * doesn't bring it back.
 */
@Serializable
data class ReplacementEntry(
    val id: String = "",
    val month: String = "",            // YYYY-MM — which month view shows it
    val originalOrderId: String = "",
    val receiverName: String = "",
    val sku: String = "",
    val productCost: Double = 0.0,
    val shippingCost: Double = 0.0,
    val tariffCost: Double = 0.0,
    val trackingNumber: String = "",
    val seOrderId: String = "",
    val shippingDate: String = "",
    val deliveryStatus: String = "Processing", // Processing / Shipped / Delivered
    val source: String = "",           // "api" or "manual"
    val reason: String = "",           // why it was sent (typed when opened, editable in the drawer)
)

/**
 * One price-update run's "shipping report" (`shipping_reports/{runId}`): every newly priced shipment next
 * to the previous priced shipment of the same product to the same country. Raw values only — the panel
 * builds the verdicts. `dismissed` hides it for good.
 */
@Serializable
data class ShippingReport(
    val id: String = "",
    val createdAt: String = "",
    val dismissed: Boolean = false,
    val rows: List<ShippingReportRow> = emptyList(),
)

@Serializable
data class ShippingReportRow(
    val orderId: String = "",
    val receiver: String = "",
    val sku: String = "",
    val option: String = "",
    val qty: Int = 1,
    val country: String = "",
    val carrier: String = "",
    val shipDate: String = "",
    val price: Double = 0.0,
    val kgDesi: Double = 0.0,
    val prevOrderId: String = "",      // blank = no earlier comparable shipment
    val prevReceiver: String = "",
    val prevShipDate: String = "",
    val prevPrice: Double = 0.0,
    val prevKgDesi: Double = 0.0,
    val prevCarrier: String = "",
)

/** A monthly business expense (`monthly_expenses`), amount in USD. */
@Serializable
data class MonthlyExpense(
    val id: String = "",
    val month: String = "",       // YYYY-MM
    val description: String = "",
    val amount: Double = 0.0,
    val detail: String = "",      // optional free-text note
)

/** A damaged-shipment compensation case with the carrier (`damaged_comps`). */
@Serializable
data class DamagedCompensation(
    val id: String = "",
    val customerName: String = "",
    val sku: String = "",
    val salePrice: Double = 0.0,      // USD — what the product sold for
    val trackingNumber: String = "",
    val cargoCompany: String = "",
    val fileOpenDate: String = "",    // YYYY-MM-DD
    val fileCloseDate: String = "",   // YYYY-MM-DD
    val outcome: String = "",         // "" pending | "accepted" | "rejected"
    val amountPaid: Double = 0.0,     // USD, once resolved
)

// ── Order-history analytics (phase 5): one server scan of the ShipEntegra feed, `app_config/history_analytics` ──

@Serializable
data class ColorCount(val value: String = "", val count: Int = 0)

@Serializable
data class ColorYearEntry(val year: Int = 0, val colors: List<ColorCount> = emptyList())

@Serializable
data class ColorAnalyticsResult(
    val pagesScanned: String = "",
    val ordersScanned: Int = 0,
    val computedAt: String = "",
    val years: List<ColorYearEntry> = emptyList(),
)

@Serializable
data class CountryCount(val value: String = "", val count: Int = 0)

@Serializable
data class MonthCount(val month: Int = 0, val count: Int = 0)

@Serializable
data class CountryYearEntry(
    val year: Int = 0,
    val countries: List<CountryCount> = emptyList(),
    val monthly: List<MonthCount> = emptyList(),
)

@Serializable
data class CountryAnalyticsResult(
    val pagesScanned: String = "",
    val ordersScanned: Int = 0,
    val computedAt: String = "",
    val years: List<CountryYearEntry> = emptyList(),
)

/** Both results of one `/api/order-history-analytics` scan, stored together. */
@Serializable
data class HistoryAnalytics(
    val color: ColorAnalyticsResult? = null,
    val country: CountryAnalyticsResult? = null,
)
