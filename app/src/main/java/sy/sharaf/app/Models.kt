package sy.sharaf.app

import org.json.JSONArray
import org.json.JSONObject
import java.math.BigDecimal
import java.math.RoundingMode
import java.text.DecimalFormat
import java.text.DecimalFormatSymbols
import java.util.Locale

data class OperatorType(val key: String, val displayName: String) {
    companion object {
        val SYRIATEL = OperatorType("syriatel", "سيريتل")
        val MTN = OperatorType("mtn", "MTN")
        fun values(): Array<OperatorType> = arrayOf(SYRIATEL, MTN)
        fun fromKey(key: String, displayName: String = key): OperatorType = when (key) {
            SYRIATEL.key -> SYRIATEL
            MTN.key -> MTN
            else -> OperatorType(key, displayName)
        }
    }
}

enum class TransferStatus(val key: String, val title: String) {
    PENDING("pending", "بانتظار التأكيد"),
    SUCCEEDED("succeeded", "ناجحة"),
    FAILED("failed", "فاشلة")
}

data class Denomination(val units: Double, val price: Double) {
    fun formatUnits(): String = formatPlainNumber(units)
}

data class OperatorData(
    val type: OperatorType,
    val name: String,
    val prefixes: List<String>,
    val currency: String,
    val denominations: List<Denomination>,
    val ussdTemplate: String = ""
)

data class OperatorCredentials(
    val pin: String = "",
    val binCode: String = "",
    val distributorCode: String = "",
    val distributorPassword: String = "",
    // User-configured Syriatel dealer USSD placeholders, stored separately from standard credentials.
    val serviceB: String = "",
    val serviceC: String = "",
    val serviceD: String = "",
    val serviceE: String = "",
    val balanceQueryCode: String = ""
)

data class AppSettings(
    val syriatelTemplate: String = "",
    val mtnTemplate: String = "",
    // Legacy shared fields retained only to migrate existing installations safely.
    val pin: String = "",
    val binCode: String = "",
    val distributorCode: String = "",
    val distributorPassword: String = "",
    val operatorCredentials: Map<String, OperatorCredentials> = emptyMap(),
    // Zero means the user has not supplied a verified exchange rate yet.
    val usdRate: Double = 0.0,
    // Legacy shared fields are retained for safe migration from older builds.
    val profitType: String = "PERCENT",
    val profitValue: Double = 5.0,
    // New carrier-specific seller margins. Defaults inherit the old percentage setting.
    val mtnProfitPercent: Double = if (profitType == "PERCENT") profitValue else 5.0,
    val syriatelProfitPercent: Double = if (profitType == "PERCENT") profitValue else 5.0,
    val roundingStep: Int = 1,
    val syriatelSimId: String = "",
    val mtnSimId: String = "",
    val balanceRefreshMinutes: Int = 60,
    val balanceAutoRefreshEnabled: Boolean = false,
    // Optional per-carrier alert thresholds; null disables notifications for that carrier.
    val mtnMinimumBalance: Double? = null,
    val syriatelMinimumBalance: Double? = null,
    val darkMode: Boolean = true,
    val silentMode: Boolean = false,
    val autoFillDenomination: Boolean = true
)

fun AppSettings.credentialsFor(operatorKey: String): OperatorCredentials =
    operatorCredentials[operatorKey] ?: if (operatorCredentials.isEmpty()) {
        OperatorCredentials(pin, binCode, distributorCode, distributorPassword)
    } else {
        OperatorCredentials()
    }

fun findMatchingDenomination(operator: OperatorData?, raw: String): Denomination? {
    val normalized = normalizeDigits(raw.trim()).replace('٫', '.').replace(',', '.')
    val units = normalized.toDoubleOrNull()?.takeIf { it.isFinite() && it > 0.0 } ?: return null
    return operator?.denominations?.firstOrNull {
        kotlin.math.abs(it.units - units) <= 0.000001
    }
}

fun AppSettings.profitPercentFor(operatorKey: String): Double = when (operatorKey) {
    OperatorType.SYRIATEL.key -> syriatelProfitPercent
    else -> mtnProfitPercent
}

/** Returns a status only when the carrier response contains an explicit result phrase. */
fun transferStatusFromCarrierResponse(response: String): TransferStatus? {
    val normalized = response.lowercase(Locale.ROOT).replace('أ', 'ا').replace('إ', 'ا').replace('آ', 'ا')
    val failurePhrases = listOf(
        "فشل التحويل", "فشلت العملية", "لم تتم العملية", "تعذر تنفيذ", "تعذر اتمام",
        "رصيد غير كاف", "رصيدك غير كاف", "رقم غير صحيح", "غير متاح", "failed",
        "insufficient balance", "not completed", "transaction failed"
    )
    if (failurePhrases.any { normalized.contains(it) }) return TransferStatus.FAILED
    val successPhrases = listOf(
        "تم التحويل بنجاح", "تمت عملية التحويل بنجاح", "تمت العملية بنجاح",
        "تم تنفيذ العملية بنجاح", "نجحت عملية التحويل", "successful", "successfully completed",
        "transaction successful"
    )
    if (successPhrases.any { normalized.contains(it) }) return TransferStatus.SUCCEEDED
    return null
}

