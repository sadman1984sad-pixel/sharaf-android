package sy.sharaf.app

import org.json.JSONObject
import java.io.ByteArrayOutputStream
import java.security.MessageDigest
import java.security.SecureRandom
import javax.crypto.Cipher
import javax.crypto.Mac
import javax.crypto.SecretKeyFactory
import javax.crypto.spec.IvParameterSpec
import javax.crypto.spec.PBEKeySpec
import javax.crypto.spec.SecretKeySpec

/** Password-protected portable backup envelope. Uses only JCA APIs available on old Android. */
object BackupCrypto {
    private const val FORMAT = "SHARAF_ENCRYPTED_BACKUP"
    private const val ITERATIONS = 120000
    private const val SALT_BYTES = 16
    private const val IV_BYTES = 16
    private const val AES_KEY_BYTES = 16
    private const val HMAC_KEY_BYTES = 32
    private const val MIN_PASSWORD_LENGTH = 8
    private const val B64 = "ABCDEFGHIJKLMNOPQRSTUVWXYZabcdefghijklmnopqrstuvwxyz0123456789+/"

    fun encrypt(plainText: String, password: String): String {
        require(password.length >= MIN_PASSWORD_LENGTH) { "كلمة مرور النسخة يجب ألا تقل عن 8 أحرف" }
        val salt = ByteArray(SALT_BYTES).also { SecureRandom().nextBytes(it) }
        val iv = ByteArray(IV_BYTES).also { SecureRandom().nextBytes(it) }
        val keyBytes = deriveKey(password, salt)
        val aesKey = keyBytes.copyOfRange(0, AES_KEY_BYTES)
        val hmacKey = keyBytes.copyOfRange(AES_KEY_BYTES, AES_KEY_BYTES + HMAC_KEY_BYTES)
        val cipher = Cipher.getInstance("AES/CBC/PKCS5Padding")
        cipher.init(Cipher.ENCRYPT_MODE, SecretKeySpec(aesKey, "AES"), IvParameterSpec(iv))
        val encrypted = cipher.doFinal(plainText.toByteArray(Charsets.UTF_8))
        val authenticated = salt + iv + encrypted
        val mac = Mac.getInstance("HmacSHA256")
        mac.init(SecretKeySpec(hmacKey, "HmacSHA256"))
        val tag = mac.doFinal(authenticated)
        return JSONObject().apply {
            put("format", FORMAT)
            put("version", 1)
            put("iterations", ITERATIONS)
            put("salt", encode64(salt))
            put("iv", encode64(iv))
            put("data", encode64(encrypted))
            put("mac", encode64(tag))
        }.toString()
    }

    fun decrypt(envelope: String, password: String): String {
        require(password.length >= MIN_PASSWORD_LENGTH) { "كلمة مرور النسخة غير صحيحة" }
        val root = JSONObject(envelope)
        require(root.optString("format") == FORMAT && root.optInt("version") == 1) {
            "ملف النسخة الاحتياطية غير معروف أو غير مدعوم"
        }
        val iterations = root.optInt("iterations", -1)
        require(iterations in 50000..500000) { "إعداد تشفير النسخة غير صالح" }
        val salt = decode64(root.getString("salt"))
        val iv = decode64(root.getString("iv"))
        val encrypted = decode64(root.getString("data"))
        val suppliedMac = decode64(root.getString("mac"))
        require(salt.size == SALT_BYTES && iv.size == IV_BYTES && encrypted.isNotEmpty() &&
            encrypted.size % 16 == 0 && suppliedMac.size == 32) {
            "ملف النسخة الاحتياطية تالف أو غير مكتمل"
        }
        val keyBytes = deriveKey(password, salt, iterations)
        val aesKey = keyBytes.copyOfRange(0, AES_KEY_BYTES)
        val hmacKey = keyBytes.copyOfRange(AES_KEY_BYTES, AES_KEY_BYTES + HMAC_KEY_BYTES)
        val authenticated = salt + iv + encrypted
        val mac = Mac.getInstance("HmacSHA256")
        mac.init(SecretKeySpec(hmacKey, "HmacSHA256"))
        val expectedMac = mac.doFinal(authenticated)
        require(MessageDigest.isEqual(expectedMac, suppliedMac)) {
            "كلمة المرور غير صحيحة أو ملف النسخة تعرض للتعديل"
        }
        val cipher = Cipher.getInstance("AES/CBC/PKCS5Padding")
        cipher.init(Cipher.DECRYPT_MODE, SecretKeySpec(aesKey, "AES"), IvParameterSpec(iv))
        return String(cipher.doFinal(encrypted), Charsets.UTF_8)
    }

    private fun deriveKey(password: String, salt: ByteArray, iterations: Int = ITERATIONS): ByteArray {
        val spec = PBEKeySpec(password.toCharArray(), salt, iterations, (AES_KEY_BYTES + HMAC_KEY_BYTES) * 8)
        return try {
            SecretKeyFactory.getInstance("PBKDF2WithHmacSHA1").generateSecret(spec).encoded
        } finally {
            spec.clearPassword()
        }
    }

    private fun encode64(bytes: ByteArray): String {
        val out = StringBuilder(((bytes.size + 2) / 3) * 4)
        var i = 0
        while (i < bytes.size) {
            val a = bytes[i].toInt() and 0xff
            val hasB = i + 1 < bytes.size
            val hasC = i + 2 < bytes.size
            val b = if (hasB) bytes[i + 1].toInt() and 0xff else 0
            val c = if (hasC) bytes[i + 2].toInt() and 0xff else 0
            out.append(B64[a ushr 2])
            out.append(B64[((a and 3) shl 4) or (b ushr 4)])
            out.append(if (hasB) B64[((b and 15) shl 2) or (c ushr 6)] else '=')
            out.append(if (hasC) B64[c and 63] else '=')
            i += 3
        }
        return out.toString()
    }

    private fun decode64(value: String): ByteArray {
        val clean = value.filterNot { it.isWhitespace() }
        require(clean.isNotEmpty() && clean.length % 4 == 0) { "ترميز النسخة غير صالح" }
        val out = ByteArrayOutputStream(clean.length * 3 / 4)
        var i = 0
        while (i < clean.length) {
            val c0 = B64.indexOf(clean[i])
            val c1 = B64.indexOf(clean[i + 1])
            val c2 = if (clean[i + 2] == '=') 0 else B64.indexOf(clean[i + 2])
            val c3 = if (clean[i + 3] == '=') 0 else B64.indexOf(clean[i + 3])
            require(c0 >= 0 && c1 >= 0 && c2 >= 0 && c3 >= 0) { "ترميز النسخة غير صالح" }
            val block = (c0 shl 18) or (c1 shl 12) or (c2 shl 6) or c3
            out.write((block ushr 16) and 0xff)
            if (clean[i + 2] != '=') out.write((block ushr 8) and 0xff)
            if (clean[i + 3] != '=') out.write(block and 0xff)
            i += 4
        }
        return out.toByteArray()
    }
}
