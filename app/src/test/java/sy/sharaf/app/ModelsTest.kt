package sy.sharaf.app

import org.junit.Assert.assertEquals
import org.junit.Assert.assertThrows
import org.junit.Assert.assertNull
import org.junit.Test

class ModelsTest {
    private val syriatel = OperatorData(
        type = OperatorType.SYRIATEL,
        name = "سيريتل",
        prefixes = listOf("093"),
        currency = "SYP_NEW",
        denominations = listOf(Denomination(100.0, 100.0))
    )

    @Test fun syriatelLegacyUssdAmountUsesOldLiraWhileMtnRemainsUnchanged() {
        assertEquals("6250", ussdDenomination(OperatorType.SYRIATEL.key, Denomination(62.5, 65.0))!!.formatUnits())
        assertEquals("192", ussdDenomination(OperatorType.SYRIATEL.key, Denomination(1.92, 2.0))!!.formatUnits())
        assertEquals("62.5", ussdDenomination(OperatorType.MTN.key, Denomination(62.5, 65.0))!!.formatUnits())
    }

    @Test fun cleansInternationalAndArabicIndicPhoneDigits() {
        assertEquals("0941234567", cleanSyrianPhone("+963 94 123 4567"))
        assertEquals("0931234567", cleanSyrianPhone("٠٩٣١٢٣٤٥٦٧"))
        assertEquals("093123456789", cleanSyrianPhone("093123456789"))
    }

    @Test fun detectsCompanyAsSoonAsPrefixIsEntered() {
        val catalog = mapOf(OperatorType.SYRIATEL to syriatel)
        assertEquals(OperatorType.SYRIATEL, detectOperator("093", catalog))
        assertNull(detectOperator("092", catalog))
    }

    @Test fun computesProfitAndRoundsFinalPrice() {
        val settings = AppSettings(profitValue = 5.0, roundingStep = 5)
        val result = computePrice(syriatel, Denomination(100.0, 100.0), settings)
        assertEquals(100.0, result.first, 0.0001)
        assertEquals(5.0, result.second, 0.0001)
        assertEquals(105.0, result.third, 0.0001)
    }

    @Test fun carrierSpecificSellerPercentagesAreAppliedIndependently() {
        val mtn = OperatorData(OperatorType.MTN, "MTN", listOf("094"), "USD", listOf(Denomination(100.0, 1.0)))
        val settings = AppSettings(
            usdRate = 100.0,
            mtnProfitPercent = 12.0,
            syriatelProfitPercent = 3.0,
            roundingStep = 0
        )
        val mtnPrice = computePrice(mtn, Denomination(100.0, 1.0), settings)
        val syriatelPrice = computePrice(syriatel, Denomination(100.0, 100.0), settings)
        assertEquals(12.0, mtnPrice.second, 0.0001)
        assertEquals(112.0, mtnPrice.third, 0.0001)
        assertEquals(3.0, syriatelPrice.second, 0.0001)
        assertEquals(103.0, syriatelPrice.third, 0.0001)
    }

    @Test fun legacyGlobalPercentageSeedsBothCarrierMargins() {
        val settings = AppSettings(profitType = "PERCENT", profitValue = 8.0)
        assertEquals(8.0, settings.profitPercentFor("mtn"), 0.0001)
        assertEquals(8.0, settings.profitPercentFor("syriatel"), 0.0001)
    }

    @Test fun calculatesMtnUsingPercentageWithoutExchangeByDefault() {
        val mtn = OperatorData(OperatorType.MTN, "MTN", listOf("094"), "USD", listOf(Denomination(25.0, 0.21)))
        val result = computePrice(mtn, Denomination(25.0, 0.21), AppSettings(mtnProfitPercent = 20.0, roundingStep = 0))
        assertEquals(25.0, result.first, 0.0001)
        assertEquals(5.0, result.second, 0.0001)
        assertEquals(30.0, result.third, 0.0001)
    }

    @Test fun convertsMtnUsdCostOnlyWhenExchangeOptionIsEnabled() {
        val mtn = OperatorData(OperatorType.MTN, "MTN", listOf("094"), "USD", listOf(Denomination(25.0, 0.21)))
        val result = computePrice(mtn, Denomination(25.0, 0.21), AppSettings(
            usdRate = 200.0, useExchangeRate = true, mtnProfitPercent = 20.0, roundingStep = 0
        ))
        assertEquals(42.0, result.first, 0.0001)
        assertEquals(8.4, result.second, 0.0001)
        assertEquals(50.4, result.third, 0.0001)
    }

    @Test fun requiresExchangeRateOnlyWhenExplicitOptionIsEnabled() {
        val mtn = OperatorData(OperatorType.MTN, "MTN", listOf("094"), "USD", listOf(Denomination(25.0, 0.21)))
        assertThrows(IllegalArgumentException::class.java) {
            computePrice(mtn, Denomination(25.0, 0.21), AppSettings(useExchangeRate = true, usdRate = 0.0))
        }
    }

