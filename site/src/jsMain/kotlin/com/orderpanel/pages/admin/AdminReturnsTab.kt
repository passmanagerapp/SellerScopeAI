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



// The "İade & Değişim" sidebar tab, laid out like the Orders ledger (AdminOrdersLedger.kt): title and
// month stepper, one cost line for the month, filter pills, the month's refunds (`losses`,
// reason == "Refund") and replacements (`replacements`) in one table grouped by day, and a drawer
// beside it (AdminReturnsDrawer.kt). "+ Yeni İade / Değişim" starts both flows (AdminReturnsStart.kt):
// a refund opens RefundAddDialog, an exchange opens AdminManualShipmentDialog (a real ShipEntegra
// shipment) or, for an order with no ShipEntegra id, the hand-entered ReplacementAddDialog.

/** A ShipEntegra replacement with no shipping price yet — the mail-price cron fills it in. Hand-entered ones never get one. */
internal fun awaitsShipPrice(r: ReplacementEntry) = r.source != "manual" && r.shippingCost == 0.0

/** One table row: either a refund or a replacement. */
internal class RxRow(val refund: LossEntry?, val repl: ReplacementEntry?) {
    val key: String = refund?.let { "rf:${it.id}" } ?: "rp:${repl!!.id}"
    val isRefund: Boolean get() = refund != null
    val name: String get() = refund?.name ?: repl!!.receiverName
    val sku: String get() = refund?.sku ?: repl!!.sku
    /** ISO day the row sits under; "" for a replacement that hasn't left yet. */
    val day: String get() = refund?.date ?: repl!!.shippingDate
    val total: Double get() = refund?.cost ?: repl!!.let { it.productCost + it.shippingCost + it.tariffCost }
}

private enum class RxFilter { All, Refunds, Exchanges, Open }

private fun isOpenExchange(r: RxRow) = r.repl != null && r.repl.deliveryStatus != "Delivered"

internal fun rxRowsFor(month: String, losses: List<LossEntry>, replacements: List<ReplacementEntry>): List<RxRow> =
    losses.filter { isRefundReason(it.reason) && lossMonth(it) == month }.map { RxRow(it, null) } +
        replacements.filter { it.month == month }.map { RxRow(null, it) }

private fun prevMonthKey(month: String): String {
    val y = month.take(4).toIntOrNull() ?: return month
    val m = month.drop(5).take(2).toIntOrNull() ?: return month
    return if (m == 1) "${y - 1}-12" else "$y-${(m - 1).toString().padStart(2, '0')}"
}

