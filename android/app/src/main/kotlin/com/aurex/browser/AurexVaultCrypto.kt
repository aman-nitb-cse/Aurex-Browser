package com.aurex.browser

import android.content.Context
import android.media.MediaDataSource
import android.net.Uri
import android.security.keystore.KeyGenParameterSpec
import android.security.keystore.KeyProperties
import androidx.annotation.OptIn
import androidx.media3.common.C
import androidx.media3.common.util.UnstableApi
import androidx.media3.datasource.BaseDataSource
import androidx.media3.datasource.DataSpec
import java.io.ByteArrayOutputStream
import java.io.EOFException
import java.io.File
import java.io.IOException
import java.io.InputStream
import java.io.OutputStream
import java.io.RandomAccessFile
import java.security.KeyStore
import java.security.SecureRandom
import javax.crypto.Cipher
import javax.crypto.KeyGenerator
import javax.crypto.SecretKey
import javax.crypto.spec.GCMParameterSpec
import javax.crypto.spec.IvParameterSpec
import javax.crypto.spec.SecretKeySpec

/**
 * Hardware-backed AES-256 Private Video Vault Crypto Engine (`AXM1` format):
 * - Master 256-bit DEK is generated via SecureRandom and wrapped by an Android Keystore
 *   AES-256-GCM key (`aurex_private_video_vault_kek_v1`). Both Keystore entry and
 *   `filesDir/.aurex_pv` are automatically destroyed when the app is uninstalled.
 * - Media files use `AXM1` envelope: 4B magic + 4B version + 16B random IV + AES-256-CTR stream.
 *   Supports O(1) random-access seeking for instant ExoPlayer playback & MediaDataSource thumbnails
 *   with ZERO plaintext temp files ever written to disk.
 * - Vault metadata index uses AES-256-GCM authenticated encryption.
 */
object AurexVaultCrypto {
    private const val KEYSTORE_PROVIDER = "AndroidKeyStore"
    private const val KEK_ALIAS = "aurex_private_video_vault_kek_v1"
    private const val VAULT_ROOT_DIR = ".aurex_pv"
    private const val WRAPPED_KEY_FILE = ".vk"
    const val HEADER_SIZE = 24
    private val MAGIC = byteArrayOf(0x41, 0x58, 0x4D, 0x31) // "AXM1"
    private val rng = SecureRandom()
    private val keyLock = Any()

    @Volatile
    private var cachedDek: SecretKeySpec? = null

    fun vaultRootDir(ctx: Context): File {
        val d = File(ctx.applicationContext.filesDir, VAULT_ROOT_DIR)
        if (!d.exists()) d.mkdirs()
        val nomedia = File(d, ".nomedia")
        if (!nomedia.exists()) runCatching { nomedia.createNewFile() }
        return d
    }

    fun isEncryptedVaultFile(file: File): Boolean {
        if (!file.isFile || file.length() < HEADER_SIZE) return false
        return runCatching {
            RandomAccessFile(file, "r").use { raf ->
                val head = ByteArray(4)
                val n = raf.read(head)
                n == 4 && head[0] == MAGIC[0] && head[1] == MAGIC[1] &&
                    head[2] == MAGIC[2] && head[3] == MAGIC[3]
            }
        }.getOrDefault(false)
    }

    private fun getOrCreateKek(): SecretKey {
        val ks = KeyStore.getInstance(KEYSTORE_PROVIDER).apply { load(null) }
        (ks.getKey(KEK_ALIAS, null) as? SecretKey)?.let { return it }
        val gen = KeyGenerator.getInstance(KeyProperties.KEY_ALGORITHM_AES, KEYSTORE_PROVIDER)
        val spec = KeyGenParameterSpec.Builder(
            KEK_ALIAS,
            KeyProperties.PURPOSE_ENCRYPT or KeyProperties.PURPOSE_DECRYPT
        )
            .setBlockModes(KeyProperties.BLOCK_MODE_GCM)
            .setEncryptionPaddings(KeyProperties.ENCRYPTION_PADDING_NONE)
            .setKeySize(256)
            .setRandomizedEncryptionRequired(true)
            .build()
        gen.init(spec)
        return gen.generateKey()
    }

