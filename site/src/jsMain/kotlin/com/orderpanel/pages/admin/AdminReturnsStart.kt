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



// "+ Yeni İade / Değişim": step 1 finds the customer's order (or goes on without one), step 2 says
// what happened. The caller opens the matching form — see ReturnsExchangesTab.

internal enum class ReturnKind { Refund, Exchange }

@Composable
internal fun ReturnStartDialog(
    orders: List<AdminOrder>,
    inputBg: String,
    onClose: () -> Unit,
    onContinue: (AdminOrder?, ReturnKind) -> Unit,
) {
    var query by remember { mutableStateOf("") }
    var picked by remember { mutableStateOf<AdminOrder?>(null) }
    var noOrder by remember { mutableStateOf(false) }
    var kind by remember { mutableStateOf<ReturnKind?>(null) }

    val q = query.trim()
    val matches = orders
        .filter { o -> q.isEmpty() || listOf(o.receiverName, o.trackingNumber, o.marketplaceOrderId, o.sku).any { it.contains(q, ignoreCase = true) } }
        .sortedByDescending { it.orderDate }
        .take(12)
    // Without a ShipEntegra id there is no original shipment to copy, so the exchange is only recorded.
    val hasShipment = picked?.let { seIdOf(it) != null } ?: false
    val chosen = picked != null || noOrder

    Div({
        style {
            property("position", "fixed"); property("inset", "0"); property("background", "rgba(0,0,0,0.55)")
            property("z-index", "1000"); property("display", "flex"); property("align-items", "center"); property("justify-content", "center")
            property("padding", "16px"); property("box-sizing", "border-box")
        }
        onClick { onClose() }
    }) {
        Div({
            attr("role", "dialog"); attr("aria-modal", "true")
            style {
                property("background", P.surface); property("border", "1px solid ${P.border}"); property("border-radius", "12px")
                property("width", "100%"); property("max-width", "560px"); property("max-height", "88vh"); property("overflow-y", "auto")
                property("box-sizing", "border-box"); property("padding", "20px 22px"); property("color", P.text); property("font-family", ORDERS_FONT)
                property("display", "flex"); property("flex-direction", "column"); property("gap", "14px")
                property("box-shadow", "0 24px 60px rgba(0,0,0,0.35)")
            }
            onClick { it.stopPropagation() }
        }) {
            Div({ style { property("display", "flex"); property("align-items", "center"); property("justify-content", "space-between"); property("gap", "12px") } }) {
                Div({ style { property("font-size", "16px"); property("font-weight", "700") } }) { Text(tr("admin_rx_new_title")) }
                Button({
                    attr("aria-label", tr("admin_cancel"))
                    style {
                        property("border", "0"); property("background", "transparent"); property("color", P.sub)
                        property("font-size", "18px"); property("cursor", "pointer"); property("line-height", "1")
                    }
                    onClick { onClose() }
                }) { Text("✕") }
            }

            StepLabel(tr("admin_rx_step_customer"))
            if (!chosen) {
                Input(InputType.Text) {
                    value(query); onInput { ev -> query = ev.value }
                    attr("placeholder", tr("admin_ms_search_ph"))
                    attr("aria-label", tr("admin_ms_search_ph"))
                    attr("autofocus", "")
                    style {
                        property("width", "100%"); property("box-sizing", "border-box"); property("padding", "9px 11px")
                        property("border", "1px solid ${P.border}"); property("border-radius", "8px"); property("background", inputBg)
                        property("color", P.text); property("font-family", "inherit"); property("font-size", "13px")
                    }
                }
                if (matches.isEmpty()) {
                    Div({ style { property("font-size", "12px"); property("color", P.sub) } }) { Text(tr("admin_ms_no_match")) }
                } else {
                    Div({ style { property("display", "flex"); property("flex-direction", "column"); property("gap", "4px") } }) {
                        matches.forEach { cand ->
                            Button({
                                style {
                                    property("padding", "8px 10px"); property("border-radius", "8px"); property("cursor", "pointer")
                                    property("border", "1px solid ${P.border}"); property("background", "transparent"); property("font-family", "inherit")
                                    property("font-size", "12.5px"); property("color", P.text); property("text-align", "left")
                                    property("display", "flex"); property("justify-content", "space-between"); property("gap", "8px")
                                }
                                onClick { picked = cand }
                            }) {
                                Span({ style { property("font-weight", "600") } }) { Text(cand.receiverName.ifBlank { "—" }) }
                                Span({ style { property("color", P.sub); property("white-space", "nowrap") } }) { Text(orderLine(cand)) }
                            }
                        }
                    }
                }
                LinkButton(tr("admin_rx_no_order")) { noOrder = true }
            } else {
                Div({
                    style {
                        property("display", "flex"); property("align-items", "center"); property("gap", "10px"); property("flex-wrap", "wrap")
                        property("padding", "10px 12px"); property("border", "1px solid ${P.border}"); property("border-radius", "8px"); property("background", P.head)
                        property("font-size", "13px")
                    }
                }) {
                    val o = picked
                    if (o != null) {
                        Span({ style { property("font-weight", "700") } }) { Text(o.receiverName.ifBlank { "—" }) }
                        Span({ style { property("color", P.sub) } }) { Text(orderLine(o)) }
                    } else {
                        Span({ style { property("font-weight", "700") } }) { Text(tr("admin_rx_no_order_title")) }
                    }
                    Span({ style { property("flex", "1") } }) {}
                    LinkButton(tr("admin_ms_change_order")) { picked = null; noOrder = false }
                }

                StepLabel(tr("admin_rx_step_kind"))
                Div({ style { property("display", "grid"); property("grid-template-columns", "repeat(auto-fit, minmax(200px, 1fr))"); property("gap", "8px") } }) {
                    KindCard("↩", tr("admin_rx_kind_refund"), tr("admin_rx_kind_refund_desc"), kind == ReturnKind.Refund) {
                        kind = ReturnKind.Refund
                    }
                    KindCard(
                        "📦", tr("admin_rx_kind_exchange"),
                        if (hasShipment) tr("admin_rx_kind_exchange_desc") else tr("admin_rx_kind_exchange_record_desc"),
                        kind == ReturnKind.Exchange,
                    ) { kind = ReturnKind.Exchange }
                }
                if (kind == ReturnKind.Exchange && !hasShipment) {
                    Div({ style { property("font-size", "12px"); property("color", P.warn) } }) { Text(tr("admin_rx_no_se")) }
                }
            }

            Div({ style { property("display", "flex"); property("justify-content", "flex-end"); property("gap", "8px"); property("padding-top", "4px") } }) {
                OrdersButton(tr("admin_cancel"), kind = OrdersButtonKind.Ghost) { onClose() }
                OrdersButton(tr("admin_rx_continue"), kind = OrdersButtonKind.Primary, enabled = chosen && kind != null) {
                    val k = kind
                    if (chosen && k != null) onContinue(picked, k)
                }
            }
        }
    }
}

