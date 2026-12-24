package com.orderpanel.pages.admin

// Data layer + shared helpers of the seller panel, moved out of pages/Admin.kt (ADR-0002): the encrypted
// Firestore access (users/{uid}/…), date helpers (both date shapes, ADR-0006) and the CSV import.

import androidx.compose.runtime.*
import com.orderpanel.firebase.getDownloadURL
import com.orderpanel.firebase.getFirebaseAuth
import com.orderpanel.firebase.getStorage
import com.orderpanel.firebase.onAuthStateChanged
import com.orderpanel.firebase.signOut
import com.orderpanel.firebase.storageRef
import com.orderpanel.firebase.uploadBytes
import com.varabyte.kobweb.core.Page
import com.varabyte.kobweb.core.rememberPageContext
import dev.gitlive.firebase.Firebase
import dev.gitlive.firebase.firestore.firestore
import kotlin.js.Date
import kotlin.js.Promise
import kotlin.math.roundToLong
import kotlinx.browser.document
import kotlinx.browser.window
import kotlinx.coroutines.MainScope
import kotlinx.coroutines.await
import kotlinx.coroutines.launch
import kotlinx.serialization.Serializable
import kotlinx.serialization.encodeToString
import kotlinx.serialization.decodeFromString
import kotlinx.serialization.json.Json as KJson
import com.orderpanel.crypto.encrypt
import com.orderpanel.crypto.decrypt
import org.jetbrains.compose.web.attributes.InputType
import org.jetbrains.compose.web.attributes.value
import org.jetbrains.compose.web.dom.*
import com.orderpanel.strings.AboutStrings
import com.orderpanel.strings.getStrings
import com.varabyte.kobweb.compose.style.KobwebComposeStyleSheet.attr


internal const val FS_COLLECTION    = "admin_orders"
internal const val FS_CONFIG_COL    = "app_config"
internal const val FS_SKUS_DOC      = "skus"
internal const val FS_SNAPSHOTS_COL = "monthly_snapshots"
internal const val FS_LOSSES_COL    = "losses"
internal const val DAILY_AD_BUDGET  = 19.5


internal val coder = KJson { ignoreUnknownKeys = true }

// ── Firestore helpers ─────────────────────────────────────────────────────────

internal val db get() = Firebase.firestore

internal fun currentUid(): String {
    val auth = getFirebaseAuth()
    val uid  = auth?.currentUser?.uid
    return uid?.toString() ?: error("No authenticated user")
}

internal fun userOrders() =
    db.collection("users").document(currentUid()).collection(FS_COLLECTION)

internal fun userConfig() =
    db.collection("users").document(currentUid()).collection(FS_CONFIG_COL).document(FS_SKUS_DOC)

internal fun userSnapshots() =
    db.collection("users").document(currentUid()).collection(FS_SNAPSHOTS_COL)

internal fun userLosses() =
    db.collection("users").document(currentUid()).collection(FS_LOSSES_COL)

internal suspend fun fsLoadLosses(): List<LossEntry> = try {
    val snap = userLosses().get()
    val uid  = currentUid()
    snap.documents.mapNotNull { doc ->
        try {
            val payload = doc.data(EncryptedPayload.serializer())
            if (payload.enc.isNotEmpty()) {
                coder.decodeFromString<LossEntry>(decrypt(payload.enc, uid))
            } else {
                val entry = doc.data(LossEntry.serializer())
                MainScope().launch { try { fsSaveLoss(entry) } catch (_: Throwable) {} }
                entry
            }
        } catch (_: Throwable) {
            try { doc.data(LossEntry.serializer()) } catch (_: Throwable) { null }
        }
    }.sortedByDescending { it.date }
} catch (e: Throwable) { emptyList() }

internal suspend fun fsSaveLoss(entry: LossEntry) {
    val enc = encrypt(coder.encodeToString(entry), currentUid())
    userLosses().document(entry.id).set(EncryptedPayload.serializer(), EncryptedPayload(enc))
}

