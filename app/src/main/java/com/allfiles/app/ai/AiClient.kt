package com.allfiles.app.ai

import com.allfiles.app.BuildConfig
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import java.io.IOException
import java.util.concurrent.TimeUnit

/** Thrown with one of the [AiErrors] codes. */
class AiException(val code: String) : Exception(code)

/**
 * Talks to the AllFiles AI server (server/). The app holds no AI keys: it only sends the user's Firebase
 * ID token, and the server calls the AI providers with its own secret keys.
 */
class AiClient(private val baseUrl: String = BuildConfig.AI_SERVER_URL) {
    private val http = OkHttpClient.Builder()
        .connectTimeout(20, TimeUnit.SECONDS)
        .readTimeout(120, TimeUnit.SECONDS)
        .writeTimeout(60, TimeUnit.SECONDS)
        // The server may try three providers for up to 30 s each.
        .callTimeout(120, TimeUnit.SECONDS)
        .build()

    val configured: Boolean get() = baseUrl.startsWith("https://")

    suspend fun edit(request: AiRequest, idToken: String): AiResponse = withContext(Dispatchers.IO) {
        if (!configured) throw AiException(AiErrors.NOT_CONFIGURED)
        val body = aiJson.encodeToString(AiRequest.serializer(), request).toRequestBody("application/json; charset=utf-8".toMediaType())
        val call = http.newCall(
            Request.Builder().url("$baseUrl/ai/edit").header("Authorization", "Bearer $idToken").post(body).build(),
        )
        try {
            call.execute().use { res ->
                val text = res.body.string()
                when (res.code) {
                    200 -> runCatching { aiJson.decodeFromString(AiResponse.serializer(), text) }
                        .getOrElse { throw AiException(AiErrors.BAD_RESULT) }
                    401 -> throw AiException(AiErrors.UNAUTHORIZED)
                    403 -> throw AiException(
                        if (runCatching { aiJson.decodeFromString(AiError.serializer(), text).code }.getOrNull() == "email_not_verified") AiErrors.VERIFY
                        else AiErrors.UNAUTHORIZED,
                    )
                    413 -> throw AiException(AiErrors.TOO_LARGE)
                    429, 503 -> throw AiException(AiErrors.BUSY)
                    else -> throw AiException(AiErrors.FAILED)
                }
            }
        } catch (e: AiException) {
            throw e
        } catch (e: IOException) {
            throw AiException(AiErrors.NETWORK)
        }
    }
}
