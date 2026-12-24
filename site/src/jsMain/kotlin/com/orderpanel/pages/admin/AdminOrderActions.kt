package com.orderpanel.pages.admin

import androidx.compose.runtime.MutableState
import com.orderpanel.api.ServerResponse
import com.orderpanel.api.serverCall
import com.orderpanel.crypto.decrypt
import com.orderpanel.crypto.encrypt
import com.orderpanel.strings.tr
import kotlinx.serialization.Serializable

// Per-order server actions of the Orders tab (port of AhrarWood's refreshOrderPrice and
// AdminTrackingRefresh.kt): every ShipEntegra call goes through our own /api proxy as the signed-in user
// (serverCall, ADR-0005). The same rules as the server jobs: status only moves forward, a price > 0 means
// the parcel was accepted, so it also counts as shipped.

@Serializable
internal data class ShipmentActivity(val date: String = "", val event: String = "")

@Serializable
internal data class ShipmentData(
    val status: String = "",
    val destinationCountry: String = "",
    val deliveryDate: String? = null,
    val summary: String? = null,
    val trackingNumber: String? = null,
    val activities: List<ShipmentActivity> = emptyList(),
)

@Serializable
private data class ShipmentActivityResponse(val data: ShipmentData = ShipmentData())

/** User-facing message for a failed proxy call. */
internal fun serverError(res: ServerResponse): String = when {
    res.status == 0 || res.status == 404 -> tr("admin_integrations_err_network")
    res.errorCode == "integration_missing" -> tr("admin_err_connect_shipentegra")
    res.errorCode == "auth_failed" -> tr("admin_integrations_err_invalid")
    res.status == 504 -> tr("admin_err_upstream_timeout")
    res.status == 401 -> tr("admin_integrations_err_auth")
    else -> Regex(""""(?:description|message)"\s*:\s*"([^"]+)"""").find(res.body)?.groupValues?.get(1) ?: "HTTP ${res.status}"
}

/** The user's money settings (`app_config/settings`), defaults when none are saved yet. */
internal suspend fun fsLoadShopSettings(): ShopSettings = try {
    val doc = db.collection("users").document(currentUid()).collection(FS_CONFIG_COL).document("settings").get()
    if (!doc.exists) ShopSettings()
    else coder.decodeFromString(ShopSettings.serializer(), decrypt(doc.data(EncryptedPayload.serializer()).enc, currentUid()))
} catch (_: Throwable) { ShopSettings() }

internal suspend fun fsSaveShopSettings(settings: ShopSettings) {
    val enc = encrypt(coder.encodeToString(ShopSettings.serializer(), settings), currentUid())
    db.collection("users").document(currentUid()).collection(FS_CONFIG_COL).document("settings")
        .set(EncryptedPayload.serializer(), EncryptedPayload(enc))
}

private fun statusRank(s: String) = when (s) { "Delivered" -> 2; "Shipped" -> 1; else -> 0 }

/** Sum of the billed customs charges in USD; latest entry per type + clearanceType (twin of the server). */
private fun customsUsd(priceInfo: dynamic, usdPerEur: Double): Double? {
    val list = priceInfo?.customs ?: return null
    val n = (list.length as? Int) ?: return null
    if (n == 0) return null
    val latest = HashMap<String, dynamic>()
    for (i in 0 until n) {
        val c = list[i]
        val key = if (c.clearanceType == null) "#$i" else "${c.type}|${c.clearanceType}"
        val prev = latest[key]
        if (prev == null || (c.createdAt?.toString() ?: "") >= (prev.createdAt?.toString() ?: "")) latest[key] = c
    }
    return latest.values.sumOf { c ->
        val amt = (c.chargedAmount as? Number)?.toDouble() ?: 0.0
        if ((c.currency as? String)?.uppercase() == "EUR" && usdPerEur > 0.0) amt * usdPerEur else amt
    }
}

/**
 * Re-read one order's billed price from ShipEntegra and store it. Returns an error message, or null on
 * success (including "not accepted yet", which leaves the order as it was and says so).
 */
internal suspend fun refreshOrderPrice(o: AdminOrder, orders: MutableState<List<AdminOrder>>, usdPerEur: Double): String? {
    val res = serverCall("ship-entegra-price?seOrderId=${js("encodeURIComponent")(o.seOrderId)}")
    if (!res.ok) return serverError(res)
    val pi = runCatching { JSON.parse<dynamic>(res.body).data.priceInfo }.getOrNull()
    val price = (pi?.price as? Number)?.toDouble() ?: 0.0
    if (price <= 0.0) return tr("admin_od_not_priced_yet")
    val tariff = customsUsd(pi, usdPerEur) ?: o.tariffCost
    val kg = (pi.kgDesi as? Number)?.toDouble()?.takeIf { it > 0.0 } ?: o.kgDesi
    var updated = o.copy(
        shippingCost = price, tariffCost = tariff, kgDesi = kg,
        netProfit = o.profit - (price + tariff + o.productCost),
    )
    if (updated.status != "Delivered") {
        if (updated.shippingDate.isBlank()) updated = updated.copy(shippingDate = todayKey())
        if (updated.status == "Processing") updated = updated.copy(status = "Shipped")
    }
    fsUpdateOrder(updated)
    orders.value = orders.value.map { if (it.id == o.id) updated else it }
    return null
}

/**
 * Read one order's ShipEntegra delivery activities; a newer status is saved (Delivered also stamps the
 * delivery date). Returns the feed, or an error message.
 */
internal suspend fun refreshOrderTracking(o: AdminOrder, orders: MutableState<List<AdminOrder>>): Pair<ShipmentData?, String> {
    val res = serverCall("ship-entegra-tracking?trackingNumber=${js("encodeURIComponent")(o.trackingNumber)}")
    if (!res.ok) return null to serverError(res)
    val data = runCatching { coder.decodeFromString(ShipmentActivityResponse.serializer(), res.body).data }.getOrNull()
        ?: return null to tr("admin_unknown_error")
    val feedStatus = when (data.status.uppercase()) {
        "DELIVERED" -> "Delivered"
        "IN TRANSIT", "IN_TRANSIT", "TRANSIT" -> "Shipped"
        else -> null
    }
    if (feedStatus != null && statusRank(feedStatus) > statusRank(o.status)) {
        val delivered = if (feedStatus == "Delivered")
            o.deliveryDate.ifBlank { data.deliveryDate?.take(10)?.takeIf { it.length == 10 } ?: todayKey() }
        else o.deliveryDate
        val ship = o.shippingDate.ifBlank { todayKey() }
        val updated = o.copy(status = feedStatus, deliveryDate = delivered, shippingDate = ship)
        fsUpdateOrder(updated)
        orders.value = orders.value.map { if (it.id == o.id) updated else it }
    }
    return data to ""
}
