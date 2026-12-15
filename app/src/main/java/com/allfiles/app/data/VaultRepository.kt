package com.allfiles.app.data

import android.content.Context
import android.net.Uri
import android.security.keystore.KeyGenParameterSpec
import android.security.keystore.KeyProperties
import com.allfiles.app.files.FileTypeDetector
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.withContext
import java.io.DataInputStream
import java.io.DataOutputStream
import java.io.EOFException
import java.io.File
import java.io.InputStream
import java.io.OutputStream
import java.security.KeyStore
import java.util.UUID
import javax.crypto.Cipher
import javax.crypto.KeyGenerator
import javax.crypto.SecretKey
import javax.crypto.spec.GCMParameterSpec

/**
 * Encrypts files in pieces of [CHUNK] bytes with AES-256-GCM, so big files never have to fit in memory and any
 * change to the stored file is detected. Format: "AFV1", then for each piece: 1 byte "last piece" flag, 12-byte
 * nonce, 4-byte length, encrypted piece (with its 16-byte tag). The piece number and the flag are authenticated
 * too, so pieces can't be reordered, swapped or cut off without decryption failing.
 */
object VaultCrypto {
    private const val MAGIC = "AFV1"
    const val CHUNK = 1024 * 1024

    /** Returns the number of plain bytes written. */
    fun encrypt(key: SecretKey, input: InputStream, output: OutputStream): Long {
        val out = DataOutputStream(output)
        out.write(MAGIC.toByteArray())
        val buf = ByteArray(CHUNK)
        var index = 0
        var total = 0L
        var n = readFully(input, buf)
        while (true) {
            // Look ahead one byte so the last piece can be marked.
            val next = if (n == CHUNK) input.read() else -1
            val last = next < 0
            val cipher = Cipher.getInstance("AES/GCM/NoPadding")
            cipher.init(Cipher.ENCRYPT_MODE, key)
            cipher.updateAAD(aad(index, last))
            val sealed = cipher.doFinal(buf, 0, n)
            out.writeByte(if (last) 1 else 0)
            out.write(cipher.iv)
            out.writeInt(sealed.size)
            out.write(sealed)
            total += n
            if (last) break
            buf[0] = next.toByte()
            n = 1 + readFully(input, buf, 1)
            index++
        }
        out.flush()
        return total
    }

    fun decrypt(key: SecretKey, input: InputStream, output: OutputStream) {
        val inp = DataInputStream(input)
        val magic = ByteArray(4)
        inp.readFully(magic)
        require(String(magic) == MAGIC) { "not a vault file" }
        var index = 0
        while (true) {
            val flag = try { inp.readUnsignedByte() } catch (e: EOFException) { error("vault file cut off") }
            val last = flag == 1
            val iv = ByteArray(12)
            inp.readFully(iv)
            val len = inp.readInt()
            require(len in 16..(CHUNK + 16)) { "bad piece" }
            val sealed = ByteArray(len)
            inp.readFully(sealed)
            val cipher = Cipher.getInstance("AES/GCM/NoPadding")
            cipher.init(Cipher.DECRYPT_MODE, key, GCMParameterSpec(128, iv))
            cipher.updateAAD(aad(index, last))
            output.write(cipher.doFinal(sealed))
            if (last) break
            index++
        }
        output.flush()
    }

    private fun aad(index: Int, last: Boolean) = byteArrayOf(
        (index ushr 24).toByte(), (index ushr 16).toByte(), (index ushr 8).toByte(), index.toByte(), if (last) 1 else 0,
    )

    private fun readFully(input: InputStream, buf: ByteArray, from: Int = 0): Int {
        var off = from
        while (off < buf.size) {
            val r = input.read(buf, off, buf.size - off)
            if (r < 0) break
            off += r
        }
        return off - from
    }
}

/**
 * The secret folder. Files are kept encrypted in the app's private storage with a key that never leaves Android's
 * key store; the screen opens only after fingerprint / phone PIN. Files in it are never listed, searched,
 * suggested, sent to the AI, synced or uploaded unless the user opens one and chooses to.
 */
class VaultRepository(private val context: Context, private val dao: VaultDao) {
    private val dir = File(context.filesDir, "vault")

    /** Opened copies live here while a secret file is open, and are deleted (after saving changes back) right after. */
    val openDir = File(context.filesDir, "vault-open")

    fun observe(): Flow<List<VaultItem>> = dao.observe()

