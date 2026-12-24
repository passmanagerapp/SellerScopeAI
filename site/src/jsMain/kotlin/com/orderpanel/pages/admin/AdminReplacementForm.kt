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



// Hand-entered replacement records (no ShipEntegra shipment behind them) for the Returns &
// Exchanges tab (AdminReturnsTab.kt). A shipment created from the panel goes through
// AdminManualShipmentDialog.kt instead; the cron writes the rest. See CLAUDE.md "Replacement shipments".

@Composable
internal fun ReplacementAddDialog(
    filterMonth: String,
    orders: List<AdminOrder>,
    skuCosts: Map<String, Double>,
    replacements: MutableState<List<ReplacementEntry>>,
    prefill: AdminOrder?,
    isDark: Boolean, surface: String, border: String, text: String, sub: String, inputBg: String,
    onClose: () -> Unit,
) {
    Div({
        style {
            property("position", "fixed"); property("inset", "0")
            property("background", "rgba(0,0,0,0.55)")
            property("z-index", "1000")
            property("display", "flex"); property("align-items", "center"); property("justify-content", "center")
            property("padding", "16px"); property("box-sizing", "border-box")
        }
        onClick { onClose() }
    }) {
        Div({
            attr("role", "dialog"); attr("aria-modal", "true")
            style {
                property("background", surface); property("border-radius", "12px")
                property("border", "1px solid $border"); property("padding", "24px")
                property("box-shadow", if (isDark) "0 8px 32px rgba(0,0,0,0.7)" else "0 8px 40px rgba(0,0,0,0.15)")
                property("width", "100%"); property("max-width", "640px")
                property("max-height", "85vh"); property("overflow-y", "auto"); property("box-sizing", "border-box")
                property("animation", "adminFormSlide 0.25s ease both")
            }
            onClick { it.stopPropagation() }
        }) {
            Div({ style { property("display", "flex"); property("align-items", "center"); property("justify-content", "space-between"); property("margin-bottom", "18px") } }) {
                Div({ style { property("font-size", "15px"); property("font-weight", "700"); property("color", text) } }) { Text(tr("admin_rp_add_title")) }
                Span({
                    style { property("cursor", "pointer"); property("color", sub); property("font-size", "18px"); property("line-height", "1") }
                    onClick { onClose() }
                }) { Text("×") }
            }
            ReplacementAddForm(filterMonth, orders, skuCosts, prefill, isDark, surface, border, text, sub, inputBg) { saved ->
                replacements.value = replacements.value + saved
                onClose()
            }
        }
    }
}

