package com.orderpanel.api

import com.varabyte.kobweb.api.Api
import com.varabyte.kobweb.api.ApiContext
import com.varabyte.kobweb.api.http.HttpMethod

/**
 * GET /api/ship-entegra-tracking?trackingNumber= — delivery activities of one shipment
 * (`GET /logistics/shipments/activities`). Upstream status + body verbatim.
 */
@Api
suspend fun shipEntegraTracking(ctx: ApiContext) {
    if (ctx.req.method != HttpMethod.GET) return ctx.respondJson(405, """{"error":"method_not_allowed"}""")
    val tracking = ctx.req.params["trackingNumber"]?.trim()?.takeIf { it.isNotEmpty() && it.length <= 64 }
        ?: return ctx.respondJson(400, """{"error":"invalid_trackingNumber"}""")
    ctx.proxyShipEntegra("GET", "/logistics/shipments/activities?trackingNumber=${enc(tracking)}", timeoutError = "tracking_timeout")
}
