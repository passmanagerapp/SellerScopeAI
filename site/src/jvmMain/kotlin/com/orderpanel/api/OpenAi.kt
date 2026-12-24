package com.orderpanel.api

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.io.IOException
import java.net.URI
import java.net.http.HttpClient
import java.net.http.HttpRequest
import java.net.http.HttpResponse
import java.net.http.HttpTimeoutException
import java.time.Duration

// OpenAI Chat Completions, text only — used by the customs-reply follow-up (JobCustomsReplies.kt).
// Same client convention as every other server HTTP client: HTTP/1.1, explicit timeouts, one retry.

private val aiHttp: HttpClient = HttpClient.newBuilder()
    .version(HttpClient.Version.HTTP_1_1)
    .connectTimeout(Duration.ofSeconds(10))
    .build()

private val AI_REQUEST_TIMEOUT = Duration.ofSeconds(45)
private const val OPENAI_MODEL = "gpt-4o-mini"

private suspend fun aiSend(request: HttpRequest): HttpResponse<String> = withContext(Dispatchers.IO) {
    var lastError: Exception? = null
    repeat(2) {
        try {
            return@withContext aiHttp.send(request, HttpResponse.BodyHandlers.ofString())
        } catch (e: HttpTimeoutException) {
            lastError = e
        } catch (e: IOException) {
            lastError = e
        }
    }
    throw lastError!!
}

/**
 * One `system` + `user` turn; returns the reply text. [jsonMode] forces a parseable JSON object.
 * Throws [ServerNotConfiguredException] without OPENAI_API_KEY, IllegalStateException on any other failure.
 */
internal suspend fun askOpenAi(system: String, user: String, maxTokens: Int = 900, jsonMode: Boolean = false): String {
    val apiKey = ServerEnv.require(ServerEnv.OPENAI_API_KEY)
    val responseFormat = if (jsonMode) ""","response_format":{"type":"json_object"}""" else ""
    val body = """{"model":"$OPENAI_MODEL","messages":[{"role":"system","content":${jsonStr(system)}},""" +
        """{"role":"user","content":${jsonStr(user)}}],"max_tokens":$maxTokens,"temperature":0.3$responseFormat}"""
    val request = HttpRequest.newBuilder()
        .uri(URI.create("https://api.openai.com/v1/chat/completions"))
        .timeout(AI_REQUEST_TIMEOUT)
        .header("Authorization", "Bearer $apiKey")
        .header("Content-Type", "application/json")
        .header("Accept", "application/json")
        .POST(HttpRequest.BodyPublishers.ofString(body))
        .build()
    val response = aiSend(request)
    if (response.statusCode() !in 200..299) {
        throw IllegalStateException("OpenAI HTTP ${response.statusCode()}: ${response.body().take(300)}")
    }
    return MiniJson.parse(response.body())
        .jObj()["choices"].jArr().firstOrNull()
        .jObj()["message"].jObj()["content"].jStr()
        ?: throw IllegalStateException("OpenAI response had no content")
}
