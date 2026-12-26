package com.orderpanel.api

import com.varabyte.kobweb.api.Api
import com.varabyte.kobweb.api.ApiContext
import com.varabyte.kobweb.api.http.setBodyText

/**
 * GET /api/ping — confirms the API jar is loaded and routes are registered. Public, and Railway's health check,
 * so it answers 200 even when env vars are missing (no restart loop). `configured` says whether every required
 * env var is set; which one is missing is only logged at startup, never sent here.
 */
@Api
suspend fun ping(ctx: ApiContext) {
    ctx.res.status = 200
    ctx.res.setBodyText("""{"ok":true,"configured":${ServerEnv.missingRequired().isEmpty()}}""")
}