    fun getOrCreateDek(ctx: Context): SecretKeySpec {
        cachedDek?.let { return it }
        synchronized(keyLock) {
            cachedDek?.let { return it }
            val dir = vaultRootDir(ctx)
            val keyFile = File(dir, WRAPPED_KEY_FILE)
            val kek = getOrCreateKek()
            if (keyFile.isFile && keyFile.length() > 16) {
                val decoded = runCatching {
                    val raw = keyFile.readBytes()
                    val iv = raw.copyOfRange(0, 12)
                    val ct = raw.copyOfRange(12, raw.size)
                    val c = Cipher.getInstance("AES/GCM/NoPadding")
                    c.init(Cipher.DECRYPT_MODE, kek, GCMParameterSpec(128, iv))
                    val dekBytes = c.doFinal(ct)
                    if (dekBytes.size == 32) SecretKeySpec(dekBytes, "AES") else null
                }.getOrNull()
                if (decoded != null) {
                    cachedDek = decoded
                    return decoded
                }
            }
            val dekBytes = ByteArray(32)
            rng.nextBytes(dekBytes)
            val c = Cipher.getInstance("AES/GCM/NoPadding")
            c.init(Cipher.ENCRYPT_MODE, kek)
            val iv = c.iv
            val ct = c.doFinal(dekBytes)
            val out = ByteArray(iv.size + ct.size)
            System.arraycopy(iv, 0, out, 0, iv.size)
            System.arraycopy(ct, 0, out, iv.size, ct.size)
            val tmp = File(dir, "$WRAPPED_KEY_FILE.tmp")
            tmp.writeBytes(out)
            if (!tmp.renameTo(keyFile)) {
                keyFile.writeBytes(out)
                runCatching { tmp.delete() }
            }
            val spec = SecretKeySpec(dekBytes, "AES")
            cachedDek = spec
            return spec
        }
    }

    /** Encrypts small metadata bytes (e.g. vault index JSON) using AES-256-GCM. */
    fun encryptMeta(ctx: Context, plain: ByteArray): ByteArray {
        val dek = getOrCreateDek(ctx)
        val iv = ByteArray(12).also { rng.nextBytes(it) }
        val c = Cipher.getInstance("AES/GCM/NoPadding")
        c.init(Cipher.ENCRYPT_MODE, dek, GCMParameterSpec(128, iv))
        val ct = c.doFinal(plain)
        val out = ByteArray(4 + 12 + ct.size)
        System.arraycopy(MAGIC, 0, out, 0, 4)
        System.arraycopy(iv, 0, out, 4, 12)
        System.arraycopy(ct, 0, out, 16, ct.size)
        return out
    }

    /** Decrypts AES-256-GCM metadata bytes. Returns null if invalid or tampered. */
    fun decryptMeta(ctx: Context, raw: ByteArray): ByteArray? {
        if (raw.size < 32) return null
        if (raw[0] != MAGIC[0] || raw[1] != MAGIC[1] || raw[2] != MAGIC[2] || raw[3] != MAGIC[3]) {
            return null
        }
        return runCatching {
            val dek = getOrCreateDek(ctx)
            val iv = raw.copyOfRange(4, 16)
            val ct = raw.copyOfRange(16, raw.size)
            val c = Cipher.getInstance("AES/GCM/NoPadding")
            c.init(Cipher.DECRYPT_MODE, dek, GCMParameterSpec(128, iv))
            c.doFinal(ct)
        }.getOrNull()
    }

