package com.orderpanel.pages.admin

import androidx.compose.runtime.*
import com.orderpanel.strings.tr
import kotlinx.browser.window
import org.jetbrains.compose.web.attributes.InputType
import org.jetbrains.compose.web.attributes.value
import org.jetbrains.compose.web.dom.*
import kotlin.math.abs

// The Orders tab's ledger (port of AhrarWood's AdminOrdersLedger.kt): one month's books. A single P&L line
// (gross − costs = net), then the orders grouped by day in five columns; everything else about an order
// lives in the drawer beside the table (AdminOrderDrawer.kt). Workshop print slips come with the label
// tools.

/** Survives a sidebar tab switch, so the ledger comes back the way it was left. */
@Stable
internal class OrdersLedgerState {
    var stageFilter by mutableStateOf<OrderStage?>(null)
    var sortOrder by mutableStateOf("date_desc")
    var searchQuery by mutableStateOf("")
    var dateFrom by mutableStateOf("")
    var dateTo by mutableStateOf("")
    var selectedId by mutableStateOf<String?>(null)
    var drawerClosed by mutableStateOf(false)
    var tableOpen by mutableStateOf(true)
    var editing by mutableStateOf<AdminOrder?>(null)
    val printSelected = mutableStateOf<Set<String>>(emptySet())
    var printQuickFilter by mutableStateOf("")
}

internal class OrdersLedgerTotals(
    val gross: Double, val product: Double, val shipping: Double, val tariff: Double, val ads: Double, val net: Double,
    val grossTrend: Double?, val netTrend: Double?, val orderCount: Int, val itemCount: Int, val ordersPerDay: Double,
)

/** Month totals; trends compare with the previous calendar month (null without one or for "all"). */
internal fun ledgerTotals(allOrders: List<AdminOrder>, month: String, monthOrders: List<AdminOrder>, adSpend: Map<String, Double>): OrdersLedgerTotals {
    fun net(list: List<AdminOrder>, m: String) = list.sumOf { it.netProfit } - (adSpend[m] ?: 0.0)
    val ads = if (month == "all") adSpend.values.sum() else adSpend[month] ?: 0.0
    val gross = monthOrders.sumOf { it.profit }
    val netNow = monthOrders.sumOf { it.netProfit } - ads
    var grossTrend: Double? = null
    var netTrend: Double? = null
    if (month != "all" && month.length == 7) {
        val y = month.take(4).toInt(); val m = month.drop(5).toInt()
        val prev = if (m == 1) "${y - 1}-12" else "$y-${(m - 1).toString().padStart(2, '0')}"
        val prevOrders = allOrders.filter { orderMonthKey(it.orderDate) == prev }
        val prevGross = prevOrders.sumOf { it.profit }
        val prevNet = net(prevOrders, prev)
        if (prevGross != 0.0) grossTrend = (gross - prevGross) / abs(prevGross) * 100
        if (prevNet != 0.0) netTrend = (netNow - prevNet) / abs(prevNet) * 100
    }
    val days = monthOrders.map { isoDayOf(it.orderDate) }.filter { it.isNotEmpty() }
    val span = if (month != "all" && month == todayKey().take(7)) todayKey().drop(8).toInt()
    else if (month != "all" && month.length == 7) daysInMonth(month) else days.distinct().size.coerceAtLeast(1)
    return OrdersLedgerTotals(
        gross = gross, product = monthOrders.sumOf { it.productCost }, shipping = monthOrders.sumOf { it.shippingCost },
        tariff = monthOrders.sumOf { it.tariffCost }, ads = ads, net = netNow, grossTrend = grossTrend, netTrend = netTrend,
        orderCount = monthOrders.size, itemCount = monthOrders.sumOf { it.orderQuantity },
        ordersPerDay = monthOrders.size.toDouble() / span.coerceAtLeast(1),
    )
}

private fun daysInMonth(month: String): Int {
    val y = month.take(4).toInt(); val m = month.drop(5).toInt()
    return kotlin.js.Date(y, m, 0).getDate()
}

