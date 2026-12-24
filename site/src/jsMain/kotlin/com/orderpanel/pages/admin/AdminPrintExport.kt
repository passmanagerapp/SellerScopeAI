package com.orderpanel.pages.admin

import com.orderpanel.strings.tr
import kotlin.js.Date

// Workshop print tools of the Orders tab (port of AhrarWood's AdminOrderPrintExport.kt + AdminBarcode.kt):
// quick-select (SKU / last N days / colour), A4 order slips (2 × 3 per page, product photo, options, the
// label's barcode) and barcode-only slips laid out like ShipEntegra's. Printing happens in a new browser
// tab (print or "Save as PDF"). The seller's own shop logo replaces AhrarWood's logo + Etsy badge.

private var printLogoUrl = ""

// ── Processing-tab quick-select filters (SKU / last-N-days / color) ──────────

/** Orders whose SKU (per line item, falling back to the order-level sku) matches [query] exactly. */
internal fun ordersMatchingSku(candidates: List<AdminOrder>, query: String): Set<String> {
    val q = query.trim()
    if (q.isEmpty()) return emptySet()
    return candidates.filter { o ->
        val skus = o.items.map { it.sku.ifBlank { o.sku } }.ifEmpty { listOf(o.sku) }
        skus.any { it.equals(q, ignoreCase = true) }
    }.mapTo(mutableSetOf()) { it.id }
}

/** Orders dated within the last [days] calendar days (today counts as day 1). */
internal fun ordersFromLastDays(candidates: List<AdminOrder>, days: Int): Set<String> {
    if (days <= 0) return emptySet()
    val now = Date()
    val cutoff = Date(now.getFullYear(), now.getMonth(), now.getDate() - (days - 1))
    val cutoffKey = "${cutoff.getFullYear()}-${(cutoff.getMonth() + 1).toString().padStart(2, '0')}-${cutoff.getDate().toString().padStart(2, '0')}"
    return candidates.filter { isoDayOf(it.orderDate) >= cutoffKey }.mapTo(mutableSetOf()) { it.id }
}

/** Orders whose item options carry a "Color"/"Renk" entry whose value contains [query]. */
internal fun ordersMatchingColor(candidates: List<AdminOrder>, query: String): Set<String> {
    val q = query.trim()
    if (q.isEmpty()) return emptySet()
    return candidates.filter { o ->
        o.items.any { item ->
            item.options.any { opt ->
                (opt.name.trim().equals("Color", true) || opt.name.trim().equals("Renk", true)) &&
                    opt.value.contains(q, ignoreCase = true)
            }
        }
    }.mapTo(mutableSetOf()) { it.id }
}

// Orders per printed page — a 2-column × 3-row grid fits one A4 sheet, cut in the
// gaps between the cells after printing (see the "Export PDF" button on the Processing tab).
private const val ORDERS_PER_PAGE = 6

/**
 * Opens a new browser tab with a print-ready 2-column grid of order slips — one per
 * selected Processing order — and triggers the browser print dialog so the admin can
 * print directly (or "Save as PDF") and cut the A4 sheet between the slips.
 */
internal fun exportOrdersToPrint(ordersToPrint: List<AdminOrder>, logoUrl: String) {
    printLogoUrl = logoUrl
    if (ordersToPrint.isEmpty()) return
    openPrintWindow(buildPrintHtml(ordersToPrint.sortedBy { orderDateSortKey(it.orderDate) }.map { PrintSlip(it, labelBarcodeNumber(it)) }))
}

/** One printed slip: [barcode] is the number to encode, [tag] a mark next to the name, [note] the reason line. */
private class PrintSlip(val order: AdminOrder, val barcode: String?, val tag: String = "", val note: String = "")