internal suspend fun fsDeleteLoss(id: String) {
    userLosses().document(id).delete()
}

internal suspend fun fsLoadConfig(): SkuConfig = try {
    val doc = userConfig().get()
    if (!doc.exists)  SkuConfig()
    val uid = currentUid()
    try {
        val payload = doc.data(EncryptedPayload.serializer())
        if (payload.enc.isNotEmpty()) {
            coder.decodeFromString<SkuConfig>(decrypt(payload.enc, uid))
        } else {
            val config = doc.data(SkuConfig.serializer())
            MainScope().launch { try { fsSaveConfig(config) } catch (_: Throwable) {} }
            config
        }
    } catch (_: Throwable) {
        try { doc.data(SkuConfig.serializer()) } catch (_: Throwable) { SkuConfig() }
    }
} catch (e: Throwable) { SkuConfig() }

internal suspend fun fsSaveConfig(config: SkuConfig) {
    val enc = encrypt(coder.encodeToString(config), currentUid())
    userConfig().set(EncryptedPayload.serializer(), EncryptedPayload(enc))
}

internal fun adminOrderFromDynamic(data: dynamic, docId: String): AdminOrder? = try {
    AdminOrder(
        id             = data.id?.toString()?.takeIf { it.isNotEmpty() } ?: docId,
        orderDate      = normalizeCsvDate(data.orderDate?.toString() ?: ""),
        orderQuantity  = data.orderQuantity?.toString()?.toIntOrNull() ?: 1,
        receiverName   = data.receiverName?.toString() ?: "",
        trackingNumber = data.trackingNumber?.toString() ?: "",
        shippingDate   = normalizeCsvDate(data.shippingDate?.toString() ?: ""),
        country        = data.country?.toString() ?: "Other",
        customValue    = data.customValue?.toString()?.toDoubleOrNull() ?: 0.0,
        profit         = data.profit?.toString()?.toDoubleOrNull() ?: 0.0,
        shippingCost   = data.shippingCost?.toString()?.toDoubleOrNull() ?: 0.0,
        tariffCost     = data.tariffCost?.toString()?.toDoubleOrNull() ?: 0.0,
        productCost    = data.productCost?.toString()?.toDoubleOrNull() ?: 0.0,
        netProfit      = data.netProfit?.toString()?.toDoubleOrNull() ?: 0.0,
        status         = data.status?.toString() ?: "Processing",
        sku            = data.sku?.toString() ?: "",
        cargoCompany   = data.cargoCompany?.toString() ?: ""
    )
} catch (e: Throwable) {
    console.error("adminOrderFromDynamic failed for $docId: ${e.message}")
    null
}

// Returns Pair(orders, totalDocsFetched) so the caller can show a diagnostic
internal suspend fun fsLoadOrders(): Pair<List<AdminOrder>, Int> {
    val snap  = userOrders().get()
    val total = snap.documents.size
    console.log("fsLoadOrders: fetched $total documents")
    val uid = currentUid()
    val orders = snap.documents.mapNotNull { doc ->
        try {
            val payload = doc.data(EncryptedPayload.serializer())
            if (payload.enc.isNotEmpty()) {
                val order = coder.decodeFromString<AdminOrder>(decrypt(payload.enc, uid))
                order.copy(orderDate = normalizeCsvDate(order.orderDate))
            } else {
                // Old unencrypted document — load then migrate to encrypted format
                val order = try {
                    val o = doc.data(AdminOrder.serializer())
                    o.copy(orderDate = normalizeCsvDate(o.orderDate))
                } catch (e: Throwable) {
                    console.warn("Legacy decode failed for ${doc.id}: ${e.message}")
                    val raw: dynamic = doc.asDynamic().js?.data()
                    if (raw != null) adminOrderFromDynamic(raw, doc.id) else null
                }
                if (order != null) MainScope().launch { try { fsSaveOrder(order) } catch (_: Throwable) {} }
                order
            }
        } catch (e: Throwable) {
            console.warn("Encrypted decode failed for ${doc.id}: ${e.message}; trying legacy")
            try {
                val o = doc.data(AdminOrder.serializer())
                o.copy(orderDate = normalizeCsvDate(o.orderDate))
            } catch (e2: Throwable) {
                val raw: dynamic = doc.asDynamic().js?.data()
                if (raw != null) adminOrderFromDynamic(raw, doc.id)
                else { console.error("No data for ${doc.id}"); null }
            }
        }
    }.sortedByDescending { orderDateSortKey(it.orderDate) }
    console.log("fsLoadOrders: decoded ${orders.size} / $total orders")
    return orders to total
}

