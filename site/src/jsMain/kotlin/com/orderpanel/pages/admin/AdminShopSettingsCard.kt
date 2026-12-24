package com.orderpanel.pages.admin

import androidx.compose.runtime.*
import com.orderpanel.strings.tr
import kotlinx.coroutines.launch
import org.jetbrains.compose.web.attributes.InputType
import org.jetbrains.compose.web.attributes.value
import org.jetbrains.compose.web.dom.*

// App Info's "Shop settings" card: every per-seller value AhrarWood had as a constant (marketplace fee
// rates, first US tariff estimate, currency rates, customs label defaults, IOSS numbers, per-SKU kg/desi,
// TSCA certifier) in one place. The label dialog, expenses tab and TSCA dialog still save their own
// field inline; this card edits all of them at once. The server reads the fee rates when the sync
// creates orders, so a change applies to newly imported orders only.

private fun Double.field(): String = if (this == 0.0) "" else toString()
private fun String.num(): Double? = trim().replace(",", ".").let { if (it.isEmpty()) 0.0 else it.toDoubleOrNull() }

@Composable
internal fun ShopSettingsCard(
    settings: ShopSettings,
    skus: List<String>,
    onSave: suspend (ShopSettings) -> Unit,
) {
    val scope = rememberCoroutineScope()
    // Every field is kept as typed text and parsed on save, so "6," mid-typing isn't rejected.
    val f = remember(settings) {
        mutableStateMapOf(
            "tx" to settings.transactionFeePct.toString(), "pay" to settings.paymentFeePct.toString(),
            "reg" to settings.regulatoryFeePct.toString(), "tariff" to settings.usTariffPct.toString(),
            "eur" to settings.usdPerEur.field(), "try" to settings.usdTryRate.field(),
            "content" to settings.labelContent, "gtip" to settings.labelGtip,
            "iossEu" to settings.iossEu, "iossUk" to settings.iossUk, "iossSg" to settings.iossSg,
            "tCompany" to settings.tscaCompany, "tAddress" to settings.tscaAddress, "tName" to settings.tscaName,
            "tTitle" to settings.tscaTitle, "tPhone" to settings.tscaPhone, "tEmail" to settings.tscaEmail,
        )
    }
    val kg = remember(settings) { mutableStateMapOf<String, String>().apply { settings.skuKgDesi.forEach { (k, v) -> put(k, v.field()) } } }
    var busy by remember { mutableStateOf(false) }
    var message by remember { mutableStateOf("") }
    var isError by remember { mutableStateOf(false) }
    var open by remember { mutableStateOf(false) }

    fun save() {
        if (busy) return
        val nums = listOf("tx", "pay", "reg", "tariff", "eur", "try").associateWith { f[it].orEmpty().num() }
        val kgNums = kg.mapValues { it.value.num() }
        if (nums.values.any { it == null || it < 0 } || kgNums.values.any { it == null || it < 0 }) {
            message = tr("admin_settings_err_number"); isError = true; return
        }
        val next = settings.copy(
            transactionFeePct = nums["tx"]!!, paymentFeePct = nums["pay"]!!, regulatoryFeePct = nums["reg"]!!,
            usTariffPct = nums["tariff"]!!, usdPerEur = nums["eur"]!!, usdTryRate = nums["try"]!!,
            labelContent = f["content"].orEmpty().trim(), labelGtip = f["gtip"].orEmpty().trim(),
            iossEu = f["iossEu"].orEmpty().trim(), iossUk = f["iossUk"].orEmpty().trim(), iossSg = f["iossSg"].orEmpty().trim(),
            skuKgDesi = kgNums.filterValues { it!! > 0.0 }.mapValues { it.value!! },
            tscaCompany = f["tCompany"].orEmpty().trim(), tscaAddress = f["tAddress"].orEmpty().trim(),
            tscaName = f["tName"].orEmpty().trim(), tscaTitle = f["tTitle"].orEmpty().trim(),
            tscaPhone = f["tPhone"].orEmpty().trim(), tscaEmail = f["tEmail"].orEmpty().trim(),
        )
        busy = true; message = ""
        scope.launch {
            try {
                onSave(next); message = tr("admin_settings_saved"); isError = false
            } catch (e: Throwable) {
                message = "${tr("admin_error_prefix")} ${e.message}"; isError = true
            }
            busy = false
        }
    }

    Div({
        style {
            property("background", ADM_SURFACE); property("border-radius", "12px")
            property("border", "1px solid $ADM_BORDER"); property("overflow", "hidden")
            property("box-shadow", "0 4px 20px rgba(0,0,0,0.3)")
        }
    }) {
        Div({
            style {
                property("padding", "14px 20px"); property("background", "rgba(255,255,255,0.05)"); property("cursor", "pointer")
                property("display", "flex"); property("justify-content", "space-between"); property("align-items", "center")
                if (open) property("border-bottom", "1px solid $ADM_BORDER")
            }
            onClick { open = !open }
        }) {
            Div({
                style {
                    property("font-size", "13px"); property("font-weight", "700"); property("letter-spacing", "0.04em")
                    property("text-transform", "uppercase"); property("color", ADM_SUB)
                }
            }) { Text(tr("admin_settings_title")) }
            Span({ style { property("color", ADM_SUB); property("font-size", "12px") } }) { Text(if (open) "▴" else "▾") }
        }
        if (!open) return@Div

        Div({ style { property("padding", "18px 20px"); property("display", "flex"); property("flex-direction", "column"); property("gap", "18px") } }) {
            Section(tr("admin_settings_fees"), tr("admin_settings_fees_hint")) {
                SettingInput(tr("admin_settings_tx_fee"), f, "tx")
                SettingInput(tr("admin_settings_pay_fee"), f, "pay")
                SettingInput(tr("admin_settings_reg_fee"), f, "reg")
                SettingInput(tr("admin_settings_us_tariff"), f, "tariff")
            }
            Section(tr("admin_settings_currency"), tr("admin_settings_currency_hint")) {
                SettingInput(tr("admin_settings_usd_per_eur"), f, "eur")
                SettingInput(tr("admin_settings_usd_try"), f, "try")
            }
            Section(tr("admin_settings_label"), tr("admin_settings_label_hint")) {
                SettingInput(tr("admin_settings_label_content"), f, "content")
                SettingInput(tr("admin_settings_label_gtip"), f, "gtip")
                SettingInput(tr("admin_settings_ioss_eu"), f, "iossEu")
                SettingInput(tr("admin_settings_ioss_uk"), f, "iossUk")
                SettingInput(tr("admin_settings_ioss_sg"), f, "iossSg")
            }
            val allSkus = (skus + kg.keys).distinct().sorted()
            Section(tr("admin_settings_kgdesi"), tr("admin_settings_kgdesi_hint")) {
                if (allSkus.isEmpty()) {
                    Span({ style { property("font-size", "12px"); property("color", ADM_SUB) } }) { Text(tr("admin_settings_no_skus")) }
                }
                allSkus.forEach { sku -> SettingInput(sku, kg, sku) }
            }
            Section(tr("admin_settings_tsca"), tr("admin_settings_tsca_hint")) {
                SettingInput(tr("admin_tsca_cert_company"), f, "tCompany")
                SettingInput(tr("admin_tsca_cert_address"), f, "tAddress")
                SettingInput(tr("admin_tsca_cert_name"), f, "tName")
                SettingInput(tr("admin_tsca_cert_title"), f, "tTitle")
                SettingInput(tr("admin_tsca_cert_phone"), f, "tPhone")
                SettingInput(tr("admin_tsca_cert_email"), f, "tEmail")
            }
            Div({ style { property("display", "flex"); property("align-items", "center"); property("gap", "12px"); property("flex-wrap", "wrap") } }) {
                Button({
                    style {
                        property("background", if (busy) "#6b7280" else ADM_GREEN); property("color", "white")
                        property("border", "none"); property("border-radius", "8px"); property("padding", "9px 16px")
                        property("font-size", "13px"); property("font-weight", "600"); property("font-family", "inherit")
                        property("cursor", if (busy) "default" else "pointer")
                    }
                    onClick { save() }
                }) { Text(if (busy) "…" else tr("admin_settings_save")) }
                if (message.isNotEmpty()) {
                    Span({ style { property("font-size", "13px"); property("color", if (isError) ADM_RED else ADM_GREEN) } }) { Text(message) }
                }
            }
        }
    }
}

