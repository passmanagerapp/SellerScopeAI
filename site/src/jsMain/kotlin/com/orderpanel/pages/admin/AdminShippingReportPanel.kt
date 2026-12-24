package com.orderpanel.pages.admin

import androidx.compose.runtime.*
import com.orderpanel.crypto.decrypt
import com.orderpanel.crypto.encrypt
import com.orderpanel.strings.tr
import kotlinx.coroutines.MainScope
import kotlinx.coroutines.launch
import org.jetbrains.compose.web.dom.*
import kotlin.math.abs
import kotlin.math.round

// The one-time "shipping report" on the Orders tab (port of AhrarWood's AdminShippingReportPanel.kt). Every
// price-update run that prices new shipments writes one encrypted `shipping_reports/{runId}` document
// (jvmMain ShippingCostReport.kt): each new shipment next to the previous priced shipment of the same product
// to the same country. A higher price at the same kg/desi points at the carrier; a higher kg/desi points at
// the parcel or a re-measure. "Close" marks every open report dismissed, for good.

private const val FS_SHIPPING_REPORTS_COL = "shipping_reports"
private const val KG_EPS = 0.05
private const val PRICE_EPS = 0.5
private const val RATE_EPS = 0.03

private fun reportsCol() = db.collection("users").document(currentUid()).collection(FS_SHIPPING_REPORTS_COL)

private suspend fun fsLoadOpenShippingReports(): List<ShippingReport> = try {
    val uid = currentUid()
    reportsCol().get().documents.mapNotNull { doc ->
        try {
            val enc = doc.data(EncryptedPayload.serializer()).enc
            coder.decodeFromString(ShippingReport.serializer(), decrypt(enc, uid)).copy(id = doc.id)
        } catch (e: Throwable) { null }
    }.filter { !it.dismissed }.sortedBy { it.id }
} catch (e: Throwable) {
    console.error("shipping reports: ${e.message}"); emptyList()
}

private suspend fun fsSaveShippingReport(r: ShippingReport) {
    val enc = encrypt(coder.encodeToString(ShippingReport.serializer(), r), currentUid())
    reportsCol().document(r.id).set(EncryptedPayload.serializer(), EncryptedPayload(enc))
}

private enum class Verdict(val severity: Int) { KG_AND_RATE_UP(3), RATE_UP(3), KG_UP(2), PRICE_UP(2), CARRIER(1), BETTER(0), SAME(0), NO_PREV(-1) }

private class Cmp(val r: ShippingReportRow) {
    val hasPrev = r.prevOrderId.isNotBlank()
    val kgKnown = r.kgDesi > 0.0 && r.prevKgDesi > 0.0
    val dKg = if (kgKnown) r.kgDesi - r.prevKgDesi else 0.0
    val dPrice = r.price - r.prevPrice
    val rate = if (r.kgDesi > 0.0) r.price / r.kgDesi else 0.0
    val prevRate = if (r.prevKgDesi > 0.0) r.prevPrice / r.prevKgDesi else 0.0
    val dRate = if (kgKnown && prevRate > 0.0) (rate - prevRate) / prevRate else 0.0
    val kgUp = hasPrev && kgKnown && dKg >= KG_EPS
    val priceUp = hasPrev && dPrice >= PRICE_EPS
    val carrierChanged = r.carrier.isNotBlank() && r.prevCarrier.isNotBlank() && r.carrier != r.prevCarrier
    val verdict = when {
        !hasPrev -> Verdict.NO_PREV
        carrierChanged -> Verdict.CARRIER
        kgUp && priceUp && dRate >= RATE_EPS -> Verdict.KG_AND_RATE_UP
        kgUp -> Verdict.KG_UP
        priceUp && kgKnown -> Verdict.RATE_UP
        priceUp -> Verdict.PRICE_UP
        (kgKnown && dKg <= -KG_EPS) || dPrice <= -PRICE_EPS -> Verdict.BETTER
        else -> Verdict.SAME
    }
}

private fun verdictText(v: Verdict): String = when (v) {
    Verdict.NO_PREV -> tr("admin_sr_v_no_prev")
    Verdict.CARRIER -> tr("admin_sr_v_carrier")
    Verdict.KG_AND_RATE_UP -> tr("admin_sr_v_kg_rate_up")
    Verdict.KG_UP -> tr("admin_sr_v_kg_up")
    Verdict.RATE_UP -> tr("admin_sr_v_rate_up")
    Verdict.PRICE_UP -> tr("admin_sr_v_price_up")
    Verdict.BETTER -> tr("admin_sr_v_better")
    Verdict.SAME -> tr("admin_sr_v_same")
}

