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
import android.os.Handler
import android.os.Environment
import android.os.Looper
import android.provider.Settings
import android.text.Editable
import android.text.InputType
import android.text.TextWatcher
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.view.WindowManager
import android.widget.AdapterView
import android.widget.AutoCompleteTextView
import android.widget.ArrayAdapter
import android.widget.Button
import android.widget.CheckBox
import android.widget.EditText
import android.widget.LinearLayout
import android.widget.ImageView
import android.widget.PopupWindow
import android.widget.RadioButton
import android.widget.RadioGroup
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
import java.util.concurrent.CancellationException
import java.util.concurrent.Executors
import java.util.concurrent.Future

private const val REQ_CALL_PHONE = 4101
private const val REQ_READ_PHONE = 4102
private const val REQ_CREATE_CSV = 4103
private const val REQ_PICK_CONTACT = 4104
private const val REQ_PICK_TRANSFER_CONTACT = 4107
private const val REQ_READ_CONTACTS = 4106
private const val REQ_CREATE_BACKUP = 4108
private const val REQ_RESTORE_BACKUP = 4109
private const val REQ_BALANCE_PERMISSION = 4105
private const val REQ_BALANCE_QUERY_CALL = 4110
private const val BALANCE_WORK_NAME = "sharaf-automatic-balance-refresh"

