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

import org.jetbrains.compose.web.css.StyleScope

// The "📄 TSCA" dialog behind the Customs Risk panel's Belge column and the order drawer's "TSCA"
// button. The admin types (or, from an order, checks the prefilled) FedEx tracking number and product
// description, and the filled certificate (AdminTscaPdf.kt) opens in a new tab. Nothing is stored; the
// date is always today.

// FedEx tracking numbers are digits only (12 Express, 15 / 20 / 22 Ground and SmartPost, up to 34 on a
// barcode). Letters mean the ShipEntegra number was pasted by mistake.
private val FEDEX_TRACKING = Regex("^\\d{10,34}$")

// Same content text the seller's labels declare (ShopSettings.labelContent), so the certificate matches customs.
internal fun tscaOrderProduct(): String = activeShopSettings.labelContent.trim()

// The order's own number only when it already looks like a FedEx waybill; a ShipEntegra number is never
// offered, since it is not what FedEx / customs holds the parcel under.
internal fun tscaFedexFor(trackingNumber: String, cargoCompany: String): String {
    val number = trackingNumber.filter { !it.isWhitespace() && it != '-' }
    return if (!cargoCompany.equals("Shipentegra", ignoreCase = true) && FEDEX_TRACKING.matches(number)) number else ""
}