@Composable
internal fun OrdersLedgerSection(
    isMobile: Boolean,
    isLoading: Boolean,
    state: OrdersLedgerState,
    orders: MutableState<List<AdminOrder>>,
    monthOrders: List<AdminOrder>,
    months: List<String>,
    filterMonth: String,
    onMonthChange: (String) -> Unit,
    totals: OrdersLedgerTotals,
    usdPerEur: Double,
    onEditAds: (() -> Unit)?,
    onDelete: (AdminOrder) -> Unit,
    onOpenLabel: ((AdminOrder) -> Unit)?,
    logoUrl: String = "",
) {
    val inRange = monthOrders.filter { o ->
        val d = isoDayOf(o.orderDate)
        (state.dateFrom.isEmpty() || d >= state.dateFrom) && (state.dateTo.isEmpty() || d <= state.dateTo)
    }
    val query = state.searchQuery.trim()
    val displayOrders = inRange
        .filter { o ->
            (state.stageFilter == null || orderStage(o) == state.stageFilter) &&
                (query.isEmpty() || o.receiverName.contains(query, ignoreCase = true) ||
                    o.trackingNumber.contains(query, ignoreCase = true) || o.sku.contains(query, ignoreCase = true))
        }
        .let { list ->
            when (state.sortOrder) {
                "date_asc" -> list.sortedBy { orderDateSortKey(it.orderDate) }
                "revenue" -> list.sortedByDescending { it.netProfit }
                else -> list.sortedByDescending { orderDateSortKey(it.orderDate) }
            }
        }
    // Print tools show while the bench stages are filtered; slips cover everything still on the bench.
    val canPrint = state.stageFilter == OrderStage.NeedsLabel || state.stageFilter == OrderStage.Packed
    val printCandidates = inRange.filter { it.status == "Processing" }
    val selected = state.selectedId?.let { id -> orders.value.firstOrNull { it.id == id } }
        ?: if (!state.drawerClosed && !isMobile) displayOrders.firstOrNull() else null

    Div({
        attr("id", ORDERS_LEDGER_ANCHOR)
        style { property("display", "flex"); property("flex-direction", "column"); property("gap", "12px"); property("color", P.text); property("font-family", ORDERS_FONT) }
    }) {
        Div({ style { property("display", "flex"); property("flex-wrap", "wrap"); property("align-items", "center"); property("gap", "10px 12px") } }) {
            H2({ style { property("margin", "0"); property("font-weight", "600"); property("font-size", "23px") } }) { Text(tr("admin_ol_title")) }
            MonthStepper(months, filterMonth, onMonthChange)
            Span({ style { property("font-size", "12.5px"); property("color", P.sub); property("white-space", "nowrap") } }) {
                Text(if (isLoading) tr("admin_orders_loading") else "${totals.orderCount} ${tr("admin_orders_word")} · ${totals.itemCount} ${tr("admin_items_word")}")
            }
            Span({ style { property("flex", "1") } }) {}
            Button({
                attr("aria-expanded", state.tableOpen.toString()); attr("aria-label", tr("admin_ol_toggle_table")); attr("title", tr("admin_ol_toggle_table"))
                style {
                    property("width", "34px"); property("height", "34px"); property("border", "1px solid ${P.border}"); property("border-radius", "7px")
                    property("background", "transparent"); property("color", P.sub); property("font-size", "11px"); property("cursor", "pointer")
                }
                onClick { state.tableOpen = !state.tableOpen }
            }) {
                Span({ style { property("display", "inline-block"); property("transition", "transform 0.2s"); property("transform", if (state.tableOpen) "rotate(180deg)" else "rotate(0deg)") } }) { Text("▼") }
            }
        }

        PnlStrip(totals, onEditAds)
        LedgerNotes(monthOrders, totals)

        if (isLoading) {
            Div({ style { property("padding", "56px 24px"); property("text-align", "center") } }) {
                Div({
                    style {
                        property("width", "40px"); property("height", "40px"); property("border", "3px solid ${P.border}")
                        property("border-top-color", P.accent); property("border-radius", "50%")
                        property("animation", "adminSpin 0.75s linear infinite"); property("margin", "0 auto 16px")
                    }
                }) {}
                Div({ style { property("font-size", "14px"); property("color", P.sub) } }) { Text(tr("admin_orders_loading")) }
            }
        } else if (monthOrders.isEmpty()) {
            Div({ style { property("padding", "56px 24px"); property("text-align", "center"); property("background", P.surface); property("border", "1px solid ${P.border}"); property("border-radius", "10px") } }) {
                Div({ style { property("font-size", "15px"); property("font-weight", "600"); property("margin-bottom", "4px") } }) { Text(tr("admin_orders_empty_title")) }
                Div({ style { property("font-size", "13px"); property("color", P.sub) } }) { Text("${tr("admin_empty_orders_cta")} ${monthTitle(filterMonth)}.") }
            }
        } else if (state.tableOpen) {
            LedgerFilters(state, inRange, displayOrders.size)
            if (canPrint) PrintTools(state, printCandidates, orders.value, logoUrl)
            Div({ style { property("display", "flex"); property("gap", "16px"); property("align-items", "flex-start") } }) {
                Div({
                    style {
                        property("flex", "1 1 0"); property("min-width", "0"); property("background", P.surface)
                        property("border", "1px solid ${P.border}"); property("border-radius", "10px"); property("overflow", "hidden")
                    }
                }) {
                    Div({ style { property("overflow-x", "auto") } }) {
                        if (isMobile) LedgerCards(displayOrders, state, selected?.id) else LedgerTable(displayOrders, state, selected?.id, canPrint)
                    }
                    LedgerLegend()
                }
                if (selected != null && !isMobile) {
                    Div({
                        style {
                            property("flex", "0 0 320px"); property("min-width", "0"); property("position", "sticky"); property("top", "12px")
                            property("max-height", "calc(100vh - 82px)"); property("overflow-y", "auto")
                        }
                    }) {
                        OrderDrawer(selected, orders, usdPerEur, onClose = { state.selectedId = null; state.drawerClosed = true },
                            onEdit = { state.editing = it }, onDelete = onDelete, onOpenLabel = onOpenLabel)
                    }
                }
            }
            if (selected != null && isMobile) {
                Div({
                    style {
                        property("position", "fixed"); property("inset", "0"); property("z-index", "1000"); property("overflow-y", "auto")
                        property("background", "rgba(0,0,0,0.55)"); property("padding", "16px"); property("box-sizing", "border-box")
                    }
                    onClick { state.selectedId = null; state.drawerClosed = true }
                }) {
                    Div({ onClick { it.stopPropagation() } }) {
                        OrderDrawer(selected, orders, usdPerEur, onClose = { state.selectedId = null; state.drawerClosed = true },
                            onEdit = { state.editing = it }, onDelete = onDelete, onOpenLabel = onOpenLabel)
                    }
                }
            }
        }
    }

    state.editing?.let { o ->
        OrderEditDialog(o, onSaved = { updated ->
            orders.value = orders.value.map { if (it.id == updated.id) updated else it }
            state.editing = null
        }, onClose = { state.editing = null })
    }
}