@Composable
private fun ReplacementAddForm(
    filterMonth: String,
    orders: List<AdminOrder>,
    skuCosts: Map<String, Double>,
    prefill: AdminOrder?,
    isDark: Boolean, surface: String, border: String, text: String, sub: String, inputBg: String,
    onSaved: (ReplacementEntry) -> Unit
) {
    var linkQuery by remember { mutableStateOf("") }
    var linkedOrder by remember { mutableStateOf(prefill) }
    var receiverName by remember { mutableStateOf(prefill?.receiverName.orEmpty()) }
    var sku by remember { mutableStateOf(prefill?.sku.orEmpty()) }
    var productCost by remember { mutableStateOf(prefill?.let { skuCosts[it.sku]?.money() }.orEmpty()) }
    var shippingCost by remember { mutableStateOf("") }
    var tariffCost by remember { mutableStateOf("") }
    var trackingNumber by remember { mutableStateOf("") }
    var shippingDate by remember { mutableStateOf("") }
    var deliveryStatus by remember { mutableStateOf("Processing") }
    var reason by remember { mutableStateOf("") }
    var isSaving by remember { mutableStateOf(false) }

    val linkMatches = orders.filter { linkQuery.isNotBlank() && linkedOrder == null && it.receiverName.contains(linkQuery.trim(), ignoreCase = true) }.take(6)

    Div({
        style {
            property("display", "grid")
            property("grid-template-columns", "1fr 1fr 1fr"); property("gap", "12px")
        }
    }) {
        // Link to original order (optional) — determines `month` + `originalOrderId`
        Div({ style { property("grid-column", "1 / -1"); property("display", "flex"); property("flex-direction", "column"); property("gap", "4px") } }) {
            Div({ style { property("font-size", "11px"); property("font-weight", "700"); property("color", sub) } }) {
                Text(tr("admin_rp_link_label"))
            }
            if (linkedOrder != null) {
                Div({ style { property("display", "flex"); property("align-items", "center"); property("gap", "8px"); property("font-size", "12px"); property("color", text) } }) {
                    Text("${linkedOrder!!.receiverName} — ${linkedOrder!!.orderDate.take(10)}")
                    Span({
                        style { property("cursor", "pointer"); property("color", sub); property("font-weight", "700") }
                        onClick { linkedOrder = null; linkQuery = "" }
                    }) { Text(tr("admin_rp_clear")) }
                }
            } else {
                Input(InputType.Text) {
                    value(linkQuery); onInput { e -> linkQuery = e.value }
                    attr("placeholder", tr("admin_rp_search_ph"))
                    style {
                        property("padding", "6px 10px"); property("border", "1px solid $border"); property("border-radius", "6px")
                        property("background", inputBg); property("color", text); property("font-size", "12px")
                        property("font-family", "inherit"); property("outline", "none")
                    }
                }
                if (linkMatches.isNotEmpty()) {
                    Div({ style { property("display", "flex"); property("flex-direction", "column"); property("gap", "2px"); property("margin-top", "4px") } }) {
                        linkMatches.forEach { cand ->
                            Div({
                                style {
                                    property("padding", "5px 8px"); property("border-radius", "5px"); property("cursor", "pointer")
                                    property("font-size", "12px"); property("color", text)
                                    property("background", if (isDark) "rgba(37,99,235,0.08)" else "rgba(0,0,0,0.03)")
                                }
                                onClick {
                                    linkedOrder = cand
                                    receiverName = cand.receiverName
                                    if (sku.isBlank()) {
                                        sku = cand.sku
                                        if (productCost.isBlank()) skuCosts[cand.sku]?.let { productCost = it.money() }
                                    }
                                }
                            }) { Text("${cand.receiverName} — ${isoDayOf(cand.orderDate)} — ${cand.sku.ifBlank { "—" }}") }
                        }
                    }
                }
            }
        }

        FField(tr("admin_rp_receiver_name"), sub) {
            Input(InputType.Text) {
                value(receiverName); onInput { e -> receiverName = e.value }
                fldStyle(border, inputBg, text)
            }
        }
        FField(tr("admin_col_sku"), sub) {
            Select({
                onInput { e ->
                    val v = e.target.asDynamic().value as String
                    sku = v
                    skuCosts[v]?.let { productCost = it.money() }
                }
                selectStyle(border, inputBg, text)
            }) {
                Option("", { value(""); if (sku.isEmpty()) attr("selected", "selected") }) { Text(tr("admin_select_dash")) }
                skuCosts.keys.sorted().forEach { s ->
                    Option(s, { value(s); if (s == sku) attr("selected", "selected") }) { Text(s) }
                }
            }
        }
        FField(tr("admin_rp_delivery_status"), sub) {
            Select({
                onInput { e -> deliveryStatus = e.target.asDynamic().value as String }
                selectStyle(border, inputBg, text)
            }) {
                listOf("Processing", "Shipped", "Delivered").forEach { s ->
                    Option(s, { value(s); if (s == deliveryStatus) attr("selected", "selected") }) { Text(rpStatusLabel(s)) }
                }
            }
        }
        FField(tr("admin_rp_product_cost"), sub) {
            Input(InputType.Number) { value(productCost); onInput { e -> productCost = e.target.asDynamic().value as String }; attr("step", "0.01"); fldStyle(border, inputBg, text) }
        }
        FField(tr("admin_rp_shipping_cost"), sub) {
            Input(InputType.Number) { value(shippingCost); onInput { e -> shippingCost = e.target.asDynamic().value as String }; attr("step", "0.01"); fldStyle(border, inputBg, text) }
        }
        FField(tr("admin_rp_tariff_cost"), sub) {
            Input(InputType.Number) { value(tariffCost); onInput { e -> tariffCost = e.target.asDynamic().value as String }; attr("step", "0.01"); fldStyle(border, inputBg, text) }
        }
        FField(tr("admin_rp_tracking_number"), sub) {
            Input(InputType.Text) { value(trackingNumber); onInput { e -> trackingNumber = e.value }; fldStyle(border, inputBg, text) }
        }
        FField(tr("admin_rp_ship_date"), sub) {
            Input(InputType.Date) { value(shippingDate); onInput { e -> shippingDate = e.value }; fldStyle(border, inputBg, text) }
        }
        Div({ style { property("grid-column", "1 / -1") } }) {
            FField(tr("admin_rp_reason"), sub) {
                Input(InputType.Text) { value(reason); onInput { e -> reason = e.value }; attr("placeholder", tr("admin_rp_reason_ph")); fldStyle(border, inputBg, text) }
            }
        }

        Div({ style { property("grid-column", "1 / -1"); property("display", "flex"); property("justify-content", "flex-end") } }) {
            Button({
                style {
                    property("background", if (isSaving) "#60a5fa" else "#2563eb")
                    property("color", "white"); property("border", "none"); property("border-radius", "8px")
                    property("padding", "9px 22px"); property("font-size", "13px"); property("font-weight", "600")
                    property("cursor", if (isSaving) "not-allowed" else "pointer"); property("font-family", "inherit")
                }
                onClick {
                    if (isSaving || receiverName.isBlank()) return@onClick
                    isSaving = true
                    MainScope().launch {
                        val entry = ReplacementEntry(
                            id = "repl_manual_${js("Date.now()").toString()}",
                            month = linkedOrder?.orderDate?.take(7) ?: filterMonth,
                            originalOrderId = linkedOrder?.id ?: "",
                            receiverName = receiverName.trim(),
                            sku = sku,
                            productCost = productCost.toDoubleOrNull() ?: 0.0,
                            shippingCost = shippingCost.toDoubleOrNull() ?: 0.0,
                            tariffCost = tariffCost.toDoubleOrNull() ?: 0.0,
                            trackingNumber = trackingNumber.trim(),
                            shippingDate = shippingDate,
                            deliveryStatus = deliveryStatus,
                            source = "manual",
                            reason = reason.trim()
                        )
                        fsSaveReplacement(entry)
                        onSaved(entry)
                        isSaving = false
                    }
                }
            }) { Text(if (isSaving) tr("admin_saving_ellipsis") else tr("admin_rp_save")) }
        }
    }
}

// Stored delivery-status token ("Processing" | "Shipped" | "Delivered") → localized label.
// The token stays as-is in Firestore and in <option value="…">; only the shown text is mapped.
internal fun rpStatusLabel(s: String): String = when (s) {
    "Delivered" -> tr("admin_status_delivered")
    "Shipped"   -> tr("admin_status_shipped")
    else        -> tr("admin_status_processing")
}

@Composable
private fun FField(label: String, sub: String, content: @Composable () -> Unit) {
    Div({ style { property("display", "flex"); property("flex-direction", "column"); property("gap", "4px") } }) {
        Div({ style { property("font-size", "11px"); property("font-weight", "700"); property("color", sub) } }) { Text(label) }
        content()
    }
}