data class Customer(val name: String, val phone: String) {
    val id: String get() = phone
}

data class BalanceSnapshot(
    val operatorKey: String,
    val responseText: String = "",
    val amount: Double? = null,
    val updatedAt: Long = 0L,
    val error: String = ""
)

data class BalanceAlert(
    val id: Long,
    val operatorKey: String,
    val amount: Double,
    val minimumBalance: Double,
    val timestamp: Long
)

data class BalanceCheckRecord(
    val id: Long,
    val operatorKey: String,
    val amount: Double,
    val checkedAt: Long,
    val method: String,
    val responseText: String = ""
)

fun serializeBalanceChecks(records: List<BalanceCheckRecord>): String {
    val array = JSONArray()
    records.take(200).forEach { record ->
        array.put(JSONObject().apply {
            put("id", record.id)
            put("operatorKey", record.operatorKey)
            put("amount", record.amount)
            put("checkedAt", record.checkedAt)
            put("method", record.method)
            put("responseText", record.responseText)
        })
    }
    return array.toString()
}

fun deserializeBalanceChecks(json: String): List<BalanceCheckRecord> = runCatching {
    val array = JSONArray(json)
    List(array.length()) { index ->
        val item = array.getJSONObject(index)
        BalanceCheckRecord(
            id = item.optLong("id"),
            operatorKey = item.optString("operatorKey"),
            amount = item.optDouble("amount", Double.NaN),
            checkedAt = item.optLong("checkedAt"),
            method = item.optString("method", "manual"),
            responseText = item.optString("responseText", "")
        )
    }.filter {
        it.operatorKey in setOf(OperatorType.MTN.key, OperatorType.SYRIATEL.key) &&
            it.amount.isFinite() && it.amount >= 0.0 && it.checkedAt > 0L &&
            it.method in setOf("automatic", "manual")
    }.sortedByDescending { it.checkedAt }.take(200)
}.getOrDefault(emptyList())


/** Notify only on entering the below-threshold state or when the seller changes the threshold. */
fun shouldEmitBalanceThresholdAlert(
    amount: Double,
    minimumBalance: Double,
    alertAlreadyActive: Boolean,
    previousMinimumBalance: Double?
): Boolean {
    if (!amount.isFinite() || !minimumBalance.isFinite() || minimumBalance < 0.0) return false
    val thresholdChanged = previousMinimumBalance == null ||
        kotlin.math.abs(previousMinimumBalance - minimumBalance) > 0.000001
    return amount <= minimumBalance && (!alertAlreadyActive || thresholdChanged)
}

fun serializeBalanceAlerts(alerts: List<BalanceAlert>): String {
    val array = JSONArray()
    alerts.take(100).forEach { alert ->
        array.put(JSONObject().apply {
            put("id", alert.id)
            put("operatorKey", alert.operatorKey)
            put("amount", alert.amount)
            put("minimumBalance", alert.minimumBalance)
            put("timestamp", alert.timestamp)
        })
    }
    return array.toString()
}

fun deserializeBalanceAlerts(json: String): List<BalanceAlert> = runCatching {
    val array = JSONArray(json)
    List(array.length()) { index ->
        val item = array.getJSONObject(index)
        BalanceAlert(
            id = item.optLong("id"),
            operatorKey = item.optString("operatorKey"),
            amount = item.optDouble("amount", Double.NaN),
            minimumBalance = item.optDouble("minimumBalance", Double.NaN),
            timestamp = item.optLong("timestamp")
        )
    }.filter {
        it.operatorKey in setOf(OperatorType.MTN.key, OperatorType.SYRIATEL.key) &&
            it.amount.isFinite() && it.minimumBalance.isFinite() && it.timestamp > 0L
    }.sortedByDescending { it.timestamp }.take(100)
}.getOrDefault(emptyList())

fun normalizeDigits(value: String): String = value.map { ch ->
    when (ch) {
        in '٠'..'٩' -> ('0'.code + (ch.code - '٠'.code)).toChar()
        in '۰'..'۹' -> ('0'.code + (ch.code - '۰'.code)).toChar()
        else -> ch
    }
}.joinToString("")

fun parseBalanceAmount(response: String): Double? {
    val normalized = normalizeDigits(response).replace('٫', '.').replace('،', ',')
    val balanceLabel = Regex("(?i)(?:رصيد(?:ك)?(?:\\s+الحالي)?|balance|credit)[^0-9]{0,30}([0-9]+(?:[.,][0-9]+)?)")
    val candidate = balanceLabel.find(normalized)?.groupValues?.getOrNull(1)
        ?: Regex("(?<![0-9])([0-9]+(?:[.,][0-9]+)?)(?![0-9])").find(normalized)?.groupValues?.getOrNull(1)
    return candidate?.replace(',', '.')?.toDoubleOrNull()?.takeIf { it.isFinite() && it >= 0.0 }
}

