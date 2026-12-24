package com.orderpanel.api

import java.io.BufferedInputStream
import java.io.InputStream
import java.io.OutputStream
import java.nio.charset.StandardCharsets
import java.time.OffsetDateTime
import java.time.format.DateTimeFormatter
import java.util.Locale
import javax.net.ssl.SSLSocket
import javax.net.ssl.SSLSocketFactory

/**
 * Minimal IMAP-over-TLS client — just enough to log in with a Gmail App Password,
 * search a mailbox and fetch raw messages. JDK-only (no mail library), same spirit
 * as the other headless helpers in this package.
 */
internal class ImapClient(
    host: String,
    port: Int,
    private val user: String,
    private val password: String,
    timeoutMs: Int = 30_000,
) : AutoCloseable {

    private val socket: SSLSocket =
        (SSLSocketFactory.getDefault().createSocket(host, port) as SSLSocket).apply {
            soTimeout = timeoutMs
            startHandshake()
        }
    private val input: InputStream = BufferedInputStream(socket.inputStream, 64 * 1024)
    private val output: OutputStream = socket.outputStream
    private var tagCounter = 0
    private val litLen = Regex("""\{(\d+)\}\s*$""")

    init { readLine() /* server greeting: "* OK ..." */ }

    // ── low level ────────────────────────────────────────────────────────────

    /** Reads one CRLF-terminated line, bytes mapped 1:1 to chars (Latin-1). */
    private fun readLine(): String {
        val sb = StringBuilder()
        while (true) {
            val b = input.read()
            if (b == -1) break
            if (b == 13) continue          // \r
            if (b == 10) break             // \n
            sb.append(b.toChar())
        }
        return sb.toString()
    }

    private fun readBytes(n: Int): ByteArray {
        val out = ByteArray(n)
        var off = 0
        while (off < n) {
            val r = input.read(out, off, n - off)
            if (r == -1) break
            off += r
        }
        return out
    }

    private fun send(line: String) {
        output.write((line + "\r\n").toByteArray(StandardCharsets.UTF_8))
        output.flush()
    }

    /**
     * Sends a tagged command and collects every response line until the tagged
     * completion. IMAP literals (`{123}` at end of a line) are read as exact byte
     * counts and stored as a synthetic line prefixed with [LITERAL_PREFIX].
     */
    private fun command(cmd: String): Pair<Boolean, List<String>> {
        val tag = "A" + (++tagCounter)
        send("$tag $cmd")
        val lines = ArrayList<String>()
        while (true) {
            val line = readLine()
            if (line.startsWith("$tag ")) {
                return (line.startsWith("$tag OK")) to lines
            }
            val m = litLen.find(line)
            if (m != null) {
                lines.add(line)
                val data = readBytes(m.groupValues[1].toInt())
                lines.add(LITERAL_PREFIX + String(data, StandardCharsets.UTF_8))
            } else {
                lines.add(line)
            }
        }
    }

    private fun quote(s: String) = "\"" + s.replace("\\", "\\\\").replace("\"", "\\\"") + "\""

    // ── high level ───────────────────────────────────────────────────────────

    fun login() {
        val (ok, lines) = command("LOGIN ${quote(user)} ${quote(password)}")
        require(ok) { "IMAP LOGIN failed: ${lines.lastOrNull()}" }
    }

    fun selectInbox() {
        val (ok, lines) = command("SELECT INBOX")
        require(ok) { "IMAP SELECT INBOX failed: ${lines.lastOrNull()}" }
    }

    /** Opens [mailbox] read-only (EXAMINE), so nothing is marked as read. */
    fun examine(mailbox: String) {
        val (ok, lines) = command("EXAMINE ${quote(mailbox)}")
        require(ok) { "IMAP EXAMINE $mailbox failed: ${lines.lastOrNull()}" }
    }

    /**
     * Name of the mailbox carrying the RFC 6154 special-use [flag] (e.g. `\All` for Gmail's
     * "All Mail"), or null. Gmail localises these names ("[Gmail]/Tüm Postalar", sent back in
     * modified UTF-7), so look them up by flag instead of hard-coding one.
     */
    fun specialUseMailbox(flag: String): String? {
        val (ok, lines) = command("LIST \"\" \"*\"")
        if (!ok) return null
        val re = Regex("""^\* LIST \(([^)]*)\) (?:"(?:[^"\\]|\\.)*"|NIL) (.+)$""")
        for (line in lines) {
            val m = re.find(line) ?: continue
            if (m.groupValues[1].split(' ').none { it.equals(flag, ignoreCase = true) }) continue
            val name = m.groupValues[2].trim()
            return if (name.startsWith("\"")) name.removeSurrounding("\"").replace("\\\"", "\"").replace("\\\\", "\\") else name
        }
        return null
    }

    /**
     * Appends [message] (a full RFC822 message) to [mailbox] flagged `\Draft`. APPEND needs a
     * `+` continuation before the literal, which [command] does not handle, so it is driven here.
     */
    fun appendDraft(mailbox: String, message: ByteArray) {
        val tag = "A" + (++tagCounter)
        send("$tag APPEND ${quote(mailbox)} (\\Draft) {${message.size}}")
        val cont = readLine()
        require(cont.startsWith("+")) { "IMAP APPEND refused: $cont" }
        output.write(message)
        output.write("\r\n".toByteArray(StandardCharsets.UTF_8))
        output.flush()
        while (true) {
            val line = readLine()
            if (line.startsWith("$tag ")) {
                require(line.startsWith("$tag OK")) { "IMAP APPEND failed: $line" }
                return
            }
        }
    }

    /** UIDs of messages with internal date on/after [sinceDdMonYyyy] whose headers or body contain [text]. */
    fun searchSinceText(sinceDdMonYyyy: String, text: String): List<Long> =
        uidSearch("UID SEARCH SINCE $sinceDdMonYyyy TEXT ${quote(text)}")

    /** UIDs of messages from [from] with internal date on/after [sinceDdMonYyyy] (e.g. "28-Aug-2026"). */
    fun searchFromSince(from: String, sinceDdMonYyyy: String): List<Long> =
        uidSearch("""UID SEARCH SINCE $sinceDdMonYyyy FROM "$from"""")

    /** UIDs of messages from [from] with UID strictly greater than [afterUid]. */
    fun searchNewFrom(from: String, afterUid: Long): List<Long> =
        uidSearch("""UID SEARCH UID ${afterUid + 1}:* FROM "$from"""")
            .filter { it > afterUid }

    private fun uidSearch(cmd: String): List<Long> {
        val (ok, lines) = command(cmd)
        require(ok) { "IMAP SEARCH failed: ${lines.lastOrNull()}" }
        val line = lines.firstOrNull { it.startsWith("* SEARCH") } ?: return emptyList()
        return line.removePrefix("* SEARCH").trim()
            .split(Regex("\\s+")).mapNotNull { it.toLongOrNull() }
    }

    /** Raw RFC822 message (headers + body) for [uid]. */
    fun fetchMessage(uid: Long): String {
        val (ok, lines) = command("UID FETCH $uid (BODY.PEEK[])")
        require(ok) { "IMAP FETCH failed: ${lines.lastOrNull()}" }
        return lines.firstOrNull { it.startsWith(LITERAL_PREFIX) }?.removePrefix(LITERAL_PREFIX) ?: ""
    }

    /** Just the requested header lines (e.g. "DATE FROM SUBJECT") for [uid] — cheap, no body. */
    fun fetchHeaders(uid: Long, fields: String): String {
        val (ok, lines) = command("UID FETCH $uid (BODY.PEEK[HEADER.FIELDS ($fields)])")
        require(ok) { "IMAP FETCH headers failed: ${lines.lastOrNull()}" }
        return lines.firstOrNull { it.startsWith(LITERAL_PREFIX) }?.removePrefix(LITERAL_PREFIX) ?: ""
    }

    /**
     * The server's INTERNALDATE (when Gmail received the message — immune to a sender's wrong
     * clock) plus the requested header lines for [uid].
     */
    fun fetchDatedHeaders(uid: Long, fields: String): Pair<OffsetDateTime?, String> {
        val (ok, lines) = command("UID FETCH $uid (INTERNALDATE BODY.PEEK[HEADER.FIELDS ($fields)])")
        require(ok) { "IMAP FETCH headers failed: ${lines.lastOrNull()}" }
        val date = lines.firstNotNullOfOrNull { Regex("""INTERNALDATE "([^"]+)"""").find(it)?.groupValues?.get(1) }
            ?.let { runCatching { OffsetDateTime.parse(it.trim(), INTERNALDATE_FORMAT) }.getOrNull() }
        return date to (lines.firstOrNull { it.startsWith(LITERAL_PREFIX) }?.removePrefix(LITERAL_PREFIX) ?: "")
    }

    override fun close() {
        runCatching { command("LOGOUT") }
        runCatching { socket.close() }
    }

    private companion object {
        const val LITERAL_PREFIX = "\u0000LIT\u0000"
        // e.g. "25-Sep-2026 11:32:10 +0000"; the day may be space-padded (" 5-Sep-2026 …").
        val INTERNALDATE_FORMAT: DateTimeFormatter = DateTimeFormatter.ofPattern("d-MMM-yyyy HH:mm:ss Z", Locale.ENGLISH)
    }
}
