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

import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import org.jetbrains.compose.web.dom.Button
import org.jetbrains.compose.web.dom.Div
import org.jetbrains.compose.web.dom.Span
import org.jetbrains.compose.web.dom.Text

// The "Kargo Performansı" card of Analitik Özeti. Every time is read from the three dates an order
// carries: order → shipped is processing, shipped → delivered is transit. A total is always processing
// plus transit, so the bar and its label agree; an order still on its way counts toward processing only.

/** Fewer deliveries than this make an average worth a label: one late parcel can swing it. */
private const val FEW_DELIVERIES = 5
private const val WITHIN_DAYS = 7

private class ShipLeg(val order: AdminOrder, val processing: Int?, val transit: Int?)

private fun legOf(o: AdminOrder): ShipLeg {
    fun days(from: String, to: String): Int? =
        if (from.length < 10 || to.length < 10) null else daysBetweenIso(from.take(10), to.take(10))?.takeIf { it >= 0 }
    return ShipLeg(o, days(o.orderDate, o.shippingDate), days(o.shippingDate, o.deliveryDate))
}

private fun List<Int>.averageOrZero(): Double = if (isEmpty()) 0.0 else average()

private class ShipRow(val label: String, group: List<ShipLeg>) {
    val delivered = group.mapNotNull { it.transit }
    val processing = group.mapNotNull { it.processing }.averageOrZero()
    val transit = delivered.averageOrZero()
    val total = processing + transit
}

@Composable
internal fun AnalyticsShippingCard(orders: List<AdminOrder>, onSelectOrder: (AdminOrder) -> Unit) {
    val legs = orders.map(::legOf)
    val shipped = legs.count { it.processing != null }
    val deliveredLegs = legs.filter { it.transit != null }

    AnalyticsCard() {
        Div({
            style {
                property("display", "flex"); property("flex-wrap", "wrap"); property("align-items", "flex-end")
                property("justify-content", "space-between"); property("gap", "12px")
            }
        }) {
            Div {
                AnalyticsCardTitle(
                    tr("admin_shipperf_title"),
                    "$shipped ${tr("admin_as_shipped_orders")} · ${deliveredLegs.size} ${tr("admin_shipperf_delivered_orders_word")}",
                )
            }
            Div({ style { property("display", "flex"); property("gap", "16px"); property("font-size", "12px"); property("color", P.sub) } }) {
                LegendItem(tr("admin_as_processing"), P.cProd)
                LegendItem(tr("admin_as_transit"), P.cShip)
            }
        }

        if (shipped == 0) {
            Div({ style { property("margin-top", "14px"); property("font-size", "13px"); property("color", P.sub) } }) {
                Text(tr("admin_shipperf_no_data"))
            }
        } else {
            JourneyBar(ShipRow("", legs), deliveredLegs.isNotEmpty())
        }

        if (deliveredLegs.isNotEmpty()) {
            val byCarrier = legs.groupBy { carrierOf(it.order).ifBlank { "—" } }
                .map { (name, group) -> ShipRow(name, group) }.filter { it.delivered.isNotEmpty() }.sortedBy { it.total }
            val byCountry = legs.groupBy { analyticsCountry(it.order.country) }
                .map { (name, group) -> ShipRow(analyticsCountryLabel(name), group) }.filter { it.delivered.isNotEmpty() }.sortedBy { it.total }
            val axis = (byCarrier + byCountry).maxOf { it.total }.coerceAtLeast(1.0)
            Div({
                style {
                    property("display", "grid"); property("grid-template-columns", "repeat(auto-fit,minmax(min(100%,320px),1fr))")
                    property("gap", "24px 32px"); property("margin-top", "20px")
                }
            }) {
                ShipRows(tr("admin_shipperf_by_carrier"), byCarrier, axis)
                ShipRows(tr("admin_shipperf_by_country"), byCountry, axis)
            }
            Div({
                style {
                    property("display", "grid"); property("grid-template-columns", "repeat(auto-fit,minmax(min(100%,320px),1fr))")
                    property("gap", "24px 32px"); property("margin-top", "20px"); property("padding-top", "18px"); property("border-top", "1px solid ${P.border}")
                }
            }) {
                TransitHistogram(deliveredLegs.map { it.transit!! })
                SlowestOrders(deliveredLegs, onSelectOrder)
            }
        }
    }
}