@Composable
internal fun ReturnsExchangesTab(
    isMobile: Boolean,
    filterMonth: String,
    months: List<String>,
    onMonthChange: (String) -> Unit,
    orders: MutableState<List<AdminOrder>>,
    replacements: MutableState<List<ReplacementEntry>>,
    losses: MutableState<List<LossEntry>>,
    skuCosts: Map<String, Double>,
    skuKgDesi: Map<String, Double>,
    usdEurRate: Double,
    inputBg: String,
    setTrackingDialog: (ShipmentData?) -> Unit,
    setTrackingDialogName: (String) -> Unit,
    setTrackingDialogError: (String) -> Unit,
    onOpenOrder: (AdminOrder) -> Unit,
) {
    var filter by remember { mutableStateOf(RxFilter.All) }
    var query by remember { mutableStateOf("") }
    var selectedKey by remember { mutableStateOf<String?>(null) }
    var drawerClosed by remember { mutableStateOf(false) }
    val printSelected = remember { mutableStateOf<Set<String>>(emptySet()) }

    var showStart by remember { mutableStateOf(false) }
    var refundOpen by remember { mutableStateOf(false) }
    var recordOpen by remember { mutableStateOf(false) }
    var formOrder by remember { mutableStateOf<AdminOrder?>(null) }
    var shipmentFor by remember { mutableStateOf<AdminOrder?>(null) }

    val monthRows = rxRowsFor(filterMonth, losses.value, replacements.value)
    val q = query.trim()
    val shown = monthRows
        .filter { r ->
            when (filter) {
                RxFilter.All -> true
                RxFilter.Refunds -> r.isRefund
                RxFilter.Exchanges -> !r.isRefund
                RxFilter.Open -> isOpenExchange(r)
            }
        }
        .filter { r -> q.isEmpty() || listOf(r.name, r.sku, r.repl?.trackingNumber.orEmpty()).any { it.contains(q, ignoreCase = true) } }
        // Not-yet-shipped replacements ("" day) first: they still need something done.
        .sortedWith(compareBy<RxRow> { it.day.isNotEmpty() }.thenByDescending { it.day })

    val selected = selectedKey?.let { k -> monthRows.firstOrNull { it.key == k } }
        ?: if (!drawerClosed && !isMobile) shown.firstOrNull() else null

    Div({ style { property("display", "flex"); property("flex-direction", "column"); property("gap", "12px") } }) {
        Div({ style { property("display", "flex"); property("flex-wrap", "wrap"); property("align-items", "center"); property("gap", "10px 12px") } }) {
            H2({ style { property("margin", "0"); property("font-family", ORDERS_FONT); property("font-weight", "600"); property("font-size", "23px") } }) {
                Text(tr("admin_nav_returns"))
            }
            MonthStepper(months, filterMonth, onMonthChange)
            Span({ style { property("font-size", "12.5px"); property("color", P.sub); property("white-space", "nowrap") } }) {
                Text(
                    "${monthRows.count { it.isRefund }} ${tr("admin_rx_count_refunds")} · " +
                        "${monthRows.count { !it.isRefund }} ${tr("admin_rx_count_exchanges")}"
                )
            }
            Span({ style { property("flex", "1") } }) {}
            OrdersButton(tr("admin_rx_new"), kind = OrdersButtonKind.Primary, minHeight = "40px") { showStart = true }
        }

        CostStrip(monthRows)
        CostNotes(filterMonth, monthRows, orders.value, losses.value, replacements.value)

        if (monthRows.isEmpty()) {
            Div({ style { property("padding", "56px 24px"); property("text-align", "center") } }) {
                Div({ style { property("font-size", "15px"); property("font-weight", "600"); property("margin-bottom", "4px") } }) { Text(tr("admin_rx_empty")) }
                Div({ style { property("font-size", "13px"); property("color", P.sub) } }) { Text("${monthTitle(filterMonth)} · ${tr("admin_rx_empty_hint")}") }
            }
        } else {
            Filters(monthRows, shown.size, filter, { filter = it }, query, { query = it })

            val toPrint = shown.mapNotNull { it.repl }.filter { it.id in printSelected.value }
            if (toPrint.isNotEmpty()) {
                Div({ style { property("display", "flex"); property("flex-wrap", "wrap"); property("gap", "8px") } }) {
                    OrdersButton("${tr("admin_print_export_pdf")} (${toPrint.size})", kind = OrdersButtonKind.Primary, minHeight = "34px") {
                        exportReplacementsToPrint(toPrint, orders.value)
                    }
                    val slips = replacementBarcodeSlips(toPrint, orders.value)
                    OrdersButton("${tr("admin_print_barcodes")} (${slips.size})", minHeight = "34px", enabled = slips.isNotEmpty()) { printBarcodeSlips(slips) }
                }
            }

            Div({ style { property("display", "flex"); property("gap", "16px"); property("align-items", "flex-start") } }) {
                Div({
                    style {
                        property("flex", "1 1 0"); property("min-width", "0"); property("background", P.surface)
                        property("border", "1px solid ${P.border}"); property("border-radius", "10px"); property("overflow", "hidden")
                    }
                }) {
                    Div({ style { property("overflow-x", "auto") } }) {
                        RxTable(shown, selected?.key, printSelected) { r -> selectedKey = r.key; drawerClosed = false }
                    }
                    RxLegend()
                }
                if (selected != null && !isMobile) {
                    Div({
                        style {
                            property("flex", "0 0 320px"); property("min-width", "0"); property("position", "sticky"); property("top", "12px")
                            property("max-height", "calc(100vh - 82px)"); property("overflow-y", "auto")
                        }
                    }) {
                        key(selected.key) {
                            ReturnDrawer(
                                selected, orders.value, losses, replacements, inputBg,
                                setTrackingDialog, setTrackingDialogName, setTrackingDialogError,
                                onClose = { selectedKey = null; drawerClosed = true },
                                onOpenOrder = onOpenOrder,
                            )
                        }
                    }
                }
            }
            if (selected != null && isMobile) {
                Div({
                    style {
                        property("position", "fixed"); property("inset", "0"); property("z-index", "1000"); property("overflow-y", "auto")
                        property("background", "rgba(0,0,0,0.55)"); property("padding", "16px"); property("box-sizing", "border-box")
                    }
                    onClick { selectedKey = null }
                }) {
                    Div({ onClick { it.stopPropagation() } }) {
                        key(selected.key) {
                            ReturnDrawer(
                                selected, orders.value, losses, replacements, inputBg,
                                setTrackingDialog, setTrackingDialogName, setTrackingDialogError,
                                onClose = { selectedKey = null },
                                onOpenOrder = onOpenOrder,
                            )
                        }
                    }
                }
            }
        }
    }

    if (showStart) {
        ReturnStartDialog(orders.value, inputBg, onClose = { showStart = false }) { order, kind ->
            showStart = false
            formOrder = order
            when {
                kind == ReturnKind.Refund -> refundOpen = true
                order != null && seIdOf(order) != null -> shipmentFor = order
                else -> recordOpen = true
            }
        }
    }

    if (refundOpen) {
        RefundAddDialog(filterMonth, orders, losses, formOrder, true, P.surface, P.border, P.text, P.sub, inputBg) {
            refundOpen = false; formOrder = null
        }
    }

    if (recordOpen) {
        ReplacementAddDialog(filterMonth, orders.value, skuCosts, replacements, formOrder, true, P.surface, P.border, P.text, P.sub, inputBg) {
            recordOpen = false; formOrder = null
        }
    }

    shipmentFor?.let { o ->
        key(o.id) {
            AdminManualShipmentDialog(
                isOpen = true,
                onClose = { shipmentFor = null },
                orders = orders,
                replacements = replacements,
                skuCosts = skuCosts,
                skuKgDesi = skuKgDesi,
                usdEurRate = usdEurRate,
                surface = P.surface, border = P.border, text = P.text, sub = P.sub, inputBg = inputBg,
                initialOrder = o,
            )
        }
    }
}

