package com.orderpanel.pages.admin

import androidx.compose.runtime.*
import com.orderpanel.api.serverCall
import com.orderpanel.strings.tr
import kotlinx.coroutines.launch
import org.jetbrains.compose.web.attributes.InputType
import org.jetbrains.compose.web.attributes.value
import org.jetbrains.compose.web.dom.*

// The Create Label dialog (port of AhrarWood's Create Label flow in Admin.kt). For each picked ShipEntegra
// order: country + billable kg/desi (prefilled from the SKU setting, or the mean of earlier same-product
// shipments), every candidate service quoted through /api/ship-entegra-calculate, the cheapest pre-selected
// (EU FedEx/Express surcharges included), then the label bought through /api/ship-entegra-label.
//
// Never resent: a label request registers the customs charges upstream on receipt, so a failed or timed-out
// one is retried only by the seller, and "retry" re-quotes and avoids the service that just failed.
// AhrarWood hard-coded its GTIP, content text, IOSS numbers and per-SKU weights; here they are the seller's
// own settings (ShopSettings), prefilled and saved back when changed.

private const val SE_FEDEX = "shipentegra-fedex"
private const val SE_EXPRESS = "shipentegra-express"
private const val SE_WW_STD = "shipentegra-worldwide-standard"
private const val SE_WIDECT = "shipentegra-widect"
private const val SE_UPS_EXPRESS = "shipentegra-ups-ekspress"
private const val SE_SMART_EXPRESS = "shipentegra-smart-express"
private const val SMART_EXPRESS_MAX_KG_DESI = 1.0
private const val INSURANCE_MIN_USD = 100.0
// FedEx's fixed EUR surcharges on every EU parcel (handling + DDP), not in ShipEntegra's quote. Express also
// ships EU parcels via FedEx, so both are weighted up before comparing.
private const val EU_FEDEX_EXTRA_EUR = 1.5 + 5.25

private val EU_ISO2 = setOf("AT", "BE", "BG", "HR", "CY", "CZ", "DK", "EE", "FI", "FR", "DE", "GR", "HU", "IE", "IT", "LV", "LT", "LU", "MT", "NL", "PL", "PT", "RO", "SK", "SI", "ES", "SE")
internal fun isEuIso2(c: String) = c.trim().uppercase() in EU_ISO2
private fun isUkIso2(c: String) = c.trim().uppercase() in setOf("GB", "UK")
private fun isSgIso2(c: String) = c.trim().uppercase() == "SG"

internal fun orderIso2(o: AdminOrder): String = when {
    o.countryCode.length == 2 -> o.countryCode.uppercase()
    o.country == "US" -> "US"
    o.country == "UK" -> "GB"
    o.country == "Canada" -> "CA"
    else -> ""
}

/** The services a label to [iso2] at [kgDesi] is quoted for: FedEx + Express everywhere, plus per region. */
internal fun labelCarriersFor(iso2: String, kgDesi: String): List<String> = listOf(SE_FEDEX, SE_EXPRESS) + when {
    isEuIso2(iso2) -> listOf(SE_WW_STD, SE_WIDECT)
    iso2.trim().uppercase() == "US" -> {
        val kd = kgDesi.trim().replace(',', '.').toDoubleOrNull()
        if (kd != null && kd > 0.0 && kd <= SMART_EXPRESS_MAX_KG_DESI) listOf(SE_SMART_EXPRESS) else emptyList()
    }
    else -> listOf(SE_UPS_EXPRESS)
}

internal fun pickCheapestCarrier(quotes: Map<String, Double>, isEu: Boolean, usdPerEur: Double): String =
    quotes.entries.minByOrNull { (c, p) -> if ((c == SE_FEDEX || c == SE_EXPRESS) && isEu && usdPerEur > 0.0) p + EU_FEDEX_EXTRA_EUR * usdPerEur else p }?.key ?: ""

/** The all-in price (`data.totalPrice`, incl. fuel surcharge) of a /tools/calculate answer, or null. */
internal fun parseCalcPrice(body: String): Double? =
    runCatching { (JSON.parse<dynamic>(body).data.totalPrice as Number).toDouble() }.getOrNull()?.takeIf { it > 0.0 }

internal suspend fun quoteCarrier(iso2: String, kgDesi: String, carrier: String): Double? {
    val res = serverCall("ship-entegra-calculate?country=${iso2.uppercase()}&kgDesi=${kgDesi.replace(',', '.')}&seCarrier=$carrier")
    return if (res.ok) parseCalcPrice(res.body) else null
}

