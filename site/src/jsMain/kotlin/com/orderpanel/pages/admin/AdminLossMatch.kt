package com.orderpanel.pages.admin

import androidx.compose.runtime.*
import com.orderpanel.api.serverCall
import com.orderpanel.strings.tr
import kotlinx.browser.window
import kotlinx.coroutines.MainScope
import kotlinx.coroutines.launch
import org.jetbrains.compose.web.attributes.InputType
import org.jetbrains.compose.web.attributes.value
import org.jetbrains.compose.web.dom.*
import kotlin.js.Date
import kotlin.math.abs
import kotlin.math.round



// ── Loss <-> Orders matching ─────────────────────────────────────────────────
// Every time a loss/refund entry is recorded, the matching order in the Processing/
// Shipped/Delivered table is auto-flagged isRefunded. Matching is deliberately
// conservative — an exact (or unique whole-word) name match only; anything ambiguous
// is left for the admin to mark by hand on the order row. Used by RefundAddDialog
// (AdminRefundForm.kt) — the standalone "Zarar" tab that used to own this logic was
// removed once Refunds got its own per-month panel above the Orders table.

private fun normalizeName(s: String): String = s.trim().lowercase().replace(Regex("\\s+"), " ")

private fun containsWholeWord(haystack: String, needle: String): Boolean {
    if (needle.length < 3) return false
    return Regex("(?<!\\w)" + Regex.escape(needle) + "(?!\\w)").containsMatchIn(haystack)
}

private fun disambiguate(candidates: List<AdminOrder>, sku: String, date: String): AdminOrder? {
    var pool = candidates
    if (pool.size > 1 && sku.isNotBlank()) {
        val skuMatches = pool.filter { it.sku.equals(sku, ignoreCase = true) }
        if (skuMatches.isNotEmpty()) pool = skuMatches
    }
    if (pool.size > 1) {
        val before = pool.filter { isoDayOf(it.orderDate) <= date }
        pool = (before.ifEmpty { pool }).sortedByDescending { it.orderDate }.take(1)
    }
    return pool.singleOrNull()
}

/** The one order this loss entry almost certainly refers to, or null if it can't be told apart safely. */
internal fun findMatchingOrder(orders: List<AdminOrder>, lossName: String, lossSku: String, lossDate: String): AdminOrder? {
    val target = normalizeName(lossName)
    if (target.isEmpty()) return null

    val exact = orders.filter { normalizeName(it.receiverName) == target }
    if (exact.isNotEmpty()) return if (exact.size == 1) exact[0] else disambiguate(exact, lossSku, lossDate)

    val contains = orders.filter {
        val orderName = normalizeName(it.receiverName)
        containsWholeWord(orderName, target) || containsWholeWord(target, orderName)
    }
    if (contains.isNotEmpty()) return if (contains.size == 1) contains[0] else disambiguate(contains, lossSku, lossDate)

    return null
}