internal suspend fun fsSaveOrder(order: AdminOrder) {
    val enc = encrypt(coder.encodeToString(order), currentUid())
    userOrders().document(order.id).set(EncryptedPayload.serializer(), EncryptedPayload(enc))
}

internal suspend fun fsDeleteOrder(id: String) {
    userOrders().document(id).delete()
}

internal suspend fun fsUpdateOrder(order: AdminOrder) = fsSaveOrder(order)

internal suspend fun fsLoadSnapshots(): List<MonthlySnapshot> = try {
    val snap = userSnapshots().get()
    val uid  = currentUid()
    snap.documents.mapNotNull { doc ->
        try {
            val payload = doc.data(EncryptedPayload.serializer())
            if (payload.enc.isNotEmpty()) {
                coder.decodeFromString<MonthlySnapshot>(decrypt(payload.enc, uid))
            } else {
                val snapshot = doc.data(MonthlySnapshot.serializer())
                MainScope().launch { try { fsSaveSnapshot(snapshot) } catch (_: Throwable) {} }
                snapshot
            }
        } catch (_: Throwable) {
            try { doc.data(MonthlySnapshot.serializer()) } catch (_: Throwable) { null }
        }
    }
} catch (e: Throwable) { emptyList() }

internal suspend fun fsSaveSnapshot(snapshot: MonthlySnapshot) {
    val enc = encrypt(coder.encodeToString(snapshot), currentUid())
    userSnapshots().document(snapshot.month).set(EncryptedPayload.serializer(), EncryptedPayload(enc))
}

internal suspend fun fsDeleteSnapshot(month: String) {
    userSnapshots().document(month).delete()
}

// ── Helpers ───────────────────────────────────────────────────────────────────

// Extract YYYY-MM key from a MM/DD/YY date (used by the month selector)
// Order dates come in two shapes: "MM/DD/YY" (CSV / hand-entered, legacy) and ISO
// "yyyy-MM-dd[ HH:mm:ss]" (ShipEntegra sync, and the canonical format going forward — ADR-0006).
// These three helpers accept both; normalizeCsvDate() maps ISO onto MM/DD/YY.
internal fun orderMonthKey(date: String): String? {
    val p = normalizeCsvDate(date).split("/")
    if (p.size != 3) return null
    val mm = p[0].padStart(2, '0')
    val yy = p[2].trim()
    return if (mm.length == 2 && yy.length == 2) "20$yy-$mm" else null
}

// MM/DD/YY → YYYYMMDD string for chronological sorting
internal fun orderDateSortKey(date: String): String {
    val s = date.trim()
    // ISO keeps its time of day, so same-day orders still sort by time.
    if (s.length >= 10 && s.substring(0, 10).matches(Regex("\\d{4}-\\d{2}-\\d{2}"))) {
        return s.substring(0, 10).replace("-", "") + s.drop(10).filter { it.isDigit() }.padEnd(6, '0').take(6)
    }
    val p = normalizeCsvDate(s).split("/")
    if (p.size != 3) return s
    return "20${p[2].trim()}${p[0].padStart(2, '0')}${p[1].padStart(2, '0')}000000"
}

internal fun parseDateMs(mmddyy: String): Double? {
    val p = normalizeCsvDate(mmddyy).split("/")
    if (p.size != 3) return null
    val mm = p[0].toIntOrNull() ?: return null
    val dd = p[1].toIntOrNull() ?: return null
    val yy = p[2].trim().toIntOrNull() ?: return null
    return Date(2000 + yy, mm - 1, dd).getTime()
}

