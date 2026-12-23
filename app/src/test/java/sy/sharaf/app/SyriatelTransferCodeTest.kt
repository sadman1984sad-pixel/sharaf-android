package sy.sharaf.app

import org.junit.Assert.assertEquals
import org.junit.Test

class SyriatelTransferCodeTest {
    @Test fun giftPackageCodeRemainsSeparate() {
        assertEquals("*1233#", SYRIATEL_GIFT_BALANCE_CODE)
    }

    @Test fun abiliServiceMenuCodeMatchesSuppliedFormat() {
        assertEquals("*115#", SYRIATEL_ABILI_MENU_CODE)
    }

    @Test fun unitBalanceCodeUsesConfiguredBAndCValues() {
        val code = buildSyriatelServiceCode(
            "balance",
            OperatorCredentials(serviceB = "123", serviceC = "456")
        )
        assertEquals("*150*2*123*456*1#", code)
    }

    @Test fun pinChangeCodeRepeatsNewPin() {
        val code = buildSyriatelServiceCode(
            "change_pin",
            OperatorCredentials(serviceB = "123", serviceC = "456"),
            "7890"
        )
        assertEquals("*150*4*123*456*7890*7890#", code)
    }

    @Test fun configuredSyriatelPlaceholdersAreSubstitutedIndividually() {
        val code = buildUssdCode(
            "*150*1*{C}*1*{AMOUNT}*{D}*{D}*1#",
            "0991234567",
            Denomination(100.0, 105.0),
            pin = "",
            serviceC = "4321",
            serviceD = "DISTRIBUTOR_SLOT",
            serviceE = "IGNORED_FOR_TRANSFER"
        )
        assertEquals("*150*1*4321*1*100*DISTRIBUTOR_SLOT*DISTRIBUTOR_SLOT*1#", code)
    }
}
