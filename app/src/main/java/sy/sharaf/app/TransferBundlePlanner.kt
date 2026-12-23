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

/**
 * Finds the exact amount first, or the smallest amount above it, using no more
 * than three transfer operations. Fewer operations win when totals are equal.
 */
fun planTransferBundle(
    denominations: List<Denomination>,
    requestedUnits: Double,
    maxRequestedUnits: Double = 10000.0
): TransferBundlePlan {
    require(requestedUnits.isFinite() && requestedUnits > 0.0) { "أدخل كمية صحيحة أكبر من الصفر" }
    require(requestedUnits <= maxRequestedUnits) { "الكمية المطلوبة كبيرة جداً للتخطيط الآمن" }

    val valid = denominations.filter { it.units.isFinite() && it.units > 0.0 }
        .distinctBy {
            BigDecimal(it.units.toString()).setScale(2, RoundingMode.HALF_UP)
                .movePointRight(2).intValueExact()
        }
    require(valid.isNotEmpty()) { "لا توجد فئات صالحة لهذه الشركة" }

    val target = BigDecimal(requestedUnits.toString()).setScale(2, RoundingMode.HALF_UP)
        .movePointRight(2).intValueExact()
    val values = valid.map {
        BigDecimal(it.units.toString()).setScale(2, RoundingMode.HALF_UP)
            .movePointRight(2).intValueExact()
    }
    require(values.all { it > 0 }) { "توجد فئة رصيد غير صالحة" }

    data class Candidate(val total: Int, val indexes: List<Int>)
    var best: Candidate? = null

    fun consider(total: Int, indexes: List<Int>) {
        if (total < target) return
        val current = best
        if (current == null || total < current.total ||
            (total == current.total && indexes.size < current.indexes.size)) {
            best = Candidate(total, indexes)
        }
    }

    // Combinations use non-decreasing indexes, so repeated denominations are allowed.
    for (i in values.indices) {
        val first = values[i]
        consider(first, listOf(i))
        for (j in i until values.size) {
            val secondTotal = first + values[j]
            consider(secondTotal, listOf(i, j))
            for (k in j until values.size) {
                val total = secondTotal + values[k]
                consider(total, listOf(i, j, k))
            }
        }
    }

    val chosen = best ?: throw IllegalArgumentException(
        "تعذر تكوين الكمية المطلوبة بثلاث فئات أو أقل من الفئات المتاحة"
    )
    return TransferBundlePlan(
        denominations = chosen.indexes.map { valid[it] },
        requestedUnits = target / 100.0,
        plannedUnits = chosen.total / 100.0,
        exactMatch = chosen.total == target
    )
}
