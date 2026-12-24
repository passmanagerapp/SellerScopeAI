package com.orderpanel.api

import com.varabyte.kobweb.api.Api
import com.varabyte.kobweb.api.ApiContext
import com.varabyte.kobweb.api.http.HttpMethod

/**
 * GET /api/ship-entegra-price?seOrderId= — the billed price of one shipment
 * (`GET /orders/manual/{id}?filter=price`: `priceInfo.price` in USD, `kgDesi`, and the undocumented
 * `customs[]` charges). Upstream status + body verbatim.
 */
@Api
suspend fun shipEntegraPrice(ctx: ApiContext) {
    if (ctx.req.method != HttpMethod.GET) return ctx.respondJson(405, """{"error":"method_not_allowed"}""")
    val seOrderId = ctx.req.params["seOrderId"]?.trim()?.takeIf { it.isNotEmpty() && it.length <= 40 && it.all { c -> c.isLetterOrDigit() || c == '-' } }
        ?: return ctx.respondJson(400, """{"error":"invalid_seOrderId"}""")
    ctx.proxyShipEntegra("GET", "/orders/manual/${enc(seOrderId)}?filter=price", timeoutError = "price_timeout")
}