/** Anchor the Today section scrolls to when a task row opens an order in the drawer. */
internal const val ORDERS_LEDGER_ANCHOR = "orders-ledger"

/** Open [orderId] in the ledger drawer and scroll to it (used by the Today section). */
internal fun openInLedger(state: OrdersLedgerState, orderId: String) {
    state.stageFilter = null; state.searchQuery = ""; state.selectedId = orderId; state.drawerClosed = false; state.tableOpen = true
    window.setTimeout({ kotlinx.browser.document.getElementById(ORDERS_LEDGER_ANCHOR)?.asDynamic()?.scrollIntoView(js("({behavior:'smooth'})")) }, 50)
}

@Composable
internal fun MonthStepper(months: List<String>, filterMonth: String, onMonthChange: (String) -> Unit) {
    // The month in view is always offered, even before it has any orders (a new month, an empty account).
    val list = listOf("all") + (months + filterMonth).filter { it != "all" }.distinct().sortedDescending()
    val index = list.indexOf(filterMonth)
    val older = list.getOrNull(index + 1)?.takeIf { it != "all" && index >= 1 }
    val newer = if (index > 1) list[index - 1] else null

    @Composable
    fun Arrow(glyph: String, label: String, target: String?) {
        Button({
            attr("aria-label", label); attr("title", label)
            if (target == null) attr("disabled", "")
            style {
                property("width", "34px"); property("height", "36px"); property("border", "0"); property("background", "transparent")
                property("color", if (target == null) P.strong else P.text); property("font-size", "16px")
                property("cursor", if (target == null) "default" else "pointer")
            }
            onClick { target?.let(onMonthChange) }
        }) { Text(glyph) }
    }

    Div({ style { property("display", "flex"); property("align-items", "center"); property("max-width", "100%"); property("border", "1px solid ${P.border}"); property("border-radius", "8px"); property("background", P.surface) } }) {
        Arrow("‹", tr("admin_ol_prev_month"), older)
        key(filterMonth) {
            Select({
                attr("aria-label", tr("admin_ol_pick_month"))
                onInput { e -> onMonthChange(e.target.asDynamic().value as String) }
                style {
                    property("border", "0"); property("background", "transparent"); property("color", P.text); property("font-family", "inherit")
                    property("font-size", "13px"); property("font-weight", "600"); property("cursor", "pointer"); property("min-width", "0")
                }
            }) {
                list.forEach { m ->
                    Option(m, { value(m); if (m == filterMonth) attr("selected", "selected"); style { property("background", P.surface) } }) { Text(monthTitle(m)) }
                }
            }
        }
        Arrow("›", tr("admin_ol_next_month"), newer)
    }
}

// The month's P&L read as one equation, left to right. The ads cell is the one editable input.
@Composable
private fun PnlStrip(t: OrdersLedgerTotals, onEditAds: (() -> Unit)?) {
    @Composable
    fun Cell(label: String, value: String, trend: Double? = null, first: Boolean = false, onClick: (() -> Unit)? = null) {
        Div({
            if (onClick != null) { attr("title", tr("admin_ol_edit_ads")); attr("role", "button") }
            style {
                property("flex", "1 1 124px"); property("padding", "11px 16px"); property("display", "flex"); property("flex-direction", "column")
                property("justify-content", "flex-end"); property("gap", "2px")
                if (!first) property("border-left", "1px solid ${P.border}")
                if (onClick != null) property("cursor", "pointer")
            }
            if (onClick != null) onClick { onClick() }
        }) {
            Span({ style { property("font-size", "12px"); property("color", P.sub) } }) { Text(label + if (onClick != null) " ✎" else "") }
            Span({ style { property("font-size", "18px"); property("font-weight", "600"); property("font-variant-numeric", "tabular-nums") } }) { Text(value) }
            if (trend != null) TrendLine(trend)
        }
    }
    Div({ style { property("display", "flex"); property("flex-wrap", "wrap"); property("background", P.surface); property("border", "1px solid ${P.border}"); property("border-radius", "10px"); property("overflow", "hidden") } }) {
        Cell(tr("admin_card_gross_profit"), "\$${t.gross.money()}", t.grossTrend, first = true)
        Cell("− ${tr("admin_ol_pnl_product")}", "\$${t.product.money()}")
        Cell("− ${tr("admin_ol_pnl_shipping")}", "\$${t.shipping.money()}")
        Cell("− ${tr("admin_ol_pnl_tariff")}", "\$${t.tariff.money()}")
        Cell("− ${tr("admin_ol_pnl_ads")}", "\$${t.ads.money()}", onClick = onEditAds)
        Div({
            style {
                property("flex", "1.4 1 170px"); property("padding", "11px 18px"); property("display", "flex"); property("flex-direction", "column")
                property("justify-content", "flex-end"); property("gap", "1px"); property("background", P.head); property("border-left", "1px solid ${P.border}")
            }
        }) {
            Span({ style { property("font-size", "12px"); property("color", P.sub) } }) { Text("= ${tr("admin_card_net_profit")}") }
            Span({ style { property("font-size", "28px"); property("font-weight", "600"); property("line-height", "1.15"); if (t.net < 0) property("color", P.risk) } }) { Text("\$${t.net.money()}") }
            t.netTrend?.let { TrendLine(it) }
        }
    }
}