// The month's cost of returns read as one sum, left to right — the same strip as the ledger's P&L.
@Composable
private fun CostStrip(rows: List<RxRow>) {
    val refunds = rows.mapNotNull { it.refund }
    val repls = rows.mapNotNull { it.repl }
    val total = rows.sumOf { it.total }

    @Composable
    fun Cell(label: String, value: String, note: String, first: Boolean = false) {
        Div({
            style {
                property("flex", "1 1 124px"); property("padding", "11px 16px"); property("display", "flex"); property("flex-direction", "column")
                property("justify-content", "flex-end"); property("gap", "2px")
                if (!first) property("border-left", "1px solid ${P.border}")
            }
        }) {
            Span({ style { property("font-size", "12px"); property("color", P.sub) } }) { Text(label) }
            Span({ style { property("font-size", "18px"); property("font-weight", "600"); property("font-variant-numeric", "tabular-nums") } }) { Text(value) }
            Span({ style { property("font-size", "11px"); property("color", P.sub) } }) { Text(note) }
        }
    }

    Div({
        style {
            property("display", "flex"); property("flex-wrap", "wrap"); property("background", P.surface)
            property("border", "1px solid ${P.border}"); property("border-radius", "10px"); property("overflow", "hidden")
        }
    }) {
        Cell(tr("admin_rf_title"), "\$${refunds.sumOf { it.cost }.money()}", "${refunds.size} ${tr("admin_records_word")}", first = true)
        Cell("+ ${tr("admin_rx_pnl_ex_product")}", "\$${repls.sumOf { it.productCost }.money()}", "${repls.size} ${tr("admin_rx_count_exchanges")}")
        Cell("+ ${tr("admin_rx_pnl_ex_shipping")}", "\$${repls.sumOf { it.shippingCost }.money()}", "${repls.count { awaitsShipPrice(it) }} ${tr("admin_rx_unpriced_suffix")}")
        Cell("+ ${tr("admin_rx_pnl_ex_tariff")}", "\$${repls.sumOf { it.tariffCost }.money()}", "")
        Div({
            style {
                property("flex", "1.4 1 170px"); property("padding", "11px 18px"); property("display", "flex"); property("flex-direction", "column")
                property("justify-content", "flex-end"); property("gap", "1px"); property("background", P.head); property("border-left", "1px solid ${P.border}")
            }
        }) {
            Span({ style { property("font-size", "12px"); property("color", P.sub) } }) { Text("= ${tr("admin_rx_pnl_total")}") }
            Span({
                style {
                    property("font-family", ORDERS_FONT); property("font-size", "28px"); property("font-weight", "600")
                    property("line-height", "1.15"); property("letter-spacing", "-0.01em")
                    if (total > 0.0) property("color", P.risk)
                }
            }) { Text("\$${total.money()}") }
        }
    }
}