    /**
     * Encrypts [input] stream into [destFile] atomically using `AXM1` (AES-256-CTR).
     * Returns plaintext byte length on success, or -1L on failure.
     */
    fun encryptStreamToFile(ctx: Context, input: InputStream, destFile: File): Long {
        val dek = getOrCreateDek(ctx)
        val iv = ByteArray(16).also { rng.nextBytes(it) }
        val cipher = Cipher.getInstance("AES/CTR/NoPadding")
        cipher.init(Cipher.ENCRYPT_MODE, dek, IvParameterSpec(iv))

        val tmp = File(destFile.parentFile, "${destFile.name}.tmp")
        var totalPlain = 0L
        return try {
            tmp.outputStream().buffered(128 * 1024).use { out ->
                // 24-byte AXM1 header: magic (4B) + version (4B) + iv (16B)
                out.write(MAGIC)
                out.write(byteArrayOf(0, 0, 0, 1))
                out.write(iv)
                val inBuf = ByteArray(128 * 1024)
                while (true) {
                    val n = input.read(inBuf)
                    if (n <= 0) break
                    val enc = cipher.update(inBuf, 0, n)
                    if (enc != null && enc.isNotEmpty()) out.write(enc)
                    totalPlain += n
                }
                val fin = cipher.doFinal()
                if (fin != null && fin.isNotEmpty()) out.write(fin)
                out.flush()
            }
            if (totalPlain <= 0L) {
                runCatching { tmp.delete() }
                return -1L
            }
            if (destFile.exists()) runCatching { destFile.delete() }
            if (!tmp.renameTo(destFile)) {
                tmp.copyTo(destFile, overwrite = true)
                runCatching { tmp.delete() }
            }
            totalPlain
        } catch (_: Throwable) {
            runCatching { tmp.delete() }
            -1L
        }
    }

    /**
     * Decrypts an `AXM1` file (or copies a legacy unencrypted file) directly into [output].
     */
    fun decryptFileToStream(ctx: Context, srcFile: File, output: OutputStream): Boolean {
        if (!srcFile.isFile) return false
        return runCatching {
            srcFile.inputStream().buffered(128 * 1024).use { inp ->
                val head = ByteArray(HEADER_SIZE)
                var read = 0
                while (read < HEADER_SIZE) {
                    val n = inp.read(head, read, HEADER_SIZE - read)
                    if (n <= 0) break
                    read += n
                }
                val isAxm1 = read == HEADER_SIZE &&
                    head[0] == MAGIC[0] && head[1] == MAGIC[1] &&
                    head[2] == MAGIC[2] && head[3] == MAGIC[3]
                if (!isAxm1) {
                    // Legacy unencrypted file fallback
                    if (read > 0) output.write(head, 0, read)
                    val buf = ByteArray(128 * 1024)
                    while (true) {
                        val n = inp.read(buf)
                        if (n <= 0) break
                        output.write(buf, 0, n)
                    }
                    output.flush()
                    return@runCatching true
                }
                val iv = head.copyOfRange(8, 24)
                val dek = getOrCreateDek(ctx)
                val cipher = Cipher.getInstance("AES/CTR/NoPadding")
                cipher.init(Cipher.DECRYPT_MODE, dek, IvParameterSpec(iv))
                val buf = ByteArray(128 * 1024)
                while (true) {
                    val n = inp.read(buf)
                    if (n <= 0) break
                    val dec = cipher.update(buf, 0, n)
                    if (dec != null && dec.isNotEmpty()) output.write(dec)
                }
                val fin = cipher.doFinal()
                if (fin != null && fin.isNotEmpty()) output.write(fin)
                output.flush()
                true
            }
        }.getOrDefault(false)
    }

    /** Computes `iv + blockOffset` as a 128-bit big-endian unsigned counter for AES-CTR seeking. */
    fun addCounter(baseIv: ByteArray, blockOffset: Long): ByteArray {
        val out = baseIv.copyOf(16)
        var carry = blockOffset
        var i = 15
        while (i >= 0 && carry != 0L) {
            val sum = (out[i].toInt() and 0xFF) + (carry and 0xFFL)
            out[i] = (sum and 0xFFL).toByte()
            carry = (carry ushr 8) + (sum ushr 8)
            i--
        }
        return out
    }

    /** Creates an in-memory [MediaDataSource] for extracting thumbnails/metadata without temp files. */
    fun openMediaDataSource(ctx: Context, file: File): MediaDataSource {
        return AurexVaultMediaDataSource(ctx.applicationContext, file)
    }

