package com.tribackup.app.backup

import java.io.DataInputStream
import java.io.DataOutputStream
import java.io.EOFException
import java.io.IOException
import java.io.InputStream
import java.io.OutputStream
import java.nio.ByteBuffer
import java.security.MessageDigest
import java.security.SecureRandom
import java.util.concurrent.ConcurrentHashMap
import javax.crypto.Cipher
import javax.crypto.SecretKey
import javax.crypto.SecretKeyFactory
import javax.crypto.spec.GCMParameterSpec
import javax.crypto.spec.PBEKeySpec
import javax.crypto.spec.SecretKeySpec

/**
 * Streaming encryption for backup archives.
 *
 * File layout:
 *   "TBE1" | salt[16] | iterations:int | noncePrefix[8]
 *   then chunks: final:byte | len:int | AES-256-GCM(ciphertext+tag)[len]
 * Nonce = noncePrefix || chunkIndex:int. The final flag is the GCM AAD, so truncating
 * or reordering chunks fails authentication. Chunking keeps memory use flat; a single
 * GCM stream would buffer the whole file during decryption on Android.
 */
object BackupCrypto {
    private const val MAGIC = 0x54424531 // "TBE1"
    private const val CHUNK = 64 * 1024
    private const val ITERATIONS = 150_000
    private val random = SecureRandom()
    private val keyCache = ConcurrentHashMap<String, SecretKey>()

    private fun derive(password: CharArray, salt: ByteArray, iterations: Int): SecretKey {
        val cacheKey = MessageDigest.getInstance("SHA-256").run {
            update(String(password).toByteArray()); update(salt); update(iterations.toString().toByteArray())
            digest().joinToString("") { "%02x".format(it) }
        }
        return keyCache.getOrPut(cacheKey) {
            val spec = PBEKeySpec(password, salt, iterations, 256)
            val raw = SecretKeyFactory.getInstance("PBKDF2WithHmacSHA256").generateSecret(spec).encoded
            SecretKeySpec(raw, "AES")
        }
    }

    /** One per backup run, so the slow key derivation happens once. */
    class Session(password: CharArray) {
        private val salt = ByteArray(16).also { random.nextBytes(it) }
        private val key = derive(password, salt, ITERATIONS)
        fun encrypt(out: OutputStream): OutputStream = EncryptingStream(out, key, salt, ITERATIONS)
    }

    fun decrypt(input: InputStream, password: CharArray): InputStream {
        val din = DataInputStream(input)
        if (din.readInt() != MAGIC) throw IOException("Not an encrypted TriBackup file")
        val salt = ByteArray(16).also { din.readFully(it) }
        val iterations = din.readInt()
        val prefix = ByteArray(8).also { din.readFully(it) }
        return DecryptingStream(din, derive(password, salt, iterations), prefix)
    }

    private fun nonce(prefix: ByteArray, index: Int): ByteArray =
        ByteBuffer.allocate(12).put(prefix).putInt(index).array()

    private class EncryptingStream(
        out: OutputStream, private val key: SecretKey, salt: ByteArray, iterations: Int,
    ) : OutputStream() {
        private val dout = DataOutputStream(out)
        private val prefix = ByteArray(8).also { random.nextBytes(it) }
        private val buf = ByteArray(CHUNK)
        private var fill = 0
        private var index = 0
        private var closed = false
        private val cipher = Cipher.getInstance("AES/GCM/NoPadding")

        init {
            dout.writeInt(MAGIC); dout.write(salt); dout.writeInt(iterations); dout.write(prefix)
        }

        private fun emit(final: Boolean) {
            val flag = if (final) 1 else 0
            cipher.init(Cipher.ENCRYPT_MODE, key, GCMParameterSpec(128, nonce(prefix, index++)))
            cipher.updateAAD(byteArrayOf(flag.toByte()))
            val ct = cipher.doFinal(buf, 0, fill)
            dout.writeByte(flag); dout.writeInt(ct.size); dout.write(ct)
            fill = 0
        }

        override fun write(b: Int) {
            if (fill == CHUNK) emit(false)
            buf[fill++] = b.toByte()
        }

        override fun write(b: ByteArray, off: Int, len: Int) {
            var o = off
            var remaining = len
            while (remaining > 0) {
                if (fill == CHUNK) emit(false)
                val n = minOf(remaining, CHUNK - fill)
                System.arraycopy(b, o, buf, fill, n)
                fill += n; o += n; remaining -= n
            }
        }

        override fun flush() = dout.flush()

        override fun close() {
            if (closed) return
            closed = true
            emit(true)
            dout.close()
        }
    }

    private class DecryptingStream(
        private val din: DataInputStream, private val key: SecretKey, private val prefix: ByteArray,
    ) : InputStream() {
        private var buf = ByteArray(0)
        private var pos = 0
        private var index = 0
        private var finished = false
        private val cipher = Cipher.getInstance("AES/GCM/NoPadding")

        private fun next(): Boolean {
            if (finished) return false
            val flag = try {
                din.readByte().toInt()
            } catch (_: EOFException) {
                throw IOException("Encrypted file is truncated")
            }
            val len = din.readInt()
            if (len < 16 || len > CHUNK + 16) throw IOException("Corrupt encrypted chunk")
            val ct = ByteArray(len).also { din.readFully(it) }
            cipher.init(Cipher.DECRYPT_MODE, key, GCMParameterSpec(128, nonce(prefix, index++)))
            cipher.updateAAD(byteArrayOf(flag.toByte()))
            buf = try {
                cipher.doFinal(ct)
            } catch (e: Exception) {
                throw IOException("Wrong password or corrupted backup", e)
            }
            pos = 0
            if (flag == 1) finished = true
            return true
        }

        override fun read(): Int {
            while (pos >= buf.size) if (!next()) return -1
            return buf[pos++].toInt() and 0xff
        }

        override fun read(b: ByteArray, off: Int, len: Int): Int {
            if (len == 0) return 0
            while (pos >= buf.size) if (!next()) return -1
            val n = minOf(len, buf.size - pos)
            System.arraycopy(buf, pos, b, off, n)
            pos += n
            return n
        }

        override fun close() = din.close()
    }
}