/** Mean billed kg/desi of earlier shipments of the same SKU + option + quantity, and how many it rests on. */
internal data class KgDesiSuggestion(val kgDesi: Double, val samples: Int)

private fun productKey(o: AdminOrder) = "${o.sku.trim().uppercase()}|${o.purchaseOption.trim().lowercase().replace(Regex("\\s+"), " ")}|${o.orderQuantity}"

internal fun suggestedKgDesi(targets: List<AdminOrder>, all: List<AdminOrder>): Map<String, KgDesiSuggestion> {
    val byKey = all.filter { it.kgDesi > 0.0 && it.sku.isNotBlank() }.groupBy { productKey(it) }
    return targets.mapNotNull { o ->
        val samples = byKey[productKey(o)]?.filter { it.id != o.id }.orEmpty()
        if (samples.isEmpty()) null else o.id to KgDesiSuggestion(samples.sumOf { it.kgDesi } / samples.size, samples.size)
    }.toMap()
}

internal data class LabelPid(val merchant: String = "", val manufacturer: String = "", val standardized: String = "") {
    val complete get() = merchant.isNotBlank() && manufacturer.isNotBlank() && standardized.isNotBlank()
}

/** Hand-entered line item, for an order synced without items. */
private data class ItemDraft(val key: Int, val itemId: String = "", val price: String = "", val qty: String = "1") {
    fun toItem(): AdminOrderItem? {
        val id = itemId.trim().toDoubleOrNull() ?: return null
        val p = price.trim().replace(',', '.').toDoubleOrNull() ?: return null
        val q = qty.trim().toIntOrNull() ?: return null
        return if (id > 0.0 && p > 0.0 && q >= 1) AdminOrderItem(itemId = id, declaredPrice = p, declaredQuantity = q) else null
    }
}

private data class LabelRow(
    val orderId: String,
    val seOrderId: String,
    val receiver: String,
    val sku: String,
    val option: String,
    val iso2: String,
    val kgDesi: String,
    val suggested: KgDesiSuggestion?,
    val items: List<AdminOrderItem>,
    val drafts: List<ItemDraft>,
    val ioss: String,
    val pids: Map<Int, LabelPid> = emptyMap(),
    val isOffsideAd: Boolean,
    val calculating: Boolean = false,
    val quotes: Map<String, Double> = emptyMap(),
    val chosen: String = "",
    val error: String = "",
    val creating: Boolean = false,
    val result: String = "",
    val labelUrl: String = "",
    val insured: Boolean = false,
) {
    val isEu get() = isEuIso2(iso2)
    val needsIoss get() = isEu || isUkIso2(iso2) || isSgIso2(iso2)
    val ready get() = result.isEmpty() && iso2.length == 2 && (kgDesi.replace(',', '.').toDoubleOrNull() ?: 0.0) > 0.0
    val effectiveItems: List<AdminOrderItem> get() = if (items.isNotEmpty()) items else drafts.mapNotNull { it.toItem() }
    val goodsValue get() = effectiveItems.sumOf { it.declaredPrice * it.declaredQuantity }
    val canInsure get() = goodsValue > INSURANCE_MIN_USD
    val pidsComplete get() = !isEu || effectiveItems.indices.all { pids[it]?.complete == true }
    val canCreate get() = result.isEmpty() && chosen.isNotEmpty() && effectiveItems.isNotEmpty() && seOrderId.all { it.isDigit() } && seOrderId.isNotEmpty()
    val blockReason: String? get() = when {
        chosen.isEmpty() -> null
        effectiveItems.isEmpty() -> tr("admin_label_block_items")
        seOrderId.isEmpty() || !seOrderId.all { it.isDigit() } -> tr("admin_label_block_se_id")
        else -> null
    }
}

private fun iossForSettings(iso2: String, s: ShopSettings) = when {
    isEuIso2(iso2) -> s.iossEu
    isUkIso2(iso2) -> s.iossUk
    isSgIso2(iso2) -> s.iossSg
    else -> ""
}

/**
 * Open with [picked] orders (ShipEntegra, no label yet). [settings] supplies the defaults; changed GTIP /
 * content / IOSS / per-SKU kg-desi are saved back through [onSettingsChanged] when labels are bought.
 */
