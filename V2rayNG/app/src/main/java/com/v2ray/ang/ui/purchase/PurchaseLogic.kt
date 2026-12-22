package com.v2ray.ang.ui.purchase

import com.v2ray.ang.dto.CabinetPaymentMethod
import com.v2ray.ang.dto.CabinetPurchaseOptions
import java.net.URI

/**
 * Pure purchase rules (no Android types) so they are covered by JVM tests.
 */

/** One buyable period of a tariff, identified by tariff id + days. */
data class PurchaseItem(
    val tariffId: Long,
    val tariffName: String,
    val days: Int,
    val label: String,
    val priceKopeks: Long,
    val pricePerMonthKopeks: Long,
    val highlighted: Boolean,
    /** Price before the personal discount; equals [priceKopeks] without one. */
    val originalPriceKopeks: Long = priceKopeks,
) {
    val key: String get() = "$tariffId:$days"
}

/** A way to top up: a payment method, optionally narrowed to a sub-option (Platega «2» = СБП). */
data class PaymentChoice(
    val methodId: String,
    val optionId: String?,
    val title: String,
    val description: String?,
    val minKopeks: Long,
    val maxKopeks: Long,
) {
    val key: String get() = "$methodId:${optionId.orEmpty()}"
}

/** Methods with their own flows (Telegram Stars invoice) are not top-ups through a payment page. */
private val UNSUPPORTED_METHODS = setOf("telegram_stars", "stars")

/**
 * Buyable periods of the active tariffs, current tariff first, then by days. Daily tariffs and
 * periods without a price are skipped: they are not sold for a fixed term.
 */
fun purchaseItems(options: CabinetPurchaseOptions): List<PurchaseItem> =
    options.tariffs
        .filter { it.isAvailable && !it.isDaily }
        .sortedByDescending { it.isCurrent || it.id == options.currentTariffId }
        .flatMap { tariff ->
            tariff.periods
                .filter { it.days > 0 && it.priceKopeks > 0 }
                .sortedBy { it.days }
                .map { p ->
                    PurchaseItem(
                        tariffId = tariff.id,
                        tariffName = tariff.name,
                        days = p.days,
                        label = p.label?.takeIf { it.isNotBlank() } ?: "${p.days}",
                        priceKopeks = p.priceKopeks,
                        pricePerMonthKopeks = p.pricePerMonthKopeks,
                        highlighted = p.isHighlighted,
                    )
                }
        }

/** Flattens payment methods into choices; a method with sub-options gives one choice per option. */
fun paymentChoices(methods: List<CabinetPaymentMethod>): List<PaymentChoice> =
    methods
        .filter { it.isAvailable && it.id.isNotBlank() && it.id.lowercase() !in UNSUPPORTED_METHODS }
        .flatMap { m ->
            val options = m.options.orEmpty().filter { it.id.isNotBlank() }
            if (options.isEmpty()) {
                listOf(PaymentChoice(m.id, null, m.name.ifBlank { m.id }, m.description, m.minAmountKopeks, m.maxAmountKopeks))
            } else {
                options.map { o ->
                    PaymentChoice(
                        methodId = m.id,
                        optionId = o.id,
                        title = o.name.ifBlank { m.name },
                        description = o.description?.takeIf { it.isNotBlank() },
                        minKopeks = m.minAmountKopeks,
                        maxKopeks = m.maxAmountKopeks,
                    )
                }
            }
        }

/**
 * How much to top up so the balance covers [priceKopeks]: the missing part, raised to the
 * method minimum and to whole rubles. 0 when the balance is enough; null when the amount is above
 * the method maximum (the period cannot be paid with this method in one payment).
 */
fun topUpAmountKopeks(priceKopeks: Long, balanceKopeks: Long, minKopeks: Long, maxKopeks: Long): Long? {
    val missing = priceKopeks - balanceKopeks
    if (missing <= 0) return 0
    val wholeRubles = (missing + 99) / 100 * 100
    val amount = maxOf(wholeRubles, minKopeks)
    if (maxKopeks in 1 until amount) return null
    return amount
}

/** Result of the payment page, read from the cabinet return URL the provider redirects to. */
enum class PaymentPageResult { SUCCESS, FAILED, CLOSED }

/**
 * The bot sends the provider `<cabinet>/balance/top-up/result?method=…&status=success|failed` as
 * return URL (bot `app/cabinet/routes/balance.py`). Returns null for any other URL.
 */
fun paymentReturnResult(url: String, cabinetHost: String): PaymentPageResult? {
    val uri = runCatching { URI(url) }.getOrNull() ?: return null
    if (!uri.host.equals(cabinetHost, ignoreCase = true)) return null
    if (uri.path?.trimEnd('/') != "/balance/top-up/result") return null
    val status = uri.rawQuery.orEmpty().split('&')
        .map { it.split('=', limit = 2) }
        .firstOrNull { it.firstOrNull() == "status" }
        ?.getOrNull(1)
    return when (status?.lowercase()) {
        "success" -> PaymentPageResult.SUCCESS
        "failed", "fail", "error" -> PaymentPageResult.FAILED
        else -> PaymentPageResult.CLOSED
    }
}

/** «1 200 ₽» / «250,50 ₽» for kopeks. */
fun formatRublesKopeks(kopeks: Long): String {
    val rub = kopeks / 100
    val kop = kopeks % 100
    val grouped = rub.toString().reversed().chunked(3).joinToString(" ").reversed()
    return if (kop == 0L) "$grouped ₽" else "$grouped,${kop.toString().padStart(2, '0')} ₽"
}

/**
 * Applies an activated personal discount to periods of [PROMO_MIN_PERIOD_DAYS] or longer, as the
 * server does at purchase; shorter periods keep the full price.
 */
fun withPromoDiscount(items: List<PurchaseItem>, promo: PromoState?): List<PurchaseItem> {
    if (promo !is PromoState.Active) return items
    return items.map {
        if (it.days < PROMO_MIN_PERIOD_DAYS) return@map it
        it.copy(
            priceKopeks = discountedKopeks(it.originalPriceKopeks, promo.percent),
            pricePerMonthKopeks = discountedKopeks(it.pricePerMonthKopeks, promo.percent),
        )
    }
}