@Composable
private fun CostNotes(
    month: String,
    rows: List<RxRow>,
    orders: List<AdminOrder>,
    losses: List<LossEntry>,
    replacements: List<ReplacementEntry>,
) {
    val total = rows.sumOf { it.total }
    val prevTotal = rxRowsFor(prevMonthKey(month), losses, replacements).sumOf { it.total }
    val gross = orders.filter { isoDayOf(it.orderDate).take(7) == month }.sumOf { it.profit }
    val open = rows.count { isOpenExchange(it) }
    Div({
        style {
            property("display", "flex"); property("flex-wrap", "wrap"); property("gap", "4px 20px")
            property("font-size", "12.5px"); property("color", P.sub); property("padding", "0 2px"); property("margin-top", "-4px")
        }
    }) {
        Span { Text("${tr("admin_rx_prev_month")}: \$${prevTotal.money()}") }
        if (gross > 0.0) {
            Span({ style { property("color", if (total / gross > 0.05) P.risk else P.sub) } }) {
                Text("${tr("admin_rx_share")}: %${(total / gross * 100).money()}")
            }
        }
        if (open > 0) Span({ style { property("color", P.warn) } }) { Text("$open ${tr("admin_rx_open_suffix")}") }
    }
}

@Composable
private fun Filters(
    rows: List<RxRow>,
    shown: Int,
    filter: RxFilter,
    onFilter: (RxFilter) -> Unit,
    query: String,
    onQuery: (String) -> Unit,
) {
    Div({ style { property("display", "flex"); property("flex-wrap", "wrap"); property("align-items", "center"); property("gap", "8px 12px") } }) {
        Div({
            style {
                property("flex", "1 1 200px"); property("max-width", "280px"); property("display", "flex"); property("align-items", "center"); property("gap", "8px")
                property("padding", "0 12px"); property("height", "40px"); property("box-sizing", "border-box"); property("background", P.surface)
                property("border", "1px solid ${P.border}"); property("border-radius", "8px")
            }
        }) {
            Input(InputType.Text) {
                value(query)
                onInput { onQuery(it.value) }
                attr("placeholder", tr("admin_rx_search_ph"))
                attr("aria-label", tr("admin_rx_search_ph"))
                style {
                    property("flex", "1"); property("min-width", "0"); property("border", "0"); property("outline", "none"); property("background", "transparent")
                    property("font-family", "inherit"); property("font-size", "13px"); property("color", P.text)
                }
            }
            if (query.isNotEmpty()) {
                Button({
                    attr("aria-label", tr("admin_ol_clear_search"))
                    style { property("border", "0"); property("background", "transparent"); property("color", P.sub); property("font-size", "15px"); property("cursor", "pointer"); property("padding", "0") }
                    onClick { onQuery("") }
                }) { Text("×") }
            }
        }

        Div({ style { property("display", "flex"); property("flex-wrap", "wrap"); property("gap", "2px"); property("padding", "3px"); property("background", P.input); property("border-radius", "9px") } }) {
            listOf(
                RxFilter.All to (tr("admin_ol_filter_all") to rows.size),
                RxFilter.Refunds to (tr("admin_rf_title") to rows.count { it.isRefund }),
                RxFilter.Exchanges to (tr("admin_rp_title") to rows.count { !it.isRefund }),
                RxFilter.Open to (tr("admin_rx_filter_open") to rows.count { isOpenExchange(it) }),
            ).forEach { (f, pair) ->
                val on = filter == f
                Button({
                    attr("aria-pressed", on.toString())
                    style {
                        property("border", "0"); property("border-radius", "7px"); property("min-height", "34px"); property("padding", "0 10px")
                        property("font-family", "inherit"); property("font-size", "12.5px"); property("font-weight", "600"); property("cursor", "pointer")
                        property("display", "flex"); property("align-items", "center"); property("gap", "6px")
                        property("background", if (on) P.accent else "transparent")
                        property("color", if (on) P.ink else P.sub)
                    }
                    onClick { onFilter(f) }
                }) {
                    Text(pair.first)
                    Span({ style { property("font-size", "11.5px"); property("opacity", "0.75") } }) { Text(pair.second.toString()) }
                }
            }
        }

        Span({ style { property("flex", "1") } }) {}
        Span({ style { property("font-size", "12px"); property("color", P.sub); property("white-space", "nowrap") } }) {
            Text("$shown ${tr("admin_of_word")} ${rows.size} ${tr("admin_records_word")}")
        }
    }
}

