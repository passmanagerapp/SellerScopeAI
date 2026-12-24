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
import org.jetbrains.compose.web.dom.H2
import org.jetbrains.compose.web.dom.Span
import org.jetbrains.compose.web.dom.Text

// "Analitik Özeti" at the bottom of the Orders tab, one period switch for the whole section: where
// the marketplace earnings went, then the SKU table and countries, then shipping (AdminAnalyticsShipping.kt).
//
// `customValue` is deliberately not read here: it is the value declared to customs, not revenue. The
// base of every share is net + shipping + customs + product, which is `profit` by the order invariant
// and also balances for a snapshot, so the waterfall always adds up.

internal class AnalyticsLosses(val refunds: Int, val replacements: Int, val total: Double)

/** Money totals of a period. A snapshot is a closed month, so all its orders count as priced. */
private class PeriodMoney(
    val orders: Int, val net: Double, val shipping: Double, val tariff: Double, val product: Double, val ads: Double,
    val pricedOrders: Int, val pricedNet: Double, val countries: Map<String, Int>,
) {
    val earned = net + shipping + tariff + product
    val netAfterAds = net - ads
}

private val COUNTRY_ORDER = listOf("US", "UK", "EU", "Canada", "Other")

internal fun analyticsCountry(raw: String): String = when (raw) {
    "US", "USA" -> "US"
    "UK", "EU", "Canada" -> raw
    else -> "Other"
}

internal fun analyticsCountryLabel(country: String): String =
    if (country == "Other") tr("admin_dist_other") else country

private fun moneyOfMonth(monthKey: String, orders: List<AdminOrder>, adOverrides: Map<String, Double>): PeriodMoney {
    val priced = orders.filter { !isUnpriced(it) }
    return PeriodMoney(
        orders.size, orders.sumOf { it.netProfit }, orders.sumOf { it.shippingCost }, orders.sumOf { it.tariffCost },
        orders.sumOf { it.productCost }, adOverrides[monthKey] ?: 0.0, priced.size, priced.sumOf { it.netProfit },
        orders.groupingBy { analyticsCountry(it.country) }.eachCount(),
    )
}

/** The panel's yearly convention: snapshots for closed months, live orders for the rest. */
private fun moneyOfYear(orders: List<AdminOrder>, snapshots: List<MonthlySnapshot>, adOverrides: Map<String, Double>): PeriodMoney {
    val snapMonths = snapshots.map { it.month }.toSet()
    val live = orders.filter { isoDayOf(it.orderDate).take(7) !in snapMonths }
    val priced = live.filter { !isUnpriced(it) }
    val countries = mutableMapOf<String, Int>()
    snapshots.forEach { s -> s.countryBreakdown.forEach { (c, n) -> analyticsCountry(c).let { countries[it] = (countries[it] ?: 0) + n } } }
    live.forEach { o -> analyticsCountry(o.country).let { countries[it] = (countries[it] ?: 0) + 1 } }
    return PeriodMoney(
        snapshots.sumOf { it.orderCount } + live.size,
        snapshots.sumOf { it.totalNetIncome } + live.sumOf { it.netProfit },
        snapshots.sumOf { it.totalShippingCost } + live.sumOf { it.shippingCost },
        snapshots.sumOf { it.totalTariffCost } + live.sumOf { it.tariffCost },
        snapshots.sumOf { it.totalProductCost } + live.sumOf { it.productCost },
        snapshots.sumOf { it.totalAdExpense } + live.map { isoDayOf(it.orderDate).take(7) }.distinct().sumOf { adOverrides[it] ?: 0.0 },
        snapshots.sumOf { it.orderCount } + priced.size,
        snapshots.sumOf { it.totalNetIncome } + priced.sumOf { it.netProfit },
        countries,
    )
}

private fun groupDigits(n: Long): String = n.toString().reversed().chunked(3).joinToString(",").reversed()

internal fun fmtUsd0(v: Double): String = "${if (v < 0) "−" else ""}\$${groupDigits(round(abs(v)).toLong())}"
internal fun fmtUsd2(v: Double): String = "${if (v < 0) "−" else ""}\$${abs(v).asDynamic().toFixed(2) as String}"
internal fun fmtDec1(v: Double): String = v.asDynamic().toFixed(1) as String

