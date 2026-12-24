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

import kotlin.math.pow
import kotlinx.coroutines.await
import kotlinx.serialization.json.Json


// Same distinct palette DistributionChart/AdminColorAnalyticsTab use, reused for visual consistency.
private val countryPalette = listOf("#2563eb", "#3b82f6", "#10b981", "#f59e0b", "#ef4444", "#f97316", "#8b5cf6", "#ec4899", "#14b8a6", "#84cc16")

/** ISO 3166-1 alpha-2 → flag emoji (regional indicator symbols); "" for anything that isn't exactly 2 letters. */
private fun caFlagEmoji(iso2: String): String {
    val code = iso2.trim().uppercase()
    if (code.length != 2 || code.any { it !in 'A'..'Z' }) return ""
    val sb = StringBuilder()
    for (c in code) {
        val codePoint = 0x1F1E6 + (c - 'A') - 0x10000
        sb.append((0xD800 + (codePoint shr 10)).toChar())
        sb.append((0xDC00 + (codePoint and 0x3FF)).toChar())
    }
    return sb.toString()
}

/**
 * Independent of the color-usage analytics tool (own endpoint, own persisted Firestore doc, own
 * one-time-only "Analiz Et" gating) — see AdminColorAnalyticsTab.kt, whose structure this mirrors:
 * scans all of ShipEntegra order history for destination-country counts per year, once the result
 * exists (just computed or loaded from Firestore on mount) the button is gone for good, and results
 * render as an interactive donut + legend (percentage and count), one year at a time via a selector.
 *
 * Body-only (no outer page padding/title) — rendered inside the single "Analitik" tab alongside
 * [AdminColorAnalyticsBody] by AdminAnalyticsTab.kt.
 */
@Composable
internal fun AdminCountryAnalyticsBody(
    countryAnalytics: MutableState<CountryAnalyticsResult?>,
    isUpdating: Boolean, updateError: String, canUpdate: Boolean, nextUpdateLabel: String, isPageLoading: Boolean, onUpdateClick: () -> Unit,
    isDark: Boolean, surface: String, border: String, text: String, sub: String
) {
    val accent     = if (isDark) "#C79364" else "#7C5738"
    val accentInk  = if (isDark) "#231A10" else "#FBF6EE"
    val ok         = if (isDark) "#7AC79A" else "#2F8F5B"
    val risk       = if (isDark) "#E88070" else "#C24B3F"
    val disabledBg = if (isDark) "#413A2F" else "#D3CABA"


    val result = countryAnalytics.value
    if (result == null) {
            Div({
                style {
                    property("background", surface); property("border-radius", "12px")
                    property("border", "1px solid $border"); property("overflow", "hidden")
                }
            }) {
                Div({
                    style {
                        property("padding", "12px 18px"); property("border-bottom", "1px solid $border")
                    }
                }) {
                    Div({ style { property("font-size", "10.5px"); property("font-weight", "700"); property("letter-spacing", "0.07em"); property("text-transform", "uppercase"); property("color", sub) } }) {
                        Text(tr("admin_country_analytics_card_title"))
                    }
                }
                Div({
                    style {
                        property("padding", "16px 20px")
                        property("display", "flex"); property("flex-direction", "column"); property("gap", "14px")
                    }
                }) {
                    Div({ style { property("font-size", "12px"); property("color", sub); property("line-height", "1.5") } }) {
                        Text(tr("admin_country_analytics_desc"))
                    }
                    Div({ style { property("display", "flex"); property("align-items", "center"); property("gap", "10px") } }) {
                        Button({
                            style {
                                val disabled = isUpdating || isPageLoading
                                property("background", if (disabled) disabledBg else accent); property("color", accentInk)
                                property("border", "none"); property("border-radius", "7px"); property("padding", "9px 18px")
                                property("font-size", "13px"); property("font-weight", "700"); property("cursor", if (disabled) "not-allowed" else "pointer")
                                property("font-family", "inherit")
                            }
                            onClick { if (!isUpdating && !isPageLoading) onUpdateClick() }
                        }) { Text(if (isPageLoading) tr("admin_analytics_loading") else if (isUpdating) tr("admin_country_analytics_analyzing") else tr("admin_country_analytics_button")) }
                        if (isUpdating) {
                            Div({
                                style {
                                    property("width", "16px"); property("height", "16px")
                                    property("border", "2px solid ${if (isDark) "rgba(199,147,100,0.25)" else "rgba(124,87,56,0.25)"}"); property("border-top-color", accent)
                                    property("border-radius", "50%"); property("animation", "adminSpin 0.75s linear infinite")
                                }
                            }) {}
                        }
                    }
                    if (updateError.isNotEmpty()) {
                        Div({ style { property("font-size", "12px"); property("color", risk); property("font-weight", "600") } }) {
                            Text(updateError)
                        }
                    }
                }
            }
    } else {
        CountryAnalyticsResultView(countryAnalytics, isUpdating, updateError, canUpdate, nextUpdateLabel, isPageLoading, onUpdateClick, isDark, surface, border, text, sub)
    }
}