fun serializeCustomers(customers: List<Customer>): String {
    val unique = customers.mapNotNull { customer ->
        val name = customer.name.trim()
        val phone = cleanSyrianPhone(customer.phone)
        if (name.isBlank() || !isValidSyrianMobile(phone)) null else Customer(name, phone)
    }.distinctBy { it.phone }.sortedBy { it.name.lowercase(Locale.ROOT) }
    val array = JSONArray()
    unique.forEach { customer ->
        array.put(JSONObject().put("name", customer.name).put("phone", customer.phone))
    }
    return array.toString()
}

fun deserializeCustomers(json: String): List<Customer> = runCatching {
    val array = JSONArray(json)
    List(array.length()) { index ->
        val item = array.getJSONObject(index)
        Customer(item.optString("name"), cleanSyrianPhone(item.optString("phone")))
    }.filter { it.name.isNotBlank() && isValidSyrianMobile(it.phone) }
        .distinctBy { it.phone }
        .sortedBy { it.name.lowercase(Locale.ROOT) }
}.getOrDefault(emptyList())

fun findCustomersByPhoneDigits(
    customers: List<Customer>,
    rawDigits: String,
    limit: Int = 20
): List<Customer> {
    val query = normalizeDigits(rawDigits).filter { it.isDigit() }
    if (query.length < 3 || limit <= 0) return emptyList()
    return customers.asSequence()
        .filter { customer ->
            val number = normalizeDigits(cleanSyrianPhone(customer.phone)).filter { it.isDigit() }
            number.contains(query)
        }
        .distinctBy { cleanSyrianPhone(it.phone) }
        .take(limit)
        .toList()
}

fun addOrUpdateCustomer(customers: List<Customer>, nameRaw: String, phoneRaw: String): List<Customer> {
    val name = nameRaw.trim()
    val phone = cleanSyrianPhone(phoneRaw)
    require(name.isNotBlank()) { "أدخل اسم الزبون" }
    require(isValidSyrianMobile(phone)) { "أدخل رقم هاتف سوري صحيحاً" }
    return (customers.filterNot { it.phone == phone } + Customer(name, phone))
        .sortedBy { it.name.lowercase(Locale.ROOT) }
}

data class TransferRecord(
    val id: Long,
    val timestamp: Long,
    val dateTimeText: String,
    val phone: String,
    val operator: OperatorType,
    val units: Double,
    val baseCostSyp: Double,
    val profitSyp: Double,
    val finalPriceSyp: Double,
    val status: TransferStatus = TransferStatus.PENDING,
    val note: String = ""
)

fun formatPlainNumber(value: Double): String {
    val symbols = DecimalFormatSymbols(Locale.US)
    return DecimalFormat("0.##", symbols).format(value)
}

fun cleanSyrianPhone(raw: String): String {
    var digits = raw.mapNotNull { it.digitToIntOrNull()?.toString() }.joinToString("")
    digits = when {
        digits.startsWith("00963") -> "0" + digits.removePrefix("00963")
        digits.startsWith("963") -> "0" + digits.removePrefix("963")
        digits.startsWith("9") && digits.length <= 9 -> "0$digits"
        else -> digits
    }
    return digits
}

fun customerSuggestionPhone(suggestion: String): String =
    cleanSyrianPhone(suggestion.substringBefore("  •  "))

fun isValidSyrianMobile(phone: String): Boolean = phone.length == 10 && phone.startsWith("09") && phone.all { it.isDigit() }

fun detectOperator(phone: String, operators: Map<OperatorType, OperatorData>): OperatorType? {
    if (phone.length < 3 || !phone.startsWith("09")) return null
    val prefix = phone.take(3)
    return operators.values.firstOrNull { prefix in it.prefixes }?.type
}

/** Returns base cost, rounded net profit, and customer price in new SYP. */
fun computePrice(
    operatorData: OperatorData,
    denom: Denomination,
    settings: AppSettings
): Triple<Double, Double, Double> {
    require(denom.units.isFinite() && denom.units > 0.0) { "الفئة غير صالحة" }
    require(denom.price.isFinite() && denom.price >= 0.0) { "السعر غير صالح" }
    val profitPercent = settings.profitPercentFor(operatorData.type.key)
    require(profitPercent.isFinite() && profitPercent >= 0.0 && profitPercent <= 1000.0) { "نسبة الربح غير صالحة" }
    val base = if (operatorData.currency.equals("USD", ignoreCase = true)) {
        require(settings.usdRate.isFinite() && settings.usdRate > 0.0) { "أدخل سعر الصرف أولاً" }
        BigDecimal(denom.price.toString()).multiply(BigDecimal(settings.usdRate.toString()))
    } else {
        BigDecimal(denom.price.toString())
    }
    val profit = base.multiply(BigDecimal(profitPercent.toString()))
        .divide(BigDecimal("100"), 8, RoundingMode.HALF_UP)
    val rawFinal = base.add(profit)
    val finalPrice = if (settings.roundingStep > 0) {
        val step = BigDecimal(settings.roundingStep)
        rawFinal.divide(step, 0, RoundingMode.HALF_UP).multiply(step)
    } else {
        rawFinal.setScale(2, RoundingMode.HALF_UP)
    }
    val netProfit = finalPrice.subtract(base)
    return Triple(base.toDouble(), netProfit.toDouble(), finalPrice.toDouble())
}

