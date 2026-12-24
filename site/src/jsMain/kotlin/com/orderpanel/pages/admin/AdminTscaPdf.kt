package com.orderpanel.pages.admin

import kotlin.js.Date
import kotlin.math.min

// TSCA (Toxic Substances Control Act) certification for a shipment held in US customs — behind the
// "Belge" column of the Customs Risk card. AhrarWood fills a flattened template that has its owner's
// certifier details and signature baked in; that can't serve many sellers, so SellerScope draws the
// whole one-page form here: the carrier's public wording, the ticked Negative Certification, the
// seller's own certifier details from ShopSettings (typed name as the signature) and the per-shipment
// fields (date, FedEx waybill, up to seven product lines). Plain PDF 1.4, uncompressed, three standard
// Helvetica fonts — no library, no template file.

internal const val TSCA_MAX_PRODUCTS = 7

private const val PAGE_W = 612.0
private const val PAGE_H = 792.0
private const val LEFT = 72.0
private const val RIGHT_EDGE = 540.0

// Helvetica advance widths (1/1000 em) for ASCII 32..126, so a long value can shrink to stay on the page.
private val HELVETICA_WIDTHS = intArrayOf(
    278, 278, 355, 556, 556, 889, 667, 191, 333, 333, 389, 584, 278, 333, 278, 278, 556, 556, 556, 556,
    556, 556, 556, 556, 556, 556, 278, 278, 584, 584, 584, 556, 1015, 667, 667, 722, 722, 667, 611, 778,
    722, 278, 500, 667, 556, 833, 722, 778, 667, 778, 722, 667, 611, 722, 667, 944, 667, 667, 611, 278,
    278, 278, 469, 556, 333, 556, 556, 500, 556, 556, 278, 556, 556, 222, 222, 500, 222, 833, 556, 556,
    556, 556, 333, 500, 278, 556, 500, 722, 500, 500, 500, 334, 260, 334, 584,
)

private val COMBINING_MARKS = Regex("[\u0300-\u036f]")

private val LOOKALIKES = mapOf(
    'ı' to "i", 'ß' to "ss", 'ł' to "l", 'ø' to "o", 'đ' to "d", 'æ' to "ae",
    '‘' to "'", '’' to "'", '“' to "\"", '”' to "\"", '–' to "-", '—' to "-",
)

/** Who signs the form: the seller's details from ShopSettings. */
internal data class TscaCertifier(
    val company: String = "",
    val address: String = "",
    val name: String = "",
    val title: String = "",
    val phone: String = "",
    val email: String = "",
) {
    /** The form needs at least a name, phone and e-mail. */
    val complete: Boolean get() = name.isNotBlank() && phone.isNotBlank() && email.isNotBlank()
}

internal fun ShopSettings.tscaCertifier() = TscaCertifier(tscaCompany, tscaAddress, tscaName, tscaTitle, tscaPhone, tscaEmail)

/** MM/DD/YYYY in the browser's zone — the format the carrier's own sample used. */
internal fun tscaToday(): String {
    val d = Date()
    fun two(n: Int) = n.toString().padStart(2, '0')
    return "${two(d.getMonth() + 1)}/${two(d.getDate())}/${d.getFullYear()}"
}

/** ASCII only (WinAnsi Helvetica + the width table): accents folded, whitespace collapsed, the rest "?". */
internal fun tscaAscii(s: String): String {
    val mapped = buildString { for (c in s) append(LOOKALIKES[c] ?: c.toString()) }
    val folded = mapped.replace(Regex("\\s+"), " ")
        .asDynamic().normalize("NFD").unsafeCast<String>()
        .replace(COMBINING_MARKS, "")
    return folded.map { if (it in ' '..'~') it else '?' }.joinToString("").trim()
}

private fun unitWidth(s: String): Double = s.sumOf { HELVETICA_WIDTHS[it.code - 32] } / 1000.0

private fun num(v: Double): String = v.asDynamic().toFixed(2).unsafeCast<String>()

