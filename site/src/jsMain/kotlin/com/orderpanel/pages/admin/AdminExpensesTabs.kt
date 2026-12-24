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

import org.w3c.files.File

// ── Monthly Expenses Tab ──────────────────────────────────────────────────────
@Composable
internal fun MonthlyExpensesTab(
    usdTryRate: Double,
    onRateSave: suspend (Double) -> Unit,
    isDark: Boolean, surface: String, border: String, text: String, sub: String, inputBg: String
) {
    Div({
        style {
            property("padding", "28px 32px")
            property("display", "flex"); property("flex-direction", "column"); property("gap", "24px")
            property("max-width", "640px"); property("box-sizing", "border-box")
        }
    }) {
        UsdTryRateRow(usdTryRate, onRateSave)
        MonthlyExpensesSection(usdTryRate, isDark, surface, border, text, sub, inputBg)
        Div({ style { property("height", "24px") } }) {}
    }
}

// Expenses are typed in TRY and stored in USD, so the seller sets the rate here (kept in ShopSettings).
@Composable
private fun UsdTryRateRow(rate: Double, onSave: suspend (Double) -> Unit) {
    var draft by remember(rate) { mutableStateOf(if (rate > 0.0) rate.toString() else "") }
    var busy by remember { mutableStateOf(false) }
    var msg by remember { mutableStateOf("") }
    Div({ style { property("display", "flex"); property("align-items", "center"); property("gap", "10px"); property("flex-wrap", "wrap"); property("font-size", "13px") } }) {
        Span({ style { property("color", P.sub); property("font-weight", "600") } }) { Text(tr("admin_exp_rate_label")) }
        Input(InputType.Number) {
            value(draft)
            attr("step", "0.01"); attr("min", "0"); attr("aria-label", tr("admin_exp_rate_label"))
            onInput { draft = it.value?.toString() ?: "" }
            inlineEditStyle(width = "110px")
        }
        val parsed = draft.replace(',', '.').toDoubleOrNull()
        OrdersButton(tr("admin_save"), enabled = !busy && parsed != null && parsed > 0.0 && parsed != rate) {
            busy = true; msg = ""
            MainScope().launch {
                msg = try { onSave(parsed!!); "✓" } catch (e: Throwable) { "${tr("admin_error_prefix")} ${e.message}" }
                busy = false
            }
        }
        if (msg.isNotEmpty()) Span({ style { property("color", if (msg == "✓") P.ok else P.risk) } }) { Text(msg) }
    }
}

// ── Damaged Product Compensation Tab ──────────────────────────────────────────
@Composable
internal fun DamagedCompensationTab(
    compList: MutableState<List<DamagedCompensation>>,
    skuList: List<String>,
    isDark: Boolean, surface: String, border: String, text: String, sub: String, inputBg: String
) {
    Div({
        style {
            property("padding", "28px 32px")
            property("display", "flex"); property("flex-direction", "column"); property("gap", "24px")
            // Wider than the other App-Info-style cards (640px) on purpose: the cases table has
            // 9 real columns (customer, SKU, sale price, tracking, carrier, 2 dates, outcome,
            // amount paid) that need to read without a horizontal scrollbar.
            property("max-width", "1160px"); property("box-sizing", "border-box")
        }
    }) {
        DamagedCompensationSection(compList, skuList, isDark, surface, border, text, sub, inputBg)
        PackagingPhotosSection(skuList, isDark, surface, border, text, sub, inputBg)
        Div({ style { property("height", "24px") } }) {}
    }
}