data class UssdTemplateSanitization(
    val template: String,
    val replacedPlaceholders: List<String> = emptyList(),
    val ambiguous: Boolean = false
)

/**
 * Moves literal credentials out of an editable USSD template and back into
 * their encrypted credential fields. Duplicate values are rejected because
 * their intended placeholder cannot be inferred safely.
 */
fun sanitizeUssdTemplateSecrets(
    template: String,
    pin: String,
    binCode: String,
    distributorCode: String,
    distributorPassword: String
): UssdTemplateSanitization {
    val secrets = listOf(
        "{PIN}" to pin.trim(),
        "{BIN}" to binCode.trim(),
        "{DISTRIBUTOR}" to distributorCode.trim(),
        "{PASSWORD}" to distributorPassword.trim()
    ).filter { (placeholder, value) -> value.length >= 3 && template.contains(value) }
    val duplicateValues = secrets.groupBy { it.second }.filterValues { it.size > 1 }
    if (duplicateValues.isNotEmpty()) return UssdTemplateSanitization(template, ambiguous = true)

    var sanitized = template
    val replaced = mutableListOf<String>()
    secrets.sortedByDescending { it.second.length }.forEach { (placeholder, value) ->
        if (sanitized.contains(value)) {
            sanitized = sanitized.replace(value, placeholder)
            replaced.add(placeholder)
        }
    }
    return UssdTemplateSanitization(sanitized, replaced)
}

fun buildUssdCode(
    template: String,
    phone: String,
    denom: Denomination?,
    pin: String,
    binCode: String = "",
    distributorCode: String = "",
    distributorPassword: String = "",
    serviceB: String = "",
    serviceC: String = "",
    serviceD: String = "",
    serviceE: String = ""
): String {
    if (template.isBlank()) return ""
    return template.replace("{PHONE}", phone)
        .replace("{AMOUNT}", denom?.formatUnits() ?: "")
        .replace("{PIN}", pin)
        .replace("{BIN}", binCode)
        .replace("{DISTRIBUTOR}", distributorCode)
        .replace("{PASSWORD}", distributorPassword)
        .replace("{B}", serviceB)
        .replace("{C}", serviceC)
        .replace("{D}", serviceD)
        .replace("{E}", serviceE)
        .trim()
}

const val SYRIATEL_GIFT_BALANCE_CODE = "*1233#"
const val SYRIATEL_ABILI_MENU_CODE = "*115#"

/** Builds the three Syriatel dealer-service codes supplied by the app owner. */
fun buildSyriatelServiceCode(action: String, credentials: OperatorCredentials, newPin: String = ""): String {
    fun required(value: String, key: String): String {
        require(value.isNotBlank()) { "أدخل قيمة $key في إعدادات سيريتل أولاً" }
        require(value.none { it.isWhitespace() } && !value.contains("*") && !value.contains("#")) { "قيمة $key غير صالحة" }
        return value
    }
    return when (action) {
        "credit" -> "*150*1*${required(credentials.serviceC, "C")}*1*${required(credentials.serviceE, "E")}*${required(credentials.serviceD, "D")}*${required(credentials.serviceD, "D")}*1#"
        "balance" -> "*150*2*${required(credentials.serviceB, "B")}*${required(credentials.serviceC, "C")}*1#"
        "change_pin" -> {
            val pin = newPin.trim()
            require(pin.isNotBlank() && pin.all { it.isDigit() } && pin.length <= 12) { "أدخل رمزاً سرياً جديداً من أرقام فقط (حتى 12 رقماً)" }
            "*150*4*${required(credentials.serviceB, "B")}*${required(credentials.serviceC, "C")}*$pin*$pin#"
        }
        else -> throw IllegalArgumentException("خدمة سيريتل غير معروفة")
    }
}

/**
 * Refresh carrier catalog data without discarding local user edits.
 *
 * Remote values update untouched built-in denominations. A denomination whose
 * local price differs from the bundled default is treated as a user override.
 * Local-only denominations are retained; remote-only denominations are added.
 */