// Parses YYYY-MM-DD (from HTML date input) to epoch ms
internal fun parseIsoDateMs(iso: String): Double? {
    val p = iso.split("-")
    if (p.size != 3) return null
    val yyyy = p[0].toIntOrNull() ?: return null
    val mm   = p[1].toIntOrNull() ?: return null
    val dd   = p[2].toIntOrNull() ?: return null
    return Date(yyyy, mm - 1, dd).getTime()
}

internal fun addDaysMs(ms: Double, days: Int): Double = ms + days.toDouble() * 86_400_000.0

internal fun todayMs(): Double {
    val d = Date()
    return Date(d.getFullYear(), d.getMonth(), d.getDate()).getTime()
}

internal fun msToMmDdYy(ms: Double): String {
    val d = Date(ms)
    val mm = (d.getMonth() + 1).toString().padStart(2, '0')
    val dd = d.getDate().toString().padStart(2, '0')
    val yy = (d.getFullYear() % 100).toString().padStart(2, '0')
    return "$mm/$dd/$yy"
}

internal fun Double.fmt2(): String {
    val rounded = (this * 100).roundToLong()
    val whole   = rounded / 100
    val frac    = kotlin.math.abs(rounded % 100).toString().padStart(2, '0')
    return "$whole.$frac"
}

internal fun currentMonthKey(): String {
    val now = Date()
    val m = now.getMonth() + 1
    return "${now.getFullYear()}-${m.toString().padStart(2, '0')}"
}

internal fun todayIso(): String {
    val now = Date()
    val m  = (now.getMonth() + 1).toString().padStart(2, '0')
    val d  = now.getDate().toString().padStart(2, '0')
    return "${now.getFullYear()}-$m-$d"
}

internal fun firstOfMonthIso(): String = "${currentMonthKey()}-01"

internal fun formDefaultDate(filterMonth: String): String =
    if (filterMonth == "all" || filterMonth == currentMonthKey()) todayIso() else "$filterMonth-01"

internal fun lastDayOfMonthIso(monthKey: String): String {
    val (year, month) = monthKey.split("-").map { it.toInt() }
    val lastDay = Date(year, month, 0).getDate() // day 0 of next month = last day of this month
    return "$monthKey-${lastDay.toString().padStart(2, '0')}"
}

internal fun monthLabel(key: String, s: AboutStrings = getStrings()): String {
    val names = listOf(s.monthJanuary, s.monthFebruary, s.monthMarch, s.monthApril,
        s.monthMay, s.monthJune, s.monthJuly, s.monthAugust, s.monthSeptember,
        s.monthOctober, s.monthNovember, s.monthDecember)
    return try {
        val p = key.split("-")
        "${names[(p[1].toInt() - 1).coerceIn(0, 11)]} ${p[0]}"
    } catch (e: Exception) { key }
}

// ── CSV import ────────────────────────────────────────────────────────────────

internal fun parseCsvRow(line: String): List<String> {
    val result  = mutableListOf<String>()
    val current = StringBuilder()
    var inQuotes = false
    var i = 0
    while (i < line.length) {
        val c = line[i]
        when {
            c == '"' && !inQuotes -> inQuotes = true
            c == '"' && inQuotes  -> {
                if (i + 1 < line.length && line[i + 1] == '"') { current.append('"'); i++ }
                else inQuotes = false
            }
            c == ',' && !inQuotes -> { result.add(current.toString().trim()); current.clear() }
            else -> current.append(c)
        }
        i++
    }
    result.add(current.toString().trim())
    return result
}

internal val EU_COUNTRY_NAMES = setOf(
    "germany", "france", "italy", "spain", "netherlands", "belgium", "sweden", "poland",
    "austria", "switzerland", "denmark", "finland", "norway", "portugal", "greece",
    "czech republic", "hungary", "romania", "slovakia", "slovenia", "croatia", "bulgaria",
    "estonia", "latvia", "lithuania", "luxembourg", "malta", "cyprus", "ireland"
)

