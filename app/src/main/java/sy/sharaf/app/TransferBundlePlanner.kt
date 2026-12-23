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
 * Returns the best exact-or-next-higher combination for every available transfer
 * count from one through maxTransfers. Repeated denominations are allowed.
 */
fun planTransferBundleOptions(
    denominations: List<Denomination>,
    requestedUnits: Double,
    maxRequestedUnits: Double = 10000.0,
    maxTransfers: Int = 6
): List<TransferBundlePlan> {
    require(requestedUnits.isFinite() && requestedUnits > 0.0) { "أدخل كمية صحيحة أكبر من الصفر" }
    require(requestedUnits <= maxRequestedUnits) { "الكمية المطلوبة كبيرة جداً للتخطيط الآمن" }
    require(maxTransfers in 1..6) { "عدد التحويلات يجب أن يكون بين 1 و6" }

    val valid = denominations.mapNotNull { denomination ->
        if (!denomination.units.isFinite() || denomination.units <= 0.0) return@mapNotNull null
        val cents = runCatching {
            BigDecimal(denomination.units.toString()).setScale(2, RoundingMode.HALF_UP)
                .movePointRight(2).longValueExact()
        }.getOrNull() ?: return@mapNotNull null
        cents to denomination
    }.distinctBy { it.first }.sortedBy { it.first }
    require(valid.isNotEmpty()) { "لا توجد فئات صالحة لهذه الشركة" }

    val target = BigDecimal(requestedUnits.toString()).setScale(2, RoundingMode.HALF_UP)
        .movePointRight(2).longValueExact()
    val values = valid.map { it.first }
    val largest = values.last()
    val roundedTarget = target / 100.0
    val plans = mutableListOf<TransferBundlePlan>()
    // Bound worst-case work for user-edited catalogs with hundreds of entries.
    // Typical MTN/Syriatel catalogs complete far below this limit.
    var visitedNodes = 0
    val maxSearchNodes = 350_000

    for (count in 1..maxTransfers) {
        var bestTotal: Long? = null
        var bestIndexes: List<Int>? = null
        val selected = ArrayList<Int>(count)

        fun search(startIndex: Int, remaining: Int, total: Long) {
            // Let stale searches stop immediately when a user changes the amount or leaves the page.
            if (Thread.currentThread().isInterrupted) throw java.util.concurrent.CancellationException()
            visitedNodes += 1
            require(visitedNodes <= maxSearchNodes) {
                "عدد فئات الرصيد كبير جداً لإعداد خطة آمنة. قلّل الفئات غير المستخدمة من إعدادات الشركة."
            }
            if (remaining == 0) {
                if (total >= target && (bestTotal == null || total < bestTotal!!)) {
                    bestTotal = total
                    bestIndexes = selected.toList()
                }
                return
            }

            val maximumReach = total + largest * remaining
            if (maximumReach < target) return

            val currentBest = bestTotal
            if (currentBest != null && total + values[startIndex] * remaining > currentBest) return

            for (index in startIndex until values.size) {
                if (Thread.currentThread().isInterrupted) throw java.util.concurrent.CancellationException()
                val nextTotal = total + values[index]
                val slotsAfter = remaining - 1
                val best = bestTotal
                if (best != null && nextTotal + values[index] * slotsAfter > best) break
                selected.add(index)
                search(index, slotsAfter, nextTotal)
                selected.removeAt(selected.lastIndex)
            }
        }

        search(0, count, 0L)
        val chosenTotal = bestTotal ?: continue
        val chosenIndexes = bestIndexes ?: continue
        plans += TransferBundlePlan(
            denominations = chosenIndexes.map { valid[it].second },
            requestedUnits = roundedTarget,
            plannedUnits = chosenTotal / 100.0,
            exactMatch = chosenTotal == target
        )
    }
    return plans
}

/** Backwards-compatible convenience API: prefer the lowest total, then fewer steps. */
fun planTransferBundle(
    denominations: List<Denomination>,
    requestedUnits: Double,
    maxRequestedUnits: Double = 10000.0,
    maxTransfers: Int = 6
): TransferBundlePlan {
    val options = planTransferBundleOptions(denominations, requestedUnits, maxRequestedUnits, maxTransfers)
    return options.minWithOrNull(
        compareBy<TransferBundlePlan> { it.plannedUnits }
            .thenBy { it.denominations.size }
    ) ?: throw IllegalArgumentException(
        "تعذر تكوين الكمية المطلوبة بست فئات أو أقل من الفئات المتاحة"
    )
}
