package sy.sharaf.app

import android.content.Context
import android.security.KeyPairGeneratorSpec
import java.math.BigInteger
import java.security.KeyPairGenerator
import java.security.KeyStore
import java.security.MessageDigest
import java.security.SecureRandom
import java.security.spec.AlgorithmParameterSpec
import java.util.Calendar
import javax.crypto.Cipher
import javax.crypto.Mac
import javax.crypto.spec.IvParameterSpec
import javax.crypto.spec.SecretKeySpec
import javax.security.auth.x500.X500Principal

/** Loaded reflectively only on API 18+, so older Dalvik runtimes never resolve API-18 classes. */
object SecureStoreApi18 {
    private const val KEY_ALIAS = "sharaf_credential_rsa_api18"
    private const val RSA_TRANSFORMATION = "RSA/ECB/PKCS1Padding"
    private const val AES_TRANSFORMATION = "AES/CBC/PKCS5Padding"
    private const val HMAC_ALGORITHM = "HmacSHA256"
    private const val AES_KEY_SIZE = 16
    private const val HMAC_KEY_SIZE = 32
    private const val IV_SIZE = 16
    private const val MAC_SIZE = 32

    @JvmStatic
    fun encrypt(context: Context, plaintext: ByteArray): ByteArray {
        val random = SecureRandom()
        val keys = ByteArray(AES_KEY_SIZE + HMAC_KEY_SIZE)
        random.nextBytes(keys)
        val aesKey = keys.copyOfRange(0, AES_KEY_SIZE)
        val hmacKey = keys.copyOfRange(AES_KEY_SIZE, keys.size)
        val publicKey = getOrCreateKeyPair(context).public
        val rsa = Cipher.getInstance(RSA_TRANSFORMATION)
        rsa.init(Cipher.ENCRYPT_MODE, publicKey)
        val wrappedKeys = rsa.doFinal(keys)

        val iv = ByteArray(IV_SIZE)
        random.nextBytes(iv)
        val aes = Cipher.getInstance(AES_TRANSFORMATION)
        aes.init(Cipher.ENCRYPT_MODE, SecretKeySpec(aesKey, "AES"), IvParameterSpec(iv))
        val ciphertext = aes.doFinal(plaintext)
        val authenticated = wrappedKeys + iv + ciphertext
        val mac = Mac.getInstance(HMAC_ALGORITHM)
        mac.init(SecretKeySpec(hmacKey, HMAC_ALGORITHM))
        val tag = mac.doFinal(authenticated)

        val length = wrappedKeys.size
        val result = ByteArray(4 + wrappedKeys.size + iv.size + ciphertext.size + tag.size)
        result[0] = ((length ushr 24) and 0xff).toByte()
        result[1] = ((length ushr 16) and 0xff).toByte()
        result[2] = ((length ushr 8) and 0xff).toByte()
        result[3] = (length and 0xff).toByte()
        var offset = 4
        System.arraycopy(wrappedKeys, 0, result, offset, wrappedKeys.size); offset += wrappedKeys.size
        System.arraycopy(iv, 0, result, offset, iv.size); offset += iv.size
        System.arraycopy(ciphertext, 0, result, offset, ciphertext.size); offset += ciphertext.size
        System.arraycopy(tag, 0, result, offset, tag.size)
        return result
    }

    @JvmStatic
    fun decrypt(context: Context, blob: ByteArray): ByteArray {
        require(blob.size > 4 + IV_SIZE + MAC_SIZE) { "Encrypted data is incomplete" }
        val wrappedLength = ((blob[0].toInt() and 0xff) shl 24) or
            ((blob[1].toInt() and 0xff) shl 16) or
            ((blob[2].toInt() and 0xff) shl 8) or
            (blob[3].toInt() and 0xff)
        require(wrappedLength in 64..512 && blob.size > 4 + wrappedLength + IV_SIZE + MAC_SIZE) { "Encrypted key length is invalid" }
        var offset = 4
        val wrappedKeys = blob.copyOfRange(offset, offset + wrappedLength); offset += wrappedLength
        val iv = blob.copyOfRange(offset, offset + IV_SIZE); offset += IV_SIZE
        val ciphertext = blob.copyOfRange(offset, blob.size - MAC_SIZE)
        val tag = blob.copyOfRange(blob.size - MAC_SIZE, blob.size)

        val store = KeyStore.getInstance("AndroidKeyStore").apply { load(null) }
        val privateKey = store.getKey(KEY_ALIAS, null) as? java.security.PrivateKey
            ?: error("Keystore key not found")
        val rsa = Cipher.getInstance(RSA_TRANSFORMATION)
        rsa.init(Cipher.DECRYPT_MODE, privateKey)
        val keys = rsa.doFinal(wrappedKeys)
        require(keys.size == AES_KEY_SIZE + HMAC_KEY_SIZE) { "Invalid secret key bundle" }
        val aesKey = keys.copyOfRange(0, AES_KEY_SIZE)
        val hmacKey = keys.copyOfRange(AES_KEY_SIZE, keys.size)

        val mac = Mac.getInstance(HMAC_ALGORITHM)
        mac.init(SecretKeySpec(hmacKey, HMAC_ALGORITHM))
        val expected = mac.doFinal(wrappedKeys + iv + ciphertext)
        require(MessageDigest.isEqual(expected, tag)) { "Encrypted data authentication failed" }

        val aes = Cipher.getInstance(AES_TRANSFORMATION)
        aes.init(Cipher.DECRYPT_MODE, SecretKeySpec(aesKey, "AES"), IvParameterSpec(iv))
        return aes.doFinal(ciphertext)
    }

    private fun getOrCreateKeyPair(context: Context): java.security.KeyPair {
        val store = KeyStore.getInstance("AndroidKeyStore").apply { load(null) }
        val cert = store.getCertificate(KEY_ALIAS)
        if (cert != null) {
            val privateKey = store.getKey(KEY_ALIAS, null) as java.security.PrivateKey
            return java.security.KeyPair(cert.publicKey, privateKey)
        }
        val start = Calendar.getInstance()
        val end = Calendar.getInstance().apply { add(Calendar.YEAR, 30) }
        val spec = KeyPairGeneratorSpec.Builder(context)
            .setAlias(KEY_ALIAS)
            .setSubject(X500Principal("CN=Sharaf local credentials"))
            .setSerialNumber(BigInteger.ONE)
            .setStartDate(start.time)
            .setEndDate(end.time)
            .build()
        val generator = KeyPairGenerator.getInstance("RSA", "AndroidKeyStore")
        generator.initialize(spec as AlgorithmParameterSpec)
        return generator.generateKeyPair()
    }
}
