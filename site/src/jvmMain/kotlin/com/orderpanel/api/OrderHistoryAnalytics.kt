package com.orderpanel.api

import com.varabyte.kobweb.api.Api
import com.varabyte.kobweb.api.ApiContext
import com.varabyte.kobweb.api.http.HttpMethod
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.coroutineScope
import java.util.concurrent.ConcurrentHashMap

/**
 * GET /api/order-history-analytics — one scan of the caller's whole ShipEntegra order feed, counted two
 * ways per year (port of AhrarWood's color + country analytics, which scanned the same feed twice):
 *  - `color`: items per colour option value (an option whose name says colour / color, engraving excluded),
 *  - `country`: orders per destination country (ISO-2) plus orders per month.
 * The browser stores the result itself (encrypted, `app_config/history_analytics`), so this runs only on
 * an explicit "analyse" click: at most once per [MIN_INTERVAL_MS] per user, since it reads every page.
 */
private const val PAGE_SIZE = 100
private const val MAX_PAGES = 60          // 6,000 orders — far beyond a small seller's history
private const val CONCURRENCY = 5
private const val MIN_INTERVAL_MS = 10 * 60 * 1000L
private val lastScan = ConcurrentHashMap<String, Long>()

private fun isColorOptionName(name: String): Boolean {
    val n = name.trim()
    if (n.contains("engrav", ignoreCase = true)) return false
    return n.contains("color", ignoreCase = true) || n.contains("colour", ignoreCase = true) ||
        n.contains("renk", ignoreCase = true)
}

// A variant photo flag such as "Walnut (Main photo)" is the same colour as "Walnut".
private val TRAILING_PAREN = Regex("""\s*\([^)]*\)\s*$""")
private fun normalizeColorValue(value: String): String = value.replace(TRAILING_PAREN, "").trim()

@Api
suspend fun orderHistoryAnalytics(ctx: ApiContext) {
    if (ctx.req.method != HttpMethod.GET) return ctx.respondJson(405, """{"error":"method_not_allowed"}""")
    val user = ctx.requireUser()
    val now = System.currentTimeMillis()
    val prev = lastScan[user.uid]
    if (prev != null && now - prev < MIN_INTERVAL_MS) {
        val wait = (MIN_INTERVAL_MS - (now - prev)) / 1000
        return ctx.respondJson(429, """{"error":"too_soon","retryAfterSeconds":$wait}""")
    }
    lastScan[user.uid] = now

    try {
        val first = fetchHistoryPage(user.uid, 1)
        val totalPages = (MiniJson.parse(first).jObj()["data"].jObj()["totalPages"].jInt() ?: 1).coerceIn(1, MAX_PAGES)
        val bodies = mutableListOf(first)
        (2..totalPages).chunked(CONCURRENCY).forEach { chunk ->
            coroutineScope {
                bodies += chunk.map { page -> async(Dispatchers.IO) { fetchHistoryPage(user.uid, page) } }.map { it.await() }
            }
        }

        val colors = LinkedHashMap<Int, MutableMap<String, Int>>()       // year -> colour -> items
        val countries = LinkedHashMap<Int, MutableMap<String, Int>>()    // year -> ISO-2 -> orders
        val months = LinkedHashMap<Int, MutableMap<Int, Int>>()          // year -> month -> orders
        var scanned = 0
        for (body in bodies) {
            for (el in MiniJson.parse(body).jObj()["data"].jObj()["orders"].jArr()) {
                val o = el.jObj()
                scanned++
                val created = correctSeCreationDate(o["creationDate"].jStr() ?: "")
                val year = created.take(4).toIntOrNull() ?: continue
                created.drop(5).take(2).toIntOrNull()?.takeIf { it in 1..12 }?.let { m ->
                    months.getOrPut(year) { LinkedHashMap() }.merge(m, 1, Int::plus)
                }
                val country = (o["shipTo"].jObj()["country"].jStr() ?: "").trim().uppercase()
                if (country.isNotEmpty()) countries.getOrPut(year) { LinkedHashMap() }.merge(country, 1, Int::plus)
                for (itemEl in o["items"].jArr()) for (optEl in itemEl.jObj()["options"].jArr()) {
                    val opt = optEl.jObj()
                    val value = normalizeColorValue(opt["value"].jStr() ?: "")
                    if (value.isEmpty() || !isColorOptionName(opt["name"].jStr() ?: "")) continue
                    colors.getOrPut(year) { LinkedHashMap() }.merge(value, 1, Int::plus)
                }
            }
        }

        fun counts(m: Map<String, Int>) = m.entries.sortedByDescending { it.value }
            .joinToString(",") { (v, c) -> """{"value":${jsonStr(v)},"count":$c}""" }
        val pages = "1-$totalPages"
        val colorJson = colors.entries.sortedBy { it.key }
            .joinToString(",") { (y, m) -> """{"year":$y,"colors":[${counts(m)}]}""" }
        val countryJson = (countries.keys + months.keys).toSortedSet().joinToString(",") { y ->
            val monthly = (months[y] ?: emptyMap()).entries.sortedBy { it.key }
                .joinToString(",") { (m, c) -> """{"month":$m,"count":$c}""" }
            """{"year":$y,"countries":[${counts(countries[y] ?: emptyMap())}],"monthly":[$monthly]}"""
        }
        ctx.respondJson(
            200,
            """{"color":{"pagesScanned":"$pages","ordersScanned":$scanned,"computedAt":"","years":[$colorJson]},""" +
                """"country":{"pagesScanned":"$pages","ordersScanned":$scanned,"computedAt":"","years":[$countryJson]}}""",
        )
    } catch (e: IntegrationMissingException) {
        lastScan.remove(user.uid)
        throw e
    } catch (e: Exception) {
        lastScan.remove(user.uid) // a failed scan doesn't use up the user's slot
        println("order-history-analytics failed: ${e.message}")
        ctx.respondJson(502, """{"error":"analytics_failed"}""")
    }
}

private suspend fun fetchHistoryPage(uid: String, page: Int): String {
    val (status, body) = seCall(uid, "GET", "/orders/manual?page=$page&limit=$PAGE_SIZE", timeoutSeconds = 25)
    if (status != 200) throw IllegalStateException("ShipEntegra orders page $page: HTTP $status")
    return body
}