    @Test fun extractsTheBalanceValueFromCarrierReplies() {
        assertEquals(380.0, parseBalanceAmount("مسبق الدفع: 380 NSYP\\nاللاحق للدفع: 0 NSYP")!!, 0.0001)
        assertEquals(1346.49, parseBalanceAmount("إن قيمة رصيدك من هذا الحساب هو 1346.49")!!, 0.0001)
    }

    @Test fun unparseableReplyDoesNotEraseLastConfirmedBalance() {
        val previous = BalanceSnapshot("mtn", "Balance 120", 120.0, 1000L, "")
        val incoming = BalanceSnapshot("mtn", "تعذر استخراج الرصيد", null, 2000L, "لا توجد قيمة")
        val merged = mergeBalanceSnapshot(previous, incoming)
        assertEquals(120.0, merged.amount!!, 0.0001)
        assertEquals(1000L, merged.updatedAt)
        assertEquals("تعذر استخراج الرصيد", merged.responseText)
        assertEquals("لا توجد قيمة", merged.error)
    }

    @Test fun supportsAdditionalOperatorIdentity() {
        val custom = OperatorType.fromKey("alwafa", "الوفاء")
        val data = OperatorData(custom, "الوفاء", listOf("097"), "SYP_NEW", listOf(Denomination(10.0, 9.0)))
        assertEquals(custom, detectOperator("097", mapOf(custom to data)))
    }

    @Test fun suggestsOneToThreeDenominationsNearRequestedUnits() {
        val options = suggestDenominationBundles(
            listOf(Denomination(96.15, 100.0), Denomination(48.07, 50.0), Denomination(25.96, 27.0)),
            74.03
        )
        assertEquals(74.03, options.first().totalUnits, 0.001)
        assert(options.first().denominations.size in 1..3)
    }

    @Test fun literalUssdCredentialsAreReplacedWithSecurePlaceholders() {
        val result = sanitizeUssdTemplateSecrets(
            "*150*1234*5678*{PHONE}#",
            pin = "1234",
            binCode = "5678",
            distributorCode = "",
            distributorPassword = ""
        )
        assertEquals("*150*{PIN}*{BIN}*{PHONE}#", result.template)
        assertEquals(listOf("{PIN}", "{BIN}"), result.replacedPlaceholders)
        assertEquals(false, result.ambiguous)
    }

    @Test fun identicalSecretValuesAreRejectedAsAmbiguous() {
        val result = sanitizeUssdTemplateSecrets(
            "*150*1234*{PHONE}#",
            pin = "1234",
            binCode = "1234",
            distributorCode = "",
            distributorPassword = ""
        )
        assertEquals(true, result.ambiguous)
        assertEquals("*150*1234*{PHONE}#", result.template)
    }

    @Test fun ussdTemplateCanUseDistributorCredentialsAndBin() {
        val code = buildUssdCode(
            "*1*{PHONE}*{AMOUNT}*{PIN}*{BIN}*{DISTRIBUTOR}*{PASSWORD}#",
            "0931234567", Denomination(5.0, 2.0), "p", "b", "d", "w"
        )
        assertEquals("*1*0931234567*5*p*b*d*w#", code)
    }

    @Test fun carrierCredentialsRemainIndependent() {
        val settings = AppSettings(operatorCredentials = mapOf(
            "mtn" to OperatorCredentials(pin = "1111", binCode = "mtn-bin", distributorCode = "mtn-dist", distributorPassword = "mtn-pass"),
            "syriatel" to OperatorCredentials(pin = "2222", binCode = "sy-bin", distributorCode = "sy-dist", distributorPassword = "sy-pass")
        ))
        assertEquals("1111", settings.credentialsFor("mtn").pin)
        assertEquals("2222", settings.credentialsFor("syriatel").pin)
        assertEquals("", settings.credentialsFor("alwafa").pin)
    }

    @Test fun legacyCredentialsRemainAvailableBeforeMigration() {
        val settings = AppSettings(pin = "1234", binCode = "B", distributorCode = "D", distributorPassword = "P")
        assertEquals(OperatorCredentials("1234", "B", "D", "P"), settings.credentialsFor("mtn"))
    }

    @Test fun updatesOnlySelectedOperatorsUssdTemplate() {
        val initial = """{"operators":{"alwafa":{"name":"الوفاء","prefixes":["097"],"price_currency":"SYP_NEW","denominations":[{"units":10,"price":9}],"ussd_template":"*1#"}}}"""
        val updated = updateOperatorTemplate(initial, "alwafa", "*2*{PHONE}*{AMOUNT}#")
        val parsed = validateCatalog(updated)
        assertEquals("*2*{PHONE}*{AMOUNT}#", parsed.values.first().ussdTemplate)
    }

