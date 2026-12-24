package com.orderpanel.api

import com.varabyte.kobweb.api.Api
import com.varabyte.kobweb.api.ApiContext
import com.varabyte.kobweb.api.http.HttpMethod
import com.varabyte.kobweb.api.http.readBodyText

private const val MAX_BODY_CHARS = 200_000

/**
 * POST /api/ship-entegra-label — create a shipping label (`POST /logistics/labels/shipentegra`). The
 * browser sends the full upstream body (orderId, specialService, items, iossNumber for the EU); it is
 * forwarded verbatim. NOT idempotent: ShipEntegra registers the customs charges on receipt, so a timed-out
 * request is never resent (504 `label_timeout` — check ShipEntegra before trying again). ShipEntegra can
 * take well over 20 s, hence the 50 s timeout.
 */
@Api
suspend fun shipEntegraLabel(ctx: ApiContext) {
    if (ctx.req.method != HttpMethod.POST) return ctx.respondJson(405, """{"error":"method_not_allowed"}""")
    val body = ctx.req.readBodyText()?.takeIf { it.isNotBlank() && it.length <= MAX_BODY_CHARS }
        ?: return ctx.respondJson(400, """{"error":"missing_body"}""")
    ctx.proxyShipEntegra("POST", "/logistics/labels/shipentegra", body, timeoutSeconds = 50, retry = SeRetry.CONNECT_ONLY, timeoutError = "label_timeout")
}
