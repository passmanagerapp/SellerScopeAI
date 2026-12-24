package com.orderpanel.api

import java.time.OffsetDateTime

/**
 * ShipEntegra → SellerScope order sync for one user (port of AhrarWood's CronSyncShipEntegra, minus Etsy).
 *
 *  1. Cursor `app_config/shipentegra_sync` (plain fields lastOrderId, currentPage), SKU costs and fee
 *     settings.
 *  2. Fetch the order feed (`GET /orders/manual`, 100 per page, oldest page first). Normal runs fetch every
 *     page from the stored page to the last one (AhrarWood fetched only those two and could skip pages in
 *     between). A user's first run walks back from the last page so this month's and last month's orders
 *     are imported — older history comes from the CSV import.
 *  3. A new order (id above the cursor, created this month or last) becomes an `admin_orders` document —
 *     unless the seller already recorded it by hand (see the duplicate guard below).
 *  4. Otherwise it is matched to an open order — by id for synced orders, by receiver name for orders the
 *     seller entered by hand — and its tracking number / status / ids / contact / dates are refreshed.
 *     Status never moves backwards.
 *  5. "Manuel Orders" shipments are replacements: upserted into `replacements`, never into admin_orders.
 */

private const val REPLACEMENT_STORE_NAME = "Manuel Orders"
private const val PAGE_SIZE = 100
private const val MAX_PAGES_PER_RUN = 20
private const val FIRST_RUN_MAX_PAGES = 10

internal data class SyncOutcome(
    val newOrders: Int,
    val updated: Int,
    val replacements: Int,
    val pagesFetched: Int,
    val errors: List<String>,
) {
    fun summary(): String = "$newOrders yeni, $updated güncelleme" +
        (if (replacements > 0) ", $replacements değişim" else "") +
        (if (errors.isNotEmpty()) ", ${errors.size} hata" else "")

    fun toJson(): String = """{"newOrders":$newOrders,"updated":$updated,"replacements":$replacements,""" +
        """"pagesFetched":$pagesFetched,"errors":[${errors.joinToString(",") { jsonStr(it) }}]}"""
}

private data class SeItem(
    val id: Long, val name: String, val sku: String, val declaredPrice: Double, val declaredQuantity: Int,
    val marketplaceOrderId: Long, val options: List<Pair<String, String>>, val imageUrl: String,
)

private data class SeOrder(
    val id: Long, val shipEntegraOrderId: Long, val creationDate: String, val trackingStatus: String?,
    val storeName: String, val shipToName: String, val shipToCountry: String, val shipToPhone: String,
    val shipToEmail: String, val totalPrice: Double, val taxAmount: Double, val items: List<SeItem>,
) {
    /** ShipEntegra's own order id — our tracking-number fallback and the key for price / detail calls. */
    val seId: String get() = shipEntegraOrderId.takeIf { it != 0L }?.toString() ?: id.toString()
    val countryCode: String get() = shipToCountry.trim().uppercase().takeIf { it.length == 2 } ?: ""
    val marketplaceOrderId: String get() = items.map { it.marketplaceOrderId }.firstOrNull { it != 0L }?.toString() ?: ""
}

