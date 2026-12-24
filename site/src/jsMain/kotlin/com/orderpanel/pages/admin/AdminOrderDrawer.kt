package com.orderpanel.pages.admin

import androidx.compose.runtime.*
import com.orderpanel.strings.tr
import kotlinx.browser.window
import kotlinx.coroutines.launch
import org.jetbrains.compose.web.dom.*

// The ledger's side drawer (port of AhrarWood's AdminOrderDrawer.kt): everything about one order that the
// five table columns leave out, plus its actions. Editing stays in the edit dialog on purpose (flags and
// costs are real accounts, so a change takes an explicit save) and deleting asks first. Etsy-only parts
// (tracking push step, TRY payout, follow-up message) are left out; TSCA comes with the customs panel.

@Composable
internal fun OrderDrawer(
    o: AdminOrder,
    orders: MutableState<List<AdminOrder>>,
    usdPerEur: Double,
    onClose: () -> Unit,
    onEdit: (AdminOrder) -> Unit,
    onDelete: (AdminOrder) -> Unit,
    onOpenLabel: ((AdminOrder) -> Unit)?,
) {
    val scope = rememberCoroutineScope()
    val stage = orderStage(o)
    var refreshingTrack by remember(o.id) { mutableStateOf(false) }
    var refreshingPrice by remember(o.id) { mutableStateOf(false) }
    var note by remember(o.id) { mutableStateOf("") }
    var noteIsError by remember(o.id) { mutableStateOf(false) }
    var activities by remember(o.id) { mutableStateOf<ShipmentData?>(null) }

    Div({
        style {
            property("display", "flex"); property("flex-direction", "column"); property("gap", "16px")
            property("background", P.surface); property("border", "1px solid ${P.border}"); property("border-radius", "10px")
            property("padding", "18px"); property("box-sizing", "border-box"); property("color", P.text)
        }
    }) {
        Div({ style { property("display", "flex"); property("align-items", "flex-start"); property("justify-content", "space-between"); property("gap", "10px") } }) {
            Div({ style { property("min-width", "0"); property("display", "flex"); property("flex-direction", "column"); property("gap", "3px") } }) {
                H3({
                    style {
                        property("margin", "0"); property("font-family", ORDERS_FONT); property("font-weight", "600")
                        property("font-size", "21px"); property("line-height", "1.2")
                        if (o.isRefunded) { property("text-decoration", "line-through"); property("color", P.risk) }
                    }
                }) { Text(o.receiverName) }
                Span({ style { property("font-size", "12.5px"); property("color", P.sub) } }) {
                    Text("${countryFlag(o.countryCode, o.country)} ${o.countryCode.ifBlank { o.country }} · ${shortDate(o.orderDate)} · ${o.orderQuantity} ${tr("admin_od_qty_unit")}")
                }
            }
            Button({
                attr("aria-label", tr("admin_od_close")); attr("title", tr("admin_od_close"))
                style {
                    property("flex", "none"); property("width", "32px"); property("height", "32px"); property("border", "0")
                    property("background", "transparent"); property("color", P.sub); property("font-size", "18px"); property("cursor", "pointer")
                }
                onClick { onClose() }
            }) { Text("×") }
        }

        Div({ style { property("display", "flex"); property("flex-wrap", "wrap"); property("align-items", "baseline"); property("gap", "4px 8px"); property("font-size", "13px") } }) {
            Span({ style { property("font-family", ORDERS_FONT); property("font-weight", "600") } }) { Text(o.sku.ifEmpty { "—" }) }
            Span({ style { property("color", P.sub) } }) { Text(displayPurchaseOption(o)) }
        }

        if (o.isOffsideAd || o.isRefunded || o.isEpp) {
            Div({ style { property("display", "flex"); property("flex-wrap", "wrap"); property("gap", "6px"); property("margin-top", "-8px") } }) {
                if (o.isOffsideAd) OrdersBadge(tr("admin_flag_ad"), P.info, P.infoBg)
                if (o.isRefunded) OrdersBadge(tr("admin_flag_refunded"), P.risk, P.riskBg)
                if (o.isEpp) OrdersBadge(tr("admin_flag_epp"), P.warn, P.warnBg, tr("admin_epp_tooltip"))
            }
        }

        Ol({ style { property("margin", "0"); property("padding", "0"); property("list-style", "none"); property("display", "flex"); property("flex-direction", "column"); property("gap", "7px") } }) {
            val steps = orderSteps(o)
            StepLine(tr("admin_od_step_label"), steps[0], if (o.labelCarrier.isNotEmpty()) carrierLabel(o.labelCarrier) else if (steps[0]) "" else tr("admin_od_none"))
            StepLine(tr("admin_ol_stage_transit"), steps[1], if (o.shippingDate.isNotEmpty()) shortDate(o.shippingDate) else "")
            val transit = if (o.shippingDate.isNotEmpty() && o.deliveryDate.isNotEmpty()) daysBetweenIso(o.shippingDate, o.deliveryDate) else null
            StepLine(
                tr("admin_ol_stage_delivered"), steps[2],
                when {
                    o.deliveryDate.isEmpty() -> ""
                    transit != null && transit >= 0 -> "${shortDate(o.deliveryDate)} · $transit ${tr("admin_od_days")}"
                    else -> shortDate(o.deliveryDate)
                },
            )
        }

        if (o.trackingNumber.isNotEmpty()) {
            Div({ style { property("display", "flex"); property("align-items", "center"); property("gap", "8px"); property("font-size", "12.5px"); property("min-width", "0") } }) {
                TrackingLink(o.cargoCompany, o.trackingNumber)
                if (o.cargoCompany.equals("Shipentegra", ignoreCase = true)) {
                    SpinButton(refreshingTrack, tr("admin_od_refresh_tracking")) {
                        refreshingTrack = true; note = ""
                        scope.launch {
                            val (data, err) = refreshOrderTracking(o, orders)
                            activities = data
                            if (err.isNotEmpty()) { note = err; noteIsError = true }
                            refreshingTrack = false
                        }
                    }
                }
            }
        }
        activities?.let { data ->
            Div({ style { property("font-size", "12px"); property("color", P.sub); property("display", "flex"); property("flex-direction", "column"); property("gap", "4px"); property("margin-top", "-6px") } }) {
                Div({ style { property("font-weight", "600"); property("color", P.text) } }) { Text(data.summary ?: data.status) }
                data.activities.take(6).forEach { a ->
                    Div { Text("${a.date.take(16)} · ${a.event}") }
                }
            }
        }

        Div({
            style {
                property("display", "flex"); property("flex-direction", "column"); property("gap", "6px"); property("padding", "12px 0")
                property("border-top", "1px solid ${P.border}"); property("border-bottom", "1px solid ${P.border}")
            }
        }) {
            ReceiptLine(tr("admin_od_earned"), "\$${o.profit.money()}")
            ReceiptLine(tr("admin_col_prod_cost"), "−\$${o.productCost.money()}")
            ReceiptLine(tr("admin_col_ship_cost"), if (isUnpriced(o)) tr("admin_od_price_pending") else "−\$${o.shippingCost.money()}") {
                if (isUnpriced(o) && o.seOrderId.isNotEmpty()) {
                    SpinButton(refreshingPrice, tr("admin_od_refresh_price")) {
                        refreshingPrice = true; note = ""
                        scope.launch {
                            val err = refreshOrderPrice(o, orders, usdPerEur)
                            if (err != null) { note = err; noteIsError = true }
                            refreshingPrice = false
                        }
                    }
                }
            }
            ReceiptLine(tr("admin_dist_slice_tariff"), "${if (o.tariffCost > 0.0) "−" else ""}\$${o.tariffCost.money()}")
            if (o.kgDesi > 0.0) ReceiptLine(tr("admin_sr_col_kgdesi"), o.kgDesi.money())
            Div({ style { property("display", "flex"); property("justify-content", "space-between"); property("align-items", "baseline"); property("gap", "12px"); property("margin-top", "6px") } }) {
                Span({ style { property("font-weight", "600") } }) { Text(tr("admin_dist_slice_net")) }
                Span({
                    style {
                        property("font-family", ORDERS_FONT); property("font-size", "24px"); property("font-weight", "600")
                        if (o.netProfit < 0) property("color", P.risk)
                    }
                }) { Text("${if (isUnpriced(o)) "~" else ""}\$${o.netProfit.money()}") }
            }
        }

        if (note.isNotEmpty()) {
            Div({ style { property("font-size", "12.5px"); property("color", if (noteIsError) P.risk else P.ok) } }) { Text(note) }
        }

        Div({ style { property("display", "flex"); property("flex-direction", "column"); property("gap", "8px") } }) {
            if (stage == OrderStage.NeedsLabel && o.source == "api" && onOpenLabel != null) {
                OrdersButton(tr("admin_ol_create_label"), kind = OrdersButtonKind.Primary, minHeight = "44px") { onOpenLabel(o) }
            }
            Div({ style { property("display", "flex"); property("gap", "8px") } }) {
                Div({ style { property("flex", "1"); property("display", "grid") } }) {
                    OrdersButton(tr("admin_edit"), kind = OrdersButtonKind.Ghost) { onEdit(o) }
                }
                Div({ style { property("flex", "1"); property("display", "grid") } }) {
                    OrdersButton(tr("admin_delete"), kind = OrdersButtonKind.Danger) {
                        if (window.confirm("${o.receiverName}: ${tr("admin_od_delete_confirm")}")) onDelete(o)
                    }
                }
            }
        }
    }
}

