package app.kipimo.data

import app.kipimo.core.LockPolicy
import android.security.keystore.KeyGenParameterSpec
import android.security.keystore.KeyProperties
import android.util.Base64
import java.io.ByteArrayOutputStream
import java.security.KeyStore
import java.security.SecureRandom
import java.util.zip.Deflater
import java.util.zip.Inflater
import javax.crypto.Cipher
import javax.crypto.KeyGenerator
import javax.crypto.SecretKey
import javax.crypto.SecretKeyFactory
import javax.crypto.spec.GCMParameterSpec
import javax.crypto.spec.PBEKeySpec
import javax.crypto.spec.SecretKeySpec

object Crypt {
    private val rnd = SecureRandom()
    fun random(n: Int): ByteArray = ByteArray(n).also { rnd.nextBytes(it) }
    fun b64(b: ByteArray): String = Base64.encodeToString(b, Base64.NO_WRAP)
    fun unb64(s: String): ByteArray = Base64.decode(s, Base64.NO_WRAP)
    fun b64u(b: ByteArray): String = Base64.encodeToString(b, Base64.NO_WRAP or Base64.NO_PADDING or Base64.URL_SAFE)
    fun unb64u(s: String): ByteArray = Base64.decode(s, Base64.NO_WRAP or Base64.URL_SAFE)

    fun pbkdf2(pw: CharArray, salt: ByteArray, iters: Int, bits: Int = 256): ByteArray =
        SecretKeyFactory.getInstance("PBKDF2WithHmacSHA256").generateSecret(PBEKeySpec(pw, salt, iters, bits)).encoded

    fun gcmSeal(key: ByteArray, plain: ByteArray): ByteArray {
        val iv = random(12); val c = Cipher.getInstance("AES/GCM/NoPadding"); c.init(Cipher.ENCRYPT_MODE, SecretKeySpec(key, "AES"), GCMParameterSpec(128, iv))
        return iv + c.doFinal(plain)
    }
    fun gcmOpen(key: ByteArray, blob: ByteArray): ByteArray {
        val c = Cipher.getInstance("AES/GCM/NoPadding"); c.init(Cipher.DECRYPT_MODE, SecretKeySpec(key, "AES"), GCMParameterSpec(128, blob.copyOfRange(0, 12)))
        return c.doFinal(blob, 12, blob.size - 12)
    }

    // ---- Transfer / backup file, byte-compatible with the prototype: "KP" 0x01 flags | salt16 | iv12 | AES-GCM(deflate-raw?(json)), key = PBKDF2-SHA256 150k ----
    private const val ITER = 150_000
    private fun deflate(b: ByteArray): ByteArray { val d = Deflater(Deflater.DEFAULT_COMPRESSION, true); d.setInput(b); d.finish(); val o = ByteArrayOutputStream(); val buf = ByteArray(4096); while (!d.finished()) o.write(buf, 0, d.deflate(buf)); d.end(); return o.toByteArray() }
    private fun inflate(b: ByteArray): ByteArray { val d = Inflater(true); d.setInput(b); val o = ByteArrayOutputStream(); val buf = ByteArray(4096); while (!d.finished()) { val n = d.inflate(buf); if (n == 0 && (d.needsInput() || d.needsDictionary())) break; o.write(buf, 0, n) }; d.end(); return o.toByteArray() }

    fun pack(json: String, pw: String): ByteArray {
        var raw = json.toByteArray(Charsets.UTF_8); var fl = 0
        val z = deflate(raw); if (z.size < raw.size) { raw = z; fl = 1 }
        val salt = random(16); val iv = random(12)
        val key = pbkdf2(pw.toCharArray(), salt, ITER)
        val c = Cipher.getInstance("AES/GCM/NoPadding"); c.init(Cipher.ENCRYPT_MODE, SecretKeySpec(key, "AES"), GCMParameterSpec(128, iv))
        val ct = c.doFinal(raw)
        return byteArrayOf(0x4B, 0x50, 1, fl.toByte()) + salt + iv + ct
    }
    fun unpack(b: ByteArray, pw: String): String {
        if (b.size < 50 || b[0] != 0x4B.toByte() || b[1] != 0x50.toByte() || b[2] != 1.toByte()) throw IllegalArgumentException("format")
        val key = pbkdf2(pw.toCharArray(), b.copyOfRange(4, 20), ITER)
        val c = Cipher.getInstance("AES/GCM/NoPadding"); c.init(Cipher.DECRYPT_MODE, SecretKeySpec(key, "AES"), GCMParameterSpec(128, b.copyOfRange(20, 32)))
        var raw = c.doFinal(b, 32, b.size - 32)
        if (b[3].toInt() and 1 == 1) raw = inflate(raw)
        return String(raw, Charsets.UTF_8)
    }
    fun textOf(b: ByteArray) = "KIPIMO1:" + b64(b)
    fun bytesOf(t: String) = unb64(t.trim().removePrefix("KIPIMO1:"))
    fun code(): String { val a = "ABCDEFGHJKLMNPQRSTUVWXYZ23456789"; val r = random(16); return (0 until 4).joinToString("-") { g -> (0 until 4).map { a[(r[g * 4 + it].toInt() and 0xFF) % 32] }.joinToString("") } }