@Composable
internal fun AnalyticsCard(flex: String? = null, content: @Composable () -> Unit) {
    Div({
        style {
            property("background", P.surface); property("border", "1px solid ${P.border}"); property("border-radius", "12px")
            property("padding", "22px"); property("box-sizing", "border-box"); property("min-width", "0")
            if (flex != null) property("flex", flex)
        }
    }) { content() }
}

@Composable
internal fun AnalyticsCardTitle(title: String, hint: String?) {
    Div({ style { property("font-size", "13px"); property("font-weight", "700"); property("color", P.text) } }) { Text(title) }
    if (!hint.isNullOrEmpty()) {
        Div({ style { property("font-size", "12px"); property("color", P.sub); property("margin-top", "2px") } }) { Text(hint) }
    }
}

@Composable
internal fun AnalyticsSummarySection(
    monthKey: String,
    monthOrders: List<AdminOrder>,
    yearOrders: List<AdminOrder>,
    yearSnapshots: List<MonthlySnapshot>,
    adOverrides: Map<String, Double>,
    monthLosses: AnalyticsLosses,
    yearLosses: AnalyticsLosses,
    isDark: Boolean,
    onSelectOrder: (AdminOrder) -> Unit,
) {
    var yearly by remember { mutableStateOf(false) }
    val orders = if (yearly) yearOrders else monthOrders
    val money = if (yearly) moneyOfYear(yearOrders, yearSnapshots, adOverrides) else moneyOfMonth(monthKey, monthOrders, adOverrides)
    val losses = if (yearly) yearLosses else monthLosses
    val periodLabel = if (yearly) monthKey.take(4) else monthTitle(monthKey)

    Div({ style { property("display", "flex"); property("flex-direction", "column"); property("gap", "16px") } }) {
        Div({
            style {
                property("display", "flex"); property("flex-wrap", "wrap"); property("align-items", "center")
                property("justify-content", "space-between"); property("gap", "12px")
            }
        }) {
            Div {
                H2({ style { property("margin", "0"); property("font-size", "22px"); property("font-weight", "700"); property("letter-spacing", "-0.01em"); property("color", P.text) } }) {
                    Text(tr("admin_analytics_summary_title"))
                }
                Div({ style { property("font-size", "12px"); property("color", P.sub); property("margin-top", "2px") } }) {
                    Text("$periodLabel · ${money.orders} ${tr("admin_orders_word")}")
                }
            }
            Div({
                attr("role", "group")
                style { property("display", "flex"); property("border", "1px solid ${P.strong}"); property("border-radius", "8px"); property("overflow", "hidden") }
            }) {
                PeriodButton(tr("admin_period_monthly"), !yearly) { yearly = false }
                PeriodButton(tr("admin_period_yearly"), yearly) { yearly = true }
            }
        }

        if (money.orders == 0) {
            AnalyticsCard() {
                Div({ style { property("font-size", "13px"); property("color", P.sub) } }) { Text(tr("admin_as_no_orders")) }
            }
        } else {
            Div({ style { property("display", "flex"); property("flex-wrap", "wrap"); property("gap", "16px") } }) {
                EarningsWaterfall(money)
                PerOrderCard(money, orders, losses)
            }
            Div({ style { property("display", "flex"); property("flex-wrap", "wrap"); property("gap", "16px") } }) {
                ProductsCard(orders, money)
                CountriesCard(money)
            }
            AnalyticsShippingCard(orders, onSelectOrder)
        }
    }
}

@Composable
private fun PeriodButton(label: String, on: Boolean, action: () -> Unit) {
    Button({
        attr("type", "button"); attr("aria-pressed", on.toString())
        style {
            property("min-height", "44px"); property("padding", "0 18px"); property("border", "0"); property("cursor", "pointer")
            property("font-family", "inherit"); property("font-size", "13px"); property("font-weight", "600")
            property("background", if (on) P.accent else "transparent"); property("color", if (on) P.ink else P.text)
        }
        onClick { action() }
    }) { Text(label) }
}

private class FallRow(
    val label: String, val left: Double, val width: Double, val value: String, val pct: String,
    val color: String, val strong: Boolean, val readout: String,
)

