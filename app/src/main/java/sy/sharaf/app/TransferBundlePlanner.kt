package sy.sharaf.app

import java.math.BigDecimal
import java.math.RoundingMode
import java.util.concurrent.CancellationException

data class TransferBundlePlan(
    val denominations: List<Denomination>,
    val requestedUnits: Double,
    val plannedUnits: Double,
    val exactMatch: Boolean
) {
    val difference: Double get() = plannedUnits - requestedUnits
}

private data class DenominationCombination(
    val totalCents: Long,
    val indexes: IntArray
)

private fun checkPlannerCancellation() {
    if (Thread.currentThread().isInterrupted) throw CancellationException("تم إلغاء حساب خطة التحويل")
}

/**
 * Generates all non-decreasing combinations of exactly [count] denominations.
 * Repetition is allowed (the same balance category can be transferred more than once).
 * For up to 3 entries the built-in catalogs stay small, including the 50-entry Syriatel list.
 */
private fun combinationsForCount(values: List<Long>, count: Int): List<DenominationCombination> {
    if (count == 0) return listOf(DenominationCombination(0L, IntArray(0)))
    val output = ArrayList<DenominationCombination>()
    val selected = IntArray(count)

    fun visit(startIndex: Int, depth: Int, total: Long) {
        checkPlannerCancellation()
        if (depth == count) {
            output.add(DenominationCombination(total, selected.copyOf()))
            return
        }
        for (index in startIndex until values.size) {
            checkPlannerCancellation()
            val value = values[index]
            if (total > Long.MAX_VALUE - value) continue
            selected[depth] = index
            visit(index, depth + 1, total + value)
        }
    }

    visit(0, 0, 0L)
    return output.sortedBy { it.totalCents }
}

private fun firstCombinationAtLeast(
    combinations: List<DenominationCombination>,
    minimumTotal: Long
): Int {
    var low = 0
    var high = combinations.size
    while (low < high) {
        checkPlannerCancellation()
        val middle = (low + high) ushr 1
        if (combinations[middle].totalCents < minimumTotal) low = middle + 1
        else high = middle
    }
    return low
}

/**
 * Returns the best exact-or-next-higher combination for every available transfer
 * count from one through maxTransfers. Repeated denominations are allowed.
 *
 * The search is split into two halves (up to three transfers each), and a binary
 * search finds the smallest complementary total. This avoids the explosive
 * six-level recursive search that made old phones freeze while typing amounts.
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
    require(valid.size <= 80) {
        "عدد فئات الرصيد كبير جداً للتخطيط السريع. قلّل الفئات غير المستخدمة من إعدادات الشركة."
    }

    val target = BigDecimal(requestedUnits.toString()).setScale(2, RoundingMode.HALF_UP)
        .movePointRight(2).longValueExact()
    val values = valid.map { it.first }
    val largest = values.last()
    val roundedTarget = target / 100.0
    val combinationsCache = HashMap<Int, List<DenominationCombination>>()

    fun combinations(count: Int): List<DenominationCombination> =
        combinationsCache[count] ?: combinationsForCount(values, count).also {
            combinationsCache[count] = it
        }

    val plans = mutableListOf<TransferBundlePlan>()
    for (count in 1..maxTransfers) {
        checkPlannerCancellation()
        if (largest <= 0L || largest > Long.MAX_VALUE / count || largest * count < target) continue

        val leftCount = count / 2
        val rightCount = count - leftCount
        val left = combinations(leftCount)
        val right = combinations(rightCount)
        var bestTotal: Long? = null
        var bestIndexes: IntArray? = null

        for (leftCombo in left) {
            checkPlannerCancellation()
            val requiredRight = if (leftCombo.totalCents >= target) 0L else target - leftCombo.totalCents
            val rightIndex = firstCombinationAtLeast(right, requiredRight)
            if (rightIndex >= right.size) continue

            val rightCombo = right[rightIndex]
            if (leftCombo.totalCents > Long.MAX_VALUE - rightCombo.totalCents) continue
            val combined = leftCombo.totalCents + rightCombo.totalCents
            val currentBest = bestTotal
            if (combined >= target && (currentBest == null || combined < currentBest)) {
                bestTotal = combined
                bestIndexes = (leftCombo.indexes.toList() + rightCombo.indexes.toList())
                    .sorted()
                    .toIntArray()
            }
        }

        val chosenTotal = bestTotal ?: continue
        val indexes = bestIndexes ?: continue
        plans += TransferBundlePlan(
            denominations = indexes.map { valid[it].second },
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