@Composable
private fun LegendItem(label: String, color: String) {
    Span({ style { property("display", "flex"); property("align-items", "center"); property("gap", "6px") } }) {
        Span({ style { property("width", "12px"); property("height", "12px"); property("border-radius", "3px"); property("background", color) } }) {}
        Text(label)
    }
}

@Composable
private fun JourneyFigure(value: Double, label: String, alignEnd: Boolean = false) {
    Span({ if (alignEnd) style { property("text-align", "right") } }) {
        Span({ style { property("font-size", "18px"); property("font-weight", "700"); property("font-variant-numeric", "tabular-nums") } }) { Text(fmtDec1(value)) }
        Text(" ${tr("admin_shipperf_days_word")}")
        Div { Text(label) }
    }
}

@Composable
private fun JourneyBar(all: ShipRow, hasDelivered: Boolean) {
    Div({ style { property("display", "flex"); property("gap", "2px"); property("margin-top", "18px"); property("min-height", "56px"); property("font-size", "13px") } }) {
        Div({
            style {
                property("flex", "${all.processing.coerceAtLeast(0.1)} 1 0"); property("min-width", "96px"); property("box-sizing", "border-box"); property("padding", "8px 12px")
                property("background", P.cProd); property("color", "#1A1612")
                property("border-radius", if (hasDelivered) "6px 0 0 6px" else "6px")
            }
        }) { JourneyFigure(all.processing, tr("admin_as_processing")) }
        if (hasDelivered) {
            Div({
                style {
                    property("flex", "${all.transit.coerceAtLeast(0.1)} 1 0"); property("box-sizing", "border-box"); property("padding", "8px 12px")
                    property("background", P.cShip); property("color", P.onShip); property("border-radius", "0 6px 6px 0")
                    property("display", "flex"); property("justify-content", "space-between"); property("gap", "12px")
                }
            }) {
                JourneyFigure(all.transit, tr("admin_as_transit"))
                JourneyFigure(all.total, tr("admin_as_total"), alignEnd = true)
            }
        }
    }
}

@Composable
private fun ShipRows(title: String, rows: List<ShipRow>, axis: Double) {
    Div({ style { property("min-width", "0") } }) {
        Div({ style { property("font-size", "12.5px"); property("font-weight", "700"); property("color", P.text); property("margin-bottom", "10px") } }) { Text(title) }
        Div({ style { property("display", "flex"); property("flex-direction", "column"); property("gap", "8px") } }) {
            rows.forEach { r ->
                val few = r.delivered.size < FEW_DELIVERIES
                Div({
                    style {
                        property("display", "grid"); property("grid-template-columns", "126px minmax(0,1fr) 58px"); property("align-items", "center")
                        property("gap", "10px"); property("font-size", "13px"); property("min-height", "26px"); property("color", P.text)
                    }
                }) {
                    Span({ style { property("min-width", "0"); property("overflow", "hidden"); property("text-overflow", "ellipsis"); property("white-space", "nowrap") } }) {
                        Text("${r.label} ")
                        Span({ style { property("color", P.sub); property("font-size", "11.5px") } }) {
                            Text(if (few) "${r.delivered.size}, ${tr("admin_as_few_data")}" else r.delivered.size.toString())
                        }
                    }
                    Div({ style { property("display", "flex"); property("gap", "2px"); property("height", "14px") } }) {
                        Div({ style { property("width", "${r.processing / axis * 100.0}%"); property("background", P.cProd); property("border-radius", "4px 0 0 4px") } }) {}
                        Div({ style { property("width", "${r.transit / axis * 100.0}%"); property("background", P.cShip); property("border-radius", "0 4px 4px 0") } }) {}
                    }
                    Span({ style { property("text-align", "right"); property("font-weight", "600"); property("font-variant-numeric", "tabular-nums") } }) {
                        Text("${fmtDec1(r.total)} ${tr("admin_as_day_short")}")
                    }
                }
            }
        }
    }
}

