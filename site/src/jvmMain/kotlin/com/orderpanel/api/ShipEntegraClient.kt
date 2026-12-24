package com.orderpanel.api

import com.varabyte.kobweb.api.ApiContext
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.io.IOException
import java.net.ConnectException
import java.net.URI
import java.net.http.HttpConnectTimeoutException
import java.net.http.HttpRequest
import java.net.http.HttpResponse
import java.net.http.HttpTimeoutException
import java.time.Duration

/**
 * Every ShipEntegra call the server makes, on behalf of one user (multi-tenant port of the per-file
 * `seSend` / `selSend` / `secoSend` helpers in AhrarWood).
 *
 * Retry rules — these encode real incidents, keep them:
 *  - [SeRetry.SAFE] (reads, price estimates): one retry on a timeout or transport error, so a stale pooled
 *    connection is replaced instead of hanging the caller.
 *  - [SeRetry.CONNECT_ONLY] (creating an order or a label): NOT idempotent. A request that timed out after
 *    it was sent may already have created the order / registered the customs charges upstream, and a
 *    resend duplicates them (AhrarWood doubled tariffCost this way). Retry only when the request never
 *    left (connection refused / connect timeout); a read timeout surfaces as [SeTimeoutException].
 *  - An upstream 401 means the cached token expired and the request was rejected before processing, so
 *    it is always safe to resend once with a fresh token.
 */
internal enum class SeRetry { SAFE, CONNECT_ONLY }

internal class SeTimeoutException(message: String) : RuntimeException(message)

internal suspend fun seCall(
    uid: String,
    method: String,
    path: String,
    body: String? = null,
    timeoutSeconds: Long = 20,
    retry: SeRetry = SeRetry.SAFE,
): Pair<Int, String> {
    suspend fun send(token: String): Pair<Int, String> {
        val b = HttpRequest.newBuilder()
            .uri(URI.create(ShipEntegraAuth.API_BASE + path))
            .timeout(Duration.ofSeconds(timeoutSeconds))
            .header("Authorization", "Bearer $token")
            .header("Accept", "application/json")
        if (body != null) b.header("Content-Type", "application/json")
        when (method) {
            "GET" -> b.GET()
            "POST" -> b.POST(HttpRequest.BodyPublishers.ofString(body ?: ""))
            else -> b.method(method, HttpRequest.BodyPublishers.ofString(body ?: ""))
        }
        val request = b.build()
        val res: HttpResponse<String> = withContext(Dispatchers.IO) {
            when (retry) {
                SeRetry.SAFE -> try {
                    serverHttp.send(request, HttpResponse.BodyHandlers.ofString())
                } catch (e: HttpTimeoutException) {
                    serverHttp.send(request, HttpResponse.BodyHandlers.ofString())
                } catch (e: IOException) {
                    serverHttp.send(request, HttpResponse.BodyHandlers.ofString())
                }
                SeRetry.CONNECT_ONLY -> try {
                    serverHttp.send(request, HttpResponse.BodyHandlers.ofString())
                } catch (e: HttpConnectTimeoutException) {
                    serverHttp.send(request, HttpResponse.BodyHandlers.ofString())
                } catch (e: ConnectException) {
                    serverHttp.send(request, HttpResponse.BodyHandlers.ofString())
                }
            }
        }
        return res.statusCode() to res.body()
    }

    return try {
        val first = send(ShipEntegraAuth.token(uid))
        if (first.first != 401) return first
        ShipEntegraAuth.invalidate(uid)
        send(ShipEntegraAuth.token(uid))
    } catch (e: HttpTimeoutException) {
        throw SeTimeoutException("ShipEntegra $path timed out")
    } catch (e: IOException) {
        throw SeTimeoutException("ShipEntegra $path: ${e.message}")
    }
}

/**
 * Proxy one ShipEntegra call for the signed-in user and copy the upstream status + body onto the
 * response verbatim. 502 `auth_failed` when ShipEntegra refuses the stored credentials, 504
 * `<timeoutError>` when it doesn't answer; a user with no ShipEntegra connected gets 409 via ApiGuard.
 */
internal suspend fun ApiContext.proxyShipEntegra(
    method: String,
    path: String,
    body: String? = null,
    timeoutSeconds: Long = 20,
    retry: SeRetry = SeRetry.SAFE,
    timeoutError: String = "upstream_timeout",
) {
    val user = requireUser()
    try {
        val (status, text) = seCall(user.uid, method, path, body, timeoutSeconds, retry)
        respondJson(status, text)
    } catch (e: ShipEntegraAuth.AuthException) {
        respondJson(502, """{"error":"auth_failed","upstream":${e.upstreamStatus}}""")
    } catch (e: SeTimeoutException) {
        respondJson(504, """{"error":${jsonStr(timeoutError)}}""")
    }
}
