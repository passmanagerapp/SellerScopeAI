package com.orderpanel.api

import com.varabyte.kobweb.api.Api
import com.varabyte.kobweb.api.ApiContext
import com.varabyte.kobweb.api.http.HttpMethod
import java.util.concurrent.ConcurrentHashMap

private const val MIN_INTERVAL_MS = 5L * 60L * 1000L
private val lastManualRun = ConcurrentHashMap<String, Long>()

/**
 * POST /api/automation-run-now?job=sync|ship-sync|price — run one job for the signed-in user right away
 * (the automation board's "run now"). At most once per job per 5 minutes per user (429 with
 * `retryAfterSeconds` otherwise), so a double click can't hammer ShipEntegra. Answers the job's result JSON
 * plus `ok` and `summary`; the run is also stamped on `app_config/automation_status`.
 */
@Api
suspend fun automationRunNow(ctx: ApiContext) {
    if (ctx.req.method != HttpMethod.POST) return ctx.respondJson(405, """{"error":"method_not_allowed"}""")
    val user = ctx.requireUser()
    val job = Job.byKey(ctx.req.params["job"]) ?: return ctx.respondJson(400, """{"error":"invalid_job"}""")

    val key = "${user.uid}|${job.key}"
    val now = System.currentTimeMillis()
    val previous = lastManualRun[key]
    if (previous != null && now - previous < MIN_INTERVAL_MS) {
        val wait = (MIN_INTERVAL_MS - (now - previous)) / 1000
        return ctx.respondJson(429, """{"error":"too_soon","retryAfterSeconds":$wait}""")
    }
    // A user who hasn't connected ShipEntegra gets the guard's 409 (and no rate-limit stamp).
    UserIntegrations.requireShipEntegra(user.uid)
    lastManualRun[key] = now

    val r = runJobForUser(job, user.uid)
    ctx.respondJson(200, """{"ok":${r.ok},"summary":${jsonStr(r.summary)},"result":${r.json}}""")
}
