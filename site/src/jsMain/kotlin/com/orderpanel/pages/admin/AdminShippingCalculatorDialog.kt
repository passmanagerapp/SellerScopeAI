package com.orderpanel.pages.admin

import androidx.compose.runtime.*
import com.orderpanel.strings.tr
import kotlinx.coroutines.launch
import org.jetbrains.compose.web.attributes.InputType
import org.jetbrains.compose.web.attributes.value
import org.jetbrains.compose.web.dom.*

// "Shipping price calculator" (port of AhrarWood's AdminShippingCalculatorDialog.kt): a standalone price
// lookup, independent of any order. Country + package dimensions/weight in, every carrier's quote back,
// cheapest first. Billable weight auto-fills as max(actual, L×W×H/5000) but stays editable — that is what
// goes to /api/ship-entegra-calculate. ShipEntegra only ever sees kg/desi, so FedEx/UPS oversize rules are
// checked here from the dimensions and shown as advisory warnings.

private val CALC_CARRIERS = listOf(
    "shipentegra-express" to "Express",
    "shipentegra-eco" to "Eco",
    "shipentegra-amerika-eko-plus" to "Amerika Eko+",
    "shipentegra-ingiltere-eko-plus" to "İngiltere Eko+",
    "shipentegra-worldwide-standard" to "Worldwide Standard",
    "shipentegra-ups-ekspress" to "UPS Ekspress",
    "shipentegra-widect" to "Widect",
    "shipentegra-karayolu" to "Karayolu",
    "shipentegra-fedex" to "FedEx",
    "shipentegra-expedited" to "Expedited",
)

private class CalcResult(val label: String, val price: Double?, val warnings: List<String>)

// Eco pricing only really applies to US parcels under 0.5 kg/desi; ShipEntegra still quotes it elsewhere.
private fun ecoWarning(carrier: String, iso2: String, kg: Double) =
    if (carrier == "shipentegra-eco" && !(iso2 == "US" && kg < 0.5)) listOf(tr("admin_shipcalc_warn_eco_ineligible")) else emptyList()

private fun surchargeWarnings(carrier: String, l: Double, w: Double, h: Double, kg: Double): List<String> {
    val d = listOf(l, w, h).sortedDescending()
    val perimeter = 2 * (d[1] + d[2]) + d[0]
    val volumetric = l * w * h / 5000.0
    val out = mutableListOf<String>()
    when (carrier) {
        "shipentegra-fedex" -> if (d[0] > 270.0 || perimeter > 330.0) out += tr("admin_shipcalc_warn_fedex_oversize")
        "shipentegra-ups-ekspress" -> {
            if (perimeter in 295.0..400.0) out += tr("admin_shipcalc_warn_ups_perimeter")
            if (d[0] > 98.0) out += tr("admin_shipcalc_warn_ups_side98")
            if (d[1] > 75.0) out += tr("admin_shipcalc_warn_ups_side75")
            if (kg > 25.0) out += tr("admin_shipcalc_warn_ups_weight25")
            if (volumetric > 70.0) out += tr("admin_shipcalc_warn_ups_desi70")
            if (d[0] > 270.0 || perimeter > 400.0) out += tr("admin_shipcalc_warn_ups_oversize")
        }
    }
    return out
}