@Composable
private fun MonthlyExpensesSection(
    usdTryRate: Double,
    isDark: Boolean, surface: String, border: String, text: String, sub: String, inputBg: String
) {
    // Mirrors WorkshopPalette (SiteTheme.kt) / AdminDashboard's accent+semantic tokens —
    // re-declared locally since this section only receives the 5 base params.
    val accent     = if (isDark) "#C79364" else "#7C5738"
    val accentInk  = if (isDark) "#231A10" else "#FBF6EE"
    val ok         = if (isDark) "#7AC79A" else "#2F8F5B"
    val warn       = if (isDark) "#E8B95C" else "#B8842E"
    val risk       = if (isDark) "#E88070" else "#C24B3F"
    val disabledBg = if (isDark) "#413A2F" else "#D3CABA"

    var expensesList by remember { mutableStateOf<List<MonthlyExpense>>(emptyList()) }
    var isLoading    by remember { mutableStateOf(true) }

    var eMonth       by remember { mutableStateOf("2026-08") }
    var eDescription by remember { mutableStateOf("Electricity Bill") }
    var eAmount      by remember { mutableStateOf("") }
    var eDetail      by remember { mutableStateOf("") }
    var isSaving     by remember { mutableStateOf(false) }
    var saveMsg      by remember { mutableStateOf("") }
    var saveErr      by remember { mutableStateOf(false) }
    var formOpen     by remember { mutableStateOf(true) }
    var listOpen     by remember { mutableStateOf(false) }
    var pendingDelete by remember { mutableStateOf<MonthlyExpense?>(null) }

    LaunchedEffect(Unit) {
        expensesList = fsLoadExpenses()
        isLoading = false
        val now = js("new Date()") as Date
        val m = (now.getMonth() + 1).toString().padStart(2, '0')
        eMonth = "${now.getFullYear()}-$m"
    }

    // ── Header ────────────────────────────────────────────────────────────
    Div {
        Div({ style { property("font-family", "'Fraunces', ui-serif, Georgia, serif"); property("font-weight", "600"); property("font-size", "22px"); property("letter-spacing", "-0.01em"); property("margin-bottom", "2px") } }) {
            Text(tr("admin_exp_title"))
        }
        Div({ style { property("font-size", "13px"); property("color", sub) } }) {
            Text(tr("admin_exp_subtitle"))
        }
    }

    // ── Entry form ────────────────────────────────────────────────────────
    Div({
        style {
            property("background", surface); property("border-radius", "12px")
            property("border", "1px solid $border"); property("overflow", "hidden")
        }
    }) {
        Div({
            style {
                property("padding", "12px 18px")
                if (formOpen) property("border-bottom", "1px solid $border")
                property("font-size", "10.5px"); property("font-weight", "700"); property("letter-spacing", "0.07em"); property("text-transform", "uppercase")
                property("color", sub)
                property("display", "flex"); property("align-items", "center"); property("justify-content", "space-between")
                property("cursor", "pointer"); property("user-select", "none")
            }
            onClick { formOpen = !formOpen }
        }) {
            Text(tr("admin_exp_add_entry"))
            Span({ style { property("font-size", "13px"); property("color", sub); property("transition", "transform 0.2s"); property("transform", if (formOpen) "rotate(0deg)" else "rotate(-90deg)") } }) { Text("▼") }
        }

        if (formOpen) Div({
            style {
                property("padding", "14px 18px")
                property("display", "flex"); property("flex-direction", "column"); property("gap", "8px")
            }
        }) {
            // A single naive, compact row — placeholders carry the labeling, not bold captions above
            // each field. Field order matches the "Atölye Konsolu" concept artifact exactly:
            // Ay → Açıklama → Tutar → Detay → Kaydet.
            Div({ style { property("display", "flex"); property("align-items", "center"); property("gap", "8px"); property("flex-wrap", "wrap") } }) {
                Select({
                    onInput { e -> eMonth = e.target.asDynamic().value as String }
                    style {
                        property("padding", "6px 9px"); property("border", "1px solid $border"); property("border-radius", "8px")
                        property("font-size", "12.5px"); property("background", inputBg); property("color", text)
                        property("outline", "none"); property("font-family", "inherit"); property("cursor", "pointer")
                    }
                }) {
                    listOf(
                        "2026-08" to monthTitle("2026-08"),
                        "2026-09" to monthTitle("2026-09"),
                        "2026-10" to monthTitle("2026-10"),
                        "2026-11" to monthTitle("2026-11"),
                        "2026-12" to monthTitle("2026-12")
                    ).forEach { (value, label) ->
                        Option(value, { attr("value", value); if (value == eMonth) attr("selected", "selected") }) { Text(label) }
                    }
                }
                Select({
                    onInput { e -> eDescription = e.target.asDynamic().value as String }
                    style {
                        property("padding", "6px 9px"); property("border", "1px solid $border"); property("border-radius", "8px")
                        property("font-size", "12.5px"); property("background", inputBg); property("color", text)
                        property("outline", "none"); property("font-family", "inherit"); property("cursor", "pointer")
                    }
                }) {
                    // value = stable English key stored in Firestore; label = localized
                    listOf(
                        "Electricity Bill"   to tr("admin_exp_desc_electricity"),
                        "Water Bill"         to tr("admin_exp_desc_water"),
                        "Accounting"         to tr("admin_exp_desc_accounting"),
                        "SGK"                to tr("admin_exp_desc_sgk"),
                        "Shipping Materials" to tr("admin_exp_desc_shipping_mat"),
                        "Office Supplies"    to tr("admin_exp_desc_office"),
                        "Wood Material"      to tr("admin_exp_desc_wood_mat"),
                        "Wood Paint"         to tr("admin_exp_desc_wood_paint"),
                        "Staff Salary"       to tr("admin_exp_desc_salary"),
                        "Software Cost"      to tr("admin_exp_desc_software")
                    ).forEach { (optValue, optLabel) ->
                        Option(optValue, { value(optValue); if (optValue == eDescription) attr("selected", "selected") }) { Text(optLabel) }
                    }
                }
                Div({ style { property("display", "flex"); property("align-items", "center"); property("gap", "4px") } }) {
                    Div({ style { property("font-size", "12.5px"); property("color", sub) } }) { Text("₺") }
                    Input(InputType.Number) {
                        value(eAmount)
                        onInput { e -> eAmount = e.target.asDynamic().value as String }
                        attr("placeholder", "0.00"); attr("min", "0"); attr("step", "0.01")
                        style {
                            property("width", "90px")
                            property("padding", "6px 9px"); property("border", "1px solid $border"); property("border-radius", "8px")
                            property("font-size", "12.5px"); property("background", inputBg); property("color", text)
                            property("outline", "none"); property("font-family", "inherit"); property("box-sizing", "border-box")
                        }
                    }
                }
                Input(InputType.Text) {
                    value(eDetail)
                    onInput { e -> eDetail = e.target.asDynamic().value as String }
                    attr("placeholder", tr("admin_exp_detail_placeholder"))
                    style {
                        property("flex", "1"); property("min-width", "140px")
                        property("padding", "6px 9px"); property("border", "1px solid $border"); property("border-radius", "8px")
                        property("font-size", "12.5px"); property("background", inputBg); property("color", text)
                        property("outline", "none"); property("font-family", "inherit"); property("box-sizing", "border-box")
                    }
                }
                Button({
                    style {
                        property("background", if (isSaving) disabledBg else accent)
                        property("color", accentInk); property("border", "none"); property("border-radius", "7px")
                        property("padding", "6px 13px"); property("font-size", "12px"); property("font-weight", "700")
                        property("cursor", if (isSaving) "not-allowed" else "pointer"); property("font-family", "inherit"); property("white-space", "nowrap")
                    }
                    onClick {
                        if (!isSaving && usdTryRate > 0.0 && eMonth.isNotBlank() && eAmount.isNotBlank()) {
                            MainScope().launch {
                                isSaving = true; saveMsg = ""
                                try {
                                    val id     = "expense_${js("Date.now()").toString()}"
                                    val tryAmt = eAmount.toDoubleOrNull() ?: 0.0
                                    val usdAmt = if (usdTryRate > 0.0) tryAmt / usdTryRate else tryAmt
                                    val entry = MonthlyExpense(
                                        id          = id,
                                        month       = eMonth.trim(),
                                        description = eDescription.trim(),
                                        amount      = usdAmt,
                                        detail      = eDetail.trim()
                                    )
                                    fsSaveExpense(entry)
                                    expensesList = (expensesList + entry).sortedByDescending { it.month }
                                    eDescription = "Electricity Bill"; eAmount = ""; eDetail = ""
                                    saveErr = false; saveMsg = "✓ ${tr("admin_exp_saved")}"
                                } catch (e: Exception) { saveErr = true; saveMsg = "${tr("admin_error_prefix")} ${e.message}" }
                                isSaving = false
                            }
                        }
                    }
                }) { Text(if (isSaving) tr("admin_saving_ellipsis") else tr("admin_exp_save")) }
            }

            // Captions — conversion note / missing-rate warning / save result — sit on their own
            // line below the compact row rather than bloating any one field's height.
            val tryVal = eAmount.toDoubleOrNull()
            if (tryVal != null && tryVal > 0.0 && usdTryRate > 0.0) {
                Div({ style { property("font-size", "12px"); property("color", ok); property("font-weight", "600") } }) {
                    Text("≈ \$${(tryVal / usdTryRate).money()} USD  (1 USD = ₺${usdTryRate.money()})")
                }
            } else if (usdTryRate == 0.0) {
                Div({ style { property("font-size", "11px"); property("color", warn) } }) {
                    Text(tr("admin_exp_no_rate"))
                }
            }
            if (saveMsg.isNotEmpty()) {
                Div({
                    style {
                        property("font-size", "12.5px"); property("font-weight", "600")
                        property("color", if (saveErr) risk else ok)
                    }
                }) { Text(saveMsg) }
            }
        }
    }

    // ── Expenses list ─────────────────────────────────────────────────────
    if (isLoading || expensesList.isNotEmpty()) {
        Div({
            style {
                property("background", surface); property("border-radius", "12px")
                property("border", "1px solid $border"); property("overflow", "hidden")
            }
        }) {
            Div({
                style {
                    property("padding", "12px 18px")
                    if (listOpen) property("border-bottom", "1px solid $border")
                    property("font-size", "10.5px"); property("font-weight", "700"); property("letter-spacing", "0.07em"); property("text-transform", "uppercase")
                    property("color", sub)
                    property("display", "flex"); property("align-items", "center"); property("justify-content", "space-between")
                    property("cursor", "pointer"); property("user-select", "none")
                }
                onClick { listOpen = !listOpen }
            }) {
                Text("${tr("admin_exp_recorded")} (${expensesList.size})")
                Span({ style { property("font-size", "13px"); property("color", sub); property("transition", "transform 0.2s"); property("transform", if (listOpen) "rotate(0deg)" else "rotate(-90deg)") } }) { Text("▼") }
            }

            if (listOpen) {
                if (isLoading) {
                    Div({ style { property("padding", "20px"); property("color", sub); property("font-size", "13px") } }) {
                        Text(tr("admin_loading_ellipsis"))
                    }
                } else {
                    val groupedByMonth = expensesList.groupBy { it.month }.entries.sortedByDescending { it.key }
                    Div({ style { property("overflow-x", "auto") } }) {
                        Table({
                            style {
                                property("width", "100%"); property("border-collapse", "collapse")
                                property("font-size", "13px")
                            }
                        }) {
                            Thead {
                                Tr({
                                    style {
                                        property("background", surface)
                                        property("border-bottom", "1px solid $border")
                                    }
                                }) {
                                    listOf(tr("admin_exp_col_month"), tr("admin_exp_col_desc"), tr("admin_exp_col_amount"), "").forEach { h ->
                                        Th({
                                            style {
                                                property("padding", "10px 16px"); property("text-align", "left")
                                                property("font-size", "11px"); property("font-weight", "700")
                                                property("letter-spacing", "0.05em"); property("color", sub)
                                                property("white-space", "nowrap")
                                            }
                                        }) { Text(h) }
                                    }
                                }
                            }
                            Tbody {
                                groupedByMonth.forEach { (month, entries) ->
                                    // Month group header row
                                    Tr({
                                        style {
                                            property("background", if (isDark) "rgba(199,147,100,0.06)" else "rgba(124,87,56,0.05)")
                                            property("border-bottom", "1px solid $border")
                                        }
                                    }) {
                                        Td({
                                            style {
                                                property("padding", "7px 16px"); property("font-size", "11px")
                                                property("font-weight", "700"); property("color", sub)
                                                property("letter-spacing", "0.05em")
                                            }
                                            attr("colspan", "2")
                                        }) { Text(month) }
                                        Td({
                                            style {
                                                property("padding", "7px 16px"); property("font-size", "12px")
                                                property("font-weight", "700"); property("color", accent)
                                            }
                                        }) { Text("${tr("admin_total")}: \$${entries.sumOf { it.amount }.money()}") }
                                        Td {}
                                    }
                                    entries.forEach { entry ->
                                        Tr({ style { property("border-bottom", "1px solid $border") } }) {
                                            Td({ style { property("padding", "11px 16px"); property("color", sub); property("font-size", "12px") } }) {
                                                Text(entry.month)
                                            }
                                            Td({ style { property("padding", "11px 16px"); property("font-weight", "500") } }) {
                                                Div { Text(entry.description) }
                                                if (entry.detail.isNotBlank()) {
                                                    Div({ style { property("font-size", "11px"); property("font-weight", "400"); property("color", sub); property("margin-top", "2px") } }) {
                                                        Text(entry.detail)
                                                    }
                                                }
                                            }
                                            Td({ style { property("padding", "11px 16px") } }) {
                                                Div({ style { property("color", ok); property("font-weight", "600") } }) {
                                                    Text("\$${entry.amount.money()}")
                                                }
                                                if (usdTryRate > 0.0) {
                                                    Div({ style { property("font-size", "11px"); property("color", sub); property("margin-top", "2px") } }) {
                                                        Text("≈ ₺${(entry.amount * usdTryRate).money()}")
                                                    }
                                                }
                                            }
                                            Td({ style { property("padding", "11px 16px"); property("text-align", "right") } }) {
                                                Button({
                                                    style {
                                                        property("background", "transparent"); property("color", risk)
                                                        property("border", "none"); property("border-radius", "6px")
                                                        property("padding", "4px 6px"); property("font-size", "12px"); property("font-weight", "700")
                                                        property("cursor", "pointer"); property("font-family", "inherit")
                                                    }
                                                    onClick { pendingDelete = entry }
                                                }) { Text(tr("admin_delete")) }
                                            }
                                        }
                                    }
                                }
                            }
                        }
                    }
                }
            }
        }
    }

    pendingDelete?.let { entry ->
        ConfirmDialog(
            isOpen = true,
            message = "${tr("admin_exp_delete_confirm")} \"${entry.description}\" (\$${entry.amount.money()})?",
            onConfirm = {
                MainScope().launch {
                    try {
                        fsDeleteExpense(entry.id)
                        expensesList = expensesList.filter { it.id != entry.id }
                    } catch (e: Exception) { saveErr = true; saveMsg = "${tr("admin_error_prefix")} ${e.message}" }
                }
                pendingDelete = null
            },
            onDismiss = { pendingDelete = null }
        )
    }
}

