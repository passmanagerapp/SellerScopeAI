package com.orderpanel.pages.admin

import androidx.compose.runtime.Composable
import com.orderpanel.strings.tr
import org.jetbrains.compose.web.dom.Button
import org.jetbrains.compose.web.dom.Span
import org.jetbrains.compose.web.dom.Text
import kotlin.js.Date
import kotlin.math.roundToLong

// Shared pieces of the Orders tab (port of AhrarWood's AdminOrdersUi.kt): the ledger
// (AdminOrdersLedger.kt), the order drawer (AdminOrderDrawer.kt) and the Today section all read the same
// palette and the same idea of where an order stands. SellerScope's panel is dark-only.

/** One plain system face for the whole Orders tab, headings, figures and tracking numbers alike. */
internal const val ORDERS_FONT = "system-ui, -apple-system, 'Segoe UI', Roboto, Arial, sans-serif"

/** SellerScope's neutral dark palette; the `c*` profit-bar colours keep AhrarWood's validated order. */
internal object OrdersPalette {
    const val surface = ADM_SURFACE
    const val head = "#222222"
    const val text = ADM_TEXT
    const val sub = ADM_SUB
    const val border = ADM_BORDER
    const val strong = "rgba(255,255,255,0.22)"
    const val input = "#111111"
    const val accent = "#d1d5db"
    const val ink = "#0d0d0d"
    const val ok = "#34d399"
    const val warn = "#fbbf24"
    const val warnBg = "rgba(251,191,36,0.14)"
    const val risk = "#f87171"
    const val riskBg = "rgba(248,113,113,0.14)"
    const val info = "#60a5fa"
    const val infoBg = "rgba(96,165,250,0.14)"
    const val cNet = "#C2762A"
    const val cShip = "#1FA3C4"
    const val cProd = "#AE840F"
    const val cTar = "#C066A2"
    const val onShip = "#06181D"
    /** Neutral bar for a cost that is not one of the chart's series (the analytics waterfall). */
    const val cost = "#857A6A"
    const val track = "#2F2A22"
    const val hatch = "repeating-linear-gradient(135deg,#C2762A 0 2px,transparent 2px 5px)"
}

internal typealias P = OrdersPalette

/** Where an order stands. Finer than `status`: "Processing" splits on whether a label exists yet. */
internal enum class OrderStage { NeedsLabel, Packed, Transit, Delivered, Epp }

/** A manual entry has no labelCarrier, so its tracking number is what says it left the bench. */
internal fun hasLabel(o: AdminOrder): Boolean =
    o.labelCarrier.isNotEmpty() || (o.source != "api" && o.trackingNumber.isNotEmpty())

internal fun orderStage(o: AdminOrder): OrderStage = when {
    o.isEpp -> OrderStage.Epp
    o.status == "Delivered" -> OrderStage.Delivered
    o.status == "Shipped" -> OrderStage.Transit
    hasLabel(o) -> OrderStage.Packed
    else -> OrderStage.NeedsLabel
}

internal fun stageLabel(s: OrderStage): String = when (s) {
    OrderStage.NeedsLabel -> tr("admin_ol_stage_needs_label")
    OrderStage.Packed -> tr("admin_ol_stage_packed")
    OrderStage.Transit -> tr("admin_ol_stage_transit")
    OrderStage.Delivered -> tr("admin_ol_stage_delivered")
    OrderStage.Epp -> tr("admin_flag_epp")
}

internal fun stageColor(s: OrderStage): String = when (s) {
    OrderStage.NeedsLabel -> P.warn
    OrderStage.Packed -> P.info
    OrderStage.Transit -> P.accent
    OrderStage.Delivered -> P.ok
    OrderStage.Epp -> P.warn
}

/** The three steps of the row's progress bar: label, in transit, delivered (no marketplace push here). */
internal fun orderSteps(o: AdminOrder): List<Boolean> {
    val left = o.status == "Shipped" || o.status == "Delivered"
    return listOf(hasLabel(o) || left, left, o.status == "Delivered")
}