private fun pdfEscape(s: String): String = s.replace("\\", "\\\\").replace("(", "\\(").replace(")", "\\)")

private class Page {
    val ops = StringBuilder()

    fun text(x: Double, y: Double, raw: String, size: Double = 10.0, font: String = "F1", maxSize: Double = size, minSize: Double = 7.0) {
        var t = tscaAscii(raw)
        if (t.isEmpty()) return
        var sz = min(maxSize, (RIGHT_EDGE - x) / unitWidth(t))
        if (sz < minSize) {
            sz = minSize
            while (t.isNotEmpty() && unitWidth(t) * sz > RIGHT_EDGE - x) t = t.dropLast(1)
        }
        ops.append("BT /$font ${num(sz)} Tf 1 0 0 1 ${num(x)} ${num(y)} Tm (${pdfEscape(t)}) Tj ET\n")
    }

    fun line(x1: Double, y: Double, x2: Double) { ops.append("0.6 w ${num(x1)} ${num(y)} m ${num(x2)} ${num(y)} l S\n") }

    fun box(x: Double, y: Double, s: Double, ticked: Boolean) {
        ops.append("0.8 w ${num(x)} ${num(y)} ${num(s)} ${num(s)} re S\n")
        if (ticked) ops.append("1.2 w ${num(x + 2)} ${num(y + s / 2)} m ${num(x + s * 0.42)} ${num(y + 2)} l ${num(x + s - 2)} ${num(y + s - 2)} l S\n")
    }

    /** Word-wraps [raw] into [width] points; returns the y below the last line. */
    fun paragraph(x: Double, y: Double, raw: String, width: Double, size: Double = 10.0, lead: Double = 13.0): Double {
        var yy = y
        var cur = ""
        for (w in tscaAscii(raw).split(' ')) {
            val next = if (cur.isEmpty()) w else "$cur $w"
            if (unitWidth(next) * size > width && cur.isNotEmpty()) { text(x, yy, cur, size); yy -= lead; cur = w } else cur = next
        }
        if (cur.isNotEmpty()) { text(x, yy, cur, size); yy -= lead }
        return yy
    }
}

private fun formOps(date: String, waybill: String, products: List<String>, c: TscaCertifier): String {
    val p = Page()
    var y = 730.0
    p.text(LEFT, y, "Toxic Substance Control Act (TSCA) Certification", 15.0, "F2"); y -= 34
    p.text(LEFT, y, "Date:", 11.0, "F2"); p.line(108.0, y - 2, 220.0); p.text(112.0, y, date, 11.0); y -= 24
    p.text(LEFT, y, "Waybill or other reference (invoice/lot) number:", 11.0, "F2"); p.line(330.0, y - 2, RIGHT_EDGE); p.text(334.0, y, waybill, 11.0); y -= 30

    p.box(LEFT, y - 1, 10.0, ticked = false); p.text(LEFT + 16, y, "Positive Certification", 11.0, "F2"); y -= 15
    y = p.paragraph(LEFT + 16, y, "I certify that all chemicals substances in this shipment comply with all applicable rules or orders under TSCA and that I am not offering a chemical substance for entry in violation of TSCA or any applicable rule or order thereunder.", RIGHT_EDGE - LEFT - 16)
    y -= 4; p.text(LEFT, y, "OR", 10.0, "F2"); y -= 18
    p.box(LEFT, y - 1, 10.0, ticked = true); p.text(LEFT + 16, y, "Negative Certification", 11.0, "F2"); y -= 15
    y = p.paragraph(LEFT + 16, y, "I certify that all chemicals in this shipment are not subject to TSCA.", RIGHT_EDGE - LEFT - 16)
    y -= 12

    fun field(label: String, value: String, optional: Boolean = false, font: String = "F1") {
        p.text(LEFT, y, label, 10.0, "F2")
        p.line(200.0, y - 2, if (optional) 470.0 else RIGHT_EDGE)
        if (optional) p.text(474.0, y, "(optional)", 8.0)
        p.text(204.0, y, value, 11.0, font)
        y -= 22
    }
    field("Company name:", c.company, optional = true)
    field("Company address:", c.address, optional = true)
    field("Certifier name:", c.name)
    field("Certifier title:", c.title, optional = true)
    field("Certifier phone number:", c.phone)
    field("Certifier email address:", c.email)
    field("Certifier signature:", c.name, font = "F3")
    y -= 6

    p.text(LEFT, y, "Product description", 11.0, "F2"); y -= 20
    for (i in 0 until TSCA_MAX_PRODUCTS) {
        p.text(LEFT, y, "${i + 1}.", 10.0)
        p.line(LEFT + 14, y - 2, RIGHT_EDGE)
        products.getOrNull(i)?.let { p.text(LEFT + 18, y, it, 11.0) }
        y -= 20
    }
    y -= 8
    p.paragraph(LEFT, y, "If the certifier is unsure if their chemical substance is subject to TSCA compliance, contact the Environmental Protection Agency, TSCA Hotline at 1.202.554.1404 between 8:30 a.m. and 5:00 p.m., or TSCA-Hotline@epa.gov. FAX requests for documents are received every day by the EPA, at all times, at (202) 554-5603.", RIGHT_EDGE - LEFT, 8.5, 11.0)
    return p.ops.toString()
}