@Composable
private fun CountryAnalyticsResultView(
    countryAnalytics: MutableState<CountryAnalyticsResult?>,
    isUpdating: Boolean, updateError: String, canUpdate: Boolean, nextUpdateLabel: String, isPageLoading: Boolean, onUpdateClick: () -> Unit,
    isDark: Boolean, surface: String, border: String, text: String, sub: String
) {
    val accent     = if (isDark) "#C79364" else "#7C5738"
    val accentInk  = if (isDark) "#231A10" else "#FBF6EE"
    val ok         = if (isDark) "#7AC79A" else "#2F8F5B"
    val risk       = if (isDark) "#E88070" else "#C24B3F"
    val disabledBg = if (isDark) "#413A2F" else "#D3CABA"

    val result = countryAnalytics.value ?: return
    val years = result.years.sortedByDescending { it.year }
    // null == "Tümü" (all years combined) — the default, and always the first dropdown option.
    var selectedYear by remember(result) { mutableStateOf<Int?>(null) }
    val displayCountries: List<CountryCount> = if (selectedYear == null) {
        val combined = LinkedHashMap<String, Int>()
        years.forEach { y -> y.countries.forEach { c -> combined[c.value] = (combined[c.value] ?: 0) + c.count } }
        combined.map { (value, count) -> CountryCount(value, count) }
    } else {
        years.firstOrNull { it.year == selectedYear }?.countries ?: emptyList()
    }

    data class Slice(val code: String, val label: String, val count: Int, val color: String)

    fun buildGradient(slices: List<Slice>, total: Int): String {
        if (total == 0) return "#e5e7eb"
        var cum = 0.0
        return buildString {
            append("conic-gradient(")
            slices.forEachIndexed { i, s ->
                val pct = s.count.toDouble() / total * 100.0
                if (i > 0) append(", ")
                val start = (cum * 10).toLong().toDouble() / 10
                val end   = ((cum + pct) * 10).toLong().toDouble() / 10
                append("${s.color} ${start}% ${end}%")
                cum += pct
            }
            append(")")
        }
    }

    fun buildBounds(slices: List<Slice>, total: Int): List<Pair<Double, Double>> {
        if (total == 0) return emptyList()
        var c = 0.0
        return slices.map { s ->
            val deg = s.count.toDouble() / total * 360.0
            val start = c; c += deg; start to c
        }
    }

    var hoveredIdx by remember(selectedYear) { mutableStateOf<Int?>(null) }

    Div({
        style {
            property("background", surface); property("border-radius", "12px")
            property("border", "1px solid $border"); property("overflow", "hidden")
        }
    }) {
        // Header
        Div({
            style {
                property("padding", "12px 18px"); property("border-bottom", "1px solid $border")
                property("display", "flex"); property("align-items", "center"); property("justify-content", "space-between"); property("flex-wrap", "wrap"); property("gap", "8px")
            }
        }) {
            Div({ style { property("display", "flex"); property("align-items", "center"); property("gap", "10px") } }) {
                Div({ style { property("font-size", "10.5px"); property("font-weight", "700"); property("letter-spacing", "0.07em"); property("text-transform", "uppercase"); property("color", sub) } }) {
                    Text(tr("admin_country_analytics_card_title"))
                }
                Div({ style { property("font-size", "11px"); property("color", ok); property("font-weight", "600") } }) {
                    Text("✓ ${result.pagesScanned} ${tr("admin_country_analytics_pages_suffix")} · ${result.ordersScanned} ${tr("admin_country_analytics_orders_scanned")}")
                }
            }
            Div({ style { property("display", "flex"); property("align-items", "center"); property("gap", "10px") } }) {
                Div({ style { property("display", "flex"); property("flex-direction", "column"); property("align-items", "flex-end"); property("gap", "2px") } }) {
                    Button({
                        style {
                            val disabled = isUpdating || !canUpdate
                            property("background", if (isUpdating) disabledBg else if (canUpdate) accent else "transparent")
                            property("color", if (isUpdating) sub else if (canUpdate) accentInk else sub)
                            property("border", if (canUpdate || isUpdating) "none" else "1px solid $border")
                            property("border-radius", "7px"); property("padding", "6px 14px")
                            property("font-size", "12px"); property("font-weight", "700"); property("cursor", if (disabled) "not-allowed" else "pointer")
                            property("font-family", "inherit")
                        }
                        attr("title", if (canUpdate) "" else "${tr("admin_country_analytics_next_update")} $nextUpdateLabel")
                        onClick { onUpdateClick() }
                    }) { Text(if (isPageLoading) tr("admin_analytics_loading") else if (isUpdating) tr("admin_country_analytics_analyzing") else tr("admin_country_analytics_update_button")) }
                    if (!canUpdate && !isPageLoading) {
                        Div({ style { property("font-size", "10px"); property("color", sub) } }) {
                            Text("${tr("admin_country_analytics_next_update")} $nextUpdateLabel")
                        }
                    }
                }
                if (years.isNotEmpty()) {
                    Select({
                        onInput { e -> selectedYear = (e.target.asDynamic().value as String).toIntOrNull() }
                        style {
                            property("padding", "4px 10px"); property("font-size", "12px"); property("font-weight", "600")
                            property("background", if (isDark) "rgba(199,147,100,0.10)" else "rgba(124,87,56,0.08)")
                            property("color", sub); property("border", "1px solid $border"); property("border-radius", "999px")
                            property("cursor", "pointer"); property("outline", "none"); property("font-family", "inherit")
                        }
                    }) {
                        Option("all", { value("all"); if (selectedYear == null) attr("selected", "selected") }) { Text(tr("admin_country_analytics_all_years")) }
                        years.forEach { y ->
                            Option(y.year.toString(), { value(y.year.toString()); if (y.year == selectedYear) attr("selected", "selected") }) { Text(y.year.toString()) }
                        }
                    }
                }
            }
        }
        if (updateError.isNotEmpty()) {
            Div({ style { property("padding", "8px 20px 0"); property("font-size", "12px"); property("color", risk); property("font-weight", "600") } }) {
                Text(updateError)
            }
        }

        if (displayCountries.isEmpty()) {
            Div({ style { property("padding", "40px 20px"); property("text-align", "center"); property("color", sub); property("font-size", "13px") } }) {
                Text(tr("admin_country_analytics_empty"))
            }
        } else {
            val sorted = displayCountries.sortedByDescending { it.count }
            val top = sorted.take(countryPalette.size - 1)
            val otherCount = sorted.drop(countryPalette.size - 1).sumOf { it.count }
            val slices = top.mapIndexed { i, c -> Slice(c.value, "${caFlagEmoji(c.value)} ${c.value}".trim(), c.count, countryPalette[i]) } +
                (if (otherCount > 0) listOf(Slice("", tr("admin_dist_other"), otherCount, if (isDark) "#7D7264" else "#8C8172")) else emptyList())
            val total = slices.sumOf { it.count }

            val gradient = buildGradient(slices, total)
            val bounds = buildBounds(slices, total)

            Div({
                style {
                    property("padding", "22px 28px")
                    property("display", "flex"); property("align-items", "center"); property("gap", "28px"); property("flex-wrap", "wrap")
                }
            }) {
                // Donut
                Div({
                    style {
                        property("position", "relative"); property("width", "170px"); property("height", "170px")
                        property("flex-shrink", "0"); property("cursor", "crosshair")
                        property("animation", "adminDonutIn 0.6s cubic-bezier(0.34, 1.56, 0.64, 1) both")
                    }
                    onMouseMove { e ->
                        val r = 85.0
                        val dx = e.offsetX - r; val dy = e.offsetY - r
                        val dist = kotlin.math.sqrt(dx * dx + dy * dy)
                        if (dist in (r * 0.29)..r) {
                            var angle = kotlin.math.atan2(dy, dx) * 180.0 / kotlin.math.PI + 90.0
                            if (angle < 0) angle += 360.0
                            hoveredIdx = bounds.indexOfFirst { (s, e2) -> angle >= s && angle < e2 }.takeIf { it >= 0 }
                        } else hoveredIdx = null
                    }
                    onMouseLeave { hoveredIdx = null }
                }) {
                    Div({ style { property("width", "100%"); property("height", "100%"); property("border-radius", "50%"); property("background", gradient) } }) {}
                    Div({
                        style {
                            property("position", "absolute"); property("top", "50%"); property("left", "50%")
                            property("transform", "translate(-50%,-50%)"); property("width", "58%"); property("height", "58%")
                            property("border-radius", "50%"); property("background", surface)
                            property("display", "flex"); property("flex-direction", "column")
                            property("align-items", "center"); property("justify-content", "center")
                            property("text-align", "center"); property("pointer-events", "none")
                        }
                    }) {
                        if (hoveredIdx != null) {
                            val s = slices[hoveredIdx!!]
                            val pct = s.count.toDouble() / total * 100.0
                            Div({ style { property("font-size", "9px"); property("font-weight", "700"); property("color", s.color); property("text-transform", "uppercase"); property("letter-spacing", "0.04em"); property("max-width", "80px"); property("overflow", "hidden"); property("text-overflow", "ellipsis"); property("white-space", "nowrap") } }) { Text(s.label) }
                            Div({ style { property("font-size", "15px"); property("font-weight", "800"); property("color", text); property("line-height", "1.2") } }) { Text(s.count.toString()) }
                            Div({ style { property("font-size", "11px"); property("font-weight", "700"); property("color", s.color) } }) { Text("${(pct * 10).toLong().toDouble() / 10}%") }
                        } else {
                            Div({ style { property("font-size", "9px"); property("font-weight", "600"); property("color", sub); property("text-transform", "uppercase"); property("letter-spacing", "0.04em") } }) { Text(tr("admin_dist_total")) }
                            Div({ style { property("font-size", "16px"); property("font-weight", "800"); property("color", text) } }) { Text(total.toString()) }
                        }
                    }
                }
                // Legend
                Div({ style { property("display", "flex"); property("flex-direction", "column"); property("gap", "10px"); property("flex", "1"); property("min-width", "220px") } }) {
                    slices.forEach { s ->
                        val pct = s.count.toDouble() / total * 100.0
                        val pctStr = "${(pct * 10).toLong().toDouble() / 10}%"
                        Div({ style { property("display", "flex"); property("align-items", "center"); property("gap", "8px") } }) {
                            Div({ style { property("width", "10px"); property("height", "10px"); property("border-radius", "2px"); property("background", s.color); property("flex-shrink", "0") } }) {}
                            Div({ style { property("flex", "1") } }) {
                                Div({ style { property("display", "flex"); property("justify-content", "space-between"); property("align-items", "center"); property("margin-bottom", "3px") } }) {
                                    Span({ style { property("font-size", "12px"); property("font-weight", "600"); property("color", text) } }) { Text(s.label) }
                                    Div({ style { property("display", "flex"); property("gap", "6px"); property("align-items", "center") } }) {
                                        Span({ style { property("font-size", "11px"); property("font-weight", "700"); property("color", s.color) } }) { Text(pctStr) }
                                        Span({ style { property("font-size", "11px"); property("color", sub) } }) { Text("${s.count} ${tr("admin_country_analytics_orders_suffix")}") }
                                    }
                                }
                                Div({ style { property("height", "4px"); property("border-radius", "999px"); property("background", border); property("overflow", "hidden") } }) {
                                    Div({ style { property("height", "100%"); property("border-radius", "999px"); property("background", s.color); property("width", pctStr); property("transform-origin", "left center"); property("animation", "adminBarGrow 0.7s cubic-bezier(0.4,0,0.2,1) 0.3s both") } }) {}
                                }
                            }
                        }
                    }
                }
            }
        }
    }

    // "Yıllık" (null) sums every country per year, same as the main donut above; a specific month
    // (1-12) instead compares just that calendar month's order count across years — needs the
    // (year, month) tally the backend added alongside the country tally (see AdminCountryAnalytics.kt).
    var selectedMonth by remember { mutableStateOf<Int?>(null) }
    var hoveredYear by remember { mutableStateOf<Int?>(null) }
    val monthNames = listOf(
        tr("month_jan"), tr("month_feb"), tr("month_mar"), tr("month_apr"),
        tr("month_may"), tr("month_jun"), tr("month_jul"), tr("month_aug"),
        tr("month_sep"), tr("month_oct"), tr("month_nov"), tr("month_dec")
    )
    val yearlyTotals = if (selectedMonth == null) {
        result.years.filter { it.countries.isNotEmpty() }
            .sortedBy { it.year }
            .map { it.year to it.countries.sumOf { c -> c.count } }
    } else {
        result.years.filter { it.monthly.isNotEmpty() }
            .sortedBy { it.year }
            .map { it.year to (it.monthly.firstOrNull { m -> m.month == selectedMonth }?.count ?: 0) }
    }
    Div({
            style {
                property("background", surface); property("border-radius", "12px")
                property("border", "1px solid $border"); property("overflow", "hidden")
            }
        }) {
            Div({
                style {
                    property("padding", "12px 18px"); property("border-bottom", "1px solid $border")
                    property("display", "flex"); property("align-items", "center"); property("justify-content", "space-between"); property("flex-wrap", "wrap"); property("gap", "8px")
                }
            }) {
                Div({ style { property("font-size", "10.5px"); property("font-weight", "700"); property("letter-spacing", "0.07em"); property("text-transform", "uppercase"); property("color", sub) } }) {
                    Text(tr("admin_country_analytics_yearly_title"))
                }
                Select({
                    onInput { e -> selectedMonth = (e.target.asDynamic().value as String).toIntOrNull() }
                    style {
                        property("padding", "4px 10px"); property("font-size", "12px"); property("font-weight", "600")
                        property("background", if (isDark) "rgba(199,147,100,0.10)" else "rgba(124,87,56,0.08)")
                        property("color", sub); property("border", "1px solid $border"); property("border-radius", "999px")
                        property("cursor", "pointer"); property("outline", "none"); property("font-family", "inherit")
                    }
                }) {
                    Option("yearly", { value("yearly"); if (selectedMonth == null) attr("selected", "selected") }) { Text(tr("admin_country_analytics_yearly_option")) }
                    monthNames.forEachIndexed { i, name ->
                        val m = i + 1
                        Option(m.toString(), { value(m.toString()); if (m == selectedMonth) attr("selected", "selected") }) { Text(name) }
                    }
                }
            }
            if (yearlyTotals.isEmpty()) {
                Div({ style { property("padding", "40px 20px"); property("text-align", "center"); property("color", sub); property("font-size", "13px") } }) {
                    Text(tr("admin_country_analytics_yearly_empty"))
                }
            } else {
            val maxCount = yearlyTotals.maxOf { it.second }
            // Round the axis top up to a "nice" number (1/2/5 × 10^n) with ~4 evenly spaced steps,
            // e.g. max 544 → step 200 → ticks 0,200,400,600 — rather than tying bar height to the
            // tallest bar itself, so the scale reads like a real chart axis.
            val axisStep = run {
                val rawStep = maxCount.toDouble() / 4.0
                val magnitude = 10.0.pow(kotlin.math.floor(kotlin.math.log10(rawStep.coerceAtLeast(1.0))))
                val normalized = rawStep / magnitude
                val niceNormalized = when {
                    normalized <= 1.0 -> 1.0
                    normalized <= 2.0 -> 2.0
                    normalized <= 5.0 -> 5.0
                    else -> 10.0
                }
                (niceNormalized * magnitude).toInt().coerceAtLeast(1)
            }
            val axisMax = axisStep * kotlin.math.ceil(maxCount.toDouble() / axisStep).toInt().coerceAtLeast(1)
            val axisTicks = (axisMax downTo 0 step axisStep).toList()
            val chartHeight = 200
            val columnWidth = 48
            val columnGap = 22
            Div({ style { property("padding", "24px 20px 18px") } }) {
                Div({ style { property("display", "flex"); property("align-items", "stretch"); property("gap", "10px") } }) {
                    // Y axis — ticks share the exact same box height as the bars/gridlines below,
                    // so each label lines up with its gridline.
                    Div({
                        style {
                            property("display", "flex"); property("flex-direction", "column"); property("justify-content", "space-between")
                            property("height", "${chartHeight}px"); property("width", "40px"); property("flex-shrink", "0")
                        }
                    }) {
                        axisTicks.forEach { tick ->
                            Div({ style { property("font-size", "11px"); property("font-weight", "600"); property("color", sub); property("text-align", "right"); property("white-space", "nowrap"); property("transform", "translateY(-50%)") } }) {
                                Text(tick.toString())
                            }
                        }
                    }
                    // Bars + gridlines, height fixed to chartHeight so bar height is a direct
                    // percentage of axisMax — the bar's own bottom edge is the "0" gridline.
                    Div({
                        style {
                            property("position", "relative"); property("flex", "1")
                            property("display", "flex"); property("align-items", "flex-end"); property("justify-content", "center")
                            property("gap", "${columnGap}px"); property("height", "${chartHeight}px"); property("flex-wrap", "nowrap")
                            property("overflow-x", "auto"); property("border-bottom", "1px solid $border")
                        }
                    }) {
                        axisTicks.filter { it > 0 }.forEach { tick ->
                            val fromBottomPct = tick.toDouble() / axisMax * 100.0
                            Div({
                                style {
                                    property("position", "absolute"); property("left", "0"); property("right", "0")
                                    property("bottom", "$fromBottomPct%"); property("border-top", "1px dashed $border")
                                    property("pointer-events", "none")
                                }
                            }) {}
                        }
                        yearlyTotals.forEach { (year, count) ->
                            val pct = count.toDouble() / axisMax * 100.0
                            val isHovered = hoveredYear == year
                            Div({
                                style {
                                    property("display", "flex"); property("flex-direction", "column")
                                    property("align-items", "center"); property("justify-content", "flex-end")
                                    property("width", "${columnWidth}px"); property("height", "100%")
                                    property("flex-shrink", "0"); property("z-index", "1"); property("cursor", "default")
                                }
                                attr("title", "$year: $count ${tr("admin_country_analytics_orders_suffix")}")
                                onMouseEnter { hoveredYear = year }
                                onMouseLeave { hoveredYear = null }
                            }) {
                                Div({
                                    style {
                                        property("font-size", "12px"); property("font-weight", "700"); property("margin-bottom", "4px")
                                        property("color", if (isHovered) accent else text)
                                    }
                                }) {
                                    Text(count.toString())
                                }
                                Div({
                                    style {
                                        property("width", "40px"); property("height", "${pct.coerceAtLeast(1.0)}%")
                                        property("min-height", "3px"); property("border-radius", "8px 8px 0 0")
                                        property("background", if (isDark) {
                                            if (isHovered) "linear-gradient(180deg, #E4B98A, #C79364)" else "linear-gradient(180deg, #C79364, #A97847)"
                                        } else {
                                            if (isHovered) "linear-gradient(180deg, #9B7350, #7C5738)" else "linear-gradient(180deg, #7C5738, #5E4229)"
                                        })
                                        property("box-shadow", if (isHovered) (if (isDark) "0 0 0 2px rgba(199,147,100,0.35)" else "0 0 0 2px rgba(124,87,56,0.35)") else "none")
                                        property("transform-origin", "bottom center")
                                        property("animation", "adminBarGrowY 0.7s cubic-bezier(0.4,0,0.2,1) 0.2s both")
                                    }
                                }) {}
                            }
                        }
                    }
                }
                // Year labels — a separate row below the fixed-height chart box, so they never
                // shift the bars' baseline off the axis.
                Div({ style { property("display", "flex"); property("justify-content", "center"); property("gap", "${columnGap}px"); property("margin-left", "50px"); property("margin-top", "8px") } }) {
                    yearlyTotals.forEach { (year, _) ->
                        Div({ style { property("width", "${columnWidth}px"); property("flex-shrink", "0"); property("text-align", "center"); property("font-size", "12px"); property("font-weight", "600"); property("color", sub) } }) {
                            Text(year.toString())
                        }
                    }
                }
            }
            }
    }
}