/** Buckets: 2 days or fewer, one per day up to 12, then 13 or more. */
@Composable
private fun TransitHistogram(days: List<Int>) {
    var hover by remember { mutableStateOf("") }
    val buckets = (2..13).map { b ->
        val n = days.count { d -> if (b == 2) d <= 2 else if (b == 13) d >= 13 else d == b }
        Triple(if (b == 2) "≤2" else if (b == 13) "13+" else b.toString(), n, b <= WITHIN_DAYS)
    }
    val max = buckets.maxOf { it.second }.coerceAtLeast(1)
    val within = round(days.count { it <= WITHIN_DAYS }.toDouble() / days.size * 100.0).toInt()
    Div({ style { property("min-width", "0") } }) {
        AnalyticsCardTitle(tr("admin_as_hist_title"), "$within% ${tr("admin_as_within_suffix")}")
        Div({
            style { property("display", "flex"); property("align-items", "flex-end"); property("gap", "4px"); property("height", "110px"); property("margin-top", "12px") }
            onMouseLeave { hover = "" }
        }) {
            buckets.forEach { (label, n, inTime) ->
                Div({
                    style { property("flex", "1"); property("min-width", "0"); property("height", "100%"); property("display", "flex"); property("flex-direction", "column"); property("justify-content", "flex-end") }
                    onMouseEnter { hover = "$label ${tr("admin_shipperf_days_word")}: $n ${tr("admin_orders_word")}, ${fmtDec1(n.toDouble() / days.size * 100.0)}%" }
                }) {
                    Div({
                        style {
                            property("height", "${n.toDouble() / max * 100.0}%"); property("min-height", if (n > 0) "2px" else "0")
                            property("background", if (inTime) P.cShip else P.cProd); property("border-radius", "4px 4px 0 0")
                        }
                    }) {}
                }
            }
        }
        Div({ style { property("display", "flex"); property("gap", "4px"); property("border-top", "1px solid ${P.strong}"); property("padding-top", "4px") } }) {
            buckets.forEach { (label, _, _) ->
                Span({ style { property("flex", "1"); property("min-width", "0"); property("text-align", "center"); property("font-size", "11px"); property("color", P.sub); property("font-variant-numeric", "tabular-nums") } }) { Text(label) }
            }
        }
        Div({
            attr("aria-live", "polite")
            style { property("display", "flex"); property("flex-wrap", "wrap"); property("gap", "4px 14px"); property("margin-top", "8px"); property("font-size", "12px"); property("color", P.sub); property("min-height", "16px") }
        }) {
            if (hover.isNotEmpty()) {
                Text(hover)
            } else {
                LegendItem(tr("admin_as_within_legend"), P.cShip)
                LegendItem(tr("admin_as_over_legend"), P.cProd)
            }
        }
    }
}

@Composable
private fun SlowestOrders(delivered: List<ShipLeg>, onSelectOrder: (AdminOrder) -> Unit) {
    Div({ style { property("min-width", "0") } }) {
        AnalyticsCardTitle(tr("admin_as_slowest"), tr("admin_as_slowest_hint"))
        Div({ style { property("margin-top", "8px") } }) {
            delivered.sortedByDescending { it.transit }.take(3).forEach { leg ->
                val o = leg.order
                Button({
                    attr("type", "button")
                    style {
                        property("display", "grid"); property("grid-template-columns", "58px minmax(0,1fr) auto"); property("align-items", "center"); property("gap", "10px")
                        property("width", "100%"); property("min-height", "44px"); property("background", "none"); property("border", "0"); property("border-top", "1px solid ${P.border}")
                        property("padding", "0 2px"); property("font-family", "inherit"); property("font-size", "13px"); property("color", P.text); property("text-align", "left"); property("cursor", "pointer")
                    }
                    onClick { onSelectOrder(o) }
                }) {
                    Span({ style { property("font-weight", "700"); property("font-variant-numeric", "tabular-nums") } }) { Text("${leg.transit} ${tr("admin_shipperf_days_word")}") }
                    Span({ style { property("overflow", "hidden"); property("text-overflow", "ellipsis"); property("white-space", "nowrap") } }) {
                        Text("${analyticsCountryLabel(analyticsCountry(o.country))} · ${carrierOf(o).ifBlank { "—" }}")
                    }
                    Span({ style { property("color", P.sub); property("font-size", "12px"); property("overflow", "hidden"); property("text-overflow", "ellipsis"); property("white-space", "nowrap"); property("max-width", "140px") } }) {
                        Text(o.receiverName.ifBlank { o.id })
                    }
                }
            }
        }
    }
}
