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



// The "add refund" form for the Returns & Exchanges tab (AdminReturnsTab.kt). A refund is a
// reason == "Refund" entry in the same `losses` collection the Loss tab reads, so both stay in sync.

/**
 * The "add refund" modal. [prefill] is the order the Returns & Exchanges tab already picked: its
 * name and SKU are filled in and that exact order gets the refunded flag, instead of a fuzzy match.
 */
@Composable
internal fun RefundAddDialog(
    filterMonth: String,
    orders: MutableState<List<AdminOrder>>,
    losses: MutableState<List<LossEntry>>,
    prefill: AdminOrder?,
    isDark: Boolean, surface: String, border: String, text: String, sub: String, inputBg: String,
    onClose: () -> Unit,
) {
    Div({
        style {
            property("position", "fixed"); property("inset", "0")
            property("background", "rgba(0,0,0,0.55)")
            property("z-index", "1000")
            property("display", "flex"); property("align-items", "center"); property("justify-content", "center")
            property("padding", "16px"); property("box-sizing", "border-box")
        }
        onClick { onClose() }
    }) {
        Div({
            style {
                property("background", surface); property("border-radius", "12px")
                property("border", "1px solid $border"); property("padding", "24px")
                property("box-shadow", if (isDark) "0 8px 32px rgba(0,0,0,0.7)" else "0 8px 40px rgba(0,0,0,0.15)")
                property("width", "100%"); property("max-width", "560px")
                property("max-height", "85vh"); property("overflow-y", "auto"); property("box-sizing", "border-box")
                property("animation", "adminFormSlide 0.25s ease both")
            }
            onClick { it.stopPropagation() }
        }) {
            Div({ style { property("display", "flex"); property("align-items", "center"); property("justify-content", "space-between"); property("margin-bottom", "18px") } }) {
                Div({ style { property("font-size", "15px"); property("font-weight", "700"); property("color", text) } }) { Text(tr("admin_rf_add_title")) }
                Span({
                    style { property("cursor", "pointer"); property("color", sub); property("font-size", "18px"); property("line-height", "1") }
                    onClick { onClose() }
                }) { Text("×") }
            }
            if (prefill != null) {
                Div({ style { property("font-size", "12px"); property("color", sub); property("margin", "-8px 0 14px") } }) {
                    Text("${tr("admin_rf_linked_order")} ${listOf(prefill.receiverName, isoDayOf(prefill.orderDate), prefill.sku.ifBlank { "—" }).joinToString(" · ")}")
                }
            }
            RefundAddForm(filterMonth, orders, prefill, isDark, surface, border, text, sub, inputBg) { saved ->
                losses.value = losses.value + saved
                onClose()
            }
        }
    }
}

@Composable
private fun RefundAddForm(
    filterMonth: String,
    orders: MutableState<List<AdminOrder>>,
    prefill: AdminOrder?,
    isDark: Boolean, surface: String, border: String, text: String, sub: String, inputBg: String,
    onSaved: (LossEntry) -> Unit
) {
    var name by remember { mutableStateOf(prefill?.receiverName.orEmpty()) }
    var sku by remember { mutableStateOf(prefill?.sku.orEmpty()) }
    var cost by remember { mutableStateOf("") }
    var isFreightReturn by remember { mutableStateOf(false) }
    var isSaving by remember { mutableStateOf(false) }
    var saveMsg by remember { mutableStateOf("") }
    var saveErr by remember { mutableStateOf(false) }

    Div({
        style {
            property("display", "grid")
            property("grid-template-columns", "1fr 1fr"); property("gap", "12px")
        }
    }) {
        RField(tr("admin_rf_customer_name"), sub) {
            Input(InputType.Text) { value(name); onInput { e -> name = e.value }; fldStyle(border, inputBg, text) }
        }
        RField(tr("admin_col_sku"), sub) {
            Input(InputType.Text) { value(sku); onInput { e -> sku = e.value }; fldStyle(border, inputBg, text) }
        }
        RField(tr("admin_rf_cost"), sub) {
            Input(InputType.Number) { value(cost); onInput { e -> cost = e.target.asDynamic().value as String }; attr("step", "0.01"); fldStyle(border, inputBg, text) }
        }

        Label(attrs = {
            style {
                property("grid-column", "1 / -1"); property("display", "flex"); property("align-items", "center"); property("gap", "8px")
                property("cursor", "pointer"); property("font-size", "13px"); property("font-weight", "500"); property("color", text)
            }
        }) {
            Input(InputType.Checkbox) {
                checked(isFreightReturn)
                onInput { isFreightReturn = it.target.asDynamic().checked as Boolean }
                style { property("width", "16px"); property("height", "16px"); property("accent-color", "#d97706"); property("cursor", "pointer") }
            }
            Text(tr("admin_rf_freight_return_hint"))
        }

        Div({ style { property("grid-column", "1 / -1"); property("display", "flex"); property("align-items", "center"); property("gap", "12px"); property("justify-content", "flex-end") } }) {
            if (saveMsg.isNotEmpty()) {
                Div({ style { property("font-size", "12px"); property("font-weight", "600"); property("color", if (saveErr) "#ef4444" else "#10b981"); property("margin-right", "auto") } }) { Text(saveMsg) }
            }
            Button({
                style {
                    property("background", if (isSaving) "#f87171" else "#ef4444")
                    property("color", "white"); property("border", "none"); property("border-radius", "8px")
                    property("padding", "9px 22px"); property("font-size", "13px"); property("font-weight", "600")
                    property("cursor", if (isSaving) "not-allowed" else "pointer"); property("font-family", "inherit")
                }
                onClick {
                    if (isSaving || name.isBlank() || cost.isBlank()) return@onClick
                    isSaving = true
                    MainScope().launch {
                        try {
                            val today = js("new Date().toISOString().slice(0,10)") as String
                            val entry = LossEntry(
                                id = "loss_${js("Date.now()").toString()}",
                                reason = "Refund",
                                name = name.trim(),
                                sku = sku.trim(),
                                cost = cost.toDoubleOrNull() ?: 0.0,
                                date = today,
                                month = filterMonth,
                                isFreightReturn = isFreightReturn
                            )
                            fsSaveLoss(entry)

                            val match = prefill?.let { pf -> orders.value.firstOrNull { it.id == pf.id } ?: pf }
                                ?: findMatchingOrder(orders.value, entry.name, entry.sku, entry.date)
                            val matchNote = if (match != null) {
                                val updated = match.copy(isRefunded = true)
                                fsUpdateOrder(updated)
                                orders.value = orders.value.map { if (it.id == updated.id) updated else it }
                                " ${tr("admin_rf_matched")} \"${match.receiverName}\""
                            } else " ${tr("admin_rf_no_match")}"

                            saveErr = false; saveMsg = "${tr("admin_rf_recorded")}$matchNote"
                            onSaved(entry)
                        } catch (e: Exception) {
                            saveErr = true; saveMsg = "${tr("admin_error_prefix")} ${e.message}"
                        }
                        isSaving = false
                    }
                }
            }) { Text(if (isSaving) tr("admin_saving_ellipsis") else tr("admin_rf_save")) }
        }
    }
}

@Composable
private fun RField(label: String, sub: String, content: @Composable () -> Unit) {
    Div({ style { property("display", "flex"); property("flex-direction", "column"); property("gap", "4px") } }) {
        Div({ style { property("font-size", "11px"); property("font-weight", "700"); property("color", sub) } }) { Text(label) }
        content()
    }
}