@Composable
private fun TrendLine(trend: Double) {
    val up = trend >= 0.0
    Span({ attr("title", tr("admin_ol_trend_hint")); style { property("font-size", "11px"); property("font-weight", "700"); property("color", if (up) P.ok else P.risk) } }) {
        Text("${if (up) "▲" else "▼"} ${abs(trend).money()}%")
    }
}

@Composable
private fun LedgerNotes(monthOrders: List<AdminOrder>, t: OrdersLedgerTotals) {
    val unpriced = monthOrders.count { isUnpriced(it) && !it.isRefunded && !it.isEpp }
    Div({ style { property("display", "flex"); property("flex-wrap", "wrap"); property("gap", "4px 20px"); property("font-size", "12.5px"); property("color", P.sub); property("padding", "0 2px"); property("margin-top", "-4px") } }) {
        if (unpriced > 0) {
            Span({ style { property("display", "flex"); property("align-items", "center"); property("gap", "8px") } }) {
                Span({ style { property("width", "18px"); property("height", "10px"); property("border-radius", "2px"); property("background", P.hatch) } }) {}
                Text("$unpriced ${tr("admin_ol_unpriced_suffix")}")
            }
        }
        Span { Text("${t.ordersPerDay.money()} ${tr("admin_avg_orders_per_day")}") }
    }
}

@Composable
private fun LedgerFilters(state: OrdersLedgerState, inRange: List<AdminOrder>, shown: Int) {
    Div({ style { property("display", "flex"); property("flex-wrap", "wrap"); property("align-items", "center"); property("gap", "8px 12px") } }) {
        Div({
            style {
                property("flex", "1 1 200px"); property("max-width", "280px"); property("display", "flex"); property("align-items", "center"); property("gap", "8px")
                property("padding", "0 12px"); property("height", "40px"); property("box-sizing", "border-box"); property("background", P.surface)
                property("border", "1px solid ${P.border}"); property("border-radius", "8px")
            }
        }) {
            Input(InputType.Text) {
                value(state.searchQuery)
                onInput { state.searchQuery = it.value }
                attr("placeholder", tr("admin_ol_search_placeholder")); attr("aria-label", tr("admin_ol_search_placeholder"))
                style {
                    property("flex", "1"); property("min-width", "0"); property("border", "0"); property("outline", "none"); property("background", "transparent")
                    property("font-family", "inherit"); property("font-size", "13px"); property("color", P.text)
                }
            }
            if (state.searchQuery.isNotEmpty()) {
                Button({
                    attr("aria-label", tr("admin_ol_clear_search"))
                    style { property("border", "0"); property("background", "transparent"); property("color", P.sub); property("font-size", "15px"); property("cursor", "pointer"); property("padding", "0") }
                    onClick { state.searchQuery = "" }
                }) { Text("×") }
            }
        }
        Div({ style { property("display", "flex"); property("flex-wrap", "wrap"); property("gap", "2px"); property("padding", "3px"); property("background", P.input); property("border-radius", "9px") } }) {
            val pills = listOf<Pair<OrderStage?, String>>(null to tr("admin_ol_filter_all")) +
                OrderStage.entries.map { it to stageLabel(it) }
            pills.forEach { (stage, label) ->
                val on = state.stageFilter == stage
                val count = if (stage == null) inRange.size else inRange.count { orderStage(it) == stage }
                Button({
                    attr("aria-pressed", on.toString())
                    style {
                        property("border", "0"); property("border-radius", "7px"); property("min-height", "34px"); property("padding", "0 10px")
                        property("font-family", "inherit"); property("font-size", "12.5px"); property("font-weight", "600"); property("cursor", "pointer")
                        property("display", "flex"); property("align-items", "center"); property("gap", "6px")
                        property("background", if (on) P.accent else "transparent"); property("color", if (on) P.ink else P.sub)
                    }
                    onClick { state.stageFilter = stage }
                }) {
                    Text(label)
                    Span({ style { property("font-size", "11.5px"); property("opacity", "0.75") } }) { Text(count.toString()) }
                }
            }
        }
        Span({ style { property("flex", "1") } }) {}
        Span({ style { property("font-size", "12px"); property("color", P.sub); property("white-space", "nowrap") } }) {
            Text("$shown ${tr("admin_of_word")} ${inRange.size} ${tr("admin_records_word")}")
        }
    }
    Div({ style { property("display", "flex"); property("flex-wrap", "wrap"); property("align-items", "center"); property("gap", "8px 12px"); property("font-size", "12px"); property("color", P.sub) } }) {
        val fieldStyle: org.jetbrains.compose.web.css.StyleScope.() -> Unit = {
            property("border", "1px solid ${P.border}"); property("border-radius", "7px"); property("background", P.surface); property("color", P.text)
            property("font-size", "12px"); property("font-weight", "600"); property("padding", "5px 8px"); property("font-family", "inherit"); property("cursor", "pointer")
            property("color-scheme", "dark")
        }
        Label(attrs = { style { property("display", "flex"); property("align-items", "center"); property("gap", "6px") } }) {
            Text(tr("admin_sort_by"))
            Select({ onInput { e -> state.sortOrder = e.target.asDynamic().value as String }; style(fieldStyle) }) {
                listOf("date_desc" to tr("admin_sort_date_desc"), "date_asc" to tr("admin_sort_date_asc"), "revenue" to tr("admin_sort_net_profit_desc"))
                    .forEach { (v, label) -> Option(v, { value(v); if (v == state.sortOrder) attr("selected", "selected") }) { Text(label) } }
            }
        }
        Label(attrs = { style { property("display", "flex"); property("align-items", "center"); property("gap", "6px"); property("flex-wrap", "wrap") } }) {
            Text(tr("admin_date_range"))
            Input(InputType.Date) { value(state.dateFrom); onInput { state.dateFrom = it.value }; style(fieldStyle) }
            Span { Text("→") }
            Input(InputType.Date) { value(state.dateTo); onInput { state.dateTo = it.value }; style(fieldStyle) }
        }
        if (state.dateFrom.isNotEmpty() || state.dateTo.isNotEmpty()) {
            OrdersButton(tr("admin_reset"), kind = OrdersButtonKind.Ghost, minHeight = "30px") { state.dateFrom = ""; state.dateTo = "" }
        }
    }
}

