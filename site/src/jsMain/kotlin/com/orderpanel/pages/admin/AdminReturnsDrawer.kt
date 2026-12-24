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



// The Returns & Exchanges tab's side drawer, the twin of the ledger's OrderDrawer: everything about one
// refund or replacement, the order it came from, and its actions. A replacement's tracking, status,
// ship date and costs are edited here; a refund can only be deleted (add it again to change it).

@Composable
internal fun ReturnDrawer(
    r: RxRow,
    orders: List<AdminOrder>,
    losses: MutableState<List<LossEntry>>,
    replacements: MutableState<List<ReplacementEntry>>,
    inputBg: String,
    setTrackingDialog: (ShipmentData?) -> Unit,
    setTrackingDialogName: (String) -> Unit,
    setTrackingDialogError: (String) -> Unit,
    onClose: () -> Unit,
    onOpenOrder: (AdminOrder) -> Unit,
) {
    var editing by remember { mutableStateOf(false) }
    var confirmDelete by remember { mutableStateOf(false) }
    var refreshing by remember { mutableStateOf(false) }
    val repl = r.repl
    val refund = r.refund

    // A replacement keeps its order's id; a refund only flagged the order, so match it by name.
    val original = if (repl != null) orders.firstOrNull { it.id == repl.originalOrderId }
    else orders.filter { it.isRefunded && it.receiverName.equals(r.name.trim(), ignoreCase = true) }.maxByOrNull { it.orderDate }

    Div({
        style {
            property("display", "flex"); property("flex-direction", "column"); property("gap", "16px")
            property("background", P.surface); property("border", "1px solid ${P.border}"); property("border-radius", "10px")
            property("padding", "18px"); property("box-sizing", "border-box")
        }
    }) {
        Div({ style { property("display", "flex"); property("align-items", "flex-start"); property("justify-content", "space-between"); property("gap", "10px") } }) {
            Div({ style { property("min-width", "0"); property("display", "flex"); property("flex-direction", "column"); property("gap", "3px") } }) {
                H3({ style { property("margin", "0"); property("font-family", ORDERS_FONT); property("font-weight", "600"); property("font-size", "21px"); property("line-height", "1.2") } }) {
                    Text(r.name.ifBlank { "—" })
                }
                Span({ style { property("font-size", "12.5px"); property("color", P.sub) } }) {
                    Text(listOf(r.sku.ifBlank { "—" }, if (r.day.isEmpty()) tr("admin_rx_no_date") else shortDate(r.day)).joinToString(" · "))
                }
            }
            Button({
                attr("aria-label", tr("admin_od_close"))
                attr("title", tr("admin_od_close"))
                style {
                    property("flex", "none"); property("width", "32px"); property("height", "32px"); property("border", "0")
                    property("background", "transparent"); property("color", P.sub); property("font-size", "18px"); property("line-height", "1")
                    property("cursor", "pointer"); property("border-radius", "6px")
                }
                onClick { onClose() }
            }) { Text("×") }
        }

        Div({ style { property("display", "flex"); property("flex-wrap", "wrap"); property("gap", "6px"); property("margin-top", "-8px") } }) {
            RxKindBadge(r)
            if (refund?.isFreightReturn == true) OrdersBadge(tr("admin_freight_return"), P.warn, P.warnBg, tr("admin_rf_freight_return_hint"))
            if (repl?.source == "manual") OrdersBadge(tr("admin_rp_manual_tag"), P.sub, P.input)
        }

        // The order this came from.
        Div({
            style {
                property("display", "flex"); property("align-items", "center"); property("gap", "10px"); property("padding", "10px 12px")
                property("background", P.head); property("border-radius", "8px"); property("font-size", "12.5px")
            }
        }) {
            Div({ style { property("flex", "1"); property("min-width", "0"); property("display", "flex"); property("flex-direction", "column"); property("gap", "2px") } }) {
                Span({ style { property("color", P.sub) } }) { Text(tr("admin_rx_original_order")) }
                Span({ style { property("font-weight", "600") } }) {
                    Text(original?.let { "${shortDate(it.orderDate)} · ${it.sku.ifBlank { "—" }} · \$${it.profit.money()}" } ?: tr("admin_rx_original_unknown"))
                }
            }
            if (original != null) OrdersButton(tr("admin_rx_open_order"), kind = OrdersButtonKind.Outline, minHeight = "32px") { onOpenOrder(original) }
        }

        if (repl != null && editing) {
            ReplacementEditForm(repl, inputBg, onCancel = { editing = false }) { updated ->
                replacements.value = replacements.value.map { if (it.id == updated.id) updated else it }
                editing = false
            }
        } else if (repl != null) {
            Ol({ style { property("margin", "0"); property("padding", "0"); property("list-style", "none"); property("display", "flex"); property("flex-direction", "column"); property("gap", "7px") } }) {
                val reached = rxStatusStep(repl.deliveryStatus)
                RxStep(tr("admin_status_processing"), reached >= 1, "")
                RxStep(tr("admin_status_shipped"), reached >= 2, if (repl.shippingDate.isNotEmpty()) shortDate(repl.shippingDate) else "")
                RxStep(tr("admin_status_delivered"), reached >= 3, "")
            }
            if (repl.trackingNumber.isNotEmpty()) {
                Div({ style { property("display", "flex"); property("align-items", "center"); property("gap", "8px"); property("font-size", "12.5px"); property("min-width", "0") } }) {
                    Span({ style { property("font-family", ORDERS_FONT); property("overflow-wrap", "anywhere") } }) { Text(repl.trackingNumber) }
                    Button({
                        if (refreshing) attr("disabled", "")
                        attr("aria-label", tr("admin_od_refresh_tracking"))
                        attr("title", tr("admin_od_refresh_tracking"))
                        style {
                            property("border", "0"); property("background", "transparent"); property("padding", "2px 4px"); property("color", P.accent)
                            property("font-size", "14px"); property("line-height", "1"); property("cursor", if (refreshing) "default" else "pointer")
                            if (refreshing) property("animation", "adminSpin 0.75s linear infinite")
                        }
                        onClick {
                            if (!refreshing) {
                                refreshing = true
                                setTrackingDialogName(repl.receiverName)
                                MainScope().launch {
                                    val (data, err) = refreshReplacementTracking(repl, replacements)
                                    setTrackingDialogError(err)
                                    setTrackingDialog(data)
                                    refreshing = false
                                }
                            }
                        }
                    }) { Text("↻") }
                }
            }
            Receipt(r.total) {
                Line(tr("admin_rp_col_product"), "\$${repl.productCost.money()}")
                Line(tr("admin_rp_col_shipping"), if (awaitsShipPrice(repl)) tr("admin_rx_ship_price_pending") else "\$${repl.shippingCost.money()}")
                Line(tr("admin_rp_col_tariff"), "\$${repl.tariffCost.money()}")
            }
            Div({ style { property("display", "flex"); property("flex-direction", "column"); property("gap", "4px"); property("font-size", "13px") } }) {
                Span({ style { property("font-size", "11.5px"); property("font-weight", "600"); property("color", P.sub) } }) { Text(tr("admin_rp_reason")) }
                Span({ style { property("white-space", "pre-wrap"); if (repl.reason.isBlank()) property("color", P.sub) } }) {
                    Text(repl.reason.ifBlank { tr("admin_rp_reason_none") })
                }
            }
        } else if (refund != null) {
            Receipt(r.total) {
                Line(if (refund.isFreightReturn) tr("admin_freight_return") else tr("admin_rx_refund_amount"), "\$${refund.cost.money()}")
                Line(tr("admin_col_date"), refund.date.ifBlank { "—" })
            }
        }

        if (!editing) {
            Div({ style { property("display", "flex"); property("gap", "8px") } }) {
                if (repl != null) {
                    Div({ style { property("flex", "1"); property("display", "grid") } }) {
                        OrdersButton(tr("admin_edit"), kind = OrdersButtonKind.Ghost) { editing = true }
                    }
                }
                Div({ style { property("flex", "1"); property("display", "grid") } }) {
                    OrdersButton(tr("admin_delete"), kind = OrdersButtonKind.Danger) { confirmDelete = true }
                }
            }
        }
    }

    if (confirmDelete) {
        ConfirmDialog(
            isOpen = true,
            message = if (r.isRefund) tr("admin_rf_delete_confirm") else tr("admin_rp_delete_confirm"),
            onConfirm = {
                confirmDelete = false
                MainScope().launch {
                    if (refund != null) {
                        fsDeleteLoss(refund.id)
                        losses.value = losses.value.filter { it.id != refund.id }
                    } else if (repl != null) {
                        fsDeleteReplacement(repl.id)
                        replacements.value = replacements.value.filter { it.id != repl.id }
                    }
                    onClose()
                }
            },
            onDismiss = { confirmDelete = false },
        )
    }
}

