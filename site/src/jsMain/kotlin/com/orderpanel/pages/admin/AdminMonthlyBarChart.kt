package com.orderpanel.pages.admin

import androidx.compose.runtime.*
import com.orderpanel.strings.getStrings
import org.jetbrains.compose.web.dom.*
import kotlin.js.Date

// Orders per month over the last 12 months, moved out of Admin.kt into the Analytics tab (phase 5).

private const val SURFACE = "#1a1a1a"
private const val TEXT    = "#f0f0f0"
private const val BORDER  = "rgba(255,255,255,0.12)"
private const val SUB     = ADM_SUB

@Composable
internal fun MonthlyBarChart(allOrders: List<AdminOrder>) {
    if (allOrders.isEmpty()) return
    val s = getStrings()

    val shortMonths = listOf(s.monthShortJan, s.monthShortFeb, s.monthShortMar, s.monthShortApr, s.monthShortMay, s.monthShortJun, s.monthShortJul, s.monthShortAug, s.monthShortSep, s.monthShortOct, s.monthShortNov, s.monthShortDec)
    val now = Date()
    val currentMk = "${now.getFullYear()}-${(now.getMonth() + 1).toString().padStart(2, '0')}"

    // Build last 12 months oldest → newest
    val last12 = (11 downTo 0).map { i ->
        val d = Date(now.getFullYear(), now.getMonth() - i, 1)
        val mk = "${d.getFullYear()}-${(d.getMonth() + 1).toString().padStart(2, '0')}"
        Triple(mk, shortMonths[d.getMonth()], allOrders.count { orderMonthKey(it.orderDate) == mk })
    }

    val maxCount   = last12.maxOf { it.third }.takeIf { it > 0 } ?: 1
    val totalCount = last12.sumOf { it.third }
    val barMaxPx   = 80

    var hoveredIdx by remember { mutableStateOf<Int?>(null) }

    Div({
        style {
            property("background", SURFACE); property("border-radius", "12px")
            property("border", "1px solid $BORDER"); property("box-shadow", "0 4px 20px rgba(0,0,0,0.3)")
            property("overflow", "hidden")
        }
    }) {
        // Header
        Div({
            style {
                property("padding", "14px 20px"); property("border-bottom", "1px solid $BORDER")
                property("display", "flex"); property("align-items", "center"); property("justify-content", "space-between")
                property("background", "rgba(255,255,255,0.05)")
            }
        }) {
            Div({ style { property("font-size", "13px"); property("font-weight", "700"); property("letter-spacing", "0.04em"); property("text-transform", "uppercase"); property("color", SUB) } }) {
                Text(s.admMonthlyTitle)
            }
            Div({ style { property("display", "flex"); property("align-items", "center"); property("gap", "10px") } }) {
                if (hoveredIdx != null) {
                    val (_, lbl, cnt) = last12[hoveredIdx!!]
                    val pct = if (totalCount > 0) cnt * 100.0 / totalCount else 0.0
                    Div({ style { property("font-size", "12px"); property("color", TEXT); property("font-weight", "600") } }) {
                        Text("$lbl — $cnt ${s.admOrdersUnit} (${(pct * 10).toLong().toDouble() / 10}%)")
                    }
                }
                Div({ style { property("font-size", "12px"); property("color", SUB); property("background", "rgba(255,255,255,0.09)"); property("padding", "3px 10px"); property("border-radius", "999px") } }) {
                    Text(s.admMonthlyLast12)
                }
            }
        }

        // Bars
        Div({ style { property("padding", "20px 24px 16px") } }) {
            Div({
                style {
                    property("display", "flex"); property("align-items", "flex-end")
                    property("gap", "6px"); property("height", "${barMaxPx + 36}px")
                }
            }) {
                last12.forEachIndexed { i, (mk, lbl, cnt) ->
                    val isCurrent = mk == currentMk
                    val isHovered = hoveredIdx == i
                    val barH = if (cnt > 0) (cnt.toDouble() / maxCount * barMaxPx).toInt().coerceAtLeast(4) else 2
                    val barColor = when {
                        isCurrent -> "#d1d5db"
                        isHovered -> "rgba(99,102,241,0.6)"
                        else      -> "rgba(99,102,241,0.28)"
                    }

                    Div({
                        style {
                            property("flex", "1"); property("display", "flex"); property("flex-direction", "column")
                            property("align-items", "center"); property("gap", "4px"); property("cursor", "default")
                        }
                        onMouseEnter { hoveredIdx = i }
                        onMouseLeave { hoveredIdx = null }
                    }) {
                        // Count label
                        Div({
                            style {
                                property("font-size", "10px"); property("font-weight", "700")
                                property("color", if (isCurrent || isHovered) TEXT else SUB)
                                property("opacity", if (cnt == 0) "0.3" else "1")
                                property("min-height", "14px"); property("line-height", "14px")
                            }
                        }) { if (cnt > 0) Text("$cnt") }

                        // Bar
                        Div({
                            style {
                                property("width", "100%"); property("border-radius", "3px 3px 0 0")
                                property("height", "${barH}px")
                                property("background", barColor)
                                property("transition", "background 0.15s")
                                property("transform-origin", "bottom center")
                                property("animation", "adminBarGrowV 0.45s cubic-bezier(0.4,0,0.2,1) ${i * 35}ms both")
                            }
                        }) {}

                        // Month label
                        Div({
                            style {
                                property("font-size", "10px"); property("text-align", "center")
                                property("color", if (isCurrent) TEXT else SUB)
                                property("font-weight", if (isCurrent) "700" else "400")
                            }
                        }) { Text(lbl) }
                    }
                }
            }
        }
    }
}
