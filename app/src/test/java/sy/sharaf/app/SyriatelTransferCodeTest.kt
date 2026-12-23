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


    @Test fun selectingSavedCustomerSuggestionReturnsOnlyItsSyrianPhone() {
        assertEquals("0994231244", customerSuggestionPhone("0994231244  •  عبدالرحمن شرف"))
    }

    @Test fun transferTemplateUsesCustomerPhoneTwiceAndAmountOnce() {
        val code = buildUssdCode(
            "*150*1*{C}*1*{AMOUNT}*{PHONE}*{PHONE}#",
            "0991234567",
            Denomination(100.0, 105.0),
            pin = "",
            serviceC = "4321"
        )
        assertEquals("*150*1*4321*1*100*0991234567*0991234567#", code)
    }
}
