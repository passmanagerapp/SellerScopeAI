package com.orderpanel.pages.admin

import androidx.compose.runtime.*
import com.orderpanel.api.serverCall
import com.orderpanel.strings.tr
import kotlinx.coroutines.launch
import kotlinx.serialization.Serializable
import org.jetbrains.compose.web.dom.*
import kotlin.js.Date

// The automation board at the top of the Orders tab (port of AhrarWood's AutomationScheduleBoard). Shows
// the server scheduler's week (jvmMain CronScheduler.kt — KEEP THE TWO SCHEDULES IN SYNC) and each job's
// last run for this user, from the plain `app_config/automation_status` stamps the jobs write.
//
// AhrarWood pulled a slot forward for the whole server from unlabelled clock dots; SellerScope is
// multi-tenant, so each job has an explicit "Run now" for the signed-in user only
// (/api/automation-run-now, once per 5 minutes per job).

@Serializable
internal data class AutomationStatus(
    val lastSyncAt: String = "",
    val lastSyncAtSummary: String = "",
    val lastShipSyncAt: String = "",
    val lastShipSyncAtSummary: String = "",
    val lastPriceAt: String = "",
    val lastPriceAtSummary: String = "",
    val lastCustomsReplyAt: String = "",
    val lastCustomsReplyAtSummary: String = "",
)

internal suspend fun fsLoadAutomationStatus(): AutomationStatus? = try {
    val doc = db.collection("users").document(currentUid()).collection(FS_CONFIG_COL).document("automation_status").get()
    if (doc.exists) doc.data(AutomationStatus.serializer()) else null
} catch (e: Throwable) { null }

private class Job(val key: String, val label: String, val color: String, val times: List<String>, val lastDay: Int)

private val MONO = "ui-monospace, SFMono-Regular, \"SF Mono\", Menlo, Consolas, \"Liberation Mono\", monospace"

/** Mirrors CronScheduler.kt: sync 08/12/18 daily, ship-sync 16/22 daily, price 19:00 Mon–Sat (TR); customs replies are polled every 10 min (own line below). */
private fun jobs() = listOf(
    Job("sync", tr("admin_auto_job_sync"), "#58a6ff", listOf("08:00", "12:00", "18:00"), 6),
    Job("ship-sync", tr("admin_auto_job_ship"), "#39c5cf", listOf("16:00", "22:00"), 6),
    Job("price", tr("admin_auto_job_price"), "#e3b341", listOf("19:00"), 5),
)