fun mergeRemoteDenominations(localJson: String, remoteJson: String): String {
    val localRoot = JSONObject(localJson)
    val remoteRoot = JSONObject(remoteJson)
    val localOperators = localRoot.getJSONObject("operators")
    val remoteOperators = remoteRoot.getJSONObject("operators")
    val defaultOperators = JSONObject(DEFAULT_CATALOG_JSON).getJSONObject("operators")

    fun findByUnits(array: JSONArray, units: Double): JSONObject? {
        for (i in 0 until array.length()) {
            val item = array.getJSONObject(i)
            if (kotlin.math.abs(item.getDouble("units") - units) <= 0.000001) return item
        }
        return null
    }

    val keys = remoteOperators.keys()
    while (keys.hasNext()) {
        val key = keys.next()
        if (!localOperators.has(key)) continue

        val remoteOperator = remoteOperators.getJSONObject(key)
        val remoteDenominations = remoteOperator.optJSONArray("denominations") ?: continue
        val localOperator = localOperators.getJSONObject(key)
        val localDenominations = localOperator.optJSONArray("denominations") ?: JSONArray()
        val defaultOperator = defaultOperators.optJSONObject(key)
        val defaultDenominations = defaultOperator?.optJSONArray("denominations") ?: JSONArray()
        val deletedUnits = mutableSetOf<Double>()
        val deletedArray = localOperator.optJSONArray("deleted_denominations") ?: JSONArray()
        for (i in 0 until deletedArray.length()) {
            deletedArray.optDouble(i, Double.NaN).takeIf { it.isFinite() }?.let { deletedUnits.add(it) }
        }

        val merged = mutableListOf<JSONObject>()
        for (i in 0 until remoteDenominations.length()) {
            val remoteItem = remoteDenominations.getJSONObject(i)
            val units = remoteItem.getDouble("units")
            if (deletedUnits.any { kotlin.math.abs(it - units) <= 0.000001 }) continue
            val localItem = findByUnits(localDenominations, units)
            val defaultItem = findByUnits(defaultDenominations, units)
            val userChangedPrice = localItem != null &&
                (defaultItem == null ||
                    kotlin.math.abs(localItem.getDouble("price") - defaultItem.getDouble("price")) > 0.000001)
            merged.add(JSONObject((if (userChangedPrice) localItem else remoteItem).toString()))
        }

        for (i in 0 until localDenominations.length()) {
            val localItem = localDenominations.getJSONObject(i)
            val units = localItem.getDouble("units")
            if (merged.none { kotlin.math.abs(it.getDouble("units") - units) <= 0.000001 }) {
                merged.add(JSONObject(localItem.toString()))
            }
        }
        val sorted = merged.sortedBy { it.getDouble("units") }
        localOperator.put("denominations", JSONArray().apply { sorted.forEach { put(it) } })

        val localCurrency = localOperator.optString("price_currency", "")
        val defaultCurrency = defaultOperator?.optString("price_currency", "")
        val remoteCurrency = remoteOperator.optString("price_currency", "")
        val localCurrencyWasChanged = localCurrency.isNotBlank() &&
            (defaultCurrency.isNullOrBlank() ||
                !localCurrency.equals(defaultCurrency, ignoreCase = true))
        if (remoteCurrency.isNotBlank() && !localCurrencyWasChanged) {
            localOperator.put("price_currency", remoteCurrency)
        }
    }
    return localRoot.toString(2)
}
fun updateOperatorTemplate(jsonText: String, operatorKey: String, template: String): String {
    val root = JSONObject(jsonText)
    val operator = root.getJSONObject("operators").getJSONObject(operatorKey)
    operator.put("ussd_template", template.trim())
    return root.toString(2)
}

fun validateCatalog(jsonText: String): Map<OperatorType, OperatorData> {
    val root = JSONObject(jsonText)
    val opsObj = root.getJSONObject("operators")
    val result = linkedMapOf<OperatorType, OperatorData>()
    val keys = opsObj.keys()
    while (keys.hasNext()) {
        val key = keys.next()
        require(key.matches(Regex("[a-z][a-z0-9_-]{1,30}"))) { "رمز الشركة غير صالح: $key" }
        val o = opsObj.getJSONObject(key)
        val name = o.optString("name", key).ifBlank { key }
        val type = OperatorType.fromKey(key, name)
        val prefixesArr = o.getJSONArray("prefixes")
        val prefixes = List(prefixesArr.length()) { prefixesArr.getString(it).also { prefix ->
            require(prefix.matches(Regex("09[0-9]"))) { "بادئة هاتف غير صالحة: $prefix" }
        } }
        require(prefixes.isNotEmpty()) { "أضف بادئة واحدة على الأقل للشركة $name" }
        require(prefixes.distinct().size == prefixes.size) { "هناك بادئات مكررة في $name" }
        val denomsArr = o.getJSONArray("denominations")
        require(denomsArr.length() > 0) { "لا توجد فئات للشركة $name" }
        val denoms = List(denomsArr.length()) { idx ->
            val d = denomsArr.getJSONObject(idx)
            val units = d.getDouble("units")
            val price = d.getDouble("price")
            require(units.isFinite() && units > 0.0 && price.isFinite() && price >= 0.0) { "قيمة فئة غير صالحة في $name" }
            Denomination(units, price)
        }
        require(denoms.map { it.units }.distinct().size == denoms.size) { "هناك فئات مكررة في $name" }
        val currency = o.optString("price_currency", "SYP_NEW").uppercase(Locale.US)
        require(currency in setOf("USD", "SYP_NEW", "SYP")) { "عملة الفئات غير مدعومة: $currency" }
        result[type] = OperatorData(type, name, prefixes, currency, denoms.sortedBy { it.units }, o.optString("ussd_template", ""))
    }
    require(result.isNotEmpty()) { "ملف البيانات لا يحتوي على شركات صالحة" }
    val allPrefixes = result.values.flatMap { it.prefixes }
    require(allPrefixes.distinct().size == allPrefixes.size) { "البادئة نفسها مضافة لأكثر من شركة" }
    return result
}

