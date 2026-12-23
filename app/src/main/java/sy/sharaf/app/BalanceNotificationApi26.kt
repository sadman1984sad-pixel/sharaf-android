package sy.sharaf.app

import android.annotation.TargetApi
import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.content.Context
import android.os.Build

/** Kept separate so pre-Android 8 devices never load API-26-only notification classes. */
@TargetApi(26)
object BalanceNotificationApi26 {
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
        val carrier = if (operatorKey == OperatorType.MTN.key) "MTN" else "سيريتل"
        val notification = Notification.Builder(context, CHANNEL_ID)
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
