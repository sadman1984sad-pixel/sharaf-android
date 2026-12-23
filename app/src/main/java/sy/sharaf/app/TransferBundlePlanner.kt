package sy.sharaf.app

import java.math.BigDecimal
import java.math.RoundingMode

data class TransferBundlePlan(
    val denominations: List<Denomination>,
    val requestedUnits: Double,
    val plannedUnits: Double,
    val exactMatch: Boolean
) {
    val difference: Double get() = plannedUnits - requestedUnits
}

/** Exact denomination combination first; otherwise the smallest reachable total above the request. */
fun planTransferBundle(
    denominations: List<Denomination>,
    requestedUnits: Double,
    maxRequestedUnits: Double = 10000.0
): TransferBundlePlan {
    require(requestedUnits.isFinite() && requestedUnits > 0.0) { "أدخل كمية صحيحة أكبر من الصفر" }
    require(requestedUnits <= maxRequestedUnits) { "الكمية المطلوبة كبيرة جداً للتخطيط الآمن" }

    val valid = denominations.filter { it.units.isFinite() && it.units > 0.0 }
        .distinctBy { BigDecimal(it.units.toString()).setScale(2, RoundingMode.HALF_UP).movePointRight(2).intValueExact() }
    require(valid.isNotEmpty()) { "لا توجد فئات صالحة لهذه الشركة" }

    val target = BigDecimal(requestedUnits.toString()).setScale(2, RoundingMode.HALF_UP)
        .movePointRight(2).intValueExact()
    val values = valid.map {
        BigDecimal(it.units.toString()).setScale(2, RoundingMode.HALF_UP).movePointRight(2).intValueExact()
    }
    require(values.all { it > 0 }) { "توجد فئة رصيد غير صالحة" }
    val limit = target + (values.maxOrNull() ?: error("لا توجد فئات"))
    require(limit <= 2_000_000) { "مجال البحث أكبر من الحد الآمن" }

    val bestCount = IntArray(limit + 1) { Int.MAX_VALUE }
    val previous = IntArray(limit + 1) { -1 }
    bestCount[0] = 0
    for (sum in 1..limit) {
        for (index in values.indices) {
            val value = values[index]
            if (value <= sum && bestCount[sum - value] != Int.MAX_VALUE) {
                val candidate = bestCount[sum - value] + 1
                if (candidate < bestCount[sum]) {
                    bestCount[sum] = candidate
                    previous[sum] = index
                }
            }
        }
    }

    val totalCents = (target..limit).firstOrNull { bestCount[it] != Int.MAX_VALUE }
        ?: throw IllegalArgumentException("تعذر تكوين مبلغ يساوي المطلوب أو يزيد عنه بالفئات المتاحة")
    val chosen = mutableListOf<Denomination>()
    var remaining = totalCents
    while (remaining > 0) {
        val index = previous[remaining]
        check(index >= 0) { "تعذر إعادة بناء خطة التحويل" }
        chosen += valid[index]
        remaining -= values[index]
    }
    return TransferBundlePlan(chosen, target / 100.0, totalCents / 100.0, totalCents == target)
}
