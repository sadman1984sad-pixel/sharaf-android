package sy.sharaf.app

import android.Manifest
import android.app.Activity
import android.app.AlertDialog
import android.app.DatePickerDialog
import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.content.Intent
import android.provider.ContactsContract
import android.content.pm.PackageManager
import android.graphics.Color
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.provider.Settings
import android.text.Editable
import android.text.InputType
import android.text.TextWatcher
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.view.WindowManager
import android.widget.AdapterView
import android.widget.ArrayAdapter
import android.widget.Button
import android.widget.EditText
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.Spinner
import android.widget.TextView
import android.widget.Toast
import androidx.work.Constraints
import androidx.work.ExistingPeriodicWorkPolicy
import androidx.work.ExistingWorkPolicy
import androidx.work.OneTimeWorkRequestBuilder
import androidx.work.NetworkType
import androidx.work.PeriodicWorkRequestBuilder
import androidx.work.WorkManager
import java.io.OutputStreamWriter
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Calendar
import java.util.Locale
import java.net.URL
import java.util.concurrent.TimeUnit

private const val REQ_CALL_PHONE = 4101
private const val REQ_READ_PHONE = 4102
private const val REQ_CREATE_CSV = 4103
private const val REQ_PICK_CONTACT = 4104
private const val REQ_BALANCE_PERMISSION = 4105
private const val BALANCE_WORK_NAME = "sharaf-automatic-balance-refresh"

private val C_BG = Color.rgb(9, 13, 22)
private val C_PANEL = Color.rgb(20, 28, 43)
private val C_RAISED = Color.rgb(27, 39, 58)
private val C_TEXT = Color.rgb(220, 228, 242)
private val C_MUTED = Color.rgb(154, 169, 192)
private val C_BLUE = Color.rgb(120, 168, 255)
private const val CATALOG_URL = "https://raw.githubusercontent.com/sadman1984sad-pixel/sharaf-android/main/data/operator-catalog.json"
private const val CATALOG_CHECK_INTERVAL_MS = 24L * 60L * 60L * 1000L

private data class NavigationSnapshot(val page: String, val settingsSection: String, val selectedOtherOperatorKey: String)

class MainActivity : Activity() {
    private lateinit var storage: LocalStorage
    private var settings = AppSettings()
    private var catalogJson = DEFAULT_CATALOG_JSON
    private var operators: Map<OperatorType, OperatorData> = emptyMap()
    private var records: List<TransferRecord> = emptyList()
    private var customers: List<Customer> = emptyList()
    private var availableSims: List<SimOption> = emptyList()
    private var pendingTransferPhone = ""
    private var historySearchQuery = ""
    private var historyFromDate = ""
    private var historyToDate = ""
    private var historyFilteredRecords: List<TransferRecord> = emptyList()
    private var pendingBalanceRefresh = false
    private var pendingBalanceAutoEnable = false
    private var currentPage = ""
    private val navigationStack = mutableListOf<NavigationSnapshot>()
    private var settingsSection = "general"
    private var selectedOtherOperatorKey = ""
    private var pendingCall: (() -> Unit)? = null
    private var pendingCsv = ""

