package com.orderpanel.pages.admin

import androidx.compose.runtime.*
import com.orderpanel.api.serverCall
import com.orderpanel.strings.tr
import kotlinx.browser.window
import kotlinx.coroutines.MainScope
import kotlinx.coroutines.launch
import org.jetbrains.compose.web.attributes.InputType
import org.jetbrains.compose.web.attributes.value
import org.jetbrains.compose.web.dom.*
import kotlin.js.Date
import kotlin.math.abs
import kotlin.math.round

import kotlin.math.roundToLong
import kotlinx.coroutines.await
import kotlinx.coroutines.delay
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.contentOrNull

// The "Exchange" flow of the Returns & Exchanges tab (AdminReturnsTab.kt) — opens a free replacement shipment for one of the orders
// straight in ShipEntegra (POST /orders via /api/ship-entegra-create-order), with the customs value
// cut to 10 % of the original, then prices and creates its label in the same dialog. Firestore keeps
// no street address, so the recipient is read live from the original ShipEntegra order
// (/api/ship-entegra-order-detail). The new shipment lands in ShipEntegra's "Manuel Orders" store;
// its `replacements/{seOrderId}` doc is written here up front so CronSyncShipEntegra.kt only ever
// refreshes its delivery status. See CLAUDE.md "Replacement shipments".

private const val CUSTOMS_FACTOR       = 0.10               // replacement customs value = 10 % of the original
private const val SE_ORDER_DESCRIPTION = "wooden bookstand" // same content text the label request sends
private const val ADDR_MAX             = 35                 // POST /orders shipTo.address1 / address2 / city / state limit
private const val PID_MAX              = 70                 // POST /orders merchantPid / manufacturerPid / standardizedPid limit
// ShipEntegra bills by kg/desi and the weight field carries it, so the box dimensions are a formality:
// 1 cm each (1×1×1/5000 never beats the weight). The API wants whole centimetres, so not 0.1.
private const val DEFAULT_DIM_CM       = "1"

// What is being re-sent: the whole product again (weight = the original order's) or just the missing
// parts (far lighter — the admin must enter the kg/desi, or the label is bought for the wrong weight).
private const val TYPE_FULL  = "full"
private const val TYPE_PARTS = "parts"

// Lenient: ShipEntegra's single-order payload differs from its list feed (itemId vs id, options as a
// JSON string vs an array, nulls on documented non-null fields), so decode tolerantly.
private val seJson = Json { ignoreUnknownKeys = true; isLenient = true; coerceInputValues = true }

// ── GET /orders/manual/{id}?filter=general — the fields this dialog needs ─────
@Serializable
private data class SeDetailGeneral(
    val shipEntegraOrderId: Long = 0L,
    val storeName: String = "",
    val width: Double? = null,
    val height: Double? = null,
    val length: Double? = null,
    val weight: Double? = null,
    val shipTo: SeDetailShipTo = SeDetailShipTo(),
    val items: List<SeDetailItem> = emptyList()
)

@Serializable
private data class SeDetailShipTo(
    val name: String? = null,
    val country: String? = null,
    val city: String? = null,
    val state: String? = null,
    val postalCode: String? = null,
    val address1: String? = null,
    val address2: String? = null,
    val phone: String? = null,
    val email: String? = null
)

@Serializable
private data class SeDetailItem(
    val itemId: Long = 0L,
    val id: Long = 0L,
    val name: String = "",
    val quantity: Int = 1,
    val unitPrice: Double = 0.0,
    val declaredPrice: Double = 0.0,
    val sku: String? = null,
    val imageUrl: String? = null,
    val options: JsonElement? = null
) {
    val anyId: Long get() = if (itemId > 0L) itemId else id
}

// ── POST /orders (createMultiPackageOrder) request — see SHIPENTEGRA-API.md ───
@Serializable
private data class SeCreateOrderReq(
    val currency: String = "USD",
    val description: String = SE_ORDER_DESCRIPTION,
    val vatNumber: String? = null,
    val orderNumber: String? = null,
    val reference: String? = null,
    val shipTo: SeCreateShipTo,
    val products: List<SeCreateProduct>,
    val packages: List<SeCreatePackage>
)

@Serializable
private data class SeCreateShipTo(
    val name: String,
    val address1: String,
    val address2: String? = null,
    val city: String,
    val state: String? = null,
    val zipCode: String,
    val country: String,
    val phone: String? = null,
    val email: String? = null
)

@Serializable
private data class SeCreateProduct(
    val name: String,
    val quantity: Int,
    val unitPrice: Double,
    val lineItemKey: String? = null,
    val hsCode: String? = shopGtip(),
    val sku: String? = null,
    // EU customs product identifiers (see AdminLabelPid.kt) — mandatory for EU destinations
    // (ERR.28050.002 when missing), omitted elsewhere.
    val merchantPid: String? = null,
    val manufacturerPid: String? = null,
    val standardizedPid: String? = null,
    // No `options`: ShipEntegra rejects some Etsy option values (ERR.28050.010), and a
    // replacement shipment doesn't need them.
    val imageUrl: String? = null
)

@Serializable
private data class SeCreatePackage(
    val width: Int,
    val height: Int,
    val length: Int,
    val weight: Double,
    val packageQuantity: Int = 1
)

/** One editable product line of the new shipment. */
private data class MsProduct(
    val key: Int,
    val include: Boolean = true,
    val name: String,
    val sku: String,
    val qty: String,
    val customs: String,          // editable — prefilled at CUSTOMS_FACTOR × original
    val originalValue: Double,    // original declared unit value, shown for reference
    val imageUrl: String = "",
    val options: List<AdminOrderItemOption> = emptyList(),
    val pidEdit: LabelPid? = null // hand-edited EU PIDs; null = take the PID table's
)

internal fun splitStatus(raw: String): Pair<Int, String> {
    val pipe = raw.indexOf('|')
    return (raw.substring(0, pipe).toIntOrNull() ?: 0) to raw.substring(pipe + 1)
}

/** The order object inside a single-order response (documented as `data.generalInfo`), or null. */
private fun parseSeDetail(body: String): SeDetailGeneral? {
    return try {
        val data = seJson.parseToJsonElement(body).let { (it as? JsonObject)?.get("data") } as? JsonObject ?: return null
        val general = (data["generalInfo"] as? JsonObject)
            ?: (data["generalInfoModel"] as? JsonObject)
            ?: data.takeIf { it.containsKey("shipTo") }
            ?: return null
        seJson.decodeFromJsonElement(SeDetailGeneral.serializer(), general)
    } catch (_: Throwable) { null }
}

