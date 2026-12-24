package com.orderpanel.pages.admin

import androidx.compose.runtime.*
import com.orderpanel.strings.tr
import kotlinx.coroutines.launch
import org.jetbrains.compose.web.attributes.InputType
import org.jetbrains.compose.web.attributes.value
import org.jetbrains.compose.web.dom.*

// The order edit dialog: the one place an order's accounts change (costs, flags, status, tracking). A save
// recomputes netProfit = profit − shipping − tariff − product. EPP (marketplace purchase protection paid
// the buyer) forces status Delivered: nothing left to ship or track, but the badge keeps it apart from a
// real delivery. Dates are written as ISO (ADR-0006).

@Composable
internal fun OrderEditDialog(order: AdminOrder, onSaved: (AdminOrder) -> Unit, onClose: () -> Unit) {
    val scope = rememberCoroutineScope()
    var name by remember { mutableStateOf(order.receiverName) }
    var tracking by remember { mutableStateOf(order.trackingNumber) }
    var cargo by remember { mutableStateOf(order.cargoCompany) }
    var status by remember { mutableStateOf(order.status) }
    var shipDate by remember { mutableStateOf(isoDayOf(order.shippingDate)) }
    var profit by remember { mutableStateOf(order.profit.money()) }
    var shipCost by remember { mutableStateOf(order.shippingCost.money()) }
    var tariff by remember { mutableStateOf(order.tariffCost.money()) }
    var prodCost by remember { mutableStateOf(order.productCost.money()) }
    var isAd by remember { mutableStateOf(order.isOffsideAd) }
    var isRefunded by remember { mutableStateOf(order.isRefunded) }
    var isEpp by remember { mutableStateOf(order.isEpp) }
    var saving by remember { mutableStateOf(false) }
    var error by remember { mutableStateOf("") }

    fun save() {
        val p = profit.toDoubleOrNull(); val s = shipCost.toDoubleOrNull(); val t = tariff.toDoubleOrNull(); val c = prodCost.toDoubleOrNull()
        if (name.isBlank() || p == null || s == null || t == null || c == null) { error = tr("admin_edit_err_invalid"); return }
        val newStatus = if (isEpp) "Delivered" else status
        val updated = order.copy(
            receiverName = name.trim(), trackingNumber = tracking.trim(), cargoCompany = cargo, status = newStatus,
            shippingDate = shipDate, profit = p, shippingCost = s, tariffCost = t, productCost = c,
            netProfit = p - s - t - c, isOffsideAd = isAd, isRefunded = isRefunded, isEpp = isEpp,
            deliveryDate = when {
                isEpp -> ""
                newStatus == "Delivered" -> order.deliveryDate.ifBlank { todayKey() }
                else -> order.deliveryDate
            },
        )
        saving = true; error = ""
        scope.launch {
            try { fsUpdateOrder(updated); onSaved(updated) }
            catch (e: Throwable) { error = "${tr("admin_err_save_failed")} ${e.message ?: ""}" }
            finally { saving = false }
        }
    }

    Div({
        style {
            property("position", "fixed"); property("inset", "0"); property("z-index", "9500"); property("background", "rgba(0,0,0,0.65)")
            property("display", "flex"); property("align-items", "flex-start"); property("justify-content", "center")
            property("padding", "48px 16px"); property("overflow-y", "auto"); property("box-sizing", "border-box")
        }
        onClick { onClose() }
    }) {
        Div({
            style {
                property("width", "100%"); property("max-width", "560px"); property("background", P.surface); property("color", P.text)
                property("border", "1px solid ${P.border}"); property("border-radius", "12px"); property("padding", "22px")
                property("display", "flex"); property("flex-direction", "column"); property("gap", "14px"); property("box-sizing", "border-box")
            }
            onClick { it.stopPropagation() }
        }) {
            Div({ style { property("font-size", "18px"); property("font-weight", "700") } }) { Text("${tr("admin_edit_title")} · ${order.receiverName}") }
            Div({ style { property("display", "grid"); property("grid-template-columns", "repeat(auto-fit, minmax(150px, 1fr))"); property("gap", "12px") } }) {
                Field(tr("admin_col_receiver")) { TextIn(name) { name = it } }
                Field(tr("admin_col_tracking")) { TextIn(tracking) { tracking = it } }
                Field(tr("admin_col_cargo")) {
                    Select({
                        onInput { cargo = it.target.asDynamic().value as String }
                        style { inputStyle() }
                    }) {
                        listOf("", "Shipentegra", "UPS", "FedEx").forEach { c ->
                            Option(c, { value(c); if (c == cargo) attr("selected", "selected") }) { Text(c.ifEmpty { "—" }) }
                        }
                    }
                }
                Field(tr("admin_col_status")) {
                    Select({
                        if (isEpp) attr("disabled", "")
                        onInput { status = it.target.asDynamic().value as String }
                        style { inputStyle() }
                    }) {
                        listOf("Processing", "Shipped", "Delivered").forEach { st ->
                            Option(st, { value(st); if (st == status) attr("selected", "selected") }) {
                                Text(when (st) { "Processing" -> tr("admin_status_processing"); "Shipped" -> tr("admin_status_shipped"); else -> tr("admin_status_delivered") })
                            }
                        }
                    }
                }
                Field(tr("admin_col_ship_date")) {
                    Input(InputType.Date) { value(shipDate); onInput { shipDate = it.value }; style { inputStyle() } }
                }
                Field(tr("admin_od_earned")) { TextIn(profit) { profit = it } }
                Field(tr("admin_col_ship_cost")) { TextIn(shipCost) { shipCost = it } }
                Field(tr("admin_dist_slice_tariff")) { TextIn(tariff) { tariff = it } }
                Field(tr("admin_col_prod_cost")) { TextIn(prodCost) { prodCost = it } }
            }
            Div({ style { property("display", "flex"); property("flex-wrap", "wrap"); property("gap", "16px"); property("font-size", "13px") } }) {
                Flag(tr("admin_flag_ad"), isAd) { isAd = it }
                Flag(tr("admin_flag_refunded"), isRefunded) { isRefunded = it }
                Flag(tr("admin_flag_epp"), isEpp, tr("admin_epp_tooltip")) { isEpp = it }
            }
            if (error.isNotEmpty()) Div({ style { property("color", P.risk); property("font-size", "13px") } }) { Text(error) }
            Div({ style { property("display", "flex"); property("justify-content", "flex-end"); property("gap", "8px") } }) {
                OrdersButton(tr("admin_cancel"), kind = OrdersButtonKind.Ghost) { onClose() }
                OrdersButton(if (saving) tr("admin_saving") else tr("admin_save"), kind = OrdersButtonKind.Primary, enabled = !saving) { save() }
            }
        }
    }
}

