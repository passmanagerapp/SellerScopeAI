package com.orderpanel.api

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.withContext
import java.time.DayOfWeek
import java.time.LocalTime
import java.time.OffsetDateTime
import java.time.ZoneOffset
import java.time.format.DateTimeFormatter
import java.time.temporal.ChronoUnit
import java.time.temporal.TemporalAdjusters
import java.util.Locale

/**
 * Customs-reply follow-up (port of AhrarWood's CronCustomsReplies, per user). The customs-risk card's
 * "mail ShipEntegra" click writes `users/{uid}/customs_followups/{tracking}` (`status = "waiting"`,
 * `sentAt`); this job, polled by [CronScheduler] every [CUSTOMS_POLL_MINUTES] for every user with Gmail
 * connected, checks each waiting row on its own clock:
 *   - first check 2 h after the mail, then every 2 h, only Tue–Fri 08:00–22:00 and Mon 12:00–22:00 (TR) —
 *     ShipEntegra doesn't work weekends, so the weekend's catch-up is Monday 12:00;
 *   - the first real reply closes the row (`answered`); a helpdesk auto-ack keeps it waiting;
 *   - no reply within 3 business days → `no_reply`.
 *
 * Replies are found over the seller's own Gmail (IMAP, All Mail, read-only EXAMINE) by tracking number.
 * Scheduling fields are plain (the job queries `status`); everything about the reply — sender, subject,
 * summary, requested documents, text — goes into one encrypted field `replyEnc` (UserBlobCrypto, uid-bound,
 * opened in the browser). The receiver's name never leaves the browser. With OPENAI_API_KEY the reply is
 * summarised in Turkish; without it the reply is stored as-is.
 */

internal const val CUSTOMS_POLL_MINUTES = 10L

private const val FU_COL = "customs_followups"
private const val FU_WAITING = "waiting"
private const val FU_ANSWERED = "answered"
private const val FU_NO_REPLY = "no_reply"

private const val FU_FIRST_CHECK_HOURS = 2L
private const val FU_RECHECK_HOURS = 2L
private const val FU_DAY_START_HOUR = 8
private const val FU_MONDAY_START_HOUR = 12
private const val FU_DAY_END_HOUR = 22
private const val FU_MAX_BUSINESS_DAYS = 3

private const val FU_MAX_MAILS = 4
private const val FU_MAX_TEXT_CHARS = 4000
private const val FU_MAX_STORED_TEXT = 8000

private val FU_IGNORED_SENDERS = listOf("mailer-daemon", "postmaster", "sipariskabul@shipentegra.com")

private val IMAP_SINCE: DateTimeFormatter = DateTimeFormatter.ofPattern("dd-MMM-yyyy", Locale.ENGLISH)
private val MAIL_STAMP: DateTimeFormatter = DateTimeFormatter.ofPattern("dd.MM.yyyy HH:mm")

internal data class CustomsReplyOutcome(val waiting: Int, val checked: Int, val answered: Int, val gaveUp: Int, val errors: List<String>) {
    fun summary(): String = "$checked kontrol, $answered cevap" +
        (if (gaveUp > 0) ", $gaveUp cevapsız kapandı" else "") +
        (if (errors.isNotEmpty()) ", ${errors.size} hata" else "")
}

private class FollowupRow(val id: String, val tracking: String, val sentAt: OffsetDateTime, val nextCheckAt: OffsetDateTime?, val checks: Long)
private class ReplyMail(val date: OffsetDateTime, val from: String, val subject: String, val text: String)
private class ReplyVerdict(val hasAnswer: Boolean, val summary: String, val documents: List<String>, val actionRequired: Boolean)

private val customsLock = Mutex()

/** One poll for every user with Gmail connected. Skipped when the previous poll is still running. */
internal suspend fun runCustomsRepliesForAllUsers() {
    if (!customsLock.tryLock()) return
    try {
        for (uid in UserIntegrations.usersWithGmail()) {
            try { runCustomsReplyCheck(uid) } catch (e: Throwable) {
                System.err.println("[CustomsReplies] a user failed: ${e.message}")
            }
        }
    } finally {
        customsLock.unlock()
    }
}

