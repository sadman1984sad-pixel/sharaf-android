package sy.sharaf.app

import android.content.Context
import android.os.Build
import android.util.Base64
import java.lang.reflect.Method

class LocalStorage(context: Context) {
    private val appContext = context.applicationContext
    private val prefs = appContext.getSharedPreferences("sharaf_private_data", Context.MODE_PRIVATE)
    private val secureSecrets = SecureSecretStorage(appContext, prefs)
    private val savedSecrets get() = secureSecrets.read()

    fun loadSettings(): AppSettings {
        val allSecrets = savedSecrets
        val legacy = OperatorCredentials(
            pin = allSecrets["pin"].orEmpty(),
            binCode = allSecrets["bin"].orEmpty(),
            distributorCode = allSecrets["distributor"].orEmpty(),
            distributorPassword = allSecrets["password"].orEmpty()
        )
        val storedByOperator = linkedMapOf<String, OperatorCredentials>()
        allSecrets.keys.filter { it.startsWith("operator.") }.forEach { secretKey ->
            val parts = secretKey.split(".")
            if (parts.size == 3) {
                val key = parts[1]
                val current = storedByOperator[key] ?: OperatorCredentials()
                storedByOperator[key] = when (parts[2]) {
                    "pin" -> current.copy(pin = allSecrets[secretKey].orEmpty())
                    "bin" -> current.copy(binCode = allSecrets[secretKey].orEmpty())
                    "distributor" -> current.copy(distributorCode = allSecrets[secretKey].orEmpty())
                    "password" -> current.copy(distributorPassword = allSecrets[secretKey].orEmpty())
                    "serviceB" -> current.copy(serviceB = allSecrets[secretKey].orEmpty())
                    "serviceC" -> current.copy(serviceC = allSecrets[secretKey].orEmpty())
                    "serviceD" -> current.copy(serviceD = allSecrets[secretKey].orEmpty())
                    "serviceE" -> current.copy(serviceE = allSecrets[secretKey].orEmpty())
                    else -> current
                }
            }
        }
        // Older versions used one shared set of credentials. Preserve it for both carriers on upgrade.
        val migrated = if (storedByOperator.isEmpty() &&
            listOf(legacy.pin, legacy.binCode, legacy.distributorCode, legacy.distributorPassword).any { it.isNotBlank() }) {
            mapOf("mtn" to legacy, "syriatel" to legacy)
        } else storedByOperator

        return AppSettings(
            syriatelTemplate = prefs.getString("syriatel_tpl", "") ?: "",
            mtnTemplate = prefs.getString("mtn_tpl", "") ?: "",
            // Legacy shared fields are intentionally cleared after migration into operator-specific entries.
            pin = "",
            binCode = "",
            distributorCode = "",
            distributorPassword = "",
            operatorCredentials = migrated,
            usdRate = prefs.getString("usd_rate", "0")?.toDoubleOrNull()?.takeIf { it.isFinite() && it >= 0.0 } ?: 0.0,
            profitType = prefs.getString("profit_type", "PERCENT") ?: "PERCENT",
            profitValue = prefs.getString("profit_value", "5")?.toDoubleOrNull()?.takeIf { it.isFinite() && it >= 0.0 } ?: 5.0,
            roundingStep = prefs.getInt("rounding_step", 1).coerceIn(0, 100000),
            syriatelSimId = prefs.getString("syriatel_sim_id", "") ?: "",
            mtnSimId = prefs.getString("mtn_sim_id", "") ?: ""
        )
    }

    fun saveSettings(s: AppSettings): Boolean {
        val generalSaved = prefs.edit()
            .putString("syriatel_tpl", s.syriatelTemplate)
            .putString("mtn_tpl", s.mtnTemplate)
            .putString("usd_rate", s.usdRate.toString())
            .putString("profit_type", s.profitType)
            .putString("profit_value", s.profitValue.toString())
            .putInt("rounding_step", s.roundingStep)
            .putString("syriatel_sim_id", s.syriatelSimId)
            .putString("mtn_sim_id", s.mtnSimId)
            .commit()
        val secrets = linkedMapOf(
            "pin" to s.pin,
            "bin" to s.binCode,
            "distributor" to s.distributorCode,
            "password" to s.distributorPassword
        )
        s.operatorCredentials.forEach { (operatorKey, credentials) ->
            val safeKey = operatorKey.takeIf { it.matches(Regex("[a-z][a-z0-9_-]{1,30}")) } ?: return@forEach
            secrets["operator.$safeKey.pin"] = credentials.pin
            secrets["operator.$safeKey.bin"] = credentials.binCode
            secrets["operator.$safeKey.distributor"] = credentials.distributorCode
            secrets["operator.$safeKey.password"] = credentials.distributorPassword
            secrets["operator.$safeKey.serviceB"] = credentials.serviceB
            secrets["operator.$safeKey.serviceC"] = credentials.serviceC
            secrets["operator.$safeKey.serviceD"] = credentials.serviceD
            secrets["operator.$safeKey.serviceE"] = credentials.serviceE
        }
        val secretSaved = secureSecrets.write(secrets)
        return generalSaved && secretSaved
    }