@Composable
private fun Section(title: String, hint: String, content: @Composable () -> Unit) {
    Div({ style { property("display", "flex"); property("flex-direction", "column"); property("gap", "10px") } }) {
        Div {
            Div({ style { property("font-size", "13px"); property("font-weight", "700"); property("color", ADM_TEXT) } }) { Text(title) }
            Div({ style { property("font-size", "12px"); property("color", ADM_SUB); property("margin-top", "2px"); property("line-height", "1.5") } }) { Text(hint) }
        }
        Div({
            style {
                property("display", "grid"); property("grid-template-columns", "repeat(auto-fill, minmax(200px, 1fr))"); property("gap", "10px 12px")
            }
        }) { content() }
    }
}

@Composable
private fun SettingInput(label: String, state: MutableMap<String, String>, key: String) {
    Div({ style { property("display", "flex"); property("flex-direction", "column"); property("gap", "5px") } }) {
        Label(attrs = { style { property("font-size", "12px"); property("color", ADM_SUB); property("font-weight", "600") } }) { Text(label) }
        Input(InputType.Text) {
            value(state[key].orEmpty())
            attr("autocomplete", "off"); attr("spellcheck", "false")
            onInput { state[key] = it.value }
            style {
                property("background", ADM_INPUT_BG); property("color", ADM_TEXT)
                property("border", "1px solid $ADM_BORDER"); property("border-radius", "8px")
                property("padding", "8px 11px"); property("font-size", "13px"); property("font-family", "inherit"); property("outline", "none")
            }
        }
    }
}
