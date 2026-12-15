package com.allfiles.app.ui.file

import android.content.Context
import com.allfiles.app.files.Kind
import com.allfiles.app.files.Protect
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.io.File
import java.util.UUID

/**
 * Adding / removing a password on a PDF or ZIP. The result is always saved as a new copy (the original is never
 * changed), so a forgotten password can't lose anything.
 */
object ProtectActions {
    enum class Type { PDF, ZIP }

    /** Files are handled in memory; bigger ones are left alone rather than risking running out of memory. */
    const val MAX_BYTES = 100L * 1024 * 1024

    fun typeOf(file: OpenedFile): Type? = when {
        file.facts.size > MAX_BYTES -> null
        file.type.kind == Kind.PDF -> Type.PDF
        file.facts.name.endsWith(".zip", ignoreCase = true) || file.facts.mimeType == "application/zip" -> Type.ZIP
        else -> null
    }

    /** Whether the file already has a password; null if it can't be told. */
    suspend fun isProtected(context: Context, file: OpenedFile): Boolean? = withContext(Dispatchers.IO) {
        when (typeOf(file)) {
            Type.PDF -> runCatching { Protect.pdfIsProtected(read(context, file)) }.getOrNull()
            Type.ZIP -> runCatching {
                withTemp(context) { src, _ ->
                    copyTo(context, file, src)
                    Protect.zipIsProtected(src)
                }
            }.getOrNull()
            null -> null
        }
    }

    /**
     * Returns the new file's bytes. Throws [com.allfiles.app.files.WrongPasswordException] when removing with a
     * wrong password.
     */
    suspend fun apply(context: Context, file: OpenedFile, add: Boolean, password: String): ByteArray = withContext(Dispatchers.IO) {
        when (typeOf(file)) {
            Type.PDF -> {
                val bytes = read(context, file)
                if (add) Protect.protectPdf(bytes, password) else Protect.unprotectPdf(bytes, password)
            }
            Type.ZIP -> withTemp(context) { src, out ->
                copyTo(context, file, src)
                if (add) Protect.protectZip(src, out, password) else Protect.unprotectZip(src, out, password)
                out.readBytes()
            }
            null -> throw IllegalStateException("not a PDF or ZIP")
        }
    }

    private fun read(context: Context, file: OpenedFile): ByteArray =
        context.contentResolver.openInputStream(file.readUri)?.use { it.readBytes() } ?: throw java.io.IOException("can't read")

    private fun copyTo(context: Context, file: OpenedFile, target: File) {
        context.contentResolver.openInputStream(file.readUri)?.use { input -> target.outputStream().use { input.copyTo(it) } }
            ?: throw java.io.IOException("can't read")
    }

    private inline fun <T> withTemp(context: Context, block: (File, File) -> T): T {
        val dir = File(context.cacheDir, "protect/" + UUID.randomUUID()).apply { mkdirs() }
        try {
            return block(File(dir, "in.zip"), File(dir, "out.zip"))
        } finally {
            dir.deleteRecursively()
        }
    }
}