@Composable
private fun RxTable(rows: List<RxRow>, selectedKey: String?, printSelected: MutableState<Set<String>>, onSelect: (RxRow) -> Unit) {
    // Only replacements are printed, so a list of refunds alone gets no checkbox column.
    val showCheck = rows.any { !it.isRefund }
    val columnCount = if (showCheck) "6" else "5"
    val maxTotal = rows.maxOfOrNull { it.total }?.takeIf { it > 0.0 } ?: 1.0
    Table({
        style {
            property("width", "100%"); property("min-width", "640px"); property("border-collapse", "collapse")
            property("table-layout", "fixed"); property("font-size", "13px"); property("font-variant-numeric", "tabular-nums")
        }
    }) {
        Thead {
            Tr({ style { property("border-bottom", "1px solid ${P.border}") } }) {
                if (showCheck) {
                    Th({ style { property("padding", "9px 0 9px 14px"); property("width", "32px"); property("text-align", "left") } }) {
                        PrintGroupCheckbox(replacementIds(rows), printSelected, tr("admin_print_select_all"))
                    }
                }
                listOf(
                    tr("admin_col_receiver") to "27%", tr("admin_ol_col_product") to "15%", tr("admin_col_status") to "28%",
                    tr("admin_rx_col_breakdown") to "18%", tr("admin_col_cost") to "12%",
                ).forEachIndexed { i, (label, width) ->
                    Th({
                        style {
                            property("padding", if (i == 0) "9px 10px 9px 16px" else "9px 10px"); property("width", width)
                            property("text-align", if (i == 4) "right" else "left")
                            property("font-size", "11.5px"); property("font-weight", "600"); property("color", P.sub)
                        }
                    }) { Text(label) }
                }
            }
        }
        Tbody {
            if (rows.isEmpty()) {
                Tr {
                    Td({
                        attr("colspan", columnCount)
                        style { property("padding", "48px 24px"); property("text-align", "center"); property("color", P.sub) }
                    }) { Text(tr("admin_rx_no_match_filters")) }
                }
            }
            rows.groupBy { it.day }.forEach { (day, dayRows) ->
                Tr {
                    Td({
                        attr("colspan", columnCount)
                        style {
                            property("padding", if (showCheck) "7px 16px 7px 14px" else "7px 16px"); property("background", P.head); property("font-size", "12px")
                            property("border-bottom", "1px solid ${P.border}")
                        }
                    }) {
                        Div({ style { property("display", "flex"); property("flex-wrap", "wrap"); property("justify-content", "space-between"); property("gap", "2px 12px") } }) {
                            val title = if (day.isEmpty()) tr("admin_rx_no_date") else dayTitle(day)
                            val dayIds = replacementIds(dayRows)
                            Label(attrs = { style { property("display", "flex"); property("align-items", "center"); property("gap", "10px"); property("font-weight", "600"); if (dayIds.isNotEmpty()) property("cursor", "pointer") } }) {
                                if (dayIds.isNotEmpty()) PrintGroupCheckbox(dayIds, printSelected, "${tr("admin_ol_select_for_print")} $title")
                                Text(title)
                            }
                            Span({ style { property("color", P.sub) } }) {
                                Text("${dayRows.size} ${tr("admin_records_word")} · \$${dayRows.sumOf { it.total }.money()}")
                            }
                        }
                    }
                }
                dayRows.forEach { r -> key(r.key) { RxTableRow(r, r.key == selectedKey, showCheck, printSelected, maxTotal) { onSelect(r) } } }
            }
        }
    }
}

