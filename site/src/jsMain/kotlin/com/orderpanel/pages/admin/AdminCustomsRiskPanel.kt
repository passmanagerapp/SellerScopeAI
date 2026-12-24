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

import dev.gitlive.firebase.Firebase
import dev.gitlive.firebase.firestore.firestore
import kotlinx.browser.localStorage
import kotlinx.serialization.Serializable

// Proactive "stuck in customs" alert. Any shipment that has left (has a shippingDate) and isn't
// yet Delivered after CUSTOMS_RISK_DAYS elapsed days — counting every weekday AND Saturday,
// skipping only Sundays — is, regardless of destination country, very likely held in customs.
// Surfaced as a card in the Orders tab's Today section so the admin can chase ShipEntegra by email
// before it turns into a freight-return loss (see the "Navlun İade" flag / project_freight_return).
//
// Covers admin_orders + the standalone replacements collection; scans ALL months, not the one in
// view. Per row: "ShipEntegra'ya mail" opens a prefilled Gmail compose tab (browser, from the
// admin's own Gmail — server-side send was dropped because Railway blocks outbound SMTP and
// Resend can't send From: a @gmail.com address); "Sil" removes the row (real delete for a
// replacement, reversible per-browser hide for an order). A row also clears itself once the
// shipping-sync cron flips status/deliveryStatus to Delivered. This replaced the old manual
// "Gümrük Gecikmesi" (customDelay) order flag, which has since been removed.
//
// Clicking the mail button also starts a reply follow-up (customs_followups/{tracking}): the
// server's CronCustomsReplies.kt finds ShipEntegra's answer in Gmail and writes a summary back,
// shown in a line under the row. The click is the only "sent" signal the panel has.
//
// The "Belge" column hosts the paperwork customs asks for. Today that is the TSCA certificate:
// "📄 TSCA" opens TscaDialog (AdminTscaDialog.kt), which asks for the FedEx tracking number and
// the product description and opens the filled PDF (AdminTscaPdf.kt). Nothing is written to Firestore.

private const val CUSTOMS_RISK_DAYS = 5

// Only shipments of the last CUSTOMS_RISK_WINDOW_DAYS are watched, so an old undelivered backlog (or
// orders imported from a CSV without a delivery status) isn't surfaced. Lexical compare on "YYYY-MM-DD".
private const val CUSTOMS_RISK_WINDOW_DAYS = 45
private val CUSTOMS_RISK_SINCE: String get() = isoDayOf(Date(Date.now() - CUSTOMS_RISK_WINDOW_DAYS * 86_400_000.0).toISOString())

// ShipEntegra's shipment-tracking support address (Gmail compose "to").
private const val MAIL_TO = "takip@shipentegra.com"

private const val DISMISSED_KEY = "customsRiskDismissed"

private class RiskRow(
    val kind: String,          // "Sipariş" | "Replacement"
    val receiver: String,
    val country: String,
    val carrier: String,       // label carrier ("FedEx", "UPS Express", …); blank when unknown
    val sku: String,
    val shipDate: String,      // YYYY-MM-DD
    val days: Int,
    val tracking: String,
    val replId: String,        // ReplacementEntry.id when kind == "Replacement", else ""
    val order: AdminOrder?,           // source row, for the "↻" tracking refresh
    val repl: ReplacementEntry?,
) {
    // Stable id for the per-browser "Sil" dismissal set (order rows only).
    val key: String get() = tracking.ifBlank { "$kind|$receiver|$shipDate" }
}

// Elapsed days since shipDate counting Mon–Sat, skipping only Sundays. shipDate is day 0; counts
// the day after shipDate through today (browser-local). Blank / short / unparseable → -1.
private fun daysSinceExclSunday(shipDate: String): Int {
    val iso = isoDayOf(shipDate)
    if (iso.length < 10) return -1
    val parts = iso.split("-")
    val y  = parts.getOrNull(0)?.toIntOrNull() ?: return -1
    val mo = parts.getOrNull(1)?.toIntOrNull() ?: return -1
    val d  = parts.getOrNull(2)?.toIntOrNull() ?: return -1
    val now = Date()
    val todayMs = Date(now.getFullYear(), now.getMonth(), now.getDate()).getTime()
    var count = 0
    var cur = Date(y, mo - 1, d + 1)
    while (cur.getTime() <= todayMs) {
        if (cur.getDay() != 0) count++       // getDay(): 0 = Sunday
        cur = Date(cur.getFullYear(), cur.getMonth(), cur.getDate() + 1)
    }
    return count
}