/** Readable name of a ShipEntegra special service ("shipentegra-express" → "Express"). */
internal fun carrierLabel(c: String): String = when (c) {
    "shipentegra-express" -> "Express"
    "shipentegra-smart-express" -> "Smart Express"
    "shipentegra-eco" -> "Eco"
    "shipentegra-amerika-eko-plus" -> "Amerika Eko+"
    "shipentegra-ingiltere-eko-plus" -> "İngiltere Eko+"
    "shipentegra-worldwide-standard" -> "Worldwide Standard"
    "shipentegra-ups-ekspress" -> "UPS Ekspress"
    "shipentegra-widect" -> "Widect"
    "shipentegra-karayolu" -> "Karayolu"
    "shipentegra-fedex" -> "FedEx"
    "shipentegra-expedited" -> "Expedited"
    else -> c.removePrefix("shipentegra-")
}

internal fun carrierOf(o: AdminOrder): String =
    if (o.labelCarrier.isNotEmpty()) carrierLabel(o.labelCarrier) else o.cargoCompany

/** "FedEx …5581", or an empty string for an order with no tracking number yet. */
internal fun shortTracking(o: AdminOrder): String =
    if (o.trackingNumber.isEmpty()) "" else "${carrierOf(o)} …${o.trackingNumber.takeLast(4)}"

/** No price on the row yet: the net shown is what's left before shipping, so it can only go down. */
internal fun isUnpriced(o: AdminOrder): Boolean = o.shippingCost == 0.0

/** The buyer's variant choice, else the first item's option values. */
internal fun displayPurchaseOption(o: AdminOrder): String =
    o.purchaseOption.ifBlank { o.items.firstOrNull()?.options?.joinToString(" · ") { it.value }.orEmpty() }

internal fun Double.money(): String {
    val cents = (this * 100).roundToLong()
    val sign = if (cents < 0) "-" else ""
    val a = kotlin.math.abs(cents)
    return "$sign${a / 100}.${(a % 100).toString().padStart(2, '0')}"
}

/** Regional-indicator flag for an ISO code, a neutral globe when there is none. */
internal fun countryFlag(code: String, bucket: String): String {
    val c = code.trim().uppercase().ifEmpty {
        when (bucket) { "US", "USA" -> "US"; "UK" -> "GB"; "Canada" -> "CA"; else -> "" }
    }
    if (c.length != 2 || !c.all { it in 'A'..'Z' }) return "🌐"
    return c.map { ch -> js("String.fromCodePoint")(0x1F1E6 + (ch - 'A')) as String }.joinToString("")
}

// ── Dates (either stored shape, ADR-0006) ────────────────────────────────────

/** yyyy-MM-dd of an order date in either shape, or "" when unparseable. */
internal fun isoDayOf(date: String): String {
    val s = date.trim()
    if (s.length >= 10 && s.substring(0, 10).matches(Regex("\\d{4}-\\d{2}-\\d{2}"))) return s.take(10)
    val p = normalizeCsvDate(s).split("/")
    if (p.size != 3) return ""
    return "20${p[2].trim()}-${p[0].padStart(2, '0')}-${p[1].padStart(2, '0')}"
}

internal fun todayKey(): String {
    val d = Date()
    return "${d.getFullYear()}-${(d.getMonth() + 1).toString().padStart(2, '0')}-${d.getDate().toString().padStart(2, '0')}"
}

private fun parseIso(iso: String): Date? {
    val parts = iso.take(10).split("-")
    if (parts.size != 3) return null
    val y = parts[0].toIntOrNull() ?: return null
    val m = parts[1].toIntOrNull() ?: return null
    val d = parts[2].toIntOrNull() ?: return null
    return Date(y, m - 1, d)
}

/** Whole days from [fromIso] to [toIso], or null when either is unparseable. */
internal fun daysBetweenIso(fromIso: String, toIso: String): Int? {
    val a = parseIso(isoDayOf(fromIso)) ?: return null
    val b = parseIso(isoDayOf(toIso)) ?: return null
    return ((b.getTime() - a.getTime()) / 86_400_000.0).let { kotlin.math.round(it).toInt() }
}