@Composable
internal fun AutomationScheduleBoard(shipEntegraConnected: Boolean?, onRan: () -> Unit) {
    val scope = rememberCoroutineScope()
    var status by remember { mutableStateOf<AutomationStatus?>(null) }
    var running by remember { mutableStateOf<String?>(null) }
    var message by remember { mutableStateOf("") }
    var messageBad by remember { mutableStateOf(false) }
    var open by remember { mutableStateOf(true) }
    LaunchedEffect(Unit) { status = fsLoadAutomationStatus() }

    val bg = "#0d1117"; val bar = "#161b22"; val brd = "#30363d"; val fg = "#c9d1d9"; val muted = "#8b949e"; val dim = "#484f58"
    val days = (1..7).map { tr("admin_auto_day_$it") } // Mon..Sun
    val now = Date()
    val todayIdx = (now.getDay() + 6) % 7
    val slots = jobs().flatMap { j -> j.times.map { t -> t to j } }.sortedBy { it.first }

    fun runNow(job: Job) {
        if (running != null) return
        running = job.key; message = ""
        scope.launch {
            val res = serverCall("automation-run-now?job=${job.key}", "POST")
            if (res.ok) {
                val summary = runCatching { JSON.parse<dynamic>(res.body).summary as String }.getOrNull() ?: ""
                message = "${job.label}: $summary"; messageBad = summary.contains("hata")
                status = fsLoadAutomationStatus()
                onRan()
            } else if (res.status == 429) {
                val wait = runCatching { (JSON.parse<dynamic>(res.body).retryAfterSeconds as Number).toInt() }.getOrNull() ?: 60
                message = "${tr("admin_auto_too_soon")} (${(wait + 59) / 60} ${tr("admin_auto_minutes")})"; messageBad = true
            } else {
                message = serverError(res); messageBad = true
            }
            running = null
        }
    }

    Div({ style { property("font-family", MONO); property("background", bg); property("border", "1px solid $brd"); property("border-radius", "10px"); property("overflow", "hidden"); property("color", fg); property("font-size", "12px") } }) {
        Div({
            style { property("display", "flex"); property("align-items", "center"); property("gap", "7px"); property("padding", "9px 14px"); property("background", bar); property("border-bottom", "1px solid $brd"); property("cursor", "pointer") }
            onClick { open = !open }
        }) {
            listOf("#ff5f56", "#ffbd2e", "#27c93f").forEach { c -> Span({ style { property("width", "11px"); property("height", "11px"); property("border-radius", "50%"); property("background", c); property("display", "inline-block") } }) {} }
            Span({ style { property("margin-left", "6px"); property("color", muted); property("font-size", "11px") } }) { Text(tr("admin_auto_title")) }
            Span({ style { property("margin-left", "auto"); property("color", if (shipEntegraConnected == false) "#f85149" else "#3fb950"); property("font-size", "10px"); property("letter-spacing", "0.08em") } }) {
                Text(if (shipEntegraConnected == false) tr("admin_auto_not_connected") else "LIVE")
            }
            Span({ style { property("color", muted); property("transform", if (open) "rotate(180deg)" else "none"); property("display", "inline-block") } }) { Text("▾") }
        }
        if (!open) return@Div
        Div({ style { property("padding", "14px 16px 16px"); property("display", "flex"); property("flex-direction", "column"); property("gap", "12px") } }) {
            Div({ style { property("overflow-x", "auto") } }) {
                Table({ style { property("border-collapse", "collapse"); property("white-space", "nowrap") } }) {
                    Thead {
                        Tr {
                            Th({ style { property("text-align", "left"); property("padding", "0 14px 8px 0"); property("color", muted); property("font-weight", "400") } }) { Text(tr("admin_auto_day")) }
                            slots.forEach { (t, j) ->
                                Th({ style { property("padding", "0 12px 8px"); property("text-align", "center"); property("font-weight", "400") } }) {
                                    Div { Text(t) }
                                    Div({ style { property("color", j.color); property("font-size", "10px") } }) { Text(j.label) }
                                }
                            }
                        }
                    }
                    Tbody {
                        days.forEachIndexed { di, day ->
                            val isToday = di == todayIdx
                            Tr({ style { if (isToday) property("background", "rgba(88,166,255,0.10)") } }) {
                                Td({ style { property("padding", "5px 14px 5px 0"); property("color", if (isToday) "#58a6ff" else muted); property("font-weight", if (isToday) "700" else "400") } }) { Text(if (isToday) "$day ‹" else day) }
                                slots.forEach { (_, j) ->
                                    val runs = di <= j.lastDay
                                    Td({ style { property("padding", "5px 12px"); property("text-align", "center") } }) {
                                        Span({ style { property("color", if (runs) j.color else dim) } }) { Text(if (runs) "●" else "·") }
                                    }
                                }
                            }
                        }
                    }
                }
            }
            Div({ style { property("color", muted); property("font-size", "11px") } }) { Text(tr("admin_auto_tz_note")) }

            // Last runs + run now
            Div({ style { property("border-top", "1px dashed $brd"); property("padding-top", "11px"); property("display", "flex"); property("flex-direction", "column"); property("gap", "6px") } }) {
                val st = status
                jobs().forEach { j ->
                    val (at, summary) = when (j.key) {
                        "sync" -> (st?.lastSyncAt ?: "") to (st?.lastSyncAtSummary ?: "")
                        "ship-sync" -> (st?.lastShipSyncAt ?: "") to (st?.lastShipSyncAtSummary ?: "")
                        else -> (st?.lastPriceAt ?: "") to (st?.lastPriceAtSummary ?: "")
                    }
                    Div({ style { property("display", "flex"); property("flex-wrap", "wrap"); property("align-items", "center"); property("gap", "6px 10px") } }) {
                        Span({ style { property("color", j.color); property("min-width", "120px") } }) { Text("# ${j.label}") }
                        Span({ style { property("color", if (at.isBlank()) dim else fg) } }) { Text(at.ifBlank { "—" }) }
                        if (summary.isNotBlank()) {
                            val bad = summary.contains("hata") || summary.contains("sorun")
                            Span({ style { property("color", if (bad) "#f85149" else muted) } }) { Text("· $summary") }
                        }
                        Span({ style { property("flex", "1") } }) {}
                        Button({
                            if (running != null || shipEntegraConnected == false) attr("disabled", "")
                            style {
                                property("font-family", MONO); property("font-size", "11px"); property("background", "transparent"); property("color", fg)
                                property("border", "1px solid $brd"); property("border-radius", "6px"); property("padding", "4px 10px")
                                property("cursor", if (running == null) "pointer" else "default")
                                if (running == j.key) property("animation", "pulse 1s ease-in-out infinite")
                            }
                            onClick { runNow(j) }
                        }) { Text(if (running == j.key) tr("admin_auto_running") else "▶ ${tr("admin_auto_run_now")}") }
                    }
                }
                // Customs-reply follow-up: polled every 10 min (Mon 12–22, Tue–Fri 08–22 TR), only for users with Gmail.
                if (st?.lastCustomsReplyAt?.isNotBlank() == true) {
                    Div({ style { property("display", "flex"); property("flex-wrap", "wrap"); property("align-items", "center"); property("gap", "6px 10px") } }) {
                        Span({ style { property("color", "#bc8cff"); property("min-width", "120px") } }) { Text("# ${tr("admin_auto_job_customs")}") }
                        Span({ style { property("color", fg) } }) { Text(st.lastCustomsReplyAt) }
                        val summary = st.lastCustomsReplyAtSummary
                        if (summary.isNotBlank()) Span({ style { property("color", if (summary.contains("hata")) "#f85149" else muted) } }) { Text("· $summary") }
                        Span({ style { property("color", dim) } }) { Text("· ${tr("admin_auto_customs_note")}") }
                    }
                }
                if (message.isNotEmpty()) Div({ style { property("color", if (messageBad) "#f85149" else "#3fb950"); property("margin-top", "4px") } }) { Text("$ $message") }
            }
        }
    }
}
