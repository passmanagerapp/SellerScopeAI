package com.orderpanel.pages.admin

import androidx.compose.runtime.*
import com.orderpanel.api.serverCall
import com.orderpanel.strings.tr
import org.jetbrains.compose.web.dom.*

// Remote-area warning on the Create Label dialog (port of AhrarWood's AdminRemoteArea.kt): islands,
// overseas territories and other places far from the mainland, where FedEx/UPS add a remote-area surcharge,
// transit is longer, and some are outside their country's VAT/customs area (IOSS / UK VAT does not apply).
// Firestore keeps no postal code, so each row's recipient is read live from ShipEntegra
// (/api/ship-entegra-order-detail, cached per order for the page's lifetime). Fixed country + postal-prefix
// table — no API, no AI. Region names are proper nouns, kept as data.

internal data class RemoteArea(val name: String, val outsideVatArea: Boolean = false)

private class PrefixRule(val prefixes: List<String>, val area: RemoteArea)

private fun rule(name: String, vararg prefixes: String, outsideVat: Boolean = false) =
    PrefixRule(prefixes.toList(), RemoteArea(name, outsideVat))

private fun range(from: Int, to: Int, width: Int): Array<String> =
    (from..to).map { it.toString().padStart(width, '0') }.toTypedArray()

// Destinations recognised from the ISO code alone (ShipEntegra may send these instead of the parent country).
private val REMOTE_BY_ISO = mapOf(
    "FO" to RemoteArea("Faroe Islands", true),
    "GL" to RemoteArea("Greenland", true),
    "AX" to RemoteArea("Åland", true),
    "IC" to RemoteArea("Canary Islands", true),
    "EA" to RemoteArea("Ceuta / Melilla", true),
    "IM" to RemoteArea("Isle of Man"),
    "JE" to RemoteArea("Jersey", true),
    "GG" to RemoteArea("Guernsey", true),
    "GU" to RemoteArea("Guam", true),
    "VI" to RemoteArea("US Virgin Islands", true),
    "PR" to RemoteArea("Puerto Rico"),
    "AS" to RemoteArea("American Samoa", true),
    "MP" to RemoteArea("Northern Mariana Islands", true),
    "GP" to RemoteArea("Guadeloupe", true),
    "MQ" to RemoteArea("Martinique", true),
    "GF" to RemoteArea("French Guiana", true),
    "RE" to RemoteArea("Réunion", true),
    "YT" to RemoteArea("Mayotte", true),
)

// Postal-code prefixes, matched against the code's letters/digits only (spaces and dashes dropped).
// Longer (more specific) prefixes are listed before shorter ones of the same country.
private val REMOTE_BY_POSTAL: Map<String, List<PrefixRule>> = mapOf(
    "PT" to listOf(
        rule("Madeira", *range(90, 94, 2)),
        rule("Azores", *range(95, 99, 2)),
    ),
    "ES" to listOf(
        rule("Canary Islands", "35", "38", outsideVat = true),
        rule("Balearic Islands", "07"),
        rule("Ceuta", "51", outsideVat = true),
        rule("Melilla", "52", outsideVat = true),
    ),
    "FR" to listOf(
        rule("French overseas territory", "97", outsideVat = true),
        rule("Corsica", "20"),
    ),
    "IT" to listOf(
        rule("Livigno", "23041", outsideVat = true),
        rule("Campione d'Italia", "22061", outsideVat = true),
        rule("Sicily", *range(90, 98, 2)),
        rule("Sardinia", "07", "08", "09"),
    ),
    "GR" to listOf(
        rule("Mount Athos", "63086", outsideVat = true),
        rule("Crete", *range(70, 74, 2)),
        rule("Cyclades", "84"),
        rule("Dodecanese", "85"),
        rule("North Aegean islands", "81", "82", "83"),
        rule("Ionian islands", "28", "29", "31", "49"),
    ),
    "FI" to listOf(rule("Åland", "22", outsideVat = true)),
    "DE" to listOf(
        rule("Heligoland", "27498", outsideVat = true),
        rule("Büsingen", "78266", outsideVat = true),
    ),
    "NL" to listOf(
        rule("Texel", *range(1791, 1797, 4)),
        rule("Wadden islands", *range(8881, 8899, 4), *range(9161, 9166, 4)),
    ),
    "DK" to listOf(
        rule("Faroe Islands", "FO", outsideVat = true),
        rule("Greenland", "39", outsideVat = true),
    ),
    "GB" to listOf(
        rule("Outer Hebrides", "HS"),
        rule("Shetland", "ZE"),
        rule("Orkney", "KW15", "KW16", "KW17"),
        rule("Isles of Scilly", "TR21", "TR22", "TR23", "TR24", "TR25"),
        rule("Isle of Man", "IM"),
        rule("Jersey", "JE", outsideVat = true),
        rule("Guernsey", "GY", outsideVat = true),
    ),
    "US" to listOf(
        rule("US military (APO/FPO)", "090", "091", "092", "093", "094", "095", "096", "097", "098", "340", "962", "963", "964", "965", "966"),
        rule("Alaska", "995", "996", "997", "998", "999"),
        rule("Hawaii", "967", "968"),
        rule("Guam", "969", outsideVat = true),
        rule("US Virgin Islands", "008", outsideVat = true),
        rule("Puerto Rico", "006", "007", "009"),
    ),
    "CA" to listOf(
        rule("Northwest Territories / Nunavut", "X"),
        rule("Yukon", "Y"),
    ),
)

