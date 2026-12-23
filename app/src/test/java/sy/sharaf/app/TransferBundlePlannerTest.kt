package sy.sharaf.app

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class TransferBundlePlannerTest {
    private val denominations = listOf(
        Denomination(10.0, 10.0),
        Denomination(20.0, 19.0),
        Denomination(50.0, 47.0)
    )

    @Test fun exactCombinationIsPreferred() {
        val plan = planTransferBundle(denominations, 60.0)
        assertTrue(plan.exactMatch)
        assertEquals(60.0, plan.plannedUnits, 0.0001)
        assertEquals(2, plan.denominations.size)
        assertEquals(60.0, plan.denominations.sumOf { it.units }, 0.0001)
    }

    @Test fun nearestHigherAlternativeIsReturnedWhenNoExactMatchExists() {
        val plan = planTransferBundle(denominations, 55.0)
        assertFalse(plan.exactMatch)
        assertEquals(60.0, plan.plannedUnits, 0.0001)
        assertEquals(5.0, plan.difference, 0.0001)
    }

    @Test fun fractionalDenominationsAreHandledToTwoDecimals() {
        val plan = planTransferBundle(listOf(Denomination(1.92, 2.0), Denomination(2.88, 3.0)), 4.80)
        assertTrue(plan.exactMatch)
        assertEquals(4.80, plan.plannedUnits, 0.0001)
        assertEquals(2, plan.denominations.size)
    }

    @Test fun optionsIncludeEveryAvailableTransferCountThroughSix() {
        val options = planTransferBundleOptions(listOf(Denomination(10.0, 10.0), Denomination(20.0, 20.0)), 55.0)
        assertEquals(listOf(3, 4, 5, 6), options.map { it.denominations.size })
        assertTrue(options.all { it.plannedUnits >= 55.0 })
        assertTrue(options.all { it.difference >= 0.0 })
    }

    @Test fun exactMatchIsPreferredWithinEachTransferCount() {
        val options = planTransferBundleOptions(
            listOf(Denomination(10.0, 10.0), Denomination(20.0, 20.0), Denomination(30.0, 30.0)),
            60.0
        )
        assertTrue(options.isNotEmpty())
        assertTrue(options.all { it.exactMatch })
    }

    @Test fun noPlanIsReturnedWhenSixLargestTransfersCannotReachTarget() {
        val options = planTransferBundleOptions(listOf(Denomination(1.0, 1.0)), 7.0)
        assertTrue(options.isEmpty())
    }

    @Test fun fullMtnCatalogCanPlanLargeAmounts() {
        val fullCatalog = listOf(
            10.0, 12.0, 15.0, 20.0, 25.0, 30.0, 35.0, 40.0, 50.0, 60.0, 70.0,
            85.0, 100.0, 170.0, 200.0, 280.0, 360.0, 400.0, 500.0, 600.0, 750.0, 1000.0
        ).map { Denomination(it, it) }

        val options = planTransferBundleOptions(fullCatalog, 2000.0)

        assertEquals(5, options.size)
        assertTrue(options.all { it.plannedUnits >= 2000.0 })
        assertTrue(options.any { it.exactMatch && it.denominations.size == 2 })
    }

    @Test fun fullSyriatelCatalogCanPlanWithoutExplosiveCombinationSearch() {
        val fullCatalog = listOf(
            1.92, 2.88, 3.84, 4.80, 5.76, 9.61, 20.19, 23.07, 24.03, 25.96,
            30.76, 40.38, 45.19, 48.07, 52.88, 62.50, 68.26, 72.11, 77.88, 81.73,
            86.53, 96.15, 100.96, 105.76, 115.38, 125.0, 130.76, 144.23, 160.57,
            163.46, 173.07, 183.65, 192.30, 211.53, 240.38, 288.46, 317.30, 370.19,
            432.69, 480.76, 576.92, 625.0, 721.15, 769.23, 951.92, 1057.69, 1250.0,
            1923.07, 2115.38, 2403.84, 3846.15
        ).map { Denomination(it, it) }

        val options = planTransferBundleOptions(fullCatalog, 2000.0)

        assertEquals(6, options.size)
        assertTrue(options.all { it.plannedUnits >= 2000.0 })
        assertTrue(options.any { it.exactMatch })
    }

    @Test fun interruptedPlanningCanBeCancelledImmediately() {
        Thread.currentThread().interrupt()
        try {
            planTransferBundleOptions(denominations, 55.0)
            throw AssertionError("Expected cancelled planning to stop")
        } catch (_: java.util.concurrent.CancellationException) {
            assertTrue(Thread.currentThread().isInterrupted)
        } finally {
            Thread.interrupted()
        }
    }

    @Test fun invalidTargetIsRejected() {
        try {
            planTransferBundleOptions(denominations, 0.0)
            throw AssertionError("Expected invalid target to be rejected")
        } catch (_: IllegalArgumentException) {
            // expected
        }
    }

    @Test fun invalidMaximumTransferCountIsRejected() {
        try {
            planTransferBundleOptions(denominations, 20.0, maxTransfers = 7)
            throw AssertionError("Expected invalid transfer count to be rejected")
        } catch (_: IllegalArgumentException) {
            // expected
        }
    }
}