    private fun key(): SecretKey {
        val ks = KeyStore.getInstance("AndroidKeyStore").apply { load(null) }
        (ks.getKey(KEY_ALIAS, null) as? SecretKey)?.let { return it }
        val gen = KeyGenerator.getInstance(KeyProperties.KEY_ALGORITHM_AES, "AndroidKeyStore")
        gen.init(
            KeyGenParameterSpec.Builder(KEY_ALIAS, KeyProperties.PURPOSE_ENCRYPT or KeyProperties.PURPOSE_DECRYPT)
                .setBlockModes(KeyProperties.BLOCK_MODE_GCM)
                .setEncryptionPaddings(KeyProperties.ENCRYPTION_PADDING_NONE)
                .setKeySize(256)
                // Not tied to the screen lock on purpose: turning the lock off would destroy such a key, and with
                // it every file in the folder. The app asks for the fingerprint / PIN before showing the folder.
                .build(),
        )
        return gen.generateKey()
    }

    /** Copies a file into the secret folder, encrypted. Returns the new item's id. */
    suspend fun add(uri: Uri, name: String, mime: String?): Long = withContext(Dispatchers.IO) {
        dir.mkdirs()
        val target = File(dir, UUID.randomUUID().toString() + ".afv")
        val size = try {
            context.contentResolver.openInputStream(uri)!!.use { input -> target.outputStream().use { VaultCrypto.encrypt(key(), input, it) } }
        } catch (e: Exception) {
            target.delete(); throw e
        }
        val kind = FileTypeDetector.detect(name, mime, ByteArray(0)).kind
        dao.insert(VaultItem(name = name, mime = mime, kind = kind.name, size = size, addedAt = System.currentTimeMillis(), path = target.absolutePath))
    }

    /** Decrypts an item to a private file for opening. The caller must call [close] when done. */
    suspend fun open(item: VaultItem): File = withContext(Dispatchers.IO) {
        val folder = File(openDir, item.id.toString()).apply { deleteRecursively(); mkdirs() }
        val out = File(folder, item.name.replace(Regex("[\\\\/:*?\"<>|\\u0000]"), "_").ifBlank { "file" })
        File(item.path).inputStream().buffered().use { input -> out.outputStream().use { VaultCrypto.decrypt(key(), input, it) } }
        out
    }

    /**
     * Ends an open session: if the opened copy was changed, it's encrypted back into the folder (replacing the
     * old version only after the new one is complete), then the plain copy is deleted.
     */
    suspend fun close(itemId: Long, openedAt: Long) = withContext(Dispatchers.IO) {
        val folder = File(openDir, itemId.toString())
        val file = folder.listFiles()?.firstOrNull { it.isFile }
        val item = dao.get(itemId)
        if (file != null && item != null && file.lastModified() > openedAt) {
            val tmp = File(dir, UUID.randomUUID().toString() + ".tmp")
            val size = file.inputStream().use { input -> tmp.outputStream().use { VaultCrypto.encrypt(key(), input, it) } }
            // rename() replaces the old file in one step on Android, so there's never a moment without a copy.
            if (tmp.renameTo(File(item.path))) dao.updateSize(itemId, size) else tmp.delete()
        }
        folder.deleteRecursively()
    }

    /** Deletes any plain copies left behind (e.g. the app was closed while a secret file was open). */
    suspend fun closeAllOpen() = withContext(Dispatchers.IO) {
        openDir.listFiles()?.forEach { f -> f.name.toLongOrNull()?.let { close(it, Long.MAX_VALUE) } ?: f.deleteRecursively() }
    }

    /** Writes the plain file to [target] (taking it out of the folder when [remove]). */
    suspend fun export(item: VaultItem, target: Uri, remove: Boolean) = withContext(Dispatchers.IO) {
        context.contentResolver.openOutputStream(target, "wt")!!.use { out ->
            File(item.path).inputStream().buffered().use { VaultCrypto.decrypt(key(), it, out) }
        }
        if (remove) delete(item)
    }

    suspend fun rename(item: VaultItem, name: String) = dao.rename(item.id, name)

    suspend fun delete(item: VaultItem) = withContext(Dispatchers.IO) {
        val f = File(item.path)
        if (f.absolutePath.startsWith(dir.absolutePath)) f.delete()
        dao.delete(item.id)
    }

    companion object {
        private const val KEY_ALIAS = "allfiles_vault_v1"
    }
}
