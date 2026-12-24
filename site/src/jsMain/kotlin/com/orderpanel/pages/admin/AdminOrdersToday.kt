package com.orderpanel.pages.admin

import androidx.compose.runtime.*
import com.orderpanel.strings.tr
import org.jetbrains.compose.web.dom.*
import kotlin.js.Date

// The top of the Orders tab (port of AhrarWood's AdminOrdersToday.kt): what needs the seller today,
// whichever month the ledger below shows. The jobs run everything else, so this lists only the work they
// can't do. Each kind of work is one card; opening a card brings its rows up under the cards. A row leaves
// by itself once its action lands, so the headline always matches what's left. (The customs-risk card
// comes with phase 4.)

private const val AUTO_OPEN = "auto"

private class TaskCard(val id: String, val title: String, val desc: String, val count: Int, val color: String)

/** Yesterday — or Fri + Sat + Sun on a Monday (no weekend shipping): the days whose orders are due a label. */
private fun batchDays(): List<String> {
    val now = Date()
    val daysBack = if (now.getDay() == 1) 3 else 1
    return (1..daysBack).map { back ->
        val d = Date(now.getFullYear(), now.getMonth(), now.getDate() - back)
        "${d.getFullYear()}-${(d.getMonth() + 1).toString().padStart(2, '0')}-${d.getDate().toString().padStart(2, '0')}"
    }
}

/**
 * Orders due a label: ShipEntegra orders with no label from the batch days, plus any earlier still-unlabelled
 * one since the start of last month (forgotten ones). Today's orders are not due yet.
 */
internal fun labelDueOrders(all: List<AdminOrder>): List<AdminOrder> {
    val batch = batchDays()
    val earliest = batch.minOrNull() ?: return emptyList()
    val now = Date()
    val prevStart = Date(now.getFullYear(), now.getMonth() - 1, 1)
    val cutoff = "${prevStart.getFullYear()}-${(prevStart.getMonth() + 1).toString().padStart(2, '0')}-01"
    return all.filter { o ->
        val day = isoDayOf(o.orderDate)
        o.source == "api" && orderStage(o) == OrderStage.NeedsLabel && !o.isRefunded &&
            (day in batch || (day >= cutoff && day < earliest))
    }
}

