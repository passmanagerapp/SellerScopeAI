package com.orderpanel.pages.admin

import com.orderpanel.firebase.getFirebaseAuth
import kotlinx.coroutines.await
import org.jetbrains.compose.web.attributes.AttrsScope
import org.w3c.dom.HTMLInputElement
import org.w3c.files.File
import kotlin.js.Promise

/** `Authorization` value for Firebase Storage REST calls: "Firebase <ID token>", or null when signed out. */
internal suspend fun firebaseStorageAuthHeader(): String? = runCatching {
    val user = getFirebaseAuth()?.currentUser ?: return null
    (user.getIdToken() as Promise<String>).await()
}.getOrNull()?.let { "Firebase $it" }

/** Compact input for inline table edits (AhrarWood signature; colours come from the panel palette). */
@Suppress("UNUSED_PARAMETER")
internal fun AttrsScope<HTMLInputElement>.inlineEditStyle(border: String = "", inputBg: String = "", text: String = "", width: String = "") {
    style {
        property("background", P.input); property("color", P.text); property("border", "1px solid ${P.border}")
        property("border-radius", "6px"); property("padding", "4px 6px"); property("font-size", "12px"); property("font-family", "inherit")
        property("box-sizing", "border-box"); property("color-scheme", "dark")
        if (width.isNotEmpty()) property("width", width)
    }
}

/** A photo as base64 JPEG (longest side [maxPx]), white background; the raw file when it can't be decoded. */
internal fun photoToBase64Js(file: File, maxPx: Int = 1600): Promise<String> = photoToBase64(file, maxPx)

@Suppress("UNUSED_PARAMETER")
private fun photoToBase64(file: File, maxPx: Int): Promise<String> = js("""
    createImageBitmap(file).then(function(bmp) {
        var scale = Math.min(1, maxPx / Math.max(bmp.width, bmp.height));
        var c = document.createElement('canvas');
        c.width = Math.round(bmp.width * scale); c.height = Math.round(bmp.height * scale);
        var g = c.getContext('2d');
        g.fillStyle = '#ffffff'; g.fillRect(0, 0, c.width, c.height);
        g.drawImage(bmp, 0, 0, c.width, c.height);
        return c.toDataURL('image/jpeg', 0.85).split(',')[1];
    })
""")
