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

import kotlinx.coroutines.await
import kotlinx.serialization.json.Json


// Same distinct palette DistributionChart uses for its SKU donut, reused here for visual
// consistency across the admin panel's charts.
private val colorPalette = listOf("#2563eb", "#3b82f6", "#10b981", "#f59e0b", "#ef4444", "#f97316", "#8b5cf6", "#ec4899", "#14b8a6", "#84cc16")

/**
 * One-off, one-time-only analysis (App Info's "Ortalama kg/Desi" is re-runnable; this isn't):
 * scans all of ShipEntegra order history for color-option usage per year. Once a result exists —
 * either just computed or loaded from Firestore on mount — the button is gone for good, even
 * across reloads, since [colorAnalytics] mirrors what's persisted in Firestore
 * (`app_config/color_analytics`, see fsLoadColorAnalytics/fsSaveColorAnalytics in Admin.kt).
 *
 * Results render as an interactive donut + legend (percentage and count) per year, one year at a
 * time via a selector — the same visual language as the Orders dashboard's DistributionChart.
 *
 * Body-only (no outer page padding/title) — rendered inside the single "Analitik" tab alongside
 * [AdminCountryAnalyticsBody] by AdminAnalyticsTab.kt.
 */
@Composable
internal fun AdminColorAnalyticsBody(
    colorAnalytics: MutableState<ColorAnalyticsResult?>,
    isUpdating: Boolean, updateError: String, canUpdate: Boolean, nextUpdateLabel: String, isPageLoading: Boolean, onUpdateClick: () -> Unit,
    isDark: Boolean, surface: String, border: String, text: String, sub: String
) {
    val accent     = if (isDark) "#C79364" else "#7C5738"
    val accentInk  = if (isDark) "#231A10" else "#FBF6EE"
    val ok         = if (isDark) "#7AC79A" else "#2F8F5B"
    val risk       = if (isDark) "#E88070" else "#C24B3F"
    val disabledBg = if (isDark) "#413A2F" else "#D3CABA"


    val result = colorAnalytics.value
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
                        Text(tr("admin_color_analytics_card_title"))
                    }
                }
                Div({
                    style {
                        property("padding", "16px 20px")
                        property("display", "flex"); property("flex-direction", "column"); property("gap", "14px")
                    }
                }) {
                    Div({ style { property("font-size", "12px"); property("color", sub); property("line-height", "1.5") } }) {
                        Text(tr("admin_color_analytics_desc"))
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
                        }) { Text(if (isPageLoading) tr("admin_analytics_loading") else if (isUpdating) tr("admin_color_analytics_analyzing") else tr("admin_color_analytics_button")) }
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
        ColorAnalyticsResultView(colorAnalytics, isUpdating, updateError, canUpdate, nextUpdateLabel, isPageLoading, onUpdateClick, isDark, surface, border, text, sub)
    }
}

@Composable
private fun ColorAnalyticsResultView(
    colorAnalytics: MutableState<ColorAnalyticsResult?>,
    isUpdating: Boolean, updateError: String, canUpdate: Boolean, nextUpdateLabel: String, isPageLoading: Boolean, onUpdateClick: () -> Unit,
    isDark: Boolean, surface: String, border: String, text: String, sub: String
) {
    val accent     = if (isDark) "#C79364" else "#7C5738"
    val accentInk  = if (isDark) "#231A10" else "#FBF6EE"
    val ok         = if (isDark) "#7AC79A" else "#2F8F5B"
    val risk       = if (isDark) "#E88070" else "#C24B3F"
    val disabledBg = if (isDark) "#413A2F" else "#D3CABA"

    val result = colorAnalytics.value ?: return
    val years = result.years.sortedByDescending { it.year }
    // null == "Tümü" (all years combined) — the default, and always the first dropdown option.
    var selectedYear by remember(result) { mutableStateOf<Int?>(null) }
    val displayColors: List<ColorCount> = if (selectedYear == null) {
        val combined = LinkedHashMap<String, Int>()
        years.forEach { y -> y.colors.forEach { c -> combined[c.value] = (combined[c.value] ?: 0) + c.count } }
        combined.map { (value, count) -> ColorCount(value, count) }
    } else {
        years.firstOrNull { it.year == selectedYear }?.colors ?: emptyList()
    }

    data class Slice(val label: String, val count: Int, val color: String)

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
                    Text(tr("admin_color_analytics_card_title"))
                }
                Div({ style { property("font-size", "11px"); property("color", ok); property("font-weight", "600") } }) {
                    Text("✓ ${result.pagesScanned} ${tr("admin_color_analytics_pages_suffix")} · ${result.ordersScanned} ${tr("admin_color_analytics_orders_scanned")}")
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
                        attr("title", if (canUpdate) "" else "${tr("admin_color_analytics_next_update")} $nextUpdateLabel")
                        onClick { onUpdateClick() }
                    }) { Text(if (isPageLoading) tr("admin_analytics_loading") else if (isUpdating) tr("admin_color_analytics_analyzing") else tr("admin_color_analytics_update_button")) }
                    if (!canUpdate && !isPageLoading) {
                        Div({ style { property("font-size", "10px"); property("color", sub) } }) {
                            Text("${tr("admin_color_analytics_next_update")} $nextUpdateLabel")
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
                        Option("all", { value("all"); if (selectedYear == null) attr("selected", "selected") }) { Text(tr("admin_color_analytics_all_years")) }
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

        if (displayColors.isEmpty()) {
            Div({ style { property("padding", "40px 20px"); property("text-align", "center"); property("color", sub); property("font-size", "13px") } }) {
                Text(tr("admin_color_analytics_empty"))
            }
        } else {
            val sorted = displayColors.sortedByDescending { it.count }
            val top = sorted.take(colorPalette.size - 1)
            val otherCount = sorted.drop(colorPalette.size - 1).sumOf { it.count }
            val slices = top.mapIndexed { i, c -> Slice(c.value, c.count, colorPalette[i]) } +
                (if (otherCount > 0) listOf(Slice(tr("admin_dist_other"), otherCount, if (isDark) "#7D7264" else "#8C8172")) else emptyList())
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
                                        Span({ style { property("font-size", "11px"); property("color", sub) } }) { Text("${s.count} ${tr("admin_color_analytics_orders_suffix")}") }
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
}
