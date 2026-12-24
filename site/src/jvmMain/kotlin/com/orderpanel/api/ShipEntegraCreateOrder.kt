package com.orderpanel.api

import com.varabyte.kobweb.api.Api
import com.varabyte.kobweb.api.ApiContext
import com.varabyte.kobweb.api.http.HttpMethod
import com.varabyte.kobweb.api.http.readBodyText

private const val MAX_BODY_CHARS = 200_000

/**
 * POST /api/ship-entegra-create-order — open a new ShipEntegra shipment (`POST /orders`), used by the
 * manual-shipment (replacement) dialog. Body forwarded verbatim. NOT idempotent: a timed-out request may
 * already have created the order, so it is never resent (504 `create_order_timeout`).
 */
@Api
suspend fun shipEntegraCreateOrder(ctx: ApiContext) {
    if (ctx.req.method != HttpMethod.POST) return ctx.respondJson(405, """{"error":"method_not_allowed"}""")
    val body = ctx.req.readBodyText()?.takeIf { it.isNotBlank() && it.length <= MAX_BODY_CHARS }
        ?: return ctx.respondJson(400, """{"error":"missing_body"}""")
    ctx.proxyShipEntegra("POST", "/orders", body, timeoutSeconds = 30, retry = SeRetry.CONNECT_ONLY, timeoutError = "create_order_timeout")
}