    @Test fun mtnCatalogIncludesProvidedDenominationSet() {
        val expected = listOf(10, 12, 15, 20, 25, 30, 35, 40, 50, 60, 70, 85, 100, 170, 200, 280, 360, 400, 500, 600, 750, 1000, 1500, 2000, 2500, 3000, 5000).map { it.toDouble() }
        val mtn = validateCatalog(DEFAULT_CATALOG_JSON).values.first { it.type.key == "mtn" }
        assertEquals(expected, mtn.denominations.map { it.units })
    }

    @Test fun syriatelDealerShortcutsMatchProvidedTemplates() {
        val credentials = OperatorCredentials(serviceB = "BVAL", serviceC = "CVAL", serviceD = "DVAL", serviceE = "EVAL")
        assertEquals("*150*1*CVAL*1*EVAL*DVAL*DVAL*1#", buildSyriatelServiceCode("credit", credentials))
        assertEquals("*150*2*BVAL*CVAL*1#", buildSyriatelServiceCode("balance", credentials))
        assertEquals("*150*4*BVAL*CVAL*1234*1234#", buildSyriatelServiceCode("change_pin", credentials, "1234"))
    }

    @Test fun mtnTransferTemplateExpandsToProvidedOrder() {
        val code = buildUssdCode("*150*{PIN}*{PHONE}*{AMOUNT}#", "0931234567",
            Denomination(40.0, 40.0), "2468")
        assertEquals("*150*2468*0931234567*40#", code)
    }

    @Test fun syriatelShortcutsRequireConfiguredPlaceholders() {
        assertThrows(IllegalArgumentException::class.java) {
            buildSyriatelServiceCode("balance", OperatorCredentials(serviceB = "BVAL"))
        }
    }

    @Test fun remoteDenominationMergeKeepsCustomOperators() {
        val local = """{"operators":{"mtn":{"name":"MTN","prefixes":["094"],"price_currency":"USD","denominations":[{"units":10,"price":1}]},"custom":{"name":"Custom","prefixes":["097"],"price_currency":"SYP_NEW","denominations":[{"units":5,"price":4}]}}}"""
        val remote = """{"operators":{"mtn":{"price_currency":"USD","denominations":[{"units":12,"price":2}]}}}"""
        val merged = validateCatalog(mergeRemoteDenominations(local, remote))
        assertEquals(listOf(10.0, 12.0), merged.values.first { it.type.key == "mtn" }.denominations.map { it.units })
        assertEquals("custom", merged.values.first { it.name == "Custom" }.type.key)
    }

    @Test fun remoteCatalogRefreshPreservesUserEditedPricesAndLocalDenominations() {
        val local = """{"operators":{"mtn":{"name":"MTN","prefixes":["094"],"price_currency":"USD","denominations":[{"units":10,"price":0.80},{"units":11,"price":0.90}]}}}"""
        val remote = """{"operators":{"mtn":{"price_currency":"USD","denominations":[{"units":10,"price":0.50},{"units":12,"price":0.60}]}}}"""

        val mtn = validateCatalog(mergeRemoteDenominations(local, remote)).values.first { it.type.key == "mtn" }
        assertEquals(listOf(10.0, 11.0, 12.0), mtn.denominations.map { it.units })
        assertEquals(0.80, mtn.denominations.first { it.units == 10.0 }.price, 0.0001)
        assertEquals(0.90, mtn.denominations.first { it.units == 11.0 }.price, 0.0001)
        assertEquals(0.60, mtn.denominations.first { it.units == 12.0 }.price, 0.0001)
    }

    @Test fun balanceThresholdAlertOnlyEmitsWhenEnteringLowStateOrThresholdChanges() {
        assertEquals(true, shouldEmitBalanceThresholdAlert(5.0, 10.0, false, null))
        assertEquals(false, shouldEmitBalanceThresholdAlert(5.0, 10.0, true, 10.0))
        assertEquals(true, shouldEmitBalanceThresholdAlert(5.0, 8.0, true, 10.0))
        assertEquals(false, shouldEmitBalanceThresholdAlert(12.0, 10.0, false, null))
        assertEquals(false, shouldEmitBalanceThresholdAlert(Double.NaN, 10.0, false, null))
    }

    @Test fun balanceCheckHistorySerializesManualAndAutomaticReadings() {
        val records = listOf(
            BalanceCheckRecord(2L, "mtn", 125.5, 2000L, "automatic", "Balance 125.5"),
            BalanceCheckRecord(1L, "syriatel", 40.0, 1000L, "manual", "رصيد 40")
        )
        val restored = deserializeBalanceChecks(serializeBalanceChecks(records))
        assertEquals(records, restored)
    }