private fun orderLine(o: AdminOrder): String =
    listOf(isoDayOf(o.orderDate), o.sku.ifBlank { "—" }, orderIso2(o).ifBlank { o.country }).joinToString(" · ")

@Composable
private fun LinkButton(label: String, action: () -> Unit) {
    Button({
        style {
            property("align-self", "flex-start"); property("border", "0"); property("background", "transparent"); property("cursor", "pointer"); property("padding", "0")
            property("color", P.accent); property("font-family", "inherit"); property("font-size", "12px"); property("font-weight", "600")
        }
        onClick { action() }
    }) { Text(label) }
}

@Composable
private fun StepLabel(label: String) {
    Div({
        style {
            property("font-size", "11px"); property("font-weight", "700"); property("letter-spacing", "0.06em")
            property("text-transform", "uppercase"); property("color", P.sub)
        }
    }) { Text(label) }
}

@Composable
private fun KindCard(icon: String, title: String, desc: String, selected: Boolean, onSelect: () -> Unit) {
    Button({
        attr("aria-pressed", selected.toString())
        style {
            property("display", "flex"); property("flex-direction", "column"); property("align-items", "flex-start"); property("gap", "4px")
            property("padding", "12px 14px"); property("border-radius", "10px"); property("text-align", "left"); property("font-family", "inherit")
            property("border", if (selected) "2px solid ${P.accent}" else "1px solid ${P.strong}")
            property("background", if (selected) P.head else "transparent")
            property("color", P.text); property("cursor", "pointer")
        }
        onClick { onSelect() }
    }) {
        Span({ style { property("font-size", "14px"); property("font-weight", "700") } }) { Text("$icon $title") }
        Span({ style { property("font-size", "12px"); property("color", P.sub); property("line-height", "1.4") } }) { Text(desc) }
    }
}
