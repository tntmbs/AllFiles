package com.allfiles.app.files

import com.tom_roush.pdfbox.pdmodel.PDDocument
import com.tom_roush.pdfbox.pdmodel.encryption.AccessPermission
import com.tom_roush.pdfbox.pdmodel.encryption.InvalidPasswordException
import com.tom_roush.pdfbox.pdmodel.encryption.StandardProtectionPolicy
import net.lingala.zip4j.ZipFile
import net.lingala.zip4j.exception.ZipException
import net.lingala.zip4j.model.ZipParameters
import net.lingala.zip4j.model.enums.AesKeyStrength
import net.lingala.zip4j.model.enums.CompressionMethod
import net.lingala.zip4j.model.enums.EncryptionMethod
import java.io.ByteArrayOutputStream
import java.io.File

class WrongPasswordException : Exception("wrong password")

/**
 * Adds and removes passwords on PDF and ZIP files (AES-256). Always writes a new file: the original is never
 * changed, so a mistake can't lock the user out of their only copy.
 */
object Protect {
    // ---------------------------------------------------------------- PDF

    fun pdfIsProtected(bytes: ByteArray): Boolean = try {
        PDDocument.load(bytes).use { it.isEncrypted }
    } catch (e: InvalidPasswordException) {
        true
    }

    fun protectPdf(bytes: ByteArray, password: String): ByteArray = PDDocument.load(bytes).use { doc ->
        if (doc.isEncrypted) doc.isAllSecurityToBeRemoved = true
        val policy = StandardProtectionPolicy(password, password, AccessPermission())
        policy.encryptionKeyLength = 256
        doc.protect(policy)
        ByteArrayOutputStream().also { doc.save(it) }.toByteArray()
    }

    /** Throws [WrongPasswordException]. */
    fun unprotectPdf(bytes: ByteArray, password: String): ByteArray {
        val doc = try {
            PDDocument.load(bytes, password)
        } catch (e: InvalidPasswordException) {
            throw WrongPasswordException()
        }
        return doc.use {
            it.isAllSecurityToBeRemoved = true
            ByteArrayOutputStream().also { out -> it.save(out) }.toByteArray()
        }
    }

    // ---------------------------------------------------------------- ZIP

    fun zipIsProtected(file: File): Boolean = runCatching { ZipFile(file).isEncrypted }.getOrDefault(false)

    /** Writes [target]: every file of [source] (which may itself have a password, [oldPassword]) protected with [password]. */
    fun protectZip(source: File, target: File, password: String, oldPassword: String? = null) {
        target.delete()
        val src = ZipFile(source, oldPassword?.toCharArray())
        val out = ZipFile(target, password.toCharArray())
        try {
            for (header in src.fileHeaders) {
                val params = ZipParameters().apply {
                    fileNameInZip = header.fileName
                    lastModifiedFileTime = header.lastModifiedTimeEpoch
                    if (!header.isDirectory) {
                        isEncryptFiles = true
                        encryptionMethod = EncryptionMethod.AES
                        aesKeyStrength = AesKeyStrength.KEY_STRENGTH_256
                        compressionMethod = CompressionMethod.DEFLATE
                    }
                }
                if (header.isDirectory) {
                    out.addStream(java.io.ByteArrayInputStream(ByteArray(0)), params)
                } else {
                    src.getInputStream(header).use { input -> out.addStream(input, params) }
                }
            }
        } catch (e: ZipException) {
            target.delete()
            if (e.type == ZipException.Type.WRONG_PASSWORD) throw WrongPasswordException()
            throw e
        } finally {
            runCatching { src.close() }
            runCatching { out.close() }
        }
    }

    /** Writes [target]: the files of the protected [source] without a password. Throws [WrongPasswordException]. */
    fun unprotectZip(source: File, target: File, password: String) {
        target.delete()
        val src = ZipFile(source, password.toCharArray())
        try {
            java.util.zip.ZipOutputStream(target.outputStream().buffered()).use { zos ->
                for (header in src.fileHeaders) {
                    val entry = java.util.zip.ZipEntry(header.fileName)
                    entry.time = header.lastModifiedTimeEpoch
                    zos.putNextEntry(entry)
                    if (!header.isDirectory) src.getInputStream(header).use { it.copyTo(zos) }
                    zos.closeEntry()
                }
            }
        } catch (e: ZipException) {
            target.delete()
            if (e.type == ZipException.Type.WRONG_PASSWORD || e.message?.contains("password", ignoreCase = true) == true) throw WrongPasswordException()
            throw e
        } catch (e: Exception) {
            target.delete()
            // zip4j reports a wrong AES password as a broken stream in some versions.
            if (e.message?.contains("password", ignoreCase = true) == true || e.cause is ZipException) throw WrongPasswordException()
            throw e
        } finally {
            runCatching { src.close() }
        }
    }
}