private fun org.jetbrains.compose.web.css.StyleScope.inputStyle() {
    property("width", "100%"); property("box-sizing", "border-box"); property("background", P.input); property("color", P.text)
    property("border", "1px solid ${P.border}"); property("border-radius", "8px"); property("padding", "8px 10px")
    property("font-size", "13px"); property("font-family", "inherit")
}

@Composable
private fun Field(label: String, content: @Composable () -> Unit) {
    Div({ style { property("display", "flex"); property("flex-direction", "column"); property("gap", "5px") } }) {
        Span({ style { property("font-size", "12px"); property("color", P.sub); property("font-weight", "600") } }) { Text(label) }
        content()
    }
}

@Composable
private fun TextIn(value: String, onChange: (String) -> Unit) {
    Input(InputType.Text) { value(value); onInput { onChange(it.value) }; style { inputStyle() } }
}

@Composable
private fun Flag(label: String, checked: Boolean, title: String = "", onChange: (Boolean) -> Unit) {
    Label(attrs = {
        if (title.isNotEmpty()) attr("title", title)
        style { property("display", "flex"); property("align-items", "center"); property("gap", "6px"); property("cursor", "pointer") }
    }) {
        Input(InputType.Checkbox) {
            checked(checked)
            onInput { onChange(it.target.asDynamic().checked as Boolean) }
            style { property("accent-color", P.accent) }
        }
        Text(label)
    }
}