@Composable
private fun LedgerTable(displayOrders: List<AdminOrder>, state: OrdersLedgerState, selectedId: String?, showCheck: Boolean) {
    val maxProfit = displayOrders.maxOfOrNull { it.profit }?.takeIf { it > 0.0 } ?: 1.0
    val flat = state.sortOrder == "revenue"
    val cols = if (showCheck) "6" else "5"
    Table({ style { property("width", "100%"); property("min-width", "640px"); property("border-collapse", "collapse"); property("table-layout", "fixed"); property("font-size", "13px"); property("font-variant-numeric", "tabular-nums") } }) {
        Thead {
            Tr({ style { property("border-bottom", "1px solid ${P.border}") } }) {
                if (showCheck) Th({ style { property("padding", "9px 0 9px 14px"); property("width", "32px") } }) {
                    PrintCheckbox(displayOrders.map { it.id }.toSet(), state.printSelected, tr("admin_print_select_all"))
                }
                listOf(tr("admin_col_receiver") to "25%", tr("admin_ol_col_product") to "20%", tr("admin_ol_col_process") to "27%",
                    tr("admin_ol_col_breakdown") to "18%", tr("admin_dist_slice_net") to "10%").forEachIndexed { i, (label, width) ->
                    Th({
                        style {
                            property("padding", if (i == 0) "9px 10px 9px 16px" else "9px 10px"); property("width", width)
                            property("text-align", if (i == 4) "right" else "left"); property("font-size", "11.5px"); property("font-weight", "600"); property("color", P.sub)
                        }
                    }) { Text(label) }
                }
            }
        }
        Tbody {
            if (displayOrders.isEmpty()) {
                Tr { Td({ attr("colspan", cols); style { property("padding", "48px 24px"); property("text-align", "center"); property("color", P.sub) } }) { Text(tr("admin_no_orders_match_filters")) } }
            }
            val row: @Composable (AdminOrder) -> Unit = { o ->
                LedgerRow(o, o.id == selectedId, maxProfit, showDate = flat, check = if (showCheck) state.printSelected else null) { state.selectedId = o.id; state.drawerClosed = false }
            }
            if (flat) displayOrders.forEach { o -> key(o.id) { row(o) } }
            else displayOrders.groupBy { isoDayOf(it.orderDate) }.forEach { (day, dayOrders) ->
                Tr {
                    Td({ attr("colspan", cols); style { property("padding", "7px 16px"); property("background", P.head); property("font-size", "12px"); property("border-bottom", "1px solid ${P.border}") } }) {
                        Div({ style { property("display", "flex"); property("flex-wrap", "wrap"); property("justify-content", "space-between"); property("gap", "2px 12px") } }) {
                            Span({ style { property("font-weight", "600"); property("display", "flex"); property("align-items", "center"); property("gap", "10px") } }) {
                                if (showCheck) PrintCheckbox(dayOrders.map { it.id }.toSet(), state.printSelected, "${tr("admin_print_select_day")}: ${dayTitle(day)}")
                                Text(dayTitle(day))
                            }
                            Span({ style { property("color", P.sub) } }) { Text("${dayOrders.size} ${tr("admin_orders_word")} · \$${dayOrders.sumOf { it.profit }.money()} ${tr("admin_ol_earned_word")}") }
                        }
                    }
                }
                dayOrders.forEach { o -> key(o.id) { row(o) } }
            }
        }
    }
}

