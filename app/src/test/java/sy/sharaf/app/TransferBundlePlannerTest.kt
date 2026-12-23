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

    @Test fun planNeverUsesMoreThanThreeTransfers() {
        val plan = planTransferBundle(listOf(Denomination(1.0, 1.0), Denomination(2.0, 2.0)), 5.0)
        assertTrue(plan.exactMatch)
        assertEquals(3, plan.denominations.size)
        assertEquals(5.0, plan.plannedUnits, 0.0001)
    }

    @Test fun requestRequiringFourTransfersIsRejected() {
        try {
            planTransferBundle(listOf(Denomination(1.0, 1.0)), 4.0)
            throw AssertionError("Expected four-step plan to be rejected")
        } catch (_: IllegalArgumentException) {
            // expected
        }
    }

    @Test fun invalidTargetIsRejected() {
        try {
            planTransferBundle(denominations, 0.0)
            throw AssertionError("Expected invalid target to be rejected")
        } catch (_: IllegalArgumentException) {
            // expected
        }
    }
}
