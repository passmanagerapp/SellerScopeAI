package com.orderpanel.pages.admin

import com.orderpanel.api.serverCall
import kotlinx.coroutines.DelicateCoroutinesApi
import kotlinx.coroutines.GlobalScope
import kotlinx.coroutines.promise
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import kotlin.js.Promise

// The label / ShipEntegra plumbing AhrarWood's manual-shipment dialog expects (it lived in AhrarWood's
// Admin.kt), rebuilt on SellerScope's pieces: every call goes through serverCall (Firebase ID token,
// ADR-0005) and still answers AhrarWood's "status|body" string; GTIP, content and IOSS come from the
// seller's ShopSettings instead of AhrarWood's constants. AhrarWood's EU PID CSV table has no counterpart
// yet, so PIDs are entered by hand in the dialog.

/** The signed-in seller's settings, kept current by the panel (Admin.kt) for code outside composition. */
internal var activeShopSettings: ShopSettings = ShopSettings()

internal const val SE_CARRIER_FEDEX = "shipentegra-fedex"
internal const val SE_CARRIER_EXPRESS = "shipentegra-express"

internal val adminJson = Json { ignoreUnknownKeys = true }
internal val labelJson = Json { explicitNulls = false; encodeDefaults = true }

/** HS / GTIP code sent on label and order items; null when the seller hasn't set one. */
internal fun shopGtip(): String? = activeShopSettings.labelGtip.trim().ifEmpty { null }

internal fun iossFor(iso2: String): String = when {
    isEuIso2(iso2) -> activeShopSettings.iossEu
    iso2.trim().uppercase() in setOf("GB", "UK") -> activeShopSettings.iossUk
    iso2.trim().uppercase() == "SG" -> activeShopSettings.iossSg
    else -> ""
}

/** Per-option kg/desi rules were AhrarWood product data; SellerScope keys weight by SKU only. */
@Suppress("UNUSED_PARAMETER")
internal fun optionKgDesiFor(sku: String, option: String, skuKgDesi: Map<String, Double>): Double? = null

internal fun costKey(sku: String): String = sku.trim()

/** Placeholder for AhrarWood's EU PID table: no rows, so every PID comes from the dialog's own fields. */
internal class PidRow(val pid: LabelPid)
internal class PidTable private constructor() {
    @Suppress("UNUSED_PARAMETER")
    fun match(sku: String, options: List<AdminOrderItemOption>, option: String): PidRow? = null
    companion object { val EMPTY = PidTable() }
}
internal suspend fun loadPidTable(): PidTable = PidTable.EMPTY

@OptIn(DelicateCoroutinesApi::class)
private fun call(path: String, method: String = "GET", body: String? = null): Promise<String> =
    GlobalScope.promise { serverCall(path, method, body).let { "${it.status}|${it.body}" } }

internal fun fetchShipEntegraOrderDetail(seOrderId: String): Promise<String> =
    call("ship-entegra-order-detail?filter=general&seOrderId=${js("encodeURIComponent")(seOrderId)}")

internal fun fetchShipEntegraCreateOrder(bodyJson: String): Promise<String> = call("ship-entegra-create-order", "POST", bodyJson)

internal fun fetchShipEntegraLabel(bodyJson: String): Promise<String> = call("ship-entegra-label", "POST", bodyJson)

internal fun fetchShipEntegraCalculate(country: String, kgDesi: String, seCarrier: String): Promise<String> =
    call("ship-entegra-calculate?country=${country.uppercase()}&kgDesi=${kgDesi.replace(',', '.')}&seCarrier=$seCarrier")

/** Human-readable error from a ShipEntegra failure body (`{"status":"fail","data":[{"message","description"}]}`). */
internal fun parseLabelError(body: String): String? = runCatching {
    val first = JSON.parse<dynamic>(body).data[0]
    val desc = (first.description as? String)?.trim().orEmpty()
    val msg = (first.message as? String)?.trim().orEmpty()
    when {
        desc.isNotEmpty() && msg.isNotEmpty() -> "$desc ($msg)"
        desc.isNotEmpty() -> desc
        msg.isNotEmpty() -> msg
        else -> null
    }
}.getOrNull()

@Serializable
internal data class SeLabelItemReq(
    val itemId: Double,
    val declaredPrice: Double,
    val declaredQuantity: Int,
    val gtip: String? = shopGtip(),
    val merchantPid: String? = null,
    val manufacturerPid: String? = null,
    val standardizedPid: String? = null,
)

@Serializable
internal data class SeLabelReq(
    val orderId: Double,
    val specialService: String,
    val verpackg: Int = 2,
    val insurance: Boolean = false,
    val content: String = activeShopSettings.labelContent.trim().ifEmpty { "goods" },
    val weight: Int = 1,
    val currency: String = "USD",
    val iossNumber: String? = null,
    val items: List<SeLabelItemReq> = emptyList(),
)

@Serializable
internal data class SeLabelResp(val status: String = "", val data: SeLabelRespData = SeLabelRespData())

@Serializable
internal data class SeLabelRespData(
    val success: Boolean = false,
    val label: String = "",
    val number: String = "",
    val description: String = "",
    val specialService: String = "",
)