/** Phone layout of [LedgerTable]: the same orders and day grouping, one card each. */
@Composable
private fun LedgerCards(displayOrders: List<AdminOrder>, state: OrdersLedgerState, selectedId: String?) {
    val maxProfit = displayOrders.maxOfOrNull { it.profit }?.takeIf { it > 0.0 } ?: 1.0
    if (displayOrders.isEmpty()) {
        Div({ style { property("padding", "40px 20px"); property("text-align", "center"); property("color", P.sub); property("font-size", "13px") } }) { Text(tr("admin_no_orders_match_filters")) }
    }
    displayOrders.groupBy { isoDayOf(it.orderDate) }.forEach { (day, dayOrders) ->
        Div({ style { property("display", "flex"); property("justify-content", "space-between"); property("gap", "2px 12px"); property("flex-wrap", "wrap"); property("padding", "8px 16px"); property("background", P.head); property("font-size", "12px"); property("border-bottom", "1px solid ${P.border}") } }) {
            Span({ style { property("font-weight", "600") } }) { Text(dayTitle(day)) }
            Span({ style { property("color", P.sub) } }) { Text("${dayOrders.size} ${tr("admin_orders_word")}") }
        }
        dayOrders.forEach { o ->
            key(o.id) {
                val stage = orderStage(o)
                Div({
                    style { property("display", "flex"); property("flex-direction", "column"); property("gap", "6px"); property("padding", "12px 16px"); property("border-bottom", "1px solid ${P.border}"); property("cursor", "pointer"); if (o.id == selectedId) property("background", P.head) }
                    onClick { state.selectedId = o.id; state.drawerClosed = false }
                }) {
                    Div({ style { property("display", "flex"); property("justify-content", "space-between"); property("gap", "10px") } }) {
                        Span({ style { property("font-weight", "600"); property("font-size", "14px"); if (o.isRefunded) { property("text-decoration", "line-through"); property("color", P.risk) } } }) { Text(o.receiverName) }
                        Span({ style { property("font-weight", "600"); property("color", if (o.netProfit < 0) P.risk else if (isUnpriced(o)) P.sub else P.text) } }) { Text("${if (isUnpriced(o)) "~" else ""}\$${o.netProfit.money()}") }
                    }
                    Div({ style { property("font-size", "12px"); property("color", P.sub) } }) { Text("${countryFlag(o.countryCode, o.country)} ${o.countryCode.ifBlank { o.country }} · ${o.sku.ifEmpty { "—" }}") }
                    Div({ style { property("display", "flex"); property("align-items", "center"); property("gap", "8px"); property("font-size", "12.5px") } }) {
                        Steps(o, stageColor(stage))
                        Span({ style { property("font-weight", "600"); property("color", stageColor(stage)) } }) { Text(stageLabel(stage)) }
                    }
                    ProfitBar(o, maxProfit)
                }
            }
        }
    }
}

@Composable
private fun Steps(o: AdminOrder, tone: String) {
    Div({ style { property("display", "flex"); property("gap", "2px"); property("flex", "none") } }) {
        orderSteps(o).forEach { done ->
            Span({ style { property("width", "18px"); property("height", "6px"); property("border-radius", "2px"); property("background", if (done) tone else P.strong) } }) {}
        }
    }
}