// Rendered once before auth settles, so no uid yet means "nothing hidden" rather than a crash.
private fun dismissedKey(): String? = runCatching { "$DISMISSED_KEY:${currentUid()}" }.getOrNull()

internal fun loadCustomsDismissed(): Set<String> =
    dismissedKey()?.let { localStorage.getItem(it) }?.split("\n")?.filter { it.isNotBlank() }?.toSet() ?: emptySet()

private fun saveDismissed(s: Set<String>) { dismissedKey()?.let { localStorage.setItem(it, s.joinToString("\n")) } }

private fun enc(s: String): String = js("encodeURIComponent(s)") as String

private fun mailSubject(r: RiskRow) = "${tr("admin_cr_mail_subject_prefix")} ${r.tracking}"

private fun mailBody(r: RiskRow): String = buildString {
    append("${tr("admin_cr_mail_greeting")}\n\n")
    append("${tr("admin_cr_mail_body_a")} ${r.days} ${tr("admin_cr_mail_body_b")}\n\n")
    append("${tr("admin_cr_mail_l_tracking")} ${r.tracking}\n")
    append("${tr("admin_cr_mail_l_receiver")} ${r.receiver}\n")
    if (r.country.isNotBlank() && r.country != "—") append("${tr("admin_cr_mail_l_country")} ${r.country}\n")
    append("${tr("admin_cr_mail_l_shipdate")} ${r.shipDate}\n")
    if (r.sku.isNotBlank() && r.sku != "—") append("${tr("admin_cr_mail_l_sku")} ${r.sku}\n")
    append("\n${tr("admin_cr_mail_closing")}")
}

// Gmail web compose URL — opens a prefilled draft in a new browser tab, from the admin's own
// logged-in Gmail (not the OS mail app).
private fun gmailComposeUrl(r: RiskRow): String =
    "https://mail.google.com/mail/?view=cm&fs=1&to=$MAIL_TO&su=${enc(mailSubject(r))}&body=${enc(mailBody(r))}"

// ── Reply follow-up ─────────────────────────────────────────────────────────
// One doc per mailed shipment, keyed by the tracking number the mail subject carries. The panel
// writes it (waiting) on the mail click; CronCustomsReplies.kt fills the rest — see its KDoc for
// the check schedule. Flat String/Boolean fields only (no lists — GitLive empty-list bug).

private const val FS_CUSTOMS_FOLLOWUPS_COL = "customs_followups"
private const val FU_WAITING = "waiting"
private const val FU_ANSWERED = "answered"
private const val FU_NO_REPLY = "no_reply"

internal data class CustomsFollowup(
    val id: String = "",
    val tracking: String = "",
    val receiver: String = "",
    val sentAt: String = "",             // ISO-8601, browser clock at the mail click
    val status: String = FU_WAITING,     // waiting | answered | no_reply
    val nextCheckAt: String = "",        // ISO-8601, stamped by the server
    val lastError: String = "",
    val autoAckSeen: Boolean = false,    // only a helpdesk "request received" mail so far
    val replyAt: String = "",
    val replyFrom: String = "",
    val replySummary: String = "",       // Turkish, written by the server's AI summary (blank without OpenAI)
    val replyDocuments: String = "",     // newline-joined documents ShipEntegra asks for
    val replyText: String = "",
)

// Doc users/{uid}/customs_followups/{tracking}: the scheduling fields are plain (the server queries
// `status`); the receiver is in `enc` (written here) and the reply in `replyEnc` (written by the server),
// both EncryptedPayload-style strings under the user's key.
private fun followupCol() = db.collection("users").document(currentUid()).collection(FS_CUSTOMS_FOLLOWUPS_COL)

private suspend fun decryptJson(payload: String): dynamic {
    if (payload.isBlank()) return null
    return try { JSON.parse<dynamic>(com.orderpanel.crypto.decrypt(payload, currentUid())) } catch (_: Throwable) { null }
}