private fun signed(v: Double, prefix: String = ""): String = (if (v >= 0) "+" else "−") + prefix + abs(v).money()
private fun signedPct(v: Double): String = (if (v >= 0) "+" else "−") + (round(abs(v) * 1000) / 10).toString() + "%"
private fun carrierName(slug: String): String = if (slug.isBlank()) "—" else carrierLabel(slug)
private fun ddMm(date: String): String = isoDayOf(date).let { if (it.length >= 10) "${it.substring(8, 10)}.${it.substring(5, 7)}" else date }

@Composable
internal fun rememberOpenShippingReports(): MutableState<List<ShippingReport>> {
    val reports = remember { mutableStateOf<List<ShippingReport>>(emptyList()) }
    LaunchedEffect(Unit) { reports.value = fsLoadOpenShippingReports() }
    return reports
}

/** "12 shipments · 3 dearer": the report card's one-line description. */
internal fun shippingReportSummary(reports: List<ShippingReport>): String {
    val rows = reports.flatMap { it.rows }.map(::Cmp)
    val dearer = rows.count { it.hasPrev && !it.carrierChanged && it.priceUp }
    return "${rows.size} ${tr("admin_sr_shipments")}" + if (dearer > 0) " · $dearer ${tr("admin_ot_report_dearer")}" else ""
}

