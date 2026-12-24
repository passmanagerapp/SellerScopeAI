package com.orderpanel.api

import kotlinx.coroutines.delay
import java.time.OffsetDateTime

/**
 * Billed shipping price + customs charges for one user's shipments (port of AhrarWood's
 * CronMailPriceUpdate, without the mailbox).
 *
 * AhrarWood waited for ShipEntegra's "Sipariş Kabul Raporu" e-mail to know which parcels had been
 * accepted, which needs every seller's Gmail. The same fact is in ShipEntegra itself: once a parcel is
 * accepted, `GET /orders/manual/{id}?filter=price` carries a `priceInfo.price` > 0. So every ShipEntegra
 * order of the last [WINDOW_DAYS] with no shipping cost yet is asked directly; one with a price is:
 *
 *  - priced: shippingCost = price, tariffCost = the billed customs charges (EUR converted with the user's
 *    usdPerEur), kgDesi = billed kg/desi, netProfit = profit − shipping − tariff − product;
 *  - marked shipped: a blank shippingDate gets today (TR) and Processing becomes Shipped — acceptance means
 *    the parcel was handed over, while ShipEntegra's trackingStatus can lag by days. Never for Delivered.
 *
 * Replacement shipments are priced the same way onto their own `replacements` doc (never the original
 * order's netProfit). Every order priced in a run goes into one shipping report (ShippingCostReport.kt).
 */

private const val WINDOW_DAYS = 45L
private const val MAX_PRICE_CALLS = 80
private const val PAUSE_MS = 200L

internal data class PriceOutcome(val checked: Int, val priced: Int, val shipped: Int, val errors: List<String>) {
    fun summary(): String = when {
        checked == 0 -> "fiyat bekleyen gönderi yok"
        else -> "$priced gönderi fiyatlandı ($checked kontrol)" +
            (if (shipped > 0) ", $shipped kargoya verildi" else "") +
            (if (errors.isNotEmpty()) ", ${errors.size} sorun" else "")
    }

    fun toJson(): String = """{"checked":$checked,"priced":$priced,"shipped":$shipped,""" +
        """"errors":[${errors.joinToString(",") { jsonStr(it) }}]}"""
}

internal suspend fun runPriceUpdate(uid: String): PriceOutcome {
    val today = OffsetDateTime.now(TURKEY_OFFSET).toLocalDate()
    val cutoff = today.minusDays(WINDOW_DAYS).toString().take(7)
    val settings = UserData.settings(uid)

    val orders = UserData.loadAll(uid, UserData.ORDERS)
    fun isCandidate(d: Map<String, Any?>) =
        d.str("seOrderId").isNotBlank() && d.dbl("shippingCost") <= 0.0 && !d.bool("isEpp") &&
            (monthKeyOf(d.str("orderDate")) ?: "") >= cutoff
    val orderCandidates = orders.filter { isCandidate(it.data) }.sortedBy { it.data.str("orderDate") }
    val replCandidates = UserData.loadAll(uid, UserData.REPLACEMENTS)
        .filter { it.data.str("seOrderId").isNotBlank() && it.data.dbl("shippingCost") <= 0.0 }

    var calls = 0
    var priced = 0
    var shipped = 0
    val errors = ArrayList<String>()
    val pricedShipments = ArrayList<PricedShipment>()

    for (doc in orderCandidates) {
        if (calls >= MAX_PRICE_CALLS) break
        val d = doc.data
        val seId = d.str("seOrderId")
        try {
            calls++
            val (status, body) = seCall(uid, "GET", "/orders/manual/${enc(seId)}?filter=price", timeoutSeconds = 20)
            if (status !in 200..299) { errors += "$seId: fiyat HTTP $status"; continue }
            val price = billedPrice(body) ?: continue // not accepted yet — normal, not an error
            val tariff = sumCustomsChargesUsd(body, settings.usdPerEur) ?: d.dbl("tariffCost")
            val kg = priceKgDesi(body)
            d["shippingCost"] = price
            d["tariffCost"] = tariff
            if (kg != null) d["kgDesi"] = kg
            d["netProfit"] = d.dbl("profit") - (price + tariff + d.dbl("productCost"))
            if (markShipped(d, today.toString())) shipped++
            UserData.save(uid, UserData.ORDERS, doc.id, d)
            priced++
            pricedShipments += PricedShipment(doc, price, kg ?: 0.0, d.str("shippingDate").ifBlank { today.toString() })
        } catch (e: Exception) {
            errors += "$seId: ${e.message}"
        }
        delay(PAUSE_MS)
    }

    for (doc in replCandidates) {
        if (calls >= MAX_PRICE_CALLS) break
        val d = doc.data
        val seId = d.str("seOrderId")
        try {
            calls++
            val (status, body) = seCall(uid, "GET", "/orders/manual/${enc(seId)}?filter=price", timeoutSeconds = 20)
            if (status !in 200..299) { errors += "$seId: değişim fiyat HTTP $status"; continue }
            val price = billedPrice(body) ?: continue
            d["shippingCost"] = price
            d["tariffCost"] = sumCustomsChargesUsd(body, settings.usdPerEur) ?: 0.0
            if (d.str("shippingDate").isBlank()) d["shippingDate"] = today.toString()
            if (d.str("deliveryStatus").ifEmpty { "Processing" } == "Processing") d["deliveryStatus"] = "Shipped"
            UserData.save(uid, UserData.REPLACEMENTS, doc.id, d)
            priced++
        } catch (e: Exception) {
            errors += "$seId: ${e.message}"
        }
        delay(PAUSE_MS)
    }

    if (pricedShipments.isNotEmpty()) {
        try {
            writeShippingReport(uid, pricedShipments, orders)
        } catch (e: Exception) {
            errors += "kargo raporu: ${e.message}"
        }
    }
    return PriceOutcome(calls, priced, shipped, errors)
}