@Composable
private fun LedgerRow(o: AdminOrder, selected: Boolean, maxProfit: Double, showDate: Boolean, check: MutableState<Set<String>>?, onSelect: () -> Unit) {
    val stage = orderStage(o)
    val tone = stageColor(stage)
    val ellipsis: org.jetbrains.compose.web.css.StyleScope.() -> Unit = { property("white-space", "nowrap"); property("overflow", "hidden"); property("text-overflow", "ellipsis") }
    Tr({
        attr("aria-selected", selected.toString())
        style { property("border-bottom", "1px solid ${P.border}"); property("cursor", "pointer"); if (selected) property("background", P.head) }
        onClick { onSelect() }
    }) {
        if (check != null) Td({ style { property("padding", "8px 0 8px 14px") }; onClick { it.stopPropagation() } }) {
            PrintCheckbox(setOf(o.id), check, "${tr("admin_ol_select_for_print")} ${o.receiverName}")
        }
        Td({ style { property("padding", "8px 10px 8px 16px"); property("min-width", "0") } }) {
            Div({ style { property("display", "flex"); property("flex-direction", "column"); property("gap", "2px"); property("min-width", "0") } }) {
                Button({
                    style {
                        property("border", "0"); property("background", "transparent"); property("padding", "0"); property("text-align", "left"); property("cursor", "pointer")
                        property("font-family", "inherit"); property("font-weight", "600"); property("font-size", "13.5px"); property("max-width", "100%")
                        property("color", if (o.isRefunded) P.risk else P.text); if (o.isRefunded) property("text-decoration", "line-through"); ellipsis()
                    }
                }) { Text(o.receiverName) }
                Div({ style { property("display", "flex"); property("flex-wrap", "wrap"); property("gap", "2px 6px"); property("align-items", "center"); property("font-size", "12px"); property("color", P.sub) } }) {
                    Span { Text("${countryFlag(o.countryCode, o.country)} ${o.countryCode.ifBlank { o.country }}") }
                    if (showDate) Span { Text(shortDate(o.orderDate)) }
                    if (o.isOffsideAd) OrdersBadge(tr("admin_flag_ad"), P.info, P.infoBg)
                    if (o.isRefunded) OrdersBadge(tr("admin_flag_refunded"), P.risk, P.riskBg)
                    if (o.isEpp) OrdersBadge(tr("admin_flag_epp"), P.warn, P.warnBg)
                }
            }
        }
        Td({ style { property("padding", "8px 10px") } }) {
            Div({ style { property("font-size", "13px"); property("font-weight", "600") } }) { Text(o.sku.ifEmpty { "—" } + if (o.orderQuantity > 1) " ×${o.orderQuantity}" else "") }
            val option = displayPurchaseOption(o)
            if (option.isNotEmpty()) Div({ attr("title", option); style { property("font-size", "12px"); property("color", P.sub); ellipsis() } }) { Text(option) }
        }
        Td({ style { property("padding", "8px 10px") } }) {
            Div({ style { property("display", "flex"); property("align-items", "center"); property("gap", "8px"); property("margin-bottom", "4px") } }) {
                Steps(o, tone)
                Span({ style { property("font-size", "12.5px"); property("font-weight", "600"); property("color", tone); ellipsis() } }) { Text(stageLabel(stage)) }
            }
            Div({ style { property("font-size", "11.5px"); property("color", P.sub); ellipsis() } }) { Text(processLine(o, stage)) }
        }
        Td({ style { property("padding", "8px 10px") } }) { ProfitBar(o, maxProfit) }
        Td({ style { property("padding", "8px 16px 8px 4px"); property("text-align", "right"); property("white-space", "nowrap") } }) {
            Span({ style { property("font-weight", "600"); property("font-size", "13.5px"); property("color", if (o.netProfit < 0) P.risk else if (isUnpriced(o)) P.sub else P.text) } }) {
                Text("${if (isUnpriced(o)) "~" else ""}\$${o.netProfit.money()}")
            }
        }
    }
}

private fun processLine(o: AdminOrder, stage: OrderStage): String {
    val tracking = shortTracking(o)
    val parts = when (stage) {
        OrderStage.NeedsLabel -> { val d = waitingDays(o); listOf(if (d == 0) tr("admin_ol_came_today") else "$d ${tr("admin_ot_days_waiting")}") }
        OrderStage.Packed -> listOf(tracking)
        OrderStage.Transit -> listOf(tracking, if (o.shippingDate.isNotEmpty()) "${shortDate(o.shippingDate)} ${tr("admin_ol_left_suffix")}" else "")
        OrderStage.Delivered -> {
            val transit = if (o.shippingDate.isNotEmpty() && o.deliveryDate.isNotEmpty()) daysBetweenIso(o.shippingDate, o.deliveryDate) else null
            listOf(tracking, if (transit != null && transit >= 0) "$transit ${tr("admin_ol_days_in_transit")}" else "")
        }
        OrderStage.Epp -> listOf(tracking)
    }
    return parts.filter { it.isNotBlank() }.joinToString(" · ").ifEmpty { "—" }
}

// Bar length = what the marketplace paid for this order, relative to the biggest on screen; the split shows
// where it went. While a shipment is unpriced the remainder is hatched: it isn't all net yet.
@Composable
private fun ProfitBar(o: AdminOrder, maxProfit: Double) {
    val unpriced = isUnpriced(o)
    val segments = listOf(o.netProfit to (if (unpriced) P.hatch else P.cNet), o.shippingCost to P.cShip, o.productCost to P.cProd, o.tariffCost to P.cTar)
        .filter { it.first > 0.0 }
    val tip = "${tr("admin_dist_slice_net")} \$${o.netProfit.money()} · ${tr("admin_ol_pnl_shipping")} " +
        (if (unpriced) tr("admin_od_price_pending") else "\$${o.shippingCost.money()}") +
        " · ${tr("admin_ol_pnl_product")} \$${o.productCost.money()} · ${tr("admin_ol_pnl_tariff")} \$${o.tariffCost.money()}"
    Div({ attr("title", tip) }) {
        Div({ style { property("display", "flex"); property("gap", "2px"); property("height", "10px"); property("margin-bottom", "4px"); property("width", "${(o.profit / maxProfit * 100).coerceIn(6.0, 100.0)}%") } }) {
            segments.forEach { (amount, fill) -> Span({ style { property("flex", "$amount 0 0"); property("min-width", "2px"); property("border-radius", "2px"); property("background", fill) } }) {} }
        }
        Div({ style { property("font-size", "11.5px"); property("color", P.sub) } }) { Text("\$${o.profit.money()} ${tr("admin_ol_earned_word")}") }
    }
}