@Composable
private fun EarningsWaterfall(m: PeriodMoney) {
    var hover by remember { mutableStateOf("") }
    val base = m.earned.coerceAtLeast(0.01)
    fun pct(v: Double) = fmtDec1(v / base * 100.0)
    val share = tr("admin_as_share_of_earnings")
    val per = tr("admin_analytics_per_order")

    var running = m.earned
    fun cost(label: String, v: Double, perOrders: Int): FallRow {
        running -= v
        val left = (running / base * 100.0).coerceIn(0.0, 100.0)
        val perValue = if (perOrders > 0) fmtUsd2(v / perOrders) else "—"
        return FallRow(
            label, left, (v / base * 100.0).coerceIn(0.0, 100.0 - left), "−${fmtUsd0(v)}", pct(v), P.cost, false,
            "$label: ${fmtUsd0(v)} · $share ${pct(v)}% · $per $perValue",
        )
    }
    val rows = listOf(
        FallRow(tr("admin_as_fall_earned"), 0.0, 100.0, fmtUsd0(m.earned), "100.0", P.cShip, true, "${tr("admin_as_fall_earned")}: ${fmtUsd0(m.earned)} · ${m.orders} ${tr("admin_orders_word")}"),
        cost(tr("admin_as_fall_product"), m.product, m.orders),
        cost(tr("admin_as_fall_shipping"), m.shipping, m.pricedOrders),
        cost(tr("admin_as_fall_customs"), m.tariff, m.orders),
        cost(tr("admin_as_fall_ads"), m.ads, m.orders),
        FallRow(
            tr("admin_as_fall_net"), 0.0, (abs(m.netAfterAds) / base * 100.0).coerceIn(0.0, 100.0), fmtUsd0(m.netAfterAds), pct(m.netAfterAds),
            if (m.netAfterAds >= 0) P.cNet else P.risk, true,
            "${tr("admin_as_fall_net")}: ${fmtUsd0(m.netAfterAds)} · $per ${fmtUsd2(m.netAfterAds / m.orders)}",
        ),
    )

    AnalyticsCard(flex = "2 1 560px") {
        Div({
            style {
                property("display", "flex"); property("flex-wrap", "wrap"); property("align-items", "baseline")
                property("justify-content", "space-between"); property("gap", "8px 24px")
            }
        }) {
            Div { AnalyticsCardTitle(tr("admin_as_where_title"), "${tr("admin_as_left_after_ads")} · $share ${pct(m.netAfterAds)}%") }
            Div({
                style {
                    property("font-size", "34px"); property("font-weight", "700"); property("letter-spacing", "-0.02em")
                    property("font-variant-numeric", "tabular-nums"); property("color", if (m.netAfterAds >= 0) P.text else P.risk)
                }
            }) { Text(fmtUsd0(m.netAfterAds)) }
        }
        Div({
            style { property("display", "flex"); property("flex-direction", "column"); property("gap", "4px"); property("margin-top", "18px") }
            onMouseLeave { hover = "" }
        }) {
            rows.forEach { r ->
                Div({
                    style {
                        property("display", "grid"); property("grid-template-columns", "96px minmax(0,1fr) 76px 50px"); property("align-items", "center")
                        property("gap", "10px"); property("min-height", "34px"); property("font-size", "13px"); property("color", P.text)
                    }
                    onMouseEnter { hover = r.readout }
                }) {
                    val weight = if (r.strong) "700" else "400"
                    Span({ style { property("font-weight", weight) } }) { Text(r.label) }
                    Div({ style { property("position", "relative"); property("height", "20px") } }) {
                        Div({
                            style {
                                property("position", "absolute"); property("top", "0"); property("bottom", "0")
                                property("left", "${r.left}%"); property("width", "${r.width}%"); property("min-width", "3px")
                                property("background", r.color); property("border-radius", "4px")
                            }
                        }) {}
                    }
                    Span({ style { property("text-align", "right"); property("font-weight", weight); property("font-variant-numeric", "tabular-nums") } }) { Text(r.value) }
                    Span({ style { property("text-align", "right"); property("color", P.sub); property("font-size", "12px"); property("font-variant-numeric", "tabular-nums") } }) { Text("${r.pct}%") }
                }
            }
        }
        Div({
            attr("aria-live", "polite")
            style { property("margin-top", "12px"); property("font-size", "12px"); property("color", P.sub); property("min-height", "16px") }
        }) { Text(hover.ifEmpty { tr("admin_as_hover_hint") }) }
    }
}

