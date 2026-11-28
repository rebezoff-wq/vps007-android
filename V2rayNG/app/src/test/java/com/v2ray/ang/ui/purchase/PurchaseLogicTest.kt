package com.v2ray.ang.ui.purchase

import com.v2ray.ang.dto.CabinetPaymentMethod
import com.v2ray.ang.dto.CabinetPaymentOption
import com.v2ray.ang.dto.CabinetPurchaseOptions
import com.v2ray.ang.dto.CabinetTariff
import com.v2ray.ang.dto.CabinetTariffPeriod
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

class PurchaseLogicTest {

    @Test
    fun itemsSkipInactiveDailyAndFreePeriodsAndPutCurrentTariffFirst() {
        val options = CabinetPurchaseOptions(
            currentTariffId = 2,
            tariffs = listOf(
                CabinetTariff(id = 1, name = "Other", periods = listOf(CabinetTariffPeriod(days = 30, priceKopeks = 50000))),
                CabinetTariff(
                    id = 2, name = "Стандартный",
                    periods = listOf(
                        CabinetTariffPeriod(days = 30, priceKopeks = 25000),
                        CabinetTariffPeriod(days = 7, priceKopeks = 10000, label = "7 дней"),
                        CabinetTariffPeriod(days = 90, priceKopeks = 0),
                    ),
                ),
                CabinetTariff(id = 3, name = "Off", isAvailable = false, periods = listOf(CabinetTariffPeriod(days = 30, priceKopeks = 1))),
                CabinetTariff(id = 4, name = "Daily", isDaily = true, periods = listOf(CabinetTariffPeriod(days = 1, priceKopeks = 1))),
            ),
        )
        val items = purchaseItems(options)
        assertEquals(listOf("2:7", "2:30", "1:30"), items.map { it.key })
        assertEquals("7 дней", items.first().label)
        assertEquals("30", items[1].label) // no label from server: days
    }

    @Test
    fun itemsEmptyWithoutTariffs() {
        assertTrue(purchaseItems(CabinetPurchaseOptions()).isEmpty())
    }

    @Test
    fun choicesExpandOptionsAndDropStarsAndUnavailable() {
        val choices = paymentChoices(
            listOf(
                CabinetPaymentMethod(
                    id = "platega", name = "Platega", minAmountKopeks = 10000, maxAmountKopeks = 1000000,
                    options = listOf(CabinetPaymentOption("2", "СБП"), CabinetPaymentOption("11", "Карта", "Банковская карта")),
                ),
                CabinetPaymentMethod(id = "telegram_stars", name = "Stars"),
                CabinetPaymentMethod(id = "yookassa", name = "ЮKassa", isAvailable = false),
                CabinetPaymentMethod(id = "cryptobot", name = "Crypto"),
            )
        )
        assertEquals(listOf("platega:2", "platega:11", "cryptobot:"), choices.map { it.key })
        assertEquals(10000, choices[0].minKopeks)
        assertEquals("Банковская карта", choices[1].description)
        assertNull(choices[2].optionId)
    }

    @Test
    fun topUpCoversMissingPartRaisedToMinimumAndWholeRubles() {
        assertEquals(0L, topUpAmountKopeks(25000, 25000, 10000, 0))
        assertEquals(0L, topUpAmountKopeks(25000, 30000, 10000, 0))
        // 250 ₽ with 200 ₽ on balance: 50 ₽ missing, but the minimum is 100 ₽.
        assertEquals(10000L, topUpAmountKopeks(25000, 20000, 10000, 1000000))
        // 250 ₽ with 0,50 ₽: 249,50 ₽ rounded up to 250 ₽.
        assertEquals(25000L, topUpAmountKopeks(25000, 50, 10000, 1000000))
        assertEquals(216000L, topUpAmountKopeks(216000, 0, 10000, 1000000))
    }

    @Test
    fun topUpAboveMethodMaximumIsNotPossible() {
        assertNull(topUpAmountKopeks(1500000, 0, 10000, 1000000))
        // max 0 means no limit
        assertEquals(1500000L, topUpAmountKopeks(1500000, 0, 10000, 0))
    }

    @Test
    fun returnUrlIsRecognisedOnlyOnCabinetHost() {
        val host = "fi.club-007.com"
        assertEquals(
            PaymentPageResult.SUCCESS,
            paymentReturnResult("https://fi.club-007.com/balance/top-up/result?method=platega&status=success", host),
        )
        assertEquals(
            PaymentPageResult.FAILED,
            paymentReturnResult("https://fi.club-007.com/balance/top-up/result?method=platega&status=failed", host),
        )
        assertEquals(PaymentPageResult.CLOSED, paymentReturnResult("https://fi.club-007.com/balance/top-up/result/", host))
        assertNull(paymentReturnResult("https://pay.platega.io/balance/top-up/result?status=success", host))
        assertNull(paymentReturnResult("https://fi.club-007.com/balance", host))
        assertNull(paymentReturnResult("not a url %%", host))
    }

    @Test
    fun formatsRubles() {
        assertEquals("250 ₽", formatRublesKopeks(25000))
        assertEquals("1 200 ₽", formatRublesKopeks(120000))
        assertEquals("0,50 ₽", formatRublesKopeks(50))
    }
}
