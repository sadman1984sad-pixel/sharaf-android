package sy.sharaf.app

import android.Manifest
import android.app.Activity
import android.app.AlertDialog
import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.content.Intent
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
import java.io.OutputStreamWriter
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

private const val REQ_CALL_PHONE = 4101
private const val REQ_READ_PHONE = 4102
private const val REQ_CREATE_CSV = 4103

private val C_BG = Color.rgb(9, 13, 22)
private val C_PANEL = Color.rgb(20, 28, 43)
private val C_RAISED = Color.rgb(27, 39, 58)
private val C_TEXT = Color.rgb(220, 228, 242)
private val C_MUTED = Color.rgb(154, 169, 192)
private val C_BLUE = Color.rgb(120, 168, 255)

class MainActivity : Activity() {
    private lateinit var storage: LocalStorage
    private var settings = AppSettings()
    private var catalogJson = DEFAULT_CATALOG_JSON
    private var operators: Map<OperatorType, OperatorData> = emptyMap()
    private var records: List<TransferRecord> = emptyList()
    private var availableSims: List<SimOption> = emptyList()
    private var currentPage = "transfer"
    private var pendingCall: (() -> Unit)? = null
    private var pendingCsv = ""

    private lateinit var root: LinearLayout
    private lateinit var pageBody: LinearLayout
    private lateinit var pageTitle: TextView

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
        buildShell()
        showPage("transfer")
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
        nav.addView(navButton("السجل") { showPage("history") }, LinearLayout.LayoutParams(0, dp(48), 1f))
        nav.addView(navButton("الإعدادات") { showPage("settings") }, LinearLayout.LayoutParams(0, dp(48), 1f))
        root.addView(nav)
        setContentView(root)
    }

    private fun showPage(page: String) {
        currentPage = page
        pageTitle.text = when (page) {
            "history" -> "السجل والأرباح"
            "settings" -> "الإعدادات"
            else -> "التحويل"
        }
        pageBody.removeAllViews()
        when (page) {
            "history" -> renderHistory()
            "settings" -> renderSettings()
            else -> renderTransfer()
        }
    }

    private fun renderTransfer() {
        val card = cardColumn()
        card.addView(text("شرف", 27f, C_TEXT, true))
        card.addView(text("تحويلاتك وحساباتك في مكان واحد", 13f, C_MUTED, false))
        pageBody.addView(card)

        pageBody.addView(label("رقم الهاتف"))
        val phoneInput = edit("09xxxxxxxx", false, InputType.TYPE_CLASS_PHONE).apply {
            setTextDirectionCompat(this, false)
            gravity = Gravity.CENTER_VERTICAL or Gravity.LEFT
        }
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

        pageBody.addView(label("كود USSD"))
        val codeText = text("أدخل قالب الاتصال الصحيح من الإعدادات", 15f, C_TEXT, false).apply {
            setTextDirectionCompat(this, false)
            gravity = Gravity.CENTER
            setPadding(dp(10), dp(14), dp(10), dp(14))
            background = rounded(C_RAISED, 12)
            setTextIsSelectable(true)
        }
        pageBody.addView(codeText, matchWrap())

        val actionRow = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL }
        val copyButton = button("نسخ الكود") {
            val code = codeText.tag as? String ?: ""
            if (code.isBlank()) toast("لا يوجد كود جاهز للنسخ")
            else {
                val clipboard = getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager
                clipboard.setPrimaryClip(ClipData.newPlainText("Sharaf USSD", code))
                toast("تم نسخ كود USSD")
            }
        }
        val executeButton = button("فتح الاتصال") {
            val phone = cleanSyrianPhone(phoneInput.text.toString())
            val op = currentOperator(opSpinner.selectedItemPosition, opEntries, phone)
            val denom = op?.denominations?.getOrNull(denomSpinner.selectedItemPosition)
            val code = buildCode(op, phone, denom)
            if (!isValidSyrianMobile(phone) || op == null || denom == null) {
                toast("تحقق من الرقم والشركة والفئة")
            } else if (code.isBlank()) {
                toast("أدخل قالب USSD الصحيح في الإعدادات أولاً")
            } else if (calculatePrice(op, denom) == null) {
                toast("أدخل سعر الصرف الصحيح من الإعدادات قبل تنفيذ التحويل")
            } else {
                AlertDialog.Builder(this)
                    .setTitle("مراجعة التحويل")
                    .setMessage("الرقم: $phone\nالشركة: ${op.name}\nالفئة: ${denom.formatUnits()} وحدة\n\nسيتم فتح واجهة الاتصال. لا يعتبر التحويل ناجحاً حتى تؤكد النتيجة بنفسك.")
                    .setNegativeButton("إلغاء", null)
                    .setPositiveButton("متابعة") { _, _ ->
                        val simId = when (op.type.key) {
                            OperatorType.SYRIATEL.key -> settings.syriatelSimId
                            OperatorType.MTN.key -> settings.mtnSimId
                            else -> ""
                        }
                        beginTransfer(code, phone, op, denom, calculatePrice(op, denom), simId)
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
                                        val clipboard = getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager
                                        clipboard.setPrimaryClip(ClipData.newPlainText("Sharaf USSD", code))
                                        toast("تم نسخ كود هذه الفئة")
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
                val p = d?.let { calculatePrice(selected, it) }
                if (d == null) priceText.text = "اختر الفئة"
                else if (p == null) priceText.text = "أدخل سعر الصرف إذا كانت الفئة بالدولار"
                else priceText.text = "${formatPlainNumber(p.third)} ل.س"
                breakdown.text = if (p == null) "تعذر حساب السعر" else "التكلفة: ${formatPlainNumber(p.first)} • الربح: ${formatPlainNumber(p.second)} ل.س"
                codeText.text = if (code.isBlank()) "لا يوجد قالب USSD لهذه الشركة؛ أضفه في الإعدادات" else code
                codeText.tag = code
            } else {
                priceText.text = "اختر الشركة والفئة"
                breakdown.text = "يشمل التكلفة والربح حسب إعداداتك"
                codeText.text = "أدخل رقم هاتف صحيحاً واختر الشركة"
                codeText.tag = ""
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
        val template = when (op.type.key) {
            OperatorType.SYRIATEL.key -> settings.syriatelTemplate
            OperatorType.MTN.key -> settings.mtnTemplate
            else -> op.ussdTemplate
        }
        return buildUssdCode(template, phone, denom, settings.pin, settings.binCode, settings.distributorCode, settings.distributorPassword)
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
        val today = todayKey()
        val successful = records.filter { it.dateTimeText.startsWith(today) && it.status == TransferStatus.SUCCEEDED }
        val summary = cardColumn()
        summary.addView(text("ملخص اليوم", 16f, C_TEXT, true))
        summary.addView(text("عمليات ناجحة: ${successful.size}", 14f, C_MUTED, false))
        summary.addView(text("إجمالي المبيعات: ${formatPlainNumber(successful.sumOf { it.finalPriceSyp })} ل.س", 14f, C_TEXT, true))
        summary.addView(text("الربح المحقق: ${formatPlainNumber(successful.sumOf { it.profitSyp })} ل.س", 17f, C_BLUE, true))
        pageBody.addView(summary)
        val actions = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL }
        actions.addView(button("تصدير CSV") { exportCsv() }, LinearLayout.LayoutParams(0, dp(46), 1f).apply { rightMargin = dp(4) })
        actions.addView(button("حذف عمليات اليوم") {
            AlertDialog.Builder(this).setTitle("حذف سجل اليوم؟")
                .setMessage("سيتم حذف جميع عمليات اليوم فقط.")
                .setNegativeButton("إلغاء", null)
                .setPositiveButton("حذف") { _, _ ->
                    records = records.filterNot { it.dateTimeText.startsWith(todayKey()) }
                    storage.saveRecords(records); showPage("history")
                }.show()
        }, LinearLayout.LayoutParams(0, dp(46), 1f).apply { leftMargin = dp(4) })
        pageBody.addView(actions)
        if (records.isEmpty()) pageBody.addView(text("لا توجد عمليات مسجلة بعد", 14f, C_MUTED, false))
        records.forEach { record ->
            val item = cardColumn()
            item.addView(text(record.phone, 17f, C_TEXT, true))
            item.addView(text("${record.operator.displayName} • ${record.dateTimeText}", 12f, C_MUTED, false))
            item.addView(text("الفئة ${formatPlainNumber(record.units)} وحدة • السعر ${formatPlainNumber(record.finalPriceSyp)} ل.س", 13f, C_TEXT, false))
            item.addView(text("الحالة: ${record.status.title}", 13f, if (record.status == TransferStatus.SUCCEEDED) C_BLUE else C_MUTED, true))
            item.addView(text("الربح المحتسب: ${formatPlainNumber(if (record.status == TransferStatus.SUCCEEDED) record.profitSyp else 0.0)} ل.س", 12f, C_MUTED, false))
            val row = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL }
            if (record.status == TransferStatus.PENDING) {
                row.addView(button("تأكيد النجاح") { updateRecord(record.id, TransferStatus.SUCCEEDED) }, LinearLayout.LayoutParams(0, dp(42), 1f).apply { rightMargin = dp(4) })
                row.addView(button("تأكيد الفشل") { updateRecord(record.id, TransferStatus.FAILED) }, LinearLayout.LayoutParams(0, dp(42), 1f).apply { leftMargin = dp(4) })
            } else {
                row.addView(button("تغيير الحالة") {
                    val names = arrayOf("بانتظار التأكيد", "ناجحة", "فاشلة")
                    AlertDialog.Builder(this).setTitle("تعديل حالة العملية")
                        .setItems(names) { _, which -> updateRecord(record.id, TransferStatus.values()[which]) }.show()
                }, LinearLayout.LayoutParams(0, dp(42), 1f))
            }
            row.addView(button("حذف") {
                AlertDialog.Builder(this).setMessage("حذف هذه العملية؟").setNegativeButton("إلغاء", null)
                    .setPositiveButton("حذف") { _, _ -> records = records.filterNot { it.id == record.id }; storage.saveRecords(records); showPage("history") }.show()
            }, LinearLayout.LayoutParams(0, dp(42), 1f).apply { leftMargin = dp(6) })
            item.addView(row)
            pageBody.addView(item)
        }
    }

    private fun updateRecord(id: Long, status: TransferStatus) {
        records = records.map { if (it.id == id) it.copy(status = status) else it }
        storage.saveRecords(records)
        showPage("history")
    }

    private fun renderSettings() {
        pageBody.addView(text("إعدادات الحساب والتسعير", 18f, C_TEXT, true))
        val rate = settingField("سعر صرف الدولار بالليرة السورية", settings.usdRate.toString(), false, InputType.TYPE_CLASS_NUMBER or InputType.TYPE_NUMBER_FLAG_DECIMAL)
        val profit = settingField("قيمة الربح (${if (settings.profitType == "PERCENT") "%" else "ل.س"})", settings.profitValue.toString(), false, InputType.TYPE_CLASS_NUMBER or InputType.TYPE_NUMBER_FLAG_DECIMAL)
        val profitTypeSpinner = spinner(listOf("نسبة مئوية", "مبلغ ثابت"))
        profitTypeSpinner.setSelection(if (settings.profitType == "FIXED") 1 else 0)
        pageBody.addView(label("نوع الربح")); pageBody.addView(profitTypeSpinner, matchWrap())
        val roundingSpinner = spinner(listOf("بدون تقريب", "1 ل.س", "5 ل.س", "10 ل.س"))
        roundingSpinner.setSelection(when (settings.roundingStep) { 0 -> 0; 5 -> 2; 10 -> 3; else -> 1 })
        pageBody.addView(label("تقريب السعر النهائي")); pageBody.addView(roundingSpinner, matchWrap())

        pageBody.addView(label("قالب USSD لسيريتل"))
        val syTpl = settingField("مثال المتغيرات: {PHONE} {AMOUNT} {PIN}", settings.syriatelTemplate, false, InputType.TYPE_CLASS_TEXT)
        pageBody.addView(label("قالب USSD لـ MTN"))
        val mtnTpl = settingField("مثال المتغيرات: {PHONE} {AMOUNT} {PIN}", settings.mtnTemplate, false, InputType.TYPE_CLASS_TEXT)
        pageBody.addView(label("PIN")); val pin = settingField("PIN", settings.pin, true, InputType.TYPE_CLASS_TEXT)
        pageBody.addView(label("BIN")); val bin = settingField("BIN", settings.binCode, true, InputType.TYPE_CLASS_TEXT)
        pageBody.addView(label("رمز الموزع")); val distributor = settingField("رمز الموزع", settings.distributorCode, true, InputType.TYPE_CLASS_TEXT)
        pageBody.addView(label("كلمة مرور الموزع")); val password = settingField("كلمة مرور الموزع", settings.distributorPassword, true, InputType.TYPE_CLASS_TEXT)
        var sySimSpinner: Spinner? = null
        var mtnSimSpinner: Spinner? = null
        if (Build.VERSION.SDK_INT >= 23) {
            pageBody.addView(separator())
            pageBody.addView(text("اختيار شريحة الاتصال (اختياري)", 15f, C_TEXT, true))
            val simLabels = listOf("الشريحة الافتراضية") + availableSims.map { it.label }
            pageBody.addView(label("شريحة سيريتل"))
            val sySpinner = spinner(simLabels).apply {
                val index = availableSims.indexOfFirst { it.id == settings.syriatelSimId }
                setSelection(if (index < 0) 0 else index + 1)
            }
            sySimSpinner = sySpinner
            pageBody.addView(sySpinner, matchWrap())
            pageBody.addView(label("شريحة MTN"))
            val mtnSpinner = spinner(simLabels).apply {
                val index = availableSims.indexOfFirst { it.id == settings.mtnSimId }
                setSelection(if (index < 0) 0 else index + 1)
            }
            mtnSimSpinner = mtnSpinner
            pageBody.addView(mtnSpinner, matchWrap())
            pageBody.addView(button("البحث عن شرائح الهاتف") {
                if (checkSelfPermissionCompat(Manifest.permission.READ_PHONE_STATE)) {
                    availableSims = getAvailableSims(this)
                    if (availableSims.isEmpty()) toast("لم يعثر Android على شرائح قابلة للاتصال")
                    showPage("settings")
                } else requestPermissions(arrayOf(Manifest.permission.READ_PHONE_STATE), REQ_READ_PHONE)
            })
            pageBody.addView(text("يمكن ترك الخيار افتراضياً ليستخدم الهاتف شريحته المحددة في النظام.", 11f, C_MUTED, false))
        }
        pageBody.addView(text("تُحفظ البيانات السرية محلياً بشكل مشفر على Android 4.3 فما بعد. على الإصدارات الأقدم من 4.3 لن يحتفظ التطبيق بهذه البيانات.", 11f, C_MUTED, false))
        pageBody.addView(button("حفظ الإعدادات") {
            val rateValue = rate.text.toString().replace(',', '.').toDoubleOrNull() ?: 0.0
            val profitValue = profit.text.toString().replace(',', '.').toDoubleOrNull()
            if (!rateValue.isFinite() || rateValue < 0 || profitValue == null || !profitValue.isFinite() || profitValue < 0) {
                toast("تحقق من سعر الصرف وقيمة الربح")
            } else {
                settings = AppSettings(
                    syriatelTemplate = syTpl.text.toString().trim(), mtnTemplate = mtnTpl.text.toString().trim(),
                    pin = pin.text.toString(), binCode = bin.text.toString(), distributorCode = distributor.text.toString(),
                    distributorPassword = password.text.toString(), usdRate = rateValue,
                    profitType = if (profitTypeSpinner.selectedItemPosition == 1) "FIXED" else "PERCENT",
                    profitValue = profitValue, roundingStep = when (roundingSpinner.selectedItemPosition) { 0 -> 0; 2 -> 5; 3 -> 10; else -> 1 },
                    syriatelSimId = if (sySimSpinner == null || availableSims.isEmpty()) settings.syriatelSimId else if (sySimSpinner!!.selectedItemPosition == 0) "" else availableSims.getOrNull(sySimSpinner!!.selectedItemPosition - 1)?.id.orEmpty(),
                    mtnSimId = if (mtnSimSpinner == null || availableSims.isEmpty()) settings.mtnSimId else if (mtnSimSpinner!!.selectedItemPosition == 0) "" else availableSims.getOrNull(mtnSimSpinner!!.selectedItemPosition - 1)?.id.orEmpty()
                )
                val encrypted = storage.saveSettings(settings)
                toast(if (encrypted || listOf(settings.pin, settings.binCode, settings.distributorCode, settings.distributorPassword).all { it.isBlank() }) "تم حفظ الإعدادات" else "حُفظت الإعدادات العامة، لكن لم تُحفظ البيانات السرية المشفرة على هذا الإصدار")
                showPage("settings")
            }
        })

        pageBody.addView(separator())
        pageBody.addView(text("إضافة شركة اتصالات جديدة", 16f, C_TEXT, true))
        val newKey = settingField("رمز داخلي لاتيني، مثال alwafa", "", false, InputType.TYPE_CLASS_TEXT)
        val newName = settingField("اسم الشركة", "", false, InputType.TYPE_CLASS_TEXT)
        val prefixes = settingField("بادئات الأرقام مثل 097,098", "", false, InputType.TYPE_CLASS_TEXT)
        val currencySpinner = spinner(listOf("ليرة سورية", "دولار أمريكي"))
        val firstUnits = settingField("الفئة الأولى", "", false, InputType.TYPE_CLASS_NUMBER or InputType.TYPE_NUMBER_FLAG_DECIMAL)
        val firstPrice = settingField("سعر الفئة الأولى", "", false, InputType.TYPE_CLASS_NUMBER or InputType.TYPE_NUMBER_FLAG_DECIMAL)
        val newTemplate = settingField("قالب USSD اختياري", "", false, InputType.TYPE_CLASS_TEXT)
        pageBody.addView(label("عملة الفئات")); pageBody.addView(currencySpinner, matchWrap())
        pageBody.addView(button("إضافة الشركة إلى المسودة") {
            runCatching {
                addOrUpdateOperator(catalogJson, newKey.text.toString(), newName.text.toString(), prefixes.text.toString(),
                    if (currencySpinner.selectedItemPosition == 1) "USD" else "SYP_NEW",
                    firstUnits.text.toString(), firstPrice.text.toString(), newTemplate.text.toString())
            }.onSuccess { catalogJson = it; toast("أضيفت الشركة إلى المسودة؛ احفظ القائمة لتفعيلها") }
                .onFailure { toast(it.message ?: "تعذرت إضافة الشركة") }
        })

        pageBody.addView(separator())
        pageBody.addView(text("إضافة فئة إلى شركة موجودة", 16f, C_TEXT, true))
        val operatorList = operators.values.toList()
        val addDenomSpinner = spinner(operatorList.map { it.name })
        pageBody.addView(addDenomSpinner, matchWrap())
        val extraUnits = settingField("الكمية", "", false, InputType.TYPE_CLASS_NUMBER or InputType.TYPE_NUMBER_FLAG_DECIMAL)
        val extraPrice = settingField("السعر", "", false, InputType.TYPE_CLASS_NUMBER or InputType.TYPE_NUMBER_FLAG_DECIMAL)
        pageBody.addView(button("إضافة الفئة إلى المسودة") {
            val selected = operatorList.getOrNull(addDenomSpinner.selectedItemPosition)
            if (selected == null) toast("لا توجد شركة محددة") else runCatching {
                addDenominationToCatalog(catalogJson, selected.type.key, extraUnits.text.toString(), extraPrice.text.toString())
            }.onSuccess { catalogJson = it; toast("أضيفت الفئة إلى المسودة؛ احفظ القائمة لتفعيلها") }
                .onFailure { toast(it.message ?: "تعذرت إضافة الفئة") }
        })

        pageBody.addView(separator())
        pageBody.addView(text("قائمة الفئات والبادئات (تحرير متقدم)", 16f, C_TEXT, true))
        pageBody.addView(text("راجع بيانات الشركات والفئات قبل التحويل؛ الأسعار والبادئات المنقولة من المصدر قد تحتاج تحديثاً.", 11f, C_MUTED, false))
        val json = settingField("JSON", catalogJson, false, InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_FLAG_MULTI_LINE).apply {
            minLines = 6
            gravity = Gravity.TOP or Gravity.RIGHT
        }
        pageBody.addView(button("حفظ القائمة والتحقق منها") {
            runCatching { validateCatalog(json.text.toString()) }
                .onSuccess { parsed ->
                    operators = parsed; catalogJson = json.text.toString(); storage.saveCatalogJson(catalogJson)
                    toast("تم التحقق من القائمة وحفظ ${operators.size} شركة")
                }
                .onFailure { toast(it.message ?: "بيانات القائمة غير صالحة") }
        })
        pageBody.addView(button("استعادة القائمة الأصلية") {
            AlertDialog.Builder(this).setMessage("استعادة بيانات الشركات والفئات الأصلية؟")
                .setNegativeButton("إلغاء", null).setPositiveButton("استعادة") { _, _ ->
                    catalogJson = DEFAULT_CATALOG_JSON; operators = validateCatalog(catalogJson)
                    storage.resetCatalogJson(); showPage("settings")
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

    private fun exportCsv() {
        val builder = StringBuilder()
        builder.append("\uFEFF")
        builder.append(listOf("التاريخ", "الرقم", "الشركة", "الوحدات", "التكلفة", "الربح", "السعر النهائي", "الحالة").joinToString(",") { csvEscape(it) }).append('\n')
        records.forEach { r ->
            val values = listOf(r.dateTimeText, r.phone, r.operator.displayName, formatPlainNumber(r.units),
                formatPlainNumber(r.baseCostSyp), formatPlainNumber(r.profitSyp), formatPlainNumber(r.finalPriceSyp), r.status.title)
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
        if (requestCode == REQ_CREATE_CSV && resultCode == RESULT_OK && data?.data != null) {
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