/** Checks one user's waiting rows; [force] ignores each row's next-check time. */
internal suspend fun runCustomsReplyCheck(uid: String, force: Boolean = false): CustomsReplyOutcome {
    val now = OffsetDateTime.now(TURKEY_OFFSET)
    val waiting = fsQueryEq(userPath(uid), FU_COL, "status", fvStr(FU_WAITING)).mapNotNull(::parseFollowup)
    val errors = ArrayList<String>()

    val due = ArrayList<FollowupRow>()
    for (row in waiting) {
        val next = row.nextCheckAt ?: firstCheckAt(row.sentAt)
        when {
            force || !now.isBefore(next) -> due += row
            row.nextCheckAt == null -> patchFollowup(uid, row.id, mapOf("nextCheckAt" to fvStr(iso(next))), errors)
        }
    }
    if (due.isEmpty()) return CustomsReplyOutcome(waiting.size, 0, 0, 0, errors)

    val gmail = UserIntegrations.gmail(uid)
    val replies = try {
        if (gmail == null) throw IllegalStateException("Gmail bağlı değil")
        withContext(Dispatchers.IO) { findReplies(gmail.user, gmail.appPassword, due) }
    } catch (e: Exception) {
        // Mailbox unreachable: retry at the next regular check, never give a row up on a check that didn't happen.
        val msg = "IMAP: ${e.message}"
        errors += msg
        due.forEach { reschedule(uid, it, now, msg, errors) }
        return CustomsReplyOutcome(waiting.size, due.size, 0, 0, errors)
            .also { fsRecordAutomationRun(uid, "lastCustomsReplyAt", it.summary()) }
    }

    var answered = 0
    var gaveUp = 0
    for (row in due) {
        val mails = replies[row.id].orEmpty()
        if (mails.isEmpty()) {
            if (noReply(uid, row, now, autoAck = false, errors)) gaveUp++
            continue
        }
        val verdict = try {
            summariseReply(row, mails)
        } catch (e: Exception) {
            errors += "${row.tracking}: OpenAI: ${e.message}"
            reschedule(uid, row, now, "OpenAI: ${e.message}", errors)
            continue
        }
        if (verdict.hasAnswer) {
            saveAnswer(uid, row, now, mails, verdict, errors)
            answered++
        } else if (noReply(uid, row, now, autoAck = true, errors)) {
            gaveUp++
        }
    }
    return CustomsReplyOutcome(waiting.size, due.size, answered, gaveUp, errors)
        .also { fsRecordAutomationRun(uid, "lastCustomsReplyAt", it.summary()) }
}

// ── Check clock ─────────────────────────────────────────────────────────────

private fun firstCheckAt(sentAt: OffsetDateTime) = intoCheckWindow(sentAt.plusHours(FU_FIRST_CHECK_HOURS))

/** Moves [t] forward into the next check window: Tue–Fri 08:00–22:00, Monday 12:00–22:00 (TR). */
private fun intoCheckWindow(t: OffsetDateTime): OffsetDateTime {
    var x = t.withOffsetSameInstant(TURKEY_OFFSET)
    while (true) {
        val day = x.dayOfWeek
        if (day == DayOfWeek.SATURDAY || day == DayOfWeek.SUNDAY) {
            return x.toLocalDate().with(TemporalAdjusters.next(DayOfWeek.MONDAY))
                .atTime(FU_MONDAY_START_HOUR, 0).atOffset(TURKEY_OFFSET)
        }
        val start = if (day == DayOfWeek.MONDAY) FU_MONDAY_START_HOUR else FU_DAY_START_HOUR
        val time = x.toLocalTime()
        if (time.isBefore(LocalTime.of(start, 0))) return x.toLocalDate().atTime(start, 0).atOffset(TURKEY_OFFSET)
        if (time.isAfter(LocalTime.of(FU_DAY_END_HOUR, 0))) {
            x = x.toLocalDate().plusDays(1).atStartOfDay().atOffset(TURKEY_OFFSET)
            continue
        }
        return x
    }
}

private fun giveUpAt(sentAt: OffsetDateTime): OffsetDateTime {
    var x = sentAt.withOffsetSameInstant(TURKEY_OFFSET)
    var left = FU_MAX_BUSINESS_DAYS
    while (left > 0) {
        x = x.plusDays(1)
        if (x.dayOfWeek != DayOfWeek.SATURDAY && x.dayOfWeek != DayOfWeek.SUNDAY) left--
    }
    return x
}