/** Item options arrive as an array of {name,value} or as that array JSON-encoded in a string. */
private fun parseSeOptions(el: JsonElement?): List<AdminOrderItemOption> {
    val arr = when (el) {
        is JsonArray -> el
        is JsonPrimitive -> el.contentOrNull?.takeIf { el.isString }?.let {
            try { seJson.parseToJsonElement(it) as? JsonArray } catch (_: Throwable) { null }
        }
        else -> null
    } ?: return emptyList()
    return arr.mapNotNull { e ->
        val o = e as? JsonObject ?: return@mapNotNull null
        val n = (o["name"] as? JsonPrimitive)?.contentOrNull?.trim().orEmpty()
        val v = (o["value"] as? JsonPrimitive)?.contentOrNull?.trim().orEmpty()
        if (n.isEmpty() || v.isEmpty()) null else AdminOrderItemOption(n, v)
    }
}

/** The new order's id from a POST /orders success body. The response shape isn't in the vendored spec, so try the likely keys. */
private fun extractCreatedOrderId(body: String): String? =
    listOf("shipEntegraOrderId", "orderId", "id").firstNotNullOfOrNull { key ->
        Regex(""""$key"\s*:\s*"?(\d+)"?""").find(body)?.groupValues?.get(1)?.takeIf { (it.toLongOrNull() ?: 0L) > 0L }
    }

/** Human-readable error from a ShipEntegra create-order failure body (same envelope as the label endpoint). */
private fun createOrderError(status: Int, body: String): String =
    parseLabelError(body) ?: "HTTP $status: ${body.take(200)}"

/** A ShipEntegra order id we can look the order up by: the synced id, else a digits-only tracking number. */
internal fun seIdOf(o: AdminOrder): String? =
    listOf(o.seOrderId, o.trackingNumber).map { it.trim() }.firstOrNull { it.isNotEmpty() && it.all(Char::isDigit) }

/** Fits a long street line into POST /orders' 35-char address1, carrying the overflow (at a word break) into address2. */
private fun splitAddress(a1: String, a2: String): Pair<String, String> {
    val l1 = a1.trim(); val l2 = a2.trim()
    if (l1.length <= ADDR_MAX) return l1 to l2
    val cut = l1.lastIndexOf(' ', ADDR_MAX).takeIf { it > 0 } ?: ADDR_MAX
    val head = l1.substring(0, cut).trim()
    val tail = l1.substring(cut).trim()
    return head to listOf(tail, l2).filter { it.isNotEmpty() }.joinToString(" ")
}

private fun round2(v: Double): Double = (v * 100.0).roundToLong() / 100.0

private fun two(n: Int): String = n.toString().padStart(2, '0')

