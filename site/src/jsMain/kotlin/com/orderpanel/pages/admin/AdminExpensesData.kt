package com.orderpanel.pages.admin

import com.orderpanel.crypto.decrypt
import com.orderpanel.crypto.encrypt
import kotlinx.serialization.KSerializer

// Encrypted per-user `monthly_expenses` and `damaged_comps` (Expenses / Damage compensation tabs).

private fun userCol(name: String) = db.collection("users").document(currentUid()).collection(name)

private suspend fun <T> loadBlobs(col: String, ser: KSerializer<T>): List<T> = try {
    val uid = currentUid()
    userCol(col).get().documents.mapNotNull { doc ->
        try { coder.decodeFromString(ser, decrypt(doc.data(EncryptedPayload.serializer()).enc, uid)) } catch (_: Throwable) { null }
    }
} catch (_: Throwable) { emptyList() }

private suspend fun <T> saveBlob(col: String, id: String, ser: KSerializer<T>, value: T) {
    val enc = encrypt(coder.encodeToString(ser, value), currentUid())
    userCol(col).document(id).set(EncryptedPayload.serializer(), EncryptedPayload(enc))
}

internal suspend fun fsLoadExpenses(): List<MonthlyExpense> = loadBlobs("monthly_expenses", MonthlyExpense.serializer())
internal suspend fun fsSaveExpense(e: MonthlyExpense) = saveBlob("monthly_expenses", e.id, MonthlyExpense.serializer(), e)
internal suspend fun fsDeleteExpense(id: String) { userCol("monthly_expenses").document(id).delete() }

internal suspend fun fsLoadDamagedComps(): List<DamagedCompensation> = loadBlobs("damaged_comps", DamagedCompensation.serializer())
internal suspend fun fsSaveDamagedComp(d: DamagedCompensation) = saveBlob("damaged_comps", d.id, DamagedCompensation.serializer(), d)
internal suspend fun fsDeleteDamagedComp(id: String) { userCol("damaged_comps").document(id).delete() }

/** Packaging photo URLs per SKU (`packaging_photos/{sku}`), encrypted like everything else. */
@kotlinx.serialization.Serializable
internal data class PackagingPhotos(val sku: String = "", val urls: List<String> = emptyList())

internal suspend fun fsLoadPackagingPhotos(): Map<String, List<String>> =
    loadBlobs("packaging_photos", PackagingPhotos.serializer()).filter { it.urls.isNotEmpty() }.associate { it.sku to it.urls }

internal suspend fun fsSavePackagingPhotos(docId: String, sku: String, urls: List<String>) {
    if (urls.isEmpty()) userCol("packaging_photos").document(docId).delete()
    else saveBlob("packaging_photos", docId, PackagingPhotos.serializer(), PackagingPhotos(sku, urls))
}