// Runs in the print tab. Where the options don't fit above the barcode, switches to the small
// type first, then shortens the longest value step by step and shows the "see Etsy" line. The page has a fixed width in mm, so
// the text wraps on screen exactly as it does on paper.
private const val FIT_OPTIONS_JS = """
    document.querySelectorAll('.items').forEach(function (box) {
        var list = box.querySelector('.list');
        var overflows = function () { return list.scrollHeight > list.clientHeight + 1; };
        if (!overflows()) { return; }
        box.classList.add('compact');
        if (!overflows()) { return; }
        // Several items: their sizes and colours matter more than a photo of the first one.
        var photo = box.parentElement.querySelector('.product-image');
        if (photo && list.querySelectorAll('.item').length > 1) { photo.remove(); }
        if (!overflows()) { return; }
        box.classList.add('cut');
        var values = Array.from(list.querySelectorAll('.opt')).map(function (el) { return { el: el, text: el.textContent }; });
        while (values.length && overflows()) {
            var longest = values.reduce(function (a, b) { return b.text.length > a.text.length ? b : a; });
            if (longest.text.length <= 12) { break; }
            longest.text = longest.text.slice(0, -Math.max(3, Math.floor(longest.text.length / 20))).trim();
            longest.el.textContent = longest.text + '…';
        }
        // Pinned, because print layout doesn't shrink the nested list the way the screen does.
        list.style.maxHeight = list.clientHeight + 'px';
    });
"""

private fun buildPrintHtml(slips: List<PrintSlip>): String {
    val pagesHtml = slips.chunked(ORDERS_PER_PAGE).joinToString("") { pageSlips ->
        """<div class="page">${pageSlips.joinToString("") { slipHtml(it) }}</div>"""
    }
    return """
        <!DOCTYPE html>
        <html>
        <head>
        <meta charset="utf-8">
        <title>Orders</title>
        <style>
          @page { size: A4; margin: 10mm; }
          * { box-sizing: border-box; }
          body { margin: 0; font-family: Arial, Helvetica, sans-serif; font-size: 12px; color: #111; }
          .page {
            display: grid;
            grid-template-columns: repeat(2, 1fr);
            grid-auto-rows: 90mm;
            gap: 10px;
            width: 190mm;
            max-height: 277mm;
            page-break-after: always;
            page-break-inside: avoid;
            overflow: hidden;
          }
          .page:last-child { page-break-after: auto; }
          .cell {
            position: relative;
            display: flex;
            flex-direction: column;
            height: 90mm;
            border: 1px solid #000;
            padding: 8px 10px;
            overflow: hidden;
            page-break-inside: avoid;
          }
          .badges { position: absolute; top: 6px; right: 6px; display: flex; align-items: center; gap: 5px; }
          .badges img { height: 16px; display: block; }
          .badges .etsy { width: 16px; border-radius: 4px; object-fit: contain; }
          .name { font-weight: 700; font-size: 13px; margin-bottom: 4px; }
          .tag { margin-left: 4px; padding: 0 5px; border: 1px solid #000; border-radius: 3px; font-size: 11px; }
          .field { margin-bottom: 2px; }
          .field b { font-weight: 700; }
          .items { display: flex; flex-direction: column; min-height: 0; margin-top: 6px; border-top: 1px dashed #999; padding-top: 6px; overflow-wrap: anywhere; }
          .list { flex: 0 1 auto; min-height: 0; overflow: hidden; }
          .more { display: none; flex: none; font-weight: 700; }
          .cut .more { display: block; }
          .item { margin-bottom: 6px; }
          .compact { font-size: 10px; line-height: 1.15; }
          .compact .item { margin-bottom: 3px; }
          .product-image { flex: 1; min-height: 0; display: flex; align-items: center; justify-content: center; overflow: hidden; padding: 4px 0; }
          .product-image img { max-width: 100%; max-height: 100%; object-fit: contain; }
          .beside { flex: 1 1 0; min-height: 0; display: flex; gap: 6px; margin-top: 6px; border-top: 1px dashed #999; padding-top: 6px; }
          .beside .items { flex: 1; min-width: 0; margin-top: 0; border-top: 0; padding-top: 0; }
          .beside .product-image { flex: 0 0 32mm; position: relative; padding: 0; }
          .beside .product-image img { position: absolute; inset: 0; width: 100%; height: 100%; }
          .barcode { margin-top: auto; padding-top: 4px; flex-shrink: 0; text-align: center; font-size: 11px; font-weight: 700; }
          .barcode svg { display: block; width: 100%; height: 9mm; }
          .barcode div { overflow-wrap: anywhere; line-height: 1.25; }
        </style>
        </head>
        <body>
        $pagesHtml
        <script>$FIT_OPTIONS_JS</script>
        </body>
        </html>
    """.trimIndent()
}