@Composable
internal fun OrdersTodaySection(
    nowMs: Double,
    isLoading: Boolean,
    orders: List<AdminOrder>,
    onOpenLabels: ((Set<String>) -> Unit)?,
    onShippingCalc: (() -> Unit)?,
    onSelectOrder: (AdminOrder) -> Unit,
    // Customs-risk card (phase 4): needs the live lists because it can refresh / delete rows.
    ordersState: MutableState<List<AdminOrder>>,
    replacements: MutableState<List<ReplacementEntry>>,
    setTrackingDialog: (ShipmentData?) -> Unit,
    setTrackingDialogName: (String) -> Unit,
    setTrackingDialogError: (String) -> Unit,
    onSaveCertifier: suspend (TscaCertifier) -> Unit,
) {
    val reports = rememberOpenShippingReports()
    val labelOrders = labelDueOrders(orders)
    val dismissedRisks = remember { mutableStateOf(loadCustomsDismissed()) }
    val riskCount = customsRiskCount(orders, replacements.value, dismissedRisks.value)
    val cards = listOf(
        TaskCard("risk", tr("admin_cr_title"), tr("admin_cr_card_desc"), riskCount, P.risk),
        TaskCard("label", tr("admin_ol_stage_needs_label"), tr("admin_ot_label_desc"), labelOrders.size, P.warn),
        TaskCard("report", tr("admin_sr_title"), shippingReportSummary(reports.value), reports.value.size, P.text),
    )
    val remaining = cards.sumOf { it.count }
    // No orders in memory means the data isn't here (still loading, or the read failed) — never "nothing to do".
    val dataReady = !isLoading && orders.isNotEmpty()

    var choice by remember { mutableStateOf<String?>(AUTO_OPEN) }
    val openId = if (choice == AUTO_OPEN) cards.firstOrNull { it.count > 0 }?.id else choice
    val openCount = cards.firstOrNull { it.id == openId }?.count ?: 0
    var lastOpenCount by remember { mutableStateOf(0) }
    LaunchedEffect(openId, openCount) {
        if (openCount == 0 && lastOpenCount > 0) choice = AUTO_OPEN
        lastOpenCount = openCount
    }

    val now = Date()
    val prevStart = Date(now.getFullYear(), now.getMonth() - 1, 1)
    val prevMonth = "${prevStart.getFullYear()}-${(prevStart.getMonth() + 1).toString().padStart(2, '0')}"
    val labelIds = labelOrders.map { it.id }.toSet()
    val moving = orders.count {
        it.status != "Delivered" && !it.isEpp && !it.isRefunded && isoDayOf(it.orderDate).take(7) >= prevMonth && it.id !in labelIds
    }

    Div({ style { property("display", "flex"); property("flex-direction", "column"); property("gap", "12px"); property("color", P.text); property("font-family", ORDERS_FONT) } }) {
        Div({ style { property("display", "flex"); property("flex-wrap", "wrap"); property("align-items", "flex-start"); property("justify-content", "space-between"); property("gap", "12px 24px") } }) {
            Div({ style { property("flex", "1 1 420px"); property("min-width", "0"); property("display", "flex"); property("flex-direction", "column"); property("gap", "5px") } }) {
                Div({ style { property("font-size", "13px"); property("color", P.sub) } }) { Text(nowTitle(nowMs)) }
                H1({ style { property("margin", "0"); property("font-weight", "600"); property("font-size", "clamp(26px, 3.2vw, 38px)"); property("line-height", "1.1"); property("letter-spacing", "-0.015em") } }) {
                    Text(
                        when {
                            isLoading -> tr("admin_orders_loading")
                            remaining > 0 -> "${tr("admin_ot_hero_prefix")} $remaining ${tr("admin_ot_hero_suffix")}"
                            dataReady -> tr("admin_ot_hero_clear")
                            else -> tr("admin_orders_empty_title")
                        }
                    )
                }
                if (dataReady) Div({ style { property("font-size", "14px"); property("color", P.sub) } }) { Text("$moving ${tr("admin_ot_moving_suffix")}") }
            }
            if (onShippingCalc != null) {
                OrdersButton(tr("admin_btn_shipping_calc"), minHeight = "40px") { onShippingCalc() }
            }
        }

        Div({ style { property("display", "grid"); property("gap", "8px"); property("grid-template-columns", "repeat(auto-fit, minmax(min(220px, 100%), 1fr))") } }) {
            cards.forEach { card ->
                val isOpen = openId == card.id
                val settled = dataReady && card.count == 0
                Button({
                    attr("aria-expanded", isOpen.toString())
                    style {
                        property("display", "flex"); property("align-items", "center"); property("gap", "12px"); property("min-height", "74px")
                        property("box-sizing", "border-box"); property("padding", "10px 14px"); property("text-align", "left"); property("border-radius", "10px")
                        property("cursor", "pointer"); property("font-family", "inherit"); property("color", P.text)
                        property("border", "1px solid ${if (isOpen) P.accent else P.border}"); property("box-shadow", if (isOpen) "0 0 0 1px ${P.accent}" else "none")
                        property("background", if (settled) "transparent" else P.surface)
                    }
                    onClick { choice = if (isOpen) null else card.id }
                }) {
                    Span({ style { property("flex", "none"); property("min-width", "28px"); property("font-size", "32px"); property("font-weight", "600"); property("line-height", "1"); property("color", if (settled) P.ok else card.color) } }) {
                        Text(if (dataReady) card.count.toString() else "–")
                    }
                    Span({ style { property("flex", "1"); property("min-width", "0"); property("display", "flex"); property("flex-direction", "column"); property("gap", "1px") } }) {
                        Span({ style { property("font-weight", "600"); property("font-size", "14px") } }) { Text(card.title) }
                        Span({ style { property("font-size", "12px"); property("line-height", "1.3"); property("color", P.sub) } }) { Text(if (settled) tr("admin_ot_card_done") else card.desc) }
                    }
                    Span({ style { property("flex", "none"); property("font-size", "11px"); property("color", P.sub); property("display", "inline-block"); property("transform", if (isOpen) "rotate(180deg)" else "rotate(0deg)") } }) { Text("▼") }
                }
            }
        }

        if (openId != null) {
            Div({ style { property("background", P.surface); property("border", "1px solid ${P.border}"); property("border-radius", "10px"); property("overflow", "hidden") } }) {
                when (openId) {
                    "risk" -> CustomsRiskPanel(
                        ordersState, replacements, dismissedRisks, P.input,
                        setTrackingDialog, setTrackingDialogName, setTrackingDialogError, onSaveCertifier,
                    )
                    "label" -> LabelTaskRows(labelOrders, onOpenLabels, onSelectOrder)
                    "report" -> ShippingReportBody(reports)
                }
            }
        }
    }
}