@Composable
private fun PerOrderCard(m: PeriodMoney, orders: List<AdminOrder>, losses: AnalyticsLosses) {
    val delivered = orders.count { it.status == "Delivered" && !it.isEpp }
    val atLoss = orders.count { it.netProfit < 0 }
    fun ratio(part: Int) = if (orders.isEmpty()) "—" else "${fmtDec1(part.toDouble() / orders.size * 100.0)}%"
    fun avg(v: Double, n: Int) = if (n > 0) fmtUsd2(v / n) else "—"
    val priced = "${m.pricedOrders} ${tr("admin_as_priced_orders")}"
    val rows = listOf(
        Triple(tr("admin_as_avg_earned"), "${m.orders} ${tr("admin_orders_word")}", avg(m.earned, m.orders)),
        Triple(tr("admin_analytics_avg_ship"), priced, avg(m.shipping, m.pricedOrders)),
        Triple(tr("admin_analytics_avg_net"), priced, avg(m.pricedNet, m.pricedOrders)),
        Triple(tr("admin_analytics_delivery_rate"), "$delivered / ${orders.size} ${tr("admin_delivered_word")}", ratio(delivered)),
        Triple(tr("admin_analytics_unprofitable"), "$atLoss ${tr("admin_orders_word")}", ratio(atLoss)),
    )
    AnalyticsCard(flex = "1 1 300px") {
        Div({ style { property("display", "flex"); property("flex-direction", "column"); property("height", "100%") } }) {
            AnalyticsCardTitle(tr("admin_as_per_order_title"), null)
            Div({ style { property("margin", "8px 0 12px") } }) {
                rows.forEach { (label, sub, value) ->
                    Div({
                        style {
                            property("display", "flex"); property("justify-content", "space-between"); property("align-items", "baseline")
                            property("gap", "12px"); property("padding", "10px 0"); property("border-top", "1px solid ${P.border}")
                        }
                    }) {
                        Div({ style { property("min-width", "0") } }) {
                            Div({ style { property("font-size", "13px"); property("color", P.text) } }) { Text(label) }
                            Div({ style { property("font-size", "11.5px"); property("color", P.sub) } }) { Text(sub) }
                        }
                        Div({
                            style {
                                property("font-size", "17px"); property("font-weight", "700"); property("white-space", "nowrap")
                                property("color", P.text); property("font-variant-numeric", "tabular-nums")
                            }
                        }) { Text(value) }
                    }
                }
            }
            Div({
                style {
                    property("margin-top", "auto"); property("background", P.riskBg); property("border-radius", "8px"); property("padding", "10px 12px")
                    property("display", "flex"); property("justify-content", "space-between"); property("gap", "12px")
                    property("font-size", "12.5px"); property("color", P.text)
                }
            }) {
                Span {
                    Text("${tr("admin_as_loss")}: ${losses.refunds} ${tr("admin_as_loss_refunds")}, ${losses.replacements} ${tr("admin_as_loss_replacements")}")
                }
                Span({ style { property("font-weight", "700"); property("color", P.risk); property("white-space", "nowrap"); property("font-variant-numeric", "tabular-nums") } }) {
                    Text("−${fmtUsd0(losses.total)}")
                }
            }
        }
    }
}

private enum class SkuSort { Sku, Orders, Earned, ShipPer, Net, NetPer }

private class SkuMoneyRow(val sku: String, group: List<AdminOrder>) {
    val orders = group.size
    val net = group.sumOf { it.netProfit }
    val shipping = group.sumOf { it.shippingCost }
    val earned = net + shipping + group.sumOf { it.tariffCost } + group.sumOf { it.productCost }
    private val priced = group.count { !isUnpriced(it) }
    val shipPer: Double? = if (priced > 0) shipping / priced else null
    val netPer = net / group.size
}

private const val SKU_GRID = "minmax(170px,1.6fr) 66px 78px 82px 78px 72px 130px"
private const val SKU_ROWS_COLLAPSED = 10

