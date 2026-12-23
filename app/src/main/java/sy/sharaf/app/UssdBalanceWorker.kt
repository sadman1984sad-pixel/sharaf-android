package sy.sharaf.app

import android.Manifest
import android.content.pm.PackageManager
import android.os.Build
import androidx.work.Worker
import androidx.work.WorkerParameters

/** Runs configured balance queries and stores only confirmed network responses. */
class UssdBalanceWorker(
    appContext: android.content.Context,
    workerParams: WorkerParameters
) : Worker(appContext, workerParams) {

    override fun doWork(): Result {
        val storage = LocalStorage(applicationContext)
        val settings = storage.loadSettings()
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
                storage.saveBalanceSnapshot(
                    BalanceSnapshot(
                        operatorKey = key,
                        responseText = response,
                        amount = parseBalanceAmount(response),
                        updatedAt = System.currentTimeMillis(),
                        error = ""
                    )
                )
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