internal suspend fun runOrderSync(uid: String): SyncOutcome {
    val today = OffsetDateTime.now(TURKEY_OFFSET).toLocalDate()
    val month = today.toString().take(7)
    // Last month too: an order placed late on the last day reaches ShipEntegra after midnight.
    val prevMonth = today.minusMonths(1).toString().take(7)
    fun inWindow(date: String) = date.startsWith(month) || date.startsWith(prevMonth)

    // 1. cursor + settings
    val (cursorStatus, cursorBody) = fsGet(userPath(uid, UserData.SYNC_DOC))
    val hasCursor = cursorStatus == 200 && fsDouble(cursorBody, "lastOrderId") != null
    val lastOrderId = if (hasCursor) fsDouble(cursorBody, "lastOrderId") ?: 0.0 else 0.0
    val storedPage = if (hasCursor) (fsInt(cursorBody, "currentPage")?.toInt() ?: 1).coerceAtLeast(1) else 1
    val skuCosts = UserData.skuCosts(uid)
    val settings = UserData.settings(uid)

    // 2. existing data
    val existing = UserData.loadAll(uid, UserData.ORDERS)
    val existingById = existing.associateBy { it.id }
    val pendingById = existing.filter { it.data.str("source") == "api" && it.data.str("status") != "Delivered" }.associateBy { it.id }
    val pendingByName = existing
        .filter { it.data.str("source") != "api" && it.data.str("status") != "Delivered" && it.data.str("trackingNumber").isEmpty() }
        .associateBy { normalizeName(it.data.str("receiverName")) }
    val existingByName = existing.groupBy { normalizeName(it.data.str("receiverName")) }
    // Receiver name → (order id, order date) of every order, including the ones inserted during this run,
    // so a replacement can link to an original that arrived in the same sync (feed is processed by id,
    // and an original always has a lower id than its replacement).
    val linkIndex = existing.groupBy { normalizeName(it.data.str("receiverName")) }
        .mapValues { (_, docs) -> docs.map { it.id to it.data.str("orderDate") }.toMutableList() }
        .toMutableMap()
    val replacements = UserData.loadAll(uid, UserData.REPLACEMENTS).associateBy { it.id }
    val dismissed = UserData.ids(uid, UserData.REPLACEMENTS_DISMISSED)

    // 3. fetch
    val errors = mutableListOf<String>()
    val firstPage = fetchPage(uid, storedPage)
    val totalPages = firstPage.first.coerceAtLeast(1)
    val orders = firstPage.second.toMutableList()
    var pagesFetched = 1
    val pagesToFetch: List<Int> = if (hasCursor) {
        ((storedPage + 1)..totalPages).toList().take(MAX_PAGES_PER_RUN - 1)
    } else {
        (totalPages downTo 2).filter { it != storedPage }.take(FIRST_RUN_MAX_PAGES)
    }
    for (p in pagesToFetch) {
        val page = fetchPage(uid, p).second
        pagesFetched++
        orders += page
        // First run: stop walking back once a whole page is older than the import window.
        if (!hasCursor && page.isNotEmpty() && page.none { inWindow(it.creationDate) }) break
    }

    // 4. insert / update
    val seen = mutableSetOf<String>()
    var newCount = 0
    var updateCount = 0
    var replCount = 0
    var maxIdSeen = lastOrderId
    val stamp = today.toString()

    for (o in orders.sortedBy { it.id }) {
        try {
            if (o.storeName.trim().equals(REPLACEMENT_STORE_NAME, ignoreCase = true)) {
                if (o.seId in dismissed || !seen.add("repl_${o.seId}")) continue
                val feedStatus = mapTrackingStatus(o.trackingStatus)
                val current = replacements[o.seId]
                if (current != null) {
                    // Already tracked: only refresh deliveryStatus — month / originalOrderId / costs may
                    // have been corrected by hand.
                    val next = maxStatus(current.data.str("deliveryStatus").ifEmpty { "Processing" }, feedStatus)
                    if (next != current.data.str("deliveryStatus")) {
                        current.data["deliveryStatus"] = next
                        UserData.save(uid, UserData.REPLACEMENTS, o.seId, current.data)
                        replCount++
                    }
                } else {
                    // Only an unambiguous receiver-name match links; otherwise the seller links it by hand.
                    val linked = linkIndex[normalizeName(o.shipToName)].orEmpty().singleOrNull()
                    val sku = o.items.firstOrNull()?.sku?.trim() ?: ""
                    val entry = linkedMapOf<String, Any?>(
                        "id" to o.seId,
                        "month" to (linked?.let { monthKeyOf(it.second) } ?: month),
                        "originalOrderId" to (linked?.first ?: ""),
                        "receiverName" to o.shipToName,
                        "sku" to sku,
                        "productCost" to (skuCosts[sku] ?: 0.0),
                        "shippingCost" to 0.0,
                        "tariffCost" to 0.0,
                        "trackingNumber" to o.seId,
                        "seOrderId" to o.seId,
                        "shippingDate" to "",
                        "deliveryStatus" to feedStatus,
                        "source" to "api",
                    )
                    UserData.save(uid, UserData.REPLACEMENTS, o.seId, entry)
                    replCount++
                }
                continue
            }

            val idStr = o.id.toString()
            val name = normalizeName(o.shipToName)
            val isNew = o.id.toDouble() > lastOrderId && inWindow(o.creationDate) && idStr !in existingById &&
                // A seller moving from CSV / manual entry already has some of these orders. An open
                // hand-entered order for the same receiver is adopted by the update path below; a closed
                // one in the same month means the order is already recorded — never insert a duplicate.
                pendingByName[name] == null &&
                existingByName[name].orEmpty().none {
                    it.data.str("source") != "api" && monthKeyOf(it.data.str("orderDate")) == o.creationDate.take(7)
                }
            if (isNew) {
                if (seen.add(idStr)) {
                    UserData.save(uid, UserData.ORDERS, idStr, newOrderJson(o, skuCosts, settings))
                    linkIndex.getOrPut(name) { mutableListOf() }.add(idStr to o.creationDate)
                    newCount++
                }
                if (o.id.toDouble() > maxIdSeen) maxIdSeen = o.id.toDouble()
                continue
            }

            if (o.id.toDouble() > maxIdSeen && inWindow(o.creationDate)) maxIdSeen = o.id.toDouble()
            val byId = pendingById[idStr]
            val match = byId ?: pendingByName[name] ?: continue
            if (!seen.add(match.id)) continue
            if (applyFeedUpdate(match.data, o, byIdMatch = byId != null, stamp = stamp)) {
                UserData.save(uid, UserData.ORDERS, match.id, match.data)
                updateCount++
            }
        } catch (e: Exception) {
            errors += "${o.id}: ${e.message}"
        }
    }

    // 5. cursor
    val cursor = """{"fields":{"lastOrderId":${fvDouble(maxIdSeen)},"currentPage":${fvInt(totalPages.toLong())},""" +
        """"lastRunAt":${fvStr(turkeyStamp())}}}"""
    val (cs, cb) = fsPatch(userPath(uid, UserData.SYNC_DOC), cursor, listOf("lastOrderId", "currentPage", "lastRunAt"))
    if (cs !in 200..299) errors += "cursor: HTTP $cs ${cb.take(120)}"

    return SyncOutcome(newCount, updateCount, replCount, pagesFetched, errors)
}