@Composable
internal fun AdminManualShipmentDialog(
    isOpen: Boolean, onClose: () -> Unit,
    orders: MutableState<List<AdminOrder>>,
    replacements: MutableState<List<ReplacementEntry>>,
    skuCosts: Map<String, Double>,
    skuKgDesi: Map<String, Double>,
    usdEurRate: Double,
    surface: String, border: String, text: String, sub: String, inputBg: String,
    // Set when the Returns & Exchanges tab already picked the customer: skips the search step.
    initialOrder: AdminOrder? = null,
) {
    if (!isOpen) return

    // ── search / pick ──
    var query by remember { mutableStateOf("") }
    var picked by remember { mutableStateOf<AdminOrder?>(null) }
    var detailLoading by remember { mutableStateOf(false) }
    var detailError by remember { mutableStateOf("") }

    // ── form ──
    var name by remember { mutableStateOf("") }
    var addr1 by remember { mutableStateOf("") }
    var addr2 by remember { mutableStateOf("") }
    var city by remember { mutableStateOf("") }
    var state by remember { mutableStateOf("") }
    var zip by remember { mutableStateOf("") }
    var country by remember { mutableStateOf("") }
    var phone by remember { mutableStateOf("") }
    var email by remember { mutableStateOf("") }
    var products by remember { mutableStateOf<List<MsProduct>>(emptyList()) }
    var shipmentType by remember { mutableStateOf("") }       // TYPE_FULL / TYPE_PARTS — no default, must be chosen
    var reason by remember { mutableStateOf("") }             // optional note, saved on the replacement record
    var widthStr by remember { mutableStateOf(DEFAULT_DIM_CM) }
    var lengthStr by remember { mutableStateOf(DEFAULT_DIM_CM) }
    var heightStr by remember { mutableStateOf(DEFAULT_DIM_CM) }
    var weightStr by remember { mutableStateOf("") }
    var fullWeightStr by remember { mutableStateOf("") }      // the original order's weight — used for a full resend

    // ── create ──
    var createBusy by remember { mutableStateOf(false) }
    var createError by remember { mutableStateOf("") }
    var createBlocked by remember { mutableStateOf(false) }   // unclear outcome — never resend blindly
    var createdId by remember { mutableStateOf("") }          // id from the create response
    var sentProducts by remember { mutableStateOf<List<SeCreateProduct>>(emptyList()) }
    var resolving by remember { mutableStateOf(false) }
    var resolveFailed by remember { mutableStateOf(false) }
    var newSeId by remember { mutableStateOf("") }            // confirmed shipEntegraOrderId of the new order
    var newItems by remember { mutableStateOf<List<SeDetailItem>>(emptyList()) }
    var savedMsg by remember { mutableStateOf("") }

    // ── label ──
    var quoting by remember { mutableStateOf(false) }
    var quotes by remember { mutableStateOf<Map<String, Double>>(emptyMap()) }
    var chosen by remember { mutableStateOf("") }
    var labelBusy by remember { mutableStateOf(false) }
    var labelError by remember { mutableStateOf("") }
    var labelResult by remember { mutableStateOf("") }
    var labelUrl by remember { mutableStateOf("") }

    var pidTable by remember { mutableStateOf(PidTable.EMPTY) }
    LaunchedEffect(Unit) { pidTable = loadPidTable() }

    val busy = detailLoading || createBusy || resolving || quoting || labelBusy
    val locked = busy || createBlocked || createdId.isNotEmpty()
    val close = { if (!busy) onClose() }

    val iso2 = country.trim().uppercase()
    val isEu = isEuIso2(iso2)
    val ioss = iossFor(iso2)

    // ── validation (limits from SHIPENTEGRA-API.md, POST /orders) ──
    val nameOk = name.trim().let { it.length in 2..50 && it.split(Regex("\\s+")).size >= 2 }
    val addr1Ok = addr1.trim().length in 1..ADDR_MAX
    val addr2Ok = addr2.trim().length <= ADDR_MAX
    val cityOk = city.trim().length in 1..ADDR_MAX
    val stateOk = state.trim().length <= ADDR_MAX && (iso2 != "US" || state.isNotBlank())
    val zipOk = zip.trim().length in 1..15
    val countryOk = Regex("^[A-Z]{2}$").matches(iso2)
    val phoneOk = phone.trim().length <= 32
    val emailOk = email.isBlank() || (email.trim().length <= 60 && '@' in email)
    val included = products.filter { it.include }
    /** The EU PIDs one product goes out with: the hand edit, else the table row for its SKU + variant, else blank. */
    fun pidOf(p: MsProduct): LabelPid =
        p.pidEdit ?: pidTable.match(p.sku.ifBlank { picked?.sku.orEmpty() }, p.options, picked?.purchaseOption.orEmpty())?.pid ?: LabelPid()
    fun productOk(p: MsProduct) = p.name.isNotBlank() && (p.qty.trim().toIntOrNull() ?: 0) >= 1 &&
        (p.customs.trim().toDoubleOrNull() ?: 0.0) > 0.0 && (!isEu || pidOf(p).complete)
    val productsOk = included.isNotEmpty() && included.all { productOk(it) }
    fun dimOk(s: String) = (s.trim().toIntOrNull() ?: 0) >= 1
    val weightOk = (weightStr.trim().toDoubleOrNull() ?: 0.0) > 0.0
    val typeOk = shipmentType == TYPE_FULL || shipmentType == TYPE_PARTS
    val packageOk = typeOk && dimOk(widthStr) && dimOk(lengthStr) && dimOk(heightStr) && weightOk
    val formOk = nameOk && addr1Ok && addr2Ok && cityOk && stateOk && zipOk && countryOk && phoneOk && emailOk && productsOk && packageOk
    val canCreate = picked != null && formOk && !locked

    fun resetForOrder() {
        detailError = ""; name = ""; addr1 = ""; addr2 = ""; city = ""; state = ""; zip = ""; country = ""
        phone = ""; email = ""; products = emptyList()
        shipmentType = ""; reason = ""; widthStr = DEFAULT_DIM_CM; lengthStr = DEFAULT_DIM_CM; heightStr = DEFAULT_DIM_CM
        weightStr = ""; fullWeightStr = ""
        createError = ""
    }

    // The original order's weight becomes known in two steps (App Info at once, ShipEntegra once the
    // detail loads) — keep it aside and only put it in the field for a full resend.
    fun setFullWeight(kg: Double) {
        fullWeightStr = kg.money()
        if (shipmentType == TYPE_FULL) weightStr = fullWeightStr
    }

    // Prefill from Firestore at once, then overwrite with the live ShipEntegra order (which has the address).
    fun pick(o: AdminOrder) {
        resetForOrder()
        picked = o
        name = o.receiverName; country = orderIso2(o); phone = o.shipToPhone; email = o.shipToEmail
        products = if (o.items.isNotEmpty()) o.items.mapIndexed { i, it ->
            MsProduct(
                key = i, name = it.sku.ifBlank { o.sku }, sku = it.sku.ifBlank { o.sku },
                qty = it.declaredQuantity.coerceAtLeast(1).toString(),
                customs = round2(it.declaredPrice * CUSTOMS_FACTOR).money(), originalValue = it.declaredPrice,
                imageUrl = it.imageUrl, options = it.options
            )
        } else {
            val qty = o.orderQuantity.coerceAtLeast(1)
            val unit = o.customValue / qty
            listOf(MsProduct(key = 0, name = o.sku, sku = o.sku, qty = qty.toString(), customs = round2(unit * CUSTOMS_FACTOR).money(), originalValue = unit))
        }
        // The kg/desi ShipEntegra actually billed the original at (stored by the nightly price update)
        // wins; without it, the SKU table now and the original's declared weight once the detail loads.
        val billedKgDesi = o.kgDesi.takeIf { it > 0.0 }
        (billedKgDesi ?: optionKgDesiFor(o.sku, o.purchaseOption, skuKgDesi) ?: skuKgDesi[costKey(o.sku)]?.takeIf { it > 0.0 })?.let { setFullWeight(it) }

        val seId = seIdOf(o)
        if (seId == null) { detailError = tr("admin_ms_detail_failed"); return }
        detailLoading = true
        MainScope().launch {
            try {
                val (status, body) = splitStatus(fetchShipEntegraOrderDetail(seId).await())
                val g = if (status in 200..299) parseSeDetail(body) else null
                if (g == null) {
                    detailError = "${tr("admin_ms_detail_failed")} (HTTP $status)"
                } else {
                    val st = g.shipTo
                    st.name?.trim()?.takeIf { it.isNotEmpty() }?.let { name = it }
                    val (a1, a2) = splitAddress(st.address1.orEmpty(), st.address2.orEmpty())
                    addr1 = a1; addr2 = a2
                    city = st.city.orEmpty().trim(); state = st.state.orEmpty().trim(); zip = st.postalCode.orEmpty().trim()
                    st.country?.trim()?.uppercase()?.takeIf { it.length == 2 }?.let { country = it }
                    st.phone?.trim()?.takeIf { it.isNotEmpty() }?.let { phone = it }
                    st.email?.trim()?.takeIf { it.isNotEmpty() }?.let { email = it }
                    if (g.items.isNotEmpty()) products = g.items.mapIndexed { i, it ->
                        // Firestore's synced declared value is the customs value the original went out with;
                        // fall back to the ShipEntegra item's own declared / unit price.
                        val fs = o.items.firstOrNull { f -> f.itemId > 0.0 && f.itemId == it.anyId.toDouble() }
                        val orig = fs?.declaredPrice?.takeIf { v -> v > 0.0 } ?: it.declaredPrice.takeIf { v -> v > 0.0 } ?: it.unitPrice
                        val sku = it.sku?.trim().orEmpty().ifEmpty { fs?.sku.orEmpty() }
                        MsProduct(
                            key = i, name = it.name.trim().ifEmpty { sku }, sku = sku,
                            qty = (fs?.declaredQuantity ?: it.quantity).coerceAtLeast(1).toString(),
                            customs = round2(orig * CUSTOMS_FACTOR).money(), originalValue = orig,
                            imageUrl = it.imageUrl.orEmpty().ifEmpty { fs?.imageUrl.orEmpty() },
                            options = fs?.options?.takeIf { l -> l.isNotEmpty() } ?: parseSeOptions(it.options)
                        )
                    }
                    if (billedKgDesi == null) g.weight?.takeIf { it > 0.0 }?.let { setFullWeight(it) }
                }
            } catch (e: Throwable) {
                detailError = "${tr("admin_ms_detail_failed")} (${e.message ?: tr("admin_request_failed")})"
            }
            detailLoading = false
        }
    }

    LaunchedEffect(initialOrder?.id) { initialOrder?.let { if (picked == null) pick(it) } }

    suspend fun fetchQuotes() {
        val l = lengthStr.trim().toDoubleOrNull() ?: 0.0
        val w = widthStr.trim().toDoubleOrNull() ?: 0.0
        val h = heightStr.trim().toDoubleOrNull() ?: 0.0
        val kg = weightStr.trim().toDoubleOrNull() ?: 0.0
        val kgDesi = maxOf(kg, (l * w * h) / 5000.0).money()   // billable weight, as in the shipping calculator
        quoting = true; labelError = ""; quotes = emptyMap(); chosen = ""
        try {
            val carriers = labelCarriersFor(iso2, kgDesi)
            val got = LinkedHashMap<String, Double>()
            for (c in carriers) {
                parseCalcPrice(fetchShipEntegraCalculate(iso2, kgDesi, c).await())?.let { got[c] = it }
            }
            quotes = got
            chosen = pickCheapestCarrier(got, isEu, usdEurRate)
            if (chosen.isEmpty()) labelError = tr("admin_no_price_returned")
        } catch (e: Throwable) {
            labelError = e.message ?: tr("admin_request_failed")
        }
        quoting = false
    }

    // Record the replacement (doc id = the feed's shipEntegraOrderId, so the cron only refreshes its
    // status) and flag the original order — the cron does neither for a doc that already exists.
    suspend fun saveReplacement(seId: String) {
        val o = picked ?: return
        val sku = included.firstOrNull()?.sku?.ifBlank { null } ?: o.sku
        val entry = ReplacementEntry(
            id = seId, month = isoDayOf(o.orderDate).take(7), originalOrderId = o.id,
            receiverName = name.trim(), sku = sku, productCost = skuCosts[costKey(sku)] ?: 0.0,
            trackingNumber = seId, seOrderId = seId, deliveryStatus = "Processing", source = "api",
            reason = reason.trim()
        )
        try {
            fsSaveReplacement(entry)
            replacements.value = replacements.value.filterNot { it.id == entry.id } + entry
            savedMsg = tr("admin_ms_saved_replacement")
        } catch (e: Throwable) {
            savedMsg = "${tr("admin_ms_save_failed")} ${e.message ?: tr("admin_request_failed")}"
        }
    }

    // Read the new order back: its confirmed id + the item ids the label request needs. It can take a
    // moment to show up, so retry a few times.
    suspend fun resolveNewOrder() {
        resolving = true; resolveFailed = false
        var found: SeDetailGeneral? = null
        for (attempt in 0 until 3) {
            if (attempt > 0) delay(2000)
            try {
                val (status, body) = splitStatus(fetchShipEntegraOrderDetail(createdId).await())
                val g = if (status in 200..299) parseSeDetail(body) else null
                if (g != null && g.items.any { it.anyId > 0L }) { found = g; break }
            } catch (_: Throwable) { /* try again */ }
        }
        resolving = false
        val g = found
        if (g == null) { resolveFailed = true; return }
        newSeId = g.shipEntegraOrderId.takeIf { it > 0L }?.toString() ?: createdId
        newItems = g.items.filter { it.anyId > 0L }
        saveReplacement(newSeId)
        fetchQuotes()
    }

    fun createOrder() {
        val o = picked ?: return
        if (!canCreate) return
        val now = Date()
        val stamp = "${now.getFullYear()}${two(now.getMonth() + 1)}${two(now.getDate())}${two(now.getHours())}${two(now.getMinutes())}"
        val sent = included.mapIndexed { i, p ->
            val pid = if (isEu) pidOf(p) else null
            SeCreateProduct(
                name = p.name.trim().take(512),
                quantity = p.qty.trim().toInt(),
                unitPrice = round2(p.customs.trim().toDouble()),
                lineItemKey = "rpl-${i + 1}",
                sku = p.sku.trim().take(64).ifEmpty { null },
                merchantPid = pid?.merchant?.trim(),
                manufacturerPid = pid?.manufacturer?.trim(),
                standardizedPid = pid?.standardized?.trim(),
                imageUrl = p.imageUrl.trim().takeIf { it.isNotEmpty() && it.length <= 255 }
            )
        }
        val req = SeCreateOrderReq(
            vatNumber = ioss.ifEmpty { null },
            orderNumber = "RPL-${seIdOf(o) ?: o.id}-$stamp",
            reference = o.marketplaceOrderId.trim().take(48).ifEmpty { null },
            shipTo = SeCreateShipTo(
                name = name.trim(), address1 = addr1.trim(), address2 = addr2.trim().ifEmpty { null },
                city = city.trim(), state = state.trim().ifEmpty { null }, zipCode = zip.trim(), country = iso2,
                phone = phone.trim().ifEmpty { null }, email = email.trim().ifEmpty { null }
            ),
            products = sent,
            packages = listOf(SeCreatePackage(
                width = widthStr.trim().toInt(), height = heightStr.trim().toInt(), length = lengthStr.trim().toInt(),
                weight = round2(weightStr.trim().toDouble())
            ))
        )
        val body = labelJson.encodeToString(SeCreateOrderReq.serializer(), req)
        createBusy = true; createError = ""
        MainScope().launch {
            try {
                val (status, respBody) = splitStatus(fetchShipEntegraCreateOrder(body).await())
                val failed = Regex(""""status"\s*:\s*"(fail|error)"""").containsMatchIn(respBody) ||
                    Regex(""""success"\s*:\s*false""").containsMatchIn(respBody)
                val id = if (status in 200..299 && !failed) extractCreatedOrderId(respBody) else null
                when {
                    id != null -> { createdId = id; sentProducts = sent }
                    status in 200..299 && !failed -> {   // accepted but no id we recognise — may exist upstream
                        createBlocked = true
                        createError = "${tr("admin_ms_create_unclear")} ${respBody.take(200)}"
                    }
                    status == 504 -> { createBlocked = true; createError = tr("admin_ms_create_unclear") }
                    else -> createError = "${tr("admin_ms_create_failed")}: ${createOrderError(status, respBody)}"
                }
            } catch (e: Throwable) {
                // The browser gave up waiting — the request may still have gone through.
                createBlocked = true
                createError = "${tr("admin_ms_create_unclear")} (${e.message ?: tr("admin_request_failed")})"
            }
            createBusy = false
            if (createdId.isNotEmpty()) resolveNewOrder()
        }
    }

    fun createLabel() {
        if (labelBusy || chosen.isEmpty() || newItems.isEmpty() || labelResult.isNotEmpty()) return
        labelBusy = true; labelError = ""
        MainScope().launch {
            try {
                val items = newItems.mapIndexed { i, it ->
                    val sent = sentProducts.getOrNull(i)
                    SeLabelItemReq(
                        itemId = it.anyId.toDouble(),
                        declaredPrice = sent?.unitPrice ?: it.unitPrice,
                        declaredQuantity = it.quantity.takeIf { q -> q > 0 } ?: (sent?.quantity ?: 1),
                        merchantPid = sent?.merchantPid,
                        manufacturerPid = sent?.manufacturerPid,
                        standardizedPid = sent?.standardizedPid
                    )
                }
                val body = labelJson.encodeToString(
                    SeLabelReq.serializer(),
                    SeLabelReq(orderId = newSeId.toDouble(), specialService = chosen, iossNumber = ioss.ifEmpty { null }, items = items)
                )
                val (status, respBody) = splitStatus(fetchShipEntegraLabel(body).await())
                val parsed = try { adminJson.decodeFromString(SeLabelResp.serializer(), respBody) } catch (_: Throwable) { null }
                val created = status in 200..299 && parsed != null && !parsed.status.equals("fail", ignoreCase = true) &&
                    (parsed.data.success || parsed.data.label.isNotEmpty())
                if (created) {
                    labelResult = parsed!!.data.description.ifEmpty { tr("admin_label_created_ok") }
                    labelUrl = parsed.data.label
                } else {
                    labelError = parseLabelError(respBody) ?: "HTTP $status: ${respBody.take(180)}"
                }
            } catch (e: Throwable) {
                labelError = e.message ?: tr("admin_request_failed")
            }
            labelBusy = false
        }
    }

    // ── candidates: ShipEntegra orders from every month ──
    val q = query.trim()
    val matches = orders.value
        .filter { it.source == "api" && seIdOf(it) != null }
        .filter { o -> q.isEmpty() || listOf(o.receiverName, o.trackingNumber, o.marketplaceOrderId, o.sku).any { it.contains(q, ignoreCase = true) } }
        .sortedByDescending { it.orderDate }
        .take(12)

    val bad = "rgba(239,68,68,0.6)"

    Div({
        style {
            property("position", "fixed"); property("inset", "0")
            property("background", "rgba(0,0,0,0.60)")
            property("z-index", "1100")
            property("display", "flex"); property("align-items", "center"); property("justify-content", "center")
            property("padding", "16px"); property("box-sizing", "border-box")
        }
        onClick { close() }
    }) {
        Div({
            style {
                property("background", surface)
                property("border-radius", "14px")
                property("width", "100%"); property("max-width", "720px")
                property("max-height", "88vh")
                property("display", "flex"); property("flex-direction", "column")
                property("box-shadow", "0 24px 60px rgba(0,0,0,0.35)")
                property("overflow", "hidden")
            }
            onClick { it.stopPropagation() }
        }) {
            // Header
            Div({
                style {
                    property("padding", "18px 20px 14px")
                    property("border-bottom", "1px solid $border")
                    property("display", "flex"); property("align-items", "flex-start"); property("justify-content", "space-between"); property("gap", "12px")
                }
            }) {
                Div {
                    Div({ style { property("font-size", "15px"); property("font-weight", "700"); property("color", text) } }) {
                        Text(tr("admin_ms_title"))
                    }
                    Div({ style { property("font-size", "12px"); property("color", sub); property("margin-top", "2px") } }) {
                        Text(tr("admin_ms_subtitle"))
                    }
                }
                Span({
                    style {
                        property("cursor", if (busy) "not-allowed" else "pointer"); property("font-size", "18px"); property("color", sub)
                        property("line-height", "1"); property("flex-shrink", "0"); property("opacity", "0.7")
                    }
                    onClick { close() }
                }) { Text("✕") }
            }
            // Body
            Div({
                style {
                    property("overflow-y", "auto"); property("padding", "16px 20px 20px")
                    property("display", "flex"); property("flex-direction", "column"); property("gap", "14px")
                }
            }) {
                val o = picked
                if (o == null) {
                    // ── Step 1: pick the order being replaced ──
                    Input(InputType.Text) {
                        value(query); onInput { ev -> query = ev.value }
                        attr("placeholder", tr("admin_ms_search_ph"))
                        msInputStyle(border, inputBg, text, "100%")
                    }
                    if (matches.isEmpty()) {
                        Div({ style { property("font-size", "12px"); property("color", sub) } }) { Text(tr("admin_ms_no_match")) }
                    } else {
                        Div({ style { property("display", "flex"); property("flex-direction", "column"); property("gap", "4px") } }) {
                            matches.forEach { cand ->
                                Div({
                                    style {
                                        property("padding", "8px 10px"); property("border-radius", "8px"); property("cursor", "pointer")
                                        property("border", "1px solid $border"); property("font-size", "12px"); property("color", text)
                                        property("display", "flex"); property("justify-content", "space-between"); property("gap", "8px")
                                    }
                                    onClick { pick(cand) }
                                }) {
                                    Span({ style { property("font-weight", "600") } }) { Text(cand.receiverName) }
                                    Span({ style { property("color", sub) } }) {
                                        Text(listOf(isoDayOf(cand.orderDate), cand.sku.ifBlank { "—" }, orderIso2(cand).ifBlank { cand.country }).joinToString(" · "))
                                    }
                                }
                            }
                        }
                    }
                } else {
                    // ── Step 2: review + create ──
                    Div({ style { property("display", "flex"); property("align-items", "center"); property("gap", "10px"); property("flex-wrap", "wrap"); property("font-size", "13px"); property("color", text) } }) {
                        Span({ style { property("font-weight", "700") } }) { Text(o.receiverName) }
                        Span({ style { property("color", sub) } }) {
                            Text(listOf(isoDayOf(o.orderDate), o.sku.ifBlank { "—" }, "#${seIdOf(o).orEmpty()}").joinToString(" · "))
                        }
                        if (!locked) Span({
                            style { property("cursor", "pointer"); property("color", "#2563eb"); property("font-size", "12px"); property("font-weight", "600") }
                            onClick { picked = null; resetForOrder() }
                        }) { Text(tr("admin_ms_change_order")) }
                    }
                    if (detailLoading) Div({ style { property("font-size", "12px"); property("color", sub) } }) { Text(tr("admin_ms_loading_detail")) }
                    if (detailError.isNotEmpty()) Div({ style { property("font-size", "12px"); property("color", "#f59e0b") } }) { Text("⚠ $detailError") }

                    // Recipient
                    MsSection(tr("admin_ms_section_receiver"), sub)
                    Div({ style { property("display", "grid"); property("grid-template-columns", "repeat(auto-fit, minmax(190px, 1fr))"); property("gap", "10px") } }) {
                        MsField(tr("admin_ms_name"), sub) {
                            Input(InputType.Text) {
                                value(name); onInput { ev -> name = ev.value }
                                if (locked) attr("disabled", "")
                                msInputStyle(if (nameOk) border else bad, inputBg, text, "100%")
                            }
                        }
                        MsField(tr("admin_ms_phone"), sub) {
                            Input(InputType.Text) {
                                value(phone); onInput { ev -> phone = ev.value }
                                if (locked) attr("disabled", "")
                                msInputStyle(if (phoneOk) border else bad, inputBg, text, "100%")
                            }
                        }
                        MsField(tr("admin_ms_email"), sub) {
                            Input(InputType.Text) {
                                value(email); onInput { ev -> email = ev.value }
                                if (locked) attr("disabled", "")
                                msInputStyle(if (emailOk) border else bad, inputBg, text, "100%")
                            }
                        }
                        MsField("${tr("admin_ms_address1")} (${addr1.trim().length}/$ADDR_MAX)", sub) {
                            Input(InputType.Text) {
                                value(addr1); onInput { ev -> addr1 = ev.value }
                                if (locked) attr("disabled", "")
                                msInputStyle(if (addr1Ok) border else bad, inputBg, text, "100%")
                            }
                        }
                        MsField("${tr("admin_ms_address2")} (${addr2.trim().length}/$ADDR_MAX)", sub) {
                            Input(InputType.Text) {
                                value(addr2); onInput { ev -> addr2 = ev.value }
                                if (locked) attr("disabled", "")
                                msInputStyle(if (addr2Ok) border else bad, inputBg, text, "100%")
                            }
                        }
                        MsField(tr("admin_ms_city"), sub) {
                            Input(InputType.Text) {
                                value(city); onInput { ev -> city = ev.value }
                                if (locked) attr("disabled", "")
                                msInputStyle(if (cityOk) border else bad, inputBg, text, "100%")
                            }
                        }
                        MsField(tr("admin_ms_state"), sub) {
                            Input(InputType.Text) {
                                value(state); onInput { ev -> state = ev.value }
                                if (locked) attr("disabled", "")
                                msInputStyle(if (stateOk) border else bad, inputBg, text, "100%")
                            }
                        }
                        MsField(tr("admin_ms_zip"), sub) {
                            Input(InputType.Text) {
                                value(zip); onInput { ev -> zip = ev.value }
                                if (locked) attr("disabled", "")
                                msInputStyle(if (zipOk) border else bad, inputBg, text, "100%")
                            }
                        }
                        MsField(tr("admin_ms_country"), sub) {
                            Input(InputType.Text) {
                                value(country); onInput { ev -> country = ev.value.uppercase().take(2) }
                                if (locked) attr("disabled", "")
                                attr("maxlength", "2")
                                msInputStyle(if (countryOk) border else bad, inputBg, text, "100%")
                            }
                        }
                    }

                    // Products + customs value
                    MsSection(tr("admin_ms_section_products"), sub)
                    Div({ style { property("font-size", "11px"); property("color", sub); property("margin-top", "-8px") } }) { Text(tr("admin_ms_customs_hint")) }
                    Div({ style { property("display", "flex"); property("flex-direction", "column"); property("gap", "8px") } }) {
                        products.forEach { p ->
                            fun update(f: (MsProduct) -> MsProduct) { products = products.map { if (it.key == p.key) f(it) else it } }
                            Div({
                                style {
                                    property("display", "flex"); property("gap", "10px"); property("align-items", "flex-end"); property("flex-wrap", "wrap")
                                    property("border", "1px solid $border"); property("border-radius", "10px"); property("padding", "8px 10px")
                                    if (!p.include) property("opacity", "0.55")
                                }
                            }) {
                                Input(InputType.Checkbox) {
                                    checked(p.include)
                                    onInput { ev -> update { it.copy(include = ev.target.asDynamic().checked as Boolean) } }
                                    if (locked) attr("disabled", "")
                                    style { property("width", "16px"); property("height", "16px"); property("cursor", "pointer"); property("margin-bottom", "8px") }
                                }
                                MsField("${tr("admin_ms_product_name")}${if (p.sku.isNotBlank()) " · ${p.sku}" else ""}", sub, grow = true) {
                                    Input(InputType.Text) {
                                        value(p.name); onInput { ev -> update { it.copy(name = ev.value) } }
                                        if (locked) attr("disabled", "")
                                        msInputStyle(if (!p.include || p.name.isNotBlank()) border else bad, inputBg, text, "100%")
                                    }
                                }
                                MsField(tr("admin_ms_qty"), sub) {
                                    Input(InputType.Text) {
                                        value(p.qty); onInput { ev -> update { it.copy(qty = ev.value) } }
                                        if (locked) attr("disabled", "")
                                        attr("inputmode", "numeric")
                                        msInputStyle(if (!p.include || (p.qty.trim().toIntOrNull() ?: 0) >= 1) border else bad, inputBg, text, "56px")
                                    }
                                }
                                MsField(tr("admin_ms_customs_value"), sub) {
                                    Input(InputType.Text) {
                                        value(p.customs); onInput { ev -> update { it.copy(customs = ev.value) } }
                                        if (locked) attr("disabled", "")
                                        attr("inputmode", "decimal")
                                        msInputStyle(if (!p.include || (p.customs.trim().toDoubleOrNull() ?: 0.0) > 0.0) border else bad, inputBg, text, "90px")
                                    }
                                }
                                if (p.originalValue > 0.0) {
                                    Span({ style { property("font-size", "11px"); property("color", sub); property("margin-bottom", "8px") } }) {
                                        Text("${tr("admin_ms_original_value")}: \$${p.originalValue.money()}")
                                    }
                                }
                                // EU customs PIDs — prefilled from public/pid/pid_skus.csv, editable, as in the Create Label dialog.
                                if (isEu && p.include) {
                                    val pid = pidOf(p)
                                    Div({ style { property("display", "flex"); property("gap", "10px"); property("align-items", "flex-end"); property("flex-wrap", "wrap"); property("flex", "1 1 100%") } }) {
                                        listOf(
                                            Triple("M-PID", pid.merchant) { v: String -> update { it.copy(pidEdit = pidOf(it).copy(merchant = v)) } },
                                            Triple("NS-PID", pid.manufacturer) { v: String -> update { it.copy(pidEdit = pidOf(it).copy(manufacturer = v)) } },
                                            Triple("S-PID", pid.standardized) { v: String -> update { it.copy(pidEdit = pidOf(it).copy(standardized = v)) } }
                                        ).forEach { (label, current, set) ->
                                            MsField(label, sub) {
                                                Input(InputType.Text) {
                                                    value(current); onInput { ev -> set(ev.value) }
                                                    if (locked) attr("disabled", "")
                                                    attr("maxlength", "$PID_MAX")
                                                    msInputStyle(if (current.isNotBlank()) border else bad, inputBg, text, if (label == "S-PID") "60px" else "150px")
                                                }
                                            }
                                        }
                                        if (!pid.complete || p.pidEdit == null) {
                                            Span({ style { property("font-size", "11px"); property("color", if (pid.complete) "#10b981" else "#ef4444"); property("margin-bottom", "8px") } }) {
                                                Text(if (pid.complete) tr("admin_label_pid_from_table") else tr("admin_label_pid_not_found"))
                                            }
                                        }
                                    }
                                }
                            }
                        }
                    }

                    // Package
                    MsSection(tr("admin_ms_section_package"), sub)
                    Div({ style { property("display", "flex"); property("flex-wrap", "wrap"); property("gap", "10px"); property("align-items", "flex-end") } }) {
                        MsField(tr("admin_ms_type"), sub) {
                            Select({
                                onInput { ev ->
                                    val v = ev.target.asDynamic().value as String
                                    shipmentType = v
                                    // Full resend → the original weight; missing parts → blank, the admin types it.
                                    weightStr = if (v == TYPE_FULL) fullWeightStr else ""
                                }
                                if (locked) attr("disabled", "")
                                msSelectStyle(if (typeOk) border else bad, inputBg, text)
                            }) {
                                listOf(
                                    "" to tr("admin_ms_type_choose"),
                                    TYPE_FULL to tr("admin_ms_type_full"),
                                    TYPE_PARTS to tr("admin_ms_type_parts")
                                ).forEach { (v, label) ->
                                    Option(v, { if (v == shipmentType) attr("selected", "selected") }) { Text(label) }
                                }
                            }
                        }
                        when (shipmentType) {
                            TYPE_FULL -> Span({ style { property("font-size", "11px"); property("color", sub); property("margin-bottom", "8px") } }) {
                                Text(tr("admin_ms_type_full_hint"))
                            }
                            TYPE_PARTS -> Span({ style { property("font-size", "11px"); property("color", "#f59e0b"); property("font-weight", "600"); property("margin-bottom", "8px") } }) {
                                Text("⚠ ${tr("admin_ms_type_parts_hint")}")
                            }
                        }
                    }
                    Div({ style { property("display", "flex") } }) {
                        MsField(tr("admin_rp_reason"), sub, grow = true) {
                            Input(InputType.Text) {
                                value(reason); onInput { ev -> reason = ev.value }
                                if (locked) attr("disabled", ""); attr("placeholder", tr("admin_rp_reason_ph"))
                                msInputStyle(border, inputBg, text, "100%")
                            }
                        }
                    }
                    Div({ style { property("display", "flex"); property("flex-wrap", "wrap"); property("gap", "10px"); property("align-items", "flex-end") } }) {
                        MsField(tr("admin_shipcalc_width"), sub) {
                            Input(InputType.Text) {
                                value(widthStr); onInput { ev -> widthStr = ev.value }
                                if (locked) attr("disabled", ""); attr("inputmode", "numeric")
                                msInputStyle(if (dimOk(widthStr)) border else bad, inputBg, text, "70px")
                            }
                        }
                        MsField(tr("admin_shipcalc_length"), sub) {
                            Input(InputType.Text) {
                                value(lengthStr); onInput { ev -> lengthStr = ev.value }
                                if (locked) attr("disabled", ""); attr("inputmode", "numeric")
                                msInputStyle(if (dimOk(lengthStr)) border else bad, inputBg, text, "70px")
                            }
                        }
                        MsField(tr("admin_shipcalc_height"), sub) {
                            Input(InputType.Text) {
                                value(heightStr); onInput { ev -> heightStr = ev.value }
                                if (locked) attr("disabled", ""); attr("inputmode", "numeric")
                                msInputStyle(if (dimOk(heightStr)) border else bad, inputBg, text, "70px")
                            }
                        }
                        MsField(tr("admin_shipcalc_weight"), sub) {
                            Input(InputType.Text) {
                                value(weightStr); onInput { ev -> weightStr = ev.value }
                                // Nothing to weigh until the shipment type says what is being sent.
                                if (locked || !typeOk) attr("disabled", ""); attr("inputmode", "decimal")
                                msInputStyle(if (weightOk || !typeOk) border else bad, inputBg, text, "70px")
                            }
                        }
                        if (ioss.isNotEmpty()) {
                            Span({ style { property("font-size", "12px"); property("color", sub); property("margin-bottom", "7px") } }) {
                                Text("${tr("admin_ms_ioss")}: $ioss")
                            }
                        }
                    }

                    // Create
                    if (createdId.isEmpty()) {
                        Div({ style { property("display", "flex"); property("align-items", "center"); property("gap", "12px"); property("flex-wrap", "wrap") } }) {
                            Button({
                                style {
                                    property("background", if (!canCreate) "#6b7280" else "linear-gradient(135deg, #7c3aed 0%, #6d28d9 100%)")
                                    property("color", "white"); property("border", "none"); property("border-radius", "8px")
                                    property("padding", "9px 18px"); property("font-size", "13px"); property("font-weight", "600")
                                    property("cursor", if (!canCreate) "not-allowed" else "pointer"); property("font-family", "inherit")
                                }
                                onClick { createOrder() }
                            }) { Text(if (createBusy) tr("admin_ms_creating") else tr("admin_ms_btn_create")) }
                            if (!formOk && !detailLoading) {
                                Span({ style { property("font-size", "12px"); property("color", "#f59e0b") } }) { Text(tr("admin_ms_invalid")) }
                            }
                        }
                    }
                    if (createError.isNotEmpty()) {
                        Div({ style { property("font-size", "12px"); property("color", "#ef4444"); property("word-break", "break-word") } }) { Text(createError) }
                    }

                    // ── Step 3: created → read back, record, label ──
                    if (createdId.isNotEmpty()) {
                        Div({ style { property("font-size", "13px"); property("color", "#10b981"); property("font-weight", "700") } }) {
                            Text("✓ ${tr("admin_ms_created")} · ${tr("admin_ms_se_order")} #${newSeId.ifEmpty { createdId }}")
                        }
                        if (resolving) Div({ style { property("font-size", "12px"); property("color", sub) } }) { Text(tr("admin_ms_resolving")) }
                        if (resolveFailed) {
                            Div({ style { property("display", "flex"); property("align-items", "center"); property("gap", "10px"); property("font-size", "12px"); property("color", "#f59e0b") } }) {
                                Text("⚠ ${tr("admin_ms_resolve_failed")}")
                                Span({
                                    style { property("cursor", "pointer"); property("color", "#2563eb"); property("font-weight", "600") }
                                    onClick { if (!busy) MainScope().launch { resolveNewOrder() } }
                                }) { Text(tr("admin_ms_btn_retry")) }
                            }
                        }
                        if (savedMsg.isNotEmpty()) Div({ style { property("font-size", "12px"); property("color", sub) } }) { Text(savedMsg) }

                        if (newItems.isNotEmpty()) {
                            MsSection(tr("admin_ms_section_label"), sub)
                            if (quoting) Div({ style { property("font-size", "12px"); property("color", sub) } }) { Text("${tr("admin_calculating_word")}…") }
                            if (quotes.isNotEmpty()) {
                                val chosenPrice = quotes[chosen]
                                Div({ style { property("display", "flex"); property("gap", "12px"); property("align-items", "center"); property("flex-wrap", "wrap"); property("font-size", "12px") } }) {
                                    quotes.entries.sortedBy { it.value }.forEach { (carrier, price) ->
                                        val isChosen = carrier == chosen
                                        val diff = if (!isChosen) chosenPrice?.let { price - it }?.takeIf { it > 0.0 } else null
                                        Span({
                                            style {
                                                property("font-weight", if (isChosen) "700" else "400")
                                                property("color", if (isChosen) "#10b981" else sub)
                                                property("cursor", if (labelResult.isEmpty()) "pointer" else "default")
                                            }
                                            attr("title", tr("admin_ms_pick_carrier"))
                                            onClick { if (labelResult.isEmpty() && !labelBusy) chosen = carrier }
                                        }) {
                                            Text("${carrierLabel(carrier)}: \$${price.money()}")
                                            if (diff != null) Span({ style { property("color", "#f59e0b"); property("font-weight", "600") } }) { Text(" (+\$${diff.money()})") }
                                        }
                                    }
                                }
                                if (isEu && (quotes.containsKey(SE_CARRIER_FEDEX) || quotes.containsKey(SE_CARRIER_EXPRESS))) {
                                    Div({ style { property("font-size", "10px"); property("color", sub) } }) { Text(tr("admin_label_eu_fedex_note")) }
                                }
                            }
                            if (labelResult.isEmpty()) {
                                Div({ style { property("display", "flex"); property("align-items", "center"); property("gap", "12px"); property("flex-wrap", "wrap") } }) {
                                    Button({
                                        style {
                                            property("background", "transparent"); property("color", text)
                                            property("border", "1px solid $border"); property("border-radius", "8px")
                                            property("padding", "8px 14px"); property("font-size", "13px"); property("font-weight", "600")
                                            property("cursor", if (busy) "not-allowed" else "pointer"); property("font-family", "inherit")
                                        }
                                        onClick { if (!busy) MainScope().launch { fetchQuotes() } }
                                    }) { Text(tr("admin_ms_btn_quote")) }
                                    val canLabel = chosen.isNotEmpty() && !busy
                                    Button({
                                        style {
                                            property("background", if (!canLabel) "#6b7280" else "linear-gradient(135deg, #db2777 0%, #be185d 100%)")
                                            property("color", "white"); property("border", "none"); property("border-radius", "8px")
                                            property("padding", "9px 18px"); property("font-size", "13px"); property("font-weight", "600")
                                            property("cursor", if (!canLabel) "not-allowed" else "pointer"); property("font-family", "inherit")
                                        }
                                        onClick { if (canLabel) createLabel() }
                                    }) {
                                        Text(if (labelBusy) tr("admin_working_ellipsis") else "${tr("admin_btn_create_labels")}${if (chosen.isNotEmpty()) " · ${carrierLabel(chosen)}" else ""}")
                                    }
                                }
                            } else {
                                Div({ style { property("display", "flex"); property("align-items", "center"); property("gap", "12px"); property("flex-wrap", "wrap") } }) {
                                    Span({ style { property("font-size", "12px"); property("color", "#10b981"); property("font-weight", "600") } }) { Text("✓ $labelResult") }
                                    if (labelUrl.isNotEmpty()) {
                                        A(
                                            href = labelUrl,
                                            attrs = {
                                                attr("target", "_blank"); attr("rel", "noopener noreferrer")
                                                style { property("font-size", "12px"); property("color", "#2563eb"); property("text-decoration", "none"); property("font-weight", "600") }
                                            }
                                        ) { Text(tr("admin_label_open_pdf")) }
                                    }
                                    Button({
                                        style {
                                            property("background", "transparent"); property("color", text); property("border", "1px solid $border")
                                            property("border-radius", "8px"); property("padding", "7px 14px"); property("font-size", "12px")
                                            property("font-weight", "600"); property("cursor", "pointer"); property("font-family", "inherit")
                                        }
                                        onClick {
                                            val sku = products.firstOrNull { it.include }?.sku.orEmpty().ifEmpty { picked?.sku.orEmpty() }
                                            printBarcodeSlips(listOf(BarcodeSlip(newSeId, chosen, iso2, name.trim(), sku)))
                                        }
                                    }) { Text(tr("admin_print_barcodes")) }
                                }
                            }
                            if (labelError.isNotEmpty()) {
                                Div({ style { property("font-size", "12px"); property("color", "#ef4444"); property("word-break", "break-word") } }) { Text(labelError) }
                            }
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun MsSection(title: String, sub: String) {
    Div({
        style {
            property("font-size", "11px"); property("font-weight", "700"); property("color", sub)
            property("text-transform", "uppercase"); property("letter-spacing", "0.04em"); property("margin-top", "4px")
        }
    }) { Text(title) }
}

@Composable
private fun MsField(labelText: String, sub: String, grow: Boolean = false, content: @Composable () -> Unit) {
    Div({
        style {
            property("display", "flex"); property("flex-direction", "column"); property("gap", "3px")
            if (grow) { property("flex", "1 1 200px"); property("min-width", "0") }
        }
    }) {
        Span({ style { property("font-size", "11px"); property("color", sub) } }) { Text(labelText) }
        content()
    }
}

private fun org.jetbrains.compose.web.attributes.AttrsScope<org.w3c.dom.HTMLSelectElement>.msSelectStyle(
    borderColor: String, inputBg: String, text: String
) {
    style {
        property("border", "1px solid $borderColor"); property("border-radius", "6px")
        property("padding", "6px 8px"); property("font-size", "12px"); property("min-width", "170px")
        property("box-sizing", "border-box")
        property("background", inputBg); property("color", text); property("outline", "none"); property("font-family", "inherit")
    }
}

private fun org.jetbrains.compose.web.attributes.AttrsScope<org.w3c.dom.HTMLInputElement>.msInputStyle(
    borderColor: String, inputBg: String, text: String, width: String
) {
    style {
        property("border", "1px solid $borderColor"); property("border-radius", "6px")
        property("padding", "6px 8px"); property("font-size", "12px"); property("width", width)
        property("box-sizing", "border-box")
        property("background", inputBg); property("color", text); property("outline", "none"); property("font-family", "inherit")
    }
}
