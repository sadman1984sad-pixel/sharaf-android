package sy.sharaf.app

import android.Manifest
import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.content.Context
import android.content.pm.PackageManager
import android.os.Build
import androidx.work.Worker
import androidx.work.WorkerParameters

/** Runs configured balance queries, saves confirmed readings and notifies on low balance. */
class UssdBalanceWorker(
    appContext: Context,
    workerParams: WorkerParameters
) : Worker(appContext, workerParams) {

    override fun doWork(): Result {
        val storage = LocalStorage(applicationContext)
        val settings = storage.loadSettings()
        val method = inputData.getString("method")?.takeIf { it == "manual" } ?: "automatic"
        if (Build.VERSION.SDK_INT < 26) {
            saveUnsupported(storage, OperatorType.MTN.key)
            saveUnsupported(storage, OperatorType.SYRIATEL.key)
            return Result.success()
        }
        if (Build.VERSION.SDK_INT >= 23 &&
            applicationContext.checkSelfPermission(Manifest.permission.CALL_PHONE) != PackageManager.PERMISSION_GRANTED) {
            savePermissionError(storage, OperatorType.MTN.key)
            savePermissionError(storage, OperatorType.SYRIATEL.key)
            return Result.success()
        }

        val operators = listOf(
            Triple(OperatorType.MTN.key, settings.mtnSimId, settings.credentialsFor(OperatorType.MTN.key).balanceQueryCode),
            Triple(OperatorType.SYRIATEL.key, settings.syriatelSimId, settings.credentialsFor(OperatorType.SYRIATEL.key).balanceQueryCode)
        )
        var successful = 0
        operators.forEach { (key, savedSimId, code) ->
            if (code.isBlank()) {
                val previous = storage.loadBalanceSnapshot(key)
                storage.saveBalanceSnapshot(previous.copy(error = "لم يتم إدخال كود الاستعلام"))
                return@forEach
            }
            val subscriptionId = subscriptionIdFromSimId(savedSimId)
            if (subscriptionId < 0) {
                val previous = storage.loadBalanceSnapshot(key)
                storage.saveBalanceSnapshot(previous.copy(error = "حدد الشريحة الخاصة بهذه الشركة من الإعدادات أولاً"))
                return@forEach
            }
            try {
                val response = UssdApi26.query(applicationContext, subscriptionId, code)
                val checkedAt = System.currentTimeMillis()
                val amount = parseBalanceAmount(response)
                storage.saveBalanceSnapshot(
                    BalanceSnapshot(
                        operatorKey = key,
                        responseText = response,
                        amount = amount,
                        updatedAt = checkedAt,
                        error = if (amount == null) "وصل رد الشركة لكن تعذر استخراج رقم الرصيد منه" else ""
                    )
                )
                if (amount != null) {
                    storage.appendBalanceCheck(
                        BalanceCheckRecord(
                            id = checkedAt,
                            operatorKey = key,
                            amount = amount,
                            checkedAt = checkedAt,
                            method = method,
                            responseText = response
                        )
                    )
                    val minimum = if (key == OperatorType.MTN.key) {
                        settings.mtnMinimumBalance
                    } else {
                        settings.syriatelMinimumBalance
                    }
                    if (storage.shouldNotifyBalanceThreshold(key, amount, minimum) && minimum != null) {
                        val alert = BalanceAlert(
                            id = checkedAt,
                            operatorKey = key,
                            amount = amount,
                            minimumBalance = minimum,
                            timestamp = checkedAt
                        )
                        storage.appendBalanceAlert(alert)
                        showLowBalanceNotification(key, amount, minimum)
                    }
                }
                successful++
            } catch (error: SecurityException) {
                val previous = storage.loadBalanceSnapshot(key)
                storage.saveBalanceSnapshot(previous.copy(error = "صلاحية الاتصال غير متاحة"))
            } catch (error: Exception) {
                val previous = storage.loadBalanceSnapshot(key)
                storage.saveBalanceSnapshot(previous.copy(error = error.message ?: "تعذر الاستعلام عن الرصيد"))
            }
        }
        return if (successful > 0) Result.success() else Result.success()
    }

    private fun showLowBalanceNotification(operatorKey: String, amount: Double, minimum: Double) {
        BalanceNotificationHelper.show(applicationContext, operatorKey, amount, minimum)
    }

    private fun saveUnsupported(storage: LocalStorage, key: String) {
        val previous = storage.loadBalanceSnapshot(key)
        storage.saveBalanceSnapshot(previous.copy(
            error = "هذا الإصدار من Android لا يتيح قراءة رد USSD في الخلفية. استخدم الاستعلام اليدوي من شاشة الاتصال."
        ))
    }

    private fun savePermissionError(storage: LocalStorage, key: String) {
        val previous = storage.loadBalanceSnapshot(key)
        storage.saveBalanceSnapshot(previous.copy(error = "امنح إذن الاتصال المباشر لتحديث الرصيد تلقائياً"))
    }
}


object BalanceNotificationHelper {
    private const val CHANNEL_ID = "sharaf_low_balance"

    fun prepare(context: Context) {
        if (Build.VERSION.SDK_INT < 26) return
        val manager = context.getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager
        if (manager.getNotificationChannel(CHANNEL_ID) == null) {
            manager.createNotificationChannel(
                NotificationChannel(
                    CHANNEL_ID,
                    "تنبيهات انخفاض رصيد الشرائح",
                    NotificationManager.IMPORTANCE_HIGH
                ).apply {
                    description = "تنبيه عندما يصل رصيد MTN أو سيريتل إلى الحد الأدنى الذي حدده البائع"
                }
            )
        }
    }

    fun show(context: Context, operatorKey: String, amount: Double, minimum: Double) {
        if (Build.VERSION.SDK_INT < 26) return
        prepare(context)
        val manager = context.getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager
        val channelId = CHANNEL_ID
        val carrier = if (operatorKey == OperatorType.MTN.key) "MTN" else "سيريتل"
        val notification = Notification.Builder(context, channelId)
            .setSmallIcon(android.R.drawable.ic_dialog_alert)
            .setContentTitle("تنبيه انخفاض رصيد $carrier")
            .setContentText("الرصيد المتبقي ${formatPlainNumber(amount)} — وصل إلى الحد الأدنى ${formatPlainNumber(minimum)}")
            .setStyle(
                Notification.BigTextStyle().bigText(
                    "رصيد شريحة $carrier أصبح ${formatPlainNumber(amount)}، وقد وصل إلى الحد الأدنى الذي حددته (${formatPlainNumber(minimum)}). راجع سجل أرصدة الشرائح في شرف."
                )
            )
            .setAutoCancel(true)
            .setShowWhen(true)
            .setWhen(System.currentTimeMillis())
            .build()
        manager.notify(if (operatorKey == OperatorType.MTN.key) 3101 else 3102, notification)
    }
}
