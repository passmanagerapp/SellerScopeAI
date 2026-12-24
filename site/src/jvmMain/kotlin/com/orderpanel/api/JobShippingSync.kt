package com.orderpanel.api

import kotlinx.coroutines.delay
import java.time.OffsetDateTime

/**
 * Delivery tracking for one user (port of AhrarWood's CronShippingSync).
 *
 * Every ShipEntegra order that is "Shipped" is checked against `GET /logistics/shipments/activities`;
 * when ShipEntegra says DELIVERED it becomes "Delivered" with the feed's delivery date (detection date as a
 * fallback). Already-Delivered orders of the last 120 days with no deliveryDate get the feed's real date
 * backfilled (never "today" — they were delivered long ago). Real transitions are checked first; at most
 * [MAX_PER_RUN] lookups per run.
 */

private const val MAX_PER_RUN = 200
private const val BACKFILL_DAYS = 120L
private const val PAUSE_MS = 150L

internal data class ShipSyncOutcome(val checked: Int, val delivered: Int, val backfilled: Int, val errors: List<String>) {
    fun summary(): String = when {
        checked == 0 -> "kontrol edilecek kargo yok"
        else -> "$delivered teslim edildi ($checked kontrol)" +
            (if (backfilled > 0) ", $backfilled teslim tarihi dolduruldu" else "") +
            (if (errors.isNotEmpty()) ", ${errors.size} hata" else "")
    }

    fun toJson(): String = """{"checked":$checked,"delivered":$delivered,"backfilled":$backfilled,""" +
        """"errors":[${errors.joinToString(",") { jsonStr(it) }}]}"""
}

internal suspend fun runShippingSync(uid: String): ShipSyncOutcome {
    val today = OffsetDateTime.now(TURKEY_OFFSET).toLocalDate()
    val cutoffMonth = today.minusDays(BACKFILL_DAYS).toString().take(7)

    class Row(val doc: UserDoc, val backfillOnly: Boolean)
    val rows = UserData.loadAll(uid, UserData.ORDERS).mapNotNull { doc ->
        val d = doc.data
        val track = d.str("trackingNumber")
        if (!d.str("cargoCompany").equals(CARGO_SHIPENTEGRA, ignoreCase = true) || track.isBlank()) return@mapNotNull null
        when {
            d.str("status") == "Shipped" -> Row(doc, backfillOnly = false)
            d.str("status") == "Delivered" && d.str("deliveryDate").isBlank() && !d.bool("isEpp") &&
                (monthKeyOf(d.str("orderDate")) ?: "") >= cutoffMonth -> Row(doc, backfillOnly = true)
            else -> null
        }
    }.sortedBy { it.backfillOnly }.take(MAX_PER_RUN)

    if (rows.isEmpty()) return ShipSyncOutcome(0, 0, 0, emptyList())

    var delivered = 0
    var backfilled = 0
    val errors = ArrayList<String>()
    for (row in rows) {
        val d = row.doc.data
        val track = d.str("trackingNumber")
        try {
            val (status, body) = seCall(uid, "GET", "/logistics/shipments/activities?trackingNumber=${enc(track)}", timeoutSeconds = 20)
            if (status !in 200..299) { errors += "$track: HTTP $status"; continue }
            val data = runCatching { MiniJson.parse(body).jObj()["data"].jObj() }.getOrNull()
            val feedDate = data?.get("deliveryDate").jStr()?.take(10)?.takeIf { it.length == 10 }
            if (row.backfillOnly) {
                if (feedDate != null) {
                    d["deliveryDate"] = feedDate
                    UserData.save(uid, UserData.ORDERS, row.doc.id, d)
                    backfilled++
                }
            } else {
                // The last-mile UPS / FedEx waybill (the TSCA form wants FedEx's own number), once known.
                val lastMile = upsFedexLastMile(data?.get("lastMileCarrier").jStr(), data?.get("lastMileTrackingNumber").jStr())
                val newLastMile = lastMile != null && d.str("lastMileTrackingNumber") != lastMile.second
                if (newLastMile) { d["lastMileCarrier"] = lastMile!!.first; d["lastMileTrackingNumber"] = lastMile.second }
                val isDelivered = data?.get("status").jStr()?.uppercase() == "DELIVERED"
                if (isDelivered) {
                    d["status"] = "Delivered"
                    d["deliveryDate"] = feedDate ?: today.toString()
                    delivered++
                }
                if (isDelivered || newLastMile) UserData.save(uid, UserData.ORDERS, row.doc.id, d)
            }
        } catch (e: Exception) {
            errors += "$track: ${e.message}"
        }
        delay(PAUSE_MS)
    }
    return ShipSyncOutcome(rows.size, delivered, backfilled, errors)
}

private val UPS_1Z = Regex("^1Z[0-9A-Z]{16}$")
private val UPS_NAME = Regex("(^|[^A-Z])UPS([^A-Z]|$)")

/** ("UPS" | "FedEx", waybill) from the activities feed's last-mile fields; null for any other carrier. */
internal fun upsFedexLastMile(carrier: String?, number: String?): Pair<String, String>? {
    val n = number.orEmpty().filter { !it.isWhitespace() }.uppercase()
    if (n.isEmpty()) return null
    val c = carrier.orEmpty().uppercase()
    val name = when {
        "FEDEX" in c.replace(" ", "") -> "FedEx"
        UPS_NAME.containsMatchIn(c) || UPS_1Z.matches(n) -> "UPS"
        else -> return null
    }
    return name to n
}
