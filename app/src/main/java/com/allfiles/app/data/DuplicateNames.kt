package com.allfiles.app.data

/** Names WhatsApp gives files it saves, e.g. DOC-20241203-WA0012.pptx or IMG-20241203-WA0003.jpg. */
private val WHATSAPP_NAME = Regex("""^(DOC|IMG|VID|AUD|PTT|STK)-\d{8}-WA\d+.*""", RegexOption.IGNORE_CASE)

internal fun isMachineName(name: String): Boolean = WHATSAPP_NAME.matches(name.trim())

/**
 * When two recents are the same file under different names, picks the name to show: a real name beats a
 * WhatsApp-made one; otherwise [current] (the newest) stays.
 */
internal fun betterName(current: String, other: String): String =
    if (isMachineName(current) && other.isNotBlank() && !isMachineName(other)) other else current
