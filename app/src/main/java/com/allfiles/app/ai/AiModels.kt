package com.allfiles.app.ai

import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json

/**
 * A file's content in one of the shapes the AI server understands (see server/src/schema.ts):
 * "text" (whole file), "paragraphs" (Word / PowerPoint) or "table" (CSV / Excel).
 */
@Serializable
data class AiPayload(
    val format: String,
    val text: String? = null,
    val paragraphs: List<String>? = null,
    val table: List<List<String>>? = null,
    /** PowerPoint: the number of paragraphs (text boxes) must not change. */
    val keepCount: Boolean = false,
) {
    val size: Int
        get() = when (format) {
            FORMAT_TEXT -> text?.length ?: 0
            FORMAT_PARAGRAPHS -> paragraphs?.sumOf { it.length + 1 } ?: 0
            else -> table?.sumOf { row -> row.sumOf { it.length + 1 } } ?: 0
        }

    /**
     * Identifies this exact content. Kept with a suggested change, so it is only applied to the content the AI
     * saw and never over something the user typed since.
     */
    fun fingerprint(): String {
        val md = java.security.MessageDigest.getInstance("SHA-256")
        // Each piece goes in with its length, so moving text between cells or paragraphs changes the result.
        fun add(s: String) {
            val b = s.toByteArray()
            md.update("${b.size}:".toByteArray())
            md.update(b)
        }
        add(format)
        text?.let(::add)
        paragraphs?.forEach(::add)
        table?.forEach { row -> md.update("r${row.size}:".toByteArray()); row.forEach(::add) }
        return md.digest().joinToString("") { "%02x".format(java.util.Locale.ROOT, it) }
    }

    companion object {
        const val FORMAT_TEXT = "text"
        const val FORMAT_PARAGRAPHS = "paragraphs"
        const val FORMAT_TABLE = "table"

        /** Must match MAX_CONTENT_CHARS on the server. */
        const val MAX_CHARS = 60_000
    }
}

/** What is sent to POST /ai/edit. */
@Serializable
data class AiRequest(
    val format: String,
    val instruction: String,
    val fileName: String? = null,
    val language: String? = null,
    val text: String? = null,
    val paragraphs: List<String>? = null,
    val table: List<List<String>>? = null,
    val keepCount: Boolean? = null,
) {
    companion object {
        fun of(payload: AiPayload, instruction: String, fileName: String, language: String) = AiRequest(
            format = payload.format,
            instruction = instruction,
            fileName = fileName,
            language = language,
            text = payload.text,
            paragraphs = payload.paragraphs,
            table = payload.table,
            keepCount = payload.keepCount.takeIf { it },
        )
    }
}

/** The server's answer. */
@Serializable
data class AiResponse(
    val format: String,
    val text: String? = null,
    val paragraphs: List<String>? = null,
    val table: List<List<String>>? = null,
    val provider: String? = null,
) {
    fun toPayload(keepCount: Boolean) = AiPayload(format, text, paragraphs, table, keepCount)
}

@Serializable
data class AiError(@SerialName("error") val code: String = "")

/** A finished job as stored on disk until the user looks at it. */
@Serializable
data class AiOutcome(
    val recentId: Long,
    val instruction: String,
    val result: AiPayload? = null,
    /** One of the AiErrors codes when it failed. */
    val error: String? = null,
)

/** Error codes the app shows messages for. */
object AiErrors {
    const val NOT_CONFIGURED = "not_configured"
    const val SIGN_IN = "sign_in"
    const val VERIFY = "verify"
    const val UNAUTHORIZED = "unauthorized"
    const val BUSY = "busy"
    const val TOO_LARGE = "too_large"
    const val NETWORK = "network"
    const val BAD_RESULT = "bad_result"
    const val FAILED = "failed"
}

val aiJson = Json { ignoreUnknownKeys = true; explicitNulls = false; encodeDefaults = true }

/** Checks that an answer has the shape we asked for. */
fun AiResponse.matches(request: AiPayload): Boolean = when (request.format) {
    AiPayload.FORMAT_TEXT -> format == request.format && text != null
    AiPayload.FORMAT_PARAGRAPHS -> format == request.format && paragraphs != null &&
        (!request.keepCount || paragraphs.size == request.paragraphs?.size)
    AiPayload.FORMAT_TABLE -> format == request.format && table != null
    else -> false
}