private var C_BG = Color.rgb(9, 13, 22)
private var C_PANEL = Color.rgb(20, 28, 43)
private var C_RAISED = Color.rgb(27, 39, 58)
private var C_TEXT = Color.rgb(220, 228, 242)
private var C_MUTED = Color.rgb(154, 169, 192)
private var C_BLUE = Color.rgb(190, 105, 255)
private var C_PURPLE = Color.rgb(151, 55, 245)
private const val CATALOG_URL = "https://raw.githubusercontent.com/sadman1984sad-pixel/sharaf-android/main/data/operator-catalog.json"
private const val CATALOG_CHECK_INTERVAL_MS = 24L * 60L * 60L * 1000L
private val UNRESOLVED_TEMPLATE_REGEX = Regex("\\{[^}]+\\}")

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
    // Keep the transfer form stable when the theme rebuilds the view hierarchy.
    private var transferPhoneValue = ""
    private var transferCategoryValue = ""
    private var transferNotesValue = ""
    private var transferOperatorKey = ""
    private var contactSearchGeneration = 0L
    private var contactPermissionRequested = false
    private val contactSearchExecutor = Executors.newSingleThreadExecutor()
    private val contactNameByPhone = mutableMapOf<String, String>()
    // Loaded only after the user starts a contact search; stays on-device and is refreshed on resume.
    private var cachedDevicePhoneContacts: List<Pair<String, String>>? = null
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
    private var pendingBackupFileContent = ""
    // Expensive split-plan searches run away from Android's main/UI thread.
    private val bundlePlannerExecutor = Executors.newSingleThreadExecutor()
    private val balanceQueryExecutor = Executors.newSingleThreadExecutor()
    private val bundlePlanHandler = Handler(Looper.getMainLooper())
    private var bundlePlanGeneration = 0L
    private var bundlePlanFuture: Future<*>? = null
    private var pendingBundlePlanRunnable: Runnable? = null
    private var historyDisplayLimit = 50
    private var customerDisplayLimit = 50

    private lateinit var root: LinearLayout
    private lateinit var pageBody: LinearLayout
    private lateinit var pageTitle: TextView
    private lateinit var backButton: Button
    private lateinit var drawer: PopupWindow

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        window.setSoftInputMode(WindowManager.LayoutParams.SOFT_INPUT_ADJUST_RESIZE)
        if (Build.VERSION.SDK_INT >= 21) runCatching {
            window.javaClass.getMethod("setStatusBarColor", Int::class.javaPrimitiveType).invoke(window, C_BG)
            window.javaClass.getMethod("setNavigationBarColor", Int::class.javaPrimitiveType).invoke(window, C_BG)
        }
        storage = LocalStorage(this)
        settings = storage.loadSettings()
        applyThemePalette(settings.darkMode)
        catalogJson = storage.loadCatalogJson()
        operators = runCatching { validateCatalog(catalogJson) }
            .getOrElse { validateCatalog(DEFAULT_CATALOG_JSON) }
        records = storage.loadRecords()
        customers = storage.loadCustomers()
        showSplashScreen()
        Handler(Looper.getMainLooper()).postDelayed({
            if (isFinishing) return@postDelayed
            buildShell()
            showPage("transfer", remember = false)
            scheduleCatalogRefresh()
            scheduleBalanceRefresh()
            syncCatalogFromInternet(force = false, notifyUser = false)
        }, 3000L)
    }

    override fun onResume() {
        super.onResume()
        if (::storage.isInitialized) {
            settings = storage.loadSettings()
            records = storage.loadRecords()
            customers = storage.loadCustomers()
            cachedDevicePhoneContacts = null
            if (currentPage == "balances") showPage("balances", remember = false)
        }
    }

    // Do not intercept touch events globally: Android's native EditText selection
    // handles long-press, drag handles, and the copy/paste contextual action mode.
    // The previous dispatchTouchEvent override cleared focus during that gesture on
    // legacy Android devices, causing the system text-selection UI to crash the app.

    private fun showSplashScreen() {
        // Use the approved complete Sharaf splash artwork (not a placeholder logo).
        // A normal JPEG drawable keeps this compatible with the app's minSdk 16.
        val splash = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            gravity = Gravity.CENTER
            setPadding(dp(8), dp(8), dp(8), dp(8))
            setBackgroundColor(Color.BLACK)
        }
        val availableWidth = (resources.displayMetrics.widthPixels - dp(24)).coerceAtLeast(dp(160))
        val availableHeight = (resources.displayMetrics.heightPixels - dp(48)).coerceAtLeast(dp(240))
        // Approved splash artwork is a vertical 2:3 image. Keep that ratio on
        // compact legacy screens instead of placing it in a square container.
        val imageWidth = minOf(dp(360), availableWidth, availableHeight * 2 / 3)
        val imageHeight = imageWidth * 3 / 2
        val artwork = ImageView(this).apply {
            setImageResource(R.drawable.sharaf_splash)
            scaleType = ImageView.ScaleType.FIT_CENTER
            contentDescription = "الهوية المعتمدة لتطبيق شرف لتحويل الرصيد"
            adjustViewBounds = true
        }
        splash.addView(artwork, LinearLayout.LayoutParams(imageWidth, imageHeight).apply {
            gravity = Gravity.CENTER
        })
        setContentView(splash)
    }

    private fun buildShell() {
        root = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setBackgroundColor(C_BG)
            setRtlCompat(this, true)
        }
        // Keep one compact header so more of the simple transfer screen remains
        // visible on older Samsung Duos displays.
        val bar = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(dp(8), dp(5), dp(8), dp(5))
            setBackgroundColor(C_BG)
        }
        val menuButton = navButton("☰") { showSideMenu() }
        bar.addView(menuButton, LinearLayout.LayoutParams(dp(42), dp(44)).apply {
            rightMargin = dp(6)
        })
        val brand = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            gravity = Gravity.CENTER_VERTICAL
        }
        brand.addView(text("شرف", 22f, C_TEXT, true))
        bar.addView(brand, LinearLayout.LayoutParams(0, -2, 1f))
        pageTitle = text("التحويل", 16f, C_BLUE, true)
        bar.addView(pageTitle, LinearLayout.LayoutParams(-2, -2).apply {
            leftMargin = dp(6)
        })
        val themeButton = navButton(if (settings.darkMode) "☼" else "☾") {
            toggleDarkMode()
        }.apply {
            textSize = 23f
            contentDescription = "تبديل المظهر"
        }
        bar.addView(themeButton, LinearLayout.LayoutParams(dp(42), dp(44)).apply {
            leftMargin = dp(4)
        })
        backButton = navButton("رجوع") { navigateBack() }
        bar.addView(backButton, LinearLayout.LayoutParams(dp(66), dp(44)).apply {
            leftMargin = dp(4)
        })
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
            setPadding(dp(12), dp(8), dp(12), dp(16))
        }
        scroll.addView(pageBody)
        root.addView(scroll, LinearLayout.LayoutParams(-1, 0, 1f))

        setContentView(root)
    }

    private fun showSideMenu() {
        val panel = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(16), dp(22), dp(16), dp(18))
            setBackground(GradientDrawable().apply {
                setColor(C_PANEL)
                cornerRadius = dp(18).toFloat()
                setStroke(dp(1), C_RAISED)
            })
            setRtlCompat(this, true)
        }
        panel.addView(text("شرف", 23f, C_TEXT, true))
        panel.addView(text("إدارة تحويل الرصيد", 12f, C_MUTED, false))
        panel.addView(separator())
        val entries = listOf(
            "التحويل السريع" to "transfer",
            "سجل التحويلات والأرباح" to "history",
            "دليل الزبائن" to "customers",
            "أرصدة الشرائح" to "balances",
            "أكواد الشبكات (سيريتل وMTN)" to "codes",
            "إعدادات التحويل والشركات" to "settings",
            "حفظ المعلومات واستعادتها" to "backup"
        )
        entries.forEach { (title, destination) ->
            panel.addView(button(title) {
                drawer.dismiss()
                showPage(destination)
            }, matchWrap())
        }
        panel.addView(separator())
        panel.addView(text("أكواد سيريتل", 15f, C_BLUE, true))
        panel.addView(button("معرفة رصيد الوحدات") {
            drawer.dismiss()
            runSyriatelShortcut("balance")
        }, matchWrap())
        panel.addView(button("تغيير الرمز السري لخط سيريتل") {
            drawer.dismiss()
            promptSyriatelPinChange()
        }, matchWrap())
        panel.addView(button("قائمة خدمات عبيلي") {
            drawer.dismiss()
            confirmAndOpenDialer("قائمة خدمات عبيلي", SYRIATEL_ABILI_MENU_CODE)
        }, matchWrap())
        panel.addView(button("إهداء الرصيد — إهداء الباقات") {
            drawer.dismiss()
            confirmAndOpenDialer("إهداء الرصيد", SYRIATEL_GIFT_BALANCE_CODE)
        }, matchWrap())
        panel.addView(separator())
        panel.addView(button(if (settings.silentMode) "إيقاف الوضع الصامت" else "تفعيل الوضع الصامت") {
            drawer.dismiss()
            toggleSilentMode()
        }, matchWrap())
        panel.addView(button(if (settings.darkMode) "التبديل إلى المظهر الفاتح" else "التبديل إلى المظهر الداكن") {
            drawer.dismiss()
            toggleDarkMode()
        }, matchWrap())
        panel.addView(text("هذه هي أقسام التطبيق المتاحة حالياً.", 11f, C_MUTED, false))
        // Make the complete drawer usable on compact and older phone displays.
        val menuScroll = ScrollView(this).apply {
            isFillViewport = true
            overScrollMode = View.OVER_SCROLL_IF_CONTENT_SCROLLS
            addView(panel, ViewGroup.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT
            ))
        }
        drawer = PopupWindow(menuScroll, dp(286), root.height.coerceAtLeast(dp(480)), true).apply {
            isOutsideTouchable = true
            setBackgroundDrawable(GradientDrawable().apply {
                setColor(C_PANEL)
                cornerRadius = dp(18).toFloat()
            })
            if (Build.VERSION.SDK_INT >= 21) elevation = dp(12).toFloat()
            showAtLocation(root, Gravity.TOP or Gravity.RIGHT, dp(8), dp(8))
        }
    }

    private fun applyThemePalette(dark: Boolean) {
        if (dark) {
            C_BG = Color.rgb(9, 7, 17)
            C_PANEL = Color.rgb(24, 17, 36)
            C_RAISED = Color.rgb(48, 35, 65)
            C_TEXT = Color.rgb(238, 231, 247)
            C_MUTED = Color.rgb(174, 160, 194)
            C_BLUE = Color.rgb(205, 151, 255)
            C_PURPLE = Color.rgb(145, 64, 220)
        } else {
            C_BG = Color.rgb(247, 244, 251)
            C_PANEL = Color.rgb(255, 255, 255)
            C_RAISED = Color.rgb(224, 213, 237)
            C_TEXT = Color.rgb(40, 29, 52)
            C_MUTED = Color.rgb(111, 96, 128)
            C_BLUE = Color.rgb(126, 54, 178)
            C_PURPLE = Color.rgb(103, 39, 151)
        }
        if (Build.VERSION.SDK_INT >= 21) runCatching {
            window.statusBarColor = C_BG
            window.navigationBarColor = C_BG
        }
    }

    private fun persistUiSettings(updated: AppSettings): Boolean {
        val saved = storage.saveSettings(updated)
        val restored = storage.loadSettings()
        val verified = saved &&
            restored.darkMode == updated.darkMode &&
            restored.silentMode == updated.silentMode &&
            restored.autoFillDenomination == updated.autoFillDenomination
        if (verified) {
            settings = restored
            return true
        }
        toast("تعذر حفظ إعدادات الواجهة والتحقق منها")
        return false
    }

    private fun toggleSilentMode() {
        val updated = settings.copy(silentMode = !settings.silentMode)
        if (persistUiSettings(updated)) {
            val page = currentPage.ifBlank { "transfer" }
            buildShell()
            showPage(page, remember = false)
        }
    }

    private fun toggleDarkMode() {
        val updated = settings.copy(darkMode = !settings.darkMode)
        if (persistUiSettings(updated)) {
            applyThemePalette(settings.darkMode)
            val page = currentPage.ifBlank { "transfer" }
            buildShell()
            showPage(page, remember = false)
        }
    }

    private fun currentNavigationSnapshot() =
        NavigationSnapshot(currentPage, settingsSection, selectedOtherOperatorKey)

    private fun rememberNavigationState() {
        if (currentPage.isBlank()) return
        val snapshot = currentNavigationSnapshot()
        if (navigationStack.lastOrNull() != snapshot) navigationStack.add(snapshot)
    }

    private fun showPage(page: String, remember: Boolean = true) {
        cancelPendingBundlePlans()
        if (remember && currentPage.isNotBlank() && currentPage != page) rememberNavigationState()
        // The catalog is loaded once on startup and updated by the catalog worker.
        // Re-reading and reparsing it synchronously on every return to this page caused
        // avoidable pauses on low-memory and older devices.
        currentPage = page
        pageTitle.text = when (page) {
            "history" -> "السجل والأرباح"
            "settings" -> "الإعدادات"
            "customers" -> "دليل الزبائن"
            "balances" -> "أرصدة الشرائح"
            "backup" -> "حفظ المعلومات واستعادتها"
            "codes" -> "أكواد الشبكات"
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
            "backup" -> renderBackupRestore()
            "codes" -> renderNetworkCodes()
            else -> renderTransfer()
        }
    }

    private fun cancelPendingBundlePlans() {
        bundlePlanGeneration += 1L
        pendingBundlePlanRunnable?.let { bundlePlanHandler.removeCallbacks(it) }
        pendingBundlePlanRunnable = null
        bundlePlanFuture?.cancel(true)
        bundlePlanFuture = null
    }

    override fun onDestroy() {
        cancelPendingBundlePlans()
        contactSearchGeneration += 1L
        contactSearchExecutor.shutdownNow()
        bundlePlannerExecutor.shutdownNow()
        super.onDestroy()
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


    private fun renderNetworkCodes() {
        pageBody.addView(text("مرجع أكواد الشبكات", 24f, C_TEXT, true), matchWrap())
        pageBody.addView(text("اختر الشركة ثم التصنيف. اضغط على الكود لنسخه أو زر الاتصال لفتحه.", 17f, C_MUTED, false), matchWrap())
        val data = listOf(
            listOf("سيريتل", "الرقم والرمز السري وتحويل الرصيد", listOf(
                listOf("*150*50#", "كود الشريحة لتعبئة الرصيد عند عدم معرفة الرقم"),
                listOf("*125#", "معرفة الرمز السري لتحويل الرصيد"),
                listOf("*181#", "تحويل الرصيد بين الخطوط"),
                listOf("*1233#", "إهداء الرصيد والباقات والخدمات لرقم سيريتل آخر مجاناً"),
                listOf("*199#", "أسعار فئات الشحن قبل الضرائب وبعدها"),
                listOf("*155#", "معرفة تعرفة دقيقة الاتصال")
            )),
            listOf("سيريتل", "الرصيد والفواتير والاستهلاك", listOf(
                listOf("*100#", "كشف الرصيد"),
                listOf("*101#", "الفواتير والاستهلاك الجاري ورصيد الباقات"),
                listOf("*102#", "رصيد الميغات في شريحة السيرف الفاتورة")
            )),
            listOf("سيريتل", "إدارة الخط والخصوصية والاتصال", listOf(
                listOf("*159#", "الأرقام المسجلة باسمك، قفل أو إلغاء شريحة، وإعادة تفعيل الخط في مرحلة السماح"),
                listOf("*111#", "الخدمات الشاملة: الكاشف الدائم، رمز PUK، سنة صلاحية، التجوال الدولي، حاكيني على حسابي"),
                listOf("*128#", "خدمة سنة صلاحية مباشرة"),
                listOf("*110*الرقم#", "الرجاء الاتصال بي عند نفاد الرصيد"),
                listOf("*188#", "خدمة كفيها عالحساب (ويُتداول أيضاً *118# في قوائم أقدم)"),
                listOf("*1557#", "حظر الأرقام المزعجة (ويظهر أيضاً *157# لخدمة ستوب في بعض القوائم)"),
                listOf("*1250#", "إيقاف خط المكالمات الفاتورة مؤقتاً"),
                listOf("*171#", "خدمة رقمي الجديد لإعلام المتصلين برسالة تتضمن رقمك الجديد")
            )),
            listOf("سيريتل", "الإنترنت والباقات", listOf(
                listOf("*055#", "تفعيل أو إلغاء 4G سوبر سيرف"),
                listOf("*103#", "تفعيل 2G لخطوط السيرف"),
                listOf("*113#", "قائمة باقات سيرف والرسائل"),
                listOf("*070#", "باقات الإنترنت الليلية وExtreme"),
                listOf("*606#", "باقات منوعة"),
                listOf("*666#", "باقات صبايا"),
                listOf("*555#", "خدمة شببلينك للطلاب"),
                listOf("*444#", "عروض حماة الديار"),
                listOf("*999#", "عروض منوعة")
            )),
            listOf("سيريتل", "التجوال والخدمات الإضافية والتصريح", listOf(
                listOf("*151#", "التجوال الدولي"),
                listOf("*1333#", "رنة بغنية (أو *183#)"),
                listOf("*1111#", "استبدال نقاط برنامج شكراً"),
                listOf("*580#", "بوابة تطبيقات سيريتل وأقرب إليك"),
                listOf("*134#", "التصريح عن الجوال"),
                listOf("*3040#", "خدمات الكاش ودفع الفواتير"),
                listOf("*9884#", "خدمات البطاقة الذكية العائلية")
            )),
            listOf("MTN", "الرقم والرمز السري وتحويل الرصيد", listOf(
                listOf("*124#", "معرفة رقم خطك"),
                listOf("*125#", "معرفة الرمز السري لتحويل الرصيد"),
                listOf("*181#", "تحويل الرصيد من خط لآخر: اختيار تحويل الليرات ثم رقم المستلم والمبلغ والتأكيد"),
                listOf("*112#", "معرفة كلفة الاتصال")
            )),
            listOf("MTN", "الرصيد والفواتير والاستهلاك", listOf(
                listOf("*100#", "معرفة الرصيد"),
                listOf("*100*1#", "رصيد باقة الرسائل"),
                listOf("*100*3#", "رصيد باقة الإنترنت"),
                listOf("*180#", "رصيد الدقائق المجانية"),
                listOf("*101#", "معرفة الفاتورة")
            )),
            listOf("MTN", "إدارة الخط والخصوصية والاتصال", listOf(
                listOf("*159#", "الأرقام المسجلة باسمك وإيقافها أو إلغائها"),
                listOf("*144*الرقم#", "خدمة اتصل بي"),
                listOf("*9#", "خدمة حاكيني على حسابي"),
                listOf("*363#", "حجب الأرقام المزعجة"),
                listOf("*365#", "خدمة سنة صلاحية")
            )),
            listOf("MTN", "الإنترنت والباقات", listOf(
                listOf("*062#", "تفعيل 4G"),
                listOf("*103#", "التحكم بخطوط سبيد"),
                listOf("*080#", "باقات كوول واليوتيوب والألعاب"),
                listOf("*012#", "باقات السهر"),
                listOf("*120#", "شراء بطاقات إنترنت"),
                listOf("*228#", "قوائم الباقات والخدمات الشاملة"),
                listOf("*666#", "قوائم الباقات والخدمات الشاملة"),
                listOf("*111#", "قوائم الباقات والخدمات الشاملة")
            )),
            listOf("MTN", "التجوال والدفع والتصريح", listOf(
                listOf("*123#", "التجوال"),
                listOf("*2021#", "الدفع الإلكتروني عبر MTN كاش"),
                listOf("*134#", "معرفة حالة الجهاز على الشبكة"),
                listOf("*135#", "التصريح عن جهاز يحتاج جمركة")
            ))
        )
        val provider = spinner(listOf("سيريتل Syriatel", "MTN"))
        provider.minimumHeight = dp(64)
        pageBody.addView(label("الشركة"))
        pageBody.addView(provider, matchWrap())
        val content = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
        pageBody.addView(content, matchWrap())
        fun showGroups(network: String) {
            content.removeAllViews()
            data.filter { it[0] == network }.forEach { group ->
                content.addView(text(group[1] as String, 20f, C_BLUE, true), matchWrap())
                @Suppress("UNCHECKED_CAST")
                (group[2] as List<List<String>>).forEach { item ->
                    val code = item[0]
                    val description = item[1]
                    val card = cardColumn()
                    card.addView(text(code, 24f, C_TEXT, true), matchWrap())
                    card.addView(text(description, 17f, C_MUTED, false), matchWrap())
                    val actions = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL }
                    actions.addView(button("نسخ الكود") {
                        val clipboard = getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager
                        clipboard.setPrimaryClip(ClipData.newPlainText("USSD", code))
                        toast("تم نسخ " + code)
                    }, LinearLayout.LayoutParams(0, dp(54), 1f).apply { rightMargin = dp(5) })
                    actions.addView(button("فتح الاتصال") {
                        confirmAndOpenDialer("تشغيل " + code, code)
                    }, LinearLayout.LayoutParams(0, dp(54), 1f).apply { leftMargin = dp(5) })
                    card.addView(actions, matchWrap())
                    content.addView(card, matchWrap())
                }
            }
        }
        showGroups("سيريتل")
        provider.onItemSelectedListener = object : AdapterView.OnItemSelectedListener {
            override fun onNothingSelected(parent: AdapterView<*>?) = Unit
            override fun onItemSelected(parent: AdapterView<*>?, view: View?, position: Int, id: Long) {
                showGroups(if (position == 0) "سيريتل" else "MTN")
            }
        }
    }

    private fun renderTransfer() {
        pageBody.addView(text("التحويل السريع", 20f, C_TEXT, true))

        // Quick balance shortcuts reuse the exact per-carrier USSD query code and SIM
        // saved in the existing SIM-balance settings section.
        val carrierBalanceRow = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
        }
        fun addBalanceShortcut(
            key: String,
            title: String,
            accent: Int,
            darkText: Boolean
        ) {
            val snapshot = storage.loadBalanceSnapshot(key)
            val amountLabel = snapshot.amount?.let { formatPlainNumber(it) } ?: "استعلام"
            val shortcut = button("$title  •  $amountLabel") {
                val credentials = settings.credentialsFor(key)
                val code = credentials.balanceQueryCode.trim()
                val simId = if (key == OperatorType.MTN.key) settings.mtnSimId else settings.syriatelSimId
                if (code.isBlank()) {
                    toast("احفظ كود استعلام $title أولاً في قسم أرصدة الشرائح")
                    showPage("balances")
                } else {
                    startBalanceQuery(key, title, code, simId)
                }
            }.apply {
                textSize = 15f
                minHeight = dp(48)
                setTextColor(if (darkText) Color.rgb(25, 25, 25) else Color.WHITE)
                background = rounded(accent, 12)
                contentDescription = "فتح كود الاستعلام عن رصيد $title. آخر رصيد محفوظ: $amountLabel"
            }
            carrierBalanceRow.addView(shortcut, LinearLayout.LayoutParams(0, dp(50), 1f).apply {
                if (key == OperatorType.MTN.key) leftMargin = dp(4) else rightMargin = dp(4)
            })
        }
        addBalanceShortcut(
            OperatorType.SYRIATEL.key, "رصيد سيريتل",
            Color.rgb(205, 43, 53), false
        )
        addBalanceShortcut(
            OperatorType.MTN.key, "رصيد MTN",
            Color.rgb(255, 196, 0), true
        )
        pageBody.addView(carrierBalanceRow, matchWrap())
        pageBody.addView(text(
            "ينفذ كل زر كود USSD المحفوظ للشريحة المحددة ويعرض رد الشركة داخل شرف تلقائياً على Android 8.0 فأحدث. على الإصدارات الأقدم يفتح شاشة الاتصال كحل متوافق.",
            12f, C_MUTED, false
        ), matchWrap())

        pageBody.addView(label("رقم الهاتف"))
        val phoneSuggestionAdapter = object : ArrayAdapter<String>(
            this, android.R.layout.simple_dropdown_item_1line, mutableListOf<String>()
        ) {
            private fun styleRow(view: View, position: Int): View {
                val label = getItem(position)?.toString().orEmpty()
                val separator = label.indexOf("  • ")
                val number = if (separator >= 0) label.substring(0, separator) else label
                val name = if (separator >= 0) label.substring(separator + 4) else ""
                return (view as? TextView)?.apply {
                    text = if (name.isNotBlank()) "$name\\n$number" else number
                    setTextColor(C_TEXT)
                    setBackgroundColor(C_PANEL)
                    textSize = 17f
                    isSingleLine = false
                    maxLines = 3
                    setPadding(dp(12), dp(10), dp(12), dp(10))
                    minHeight = dp(54)
                } ?: view
            }

            // Suggestions are filtered manually from the local contacts/customer index.
            // Android's background AutoComplete filter must not read or rewrite this adapter:
            // doing so races with refreshPhoneSuggestions and can crash when a row is tapped.
            private val noOpFilter = object : android.widget.Filter() {
                override fun performFiltering(constraint: CharSequence?): FilterResults =
                    FilterResults().apply { values = emptyList<String>(); count = 0 }

                override fun publishResults(constraint: CharSequence?, results: FilterResults?) {
                    // Keep the manually published suffix matches unchanged.
                }
            }
            override fun getFilter(): android.widget.Filter = noOpFilter

            override fun getView(position: Int, convertView: View?, parent: ViewGroup): View =
                styleRow(super.getView(position, convertView, parent), position)
            override fun getDropDownView(position: Int, convertView: View?, parent: ViewGroup): View =
                styleRow(super.getDropDownView(position, convertView, parent), position)
        }
        val phoneInput = SafeAutoCompleteTextView(this).apply {
            hint = "اكتب آخر 3 أرقام للعثور على الزبون"
            setTextColor(C_TEXT)
            setHintTextColor(C_MUTED)
            textSize = 22f
            inputType = InputType.TYPE_CLASS_PHONE
            setTextDirectionCompat(this, false)
            gravity = Gravity.CENTER_VERTICAL or Gravity.LEFT
            keyListener = android.text.method.DigitsKeyListener.getInstance("0123456789٠١٢٣٤٥٦٧٨٩۰۱۲۳۴۵۶۷۸۹+")
            setPadding(dp(12), dp(9), dp(12), dp(9))
            minHeight = dp(64)
            background = rounded(C_PANEL, 10)
            threshold = 3
            setAdapter(phoneSuggestionAdapter)
            setDropDownBackgroundDrawable(rounded(C_PANEL, 8))
            when {
                pendingTransferPhone.isNotBlank() -> setText(pendingTransferPhone)
                transferPhoneValue.isNotBlank() -> setText(transferPhoneValue)
            }
        }
        pendingTransferPhone = ""
        transferPhoneValue = phoneInput.text.toString()
        val phoneEntryRow = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
        }
        phoneEntryRow.addView(phoneInput, LinearLayout.LayoutParams(0, -2, 1f))
        phoneEntryRow.addView(button("👤") {
            runCatching {
                startActivityForResult(Intent(Intent.ACTION_PICK, ContactsContract.CommonDataKinds.Phone.CONTENT_URI), REQ_PICK_TRANSFER_CONTACT)
            }.onFailure { toast("تعذر فتح سجل الأسماء") }
        }, LinearLayout.LayoutParams(dp(52), dp(64)).apply { leftMargin = dp(6) })
        pageBody.addView(phoneEntryRow, matchWrap())
        // Keep the phone number field wide; recent numbers live on their own row.
        pageBody.addView(button("آخر الأرقام") {
            showRecentTransferPhones(phoneInput)
        }, LinearLayout.LayoutParams(-1, dp(48)).apply { bottomMargin = dp(8) })

        val customerMatchText = text("اكتب آخر 3 أرقام لعرض جهات الاتصال والأسماء المطابقة", 14f, C_MUTED, false)
        pageBody.addView(customerMatchText, matchWrap())
        val addCustomerForPhone = button("إضافة اسم لهذا الرقم") {
            val phone = cleanSyrianPhone(phoneInput.text.toString())
            if (isValidSyrianMobile(phone)) showCustomerDialog(phonePrefill = phone)
            else toast("أدخل رقم هاتف سوري صحيحاً أولاً")
        }
        addCustomerForPhone.visibility = View.GONE
        pageBody.addView(addCustomerForPhone, matchWrap())

        val opEntries = operators.values.toList()
        val opSpinner = spinner(opEntries.map { it.name }).apply {
            visibility = View.GONE
        }
        val restoredOperatorIndex = opEntries.indexOfFirst { it.type.key == transferOperatorKey }
        if (restoredOperatorIndex >= 0) opSpinner.setSelection(restoredOperatorIndex)
        // Compact carrier marks replace the large company selector; phone-prefix detection
        // selects the matching mark automatically, while tapping either mark allows override.
        val carrierMarks = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(0, dp(2), 0, dp(6))
        }
        fun carrierMark(title: String, symbol: String, color: Int, index: Int): TextView {
            return TextView(this).apply {
                text = "$symbol  $title"
                textSize = 13f
                setTextColor(C_TEXT)
                gravity = Gravity.CENTER
                setPadding(dp(10), dp(6), dp(10), dp(6))
                background = rounded(C_PANEL, 18)
                isClickable = true
                isFocusable = true
                setOnClickListener {
                    if (index in opEntries.indices) opSpinner.setSelection(index)
                }
                tag = Pair(index, color)
            }
        }
        val syriatelIndex = opEntries.indexOfFirst { it.type.key == OperatorType.SYRIATEL.key }
        val mtnIndex = opEntries.indexOfFirst { it.type.key == OperatorType.MTN.key }
        val syriatelMark = carrierMark("سيريتل", "S", 0xFFD52B35.toInt(), syriatelIndex)
        val mtnMark = carrierMark("MTN", "M", 0xFFFFC400.toInt(), mtnIndex)
        carrierMarks.addView(syriatelMark, LinearLayout.LayoutParams(-2, -2).apply { rightMargin = dp(6) })
        carrierMarks.addView(mtnMark, LinearLayout.LayoutParams(-2, -2))
        pageBody.addView(carrierMarks, matchWrap())
        pageBody.addView(opSpinner, matchWrap())

        val categoryAdapter = object : ArrayAdapter<String>(
            this, android.R.layout.simple_dropdown_item_1line, mutableListOf<String>()
        ) {
            private fun styleRow(view: View): View = (view as? TextView)?.apply {
                setTextColor(C_TEXT)
                setBackgroundColor(C_PANEL)
                textSize = 19f
                setPadding(dp(14), dp(12), dp(14), dp(12))
            } ?: view
            override fun getView(position: Int, convertView: View?, parent: ViewGroup): View =
                styleRow(super.getView(position, convertView, parent))
            override fun getDropDownView(position: Int, convertView: View?, parent: ViewGroup): View =
                styleRow(super.getDropDownView(position, convertView, parent))
        }
        // Track which carrier owns the visible category list. Phone-prefix detection
        // must switch both the selected carrier and its denominations, not only its badge.
        var categoryOperatorKey = opEntries.getOrNull(opSpinner.selectedItemPosition)?.type?.key.orEmpty()
        opEntries.getOrNull(opSpinner.selectedItemPosition)?.denominations?.map { it.formatUnits() }?.let {
            categoryAdapter.addAll(it)
        }
        if (transferOperatorKey.isBlank()) transferOperatorKey = categoryOperatorKey
        val bundleTargetInput = SafeAutoCompleteTextView(this).apply {
            hint = "اختر فئة أو اكتب المبلغ"
            setTextColor(C_TEXT)
            setHintTextColor(C_MUTED)
            textSize = 23f
            inputType = InputType.TYPE_CLASS_NUMBER or InputType.TYPE_NUMBER_FLAG_DECIMAL
            keyListener = android.text.method.DigitsKeyListener.getInstance("0123456789٠١٢٣٤٥٦٧٨٩۰۱۲۳۴۵۶۷۸۹.,٫")
            minHeight = dp(64)
            gravity = Gravity.CENTER_VERTICAL or Gravity.LEFT
            setPadding(dp(12), dp(9), dp(12), dp(9))
            background = rounded(C_PANEL, 10)
            setTextDirectionCompat(this, false)
            threshold = 0
            completionHint = "الفئات المتاحة"
            setAdapter(categoryAdapter)
            setDropDownBackgroundDrawable(rounded(C_PANEL, 8))
            if (transferCategoryValue.isNotBlank()) setText(transferCategoryValue, false)
            setOnFocusChangeListener { _, hasFocus ->
                if (hasFocus && categoryAdapter.count > 0) post { showDropDown() }
            }
        }
        pageBody.addView(label("الفئات — اختر من القائمة أو اكتب المبلغ"))
        pageBody.addView(bundleTargetInput, matchWrap())
        val notesInput = edit("ملاحظة اختيارية للتحويل", false,
            InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_FLAG_CAP_SENTENCES).apply {
            minLines = 1
            maxLines = 3
            if (transferNotesValue.isNotBlank()) setText(transferNotesValue)
        }
        notesInput.addTextChangedListener(object : TextWatcher {
            override fun beforeTextChanged(s: CharSequence?, start: Int, count: Int, after: Int) {}
            override fun onTextChanged(s: CharSequence?, start: Int, before: Int, count: Int) {
                transferNotesValue = s?.toString().orEmpty()
            }
            override fun afterTextChanged(s: Editable?) {}
        })
        val bundlePlansPanel = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            visibility = View.GONE
        }
        pageBody.addView(bundlePlansPanel, matchWrap())
        // Keep one stable transfer-bundle identity while the same input is being edited.
        val bundleTags = mutableMapOf<String, String>()
        var scheduleBundlePlansRefresh: () -> Unit = {}
        var updateBundlePrice: (List<TransferBundlePlan>, OperatorData) -> Unit = { _, _ -> }

        fun renderBundlePlans(
            plans: List<TransferBundlePlan>,
            phone: String,
            op: OperatorData,
            target: Double
        ) {
            bundlePlansPanel.removeAllViews()
            if (plans.isEmpty()) {
                bundlePlansPanel.addView(
                    text("لا توجد خطة مناسبة ضمن ست تحويلات لهذه الكمية.", 14f, C_MUTED, false),
                    matchWrap()
                )
                bundlePlansPanel.visibility = View.VISIBLE
                return
            }
            bundlePlansPanel.addView(text("خطة التحويل", 20f, C_BLUE, true), matchWrap())
            bundlePlansPanel.addView(text(
                "يمكن تنفيذ الخطة كاملة بالتتابع. سيطلب شرف تأكيد نتيجة كل تحويل قبل الانتقال إلى التالي.",
                13f, C_MUTED, false
            ), matchWrap())
            plans.forEachIndexed { planIndex, plan ->
                val tagKey = "${phone}|${op.type.key}|${formatPlainNumber(target)}|${planIndex}"
                if (bundleTags.size > 80) bundleTags.clear()
                val bundleTag = bundleTags.getOrPut(tagKey) {
                    "SHARAF_BUNDLE_${System.currentTimeMillis()}_${planIndex}_${(1000..9999).random()}"
                }
                if (planIndex > 0) bundlePlansPanel.addView(separator())

                val titleRow = LinearLayout(this).apply {
                    orientation = LinearLayout.HORIZONTAL
                    gravity = Gravity.CENTER_VERTICAL
                }
                titleRow.addView(text("الخطة ${planIndex + 1}", 18f, C_TEXT, true),
                    LinearLayout.LayoutParams(0, -2, 1f))
                titleRow.addView(text("${formatPlainNumber(plan.plannedUnits)} وحدة", 22f, C_BLUE, true))
                bundlePlansPanel.addView(titleRow, matchWrap())
                val match = if (plan.exactMatch) "مطابقة للكمية المطلوبة" else
                    "زيادة ${formatPlainNumber(plan.difference)} وحدة عن المطلوب"
                bundlePlansPanel.addView(text(match, 15f, C_MUTED, false), matchWrap())

                plan.denominations.forEachIndexed { index, denomination ->
                    val item = LinearLayout(this).apply {
                        orientation = LinearLayout.HORIZONTAL
                        gravity = Gravity.CENTER_VERTICAL
                        setPadding(0, dp(3), 0, dp(3))
                    }
                    val details = LinearLayout(this).apply {
                        orientation = LinearLayout.VERTICAL
                        gravity = Gravity.CENTER_VERTICAL
                    }
                    details.addView(text("${index + 1} ـ ${denomination.formatUnits()} وحدة", 20f, C_TEXT, true),
                        matchWrap())
                    val transferCode = buildCode(op, phone, denomination)
                    details.addView(text(
                        if (transferCode.isBlank()) "أكمل بيانات الشركة لإظهار الكود" else transferCode,
                        15f, C_BLUE, true
                    ), matchWrap())
                    item.addView(details, LinearLayout.LayoutParams(0, -2, 1f))
                    item.addView(button("تحويل") {
                        launchSingleBundleStep(phone, op, plan, notesInput.text.toString().trim(), bundleTag, index) {
                            scheduleBundlePlansRefresh()
                        }
                    }, LinearLayout.LayoutParams(dp(104), -2))
                    bundlePlansPanel.addView(item, matchWrap())
                }

                val actions = LinearLayout(this).apply {
                    orientation = LinearLayout.HORIZONTAL
                    gravity = Gravity.CENTER
                }
                actions.addView(button("تحويل الخطة كاملة") {
                    if (!isValidSyrianMobile(phone)) toast("أدخل رقم هاتف سوري صحيحاً أولاً")
                    else launchBundleStep(phone, op, plan, notesInput.text.toString().trim(), bundleTag, 0)
                }, LinearLayout.LayoutParams(0, -2, 1f).apply { rightMargin = dp(4) })
                actions.addView(button("تعديل") {
                    showBundlePlanDialog(phone, op, plan, notesInput.text.toString().trim(), bundleTag)
                }, LinearLayout.LayoutParams(0, -2, 1f).apply { leftMargin = dp(4) })
                bundlePlansPanel.addView(actions, matchWrap())
            }
            bundlePlansPanel.visibility = View.VISIBLE
        }

        scheduleBundlePlansRefresh = {
            pendingBundlePlanRunnable?.let { bundlePlanHandler.removeCallbacks(it) }
            pendingBundlePlanRunnable = null
            bundlePlanFuture?.cancel(true)
            bundlePlanFuture = null
            val requestId = ++bundlePlanGeneration

            val phone = cleanSyrianPhone(phoneInput.text.toString())
            val op = currentOperator(opSpinner.selectedItemPosition, opEntries, phone)
            val target = normalizeDigits(bundleTargetInput.text.toString())
                .replace('٫', '.').replace(',', '.').toDoubleOrNull()
            val isDirectCategory = findMatchingDenomination(op, bundleTargetInput.text.toString()) != null
            if (op == null || target == null || !target.isFinite() || target <= 0.0 || isDirectCategory) {
                bundlePlansPanel.removeAllViews()
                bundlePlansPanel.visibility = View.GONE
            } else {
                // Give the user time to finish typing; the combinatorial planner never
            // runs on the UI thread, so the keyboard and scrolling remain responsive.
            bundlePlansPanel.removeAllViews()
            bundlePlansPanel.addView(text("جارٍ تجهيز أفضل خطط التحويل…", 14f, C_MUTED, false), matchWrap())
            bundlePlansPanel.visibility = View.VISIBLE
            val denominationSnapshot = op.denominations.toList()
            val task = Runnable {
                if (requestId == bundlePlanGeneration && currentPage == "transfer") {
                    bundlePlanFuture = bundlePlannerExecutor.submit {
                        val result = runCatching {
                            planTransferBundleOptions(denominationSnapshot, target)
                                .sortedWith(
                                    compareBy<TransferBundlePlan>({ if (it.exactMatch) 0 else 1 })
                                        .thenBy { it.difference }
                                        .thenBy { it.denominations.size }
                                )
                                .take(if (target >= 5000.0) 3 else 2)
                        }
                        bundlePlanHandler.post {
                            if (requestId != bundlePlanGeneration || currentPage != "transfer" || isFinishing) {
                                return@post
                            }
                            result.onSuccess { plans ->
                                renderBundlePlans(plans, phone, op, target)
                                updateBundlePrice(plans, op)
                            }.onFailure { error ->
                                if (error !is CancellationException) {
                                    bundlePlansPanel.removeAllViews()
                                    bundlePlansPanel.addView(
                                        text(error.message ?: "تعذر إعداد خطط التحويل.", 14f, C_MUTED, false),
                                        matchWrap()
                                    )
                                    bundlePlansPanel.visibility = View.VISIBLE
                                }
                            }
                        }
                    }
                }
            }
            pendingBundlePlanRunnable = task
            bundlePlanHandler.postDelayed(task, 350L)
            }
        }

        // Keep the side-by-side layout on wide screens and stack it on compact Duos displays.
        val compactWidth = isCompactWidth()
        val balancePriceRow = LinearLayout(this).apply {
            orientation = if (compactWidth) LinearLayout.VERTICAL else LinearLayout.HORIZONTAL
            gravity = Gravity.TOP
            layoutDirection = View.LAYOUT_DIRECTION_LTR
        }
        val balanceColumn = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(10), dp(10), dp(10), dp(10))
            background = rounded(C_PANEL, 12)
        }
        balanceColumn.addView(label("الرصيد"))
        val priceColumn = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(10), dp(10), dp(10), dp(10))
            background = rounded(C_PANEL, 12)
        }
        priceColumn.addView(label("السعر النهائي"))
        val balanceText = text("—", 22f, C_TEXT, true)
        balanceColumn.addView(balanceText.apply { textSize = 25f; gravity = Gravity.CENTER })
        val priceText = text("—", 22f, C_BLUE, true)
        priceColumn.addView(priceText.apply { textSize = 23f; gravity = Gravity.CENTER })
        val breakdown = text("يُحسب وفق إعداداتك", 13f, C_MUTED, false)
        priceColumn.addView(breakdown)
        updateBundlePrice = { plans, op ->
            val bestPlan = plans.firstOrNull()
            if (bestPlan == null) {
                priceText.text = "—"
                breakdown.text = "لا توجد خطة تحويل مناسبة"
            } else {
                val costs = bestPlan.denominations.map { calculatePrice(op, it) }
                if (costs.all { it != null }) {
                    val baseTotal = costs.filterNotNull().sumOf { it.first }
                    val profitTotal = costs.filterNotNull().sumOf { it.second }
                    val finalTotal = costs.filterNotNull().sumOf { it.third }
                    priceText.text = formatPlainNumber(finalTotal) + " ل.س"
                    breakdown.text = "تكلفة الخطة: ${formatPlainNumber(baseTotal)} • الربح: ${formatPlainNumber(profitTotal)}"
                } else {
                    priceText.text = "تعذر حساب السعر"
                    breakdown.text = "تحقق من إعدادات الربح أو فعّل سعر الصرف عند الحاجة"
                }
            }
        }
        val balanceParams = if (compactWidth) {
            LinearLayout.LayoutParams(-1, -2).apply { bottomMargin = dp(8) }
        } else LinearLayout.LayoutParams(0, -2, 1f).apply { rightMargin = dp(4) }
        val priceParams = if (compactWidth) {
            LinearLayout.LayoutParams(-1, -2)
        } else LinearLayout.LayoutParams(0, -2, 1f).apply { leftMargin = dp(4) }
        balancePriceRow.addView(balanceColumn, balanceParams)
        balancePriceRow.addView(priceColumn, priceParams)
        pageBody.addView(balancePriceRow, matchWrap())

        pageBody.addView(label("كود التحويل الكامل — للعرض أمام البائع"))
        val codePreview = SafeSelectableTextView(this).apply {
            text = "أدخل رقم الهاتف واختر الشركة وفئة الرصيد لعرض الكود كاملاً"
            textSize = 21f
            setTextColor(C_TEXT)
            setBackground(rounded(C_PANEL, 12))
            setPadding(dp(14), dp(16), dp(14), dp(16))
            gravity = Gravity.CENTER
            setTextDirectionCompat(this, false)
            setTextIsSelectable(true)
        }
        pageBody.addView(codePreview, matchWrap())
        pageBody.addView(button("نسخ كود التحويل") {
            val value = (codePreview.tag as? String).orEmpty()
            if (value.startsWith("*") && value.endsWith("#") &&
                !Regex("\\{[^}]+\\}").containsMatchIn(value) &&
                value.length <= 120 && value.none { it.isWhitespace() }) {
                val clipboard = getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager
                clipboard.setPrimaryClip(ClipData.newPlainText("كود تحويل شرف", value))
                toast("تم نسخ كود التحويل")
            } else toast("أكمل رقم الهاتف والشركة والفئة والبيانات السرية أولاً")
        }, matchWrap())

        pageBody.addView(label("ملاحظات"))
        pageBody.addView(notesInput, matchWrap())
        val transferButton = button("تحويل") {
            val phone = cleanSyrianPhone(phoneInput.text.toString())
            val op = currentOperator(opSpinner.selectedItemPosition, opEntries, phone)
            val denom = findMatchingDenomination(op, bundleTargetInput.text.toString())
            val code = buildCode(op, phone, denom)
            val note = notesInput.text.toString().trim()
            if (!isValidSyrianMobile(phone) || op == null) {
                toast("تحقق من رقم الهاتف والشركة")
            } else if (denom == null) {
                toast("هذه ليست فئة مباشرة؛ اختر فئة من القائمة أو استخدم إحدى خطط التحويل")
            } else if (op.type.key == OperatorType.MTN.key && settings.credentialsFor(OperatorType.MTN.key).pin.isBlank()) {
                toast("أدخل الرقم السري في إعدادات MTN أولاً")
                navigateToSettingsSection("mtn")
            } else if (code.isBlank()) {
                toast("أكمل قالب USSD وبيانات الشركة من الإضافات ثم الإعدادات")
            } else if (code.length > 120 || code.any { it.isWhitespace() }) {
                toast("كود USSD غير صالح؛ راجع إعدادات الشركة")
            } else if (UNRESOLVED_TEMPLATE_REGEX.containsMatchIn(code)) {
                toast("بقي متغير غير مستبدل في كود USSD؛ راجع إعدادات الشركة")
            } else if (!code.startsWith("*") || !code.endsWith("#")) {
                toast("صيغة USSD يجب أن تبدأ بـ * وتنتهي بـ #")
            } else {
                val price = calculatePrice(op, denom)
                val priceNote = if (price == null) "\nملاحظة: تحقق من إعدادات الربح أو فعّل خيار سعر الصرف وأدخل قيمته إذا كنت تريد التحويل من الدولار." else ""
                val noteText = if (note.isBlank()) "" else "\nملاحظات: " + note
                AlertDialog.Builder(this)
                    .setTitle("تأكيد التحويل")
                    .setMessage("الرقم: " + phone + "\nالشركة: " + op.name +
                        "\nالرصيد: " + denom.formatUnits() + " وحدة" +
                        "\nالسعر: " + (price?.third?.let { formatPlainNumber(it) + " ل.س" } ?: "غير محسوب") +
                        noteText + priceNote +
                        "\n\nسيتم فتح قائمة USSD لإكمال التحويل. لا يعتبر التحويل ناجحاً حتى تؤكد النتيجة من رد الشركة.")
                    .setNegativeButton("إلغاء", null)
                    .setPositiveButton("متابعة") { _, _ ->
                        val simId = when (op.type.key) {
                            OperatorType.SYRIATEL.key -> settings.syriatelSimId
                            OperatorType.MTN.key -> settings.mtnSimId
                            else -> ""
                        }
                        beginTransfer(code, phone, op, denom, price, simId, note)
                    }
                    .show()
            }
        }.apply {
            textSize = 21f
            minHeight = dp(64)
            background = rounded(Color.rgb(32, 105, 220), 16)
        }
        pageBody.addView(transferButton, LinearLayout.LayoutParams(-1, dp(64)).apply {
            topMargin = dp(8)
            bottomMargin = dp(16)
        })

        fun refreshPreview() {
            val phone = cleanSyrianPhone(phoneInput.text.toString())
            val detected = detectOperator(phone, operators)
            val selected = if (detected != null) operators[detected] else opEntries.getOrNull(opSpinner.selectedItemPosition)
            if (detected != null) {
                val idx = opEntries.indexOfFirst { it.type == detected }
                if (idx >= 0 && opSpinner.selectedItemPosition != idx) opSpinner.setSelection(idx)
                transferOperatorKey = detected.key
            }
            val selectedIndex = opEntries.indexOfFirst { it.type == selected?.type }
            val selectedKey = selected?.type?.key.orEmpty()
            if (selectedKey != categoryOperatorKey) {
                categoryOperatorKey = selectedKey
                transferOperatorKey = selectedKey
                transferCategoryValue = ""
                val categoryLabels = selected?.denominations?.map { it.formatUnits() }.orEmpty()
                categoryAdapter.clear()
                categoryAdapter.addAll(categoryLabels)
                categoryAdapter.notifyDataSetChanged()
                bundleTargetInput.setText("", false)
                bundlePlansPanel.removeAllViews()
                bundlePlansPanel.visibility = View.GONE
            }
            listOf(syriatelMark, mtnMark).forEach { mark ->
                val info = mark.tag as? Pair<*, *>
                val active = info?.first == selectedIndex
                val accent = info?.second as? Int ?: C_PANEL
                mark.background = rounded(if (active) accent else C_PANEL, 18)
                mark.setTextColor(if (active && accent == 0xFFFFC400.toInt()) 0xFF202020.toInt() else C_TEXT)
                mark.alpha = if (active) 1f else 0.62f
            }
            val typedCategory = bundleTargetInput.text.toString()
            val denom = findMatchingDenomination(selected, typedCategory)
            val generatedCode = if (phone.isNotBlank() && selected != null && denom != null)
                buildCode(selected, phone, denom) else ""
            codePreview.tag = generatedCode.takeIf {
                it.startsWith("*") && it.endsWith("#") &&
                    !UNRESOLVED_TEMPLATE_REGEX.containsMatchIn(it) &&
                    it.length <= 120 && it.none { ch -> ch.isWhitespace() }
            }
            codePreview.text = when {
                phone.isBlank() -> "أدخل رقم الهاتف لعرض كود التحويل"
                selected == null -> "اختر شركة الاتصالات"
                typedCategory.isBlank() -> "اختر فئة من القائمة أو اكتب المبلغ"
                denom == null -> "هذه الكمية ليست فئة مباشرة؛ اختر خطة التحويل أدناه"
                generatedCode.isBlank() -> "أكمل بيانات الشركة السرية في الإعدادات لعرض الكود"
                else -> generatedCode
            }
            if (selected == null) {
                balanceText.text = "—"
                priceText.text = "—"
                breakdown.text = "اختر الشركة أولاً"
            } else if (denom == null) {
                balanceText.text = if (typedCategory.isBlank()) "—" else typedCategory
                priceText.text = if (typedCategory.isBlank()) "—" else "جارٍ حساب السعر…"
                breakdown.text = if (typedCategory.isBlank()) "اختر فئة أو اكتب المبلغ" else
                    "جارٍ حساب أفضل خطة من الفئات المتاحة"
            } else {
                val price = calculatePrice(selected, denom)
                balanceText.text = denom.formatUnits()
                priceText.text = price?.third?.let { formatPlainNumber(it) + " ل.س" }
                    ?: "تعذر حساب السعر"
                breakdown.text = if (price == null) "تعذر حساب السعر" else
                    "التكلفة: " + formatPlainNumber(price.first) + " • الربح: " + formatPlainNumber(price.second)
            }
        }

        fun updateDenominations(operatorIndex: Int) {
            val op = opEntries.getOrNull(operatorIndex)
            val key = op?.type?.key.orEmpty()
            if (key == categoryOperatorKey) {
                refreshPreview()
                return
            }
            categoryOperatorKey = key
            transferOperatorKey = key
            transferCategoryValue = ""
            val categoryLabels = op?.denominations?.map { it.formatUnits() }.orEmpty()
            categoryAdapter.clear()
            categoryAdapter.addAll(categoryLabels)
            categoryAdapter.notifyDataSetChanged()
            bundleTargetInput.setText("", false)
            bundlePlansPanel.removeAllViews()
            bundlePlansPanel.visibility = View.GONE
            refreshPreview()
        }

        pageBody.addView(button("عرض فئات التحويل") {
            val phone = cleanSyrianPhone(phoneInput.text.toString())
            val selectedOp = currentOperator(opSpinner.selectedItemPosition, opEntries, phone)
            if (selectedOp == null || selectedOp.denominations.isEmpty()) {
                toast("اختر شركة الاتصالات أولاً")
            } else {
                val categoryLabels = selectedOp.denominations.map { it.formatUnits() + " وحدة" }.toTypedArray()
                AlertDialog.Builder(this)
                    .setTitle("فئات ${selectedOp.name}")
                    .setItems(categoryLabels) { _, which ->
                        val selectedValue = selectedOp.denominations[which].formatUnits()
                        bundleTargetInput.setText(selectedValue, false)
                        bundleTargetInput.setSelection(bundleTargetInput.text.length)
                        refreshPreview()
                        scheduleBundlePlansRefresh()
                    }
                    .setNegativeButton("إغلاق", null)
                    .show()
            }
        }, matchWrap())

        opSpinner.onItemSelectedListener = object : AdapterView.OnItemSelectedListener {
            override fun onNothingSelected(parent: AdapterView<*>?) {}
            override fun onItemSelected(parent: AdapterView<*>?, view: View?, position: Int, id: Long) {
                updateDenominations(position)
                scheduleBundlePlansRefresh()
            }
        }
        bundleTargetInput.setOnItemClickListener { parent, _, position, _ ->
            val selectedValue = parent.getItemAtPosition(position).toString()
            bundleTargetInput.setText(selectedValue, false)
            bundleTargetInput.setSelection(selectedValue.length)
            refreshPreview()
            scheduleBundlePlansRefresh()
        }
        bundleTargetInput.addTextChangedListener(object : TextWatcher {
            override fun beforeTextChanged(s: CharSequence?, start: Int, count: Int, after: Int) {}
            override fun onTextChanged(s: CharSequence?, start: Int, before: Int, count: Int) {
                val raw = s?.toString().orEmpty()
                transferCategoryValue = raw
                val normalized = normalizeDigits(raw).replace('٫', '.')
                if (normalized != raw) {
                    bundleTargetInput.setText(normalized)
                    bundleTargetInput.setSelection(normalized.length)
                    return
                }
                refreshPreview()
                scheduleBundlePlansRefresh()
            }
            override fun afterTextChanged(s: Editable?) {}
        })
        // Build the phone lookup once per screen instead of scanning the full customer list
        // on every digit typed into the recipient field.
        val customerByPhone = customers.associateBy { cleanSyrianPhone(it.phone) }
        var applyingPhoneSuggestion = false
        var updateCustomerMatch: (String) -> Unit = {}

        fun refreshPhoneSuggestions(rawPhone: String) {
            if (applyingPhoneSuggestion) return
            // Keep the user's numeral script in the suggestion prefix so Android's
            // built-in autocomplete filter also works while typing Arabic-Indic digits.
            val rawQuery = rawPhone.filter { it.isDigit() }
            val query = normalizeDigits(rawQuery)
            phoneSuggestionAdapter.clear()
            if (query.length < 3) {
                phoneInput.dismissDropDown()
                return
            }
            val localMatches = findCustomersByPhoneDigits(customers, query, limit = 20)
            val suggestions = linkedMapOf<String, String>()
            localMatches.forEach { suggestions[cleanSyrianPhone(it.phone)] = it.name }
            fun publishSuggestions() {
                if (applyingPhoneSuggestion || !phoneInput.hasFocus()) return
                phoneSuggestionAdapter.clear()
                suggestions.forEach { (number, name) -> phoneSuggestionAdapter.add("$number  •  $name") }
                phoneSuggestionAdapter.notifyDataSetChanged()
                if (suggestions.isNotEmpty()) phoneInput.post {
                    if (!applyingPhoneSuggestion && phoneInput.hasFocus()) phoneInput.showDropDown()
                } else phoneInput.dismissDropDown()
            }
            publishSuggestions()
            if (checkSelfPermissionCompat(Manifest.permission.READ_CONTACTS)) {
                val generation = ++contactSearchGeneration
                contactSearchExecutor.execute {
                    val matches = queryDeviceContacts(query, 20)
                    runOnUiThread {
                        if (generation != contactSearchGeneration || isFinishing) return@runOnUiThread
                        matches.forEach { (number, name) ->
                            contactNameByPhone[number] = name
                            if (!suggestions.containsKey(number)) suggestions[number] = name
                        }
                        publishSuggestions()
                        updateCustomerMatch(phoneInput.text.toString())
                    }
                }
            } else if (!contactPermissionRequested) {
                pendingTransferPhone = phoneInput.text.toString()
                contactPermissionRequested = true
                requestPermissions(arrayOf(Manifest.permission.READ_CONTACTS), REQ_READ_CONTACTS)
            }
        }

        updateCustomerMatch = { rawPhone ->
            val phone = cleanSyrianPhone(rawPhone)
            val customer = if (phone.isBlank()) null else customerByPhone[phone]
            val deviceContactName = if (phone.isBlank()) null else contactNameByPhone[phone]
            when {
                phone.isBlank() -> {
                    customerMatchText.text = "اكتب آخر 3 أرقام لعرض جهات الاتصال والأسماء المطابقة"
                    customerMatchText.setTextColor(C_MUTED)
                    addCustomerForPhone.visibility = View.GONE
                }
                customer != null -> {
                    customerMatchText.text = "الزبون: ${customer.name}"
                    customerMatchText.setTextColor(C_BLUE)
                    addCustomerForPhone.visibility = View.GONE
                }
                deviceContactName != null -> {
                    customerMatchText.text = "جهة الاتصال: $deviceContactName"
                    customerMatchText.setTextColor(C_BLUE)
                    addCustomerForPhone.visibility = View.GONE
                }
                isValidSyrianMobile(phone) -> {
                    customerMatchText.text = "هذا الرقم غير محفوظ في سجل الهاتف"
                    customerMatchText.setTextColor(C_MUTED)
                    addCustomerForPhone.visibility = View.VISIBLE
                }
                else -> {
                    customerMatchText.text = "أكمل إدخال رقم الهاتف السوري"
                    customerMatchText.setTextColor(C_MUTED)
                    addCustomerForPhone.visibility = View.GONE
                }
            }
        }

        phoneInput.setOnItemClickListener { parent, _, position, _ ->
            // Older Samsung autocomplete popups can deliver a stale row position
            // while the background contact lookup refreshes the adapter. Resolve
            // the selected label defensively and never let a stale click crash the app.
            runCatching {
                val selectedSuggestion = when {
                    position in 0 until phoneSuggestionAdapter.count ->
                        phoneSuggestionAdapter.getItem(position)?.toString().orEmpty()
                    position >= 0 && position < (parent?.count ?: 0) ->
                        parent?.getItemAtPosition(position)?.toString().orEmpty()
                    else -> ""
                }
                val separator = selectedSuggestion.indexOf("  • ")
                val selectedPhone = cleanSyrianPhone(
                    if (separator >= 0) selectedSuggestion.substring(0, separator).trim() else ""
                )
                if (!isValidSyrianMobile(selectedPhone)) {
                    phoneInput.dismissDropDown()
                    return@setOnItemClickListener
                }
                applyingPhoneSuggestion = true
                try {
                    phoneInput.dismissDropDown()
                    phoneInput.setText(selectedPhone, false)
                    phoneInput.setSelection(phoneInput.text?.length ?: 0)
                    transferPhoneValue = selectedPhone
                    updateCustomerMatch(selectedPhone)
                } finally {
                    applyingPhoneSuggestion = false
                }
                refreshPreview()
                scheduleBundlePlansRefresh()
            }.onFailure {
                applyingPhoneSuggestion = false
                phoneInput.dismissDropDown()
                toast("تعذر اختيار الاقتراح؛ حاول مرة أخرى")
            }
        }

        phoneInput.addTextChangedListener(object : TextWatcher {
            override fun beforeTextChanged(s: CharSequence?, start: Int, count: Int, after: Int) {}
            override fun onTextChanged(s: CharSequence?, start: Int, before: Int, count: Int) {
                val rawPhone = s?.toString().orEmpty()
                transferPhoneValue = rawPhone
                refreshPhoneSuggestions(rawPhone)
                val phone = cleanSyrianPhone(rawPhone)
                val found = detectOperator(phone, operators)
                if (found != null) {
                    val idx = opEntries.indexOfFirst { it.type == found }
                    if (idx >= 0 && opSpinner.selectedItemPosition != idx) opSpinner.setSelection(idx)
                }
                updateCustomerMatch(phone)
                refreshPreview()
                scheduleBundlePlansRefresh()
            }
            override fun afterTextChanged(s: Editable?) {}
        })
        updateCustomerMatch(phoneInput.text.toString())
        if (opEntries.isNotEmpty()) updateDenominations(opSpinner.selectedItemPosition.coerceAtLeast(0))
        scheduleBundlePlansRefresh()
    }

    private fun currentOperator(index: Int, entries: List<OperatorData>, phone: String): OperatorData? {
        val detected = detectOperator(phone, operators)
        return if (detected != null) operators[detected] else entries.getOrNull(index)
    }

    private fun buildCode(op: OperatorData?, phone: String, denom: Denomination?): String {
        if (op == null) return ""
        val credentials = settings.credentialsFor(op.type.key)
        val template = when (op.type.key) {
            OperatorType.SYRIATEL.key -> settings.syriatelTemplate.ifBlank { "*150*1*{C}*1*{AMOUNT}*{PHONE}*{PHONE}#" }.ifBlank { "*150*1*{C}*1*{AMOUNT}*{PHONE}*{PHONE}#" }.ifBlank { op.ussdTemplate.ifBlank { "*150*1*{C}*1*{AMOUNT}*{PHONE}*{PHONE}#" } }
            OperatorType.MTN.key -> settings.mtnTemplate.ifBlank { "*150*{PIN}*{PHONE}*{AMOUNT}#" }
            else -> op.ussdTemplate
        }
        if (op.type.key == OperatorType.MTN.key && credentials.pin.isBlank()) return ""
        // Syriatel's visible denomination and pricing stay in new SYP; only its legacy USSD amount is converted to old-lira units.
        val ussdDenom = ussdDenomination(op.type.key, denom)
        val requiredValues = mapOf(
            "{PHONE}" to phone,
            "{AMOUNT}" to (ussdDenom?.formatUnits() ?: ""),
            "{PIN}" to credentials.pin,
            "{BIN}" to credentials.binCode,
            "{DISTRIBUTOR}" to credentials.distributorCode,
            "{PASSWORD}" to credentials.distributorPassword,
            "{B}" to credentials.serviceB,
            "{C}" to credentials.serviceC,
            "{D}" to credentials.serviceD,
            "{E}" to credentials.serviceE
        )
        if (requiredValues.any { (placeholder, value) -> template.contains(placeholder) && value.isBlank() }) return ""
        return buildUssdCode(
            template, phone, ussdDenom, credentials.pin, credentials.binCode,
            credentials.distributorCode, credentials.distributorPassword,
            credentials.serviceB, credentials.serviceC, credentials.serviceD, credentials.serviceE
        )
    }

    private fun calculatePrice(op: OperatorData, denom: Denomination): Triple<Double, Double, Double>? =
        runCatching { computePrice(op, denom, settings) }.getOrNull()

    private fun beginTransfer(code: String, phone: String, op: OperatorData, denom: Denomination, price: Triple<Double, Double, Double>?, simId: String, note: String = "", onOpened: ((Long) -> Unit)? = null) {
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
                    finalPriceSyp = price?.third ?: 0.0, status = TransferStatus.PENDING, note = note
                )) + records
                storage.saveRecords(records)
                onOpened?.invoke(now)
                toast("تم فتح كود USSD؛ العملية بانتظار تأكيدك في السجل")
            }.onFailure { toast("تعذر فتح كود التحويل: ${it.message ?: "خطأ"}") }
            Unit
        }
        if (Build.VERSION.SDK_INT >= 23 && !direct) {
            pendingCall = action
            requestPermissions(arrayOf(Manifest.permission.CALL_PHONE), REQ_CALL_PHONE)
        } else action()
    }

    private fun showBundleOptionsDialog(
        phone: String,
        op: OperatorData,
        plans: List<TransferBundlePlan>,
        note: String
    ) {
        val labels = plans.map { plan ->
            val count = plan.denominations.size
            val match = if (plan.exactMatch) "مطابق" else "زيادة ${formatPlainNumber(plan.difference)}"
            "$count تحويلات • ${formatPlainNumber(plan.plannedUnits)} وحدة • $match"
        }.toTypedArray()
        AlertDialog.Builder(this)
            .setTitle("اختر طريقة تقسيم الرصيد")
            .setItems(labels) { _, which ->
                val bundleTag = "SHARAF_BUNDLE_${System.currentTimeMillis()}_${(1000..9999).random()}"
                showBundlePlanDialog(phone, op, plans[which], note, bundleTag)
            }
            .setNegativeButton("إلغاء", null)
            .show()
    }

    private fun bundleStepRecord(bundleTag: String, index: Int, total: Int): TransferRecord? {
        val marker = "BUNDLE_STEP_${index + 1}_OF_$total"
        return records.firstOrNull { it.note.contains(bundleTag) && it.note.contains(marker) }
    }

    private fun bundleStepNote(note: String, bundleTag: String, index: Int, total: Int): String =
        listOf(note, bundleTag, "BUNDLE_STEP_${index + 1}_OF_$total")
            .filter { it.isNotBlank() }.joinToString(" • ")

    private fun setBundleRecordStatus(recordId: Long, status: TransferStatus) {
        records = records.map { if (it.id == recordId) it.copy(status = status) else it }
        storage.saveRecords(records)
    }

    private fun showBundleReport(
        phone: String,
        op: OperatorData,
        plan: TransferBundlePlan,
        note: String,
        bundleTag: String
    ) {
        val latest = plan.denominations.indices.mapNotNull { bundleStepRecord(bundleTag, it, plan.denominations.size) }
        val succeeded = latest.filter { it.status == TransferStatus.SUCCEEDED }
        val failed = latest.filter { it.status == TransferStatus.FAILED }
        val pending = latest.filter { it.status == TransferStatus.PENDING }
        val notStarted = plan.denominations.size - latest.size
        val transferredUnits = succeeded.sumOf { it.units }
        val transferredPrice = succeeded.sumOf { it.finalPriceSyp }
        val report = buildString {
            append("تقرير التحويلات")
            append("\nالشركة: ${op.name} • الزبون: $phone")
            append("\nالمطلوب: ${formatPlainNumber(plan.requestedUnits)} وحدة")
            append("\nالمخطط: ${formatPlainNumber(plan.plannedUnits)} وحدة من ${plan.denominations.size} عمليات")
            append("\n\nناجحة: ${succeeded.size}")
            append("\nفاشلة: ${failed.size}")
            append("\nبانتظار التأكيد: ${pending.size}")
            append("\nلم تبدأ: $notStarted")
            append("\n\nالرصيد المحوّل بنجاح: ${formatPlainNumber(transferredUnits)} وحدة")
            append("\nقيمة التحويلات الناجحة: ${formatPlainNumber(transferredPrice)} ل.س")
            append("\nالمتبقي من الخطة: ${plan.denominations.size - succeeded.size} عملية")
        }
        AlertDialog.Builder(this)
            .setTitle(if (succeeded.size == plan.denominations.size) "اكتملت جميع التحويلات" else "ملخص حالة التحويلات")
            .setMessage(report)
            .setPositiveButton("تفاصيل الخطة") { _, _ ->
                showBundlePlanDialog(phone, op, plan, note, bundleTag)
            }
            .setNegativeButton("إغلاق", null)
            .show()
    }

    private fun showBundleStepResult(
        recordId: Long,
        denomination: Denomination,
        index: Int,
        total: Int,
        onSucceeded: () -> Unit,
        onStopped: () -> Unit
    ) {
        AlertDialog.Builder(this)
            .setTitle("نتيجة التحويلة ${index + 1} من $total")
            .setMessage("تم فتح كود USSD لفئة ${denomination.formatUnits()} وحدة. اقرأ رد الشبكة ثم اختر النتيجة. فتح الكود وحده لا يعني نجاح التحويل.")
            .setPositiveButton("نجحت — تابع") { _, _ ->
                setBundleRecordStatus(recordId, TransferStatus.SUCCEEDED)
                onSucceeded()
            }
            .setNegativeButton("فشلت — إيقاف") { _, _ ->
                setBundleRecordStatus(recordId, TransferStatus.FAILED)
                onStopped()
            }
            .setNeutralButton("لاحقاً") { _, _ -> onStopped() }
            .setCancelable(false)
            .show()
    }

    private fun showPendingBundleResult(
        record: TransferRecord,
        onSucceeded: () -> Unit,
        onStopped: () -> Unit
    ) {
        AlertDialog.Builder(this)
            .setTitle("التحويلة بانتظار التأكيد")
            .setMessage("هذه العملية مسجلة كقيد الانتظار. هل تأكدت من رد الشركة؟")
            .setPositiveButton("تأكيد النجاح والمتابعة") { _, _ ->
                setBundleRecordStatus(record.id, TransferStatus.SUCCEEDED)
                onSucceeded()
            }
            .setNegativeButton("تأكيد الفشل") { _, _ ->
                setBundleRecordStatus(record.id, TransferStatus.FAILED)
                onStopped()
            }
            .setNeutralButton("إبقاء قيد الانتظار") { _, _ -> onStopped() }
            .setCancelable(false)
            .show()
    }

    private fun showBundlePlanDialog(
        phone: String,
        op: OperatorData,
        plan: TransferBundlePlan,
        note: String,
        bundleTag: String
    ) {
        val panel = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(18), dp(8), dp(18), dp(8))
        }
        val prices = plan.denominations.map { calculatePrice(op, it)?.third }
        val totalPrice = if (prices.all { it != null }) prices.filterNotNull().sum() else null
        val summary = text(
            buildString {
                append(if (plan.exactMatch) "تطابق كامل مع المطلوب" else "أقرب مجموع أعلى من المطلوب")
                append("\nالمطلوب: ${formatPlainNumber(plan.requestedUnits)} وحدة")
                append("\nالمجموع المقترح: ${formatPlainNumber(plan.plannedUnits)} وحدة")
                if (!plan.exactMatch) append("\nالفرق: +${formatPlainNumber(plan.difference)} وحدة")
                append("\nعدد التحويلات: ${plan.denominations.size}")
                append("\nإجمالي السعر التقديري: ${totalPrice?.let { formatPlainNumber(it) + " ل.س" } ?: "غير محسوب"}")
            }, 13f, C_TEXT, true
        )
        panel.addView(summary, matchWrap())

        val latest = plan.denominations.indices.map { bundleStepRecord(bundleTag, it, plan.denominations.size) }
        val successful = latest.count { it?.status == TransferStatus.SUCCEEDED }
        val failed = latest.count { it?.status == TransferStatus.FAILED }
        val pending = latest.count { it?.status == TransferStatus.PENDING }
        val notStarted = latest.count { it == null }
        panel.addView(text(
            "المنجز: $successful • الفاشل: $failed • بانتظار التأكيد: $pending • لم يبدأ: $notStarted",
            12f, C_BLUE, true
        ), matchWrap())

        val scrollableDetails = ScrollView(this).apply {
            isFillViewport = false
            addView(panel)
        }
        val detailDialog = AlertDialog.Builder(this)
            .setTitle("خطة تقسيم الرصيد")
            .setView(scrollableDetails)
            .setNegativeButton("إغلاق", null)
            .setPositiveButton("تحويل الكل") { _, _ ->
                val firstUnfinished = plan.denominations.indices.firstOrNull {
                    bundleStepRecord(bundleTag, it, plan.denominations.size)?.status != TransferStatus.SUCCEEDED
                } ?: plan.denominations.size
                launchBundleStep(phone, op, plan, note, bundleTag, firstUnfinished)
            }
            .create()

        panel.addView(button("عرض تقرير التحويلات") {
            detailDialog.dismiss()
            showBundleReport(phone, op, plan, note, bundleTag)
        }, matchWrap())

        plan.denominations.forEachIndexed { index, denomination ->
            val existing = latest[index]
            val row = LinearLayout(this).apply {
                orientation = LinearLayout.VERTICAL
                setPadding(dp(10), dp(8), dp(10), dp(8))
                background = rounded(C_PANEL, 10)
            }
            row.addView(text("التحويلة ${index + 1}: ${denomination.formatUnits()} وحدة", 14f, C_TEXT, true), matchWrap())
            row.addView(text("الحالة: ${existing?.status?.title ?: "لم تبدأ"}", 12f, C_MUTED, false), matchWrap())
            when (existing?.status) {
                TransferStatus.SUCCEEDED -> Unit
                TransferStatus.PENDING -> row.addView(button("تأكيد نتيجة هذه التحويلة") {
                    detailDialog.dismiss()
                    showPendingBundleResult(
                        existing,
                        onSucceeded = { showBundlePlanDialog(phone, op, plan, note, bundleTag) },
                        onStopped = { showBundleReport(phone, op, plan, note, bundleTag) }
                    )
                }, matchWrap())
                else -> row.addView(button(if (existing == null) "تحويل هذه التحويلة" else "إعادة محاولة هذه التحويلة") {
                    detailDialog.dismiss()
                    launchSingleBundleStep(phone, op, plan, note, bundleTag, index) {
                        showBundlePlanDialog(phone, op, plan, note, bundleTag)
                    }
                }, matchWrap())
            }
            panel.addView(row, matchWrap())
        }

        detailDialog.show()
    }

    private fun launchSingleBundleStep(
        phone: String,
        op: OperatorData,
        plan: TransferBundlePlan,
        note: String,
        bundleTag: String,
        index: Int,
        onFinished: () -> Unit
    ) {
        val denomination = plan.denominations[index]
        val code = buildCode(op, phone, denomination)
        if (!isValidBundleCode(code)) {
            toast("تعذر إنشاء كود صالح لهذه التحويلة؛ راجع قالب USSD وإعدادات الشركة")
            return
        }
        if (op.type.key == OperatorType.MTN.key && settings.credentialsFor(OperatorType.MTN.key).pin.isBlank()) {
            toast("أدخل الرقم السري في إعدادات MTN أولاً")
            navigateToSettingsSection("mtn")
            return
        }
        val simId = if (op.type.key == OperatorType.SYRIATEL.key) settings.syriatelSimId else settings.mtnSimId
        beginTransfer(
            code, phone, op, denomination, calculatePrice(op, denomination), simId,
            note = bundleStepNote(note, bundleTag, index, plan.denominations.size),
            onOpened = { recordId ->
                showBundleStepResult(
                    recordId, denomination, index, plan.denominations.size,
                    onSucceeded = { onFinished() },
                    onStopped = { showBundleReport(phone, op, plan, note, bundleTag) }
                )
            }
        )
    }

    private fun isValidBundleCode(code: String): Boolean =
        code.isNotBlank() && code.length <= 120 && code.none { it.isWhitespace() } &&
            code.startsWith("*") && code.endsWith("#") &&
            !UNRESOLVED_TEMPLATE_REGEX.containsMatchIn(code)

    private fun launchBundleStep(
        phone: String,
        op: OperatorData,
        plan: TransferBundlePlan,
        note: String,
        bundleTag: String,
        index: Int
    ) {
        if (index >= plan.denominations.size) {
            showBundleReport(phone, op, plan, note, bundleTag)
            return
        }
        val existing = bundleStepRecord(bundleTag, index, plan.denominations.size)
        if (existing?.status == TransferStatus.SUCCEEDED) {
            launchBundleStep(phone, op, plan, note, bundleTag, index + 1)
            return
        }
        if (existing?.status == TransferStatus.PENDING) {
            showPendingBundleResult(
                existing,
                onSucceeded = { launchBundleStep(phone, op, plan, note, bundleTag, index + 1) },
                onStopped = { showBundleReport(phone, op, plan, note, bundleTag) }
            )
            return
        }

        val denomination = plan.denominations[index]
        val code = buildCode(op, phone, denomination)
        if (!isValidBundleCode(code)) {
            toast("تعذر إنشاء كود صالح للتحويلة ${index + 1}؛ أوقفت الخطة")
            showBundleReport(phone, op, plan, note, bundleTag)
            return
        }
        if (op.type.key == OperatorType.MTN.key && settings.credentialsFor(OperatorType.MTN.key).pin.isBlank()) {
            toast("أدخل الرقم السري في إعدادات MTN أولاً؛ أوقفت الخطة")
            navigateToSettingsSection("mtn")
            showBundleReport(phone, op, plan, note, bundleTag)
            return
        }
        val simId = if (op.type.key == OperatorType.SYRIATEL.key) settings.syriatelSimId else settings.mtnSimId
        beginTransfer(
            code, phone, op, denomination, calculatePrice(op, denomination), simId,
            note = bundleStepNote(note, bundleTag, index, plan.denominations.size),
            onOpened = { recordId ->
                showBundleStepResult(
                    recordId, denomination, index, plan.denominations.size,
                    onSucceeded = { launchBundleStep(phone, op, plan, note, bundleTag, index + 1) },
                    onStopped = { showBundleReport(phone, op, plan, note, bundleTag) }
                )
            }
        )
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
                historyDisplayLimit = 50
                renderHistory()
            }, current.get(Calendar.YEAR), current.get(Calendar.MONTH), current.get(Calendar.DAY_OF_MONTH)).show()
        }, LinearLayout.LayoutParams(0, dp(54), 1f).apply { rightMargin = dp(4) })
        dateRow.addView(button("إلى: ${dateLabel(historyToDate, "النهاية")}") {
            val current = parseHistoryDate(historyToDate)
            DatePickerDialog(this, { _, year, month, day ->
                historyToDate = String.format(Locale.US, "%04d-%02d-%02d", year, month + 1, day)
                historyDisplayLimit = 50
                renderHistory()
            }, current.get(Calendar.YEAR), current.get(Calendar.MONTH), current.get(Calendar.DAY_OF_MONTH)).show()
        }, LinearLayout.LayoutParams(0, dp(54), 1f).apply { leftMargin = dp(4) })
        pageBody.addView(dateRow)
        val quickRow = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL }
        quickRow.addView(button("عمليات اليوم") {
            val today = todayKey()
            historyFromDate = today
            historyToDate = today
            historyDisplayLimit = 50
            renderHistory()
        }, LinearLayout.LayoutParams(0, dp(54), 1f).apply { rightMargin = dp(4) })
        quickRow.addView(button("مسح التصفية") {
            historyFromDate = ""
            historyToDate = ""
            historySearchQuery = ""
            historyDisplayLimit = 50
            renderHistory()
        }, LinearLayout.LayoutParams(0, dp(54), 1f).apply { leftMargin = dp(4) })
        pageBody.addView(quickRow)
        pageBody.addView(button("تصدير النتائج المعروضة إلى Excel / CSV") {
            exportCsv(historyFilteredRecords)
        }, matchWrap())

        val results = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
        pageBody.addView(results, matchWrap())

        fun renderResults() {
            val query = historySearchQuery.trim().lowercase(Locale.ROOT)
            val customerNameByPhone = customers.associate { it.phone to it.name.lowercase(Locale.ROOT) }
            val filtered = records.filter { record ->
                val date = record.dateTimeText.take(10)
                val matchesSearch = query.isBlank() ||
                    record.phone.lowercase(Locale.ROOT).contains(query) ||
                    record.operator.displayName.lowercase(Locale.ROOT).contains(query) ||
                    record.operator.key.lowercase(Locale.ROOT).contains(query) ||
                    (customerNameByPhone[record.phone]?.contains(query) == true)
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
            val visibleRecords = filtered.take(historyDisplayLimit)
            visibleRecords.forEach { record ->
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
                        LinearLayout.LayoutParams(0, dp(54), 1f).apply { rightMargin = dp(4) })
                    row.addView(button("تأكيد الفشل") { updateRecord(record.id, TransferStatus.FAILED) },
                        LinearLayout.LayoutParams(0, dp(54), 1f).apply { leftMargin = dp(4) })
                } else {
                    row.addView(button("تغيير الحالة") {
                        val names = arrayOf("بانتظار التأكيد", "ناجحة", "فاشلة")
                        AlertDialog.Builder(this).setTitle("تعديل حالة العملية")
                            .setItems(names) { _, which -> updateRecord(record.id, TransferStatus.values()[which]) }.show()
                    }, LinearLayout.LayoutParams(0, dp(54), 1f))
                }
                row.addView(button("حذف") {
                    AlertDialog.Builder(this).setMessage("حذف هذه العملية؟").setNegativeButton("إلغاء", null)
                        .setPositiveButton("حذف") { _, _ ->
                            records = records.filterNot { it.id == record.id }
                            storage.saveRecords(records)
                            renderHistory()
                        }.show()
                }, LinearLayout.LayoutParams(0, dp(54), 1f).apply { leftMargin = dp(6) })
                item.addView(row)
                results.addView(item)
            }
            if (visibleRecords.size < filtered.size) {
                val remaining = filtered.size - visibleRecords.size
                results.addView(button("عرض 50 عملية إضافية (المتبقي $remaining)") {
                    historyDisplayLimit = (historyDisplayLimit + 50).coerceAtMost(filtered.size)
                    renderResults()
                }, matchWrap())
            }
        }

        search.addTextChangedListener(object : TextWatcher {
            override fun beforeTextChanged(s: CharSequence?, start: Int, count: Int, after: Int) {}
            override fun onTextChanged(s: CharSequence?, start: Int, before: Int, count: Int) {
                historySearchQuery = s?.toString().orEmpty()
                historyDisplayLimit = 50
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

    /**
     * Runs a read-only carrier balance USSD query.
     * Android 8+ returns the network response through TelephonyManager.
     * Android 4.x cannot expose that response to third-party apps, but ACTION_CALL
     * executes the USSD request and lets Android/Samsung show the native USSD dialog.
     * Do not use ACTION_DIAL here: it only pre-fills the dialer and never sends the query.
     */
    private fun startBalanceQuery(operatorKey: String, title: String, code: String, simId: String) {
        if (Build.VERSION.SDK_INT < 26) {
            if (!checkSelfPermissionCompat(Manifest.permission.CALL_PHONE)) {
                pendingCall = { startBalanceQuery(operatorKey, title, code, simId) }
                requestPermissions(arrayOf(Manifest.permission.CALL_PHONE), REQ_BALANCE_QUERY_CALL)
                return
            }
            runCatching { executeUssdCall(this, code, simId, directCallAllowed = true) }
                .onSuccess {
                    toast("تم إرسال طلب الاستعلام. ستظهر نتيجة الشركة في نافذة USSD الخاصة بالهاتف؛ Android 4.4 لا يتيح إرجاع الرد تلقائياً إلى شرف.")
                }
                .onFailure { toast(it.message ?: "تعذر تنفيذ كود الاستعلام") }
            return
        }
        val subscriptionId = subscriptionIdFromSimId(simId)
        if (subscriptionId < 0) {
            toast("حدد شريحة $title من إعدادات الشرائح أولاً")
            showPage("settings")
            return
        }
        if (!checkSelfPermissionCompat(Manifest.permission.CALL_PHONE)) {
            pendingCall = { startBalanceQuery(operatorKey, title, code, simId) }
            requestPermissions(arrayOf(Manifest.permission.CALL_PHONE), REQ_CALL_PHONE)
            return
        }
        toast("جارٍ إرسال طلب الاستعلام إلى $title…")
        balanceQueryExecutor.execute {
            val response = runCatching { UssdApi26.query(this, subscriptionId, code) }
            runOnUiThread {
                response.onSuccess { text ->
                    val checkedAt = System.currentTimeMillis()
                    val amount = parseBalanceAmount(text)
                    val saved = storage.saveBalanceSnapshot(
                        BalanceSnapshot(operatorKey, text, amount, checkedAt,
                            if (amount == null) "وصل رد الشركة، لكن لم يُعثر على قيمة رقمية واضحة" else "")
                    )
                    if (amount != null) {
                        storage.appendBalanceCheck(
                            BalanceCheckRecord(checkedAt, operatorKey, amount, checkedAt, "manual", text)
                        )
                    }
                    if (!saved) toast("وصل رد الشركة لكن تعذر حفظ القراءة")
                    val message = buildString {
                        append(text)
                        if (amount != null) append("\\n\\nالرصيد المستخرج: ${formatPlainNumber(amount)}")
                    }
                    AlertDialog.Builder(this)
                        .setTitle("نتيجة استعلام $title")
                        .setMessage(message)
                        .setPositiveButton("حسناً", null)
                        .show()
                    if (currentPage == "balances" || currentPage == "transfer") {
                        showPage(currentPage, remember = false)
                    }
                }.onFailure { error ->
                    AlertDialog.Builder(this)
                        .setTitle("تعذر استعلام $title")
                        .setMessage(error.message ?: "لم يصل رد من الشبكة. تحقق من الشريحة والتغطية ثم أعد المحاولة.")
                        .setPositiveButton("حسناً", null)
                        .show()
                }
            }
        }
    }


    private fun renderBackupRestore() {
        pageBody.addView(text("نسخة احتياطية وحماية بيانات شرف", 21f, C_TEXT, true), matchWrap())
        pageBody.addView(text(
            "احفظ ملفاً مشفراً خارج التطبيق حتى تستطيع استعادة بياناتك عند حذف شرف أو تغيير الهاتف. يشمل الملف إعدادات MTN وسيريتل والرموز السرية، جهات الاتصال المحفوظة، سجل التحويلات، الأرصدة، الفئات وتنبيهات الرصيد.",
            14f, C_MUTED, false
        ), matchWrap())
        pageBody.addView(button("حفظ نسخة احتياطية مشفّرة") {
            promptBackupPassword()
        }, matchWrap())
        pageBody.addView(button("استعادة المعلومات من نسخة محفوظة") {
            selectBackupFile()
        }, matchWrap())
        pageBody.addView(separator())
        pageBody.addView(text(
            "مهم: اختر كلمة مرور لا تنساها. لا يمكن فتح ملف النسخة بدونها. احفظ الملف في بطاقة ذاكرة أو على الكمبيوتر أو في مساحة سحابية، ولا تترك النسخة الوحيدة داخل الهاتف.",
            13f, C_BLUE, false
        ), matchWrap())
        pageBody.addView(text(
            "قبل حذف التطبيق، أنشئ نسخة احتياطية وتأكد من ظهور الملف في المكان الذي اخترته. بعد إعادة التثبيت افتح هذا القسم واختر الاستعادة.",
            13f, C_MUTED, false
        ), matchWrap())
    }

    private fun promptBackupPassword() {
        val password = SafeEditText(this).apply {
            hint = "كلمة مرور النسخة (8 أحرف على الأقل)"
            inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_VARIATION_PASSWORD
            setTextColor(C_TEXT)
            setHintTextColor(C_MUTED)
        }
        val confirm = SafeEditText(this).apply {
            hint = "أعد كتابة كلمة المرور"
            inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_VARIATION_PASSWORD
            setTextColor(C_TEXT)
            setHintTextColor(C_MUTED)
        }
        val content = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(20), dp(8), dp(20), dp(4))
            addView(password, matchWrap())
            addView(confirm, matchWrap())
        }
        AlertDialog.Builder(this)
            .setTitle("حماية النسخة الاحتياطية")
            .setMessage("ستُشفّر بيانات الدخول والرموز السرية بهذه الكلمة. احتفظ بها في مكان آمن.")
            .setView(content)
            .setNegativeButton("إلغاء", null)
            .setPositiveButton("إنشاء النسخة") { _, _ ->
                val first = password.text.toString()
                val second = confirm.text.toString()
                if (first.length < 8) {
                    toast("كلمة المرور يجب أن تتكون من 8 أحرف على الأقل")
                } else if (first != second) {
                    toast("كلمتا المرور غير متطابقتين")
                } else {
                    createEncryptedBackup(first)
                }
            }.show()
    }

    private fun createEncryptedBackup(password: String) {
        toast("جارٍ تجهيز النسخة الاحتياطية المشفرة…")
        Thread {
            val result = runCatching {
                BackupCrypto.encrypt(storage.exportBackupPayload(), password)
            }
            runOnUiThread {
                result.onSuccess { encrypted ->
                    pendingBackupFileContent = encrypted
                    saveBackupFile()
                }.onFailure { error ->
                    toast("تعذر إنشاء النسخة الاحتياطية: ${error.message ?: "خطأ"}")
                }
            }
        }.start()
    }

    private fun saveBackupFile() {
        val stamp = SimpleDateFormat("yyyyMMdd-HHmm", Locale.US).format(Date())
        val fileName = "Sharaf-Backup-$stamp.json"
        if (Build.VERSION.SDK_INT >= 19) {
            val intent = Intent(Intent.ACTION_CREATE_DOCUMENT).apply {
                addCategory(Intent.CATEGORY_OPENABLE)
                type = "application/json"
                putExtra(Intent.EXTRA_TITLE, fileName)
            }
            runCatching { startActivityForResult(intent, REQ_CREATE_BACKUP) }
                .onFailure { toast("تعذر فتح نافذة حفظ النسخة: ${it.message ?: "خطأ"}") }
        } else {
            runCatching {
                val downloads = Environment.getExternalStoragePublicDirectory(Environment.DIRECTORY_DOWNLOADS)
                check(downloads.exists() || downloads.mkdirs()) { "تعذر إنشاء مجلد التنزيلات" }
                val file = java.io.File(downloads, fileName)
                file.writeText(pendingBackupFileContent, Charsets.UTF_8)
                pendingBackupFileContent = ""
                toast("تم حفظ النسخة الاحتياطية في مجلد التنزيلات")
            }.onFailure { toast("تعذر حفظ النسخة: ${it.message ?: "خطأ"}") }
        }
    }

    private fun selectBackupFile() {
        val intent = if (Build.VERSION.SDK_INT >= 19) {
            Intent(Intent.ACTION_OPEN_DOCUMENT).apply {
                addCategory(Intent.CATEGORY_OPENABLE)
                type = "application/json"
            }
        } else {
            Intent(Intent.ACTION_GET_CONTENT).apply {
                type = "application/json"
            }
        }
        runCatching { startActivityForResult(intent, REQ_RESTORE_BACKUP) }
            .onFailure { toast("تعذر فتح مستعرض الملفات: ${it.message ?: "خطأ"}") }
    }

    private fun promptRestorePassword(uri: Uri) {
        val password = SafeEditText(this).apply {
            hint = "كلمة مرور النسخة الاحتياطية"
            inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_VARIATION_PASSWORD
            setTextColor(C_TEXT)
            setHintTextColor(C_MUTED)
        }
        val content = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(20), dp(8), dp(20), dp(4))
            addView(password, matchWrap())
        }
        AlertDialog.Builder(this)
            .setTitle("استعادة نسخة شرف")
            .setMessage("أدخل كلمة المرور التي استخدمتها عند إنشاء هذه النسخة.")
            .setView(content)
            .setNegativeButton("إلغاء", null)
            .setPositiveButton("استعادة") { _, _ ->
                val pass = password.text.toString()
                if (pass.length < 8) toast("أدخل كلمة المرور الصحيحة")
                else restoreEncryptedBackup(uri, pass)
            }.show()
    }

    private fun restoreEncryptedBackup(uri: Uri, password: String) {
        toast("جارٍ فك تشفير النسخة والتحقق منها…")
        Thread {
            val result = runCatching {
                val encrypted = contentResolver.openInputStream(uri)?.use {
                    it.bufferedReader(Charsets.UTF_8).use { reader -> reader.readText() }
                } ?: error("تعذر قراءة ملف النسخة")
                val payload = BackupCrypto.decrypt(encrypted, password)
                check(storage.restoreBackupPayload(payload)) {
                    "تعذر حفظ بعض البيانات؛ لم تكتمل الاستعادة"
                }
                true
            }
            runOnUiThread {
                result.onSuccess {
                    settings = storage.loadSettings()
                    catalogJson = storage.loadCatalogJson()
                    operators = validateCatalog(catalogJson)
                    records = storage.loadRecords()
                    customers = storage.loadCustomers()
                    scheduleBalanceRefresh()
                    showPage("transfer", remember = false)
                    toast("تمت استعادة إعداداتك وجهات الاتصال والسجل والأرصدة بنجاح")
                }.onFailure { error ->
                    toast("تعذرت الاستعادة: ${error.message ?: "تحقق من كلمة المرور وسلامة الملف"}")
                }
            }
        }.start()
    }

    private fun renderBalances() {
        BalanceNotificationHelper.prepare(this)
        pageBody.addView(text("أرصدة الشرائح والمحاسبة", 20f, C_TEXT, true))
        pageBody.addView(text(
            "يمكن فحص الرصيد تلقائياً أو يدوياً. يحفظ شرف كل قراءة مؤكدة، ويحسب التحويلات والأرباح من سجل العمليات الناجحة فقط.",
            14f, C_MUTED, false
        ))

        fun addCarrierCard(key: String, title: String) {
            val snapshot = storage.loadBalanceSnapshot(key)
            val carrierRecords = records.filter { it.operator.key == key && it.status == TransferStatus.SUCCEEDED }
            val transferred = carrierRecords.sumOf { it.units }
            val profit = carrierRecords.sumOf { it.profitSyp }
            val pending = records.count { it.operator.key == key && it.status == TransferStatus.PENDING }
            val currentCredentials = settings.credentialsFor(key)
            val savedSimId = if (key == OperatorType.MTN.key) settings.mtnSimId else settings.syriatelSimId
            val minimum = if (key == OperatorType.MTN.key) settings.mtnMinimumBalance else settings.syriatelMinimumBalance
            val card = cardColumn()

            card.addView(text(title, 19f, C_TEXT, true))
            card.addView(text(
                snapshot.amount?.let { "الرصيد المتبقي حسب آخر رد من الشبكة: ${formatPlainNumber(it)}" }
                    ?: "الرصيد المتبقي: لم تُسجل قراءة رقمية بعد",
                16f, C_BLUE, true
            ))
            if (snapshot.updatedAt > 0L) {
                val stamp = SimpleDateFormat("yyyy-MM-dd HH:mm", Locale.US).format(Date(snapshot.updatedAt))
                card.addView(text(
                    if (snapshot.amount != null) "آخر قراءة رقمية مؤكدة: $stamp" else "آخر رد من الشركة (لم يُستخرج منه رقم): $stamp",
                    12f, C_MUTED, false
                ))
            }
            card.addView(text("إجمالي ما حُوّل بنجاح عبر شرف: ${formatPlainNumber(transferred)} وحدة", 14f, C_TEXT, true))
            card.addView(text("الربح المحقق من هذه الشركة: ${formatPlainNumber(profit)} ل.س", 14f, C_BLUE, true))
            card.addView(text("عمليات بانتظار التأكيد: $pending", 12f, C_MUTED, false))

            card.addView(separator())
            card.addView(label("كود الاستعلام عن رصيد هذه الشريحة"))
            val balanceCodeInput = edit(
                "أدخل كود USSD الذي تزودك به الشركة",
                false,
                InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_FLAG_NO_SUGGESTIONS
            ).apply {
                setText(currentCredentials.balanceQueryCode)
                setTextDirectionCompat(this, false)
                gravity = Gravity.CENTER_VERTICAL or Gravity.LEFT
            }
            card.addView(balanceCodeInput, matchWrap())
            card.addView(button("حفظ كود استعلام الشريحة") {
                val code = balanceCodeInput.text.toString().trim()
                if (code.isBlank() || code.length > 120 || code.any { it.isWhitespace() }) {
                    toast("أدخل كود USSD صحيحاً")
                } else {
                    val updatedCredentials = currentCredentials.copy(balanceQueryCode = code)
                    val updatedMap = settings.operatorCredentials.toMutableMap().apply {
                        put(key, updatedCredentials)
                    }
                    val updatedSettings = settings.copy(operatorCredentials = updatedMap)
                    if (storage.saveSettings(updatedSettings)) {
                        settings = storage.loadSettings()
                        if (settings.credentialsFor(key).balanceQueryCode == code) {
                            toast("تم حفظ كود الاستعلام مشفّراً لشريحة $title")
                            showPage("balances")
                        } else toast("لم يتم التحقق من حفظ كود الاستعلام")
                    } else toast("تعذر حفظ كود الاستعلام. تحقق من إعداد التخزين الآمن.")
                }
            }, matchWrap())

            card.addView(button("استعلام الرصيد وعرض الرد") {
                val code = balanceCodeInput.text.toString().trim()
                if (code.isBlank()) {
                    toast("أدخل كود الاستعلام واحفظه أولاً")
                } else {
                    startBalanceQuery(key, title, code, savedSimId)
                }
            }, matchWrap())

            val manualAmountInput = edit(
                "اكتب الرصيد الذي ظهر من الشركة",
                false,
                InputType.TYPE_CLASS_NUMBER or InputType.TYPE_NUMBER_FLAG_DECIMAL
            )
            manualAmountInput.textSize = 21f
            card.addView(label("إدخال الرصيد يدوياً بعد ظهور رد الشركة"))
            card.addView(manualAmountInput, matchWrap())
            card.addView(button("حفظ قراءة الرصيد اليدوية") {
                val raw = normalizeDigits(manualAmountInput.text.toString())
                    .replace('٫', '.').replace(',', '.')
                val amount = raw.toDoubleOrNull()
                if (amount == null || !amount.isFinite() || amount < 0.0) {
                    toast("أدخل قيمة رصيد صحيحة كما ظهرت من الشركة")
                } else {
                    val checkedAt = System.currentTimeMillis()
                    val response = "إدخال يدوي من البائع"
                    val snapshotSaved = storage.saveBalanceSnapshot(
                        BalanceSnapshot(key, response, amount, checkedAt, "")
                    )
                    val historySaved = storage.appendBalanceCheck(
                        BalanceCheckRecord(checkedAt, key, amount, checkedAt, "manual", response)
                    )
                    if (!snapshotSaved || !historySaved) {
                        toast("تعذر حفظ قراءة الرصيد اليدوية")
                    } else {
                        if (storage.shouldNotifyBalanceThreshold(key, amount, minimum) && minimum != null) {
                            storage.appendBalanceAlert(
                                BalanceAlert(checkedAt, key, amount, minimum, checkedAt)
                            )
                            runCatching { BalanceNotificationHelper.show(this, key, amount, minimum) }
                        }
                        toast("تم حفظ الرصيد اليدوي في سجل الفحوصات")
                        showPage("balances")
                    }
                }
            }, matchWrap())

            card.addView(separator())
            card.addView(label("تنبيه الحد الأدنى للرصيد"))
            card.addView(text(
                "أدخل الحد بنفس الوحدة التي يعرض بها رد USSD رصيد هذه الشريحة.",
                12f, C_MUTED, false
            ))
            val thresholdInput = edit(
                "حدد الحد الأدنى للرصيد (اتركه فارغاً لإيقاف التنبيه)",
                false,
                InputType.TYPE_CLASS_NUMBER or InputType.TYPE_NUMBER_FLAG_DECIMAL
            ).apply {
                minimum?.let { setText(formatPlainNumber(it)) }
                textSize = 20f
            }
            card.addView(thresholdInput, matchWrap())
            card.addView(button("حفظ الحد الأدنى لشريحة $title") {
                val raw = normalizeDigits(thresholdInput.text.toString().trim())
                    .replace('٫', '.').replace(',', '.')
                val value = if (raw.isBlank()) null else raw.toDoubleOrNull()
                if (raw.isNotBlank() && (value == null || !value.isFinite() || value < 0.0)) {
                    toast("أدخل حداً أدنى صحيحاً أو اترك الحقل فارغاً")
                } else {
                    val updated = if (key == OperatorType.MTN.key) {
                        settings.copy(mtnMinimumBalance = value)
                    } else {
                        settings.copy(syriatelMinimumBalance = value)
                    }
                    if (storage.saveSettings(updated)) {
                        settings = storage.loadSettings()
                        toast(if (value == null) "تم إيقاف تنبيه الحد الأدنى لشريحة $title"
                            else "تم حفظ حد التنبيه لشريحة $title")
                        showPage("balances")
                    } else toast("تعذر حفظ حد الرصيد الأدنى")
                }
            }, matchWrap())

            if (snapshot.responseText.isNotBlank()) {
                card.addView(text("رد الشركة: ${snapshot.responseText}", 12f, C_MUTED, false))
            }
            if (snapshot.error.isNotBlank()) {
                card.addView(text("حالة الاستعلام: ${snapshot.error}", 12f, Color.rgb(235, 165, 90), false))
            }
            pageBody.addView(card)
        }

        addCarrierCard(OperatorType.MTN.key, "رصيد شريحة MTN")
        addCarrierCard(OperatorType.SYRIATEL.key, "رصيد شريحة سيريتل")

        pageBody.addView(separator())
        pageBody.addView(text("الفحص التلقائي", 18f, C_TEXT, true))
        pageBody.addView(text(
            "عند تفعيل الفحص الدوري، يستعلم شرف عن الشريحتين اللتين حددتهما لكل شركة ويحفظ كل قراءة رقمية مؤكدة.",
            13f, C_MUTED, false
        ))
        val intervalValues = listOf(15, 30, 60, 120, 180, 360, 720, 1440)
        val intervalLabels = listOf(
            "كل 15 دقيقة (أدنى مدة للنظام)", "كل 30 دقيقة", "كل ساعة", "كل ساعتين",
            "كل 3 ساعات", "كل 6 ساعات", "كل 12 ساعة", "كل 24 ساعة"
        )
        val intervalSpinner = spinner(intervalLabels)
        val selected = intervalValues.indexOf(settings.balanceRefreshMinutes).let { if (it < 0) 2 else it }
        intervalSpinner.setSelection(selected)
        pageBody.addView(label("الفترة بين الفحوصات التلقائية"))
        pageBody.addView(intervalSpinner, matchWrap())
        pageBody.addView(button("حفظ فترة الفحص") {
            val minutes = intervalValues.getOrElse(intervalSpinner.selectedItemPosition) { 180 }
            val updated = settings.copy(balanceRefreshMinutes = minutes)
            if (storage.saveSettings(updated)) {
                settings = storage.loadSettings()
                scheduleBalanceRefresh()
                toast("تم حفظ فترة الفحص")
            } else toast("تعذر حفظ فترة الفحص")
        }, matchWrap())

        pageBody.addView(button(if (settings.balanceAutoRefreshEnabled) "إيقاف الفحص التلقائي" else "تفعيل الفحص التلقائي") {
            if (!settings.balanceAutoRefreshEnabled && Build.VERSION.SDK_INT < 26) {
                toast("الفحص التلقائي لرد USSD غير مدعوم على هذا الإصدار. استخدم الفحص اليدوي من بطاقة كل شريحة.")
            } else if (!settings.balanceAutoRefreshEnabled && Build.VERSION.SDK_INT >= 23 &&
                checkSelfPermission(Manifest.permission.CALL_PHONE) != PackageManager.PERMISSION_GRANTED) {
                pendingBalanceAutoEnable = true
                requestPermissions(arrayOf(Manifest.permission.CALL_PHONE), REQ_BALANCE_PERMISSION)
            } else {
                updateBalanceAutoRefresh(!settings.balanceAutoRefreshEnabled)
            }
        }, matchWrap())

        pageBody.addView(button("فحص الشريحتين الآن") {
            if (Build.VERSION.SDK_INT < 26) {
                toast("هذا الهاتف يتطلب الفحص اليدوي: افتح كود الاستعلام لكل شريحة، ثم أدخل الرصيد الظاهر واحفظه في السجل.")
            } else if (checkSelfPermissionCompat(Manifest.permission.CALL_PHONE).not()) {
                pendingBalanceRefresh = true
                requestPermissions(arrayOf(Manifest.permission.CALL_PHONE), REQ_BALANCE_PERMISSION)
            } else enqueueBalanceRefresh()
        }, matchWrap())

        pageBody.addView(text(
            if (Build.VERSION.SDK_INT >= 26)
                "يتطلب الفحص التلقائي Android 8.0 أو أحدث، وإذن الاتصال، وكود USSD معتمداً وشريحة محددة لكل شركة. يحدد Android وقت التنفيذ ضمن نافذة تقريبية، وقد يؤخره وضع توفير الطاقة."
            else
                "على هذا الهاتف القديم يتوفر الفحص اليدوي: افتح كود الشركة من بطاقة الشريحة، واختر SIM المناسبة، ثم أدخل الرصيد الذي ظهر واحفظه. الفحص التلقائي لرد USSD غير مدعوم هنا.",
            12f, C_MUTED, false
        ))

        if (Build.VERSION.SDK_INT >= 26) {
            pageBody.addView(button("إعدادات إشعارات شرف") {
                runCatching {
                    val intent = Intent("android.settings.APP_NOTIFICATION_SETTINGS").apply {
                        putExtra("android.provider.extra.APP_PACKAGE", packageName)
                        putExtra("app_package", packageName)
                        putExtra("app_uid", applicationInfo.uid)
                    }
                    startActivity(intent)
                }.onFailure { toast("افتح إعدادات التطبيقات ثم إشعارات شرف لتفعيل التنبيهات") }
            }, matchWrap())
        }

        pageBody.addView(separator())
        pageBody.addView(text("سجل قراءات الرصيد", 18f, C_TEXT, true))
        val checks = storage.loadBalanceChecks()
        if (checks.isEmpty()) {
            pageBody.addView(text("لا توجد قراءات محفوظة بعد.", 13f, C_MUTED, false))
        } else {
            checks.take(30).forEach { check ->
                val carrier = if (check.operatorKey == OperatorType.MTN.key) "MTN" else "سيريتل"
                val stamp = SimpleDateFormat("yyyy-MM-dd HH:mm", Locale.US).format(Date(check.checkedAt))
                val method = if (check.method == "automatic") "تلقائي" else "يدوي"
                pageBody.addView(text(
                    "$carrier • ${formatPlainNumber(check.amount)} • $stamp • $method",
                    14f, C_TEXT, false
                ), matchWrap())
            }
        }

        pageBody.addView(separator())
        pageBody.addView(text("سجل تنبيهات الحد الأدنى", 18f, C_TEXT, true))
        val alerts = storage.loadBalanceAlerts()
        if (alerts.isEmpty()) {
            pageBody.addView(text("لم يصل أي تنبيه انخفاض رصيد بعد.", 13f, C_MUTED, false))
        } else {
            alerts.take(30).forEach { alert ->
                val carrier = if (alert.operatorKey == OperatorType.MTN.key) "MTN" else "سيريتل"
                val stamp = SimpleDateFormat("yyyy-MM-dd HH:mm", Locale.US).format(Date(alert.timestamp))
                pageBody.addView(text(
                    "$carrier • الرصيد ${formatPlainNumber(alert.amount)} • الحد ${formatPlainNumber(alert.minimumBalance)} • $stamp",
                    14f, Color.rgb(235, 165, 90), false
                ), matchWrap())
            }
        }

        pageBody.addView(text(
            "سجل الأرباح مستقل في سجل التحويلات: لا يُحتسب الربح إلا من عملية أكد البائع نجاحها. الأرصدة الخارجية التي حوّلتها خارج شرف لا تدخل في الحساب تلقائياً.",
            12f, C_MUTED, false
        ))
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
        val request = OneTimeWorkRequestBuilder<UssdBalanceWorker>()
            .setInputData(androidx.work.Data.Builder().putString("method", "manual").build())
            .build()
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
            LinearLayout.LayoutParams(0, dp(54), 1f).apply { rightMargin = dp(4) })
        actions.addView(button("من جهات الاتصال") {
            runCatching {
                val intent = Intent(Intent.ACTION_PICK, ContactsContract.CommonDataKinds.Phone.CONTENT_URI)
                startActivityForResult(intent, REQ_PICK_CONTACT)
            }.onFailure { toast("تعذر فتح جهات الاتصال: ${it.message ?: "خطأ"}") }
        }, LinearLayout.LayoutParams(0, dp(54), 1f).apply { leftMargin = dp(4) })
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
            val visibleCustomers = filtered.take(customerDisplayLimit)
            if (filtered.isEmpty()) {
                list.addView(text(if (customers.isEmpty()) "لا يوجد زبائن بعد. أضف زبوناً يدوياً أو من جهات الاتصال." else "لا توجد أسماء تطابق البحث.", 14f, C_MUTED, false))
            }
            visibleCustomers.forEach { customer ->
                val card = cardColumn()
                card.addView(text(customer.name, 17f, C_TEXT, true))
                card.addView(text(customer.phone, 13f, C_MUTED, false))
                val compactActions = isCompactWidth()
                val row = LinearLayout(this).apply {
                    orientation = if (compactActions) LinearLayout.VERTICAL else LinearLayout.HORIZONTAL
                }
                fun customerActionParams(index: Int) = if (compactActions) {
                    LinearLayout.LayoutParams(-1, dp(54)).apply {
                        if (index < 2) bottomMargin = dp(4)
                    }
                } else LinearLayout.LayoutParams(0, dp(54), 1f).apply {
                    leftMargin = if (index == 0) 0 else dp(3)
                    rightMargin = if (index == 2) 0 else dp(3)
                }
                row.addView(button("اختيار للتحويل") {
                    pendingTransferPhone = customer.phone
                    showPage("transfer")
                }, customerActionParams(0))
                row.addView(button("تعديل") { showCustomerDialog(customer) },
                    customerActionParams(1))
                row.addView(button("حذف") {
                    AlertDialog.Builder(this).setMessage("حذف الزبون ${customer.name} من الدليل؟")
                        .setNegativeButton("إلغاء", null)
                        .setPositiveButton("حذف") { _, _ ->
                            customers = customers.filterNot { it.phone == customer.phone }
                            storage.saveCustomers(customers)
                            renderCustomers()
                        }.show()
                }, customerActionParams(2))
                card.addView(row)
                list.addView(card)
            }
            if (visibleCustomers.size < filtered.size) {
                val remaining = filtered.size - visibleCustomers.size
                list.addView(button("عرض 50 زبوناً إضافياً (المتبقي $remaining)") {
                    customerDisplayLimit = (customerDisplayLimit + 50).coerceAtMost(filtered.size)
                    renderList(queryRaw)
                }, matchWrap())
            }
        }

        search.addTextChangedListener(object : TextWatcher {
            override fun beforeTextChanged(s: CharSequence?, start: Int, count: Int, after: Int) {}
            override fun onTextChanged(s: CharSequence?, start: Int, before: Int, count: Int) {
                customerDisplayLimit = 50
                renderList(s?.toString().orEmpty())
            }
            override fun afterTextChanged(s: Editable?) {}
        })
        renderList("")
    }

    private fun showCustomerDialog(existing: Customer? = null, phonePrefill: String = "") {
        val content = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(20), dp(8), dp(20), dp(4))
        }
        val name = edit("اسم الزبون", false, InputType.TYPE_CLASS_TEXT).apply {
            setText(existing?.name.orEmpty())
        }
        val fixedPhone = cleanSyrianPhone(phonePrefill)
        val phone = if (existing != null || fixedPhone.isBlank()) {
            edit("رقم الهاتف السوري", false, InputType.TYPE_CLASS_PHONE).apply {
                setText(existing?.phone.orEmpty())
                setTextDirectionCompat(this, false)
                keyListener = android.text.method.DigitsKeyListener.getInstance("0123456789٠١٢٣٤٥٦٧٨٩۰۱۲۳۴۵۶۷۸۹+")
            }
        } else null

        content.addView(label("اسم الزبون"))
        content.addView(name, matchWrap())
        content.addView(label("رقم الهاتف السوري"))
        if (phone != null) {
            content.addView(phone, matchWrap())
        } else {
            content.addView(text(fixedPhone, 17f, C_BLUE, true), matchWrap())
            content.addView(text("تم أخذ الرقم من صفحة التحويل، ولا حاجة لإدخاله مرة أخرى.", 11f, C_MUTED, false))
        }
        AlertDialog.Builder(this)
            .setTitle(if (existing == null) "إضافة زبون" else "تعديل بيانات الزبون")
            .setView(content)
            .setNegativeButton("إلغاء", null)
            .setPositiveButton("حفظ") { _, _ ->
                var savedPhone = ""
                runCatching {
                    savedPhone = phone?.text?.toString().orEmpty().ifBlank { fixedPhone }
                    val existingBase = if (existing == null) customers else customers.filterNot {
                        cleanSyrianPhone(it.phone) == cleanSyrianPhone(existing.phone)
                    }
                    customers = addOrUpdateCustomer(existingBase, name.text.toString(), savedPhone)
                    check(storage.saveCustomers(customers)) { "تعذر حفظ دليل الزبائن" }
                }.onSuccess {
                    toast("تم حفظ بيانات الزبون")
                    if (currentPage == "transfer") {
                        pendingTransferPhone = savedPhone
                        showPage("transfer")
                    } else {
                        showPage("customers")
                    }
                }.onFailure { toast(it.message ?: "تعذر حفظ الزبون") }
            }
            .show()
    }

    private fun queryDeviceContacts(query: String, limit: Int): List<Pair<String, String>> {
        val suffix = normalizeDigits(query).filter { it.isDigit() }
        if (suffix.length < 3 || limit <= 0) return emptyList()

        // Read the device phone-book once per activity session, off the main thread.
        // Matching is local: only the last three (or more) digits are compared.
        val allContacts = cachedDevicePhoneContacts ?: run {
            val results = linkedMapOf<String, String>()
            val projection = arrayOf(
                ContactsContract.CommonDataKinds.Phone.DISPLAY_NAME,
                ContactsContract.CommonDataKinds.Phone.NUMBER
            )
            contentResolver.query(
                ContactsContract.CommonDataKinds.Phone.CONTENT_URI,
                projection,
                null,
                null,
                ContactsContract.CommonDataKinds.Phone.DISPLAY_NAME + " ASC"
            )?.use { cursor ->
                val nameIndex = cursor.getColumnIndex(ContactsContract.CommonDataKinds.Phone.DISPLAY_NAME)
                val numberIndex = cursor.getColumnIndex(ContactsContract.CommonDataKinds.Phone.NUMBER)
                while (cursor.moveToNext()) {
                    val name = if (nameIndex >= 0) cursor.getString(nameIndex).orEmpty().trim() else ""
                    val number = if (numberIndex >= 0) cleanSyrianPhone(cursor.getString(numberIndex).orEmpty()) else ""
                    if (name.isNotBlank() && isValidSyrianMobile(number) && !results.containsKey(number)) {
                        results[number] = name
                    }
                }
            }
            results.map { it.key to it.value }.also { cachedDevicePhoneContacts = it }
        }

        return allContacts.filter { (number, _) ->
            normalizeDigits(number).filter { it.isDigit() }.endsWith(suffix)
        }.take(limit)
    }

    private fun showRecentTransferPhones(target: EditText) {
        val recentPhones = records.sortedByDescending { it.timestamp }
            .map { cleanSyrianPhone(it.phone) }
            .filter { isValidSyrianMobile(it) }
            .distinct()
            .take(10)

        if (recentPhones.isEmpty()) {
            toast("لا توجد أرقام سابقة في سجل التحويلات")
            return
        }

        val customerNames = customers.associate { cleanSyrianPhone(it.phone) to it.name }
        val labels = recentPhones.map { phone ->
            val name = customerNames[phone] ?: contactNameByPhone[phone]
            if (name.isNullOrBlank()) phone else "$name  •  $phone"
        }
        AlertDialog.Builder(this)
            .setTitle("آخر الأرقام المستخدمة")
            .setItems(labels.toTypedArray()) { _, which ->
                val selectedPhone = recentPhones.getOrNull(which) ?: return@setItems
                target.setText(selectedPhone)
                target.setSelection(target.text.length)
            }
            .setNegativeButton("إغلاق", null)
            .show()
    }

    private fun fillTransferFromPickedContact(data: Intent?) {
        val uri = data?.data ?: return
        runCatching {
            val projection = arrayOf(ContactsContract.CommonDataKinds.Phone.DISPLAY_NAME, ContactsContract.CommonDataKinds.Phone.NUMBER)
            contentResolver.query(uri, projection, null, null, null)?.use { cursor ->
                check(cursor.moveToFirst()) { "لم يتم العثور على رقم الهاتف" }
                val name = cursor.getString(0).orEmpty()
                val phone = cleanSyrianPhone(cursor.getString(1).orEmpty())
                check(isValidSyrianMobile(phone)) { "رقم الهاتف المحدد ليس رقماً سورياً صالحاً" }
                pendingTransferPhone = phone
                contactNameByPhone[phone] = name
            } ?: error("تعذر قراءة جهة الاتصال")
        }.onSuccess { showPage("transfer", remember = false); toast("تم اختيار جهة الاتصال") }
            .onFailure { toast(it.message ?: "تعذر اختيار جهة الاتصال") }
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
        val compactTabs = isCompactWidth()
        val tabs = LinearLayout(this).apply {
            orientation = if (compactTabs) LinearLayout.VERTICAL else LinearLayout.HORIZONTAL
        }
        listOf(
            "general" to "عام",
            "mtn" to "MTN",
            "syriatel" to "سيريتل",
            "others" to "شركات أخرى"
        ).forEach { (key, title) ->
            val tab = navButton(title) {
                navigateToSettingsSection(key)
            }
            val tabParams = if (compactTabs) {
                LinearLayout.LayoutParams(-1, dp(54)).apply { bottomMargin = dp(4) }
            } else LinearLayout.LayoutParams(0, dp(54), 1f).apply {
                leftMargin = dp(2); rightMargin = dp(2)
            }
            tabs.addView(tab, tabParams)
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
        val exchangeRateToggle = CheckBox(this).apply {
            text = "تفعيل تحويل تكلفة MTN من الدولار إلى الليرة بسعر الصرف"
            isChecked = settings.useExchangeRate
            textSize = 16f
            setTextColor(C_TEXT)
            if (Build.VERSION.SDK_INT >= 21) {
                buttonTintList = android.content.res.ColorStateList.valueOf(C_BLUE)
            }
        }
        pageBody.addView(exchangeRateToggle, matchWrap())
        val rate = settingField("سعر صرف الدولار بالليرة السورية", settings.usdRate.toString(), false,
            InputType.TYPE_CLASS_NUMBER or InputType.TYPE_NUMBER_FLAG_DECIMAL).apply {
            isEnabled = exchangeRateToggle.isChecked
            alpha = if (isEnabled) 1f else 0.55f
        }
        exchangeRateToggle.setOnCheckedChangeListener { _, enabled ->
            rate.isEnabled = enabled
            rate.alpha = if (enabled) 1f else 0.55f
        }
        pageBody.addView(text(
            "عند إيقاف الخيار يُحسب سعر MTN على قيمة الفئة نفسها مع نسبة الربح فقط. عند تفعيله تُحوّل تكلفة الفئة بالدولار إلى الليرة قبل إضافة الربح.",
            12f, C_MUTED, false
        ))
        val mtnProfit = settingField("نسبة ربح البائع لـ MTN (%)", settings.mtnProfitPercent.toString(), false,
            InputType.TYPE_CLASS_NUMBER or InputType.TYPE_NUMBER_FLAG_DECIMAL)
        val syriatelProfit = settingField("نسبة ربح البائع لسيريتل (%)", settings.syriatelProfitPercent.toString(), false,
            InputType.TYPE_CLASS_NUMBER or InputType.TYPE_NUMBER_FLAG_DECIMAL)
        val roundingSpinner = spinner(listOf("بدون تقريب", "1 ل.س", "5 ل.س", "10 ل.س"))
        roundingSpinner.setSelection(when (settings.roundingStep) { 0 -> 0; 5 -> 2; 10 -> 3; else -> 1 })
        pageBody.addView(label("تقريب السعر النهائي")); pageBody.addView(roundingSpinner, matchWrap())
        pageBody.addView(text("حدد نسبة كل شركة على حدة. يعرض شرف سعر الزبون فور اختيار فئة الرصيد، شاملاً نسبة الربح والتقريب.", 12f, C_MUTED, false))
        val lastCatalogUpdate = storage.loadCatalogLastUpdate()
        val lastCatalogLabel = if (lastCatalogUpdate <= 0L) "لم ينجح التحديث بعد" else
            SimpleDateFormat("yyyy-MM-dd HH:mm", Locale.US).format(Date(lastCatalogUpdate))
        pageBody.addView(text("آخر تحديث ناجح للفئات عبر الإنترنت: $lastCatalogLabel", 11f, C_MUTED, false))
        pageBody.addView(text("تحديث تلقائي كل 24 ساعة عند توفر الإنترنت، مع الاحتفاظ بالقائمة السابقة عند فشل الاتصال.", 11f, C_MUTED, false))
        pageBody.addView(button("تحديث الفئات من الإنترنت الآن") { syncCatalogFromInternet(force = true, notifyUser = true) })
        pageBody.addView(button("حفظ الإعدادات العامة") {
            val useExchangeRate = exchangeRateToggle.isChecked
            val rateValue = if (useExchangeRate)
                rate.text.toString().replace(',', '.').toDoubleOrNull() ?: Double.NaN
            else settings.usdRate
            val mtnProfitValue = mtnProfit.text.toString().replace(',', '.').toDoubleOrNull()
            val syriatelProfitValue = syriatelProfit.text.toString().replace(',', '.').toDoubleOrNull()
            val validMargins = listOf(mtnProfitValue, syriatelProfitValue).all {
                it != null && it.isFinite() && it in 0.0..1000.0
            }
            if ((useExchangeRate && (!rateValue.isFinite() || rateValue <= 0.0)) || !validMargins) {
                toast("تحقق من سعر الصرف عند تفعيل التحويل، ومن نسب الربح (من 0 إلى 1000%)")
            } else {
                settings = settings.copy(
                    usdRate = rateValue,
                    useExchangeRate = useExchangeRate,
                    profitType = "PERCENT",
                    profitValue = mtnProfitValue!!,
                    mtnProfitPercent = mtnProfitValue!!,
                    syriatelProfitPercent = syriatelProfitValue!!,
                    roundingStep = when (roundingSpinner.selectedItemPosition) { 0 -> 0; 2 -> 5; 3 -> 10; else -> 1 }
                )
                val saved = storage.saveSettings(settings)
                val restored = storage.loadSettings()
                val verified = saved && restored.usdRate == settings.usdRate &&
                    restored.mtnProfitPercent == settings.mtnProfitPercent &&
                    restored.syriatelProfitPercent == settings.syriatelProfitPercent &&
                    restored.useExchangeRate == settings.useExchangeRate &&
                    restored.roundingStep == settings.roundingStep
                if (verified) {
                    settings = restored
                    toast("تم حفظ طريقة الحساب ونسب ربح الشركتين والتحقق منها")
                } else {
                    toast("تعذر التحقق من حفظ الإعدادات. لم يتم الإعلان عن نجاح الحفظ.")
                }
            }
        })
        pageBody.addView(text("بيانات الشرائح السرية وأكواد التحويل موجودة في تبويب كل شركة.", 11f, C_MUTED, false))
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
            pageBody.addView(text("على Android القديم تظهر خيارات الشريحة الأولى والثانية ضمن إعدادات كل شركة، وقد يطلب الهاتف تأكيد الشريحة عند الاتصال.", 12f, C_MUTED, false))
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
            "المتغيرات: {PHONE} رقم المستلم • {AMOUNT} الفئة • {PIN} الرمز السري • {BIN} الرمز الثاني • {DISTRIBUTOR} رمز الموزع • {PASSWORD} كلمة المرور • {B} و{C} و{D} و{E} حقول خدمة قابلة للضبط.",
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
            // MTN uses two primary credentials: the secret code and the separate PIN.
            pin = addField(pageBody, "الرمز السري", currentCredentials.pin, true)
            bin = addField(pageBody, "رمز PIN", currentCredentials.binCode, true)
            // Preserve the other carrier settings in the existing Advanced section.
            distributor = addField(advanced, "رمز الموزع (اختياري)", currentCredentials.distributorCode, true)
            password = addField(advanced, "كلمة مرور الموزع (اختياري)", currentCredentials.distributorPassword, true)
            serviceB = null; serviceC = null; serviceD = null; serviceE = null
        } else if (isSyriatel) {
            // Syriatel requires two separate primary credentials: B (distributor)
            // and C (secret code). Keep the obsolete SIM PIN internally without showing it.
            pin = edit("الرقم السري للشريحة", true, InputType.TYPE_CLASS_TEXT).apply {
                setText(currentCredentials.pin)
            }
            distributor = addField(
                pageBody, "رمز الموزع (B)",
                currentCredentials.serviceB.ifBlank { currentCredentials.distributorCode }, true
            )
            serviceB = distributor
            serviceC = addField(
                pageBody, "الرمز السري (C)",
                currentCredentials.serviceC.ifBlank { currentCredentials.pin }, true
            )
            password = addField(advanced, "كلمة مرور الموزع (اختياري)", currentCredentials.distributorPassword, true)
            bin = addField(advanced, "BIN إضافي (اختياري)", currentCredentials.binCode, true)
            advanced.addView(text(
                "يُضاف B وC تلقائياً إلى أكواد سيريتل التي تحتاجهما. كود التحويل يستخدم C، والاستعلام وتغيير الرمز يستخدمان B ثم C.",
                11f, C_MUTED, false
            ))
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
                    val known = listOf("{PHONE}", "{AMOUNT}", "{PIN}", "{BIN}", "{DISTRIBUTOR}", "{PASSWORD}", "{B}", "{C}", "{D}", "{E}")
                    val found = known.filter { raw.contains(it, ignoreCase = true) }
                    val unknown = Regex("\\{[^}]+\\}").findAll(raw).map { it.value }.filter { token -> known.none { it.equals(token, ignoreCase = true) } }.toList()
                    val sample = buildUssdCode(raw, "0931234567", Denomination(10.0, 10.0), currentCredentials.pin.ifBlank { "1234" }, currentCredentials.binCode.ifBlank { "5678" }, currentCredentials.distributorCode.ifBlank { "DIST" }, currentCredentials.distributorPassword.ifBlank { "PASS" })
                    val message = buildString { append("المتغيرات المعروفة الموجودة: ${if (found.isEmpty()) "لا يوجد" else found.joinToString("، ")}"); if (unknown.isNotEmpty()) append("\nمتغيرات غير معروفة: ${unknown.joinToString("، ")}"); append("\n\nمثال افتراضي بعد استبدال المتغيرات:\n").append(sample); append("\n\nهذا فحص بنية فقط ولا يؤكد قبول شركة الاتصالات للكود.") }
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
                        val sample = buildUssdCode(raw, "0931234567", Denomination(10.0, 10.0), currentCredentials.pin.ifBlank { "1234" }, currentCredentials.binCode.ifBlank { "5678" }, currentCredentials.distributorCode.ifBlank { "DIST" }, currentCredentials.distributorPassword.ifBlank { "PASS" })
                        append("\n\nمثال افتراضي بعد استبدال المتغيرات:\n").append(sample)
                        append("\\n\\nهذا فحص بنية القالب فقط، ولا يؤكد أن الكود مقبول لدى شركة الاتصالات.")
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

        if (isBuiltInCarrier) {
            pageBody.addView(label("مكان شريحة الاتصال"))
            val simGroup = RadioGroup(this).apply {
                orientation = if (isCompactWidth()) RadioGroup.VERTICAL else RadioGroup.HORIZONTAL
                setRtlCompat(this, true)
            }
            val sim1 = RadioButton(this).apply {
                id = 0x534801
                text = "الشريحة الأولى"
                textSize = 20f
                minHeight = dp(48)
            }
            val sim2 = RadioButton(this).apply {
                id = 0x534802
                text = "الشريحة الثانية"
                textSize = 20f
                minHeight = dp(48)
            }
            val compactSimChoices = isCompactWidth()
            fun simChoiceLayoutParams() = if (compactSimChoices) {
                RadioGroup.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT,
                    ViewGroup.LayoutParams.WRAP_CONTENT
                )
            } else {
                RadioGroup.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f)
            }
            simGroup.addView(sim1, simChoiceLayoutParams())
            simGroup.addView(sim2, simChoiceLayoutParams())
            val currentId = if (isSyriatel) settings.syriatelSimId else settings.mtnSimId
            val currentSlot = when {
                currentId == "slot:1" -> 1
                currentId == "slot:0" -> 0
                else -> availableSims.indexOfFirst { it.id == currentId }.coerceAtLeast(0)
            }
            if (currentSlot == 1) sim2.isChecked = true else sim1.isChecked = true
            pageBody.addView(simGroup, matchWrap())
            pageBody.addView(text(
                "حدد موضع خط $displayName في الهاتف. يحفظ شرف الاختيار مستقلاً لكل شركة.",
                11f, C_MUTED, false
            ))
            if (Build.VERSION.SDK_INT >= 23) {
                pageBody.addView(button("تحديث أسماء الشرائح") {
                    if (checkSelfPermissionCompat(Manifest.permission.READ_PHONE_STATE)) {
                        availableSims = getAvailableSims(this)
                        showPage("settings")
                    } else requestPermissions(arrayOf(Manifest.permission.READ_PHONE_STATE), REQ_READ_PHONE)
                }, matchWrap())
            }
            pageBody.addView(button("حفظ إعدادات $displayName") {
                val slot = if (sim2.isChecked) 1 else 0
                val selectedId = availableSims.getOrNull(slot)?.id ?: "slot:$slot"
                saveCurrentSettings(
                    if (isSyriatel) selectedId else settings.syriatelSimId,
                    if (isMtn) selectedId else settings.mtnSimId
                )
            }, matchWrap())
            if (isSyriatel) {
                pageBody.addView(separator())
                pageBody.addView(text(
                    "تغيير دوري موصى به كل نحو 3 أشهر. احفظ قيم B وC أعلاه قبل فتح هذه الخدمة.",
                    11f, C_MUTED, false
                ))
                pageBody.addView(button("تغيير الرمز السري لخط سيريتل") {
                    promptSyriatelPinChange()
                }, matchWrap())
            }
        } else {
            pageBody.addView(button("حفظ إعدادات $displayName") {
                saveCurrentSettings(settings.syriatelSimId, settings.mtnSimId)
            }, matchWrap())
        }

        if (isBuiltInCarrier) {
            pageBody.addView(separator())
            pageBody.addView(text("إضافة فئة تحويل جديدة", 18f, C_TEXT, true))
            pageBody.addView(text(
                "أدخل الفئة الجديدة وسعرها كما وردا من الشركة. ستُضاف إلى قائمة البائع مباشرة وتبقى محفوظة على الجهاز حتى بعد تحديث الكتالوج.",
                13f, C_MUTED, false
            ))
            val unitsField = settingField(
                "قيمة الفئة / وحدات الرصيد",
                "",
                false,
                InputType.TYPE_CLASS_NUMBER or InputType.TYPE_NUMBER_FLAG_DECIMAL
            )
            val currencyLabel = if (operator.currency.equals("USD", ignoreCase = true)) {
                "السعر بالدولار الأمريكي"
            } else {
                "السعر بالليرة السورية"
            }
            val priceField = settingField(
                currencyLabel,
                "",
                false,
                InputType.TYPE_CLASS_NUMBER or InputType.TYPE_NUMBER_FLAG_DECIMAL
            )
            pageBody.addView(button("إضافة الفئة إلى قائمة $displayName") {
                runCatching {
                    val updatedCatalog = addDenominationToCatalog(
                        catalogJson,
                        operatorKey,
                        unitsField.text.toString(),
                        priceField.text.toString()
                    )
                    val verifiedOperators = validateCatalog(updatedCatalog)
                    val addedUnits = normalizeDigits(unitsField.text.toString())
                        .replace('٫', '.').replace(',', '.').toDoubleOrNull()
                        ?: error("قيمة الفئة غير صالحة")
                    check(verifiedOperators[operator.type]?.denominations?.any {
                        kotlin.math.abs(it.units - addedUnits) <= 0.000001
                    } == true) { "لم تظهر الفئة الجديدة في قائمة الشركة" }
                    check(persistCatalog(updatedCatalog)) { "تعذر حفظ الفئة الجديدة على الجهاز" }
                    catalogJson = updatedCatalog
                    operators = verifiedOperators
                }.onSuccess {
                    toast("تمت إضافة الفئة وحفظها. ستظهر الآن في قائمة البائع.")
                    showPage("settings", remember = false)
                }.onFailure {
                    toast(it.message ?: "تعذرت إضافة الفئة")
                }
            }, matchWrap())
        }

        if (isBuiltInCarrier) {
            pageBody.addView(separator())
            pageBody.addView(text("إدارة فئات $displayName", 18f, C_TEXT, true))
            pageBody.addView(text("الفئات المحفوظة لهذه الشركة فقط. يمكنك تعديل القيمة والسعر أو حذف الفئة.", 12f, C_MUTED, false))
            val currentDenoms = operator.denominations.sortedBy { it.units }
            if (currentDenoms.isEmpty()) {
                pageBody.addView(text("لا توجد فئات محفوظة لهذه الشركة.", 13f, C_MUTED, false))
            } else currentDenoms.forEach { denomination ->
                val row = LinearLayout(this).apply {
                    orientation = if (isCompactWidth()) LinearLayout.VERTICAL else LinearLayout.HORIZONTAL
                    gravity = Gravity.CENTER_VERTICAL
                    setPadding(dp(8), dp(6), dp(8), dp(6))
                }
                val info = text("${denomination.formatUnits()} وحدة  •  ${formatPlainNumber(denomination.price)} ${if (operator.currency.equals("USD", true)) "$" else "ل.س"}", 14f, C_TEXT, true)
                row.addView(info, if (isCompactWidth()) LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT) else LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))
                row.addView(button("تعديل") {
                    val units = edit("قيمة الفئة", false, InputType.TYPE_CLASS_NUMBER or InputType.TYPE_NUMBER_FLAG_DECIMAL).apply { setText(denomination.formatUnits()) }
                    val price = edit("السعر", false, InputType.TYPE_CLASS_NUMBER or InputType.TYPE_NUMBER_FLAG_DECIMAL).apply { setText(formatPlainNumber(denomination.price)) }
                    val content = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL; setPadding(dp(20), dp(8), dp(20), 0); addView(label("قيمة الفئة")); addView(units, matchWrap()); addView(label("السعر")); addView(price, matchWrap()) }
                    AlertDialog.Builder(this).setTitle("تعديل فئة $displayName").setView(content)
                        .setNegativeButton("إلغاء", null).setPositiveButton("حفظ") { _, _ ->
                            runCatching {
                                val updated = updateDenominationInCatalog(catalogJson, operatorKey, denomination.units, units.text.toString(), price.text.toString())
                                val verified = validateCatalog(updated)
                                check(persistCatalog(updated)) { "تعذر حفظ التعديل" }
                                catalogJson = updated; operators = verified
                            }.onSuccess { toast("تم تعديل الفئة وحفظها"); showPage("settings", remember = false) }
                                .onFailure { toast(it.message ?: "تعذر تعديل الفئة") }
                        }.show()
                })
                row.addView(button("حذف") {
                    AlertDialog.Builder(this).setTitle("حذف الفئة")
                        .setMessage("هل تريد حذف فئة ${denomination.formatUnits()} من $displayName؟")
                        .setNegativeButton("إلغاء", null).setPositiveButton("حذف") { _, _ ->
                            runCatching {
                                val updated = deleteDenominationFromCatalog(catalogJson, operatorKey, denomination.units)
                                val verified = validateCatalog(updated)
                                check(persistCatalog(updated)) { "تعذر حفظ الحذف" }
                                catalogJson = updated; operators = verified
                            }.onSuccess { toast("تم حذف الفئة"); showPage("settings", remember = false) }
                                .onFailure { toast(it.message ?: "تعذر حذف الفئة") }
                        }.show()
                })
                pageBody.addView(row, matchWrap())
            }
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

        val templateSanitization = sanitizeUssdTemplateSecrets(template, pin, bin, distributor, password)
        if (templateSanitization.ambiguous) {
            toast("تعذر تحديد المتغير المناسب لأن أكثر من حقل سري يحتوي القيمة نفسها. استخدم المتغيرات داخل القالب يدوياً ثم أعد الحفظ.")
            return
        }
        val safeTemplate = templateSanitization.template
        val credentials = settings.operatorCredentials.toMutableMap()
        credentials[operatorKey] = OperatorCredentials(
            pin, bin, distributor, password, serviceB, serviceC, serviceD, serviceE,
            balanceQueryCode = balanceQueryCode.trim()
        )
        var syriatelTemplate = settings.syriatelTemplate
        var mtnTemplate = settings.mtnTemplate
        if (operatorKey == OperatorType.SYRIATEL.key) syriatelTemplate = safeTemplate.trim()
        else if (operatorKey == OperatorType.MTN.key) mtnTemplate = safeTemplate.trim()
        else {
            runCatching { updateOperatorTemplate(catalogJson, operatorKey, safeTemplate) }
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
            toast(if (templateSanitization.replacedPlaceholders.isEmpty()) {
                "تم حفظ إعدادات $operatorKey والتحقق من تخزينها المشفر"
            } else {
                "تم تحويل القيم السرية داخل القالب إلى متغيرات وحفظ بيانات الشريحة مشفرة"
            })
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
        if (action == "balance") {
            // Balance checks are read-only: execute the USSD request instead of
            // merely placing its text in the dialer. API 26+ can return the response
            // to Sharaf; Android 4.x displays the carrier's native USSD response UI.
            startBalanceQuery(
                OperatorType.SYRIATEL.key,
                "سيريتل",
                code,
                settings.syriatelSimId
            )
        } else {
            confirmAndOpenDialer("تحويل رصيد لزبون", code)
        }
    }

    private fun promptSyriatelPinChange() {
        val credentials = settings.credentialsFor(OperatorType.SYRIATEL.key)
        val pinOne = SafeEditText(this).apply {
            hint = "الرمز السري الجديد"
            inputType = InputType.TYPE_CLASS_NUMBER or InputType.TYPE_NUMBER_VARIATION_PASSWORD
            setTextColor(C_TEXT); setHintTextColor(C_MUTED); setPadding(dp(12), dp(8), dp(12), dp(8))
            background = rounded(C_PANEL, 10)
        }
        val pinTwo = SafeEditText(this).apply {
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
        builder.append(listOf("التاريخ الميلادي", "التاريخ الهجري", "الرقم", "اسم الزبون", "الشركة", "الوحدات", "التكلفة", "الربح", "السعر النهائي", "الحالة", "ملاحظات").joinToString(",") { csvEscape(it) }).append('\n')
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
                r.status.title,
                r.note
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
        if (requestCode == REQ_CREATE_BACKUP && resultCode == RESULT_OK && data?.data != null) {
            val uri = data.data!!
            val content = pendingBackupFileContent
            pendingBackupFileContent = ""
            Thread {
                val saved = runCatching {
                    contentResolver.openOutputStream(uri)?.use { it.write(content.toByteArray(Charsets.UTF_8)); it.flush() }
                        ?: error("تعذر فتح الملف للكتابة")
                }
                runOnUiThread {
                    saved.onSuccess { toast("تم حفظ النسخة الاحتياطية المشفرة. احتفظ بالملف وكلمة المرور خارج الهاتف.") }
                        .onFailure { toast("تعذر كتابة النسخة الاحتياطية: ${it.message ?: "خطأ"}") }
                }
            }.start()
        } else if (requestCode == REQ_RESTORE_BACKUP && resultCode == RESULT_OK && data?.data != null) {
            promptRestorePassword(data.data!!)
        } else if (requestCode == REQ_PICK_TRANSFER_CONTACT && resultCode == RESULT_OK) {
            fillTransferFromPickedContact(data)
        } else if (requestCode == REQ_PICK_CONTACT && resultCode == RESULT_OK) {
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
        } else if (requestCode == REQ_BALANCE_QUERY_CALL) {
            val action = pendingCall
            pendingCall = null
            if (grantResults.isNotEmpty() && grantResults[0] == PackageManager.PERMISSION_GRANTED) {
                action?.invoke()
            } else {
                toast("يلزم منح إذن الاتصال لإرسال كود USSD. لم يتم تنفيذ الاستعلام.")
            }
        } else if (requestCode == REQ_READ_CONTACTS) {
            if (grantResults.isNotEmpty() && grantResults[0] == PackageManager.PERMISSION_GRANTED) {
                showPage("transfer", remember = false)
                toast("تم تفعيل البحث في سجل الأسماء")
            } else toast("البحث التلقائي يحتاج إذن قراءة جهات الاتصال")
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

    private fun edit(hint: String, secret: Boolean, inputType: Int): EditText = SafeEditText(this).apply {
        this.hint = hint
        setTextColor(C_TEXT)
        setHintTextColor(C_MUTED)
        textSize = 22f
        this.inputType = if (secret) InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_VARIATION_PASSWORD else inputType
        setPadding(dp(12), dp(9), dp(12), dp(9))
        background = rounded(C_PANEL, 10)
        setRtlCompat(this, false)
        minHeight = dp(64)
    }

    private fun spinner(entries: List<String>): Spinner = Spinner(this).apply {
        adapter = ArrayAdapter(this@MainActivity, android.R.layout.simple_spinner_dropdown_item, entries)
        background = rounded(C_PANEL, 10)
        setPadding(dp(10), dp(6), dp(10), dp(6))
        minimumHeight = dp(64)
    }

    private fun label(value: String) = text(value, 16f, C_TEXT, true).apply {
        setPadding(0, dp(12), 0, dp(5))
    }

    private fun text(value: String, size: Float, color: Int, bold: Boolean): TextView = TextView(this).apply {
        setText(value)
        // Slightly larger default typography improves readability on compact/older phones.
        textSize = when { size < 12f -> 14f; size < 16f -> size + 3f; else -> size + 3f }
        setTextColor(color)
        if (bold) typeface = Typeface.DEFAULT_BOLD
        gravity = Gravity.RIGHT
        setTextDirectionCompat(this, true)
        setPadding(0, dp(3), 0, dp(3))
    }

    private fun button(value: String, action: () -> Unit): Button = Button(this).apply {
        setText(value)
        isAllCaps = false
        textSize = 21f
        // High-contrast labels in both themes: dark text in light mode, light text in dark mode.
        setTextColor(C_TEXT)
        background = rounded(C_RAISED, 12)
        setOnClickListener { action() }
        setSoundEffectsEnabled(!settings.silentMode)
        minHeight = dp(64)
        setPadding(dp(8), dp(4), dp(8), dp(4))
    }

    private fun navButton(value: String, action: () -> Unit): Button = button(value, action).apply {
        textSize = 15f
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
    private fun isCompactWidth(): Boolean = resources.configuration.screenWidthDp < 380
    private fun dp(value: Int): Int = (value * resources.displayMetrics.density + 0.5f).toInt()
    private fun toast(value: String) = Toast.makeText(this, value, Toast.LENGTH_LONG).show()
    private fun todayKey(): String = SimpleDateFormat("yyyy-MM-dd", Locale.US).format(Date())
}