private suspend fun fsLoadCustomsFollowups(): List<CustomsFollowup> = try {
    followupCol().get().documents.mapNotNull { doc ->
        try {
            fun str(k: String) = runCatching { doc.get<String?>(k) }.getOrNull().orEmpty()
            val own = decryptJson(str("enc"))
            val reply = decryptJson(str("replyEnc"))
            CustomsFollowup(
                id = doc.id, tracking = str("tracking").ifBlank { doc.id },
                receiver = (own?.receiver as? String).orEmpty(),
                sentAt = str("sentAt"), status = str("status").ifBlank { FU_WAITING },
                nextCheckAt = str("nextCheckAt"), lastError = str("lastError"),
                autoAckSeen = runCatching { doc.get<Boolean?>("autoAckSeen") }.getOrNull() ?: false,
                replyAt = str("replyAt"),
                replyFrom = (reply?.replyFrom as? String).orEmpty(),
                replySummary = (reply?.replySummary as? String).orEmpty(),
                replyDocuments = (reply?.replyDocuments as? String).orEmpty(),
                replyText = (reply?.replyText as? String).orEmpty(),
            )
        } catch (e: Throwable) { null }
    }
} catch (e: Throwable) { emptyList() }

// A full set(): mailing the same shipment again restarts its follow-up from scratch.
private suspend fun fsStartCustomsFollowup(f: CustomsFollowup) {
    val own: dynamic = js("({})")
    own.receiver = f.receiver
    val enc = com.orderpanel.crypto.encrypt(JSON.stringify(own), currentUid())
    followupCol().document(f.id).set(mapOf("tracking" to f.tracking, "sentAt" to f.sentAt, "status" to FU_WAITING, "enc" to enc))
}

// ISO timestamp → "25.09 14:32" in the browser's zone.
private fun fmtStamp(iso: String): String {
    if (iso.isBlank()) return ""
    val d = Date(iso)
    if (d.getTime().isNaN()) return iso
    fun p(n: Int) = n.toString().padStart(2, '0')
    return "${p(d.getDate())}.${p(d.getMonth() + 1)} ${p(d.getHours())}:${p(d.getMinutes())}"
}

private fun riskRows(orders: List<AdminOrder>, replacements: List<ReplacementEntry>): List<RiskRow> = buildList {
    orders.forEach { o ->
        if (o.status != "Delivered" && !o.isEpp && isoDayOf(o.shippingDate) >= CUSTOMS_RISK_SINCE) {
            val d = daysSinceExclSunday(o.shippingDate)
            if (d >= CUSTOMS_RISK_DAYS) add(
                RiskRow(
                    "Sipariş", o.receiverName, o.country.ifBlank { "—" }, carrierOf(o), o.sku.ifBlank { "—" },
                    isoDayOf(o.shippingDate), d, o.trackingNumber.ifBlank { o.seOrderId }, "", o, null
                )
            )
        }
    }
    replacements.forEach { r ->
        if (r.deliveryStatus != "Delivered" && isoDayOf(r.shippingDate) >= CUSTOMS_RISK_SINCE) {
            val d = daysSinceExclSunday(r.shippingDate)
            if (d >= CUSTOMS_RISK_DAYS) add(
                RiskRow(
                    "Replacement", r.receiverName, "—", "", r.sku.ifBlank { "—" },
                    isoDayOf(r.shippingDate), d, r.trackingNumber.ifBlank { r.seOrderId }, r.id, null, r
                )
            )
        }
    }
}.sortedByDescending { it.days }

/** Rows still asking for attention: everything at risk except the orders hidden with "Sil". */
internal fun customsRiskCount(orders: List<AdminOrder>, replacements: List<ReplacementEntry>, dismissed: Set<String>): Int =
    riskRows(orders, replacements).count { it.replId.isNotEmpty() || it.key !in dismissed }

internal fun customsRiskOrderIds(orders: List<AdminOrder>): Set<String> =
    riskRows(orders, emptyList()).mapNotNull { it.order?.id }.toSet()

