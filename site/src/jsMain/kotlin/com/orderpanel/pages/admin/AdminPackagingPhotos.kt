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

import dev.gitlive.firebase.Firebase
import dev.gitlive.firebase.firestore.firestore
import kotlinx.coroutines.await
import kotlinx.serialization.Serializable
import org.w3c.dom.HTMLInputElement
import org.w3c.files.File
import kotlin.js.Promise

// Bottom of the "Hasarlı Ürün Tazminatı" tab: up to four inner/outer packaging photos per SKU. A
// carrier asks for them when a damage claim is opened, so they are kept ready here. The files live
// in Firebase Storage under packaging_photos/{sku}/, the list of their ?token= URLs in the
// Firestore doc packaging_photos/{sku}. Independent of the claims above.

private const val FS_PACKAGING_COL = "packaging_photos"
internal const val PACKAGING_MAX_PHOTOS = 4
private const val PACKAGING_MAX_SIDE = 2000   // px, longest side after the in-browser downscale

private fun packagingDocId(sku: String): String = sku.trim().replace(Regex("[^A-Za-z0-9_-]"), "_")

private suspend fun loadPackagingPhotos(): Map<String, List<String>> = fsLoadPackagingPhotos()

// An empty list is never written (the GitLive JS encoder mis-encodes some empty lists, see
// CLAUDE.md) — a SKU with no photos left simply has no doc.
private suspend fun savePackagingPhotos(sku: String, urls: List<String>) = fsSavePackagingPhotos(packagingDocId(sku), sku, urls)

// Phone photos are downscaled to a JPEG before upload; a file the browser can't decode goes up as
// it is. storage.rules limits the path to the signed-in admin, and the record keeps the ?token= URL
// from the upload response (served regardless of the rules) — same as AdminBookSheets.kt.
@Suppress("UNUSED_PARAMETER")
private fun uploadPackagingPhotoJs(bucket: String, path: String, file: File, maxSide: Int, authHeader: String?): Promise<String> = js("""
    (function () {
        var base = 'https://firebasestorage.googleapis.com/v0/b/' + bucket + '/o';
        function shrink(f) {
            if (typeof createImageBitmap !== 'function') return Promise.resolve(f);
            return createImageBitmap(f).then(function (bmp) {
                var s = Math.min(1, maxSide / Math.max(bmp.width, bmp.height));
                var c = document.createElement('canvas');
                c.width = Math.round(bmp.width * s); c.height = Math.round(bmp.height * s);
                c.getContext('2d').drawImage(bmp, 0, 0, c.width, c.height);
                return new Promise(function (res) { c.toBlob(function (b) { res(b || f); }, 'image/jpeg', 0.85); });
            }).catch(function () { return f; });
        }
        return shrink(file).then(function (blob) {
            var headers = { 'Content-Type': blob.type || 'image/jpeg' };
            if (authHeader) headers['Authorization'] = authHeader;
            return fetch(base + '?name=' + encodeURIComponent(path), { method: 'POST', headers: headers, body: blob });
        }).then(function (r) { return r.json().then(function (j) {
            if (!r.ok || !j.downloadTokens) throw new Error('HTTP ' + r.status);
            return base + '/' + encodeURIComponent(path) + '?alt=media&token=' + j.downloadTokens.split(',')[0];
        }); });
    })()
""")

@Suppress("UNUSED_PARAMETER")
private fun deletePackagingPhotoJs(url: String, authHeader: String?): Promise<Unit> = js("""
    (function () {
        var headers = {};
        if (authHeader) headers['Authorization'] = authHeader;
        return fetch(url.split('?')[0], { method: 'DELETE', headers: headers }).then(function () {});
    })()
""")

