package com.orderpanel.pages.admin

import androidx.compose.runtime.Composable
import androidx.compose.runtime.MutableState
import com.orderpanel.api.serverCall
import com.orderpanel.strings.tr
import org.jetbrains.compose.web.attributes.AttrsScope
import org.jetbrains.compose.web.attributes.InputType
import org.jetbrains.compose.web.dom.Input
import org.w3c.dom.HTMLInputElement
import org.w3c.dom.HTMLSelectElement

// Small shared pieces the AhrarWood dialogs expect (their versions lived in AhrarWood's Admin.kt).

@Suppress("UNUSED_PARAMETER")
internal fun AttrsScope<HTMLInputElement>.fldStyle(border: String = "", inputBg: String = "", text: String = "") {
    style {
        property("width", "100%"); property("box-sizing", "border-box"); property("background", P.input); property("color", P.text)
        property("border", "1px solid ${P.border}"); property("border-radius", "8px"); property("padding", "8px 10px")
        property("font-size", "13px"); property("font-family", "inherit"); property("outline", "none"); property("color-scheme", "dark")
    }
}

@Suppress("UNUSED_PARAMETER")
internal fun AttrsScope<HTMLSelectElement>.selectStyle(border: String = "", inputBg: String = "", text: String = "") {
    style {
        property("width", "100%"); property("box-sizing", "border-box"); property("background", P.input); property("color", P.text)
        property("border", "1px solid ${P.border}"); property("border-radius", "8px"); property("padding", "8px 10px")
        property("font-size", "13px"); property("font-family", "inherit"); property("cursor", "pointer")
    }
}

/** Ticks or unticks every one of [ids] in [selected]; shown ticked only while all of them are. */
@Composable
internal fun PrintGroupCheckbox(ids: Set<String>, selected: MutableState<Set<String>>, label: String, large: Boolean = false) {
    Input(InputType.Checkbox) {
        attr("aria-label", label)
        checked(ids.isNotEmpty() && selected.value.containsAll(ids))
        onInput { e ->
            val on = e.target.asDynamic().checked as Boolean
            selected.value = if (on) selected.value + ids else selected.value.filter { it !in ids }.toSet()
        }
        style {
            property("accent-color", P.accent); property("cursor", "pointer")
            if (large) { property("width", "18px"); property("height", "18px"); property("margin", "0") }
        }
    }
}

/** The number on a replacement's own ShipEntegra label; null for one recorded by hand. */
internal fun labelBarcodeNumber(r: ReplacementEntry): String? = r.seOrderId.takeIf { it.isNotEmpty() && it.all(Char::isDigit) }

/** Barcode-only slips for [replacements]; the country comes from the replaced order. */
internal fun replacementBarcodeSlips(replacements: List<ReplacementEntry>, orders: List<AdminOrder>): List<BarcodeSlip> =
    replacements.mapNotNull { r ->
        val original = orders.firstOrNull { r.originalOrderId.isNotEmpty() && it.id == r.originalOrderId }
        labelBarcodeNumber(r)?.let { BarcodeSlip(it, "", original?.let { o -> o.countryCode.ifBlank { o.country } }.orEmpty(), r.receiverName, r.sku) }
    }

/** Order slips for [replacements], each marked as an exchange with the reason it was sent. */
internal fun exportReplacementsToPrint(replacements: List<ReplacementEntry>, orders: List<AdminOrder>, logoUrl: String = "") {
    if (replacements.isEmpty()) return
    val asOrders = replacements.map { r ->
        val original = orders.firstOrNull { r.originalOrderId.isNotEmpty() && it.id == r.originalOrderId }
        val base = original ?: AdminOrder(country = "", orderDate = r.shippingDate)
        val sameSku = base.items.filter { it.sku.ifBlank { base.sku }.equals(r.sku, ignoreCase = true) }
        base.copy(
            receiverName = "${r.receiverName} · ${tr("admin_rx_kind_exchange")}" + if (r.reason.isNotBlank()) " — ${r.reason.trim()}" else "",
            sku = r.sku, orderQuantity = 1, items = sameSku,
            source = "api", labelCarrier = if (labelBarcodeNumber(r) != null) "manual" else "", seOrderId = r.seOrderId,
        )
    }
    exportOrdersToPrint(asOrders, logoUrl)
}

