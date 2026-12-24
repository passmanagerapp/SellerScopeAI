package com.orderpanel.api

import com.varabyte.kobweb.api.Api
import com.varabyte.kobweb.api.ApiContext
import com.varabyte.kobweb.api.http.HttpMethod

private val DETAIL_FILTERS = setOf("general", "carrier", "price")

/**
 * GET /api/ship-entegra-order-detail?seOrderId=&filter=general|carrier|price — one ShipEntegra order
 * (`GET /orders/manual/{id}?filter=…`). Firestore keeps no street address, so the manual-shipment dialog
 * reads the original's `shipTo` / items / package from here. Upstream status + body verbatim.
 */
@Api
suspend fun shipEntegraOrderDetail(ctx: ApiContext) {
    if (ctx.req.method != HttpMethod.GET) return ctx.respondJson(405, """{"error":"method_not_allowed"}""")
    val seOrderId = ctx.req.params["seOrderId"]?.trim()?.takeIf { it.isNotEmpty() && it.length <= 20 && it.all(Char::isDigit) }
        ?: return ctx.respondJson(400, """{"error":"invalid_seOrderId"}""")
    val filter = ctx.req.params["filter"]?.trim()?.lowercase()?.ifEmpty { null } ?: "general"
    if (filter !in DETAIL_FILTERS) return ctx.respondJson(400, """{"error":"invalid_filter"}""")
    ctx.proxyShipEntegra("GET", "/orders/manual/$seOrderId?filter=$filter", timeoutError = "detail_timeout")
}
