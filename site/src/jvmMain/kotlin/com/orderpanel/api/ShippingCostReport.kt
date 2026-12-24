package com.orderpanel.api

import java.time.OffsetDateTime
import java.time.format.DateTimeFormatter

/**
 * The Orders tab's one-time "shipping report" (port of AhrarWood's ShippingCostReport). Every price-update
 * run that prices new shipments writes one `shipping_reports/{runId}` document (encrypted — it holds
 * receiver names) comparing each of them with the previous priced shipment of the same product to the same
 * country: billed price and billed kg/desi. Same kg/desi at a higher price points at the carrier (tariff,
 * surcharge); a higher kg/desi points at the parcel (box, padding) or a re-measure.
 *
 * "Same product" = same SKU, same purchase option (case-insensitive) and same quantity — AhrarWood grouped
 * options by a hard-coded per-SKU size table, which doesn't apply to other shops. A previous shipment on the
 * same label carrier wins over a later one on another carrier. Rows hold raw values; the panel builds the
 * verdicts. Shape = jsMain `ShippingReport` / `ShippingReportRow`.
 */

internal data class PricedShipment(val order: UserDoc, val price: Double, val kgDesi: Double, val shipDate: String)

internal suspend fun writeShippingReport(uid: String, priced: List<PricedShipment>, allOrders: List<UserDoc>) {
    val batchIds = priced.map { it.order.id }.toSet()

    val rows = priced.map { p ->
        val cur = p.order.data
        val curKey = shipKey(p.shipDate, cur.str("orderDate"))
        val candidates = allOrders.filter {
            val o = it.data
            it.id !in batchIds && o.dbl("shippingCost") > 0.0 && o.str("seOrderId").isNotBlank() &&
                o.str("sku").isNotBlank() && sameProduct(o, cur) &&
                countryKey(o).isNotEmpty() && countryKey(o) == countryKey(cur) &&
                shipKey(o.str("shippingDate"), o.str("orderDate")) <= curKey
        }
        val latest = { list: List<UserDoc> -> list.maxByOrNull { shipKey(it.data.str("shippingDate"), it.data.str("orderDate")) } }
        val prev = latest(candidates.filter { it.data.str("labelCarrier") == cur.str("labelCarrier") }) ?: latest(candidates)

        val row = linkedMapOf<String, Any?>(
            "orderId" to p.order.id,
            "receiver" to cur.str("receiverName"),
            "sku" to cur.str("sku"),
            "option" to cur.str("purchaseOption"),
            "qty" to cur.int("orderQuantity", 1),
            "country" to cur.str("countryCode").ifBlank { cur.str("country") },
            "carrier" to cur.str("labelCarrier"),
            "shipDate" to p.shipDate,
            "price" to p.price,
            "kgDesi" to p.kgDesi,
        )
        if (prev != null) {
            val o = prev.data
            row["prevOrderId"] = prev.id
            row["prevReceiver"] = o.str("receiverName")
            row["prevShipDate"] = o.str("shippingDate").ifBlank { o.str("orderDate") }.take(10)
            row["prevPrice"] = o.dbl("shippingCost")
            row["prevKgDesi"] = o.dbl("kgDesi")
            row["prevCarrier"] = o.str("labelCarrier")
        }
        row
    }

    val now = OffsetDateTime.now(TURKEY_OFFSET)
    val runId = now.format(DateTimeFormatter.ofPattern("yyyyMMdd-HHmmss"))
    val report = linkedMapOf<String, Any?>(
        "id" to runId,
        "createdAt" to now.format(DateTimeFormatter.ofPattern("yyyy-MM-dd HH:mm")),
        "dismissed" to false,
        "rows" to rows,
    )
    UserData.save(uid, UserData.SHIPPING_REPORTS, runId, report)
}

/** "<ship day>|<order date>": ship day first, the order time breaks ties within a day. */
private fun shipKey(shippingDate: String, orderDate: String): String {
    val day = isoDay(shippingDate) ?: isoDay(orderDate) ?: ""
    return "$day|${isoDay(orderDate) ?: orderDate}"
}

/** yyyy-MM-dd of either date shape (ISO or legacy MM/DD/YY). */
private fun isoDay(date: String): String? {
    val s = date.trim()
    if (Regex("^\\d{4}-\\d{2}-\\d{2}").containsMatchIn(s)) return s.take(10)
    val m = Regex("^(\\d{1,2})/(\\d{1,2})/(\\d{2}|\\d{4})").find(s) ?: return null
    val (mm, dd, yy) = m.destructured
    return "${if (yy.length == 2) "20$yy" else yy}-${mm.padStart(2, '0')}-${dd.padStart(2, '0')}"
}

private fun countryKey(o: Map<String, Any?>): String = o.str("countryCode").trim().uppercase().ifBlank { o.str("country").trim().uppercase() }

private fun sameProduct(a: Map<String, Any?>, b: Map<String, Any?>): Boolean =
    a.str("sku").trim().equals(b.str("sku").trim(), ignoreCase = true) &&
        a.str("purchaseOption").trim().equals(b.str("purchaseOption").trim(), ignoreCase = true) &&
        a.int("orderQuantity", 1) == b.int("orderQuantity", 1)