// Same 5 flags shown in the orders table's Country column (Admin.kt).
private val COUNTRY_FLAGS = mapOf("US" to "🇺🇸", "UK" to "🇬🇧", "EU" to "🇪🇺", "Canada" to "🇨🇦")

private fun slipFlag(country: String): String = COUNTRY_FLAGS[country] ?: "🌍"

private fun formatOrderDate(iso: String): String {
    val parts = isoDayOf(iso).split("-")
    return if (parts.size == 3) "${parts[2]}/${parts[1]}/${parts[0]}" else iso
}

// Print label per option name — "Purchase Options" prints as "Purchased option", "Color"/"Renk"
// as "Color"; anything else falls back to the option's own name (ShipEntegra has none currently).
private fun optionDisplayLabel(name: String): String = when (name.trim().lowercase()) {
    "purchase options" -> tr("admin_print_label_purchased_option")
    "color", "renk"    -> tr("admin_print_label_color")
    else                -> name
}

private fun slipHtml(slip: PrintSlip): String {
    val o = slip.order
    // Legacy orders synced before line items were persisted have no `items` — fall back
    // to the order-level sku/quantity (per the admin's instruction: leave blank if unknown).
    val items = o.items.ifEmpty { listOf(AdminOrderItem(sku = o.sku, declaredQuantity = o.orderQuantity)) }
    // Several items don't fit the fixed-height cell one field per line: two lines per item instead,
    // or the last items and the barcode would be cut off.
    val compact = items.size > 1
    val itemsHtml = items.joinToString("") { item ->
        if (compact) return@joinToString """
        <div class="item">
          <div>${esc(tr("admin_print_label_sku"))}: <b>${esc(item.sku.ifBlank { o.sku })}</b> · ${esc(tr("admin_print_label_qty"))}: <b>${item.declaredQuantity}</b></div>
          <div><b>${item.options.joinToString(" · ") { """<span class="opt">${esc(it.value)}</span>""" }}</b></div>
        </div>
        """.trimIndent()
        val optionLines = item.options.joinToString("") { opt ->
            """<div class="field">${esc(optionDisplayLabel(opt.name))}: <b class="opt">${esc(opt.value)}</b></div>"""
        }
        """
        <div class="item">
          <div class="field">${esc(tr("admin_print_label_sku"))}: <b>${esc(item.sku.ifBlank { o.sku })}</b></div>
          <div class="field">${esc(tr("admin_print_label_qty"))}: <b>${item.declaredQuantity}</b></div>
          $optionLines
        </div>
        """.trimIndent()
    }
    val phoneHtml = if (o.shipToPhone.isNotBlank())
        """<div class="field">${esc(tr("admin_print_label_phone"))}: <b>${esc(o.shipToPhone)}</b></div>""" else ""
    val emailHtml = if (o.shipToEmail.isNotBlank())
        """<div class="field">${esc(tr("admin_print_label_email"))}: <b>${esc(o.shipToEmail)}</b></div>""" else ""
    // Print-only: the product photo, used just for this slip so the packer can visually
    // confirm the item — not shown anywhere else in the admin UI.
    val productImageUrl = items.firstOrNull()?.imageUrl.orEmpty()
    val productImageHtml = if (productImageUrl.isNotBlank())
        """<div class="product-image"><img src="${esc(productImageUrl)}" alt=""></div>""" else ""
    val skus = items.map { it.sku.ifBlank { o.sku } }.distinct().joinToString(", ")
    // Same barcode as on the ShipEntegra label, so the slip can be scanned against the parcel.
    val barcodeHtml = slip.barcode?.let { number ->
        code128Svg(number)?.let { """<div class="barcode">$it<div>${esc(number)}</div><div>${esc(o.receiverName)} - ${esc(skus)}</div></div>""" }
    }.orEmpty()
    val noteHtml = if (slip.note.isNotEmpty())
        """<div class="field"><b class="opt">${esc(slip.note)}</b></div>""" else ""
    val tagHtml = if (slip.tag.isNotEmpty()) """ <span class="tag">${esc(slip.tag)}</span>""" else ""
    val dateHtml = if (o.orderDate.isNotBlank())
        """<div class="field">${esc(tr("admin_print_label_date"))}: <b>${esc(formatOrderDate(o.orderDate))}</b></div>""" else ""
    val countryHtml = if (o.country.isNotBlank())
        """<div class="field">${esc(tr("admin_print_label_country"))}: <b>${slipFlag(o.country)} ${esc(o.country)}</b></div>""" else ""
    val itemsBlock = """<div class="items${if (compact) " compact" else ""}"><div class="list">$noteHtml$itemsHtml</div><div class="more">${esc(tr("admin_print_options_more"))}</div></div>"""
    // The barcode takes the height the photo used to have, so on those slips the photo sits beside the items.
    val bodyHtml = if (barcodeHtml.isEmpty()) productImageHtml + itemsBlock
        else """<div class="beside">$itemsBlock$productImageHtml</div>"""
    // Absolute URLs — the print tab is a freshly document.write()-ten window, so a
    // relative "/banner_logo.png" would resolve against about:blank and 404.
    val logoUrl = printLogoUrl
    return """
        <div class="cell">
          ${if (logoUrl.isNotBlank()) """<div class="badges"><img src="${esc(logoUrl)}" alt=""></div>""" else ""}
          $dateHtml
          <div class="name">${esc(o.receiverName)}$tagHtml</div>
          $countryHtml
          $phoneHtml
          $emailHtml
          $bodyHtml
          $barcodeHtml
        </div>
    """.trimIndent()
}