/** Finds up to three denomination transfers whose combined credited units most closely match a requested amount. */
data class BundleSuggestion(val denominations: List<Denomination>, val totalUnits: Double, val difference: Double)

fun suggestDenominationBundles(denominations: List<Denomination>, targetUnits: Double, limit: Int = 3): List<BundleSuggestion> {
    require(targetUnits.isFinite() && targetUnits > 0.0) { "أدخل كمية صحيحة أكبر من الصفر" }
    require(denominations.isNotEmpty()) { "لا توجد فئات متاحة" }
    val sorted = denominations.filter { it.units.isFinite() && it.units > 0.0 }.sortedBy { it.units }
    val candidates = mutableListOf<BundleSuggestion>()
    for (i in sorted.indices) {
        val a = sorted[i]
        candidates.add(BundleSuggestion(listOf(a), a.units, kotlin.math.abs(a.units - targetUnits)))
        for (j in i until sorted.size) {
            val b = sorted[j]
            val two = a.units + b.units
            candidates.add(BundleSuggestion(listOf(a, b), two, kotlin.math.abs(two - targetUnits)))
            for (k in j until sorted.size) {
                val c = sorted[k]
                val total = two + c.units
                candidates.add(BundleSuggestion(listOf(a, b, c), total, kotlin.math.abs(total - targetUnits)))
            }
        }
    }
    return candidates.distinctBy { it.denominations.map(Denomination::units).sorted() }
        .sortedWith(compareBy<BundleSuggestion>({ it.difference }, { if (it.totalUnits < targetUnits) 1 else 0 }, { it.denominations.size }))
        .take(limit)
}


fun addOrUpdateOperator(jsonText: String, keyRaw: String, nameRaw: String, prefixesRaw: String, currency: String, firstUnitsRaw: String, firstPriceRaw: String, ussdTemplate: String = ""): String {
    val key = keyRaw.trim().lowercase(Locale.US).replace(Regex("[^a-z0-9_-]"), "")
    val name = nameRaw.trim()
    require(key.length >= 2 && name.isNotBlank()) { "أدخل رمز الشركة واسمها" }
    val prefixes = prefixesRaw.split(',', '،', ' ').map { it.trim() }.filter { it.isNotBlank() }
    require(prefixes.isNotEmpty() && prefixes.all { it.matches(Regex("09[0-9]")) }) { "أدخل بادئات صحيحة مثل 097" }
    val units = firstUnitsRaw.replace(',', '.').toDoubleOrNull()
    val price = firstPriceRaw.replace(',', '.').toDoubleOrNull()
    require(units != null && units.isFinite() && units > 0 && price != null && price.isFinite() && price >= 0) { "أدخل فئة أولى وسعرها بشكل صحيح" }
    val root = JSONObject(jsonText)
    val ops = root.optJSONObject("operators") ?: JSONObject().also { root.put("operators", it) }
    require(!ops.has(key)) { "رمز هذه الشركة موجود مسبقاً؛ أضف فئاتها بدلاً من تكرارها" }
    ops.put(key, JSONObject().apply {
        put("name", name); put("prefixes", JSONArray(prefixes)); put("price_currency", currency)
        put("denominations", JSONArray().put(JSONObject().put("units", units).put("price", price)))
        put("ussd_template", ussdTemplate.trim())
    })
    return root.toString(2)
}

fun addDenominationToCatalog(jsonText: String, operatorKey: String, unitsRaw: String, priceRaw: String): String {
    fun parseAmount(raw: String): Double? = normalizeDigits(raw.trim())
        .replace('٫', '.')
        .replace(',', '.')
        .toDoubleOrNull()

    val units = parseAmount(unitsRaw)
    val price = parseAmount(priceRaw)
    require(units != null && units.isFinite() && units > 0 &&
        price != null && price.isFinite() && price >= 0) {
        "أدخل كمية وسعراً صحيحين"
    }
    val root = JSONObject(jsonText)
    val operator = root.getJSONObject("operators").getJSONObject(operatorKey)
    val denoms = operator.getJSONArray("denominations")
    for (i in 0 until denoms.length()) {
        require(kotlin.math.abs(denoms.getJSONObject(i).getDouble("units") - units) > 0.000001) {
            "هذه الفئة موجودة مسبقاً"
        }
    }
    denoms.put(JSONObject().put("units", units).put("price", price))
    val deleted = operator.optJSONArray("deleted_denominations") ?: JSONArray()
    val remainingDeleted = JSONArray()
    for (i in 0 until deleted.length()) {
        val value = deleted.optDouble(i, Double.NaN)
        if (!value.isFinite() || kotlin.math.abs(value - units) > 0.000001) remainingDeleted.put(value)
    }
    operator.put("deleted_denominations", remainingDeleted)
    return root.toString(2)
}