// The body of the "Gümrük riski" card on the Orders tab's Today section (AdminOrdersToday.kt).
@Composable
internal fun CustomsRiskPanel(
    orders: MutableState<List<AdminOrder>>,
    replacements: MutableState<List<ReplacementEntry>>,
    dismissed: MutableState<Set<String>>,
    inputBg: String,
    // The page's single tracking-detail modal, same as the Returns & Exchanges drawer — the "↻" next to each
    // tracking number runs the ledger's refresh flow (AdminTrackingRefresh.kt).
    setTrackingDialog: (ShipmentData?) -> Unit,
    setTrackingDialogName: (String) -> Unit,
    setTrackingDialogError: (String) -> Unit,
    onSaveCertifier: suspend (TscaCertifier) -> Unit,
) {
    var refreshingKey by remember { mutableStateOf<String?>(null) }
    var showDismissed by remember { mutableStateOf(false) }
    var pendingDeleteRepl by remember { mutableStateOf<String?>(null) }
    var tscaRow by remember { mutableStateOf<RiskRow?>(null) }
    var followups by remember { mutableStateOf<Map<String, CustomsFollowup>>(emptyMap()) }
    var expandedReply by remember { mutableStateOf<String?>(null) }

    // Read on every open, so a reply the server wrote meanwhile shows up without a page reload.
    LaunchedEffect(Unit) { followups = fsLoadCustomsFollowups().associateBy { it.id } }

    val allRows = riskRows(orders.value, replacements.value)
    val rows = allRows.filter { it.replId.isNotEmpty() || it.key !in dismissed.value }
    val hiddenRows = allRows.filter { it.replId.isEmpty() && it.key in dismissed.value }

    // Same guards as the source tables: an order row only has "↻" for a ShipEntegra shipment
    // (what the tracking endpoint can look up), a replacement for any tracking number.
    fun canRefresh(r: RiskRow): Boolean =
        r.order?.let { it.trackingNumber.isNotEmpty() && it.cargoCompany.equals("Shipentegra", ignoreCase = true) }
            ?: r.repl?.let { it.trackingNumber.isNotEmpty() }
            ?: false

    fun refresh(r: RiskRow) {
        if (refreshingKey == r.key || !canRefresh(r)) return
        refreshingKey = r.key
        setTrackingDialogName(r.receiver)
        MainScope().launch {
            val (data, err) = r.order?.let { refreshOrderTracking(it, orders) }
                ?: r.repl?.let { refreshReplacementTracking(it, replacements) }
                ?: (null to "")
            setTrackingDialogError(err)
            setTrackingDialog(data)
            refreshingKey = null
        }
    }

    fun startFollowup(r: RiskRow) {
        if (r.tracking.isBlank()) return
        val f = CustomsFollowup(id = r.tracking, tracking = r.tracking, receiver = r.receiver, sentAt = Date().toISOString())
        followups = followups + (f.id to f)
        MainScope().launch { runCatching { fsStartCustomsFollowup(f) } }
    }

    fun sil(r: RiskRow) {
        if (r.replId.isNotEmpty()) {
            pendingDeleteRepl = r.replId
        } else {
            dismissed.value = dismissed.value + r.key
            saveDismissed(dismissed.value)
        }
    }

    if (rows.isEmpty() && hiddenRows.isEmpty()) {
        Div({ style { property("padding", "14px 16px"); property("font-size", "13px"); property("color", P.sub) } }) {
            Text("${tr("admin_cr_empty_a")} $CUSTOMS_RISK_SINCE ${tr("admin_cr_empty_b")} $CUSTOMS_RISK_DAYS ${tr("admin_cr_empty_c")}")
        }
    }

    rows.forEachIndexed { i, r ->
        val dayColor = if (r.days >= 10) P.risk else P.warn
        Div({
            style {
                property("padding", "10px 16px")
                if (i > 0) property("border-top", "1px solid ${P.border}")
            }
        }) {
            Div({ style { property("display", "flex"); property("flex-wrap", "wrap"); property("align-items", "center"); property("gap", "6px 14px") } }) {
                Div({ style { property("flex", "1 1 320px"); property("min-width", "0"); property("display", "flex"); property("flex-direction", "column"); property("gap", "2px") } }) {
                    Div({ style { property("display", "flex"); property("flex-wrap", "wrap"); property("align-items", "baseline"); property("gap", "2px 8px") } }) {
                        Span({ style { property("font-family", ORDERS_FONT); property("font-weight", "600"); property("font-size", "14px") } }) { Text(r.sku) }
                        Span({ style { property("font-weight", "600"); property("font-size", "13.5px") } }) { Text(r.receiver) }
                        val place = listOfNotNull(r.country.takeIf { it != "—" }, r.carrier.ifBlank { null }).joinToString(" · ")
                        if (place.isNotEmpty()) Span({ style { property("font-size", "12px"); property("color", P.sub) } }) { Text(place) }
                        if (r.replId.isNotEmpty()) OrdersBadge(tr("admin_cr_kind_replacement"), P.info, P.infoBg)
                    }
                    Div({ style { property("display", "flex"); property("flex-wrap", "wrap"); property("align-items", "center"); property("gap", "2px 8px"); property("font-size", "11.5px"); property("font-family", ORDERS_FONT); property("color", P.sub) } }) {
                        Span({ style { property("color", dayColor); property("font-weight", "700") } }) { Text("${r.days} ${tr("admin_cr_days_unit")}") }
                        Span { Text(r.tracking.ifBlank { "—" }) }
                        if (canRefresh(r)) {
                            val isRefreshing = refreshingKey == r.key
                            Button({
                                if (isRefreshing) attr("disabled", "")
                                attr("aria-label", tr("admin_od_refresh_tracking"))
                                attr("title", tr("admin_od_refresh_tracking"))
                                style {
                                    property("border", "0"); property("background", "transparent"); property("padding", "0 2px"); property("color", P.accent)
                                    property("font-size", "13px"); property("line-height", "1"); property("cursor", if (isRefreshing) "default" else "pointer")
                                    if (isRefreshing) property("animation", "adminSpin 0.75s linear infinite")
                                }
                                onClick { refresh(r) }
                            }) { Text("↻") }
                        }
                        Span { Text("${shortDate(r.shipDate)} ${tr("admin_ol_left_suffix")}") }
                    }
                }
                Div({ style { property("display", "flex"); property("flex-wrap", "wrap"); property("gap", "8px"); property("align-items", "center") } }) {
                    OrdersButton(tr("admin_cr_tsca_btn")) { tscaRow = r }
                    A(href = gmailComposeUrl(r), attrs = {
                        attr("target", "_blank"); attr("rel", "noopener noreferrer")
                        onClick { startFollowup(r) }
                        style {
                            property("display", "inline-flex"); property("align-items", "center"); property("min-height", "38px"); property("box-sizing", "border-box")
                            property("padding", "0 13px"); property("border-radius", "8px"); property("background", P.accent); property("color", P.ink)
                            property("font-size", "12.5px"); property("font-weight", "600"); property("text-decoration", "none"); property("white-space", "nowrap")
                        }
                    }) { Text(tr("admin_cr_mail_btn")) }
                    OrdersButton(tr("admin_delete"), kind = OrdersButtonKind.Danger) { sil(r) }
                }
            }
            followups[r.tracking]?.let { f ->
                FollowupLine(f, expanded = expandedReply == f.id,
                    onToggle = { expandedReply = if (expandedReply == f.id) null else f.id })
            }
        }
    }

    if (hiddenRows.isNotEmpty()) {
        Div({
            style {
                property("padding", "10px 16px"); property("font-size", "12px"); property("color", P.sub)
                property("display", "flex"); property("align-items", "center"); property("gap", "8px")
                if (rows.isNotEmpty()) property("border-top", "1px solid ${P.border}")
            }
        }) {
            Text("${hiddenRows.size} ${tr("admin_cr_hidden_suffix")}")
            OrdersButton(if (showDismissed) tr("admin_hide") else tr("admin_show"), kind = OrdersButtonKind.Ghost, minHeight = "28px") {
                showDismissed = !showDismissed
            }
        }
        if (showDismissed) {
            hiddenRows.forEach { r ->
                Div({
                    style {
                        property("display", "flex"); property("flex-wrap", "wrap"); property("align-items", "center"); property("gap", "6px 14px")
                        property("padding", "8px 16px"); property("border-top", "1px solid ${P.border}"); property("font-size", "12.5px"); property("color", P.sub)
                    }
                }) {
                    Span({ style { property("font-weight", "600"); property("flex", "1 1 180px") } }) { Text(r.receiver) }
                    Span { Text("${r.days} ${tr("admin_cr_days_unit")}") }
                    Span({ style { property("font-family", ORDERS_FONT) } }) { Text(r.tracking.ifBlank { "—" }) }
                    OrdersButton(tr("admin_cr_undo"), kind = OrdersButtonKind.Ghost, minHeight = "28px") {
                        dismissed.value = dismissed.value - r.key
                        saveDismissed(dismissed.value)
                    }
                }
            }
        }
    }

    pendingDeleteRepl?.let { replId ->
        ConfirmDialog(
            isOpen = true,
            message = tr("admin_cr_delete_repl_confirm"),
            onConfirm = {
                MainScope().launch {
                    fsDeleteReplacement(replId)
                    replacements.value = replacements.value.filter { it.id != replId }
                }
                pendingDeleteRepl = null
            },
            onDismiss = { pendingDeleteRepl = null }
        )
    }

    tscaRow?.let { r ->
        TscaDialog(
            customer = r.receiver,
            surface = P.surface, border = P.border, text = P.text, sub = P.sub, inputBg = inputBg,
            onClose = { tscaRow = null },
            initialFedex = r.order?.takeIf { it.lastMileCarrier == "FedEx" }?.lastMileTrackingNumber
                ?: r.order?.let { tscaFedexFor(it.trackingNumber, it.cargoCompany) }.orEmpty(),
            onSaveCertifier = onSaveCertifier,
            initialProducts = tscaOrderProduct(),
        )
    }
}