@Composable
internal fun ShippingReportBody(reports: MutableState<List<ShippingReport>>) {
    if (reports.value.isEmpty()) {
        Div({ style { property("padding", "14px 16px"); property("font-size", "13px"); property("color", P.sub) } }) { Text(tr("admin_ot_report_empty")) }
        return
    }
    fun verdictColor(v: Verdict) = when (v) {
        Verdict.KG_AND_RATE_UP, Verdict.RATE_UP -> P.risk
        Verdict.KG_UP, Verdict.PRICE_UP -> P.warn
        Verdict.CARRIER -> P.info
        Verdict.BETTER -> P.ok
        Verdict.NO_PREV, Verdict.SAME -> P.sub
    }
    val rows = reports.value.flatMap { it.rows }.map(::Cmp).sortedByDescending { it.verdict.severity }
    val comparable = rows.filter { it.hasPrev && !it.carrierChanged }
    val kgUpCount = comparable.count { it.kgUp }
    val priceUpCount = comparable.count { it.priceUp }
    val noPrevCount = rows.count { !it.hasPrev }

    fun close() {
        val closing = reports.value
        reports.value = emptyList()
        MainScope().launch {
            closing.forEach { r ->
                try { fsSaveShippingReport(r.copy(dismissed = true)) } catch (e: Throwable) { console.error("shipping report ${r.id}: ${e.message}") }
            }
        }
    }

    fun td(color: String, bold: Boolean = false, wrap: Boolean = false, truncate: Boolean = false, title: String = ""):
        org.jetbrains.compose.web.attributes.AttrsScope<org.w3c.dom.HTMLTableCellElement>.() -> Unit = {
        style {
            property("padding", "8px 10px"); property("color", color); property("vertical-align", "top")
            property("white-space", if (wrap) "normal" else "nowrap")
            if (wrap) property("min-width", "160px")
            if (truncate) { property("max-width", "150px"); property("overflow", "hidden"); property("text-overflow", "ellipsis") }
            if (bold) property("font-weight", "600")
        }
        if (title.isNotEmpty()) attr("title", title)
    }

    @Composable
    fun Delta(label: String, color: String) { Span({ style { property("margin-left", "6px"); property("font-weight", "700"); property("color", color) } }) { Text(label) } }

    @Composable
    fun Chip(label: String, color: String) {
        Span({ style { property("font-size", "11px"); property("font-weight", "700"); property("color", color); property("background", P.head); property("padding", "3px 10px"); property("border-radius", "999px"); property("white-space", "nowrap") } }) { Text(label) }
    }

    Div({ style { property("padding", "10px 16px"); property("display", "flex"); property("flex-wrap", "wrap"); property("align-items", "center"); property("justify-content", "space-between"); property("gap", "8px 10px"); property("border-bottom", "1px solid ${P.border}") } }) {
        Div({ style { property("display", "flex"); property("flex-wrap", "wrap"); property("align-items", "center"); property("gap", "8px") } }) {
            Span({ style { property("font-size", "12.5px"); property("font-weight", "600") } }) {
                Text(if (reports.value.size > 1) "${reports.value.first().createdAt} → ${reports.value.last().createdAt} (${reports.value.size})" else reports.value.last().createdAt)
            }
            Chip("${rows.size} ${tr("admin_sr_shipments")} · ${tr("admin_sr_total")} \$${rows.sumOf { it.r.price }.money()}", P.sub)
            if (kgUpCount > 0) Chip("${tr("admin_sr_chip_kg_up")} $kgUpCount", P.warn)
            if (priceUpCount > 0) Chip("${tr("admin_sr_chip_price_up")} $priceUpCount", P.risk)
            if (noPrevCount > 0) Chip("${tr("admin_sr_chip_no_prev")} $noPrevCount", P.sub)
        }
        OrdersButton(tr("admin_sr_close"), kind = OrdersButtonKind.Primary) { close() }
    }
    Div({ style { property("padding", "10px 16px 0"); property("font-size", "11.5px"); property("color", P.sub) } }) { Text(tr("admin_sr_hint")) }
    Div({ style { property("overflow-x", "auto"); property("overflow-y", "auto"); property("max-height", "60vh"); property("margin-top", "6px") } }) {
        Table({ style { property("width", "100%"); property("border-collapse", "collapse"); property("font-size", "12px") } }) {
            Thead {
                Tr {
                    listOf("admin_col_receiver", "admin_sr_col_product", "admin_cr_col_country", "admin_sr_col_carrier", "admin_sr_col_prev",
                        "admin_sr_col_kgdesi", "admin_sr_col_price", "admin_sr_col_rate", "admin_sr_col_note").forEach { h ->
                        Th({ style { property("padding", "8px 10px"); property("text-align", "left"); property("font-size", "11px"); property("font-weight", "600"); property("color", P.sub); property("white-space", "nowrap"); property("position", "sticky"); property("top", "0"); property("background", P.surface) } }) { Text(tr(h)) }
                    }
                }
            }
            Tbody {
                rows.forEach { c ->
                    val r = c.r
                    Tr({ style { property("border-top", "1px solid ${P.border}") } }) {
                        Td(td(P.text, bold = true, truncate = true, title = r.receiver)) { Text(r.receiver) }
                        val product = r.sku + (if (r.option.isNotBlank()) " · ${r.option}" else "") + (if (r.qty > 1) " ×${r.qty}" else "")
                        Td(td(P.text, truncate = true, title = product)) { Text(product) }
                        Td(td(P.text)) { Text(r.country.ifBlank { "—" }) }
                        Td(td(if (c.carrierChanged) P.info else P.text)) { Text(if (c.carrierChanged) "${carrierName(r.prevCarrier)} → ${carrierName(r.carrier)}" else carrierName(r.carrier)) }
                        Td(td(P.sub, truncate = true, title = r.prevReceiver)) { Text(if (c.hasPrev) "${ddMm(r.prevShipDate)} · ${r.prevReceiver}" else "—") }
                        Td(td(P.text)) {
                            if (c.kgKnown) { Text("${r.prevKgDesi.money()} → ${r.kgDesi.money()}"); if (abs(c.dKg) >= KG_EPS) Delta(signed(c.dKg), if (c.dKg > 0) P.warn else P.ok) }
                            else Text(if (r.kgDesi > 0.0) r.kgDesi.money() else "—")
                        }
                        Td(td(P.text)) {
                            if (c.hasPrev) { Text("\$${r.prevPrice.money()} → \$${r.price.money()}"); if (abs(c.dPrice) >= PRICE_EPS) Delta(signed(c.dPrice, "$"), if (c.dPrice > 0) P.risk else P.ok) }
                            else Text("\$${r.price.money()}")
                        }
                        Td(td(P.text)) {
                            if (c.kgKnown && c.prevRate > 0.0) { Text("\$${c.prevRate.money()} → \$${c.rate.money()}"); if (abs(c.dRate) >= RATE_EPS) Delta(signedPct(c.dRate), if (c.dRate > 0) P.risk else P.ok) }
                            else Text(if (c.rate > 0.0) "\$${c.rate.money()}" else "—")
                        }
                        Td(td(verdictColor(c.verdict), bold = c.verdict.severity >= 2, wrap = true)) { Text(verdictText(c.verdict)) }
                    }
                }
            }
        }
    }
}