    private lateinit var root: LinearLayout
    private lateinit var pageBody: LinearLayout
    private lateinit var pageTitle: TextView
    private lateinit var backButton: Button

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        window.setSoftInputMode(WindowManager.LayoutParams.SOFT_INPUT_ADJUST_RESIZE)
        if (Build.VERSION.SDK_INT >= 21) runCatching {
            window.javaClass.getMethod("setStatusBarColor", Int::class.javaPrimitiveType).invoke(window, C_BG)
            window.javaClass.getMethod("setNavigationBarColor", Int::class.javaPrimitiveType).invoke(window, C_BG)
        }
        storage = LocalStorage(this)
        settings = storage.loadSettings()
        catalogJson = storage.loadCatalogJson()
        operators = runCatching { validateCatalog(catalogJson) }
            .getOrElse { validateCatalog(DEFAULT_CATALOG_JSON) }
        records = storage.loadRecords()
        customers = storage.loadCustomers()
        buildShell()
        showPage("transfer", remember = false)
        scheduleCatalogRefresh()
        scheduleBalanceRefresh()
        syncCatalogFromInternet(force = false, notifyUser = false)
    }

    override fun onResume() {
        super.onResume()
        if (::storage.isInitialized) {
            settings = storage.loadSettings()
            records = storage.loadRecords()
            customers = storage.loadCustomers()
            if (currentPage == "balances") showPage("balances", remember = false)
        }
    }

    private fun buildShell() {
        root = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setBackgroundColor(C_BG)
            setRtlCompat(this, true)
        }
        val bar = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(dp(18), dp(12), dp(18), dp(12))
            setBackgroundColor(C_BG)
        }
        val brand = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
        brand.addView(text("شرف", 24f, C_TEXT, true))
        brand.addView(text("أداة تحويل الرصيد", 12f, C_MUTED, false))
        bar.addView(brand, LinearLayout.LayoutParams(0, -2, 1f))
        pageTitle = text("التحويل", 15f, C_BLUE, true)
        bar.addView(pageTitle)
        backButton = navButton("رجوع") { navigateBack() }
        bar.addView(backButton, LinearLayout.LayoutParams(dp(72), dp(40)).apply { leftMargin = dp(8) })
        root.addView(bar)

        val divider = View(this).apply { setBackgroundColor(C_RAISED) }
        root.addView(divider, LinearLayout.LayoutParams(-1, dp(1)))

        val scroll = ScrollView(this).apply {
            isFillViewport = true
            clipToPadding = false
            setBackgroundColor(C_BG)
        }
        pageBody = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(14), dp(12), dp(14), dp(20))
        }
        scroll.addView(pageBody)
        root.addView(scroll, LinearLayout.LayoutParams(-1, 0, 1f))

        val nav = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER
            setPadding(dp(8), dp(8), dp(8), dp(8))
            setBackgroundColor(C_PANEL)
        }
        nav.addView(navButton("التحويل") { showPage("transfer") }, LinearLayout.LayoutParams(0, dp(48), 1f))
        nav.addView(navButton("الزبائن") { showPage("customers") }, LinearLayout.LayoutParams(0, dp(48), 1f))
        nav.addView(navButton("السجل") { showPage("history") }, LinearLayout.LayoutParams(0, dp(48), 1f))
        nav.addView(navButton("الأرصدة") { showPage("balances") }, LinearLayout.LayoutParams(0, dp(48), 1f))
        nav.addView(navButton("الإعدادات") { showPage("settings") }, LinearLayout.LayoutParams(0, dp(48), 1f))
        root.addView(nav)
        setContentView(root)
    }

    private fun currentNavigationSnapshot() =
        NavigationSnapshot(currentPage, settingsSection, selectedOtherOperatorKey)

    private fun rememberNavigationState() {
        if (currentPage.isBlank()) return
        val snapshot = currentNavigationSnapshot()
        if (navigationStack.lastOrNull() != snapshot) navigationStack.add(snapshot)
    }

    private fun showPage(page: String, remember: Boolean = true) {
        if (remember && currentPage.isNotBlank() && currentPage != page) rememberNavigationState()
        if (page == "transfer") {
            val persistedCatalog = storage.loadCatalogJson()
            if (persistedCatalog != catalogJson) {
                runCatching { validateCatalog(persistedCatalog) }.onSuccess {
                    catalogJson = persistedCatalog
                    operators = it
                }
            }
        }
        currentPage = page
        pageTitle.text = when (page) {
            "history" -> "السجل والأرباح"
            "settings" -> "الإعدادات"
            "customers" -> "دليل الزبائن"
            "balances" -> "أرصدة الشرائح"
            else -> "التحويل"
        }
        backButton.isEnabled = navigationStack.isNotEmpty() || page != "transfer"
        backButton.alpha = if (backButton.isEnabled) 1f else 0.45f
        pageBody.removeAllViews()
        when (page) {
            "history" -> renderHistory()
            "settings" -> renderSettings()
            "customers" -> renderCustomers()
            "balances" -> renderBalances()
            else -> renderTransfer()
        }
    }

    private fun navigateToSettingsSection(section: String, otherOperatorKey: String = "") {
        rememberNavigationState()
        settingsSection = section
        selectedOtherOperatorKey = otherOperatorKey
        showPage("settings", remember = false)
    }

    private fun navigateBack() {
        if (navigationStack.isNotEmpty()) {
            val previous = navigationStack.removeAt(navigationStack.lastIndex)
            settingsSection = previous.settingsSection
            selectedOtherOperatorKey = previous.selectedOtherOperatorKey
            showPage(previous.page, remember = false)
        } else if (currentPage != "transfer") {
            showPage("transfer", remember = false)
        } else {
            finish()
        }
    }

    @Suppress("DEPRECATION")
    override fun onBackPressed() {
        navigateBack()
    }

    private fun renderTransfer() {
        val card = cardColumn()
        card.addView(text("شرف", 27f, C_TEXT, true))
        card.addView(text("تحويلاتك وحساباتك في مكان واحد", 13f, C_MUTED, false))
        pageBody.addView(card)

        pageBody.addView(label("رقم الهاتف"))
        pageBody.addView(button("اختيار زبون من دليل الزبائن") {
            showPage("customers")
        }, matchWrap())
        val phoneInput = edit("09xxxxxxxx", false, InputType.TYPE_CLASS_PHONE).apply {
            setTextDirectionCompat(this, false)
            gravity = Gravity.CENTER_VERTICAL or Gravity.LEFT
            if (pendingTransferPhone.isNotBlank()) setText(pendingTransferPhone)
        }
        pendingTransferPhone = ""
        pageBody.addView(phoneInput, matchWrap())

        pageBody.addView(label("الشركة"))
        val opEntries = operators.values.toList()
        val opNames = opEntries.map { it.name }
        val opSpinner = spinner(opNames)
        pageBody.addView(opSpinner, matchWrap())
        val detection = text("سيتم التعرف على الشركة تلقائياً من بادئة الرقم، ويمكنك الاختيار يدوياً.", 12f, C_MUTED, false)
        pageBody.addView(detection)

        pageBody.addView(label("فئة التحويل"))
        val denomSpinner = spinner(emptyList())
        pageBody.addView(denomSpinner, matchWrap())

        val priceCard = cardColumn()
        priceCard.addView(text("السعر النهائي", 14f, C_MUTED, true))
        val priceText = text("اختر الشركة والفئة", 23f, C_BLUE, true)
        priceCard.addView(priceText)
        val breakdown = text("يشمل التكلفة والربح حسب إعداداتك", 12f, C_MUTED, false)
        priceCard.addView(breakdown)
        pageBody.addView(priceCard)

        pageBody.addView(label("كود USSD — قابل للتعديل قبل الاتصال"))
        pageBody.addView(text("إذا لم تضف قالب موزع خاصاً بك، يستخدم شرف قائمة التحويل التفاعلية المنشورة للشركة. أكمل طلبات الشبكة بعد فتح الاتصال.", 11f, C_MUTED, false))
        val codeText = edit("سيظهر كود التحويل هنا ويمكنك تعديله قبل الاتصال", false,
            InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_FLAG_NO_SUGGESTIONS).apply {
            setTextDirectionCompat(this, false)
            gravity = Gravity.CENTER_VERTICAL or Gravity.LEFT
            minLines = 2
            maxLines = 4
            setPadding(dp(12), dp(12), dp(12), dp(12))
            background = rounded(C_RAISED, 12)
        }
        pageBody.addView(codeText, matchWrap())
        val credentialStatus = text("حالة بيانات الشركة: اختر الشركة والفئة لعرض المكونات.", 11f, C_MUTED, false)
        pageBody.addView(credentialStatus, matchWrap())
        pageBody.addView(button("فتح إعدادات الشركة المختارة") {
            val phone = cleanSyrianPhone(phoneInput.text.toString())
            val selected = currentOperator(opSpinner.selectedItemPosition, opEntries, phone)
            if (selected == null) toast("اختر الشركة أولاً") else {
                val section = when (selected.type.key) {
                    OperatorType.MTN.key -> "mtn"
                    OperatorType.SYRIATEL.key -> "syriatel"
                    else -> "others"
                }
                navigateToSettingsSection(section, if (section == "others") selected.type.key else "")
            }
        }, matchWrap())

        val actionRow = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL }
        val copyButton = button("نسخ الكود") {
            val code = codeText.text.toString().trim()
            if (code.isBlank()) toast("لا يوجد كود جاهز للنسخ")
            else {
                if (copyToClipboard("Sharaf USSD", code)) toast("تم نسخ كود USSD")
            }
        }
        val executeButton = button("فتح الاتصال") {
            val phone = cleanSyrianPhone(phoneInput.text.toString())
            val op = currentOperator(opSpinner.selectedItemPosition, opEntries, phone)
            val denom = op?.denominations?.getOrNull(denomSpinner.selectedItemPosition)
            val code = codeText.text.toString().trim()
            if (!isValidSyrianMobile(phone) || op == null || denom == null) {
                toast("تحقق من الرقم والشركة والفئة")
            } else if (op.type.key == OperatorType.MTN.key && settings.credentialsFor(OperatorType.MTN.key).pin.isBlank()) {
                toast("أدخل الرقم السري في إعدادات MTN أولاً")
                navigateToSettingsSection("mtn")
            } else if (code.isBlank()) {
                toast("أدخل قالب USSD الصحيح في إعدادات الشركة أولاً")
            } else if (code.length > 120 || code.any { it.isWhitespace() }) {
                toast("الكود المعدل غير صالح: يجب ألا يتجاوز 120 رمزاً أو يحتوي على مسافات")
            } else if (Regex("\\{[^}]+\\}").containsMatchIn(code)) {
                toast("بقي متغير غير مستبدل في الكود. راجع قالب الشركة وإعداداتها قبل الاتصال.")
            } else if (!code.startsWith("*") || !code.endsWith("#")) {
                toast("صيغة USSD يجب أن تبدأ بـ * وتنتهي بـ #")
            } else {
                val price = calculatePrice(op, denom)
                val priceNote = if (price == null) "\nملاحظة: السعر والربح لن يُسجّلا كمبالغ محسوبة حتى تضبط سعر الصرف." else ""
                AlertDialog.Builder(this)
                    .setTitle("مراجعة التحويل")
                    .setMessage("الرقم: $phone\nالشركة: ${op.name}\nالفئة المعروضة في شرف: ${denom.formatUnits()} وحدة\n\nسيتم فتح قائمة USSD؛ أدخل الرقم والمبلغ كما تطلبهما الشبكة. قد لا تُرسل الفئة المختارة تلقائياً.$priceNote\n\nلا يعتبر التحويل ناجحاً حتى تؤكد النتيجة من رد الشركة.")
                    .setNegativeButton("إلغاء", null)
                    .setPositiveButton("متابعة") { _, _ ->
                        val simId = when (op.type.key) {
                            OperatorType.SYRIATEL.key -> settings.syriatelSimId
                            OperatorType.MTN.key -> settings.mtnSimId
                            else -> ""
                        }
                        beginTransfer(code, phone, op, denom, price, simId)
                    }
                    .show()
            }
        }
        actionRow.addView(copyButton, LinearLayout.LayoutParams(0, dp(48), 1f).apply { rightMargin = dp(5) })
        actionRow.addView(executeButton, LinearLayout.LayoutParams(0, dp(48), 1f).apply { leftMargin = dp(5) })
        pageBody.addView(actionRow)

        pageBody.addView(label("مساعد تجميع الفئات"))
        pageBody.addView(text("أدخل كمية الرصيد المطلوبة ليقترح شرف أقرب مجموعة من فئة إلى ثلاث فئات.", 12f, C_MUTED, false))
        val targetInput = edit("الكمية المطلوبة، مثال 2000", false, InputType.TYPE_CLASS_NUMBER or InputType.TYPE_NUMBER_FLAG_DECIMAL)
        pageBody.addView(targetInput, matchWrap())
        val bundleResult = cardColumn()
        bundleResult.addView(text("ستظهر اقتراحات التجميع هنا", 13f, C_MUTED, false))
        val calculateButton = button("احسب أفضل المجموعات") {
            val phone = cleanSyrianPhone(phoneInput.text.toString())
            val op = currentOperator(opSpinner.selectedItemPosition, opEntries, phone)
            val target = targetInput.text.toString().replace(',', '.').toDoubleOrNull()
            bundleResult.removeAllViews()
            if (op == null || target == null || target <= 0.0) {
                toast("اختر شركة وأدخل كمية صحيحة")
            } else {
                runCatching { suggestDenominationBundles(op.denominations, target, 3) }
                    .onSuccess { suggestions ->
                        suggestions.forEachIndexed { index, suggestion ->
                            bundleResult.addView(text("الخطة ${index + 1}: ${suggestion.denominations.joinToString(" + ") { it.formatUnits() }} وحدة", 15f, C_TEXT, true))
                            bundleResult.addView(text("المجموع: ${formatPlainNumber(suggestion.totalUnits)} • الفرق: ${formatPlainNumber(suggestion.difference)}", 12f, C_MUTED, false))
                            suggestion.denominations.forEachIndexed { partIndex, denom ->
                                val p = calculatePrice(op, denom)
                                val code = buildCode(op, phone, denom)
                                val row = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL; gravity = Gravity.CENTER_VERTICAL }
                                row.addView(text("${partIndex + 1}) ${denom.formatUnits()} وحدة • ${p?.third?.let { formatPlainNumber(it) + " ل.س" } ?: "السعر غير محسوب"}", 12f, C_TEXT, false), LinearLayout.LayoutParams(0, -2, 1f))
                                row.addView(button("نسخ الكود") {
                                    if (code.isBlank()) toast("أدخل قالب USSD أولاً") else {
                                        if (copyToClipboard("Sharaf USSD", code)) toast("تم نسخ كود هذه الفئة")
                                    }
                                })
                                bundleResult.addView(row)
                            }
                            val total = suggestion.denominations.map { calculatePrice(op, it)?.third }
                            if (total.all { it != null }) bundleResult.addView(text("إجمالي السعر التقريبي: ${formatPlainNumber(total.sumOf { it ?: 0.0 })} ل.س", 13f, C_BLUE, true))
                            bundleResult.addView(text("كل فئة تنفذ كعملية مستقلة. لا يرسل التطبيق المجموعة تلقائياً.", 11f, C_MUTED, false))
                            bundleResult.addView(separator())
                        }
                    }
                    .onFailure { toast(it.message ?: "تعذر حساب المجموعات") }
            }
        }
        pageBody.addView(calculateButton, matchWrap())
        pageBody.addView(bundleResult, matchWrap())
        pageBody.addView(text("ملاحظة: فتح كود USSD لا يثبت نجاح التحويل. أكّد النتيجة في السجل بعد ظهور رد شركة الاتصالات.", 12f, C_MUTED, false))

        val shortcuts = cardColumn()
        shortcuts.addView(text("أكواد سيريتل السريعة", 16f, C_TEXT, true))
        shortcuts.addView(text("تُستخدم القيم B وC وD وE المحفوظة في إعدادات سيريتل. لا ينفذ شرف العملية تلقائياً؛ يفتح لوحة الاتصال للمراجعة.", 11f, C_MUTED, false))
        shortcuts.addView(button("تحويل رصيد لزبون") { runSyriatelShortcut("credit") }, matchWrap())
        shortcuts.addView(button("معرفة رصيد الوحدات") { runSyriatelShortcut("balance") }, matchWrap())
        shortcuts.addView(button("تغيير الرمز السري للخط") { promptSyriatelPinChange() }, matchWrap())
        pageBody.addView(shortcuts)

        fun refreshPreview() {
            val phone = cleanSyrianPhone(phoneInput.text.toString())
            val detected = detectOperator(phone, operators)
            val op = if (detected != null) operators[detected] else opEntries.getOrNull(opSpinner.selectedItemPosition)
            val denom = op?.denominations?.getOrNull(denomSpinner.selectedItemPosition)
            val code = buildCode(op, phone, denom)
            if (detected != null) {
                detection.text = "تم التعرف تلقائياً: ${operators[detected]?.name}"
            } else if (phone.startsWith("09") && phone.length >= 3) {
                detection.text = "لم يتم التعرف على الشركة؛ اخترها يدوياً من القائمة."
            } else detection.text = "سيتم التعرف على الشركة تلقائياً من بادئة الرقم."
            if (op != null && detected != null) {
                val idx = opEntries.indexOfFirst { it.type == detected }
                if (idx >= 0 && opSpinner.selectedItemPosition != idx) opSpinner.setSelection(idx)
            }
            val selected = if (detected == null) opEntries.getOrNull(opSpinner.selectedItemPosition) else operators[detected]
            val d = selected?.denominations?.getOrNull(denomSpinner.selectedItemPosition)
            if (selected != null) {
                val credentials = settings.credentialsFor(selected.type.key)
                fun state(value: String) = if (value.isBlank()) "غير مدخل" else "مدخل"
                credentialStatus.text = "المكونات: PIN: ${state(credentials.pin)} • BIN: ${state(credentials.binCode)} • رمز الموزع: ${state(credentials.distributorCode)} • كلمة المرور: ${state(credentials.distributorPassword)}"
                val p = d?.let { calculatePrice(selected, it) }
                if (d == null) priceText.text = "اختر الفئة"
                else if (p == null) priceText.text = "أدخل سعر الصرف إذا كانت الفئة بالدولار"
                else priceText.text = "${formatPlainNumber(p.third)} ل.س"
                breakdown.text = if (p == null) "تعذر حساب السعر" else "التكلفة: ${formatPlainNumber(p.first)} • الربح: ${formatPlainNumber(p.second)} ل.س"
                codeText.setText(code)
                codeText.setSelection(codeText.text.length)
            } else {
                priceText.text = "اختر الشركة والفئة"
                breakdown.text = "يشمل التكلفة والربح حسب إعداداتك"
                credentialStatus.text = "اختر الشركة لعرض حالة PIN وBIN ورمز الموزع وكلمة المرور."
                codeText.setText("")
                codeText.hint = "أدخل رقم هاتف صحيحاً واختر الشركة"
            }
        }

        fun updateDenominations(operatorIndex: Int) {
            val op = opEntries.getOrNull(operatorIndex)
            val labels = op?.denominations?.map { d ->
                val p = calculatePrice(op, d)?.third
                if (p == null) "${d.formatUnits()} وحدة" else "${d.formatUnits()} وحدة • ${formatPlainNumber(p)} ل.س"
            } ?: emptyList()
            denomSpinner.adapter = ArrayAdapter(this, android.R.layout.simple_spinner_dropdown_item, labels)
            if (labels.isNotEmpty()) denomSpinner.setSelection(0)
            refreshPreview()
        }

        opSpinner.onItemSelectedListener = object : AdapterView.OnItemSelectedListener {
            override fun onNothingSelected(parent: AdapterView<*>?) {}
            override fun onItemSelected(parent: AdapterView<*>?, view: View?, position: Int, id: Long) { updateDenominations(position) }
        }
        denomSpinner.onItemSelectedListener = object : AdapterView.OnItemSelectedListener {
            override fun onNothingSelected(parent: AdapterView<*>?) {}
            override fun onItemSelected(parent: AdapterView<*>?, view: View?, position: Int, id: Long) { refreshPreview() }
        }
        phoneInput.addTextChangedListener(object : TextWatcher {
            override fun beforeTextChanged(s: CharSequence?, start: Int, count: Int, after: Int) {}
            override fun onTextChanged(s: CharSequence?, start: Int, before: Int, count: Int) {
                val found = detectOperator(cleanSyrianPhone(s.toString()), operators)
                if (found != null) {
                    val idx = opEntries.indexOfFirst { it.type == found }
                    if (idx >= 0 && opSpinner.selectedItemPosition != idx) opSpinner.setSelection(idx)
                }
                refreshPreview()
            }
            override fun afterTextChanged(s: Editable?) {}
        })
        if (opEntries.isNotEmpty()) updateDenominations(0)
    }

    private fun currentOperator(index: Int, entries: List<OperatorData>, phone: String): OperatorData? {
        val detected = detectOperator(phone, operators)
        return if (detected != null) operators[detected] else entries.getOrNull(index)
    }

    private fun buildCode(op: OperatorData?, phone: String, denom: Denomination?): String {
        if (op == null) return ""
        // Carrier-published interactive transfer menus are safe fallbacks when a reseller template is not configured.
        val template = when (op.type.key) {
            OperatorType.SYRIATEL.key -> settings.syriatelTemplate.ifBlank { "*1233#" }
            OperatorType.MTN.key -> settings.mtnTemplate.ifBlank { "*150*{PIN}*{PHONE}*{AMOUNT}#" }
            else -> op.ussdTemplate
        }
        val credentials = settings.credentialsFor(op.type.key)
        if (op.type.key == OperatorType.MTN.key && credentials.pin.isBlank()) return ""
        return buildUssdCode(template, phone, denom, credentials.pin, credentials.binCode,
            credentials.distributorCode, credentials.distributorPassword)
    }

    private fun calculatePrice(op: OperatorData, denom: Denomination): Triple<Double, Double, Double>? =
        runCatching { computePrice(op, denom, settings) }.getOrNull()

    private fun beginTransfer(code: String, phone: String, op: OperatorData, denom: Denomination, price: Triple<Double, Double, Double>?, simId: String) {
        val direct = Build.VERSION.SDK_INT < 23 || checkSelfPermissionCompat(Manifest.permission.CALL_PHONE)
        val action: () -> Unit = {
            runCatching {
                val directAllowed = Build.VERSION.SDK_INT < 23 || checkSelfPermissionCompat(Manifest.permission.CALL_PHONE)
                executeUssdCall(this, code, simId, directAllowed)
                val now = System.currentTimeMillis()
                val stamp = SimpleDateFormat("yyyy-MM-dd HH:mm", Locale.US).format(Date(now))
                records = listOf(TransferRecord(
                    id = now, timestamp = now, dateTimeText = stamp, phone = phone,
                    operator = op.type, units = denom.units,
                    baseCostSyp = price?.first ?: 0.0, profitSyp = price?.second ?: 0.0,
                    finalPriceSyp = price?.third ?: 0.0, status = TransferStatus.PENDING
                )) + records
                storage.saveRecords(records)
                toast("تم فتح كود USSD؛ العملية بانتظار تأكيدك في السجل")
            }.onFailure { toast("تعذر فتح كود التحويل: ${it.message ?: "خطأ"}") }
            Unit
        }
        if (Build.VERSION.SDK_INT >= 23 && !direct) {
            pendingCall = action
            requestPermissions(arrayOf(Manifest.permission.CALL_PHONE), REQ_CALL_PHONE)
        } else action()
    }

    private fun renderHistory() {
        pageBody.addView(text("التاريخ الهجري اليوم: ${hijriDateLabel(Date())}", 13f, C_BLUE, true))
        val search = edit("ابحث بالاسم أو رقم الهاتف أو الشركة", false, InputType.TYPE_CLASS_TEXT)
        search.setText(historySearchQuery)
        pageBody.addView(search, matchWrap())

        val dateRow = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL }
        fun dateLabel(value: String, emptyText: String) = if (value.isBlank()) emptyText else value
        dateRow.addView(button("من: ${dateLabel(historyFromDate, "البداية")}") {
            val current = parseHistoryDate(historyFromDate)
            DatePickerDialog(this, { _, year, month, day ->
                historyFromDate = String.format(Locale.US, "%04d-%02d-%02d", year, month + 1, day)
                renderHistory()
            }, current.get(Calendar.YEAR), current.get(Calendar.MONTH), current.get(Calendar.DAY_OF_MONTH)).show()
        }, LinearLayout.LayoutParams(0, dp(44), 1f).apply { rightMargin = dp(4) })
        dateRow.addView(button("إلى: ${dateLabel(historyToDate, "النهاية")}") {
            val current = parseHistoryDate(historyToDate)
            DatePickerDialog(this, { _, year, month, day ->
                historyToDate = String.format(Locale.US, "%04d-%02d-%02d", year, month + 1, day)
                renderHistory()
            }, current.get(Calendar.YEAR), current.get(Calendar.MONTH), current.get(Calendar.DAY_OF_MONTH)).show()
        }, LinearLayout.LayoutParams(0, dp(44), 1f).apply { leftMargin = dp(4) })
        pageBody.addView(dateRow)
        val quickRow = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL }
        quickRow.addView(button("عمليات اليوم") {
            val today = todayKey()
            historyFromDate = today
            historyToDate = today
            renderHistory()
        }, LinearLayout.LayoutParams(0, dp(42), 1f).apply { rightMargin = dp(4) })
        quickRow.addView(button("مسح التصفية") {
            historyFromDate = ""
            historyToDate = ""
            historySearchQuery = ""
            renderHistory()
        }, LinearLayout.LayoutParams(0, dp(42), 1f).apply { leftMargin = dp(4) })
        pageBody.addView(quickRow)
        pageBody.addView(button("تصدير النتائج المعروضة إلى Excel / CSV") {
            exportCsv(historyFilteredRecords)
        }, matchWrap())

        val results = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
        pageBody.addView(results, matchWrap())

        fun renderResults() {
            val query = historySearchQuery.trim().lowercase(Locale.ROOT)
            val filtered = records.filter { record ->
                val date = record.dateTimeText.take(10)
                val matchesSearch = query.isBlank() ||
                    record.phone.lowercase(Locale.ROOT).contains(query) ||
                    record.operator.displayName.lowercase(Locale.ROOT).contains(query) ||
                    record.operator.key.lowercase(Locale.ROOT).contains(query) ||
                    customers.any { it.phone == record.phone && it.name.lowercase(Locale.ROOT).contains(query) }
                val matchesStart = historyFromDate.isBlank() || date >= historyFromDate
                val matchesEnd = historyToDate.isBlank() || date <= historyToDate
                matchesSearch && matchesStart && matchesEnd
            }.sortedByDescending { it.timestamp }
            historyFilteredRecords = filtered
            results.removeAllViews()

            val successful = filtered.filter { it.status == TransferStatus.SUCCEEDED }
            val summary = cardColumn()
            summary.addView(text("ملخص النتائج", 16f, C_TEXT, true))
            summary.addView(text("عدد العمليات: ${filtered.size} • الناجحة: ${successful.size}", 13f, C_MUTED, false))
            summary.addView(text("إجمالي المبيعات: ${formatPlainNumber(successful.sumOf { it.finalPriceSyp })} ل.س", 14f, C_TEXT, true))
            summary.addView(text("الربح المحقق: ${formatPlainNumber(successful.sumOf { it.profitSyp })} ل.س", 17f, C_BLUE, true))
            results.addView(summary)

            if (filtered.isEmpty()) {
                results.addView(text("لا توجد عمليات تطابق البحث أو الفترة المحددة.", 14f, C_MUTED, false))
            }
            filtered.forEach { record ->
                val item = cardColumn()
                item.addView(text(record.phone, 17f, C_TEXT, true))
                item.addView(text("${record.operator.displayName} • ${record.dateTimeText}", 12f, C_MUTED, false))
                item.addView(text("الفئة ${formatPlainNumber(record.units)} وحدة • السعر ${formatPlainNumber(record.finalPriceSyp)} ل.س", 13f, C_TEXT, false))
                item.addView(text("الحالة: ${record.status.title}", 13f,
                    if (record.status == TransferStatus.SUCCEEDED) C_BLUE else C_MUTED, true))
                item.addView(text("الربح المحتسب: ${formatPlainNumber(if (record.status == TransferStatus.SUCCEEDED) record.profitSyp else 0.0)} ل.س", 12f, C_MUTED, false))
                val row = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL }
                if (record.status == TransferStatus.PENDING) {
                    row.addView(button("تأكيد النجاح") { updateRecord(record.id, TransferStatus.SUCCEEDED) },
                        LinearLayout.LayoutParams(0, dp(42), 1f).apply { rightMargin = dp(4) })
                    row.addView(button("تأكيد الفشل") { updateRecord(record.id, TransferStatus.FAILED) },
                        LinearLayout.LayoutParams(0, dp(42), 1f).apply { leftMargin = dp(4) })
                } else {
                    row.addView(button("تغيير الحالة") {
                        val names = arrayOf("بانتظار التأكيد", "ناجحة", "فاشلة")
                        AlertDialog.Builder(this).setTitle("تعديل حالة العملية")
                            .setItems(names) { _, which -> updateRecord(record.id, TransferStatus.values()[which]) }.show()
                    }, LinearLayout.LayoutParams(0, dp(42), 1f))
                }
                row.addView(button("حذف") {
                    AlertDialog.Builder(this).setMessage("حذف هذه العملية؟").setNegativeButton("إلغاء", null)
                        .setPositiveButton("حذف") { _, _ ->
                            records = records.filterNot { it.id == record.id }
                            storage.saveRecords(records)
                            renderHistory()
                        }.show()
                }, LinearLayout.LayoutParams(0, dp(42), 1f).apply { leftMargin = dp(6) })
                item.addView(row)
                results.addView(item)
            }
        }

        search.addTextChangedListener(object : TextWatcher {
            override fun beforeTextChanged(s: CharSequence?, start: Int, count: Int, after: Int) {}
            override fun onTextChanged(s: CharSequence?, start: Int, before: Int, count: Int) {
                historySearchQuery = s?.toString().orEmpty()
                renderResults()
            }
            override fun afterTextChanged(s: Editable?) {}
        })
        renderResults()
    }

    private fun parseHistoryDate(value: String): Calendar {
        val calendar = Calendar.getInstance()
        if (value.isNotBlank()) runCatching {
            val date = SimpleDateFormat("yyyy-MM-dd", Locale.US).parse(value)
            if (date != null) calendar.time = date
        }
        return calendar
    }

    private fun hijriDateLabel(date: Date): String {
        val monthNames = arrayOf("محرم", "صفر", "ربيع الأول", "ربيع الآخر", "جمادى الأولى", "جمادى الآخرة",
            "رجب", "شعبان", "رمضان", "شوال", "ذو القعدة", "ذو الحجة")
        if (Build.VERSION.SDK_INT >= 24) runCatching {
            val type = Class.forName("android.icu.util.IslamicCalendar")
            val calendar = type.getConstructor().newInstance()
            type.getMethod("setTime", Date::class.java).invoke(calendar, date)
            val get = type.getMethod("get", Int::class.javaPrimitiveType)
            val year = get.invoke(calendar, Calendar.YEAR) as Int
            val month = get.invoke(calendar, Calendar.MONTH) as Int
            val day = get.invoke(calendar, Calendar.DAY_OF_MONTH) as Int
            return "$day ${monthNames[month.coerceIn(0, 11)]} $year هـ"
        }
        val millis = date.time
        val julianDay = kotlin.math.floor(millis / 86400000.0 + 2440587.5).toInt()
        val year = kotlin.math.floor((30.0 * (julianDay - 1948440) + 10646.0) / 10631.0).toInt()
        fun islamicToJulian(y: Int, m: Int, d: Int): Int =
            d + kotlin.math.ceil(29.5 * (m - 1)).toInt() + (y - 1) * 354 +
                kotlin.math.floor((3 + 11.0 * y) / 30.0).toInt() + 1948439
        val month = (kotlin.math.ceil((julianDay - (29.0 + islamicToJulian(year, 1, 1))) / 29.5).toInt() + 1).coerceIn(1, 12)
        val day = julianDay - islamicToJulian(year, month, 1) + 1
        return "$day ${monthNames[month - 1]} $year هـ (تقريبي)"
    }

    private fun updateRecord(id: Long, status: TransferStatus) {
        records = records.map { if (it.id == id) it.copy(status = status) else it }
        storage.saveRecords(records)
        showPage("history")
    }

    private fun renderBalances() {
        pageBody.addView(text("أرصدة الشرائح والمحاسبة", 19f, C_TEXT, true))
        pageBody.addView(text("يعرض شرف آخر رد وصل من شبكة كل شركة، وإجمالي الرصيد الذي حوّلته العمليات الناجحة المسجلة داخل التطبيق.", 12f, C_MUTED, false))

        fun addCarrierCard(key: String, title: String) {
            val snapshot = storage.loadBalanceSnapshot(key)
            val transferred = records.filter { it.operator.key == key && it.status == TransferStatus.SUCCEEDED }.sumOf { it.units }
            val pending = records.count { it.operator.key == key && it.status == TransferStatus.PENDING }
            val card = cardColumn()
            card.addView(text(title, 17f, C_TEXT, true))
            card.addView(text(
                snapshot.amount?.let { "الرصيد المتبقي حسب رد الشبكة: ${formatPlainNumber(it)}" }
                    ?: "الرصيد الرقمي: لم يُستخرج بعد",
                15f, C_BLUE, true
            ))
            card.addView(text("إجمالي ما حُوّل بنجاح عبر شرف: ${formatPlainNumber(transferred)} وحدة", 13f, C_TEXT, false))
            card.addView(text("عمليات بانتظار التأكيد: $pending", 12f, C_MUTED, false))
            if (snapshot.responseText.isNotBlank()) {
                card.addView(text("رد الشركة: ${snapshot.responseText}", 12f, C_MUTED, false))
            }
            if (snapshot.updatedAt > 0L) {
                val stamp = SimpleDateFormat("yyyy-MM-dd HH:mm:ss", Locale.US).format(Date(snapshot.updatedAt))
                card.addView(text("آخر استعلام ناجح: $stamp", 11f, C_MUTED, false))
            } else {
                card.addView(text("لم يصل استعلام ناجح بعد", 11f, C_MUTED, false))
            }
            if (snapshot.error.isNotBlank()) {
                card.addView(text("حالة الاستعلام: ${snapshot.error}", 12f, Color.rgb(235, 165, 90), false))
            }
            pageBody.addView(card)
        }
        addCarrierCard(OperatorType.MTN.key, "رصيد شريحة MTN")
        addCarrierCard(OperatorType.SYRIATEL.key, "رصيد شريحة سيريتل")

        pageBody.addView(separator())
        pageBody.addView(text("تحديث الأرصدة تلقائياً", 16f, C_TEXT, true))
        val intervalValues = listOf(15, 30, 60, 120, 360, 720, 1440)
        val intervalLabels = listOf("كل 15 دقيقة (أدنى مدة للنظام)", "كل 30 دقيقة", "كل ساعة", "كل ساعتين", "كل 6 ساعات", "كل 12 ساعة", "كل 24 ساعة")
        val intervalSpinner = spinner(intervalLabels)
        val selected = intervalValues.indexOf(settings.balanceRefreshMinutes).let { if (it < 0) 2 else it }
        intervalSpinner.setSelection(selected)
        pageBody.addView(label("الفترة بين الاستعلامات"))
        pageBody.addView(intervalSpinner, matchWrap())
        pageBody.addView(button("حفظ فترة التحديث") {
            val minutes = intervalValues.getOrElse(intervalSpinner.selectedItemPosition) { 60 }
            val updated = settings.copy(balanceRefreshMinutes = minutes)
            if (storage.saveSettings(updated)) {
                settings = storage.loadSettings()
                scheduleBalanceRefresh()
                toast("تم حفظ فترة التحديث")
            } else toast("تعذر حفظ فترة التحديث")
        })
        pageBody.addView(button(if (settings.balanceAutoRefreshEnabled) "إيقاف التحديث التلقائي" else "تفعيل التحديث التلقائي") {
            if (!settings.balanceAutoRefreshEnabled && Build.VERSION.SDK_INT >= 23 &&
                checkSelfPermission(Manifest.permission.CALL_PHONE) != PackageManager.PERMISSION_GRANTED) {
                pendingBalanceAutoEnable = true
                requestPermissions(arrayOf(Manifest.permission.CALL_PHONE), REQ_BALANCE_PERMISSION)
            } else {
                updateBalanceAutoRefresh(!settings.balanceAutoRefreshEnabled)
            }
        })
        pageBody.addView(button("استعلام عن الشريحتين الآن") {
            if (Build.VERSION.SDK_INT >= 23 &&
                checkSelfPermission(Manifest.permission.CALL_PHONE) != PackageManager.PERMISSION_GRANTED) {
                pendingBalanceRefresh = true
                requestPermissions(arrayOf(Manifest.permission.CALL_PHONE), REQ_BALANCE_PERMISSION)
            } else {
                enqueueBalanceRefresh()
            }
        })
        pageBody.addView(text(
            if (Build.VERSION.SDK_INT >= 26)
                "يتطلب الاستعلام التلقائي Android 8.0 أو أحدث، وإذن الاتصال، وكود استعلام معتمداً وشريحة محددة لكل شركة. قد يؤخر Android التنفيذ في وضع توفير الطاقة."
            else
                "هذا الهاتف لا يدعم قراءة رد USSD في الخلفية. يمكن استخدام كود الاستعلام يدوياً من تطبيق الهاتف.",
            11f, C_MUTED, false
        ))
        pageBody.addView(text("ملاحظة: إجمالي التحويلات يعتمد على العمليات التي أكدت نجاحها داخل سجل شرف فقط؛ التحويلات الخارجية لا تُضاف تلقائياً دون سجل من شركة الاتصالات.", 11f, C_MUTED, false))
    }

    private fun updateBalanceAutoRefresh(enabled: Boolean) {
        val updated = settings.copy(balanceAutoRefreshEnabled = enabled)
        if (!storage.saveSettings(updated)) {
            toast("تعذر حفظ إعداد التحديث التلقائي")
            return
        }
        settings = storage.loadSettings()
        scheduleBalanceRefresh()
        toast(if (enabled) "تم تفعيل التحديث الدوري للأرصدة" else "تم إيقاف التحديث الدوري")
        showPage("balances")
    }

    private fun scheduleBalanceRefresh() {
        val workManager = WorkManager.getInstance(this)
        if (!settings.balanceAutoRefreshEnabled) {
            workManager.cancelUniqueWork(BALANCE_WORK_NAME)
            return
        }
        val minutes = settings.balanceRefreshMinutes.coerceIn(15, 1440)
        val request = PeriodicWorkRequestBuilder<UssdBalanceWorker>(minutes.toLong(), TimeUnit.MINUTES).build()
        workManager.enqueueUniquePeriodicWork(BALANCE_WORK_NAME, ExistingPeriodicWorkPolicy.REPLACE, request)
    }

    private fun enqueueBalanceRefresh() {
        val request = OneTimeWorkRequestBuilder<UssdBalanceWorker>().build()
        WorkManager.getInstance(this).enqueueUniqueWork(
            "$BALANCE_WORK_NAME-manual",
            ExistingWorkPolicy.REPLACE,
            request
        )
        toast("بدأ شرف الاستعلام عن الأرصدة. افتح الصفحة مجدداً لعرض آخر رد وصل.")
    }

    private fun renderCustomers() {
        pageBody.addView(text("دليل الزبائن الدائم", 19f, C_TEXT, true))
        pageBody.addView(text("اختر اسم الزبون لتعبئة رقم هاتفه مباشرة في صفحة التحويل.", 12f, C_MUTED, false))
        val search = edit("ابحث باسم الزبون أو رقم الهاتف", false, InputType.TYPE_CLASS_TEXT)
        pageBody.addView(search, matchWrap())

        val actions = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL }
        actions.addView(button("إضافة يدوية") { showCustomerDialog() },
            LinearLayout.LayoutParams(0, dp(46), 1f).apply { rightMargin = dp(4) })
        actions.addView(button("من جهات الاتصال") {
            runCatching {
                val intent = Intent(Intent.ACTION_PICK, ContactsContract.CommonDataKinds.Phone.CONTENT_URI)
                startActivityForResult(intent, REQ_PICK_CONTACT)
            }.onFailure { toast("تعذر فتح جهات الاتصال: ${it.message ?: "خطأ"}") }
        }, LinearLayout.LayoutParams(0, dp(46), 1f).apply { leftMargin = dp(4) })
        pageBody.addView(actions)
        pageBody.addView(text("عدد الزبائن المحفوظين: ${customers.size}", 12f, C_BLUE, true))

        val list = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
        pageBody.addView(list, matchWrap())

        fun renderList(queryRaw: String) {
            val query = queryRaw.trim().lowercase(Locale.ROOT)
            val filtered = customers.filter {
                query.isBlank() || it.name.lowercase(Locale.ROOT).contains(query) || it.phone.contains(query)
            }.sortedBy { it.name.lowercase(Locale.ROOT) }
            list.removeAllViews()
            if (filtered.isEmpty()) {
                list.addView(text(if (customers.isEmpty()) "لا يوجد زبائن بعد. أضف زبوناً يدوياً أو من جهات الاتصال." else "لا توجد أسماء تطابق البحث.", 14f, C_MUTED, false))
            }
            filtered.forEach { customer ->
                val card = cardColumn()
                card.addView(text(customer.name, 17f, C_TEXT, true))
                card.addView(text(customer.phone, 13f, C_MUTED, false))
                val row = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL }
                row.addView(button("اختيار للتحويل") {
                    pendingTransferPhone = customer.phone
                    showPage("transfer")
                }, LinearLayout.LayoutParams(0, dp(42), 1f).apply { rightMargin = dp(3) })
                row.addView(button("تعديل") { showCustomerDialog(customer) },
                    LinearLayout.LayoutParams(0, dp(42), 1f).apply { leftMargin = dp(3); rightMargin = dp(3) })
                row.addView(button("حذف") {
                    AlertDialog.Builder(this).setMessage("حذف الزبون ${customer.name} من الدليل؟")
                        .setNegativeButton("إلغاء", null)
                        .setPositiveButton("حذف") { _, _ ->
                            customers = customers.filterNot { it.phone == customer.phone }
                            storage.saveCustomers(customers)
                            renderCustomers()
                        }.show()
                }, LinearLayout.LayoutParams(0, dp(42), 1f).apply { leftMargin = dp(3) })
                card.addView(row)
                list.addView(card)
            }
        }

        search.addTextChangedListener(object : TextWatcher {
            override fun beforeTextChanged(s: CharSequence?, start: Int, count: Int, after: Int) {}
            override fun onTextChanged(s: CharSequence?, start: Int, before: Int, count: Int) {
                renderList(s?.toString().orEmpty())
            }
            override fun afterTextChanged(s: Editable?) {}
        })
        renderList("")
    }

    private fun showCustomerDialog(existing: Customer? = null) {
        val content = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(20), dp(8), dp(20), dp(4))
        }
        val name = edit("اسم الزبون", false, InputType.TYPE_CLASS_TEXT).apply { setText(existing?.name.orEmpty()) }
        val phone = edit("رقم الهاتف السوري", false, InputType.TYPE_CLASS_PHONE).apply { setText(existing?.phone.orEmpty()) }
        content.addView(label("اسم الزبون"))
        content.addView(name, matchWrap())
        content.addView(label("رقم الهاتف"))
        content.addView(phone, matchWrap())
        AlertDialog.Builder(this)
            .setTitle(if (existing == null) "إضافة زبون" else "تعديل بيانات الزبون")
            .setView(content)
            .setNegativeButton("إلغاء", null)
            .setPositiveButton("حفظ") { _, _ ->
                runCatching {
                    val existingBase = if (existing == null) customers else customers.filterNot { it.phone == existing.phone }
                    customers = addOrUpdateCustomer(existingBase, name.text.toString(), phone.text.toString())
                    check(storage.saveCustomers(customers)) { "تعذر حفظ دليل الزبائن" }
                }.onSuccess {
                    toast("تم حفظ بيانات الزبون")
                    showPage("customers")
                }.onFailure { toast(it.message ?: "تعذر حفظ الزبون") }
            }
            .show()
    }

    private fun savePickedContact(data: Intent?) {
        val uri = data?.data ?: return
        runCatching {
            val projection = arrayOf(
                ContactsContract.CommonDataKinds.Phone.DISPLAY_NAME,
                ContactsContract.CommonDataKinds.Phone.NUMBER
            )
            val cursor = contentResolver.query(uri, projection, null, null, null)
                ?: error("تعذر قراءة جهة الاتصال")
            cursor.use {
                if (!it.moveToFirst()) error("لم يتم العثور على رقم الهاتف")
                val name = it.getString(0).orEmpty()
                val phone = it.getString(1).orEmpty()
                customers = addOrUpdateCustomer(customers, name, phone)
                check(storage.saveCustomers(customers)) { "تعذر حفظ جهة الاتصال" }
            }
        }.onSuccess {
            toast("تمت إضافة الزبون إلى دليل شرف")
            showPage("customers")
        }.onFailure { toast(it.message ?: "تعذر استيراد جهة الاتصال") }
    }

    private fun renderSettings() {
        pageBody.addView(text("إعدادات شرف", 19f, C_TEXT, true))
        pageBody.addView(text("كل شركة لها بيانات اتصال مستقلة. اختر تبويب الشركة التي تريد تعديلها.", 12f, C_MUTED, false))
        val tabs = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL }
        listOf(
            "general" to "عام",
            "mtn" to "MTN",
            "syriatel" to "سيريتل",
            "others" to "شركات أخرى"
        ).forEach { (key, title) ->
            val tab = navButton(title) {
                navigateToSettingsSection(key)
            }
            tabs.addView(tab, LinearLayout.LayoutParams(0, dp(44), 1f).apply {
                leftMargin = dp(2); rightMargin = dp(2)
            })
        }
        pageBody.addView(tabs, matchWrap())
        pageBody.addView(separator())

        when (settingsSection) {
            "mtn" -> renderOperatorSettings(OperatorType.MTN.key)
            "syriatel" -> renderOperatorSettings(OperatorType.SYRIATEL.key)
            "others" -> renderOtherOperatorsSettings()
            else -> renderGeneralSettings()
        }
    }

    private fun renderGeneralSettings() {
        pageBody.addView(text("الإعدادات العامة والتسعير", 16f, C_TEXT, true))
        val rate = settingField("سعر صرف الدولار بالليرة السورية", settings.usdRate.toString(), false,
            InputType.TYPE_CLASS_NUMBER or InputType.TYPE_NUMBER_FLAG_DECIMAL)
        val profit = settingField("قيمة الربح (${if (settings.profitType == "PERCENT") "%" else "ل.س"})",
            settings.profitValue.toString(), false,
            InputType.TYPE_CLASS_NUMBER or InputType.TYPE_NUMBER_FLAG_DECIMAL)
        val profitTypeSpinner = spinner(listOf("نسبة مئوية", "مبلغ ثابت"))
        profitTypeSpinner.setSelection(if (settings.profitType == "FIXED") 1 else 0)
        pageBody.addView(label("نوع الربح")); pageBody.addView(profitTypeSpinner, matchWrap())
        val roundingSpinner = spinner(listOf("بدون تقريب", "1 ل.س", "5 ل.س", "10 ل.س"))
        roundingSpinner.setSelection(when (settings.roundingStep) { 0 -> 0; 5 -> 2; 10 -> 3; else -> 1 })
        pageBody.addView(label("تقريب السعر النهائي")); pageBody.addView(roundingSpinner, matchWrap())
        pageBody.addView(text("إعدادات MTN وبيانات سيريتل وأكواد الشركات الأخرى موجودة في تبويبات مستقلة.", 12f, C_MUTED, false))
        val lastCatalogUpdate = storage.loadCatalogLastUpdate()
        val lastCatalogLabel = if (lastCatalogUpdate <= 0L) "لم ينجح التحديث بعد" else
            SimpleDateFormat("yyyy-MM-dd HH:mm", Locale.US).format(Date(lastCatalogUpdate))
        pageBody.addView(text("آخر تحديث ناجح للفئات عبر الإنترنت: $lastCatalogLabel", 11f, C_MUTED, false))
        pageBody.addView(text("تحديث تلقائي كل 24 ساعة عند توفر الإنترنت، مع الاحتفاظ بالقائمة السابقة عند فشل الاتصال.", 11f, C_MUTED, false))
        pageBody.addView(button("تحديث الفئات من الإنترنت الآن") { syncCatalogFromInternet(force = true, notifyUser = true) })
        pageBody.addView(button("حفظ الإعدادات العامة") {
            val rateValue = rate.text.toString().replace(',', '.').toDoubleOrNull() ?: 0.0
            val profitValue = profit.text.toString().replace(',', '.').toDoubleOrNull()
            if (!rateValue.isFinite() || rateValue < 0 || profitValue == null || !profitValue.isFinite() || profitValue < 0) {
                toast("تحقق من سعر الصرف وقيمة الربح")
            } else {
                settings = settings.copy(
                    usdRate = rateValue,
                    profitType = if (profitTypeSpinner.selectedItemPosition == 1) "FIXED" else "PERCENT",
                    profitValue = profitValue,
                    roundingStep = when (roundingSpinner.selectedItemPosition) { 0 -> 0; 2 -> 5; 3 -> 10; else -> 1 }
                )
                val saved = storage.saveSettings(settings)
                val restored = storage.loadSettings()
                val verified = saved && restored.usdRate == settings.usdRate &&
                    restored.profitType == settings.profitType && restored.profitValue == settings.profitValue &&
                    restored.roundingStep == settings.roundingStep
                if (verified) {
                    settings = restored
                    toast("تم حفظ الإعدادات العامة والتحقق من بقائها بعد إعادة القراءة")
                } else {
                    toast("تعذر التحقق من حفظ الإعدادات. لم يتم الإعلان عن نجاح الحفظ.")
                }
            }
        })
        pageBody.addView(text("البيانات السرية لا تظهر في هذا التبويب. افتح تبويب الشركة لإدخال PIN وBIN ورمز الموزع وكلمة المرور.", 11f, C_MUTED, false))
        if (Build.VERSION.SDK_INT >= 23) {
            pageBody.addView(separator())
            pageBody.addView(text("أذونات التطبيق", 15f, C_TEXT, true))
            pageBody.addView(button("إعدادات أذونات شرف") {
                startActivity(Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS, Uri.parse("package:$packageName")))
            })
        }
        renderSimMappingSettings()
    }

    private fun renderSimMappingSettings() {
        pageBody.addView(separator())
        pageBody.addView(text("تحديد شرائح MTN وسيريتل", 16f, C_TEXT, true))
        pageBody.addView(text("اختر الشريحة الفعلية لكل شركة حتى يستخدمها شرف في التحويل والاستعلام عن الرصيد.", 12f, C_MUTED, false))
        if (Build.VERSION.SDK_INT < 23) {
            pageBody.addView(text("اختيار الشريحة من داخل التطبيق يحتاج Android 6.0 أو أحدث؛ سيستخدم الهاتف الشريحة الافتراضية.", 12f, C_MUTED, false))
            return
        }
        if (availableSims.isEmpty()) {
            pageBody.addView(button("التعرف على شرائح الهاتف") {
                if (checkSelfPermissionCompat(Manifest.permission.READ_PHONE_STATE)) {
                    availableSims = getAvailableSims(this)
                    showPage("settings")
                } else requestPermissions(arrayOf(Manifest.permission.READ_PHONE_STATE), REQ_READ_PHONE)
            })
            return
        }
        val choices = listOf("الشريحة الافتراضية") + availableSims.map { it.label }
        val mtnSpinner = spinner(choices)
        val syriatelSpinner = spinner(choices)
        val mtnIndex = availableSims.indexOfFirst { it.id == settings.mtnSimId }
        val syriatelIndex = availableSims.indexOfFirst { it.id == settings.syriatelSimId }
        mtnSpinner.setSelection(if (mtnIndex < 0) 0 else mtnIndex + 1)
        syriatelSpinner.setSelection(if (syriatelIndex < 0) 0 else syriatelIndex + 1)
        pageBody.addView(label("الشريحة المخصصة لشركة MTN"))
        pageBody.addView(mtnSpinner, matchWrap())
        pageBody.addView(label("الشريحة المخصصة لشركة سيريتل"))
        pageBody.addView(syriatelSpinner, matchWrap())
        pageBody.addView(button("حفظ تعيين الشرائح") {
            val mtnId = if (mtnSpinner.selectedItemPosition == 0) "" else availableSims.getOrNull(mtnSpinner.selectedItemPosition - 1)?.id.orEmpty()
            val syriatelId = if (syriatelSpinner.selectedItemPosition == 0) "" else availableSims.getOrNull(syriatelSpinner.selectedItemPosition - 1)?.id.orEmpty()
            val updated = settings.copy(mtnSimId = mtnId, syriatelSimId = syriatelId)
            val saved = storage.saveSettings(updated)
            val restored = storage.loadSettings()
            if (saved && restored.mtnSimId == mtnId && restored.syriatelSimId == syriatelId) {
                settings = restored
                scheduleBalanceRefresh()
                toast("تم حفظ تعيين الشريحتين")
            } else toast("تعذر حفظ تعيين الشرائح")
        })
        pageBody.addView(button("تحديث قائمة الشرائح") {
            availableSims = getAvailableSims(this)
            showPage("settings")
        })
    }

    private fun renderOperatorSettings(operatorKey: String) {
        val operator = operators.values.firstOrNull { it.type.key == operatorKey }
        if (operator == null) {
            pageBody.addView(text("لم يتم العثور على الشركة في قائمة الشركات.", 14f, C_MUTED, false))
            return
        }

        val displayName = operator.name
        val isMtn = operatorKey == OperatorType.MTN.key
        val isSyriatel = operatorKey == OperatorType.SYRIATEL.key
        val isBuiltInCarrier = isMtn || isSyriatel
        val currentCredentials = settings.credentialsFor(operatorKey)

        pageBody.addView(text("إعدادات $displayName", 18f, C_TEXT, true))
        pageBody.addView(text(
            if (isBuiltInCarrier) "أدخل بيانات الشريحة مرة واحدة. يحتفظ شرف بإعدادات كل شركة بشكل مستقل."
            else "بيانات هذه الشركة مستقلة عن بقية الشركات.",
            12f, C_MUTED, false
        ))

        fun addField(target: LinearLayout, hint: String, value: String, secret: Boolean): EditText {
            target.addView(label(hint))
            val field = edit(hint, secret, InputType.TYPE_CLASS_TEXT)
            field.setText(value)
            target.addView(field, matchWrap())
            return field
        }

        val advanced = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            visibility = View.GONE
        }

        val templateValue = when (operatorKey) {
            OperatorType.SYRIATEL.key -> settings.syriatelTemplate
            OperatorType.MTN.key -> settings.mtnTemplate.ifBlank { "*150*{PIN}*{PHONE}*{AMOUNT}#" }
            else -> operator.ussdTemplate
        }
        val template = addField(
            advanced,
            "قالب كود التحويل (USSD) — قابل للتعديل",
            templateValue,
            false
        )
        val balanceQuery = addField(
            advanced,
            "كود الاستعلام عن الرصيد لهذه الشريحة",
            currentCredentials.balanceQueryCode,
            false
        )
        advanced.addView(text("يُستخدم هذا الكود فقط لقراءة رصيد الشريحة وتحديث صفحة الأرصدة.", 11f, C_BLUE, false))
        advanced.addView(text(
            "المتغيرات: {PHONE} رقم المستلم • {AMOUNT} الفئة • {PIN} الرمز السري • {BIN} الرمز الثاني • {DISTRIBUTOR} رمز الموزع • {PASSWORD} كلمة المرور.",
            11f, C_MUTED, false
        ))

        val pin: EditText
        val bin: EditText
        val distributor: EditText
        val password: EditText
        val serviceB: EditText?
        val serviceC: EditText?
        val serviceD: EditText?
        val serviceE: EditText?

        if (isMtn) {
            // The two primary fields follow the reference screen: secret code and PIN.
            pin = addField(pageBody, "الرمز السري للشريحة", currentCredentials.pin, true)
            bin = addField(pageBody, "رمز PIN", currentCredentials.binCode, true)
            distributor = addField(advanced, "رمز الموزع (اختياري)", currentCredentials.distributorCode, true)
            password = addField(advanced, "كلمة مرور الموزع (اختياري)", currentCredentials.distributorPassword, true)
            serviceB = null; serviceC = null; serviceD = null; serviceE = null
        } else if (isSyriatel) {
            // The two primary fields follow the Syriatel reference screen.
            pin = addField(pageBody, "الرمز السري للشريحة", currentCredentials.pin, true)
            distributor = addField(pageBody, "رمز الموزع", currentCredentials.distributorCode, true)
            bin = addField(advanced, "BIN إضافي (اختياري)", currentCredentials.binCode, true)
            password = addField(advanced, "كلمة مرور الموزع (اختياري)", currentCredentials.distributorPassword, true)
            advanced.addView(text(
                "أكواد خدمات سيريتل الإضافية. تبقى منفصلة عن حقلي الشريحة الأساسيين حتى لا تتغير الأكواد السابقة.",
                11f, C_MUTED, false
            ))
            serviceB = addField(advanced, "قيمة B", currentCredentials.serviceB, true)
            serviceC = addField(advanced, "قيمة C", currentCredentials.serviceC, true)
            serviceD = addField(advanced, "قيمة D", currentCredentials.serviceD, true)
            serviceE = addField(advanced, "قيمة E", currentCredentials.serviceE, true)
        } else {
            // Custom operators keep their full credential set.
            template.visibility = View.VISIBLE
            pageBody.addView(label("قالب كود التحويل الكامل (USSD)"))
            val visibleTemplate = edit("قالب كود التحويل الكامل (USSD)", false,
                InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_FLAG_NO_SUGGESTIONS).apply {
                setText(templateValue)
            }
            pageBody.addView(visibleTemplate, matchWrap())
            pin = addField(pageBody, "PIN — الرمز السري", currentCredentials.pin, true)
            bin = addField(pageBody, "BIN — رمز تعريف الحساب", currentCredentials.binCode, true)
            distributor = addField(pageBody, "رمز الموزع", currentCredentials.distributorCode, true)
            password = addField(pageBody, "كلمة مرور الموزع", currentCredentials.distributorPassword, true)
            serviceB = null; serviceC = null; serviceD = null; serviceE = null
            pageBody.addView(text("{PHONE} رقم المستلم • {AMOUNT} الفئة • {PIN} الرمز السري • {BIN} • {DISTRIBUTOR} • {PASSWORD}", 11f, C_BLUE, false))
            pageBody.addView(button("فحص قالب الكود") {
                val raw = visibleTemplate.text.toString()
                if (raw.isBlank()) toast("أدخل قالب USSD أولاً") else {
                    val known = listOf("{PHONE}", "{AMOUNT}", "{PIN}", "{BIN}", "{DISTRIBUTOR}", "{PASSWORD}")
                    val found = known.filter { raw.contains(it, ignoreCase = true) }
                    val message = "المتغيرات المعروفة الموجودة: ${if (found.isEmpty()) "لا يوجد" else found.joinToString("، ")}\n\nهذا فحص بنية القالب فقط."
                    AlertDialog.Builder(this).setTitle("نتيجة فحص القالب").setMessage(message)
                        .setPositiveButton("حسناً", null).show()
                }
            })
            // Use the visible template field in the save path for custom operators.
            template.tag = visibleTemplate
        }

        if (isBuiltInCarrier) {
            pageBody.addView(button("إعدادات الأكواد المتقدمة والاستعلام عن الرصيد") {
                advanced.visibility = if (advanced.visibility == View.VISIBLE) View.GONE else View.VISIBLE
            }, matchWrap())
            pageBody.addView(advanced, matchWrap())
            pageBody.addView(button("فحص قالب الكود") {
                val raw = template.text.toString()
                if (raw.isBlank()) toast("أدخل قالب USSD أولاً") else {
                    val known = listOf("{PHONE}", "{AMOUNT}", "{PIN}", "{BIN}", "{DISTRIBUTOR}", "{PASSWORD}")
                    val found = known.filter { raw.contains(it, ignoreCase = true) }
                    val unknown = Regex("\\{[^}]+\\}").findAll(raw).map { it.value }.filter { token ->
                        known.none { it.equals(token, ignoreCase = true) }
                    }.toList()
                    val message = buildString {
                        append("المتغيرات المعروفة الموجودة: ")
                        append(if (found.isEmpty()) "لا يوجد" else found.joinToString("، "))
                        if (unknown.isNotEmpty()) append("\nمتغيرات غير معروفة: ${unknown.joinToString("، ")}")
                        append("\n\nهذا فحص بنية القالب فقط، ولا يؤكد أن الكود مقبول لدى شركة الاتصالات.")
                    }
                    AlertDialog.Builder(this).setTitle("نتيجة فحص القالب").setMessage(message)
                        .setPositiveButton("حسناً", null).show()
                }
            }, matchWrap())
        }

        fun saveCurrentSettings(syriatelSimId: String, mtnSimId: String) {
            val templateField = (template.tag as? EditText) ?: template
            saveOperatorSettings(
                operatorKey,
                templateField.text.toString(),
                pin.text.toString(),
                bin.text.toString(),
                distributor.text.toString(),
                password.text.toString(),
                serviceB?.text?.toString() ?: currentCredentials.serviceB,
                serviceC?.text?.toString() ?: currentCredentials.serviceC,
                serviceD?.text?.toString() ?: currentCredentials.serviceD,
                serviceE?.text?.toString() ?: currentCredentials.serviceE,
                syriatelSimId,
                mtnSimId,
                balanceQueryCode = balanceQuery.text.toString()
            )
        }

        if (isBuiltInCarrier && Build.VERSION.SDK_INT >= 23) {
            val simLabels = listOf("الشريحة الافتراضية") + availableSims.map { it.label }
            val currentId = if (isSyriatel) settings.syriatelSimId else settings.mtnSimId
            val simSpinner = spinner(simLabels).apply {
                val index = availableSims.indexOfFirst { it.id == currentId }
                setSelection(if (index < 0) 0 else index + 1)
            }
            pageBody.addView(label("شريحة الاتصال لهذه الشركة (اختياري)"))
            pageBody.addView(simSpinner, matchWrap())
            pageBody.addView(button("تحديث قائمة الشرائح") {
                if (checkSelfPermissionCompat(Manifest.permission.READ_PHONE_STATE)) {
                    availableSims = getAvailableSims(this)
                    showPage("settings")
                } else requestPermissions(arrayOf(Manifest.permission.READ_PHONE_STATE), REQ_READ_PHONE)
            })
            pageBody.addView(button("حفظ إعدادات $displayName") {
                val selectedId = if (simSpinner.selectedItemPosition == 0) "" else
                    availableSims.getOrNull(simSpinner.selectedItemPosition - 1)?.id.orEmpty()
                saveCurrentSettings(
                    if (isSyriatel) selectedId else settings.syriatelSimId,
                    if (isMtn) selectedId else settings.mtnSimId
                )
            }, matchWrap())
        } else {
            pageBody.addView(button("حفظ إعدادات $displayName") {
                saveCurrentSettings(settings.syriatelSimId, settings.mtnSimId)
            }, matchWrap())
        }

        pageBody.addView(text(
            if (Build.VERSION.SDK_INT >= 18)
                "يتم تشفير بيانات الشريحة محلياً. لا تظهر الرموز بعد مغادرة هذه الشاشة."
            else
                "على هذا الإصدار القديم يستخدم شرف تخزيناً محلياً مشفراً بعد موافقتك.",
            11f, C_MUTED, false
        ))
    }

    private fun saveOperatorSettings(
        operatorKey: String,
        template: String,
        pin: String,
        bin: String,
        distributor: String,
        password: String,
        serviceB: String,
        serviceC: String,
        serviceD: String,
        serviceE: String,
        syriatelSimId: String,
        mtnSimId: String,
        legacyConsentGranted: Boolean = false,
        balanceQueryCode: String = settings.credentialsFor(operatorKey).balanceQueryCode
    ) {
        val hasSecrets = listOf(pin, bin, distributor, password, serviceB, serviceC, serviceD, serviceE, balanceQueryCode)
            .any { it.isNotBlank() }
        if (Build.VERSION.SDK_INT < 18 && hasSecrets &&
            !storage.isLegacySecretStorageEnabled() && !legacyConsentGranted) {
            AlertDialog.Builder(this)
                .setTitle("حفظ آمن على إصدار Android قديم")
                .setMessage("هذا الهاتف لا يدعم Android Keystore. يمكن لشرف حفظ البيانات بتشفير برمجي داخل مساحة التطبيق الخاصة، لكن حمايتها أقل من التخزين المحمي بمخزن مفاتيح النظام، ولا يحميها من جهاز مروّت. تابع فقط إذا كان الهاتف موثوقاً.")
                .setNegativeButton("إلغاء", null)
                .setPositiveButton("أوافق وأتابع") { _, _ ->
                    if (storage.enableLegacySecretStorage()) {
                        saveOperatorSettings(operatorKey, template, pin, bin, distributor, password,
                            serviceB, serviceC, serviceD, serviceE, syriatelSimId, mtnSimId, true, balanceQueryCode)
                    } else {
                        toast("تعذر تفعيل الحفظ المحلي المشفر")
                    }
                }
                .show()
            return
        }

        val literalSecrets = listOf(pin, bin, distributor, password).filter { it.length >= 3 }
        if (literalSecrets.any { template.contains(it) }) {
            toast("القالب يحتوي على قيمة سرية مباشرة. استبدلها بالمتغيرات {PIN} أو {BIN} أو {DISTRIBUTOR} أو {PASSWORD} لحفظها مشفرة.")
            return
        }
        val credentials = settings.operatorCredentials.toMutableMap()
        credentials[operatorKey] = OperatorCredentials(
            pin, bin, distributor, password, serviceB, serviceC, serviceD, serviceE,
            balanceQueryCode = balanceQueryCode.trim()
        )
        var syriatelTemplate = settings.syriatelTemplate
        var mtnTemplate = settings.mtnTemplate
        if (operatorKey == OperatorType.SYRIATEL.key) syriatelTemplate = template.trim()
        else if (operatorKey == OperatorType.MTN.key) mtnTemplate = template.trim()
        else {
            runCatching { updateOperatorTemplate(catalogJson, operatorKey, template) }
                .onSuccess { updatedCatalog ->
                    if (!persistCatalog(updatedCatalog)) {
                        toast("تعذر حفظ قالب الشركة على الجهاز")
                        return
                    }
                    catalogJson = updatedCatalog
                    operators = validateCatalog(catalogJson)
                }
                .onFailure {
                    toast("تعذر حفظ قالب الشركة: ${it.message ?: "بيانات غير صالحة"}")
                    return
                }
        }
        settings = settings.copy(
            syriatelTemplate = syriatelTemplate,
            mtnTemplate = mtnTemplate,
            operatorCredentials = credentials,
            syriatelSimId = syriatelSimId,
            mtnSimId = mtnSimId
        )
        val expectedCredentials = OperatorCredentials(
            pin, bin, distributor, password, serviceB, serviceC, serviceD, serviceE,
            balanceQueryCode = balanceQueryCode.trim()
        )
        val saved = storage.saveSettings(settings)
        if (!saved && hasSecrets && !storage.isLegacySecretStorageEnabled()) {
            AlertDialog.Builder(this)
                .setTitle("تعذر استخدام Android Keystore")
                .setMessage("لم يستطع هذا الجهاز حفظ بيانات الشركة عبر مخزن مفاتيح Android. يمكن استخدام تخزين محلي مشفر داخل مساحة التطبيق الخاصة كبديل، لكن حمايته أقل. هل توافق على تفعيله لهذا الجهاز؟")
                .setNegativeButton("إلغاء", null)
                .setPositiveButton("موافقة وحفظ") { _, _ ->
                    if (storage.enableLegacySecretStorage()) {
                        saveOperatorSettings(operatorKey, template, pin, bin, distributor, password,
                            serviceB, serviceC, serviceD, serviceE, syriatelSimId, mtnSimId, true, balanceQueryCode)
                    } else toast("تعذر تفعيل التخزين المحلي المشفر")
                }
                .show()
            return
        }
        val restored = storage.loadSettings()
        val templateVerified = when (operatorKey) {
            OperatorType.SYRIATEL.key -> restored.syriatelTemplate == syriatelTemplate
            OperatorType.MTN.key -> restored.mtnTemplate == mtnTemplate
            else -> true
        }
        val catalogVerified = operatorKey == OperatorType.MTN.key ||
            operatorKey == OperatorType.SYRIATEL.key || storage.loadCatalogJson() == catalogJson
        if (saved && restored.credentialsFor(operatorKey) == expectedCredentials && templateVerified && catalogVerified) {
            settings = restored
            scheduleBalanceRefresh()
            toast("تم حفظ إعدادات $operatorKey والتحقق من تخزينها المشفر")
            showPage("transfer")
        } else {
            toast("تعذر التحقق من حفظ إعدادات الشركة. لم يتم الإعلان عن نجاح الحفظ.")
        }
    }

    private fun persistCatalog(json: String): Boolean {
        return storage.saveCatalogJson(json) && storage.loadCatalogJson() == json
    }

    private fun copyToClipboard(label: String, value: String): Boolean {
        val manager = getSystemService(Context.CLIPBOARD_SERVICE) as? ClipboardManager
        if (manager == null) {
            toast("تعذر الوصول إلى الحافظة على هذا الجهاز")
            return false
        }
        return runCatching {
            manager.setPrimaryClip(ClipData.newPlainText(label, value))
            true
        }.getOrElse {
            toast("تعذر النسخ إلى الحافظة: ${it.message ?: "خطأ غير معروف"}")
            false
        }
    }

    private fun renderOtherOperatorsSettings() {
        pageBody.addView(text("شركات الاتصالات الأخرى", 16f, C_TEXT, true))
        val customOperators = operators.values.filter {
            it.type.key != OperatorType.MTN.key && it.type.key != OperatorType.SYRIATEL.key
        }.sortedBy { it.name }
        if (customOperators.isNotEmpty()) {
            val names = customOperators.map { it.name }
            val selector = spinner(names)
            val index = customOperators.indexOfFirst { it.type.key == selectedOtherOperatorKey }
            selector.setSelection(if (index < 0) 0 else index)
            pageBody.addView(label("اختر الشركة لتعديل بياناتها"))
            pageBody.addView(selector, matchWrap())
            selector.onItemSelectedListener = object : AdapterView.OnItemSelectedListener {
                override fun onNothingSelected(parent: AdapterView<*>?) {}
                override fun onItemSelected(parent: AdapterView<*>?, view: View?, position: Int, id: Long) {
                    selectedOtherOperatorKey = customOperators.getOrNull(position)?.type?.key.orEmpty()
                }
            }
            selectedOtherOperatorKey = customOperators.getOrNull(selector.selectedItemPosition)?.type?.key.orEmpty()
            pageBody.addView(button("فتح إعدادات الشركة المحددة") {
                selectedOtherOperatorKey = customOperators.getOrNull(selector.selectedItemPosition)?.type?.key.orEmpty()
                if (selectedOtherOperatorKey.isNotBlank()) showPage("settings")
            })
            selectedOtherOperatorKey.takeIf { it.isNotBlank() }?.let { renderOperatorSettings(it) }
        } else {
            pageBody.addView(text("لم تضف شركات أخرى بعد. يمكنك إضافة شركة من النموذج التالي.", 12f, C_MUTED, false))
        }

        pageBody.addView(separator())
        pageBody.addView(text("إضافة شركة اتصالات جديدة", 16f, C_TEXT, true))
        val newKey = settingField("رمز داخلي لاتيني، مثال alwafa", "", false, InputType.TYPE_CLASS_TEXT)
        val newName = settingField("اسم الشركة", "", false, InputType.TYPE_CLASS_TEXT)
        val prefixes = settingField("بادئات الأرقام مثل 097,098", "", false, InputType.TYPE_CLASS_TEXT)
        val currencySpinner = spinner(listOf("ليرة سورية", "دولار أمريكي"))
        val firstUnits = settingField("الفئة الأولى", "", false, InputType.TYPE_CLASS_NUMBER or InputType.TYPE_NUMBER_FLAG_DECIMAL)
        val firstPrice = settingField("سعر الفئة الأولى", "", false, InputType.TYPE_CLASS_NUMBER or InputType.TYPE_NUMBER_FLAG_DECIMAL)
        val newTemplate = settingField("قالب USSD اختياري (مع المتغيرات)", "", false, InputType.TYPE_CLASS_TEXT)
        pageBody.addView(label("عملة الفئات")); pageBody.addView(currencySpinner, matchWrap())
        pageBody.addView(button("إضافة الشركة إلى القائمة") {
            runCatching {
                addOrUpdateOperator(catalogJson, newKey.text.toString(), newName.text.toString(), prefixes.text.toString(),
                    if (currencySpinner.selectedItemPosition == 1) "USD" else "SYP_NEW",
                    firstUnits.text.toString(), firstPrice.text.toString(), newTemplate.text.toString())
            }.onSuccess { updatedCatalog ->
                if (!persistCatalog(updatedCatalog)) {
                    toast("تعذر حفظ الشركة الجديدة على الجهاز")
                    return@onSuccess
                }
                catalogJson = updatedCatalog
                operators = validateCatalog(catalogJson)
                selectedOtherOperatorKey = newKey.text.toString().trim().lowercase(Locale.US).replace(Regex("[^a-z0-9_-]"), "")
                toast("أضيفت الشركة. افتح إعداداتها أعلاه لإدخال رموزها السرية.")
                settingsSection = "others"
                showPage("settings")
            }.onFailure { toast(it.message ?: "تعذرت إضافة الشركة") }
        })

        pageBody.addView(separator())
        pageBody.addView(text("إضافة فئة إلى شركة موجودة", 16f, C_TEXT, true))
        val operatorList = operators.values.toList()
        val addDenomSpinner = spinner(operatorList.map { it.name })
        pageBody.addView(addDenomSpinner, matchWrap())
        val extraUnits = settingField("الكمية", "", false, InputType.TYPE_CLASS_NUMBER or InputType.TYPE_NUMBER_FLAG_DECIMAL)
        val extraPrice = settingField("السعر", "", false, InputType.TYPE_CLASS_NUMBER or InputType.TYPE_NUMBER_FLAG_DECIMAL)
        pageBody.addView(button("إضافة الفئة إلى الشركة") {
            val selected = operatorList.getOrNull(addDenomSpinner.selectedItemPosition)
            if (selected == null) toast("لا توجد شركة محددة") else runCatching {
                addDenominationToCatalog(catalogJson, selected.type.key, extraUnits.text.toString(), extraPrice.text.toString())
            }.onSuccess { updatedCatalog ->
                if (!persistCatalog(updatedCatalog)) {
                    toast("تعذر حفظ الفئة على الجهاز")
                    return@onSuccess
                }
                catalogJson = updatedCatalog
                operators = validateCatalog(catalogJson)
                toast("أضيفت الفئة وحُفظت القائمة")
            }.onFailure { toast(it.message ?: "تعذرت إضافة الفئة") }
        })

        pageBody.addView(separator())
        pageBody.addView(text("تحرير متقدم لقائمة الشركات والفئات", 16f, C_TEXT, true))
        pageBody.addView(text("لا تعدّل JSON إلا إذا كنت تعرف بنيته. تحقق من القائمة قبل حفظها.", 11f, C_MUTED, false))
        val json = settingField("بيانات JSON", catalogJson, false, InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_FLAG_MULTI_LINE).apply {
            minLines = 6
            gravity = Gravity.TOP or Gravity.RIGHT
        }
        pageBody.addView(button("التحقق من القائمة وحفظها") {
            runCatching { validateCatalog(json.text.toString()) }
                .onSuccess { parsed ->
                    val updatedCatalog = json.text.toString()
                    if (!persistCatalog(updatedCatalog)) {
                        toast("تعذر حفظ قائمة الشركات والفئات على الجهاز")
                        return@onSuccess
                    }
                    operators = parsed
                    catalogJson = updatedCatalog
                    toast("تم التحقق من القائمة وحفظ ${operators.size} شركة")
                }
                .onFailure { toast(it.message ?: "بيانات القائمة غير صالحة") }
        })
        pageBody.addView(button("استعادة قائمة الشركات الأصلية") {
            AlertDialog.Builder(this).setMessage("استعادة بيانات الشركات والفئات الأصلية؟")
                .setNegativeButton("إلغاء", null).setPositiveButton("استعادة") { _, _ ->
                    if (!persistCatalog(DEFAULT_CATALOG_JSON)) {
                        toast("تعذر استعادة قائمة الشركات على الجهاز")
                        return@setPositiveButton
                    }
                    catalogJson = DEFAULT_CATALOG_JSON
                    operators = validateCatalog(catalogJson)
                    selectedOtherOperatorKey = ""
                    showPage("settings")
                }.show()
        })
        if (Build.VERSION.SDK_INT >= 23) {
            pageBody.addView(separator())
            pageBody.addView(text("أذونات التطبيق", 15f, C_TEXT, true))
            pageBody.addView(button("إعدادات أذونات شرف") {
                startActivity(Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS, Uri.parse("package:$packageName")))
            })
        }
    }

    private fun runSyriatelShortcut(action: String) {
        val credentials = settings.credentialsFor(OperatorType.SYRIATEL.key)
        val code = runCatching { buildSyriatelServiceCode(action, credentials) }
            .getOrElse {
                toast(it.message ?: "أكمل إعدادات سيريتل أولاً")
                navigateToSettingsSection("syriatel")
                return
            }
        confirmAndOpenDialer(
            when (action) {
                "credit" -> "تحويل رصيد لزبون"
                else -> "معرفة رصيد الوحدات"
            }, code
        )
    }

    private fun promptSyriatelPinChange() {
        val credentials = settings.credentialsFor(OperatorType.SYRIATEL.key)
        val pinOne = EditText(this).apply {
            hint = "الرمز السري الجديد"
            inputType = InputType.TYPE_CLASS_NUMBER or InputType.TYPE_NUMBER_VARIATION_PASSWORD
            setTextColor(C_TEXT); setHintTextColor(C_MUTED); setPadding(dp(12), dp(8), dp(12), dp(8))
            background = rounded(C_PANEL, 10)
        }
        val pinTwo = EditText(this).apply {
            hint = "أعد كتابة الرمز السري الجديد"
            inputType = InputType.TYPE_CLASS_NUMBER or InputType.TYPE_NUMBER_VARIATION_PASSWORD
            setTextColor(C_TEXT); setHintTextColor(C_MUTED); setPadding(dp(12), dp(8), dp(12), dp(8))
            background = rounded(C_PANEL, 10)
        }
        val content = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(20), dp(8), dp(20), dp(4))
            addView(pinOne, matchWrap()); addView(pinTwo, matchWrap())
        }
        AlertDialog.Builder(this).setTitle("تغيير الرمز السري لسيريتل").setView(content)
            .setNegativeButton("إلغاء", null)
            .setPositiveButton("متابعة") { _, _ ->
                val first = pinOne.text.toString()
                val second = pinTwo.text.toString()
                if (first != second) {
                    toast("الرمزان غير متطابقين")
                } else {
                    val code = runCatching { buildSyriatelServiceCode("change_pin", credentials, first) }
                        .getOrElse {
                            toast(it.message ?: "تحقق من إعدادات سيريتل")
                            navigateToSettingsSection("syriatel")
                            return@setPositiveButton
                        }
                    confirmAndOpenDialer("تغيير الرمز السري للخط", code)
                }
            }.show()
    }

    private fun confirmAndOpenDialer(title: String, code: String) {
        AlertDialog.Builder(this).setTitle(title)
            .setMessage("سيُفتح تطبيق الاتصال بالكود التالي. راجع البيانات وأكمل العملية بنفسك؛ لن ينفذ شرف الاتصال تلقائياً.\n\n$code")
            .setNegativeButton("إلغاء", null)
            .setPositiveButton("فتح لوحة الاتصال") { _, _ ->
                runCatching {
                    val uri = Uri.parse("tel:" + code.replace("#", "%23"))
                    startActivity(Intent(Intent.ACTION_DIAL, uri))
                }.onFailure { toast("تعذر فتح لوحة الاتصال: ${it.message ?: "خطأ"}") }
            }.show()
    }

    private fun scheduleCatalogRefresh() {
        val constraints = Constraints.Builder()
            .setRequiredNetworkType(NetworkType.CONNECTED)
            .build()
        val request = PeriodicWorkRequestBuilder<CatalogRefreshWorker>(24L, TimeUnit.HOURS)
            .setConstraints(constraints)
            .build()
        WorkManager.getInstance(this).enqueueUniquePeriodicWork(
            "sharaf-mtn-denomination-refresh",
            ExistingPeriodicWorkPolicy.KEEP,
            request
        )
    }

    private fun syncCatalogFromInternet(force: Boolean, notifyUser: Boolean) {
        val now = System.currentTimeMillis()
        if (!force && now - storage.loadCatalogLastCheck() < CATALOG_CHECK_INTERVAL_MS) return
        Thread {
            val result = runCatching {
                val connection = URL(CATALOG_URL).openConnection()
                connection.connectTimeout = 10000
                connection.readTimeout = 10000
                connection.setRequestProperty("User-Agent", "Sharaf-Android")
                val remote = connection.getInputStream().bufferedReader(Charsets.UTF_8).use { it.readText() }
                val merged = mergeRemoteDenominations(storage.loadCatalogJson(), remote)
                validateCatalog(merged)
                merged
            }
            storage.saveCatalogLastCheck(now)
            runOnUiThread {
                result.onSuccess { merged ->
                    val changed = merged != catalogJson
                    val saved = persistCatalog(merged)
                    if (saved) {
                        catalogJson = merged
                        operators = validateCatalog(merged)
                        storage.saveCatalogLastUpdate(now)
                        if (notifyUser) toast(if (changed) "تم تحديث فئات الشركة من الإنترنت" else "الفئات محدثة بالفعل")
                    } else if (notifyUser) {
                        toast("تم جلب الفئات لكن تعذر حفظها على الجهاز")
                    }
                }.onFailure {
                    if (notifyUser) toast("تعذر تحديث الفئات؛ سيستمر التطبيق بآخر قائمة محفوظة")
                }
            }
        }.start()
    }

    private fun exportCsv(exportRecords: List<TransferRecord> = records) {
        val builder = StringBuilder()
        builder.append("\uFEFF")
        builder.append(listOf("التاريخ الميلادي", "التاريخ الهجري", "الرقم", "اسم الزبون", "الشركة", "الوحدات", "التكلفة", "الربح", "السعر النهائي", "الحالة").joinToString(",") { csvEscape(it) }).append('\n')
        exportRecords.forEach { r ->
            val values = listOf(
                r.dateTimeText,
                hijriDateLabel(Date(r.timestamp)),
                r.phone,
                customers.firstOrNull { it.phone == r.phone }?.name.orEmpty(),
                r.operator.displayName,
                formatPlainNumber(r.units),
                formatPlainNumber(r.baseCostSyp),
                formatPlainNumber(r.profitSyp),
                formatPlainNumber(r.finalPriceSyp),
                r.status.title
            )
            builder.append(values.joinToString(",") { csvEscape(it) }).append('\n')
        }
        pendingCsv = builder.toString()
        if (Build.VERSION.SDK_INT >= 19) {
            val intent = Intent(Intent.ACTION_CREATE_DOCUMENT).apply {
                addCategory(Intent.CATEGORY_OPENABLE)
                type = "text/csv"
                putExtra(Intent.EXTRA_TITLE, "sharaf-history-${todayKey()}.csv")
            }
            startActivityForResult(intent, REQ_CREATE_CSV)
        } else {
            val share = Intent(Intent.ACTION_SEND).apply {
                type = "text/csv"
                putExtra(Intent.EXTRA_TEXT, pendingCsv)
                putExtra(Intent.EXTRA_SUBJECT, "سجل عمليات شرف")
            }
            startActivity(Intent.createChooser(share, "مشاركة سجل CSV"))
        }
    }

    override fun onActivityResult(requestCode: Int, resultCode: Int, data: Intent?) {
        super.onActivityResult(requestCode, resultCode, data)
        if (requestCode == REQ_PICK_CONTACT && resultCode == RESULT_OK) {
            savePickedContact(data)
        } else if (requestCode == REQ_CREATE_CSV && resultCode == RESULT_OK && data?.data != null) {
            runCatching {
                contentResolver.openOutputStream(data.data!!)?.use { out -> OutputStreamWriter(out, Charsets.UTF_8).use { it.write(pendingCsv) } }
                    ?: error("تعذر فتح الملف")
            }.onSuccess { toast("تم تصدير السجل") }.onFailure { toast("تعذر تصدير السجل: ${it.message}") }
        }
    }

    override fun onRequestPermissionsResult(requestCode: Int, permissions: Array<out String>, grantResults: IntArray) {
        super.onRequestPermissionsResult(requestCode, permissions, grantResults)
        if (requestCode == REQ_CALL_PHONE) {
            val action = pendingCall
            pendingCall = null
            if (grantResults.isNotEmpty() && grantResults[0] == PackageManager.PERMISSION_GRANTED) action?.invoke()
            else {
                toast("لم تمنح إذن الاتصال المباشر؛ سيتم فتح شاشة الاتصال كبديل")
                action?.invoke()
            }
        } else if (requestCode == REQ_READ_PHONE) {
            if (grantResults.isNotEmpty() && grantResults[0] == PackageManager.PERMISSION_GRANTED) {
                availableSims = getAvailableSims(this)
                showPage("settings")
                toast(if (availableSims.isEmpty()) "لم يعثر Android على شرائح قابلة للاتصال" else "تم تحديث قائمة الشرائح")
            } else toast("لم يتم منح إذن قراءة حالة الهاتف")
        } else if (requestCode == REQ_BALANCE_PERMISSION) {
            val granted = grantResults.isNotEmpty() && grantResults[0] == PackageManager.PERMISSION_GRANTED
            val enableAuto = pendingBalanceAutoEnable
            val refreshNow = pendingBalanceRefresh
            pendingBalanceAutoEnable = false
            pendingBalanceRefresh = false
            if (granted) {
                if (enableAuto) updateBalanceAutoRefresh(true)
                else if (refreshNow) enqueueBalanceRefresh()
            } else {
                toast("يلزم منح إذن الاتصال المباشر لقراءة رد USSD")
            }
        }
    }

    private fun checkSelfPermissionCompat(permission: String): Boolean =
        Build.VERSION.SDK_INT < 23 || checkSelfPermission(permission) == PackageManager.PERMISSION_GRANTED

    private fun setRtlCompat(view: View, rtl: Boolean) {
        if (Build.VERSION.SDK_INT >= 17) runCatching {
            View::class.java.getMethod("setLayoutDirection", Int::class.javaPrimitiveType)
                .invoke(view, if (rtl) 1 else 0)
        }
    }

    private fun setTextDirectionCompat(view: View, rtl: Boolean) {
        if (Build.VERSION.SDK_INT >= 17) runCatching {
            View::class.java.getMethod("setTextDirection", Int::class.javaPrimitiveType)
                .invoke(view, if (rtl) 4 else 3)
        }
    }

    private fun settingField(hint: String, value: String, secret: Boolean, type: Int): EditText {
        pageBody.addView(label(hint))
        val field = edit(hint, secret, type)
        field.setText(value)
        pageBody.addView(field, matchWrap())
        return field
    }

    private fun edit(hint: String, secret: Boolean, inputType: Int): EditText = EditText(this).apply {
        this.hint = hint
        setTextColor(C_TEXT)
        setHintTextColor(C_MUTED)
        textSize = 15f
        this.inputType = if (secret) InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_VARIATION_PASSWORD else inputType
        setPadding(dp(12), dp(9), dp(12), dp(9))
        background = rounded(C_PANEL, 10)
        setRtlCompat(this, false)
        minHeight = dp(46)
    }

    private fun spinner(entries: List<String>): Spinner = Spinner(this).apply {
        adapter = ArrayAdapter(this@MainActivity, android.R.layout.simple_spinner_dropdown_item, entries)
        background = rounded(C_PANEL, 10)
        setPadding(dp(8), dp(4), dp(8), dp(4))
    }

    private fun label(value: String) = text(value, 14f, C_TEXT, true).apply {
        setPadding(0, dp(12), 0, dp(5))
    }

    private fun text(value: String, size: Float, color: Int, bold: Boolean): TextView = TextView(this).apply {
        setText(value)
        textSize = size
        setTextColor(color)
        if (bold) typeface = Typeface.DEFAULT_BOLD
        gravity = Gravity.RIGHT
        setTextDirectionCompat(this, true)
        setPadding(0, dp(3), 0, dp(3))
    }

    private fun button(value: String, action: () -> Unit): Button = Button(this).apply {
        setText(value)
        isAllCaps = false
        textSize = 13f
        setTextColor(Color.WHITE)
        background = rounded(C_RAISED, 12)
        setOnClickListener { action() }
        minHeight = dp(44)
        setPadding(dp(8), dp(4), dp(8), dp(4))
    }

    private fun navButton(value: String, action: () -> Unit): Button = button(value, action).apply {
        textSize = 12f
        setTextColor(C_BLUE)
        background = rounded(C_PANEL, 8)
    }

    private fun cardColumn(): LinearLayout = LinearLayout(this).apply {
        orientation = LinearLayout.VERTICAL
        setPadding(dp(14), dp(13), dp(14), dp(13))
        background = rounded(C_PANEL, 16)
        layoutParams = LinearLayout.LayoutParams(-1, -2).apply { bottomMargin = dp(12) }
    }

    private fun separator(): View = View(this).apply {
        setBackgroundColor(C_RAISED)
        layoutParams = LinearLayout.LayoutParams(-1, dp(1)).apply { topMargin = dp(12); bottomMargin = dp(12) }
    }

    private fun rounded(color: Int, radius: Int): GradientDrawable = GradientDrawable().apply {
        setColor(color)
        cornerRadius = dp(radius).toFloat()
        setStroke(dp(1), C_RAISED)
    }

    private fun matchWrap() = LinearLayout.LayoutParams(-1, -2).apply { bottomMargin = dp(8) }
    private fun dp(value: Int): Int = (value * resources.displayMetrics.density + 0.5f).toInt()
    private fun toast(value: String) = Toast.makeText(this, value, Toast.LENGTH_LONG).show()
    private fun todayKey(): String = SimpleDateFormat("yyyy-MM-dd", Locale.US).format(Date())
}
