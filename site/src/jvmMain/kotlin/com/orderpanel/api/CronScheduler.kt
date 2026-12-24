package com.orderpanel.api

import com.varabyte.kobweb.api.env.Environment
import com.varabyte.kobweb.api.init.InitApi
import com.varabyte.kobweb.api.init.InitApiContext
import kotlinx.coroutines.runBlocking
import java.time.DayOfWeek
import java.time.Duration
import java.time.LocalDate
import java.time.OffsetDateTime
import java.util.concurrent.ConcurrentHashMap

/**
 * In-process scheduler (multi-tenant port of AhrarWood's CronScheduler). Runs inside the Kobweb server on
 * a daemon thread; every trigger runs its job for every user with ShipEntegra connected, one user after
 * another. All times Europe/Istanbul (UTC+3, no DST):
 *
 *   - order sync     : every day 08:00, 12:00, 18:00
 *   - shipping sync  : every day 16:00, 22:00   (Shipped → Delivered from ShipEntegra activities)
 *   - price update   : Mon–Sat 19:00            (billed shipping + customs onto accepted parcels)
 *
 * A 60-second tick; a trigger fires once per day within a 20-minute window after its time. No startup
 * catch-up — the jobs are idempotent and the next slot heals a missed one. Users can run a job for
 * themselves any time from the panel (`/api/automation-run-now`).
 *
 * The panel's automation board (phase 3) shows this schedule — keep the two in sync.
 *
 * Starts only in PROD with Firestore credentials; KOBWEB_CRON_SCHEDULER_DISABLED=true turns it off,
 * KOBWEB_CRON_SCHEDULER_FORCE=true starts it in DEV.
 */

private data class Trigger(val hour: Int, val minute: Int, val days: Set<DayOfWeek>, val job: Job) {
    val label get() = "${job.key}@%02d:%02d".format(hour, minute)
}

private val EVERY_DAY = DayOfWeek.entries.toSet()
private val MON_SAT = EVERY_DAY - DayOfWeek.SUNDAY

internal const val SCHEDULE_DESCRIPTION = "sync 08:00/12:00/18:00, ship-sync 16:00/22:00, price Mon-Sat 19:00 (TR), customs replies every 10 min"

private val TRIGGERS = listOf(
    Trigger(8, 0, EVERY_DAY, Job.SYNC),
    Trigger(12, 0, EVERY_DAY, Job.SYNC),
    Trigger(18, 0, EVERY_DAY, Job.SYNC),
    Trigger(16, 0, EVERY_DAY, Job.SHIP_SYNC),
    Trigger(22, 0, EVERY_DAY, Job.SHIP_SYNC),
    Trigger(19, 0, MON_SAT, Job.PRICE),
)

private const val WINDOW_MINUTES = 20L
@Volatile private var lastCustomsPollMs = 0L
private val lastRunDate = ConcurrentHashMap<String, LocalDate>()

private fun log(msg: String) = System.err.println("[CronScheduler] $msg")

@InitApi
fun initCronScheduler(ctx: InitApiContext) {
    if (System.getenv("KOBWEB_CRON_SCHEDULER_DISABLED") == "true") { log("disabled via KOBWEB_CRON_SCHEDULER_DISABLED"); return }
    if (ctx.env != Environment.PROD && System.getenv("KOBWEB_CRON_SCHEDULER_FORCE") != "true") {
        log("env=${ctx.env}, not PROD — not started"); return
    }
    if ((ServerEnv.value(ServerEnv.FIREBASE_SERVICE_ACCOUNT) == null && FIRESTORE_EMULATOR_HOST == null) ||
        ServerEnv.value(ServerEnv.CREDENTIALS_KEY) == null
    ) {
        log("FIREBASE_SERVICE_ACCOUNT / CREDENTIALS_KEY not set — not started"); return
    }

    val worker = Thread {
        log("started — $SCHEDULE_DESCRIPTION. Now = ${OffsetDateTime.now(TURKEY_OFFSET)}")
        while (true) {
            try {
                val now = OffsetDateTime.now(TURKEY_OFFSET)
                val today = now.toLocalDate()
                for (t in TRIGGERS) {
                    if (now.dayOfWeek !in t.days) continue
                    // Whole seconds, floored, so a slot never fires up to 59 s early.
                    val secondsLate = Duration.between(today.atTime(t.hour, t.minute), now.toLocalDateTime()).seconds
                    if (secondsLate !in 0 until WINDOW_MINUTES * 60) continue
                    if (lastRunDate.put(t.label, today) == today) continue
                    log("firing ${t.label}")
                    val (users, failed) = runBlocking { runJobForAllUsers(t.job) }
                    log("${t.label} done: $users users, $failed failed")
                }
            } catch (e: Throwable) {
                log("tick failed: ${e.message}")
            }
            // Customs-reply follow-up: a cheap Firestore query per Gmail user; Gmail/OpenAI only for due rows.
            val nowMs = System.currentTimeMillis()
            if (nowMs - lastCustomsPollMs >= CUSTOMS_POLL_MINUTES * 60_000L) {
                lastCustomsPollMs = nowMs
                try { runBlocking { runCustomsRepliesForAllUsers() } } catch (e: Throwable) { log("customs poll failed: ${e.message}") }
            }
            try { Thread.sleep(60_000L) } catch (e: InterruptedException) { return@Thread }
        }
    }
    worker.isDaemon = true
    worker.name = "sellerscope-cron-scheduler"
    worker.start()
}
