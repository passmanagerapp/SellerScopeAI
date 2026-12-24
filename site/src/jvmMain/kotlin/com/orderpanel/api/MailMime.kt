package com.orderpanel.api

import java.io.ByteArrayOutputStream
import java.nio.charset.Charset
import java.time.OffsetDateTime
import java.time.format.DateTimeFormatter
import java.util.Base64

/**
 * Just enough MIME to turn a raw RFC 822 message (as [ImapClient.fetchMessage] returns it) into
 * readable text: header unfolding, RFC 2047 encoded-words, multipart walking, base64 /
 * quoted-printable bodies and a crude HTML-to-text fallback. JDK-only, like [ImapClient].
 *
 * Limitation: ImapClient hands the message over already decoded as UTF-8, so an 8bit part in a
 * non-UTF-8 charset can't be recovered. base64 and quoted-printable parts — what mail clients
 * actually send for non-ASCII text — are decoded with their declared charset.
 */

/** Splits a raw message (or one MIME part) into its header block and body on the first blank line. */
internal fun splitMessage(raw: String): Pair<String, String> {
    if (raw.startsWith("\r\n")) return "" to raw.substring(2)   // a part with no headers
    if (raw.startsWith("\n")) return "" to raw.substring(1)
    val crlf = raw.indexOf("\r\n\r\n")
    val lf = raw.indexOf("\n\n")
    return when {
        crlf >= 0 && (lf < 0 || crlf <= lf) -> raw.substring(0, crlf) to raw.substring(crlf + 4)
        lf >= 0 -> raw.substring(0, lf) to raw.substring(lf + 2)
        else -> raw to ""
    }
}

/** The unfolded value of header [name] (case-insensitive), or null. Not RFC 2047-decoded. */
internal fun mailHeader(headers: String, name: String): String? {
    val unfolded = headers.replace(Regex("\r?\n[ \t]+"), " ")
    return Regex("(?im)^${Regex.escape(name)}:[ \t]*(.*)$").find(unfolded)?.groupValues?.get(1)?.trim()
}

/** The Date header as a timestamp, or null (a trailing "(TRT)"-style comment is ignored). */
internal fun mailHeaderDate(headers: String): OffsetDateTime? =
    mailHeader(headers, "Date")?.replace(Regex("""\s*\([^)]*\)\s*$"""), "")?.let {
        runCatching { OffsetDateTime.parse(it.trim(), DateTimeFormatter.RFC_1123_DATE_TIME) }.getOrNull()
    }

private val ENCODED_WORD = Regex("""=\?([^?]+)\?([BbQq])\?([^?]*)\?=""")

/** Decodes RFC 2047 encoded-words ("=?UTF-8?B?…?=") in a header value. */
internal fun decodeMimeHeader(s: String): String =
    // Whitespace between two adjacent encoded-words is not part of the text.
    ENCODED_WORD.replace(s.replace(Regex("""\?=\s+=\?"""), "?==?")) { m ->
        val cs = charsetOr(m.groupValues[1])
        runCatching {
            if (m.groupValues[2].equals("B", ignoreCase = true)) String(Base64.getMimeDecoder().decode(m.groupValues[3]), cs)
            else String(qpBytes(m.groupValues[3].replace('_', ' ')), cs)
        }.getOrDefault(m.value)
    }

/** Readable text of a raw message: its first text/plain part, else its first text/html part as text. */
internal fun mailText(raw: String): String {
    val plain = ArrayList<String>()
    val html = ArrayList<String>()
    collectText(raw, plain, html, depth = 0)
    return plain.firstOrNull { it.isNotBlank() }?.replace("\r\n", "\n")?.trim()
        ?: html.firstOrNull { it.isNotBlank() }?.let(::htmlToText)
        ?: ""
}

private fun collectText(entity: String, plain: MutableList<String>, html: MutableList<String>, depth: Int) {
    if (depth > 6) return
    val (headers, body) = splitMessage(entity)
    val contentType = mailHeader(headers, "Content-Type") ?: "text/plain"
    val type = contentType.substringBefore(';').trim().lowercase()
    val params = contentTypeParams(contentType)
    if ((mailHeader(headers, "Content-Disposition") ?: "").lowercase().startsWith("attachment")) return
    val encoding = mailHeader(headers, "Content-Transfer-Encoding")
    when {
        type.startsWith("multipart/") -> {
            val boundary = params["boundary"] ?: return
            splitMultipart(body, boundary).forEach { collectText(it, plain, html, depth + 1) }
        }
        type == "text/plain" -> plain += decodeBody(body, encoding, params["charset"])
        type == "text/html"  -> html += decodeBody(body, encoding, params["charset"])
        // message/rfc822 (a forwarded mail), images, … carry nothing we want
    }
}

private fun contentTypeParams(contentType: String): Map<String, String> =
    Regex(""";\s*([A-Za-z0-9_*.-]+)\s*=\s*("(?:[^"\\]|\\.)*"|[^;\s]+)""").findAll(contentType).associate { m ->
        m.groupValues[1].lowercase() to m.groupValues[2].removeSurrounding("\"")
    }