    /** Plaintext byte length of an `AXM1` file (or raw file size for legacy files). */
    fun plainSizeBytes(file: File): Long {
        if (!file.isFile) return 0L
        return if (isEncryptedVaultFile(file)) {
            (file.length() - HEADER_SIZE).coerceAtLeast(0L)
        } else {
            file.length()
        }
    }
}

/**
 * Zero-temp-file Media3 ExoPlayer [DataSource] for `AXM1` AES-256-CTR encrypted vault videos.
 * Supports instant O(1) arbitrary byte-offset seeking for smooth 4K scrubbing.
 */
@OptIn(UnstableApi::class)
class AurexVaultDataSource(private val appContext: Context) : BaseDataSource(/* isNetwork= */ false) {
    private var uri: Uri? = null
    private var raf: RandomAccessFile? = null
    private var cipher: Cipher? = null
    private var encrypted: Boolean = false
    private var bytesRemaining: Long = 0L
    private var opened: Boolean = false
    private val readScratch = ByteArray(64 * 1024)

    override fun open(dataSpec: DataSpec): Long {
        val targetUri = dataSpec.uri
        uri = targetUri
        transferInitializing(dataSpec)
        val path = targetUri.path ?: throw IOException("Missing vault file path")
        val file = File(path)
        if (!file.isFile) throw IOException("Vault file not found: $path")

        val fileHandle = RandomAccessFile(file, "r")
        raf = fileHandle
        val fileLen = fileHandle.length()
        var plainLen = fileLen
        var dataStart = 0L
        var iv: ByteArray? = null

        if (fileLen >= AurexVaultCrypto.HEADER_SIZE) {
            val head = ByteArray(AurexVaultCrypto.HEADER_SIZE)
            fileHandle.seek(0L)
            val n = fileHandle.read(head)
            if (n == AurexVaultCrypto.HEADER_SIZE &&
                head[0] == 0x41.toByte() && head[1] == 0x58.toByte() &&
                head[2] == 0x4D.toByte() && head[3] == 0x31.toByte()
            ) {
                encrypted = true
                dataStart = AurexVaultCrypto.HEADER_SIZE.toLong()
                plainLen = (fileLen - dataStart).coerceAtLeast(0L)
                iv = head.copyOfRange(8, 24)
            }
        }

        val pos = dataSpec.position
        if (pos > plainLen) {
            close()
            throw EOFException("Position $pos exceeds vault length $plainLen")
        }

        if (encrypted && iv != null) {
            val blockIndex = pos ushr 4
            val inBlockOffset = (pos and 0xFL).toInt()
            val shiftedIv = AurexVaultCrypto.addCounter(iv, blockIndex)
            val dek = AurexVaultCrypto.getOrCreateDek(appContext)
            val c = Cipher.getInstance("AES/CTR/NoPadding")
            c.init(Cipher.DECRYPT_MODE, dek, IvParameterSpec(shiftedIv))
            fileHandle.seek(dataStart + (blockIndex shl 4))
            if (inBlockOffset > 0) {
                val skipBuf = ByteArray(inBlockOffset)
                var skipped = 0
                while (skipped < inBlockOffset) {
                    val r = fileHandle.read(skipBuf, skipped, inBlockOffset - skipped)
                    if (r <= 0) break
                    skipped += r
                }
                if (skipped > 0) c.update(skipBuf, 0, skipped)
            }
            cipher = c
        } else {
            encrypted = false
            cipher = null
            fileHandle.seek(pos)
        }

        bytesRemaining = if (dataSpec.length != C.LENGTH_UNSET.toLong()) {
            minOf(dataSpec.length, plainLen - pos)
        } else {
            plainLen - pos
        }
        opened = true
        transferStarted(dataSpec)
        return bytesRemaining
    }