private fun replacementIds(rows: List<RxRow>): Set<String> = rows.mapNotNull { it.repl?.id }.toSet()

@Composable
private fun RxTableRow(r: RxRow, selected: Boolean, showCheck: Boolean, printSelected: MutableState<Set<String>>, maxTotal: Double, onSelect: () -> Unit) {
    val ellipsis: org.jetbrains.compose.web.css.StyleScope.() -> Unit = {
        property("white-space", "nowrap"); property("overflow", "hidden"); property("text-overflow", "ellipsis")
    }
    Tr({
        classes("ol-row")
        attr("aria-selected", selected.toString())
        style {
            property("border-bottom", "1px solid ${P.border}"); property("cursor", "pointer")
            if (selected) property("background", P.head)
        }
        onClick { onSelect() }
    }) {
        if (showCheck) {
            // Own click target: ticking a row for print must not also open it.
            Td({ style { property("padding", "8px 0 8px 14px") }; onClick { it.stopPropagation() } }) {
                r.repl?.let { PrintGroupCheckbox(setOf(it.id), printSelected, "${tr("admin_ol_select_for_print")} ${r.name}") }
            }
        }
        // Receiver — a real button so the row can be reached from the keyboard; the click bubbles to the row.
        Td({ style { property("padding", "8px 10px 8px 16px"); property("min-width", "0") } }) {
            Div({ style { property("display", "flex"); property("flex-direction", "column"); property("gap", "3px"); property("min-width", "0") } }) {
                Button({
                    style {
                        property("border", "0"); property("background", "transparent"); property("padding", "0"); property("text-align", "left"); property("cursor", "pointer")
                        property("font-family", "inherit"); property("font-weight", "600"); property("font-size", "13.5px"); property("max-width", "100%")
                        property("color", P.text); ellipsis()
                    }
                }) { Text(r.name.ifBlank { "—" }) }
                Div({ style { property("display", "flex"); property("flex-wrap", "wrap"); property("gap", "2px 6px"); property("align-items", "center") } }) {
                    RxKindBadge(r)
                    if (r.refund?.isFreightReturn == true) OrdersBadge(tr("admin_freight_return"), P.warn, P.warnBg)
                    if (r.repl?.source == "manual") OrdersBadge(tr("admin_rp_manual_tag"), P.sub, P.input)
                }
            }
        }
        Td({ style { property("padding", "8px 10px") } }) {
            Div({ style { property("font-family", ORDERS_FONT); property("font-size", "13px"); property("font-weight", "600"); ellipsis() } }) { Text(r.sku.ifBlank { "—" }) }
        }
        Td({ style { property("padding", "8px 10px") } }) {
            val repl = r.repl
            if (repl != null) {
                val tone = rxStatusColor(repl.deliveryStatus)
                Div({ style { property("display", "flex"); property("align-items", "center"); property("gap", "8px"); property("margin-bottom", "4px") } }) {
                    Div({ style { property("display", "flex"); property("gap", "2px"); property("flex", "none") } }) {
                        val reached = rxStatusStep(repl.deliveryStatus)
                        (1..3).forEach { step ->
                            Span({ style { property("width", "14px"); property("height", "6px"); property("border-radius", "2px"); property("background", if (step <= reached) tone else P.strong) } }) {}
                        }
                    }
                    Span({ style { property("font-size", "12.5px"); property("font-weight", "600"); property("color", tone); ellipsis() } }) { Text(rpStatusLabel(repl.deliveryStatus)) }
                }
                Div({ style { property("font-family", ORDERS_FONT); property("font-size", "11.5px"); property("color", P.sub); ellipsis() } }) {
                    Text(repl.trackingNumber.ifBlank { "—" })
                }
            } else {
                val freight = r.refund?.isFreightReturn == true
                Div({ style { property("font-size", "12.5px"); property("font-weight", "600"); property("color", if (freight) P.warn else P.risk); property("margin-bottom", "4px") } }) {
                    Text(if (freight) tr("admin_rx_freight_line") else tr("admin_rx_refund_line"))
                }
                Div({ style { property("font-size", "11.5px"); property("color", P.sub) } }) { Text(shortDate(r.day)) }
            }
        }
        Td({ style { property("padding", "8px 10px") } }) { CostBar(r, maxTotal) }
        Td({ style { property("padding", "8px 16px 8px 4px"); property("text-align", "right"); property("white-space", "nowrap") } }) {
            Span({ style { property("font-weight", "600"); property("font-size", "13.5px") } }) { Text("\$${r.total.money()}") }
        }
    }
}