@Composable
private fun ProductsCard(orders: List<AdminOrder>, m: PeriodMoney) {
    var sort by remember { mutableStateOf(SkuSort.Net) }
    var showAll by remember { mutableStateOf(false) }
    val rows = orders.groupBy { it.sku.ifEmpty { "Other" } }.map { (sku, group) -> SkuMoneyRow(sku, group) }
    val sorted = when (sort) {
        SkuSort.Sku -> rows.sortedBy { it.sku }
        SkuSort.Orders -> rows.sortedByDescending { it.orders }
        SkuSort.Earned -> rows.sortedByDescending { it.earned }
        SkuSort.ShipPer -> rows.sortedByDescending { it.shipPer ?: 0.0 }
        SkuSort.Net -> rows.sortedByDescending { it.net }
        SkuSort.NetPer -> rows.sortedByDescending { it.netPer }
    }
    val visible = if (showAll) sorted else sorted.take(SKU_ROWS_COLLAPSED)
    val totalNet = rows.sumOf { it.net }
    val maxNet = rows.maxOfOrNull { it.net }?.coerceAtLeast(0.01) ?: 0.01
    val tags = mutableMapOf<String, MutableList<String>>()
    if (rows.size > 1) {
        fun tag(row: SkuMoneyRow?, label: String) { if (row != null) tags.getOrPut(row.sku) { mutableListOf() }.add(label) }
        tag(rows.maxByOrNull { it.earned }, tr("admin_as_tag_top_earned"))
        tag(rows.maxByOrNull { it.orders }, tr("admin_as_tag_most_orders"))
        tag(rows.maxByOrNull { it.net }, tr("admin_as_tag_top_profit"))
        tag(rows.maxByOrNull { it.shipping }, tr("admin_as_tag_top_shipping"))
    }
    val archived = m.orders - orders.size

    AnalyticsCard(flex = "3 1 640px") {
        AnalyticsCardTitle(tr("admin_as_products"), tr("admin_as_products_hint"))
        Div({ style { property("overflow-x", "auto"); property("margin-top", "12px") } }) {
            Div({
                attr("role", "table")
                style { property("min-width", "680px"); property("font-size", "13px"); property("color", P.text); property("font-variant-numeric", "tabular-nums") }
            }) {
                Div({
                    attr("role", "row")
                    style {
                        property("display", "grid"); property("grid-template-columns", SKU_GRID); property("align-items", "center")
                        property("border-bottom", "1px solid ${P.strong}")
                    }
                }) {
                    listOf(
                        Triple(SkuSort.Sku, tr("admin_skuperf_col_sku"), "left"),
                        Triple(SkuSort.Orders, tr("admin_as_col_orders"), "right"),
                        Triple(SkuSort.Earned, tr("admin_as_col_earned"), "right"),
                        Triple(SkuSort.ShipPer, tr("admin_as_col_ship_per"), "right"),
                        Triple(SkuSort.Net, tr("admin_as_col_net"), "right"),
                        Triple(SkuSort.NetPer, tr("admin_as_col_net_per"), "right"),
                    ).forEach { (key, label, align) ->
                        Div({ attr("role", "columnheader") }) {
                            Button({
                                attr("type", "button")
                                style {
                                    property("width", "100%"); property("min-height", "44px"); property("background", "none"); property("border", "0")
                                    property("padding", "0 8px"); property("cursor", "pointer"); property("font-family", "inherit"); property("font-size", "12px")
                                    property("font-weight", "600"); property("text-align", align); property("color", if (sort == key) P.text else P.sub)
                                }
                                onClick { sort = key }
                            }) { Text(if (sort == key) "$label ${if (key == SkuSort.Sku) "↑" else "↓"}" else label) }
                        }
                    }
                    Div({
                        attr("role", "columnheader")
                        style { property("padding", "0 8px"); property("font-size", "12px"); property("font-weight", "600"); property("color", P.sub) }
                    }) { Text(tr("admin_as_col_share")) }
                }
                visible.forEach { r -> SkuTableRow(r, tags[r.sku].orEmpty(), totalNet, maxNet) }
            }
        }
        if (rows.size > SKU_ROWS_COLLAPSED) {
            Div({ style { property("margin-top", "10px") } }) {
                OrdersButton(if (showAll) tr("admin_skuperf_show_less") else "${tr("admin_skuperf_show_all")} (${rows.size})", OrdersButtonKind.Ghost, minHeight = "44px") { showAll = !showAll }
            }
        }
        if (archived > 0) {
            Div({ style { property("margin-top", "10px"); property("font-size", "12px"); property("color", P.sub) } }) {
                Text("$archived ${tr("admin_as_archived_suffix")}")
            }
        }
    }
}

