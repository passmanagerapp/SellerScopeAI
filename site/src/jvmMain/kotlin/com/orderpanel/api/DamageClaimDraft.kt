package com.orderpanel.api

import com.varabyte.kobweb.api.Api
import com.varabyte.kobweb.api.ApiContext
import com.varabyte.kobweb.api.http.HttpMethod
import com.varabyte.kobweb.api.http.setBodyText
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.io.ByteArrayOutputStream
import java.time.ZonedDateTime
import java.time.format.DateTimeFormatter
import java.util.Base64
import java.util.Locale

/**
 * Damaged-shipment claim — creates a real Gmail draft (with the damage and packaging photos
 * attached) addressed to ShipEntegra's tracking desk, so the admin only reviews it in Gmail and
 * presses send. A `mailto:` / compose URL cannot carry attachments, hence IMAP APPEND into the
 * Drafts mailbox of the signed-in seller's own Gmail (connected in the panel, stored encrypted in
 * users/{uid}/private/integrations — UserIntegrations.gmail).
 *
 * Route: POST /api/damage-claim-draft
 * Body:  {"to":"…","subject":"…","body":"…","attachments":[{"name":"damage.jpg","mimeType":"image/jpeg","base64":"…"}]}
 * Reply: {"ok":true}
 * Errors: 400 missing_body|invalid_json|missing_fields|invalid_attachment, 409 integration_missing (no Gmail),
 *         413 too_large, 502 draft_failed
 *
 * The mail text is composed by the admin page (libres strings); this only assembles the MIME.
 */

private const val MAX_TOTAL_BYTES = 8 * 1024 * 1024

private val RFC2822_DATE: DateTimeFormatter = DateTimeFormatter.ofPattern("EEE, d MMM yyyy HH:mm:ss Z", Locale.ENGLISH)

private fun b64Lines(bytes: ByteArray): String =
    Base64.getMimeEncoder(76, "\r\n".toByteArray()).encodeToString(bytes)

private fun encodedWord(s: String): String =
    if (s.all { it.code in 32..126 }) s
    else "=?UTF-8?B?" + Base64.getEncoder().encodeToString(s.toByteArray(Charsets.UTF_8)) + "?="

/** Strips CR/LF and quotes so a value can never inject a header or break out of a quoted name. */
private fun headerSafe(s: String) = s.replace(Regex("[\\r\\n\"]"), " ").trim()

private class DraftAttachment(val name: String, val mimeType: String, val bytes: ByteArray)

private fun buildDraftMime(from: String, to: String, subject: String, body: String, attachments: List<DraftAttachment>): ByteArray {
    val boundary = "=_SellerScope_" + System.nanoTime().toString(36)
    val out = ByteArrayOutputStream()
    fun line(s: String) = out.write((s + "\r\n").toByteArray(Charsets.UTF_8))
    line("From: ${headerSafe(from)}")
    line("To: ${headerSafe(to)}")
    line("Subject: ${encodedWord(headerSafe(subject))}")
    line("Date: ${ZonedDateTime.now().format(RFC2822_DATE)}")
    line("MIME-Version: 1.0")
    line("Content-Type: multipart/mixed; boundary=\"$boundary\"")
    line("")
    line("--$boundary")
    line("Content-Type: text/plain; charset=UTF-8")
    line("Content-Transfer-Encoding: base64")
    line("")
    line(b64Lines(body.replace("\r\n", "\n").replace("\n", "\r\n").toByteArray(Charsets.UTF_8)))
    for (a in attachments) {
        line("--$boundary")
        line("Content-Type: ${a.mimeType}; name=\"${headerSafe(a.name)}\"")
        line("Content-Transfer-Encoding: base64")
        line("Content-Disposition: attachment; filename=\"${headerSafe(a.name)}\"")
        line("")
        line(b64Lines(a.bytes))
    }
    line("--$boundary--")
    return out.toByteArray()
}

@Api
suspend fun damageClaimDraft(ctx: ApiContext) {
    if (ctx.req.method != HttpMethod.POST) {
        ctx.res.status = 405
        return
    }
    val uid = ctx.requireUser().uid
    val raw = ctx.req.body?.decodeToString()?.takeIf { it.isNotBlank() } ?: run {
        ctx.res.status = 400; ctx.res.setBodyText("""{"error":"missing_body"}"""); return
    }
    val parsed = try { MiniJson.parse(raw).jObj() } catch (e: Exception) {
        ctx.res.status = 400; ctx.res.setBodyText("""{"error":"invalid_json"}"""); return
    }
    val to = parsed["to"].jStr()?.takeIf { it.isNotBlank() }
    val subject = parsed["subject"].jStr()?.takeIf { it.isNotBlank() }
    val body = parsed["body"].jStr()?.takeIf { it.isNotBlank() }
    if (to == null || subject == null || body == null) {
        ctx.res.status = 400; ctx.res.setBodyText("""{"error":"missing_fields"}"""); return
    }
    val attachments = try {
        (parsed["attachments"] as? List<*>).orEmpty().map { item ->
            val m = item.jObj()
            val mime = m["mimeType"].jStr()?.takeIf { it.startsWith("image/") } ?: error("mime")
            DraftAttachment(
                name = m["name"].jStr()?.takeIf { it.isNotBlank() } ?: "photo.jpg",
                mimeType = mime,
                bytes = Base64.getDecoder().decode(m["base64"].jStr() ?: error("data")),
            )
        }
    } catch (e: Exception) {
        ctx.res.status = 400; ctx.res.setBodyText("""{"error":"invalid_attachment"}"""); return
    }
    if (attachments.sumOf { it.bytes.size } > MAX_TOTAL_BYTES) {
        ctx.res.status = 413; ctx.res.setBodyText("""{"error":"too_large"}"""); return
    }

    val gmail = UserIntegrations.gmail(uid)
        ?: return ctx.respondJson(409, """{"error":"integration_missing","integration":"gmail"}""")
    try {
        val user = gmail.user
        val pass = gmail.appPassword
        val mime = buildDraftMime(user, to, subject, body, attachments)
        withContext(Dispatchers.IO) {
            ImapClient("imap.gmail.com", 993, user, pass).use { imap ->
                imap.login()
                val drafts = imap.specialUseMailbox("\\Drafts") ?: "[Gmail]/Drafts"
                imap.appendDraft(drafts, mime)
            }
        }
        ctx.res.status = 200
        ctx.res.setBodyText("""{"ok":true}""")
    } catch (e: Exception) {
        ctx.res.status = 502
        ctx.res.setBodyText("""{"error":"draft_failed","detail":${jsonStr(e.message ?: e.toString())}}""")
    }
}
