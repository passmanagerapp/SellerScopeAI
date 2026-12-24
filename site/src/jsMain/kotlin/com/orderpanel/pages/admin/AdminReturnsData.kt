package com.orderpanel.pages.admin

import com.orderpanel.crypto.decrypt
import com.orderpanel.crypto.encrypt

// Encrypted per-user `replacements` (free replacement shipments) plus the `replacements_dismissed`
// tombstones that stop the ShipEntegra sync (jvmMain JobOrderSync.kt) re-creating one the seller deleted.

private fun userReplacements() = db.collection("users").document(currentUid()).collection("replacements")
private fun userReplacementTombstones() = db.collection("users").document(currentUid()).collection("replacements_dismissed")

internal suspend fun fsLoadReplacements(): List<ReplacementEntry> = try {
    val uid = currentUid()
    userReplacements().get().documents.mapNotNull { doc ->
        try {
            val enc = doc.data(EncryptedPayload.serializer()).enc
            coder.decodeFromString(ReplacementEntry.serializer(), decrypt(enc, uid)).let { it.copy(id = it.id.ifEmpty { doc.id }) }
        } catch (_: Throwable) { null }
    }
} catch (e: Throwable) { emptyList() }

internal suspend fun fsSaveReplacement(r: ReplacementEntry) {
    val enc = encrypt(coder.encodeToString(ReplacementEntry.serializer(), r), currentUid())
    userReplacements().document(r.id).set(EncryptedPayload.serializer(), EncryptedPayload(enc))
}

/** Deletes the entry and leaves a tombstone so the next sync doesn't bring it back. */
internal suspend fun fsDeleteReplacement(id: String) {
    userReplacementTombstones().document(id).set(mapOf("dismissed" to true))
    userReplacements().document(id).delete()
}

/** A refund entry: "Refund" (new and English-UI entries) or the Turkish UI's "İade" from the old Loss tab. */
internal fun isRefundReason(reason: String): Boolean = reason.trim() in setOf("Refund", "İade")

/** The YYYY-MM a refund belongs to: its own month, else its date's. */
internal fun lossMonth(l: LossEntry): String = l.month.ifEmpty { isoDayOf(l.date).take(7) }
