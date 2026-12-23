package sy.sharaf.app

import org.junit.Assert.assertEquals
import org.junit.Test

class SyriatelTransferCodeTest {
    @Test fun giftPackageCodeRemainsSeparate() {
        assertEquals("*1233#", SYRIATEL_GIFT_BALANCE_CODE)
    }

    @Test fun configuredSyriatelPlaceholdersAreSubstitutedIndividually() {
        val code = buildUssdCode(
            "*150*1*{C}*1*{E}*{D}*{D}*1#",
            "0991234567",
            Denomination(100.0, 105.0),
            pin = "",
            serviceC = "4321",
            serviceD = "DISTRIBUTOR_SLOT",
            serviceE = "100"
        )
        assertEquals("*150*1*4321*1*100*DISTRIBUTOR_SLOT*DISTRIBUTOR_SLOT*1#", code)
    }
}