    // ---- Android Keystore wrapper for the on-disk state ----
    private const val KS_ALIAS = "kipimo_state_v1"
    private fun ksKey(): SecretKey? = try {
        val ks = KeyStore.getInstance("AndroidKeyStore"); ks.load(null)
        (ks.getKey(KS_ALIAS, null) as SecretKey?) ?: run {
            val kg = KeyGenerator.getInstance(KeyProperties.KEY_ALGORITHM_AES, "AndroidKeyStore")
            kg.init(KeyGenParameterSpec.Builder(KS_ALIAS, KeyProperties.PURPOSE_ENCRYPT or KeyProperties.PURPOSE_DECRYPT).setBlockModes(KeyProperties.BLOCK_MODE_GCM)
                .setEncryptionPaddings(KeyProperties.ENCRYPTION_PADDING_NONE).setKeySize(256).build())
            kg.generateKey()
        }
    } catch (e: Exception) { null }

    /** Returns "K1" + iv + ciphertext when the Keystore is usable, otherwise "P0" + plaintext (very old or broken devices). */
    fun sealLocal(plain: ByteArray): ByteArray {
        val k = ksKey() ?: return byteArrayOf('P'.code.toByte(), '0'.code.toByte()) + plain
        return try { val c = Cipher.getInstance("AES/GCM/NoPadding"); c.init(Cipher.ENCRYPT_MODE, k); byteArrayOf('K'.code.toByte(), '1'.code.toByte()) + c.iv + c.doFinal(plain) }
        catch (e: Exception) { byteArrayOf('P'.code.toByte(), '0'.code.toByte()) + plain }
    }
    fun openLocal(b: ByteArray): ByteArray {
        if (b.size < 2) throw IllegalArgumentException("short")
        if (b[0] == 'P'.code.toByte()) return b.copyOfRange(2, b.size)
        val k = ksKey() ?: throw IllegalStateException("keystore key missing")
        val c = Cipher.getInstance("AES/GCM/NoPadding"); c.init(Cipher.DECRYPT_MODE, k, GCMParameterSpec(128, b.copyOfRange(2, 14)))
        return c.doFinal(b, 14, b.size - 14)
    }

    // ---- PIN: PBKDF2 with a random salt, stored as "salt$hash" ----
    fun hashPin(pin: String): String { val s = random(16); return b64(s) + "$" + b64(pbkdf2(pin.toCharArray(), s, 50_000)) }
    fun checkPin(pin: String, stored: String): Boolean {
        return try {
            val p = stored.split("$"); if (p.size != 2) return false
            val h = pbkdf2(pin.toCharArray(), unb64(p[0]), 50_000); val w = unb64(p[1])
            java.security.MessageDigest.isEqual(h, w)
        } catch (_: IllegalArgumentException) { false }
    }

    // ---- recovery word: same construction as the PIN, compared in normalised form ----
    fun hashWord(w: String): String { val s = random(16); return b64(s) + "$" + b64(pbkdf2(LockPolicy.normWord(w).toCharArray(), s, 100_000)) }
    fun checkWord(w: String, stored: String): Boolean {
        return try {
            val p = stored.split("$"); if (p.size != 2) return false
            val h = pbkdf2(LockPolicy.normWord(w).toCharArray(), unb64(p[0]), 100_000)
            java.security.MessageDigest.isEqual(h, unb64(p[1]))
        } catch (_: IllegalArgumentException) { false }
    }
}
