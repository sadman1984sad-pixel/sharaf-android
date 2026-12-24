package sy.sharaf.app

import android.content.Context
import android.os.Build
import android.util.Base64
import org.json.JSONArray
import org.json.JSONObject
import java.lang.reflect.Method
import java.security.MessageDigest
import java.security.SecureRandom
import javax.crypto.Cipher
import javax.crypto.Mac
import javax.crypto.spec.IvParameterSpec
import javax.crypto.spec.SecretKeySpec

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
                    "balanceQueryCode" -> current.copy(balanceQueryCode = allSecrets[secretKey].orEmpty())
                    else -> current
                }
            }
        }
        // Older versions used one shared set of credentials. Preserve it for both carriers on upgrade.
        val migrated = if (storedByOperator.isEmpty() &&
            listOf(legacy.pin, legacy.binCode, legacy.distributorCode, legacy.distributorPassword).any { it.isNotBlank() }) {
            mapOf("mtn" to legacy, "syriatel" to legacy)
        } else storedByOperator

        val legacyProfitType = prefs.getString("profit_type", "PERCENT") ?: "PERCENT"
        val legacyProfitValue = prefs.getString("profit_value", "5")?.toDoubleOrNull()
            ?.takeIf { it.isFinite() && it >= 0.0 } ?: 5.0
        val migratedProfitPercent = if (legacyProfitType == "PERCENT") legacyProfitValue else 5.0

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
            useExchangeRate = prefs.getBoolean("use_exchange_rate", false),
            profitType = "PERCENT",
            profitValue = migratedProfitPercent,
            mtnProfitPercent = prefs.getString("mtn_profit_percent", null)?.toDoubleOrNull()
                ?.takeIf { it.isFinite() && it in 0.0..1000.0 } ?: migratedProfitPercent,
            syriatelProfitPercent = prefs.getString("syriatel_profit_percent", null)?.toDoubleOrNull()
                ?.takeIf { it.isFinite() && it in 0.0..1000.0 } ?: migratedProfitPercent,
            roundingStep = prefs.getInt("rounding_step", 1).coerceIn(0, 100000),
            syriatelSimId = prefs.getString("syriatel_sim_id", "") ?: "",
            mtnSimId = prefs.getString("mtn_sim_id", "") ?: "",
            balanceRefreshMinutes = prefs.getInt("balance_refresh_minutes", 60).coerceIn(15, 1440),
            balanceAutoRefreshEnabled = prefs.getBoolean("balance_auto_refresh_enabled", false),
            mtnMinimumBalance = prefs.getString("mtn_minimum_balance", "")?.toDoubleOrNull()
                ?.takeIf { it.isFinite() && it >= 0.0 },
            syriatelMinimumBalance = prefs.getString("syriatel_minimum_balance", "")?.toDoubleOrNull()
                ?.takeIf { it.isFinite() && it >= 0.0 },
            darkMode = prefs.getBoolean("dark_mode", true),
            silentMode = prefs.getBoolean("silent_mode", false),
            autoFillDenomination = prefs.getBoolean("auto_fill_denomination", true)
        )
    }

    fun isLegacySecretStorageEnabled(): Boolean =
        prefs.getBoolean("legacy_secret_storage_enabled", false)

    fun enableLegacySecretStorage(): Boolean =
        prefs.edit().putBoolean("legacy_secret_storage_enabled", true).commit()

    fun saveSettings(s: AppSettings): Boolean {
        val generalSaved = prefs.edit()
            .putString("syriatel_tpl", s.syriatelTemplate)
            .putString("mtn_tpl", s.mtnTemplate)
            .putString("usd_rate", s.usdRate.toString())
            .putBoolean("use_exchange_rate", s.useExchangeRate)
            .putString("profit_type", "PERCENT")
            .putString("profit_value", s.mtnProfitPercent.toString())
            .putString("mtn_profit_percent", s.mtnProfitPercent.toString())
            .putString("syriatel_profit_percent", s.syriatelProfitPercent.toString())
            .putInt("rounding_step", s.roundingStep)
            .putString("syriatel_sim_id", s.syriatelSimId)
            .putString("mtn_sim_id", s.mtnSimId)
            .putInt("balance_refresh_minutes", s.balanceRefreshMinutes.coerceIn(15, 1440))
            .putBoolean("balance_auto_refresh_enabled", s.balanceAutoRefreshEnabled)
            .putString("mtn_minimum_balance", s.mtnMinimumBalance?.toString() ?: "")
            .putString("syriatel_minimum_balance", s.syriatelMinimumBalance?.toString() ?: "")
            .putBoolean("dark_mode", s.darkMode)
            .putBoolean("silent_mode", s.silentMode)
            .putBoolean("auto_fill_denomination", s.autoFillDenomination)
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
            secrets["operator.$safeKey.balanceQueryCode"] = credentials.balanceQueryCode
        }
        val secretSaved = secureSecrets.write(secrets)
        return generalSaved && secretSaved
    }

    fun loadCatalogJson(): String = prefs.getString("catalog_json", null) ?: DEFAULT_CATALOG_JSON
    fun saveCatalogJson(json: String): Boolean {
        val saved = prefs.edit().putString("catalog_json", json).commit()
        return saved && loadCatalogJson() == json
    }
    fun resetCatalogJson() { prefs.edit().remove("catalog_json").commit() }
    fun loadCatalogLastCheck(): Long = prefs.getLong("catalog_last_check", 0L)
    fun saveCatalogLastCheck(timestamp: Long) { prefs.edit().putLong("catalog_last_check", timestamp).commit() }
    fun loadCatalogLastUpdate(): Long = prefs.getLong("catalog_last_update", 0L)
    fun saveCatalogLastUpdate(timestamp: Long) { prefs.edit().putLong("catalog_last_update", timestamp).commit() }
    fun loadRecords(): List<TransferRecord> = deserializeRecords(prefs.getString("transfer_records", "") ?: "")
    fun saveRecords(records: List<TransferRecord>) {
        prefs.edit().putString("transfer_records", serializeRecords(records)).commit()
    }

    fun loadCustomers(): List<Customer> = deserializeCustomers(prefs.getString("customers_json", "[]") ?: "[]")
    fun saveCustomers(customers: List<Customer>): Boolean {
        val json = serializeCustomers(customers)
        val saved = prefs.edit().putString("customers_json", json).commit()
        return saved && loadCustomers() == deserializeCustomers(json)
    }

    fun loadBalanceSnapshot(operatorKey: String): BalanceSnapshot {
        return BalanceSnapshot(
            operatorKey = operatorKey,
            responseText = prefs.getString("balance.$operatorKey.response", "") ?: "",
            amount = prefs.getString("balance.$operatorKey.amount", "")?.toDoubleOrNull(),
            updatedAt = prefs.getLong("balance.$operatorKey.updated_at", 0L),
            error = prefs.getString("balance.$operatorKey.error", "") ?: ""
        )
    }

    fun saveBalanceSnapshot(snapshot: BalanceSnapshot): Boolean {
        val merged = mergeBalanceSnapshot(loadBalanceSnapshot(snapshot.operatorKey), snapshot)
        return prefs.edit()
            .putString("balance.${merged.operatorKey}.response", merged.responseText)
            .putString("balance.${merged.operatorKey}.amount", merged.amount?.toString() ?: "")
            .putLong("balance.${merged.operatorKey}.updated_at", merged.updatedAt)
            .putString("balance.${merged.operatorKey}.error", merged.error)
            .commit()
    }

    /** Returns true once when a balance enters the alert zone; suppresses repeated alerts until recovered. */
    fun shouldNotifyBalanceThreshold(operatorKey: String, amount: Double, minimumBalance: Double?): Boolean {
        require(operatorKey in setOf(OperatorType.MTN.key, OperatorType.SYRIATEL.key))
        val activeKey = "balance_alert_active.$operatorKey"
        val thresholdKey = "balance_alert_threshold.$operatorKey"
        if (minimumBalance == null) {
            prefs.edit().putBoolean(activeKey, false).remove(thresholdKey).commit()
            return false
        }
        if (!minimumBalance.isFinite() || minimumBalance < 0.0 ||
            !amount.isFinite() || amount < 0.0) return false

        val wasActive = prefs.getBoolean(activeKey, false)
        val previousThreshold = prefs.getString(thresholdKey, "")?.toDoubleOrNull()

        if (amount > minimumBalance) {
            prefs.edit()
                .putBoolean(activeKey, false)
                .putString(thresholdKey, minimumBalance.toString())
                .commit()
            return false
        }

        val shouldNotify = shouldEmitBalanceThresholdAlert(
            amount, minimumBalance, wasActive, previousThreshold
        )
        if (shouldNotify) {
            prefs.edit()
                .putBoolean(activeKey, true)
                .putString(thresholdKey, minimumBalance.toString())
                .commit()
        }
        return shouldNotify
    }

    fun loadBalanceAlerts(): List<BalanceAlert> =
        deserializeBalanceAlerts(prefs.getString("balance_alerts_json", "[]") ?: "[]")

    fun appendBalanceAlert(alert: BalanceAlert): Boolean {
        val updated = (listOf(alert) + loadBalanceAlerts())
            .distinctBy { it.id }
            .sortedByDescending { it.timestamp }
            .take(100)
        val json = serializeBalanceAlerts(updated)
        val saved = prefs.edit().putString("balance_alerts_json", json).commit()
        return saved && loadBalanceAlerts() == updated
    }

    fun loadBalanceChecks(): List<BalanceCheckRecord> =
        deserializeBalanceChecks(prefs.getString("balance_checks_json", "[]") ?: "[]")

    fun appendBalanceCheck(record: BalanceCheckRecord): Boolean {
        val updated = (listOf(record) + loadBalanceChecks())
            .distinctBy { it.id }
            .sortedByDescending { it.checkedAt }
            .take(200)
        val json = serializeBalanceChecks(updated)
        val saved = prefs.edit().putString("balance_checks_json", json).commit()
        return saved && loadBalanceChecks() == updated
    }


    /**
     * Full portable backup payload. Credentials are deliberately included only here
     * so the caller can encrypt the file with a password before writing it outside
     * the app's private storage.
     */
    fun exportBackupPayload(): String {
        val current = loadSettings()
        val settingsJson = JSONObject().apply {
            put("syriatelTemplate", current.syriatelTemplate)
            put("mtnTemplate", current.mtnTemplate)
            put("pin", current.pin)
            put("binCode", current.binCode)
            put("distributorCode", current.distributorCode)
            put("distributorPassword", current.distributorPassword)
            put("usdRate", current.usdRate)
            put("useExchangeRate", current.useExchangeRate)
            put("profitType", current.profitType)
            put("profitValue", current.profitValue)
            put("mtnProfitPercent", current.mtnProfitPercent)
            put("syriatelProfitPercent", current.syriatelProfitPercent)
            put("roundingStep", current.roundingStep)
            put("syriatelSimId", current.syriatelSimId)
            put("mtnSimId", current.mtnSimId)
            put("balanceRefreshMinutes", current.balanceRefreshMinutes)
            put("balanceAutoRefreshEnabled", current.balanceAutoRefreshEnabled)
            put("mtnMinimumBalance", current.mtnMinimumBalance ?: JSONObject.NULL)
            put("syriatelMinimumBalance", current.syriatelMinimumBalance ?: JSONObject.NULL)
            put("darkMode", current.darkMode)
            put("silentMode", current.silentMode)
            put("autoFillDenomination", current.autoFillDenomination)
            val credentials = JSONObject()
            current.operatorCredentials.forEach { (key, value) ->
                credentials.put(key, JSONObject().apply {
                    put("pin", value.pin)
                    put("binCode", value.binCode)
                    put("distributorCode", value.distributorCode)
                    put("distributorPassword", value.distributorPassword)
                    put("serviceB", value.serviceB)
                    put("serviceC", value.serviceC)
                    put("serviceD", value.serviceD)
                    put("serviceE", value.serviceE)
                    put("balanceQueryCode", value.balanceQueryCode)
                })
            }
            put("operatorCredentials", credentials)
        }
        val balances = JSONObject()
        listOf(OperatorType.MTN.key, OperatorType.SYRIATEL.key).forEach { key ->
            val snapshot = loadBalanceSnapshot(key)
            balances.put(key, JSONObject().apply {
                put("responseText", snapshot.responseText)
                put("amount", snapshot.amount ?: JSONObject.NULL)
                put("updatedAt", snapshot.updatedAt)
                put("error", snapshot.error)
            })
        }
        val alertStates = JSONObject()
        listOf(OperatorType.MTN.key, OperatorType.SYRIATEL.key).forEach { key ->
            alertStates.put(key, JSONObject().apply {
                put("active", prefs.getBoolean("balance_alert_active.$key", false))
                put("threshold", prefs.getString("balance_alert_threshold.$key", null) ?: JSONObject.NULL)
            })
        }
        return JSONObject().apply {
            put("format", "SHARAF_BACKUP")
            put("schemaVersion", 1)
            put("createdAt", System.currentTimeMillis())
            put("settings", settingsJson)
            put("catalogJson", loadCatalogJson())
            put("catalogLastCheck", loadCatalogLastCheck())
            put("catalogLastUpdate", loadCatalogLastUpdate())
            put("customers", org.json.JSONArray(serializeCustomers(loadCustomers())))
            put("records", org.json.JSONArray(serializeRecords(loadRecords())))
            put("balances", balances)
            put("balanceChecks", org.json.JSONArray(serializeBalanceChecks(loadBalanceChecks())))
            put("balanceAlerts", org.json.JSONArray(serializeBalanceAlerts(loadBalanceAlerts())))
            put("balanceAlertStates", alertStates)
        }.toString()
    }

    /** Validates a whole backup before changing local data, then re-encrypts secrets
     * with this installation's own Android Keystore key.
     */
    fun restoreBackupPayload(payload: String): Boolean = runCatching {
        val root = JSONObject(payload)
        require(root.optString("format") == "SHARAF_BACKUP") { "هذا الملف ليس نسخة احتياطية من شرف" }
        require(root.optInt("schemaVersion", -1) == 1) { "إصدار النسخة الاحتياطية غير مدعوم" }

        val settingsObject = root.getJSONObject("settings")
        fun optionalNumber(key: String): Double? {
            if (!settingsObject.has(key) || settingsObject.isNull(key)) return null
            return settingsObject.optDouble(key, Double.NaN).takeIf { it.isFinite() && it >= 0.0 }
                ?: throw IllegalArgumentException("قيمة إعداد غير صالحة: $key")
        }
        val credentialsObject = settingsObject.optJSONObject("operatorCredentials") ?: JSONObject()
        val credentials = linkedMapOf<String, OperatorCredentials>()
        val credentialKeys = credentialsObject.keys()
        while (credentialKeys.hasNext()) {
            val key = credentialKeys.next()
            require(key.matches(Regex("[a-z][a-z0-9_-]{1,30}"))) { "رمز شركة غير صالح في النسخة" }
            val item = credentialsObject.getJSONObject(key)
            credentials[key] = OperatorCredentials(
                pin = item.optString("pin", ""),
                binCode = item.optString("binCode", ""),
                distributorCode = item.optString("distributorCode", ""),
                distributorPassword = item.optString("distributorPassword", ""),
                serviceB = item.optString("serviceB", ""),
                serviceC = item.optString("serviceC", ""),
                serviceD = item.optString("serviceD", ""),
                serviceE = item.optString("serviceE", ""),
                balanceQueryCode = item.optString("balanceQueryCode", "")
            )
        }
        val settings = AppSettings(
            syriatelTemplate = settingsObject.optString("syriatelTemplate", ""),
            mtnTemplate = settingsObject.optString("mtnTemplate", ""),
            pin = settingsObject.optString("pin", ""),
            binCode = settingsObject.optString("binCode", ""),
            distributorCode = settingsObject.optString("distributorCode", ""),
            distributorPassword = settingsObject.optString("distributorPassword", ""),
            operatorCredentials = credentials,
            usdRate = settingsObject.optDouble("usdRate", 0.0),
            useExchangeRate = settingsObject.optBoolean("useExchangeRate", false),
            profitType = settingsObject.optString("profitType", "PERCENT"),
            profitValue = settingsObject.optDouble("profitValue", 5.0),
            mtnProfitPercent = settingsObject.optDouble("mtnProfitPercent", 5.0),
            syriatelProfitPercent = settingsObject.optDouble("syriatelProfitPercent", 5.0),
            roundingStep = settingsObject.optInt("roundingStep", 1).coerceIn(0, 100000),
            syriatelSimId = settingsObject.optString("syriatelSimId", ""),
            mtnSimId = settingsObject.optString("mtnSimId", ""),
            balanceRefreshMinutes = settingsObject.optInt("balanceRefreshMinutes", 60).coerceIn(15, 1440),
            balanceAutoRefreshEnabled = settingsObject.optBoolean("balanceAutoRefreshEnabled", false),
            mtnMinimumBalance = optionalNumber("mtnMinimumBalance"),
            syriatelMinimumBalance = optionalNumber("syriatelMinimumBalance"),
            darkMode = settingsObject.optBoolean("darkMode", true),
            silentMode = settingsObject.optBoolean("silentMode", false),
            autoFillDenomination = settingsObject.optBoolean("autoFillDenomination", true)
        )
        require(settings.usdRate.isFinite() && settings.usdRate >= 0.0) { "سعر الصرف في النسخة غير صالح" }
        require(settings.mtnProfitPercent.isFinite() && settings.mtnProfitPercent in 0.0..1000.0) { "نسبة ربح MTN غير صالحة" }
        require(settings.syriatelProfitPercent.isFinite() && settings.syriatelProfitPercent in 0.0..1000.0) { "نسبة ربح سيريتل غير صالحة" }

        val catalogJson = root.getString("catalogJson")
        validateCatalog(catalogJson)
        val customersArray = root.getJSONArray("customers")
        val customers = deserializeCustomers(customersArray.toString())
        require(customers.size == customersArray.length()) { "بعض جهات الاتصال في النسخة غير صالحة" }
        val recordsArray = root.getJSONArray("records")
        val records = deserializeRecords(recordsArray.toString())
        require(records.size == recordsArray.length()) { "بعض سجلات التحويل في النسخة غير صالحة" }
        val checksArray = root.optJSONArray("balanceChecks") ?: org.json.JSONArray()
        val checks = deserializeBalanceChecks(checksArray.toString())
        require(checks.size == checksArray.length()) { "سجل فحوصات الرصيد غير صالح" }
        val alertsArray = root.optJSONArray("balanceAlerts") ?: org.json.JSONArray()
        val alerts = deserializeBalanceAlerts(alertsArray.toString())
        require(alerts.size == alertsArray.length()) { "سجل تنبيهات الرصيد غير صالح" }

        val balancesObject = root.optJSONObject("balances") ?: JSONObject()
        val snapshots = listOf(OperatorType.MTN.key, OperatorType.SYRIATEL.key).map { key ->
            val item = balancesObject.optJSONObject(key) ?: JSONObject()
            val amount = if (!item.has("amount") || item.isNull("amount")) null else
                item.optDouble("amount", Double.NaN).takeIf { it.isFinite() && it >= 0.0 }
                    ?: throw IllegalArgumentException("قيمة رصيد $key غير صالحة")
            BalanceSnapshot(
                operatorKey = key,
                responseText = item.optString("responseText", ""),
                amount = amount,
                updatedAt = item.optLong("updatedAt", 0L).coerceAtLeast(0L),
                error = item.optString("error", "")
            )
        }
        val alertStates = root.optJSONObject("balanceAlertStates") ?: JSONObject()

        // Save credentials first using this installation's secure storage mechanism.
        check(saveSettings(settings)) { "تعذر حفظ إعدادات أو بيانات الدخول المشفرة" }
        val editor = prefs.edit()
            .putString("catalog_json", catalogJson)
            .putLong("catalog_last_check", root.optLong("catalogLastCheck", 0L).coerceAtLeast(0L))
            .putLong("catalog_last_update", root.optLong("catalogLastUpdate", 0L).coerceAtLeast(0L))
            .putString("customers_json", serializeCustomers(customers))
            .putString("transfer_records", serializeRecords(records))
            .putString("balance_checks_json", serializeBalanceChecks(checks))
            .putString("balance_alerts_json", serializeBalanceAlerts(alerts))
        snapshots.forEach { snapshot ->
            val key = snapshot.operatorKey
            editor.putString("balance.$key.response", snapshot.responseText)
                .putString("balance.$key.amount", snapshot.amount?.toString() ?: "")
                .putLong("balance.$key.updated_at", snapshot.updatedAt)
                .putString("balance.$key.error", snapshot.error)
            val state = alertStates.optJSONObject(key) ?: JSONObject()
            editor.putBoolean("balance_alert_active.$key", state.optBoolean("active", false))
            if (state.has("threshold") && !state.isNull("threshold")) {
                editor.putString("balance_alert_threshold.$key", state.optString("threshold"))
            } else {
                editor.remove("balance_alert_threshold.$key")
            }
        }
        check(editor.commit()) { "تعذر كتابة ملف البيانات المستعادة" }
        check(loadSettings().mtnSimId == settings.mtnSimId &&
            loadSettings().syriatelSimId == settings.syriatelSimId &&
            loadCustomers() == customers &&
            loadRecords() == records &&
            loadCatalogJson() == catalogJson) { "تعذر التحقق من استعادة بعض البيانات" }
        true
    }.getOrDefault(false)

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
    private val legacyPrefKey = "secure_secrets_blob_legacy_v1"
    private val legacyKeyFile = "sharaf_legacy_secret_key_v1"
    private val legacyConsentKey = "legacy_secret_storage_enabled"
    private val aesKeySize = 16
    private val hmacKeySize = 32
    private val ivSize = 16
    private val macSize = 32

    fun read(): Map<String, String> {
        // Once the user has explicitly selected the encrypted app-private fallback,
        // prefer that store so a stale/unreadable Keystore blob cannot shadow new values.
        if (prefs.getBoolean(legacyConsentKey, false)) {
            val fallback = readLegacy()
            if (fallback.isNotEmpty()) return fallback
        }
        val blob = prefs.getString(prefKey, null)
        if (Build.VERSION.SDK_INT < 18 || blob == null) return readLegacy()
        return runCatching {
            val plain = invokeApi18("decrypt", Base64.decode(blob, Base64.NO_WRAP)) as ByteArray
            decodeSecrets(plain)
        }.getOrElse {
            // Preserve the Keystore blob for recovery, but still try the consented fallback.
            readLegacy()
        }
    }

    fun write(secrets: Map<String, String>): Boolean {
        if (secrets.values.all { it.isBlank() }) {
            val removed = prefs.edit().remove(prefKey).remove(legacyPrefKey).commit()
            context.deleteFile(legacyKeyFile)
            return removed
        }

        // If the user explicitly accepted the app-private encrypted fallback, use it on
        // every Android version. This also provides recovery on devices whose Keystore
        // implementation is unavailable or broken.
        if (prefs.getBoolean(legacyConsentKey, false)) return writeLegacy(secrets)
        if (Build.VERSION.SDK_INT < 18) return false

        return runCatching {
            val json = org.json.JSONObject().apply { secrets.forEach { (key, value) -> put(key, value) } }.toString()
            val encrypted = invokeApi18("encrypt", json.toByteArray(Charsets.UTF_8)) as ByteArray
            val saved = prefs.edit().putString(prefKey, Base64.encodeToString(encrypted, Base64.NO_WRAP)).commit()
            if (saved) {
                prefs.edit().remove(legacyPrefKey).commit()
                context.deleteFile(legacyKeyFile)
            }
            saved
        }.getOrDefault(false)
    }

    private fun readLegacy(): Map<String, String> {
        val encoded = prefs.getString(legacyPrefKey, null) ?: return emptyMap()
        return runCatching {
            val key = context.openFileInput(legacyKeyFile).use { it.readBytes() }
            require(key.size == aesKeySize + hmacKeySize) { "Legacy encryption key is invalid" }
            val blob = Base64.decode(encoded, Base64.NO_WRAP)
            require(blob.size > ivSize + macSize) { "Encrypted data is incomplete" }

            val authenticated = blob.copyOfRange(0, blob.size - macSize)
            val suppliedMac = blob.copyOfRange(blob.size - macSize, blob.size)
            val hmacKey = key.copyOfRange(aesKeySize, key.size)
            val mac = Mac.getInstance("HmacSHA256")
            mac.init(SecretKeySpec(hmacKey, "HmacSHA256"))
            val expectedMac = mac.doFinal(authenticated)
            require(MessageDigest.isEqual(expectedMac, suppliedMac)) { "Encrypted data authentication failed" }

            val iv = authenticated.copyOfRange(0, ivSize)
            val ciphertext = authenticated.copyOfRange(ivSize, authenticated.size)
            val aesKey = key.copyOfRange(0, aesKeySize)
            val cipher = Cipher.getInstance("AES/CBC/PKCS5Padding")
            cipher.init(Cipher.DECRYPT_MODE, SecretKeySpec(aesKey, "AES"), IvParameterSpec(iv))
            decodeSecrets(cipher.doFinal(ciphertext))
        }.getOrDefault(emptyMap())
    }

    private fun writeLegacy(secrets: Map<String, String>): Boolean = runCatching {
        val key = if (context.getFileStreamPath(legacyKeyFile).exists()) {
            context.openFileInput(legacyKeyFile).use { it.readBytes() }
        } else {
            ByteArray(aesKeySize + hmacKeySize).also { generated ->
                SecureRandom().nextBytes(generated)
                context.openFileOutput(legacyKeyFile, Context.MODE_PRIVATE).use { output ->
                    output.write(generated)
                    output.flush()
                }
            }
        }
        require(key.size == aesKeySize + hmacKeySize) { "Legacy encryption key is invalid" }

        val aesKey = key.copyOfRange(0, aesKeySize)
        val hmacKey = key.copyOfRange(aesKeySize, key.size)
        val iv = ByteArray(ivSize).also { SecureRandom().nextBytes(it) }
        val plain = org.json.JSONObject().apply { secrets.forEach { (name, value) -> put(name, value) } }
            .toString().toByteArray(Charsets.UTF_8)

        val cipher = Cipher.getInstance("AES/CBC/PKCS5Padding")
        cipher.init(Cipher.ENCRYPT_MODE, SecretKeySpec(aesKey, "AES"), IvParameterSpec(iv))
        val ciphertext = cipher.doFinal(plain)
        val authenticated = iv + ciphertext
        val mac = Mac.getInstance("HmacSHA256")
        mac.init(SecretKeySpec(hmacKey, "HmacSHA256"))
        val tag = mac.doFinal(authenticated)
        val saved = prefs.edit()
            .putString(legacyPrefKey, Base64.encodeToString(authenticated + tag, Base64.NO_WRAP))
            .remove(prefKey)
            .commit()
        saved
    }.getOrDefault(false)

    private fun decodeSecrets(plain: ByteArray): Map<String, String> {
        val json = org.json.JSONObject(String(plain, Charsets.UTF_8))
        val values = linkedMapOf<String, String>()
        val keys = json.keys()
        while (keys.hasNext()) {
            val key = keys.next()
            values[key] = json.optString(key)
        }
        return values
    }

    private fun invokeApi18(methodName: String, payload: ByteArray): Any {
        val clazz = Class.forName("sy.sharaf.app.SecureStoreApi18")
        val method: Method = clazz.getMethod(methodName, Context::class.java, ByteArray::class.java)
        return method.invoke(null, context, payload)
    }
}
