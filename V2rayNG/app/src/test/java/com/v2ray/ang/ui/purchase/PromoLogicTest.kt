package com.v2ray.ang.ui.purchase

import com.v2ray.ang.dto.CabinetActiveDiscount
import com.v2ray.ang.dto.CabinetPromoOffer
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Test

class PromoLogicTest {

    private val now = parseIsoMillis("2026-12-22T07:00:00Z")!!

    private fun offer(
        id: Long,
        percent: Int?,
        expires: String?,
        effect: String? = "percent_discount",
        active: Boolean = true,
        claimed: Boolean = false,
    ) = CabinetPromoOffer(
        id = id,
        discountPercent = percent,
        effectType = effect,
        expiresAt = expires,
        isActive = active,
        isClaimed = claimed,
    )

    @Test
    fun noOffersAndNoDiscountGiveNothing() {
        assertNull(promoState(emptyList(), null, now))
        assertNull(promoState(emptyList(), CabinetActiveDiscount(discountPercent = 0, isActive = false), now))
    }

    @Test
    fun activatedDiscountWinsOverOffers() {
        val state = promoState(
            offers = listOf(offer(1, 30, "2026-12-25T07:00:00Z")),
            active = CabinetActiveDiscount(discountPercent = 20, expiresAt = "2026-12-24T07:00:00+00:00", isActive = true),
            nowMillis = now,
        )
        assertEquals(PromoState.Active(20, parseIsoMillis("2026-12-24T07:00:00Z")!!), state)
    }

    @Test
    fun activatedDiscountWithoutExpiryNeverRunsOut() {
        val state = promoState(emptyList(), CabinetActiveDiscount(discountPercent = 10, expiresAt = null, isActive = true), now)
        assertEquals(PromoState.Active(10, Long.MAX_VALUE), state)
    }

    @Test
    fun expiredActiveDiscountFallsBackToOffers() {
        val state = promoState(
            offers = listOf(offer(5, 20, "2026-12-23T07:00:00")),
            active = CabinetActiveDiscount(discountPercent = 20, expiresAt = "2026-12-22T06:00:00Z", isActive = true),
            nowMillis = now,
        )
        // No offset from the server means UTC.
        assertEquals(PromoState.Available(5, 20, parseIsoMillis("2026-12-23T07:00:00Z")!!), state)
    }

    @Test
    fun picksTheBiggestUsableDiscountOffer() {
        val state = promoState(
            offers = listOf(
                offer(1, 10, "2026-12-23T07:00:00Z"),
                offer(2, 20, "2026-12-25T07:00:00Z"),
                offer(3, 50, "2026-12-22T06:59:00Z"), // expired
                offer(4, 40, "2026-12-25T07:00:00Z", claimed = true),
                offer(5, 40, "2026-12-25T07:00:00Z", active = false),
                offer(6, 90, "2026-12-25T07:00:00Z", effect = "test_access"),
                offer(7, null, "2026-12-25T07:00:00Z"),
                offer(8, 30, null),
                offer(9, 30, "not a date"),
            ),
            active = null,
            nowMillis = now,
        )
        assertEquals(PromoState.Available(2, 20, parseIsoMillis("2026-12-25T07:00:00Z")!!), state)
    }

    @Test
    fun discountIsRoundedLikeTheBot() {
        assertEquals(20000L, discountedKopeks(25000, 20))
        assertEquals(8000L, discountedKopeks(10000, 20))
        // 333 * 20 / 100 = 66.6 → the bot floors the discount, so the price rounds up.
        assertEquals(267L, discountedKopeks(333, 20))
        assertEquals(25000L, discountedKopeks(25000, 0))
        assertEquals(0L, discountedKopeks(25000, 150))
    }

    @Test
    fun activeDiscountReducesMonthAndLongerAndKeepsTheOldPrice() {
        val items = listOf(
            PurchaseItem(1, "Стандартный", 7, "7 дней", 10000, 0, false),
            PurchaseItem(1, "Стандартный", 30, "1 месяц", 25000, 25000, true),
        )
        val discounted = withPromoDiscount(items, PromoState.Active(20, Long.MAX_VALUE))
        // A week is below PROMO_MIN_PERIOD_DAYS: full price, like the bot charges.
        assertEquals(listOf(10000L, 20000L), discounted.map { it.priceKopeks })
        assertEquals(listOf(10000L, 25000L), discounted.map { it.originalPriceKopeks })
        assertEquals(20000L, discounted[1].pricePerMonthKopeks)
        // An offer that is not activated yet does not change prices.
        assertEquals(items, withPromoDiscount(items, PromoState.Available(1, 20, Long.MAX_VALUE)))
        assertEquals(items, withPromoDiscount(items, null))
    }

    @Test
    fun timeLeftSplitsIntoDaysHoursMinutes() {
        val in2d5h3m = now + ((2 * 24 + 5) * 60 + 3) * 60_000L
        assertEquals(TimeLeft(2, 5, 3), timeLeft(in2d5h3m, now))
        assertEquals(TimeLeft(0, 0, 0), timeLeft(now - 1, now))
    }
}
