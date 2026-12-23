package sy.sharaf.app

import org.junit.Assert.assertEquals
import org.junit.Test

class SyriatelTransferCodeTest {
    @Test fun transferUsesConfirmedTemplateWithRecipientRepeatedTwice() {
        val credentials = OperatorCredentials(serviceC = "4321")
        val code = buildSyriatelTransferCode(credentials, "0991234567", Denomination(100.0, 105.0))
        assertEquals("*150*1*4321*1*100*0991234567*0991234567*1#", code)
    }

    @Test fun giftPackageCodeIsSeparateFromTransferCode() {
        assertEquals("*1233#", SYRIATEL_GIFT_BALANCE_CODE)
    }

    @Test(expected = IllegalArgumentException::class)
    fun transferRequiresSecretC() {
        buildSyriatelTransferCode(OperatorCredentials(), "0991234567", Denomination(100.0, 105.0))
    }

    @Test(expected = IllegalArgumentException::class)
    fun transferRejectsInvalidPhone() {
        buildSyriatelTransferCode(OperatorCredentials(serviceC = "4321"), "123", Denomination(100.0, 105.0))
    }
}