// The follow-up line under a mailed row: waiting (with the next check time), ShipEntegra's
// summarised reply (+ requested documents and the full text on demand), or "no reply".
@Composable
private fun FollowupLine(f: CustomsFollowup, expanded: Boolean, onToggle: () -> Unit) {
    Div({ style { property("margin-top", "6px"); property("font-size", "12.5px"); property("line-height", "1.45") } }) {
        when (f.status) {
            FU_ANSWERED -> {
                Div {
                    Span({ style { property("font-weight", "700") } }) {
                        Text("${tr("admin_cr_fu_reply")} (${fmtStamp(f.replyAt)}): ")
                    }
                    Text(f.replySummary)
                }
                val docs = f.replyDocuments.split("\n").map { it.trim() }.filter { it.isNotEmpty() }
                if (docs.isNotEmpty()) {
                    Div({ style { property("color", P.risk); property("font-weight", "700"); property("margin-top", "2px") } }) {
                        Text("${tr("admin_cr_fu_docs_expected")} ${docs.joinToString(", ")}")
                    }
                }
                if (f.replyText.isNotBlank()) {
                    Button({
                        style {
                            property("border", "0"); property("background", "transparent"); property("padding", "2px 0"); property("cursor", "pointer")
                            property("font-family", "inherit"); property("color", P.sub); property("font-size", "11.5px"); property("text-decoration", "underline")
                        }
                        onClick { onToggle() }
                    }) { Text(if (expanded) tr("admin_hide") else tr("admin_cr_fu_show_full")) }
                    if (expanded) {
                        Div({
                            style {
                                property("margin-top", "6px"); property("padding", "8px 10px"); property("border-radius", "6px")
                                property("border", "1px solid ${P.border}"); property("white-space", "pre-wrap"); property("background", P.head)
                                property("max-height", "260px"); property("overflow", "auto")
                            }
                        }) { Text(f.replyText) }
                    }
                }
            }
            FU_NO_REPLY -> Div({ style { property("color", P.sub) } }) { Text(tr("admin_cr_fu_no_reply")) }
            else -> Div({ style { property("color", P.sub) } }) {
                Text(buildString {
                    append("${tr("admin_cr_fu_waiting")} · ${tr("admin_cr_fu_mailed")} ${fmtStamp(f.sentAt)}")
                    if (f.nextCheckAt.isNotBlank()) append(" · ${tr("admin_cr_fu_next_check")} ${fmtStamp(f.nextCheckAt)}")
                    if (f.autoAckSeen) append(" · ${tr("admin_cr_fu_auto_ack")}")
                })
                if (f.lastError.isNotBlank()) {
                    Div({ style { property("color", P.warn) } }) { Text("${tr("admin_cr_fu_last_error")} ${f.lastError}") }
                }
            }
        }
    }
}