/** Refresh an open order from the feed. Returns true when anything changed. */
private fun applyFeedUpdate(d: JsonMap, o: SeOrder, byIdMatch: Boolean, stamp: String): Boolean {
    val before = HashMap(d)
    if (d.str("trackingNumber").isEmpty()) {
        d["trackingNumber"] = o.seId
        d["cargoCompany"] = CARGO_SHIPENTEGRA
    }
    // Only an order matched by id may take the feed's status; a name match only gets the ids/contact.
    val status = if (byIdMatch) maxStatus(d.str("status").ifEmpty { "Processing" }, mapTrackingStatus(o.trackingStatus)) else d.str("status")
    d["status"] = status
    d["seOrderId"] = o.seId
    if (d.str("marketplaceOrderId").isEmpty() && o.marketplaceOrderId.isNotEmpty()) d["marketplaceOrderId"] = o.marketplaceOrderId
    if (d.str("countryCode").isBlank() && o.countryCode.isNotEmpty()) d["countryCode"] = o.countryCode
    if (d.str("shipToPhone").isBlank() && o.shipToPhone.isNotEmpty()) d["shipToPhone"] = o.shipToPhone
    if (d.str("shipToEmail").isBlank() && o.shipToEmail.isNotEmpty()) d["shipToEmail"] = o.shipToEmail
    if (d["items"].jArr().isEmpty() && o.items.isNotEmpty()) d["items"] = itemsJson(o.items)
    // First time seen as Shipped / Delivered without a date: stamp the detection date (TR). The price
    // update normally sets shippingDate earlier; the shipping sync sets the real delivery date.
    if (d.str("shippingDate").isBlank() && statusRank(status) >= 1) d["shippingDate"] = stamp
    if (d.str("deliveryDate").isBlank() && status == "Delivered" && !d.bool("isEpp")) d["deliveryDate"] = stamp
    return before != d
}