@Composable
internal fun CreateLabelDialog(
    picked: List<AdminOrder>,
    orders: MutableState<List<AdminOrder>>,
    settings: ShopSettings,
    onSettingsChanged: (ShopSettings) -> Unit,
    onClose: () -> Unit,
) {
    val scope = rememberCoroutineScope()
    var content by remember { mutableStateOf(settings.labelContent) }
    var gtip by remember { mutableStateOf(settings.labelGtip) }
    var busy by remember { mutableStateOf(false) }
    var message by remember { mutableStateOf("") }
    var rows by remember {
        val suggestions = suggestedKgDesi(picked, orders.value)
        mutableStateOf(picked.map { o ->
            val iso = orderIso2(o)
            val cfgKg = settings.skuKgDesi[o.sku.trim()]?.takeIf { it > 0.0 && o.orderQuantity == 1 }
            LabelRow(
                orderId = o.id, seOrderId = o.seOrderId.ifEmpty { o.trackingNumber }, receiver = o.receiverName, sku = o.sku,
                option = displayPurchaseOption(o), iso2 = iso, kgDesi = (cfgKg ?: suggestions[o.id]?.kgDesi)?.money() ?: "",
                suggested = suggestions[o.id], items = o.items, drafts = if (o.items.isEmpty()) listOf(ItemDraft(0)) else emptyList(),
                ioss = iossForSettings(iso, settings), isOffsideAd = o.isOffsideAd,
            )
        })
    }
    fun upd(id: String, f: (LabelRow) -> LabelRow) { rows = rows.map { if (it.orderId == id) f(it) else it } }

    suspend fun quote(id: String, avoid: String = "") {
        val cur = rows.firstOrNull { it.orderId == id } ?: return
        if (!cur.ready) return
        upd(id) { it.copy(calculating = true, error = "", chosen = "", quotes = emptyMap()) }
        val quotes = LinkedHashMap<String, Double>()
        for (c in labelCarriersFor(cur.iso2, cur.kgDesi)) quoteCarrier(cur.iso2, cur.kgDesi, c)?.let { quotes[c] = it }
        val chosen = pickCheapestCarrier(quotes.filterKeys { it != avoid }, cur.isEu, settings.usdPerEur)
            .ifEmpty { pickCheapestCarrier(quotes, cur.isEu, settings.usdPerEur) }
        upd(id) { it.copy(calculating = false, quotes = quotes, chosen = chosen, error = if (chosen.isEmpty()) tr("admin_no_price_returned") else "") }
    }

    /** true = created, false = failed, null = not ready (nothing sent). */
    suspend fun create(id: String): Boolean? {
        val cur = rows.firstOrNull { it.orderId == id } ?: return null
        if (!cur.canCreate) return null
        upd(id) { it.copy(creating = true, error = "") }
        val items = cur.effectiveItems.mapIndexed { i, it ->
            val pid = if (cur.isEu) cur.pids[i] else null
            js("({})").also { o ->
                o.itemId = it.itemId; o.declaredPrice = it.declaredPrice; o.declaredQuantity = it.declaredQuantity
                if (gtip.isNotBlank()) o.gtip = gtip.trim()
                pid?.merchant?.trim()?.takeIf { v -> v.isNotEmpty() }?.let { v -> o.merchantPid = v }
                pid?.manufacturer?.trim()?.takeIf { v -> v.isNotEmpty() }?.let { v -> o.manufacturerPid = v }
                pid?.standardized?.trim()?.takeIf { v -> v.isNotEmpty() }?.let { v -> o.standardizedPid = v }
            }
        }.toTypedArray()
        val req: dynamic = js("({})")
        req.orderId = cur.seOrderId.toDouble(); req.specialService = cur.chosen; req.verpackg = 2
        req.insurance = cur.insured && cur.canInsure; req.content = content.trim().ifEmpty { "goods" }
        req.weight = 1; req.currency = "USD"; req.items = items
        if (cur.needsIoss && cur.ioss.isNotBlank()) req.iossNumber = cur.ioss.trim()
        val res = serverCall("ship-entegra-label", "POST", JSON.stringify(req))
        val parsed: dynamic = runCatching { JSON.parse<dynamic>(res.body) }.getOrNull()
        val created = res.ok && parsed != null && (parsed.status as? String)?.equals("fail", true) != true &&
            ((parsed.data?.success as? Boolean) == true || ((parsed.data?.label as? String) ?: "").isNotEmpty())
        return if (created) {
            val stored = orders.value.firstOrNull { it.id == cur.orderId }
            if (stored != null) {
                val updated = stored.copy(labelCarrier = cur.chosen, items = if (stored.items.isEmpty()) cur.effectiveItems else stored.items)
                // Local first: the label exists whether or not the save works, and must not be bought twice.
                orders.value = orders.value.map { if (it.id == updated.id) updated else it }
                try { fsUpdateOrder(updated) } catch (e: Throwable) { console.error("label saved upstream, order not updated: ${e.message}") }
            }
            upd(id) { it.copy(creating = false, result = (parsed.data?.description as? String)?.ifEmpty { null } ?: tr("admin_label_created_ok"), labelUrl = (parsed.data?.label as? String) ?: "") }
            true
        } else {
            val err = runCatching { (parsed.data[0].description as? String) ?: (parsed.data[0].message as? String) }.getOrNull()
                ?: if (res.status == 504) tr("admin_err_upstream_timeout") else if (!res.ok) serverError(res) else "HTTP ${res.status}"
            upd(id) { it.copy(creating = false, error = err) }
            false
        }
    }

    fun persistDefaults() {
        val kg = settings.skuKgDesi.toMutableMap()
        rows.filter { it.result.isNotEmpty() && it.sku.isNotBlank() && it.effectiveItems.sumOf { i -> i.declaredQuantity } == 1 }
            .forEach { r -> r.kgDesi.replace(',', '.').toDoubleOrNull()?.takeIf { it > 0.0 }?.let { v -> if (r.sku.trim() !in kg) kg[r.sku.trim()] = v } }
        val eu = rows.firstOrNull { it.isEu && it.ioss.isNotBlank() }?.ioss ?: settings.iossEu
        val uk = rows.firstOrNull { isUkIso2(it.iso2) && it.ioss.isNotBlank() }?.ioss ?: settings.iossUk
        val sg = rows.firstOrNull { isSgIso2(it.iso2) && it.ioss.isNotBlank() }?.ioss ?: settings.iossSg
        val next = settings.copy(labelContent = content.trim(), labelGtip = gtip.trim(), iossEu = eu, iossUk = uk, iossSg = sg, skuKgDesi = kg)
        if (next != settings) onSettingsChanged(next)
    }

    val readyCount = rows.count { it.ready }
    val creatable = rows.count { it.canCreate }
    val inputCss: org.jetbrains.compose.web.css.StyleScope.(Boolean) -> Unit = { ok ->
        property("border", "1px solid ${if (ok) P.border else "rgba(239,68,68,0.6)"}"); property("border-radius", "6px"); property("padding", "5px 8px")
        property("font-size", "12px"); property("background", P.input); property("color", P.text); property("outline", "none"); property("font-family", "inherit")
    }

    Div({
        style { property("position", "fixed"); property("inset", "0"); property("background", "rgba(0,0,0,0.65)"); property("z-index", "9600"); property("display", "flex"); property("align-items", "center"); property("justify-content", "center"); property("padding", "16px"); property("box-sizing", "border-box") }
        onClick { if (!busy) onClose() }
    }) {
        Div({
            style { property("background", P.surface); property("color", P.text); property("border", "1px solid ${P.border}"); property("border-radius", "14px"); property("width", "100%"); property("max-width", "680px"); property("max-height", "88vh"); property("display", "flex"); property("flex-direction", "column"); property("overflow", "hidden"); property("font-family", ORDERS_FONT) }
            onClick { it.stopPropagation() }
        }) {
            // Header
            Div({ style { property("padding", "18px 20px 14px"); property("border-bottom", "1px solid ${P.border}"); property("display", "flex"); property("justify-content", "space-between"); property("gap", "12px") } }) {
                Div {
                    Div({ style { property("font-size", "15px"); property("font-weight", "700") } }) { Text(tr("admin_label_title")) }
                    Div({ style { property("font-size", "12px"); property("color", P.sub); property("margin-top", "2px") } }) { Text("${rows.size} ${tr("admin_label_order_count")}") }
                }
                Span({ style { property("cursor", if (busy) "not-allowed" else "pointer"); property("font-size", "18px"); property("color", P.sub) }; onClick { if (!busy) onClose() } }) { Text("✕") }
            }
            // Body
            Div({ style { property("overflow-y", "auto"); property("padding", "12px 20px 16px"); property("display", "flex"); property("flex-direction", "column"); property("gap", "10px") } }) {
                // Shop-wide label fields
                Div({ style { property("display", "flex"); property("flex-wrap", "wrap"); property("gap", "8px 14px"); property("align-items", "center"); property("font-size", "11px"); property("color", P.sub) } }) {
                    Text(tr("admin_label_content"))
                    Input(InputType.Text) { value(content); onInput { content = it.value }; attr("placeholder", tr("admin_label_content_ph")); style { inputCss(content.isNotBlank()); property("width", "190px") } }
                    Text("GTIP / HS")
                    Input(InputType.Text) { value(gtip); onInput { gtip = it.value.filter { c -> c.isDigit() } }; attr("placeholder", "4421999400"); attr("inputmode", "numeric"); style { inputCss(gtip.isNotBlank()); property("width", "120px") } }
                }
                if (rows.isEmpty()) Div({ style { property("color", P.sub); property("font-size", "13px"); property("text-align", "center"); property("padding", "24px 0") } }) { Text(tr("admin_label_nothing")) }
                rows.forEach { row ->
                    val kgOk = (row.kgDesi.replace(',', '.').toDoubleOrNull() ?: 0.0) > 0.0
                    val qty = row.effectiveItems.sumOf { it.declaredQuantity }
                    Div({
                        style {
                            property("border", "1px solid ${when { row.error.isNotEmpty() -> "rgba(239,68,68,0.5)"; row.chosen.isNotEmpty() -> "rgba(16,185,129,0.5)"; else -> P.border }}")
                            property("border-radius", "10px"); property("padding", "10px 12px"); property("display", "flex"); property("flex-direction", "column"); property("gap", "8px"); property("position", "relative")
                        }
                    }) {
                        if (row.error.isNotEmpty() && row.ready && !row.creating && !row.calculating) {
                            Button({
                                style { property("position", "absolute"); property("top", "8px"); property("right", "10px"); property("background", "#ef4444"); property("color", "white"); property("border", "none"); property("border-radius", "6px"); property("padding", "4px 10px"); property("font-size", "12px"); property("font-weight", "600"); property("cursor", "pointer") }
                                onClick { if (!busy) { busy = true; message = ""; scope.launch { quote(row.orderId, avoid = row.chosen); busy = false } } }
                            }) { Text(tr("admin_label_retry")) }
                        }
                        Div({ style { property("display", "flex"); property("align-items", "center"); property("gap", "8px"); property("flex-wrap", "wrap") } }) {
                            Span({ style { property("font-size", "16px") } }) { Text(countryFlag(row.iso2, "")) }
                            Span({ style { property("font-size", "13px"); property("font-weight", "700") } }) { Text(row.receiver.ifEmpty { "—" }) }
                            if (row.isOffsideAd) OrdersBadge(tr("admin_flag_ad"), P.info, P.infoBg, tr("admin_label_ad_tip"))
                            if (row.sku.isNotEmpty()) OrdersBadge(row.sku, P.sub, P.head)
                            if (row.option.isNotEmpty()) Span({ style { property("font-size", "11px"); property("color", P.info) } }) { Text(row.option) }
                            if (qty > 1) OrdersBadge("× $qty", P.risk, P.riskBg)
                        }
                        if (qty > 1) Div({ style { property("font-size", "11px"); property("font-weight", "600"); property("color", P.risk) } }) { Text("⚠ ${tr("admin_label_multi_qty_warn")}") }
                        LabelRemoteAreaWarning(row.seOrderId, row.iso2)
                        Div({ style { property("display", "flex"); property("align-items", "center"); property("gap", "8px"); property("flex-wrap", "wrap"); property("font-size", "11px"); property("color", P.sub) } }) {
                            Text(tr("admin_label_country"))
                            Input(InputType.Text) {
                                value(row.iso2); onInput { ev -> val nv = ev.value.uppercase().take(2); upd(row.orderId) { it.copy(iso2 = nv, ioss = it.ioss.ifBlank { iossForSettings(nv, settings) }) } }
                                attr("placeholder", "US"); attr("maxlength", "2"); style { inputCss(row.iso2.length == 2); property("width", "46px"); property("text-transform", "uppercase") }
                            }
                            Text("kg/Desi")
                            Input(InputType.Text) { value(row.kgDesi); onInput { ev -> upd(row.orderId) { it.copy(kgDesi = ev.value) } }; attr("inputmode", "decimal"); attr("placeholder", "1.5"); style { inputCss(kgOk); property("width", "76px") } }
                            row.suggested?.let { sg ->
                                Span({
                                    attr("title", tr("admin_label_suggested_kgdesi_hint"))
                                    onClick { upd(row.orderId) { it.copy(kgDesi = sg.kgDesi.money()) } }
                                    style { property("cursor", "pointer"); property("border", "1px dashed ${P.border}"); property("border-radius", "6px"); property("padding", "3px 7px") }
                                }) { Text("${tr("admin_label_suggested_kgdesi")}: ${sg.kgDesi.money()} (${sg.samples} ${tr("admin_label_suggested_kgdesi_orders")})") }
                            }
                            if (!kgOk) Span({ style { property("color", P.risk) } }) { Text(tr("admin_label_enter_kgdesi")) }
                        }
                        if (row.items.isEmpty()) {
                            Div({ style { property("display", "flex"); property("flex-direction", "column"); property("gap", "6px"); property("padding", "8px"); property("border", "1px dashed ${P.border}"); property("border-radius", "8px") } }) {
                                Span({ style { property("font-size", "11px"); property("color", P.warn); property("font-weight", "600") } }) { Text(tr("admin_label_manual_items")) }
                                row.drafts.forEach { d ->
                                    fun ud(f: (ItemDraft) -> ItemDraft) = upd(row.orderId) { r -> r.copy(drafts = r.drafts.map { if (it.key == d.key) f(it) else it }) }
                                    Div({ style { property("display", "flex"); property("gap", "6px"); property("flex-wrap", "wrap"); property("align-items", "center") } }) {
                                        Input(InputType.Text) { value(d.itemId); onInput { ev -> ud { it.copy(itemId = ev.value) } }; attr("placeholder", tr("admin_hint_item_id")); style { inputCss((d.itemId.toDoubleOrNull() ?: 0.0) > 0.0); property("width", "110px") } }
                                        Input(InputType.Text) { value(d.price); onInput { ev -> ud { it.copy(price = ev.value) } }; attr("placeholder", tr("admin_hint_price")); style { inputCss((d.price.replace(',', '.').toDoubleOrNull() ?: 0.0) > 0.0); property("width", "72px") } }
                                        Input(InputType.Text) { value(d.qty); onInput { ev -> ud { it.copy(qty = ev.value) } }; attr("placeholder", tr("admin_hint_qty")); style { inputCss((d.qty.toIntOrNull() ?: 0) >= 1); property("width", "52px") } }
                                        if (row.drafts.size > 1) Span({ style { property("cursor", "pointer"); property("color", P.sub) }; onClick { upd(row.orderId) { r -> r.copy(drafts = r.drafts.filter { it.key != d.key }) } } }) { Text("✕") }
                                    }
                                }
                                Span({
                                    style { property("cursor", "pointer"); property("font-size", "11px"); property("color", P.info); property("font-weight", "600") }
                                    onClick { upd(row.orderId) { r -> r.copy(drafts = r.drafts + ItemDraft((r.drafts.maxOfOrNull { it.key } ?: -1) + 1)) } }
                                }) { Text(tr("admin_label_add_item")) }
                            }
                        }
                        if (row.needsIoss) {
                            Div({ style { property("display", "flex"); property("align-items", "center"); property("gap", "8px"); property("flex-wrap", "wrap"); property("font-size", "11px"); property("color", P.sub) } }) {
                                Text(tr("admin_label_ioss_number"))
                                Input(InputType.Text) { value(row.ioss); onInput { ev -> upd(row.orderId) { it.copy(ioss = ev.value) } }; attr("placeholder", "IMxxxxxxxxxx"); style { inputCss(true); property("width", "170px") } }
                                Text(tr("admin_label_eu_required"))
                            }
                        }
                        if (row.canInsure) {
                            Label(attrs = { style { property("display", "flex"); property("align-items", "center"); property("gap", "6px"); property("font-size", "12px"); property("cursor", "pointer") } }) {
                                Input(InputType.Checkbox) {
                                    checked(row.insured); if (row.creating || row.result.isNotEmpty()) attr("disabled", "")
                                    onInput { ev -> val v = ev.target.asDynamic().checked as Boolean; upd(row.orderId) { it.copy(insured = v) } }
                                    style { property("accent-color", P.accent) }
                                }
                                Text(tr("admin_label_insured"))
                                Span({ style { property("font-size", "11px"); property("color", P.sub) } }) { Text("(${tr("admin_label_goods_value")} \$${row.goodsValue.money()})") }
                            }
                        }
                        if (row.isEu && row.effectiveItems.isNotEmpty()) {
                            Div({ style { property("display", "flex"); property("flex-direction", "column"); property("gap", "6px"); property("padding", "8px"); property("border", "1px dashed ${P.border}"); property("border-radius", "8px") } }) {
                                Span({ style { property("font-size", "11px"); property("color", P.sub); property("font-weight", "600") } }) { Text(tr("admin_label_pid_title")) }
                                row.effectiveItems.forEachIndexed { i, item ->
                                    val pid = row.pids[i] ?: LabelPid()
                                    fun up(f: (LabelPid) -> LabelPid) = upd(row.orderId) { r -> r.copy(pids = r.pids + (i to f(r.pids[i] ?: LabelPid()))) }
                                    Div({ style { property("display", "flex"); property("align-items", "center"); property("gap", "6px"); property("flex-wrap", "wrap"); property("font-size", "11px"); property("color", P.sub) } }) {
                                        Span({ style { property("color", P.text); property("min-width", "80px") } }) { Text(item.sku.ifBlank { row.sku }.ifEmpty { "#${i + 1}" }) }
                                        listOf(Triple("M-PID", pid.merchant) { v: String -> up { it.copy(merchant = v) } },
                                            Triple("NS-PID", pid.manufacturer) { v: String -> up { it.copy(manufacturer = v) } },
                                            Triple("S-PID", pid.standardized) { v: String -> up { it.copy(standardized = v) } }).forEach { (label, cur, set) ->
                                            Text(label)
                                            Input(InputType.Text) { value(cur); onInput { ev -> set(ev.value) }; attr("maxlength", "70"); style { inputCss(cur.isNotBlank()); property("width", if (label == "S-PID") "60px" else "120px") } }
                                        }
                                    }
                                }
                                if (!row.pidsComplete) Span({ style { property("font-size", "11px"); property("color", P.warn) } }) { Text(tr("admin_label_pid_missing")) }
                            }
                        }
                        when {
                            row.creating -> Div({ style { property("font-size", "12px"); property("color", P.sub) } }) { Text(tr("admin_label_creating_one")) }
                            row.calculating -> Div({ style { property("font-size", "12px"); property("color", P.sub) } }) { Text(tr("admin_label_calculating")) }
                            row.error.isNotEmpty() -> Div({ style { property("font-size", "12px"); property("color", P.risk) } }) { Text(row.error) }
                            row.result.isNotEmpty() -> Div({ style { property("display", "flex"); property("flex-direction", "column"); property("gap", "3px") } }) {
                                Div({ style { property("font-size", "12px"); property("color", P.ok); property("font-weight", "600") } }) { Text("✓ ${row.result}") }
                                if (row.labelUrl.isNotEmpty()) A(href = row.labelUrl, attrs = { attr("target", "_blank"); attr("rel", "noopener noreferrer"); style { property("font-size", "12px"); property("color", P.info); property("font-weight", "600") } }) { Text(tr("admin_label_open_pdf")) }
                            }
                            row.chosen.isNotEmpty() -> {
                                Div({ style { property("display", "flex"); property("gap", "12px"); property("align-items", "center"); property("flex-wrap", "wrap"); property("font-size", "12px") } }) {
                                    val chosenPrice = row.quotes[row.chosen]
                                    row.quotes.entries.sortedBy { it.value }.forEach { (carrier, price) ->
                                        val isChosen = carrier == row.chosen
                                        val diff = if (!isChosen) chosenPrice?.let { price - it }?.takeIf { it > 0.0 } else null
                                        Span({
                                            attr("title", tr("admin_label_pick_service"))
                                            style { property("font-weight", if (isChosen) "700" else "400"); property("color", if (isChosen) P.ok else P.sub); property("cursor", "pointer") }
                                            onClick { upd(row.orderId) { it.copy(chosen = carrier) } }
                                        }) {
                                            Text("${carrierLabel(carrier)}: \$${price.money()}")
                                            if (diff != null) Span({ style { property("color", P.warn); property("font-weight", "600") } }) { Text(" (+\$${diff.money()})") }
                                        }
                                    }
                                    Span({ style { property("color", P.ok); property("font-weight", "700") } }) { Text("→ ${carrierLabel(row.chosen)}") }
                                }
                                if (row.isEu && (row.quotes.containsKey(SE_FEDEX) || row.quotes.containsKey(SE_EXPRESS))) {
                                    Div({ style { property("font-size", "10px"); property("color", P.sub) } }) { Text(tr("admin_label_eu_fedex_note")) }
                                }
                                if (row.isEu || isUkIso2(row.iso2)) {
                                    val isFedEx = row.chosen == SE_FEDEX || (row.chosen == SE_EXPRESS && row.isEu)
                                    val lines: Pair<String?, List<String>>? = when {
                                        isFedEx && row.ioss.isBlank() -> null to listOf(
                                            "${tr("admin_shipcalc_eu_noioss_over150_label")} ${tr("admin_shipcalc_eu_noioss_over150_value")}",
                                            "${tr("admin_shipcalc_eu_noioss_under150_label")} ${tr("admin_shipcalc_eu_noioss_under150_value")}")
                                        isFedEx -> null to listOf(tr("admin_label_ioss_fedex_under150"))
                                        row.chosen == SE_UPS_EXPRESS && row.ioss.isBlank() -> tr("admin_label_noioss_ups_title") to listOf(tr("admin_label_noioss_ups_over150"), tr("admin_label_noioss_ups_under150"))
                                        else -> null
                                    }
                                    lines?.let { (title, ls) ->
                                        Div({ style { property("padding", "6px 10px"); property("border-radius", "6px"); property("border", "1px solid rgba(245,158,11,0.5)"); property("background", "rgba(245,158,11,0.08)"); property("font-size", "11px"); property("color", P.warn); property("line-height", "1.5") } }) {
                                            if (title != null) Div({ style { property("font-weight", "600") } }) { Text("⚠ $title") }
                                            ls.forEach { Div { Text("• $it") } }
                                        }
                                    }
                                }
                            }
                        }
                        row.blockReason?.let { Div({ style { property("font-size", "11px"); property("color", P.warn) } }) { Text(it) } }
                    }
                }
            }
            // Footer
            Div({ style { property("padding", "14px 20px"); property("border-top", "1px solid ${P.border}"); property("display", "flex"); property("align-items", "center"); property("gap", "12px"); property("flex-wrap", "wrap") } }) {
                OrdersButton(if (busy) tr("admin_label_calculating") else tr("admin_btn_calc_prices"), enabled = !busy && readyCount > 0) {
                    busy = true
                    scope.launch {
                        val ids = rows.filter { it.ready }.map { it.orderId }
                        ids.forEachIndexed { i, id -> message = "${tr("admin_calculating_word")} ${i + 1}/${ids.size}…"; quote(id) }
                        busy = false
                        message = "${tr("admin_done_word")} · ${rows.count { it.chosen.isNotEmpty() }}/${ids.size} ${tr("admin_priced_word")}"
                    }
                }
                if (rows.size - readyCount > 0 && rows.any { it.result.isEmpty() }) Span({ style { property("font-size", "12px"); property("color", P.warn) } }) { Text("${rows.count { !it.ready && it.result.isEmpty() }} ${tr("admin_need_country_kgdesi")}") }
                if (message.isNotEmpty()) Span({ style { property("font-size", "12px"); property("color", P.sub) } }) { Text(message) }
                Span({ style { property("flex", "1") } }) {}
                OrdersButton(if (busy) tr("admin_working_ellipsis") else "${tr("admin_btn_create_labels")} ($creatable)", kind = OrdersButtonKind.Primary, enabled = !busy && creatable > 0) {
                    busy = true
                    scope.launch {
                        var ok = 0; var fail = 0
                        message = tr("admin_label_creating_many")
                        for (id in rows.map { it.orderId }) when (create(id)) { true -> ok++; false -> fail++; null -> {} }
                        busy = false
                        message = "${tr("admin_labels_word")}: $ok ${tr("admin_created_word")}" + if (fail > 0) ", $fail ${tr("admin_failed_word")}" else ""
                        if (ok > 0) persistDefaults()
                    }
                }
            }
        }
    }
}