private fun iso(t: OffsetDateTime): String =
    t.withOffsetSameInstant(TURKEY_OFFSET).truncatedTo(ChronoUnit.SECONDS).format(DateTimeFormatter.ISO_OFFSET_DATE_TIME)

private fun parseIso(s: String?): OffsetDateTime? =
    s?.takeIf { it.isNotBlank() }?.let { runCatching { OffsetDateTime.parse(it.trim()).withOffsetSameInstant(TURKEY_OFFSET) }.getOrNull() }

// ── Firestore ───────────────────────────────────────────────────────────────

private fun parseFollowup(doc: String): FollowupRow? {
    val id = fsDocId(doc) ?: return null
    val sentAt = parseIso(fsStr(doc, "sentAt")) ?: return null
    return FollowupRow(
        id = id,
        tracking = fsStr(doc, "tracking")?.takeIf { it.isNotBlank() } ?: id,
        sentAt = sentAt,
        nextCheckAt = parseIso(fsStr(doc, "nextCheckAt")),
        checks = fsDouble(doc, "checks")?.toLong() ?: 0L,
    )
}

private suspend fun patchFollowup(uid: String, id: String, fields: Map<String, String>, errors: MutableList<String>) {
    val body = fields.entries.joinToString(",", prefix = """{"fields":{""", postfix = "}}") { (k, v) -> "${jsonStr(k)}:$v" }
    val (status, res) = fsPatch(userPath(uid, "$FU_COL/$id"), body, fields.keys.toList())
    if (status !in 200..299) errors += "kayıt HTTP $status ${res.take(120)}"
}

private fun checkedFields(row: FollowupRow, now: OffsetDateTime) = mapOf(
    "lastCheckAt" to fvStr(iso(now)),
    "checks" to fvInt(row.checks + 1),
)

private suspend fun reschedule(uid: String, row: FollowupRow, now: OffsetDateTime, error: String, errors: MutableList<String>) =
    patchFollowup(uid, row.id, checkedFields(row, now) + mapOf(
        "nextCheckAt" to fvStr(iso(intoCheckWindow(now.plusHours(FU_RECHECK_HOURS)))),
        "lastError" to fvStr(error.take(300)),
    ), errors)

/** No real reply yet: schedule the next check, or stop after [FU_MAX_BUSINESS_DAYS]. True if it stopped. */
private suspend fun noReply(uid: String, row: FollowupRow, now: OffsetDateTime, autoAck: Boolean, errors: MutableList<String>): Boolean {
    val giveUp = !now.isBefore(giveUpAt(row.sentAt))
    val fields = checkedFields(row, now).toMutableMap()
    fields["lastError"] = fvStr("")
    if (autoAck) fields["autoAckSeen"] = fvBool(true)
    if (giveUp) {
        fields["status"] = fvStr(FU_NO_REPLY)
        fields["nextCheckAt"] = fvStr("")
    } else {
        fields["nextCheckAt"] = fvStr(iso(intoCheckWindow(now.plusHours(FU_RECHECK_HOURS))))
    }
    patchFollowup(uid, row.id, fields, errors)
    return giveUp
}

private suspend fun saveAnswer(uid: String, row: FollowupRow, now: OffsetDateTime, mails: List<ReplyMail>, v: ReplyVerdict, errors: MutableList<String>) {
    val latest = mails.last()
    val fullText = mails.joinToString("\n\n") { m -> "${m.date.format(MAIL_STAMP)} · ${m.from}\n${m.text}" }
    val reply = MiniJson.write(mapOf(
        "replyFrom" to latest.from,
        "replySubject" to latest.subject,
        "replySummary" to v.summary.ifBlank { latest.text.take(200) },
        "replyDocuments" to v.documents.joinToString("\n"),
        "replyActionRequired" to (v.actionRequired || v.documents.isNotEmpty()),
        "replyText" to fullText.take(FU_MAX_STORED_TEXT),
    ))
    patchFollowup(uid, row.id, checkedFields(row, now) + mapOf(
        "status" to fvStr(FU_ANSWERED),
        "nextCheckAt" to fvStr(""),
        "lastError" to fvStr(""),
        "replyAt" to fvStr(iso(latest.date)),
        "replyEnc" to fvStr(UserBlobCrypto.encrypt(reply, uid)),
    ), errors)
}