private fun newOrderJson(o: SeOrder, skuCosts: Map<String, Double>, settings: ShopSettingsServer): JsonMap {
    val bucket = countryBucket(o.shipToCountry)
    val first = o.items.firstOrNull()
    val sku = first?.sku?.trim() ?: ""
    val qty = o.items.sumOf { it.declaredQuantity }.coerceAtLeast(1)
    val declared = o.items.sumOf { it.declaredPrice * it.declaredQuantity }
    val tariff = if (bucket == "US") declared * settings.usTariffPct / 100.0 else 0.0
    val productCost = if (sku.isNotEmpty()) (skuCosts[sku] ?: 0.0) * qty else 0.0
    val earned = settings.earned(o.totalPrice, o.taxAmount)
    return linkedMapOf(
        "id" to o.id.toString(),
        "orderDate" to o.creationDate,
        "orderQuantity" to qty,
        "receiverName" to o.shipToName,
        "trackingNumber" to o.seId,
        "shippingDate" to "",
        "country" to bucket,
        "customValue" to declared,
        "profit" to earned,
        "shippingCost" to 0.0,
        "tariffCost" to tariff,
        "productCost" to productCost,
        "netProfit" to earned - tariff - productCost, // shippingCost is still 0 here
        "status" to mapTrackingStatus(o.trackingStatus),
        "sku" to sku,
        "cargoCompany" to CARGO_SHIPENTEGRA,
        "deliveryDate" to "",
        "countryCode" to o.countryCode,
        "isOffsideAd" to false,
        "isRefunded" to false,
        "isEpp" to false,
        "source" to "api",
        "seOrderId" to o.seId,
        "purchaseOption" to (first?.let { purchaseOption(it) } ?: ""),
        "items" to itemsJson(o.items),
        "marketplaceOrderId" to o.marketplaceOrderId,
        "labelCarrier" to "",
        "shipToPhone" to o.shipToPhone,
        "shipToEmail" to o.shipToEmail,
        "kgDesi" to 0.0,
    )
}

/**
 * The buyer's variant choice that decides parcel size (AhrarWood read this per SKU). Generic rule: the
 * value of an option whose name mentions "option", else the first non-empty option value.
 */
private fun purchaseOption(item: SeItem): String =
    item.options.firstOrNull { it.first.contains("option", ignoreCase = true) && it.second.isNotBlank() }?.second?.trim()
        ?: item.options.firstOrNull { it.second.isNotBlank() }?.second?.trim()
        ?: ""

private fun itemsJson(items: List<SeItem>): List<Map<String, Any?>> = items.map { i ->
    linkedMapOf(
        "itemId" to i.id.toDouble(),
        "declaredPrice" to i.declaredPrice,
        "declaredQuantity" to i.declaredQuantity,
        "sku" to i.sku,
        "options" to i.options.map { (n, v) -> linkedMapOf("name" to n, "value" to v) },
        "imageUrl" to i.imageUrl,
    )
}

/** One feed page: (totalPages, orders). */
private suspend fun fetchPage(uid: String, page: Int): Pair<Int, List<SeOrder>> {
    val (status, body) = seCall(uid, "GET", "/orders/manual?page=$page&limit=$PAGE_SIZE", timeoutSeconds = 20)
    if (status != 200) throw IllegalStateException("ShipEntegra orders page $page: HTTP $status ${body.take(150)}")
    val data = MiniJson.parse(body).jObj()["data"].jObj()
    if (data.isEmpty()) throw IllegalStateException("ShipEntegra: no data in ${body.take(150)}")
    val total = data["totalPages"].jInt() ?: page
    return total to data["orders"].jArr().map { parseSeOrder(it.jObj()) }.filter { it.id != 0L }
}

private fun parseSeOrder(o: Map<String, Any?>): SeOrder {
    val shipTo = o["shipTo"].jObj()
    return SeOrder(
        id = o["id"].jLong() ?: 0L,
        shipEntegraOrderId = o["shipEntegraOrderId"].jLong() ?: 0L,
        creationDate = correctSeCreationDate(o["creationDate"].jStr() ?: ""),
        trackingStatus = o["trackingStatus"].jStr(),
        storeName = o["storeName"].jStr() ?: "",
        shipToName = shipTo["name"].jStr() ?: "",
        shipToCountry = shipTo["country"].jStr() ?: "",
        shipToPhone = shipTo["phone"].jStr() ?: "",
        shipToEmail = shipTo["email"].jStr() ?: "",
        totalPrice = o["totalPrice"].jDouble() ?: 0.0,
        taxAmount = o["taxAmount"].jDouble() ?: 0.0,
        items = o["items"].jArr().map { el ->
            val it = el.jObj()
            SeItem(
                id = it["id"].jLong() ?: 0L,
                name = it["name"].jStr() ?: "",
                sku = it["sku"].jStr() ?: "",
                declaredPrice = it["declaredPrice"].jDouble() ?: 0.0,
                declaredQuantity = it["declaredQuantity"].jInt() ?: 1,
                marketplaceOrderId = it["marketplaceOrderId"].jLong() ?: 0L,
                options = it["options"].jArr().map { op -> (op.jObj()["name"].jStr() ?: "") to (op.jObj()["value"].jStr() ?: "") },
                imageUrl = it["imageUrl"].jStr() ?: "",
            )
        },
    )
}