@Composable
private fun LedgerLegend() {
    @Composable
    fun Item(label: String, fill: String, wide: Boolean = false) {
        Span({ style { property("display", "flex"); property("align-items", "center"); property("gap", "5px") } }) {
            Span({ style { property("width", if (wide) "14px" else "10px"); property("height", "10px"); property("border-radius", "2px"); property("background", fill) } }) {}
            Text(label)
        }
    }
    Div({ style { property("display", "flex"); property("flex-wrap", "wrap"); property("gap", "6px 14px"); property("padding", "10px 16px"); property("font-size", "11.5px"); property("color", P.sub) } }) {
        Item(tr("admin_dist_slice_net"), P.cNet)
        Item(tr("admin_ol_pnl_shipping"), P.cShip)
        Item(tr("admin_ol_pnl_product"), P.cProd)
        Item(tr("admin_ol_pnl_tariff"), P.cTar)
        Item(tr("admin_ol_legend_unpriced"), P.hatch, wide = true)
        Span({ style { property("margin-left", "auto") } }) { Text(tr("admin_ol_legend_length")) }
    }
}

/** Ticks or unticks every one of [ids]; shown ticked only while all of them are. */
@Composable
private fun PrintCheckbox(ids: Set<String>, selected: MutableState<Set<String>>, label: String) {
    Input(InputType.Checkbox) {
        attr("aria-label", label)
        checked(ids.isNotEmpty() && selected.value.containsAll(ids))
        onInput { e ->
            val on = e.target.asDynamic().checked as Boolean
            selected.value = if (on) selected.value + ids else selected.value.filter { it !in ids }.toSet()
        }
        style { property("accent-color", P.accent); property("cursor", "pointer") }
    }
}

@Composable
private fun PrintTools(state: OrdersLedgerState, candidates: List<AdminOrder>, allOrders: List<AdminOrder>, logoUrl: String) {
    Div({ style { property("display", "flex"); property("flex-wrap", "wrap"); property("align-items", "center"); property("gap", "8px 12px") } }) {
        Div({ style { property("position", "relative") } }) {
            Input(InputType.Text) {
                value(state.printQuickFilter); onInput { state.printQuickFilter = it.value }
                attr("placeholder", tr("admin_print_quick_filter_placeholder")); attr("aria-label", tr("admin_print_quick_filter_placeholder"))
                style { property("border", "1px solid ${P.border}"); property("border-radius", "7px"); property("background", P.surface); property("color", P.text); property("font-size", "12px"); property("font-weight", "600"); property("padding", "6px 10px"); property("font-family", "inherit"); property("width", "200px") }
            }
            val q = state.printQuickFilter.trim()
            if (q.isNotEmpty()) {
                val days = q.toIntOrNull()?.takeIf { it > 0 }
                @Composable
                fun Suggestion(label: String, enabled: Boolean, pick: () -> Unit) {
                    Button({
                        if (!enabled) attr("disabled", "")
                        style { property("display", "block"); property("width", "100%"); property("text-align", "left"); property("padding", "8px 12px"); property("border", "0"); property("border-top", "1px solid ${P.border}"); property("background", "transparent"); property("font-family", "inherit"); property("font-size", "12px"); property("color", if (enabled) P.text else P.sub); property("cursor", if (enabled) "pointer" else "default") }
                        onClick { if (enabled) { pick(); state.printQuickFilter = "" } }
                    }) { Text(label) }
                }
                Div({ style { property("position", "absolute"); property("top", "calc(100% + 4px)"); property("left", "0"); property("z-index", "50"); property("min-width", "260px"); property("background", P.surface); property("border", "1px solid ${P.border}"); property("border-radius", "8px"); property("box-shadow", "0 8px 24px rgba(0,0,0,0.4)"); property("overflow", "hidden") } }) {
                    Suggestion("\"$q\" ${tr("admin_print_sugg_sku")}", true) { state.printSelected.value = ordersMatchingSku(candidates, q) }
                    Suggestion("${tr("admin_print_sugg_days_prefix")} $q ${tr("admin_print_sugg_days_suffix")}", days != null) { days?.let { state.printSelected.value = ordersFromLastDays(candidates, it) } }
                    Suggestion("\"$q\" ${tr("admin_print_sugg_color")}", true) { state.printSelected.value = ordersMatchingColor(candidates, q) }
                }
            }
        }
        val picked = allOrders.filter { it.id in state.printSelected.value }
        if (picked.isNotEmpty()) {
            OrdersButton("${tr("admin_print_export_pdf")} (${picked.size})", kind = OrdersButtonKind.Primary, minHeight = "30px") { exportOrdersToPrint(picked, logoUrl) }
            val slips = orderBarcodeSlips(picked)
            OrdersButton("${tr("admin_print_barcodes")} (${slips.size})", minHeight = "30px", enabled = slips.isNotEmpty()) { printBarcodeSlips(slips) }
            OrdersButton(tr("admin_reset"), kind = OrdersButtonKind.Ghost, minHeight = "30px") { state.printSelected.value = emptySet() }
        }
    }
}
