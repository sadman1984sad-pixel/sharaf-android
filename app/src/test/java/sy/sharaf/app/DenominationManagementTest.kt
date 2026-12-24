package sy.sharaf.app

import org.junit.Assert.assertEquals
import org.junit.Assert.assertThrows
import org.junit.Test

class DenominationManagementTest {
    private val catalog = """{"operators":{"mtn":{"name":"MTN","prefixes":["094"],"price_currency":"USD","denominations":[{"units":10,"price":1},{"units":20,"price":2}]},"syriatel":{"name":"Syriatel","prefixes":["093"],"price_currency":"SYP_NEW","denominations":[{"units":5,"price":3},{"units":15,"price":4}]}}}"""

    @Test fun editsOnlySelectedCarrierDenomination() {
        val updated = updateDenominationInCatalog(catalog, "syriatel", 5.0, "7", "3.5")
        val operators = validateCatalog(updated)
        assertEquals(listOf(7.0, 15.0), operators[OperatorType.SYRIATEL]?.denominations?.map { it.units })
        assertEquals(listOf(10.0, 20.0), operators[OperatorType.MTN]?.denominations?.map { it.units })
    }

    @Test fun deletesSelectedCarrierDenominationAndKeepsOtherCarrier() {
        val updated = deleteDenominationFromCatalog(catalog, "syriatel", 5.0)
        val operators = validateCatalog(updated)
        assertEquals(listOf(15.0), operators[OperatorType.SYRIATEL]?.denominations?.map { it.units })
        assertEquals(listOf(10.0, 20.0), operators[OperatorType.MTN]?.denominations?.map { it.units })
    }

    @Test fun refusesDeletingLastCarrierDenomination() {
        val single = """{"operators":{"syriatel":{"name":"Syriatel","prefixes":["093"],"price_currency":"SYP_NEW","denominations":[{"units":5,"price":3}]}}}"""
        assertThrows(IllegalArgumentException::class.java) {
            deleteDenominationFromCatalog(single, "syriatel", 5.0)
        }
    }

    @Test fun refusesDuplicateEditedDenomination() {
        assertThrows(IllegalArgumentException::class.java) {
            updateDenominationInCatalog(catalog, "syriatel", 5.0, "15", "3")
        }
    }
}