@Composable
private fun Receipt(total: Double, lines: @Composable () -> Unit) {
    Div({
        style {
            property("display", "flex"); property("flex-direction", "column"); property("gap", "6px"); property("padding", "12px 0")
            property("border-top", "1px solid ${P.border}"); property("border-bottom", "1px solid ${P.border}")
        }
    }) {
        lines()
        Div({ style { property("display", "flex"); property("justify-content", "space-between"); property("align-items", "baseline"); property("gap", "12px"); property("margin-top", "6px") } }) {
            Span({ style { property("font-weight", "600") } }) { Text(tr("admin_rx_pnl_total")) }
            Span({ style { property("font-family", ORDERS_FONT); property("font-size", "24px"); property("font-weight", "600"); property("color", P.risk) } }) {
                Text("\$${total.money()}")
            }
        }
    }
}

@Composable
private fun Line(label: String, value: String) {
    Div({ style { property("display", "flex"); property("justify-content", "space-between"); property("align-items", "center"); property("gap", "12px"); property("font-size", "13px") } }) {
        Span({ style { property("color", P.sub) } }) { Text(label) }
        Span { Text(value) }
    }
}

@Composable
private fun RxStep(label: String, done: Boolean, detail: String) {
    Li({ style { property("display", "flex"); property("align-items", "center"); property("gap", "10px"); property("font-size", "13px") } }) {
        Span({
            style {
                property("flex", "none"); property("width", "10px"); property("height", "10px"); property("border-radius", "50%")
                property("box-sizing", "border-box"); property("border", "2px solid ${if (done) P.ok else P.strong}")
                property("background", if (done) P.ok else "transparent")
            }
        }) {}
        Span({ style { property("flex", "1"); property("font-weight", if (done) "600" else "400") } }) { Text(label) }
        Span({ style { property("font-size", "12px"); property("color", P.sub) } }) { Text(detail) }
    }
}