fun updateDenominationInCatalog(jsonText: String, operatorKey: String, oldUnits: Double, unitsRaw: String, priceRaw: String): String {
    fun parseAmount(raw: String): Double? = normalizeDigits(raw.trim()).replace('٫', '.').replace(',', '.').toDoubleOrNull()
    val units = parseAmount(unitsRaw); val price = parseAmount(priceRaw)
    require(units != null && units.isFinite() && units > 0.0 && price != null && price.isFinite() && price >= 0.0) {
        "أدخل كمية وسعراً صحيحين"
    }
    val root = JSONObject(jsonText); val operator = root.getJSONObject("operators").getJSONObject(operatorKey)
    val denoms = operator.getJSONArray("denominations"); var oldIndex = -1
    for (i in 0 until denoms.length()) {
        val current = denoms.getJSONObject(i).getDouble("units")
        if (kotlin.math.abs(current - oldUnits) <= 0.000001) oldIndex = i
        else require(kotlin.math.abs(current - units) > 0.000001) { "هذه الفئة موجودة مسبقاً" }
    }
    require(oldIndex >= 0) { "الفئة المراد تعديلها لم تعد موجودة" }
    val updated = JSONArray()
    for (i in 0 until denoms.length()) {
        if (i == oldIndex) updated.put(JSONObject().put("units", units).put("price", price))
        else updated.put(denoms.getJSONObject(i))
    }
    operator.put("denominations", updated)
    val deleted = operator.optJSONArray("deleted_denominations") ?: JSONArray()
    val remainingDeleted = JSONArray()
    for (i in 0 until deleted.length()) {
        val value = deleted.optDouble(i, Double.NaN)
        if (!value.isFinite() || (kotlin.math.abs(value - oldUnits) > 0.000001 && kotlin.math.abs(value - units) > 0.000001)) remainingDeleted.put(value)
    }
    if (kotlin.math.abs(oldUnits - units) > 0.000001) remainingDeleted.put(oldUnits)
    operator.put("deleted_denominations", remainingDeleted)
    return root.toString(2)
}

fun removeDenominationFromCatalog(jsonText: String, operatorKey: String, units: Double): String {
    require(units.isFinite() && units > 0.0) { "الفئة غير صالحة" }
    val root = JSONObject(jsonText); val operator = root.getJSONObject("operators").getJSONObject(operatorKey)
    val denoms = operator.getJSONArray("denominations"); val kept = JSONArray(); var removed = false
    for (i in 0 until denoms.length()) {
        val item = denoms.getJSONObject(i)
        if (kotlin.math.abs(item.getDouble("units") - units) <= 0.000001) removed = true else kept.put(item)
    }
    require(removed) { "الفئة غير موجودة" }; require(kept.length() > 0) { "يجب إبقاء فئة واحدة على الأقل" }
    operator.put("denominations", kept)
    val deleted = operator.optJSONArray("deleted_denominations") ?: JSONArray()
    if ((0 until deleted.length()).none { kotlin.math.abs(deleted.optDouble(it) - units) <= 0.000001 }) deleted.put(units)
    operator.put("deleted_denominations", deleted)
    return root.toString(2)
}

fun serializeRecords(records: List<TransferRecord>): String {
    val arr = JSONArray()
    records.forEach { r ->
        arr.put(JSONObject().apply {
            put("id", r.id)
            put("timestamp", r.timestamp)
            put("dateTimeText", r.dateTimeText)
            put("phone", r.phone)
            put("operator", r.operator.key)
            put("operatorName", r.operator.displayName)
            put("units", r.units)
            put("baseCostSyp", r.baseCostSyp)
            put("profitSyp", r.profitSyp)
            put("finalPriceSyp", r.finalPriceSyp)
            put("status", r.status.key)
            put("note", r.note)
        })
    }
    return arr.toString()
}