/** The parts between "--boundary" delimiter lines, up to the closing "--boundary--". */
private fun splitMultipart(body: String, boundary: String): List<String> {
    val delim = "--$boundary"
    val parts = ArrayList<String>()
    var idx = if (body.startsWith(delim)) 0 else body.indexOf("\n$delim").let { if (it < 0) return parts else it + 1 }
    while (!body.startsWith("$delim--", idx)) {
        val lineEnd = body.indexOf('\n', idx)
        if (lineEnd < 0) break
        val next = body.indexOf("\n$delim", lineEnd)
        parts += body.substring(lineEnd + 1, if (next < 0) body.length else next).removeSuffix("\r")
        if (next < 0) break
        idx = next + 1
    }
    return parts
}

private fun decodeBody(body: String, transferEncoding: String?, charset: String?): String {
    val cs = charsetOr(charset)
    return when (transferEncoding?.trim()?.lowercase()) {
        "base64" -> runCatching { String(Base64.getMimeDecoder().decode(body.trim()), cs) }.getOrDefault(body)
        "quoted-printable" -> String(qpBytes(body), cs)
        else -> body
    }
}

private fun charsetOr(name: String?): Charset =
    name?.substringBefore('*')?.trim()?.removeSurrounding("\"")?.takeIf { it.isNotEmpty() }
        ?.let { runCatching { Charset.forName(it) }.getOrNull() }
        ?: Charsets.UTF_8

/** Quoted-printable → raw bytes (soft line breaks dropped, "=XX" escapes decoded). */
private fun qpBytes(s: String): ByteArray {
    val out = ByteArrayOutputStream()
    var i = 0
    while (i < s.length) {
        val c = s[i]
        if (c == '=') {
            if (i + 1 < s.length && (s[i + 1] == '\r' || s[i + 1] == '\n')) {   // soft line break
                i += if (s[i + 1] == '\r' && i + 2 < s.length && s[i + 2] == '\n') 3 else 2
                continue
            }
            val v = if (i + 2 < s.length) s.substring(i + 1, i + 3).toIntOrNull(16) else null
            if (v != null) { out.write(v); i += 3; continue }
        }
        if (c.code < 128) out.write(c.code) else out.write(c.toString().toByteArray(Charsets.UTF_8))
        i++
    }
    return out.toByteArray()
}

/** Crude HTML → text: drops the quoted original, styles and tags; keeps line structure. */
internal fun htmlToText(html: String): String {
    var s = html
    // The quoted original a reply carries (Gmail / Outlook markers) — everything after it goes.
    listOf("<div class=\"gmail_quote", "<blockquote", "<div id=\"appendonsend", "<div id=\"divRplyFwdMsg").forEach { marker ->
        val i = s.indexOf(marker, ignoreCase = true)
        if (i >= 0) s = s.substring(0, i)
    }
    s = s.replace(Regex("(?is)<(style|script|head)\\b[^>]*>.*?</\\1>"), "")
        .replace(Regex("(?i)<br\\s*/?>"), "\n")
        .replace(Regex("(?i)</(p|div|tr|li|h[1-6])>"), "\n")
        .replace(Regex("<[^>]+>"), "")
    s = decodeHtmlEntities(s)
    return s.lines().joinToString("\n") { it.trim() }.replace(Regex("\n{3,}"), "\n\n").trim()
}

private val NAMED_ENTITIES = mapOf(
    "nbsp" to " ", "amp" to "&", "lt" to "<", "gt" to ">", "quot" to "\"", "apos" to "'",
    "ccedil" to "ç", "Ccedil" to "Ç", "ouml" to "ö", "Ouml" to "Ö", "uuml" to "ü", "Uuml" to "Ü",
    "gbreve" to "ğ", "Gbreve" to "Ğ", "scedil" to "ş", "Scedil" to "Ş", "inodot" to "ı", "imath" to "ı", "Idot" to "İ",
)

private fun decodeHtmlEntities(s: String): String =
    Regex("&(#x[0-9a-fA-F]+|#[0-9]+|[A-Za-z]+);").replace(s) { m ->
        val e = m.groupValues[1]
        when {
            e.startsWith("#x") || e.startsWith("#X") -> e.substring(2).toIntOrNull(16)?.let { String(Character.toChars(it)) }
            e.startsWith("#") -> e.substring(1).toIntOrNull()?.let { String(Character.toChars(it)) }
            else -> NAMED_ENTITIES[e]
        } ?: m.value
    }

/**
 * Cuts the quoted original out of a plain-text reply ("On … wrote:", "… tarihinde … şunu yazdı:",
 * Outlook's "-----Original Message-----" / "From:…Sent:" block, "> " lines). Returns the whole
 * text if the cut would leave nothing — a reply written below the quote is better kept whole.
 */
internal fun stripQuotedReply(text: String): String {
    val t = text.replace("\r\n", "\n")
    val markers = listOf(
        Regex("""(?m)^[^\n]{0,300}(wrote|yazdı):[ \t]*$"""),
        Regex("""(?m)^[^\n]{1,300}\n[ \t]*(wrote|yazdı):[ \t]*$"""),   // Gmail wraps the "On …" line
        Regex("""(?im)^-{2,}\s*(original message|orijinal ileti|özgün ileti)\s*-{2,}"""),
        Regex("""(?m)^_{10,}[ \t]*$"""),
        Regex("""(?im)^(from|kimden|gönderen):[^\n]*\n([^\n]*\n){0,3}(sent|date|tarih|gönderildi|gönderme tarihi):"""),
        Regex("""(?m)^>"""),
    )
    val cut = markers.mapNotNull { it.find(t)?.range?.first }.minOrNull() ?: return t.trim()
    return t.substring(0, cut).trim().ifBlank { t.trim() }
}