/** Refresh a replacement's delivery status from ShipEntegra. Returns the feed, or an error message. */
internal suspend fun refreshReplacementTracking(
    r: ReplacementEntry,
    replacements: MutableState<List<ReplacementEntry>>,
): Pair<ShipmentData?, String> {
    val res = serverCall("ship-entegra-tracking?trackingNumber=${js("encodeURIComponent")(r.trackingNumber)}")
    if (!res.ok) return null to serverError(res)
    val data: dynamic = runCatching { JSON.parse<dynamic>(res.body).data }.getOrNull() ?: return null to tr("admin_unknown_error")
    val status = (data.status as? String)?.uppercase() ?: ""
    val next = when (status) {
        "DELIVERED" -> "Delivered"
        "IN TRANSIT", "IN_TRANSIT", "TRANSIT" -> "Shipped"
        else -> null
    }
    val rank = { s: String -> when (s) { "Delivered" -> 2; "Shipped" -> 1; else -> 0 } }
    if (next != null && rank(next) > rank(r.deliveryStatus)) {
        val updated = r.copy(deliveryStatus = next, shippingDate = r.shippingDate.ifBlank { todayKey() })
        fsSaveReplacement(updated)
        replacements.value = replacements.value.map { if (it.id == updated.id) updated else it }
    }
    val acts = (data.activities as? Array<dynamic>)?.map { ShipmentActivity((it.date as? String) ?: "", (it.event as? String) ?: "") } ?: emptyList()
    return ShipmentData(status = status, summary = data.summary as? String, activities = acts) to ""
}

/** Small modal with a ShipEntegra tracking feed (or the error), as AhrarWood's panel showed it. */
@androidx.compose.runtime.Composable
internal fun TrackingResultModal(name: String, data: ShipmentData?, error: String, onClose: () -> Unit) {
    if (data == null && error.isEmpty()) return
    org.jetbrains.compose.web.dom.Div({
        style { property("position", "fixed"); property("inset", "0"); property("z-index", "9700"); property("background", "rgba(0,0,0,0.6)"); property("display", "flex"); property("align-items", "center"); property("justify-content", "center"); property("padding", "16px") }
        onClick { onClose() }
    }) {
        org.jetbrains.compose.web.dom.Div({
            style { property("background", P.surface); property("color", P.text); property("border", "1px solid ${P.border}"); property("border-radius", "12px"); property("padding", "18px 20px"); property("max-width", "520px"); property("width", "100%"); property("max-height", "80vh"); property("overflow-y", "auto"); property("font-family", ORDERS_FONT) }
            onClick { it.stopPropagation() }
        }) {
            org.jetbrains.compose.web.dom.Div({ style { property("font-weight", "700"); property("margin-bottom", "8px") } }) { org.jetbrains.compose.web.dom.Text(name) }
            if (error.isNotEmpty()) org.jetbrains.compose.web.dom.Div({ style { property("color", P.risk); property("font-size", "13px") } }) { org.jetbrains.compose.web.dom.Text(error) }
            data?.let { d ->
                org.jetbrains.compose.web.dom.Div({ style { property("font-weight", "600"); property("font-size", "13px"); property("margin-bottom", "6px") } }) { org.jetbrains.compose.web.dom.Text(d.summary ?: d.status) }
                d.activities.forEach { a -> org.jetbrains.compose.web.dom.Div({ style { property("font-size", "12px"); property("color", P.sub); property("padding", "2px 0") } }) { org.jetbrains.compose.web.dom.Text("${a.date.take(16)} · ${a.event}") } }
            }
        }
    }
}

/** Yes / no confirmation (AhrarWood's components/layouts ConfirmDialog signature). */
@androidx.compose.runtime.Composable
internal fun ConfirmDialog(isOpen: Boolean, message: String, onConfirm: () -> Unit, onDismiss: () -> Unit) {
    if (!isOpen) return
    org.jetbrains.compose.web.dom.Div({
        style { property("position", "fixed"); property("inset", "0"); property("z-index", "9800"); property("background", "rgba(0,0,0,0.6)"); property("display", "flex"); property("align-items", "center"); property("justify-content", "center"); property("padding", "16px") }
        onClick { onDismiss() }
    }) {
        org.jetbrains.compose.web.dom.Div({
            style { property("background", P.surface); property("color", P.text); property("border", "1px solid ${P.border}"); property("border-radius", "12px"); property("padding", "20px"); property("max-width", "420px"); property("width", "100%"); property("display", "flex"); property("flex-direction", "column"); property("gap", "16px"); property("font-family", ORDERS_FONT) }
            onClick { it.stopPropagation() }
        }) {
            org.jetbrains.compose.web.dom.Div({ style { property("font-size", "14px"); property("line-height", "1.5") } }) { org.jetbrains.compose.web.dom.Text(message) }
            org.jetbrains.compose.web.dom.Div({ style { property("display", "flex"); property("justify-content", "flex-end"); property("gap", "8px") } }) {
                OrdersButton(tr("admin_cancel"), kind = OrdersButtonKind.Ghost) { onDismiss() }
                OrdersButton(tr("admin_delete"), kind = OrdersButtonKind.Danger) { onConfirm() }
            }
        }
    }
}