    fun loadCatalogJson(): String = prefs.getString("catalog_json", null) ?: DEFAULT_CATALOG_JSON
    fun saveCatalogJson(json: String): Boolean = prefs.edit().putString("catalog_json", json).commit()
    fun resetCatalogJson() { prefs.edit().remove("catalog_json").commit() }
    fun loadCatalogLastCheck(): Long = prefs.getLong("catalog_last_check", 0L)
    fun saveCatalogLastCheck(timestamp: Long) { prefs.edit().putLong("catalog_last_check", timestamp).commit() }
    fun loadCatalogLastUpdate(): Long = prefs.getLong("catalog_last_update", 0L)
    fun saveCatalogLastUpdate(timestamp: Long) { prefs.edit().putLong("catalog_last_update", timestamp).commit() }
    fun loadRecords(): List<TransferRecord> = deserializeRecords(prefs.getString("transfer_records", "") ?: "")
    fun saveRecords(records: List<TransferRecord>) {
        prefs.edit().putString("transfer_records", serializeRecords(records)).apply()
    }
}

/**
 * API 18+ Android Keystore RSA key protects a random AES/HMAC key bundle.
 * The ciphertext is AES-CBC encrypted and authenticated with HMAC-SHA256.
 * On Android 4.1/4.2 (API 16/17) the app deliberately does not persist secrets
 * rather than storing PINs or distributor credentials in plain text.
 */
private class SecureSecretStorage(
    private val context: Context,
    private val prefs: android.content.SharedPreferences
) {
    private val prefKey = "secure_secrets_blob_api18_v1"

    fun read(): Map<String, String> {
        val blob = prefs.getString(prefKey, null) ?: return emptyMap()
        return runCatching {
            val plain = if (LegacySecretCipher.isLegacy(blob)) {
                LegacySecretCipher.decrypt(context, blob)
            } else {
                if (Build.VERSION.SDK_INT < 18) return emptyMap()
                invokeApi18("decrypt", Base64.decode(blob, Base64.NO_WRAP)) as ByteArray
            }
            val json = org.json.JSONObject(String(plain, Charsets.UTF_8))
            val values = linkedMapOf<String, String>()
            val keys = json.keys()
            while (keys.hasNext()) {
                val key = keys.next()
                values[key] = json.optString(key)
            }
            values
        }.getOrElse {
            // Keep the encrypted blob for diagnosis/recovery instead of deleting it on a transient Keystore error.
            emptyMap()
        }
    }

    fun write(secrets: Map<String, String>): Boolean {
        if (secrets.values.all { it.isBlank() }) {
            return prefs.edit().remove(prefKey).commit()
        }
        return runCatching {
            val json = org.json.JSONObject().apply { secrets.forEach { (key, value) -> put(key, value) } }.toString()
            val plaintext = json.toByteArray(Charsets.UTF_8)
            val stored = if (Build.VERSION.SDK_INT < 18) {
                LegacySecretCipher.encrypt(context, plaintext)
            } else {
                val encrypted = invokeApi18("encrypt", plaintext) as ByteArray
                Base64.encodeToString(encrypted, Base64.NO_WRAP)
            }
            prefs.edit().putString(prefKey, stored).commit()
        }.getOrDefault(false)
    }

    private fun invokeApi18(methodName: String, payload: ByteArray): Any {
        val clazz = Class.forName("sy.sharaf.app.SecureStoreApi18")
        val method: Method = clazz.getMethod(methodName, Context::class.java, ByteArray::class.java)
        return method.invoke(null, context, payload)
    }
}