/** Stamp the ship date and move Processing → Shipped on an accepted parcel. True when status changed. */
private fun markShipped(d: JsonMap, today: String): Boolean {
    if (d.str("status") == "Delivered") return false
    if (d.str("shippingDate").isBlank()) d["shippingDate"] = today
    if (d.str("status").ifEmpty { "Processing" } == "Processing") {
        d["status"] = "Shipped"
        return true
    }
    return false
}

/** `priceInfo.price` (USD) of a ?filter=price body; null while the parcel isn't accepted / priced. */
internal fun billedPrice(body: String): Double? =
    runCatching { MiniJson.parse(body).jObj()["data"].jObj()["priceInfo"].jObj()["price"].jDouble() }.getOrNull()
        ?.takeIf { it > 0.0 }
        // Fallback for an unexpected envelope — but only inside priceInfo, never another "price" field.
        ?: body.indexOf("\"priceInfo\"").takeIf { it >= 0 }?.let { start ->
            Regex(""""price"\s*:\s*([\d.]+)""").find(body, start)?.groupValues?.get(1)?.toDoubleOrNull()?.takeIf { it > 0.0 }
        }

/** `priceInfo.kgDesi` (billable kg / dimensional weight); null if absent. */
internal fun priceKgDesi(body: String): Double? =
    runCatching { MiniJson.parse(body).jObj()["data"].jObj()["priceInfo"].jObj()["kgDesi"].jDouble() }.getOrNull()
        ?.takeIf { it > 0.0 }

/**
 * Sum of `priceInfo.customs[].chargedAmount` as USD (undocumented field — see SHIPENTEGRA-API.md). EUR
 * entries are converted with [usdPerEur] (0 = no rate, left as-is). A resent label request makes
 * ShipEntegra register the whole charge set again, so only the latest entry per type + clearanceType
 * counts. Null when the body has no charges. Ported verbatim from AhrarWood.
 */
internal fun sumCustomsChargesUsd(body: String, usdPerEur: Double): Double? {
    val objs = Regex("""\{[^{}]*"chargedAmount"[^{}]*}""").findAll(body).map { it.value }.toList()
    if (objs.isNotEmpty()) {
        val latest = objs.withIndex()
            .groupBy { (i, o) ->
                val type = Regex(""""type"\s*:\s*"([^"]*)"""").find(o)?.groupValues?.get(1)
                val kind = Regex(""""clearanceType"\s*:\s*(-?\d+)""").find(o)?.groupValues?.get(1)
                if (kind == null) "#$i" else "$type|$kind"
            }
            .values.map { group ->
                group.maxBy { Regex(""""createdAt"\s*:\s*"([^"]*)"""").find(it.value)?.groupValues?.get(1) ?: "" }.value
            }
        return latest.sumOf { o ->
            val amt = Regex(""""chargedAmount"\s*:\s*(-?[\d.]+)""").find(o)?.groupValues?.get(1)?.toDoubleOrNull() ?: 0.0
            val cur = Regex(""""currency"\s*:\s*"([A-Za-z]{3})"""").find(o)?.groupValues?.get(1)?.uppercase()
            if (cur == "EUR" && usdPerEur > 0.0) amt * usdPerEur else amt
        }
    }
    val flat = Regex(""""chargedAmount"\s*:\s*(-?[\d.]+)""").findAll(body).mapNotNull { it.groupValues[1].toDoubleOrNull() }.toList()
    return if (flat.isNotEmpty()) flat.sum() else null
}