@Composable
private fun SkuTableRow(r: SkuMoneyRow, tags: List<String>, totalNet: Double, maxNet: Double) {
    @Composable
    fun numberCell(value: String, strong: Boolean = false, color: String = P.text) {
        Div({
            attr("role", "cell")
            style {
                property("padding", "0 8px"); property("text-align", "right"); property("color", color)
                if (strong) property("font-weight", "600")
            }
        }) { Text(value) }
    }
    Div({
        attr("role", "row")
        style {
            property("display", "grid"); property("grid-template-columns", SKU_GRID); property("align-items", "center")
            property("min-height", "40px"); property("border-bottom", "1px solid ${P.border}")
        }
    }) {
        Div({
            attr("role", "cell")
            style { property("display", "flex"); property("flex-wrap", "wrap"); property("align-items", "center"); property("gap", "4px 8px"); property("padding", "6px 8px") }
        }) {
            Span({ style { property("font-weight", "700") } }) { Text(if (r.sku == "Other") tr("admin_dist_other") else r.sku) }
            tags.forEach { t ->
                Span({
                    style {
                        property("font-size", "10.5px"); property("font-weight", "600"); property("color", P.accent)
                        property("border", "1px solid ${P.strong}"); property("border-radius", "4px"); property("padding", "0 5px"); property("white-space", "nowrap")
                    }
                }) { Text(t) }
            }
        }
        numberCell(r.orders.toString())
        numberCell(fmtUsd0(r.earned))
        numberCell(r.shipPer?.let { fmtUsd2(it) } ?: "—")
        numberCell(fmtUsd0(r.net), strong = true, color = if (r.net < 0) P.risk else P.text)
        numberCell(fmtUsd2(r.netPer), color = if (r.netPer < 0) P.risk else P.text)
        Div({
            attr("role", "cell")
            style { property("display", "flex"); property("align-items", "center"); property("gap", "8px"); property("padding", "0 8px") }
        }) {
            Div({ style { property("flex", "1"); property("height", "8px"); property("background", P.track); property("border-radius", "4px"); property("overflow", "hidden") } }) {
                Div({
                    style {
                        property("height", "100%"); property("width", "${(r.net / maxNet * 100.0).coerceIn(0.0, 100.0)}%")
                        property("background", P.cNet); property("border-radius", "4px")
                    }
                }) {}
            }
            Span({ style { property("width", "30px"); property("text-align", "right"); property("font-size", "11.5px"); property("color", P.sub) } }) {
                Text(if (totalNet > 0) "${round(r.net / totalNet * 100.0).toInt()}%" else "—")
            }
        }
    }
}

@Composable
private fun CountriesCard(m: PeriodMoney) {
    val total = m.countries.values.sum().coerceAtLeast(1)
    val rows = COUNTRY_ORDER.map { it to (m.countries[it] ?: 0) }.filter { it.second > 0 }.sortedByDescending { it.second }
    AnalyticsCard(flex = "1 1 260px") {
        AnalyticsCardTitle(tr("admin_as_countries"), tr("admin_as_countries_hint"))
        Div({ style { property("display", "flex"); property("flex-direction", "column"); property("gap", "14px"); property("margin-top", "16px") } }) {
            rows.forEach { (country, n) ->
                val pct = n.toDouble() / total * 100.0
                Div {
                    Div({
                        style {
                            property("display", "flex"); property("justify-content", "space-between"); property("font-size", "13px")
                            property("margin-bottom", "5px"); property("color", P.text); property("font-variant-numeric", "tabular-nums")
                        }
                    }) {
                        Span { Text(analyticsCountryLabel(country)) }
                        Span {
                            Span({ style { property("font-weight", "700") } }) { Text(n.toString()) }
                            Span({ style { property("color", P.sub) } }) { Text(" · ${round(pct).toInt()}%") }
                        }
                    }
                    Div({ style { property("height", "8px"); property("background", P.track); property("border-radius", "4px"); property("overflow", "hidden") } }) {
                        Div({ style { property("height", "100%"); property("width", "$pct%"); property("background", P.cNet); property("border-radius", "4px") } }) {}
                    }
                }
            }
        }
    }
}