@Composable
internal fun RxKindBadge(r: RxRow) {
    if (r.isRefund) OrdersBadge(tr("admin_rx_kind_refund"), P.risk, P.riskBg)
    else OrdersBadge(tr("admin_rx_kind_exchange"), P.info, P.infoBg)
}

internal fun rxStatusStep(status: String): Int = when (status) {
    "Delivered" -> 3
    "Shipped" -> 2
    else -> 1
}

internal fun rxStatusColor(status: String): String = when (status) {
    "Delivered" -> P.ok
    "Shipped" -> P.info
    else -> P.warn
}

// Bar length = the row's cost relative to the biggest on screen; a replacement splits into product,
// shipping and customs, a refund is one block.
@Composable
private fun CostBar(r: RxRow, maxTotal: Double) {
    val repl = r.repl
    val segments = if (repl != null) listOf(repl.productCost to P.cProd, repl.shippingCost to P.cShip, repl.tariffCost to P.cTar).filter { it.first > 0.0 }
    else listOf(r.total to P.risk)
    val tip = if (repl != null) {
        "${tr("admin_rp_col_product")} \$${repl.productCost.money()} · ${tr("admin_rp_col_shipping")} \$${repl.shippingCost.money()} · " +
            "${tr("admin_rp_col_tariff")} \$${repl.tariffCost.money()}"
    } else "${tr("admin_rx_kind_refund")} \$${r.total.money()}"
    Div({ attr("title", tip) }) {
        Div({
            style {
                property("display", "flex"); property("gap", "2px"); property("height", "10px"); property("margin-bottom", "4px")
                property("width", "${(r.total / maxTotal * 100).coerceIn(6.0, 100.0)}%")
            }
        }) {
            if (segments.isEmpty()) Span({ style { property("flex", "1"); property("border-radius", "2px"); property("background", P.hatch) } }) {}
            segments.forEach { (amount, fill) ->
                Span({ style { property("flex", "$amount 0 0"); property("min-width", "2px"); property("border-radius", "2px"); property("background", fill) } }) {}
            }
        }
        if (repl != null && awaitsShipPrice(repl)) {
            Div({ style { property("font-size", "11.5px"); property("color", P.sub) } }) { Text(tr("admin_rx_ship_price_pending")) }
        }
    }
}

@Composable
private fun RxLegend() {
    @Composable
    fun Item(label: String, fill: String) {
        Span({ style { property("display", "flex"); property("align-items", "center"); property("gap", "5px") } }) {
            Span({ style { property("width", "10px"); property("height", "10px"); property("border-radius", "2px"); property("background", fill) } }) {}
            Text(label)
        }
    }
    Div({
        style {
            property("display", "flex"); property("flex-wrap", "wrap"); property("gap", "6px 14px"); property("padding", "10px 16px")
            property("font-size", "11.5px"); property("color", P.sub)
        }
    }) {
        Item(tr("admin_rx_kind_refund"), P.risk)
        Item(tr("admin_rp_col_product"), P.cProd)
        Item(tr("admin_rp_col_shipping"), P.cShip)
        Item(tr("admin_rp_col_tariff"), P.cTar)
        Span({ style { property("margin-left", "auto") } }) { Text(tr("admin_rx_legend_length")) }
    }
}
