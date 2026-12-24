package com.orderpanel.api

import com.varabyte.kobweb.api.Api
import com.varabyte.kobweb.api.ApiContext
import com.varabyte.kobweb.api.http.HttpMethod

// ShipEntegra special services the label dialog and the shipping calculator may price.
private val CALCULATOR_CARRIERS = setOf(
    "shipentegra-express",
    "shipentegra-smart-express",
    "shipentegra-eco",
    "shipentegra-amerika-eko-plus",
    "shipentegra-ingiltere-eko-plus",
    "shipentegra-worldwide-standard",
    "shipentegra-ups-ekspress",
    "shipentegra-widect",
    "shipentegra-karayolu",
    "shipentegra-fedex",
    "shipentegra-expedited",
)

/**
 * GET /api/ship-entegra-calculate?country=US&kgDesi=1.5&seCarrier=shipentegra-express — price estimate
 * (`POST /tools/calculate`, `isAmazonShipment` always 0). Upstream status + body verbatim.
 */
@Api
suspend fun shipEntegraCalculate(ctx: ApiContext) {
    if (ctx.req.method != HttpMethod.GET) return ctx.respondJson(405, """{"error":"method_not_allowed"}""")
    val country = ctx.req.params["country"]?.trim()?.uppercase()
    val kgDesi = ctx.req.params["kgDesi"]?.toDoubleOrNull()
    val carrier = ctx.req.params["seCarrier"]?.trim()
    if (country == null || !Regex("^[A-Z]{2}$").matches(country)) return ctx.respondJson(400, """{"error":"invalid_country"}""")
    if (kgDesi == null || kgDesi <= 0.0 || kgDesi > 1000.0) return ctx.respondJson(400, """{"error":"invalid_kgDesi"}""")
    if (carrier == null || carrier !in CALCULATOR_CARRIERS) return ctx.respondJson(400, """{"error":"invalid_seCarrier"}""")
    val body = """{"country":"$country","kgDesi":$kgDesi,"seCarrier":"$carrier","isAmazonShipment":0}"""
    ctx.proxyShipEntegra("POST", "/tools/calculate", body, timeoutSeconds = 15, timeoutError = "calculate_timeout")
}
