package sy.sharaf.app

import android.annotation.SuppressLint
import android.content.Context
import android.os.Build
import android.os.Handler
import android.os.Looper
import android.telephony.TelephonyManager
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit

/** API 26+ USSD response reader. Called reflectively only after an SDK check. */
object UssdApi26 {
    @JvmStatic
    @SuppressLint("MissingPermission")
    fun query(context: Context, subscriptionId: Int, code: String, timeoutSeconds: Long = 35L): String {
        check(Build.VERSION.SDK_INT >= 26) { "قراءة رد USSD تلقائياً تحتاج Android 8.0 أو أحدث" }
        require(code.isNotBlank() && code.length <= 120 && code.none { it.isWhitespace() }) {
            "كود الاستعلام غير صالح"
        }
        val base = context.getSystemService(Context.TELEPHONY_SERVICE) as TelephonyManager
        val telephony = if (subscriptionId >= 0 && Build.VERSION.SDK_INT >= 24) {
            base.createForSubscriptionId(subscriptionId)
        } else {
            base
        }
        val latch = CountDownLatch(1)
        var responseText = ""
        var failure: String? = null
        val callback = object : TelephonyManager.UssdResponseCallback() {
            override fun onReceiveUssdResponse(
                telephonyManager: TelephonyManager,
                request: String,
                response: CharSequence
            ) {
                responseText = response.toString()
                latch.countDown()
            }

            override fun onReceiveUssdResponseFailed(
                telephonyManager: TelephonyManager,
                request: String,
                failureCode: Int
            ) {
                failure = "رفضت الشبكة طلب USSD (رمز $failureCode)"
                latch.countDown()
            }
        }
        telephony.sendUssdRequest(code, callback, Handler(Looper.getMainLooper()))
        if (!latch.await(timeoutSeconds, TimeUnit.SECONDS)) {
            throw IllegalStateException("انتهت مهلة انتظار رد الشركة")
        }
        failure?.let { throw IllegalStateException(it) }
        return responseText.takeIf { it.isNotBlank() }
            ?: throw IllegalStateException("وصل رد فارغ من الشركة")
    }
}
