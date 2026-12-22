package com.v2ray.ang.ui.purchase

import com.v2ray.ang.dto.CabinetActiveDiscount
import com.v2ray.ang.dto.CabinetPromoOffer
import java.time.Instant
import java.time.LocalDateTime
import java.time.OffsetDateTime
import java.time.ZoneOffset

/**
 * Personal renewal discount shown on the home and renewal screens. Pure rules (no Android types)
 * so they are covered by JVM tests.
 */
sealed interface PromoState {
    val percent: Int
    val expiresAtMillis: Long

    /** The bot offered a discount that is not activated yet: show «Получить скидку». */
    data class Available(val offerId: Long, override val percent: Int, override val expiresAtMillis: Long) : PromoState

    /** The discount is activated; the server subtracts it from the next purchase. */
    data class Active(override val percent: Int, override val expiresAtMillis: Long) : PromoState
}

private const val PERCENT_DISCOUNT = "percent_discount"

/**
 * Shortest period the personal discount applies to. Must match the VPS 007 patch of the bot
 * (promo_min_30_days.py): shorter periods are charged in full and keep the discount for later.
 */
const val PROMO_MIN_PERIOD_DAYS = 30

/**
 * An activated discount wins; otherwise the most generous unclaimed percent offer that has not
 * expired. Test-access and other non-discount offers are left to the bot and the cabinet.
 */
fun promoState(offers: List<CabinetPromoOffer>, active: CabinetActiveDiscount?, nowMillis: Long): PromoState? {
    if (active != null && active.isActive && active.discountPercent > 0) {
        // No expiry from the server means the discount waits until the next purchase.
        val expires = active.expiresAt?.let(::parseIsoMillis) ?: Long.MAX_VALUE
        if (expires > nowMillis) return PromoState.Active(active.discountPercent.coerceAtMost(100), expires)
    }
    return offers
        .asSequence()
        .filter { it.isActive && !it.isClaimed && it.id > 0 }
        .filter { (it.effectType ?: PERCENT_DISCOUNT).equals(PERCENT_DISCOUNT, ignoreCase = true) }
        .mapNotNull { offer ->
            val percent = offer.discountPercent ?: return@mapNotNull null
            val expires = offer.expiresAt?.let(::parseIsoMillis) ?: return@mapNotNull null
            if (percent <= 0 || expires <= nowMillis) null
            else PromoState.Available(offer.id, percent.coerceAtMost(100), expires)
        }
        .maxWithOrNull(compareBy<PromoState.Available> { it.percent }.thenBy { it.expiresAtMillis })
}

/** Price after a percent discount, rounded the way the bot does (the discount is floored). */
fun discountedKopeks(priceKopeks: Long, percent: Int): Long {
    val p = percent.coerceIn(0, 100)
    return priceKopeks - priceKopeks * p / 100
}

/** Whole days, hours and minutes left, for «ещё 2 д 5 ч». Zero when already past. */
data class TimeLeft(val days: Long, val hours: Long, val minutes: Long)

fun timeLeft(expiresAtMillis: Long, nowMillis: Long): TimeLeft {
    val totalMinutes = ((expiresAtMillis - nowMillis) / 60_000).coerceAtLeast(0)
    return TimeLeft(totalMinutes / (24 * 60), totalMinutes / 60 % 24, totalMinutes % 60)
}

/** ISO-8601 from the bot, with or without an offset (no offset means UTC). */
internal fun parseIsoMillis(iso: String): Long? {
    val value = iso.trim()
    if (value.isEmpty()) return null
    return runCatching { OffsetDateTime.parse(value).toInstant().toEpochMilli() }.getOrNull()
        ?: runCatching { Instant.parse(value).toEpochMilli() }.getOrNull()
        ?: runCatching { LocalDateTime.parse(value).toInstant(ZoneOffset.UTC).toEpochMilli() }.getOrNull()
}
