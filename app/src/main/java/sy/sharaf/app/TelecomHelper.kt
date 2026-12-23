package sy.sharaf.app

import android.annotation.SuppressLint
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.os.Build

/** SIM information is represented without API-21/23 types so this file can load on Android 4.x. */
data class SimOption(val id: String, val label: String, val handle: Any?, val subscriptionId: Int = -1)

fun subscriptionIdFromSimId(simId: String): Int =
    simId.substringAfterLast("|", "").toIntOrNull() ?: -1

@SuppressLint("MissingPermission")
fun getAvailableSims(context: Context): List<SimOption> {
    if (Build.VERSION.SDK_INT < 23) return emptyList()
    return runCatching {
        val managerClass = Class.forName("android.telecom.TelecomManager")
        val manager = context.getSystemService("telecom") ?: return emptyList()
        val accounts = managerClass.getMethod("getCallCapablePhoneAccounts").invoke(manager) as? List<*>
            ?: return emptyList()
        val subscriptionIds = runCatching {
            val subscriptions = context.getSystemService("telephony_subscription_service") ?: return@runCatching emptyList<Int>()
            val infos = subscriptions.javaClass.getMethod("getActiveSubscriptionInfoList").invoke(subscriptions) as? List<*>
                ?: return@runCatching emptyList<Int>()
            infos.sortedBy { info ->
                runCatching { info!!.javaClass.getMethod("getSimSlotIndex").invoke(info) as Int }.getOrDefault(Int.MAX_VALUE)
            }.mapNotNull { info ->
                runCatching { info!!.javaClass.getMethod("getSubscriptionId").invoke(info) as Int }.getOrNull()
            }
        }.getOrDefault(emptyList())
        accounts.mapIndexedNotNull { index, handle ->
            if (handle == null) null else {
                val handleClass = handle.javaClass
                val handleId = runCatching { handleClass.getMethod("getId").invoke(handle)?.toString() }.getOrNull()
                    ?: "sim-$index"
                val account = runCatching {
                    managerClass.getMethod("getPhoneAccount", handleClass).invoke(manager, handle)
                }.getOrNull()
                val label = account?.let {
                    runCatching { it.javaClass.getMethod("getLabel").invoke(it)?.toString() }.getOrNull()
                }?.takeIf { it.isNotBlank() } ?: "شريحة ${index + 1}"
                val subscriptionId = subscriptionIds.getOrNull(index) ?: -1
                SimOption("$handleId|$subscriptionId", "$label (#${index + 1})", handle, subscriptionId)
            }
        }
    }.getOrDefault(emptyList())
}

/** Opens the USSD call UI. Opening the dialer does not prove that the carrier completed the transfer. */
@SuppressLint("MissingPermission")
fun executeUssdCall(
    context: Context,
    rawUssdCode: String,
    preferredSimId: String,
    directCallAllowed: Boolean
): Boolean {
    require(rawUssdCode.isNotBlank()) { "كود التحويل فارغ" }
    require(rawUssdCode.length <= 120 && rawUssdCode.none { it.isWhitespace() }) { "صيغة كود USSD غير صالحة" }
    val encodedCode = rawUssdCode.replace("#", "%23")
    val action = if (directCallAllowed) Intent.ACTION_CALL else Intent.ACTION_DIAL
    val intent = Intent(action, Uri.parse("tel:$encodedCode")).apply {
        // Legacy dual-SIM firmwares (including some Samsung Duos models) use
        // non-SDK intent extras. These are best-effort compatibility hints;
        // the manufacturer phone app ultimately decides whether to honor them.
        val legacySlot = when (preferredSimId) {
            "slot:0" -> 0
            "slot:1" -> 1
            else -> -1
        }
        if (directCallAllowed && legacySlot >= 0) {
            putExtra("com.android.phone.force.slot", true)
            putExtra("com.android.phone.extra.slot", legacySlot)
            putExtra("simSlot", legacySlot)
            putExtra("slot", legacySlot)
        }
        if (Build.VERSION.SDK_INT >= 23 && directCallAllowed && preferredSimId.isNotBlank()) {
            runCatching {
                val sims = getAvailableSims(context)
                val selected = when (preferredSimId) {
                    "slot:0" -> sims.getOrNull(0)?.handle
                    "slot:1" -> sims.getOrNull(1)?.handle
                    else -> sims.firstOrNull { it.id == preferredSimId }?.handle
                }
                if (selected != null) putExtra("android.telecom.extra.PHONE_ACCOUNT_HANDLE", selected as android.os.Parcelable)
            }
        }
        addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
    }
    context.startActivity(intent)
    return directCallAllowed
}
