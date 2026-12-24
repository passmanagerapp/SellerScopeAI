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

import kotlinx.coroutines.await
import org.w3c.files.File
import kotlin.js.Promise

// Gmail-draft half of the "Yeni Dosya Aç" flow on the Damaged Product Compensation tab. When a case is
// opened with a tracking number plus damage and packaging photos, POST /api/damage-claim-draft
// (DamageClaimDraft.kt) drops a draft to ShipEntegra's tracking desk with the photos attached. Drafts land in the
// seller's own connected Gmail; nothing is sent automatically — the seller reviews and sends from Gmail. The photos themselves are not stored.

private const val CLAIM_MAIL_TO = "takip@shipentegra.com"

private fun jsonString(s: String): String = js("JSON.stringify(s)") as String

private fun claimSubject(tracking: String) = "${tr("admin_dmgclaim_mail_subject_prefix")} $tracking"

private fun claimBody(tracking: String): String = buildString {
    append("${tr("admin_dmgclaim_mail_greeting")}\n\n")
    append("${tr("admin_dmgclaim_mail_body")}\n\n")
    append("${tr("admin_dmgclaim_mail_l_tracking")} $tracking\n")
    append("${tr("admin_dmgclaim_mail_attachments")}\n\n")
    append(tr("admin_dmgclaim_mail_closing"))
}

/** Creates the Gmail draft; throws with the server's message on failure. */
internal suspend fun createClaimDraft(tracking: String, damage: List<File>, packaging: List<File>) {
    val attachments = listOf("damage" to damage, "packaging" to packaging).flatMap { (kind, files) ->
        files.mapIndexed { i, f ->
            """{"name":"${kind}_${i + 1}.jpg","mimeType":"image/jpeg","base64":"${photoToBase64Js(f).await()}"}"""
        }
    }
    val payload = """{"to":${jsonString(CLAIM_MAIL_TO)},"subject":${jsonString(claimSubject(tracking))},"body":${jsonString(claimBody(tracking))},""" +
        """"attachments":[${attachments.joinToString(",")}]}"""
    val res = serverCall("damage-claim-draft", "POST", payload)
    if (!res.ok) throw IllegalStateException(if (res.errorCode == "integration_missing") tr("admin_dmgclaim_need_gmail") else serverError(res))
}

// Every pick is appended to [files] (the native input would otherwise replace the previous
// selection), so photos can be added in several rounds; each one can be removed again.
@Composable
internal fun PhotoPicker(
    files: List<File>, busy: Boolean, border: String, text: String, sub: String,
    onChange: (List<File>) -> Unit,
) {
    // The change listener is registered once, so it must read the list through a state holder.
    val latest by rememberUpdatedState(files)
    val latestOnChange by rememberUpdatedState(onChange)
    Input(InputType.File) {
        attr("accept", "image/*"); attr("multiple", "")
        if (busy) attr("disabled", "")
        onChange { ev ->
            val input = ev.target
            latestOnChange(latest + input.files.toFileList())
            input.value = ""
        }
        style { property("font-size", "12px"); property("color", text); property("min-width", "0") }
    }
    files.forEachIndexed { i, f ->
        Div({
            style {
                property("display", "flex"); property("align-items", "center"); property("justify-content", "space-between")
                property("gap", "8px"); property("font-size", "12px"); property("color", text)
                property("border", "1px solid $border"); property("border-radius", "6px"); property("padding", "4px 8px")
            }
        }) {
            Span({ style { property("overflow", "hidden"); property("text-overflow", "ellipsis"); property("white-space", "nowrap") } }) { Text(f.name) }
            Span({
                style { property("cursor", if (busy) "not-allowed" else "pointer"); property("color", sub) }
                onClick { if (!busy) onChange(files.filterIndexed { j, _ -> j != i }) }
            }) { Text("✕") }
        }
    }
}

private fun org.w3c.files.FileList?.toFileList(): List<File> =
    this?.let { fl -> (0 until fl.length).mapNotNull { fl.item(it) } } ?: emptyList()