internal fun esc(s: String): String = s
    .replace("&", "&amp;")
    .replace("<", "&lt;")
    .replace(">", "&gt;")
    .replace("\"", "&quot;")

// Waits for every <img> in the print window (logo + product photos) to finish loading
// before calling print() — a fixed short delay let print() fire before images over the
// network had actually loaded, so they showed up blank/missing in the output.
@Suppress("UNUSED_PARAMETER")
internal fun openPrintWindow(html: String): Unit = js("""
    (function() {
        var w = window.open('', '_blank');
        if (!w) { return; }
        w.document.open();
        w.document.write(html);
        w.document.close();
        w.focus();
        var printed = false;
        function doPrint() {
            if (printed) { return; }
            printed = true;
            try { w.print(); } catch (e) {}
        }
        var imgs = w.document.images;
        var remaining = imgs.length;
        if (remaining === 0) {
            setTimeout(doPrint, 150);
        } else {
            var onOne = function() {
                remaining--;
                if (remaining <= 0) { setTimeout(doPrint, 100); }
            };
            for (var i = 0; i < imgs.length; i++) {
                var img = imgs[i];
                if (img.complete) { onOne(); }
                else {
                    img.addEventListener('load', onOne);
                    img.addEventListener('error', onOne);
                }
            }
        }
        setTimeout(doPrint, 5000);
    })()
""")

// Code 128 symbol widths (bar, space, bar, …) by symbol value 0..105. The stop symbol is separate.
private const val CODE128_WIDTHS =
    "212222 222122 222221 121223 121322 131222 122213 122312 132212 221213 221312 231212 112232 122132 122231 " +
    "113222 123122 123221 223211 221132 221231 213212 223112 312131 311222 321122 321221 312212 322112 322211 " +
    "212123 212321 232121 111323 131123 131321 112313 132113 132311 211313 231113 231311 112133 112331 132131 " +
    "113123 113321 133121 313121 211331 231131 213113 213311 213131 311123 311321 331121 312113 312311 332111 " +
    "314111 221411 431111 111224 111422 121124 121421 141122 141221 112214 112412 122114 122411 142112 142211 " +
    "241211 221114 413111 241112 134111 111242 121142 121241 114212 124112 124211 411212 421112 421211 212141 " +
    "214121 412121 111143 111341 131141 114113 114311 411113 411311 113141 114131 311141 411131 211412 211214 211232"
