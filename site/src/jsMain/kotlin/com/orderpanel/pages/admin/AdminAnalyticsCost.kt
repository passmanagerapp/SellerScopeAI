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



// ── Yearly Cost Breakdown ("$year — Maliyet Dağılımı") ────────────────────────
// Standalone card: net / shipping / ad / product / customs cost as a share of the
// year's marketplace earnings (net + costs, so the shares add up to 100 %; `customValue` is the value
// declared to customs, not revenue). Lives on the Analytics tab (not under the Orders table).
@Composable
internal fun YearlyCostBreakdown(
    yearOrders: List<AdminOrder>,
    yearSnapshots: List<MonthlySnapshot>,
    adOverrides: Map<String, Double>,
    year: String,
    surface: String, border: String, text: String, sub: String, isDark: Boolean
) {
    fun fmt(v: Double): String {
        val abs = kotlin.math.abs(v)
        val r = (abs * 100).toLong()
        return "${if (v < 0) "-\$" else "\$"}${r / 100}.${(r % 100).toString().padStart(2, '0')}"
    }

    val yrSnapMonths = yearSnapshots.map { it.month }.toSet()
    val yrLiveOrders = yearOrders.filter { isoDayOf(it.orderDate).take(7) !in yrSnapMonths }
    val yrLiveMonths = yrLiveOrders.map { isoDayOf(it.orderDate).take(7) }.distinct()
    val yrNet        = yearSnapshots.sumOf { it.totalNetIncome }    + yrLiveOrders.sumOf { it.netProfit }
    val yrShip       = yearSnapshots.sumOf { it.totalShippingCost } + yrLiveOrders.sumOf { it.shippingCost }
    val yrTariff     = yearSnapshots.sumOf { it.totalTariffCost }   + yrLiveOrders.sumOf { it.tariffCost }
    val yrAds        = yearSnapshots.sumOf { it.totalAdExpense } + yrLiveMonths.sumOf { m -> adOverrides[m] ?: 0.0 }
    val yrProd       = yearSnapshots.sumOf { it.totalProductCost }  + yrLiveOrders.sumOf { it.productCost }
    val yrRevenue    = yrNet + yrShip + yrTariff + yrProd

    val pct = { v: Double -> if (yrRevenue > 0) ((v / yrRevenue) * 100.0).let { (it * 10).toLong().toDouble() / 10 } else 0.0 }
    data class BreakdownRow(val label: String, val value: Double, val color: String, val icon: String)
    val rows = listOf(
        BreakdownRow(tr("admin_dist_slice_net"),      yrNet - yrAds,    if ((yrNet - yrAds) >= 0) "#10b981" else "#ef4444", "💰"),
        BreakdownRow(tr("admin_dist_slice_shipping"), yrShip,   "#f97316",                                "🚚"),
        BreakdownRow(tr("admin_costbd_ad_expense"),   yrAds,    "#2563eb",                                "📣"),
        BreakdownRow(tr("admin_dist_slice_product"),  yrProd,   "#3b82f6",                                "📦"),
        BreakdownRow(tr("admin_costbd_tariff_cost"),  yrTariff, "#ef4444",                                "🏛")
    )

    Div({
            style {
                property("background", surface); property("border-radius", "12px")
                property("border", "1px solid $border")
                property("box-shadow", if (isDark) "0 4px 20px rgba(0,0,0,0.3)" else "0 2px 8px rgba(0,0,0,0.06)")
                property("overflow", "hidden")
            }
        }) {
            Div({
                style {
                    property("padding", "14px 20px"); property("border-bottom", "1px solid $border")
                    property("display", "flex"); property("align-items", "center"); property("justify-content", "space-between")
                    property("background", if (isDark) "rgba(37,99,235,0.07)" else "#f6f8fa")
                }
            }) {
                Div({ style { property("font-size", "13px"); property("font-weight", "700"); property("letter-spacing", "0.04em"); property("text-transform", "uppercase"); property("color", sub) } }) {
                    Text("$year — ${tr("admin_dist_cost_breakdown")}")
                }
                Div({ style { property("font-size", "11px"); property("color", sub); property("font-weight", "500") } }) {
                    Text("${tr("admin_costbd_pct_of_revenue")}  •  ${fmt(yrRevenue)}")
                }
            }

            Div({ style { property("padding", "20px 24px"); property("display", "flex"); property("flex-direction", "column"); property("gap", "18px") } }) {
                rows.forEach { row ->
                    val p = pct(row.value)
                    val barPct = if (yrRevenue > 0) (kotlin.math.abs(row.value) / yrRevenue * 100.0).coerceIn(0.0, 100.0) else 0.0
                    Div({ style { property("display", "flex"); property("flex-direction", "column"); property("gap", "6px") } }) {
                        Div({ style { property("display", "flex"); property("align-items", "center"); property("justify-content", "space-between") } }) {
                            Div({ style { property("display", "flex"); property("align-items", "center"); property("gap", "7px") } }) {
                                Span({ style { property("font-size", "15px") } }) { Text(row.icon) }
                                Span({ style { property("font-size", "13px"); property("font-weight", "600"); property("color", text) } }) { Text(row.label) }
                            }
                            Div({ style { property("display", "flex"); property("align-items", "center"); property("gap", "12px") } }) {
                                Span({ style { property("font-size", "13px"); property("color", sub) } }) { Text(fmt(row.value)) }
                                Span({ style { property("font-size", "15px"); property("font-weight", "800"); property("color", row.color); property("min-width", "52px"); property("text-align", "right") } }) {
                                    Text("${p}%")
                                }
                            }
                        }
                        Div({
                            style {
                                property("height", "8px"); property("border-radius", "999px")
                                property("background", if (isDark) "rgba(255,255,255,0.07)" else "rgba(0,0,0,0.07)")
                                property("overflow", "hidden")
                            }
                        }) {
                            Div({
                                style {
                                    property("height", "100%"); property("border-radius", "999px")
                                    property("background", row.color)
                                    property("width", "${barPct}%")
                                    property("transition", "width 0.6s cubic-bezier(0.4,0,0.2,1)")
                                }
                            }) {}
                        }
                    }
                }
            }
        }
}
