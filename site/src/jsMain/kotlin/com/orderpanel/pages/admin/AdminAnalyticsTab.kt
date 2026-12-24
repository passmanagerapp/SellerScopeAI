package com.orderpanel.pages.admin

import androidx.compose.runtime.*
import com.orderpanel.api.serverCall
import com.orderpanel.crypto.decrypt
import com.orderpanel.crypto.encrypt
import com.orderpanel.strings.tr
import kotlinx.coroutines.MainScope
import kotlinx.coroutines.launch
import org.jetbrains.compose.web.dom.*
import kotlin.js.Date

// The "Analitik" sidebar tab: the year's cost breakdown, then colour and destination-country analytics
// from one server scan of the seller's whole ShipEntegra history (/api/order-history-analytics). The
// result is stored encrypted in `app_config/history_analytics`, so opening the tab costs no ShipEntegra
// calls. AhrarWood allowed an update only on three dates a year; here it opens a week after the last scan.

private const val UPDATE_EVERY_MS = 7 * 24 * 3600 * 1000.0

private fun historyDoc() = db.collection("users").document(currentUid()).collection("app_config").document("history_analytics")

internal suspend fun fsLoadHistoryAnalytics(): HistoryAnalytics? = try {
    val doc = historyDoc().get()
    if (!doc.exists) null
    else coder.decodeFromString(HistoryAnalytics.serializer(), decrypt(doc.data(EncryptedPayload.serializer()).enc, currentUid()))
} catch (_: Throwable) { null }

private suspend fun fsSaveHistoryAnalytics(h: HistoryAnalytics) {
    val enc = encrypt(coder.encodeToString(HistoryAnalytics.serializer(), h), currentUid())
    historyDoc().set(EncryptedPayload.serializer(), EncryptedPayload(enc))
}

private fun lastScanMs(h: HistoryAnalytics?): Double? =
    (h?.color?.computedAt ?: h?.country?.computedAt)?.takeIf { it.isNotEmpty() }?.let { Date(it).getTime() }?.takeIf { !it.isNaN() }

private fun analyticsError(status: Int, code: String): String = when {
    status == 409 -> tr("admin_analytics_need_shipentegra")
    code == "too_soon" -> tr("admin_analytics_too_soon")
    status == 0 -> tr("admin_integrations_err_network")
    else -> tr("admin_analytics_failed")
}

@Composable
internal fun AdminAnalyticsTab(
    history: MutableState<HistoryAnalytics?>,
    isPageLoading: Boolean,
    costBreakdown: (@Composable () -> Unit)? = null,
) {
    val colorState = remember { mutableStateOf(history.value?.color) }
    val countryState = remember { mutableStateOf(history.value?.country) }
    LaunchedEffect(history.value) { colorState.value = history.value?.color; countryState.value = history.value?.country }

    var isUpdating by remember { mutableStateOf(false) }
    var updateError by remember { mutableStateOf("") }
    val last = lastScanMs(history.value)
    val canUpdate = !isPageLoading && (last == null || Date().getTime() - last >= UPDATE_EVERY_MS)
    val nextUpdateLabel = last?.let { isoDayOf(Date(it + UPDATE_EVERY_MS).toISOString()) } ?: ""

    fun scan() {
        if (isUpdating || isPageLoading || (last != null && !canUpdate)) return
        isUpdating = true; updateError = ""
        MainScope().launch {
            try {
                val res = serverCall("order-history-analytics")
                if (!res.ok) { updateError = analyticsError(res.status, res.errorCode); return@launch }
                val now = Date().toISOString()
                val parsed = coder.decodeFromString(HistoryAnalytics.serializer(), res.body)
                val stamped = HistoryAnalytics(parsed.color?.copy(computedAt = now), parsed.country?.copy(computedAt = now))
                history.value = stamped // shown at once; the copy in Firestore saves opening the tab a new scan
                fsSaveHistoryAnalytics(stamped)
            } catch (e: Throwable) {
                updateError = "${tr("admin_error_prefix")} ${e.message}"
            } finally {
                isUpdating = false
            }
        }
    }

    Div({ style { property("padding", "28px 32px"); property("display", "flex"); property("flex-direction", "column"); property("gap", "24px") } }) {
        Div {
            Div({ style { property("font-weight", "700"); property("font-size", "22px"); property("letter-spacing", "-0.01em"); property("color", P.text) } }) {
                Text(tr("admin_color_analytics_title"))
            }
            Div({ style { property("font-size", "13px"); property("color", P.sub); property("margin-top", "2px") } }) {
                Text(tr("admin_analytics_subtitle"))
            }
        }
        costBreakdown?.invoke()
        AdminColorAnalyticsBody(colorState, isUpdating, updateError, canUpdate, nextUpdateLabel, isPageLoading, ::scan, true, P.surface, P.border, P.text, P.sub)
        AdminCountryAnalyticsBody(countryState, isUpdating, updateError, canUpdate, nextUpdateLabel, isPageLoading, ::scan, true, P.surface, P.border, P.text, P.sub)
    }
}