@Composable
private fun LabelTaskRows(labelOrders: List<AdminOrder>, onOpenLabels: ((Set<String>) -> Unit)?, onSelectOrder: (AdminOrder) -> Unit) {
    if (labelOrders.isEmpty()) {
        Div({ style { property("padding", "14px 16px"); property("font-size", "13px"); property("color", P.sub) } }) { Text(tr("admin_ot_label_empty")) }
        return
    }
    labelOrders.sortedBy { orderDateSortKey(it.orderDate) }.forEach { o ->
        val detail = listOf("${waitingDays(o)} ${tr("admin_ot_days_waiting")}", displayPurchaseOption(o), if (o.isOffsideAd) tr("admin_flag_ad") else "")
            .filter { it.isNotBlank() }.joinToString(" · ")
        Div({ style { property("display", "flex"); property("flex-wrap", "wrap"); property("align-items", "center"); property("gap", "6px 14px"); property("padding", "10px 16px"); property("border-top", "1px solid ${P.border}") } }) {
            Div({ style { property("flex", "1 1 240px"); property("min-width", "0"); property("display", "flex"); property("flex-direction", "column"); property("gap", "2px") } }) {
                Div({ style { property("display", "flex"); property("align-items", "baseline"); property("gap", "8px"); property("min-width", "0") } }) {
                    Span({ style { property("font-weight", "600"); property("font-size", "14px") } }) { Text(o.sku.ifEmpty { "—" }) }
                    Button({
                        attr("title", tr("admin_ot_open_order"))
                        style {
                            property("border", "0"); property("background", "transparent"); property("padding", "0"); property("font-family", "inherit")
                            property("font-weight", "600"); property("font-size", "13.5px"); property("color", P.text); property("cursor", "pointer")
                            property("text-decoration", "underline"); property("text-underline-offset", "3px"); property("white-space", "nowrap"); property("overflow", "hidden"); property("text-overflow", "ellipsis")
                        }
                        onClick { onSelectOrder(o) }
                    }) { Text(o.receiverName) }
                    Span({ style { property("flex", "none"); property("font-size", "12px"); property("color", P.sub) } }) { Text(o.countryCode.ifBlank { o.country }) }
                }
                Span({ style { property("font-size", "11.5px"); property("color", P.sub) } }) { Text(detail) }
            }
            if (onOpenLabels != null) OrdersButton(tr("admin_ot_label_action")) { onOpenLabels(setOf(o.id)) }
            else OrdersButton(tr("admin_ot_open_order")) { onSelectOrder(o) }
        }
    }
    if (onOpenLabels != null) {
        Div({ style { property("display", "flex"); property("flex-wrap", "wrap"); property("align-items", "center"); property("justify-content", "space-between"); property("gap", "8px 14px"); property("padding", "10px 16px"); property("background", P.head); property("border-top", "1px solid ${P.border}") } }) {
            Span({ style { property("font-size", "13px"); property("color", P.sub) } }) { Text(tr("admin_ot_label_bulk_note")) }
            OrdersButton("${labelOrders.size} ${tr("admin_ot_label_bulk_action")}", kind = OrdersButtonKind.Primary, minHeight = "42px") { onOpenLabels(labelOrders.map { it.id }.toSet()) }
        }
    }
}