fun deserializeRecords(jsonText: String): List<TransferRecord> {
    if (jsonText.isBlank()) return emptyList()
    return runCatching {
        val arr = JSONArray(jsonText)
        List(arr.length()) { i ->
            val o = arr.getJSONObject(i)
            val operator = OperatorType.fromKey(o.optString("operator", "syriatel"), o.optString("operatorName", o.optString("operator", "syriatel")))
            val status = when (o.optString("status", "pending")) {
                "succeeded" -> TransferStatus.SUCCEEDED
                "failed" -> TransferStatus.FAILED
                else -> TransferStatus.PENDING
            }
            TransferRecord(
                id = o.getLong("id"), timestamp = o.getLong("timestamp"),
                dateTimeText = o.optString("dateTimeText"), phone = o.optString("phone"),
                operator = operator, units = o.getDouble("units"),
                baseCostSyp = o.getDouble("baseCostSyp"), profitSyp = o.getDouble("profitSyp"),
                finalPriceSyp = o.getDouble("finalPriceSyp"), status = status,
                note = o.optString("note", "")
            )
        }.sortedByDescending { it.timestamp }
    }.getOrDefault(emptyList())
}

fun csvEscape(value: String): String = "\"${value.replace("\"", "\"\"")}\""

const val DEFAULT_CATALOG_JSON = """
{
  "country": "SY",
  "updated_year": 2026,
  "operators": {
    "syriatel": {
      "name": "Syriatel",
      "prefixes": ["093", "098", "099"],
      "price_currency": "SYP_NEW",
      "denominations": [
        { "units": 1.92, "price": 2 },
        { "units": 2.88, "price": 3 },
        { "units": 3.84, "price": 4 },
        { "units": 4.80, "price": 5 },
        { "units": 5.76, "price": 6 },
        { "units": 9.61, "price": 10 },
        { "units": 20.19, "price": 21 },
        { "units": 23.07, "price": 24 },
        { "units": 24.03, "price": 25 },
        { "units": 25.96, "price": 27 },
        { "units": 30.76, "price": 32 },
        { "units": 40.38, "price": 42 },
        { "units": 45.19, "price": 47 },
        { "units": 48.07, "price": 50 },
        { "units": 52.88, "price": 55 },
        { "units": 62.5, "price": 65 },
        { "units": 68.26, "price": 71 },
        { "units": 72.11, "price": 75 },
        { "units": 77.88, "price": 81 },
        { "units": 81.73, "price": 85 },
        { "units": 86.53, "price": 90 },
        { "units": 96.15, "price": 100 },
        { "units": 100.96, "price": 105 },
        { "units": 105.76, "price": 110 },
        { "units": 115.38, "price": 120 },
        { "units": 125, "price": 130 },
        { "units": 130.76, "price": 136 },
        { "units": 144.23, "price": 150 },
        { "units": 160.57, "price": 167 },
        { "units": 163.46, "price": 170 },
        { "units": 173.07, "price": 180 },
        { "units": 183.65, "price": 191 },
        { "units": 192.30, "price": 200 },
        { "units": 211.53, "price": 220 },
        { "units": 240.38, "price": 250 },
        { "units": 288.46, "price": 300 },
        { "units": 317.30, "price": 330 },
        { "units": 370.19, "price": 385 },
        { "units": 432.69, "price": 450 },
        { "units": 480.76, "price": 500 },
        { "units": 576.92, "price": 600 },
        { "units": 625.00, "price": 650 },
        { "units": 721.15, "price": 750 },
        { "units": 769.23, "price": 800 },
        { "units": 951.92, "price": 990 },
        { "units": 1057.69, "price": 1100 },
        { "units": 1250.00, "price": 1300 },
        { "units": 1923.07, "price": 2000 },
        { "units": 2115.38, "price": 2200 },
        { "units": 2403.84, "price": 2500 },
        { "units": 3846.15, "price": 4000 }
      ]
    },
    "mtn": {
      "name": "MTN Syria",
      "prefixes": ["094", "095", "096"],
      "price_currency": "USD",
      "denominations": [
        { "units": 10, "price": 0.08 },
        { "units": 12, "price": 0.10 },
        { "units": 15, "price": 0.12 },
        { "units": 20, "price": 0.17 },
        { "units": 25, "price": 0.21 },
        { "units": 30, "price": 0.25 },
        { "units": 35, "price": 0.29 },
        { "units": 40, "price": 0.33 },
        { "units": 50, "price": 0.41 },
        { "units": 60, "price": 0.50 },
        { "units": 70, "price": 0.58 },
        { "units": 85, "price": 0.70 },
        { "units": 100, "price": 0.83 },
        { "units": 170, "price": 1.41 },
        { "units": 200, "price": 1.66 },
        { "units": 280, "price": 2.32 },
        { "units": 360, "price": 2.98 },
        { "units": 400, "price": 3.31 },
        { "units": 500, "price": 4.14 },
        { "units": 600, "price": 4.97 },
        { "units": 750, "price": 6.21 },
        { "units": 1000, "price": 8.28 },
        { "units": 1500, "price": 12.42 },
        { "units": 2000, "price": 16.57 },
        { "units": 2500, "price": 20.71 },
        { "units": 3000, "price": 24.85 },
        { "units": 5000, "price": 41.41 }
      ]
    }
  }
}
"""
