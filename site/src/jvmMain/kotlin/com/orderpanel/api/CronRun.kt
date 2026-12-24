package com.orderpanel.api

import com.varabyte.kobweb.api.Api
import com.varabyte.kobweb.api.ApiContext
import com.varabyte.kobweb.api.http.HttpMethod
import java.security.MessageDigest

/**
 * POST /api/cron-run?job=sync|ship-sync|price&key=<CRON_SECRET> — run one job for every connected user
 * now. For an external backup scheduler or a manual operator run; the in-process scheduler doesn't need it.
 * Answers `{"users":N,"failed":M}`.
 */
@Api
suspend fun cronRun(ctx: ApiContext) {
    if (ctx.req.method != HttpMethod.POST) return ctx.respondJson(405, """{"error":"method_not_allowed"}""")
    val secret = ServerEnv.value(ServerEnv.CRON_SECRET) ?: return ctx.respondJson(503, """{"error":"server_not_configured","missing":"CRON_SECRET"}""")
    val given = ctx.req.params["key"] ?: ""
    if (!MessageDigest.isEqual(given.toByteArray(), secret.toByteArray())) return ctx.respondJson(401, """{"error":"unauthorized"}""")
    val job = Job.byKey(ctx.req.params["job"]) ?: return ctx.respondJson(400, """{"error":"invalid_job"}""")
    val (users, failed) = runJobForAllUsers(job)
    ctx.respondJson(if (failed == 0) 200 else 207, """{"users":$users,"failed":$failed}""")
}