    override fun read(buffer: ByteArray, offset: Int, length: Int): Int {
        if (length == 0) return 0
        if (bytesRemaining == 0L) return C.RESULT_END_OF_INPUT
        val fileHandle = raf ?: return C.RESULT_END_OF_INPUT
        val toRead = minOf(length.toLong(), bytesRemaining).toInt()
        if (!encrypted) {
            val n = fileHandle.read(buffer, offset, toRead)
            if (n <= 0) return C.RESULT_END_OF_INPUT
            bytesRemaining -= n
            bytesTransferred(n)
            return n
        }
        val chunk = minOf(toRead, readScratch.size)
        val n = fileHandle.read(readScratch, 0, chunk)
        if (n <= 0) return C.RESULT_END_OF_INPUT
        val c = cipher ?: return C.RESULT_END_OF_INPUT
        val dec = c.update(readScratch, 0, n, buffer, offset)
        bytesRemaining -= dec
        bytesTransferred(dec)
        return dec
    }

    override fun getUri(): Uri? = uri

    override fun close() {
        uri = null
        cipher = null
        encrypted = false
        try {
            raf?.close()
        } catch (_: Throwable) {
        } finally {
            raf = null
            if (opened) {
                opened = false
                transferEnded()
            }
        }
    }
}

/**
 * In-memory [MediaDataSource] for [android.media.MediaMetadataRetriever] so vault thumbnails
 * and duration/resolution probes work directly on encrypted `AXM1` files with zero temp files.
 */
class AurexVaultMediaDataSource(
    private val appContext: Context,
    private val file: File
) : MediaDataSource() {
    private val raf = RandomAccessFile(file, "r")
    private val iv: ByteArray?
    private val encrypted: Boolean
    private val plainLength: Long
    private val lock = Any()

    init {
        val len = raf.length()
        if (len >= AurexVaultCrypto.HEADER_SIZE) {
            val head = ByteArray(AurexVaultCrypto.HEADER_SIZE)
            raf.seek(0L)
            val n = raf.read(head)
            if (n == AurexVaultCrypto.HEADER_SIZE &&
                head[0] == 0x41.toByte() && head[1] == 0x58.toByte() &&
                head[2] == 0x4D.toByte() && head[3] == 0x31.toByte()
            ) {
                encrypted = true
                iv = head.copyOfRange(8, 24)
                plainLength = (len - AurexVaultCrypto.HEADER_SIZE).coerceAtLeast(0L)
            } else {
                encrypted = false
                iv = null
                plainLength = len
            }
        } else {
            encrypted = false
            iv = null
            plainLength = len
        }
    }

    override fun getSize(): Long = plainLength

    override fun readAt(position: Long, buffer: ByteArray, offset: Int, size: Int): Int {
        if (size <= 0) return 0
        if (position >= plainLength) return -1
        synchronized(lock) {
            val toRead = minOf(size.toLong(), plainLength - position).toInt()
            if (!encrypted || iv == null) {
                raf.seek(position)
                return raf.read(buffer, offset, toRead)
            }
            val blockIndex = position ushr 4
            val inBlockOffset = (position and 0xFL).toInt()
            val shiftedIv = AurexVaultCrypto.addCounter(iv, blockIndex)
            val dek = AurexVaultCrypto.getOrCreateDek(appContext)
            val c = Cipher.getInstance("AES/CTR/NoPadding")
            c.init(Cipher.DECRYPT_MODE, dek, IvParameterSpec(shiftedIv))
            raf.seek(AurexVaultCrypto.HEADER_SIZE.toLong() + (blockIndex shl 4))
            val totalRaw = inBlockOffset + toRead
            val rawBuf = ByteArray(totalRaw)
            var got = 0
            while (got < totalRaw) {
                val r = raf.read(rawBuf, got, totalRaw - got)
                if (r <= 0) break
                got += r
            }
            if (got <= inBlockOffset) return -1
            val dec = c.update(rawBuf, 0, got) ?: return -1
            val avail = (dec.size - inBlockOffset).coerceAtMost(toRead)
            if (avail <= 0) return -1
            System.arraycopy(dec, inBlockOffset, buffer, offset, avail)
            return avail
        }
    }

    override fun close() {
        synchronized(lock) {
            runCatching { raf.close() }
        }
    }
}