/** Month name by Date.getMonth() index (0 = January). */
internal fun monthName(i: Int): String = tr("admin_month_" + (i + 1).toString().padStart(2, '0'))

internal fun weekdayName(day: Int): String = tr("admin_weekday_$day")

/** "2026-11-05" → "5 Kas". */
internal fun shortDate(date: String): String {
    val d = parseIso(isoDayOf(date)) ?: return date
    return "${d.getDate()} ${monthName(d.getMonth()).take(3)}"
}

/** "2026-11-05" → "5 Kasım Perşembe": the ledger's day heading. */
internal fun dayTitle(iso: String): String {
    val d = parseIso(iso) ?: return iso
    return "${d.getDate()} ${monthName(d.getMonth())} ${weekdayName(d.getDay())}"
}

/** "2026-10" → "Ekim 2026". */
internal fun monthTitle(monthKey: String): String {
    if (monthKey == "all") return tr("admin_ol_all_months")
    val m = monthKey.drop(5).take(2).toIntOrNull() ?: return monthKey
    return if (m in 1..12) "${monthName(m - 1)} ${monthKey.take(4)}" else monthKey
}

/** "Cuma, 6 Kasım · 12:40": the Today section's dateline. */
internal fun nowTitle(nowMs: Double): String {
    val d = Date(nowMs)
    val hh = d.getHours().toString().padStart(2, '0')
    val mm = d.getMinutes().toString().padStart(2, '0')
    return "${weekdayName(d.getDay())}, ${d.getDate()} ${monthName(d.getMonth())} · $hh:$mm"
}

/** Whole days an order has been waiting, counted from its order date. */
internal fun waitingDays(o: AdminOrder): Int = daysBetweenIso(o.orderDate, todayKey())?.coerceAtLeast(0) ?: 0

// ── Small components ─────────────────────────────────────────────────────────

internal enum class OrdersButtonKind { Primary, Outline, Ghost, Danger }

@Composable
internal fun OrdersButton(
    label: String,
    kind: OrdersButtonKind = OrdersButtonKind.Outline,
    minHeight: String = "38px",
    enabled: Boolean = true,
    title: String = "",
    action: () -> Unit,
) {
    Button({
        if (!enabled) attr("disabled", "")
        if (title.isNotEmpty()) attr("title", title)
        style {
            property("min-height", minHeight); property("padding", "0 13px"); property("border-radius", "8px")
            property("font-family", "inherit"); property("font-size", "12.5px"); property("font-weight", "600")
            property("white-space", "nowrap"); property("cursor", if (enabled) "pointer" else "default")
            if (!enabled) property("opacity", "0.6")
            when (kind) {
                OrdersButtonKind.Primary -> { property("background", P.accent); property("color", P.ink); property("border", "1px solid ${P.accent}") }
                OrdersButtonKind.Outline -> { property("background", "transparent"); property("color", P.text); property("border", "1px solid ${P.strong}") }
                OrdersButtonKind.Ghost -> { property("background", "transparent"); property("color", P.sub); property("border", "1px solid ${P.border}") }
                OrdersButtonKind.Danger -> { property("background", "transparent"); property("color", P.risk); property("border", "1px solid ${P.border}") }
            }
        }
        onClick { it.stopPropagation(); action() }
    }) { Text(label) }
}

/** Small tag next to a name, e.g. the AD or refund marker. */
@Composable
internal fun OrdersBadge(label: String, color: String, background: String, title: String = "") {
    Span({
        if (title.isNotEmpty()) attr("title", title)
        style {
            property("font-size", "10.5px"); property("font-weight", "700"); property("color", color)
            property("background", background); property("border-radius", "4px"); property("padding", "0 5px")
            property("white-space", "nowrap"); property("line-height", "1.5")
        }
    }) { Text(label) }
}