    @Test fun balanceCheckHistoryRejectsUnsupportedMethodsAndCompanies() {
        val json = """[
            {"id":1,"operatorKey":"unknown","amount":2,"checkedAt":1000,"method":"manual"},
            {"id":2,"operatorKey":"mtn","amount":2,"checkedAt":1000,"method":"something"}
        ]"""
        assertEquals(emptyList<BalanceCheckRecord>(), deserializeBalanceChecks(json))
    }

    @Test fun findsCustomersByLastThreePhoneDigits() {
        val customers = listOf(
            Customer("أحمد", "0931234567"),
            Customer("محمد", "0949871234"),
            Customer("ليلى", "0995550000")
        )
        assertEquals(
            listOf("أحمد"),
            findCustomersByPhoneDigits(customers, "567").map { it.name }
        )
        assertEquals(
            listOf("محمد"),
            findCustomersByPhoneDigits(customers, "٢٣٤").map { it.name }
        )
        assertEquals(emptyList<Customer>(), findCustomersByPhoneDigits(customers, "123"))
        assertEquals(emptyList<Customer>(), findCustomersByPhoneDigits(customers, "12"))
    }

    @Test fun suffixPhoneLookupHonorsSuggestionLimitAndIgnoresFormatting() {
        val customers = listOf(
            Customer("أحمد", "+963 94 123 4567"),
            Customer("محمود", "0931239567"),
            Customer("رنا", "0991238567")
        )
        assertEquals(
            listOf("أحمد", "محمود"),
            findCustomersByPhoneDigits(customers, "567", limit = 2).map { it.name }
        )
    }

    @Test fun directDenominationLookupMatchesTypedArabicAndWesternNumbers() {
        val operator = OperatorData(
            OperatorType.MTN, "MTN", listOf("094"), "USD",
            listOf(Denomination(100.0, 0.83), Denomination(125.5, 1.04))
        )
        assertEquals(100.0, findMatchingDenomination(operator, "١٠٠")!!.units, 0.0001)
        assertEquals(125.5, findMatchingDenomination(operator, "125.5")!!.units, 0.0001)
        assertNull(findMatchingDenomination(operator, "100.01"))
        assertNull(findMatchingDenomination(operator, ""))
    }

    @Test fun manuallyAddedDenominationsAreAvailableAndSortedForCarrier() {
        val updated = addDenominationToCatalog(DEFAULT_CATALOG_JSON, "mtn", "١٢٣٤", "١.٢٥")
        val mtn = validateCatalog(updated).values.first { it.type.key == "mtn" }
        val added = mtn.denominations.first { it.units == 1234.0 }
        assertEquals(1.25, added.price, 0.0001)
        assertEquals(mtn.denominations.map { it.units }.sorted(), mtn.denominations.map { it.units })
    }

    @Test fun duplicateManualDenominationIsRejectedEvenWithArabicDigits() {
        val once = addDenominationToCatalog(DEFAULT_CATALOG_JSON, "syriatel", "777", "800")
        assertThrows(IllegalArgumentException::class.java) {
            addDenominationToCatalog(once, "syriatel", "٧٧٧", "٨٠٠")
        }
    }

    @Test fun manuallyAddedDenominationSurvivesRemoteCatalogRefresh() {
        val local = addDenominationToCatalog(DEFAULT_CATALOG_JSON, "mtn", "3333", "2.75")
        val remote = """{"operators":{"mtn":{"price_currency":"USD","denominations":[{"units":10,"price":0.09},{"units":15,"price":0.13}]}}}"""
        val merged = validateCatalog(mergeRemoteDenominations(local, remote))
        val mtn = merged.values.first { it.type.key == "mtn" }
        assertEquals(2.75, mtn.denominations.first { it.units == 3333.0 }.price, 0.0001)
        assert(mtn.denominations.any { it.units == 15.0 })
    }

    @Test fun customerDirectoryNormalizesAndDeduplicatesByPhone() {
        val customers = addOrUpdateCustomer(
            addOrUpdateCustomer(emptyList(), "أحمد", "٠٩٤١٢٣٤٥٦٧"),
            "أحمد محمد", "+963 94 123 4567"
        )
        assertEquals(1, customers.size)
        assertEquals("أحمد محمد", customers.single().name)
        assertEquals("0941234567", customers.single().phone)
        assertEquals(customers, deserializeCustomers(serializeCustomers(customers)))
    }

    @Test fun balanceParserReadsArabicAndWesternDigits() {
        assertEquals(1250.5, parseBalanceAmount("رصيدك الحالي: ١٢٥٠٫٥ ليرة")!!, 0.0001)
        assertEquals(52.75, parseBalanceAmount("Balance: 52.75 SYP")!!, 0.0001)
    }

    @Test fun csvEscapingDoublesQuotes() {
        assertEquals("\"a,\"\"b\"\"\"", csvEscape("a,\"b\""))
    }
}