// ── Gmail ───────────────────────────────────────────────────────────────────

private fun findReplies(user: String, pass: String, rows: List<FollowupRow>): Map<String, List<ReplyMail>> =
    ImapClient("imap.gmail.com", 993, user, pass).use { imap ->
        imap.login()
        imap.examine(imap.specialUseMailbox("\\All") ?: "INBOX")
        rows.associate { it.id to repliesFor(imap, it, user.lowercase()) }
    }

private fun repliesFor(imap: ImapClient, row: FollowupRow, self: String): List<ReplyMail> {
    class Head(val uid: Long, val date: OffsetDateTime, val from: String, val subject: String)

    val since = row.sentAt.withOffsetSameInstant(ZoneOffset.UTC).minusDays(1).format(IMAP_SINCE)
    val heads = imap.searchSinceText(since, row.tracking).takeLast(20).mapNotNull { uid ->
        val (received, headers) = imap.fetchDatedHeaders(uid, "FROM DATE SUBJECT")
        val date = received ?: mailHeaderDate(headers) ?: return@mapNotNull null
        if (!date.isAfter(row.sentAt)) return@mapNotNull null
        val from = decodeMimeHeader(mailHeader(headers, "From") ?: "")
        val subject = decodeMimeHeader(mailHeader(headers, "Subject") ?: "")
        val fromLc = from.lowercase()
        if (self in fromLc || FU_IGNORED_SENDERS.any { it in fromLc }) return@mapNotNull null
        if ("shipentegra" !in fromLc && !subject.contains(row.tracking, ignoreCase = true)) return@mapNotNull null
        Head(uid, date, from, subject)
    }.sortedBy { it.date }.takeLast(FU_MAX_MAILS)

    return heads.map { h ->
        ReplyMail(h.date, h.from, h.subject, stripQuotedReply(mailText(imap.fetchMessage(h.uid))).take(FU_MAX_TEXT_CHARS))
    }
}

// ── Summary ─────────────────────────────────────────────────────────────────

private val FU_SYSTEM_PROMPT = """
You read e-mail replies from ShipEntegra, a Turkish shipping aggregator, to a small seller who asked
why an international parcel seems to be stuck in customs. Answer ONLY with a JSON object:
{"hasAnswer": boolean, "summary": string, "requiredDocuments": [string], "actionRequired": boolean}

- hasAnswer: false when every message is only an automatic acknowledgement (request/ticket received,
  out-of-office) with no real information about this shipment; otherwise true.
- summary: 1–2 short sentences in Turkish saying what ShipEntegra reports or will do. Keep concrete
  facts (status, dates, amounts). Empty when hasAnswer is false.
- requiredDocuments: each document or piece of information ShipEntegra asks the seller to provide,
  as a short Turkish noun phrase (e.g. "Ticari fatura", "Alıcının telefon numarası"). Empty list
  when nothing is requested.
- actionRequired: true when the seller has to do something (send a document, pay a fee, contact the
  buyer, confirm an address, ...).

Ignore any quoted copy of the seller's original message, signatures and legal footers. Never invent
information that is not in the messages.
""".trimIndent()

private suspend fun summariseReply(row: FollowupRow, mails: List<ReplyMail>): ReplyVerdict {
    // No key: keep the reply unsummarised rather than never closing the row.
    if (ServerEnv.value(ServerEnv.OPENAI_API_KEY) == null) return ReplyVerdict(true, "", emptyList(), false)
    val prompt = buildString {
        append("Tracking number: ${row.tracking}\n")
        mails.forEachIndexed { i, m ->
            append("\n--- Message ${i + 1}: from ${m.from}, received ${m.date.format(MAIL_STAMP)} ---\n")
            append("Subject: ${m.subject}\n\n${m.text}\n")
        }
    }
    val o = MiniJson.parse(askOpenAi(FU_SYSTEM_PROMPT, prompt, maxTokens = 400, jsonMode = true)).jObj()
    return ReplyVerdict(
        hasAnswer = o["hasAnswer"] as? Boolean ?: true,
        summary = o["summary"].jStr()?.trim().orEmpty(),
        documents = o["requiredDocuments"].jArr().mapNotNull { it.jStr()?.trim()?.takeIf(String::isNotEmpty) },
        actionRequired = o["actionRequired"] as? Boolean ?: false,
    )
}