/** The finished one-page PDF. Every byte is ASCII, so String length == byte offset for the xref. */
internal fun buildTscaPdf(waybill: String, products: List<String>, certifier: TscaCertifier, date: String = tscaToday()): ByteArray {
    val content = formOps(date, waybill, products, certifier)
    val objects = listOf(
        "<< /Type /Catalog /Pages 2 0 R >>",
        "<< /Type /Pages /Kids [3 0 R] /Count 1 >>",
        "<< /Type /Page /Parent 2 0 R /MediaBox [0 0 ${num(PAGE_W)} ${num(PAGE_H)}] " +
            "/Resources << /Font << /F1 4 0 R /F2 5 0 R /F3 6 0 R >> >> /Contents 7 0 R >>",
        "<< /Type /Font /Subtype /Type1 /BaseFont /Helvetica /Encoding /WinAnsiEncoding >>",
        "<< /Type /Font /Subtype /Type1 /BaseFont /Helvetica-Bold /Encoding /WinAnsiEncoding >>",
        "<< /Type /Font /Subtype /Type1 /BaseFont /Helvetica-Oblique /Encoding /WinAnsiEncoding >>",
        "<< /Length ${content.length} >>\nstream\n${content}endstream",
        "<< /Title (TSCA Certification) /Producer (SellerScope) >>",
    )
    val sb = StringBuilder("%PDF-1.4\n")
    val offsets = objects.mapIndexed { i, body ->
        val at = sb.length
        sb.append("${i + 1} 0 obj\n$body\nendobj\n")
        at
    }
    val xref = sb.length
    sb.append("xref\n0 ${objects.size + 1}\n0000000000 65535 f \n")
    offsets.forEach { sb.append(it.toString().padStart(10, '0')).append(" 00000 n \n") }
    sb.append("trailer\n<< /Size ${objects.size + 1} /Root 1 0 R /Info ${objects.size} 0 R >>\nstartxref\n$xref\n%%EOF\n")
    return sb.toString().encodeToByteArray()
}

/**
 * Shows the PDF in [tab] — a window the click handler opened synchronously, so popup blockers allow
 * it — or downloads it as [fileName] when that window was blocked. The blob URL is never revoked:
 * Chrome's PDF viewer re-reads it for "Download" and "Print".
 */
@Suppress("UNUSED_PARAMETER")
internal fun showTscaPdf(bytes: ByteArray, tab: dynamic, fileName: String) {
    js("""
        (function () {
            var url = URL.createObjectURL(new Blob([bytes], { type: 'application/pdf' }));
            if (tab) {
                tab.location.href = url;
            } else {
                var a = document.createElement('a');
                a.href = url; a.download = fileName;
                document.body.appendChild(a); a.click(); a.remove();
            }
        })()
    """)
}
