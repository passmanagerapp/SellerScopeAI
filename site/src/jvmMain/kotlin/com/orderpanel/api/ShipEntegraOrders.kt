package com.orderpanel.api

import com.varabyte.kobweb.api.Api
import com.varabyte.kobweb.api.ApiContext
import com.varabyte.kobweb.api.http.HttpMethod

/**
 * GET /api/ship-entegra-orders?page=&limit= — one page of the user's ShipEntegra order feed
 * (`GET /orders/manual`). Deliberately not filtered by `storeId`: "Manuel Orders" replacement shipments
 * must come through too. Upstream status + body verbatim.
 */
@Api
suspend fun shipEntegraOrders(ctx: ApiContext) {
    if (ctx.req.method != HttpMethod.GET) return ctx.respondJson(405, """{"error":"method_not_allowed"}""")
    val page = ctx.req.params["page"]?.toIntOrNull()?.coerceAtLeast(1) ?: 1
    val limit = ctx.req.params["limit"]?.toIntOrNull()?.coerceIn(1, 100) ?: 100
    ctx.proxyShipEntegra("GET", "/orders/manual?page=$page&limit=$limit", timeoutSeconds = 15, timeoutError = "orders_timeout")
}