private val US_STATES = mapOf(
    "AK" to RemoteArea("Alaska"),
    "HI" to RemoteArea("Hawaii"),
    "AA" to RemoteArea("US military (APO/FPO)"),
    "AE" to RemoteArea("US military (APO/FPO)"),
    "AP" to RemoteArea("US military (APO/FPO)"),
)

/** The remote area a destination falls in, or null for an ordinary mainland address. */
internal fun remoteAreaFor(iso2: String, postalCode: String?, state: String? = null): RemoteArea? {
    val iso = iso2.trim().uppercase()
    REMOTE_BY_ISO[iso]?.let { return it }
    if (iso == "US") state?.trim()?.uppercase()?.let { US_STATES[it] }?.let { return it }
    val code = postalCode.orEmpty().uppercase().filter { it.isLetterOrDigit() }
    if (code.isEmpty()) return null
    val rules = REMOTE_BY_POSTAL[iso] ?: return null
    if (iso == "GB") {
        // UK outward codes vary in length ("KW1" vs "KW15"), so a plain prefix would read "KW1 5AB" as
        // Orkney. The inward code is always the last three characters: match the outward code exactly,
        // or its letters alone for an area rule ("HS", "ZE").
        if (code.length < 5) return null
        val outward = code.dropLast(3)
        val letters = outward.takeWhile { it.isLetter() }
        return rules.firstOrNull { r ->
            r.prefixes.any { p -> if (p.all { it.isLetter() }) letters == p else outward == p }
        }?.area
    }
    return rules.firstOrNull { r -> r.prefixes.any { code.startsWith(it) } }?.area
}

// ── Live recipient lookup ────────────────────────────────────────────────────

private class ShipToBrief(val country: String, val state: String?, val postalCode: String?)

private val shipToCache = mutableMapOf<String, ShipToBrief?>()

private fun parseShipTo(body: String): ShipToBrief? = try {
    val data: dynamic = JSON.parse<dynamic>(body).data
    val general: dynamic = data?.generalInfo ?: data?.generalInfoModel ?: data
    val shipTo: dynamic = general?.shipTo
    fun s(v: dynamic): String? = (v as? String)?.trim()?.takeIf { it.isNotEmpty() }
    if (shipTo == null || shipTo == undefined) null else ShipToBrief(s(shipTo.country).orEmpty(), s(shipTo.state), s(shipTo.postalCode))
} catch (_: Throwable) { null }

private suspend fun loadShipTo(seOrderId: String): ShipToBrief? {
    if (shipToCache.containsKey(seOrderId)) return shipToCache[seOrderId]
    val res = serverCall("ship-entegra-order-detail?seOrderId=$seOrderId&filter=general")
    if (!res.ok) return null // failures are retried next open
    val brief = parseShipTo(res.body)
    shipToCache[seOrderId] = brief
    return brief
}

/** Amber "remote area" line for one Create Label row; nothing for a mainland address or a failed lookup. */
@Composable
internal fun LabelRemoteAreaWarning(seOrderId: String, iso2: String) {
    var shipTo by remember(seOrderId) { mutableStateOf(shipToCache[seOrderId]) }
    LaunchedEffect(seOrderId) {
        if (shipTo == null && seOrderId.isNotEmpty() && seOrderId.all { it.isDigit() }) shipTo = loadShipTo(seOrderId)
    }
    val iso = iso2.ifEmpty { shipTo?.country.orEmpty() }
    val area = remoteAreaFor(iso, shipTo?.postalCode, shipTo?.state) ?: return
    Div({
        attr("title", tr("admin_label_remote_area_tip"))
        style {
            property("display", "flex"); property("flex-direction", "column"); property("gap", "2px"); property("font-size", "11px"); property("font-weight", "600")
            property("color", P.warn); property("background", P.warnBg); property("border-radius", "6px"); property("padding", "5px 8px")
        }
    }) {
        val where = listOfNotNull(area.name, shipTo?.postalCode).joinToString(" · ")
        Span { Text("⚠ ${tr("admin_label_remote_area")}: $where — ${tr("admin_label_remote_area_tip")}") }
        if (area.outsideVatArea) Span { Text(tr("admin_label_remote_outside_vat")) }
    }
}