internal fun normalizeCountry(raw: String): String {
    val s = raw.trim().lowercase()
    return when {
        s.contains("united states") || s == "us" || s == "usa" || s.contains("america") -> "US"
        s.contains("united kingdom") || s == "uk" || s == "gb" || s.contains("great britain") -> "UK"
        s.contains("canada") -> "Canada"
        s in EU_COUNTRY_NAMES -> "EU"
        else -> "Other"
    }
}

internal val MONTH_NAMES = mapOf(
    "jan" to "01", "feb" to "02", "mar" to "03", "apr" to "04",
    "may" to "05", "jun" to "06", "jul" to "07", "aug" to "08",
    "sep" to "09", "oct" to "10", "nov" to "11", "dec" to "12"
)

// Normalizes any date format to MM/DD/YY for storage and display
internal fun normalizeCsvDate(raw: String): String {
    val s = raw.trim()
    // Already MM/DD/YY — pass through (normalize padding)
    val shortSlash = Regex("^(\\d{1,2})/(\\d{1,2})/(\\d{2})$").find(s)
    if (shortSlash != null) {
        val (mm, dd, yy) = shortSlash.destructured
        return "${mm.padStart(2,'0')}/${dd.padStart(2,'0')}/$yy"
    }
    // YYYY-MM-DD (legacy ISO stored by older versions)
    if (s.length >= 10 && s.substring(0, 10).matches(Regex("\\d{4}-\\d{2}-\\d{2}"))) {
        val yy = s.substring(2, 4)
        val mm = s.substring(5, 7)
        val dd = s.substring(8, 10)
        return "$mm/$dd/$yy"
    }
    // MM/DD/YYYY or M/D/YYYY
    val longSlash = Regex("^(\\d{1,2})/(\\d{1,2})/(\\d{4})").find(s)
    if (longSlash != null) {
        val (mm, dd, yyyy) = longSlash.destructured
        return "${mm.padStart(2,'0')}/${dd.padStart(2,'0')}/${yyyy.substring(2)}"
    }
    // "Apr 15, 2025" or "April 15, 2025"
    val wordMatch = Regex("^([A-Za-z]+)\\s+(\\d{1,2}),?\\s+(\\d{4})").find(s)
    if (wordMatch != null) {
        val (mon, dd, yyyy) = wordMatch.destructured
        val mm = MONTH_NAMES[mon.lowercase().take(3)] ?: return s
        return "$mm/${dd.padStart(2,'0')}/${yyyy.substring(2)}"
    }
    return s
}

internal fun csvRowToOrder(
    row: List<String>, idx: Map<String, Int>, skuCosts: Map<String, Double>
): AdminOrder? {
    fun col(key: String) = idx[key]?.takeIf { it >= 0 }?.let { if (it < row.size) row[it] else "" } ?: ""
    fun colDouble(key: String) = col(key).replace(",", ".").toDoubleOrNull() ?: 0.0
    val dateRaw     = normalizeCsvDate(col("saleDate"))
    val name        = col("fullName").ifBlank { return null }
    val qty         = col("qty").toIntOrNull()?.coerceAtLeast(1) ?: 1
    val country     = normalizeCountry(col("country"))
    val sku         = col("sku")
    val prodCost    = skuCosts[sku.uppercase()] ?: skuCosts[sku] ?: 0.0
    val customValue = (colDouble("orderValue") - colDouble("discount")).coerceAtLeast(0.0)
    val tariffCost  = if (country == "US") customValue * 0.10 else 0.0
    val id = Date().getTime().toLong().toString()
    return AdminOrder(
        id = id, orderDate = dateRaw, orderQuantity = qty,
        receiverName = name, trackingNumber = "", shippingDate = "",
        country = country, customValue = customValue, profit = 0.0,
        shippingCost = 0.0, tariffCost = tariffCost,
        productCost = prodCost, netProfit = -(tariffCost + prodCost),
        status = "Processing", sku = sku
    )
}