// Receiver and SKU stay fixed (they say which replacement this is); the total is the sum of the three costs.
@Composable
private fun ReplacementEditForm(r: ReplacementEntry, inputBg: String, onCancel: () -> Unit, onSaved: (ReplacementEntry) -> Unit) {
    var tracking by remember(r.id) { mutableStateOf(r.trackingNumber) }
    var status by remember(r.id) { mutableStateOf(r.deliveryStatus) }
    var shipDate by remember(r.id) { mutableStateOf(r.shippingDate) }
    var product by remember(r.id) { mutableStateOf(if (r.productCost == 0.0) "" else r.productCost.money()) }
    var shipping by remember(r.id) { mutableStateOf(if (r.shippingCost == 0.0) "" else r.shippingCost.money()) }
    var tariff by remember(r.id) { mutableStateOf(if (r.tariffCost == 0.0) "" else r.tariffCost.money()) }
    var reason by remember(r.id) { mutableStateOf(r.reason) }
    var saving by remember(r.id) { mutableStateOf(false) }
    var error by remember(r.id) { mutableStateOf("") }

    val field: org.jetbrains.compose.web.css.StyleScope.() -> Unit = {
        property("width", "100%"); property("box-sizing", "border-box"); property("padding", "7px 9px")
        property("border", "1px solid ${P.border}"); property("border-radius", "7px"); property("background", inputBg)
        property("color", P.text); property("font-family", "inherit"); property("font-size", "13px")
    }

    @Composable
    fun Field(label: String, content: @Composable () -> Unit) {
        Label(attrs = { style { property("display", "flex"); property("flex-direction", "column"); property("gap", "4px"); property("font-size", "11.5px"); property("font-weight", "600"); property("color", P.sub) } }) {
            Text(label)
            content()
        }
    }

    Div({ style { property("display", "grid"); property("grid-template-columns", "1fr 1fr"); property("gap", "10px") } }) {
        Div({ style { property("grid-column", "1 / -1") } }) {
            Field(tr("admin_rp_tracking_number")) { Input(InputType.Text) { value(tracking); onInput { tracking = it.value }; style(field) } }
        }
        Field(tr("admin_rp_delivery_status")) {
            Select({ onInput { e -> status = e.target.asDynamic().value as String }; style(field) }) {
                listOf("Processing", "Shipped", "Delivered").forEach { s ->
                    Option(s, { value(s); if (s == status) attr("selected", "selected") }) { Text(rpStatusLabel(s)) }
                }
            }
        }
        Field(tr("admin_rp_ship_date")) { Input(InputType.Date) { value(shipDate); onInput { shipDate = it.value }; style(field) } }
        Field(tr("admin_rp_product_cost")) {
            Input(InputType.Number) { value(product); onInput { product = it.target.asDynamic().value as String }; attr("step", "0.01"); style(field) }
        }
        Field(tr("admin_rp_shipping_cost")) {
            Input(InputType.Number) { value(shipping); onInput { shipping = it.target.asDynamic().value as String }; attr("step", "0.01"); style(field) }
        }
        Field(tr("admin_rp_tariff_cost")) {
            Input(InputType.Number) { value(tariff); onInput { tariff = it.target.asDynamic().value as String }; attr("step", "0.01"); style(field) }
        }
        Div({ style { property("grid-column", "1 / -1") } }) {
            Field(tr("admin_rp_reason")) {
                TextArea {
                    value(reason); onInput { reason = it.value }
                    attr("rows", "3"); attr("placeholder", tr("admin_rp_reason_ph"))
                    style { field(); property("resize", "vertical") }
                }
            }
        }
        if (error.isNotEmpty()) {
            Div({ style { property("grid-column", "1 / -1"); property("font-size", "12px"); property("color", P.risk) } }) { Text(error) }
        }
        Div({ style { property("grid-column", "1 / -1"); property("display", "flex"); property("gap", "8px"); property("justify-content", "flex-end") } }) {
            OrdersButton(tr("admin_cancel"), kind = OrdersButtonKind.Ghost, enabled = !saving) { onCancel() }
            OrdersButton(if (saving) tr("admin_saving_ellipsis") else tr("admin_save"), kind = OrdersButtonKind.Primary, enabled = !saving) {
                saving = true; error = ""
                val updated = r.copy(
                    trackingNumber = tracking.trim(), deliveryStatus = status, shippingDate = shipDate,
                    productCost = product.toDoubleOrNull() ?: 0.0, shippingCost = shipping.toDoubleOrNull() ?: 0.0,
                    tariffCost = tariff.toDoubleOrNull() ?: 0.0, reason = reason.trim(),
                )
                MainScope().launch {
                    try {
                        fsSaveReplacement(updated)
                        onSaved(updated)
                    } catch (e: Throwable) {
                        error = "${tr("admin_error_prefix")} ${e.message}"
                    }
                    saving = false
                }
            }
        }
    }
}