// ── Damaged Product Compensation ─────────────────────────────────────────────
// Standalone tracker for damaged-product investigation cases. A case is opened
// with just the customer name + opened date (tracking number / carrier optional);
// the closed date, resolution and amount paid are filled in later by editing the
// row once the carrier resolves it. Not linked to any other calculation.
@Composable
private fun DamagedCompensationSection(
    compList: MutableState<List<DamagedCompensation>>,
    skuList: List<String>,
    isDark: Boolean, surface: String, border: String, text: String, sub: String, inputBg: String
) {
    // Mirrors WorkshopPalette (SiteTheme.kt) / AdminDashboard's accent+semantic tokens —
    // re-declared locally since this section only receives the 5 base params.
    val accent     = if (isDark) "#C79364" else "#7C5738"
    val accentInk  = if (isDark) "#231A10" else "#FBF6EE"
    val ok         = if (isDark) "#7AC79A" else "#2F8F5B"
    val okBg       = if (isDark) "rgba(122,199,154,0.14)" else "rgba(47,143,91,0.10)"
    val warn       = if (isDark) "#E8B95C" else "#B8842E"
    val warnBg     = if (isDark) "rgba(232,185,92,0.14)" else "rgba(184,132,46,0.10)"
    val risk       = if (isDark) "#E88070" else "#C24B3F"
    val riskBg     = if (isDark) "rgba(232,128,112,0.14)" else "rgba(194,75,63,0.10)"
    val disabledBg = if (isDark) "#413A2F" else "#D3CABA"

    val carriers = listOf("ShipEntegra", "Lojistigo", "Other")

    // New-case form — only these fields are entered when a case is opened
    var cCustomer  by remember { mutableStateOf("") }
    var cSku       by remember { mutableStateOf("") }
    var cSalePrice by remember { mutableStateOf("") }   // USD
    var cTracking  by remember { mutableStateOf("") }
    var cCarrier   by remember { mutableStateOf("ShipEntegra") }
    var cOpenDate  by remember { mutableStateOf("") }
    var cDamage    by remember { mutableStateOf<List<File>>(emptyList()) }     // photos for the ShipEntegra draft
    var cPackaging by remember { mutableStateOf<List<File>>(emptyList()) }
    var isSaving   by remember { mutableStateOf(false) }
    var saveMsg    by remember { mutableStateOf("") }
    var saveErr    by remember { mutableStateOf(false) }
    var formOpen   by remember { mutableStateOf(true) }
    var listOpen   by remember { mutableStateOf(true) }
    var pendingDelete by remember { mutableStateOf<DamagedCompensation?>(null) }

    // Per-row edit state — the rest of the fields are filled in here later
    var editId     by remember { mutableStateOf<String?>(null) }
    var eCustomer  by remember { mutableStateOf("") }
    var eSku       by remember { mutableStateOf("") }
    var eSalePrice by remember { mutableStateOf("") }   // USD
    var eTracking  by remember { mutableStateOf("") }
    var eCarrier   by remember { mutableStateOf("ShipEntegra") }
    var eOpenDate  by remember { mutableStateOf("") }
    var eCloseDate by remember { mutableStateOf("") }
    var eOutcome   by remember { mutableStateOf("") }
    var eAmount    by remember { mutableStateOf("") }   // USD input
    var rowSaving  by remember { mutableStateOf(false) }

    fun beginEdit(entry: DamagedCompensation) {
        editId     = entry.id
        eCustomer  = entry.customerName
        eSku       = entry.sku
        eSalePrice = if (entry.salePrice > 0.0) entry.salePrice.money() else ""
        eTracking  = entry.trackingNumber
        eCarrier   = if (entry.cargoCompany.isBlank()) "ShipEntegra" else entry.cargoCompany
        eOpenDate  = entry.fileOpenDate
        eCloseDate = entry.fileCloseDate
        eOutcome   = entry.outcome
        eAmount    = if (entry.amountPaid > 0.0) entry.amountPaid.money() else ""
        saveMsg = ""
    }

    // ── Header ────────────────────────────────────────────────────────────
    Div {
        Div({ style { property("font-family", "'Fraunces', ui-serif, Georgia, serif"); property("font-weight", "600"); property("font-size", "22px"); property("letter-spacing", "-0.01em"); property("margin-bottom", "2px") } }) {
            Text(tr("admin_dmg_title"))
        }
        Div({ style { property("font-size", "13px"); property("color", sub) } }) {
            Text(tr("admin_dmg_subtitle"))
        }
    }

    // ── New-case form ────────────────────────────────────────────────────
    Div({
        style {
            property("background", surface); property("border-radius", "12px")
            property("border", "1px solid $border"); property("overflow", "hidden")
        }
    }) {
        Div({
            style {
                property("padding", "12px 18px")
                if (formOpen) property("border-bottom", "1px solid $border")
                property("font-size", "10.5px"); property("font-weight", "700"); property("letter-spacing", "0.07em"); property("text-transform", "uppercase")
                property("color", sub)
                property("display", "flex"); property("align-items", "center"); property("justify-content", "space-between")
                property("cursor", "pointer"); property("user-select", "none")
            }
            onClick { formOpen = !formOpen }
        }) {
            Text(tr("admin_dmg_open_new"))
            Span({ style { property("font-size", "13px"); property("color", sub); property("transition", "transform 0.2s"); property("transform", if (formOpen) "rotate(0deg)" else "rotate(-90deg)") } }) { Text("▼") }
        }

        if (formOpen) Div({
            style {
                property("padding", "14px 18px")
                property("display", "flex"); property("flex-direction", "column"); property("gap", "8px")
            }
        }) {
            // A single naive, compact row — placeholders carry the labeling, matching the "Atölye
            // Konsolu" concept artifact's field order: Müşteri → SKU → Satış $ → Takip No → Kargo →
            // Açılış Tarihi → Dosya Aç.
            Div({ style { property("display", "flex"); property("align-items", "center"); property("gap", "8px"); property("flex-wrap", "wrap") } }) {
                Input(InputType.Text) {
                    value(cCustomer)
                    onInput { e -> cCustomer = e.target.asDynamic().value as String }
                    attr("placeholder", tr("admin_dmg_ph_customer"))
                    style {
                        property("width", "140px")
                        property("padding", "6px 9px"); property("border", "1px solid $border"); property("border-radius", "8px")
                        property("font-size", "12.5px"); property("background", inputBg); property("color", text)
                        property("outline", "none"); property("font-family", "inherit"); property("box-sizing", "border-box")
                    }
                }
                if (skuList.isEmpty()) {
                    Input(InputType.Text) {
                        value(cSku)
                        onInput { e -> cSku = e.target.asDynamic().value as String }
                        attr("placeholder", "SKU")
                        style {
                            property("width", "90px")
                            property("padding", "6px 9px"); property("border", "1px solid $border"); property("border-radius", "8px")
                            property("font-size", "12.5px"); property("background", inputBg); property("color", text)
                            property("outline", "none"); property("font-family", "inherit"); property("box-sizing", "border-box")
                        }
                    }
                } else {
                    Select({
                        onInput { e -> cSku = e.target.asDynamic().value as String }
                        style {
                            property("padding", "6px 9px"); property("border", "1px solid $border"); property("border-radius", "8px")
                            property("font-size", "12.5px"); property("background", inputBg); property("color", text)
                            property("outline", "none"); property("font-family", "inherit"); property("cursor", "pointer")
                        }
                    }) {
                        Option("", { attr("value", ""); if (cSku.isEmpty()) attr("selected", "selected") }) { Text(tr("admin_dmg_select_sku")) }
                        skuList.forEach { s ->
                            Option(s, { attr("value", s); if (s == cSku) attr("selected", "selected") }) { Text(s) }
                        }
                    }
                }
                Div({ style { property("display", "flex"); property("align-items", "center"); property("gap", "4px") } }) {
                    Div({ style { property("font-size", "12.5px"); property("color", sub) } }) { Text("$") }
                    Input(InputType.Number) {
                        value(cSalePrice)
                        onInput { e -> cSalePrice = e.target.asDynamic().value as String }
                        attr("placeholder", "0.00"); attr("min", "0"); attr("step", "0.01")
                        style {
                            property("width", "80px")
                            property("padding", "6px 9px"); property("border", "1px solid $border"); property("border-radius", "8px")
                            property("font-size", "12.5px"); property("background", inputBg); property("color", text)
                            property("outline", "none"); property("font-family", "inherit"); property("box-sizing", "border-box")
                        }
                    }
                }
                Input(InputType.Text) {
                    value(cTracking)
                    onInput { e -> cTracking = e.target.asDynamic().value as String }
                    attr("placeholder", tr("admin_dmg_ph_tracking"))
                    style {
                        property("width", "130px")
                        property("padding", "6px 9px"); property("border", "1px solid $border"); property("border-radius", "8px")
                        property("font-size", "12.5px"); property("background", inputBg); property("color", text)
                        property("outline", "none"); property("font-family", "inherit"); property("box-sizing", "border-box")
                    }
                }
                Select({
                    onInput { e -> cCarrier = e.target.asDynamic().value as String }
                    style {
                        property("padding", "6px 9px"); property("border", "1px solid $border"); property("border-radius", "8px")
                        property("font-size", "12.5px"); property("background", inputBg); property("color", text)
                        property("outline", "none"); property("font-family", "inherit"); property("cursor", "pointer")
                    }
                }) {
                    carriers.forEach { c ->
                        Option(c, { attr("value", c); if (c == cCarrier) attr("selected", "selected") }) { Text(c) }
                    }
                }
                Input(InputType.Date) {
                    value(cOpenDate)
                    onInput { e -> cOpenDate = e.target.asDynamic().value as String }
                    style {
                        property("width", "140px")
                        property("padding", "6px 9px"); property("border", "1px solid $border"); property("border-radius", "8px")
                        property("font-size", "12.5px"); property("background", inputBg); property("color", text)
                        property("outline", "none"); property("font-family", "inherit"); property("box-sizing", "border-box")
                    }
                }
                Button({
                    style {
                        property("background", if (isSaving) disabledBg else accent)
                        property("color", accentInk); property("border", "none"); property("border-radius", "7px")
                        property("padding", "6px 13px"); property("font-size", "12px"); property("font-weight", "700")
                        property("cursor", if (isSaving) "not-allowed" else "pointer"); property("font-family", "inherit"); property("white-space", "nowrap")
                    }
                    onClick {
                        if (!isSaving && cCustomer.isNotBlank() && cOpenDate.isNotBlank()) {
                            MainScope().launch {
                                isSaving = true; saveMsg = ""
                                try {
                                    val id = "damagecomp_${js("Date.now()").toString()}"
                                    val entry = DamagedCompensation(
                                        id             = id,
                                        customerName   = cCustomer.trim(),
                                        sku            = cSku.trim(),
                                        salePrice      = cSalePrice.toDoubleOrNull() ?: 0.0,
                                        trackingNumber = cTracking.trim(),
                                        cargoCompany   = cCarrier,
                                        fileOpenDate   = cOpenDate.trim()
                                    )
                                    fsSaveDamagedComp(entry)
                                    compList.value = (compList.value + entry).sortedByDescending { it.fileOpenDate }
                                    cCustomer = ""; cSku = ""; cSalePrice = ""; cTracking = ""; cCarrier = "ShipEntegra"; cOpenDate = ""
                                    saveErr = false; saveMsg = "✓ ${tr("admin_dmg_case_opened")}"
                                    val damage = cDamage; val packaging = cPackaging
                                    cDamage = emptyList(); cPackaging = emptyList()
                                    if (entry.trackingNumber.isNotEmpty() && damage.isNotEmpty() && packaging.isNotEmpty()) {
                                        try {
                                            createClaimDraft(entry.trackingNumber, damage, packaging)
                                            saveMsg += " · ✓ ${tr("admin_dmgclaim_draft_ok")}"
                                        } catch (e: Exception) {
                                            // The case itself is already saved; only the draft failed.
                                            saveErr = true; saveMsg += " · ${tr("admin_dmgclaim_err_failed")} ${e.message}"
                                        }
                                    }
                                } catch (e: Exception) { saveErr = true; saveMsg = "${tr("admin_error_prefix")} ${e.message}" }
                                isSaving = false
                            }
                        }
                    }
                }) { Text(if (isSaving) tr("admin_saving_ellipsis") else tr("admin_dmg_open_btn")) }
            }

            // Optional: with a tracking number and both photo sets, opening the case also drops a
            // ShipEntegra claim draft into Gmail (photos attached).
            Div({ style { property("display", "flex"); property("gap", "12px"); property("flex-wrap", "wrap") } }) {
                Div({ style { property("display", "flex"); property("flex-direction", "column"); property("gap", "4px"); property("min-width", "220px") } }) {
                    Span({ style { property("font-size", "11px"); property("font-weight", "600"); property("color", sub) } }) { Text(tr("admin_dmgclaim_damage_photo")) }
                    PhotoPicker(cDamage, isSaving, border, text, sub) { cDamage = it }
                }
                Div({ style { property("display", "flex"); property("flex-direction", "column"); property("gap", "4px"); property("min-width", "220px") } }) {
                    Span({ style { property("font-size", "11px"); property("font-weight", "600"); property("color", sub) } }) { Text(tr("admin_dmgclaim_pack_photo")) }
                    PhotoPicker(cPackaging, isSaving, border, text, sub) { cPackaging = it }
                }
            }
            Div({ style { property("font-size", "11.5px"); property("color", sub) } }) { Text(tr("admin_dmgclaim_hint")) }

            if (saveMsg.isNotEmpty()) {
                Div({
                    style {
                        property("font-size", "12.5px"); property("font-weight", "600")
                        property("color", if (saveErr) risk else ok)
                    }
                }) { Text(saveMsg) }
            }
        }
    }

    // ── Cases list ──────────────────────────────────────────────────────
    val isLoading = false // loaded once at the dashboard level, into the shared compList state
    if (compList.value.isNotEmpty()) {
        Div({
            style {
                property("background", surface); property("border-radius", "12px")
                property("border", "1px solid $border"); property("overflow", "hidden")
            }
        }) {
            Div({
                style {
                    property("padding", "12px 18px")
                    if (listOpen) property("border-bottom", "1px solid $border")
                    property("font-size", "10.5px"); property("font-weight", "700"); property("letter-spacing", "0.07em"); property("text-transform", "uppercase")
                    property("color", sub)
                    property("display", "flex"); property("align-items", "center"); property("justify-content", "space-between")
                    property("cursor", "pointer"); property("user-select", "none")
                }
                onClick { listOpen = !listOpen }
            }) {
                Text("${tr("admin_dmg_cases_list")} (${compList.value.size})")
                Span({ style { property("font-size", "13px"); property("color", sub); property("transition", "transform 0.2s"); property("transform", if (listOpen) "rotate(0deg)" else "rotate(-90deg)") } }) { Text("▼") }
            }

            if (listOpen) {
                if (isLoading) {
                    Div({ style { property("padding", "20px"); property("color", sub); property("font-size", "13px") } }) {
                        Text(tr("admin_loading_ellipsis"))
                    }
                } else {
                    Div({ style { property("overflow-x", "auto") } }) {
                        Table({
                            style {
                                property("width", "100%"); property("border-collapse", "collapse")
                                property("font-size", "13px")
                            }
                        }) {
                            Thead {
                                Tr({
                                    style {
                                        property("background", surface)
                                        property("border-bottom", "1px solid $border")
                                    }
                                }) {
                                    listOf(
                                        tr("admin_dmg_col_customer"), "SKU", tr("admin_dmg_col_sale"),
                                        tr("admin_dmg_col_tracking"), tr("admin_dmg_col_carrier"),
                                        tr("admin_dmg_col_opened"), tr("admin_dmg_col_closed"),
                                        tr("admin_dmg_col_resolution"), tr("admin_dmg_col_paid"), ""
                                    ).forEach { h ->
                                        Th({
                                            style {
                                                property("padding", "10px 16px"); property("text-align", "left")
                                                property("font-size", "11px"); property("font-weight", "700")
                                                property("letter-spacing", "0.05em"); property("color", sub)
                                                property("white-space", "nowrap")
                                            }
                                        }) { Text(h) }
                                    }
                                }
                            }
                            Tbody {
                                compList.value.forEach { entry ->
                                    if (editId == entry.id) {
                                        // ── Edit row — fill in the resolution details ──────
                                        Tr({ style { property("border-bottom", "1px solid $border"); property("background", if (isDark) "rgba(199,147,100,0.06)" else "rgba(124,87,56,0.05)") } }) {
                                            Td({ style { property("padding", "8px 12px") } }) {
                                                Input(InputType.Text) { value(eCustomer); onInput { e -> eCustomer = e.target.asDynamic().value as String }; inlineEditStyle(border, inputBg, text) }
                                            }
                                            Td({ style { property("padding", "8px 12px") } }) {
                                                if (skuList.isEmpty()) {
                                                    Input(InputType.Text) { value(eSku); onInput { e -> eSku = e.target.asDynamic().value as String }; inlineEditStyle(border, inputBg, text) }
                                                } else {
                                                    Select({ onInput { e -> eSku = e.target.asDynamic().value as String }; selectStyle(border, inputBg, text) }) {
                                                        Option("", { attr("value", ""); if (eSku.isEmpty()) attr("selected", "selected") }) { Text("—") }
                                                        skuList.forEach { s -> Option(s, { attr("value", s); if (s == eSku) attr("selected", "selected") }) { Text(s) } }
                                                    }
                                                }
                                            }
                                            Td({ style { property("padding", "8px 12px") } }) {
                                                Input(InputType.Number) {
                                                    value(eSalePrice); onInput { e -> eSalePrice = e.target.asDynamic().value as String }
                                                    attr("placeholder", "$ 0.00"); attr("min", "0"); attr("step", "0.01")
                                                    inlineEditStyle(border, inputBg, text)
                                                }
                                            }
                                            Td({ style { property("padding", "8px 12px") } }) {
                                                Input(InputType.Text) { value(eTracking); onInput { e -> eTracking = e.target.asDynamic().value as String }; inlineEditStyle(border, inputBg, text) }
                                            }
                                            Td({ style { property("padding", "8px 12px") } }) {
                                                Select({ onInput { e -> eCarrier = e.target.asDynamic().value as String }; selectStyle(border, inputBg, text) }) {
                                                    carriers.forEach { c -> Option(c, { attr("value", c); if (c == eCarrier) attr("selected", "selected") }) { Text(c) } }
                                                }
                                            }
                                            Td({ style { property("padding", "8px 12px") } }) {
                                                Input(InputType.Date) { value(eOpenDate); onInput { e -> eOpenDate = e.target.asDynamic().value as String }; inlineEditStyle(border, inputBg, text) }
                                            }
                                            Td({ style { property("padding", "8px 12px") } }) {
                                                Input(InputType.Date) { value(eCloseDate); onInput { e -> eCloseDate = e.target.asDynamic().value as String }; inlineEditStyle(border, inputBg, text) }
                                            }
                                            Td({ style { property("padding", "8px 12px") } }) {
                                                Select({ onInput { e -> eOutcome = e.target.asDynamic().value as String }; selectStyle(border, inputBg, text) }) {
                                                    listOf(
                                                        "" to tr("admin_dmg_outcome_pending"),
                                                        "accepted" to tr("admin_dmg_outcome_accepted"),
                                                        "rejected" to tr("admin_dmg_outcome_rejected")
                                                    ).forEach { (v, l) ->
                                                        Option(v, { attr("value", v); if (v == eOutcome) attr("selected", "selected") }) { Text(l) }
                                                    }
                                                }
                                            }
                                            Td({ style { property("padding", "8px 12px") } }) {
                                                Input(InputType.Number) {
                                                    value(eAmount); onInput { e -> eAmount = e.target.asDynamic().value as String }
                                                    attr("placeholder", "$ 0.00"); attr("min", "0"); attr("step", "0.01")
                                                    inlineEditStyle(border, inputBg, text)
                                                }
                                            }
                                            Td({ style { property("padding", "8px 12px"); property("text-align", "right"); property("white-space", "nowrap") } }) {
                                                Button({
                                                    style {
                                                        property("background", if (rowSaving) disabledBg else accent); property("color", accentInk)
                                                        property("border", "none"); property("border-radius", "6px")
                                                        property("padding", "5px 12px"); property("font-size", "12px"); property("font-weight", "700")
                                                        property("cursor", if (rowSaving) "not-allowed" else "pointer"); property("font-family", "inherit"); property("margin-right", "6px")
                                                    }
                                                    onClick {
                                                        if (!rowSaving && eCustomer.isNotBlank()) {
                                                            MainScope().launch {
                                                                rowSaving = true; saveMsg = ""
                                                                try {
                                                                    val updated = entry.copy(
                                                                        customerName   = eCustomer.trim(),
                                                                        sku            = eSku.trim(),
                                                                        salePrice      = eSalePrice.toDoubleOrNull() ?: 0.0,
                                                                        trackingNumber = eTracking.trim(),
                                                                        cargoCompany   = eCarrier,
                                                                        fileOpenDate   = eOpenDate.trim(),
                                                                        fileCloseDate  = eCloseDate.trim(),
                                                                        outcome        = eOutcome,
                                                                        amountPaid     = eAmount.toDoubleOrNull() ?: 0.0
                                                                    )
                                                                    fsSaveDamagedComp(updated)
                                                                    compList.value = compList.value.map { if (it.id == updated.id) updated else it }.sortedByDescending { it.fileOpenDate }
                                                                    editId = null
                                                                    saveErr = false; saveMsg = "✓ ${tr("admin_dmg_case_updated")}"
                                                                } catch (e: Exception) { saveErr = true; saveMsg = "${tr("admin_error_prefix")} ${e.message}" }
                                                                rowSaving = false
                                                            }
                                                        }
                                                    }
                                                }) { Text(if (rowSaving) "…" else tr("admin_save")) }
                                                Button({
                                                    style {
                                                        property("background", "transparent"); property("color", sub)
                                                        property("border", "1px solid $border"); property("border-radius", "6px")
                                                        property("padding", "5px 12px"); property("font-size", "12px"); property("font-weight", "600")
                                                        property("cursor", "pointer"); property("font-family", "inherit")
                                                    }
                                                    onClick { editId = null; saveMsg = "" }
                                                }) { Text(tr("admin_cancel")) }
                                            }
                                        }
                                    } else {
                                        // ── Display row ───────────────────────────────────
                                        Tr({ style { property("border-bottom", "1px solid $border") } }) {
                                            Td({ style { property("padding", "11px 16px"); property("font-weight", "500") } }) {
                                                Text(entry.customerName)
                                            }
                                            Td({ style { property("padding", "11px 16px"); property("color", sub); property("font-size", "12px"); property("white-space", "nowrap") } }) {
                                                Text(if (entry.sku.isBlank()) "—" else entry.sku)
                                            }
                                            Td({ style { property("padding", "11px 16px") } }) {
                                                if (entry.salePrice > 0.0) {
                                                    Div({ style { property("font-weight", "600") } }) { Text("\$${entry.salePrice.money()}") }
                                                } else {
                                                    Div({ style { property("color", sub) } }) { Text("—") }
                                                }
                                            }
                                            Td({ style { property("padding", "11px 16px"); property("color", sub); property("font-size", "12px"); property("white-space", "nowrap") } }) {
                                                Text(if (entry.trackingNumber.isBlank()) "—" else entry.trackingNumber)
                                            }
                                            Td({ style { property("padding", "11px 16px"); property("color", sub); property("font-size", "12px") } }) {
                                                Text(if (entry.cargoCompany.isBlank()) "—" else entry.cargoCompany)
                                            }
                                            Td({ style { property("padding", "11px 16px"); property("color", sub); property("font-size", "12px"); property("white-space", "nowrap") } }) {
                                                Text(if (entry.fileOpenDate.isBlank()) "—" else entry.fileOpenDate)
                                            }
                                            Td({ style { property("padding", "11px 16px"); property("color", sub); property("font-size", "12px"); property("white-space", "nowrap") } }) {
                                                Text(if (entry.fileCloseDate.isBlank()) "—" else entry.fileCloseDate)
                                            }
                                            Td({ style { property("padding", "11px 16px") } }) {
                                                val (pillBg, pillFg, pillLabel) = when (entry.outcome) {
                                                    "accepted" -> Triple(okBg, ok, tr("admin_dmg_outcome_accepted"))
                                                    "rejected" -> Triple(riskBg, risk, tr("admin_dmg_outcome_rejected"))
                                                    else       -> Triple(warnBg, warn, tr("admin_dmg_outcome_pending"))
                                                }
                                                Span({
                                                    style {
                                                        property("display", "inline-block"); property("padding", "3px 10px")
                                                        property("border-radius", "999px"); property("font-size", "11px"); property("font-weight", "700")
                                                        property("white-space", "nowrap")
                                                        property("background", pillBg); property("color", pillFg)
                                                    }
                                                }) { Text(pillLabel) }
                                            }
                                            Td({ style { property("padding", "11px 16px") } }) {
                                                if (entry.amountPaid > 0.0) {
                                                    Div({ style { property("color", ok); property("font-weight", "600") } }) {
                                                        Text("\$${entry.amountPaid.money()}")
                                                    }
                                                } else {
                                                    Div({ style { property("color", sub) } }) { Text("—") }
                                                }
                                            }
                                            Td({ style { property("padding", "11px 16px"); property("text-align", "right"); property("white-space", "nowrap") } }) {
                                                Span({
                                                    style {
                                                        property("color", accent); property("font-size", "12px"); property("font-weight", "700")
                                                        property("cursor", "pointer"); property("margin-right", "14px")
                                                    }
                                                    onClick { beginEdit(entry) }
                                                }) { Text(tr("admin_edit")) }
                                                Span({
                                                    style {
                                                        property("color", risk); property("font-size", "12px"); property("font-weight", "700")
                                                        property("cursor", "pointer")
                                                    }
                                                    onClick { pendingDelete = entry }
                                                }) { Text(tr("admin_delete")) }
                                            }
                                        }
                                    }
                                }
                            }
                        }
                    }
                }
            }
        }
    }

    pendingDelete?.let { entry ->
        ConfirmDialog(
            isOpen = true,
            message = "${tr("admin_dmg_delete_confirm")} \"${entry.customerName}\"?",
            onConfirm = {
                MainScope().launch {
                    try {
                        fsDeleteDamagedComp(entry.id)
                        compList.value = compList.value.filter { it.id != entry.id }
                    } catch (e: Exception) { saveErr = true; saveMsg = "${tr("admin_error_prefix")} ${e.message}" }
                }
                pendingDelete = null
            },
            onDismiss = { pendingDelete = null }
        )
    }
}
