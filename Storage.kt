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

    fun loadSettings(): AppSettings = AppSettings(
        syriatelTemplate = prefs.getString("syriatel_tpl", "") ?: "",
        mtnTemplate = prefs.getString("mtn_tpl", "") ?: "",
        pin = savedSecrets["pin"].orEmpty(),
        binCode = savedSecrets["bin"].orEmpty(),
        distributorCode = savedSecrets["distributor"].orEmpty(),
        distributorPassword = savedSecrets["password"].orEmpty(),
        usdRate = prefs.getString("usd_rate", "0")?.toDoubleOrNull()?.takeIf { it.isFinite() && it >= 0.0 } ?: 0.0,
        profitType = prefs.getString("profit_type", "PERCENT") ?: "PERCENT",
        profitValue = prefs.getString("profit_value", "5")?.toDoubleOrNull()?.takeIf { it.isFinite() && it >= 0.0 } ?: 5.0,
        roundingStep = prefs.getInt("rounding_step", 1).coerceIn(0, 100000),
        syriatelSimId = prefs.getString("syriatel_sim_id", "") ?: "",
        mtnSimId = prefs.getString("mtn_sim_id", "") ?: ""
    )

    fun saveSettings(s: AppSettings): Boolean {
        prefs.edit()
            .putString("syriatel_tpl", s.syriatelTemplate)
            .putString("mtn_tpl", s.mtnTemplate)
            .putString("usd_rate", s.usdRate.toString())
            .putString("profit_type", s.profitType)
            .putString("profit_value", s.profitValue.toString())
            .putInt("rounding_step", s.roundingStep)
            .putString("syriatel_sim_id", s.syriatelSimId)
            .putString("mtn_sim_id", s.mtnSimId)
            .apply()
        return secureSecrets.write(mapOf(
            "pin" to s.pin,
            "bin" to s.binCode,
            "distributor" to s.distributorCode,
            "password" to s.distributorPassword
        ))
    }

    fun loadCatalogJson(): String = prefs.getString("catalog_json", null) ?: DEFAULT_CATALOG_JSON
    fun saveCatalogJson(json: String) { prefs.edit().putString("catalog_json", json).apply() }
    fun resetCatalogJson() { prefs.edit().remove("catalog_json").apply() }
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
        if (Build.VERSION.SDK_INT < 18) return emptyMap()
        return runCatching {
            val plain = invokeApi18("decrypt", Base64.decode(blob, Base64.NO_WRAP)) as ByteArray
            val json = org.json.JSONObject(String(plain, Charsets.UTF_8))
            mapOf(
                "pin" to json.optString("pin"),
                "bin" to json.optString("bin"),
                "distributor" to json.optString("distributor"),
                "password" to json.optString("password")
            )
        }.getOrElse {
            prefs.edit().remove(prefKey).apply()
            emptyMap()
        }
    }

    fun write(secrets: Map<String, String>): Boolean {
        if (secrets.values.all { it.isBlank() }) {
            prefs.edit().remove(prefKey).apply()
            return true
        }
        if (Build.VERSION.SDK_INT < 18) return false
        return runCatching {
            val json = org.json.JSONObject().apply { secrets.forEach { (key, value) -> put(key, value) } }.toString()
            val encrypted = invokeApi18("encrypt", json.toByteArray(Charsets.UTF_8)) as ByteArray
            prefs.edit().putString(prefKey, Base64.encodeToString(encrypted, Base64.NO_WRAP)).apply()
        }.onFailure {
            prefs.edit().remove(prefKey).apply()
        }.isSuccess
    }

    private fun invokeApi18(methodName: String, payload: ByteArray): Any {
        val clazz = Class.forName("sy.sharaf.app.SecureStoreApi18")
        val method: Method = clazz.getMethod(methodName, Context::class.java, ByteArray::class.java)
        return method.invoke(null, context, payload)
    }
}
