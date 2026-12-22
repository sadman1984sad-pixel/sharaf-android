package sy.sharaf.app

import android.content.Context
import android.provider.Settings
import android.util.Base64
import java.security.MessageDigest
import javax.crypto.Cipher
import javax.crypto.Mac
import javax.crypto.SecretKeyFactory
import javax.crypto.spec.IvParameterSpec
import javax.crypto.spec.SecretKeySpec
import javax.crypto.spec.PBEKeySpec

/** Compatibility encryption for Android 4.1/4.2 (API 16/17), without AndroidKeyStore. */
internal object LegacySecretCipher {
    private const val PREFIX = "legacy-v1:"
    private const val ITERATIONS = 12000
    private const val KEY_BITS = 384

    fun isLegacy(blob: String): Boolean = blob.startsWith(PREFIX)

    fun encrypt(context: Context, plaintext: ByteArray): String {
        val keys = deriveKeys(context)
        val iv = ByteArray(16).also { java.security.SecureRandom().nextBytes(it) }
        val cipher = Cipher.getInstance("AES/CBC/PKCS5Padding")
        cipher.init(Cipher.ENCRYPT_MODE, SecretKeySpec(keys.copyOfRange(0, 16), "AES"), IvParameterSpec(iv))
        val encrypted = cipher.doFinal(plaintext)
        val authenticated = iv + encrypted
        val mac = Mac.getInstance("HmacSHA256")
        mac.init(SecretKeySpec(keys.copyOfRange(16, 48), "HmacSHA256"))
        val tag = mac.doFinal(authenticated)
        return PREFIX + Base64.encodeToString(authenticated + tag, Base64.NO_WRAP)
    }

    fun decrypt(context: Context, blob: String): ByteArray {
        require(isLegacy(blob)) { "Unknown legacy secret format" }
        val payload = Base64.decode(blob.removePrefix(PREFIX), Base64.NO_WRAP)
        require(payload.size > 64) { "Legacy encrypted data is incomplete" }
        val authenticated = payload.copyOfRange(0, payload.size - 32)
        val tag = payload.copyOfRange(payload.size - 32, payload.size)
        val keys = deriveKeys(context)
        val mac = Mac.getInstance("HmacSHA256")
        mac.init(SecretKeySpec(keys.copyOfRange(16, 48), "HmacSHA256"))
        require(MessageDigest.isEqual(mac.doFinal(authenticated), tag)) { "Legacy encrypted data authentication failed" }
        val iv = authenticated.copyOfRange(0, 16)
        val encrypted = authenticated.copyOfRange(16, authenticated.size)
        val cipher = Cipher.getInstance("AES/CBC/PKCS5Padding")
        cipher.init(Cipher.DECRYPT_MODE, SecretKeySpec(keys.copyOfRange(0, 16), "AES"), IvParameterSpec(iv))
        return cipher.doFinal(encrypted)
    }

    private fun deriveKeys(context: Context): ByteArray {
        val androidId = Settings.Secure.getString(context.contentResolver, Settings.Secure.ANDROID_ID).orEmpty()
        val material = ("Sharaf legacy local secret storage|" + androidId + "|" + context.packageName).toCharArray()
        val spec = PBEKeySpec(material, "Sharaf-API16-compat-v1".toByteArray(Charsets.UTF_8), ITERATIONS, KEY_BITS)
        return try {
            SecretKeyFactory.getInstance("PBKDF2WithHmacSHA1").generateSecret(spec).encoded
        } finally {
            spec.clearPassword()
            material.fill('\u0000')
        }
    }
}