@Composable
internal fun ShippingCalculatorDialog(onClose: () -> Unit) {
    val scope = rememberCoroutineScope()
    var country by remember { mutableStateOf("") }
    var l by remember { mutableStateOf("") }
    var w by remember { mutableStateOf("") }
    var h by remember { mutableStateOf("") }
    var kg by remember { mutableStateOf("") }
    var kgDesi by remember { mutableStateOf("") }
    var busy by remember { mutableStateOf(false) }
    var progress by remember { mutableStateOf("") }
    var results by remember { mutableStateOf<List<CalcResult>>(emptyList()) }
    var calculatedCountry by remember { mutableStateOf("") }

    fun recompute() {
        val ld = l.toDoubleOrNull(); val wd = w.toDoubleOrNull(); val hd = h.toDoubleOrNull(); val kd = kg.toDoubleOrNull()
        if (ld != null && wd != null && hd != null && kd != null && ld > 0 && wd > 0 && hd > 0 && kd > 0) kgDesi = maxOf(kd, ld * wd * hd / 5000.0).money()
    }
    val kgValue = kgDesi.replace(',', '.').toDoubleOrNull()
    val canCalc = country.trim().length == 2 && kgValue != null && kgValue > 0.0 && !busy

    Div({
        style { property("position", "fixed"); property("inset", "0"); property("background", "rgba(0,0,0,0.65)"); property("z-index", "9600"); property("display", "flex"); property("align-items", "center"); property("justify-content", "center"); property("padding", "16px"); property("box-sizing", "border-box") }
        onClick { if (!busy) onClose() }
    }) {
        Div({
            style { property("background", P.surface); property("color", P.text); property("border", "1px solid ${P.border}"); property("border-radius", "14px"); property("width", "100%"); property("max-width", "560px"); property("max-height", "88vh"); property("overflow-y", "auto"); property("padding", "18px 20px"); property("display", "flex"); property("flex-direction", "column"); property("gap", "12px"); property("box-sizing", "border-box"); property("font-family", ORDERS_FONT) }
            onClick { it.stopPropagation() }
        }) {
            Div({ style { property("display", "flex"); property("justify-content", "space-between") } }) {
                Div({ style { property("font-size", "15px"); property("font-weight", "700") } }) { Text(tr("admin_shipcalc_title")) }
                Span({ style { property("cursor", "pointer"); property("color", P.sub); property("font-size", "18px") }; onClick { if (!busy) onClose() } }) { Text("✕") }
            }
            Div({ style { property("display", "grid"); property("grid-template-columns", "repeat(auto-fit, minmax(90px, 1fr))"); property("gap", "10px") } }) {
                @Composable
                fun F(label: String, v: String, ok: Boolean, set: (String) -> Unit) {
                    Div({ style { property("display", "flex"); property("flex-direction", "column"); property("gap", "4px"); property("font-size", "11px"); property("color", P.sub) } }) {
                        Text(label)
                        Input(InputType.Text) {
                            value(v); onInput { set(it.value) }
                            style { property("border", "1px solid ${if (ok) P.border else "rgba(239,68,68,0.6)"}"); property("border-radius", "6px"); property("padding", "6px 8px"); property("font-size", "12px"); property("background", P.input); property("color", P.text); property("font-family", "inherit"); property("min-width", "0") }
                        }
                    }
                }
                F(tr("admin_shipcalc_country"), country, country.isEmpty() || country.length == 2) { country = it.uppercase().take(2) }
                F(tr("admin_shipcalc_length"), l, true) { l = it; recompute() }
                F(tr("admin_shipcalc_width"), w, true) { w = it; recompute() }
                F(tr("admin_shipcalc_height"), h, true) { h = it; recompute() }
                F(tr("admin_shipcalc_weight"), kg, true) { kg = it; recompute() }
                F(tr("admin_shipcalc_kgdesi"), kgDesi, kgDesi.isEmpty() || (kgValue ?: 0.0) > 0.0) { kgDesi = it }
            }
            Div({ style { property("font-size", "11px"); property("color", P.sub) } }) { Text(tr("admin_shipcalc_kgdesi_hint")) }
            Div({ style { property("display", "flex"); property("align-items", "center"); property("gap", "10px"); property("flex-wrap", "wrap") } }) {
                OrdersButton(if (busy) tr("admin_shipcalc_calculating") else tr("admin_shipcalc_button"), kind = OrdersButtonKind.Primary, enabled = canCalc) {
                    val iso = country.trim().uppercase(); val kgStr = kgValue!!.money()
                    val ld = l.toDoubleOrNull(); val wd = w.toDoubleOrNull(); val hd = h.toDoubleOrNull(); val kd = kg.toDoubleOrNull()
                    val carriers = CALC_CARRIERS.filter { (c, _) -> !(iso == "US" && c == "shipentegra-ingiltere-eko-plus") && !(iso != "US" && c == "shipentegra-amerika-eko-plus") }
                    busy = true; results = emptyList(); calculatedCountry = iso
                    scope.launch {
                        val collected = mutableListOf<CalcResult>()
                        carriers.forEachIndexed { i, (code, label) ->
                            progress = "${tr("admin_shipcalc_calculating")} ${i + 1}/${carriers.size}…"
                            val price = quoteCarrier(iso, kgStr, code)
                            val dimW = if (ld != null && wd != null && hd != null && kd != null && ld > 0 && wd > 0 && hd > 0 && kd > 0) surchargeWarnings(code, ld, wd, hd, kd) else emptyList()
                            collected += CalcResult(label, price, dimW + ecoWarning(code, iso, kgValue))
                            results = collected.sortedWith(compareBy({ it.price == null }, { it.price ?: Double.MAX_VALUE }))
                        }
                        busy = false; progress = ""
                    }
                }
                if (busy) Span({ style { property("font-size", "12px"); property("color", P.sub) } }) { Text(progress) }
            }
            if (results.isNotEmpty()) {
                Div({ style { property("font-size", "12px"); property("font-weight", "700"); property("color", P.sub); property("text-transform", "uppercase") } }) { Text(tr("admin_shipcalc_results_title")) }
                results.forEachIndexed { idx, r ->
                    Div({ style { property("border", "1px solid ${if (idx == 0 && r.price != null) "rgba(16,185,129,0.5)" else P.border}"); property("border-radius", "10px"); property("padding", "10px 12px"); property("display", "flex"); property("flex-direction", "column"); property("gap", "4px") } }) {
                        Div({ style { property("display", "flex"); property("justify-content", "space-between"); property("font-size", "13px") } }) {
                            Span({ style { property("font-weight", "600") } }) { Text((if (idx == 0 && r.price != null) "✓ " else "") + r.label) }
                            Span({ style { property("font-weight", "700"); property("color", if (r.price != null) P.text else P.risk) } }) { Text(r.price?.let { "\$${it.money()}" } ?: tr("admin_shipcalc_no_price")) }
                        }
                        r.warnings.forEach { Div({ style { property("font-size", "11px"); property("color", P.warn) } }) { Text("⚠ $it") } }
                    }
                }
            }
            if (isEuIso2(calculatedCountry)) {
                Div({ style { property("border", "1px solid rgba(245,158,11,0.35)"); property("border-radius", "10px"); property("padding", "12px 14px"); property("background", "rgba(245,158,11,0.06)"); property("display", "flex"); property("flex-direction", "column"); property("gap", "6px"); property("font-size", "11px") } }) {
                    Div({ style { property("font-size", "12px"); property("font-weight", "700"); property("color", P.warn) } }) { Text("🇪🇺 ${tr("admin_shipcalc_eu_title")}") }
                    Div({ style { property("color", P.sub) } }) { Text(tr("admin_shipcalc_eu_intro")) }
                    listOf("ioss_under150", "noioss_over150", "noioss_under150").forEach { k ->
                        Div { Text("• ${tr("admin_shipcalc_eu_${k}_label")} "); Span({ style { property("font-weight", "700") } }) { Text(tr("admin_shipcalc_eu_${k}_value")) } }
                    }
                    Div { Text(tr("admin_shipcalc_eu_handling_fee")) }
                }
            }
        }
    }
}