@Composable
internal fun PackagingPhotosSection(
    skuList: List<String>,
    isDark: Boolean, surface: String, border: String, text: String, sub: String, inputBg: String
) {
    val accent = if (isDark) "#C79364" else "#7C5738"
    val risk   = if (isDark) "#E88070" else "#C24B3F"

    var open by remember { mutableStateOf(true) }
    var photos by remember { mutableStateOf<Map<String, List<String>>>(emptyMap()) }
    var busySku by remember { mutableStateOf<String?>(null) }
    var error by remember { mutableStateOf("") }
    var pendingDelete by remember { mutableStateOf<Pair<String, String>?>(null) }
    val scope = remember { MainScope() }

    LaunchedEffect(Unit) {
        runCatching { loadPackagingPhotos() }
            .onSuccess { photos = it }
            .onFailure { error = "${tr("admin_pkg_err_load")} ${it.message}" }
    }

    fun addPhotos(sku: String, files: List<File>) {
        if (busySku != null || files.isEmpty()) return
        busySku = sku; error = ""
        scope.launch {
            try {
                val room = PACKAGING_MAX_PHOTOS - (photos[sku]?.size ?: 0)
                files.take(room).forEachIndexed { i, f ->
                    // Per-user path, like the shop logo (users/{uid}/shop/logo).
                    val path = "users/${currentUid()}/$FS_PACKAGING_COL/${packagingDocId(sku)}/${Date.now().toLong()}_$i.jpg"
                    val url = uploadPackagingPhotoJs(com.orderpanel.firebase.FirebaseConfig.STORAGE_BUCKET, path, f, PACKAGING_MAX_SIDE, firebaseStorageAuthHeader()).await()
                    val next = (photos[sku] ?: emptyList()) + url
                    savePackagingPhotos(sku, next)
                    photos = photos + (sku to next)
                }
            } catch (e: Throwable) {
                error = "${tr("admin_pkg_err_upload")} ${e.message}"
            }
            busySku = null
        }
    }

    fun removePhoto(sku: String, url: String) {
        if (busySku != null) return
        busySku = sku; error = ""
        scope.launch {
            try {
                val next = (photos[sku] ?: emptyList()) - url
                savePackagingPhotos(sku, next)
                photos = if (next.isEmpty()) photos - sku else photos + (sku to next)
                // The record is the source of truth; a file that fails to delete is only an orphan.
                runCatching { deletePackagingPhotoJs(url, firebaseStorageAuthHeader()).await() }
            } catch (e: Throwable) {
                error = "${tr("admin_pkg_err_delete")} ${e.message}"
            }
            busySku = null
        }
    }

    // SKUs of the cost table, plus any SKU that still has photos but left the table.
    val skus = (skuList + photos.keys.filter { it !in skuList }.sorted())

    Div({
        style {
            property("background", surface); property("border-radius", "12px")
            property("border", "1px solid $border"); property("overflow", "hidden")
        }
    }) {
        Div({
            style {
                property("padding", "12px 18px")
                if (open) property("border-bottom", "1px solid $border")
                property("font-size", "10.5px"); property("font-weight", "700"); property("letter-spacing", "0.07em"); property("text-transform", "uppercase")
                property("color", sub); property("cursor", "pointer")
                property("display", "flex"); property("align-items", "center"); property("justify-content", "space-between"); property("gap", "12px")
            }
            onClick { open = !open }
        }) {
            Span { Text("${tr("admin_pkg_title")} · ${photos.size}/${skus.size} SKU") }
            Span({ style { property("font-size", "13px"); property("transition", "transform 0.2s"); property("transform", if (open) "rotate(0deg)" else "rotate(-90deg)") } }) { Text("▼") }
        }

        if (open) Div({ style { property("padding", "14px 18px"); property("display", "flex"); property("flex-direction", "column"); property("gap", "12px") } }) {
            Div({ style { property("font-size", "13px"); property("color", sub) } }) { Text(tr("admin_pkg_subtitle")) }
            if (error.isNotEmpty()) Div({ style { property("font-size", "12.5px"); property("color", risk) } }) { Text(error) }
            if (skus.isEmpty()) Div({ style { property("font-size", "13px"); property("color", sub) } }) { Text(tr("admin_pkg_no_skus")) }

            Div({
                style {
                    property("display", "grid"); property("gap", "10px")
                    property("grid-template-columns", "repeat(auto-fill, minmax(270px, 1fr))")
                }
            }) {
                skus.forEach { sku ->
                    val urls = photos[sku] ?: emptyList()
                    val busy = busySku == sku
                    Div({
                        style {
                            property("border", "1px solid $border"); property("border-radius", "10px"); property("padding", "10px 12px")
                            property("background", inputBg)
                            property("display", "flex"); property("flex-direction", "column"); property("gap", "8px")
                        }
                    }) {
                        Div({ style { property("display", "flex"); property("justify-content", "space-between"); property("align-items", "baseline") } }) {
                            Span({ style { property("font-size", "13px"); property("font-weight", "700"); property("color", text) } }) { Text(sku) }
                            Span({ style { property("font-size", "11.5px"); property("color", if (urls.isEmpty()) sub else accent) } }) {
                                Text(if (busy) tr("admin_pkg_uploading") else "${urls.size}/$PACKAGING_MAX_PHOTOS")
                            }
                        }
                        Div({ style { property("display", "flex"); property("gap", "8px") } }) {
                            urls.forEach { url ->
                                Div({ style { property("position", "relative"); property("width", "56px"); property("height", "56px") } }) {
                                    A(href = url, attrs = { attr("target", "_blank"); attr("rel", "noopener") }) {
                                        Img(src = url, alt = sku) {
                                            style {
                                                property("width", "56px"); property("height", "56px"); property("object-fit", "cover")
                                                property("border-radius", "8px"); property("border", "1px solid $border"); property("display", "block")
                                            }
                                        }
                                    }
                                    Button({
                                        attr("title", tr("admin_delete"))
                                        style {
                                            property("position", "absolute"); property("top", "-6px"); property("right", "-6px")
                                            property("width", "18px"); property("height", "18px"); property("border-radius", "50%")
                                            property("border", "none"); property("background", risk); property("color", "white")
                                            property("font-size", "11px"); property("line-height", "18px"); property("padding", "0")
                                            property("cursor", if (busySku != null) "not-allowed" else "pointer"); property("font-family", "inherit")
                                        }
                                        onClick { if (busySku == null) pendingDelete = sku to url }
                                    }) { Text("×") }
                                }
                            }
                            if (urls.size < PACKAGING_MAX_PHOTOS) Label(attrs = {
                                attr("title", tr("admin_pkg_add"))
                                style {
                                    property("width", "56px"); property("height", "56px"); property("box-sizing", "border-box")
                                    property("border", "1px dashed $border"); property("border-radius", "8px")
                                    property("display", "flex"); property("align-items", "center"); property("justify-content", "center")
                                    property("font-size", "22px"); property("color", sub); property("background", surface)
                                    property("cursor", if (busySku != null) "not-allowed" else "pointer")
                                    if (busySku != null) property("opacity", "0.5")
                                }
                            }) {
                                Text("+")
                                Input(InputType.File) {
                                    attr("accept", "image/*"); attr("multiple", "multiple")
                                    if (busySku != null) attr("disabled", "disabled")
                                    style { property("display", "none") }
                                    onChange { e ->
                                        val input = e.target as HTMLInputElement
                                        val list = input.files
                                        val picked = if (list == null) emptyList() else (0 until list.length).mapNotNull { list.item(it) }
                                        input.value = ""   // picking the same file again must fire onChange
                                        addPhotos(sku, picked)
                                    }
                                }
                            }
                        }
                    }
                }
            }
        }
    }

    ConfirmDialog(
        isOpen = pendingDelete != null,
        message = tr("admin_pkg_remove_confirm"),
        onConfirm = { pendingDelete?.let { (sku, url) -> removePhoto(sku, url) }; pendingDelete = null },
        onDismiss = { pendingDelete = null },
    )
}