/** Tracking number linking to the carrier's own page (ShipEntegra, FedEx, UPS). */
@Composable
internal fun TrackingLink(carrier: String, number: String) {
    val url = when {
        carrier.equals("Shipentegra", ignoreCase = true) -> "https://track.shipentegra.com/?trackno=$number"
        carrier.equals("FedEx", ignoreCase = true) -> "https://www.fedex.com/fedextrack/?trknbr=$number"
        else -> "https://www.ups.com/track?loc=tr_TR&tracknum=$number"
    }
    A(href = url, attrs = {
        attr("target", "_blank"); attr("rel", "noopener noreferrer")
        style { property("font-family", ORDERS_FONT); property("color", P.accent); property("overflow-wrap", "anywhere") }
    }) { Text(number) }
}

@Composable
private fun StepLine(label: String, done: Boolean, detail: String) {
    Li({ style { property("display", "flex"); property("align-items", "center"); property("gap", "10px"); property("font-size", "13px") } }) {
        Span({
            style {
                property("flex", "none"); property("width", "10px"); property("height", "10px"); property("border-radius", "50%")
                property("box-sizing", "border-box"); property("border", "2px solid ${if (done) P.ok else P.strong}")
                property("background", if (done) P.ok else "transparent")
            }
        }) {}
        Span({ style { property("flex", "1"); property("font-weight", if (done) "600" else "400") } }) { Text(label) }
        Span({ style { property("font-size", "12px"); property("color", P.sub); property("text-align", "right") } }) { Text(detail) }
    }
}

@Composable
private fun ReceiptLine(label: String, value: String, trailing: @Composable () -> Unit = {}) {
    Div({ style { property("display", "flex"); property("justify-content", "space-between"); property("align-items", "center"); property("gap", "12px"); property("font-size", "13px") } }) {
        Span({ style { property("color", P.sub) } }) { Text(label) }
        Span({ style { property("display", "flex"); property("align-items", "center"); property("gap", "6px") } }) {
            Text(value)
            trailing()
        }
    }
}

@Composable
internal fun SpinButton(spinning: Boolean, label: String, action: () -> Unit) {
    Button({
        if (spinning) attr("disabled", "")
        attr("aria-label", label); attr("title", label)
        style {
            property("border", "0"); property("background", "transparent"); property("padding", "2px 4px"); property("color", P.accent)
            property("font-size", "14px"); property("line-height", "1"); property("cursor", if (spinning) "default" else "pointer")
            if (spinning) property("animation", "adminSpin 0.75s linear infinite")
        }
        onClick { if (!spinning) action() }
    }) { Text("↻") }
}