@Composable
internal fun TscaDialog(
    customer: String,
    surface: String, border: String, text: String, sub: String, inputBg: String,
    onClose: () -> Unit,
    initialFedex: String = "",
    initialProducts: String = "",
    certifier: TscaCertifier = activeShopSettings.tscaCertifier(),
    onSaveCertifier: suspend (TscaCertifier) -> Unit = {},
) {
    var fedex by remember { mutableStateOf(initialFedex) }
    // The seller signs their own form; the details are asked for here until saved once (ShopSettings).
    var cert by remember { mutableStateOf(certifier) }
    var editCert by remember { mutableStateOf(!certifier.complete) }
    var products by remember { mutableStateOf(initialProducts) }
    var error by remember { mutableStateOf("") }
    var busy by remember { mutableStateOf(false) }

    fun create() {
        if (busy) return
        val number = fedex.filter { !it.isWhitespace() && it != '-' }
        val lines = products.lines().map { it.trim() }.filter { it.isNotEmpty() }
        error = when {
            !cert.complete -> tr("admin_tsca_err_certifier")
            !FEDEX_TRACKING.matches(number) -> tr("admin_tsca_err_fedex")
            lines.isEmpty() -> tr("admin_tsca_err_desc")
            lines.size > TSCA_MAX_PRODUCTS -> tr("admin_tsca_err_lines")
            else -> ""
        }
        if (error.isNotEmpty()) return
        busy = true
        // Opened inside the click so popup blockers allow it; the PDF is pointed at it once it is built.
        val tab = window.open("", "_blank")
        MainScope().launch {
            try {
                val clean = cert.copy(
                    company = cert.company.trim(), address = cert.address.trim(), name = cert.name.trim(),
                    title = cert.title.trim(), phone = cert.phone.trim(), email = cert.email.trim(),
                )
                if (clean != certifier) runCatching { onSaveCertifier(clean) }
                showTscaPdf(buildTscaPdf(number, lines, clean), tab, "TSCA_$number.pdf")
                onClose()
            } catch (e: Throwable) {
                console.error("TSCA pdf failed", e)
                tab?.close()
                error = tr("admin_tsca_err_build")
                busy = false
            }
        }
    }

    Div({
        style {
            property("position", "fixed"); property("inset", "0")
            property("background", "rgba(0,0,0,0.60)"); property("z-index", "1100")
            property("display", "flex"); property("align-items", "center"); property("justify-content", "center")
            property("padding", "16px"); property("box-sizing", "border-box")
        }
        onClick { if (!busy) onClose() }
    }) {
        Div({
            style {
                property("background", surface); property("border-radius", "14px")
                property("width", "100%"); property("max-width", "440px"); property("max-height", "88vh")
                property("display", "flex"); property("flex-direction", "column")
                property("box-shadow", "0 24px 60px rgba(0,0,0,0.35)"); property("overflow", "hidden")
            }
            onClick { it.stopPropagation() }
        }) {
            Div({
                style {
                    property("padding", "18px 20px 14px"); property("border-bottom", "1px solid $border")
                    property("display", "flex"); property("align-items", "flex-start")
                    property("justify-content", "space-between"); property("gap", "12px")
                }
            }) {
                Div {
                    Div({ style { property("font-size", "15px"); property("font-weight", "700"); property("color", text) } }) {
                        Text(tr("admin_tsca_title"))
                    }
                    Div({ style { property("font-size", "12px"); property("color", sub); property("margin-top", "2px") } }) {
                        Text(customer)
                    }
                }
                Span({
                    style {
                        property("cursor", if (busy) "not-allowed" else "pointer"); property("font-size", "18px")
                        property("color", sub); property("line-height", "1"); property("flex-shrink", "0"); property("opacity", "0.7")
                    }
                    onClick { if (!busy) onClose() }
                }) { Text("✕") }
            }
            Div({
                style {
                    property("overflow-y", "auto"); property("padding", "16px 20px 20px")
                    property("display", "flex"); property("flex-direction", "column"); property("gap", "14px")
                }
            }) {
                TscaField(tr("admin_tsca_fedex_label"), tr("admin_tsca_fedex_hint"), sub) {
                    Input(InputType.Text) {
                        value(fedex)
                        onInput { ev -> fedex = ev.value; error = "" }
                        attr("inputmode", "numeric"); attr("autocomplete", "off")
                        ref { el -> el.focus(); onDispose { } }
                        style { tscaFieldStyle(border, inputBg, text) }
                    }
                }
                TscaField(tr("admin_tsca_desc_label"), tr("admin_tsca_desc_hint"), sub) {
                    TextArea(products) {
                        attr("rows", "4")
                        onInput { ev -> products = ev.value; error = "" }
                        style { tscaFieldStyle(border, inputBg, text); property("resize", "vertical"); property("line-height", "1.4") }
                    }
                }
                if (editCert) {
                    Div({ style { property("font-size", "12px"); property("font-weight", "700"); property("color", text) } }) { Text(tr("admin_tsca_certifier_title")) }
                    Div({ style { property("font-size", "11px"); property("color", sub) } }) { Text(tr("admin_tsca_certifier_hint")) }
                    @Composable
                    fun certInput(label: String, value: String, set: (String) -> Unit) {
                        TscaField(label, "", sub) {
                            Input(InputType.Text) {
                                value(value)
                                onInput { ev -> set(ev.value); error = "" }
                                style { tscaFieldStyle(border, inputBg, text) }
                            }
                        }
                    }
                    certInput(tr("admin_tsca_cert_name"), cert.name) { cert = cert.copy(name = it) }
                    certInput(tr("admin_tsca_cert_phone"), cert.phone) { cert = cert.copy(phone = it) }
                    certInput(tr("admin_tsca_cert_email"), cert.email) { cert = cert.copy(email = it) }
                    certInput(tr("admin_tsca_cert_title"), cert.title) { cert = cert.copy(title = it) }
                    certInput(tr("admin_tsca_cert_company"), cert.company) { cert = cert.copy(company = it) }
                    certInput(tr("admin_tsca_cert_address"), cert.address) { cert = cert.copy(address = it) }
                } else {
                    Div({ style { property("display", "flex"); property("align-items", "center"); property("gap", "8px"); property("font-size", "12px"); property("color", sub) } }) {
                        Span { Text("${tr("admin_tsca_certifier_title")}: ${cert.name}") }
                        Span({
                            style { property("color", "#60a5fa"); property("cursor", "pointer"); property("text-decoration", "underline") }
                            onClick { editCert = true }
                        }) { Text(tr("admin_tsca_certifier_edit")) }
                    }
                }
                if (error.isNotEmpty()) {
                    Div({ style { property("font-size", "12px"); property("color", "#ef4444") } }) { Text(error) }
                }
                Div({ style { property("display", "flex"); property("justify-content", "flex-end"); property("gap", "10px") } }) {
                    Button({
                        style {
                            property("background", "transparent"); property("color", text)
                            property("border", "1px solid $border"); property("border-radius", "8px")
                            property("padding", "8px 14px"); property("font-size", "13px"); property("font-weight", "600")
                            property("cursor", if (busy) "not-allowed" else "pointer"); property("font-family", "inherit")
                        }
                        onClick { if (!busy) onClose() }
                    }) { Text(tr("admin_cancel")) }
                    Button({
                        style {
                            property("background", if (busy) "#6b7280" else "#2563eb"); property("color", "white")
                            property("border", "none"); property("border-radius", "8px")
                            property("padding", "9px 18px"); property("font-size", "13px"); property("font-weight", "600")
                            property("cursor", if (busy) "not-allowed" else "pointer"); property("font-family", "inherit")
                        }
                        onClick { create() }
                    }) { Text(if (busy) tr("admin_working_ellipsis") else tr("admin_tsca_create")) }
                }
            }
        }
    }
}

@Composable
private fun TscaField(label: String, hint: String, sub: String, content: @Composable () -> Unit) {
    Div({ style { property("display", "flex"); property("flex-direction", "column"); property("gap", "4px") } }) {
        Span({ style { property("font-size", "12px"); property("font-weight", "600"); property("color", sub) } }) { Text(label) }
        content()
        Span({ style { property("font-size", "11px"); property("color", sub); property("opacity", "0.8") } }) { Text(hint) }
    }
}

private fun StyleScope.tscaFieldStyle(borderColor: String, inputBg: String, text: String) {
    property("border", "1px solid $borderColor"); property("border-radius", "6px")
    property("padding", "7px 9px"); property("font-size", "13px"); property("width", "100%")
    property("box-sizing", "border-box"); property("background", inputBg); property("color", text)
    property("outline", "none"); property("font-family", "inherit")
}
