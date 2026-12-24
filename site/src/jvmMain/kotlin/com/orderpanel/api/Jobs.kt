package com.orderpanel.api

import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import java.util.concurrent.ConcurrentHashMap

/**
 * The automated jobs, runnable for one user (panel "run now") or for every connected user (scheduler,
 * `/api/cron-run`). One job at a time per user, so a manual run never overlaps a scheduled one on the
 * same data. Each run stamps `app_config/automation_status` (`<statusField>` + `<statusField>Summary`)
 * for the panel's automation board; a summary containing "hata" renders as failed there.
 */
internal enum class Job(val key: String, val statusField: String) {
    SYNC("sync", "lastSyncAt"),
    SHIP_SYNC("ship-sync", "lastShipSyncAt"),
    PRICE("price", "lastPriceAt");

    companion object {
        fun byKey(key: String?): Job? = entries.firstOrNull { it.key == key }
    }
}

internal data class JobResult(val ok: Boolean, val summary: String, val json: String)

private val userLocks = ConcurrentHashMap<String, Mutex>()

internal suspend fun runJobForUser(job: Job, uid: String): JobResult =
    userLocks.getOrPut(uid) { Mutex() }.withLock {
        val result = try {
            when (job) {
                Job.SYNC -> runOrderSync(uid).let { JobResult(it.errors.isEmpty(), it.summary(), it.toJson()) }
                Job.SHIP_SYNC -> runShippingSync(uid).let { JobResult(it.errors.isEmpty(), it.summary(), it.toJson()) }
                Job.PRICE -> runPriceUpdate(uid).let { JobResult(it.errors.isEmpty(), it.summary(), it.toJson()) }
            }
        } catch (e: IntegrationMissingException) {
            JobResult(false, "1 hata: ShipEntegra bağlı değil", """{"error":"integration_missing"}""")
        } catch (e: ShipEntegraAuth.AuthException) {
            JobResult(false, "1 hata: ShipEntegra kimlik bilgileri reddedildi (HTTP ${e.upstreamStatus})", """{"error":"auth_failed","upstream":${e.upstreamStatus}}""")
        } catch (e: Exception) {
            System.err.println("[Jobs] ${job.key} failed for a user: ${e.message}")
            JobResult(false, "1 hata: ${e.message?.take(120) ?: e.javaClass.simpleName}", """{"error":${jsonStr(e.message ?: "failed")}}""")
        }
        fsRecordAutomationRun(uid, job.statusField, result.summary)
        result
    }

/** Run [job] for every user with ShipEntegra connected, one after another. Returns (users, failed). */
internal suspend fun runJobForAllUsers(job: Job): Pair<Int, Int> {
    val users = UserIntegrations.usersWithShipEntegra()
    var failed = 0
    for (uid in users) {
        if (!runJobForUser(job, uid).ok) failed++
    }
    return users.size to failed
}
