package com.orderpanel.api

/*
 * Server-side access to one user's encrypted documents (the jsMain `pages/admin/AdminModel.kt` classes as
 * JSON). Documents are handled as mutable JSON maps so every field the server doesn't know about — newer
 * fields added in the browser, the seller's own edits — is written back untouched.
 *
 * Field names and shapes must match AdminModel.kt exactly; the browser decodes them with
 * kotlinx.serialization (ignoreUnknownKeys). MiniJson writes whole numbers without a fraction, which
 * decodes into both Int and Double fields.
 */

internal typealias JsonMap = MutableMap<String, Any?>

internal class UserDoc(val id: String, val data: JsonMap)

internal fun Map<String, Any?>.str(key: String): String = this[key].jStr() ?: ""
internal fun Map<String, Any?>.dbl(key: String): Double = this[key].jDouble() ?: 0.0
internal fun Map<String, Any?>.int(key: String, default: Int = 0): Int = this[key].jInt() ?: default
internal fun Map<String, Any?>.bool(key: String): Boolean = this[key].jBool() ?: false

internal object UserData {
    const val ORDERS = "admin_orders"
    const val REPLACEMENTS = "replacements"
    const val REPLACEMENTS_DISMISSED = "replacements_dismissed"
    const val SHIPPING_REPORTS = "shipping_reports"
    const val SKUS_DOC = "app_config/skus"
    const val SETTINGS_DOC = "app_config/settings"
    const val SYNC_DOC = "app_config/shipentegra_sync"

    /** Every decryptable document of a per-user collection. Legacy plaintext docs are skipped (the browser migrates them). */
    suspend fun loadAll(uid: String, collection: String): List<UserDoc> =
        fsListAll(userPath(uid, collection)).mapNotNull { raw ->
            val id = fsDocId(raw) ?: return@mapNotNull null
            val json = runCatching { blobFromDoc(uid, raw) }.getOrNull() ?: return@mapNotNull null
            val map = runCatching { MiniJson.parse(json).jObj() }.getOrNull() ?: return@mapNotNull null
            UserDoc(id, LinkedHashMap(map))
        }

    suspend fun save(uid: String, collection: String, id: String, data: Map<String, Any?>) {
        require(id.isNotBlank() && !id.contains('/')) { "invalid document id" }
        fsWriteBlob(uid, "$collection/$id", MiniJson.write(data))
    }

    /** Ids in a collection without decrypting anything (tombstones). */
    suspend fun ids(uid: String, collection: String): Set<String> =
        fsListAll(userPath(uid, collection)).mapNotNull(::fsDocId).toSet()

    /** SkuConfig.skus — product cost per SKU. */
    suspend fun skuCosts(uid: String): Map<String, Double> {
        val json = fsReadBlob(uid, SKUS_DOC) ?: return emptyMap()
        return runCatching {
            MiniJson.parse(json).jObj()["skus"].jObj().mapValues { (_, v) -> v.jDouble() ?: 0.0 }
        }.getOrDefault(emptyMap())
    }

    suspend fun settings(uid: String): ShopSettingsServer {
        val m = fsReadBlob(uid, SETTINGS_DOC)?.let { runCatching { MiniJson.parse(it).jObj() }.getOrNull() } ?: emptyMap()
        val d = ShopSettingsServer()
        return ShopSettingsServer(
            transactionFeePct = m["transactionFeePct"].jDouble() ?: d.transactionFeePct,
            paymentFeePct = m["paymentFeePct"].jDouble() ?: d.paymentFeePct,
            regulatoryFeePct = m["regulatoryFeePct"].jDouble() ?: d.regulatoryFeePct,
            usTariffPct = m["usTariffPct"].jDouble() ?: d.usTariffPct,
            usdPerEur = m["usdPerEur"].jDouble() ?: d.usdPerEur,
        )
    }
}

/** Server copy of jsMain `ShopSettings` — keep the defaults identical. */
internal data class ShopSettingsServer(
    val transactionFeePct: Double = 6.5,
    val paymentFeePct: Double = 6.5,
    val regulatoryFeePct: Double = 1.67,
    val usTariffPct: Double = 10.0,
    val usdPerEur: Double = 0.0,
) {
    /**
     * What the marketplace pays out for an order (AdminOrder.profit), from ShipEntegra's `totalPrice` /
     * `taxAmount`: transaction fee on the subtotal, payment-processing fee on the total, regulatory fee on
     * the subtotal; sales tax is passed through, never earned. Same formula as AhrarWood's `computeEarned`
     * with the rates as settings.
     */
    fun earned(totalPrice: Double, taxAmount: Double): Double {
        val subtotal = totalPrice - taxAmount
        val fees = subtotal * transactionFeePct / 100.0 +
            totalPrice * paymentFeePct / 100.0 +
            subtotal * regulatoryFeePct / 100.0
        return totalPrice - fees - taxAmount
    }
}

// ── Shared order rules (twins of the jsMain panel's helpers) ─────────────────

/** Order status only moves forward: Processing → Shipped → Delivered. */
internal fun statusRank(s: String): Int = when (s) {
    "Delivered" -> 2
    "Shipped" -> 1
    else -> 0
}

internal fun maxStatus(current: String, incoming: String): String =
    if (statusRank(incoming) > statusRank(current)) incoming else current

/** ShipEntegra list-feed `trackingStatus` → our status. The feed lags reality; never use it to go backwards. */
internal fun mapTrackingStatus(ts: String?): String = when {
    ts.equals("transit", true) -> "Shipped"
    ts.equals("delivered", true) -> "Delivered"
    else -> "Processing"
}

private val EU_CODES = setOf(
    "AT", "BE", "BG", "HR", "CY", "CZ", "DK", "EE", "FI", "FR", "DE", "GR", "HU", "IE", "IT", "LV", "LT",
    "LU", "MT", "NL", "PL", "PT", "RO", "SK", "SI", "ES", "SE",
)

/** ISO 3166-1 alpha-2 → the panel's coarse `country` bucket (US / UK / EU / Canada / Other). */
internal fun countryBucket(code: String): String = when (val c = code.trim().uppercase()) {
    "US", "USA" -> "US"
    "GB", "UK" -> "UK"
    "CA" -> "Canada"
    in EU_CODES -> "EU"
    else -> "Other"
}

internal fun normalizeName(s: String): String = s.trim().lowercase().replace(Regex("\\s+"), " ")

/** The `cargoCompany` value the panel uses for ShipEntegra shipments. */
internal const val CARGO_SHIPENTEGRA = "Shipentegra"

/**
 * "yyyy-MM" of an order date in either stored shape: ISO "yyyy-MM-dd[ HH:mm:ss]" (canonical, ADR-0006)
 * or the legacy "MM/DD/YY" of CSV / hand-entered orders. Null when unparseable.
 */
internal fun monthKeyOf(date: String): String? {
    val s = date.trim()
    if (Regex("^\\d{4}-\\d{2}-\\d{2}").containsMatchIn(s)) return s.take(7)
    val m = Regex("^(\\d{1,2})/(\\d{1,2})/(\\d{2}|\\d{4})").find(s) ?: return null
    val (mm, _, yy) = m.destructured
    val year = if (yy.length == 2) "20$yy" else yy
    return "$year-${mm.padStart(2, '0')}"
}