private const val CODE128_STOP = "2331112"
private const val CODE128_START_B = 104
private const val QUIET_ZONE = 10

/** Code 128 (set B) barcode of [text] as an SVG that stretches to its container; null when [text] can't be encoded. */
internal fun code128Svg(text: String): String? {
    if (text.isEmpty() || text.any { it !in ' '..'~' }) return null
    val table = CODE128_WIDTHS.split(" ")
    val values = text.map { it.code - 32 }
    val check = (CODE128_START_B + values.withIndex().sumOf { (i, v) -> (i + 1) * v }) % 103
    val widths = (listOf(CODE128_START_B) + values + check).joinToString("") { table[it] } + CODE128_STOP

    var x = QUIET_ZONE
    val path = StringBuilder()
    widths.forEachIndexed { i, c ->
        val w = c.digitToInt()
        if (i % 2 == 0) path.append("M$x 0h${w}v1h-${w}z")
        x += w
    }
    return """<svg xmlns="http://www.w3.org/2000/svg" viewBox="0 0 ${x + QUIET_ZONE} 1" preserveAspectRatio="none" shape-rendering="crispEdges"><path d="$path" fill="#000"/></svg>"""
}

/**
 * The number ShipEntegra's label barcode encodes: its own order id, whatever the service. Null while
 * the order has no label bought through the panel, or when no ShipEntegra id is stored.
 */
internal fun labelBarcodeNumber(o: AdminOrder): String? =
    if (o.source != "api" || o.labelCarrier.isEmpty()) null
    else o.seOrderId.ifEmpty { o.trackingNumber }.takeIf { it.isNotEmpty() && it.all(Char::isDigit) }

/** Barcode-only slips for [orders], oldest first; an order with no label yet gets none. */
internal fun orderBarcodeSlips(orders: List<AdminOrder>): List<BarcodeSlip> = orders.sortedBy { it.orderDate }.mapNotNull { o ->
    val skus = o.items.map { it.sku.ifBlank { o.sku } }.distinct().joinToString(", ").ifEmpty { o.sku }
    labelBarcodeNumber(o)?.let { BarcodeSlip(it, o.labelCarrier, o.countryCode.ifBlank { o.country }, o.receiverName, skus) }
}

/** One slip of [printBarcodeSlips]. [carrier] is the label's service id, e.g. "shipentegra-express"; blank when unknown. */
internal data class BarcodeSlip(
    val number: String,
    val carrier: String,
    val iso2: String,
    val receiver: String,
    val sku: String,
)

/** Prints the slips three to a row on A4, laid out like ShipEntegra's own order-detail slip. */
internal fun printBarcodeSlips(slips: List<BarcodeSlip>) {
    val cells = slips.mapNotNull { s ->
        val svg = code128Svg(s.number) ?: return@mapNotNull null
        val head = listOf("[1/1] ${s.number} ${carrierLabel(s.carrier)}".trim(), s.iso2).filter { it.isNotBlank() }.joinToString(" | ")
        """
        <div class="slip">
          $svg
          <div><b>${esc(head)}</b></div>
          <div>${esc(tr("admin_print_label_to"))}: <b>${esc(s.receiver)}</b></div>
          <div>${esc(tr("admin_print_label_sku"))}: <b>${esc(s.sku)}</b></div>
        </div>
        """.trimIndent()
    }
    if (cells.isEmpty()) return
    openPrintWindow(
        """
        <!DOCTYPE html>
        <html>
        <head>
        <meta charset="utf-8">
        <title>${esc(tr("admin_print_barcodes"))}</title>
        <style>
          @page { size: A4; margin: 10mm; }
          * { box-sizing: border-box; }
          body { margin: 0; font-family: Arial, Helvetica, sans-serif; font-size: 11px; line-height: 1.4; color: #000; }
          .slip {
            display: inline-block; vertical-align: top; width: 63mm; padding: 3mm 0;
            text-align: center; overflow-wrap: anywhere; page-break-inside: avoid;
          }
          .slip svg { display: block; width: 100%; height: 9mm; margin-bottom: 1mm; }
        </style>
        </head>
        <body>${cells.joinToString("")}</body>
        </html>
        """.trimIndent()
    )
}
