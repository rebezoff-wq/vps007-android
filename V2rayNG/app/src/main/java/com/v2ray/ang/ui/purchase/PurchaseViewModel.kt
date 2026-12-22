package com.v2ray.ang.ui.purchase

import androidx.annotation.StringRes
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.v2ray.ang.AppConfig
import com.v2ray.ang.R
import com.v2ray.ang.dto.CabinetError
import com.v2ray.ang.dto.CabinetResult
import com.v2ray.ang.handler.CabinetManager
import com.v2ray.ang.ui.account.AccountViewModel
import com.v2ray.ang.util.LogUtil
import kotlinx.coroutines.Job
import kotlinx.coroutines.async
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch

enum class PurchaseStep {
    /** Loading or showing the periods. */
    CHOOSE_PERIOD,

    /** A period is selected: pay from the balance or choose how to top up. */
    PAY,

    /** The payment page was opened; waiting for the money to reach the balance. */
    WAITING_PAYMENT,
}

data class PurchaseUiState(
    val loggedIn: Boolean = CabinetManager.isLoggedIn(),
    val loading: Boolean = false,
    /** Long operation (top-up creation, purchase); blocks the buttons. */
    val busy: Boolean = false,
    @StringRes val errorRes: Int? = null,
    val items: List<PurchaseItem> = emptyList(),
    val choices: List<PaymentChoice> = emptyList(),
    val balanceKopeks: Long = 0,
    /** [PurchaseItem.key] of the selected period. */
    val selectedKey: String? = null,
    val step: PurchaseStep = PurchaseStep.CHOOSE_PERIOD,
    /** Amount of the top-up that was opened, for the waiting screen. */
    val pendingTopUpKopeks: Long = 0,
    /** One-off: payment page to open. Cleared by [PurchaseAction.PaymentPageOpened]. */
    val openPaymentUrl: String? = null,
    /** One-off: the subscription was bought and loaded; the activity closes. */
    val completed: Boolean = false,
    /** Personal discount: offered (claim button) or activated (prices already reduced). */
    val promo: PromoState? = null,
    val promoClaiming: Boolean = false,
) {
    val selected: PurchaseItem? get() = items.firstOrNull { it.key == selectedKey }
}

sealed interface PurchaseAction {
    data object Reload : PurchaseAction
    data class Select(val key: String) : PurchaseAction
    data object Back : PurchaseAction
    data object PayFromBalance : PurchaseAction
    data class PayWith(val choiceKey: String) : PurchaseAction
    data object PaymentPageOpened : PurchaseAction
    data class PaymentPageClosed(val result: PaymentPageResult) : PurchaseAction
    data object CheckPayment : PurchaseAction
    data object DismissError : PurchaseAction
    data class ClaimPromo(val offerId: Long) : PurchaseAction
}

/**
 * In-app purchase against the Bedolaga cabinet API: the tariff is always bought from the balance
 * (`purchase-tariff`); when the balance is short, a top-up for the missing part is paid on the
 * provider page first, and the purchase runs as soon as the money arrives.
 */
class PurchaseViewModel : ViewModel() {

    private val _uiState = MutableStateFlow(PurchaseUiState())
    val uiState: StateFlow<PurchaseUiState> = _uiState.asStateFlow()

    private var waitJob: Job? = null

    /** Subscription end date before the payment: if the server already extended it, do not buy twice. */
    private var endDateBeforePayment: String? = null

    init {
        if (_uiState.value.loggedIn) load()
    }

    fun onAction(action: PurchaseAction) {
        when (action) {
            PurchaseAction.Reload -> {
                _uiState.update { it.copy(loggedIn = CabinetManager.isLoggedIn()) }
                if (_uiState.value.loggedIn) load()
            }
            is PurchaseAction.Select -> _uiState.update {
                it.copy(selectedKey = action.key, step = PurchaseStep.PAY, errorRes = null)
            }
            PurchaseAction.Back -> back()
            PurchaseAction.PayFromBalance -> _uiState.value.selected?.let { buy(it, afterTopUp = false) }
            is PurchaseAction.PayWith -> payWith(action.choiceKey)
            PurchaseAction.PaymentPageOpened -> _uiState.update { it.copy(openPaymentUrl = null) }
            is PurchaseAction.PaymentPageClosed -> onPaymentPageClosed(action.result)
            PurchaseAction.CheckPayment -> waitForPayment(quick = true)
            PurchaseAction.DismissError -> _uiState.update { it.copy(errorRes = null) }
            is PurchaseAction.ClaimPromo -> claimPromo(action.offerId)
        }
    }

    private fun load() {
        viewModelScope.launch {
            _uiState.update { it.copy(loading = true, errorRes = null) }
            val optionsCall = async { CabinetManager.getPurchaseOptions() }
            val methodsCall = async { CabinetManager.getPaymentMethods() }
            val promoCall = async { loadPromoState() }
            val options = optionsCall.await()
            val methods = methodsCall.await()
            val promo = promoCall.await()
            when (options) {
                is CabinetResult.Success -> _uiState.update { state ->
                    val items = withPromoDiscount(purchaseItems(options.value), promo)
                    state.copy(
                        loading = false,
                        items = items,
                        promo = promo,
                        balanceKopeks = options.value.balanceKopeks,
                        choices = (methods as? CabinetResult.Success)?.value?.let { paymentChoices(it) } ?: state.choices,
                        // Keep the selection if it still exists after a reload.
                        selectedKey = state.selectedKey?.takeIf { key -> items.any { it.key == key } },
                        errorRes = when {
                            items.isEmpty() -> R.string.purchase_error_no_tariffs
                            methods is CabinetResult.Failure -> AccountViewModel.errorText(methods.error)
                            else -> null
                        },
                    )
                }
                is CabinetResult.Failure -> fail(options.error)
                CabinetResult.Pending -> fail(CabinetError.SERVER)
            }
        }
    }

    /** Offered or activated personal discount; null when there is none or it failed to load. */
    private suspend fun loadPromoState(): PromoState? {
        val offers = CabinetManager.getPromoOffers()
        val active = CabinetManager.getActiveDiscount()
        if (offers is CabinetResult.Failure || active is CabinetResult.Failure) {
            LogUtil.w(AppConfig.TAG, "Purchase: promo state not loaded (offers=$offers, active=$active)")
        }
        return promoState(
            offers = (offers as? CabinetResult.Success)?.value.orEmpty(),
            active = (active as? CabinetResult.Success)?.value,
            nowMillis = System.currentTimeMillis(),
        )
    }

    /** «Получить скидку» on the renewal screen; prices reload with the discount applied. */
    private fun claimPromo(offerId: Long) {
        if (_uiState.value.promoClaiming) return
        viewModelScope.launch {
            _uiState.update { it.copy(promoClaiming = true, errorRes = null) }
            val r = CabinetManager.claimPromoOffer(offerId)
            if (r is CabinetResult.Failure) {
                LogUtil.w(AppConfig.TAG, "Purchase: claim of offer $offerId failed: ${r.error}")
                _uiState.update { it.copy(errorRes = purchaseErrorText(r.error)) }
            }
            _uiState.update { it.copy(promoClaiming = false) }
            load()
        }
    }

    private fun back() {
        waitJob?.cancel()
        _uiState.update {
            when (it.step) {
                PurchaseStep.WAITING_PAYMENT -> it.copy(step = PurchaseStep.PAY, busy = false)
                else -> it.copy(step = PurchaseStep.CHOOSE_PERIOD, selectedKey = null, busy = false)
            }
        }
    }

    private fun payWith(choiceKey: String) {
        val state = _uiState.value
        val item = state.selected ?: return
        val choice = state.choices.firstOrNull { it.key == choiceKey } ?: return
        val amount = topUpAmountKopeks(item.priceKopeks, state.balanceKopeks, choice.minKopeks, choice.maxKopeks)
        if (amount == null) {
            _uiState.update { it.copy(errorRes = R.string.purchase_error_amount_limit) }
            return
        }
        if (amount == 0L) {
            buy(item, afterTopUp = false)
            return
        }
        viewModelScope.launch {
            _uiState.update { it.copy(busy = true, errorRes = null) }
            endDateBeforePayment = (CabinetManager.getSubscriptionEndDate() as? CabinetResult.Success)?.value
            when (val r = CabinetManager.createTopUp(amount, choice.methodId, choice.optionId)) {
                is CabinetResult.Success -> _uiState.update {
                    it.copy(
                        busy = false,
                        step = PurchaseStep.WAITING_PAYMENT,
                        pendingTopUpKopeks = r.value.amountKopeks.takeIf { a -> a > 0 } ?: amount,
                        openPaymentUrl = r.value.paymentUrl,
                    )
                }
                is CabinetResult.Failure -> fail(r.error)
                CabinetResult.Pending -> fail(CabinetError.SERVER)
            }
        }
    }

    private fun onPaymentPageClosed(result: PaymentPageResult) {
        if (_uiState.value.step != PurchaseStep.WAITING_PAYMENT) return
        if (result == PaymentPageResult.FAILED) {
            waitJob?.cancel()
            _uiState.update {
                it.copy(step = PurchaseStep.PAY, busy = false, errorRes = R.string.purchase_error_payment_failed)
            }
            return
        }
        waitForPayment(quick = false)
    }

    /**
     * Polls the balance until the top-up arrives (the provider calls the bot webhook), then buys.
     * [quick] is the manual «check» button: one look instead of a long wait.
     */
    private fun waitForPayment(quick: Boolean) {
        val item = _uiState.value.selected ?: return
        waitJob?.cancel()
        waitJob = viewModelScope.launch {
            _uiState.update { it.copy(busy = true, errorRes = null) }
            val attempts = if (quick) 1 else WAIT_ATTEMPTS
            repeat(attempts) { attempt ->
                if (attempt > 0) delay(WAIT_INTERVAL_MS)
                // The bot may buy the saved cart itself after the top-up (AUTO_PURCHASE_AFTER_TOPUP).
                val endDate = (CabinetManager.getSubscriptionEndDate() as? CabinetResult.Success)?.value
                if (endDate != null && endDate != endDateBeforePayment) {
                    finishWithSync()
                    return@launch
                }
                when (val r = CabinetManager.getBalanceKopeks()) {
                    is CabinetResult.Success -> {
                        _uiState.update { it.copy(balanceKopeks = r.value) }
                        if (r.value >= item.priceKopeks) {
                            buy(item, afterTopUp = true)
                            return@launch
                        }
                    }
                    is CabinetResult.Failure -> if (r.error == CabinetError.NOT_LOGGED_IN) {
                        fail(r.error)
                        return@launch
                    }
                    CabinetResult.Pending -> Unit
                }
            }
            _uiState.update { it.copy(busy = false, errorRes = R.string.purchase_payment_not_arrived) }
        }
    }

    private fun buy(item: PurchaseItem, afterTopUp: Boolean) {
        viewModelScope.launch {
            _uiState.update { it.copy(busy = true, errorRes = null) }
            when (val r = CabinetManager.purchaseTariff(item.tariffId, item.days)) {
                is CabinetResult.Success -> finishWithSync()
                is CabinetResult.Failure -> {
                    LogUtil.w(AppConfig.TAG, "Purchase: tariff ${item.tariffId}/${item.days}d failed: ${r.error}")
                    if (r.error == CabinetError.INSUFFICIENT_BALANCE && !afterTopUp) {
                        // Balance changed since loading: refresh and let the user top up.
                        load()
                        _uiState.update { it.copy(busy = false, step = PurchaseStep.PAY) }
                    } else {
                        fail(r.error)
                    }
                }
                CabinetResult.Pending -> fail(CabinetError.SERVER)
            }
        }
    }

    private suspend fun finishWithSync() {
        when (val r = CabinetManager.syncSubscription()) {
            is CabinetResult.Success -> _uiState.update { it.copy(busy = false, completed = true) }
            // Bought, but the server list did not load now; it will on the next background update.
            is CabinetResult.Failure -> {
                LogUtil.w(AppConfig.TAG, "Purchase: bought, but sync failed: ${r.error}")
                _uiState.update { it.copy(busy = false, completed = true) }
            }
            CabinetResult.Pending -> _uiState.update { it.copy(busy = false, completed = true) }
        }
    }

    private fun fail(error: CabinetError) {
        _uiState.update {
            it.copy(
                loading = false,
                busy = false,
                loggedIn = if (error == CabinetError.NOT_LOGGED_IN) false else it.loggedIn,
                errorRes = purchaseErrorText(error),
            )
        }
    }

    companion object {
        private const val WAIT_INTERVAL_MS = 3000L

        /** About three minutes: SBP is usually instant, cards can take longer. */
        private const val WAIT_ATTEMPTS = 60

        @StringRes
        fun purchaseErrorText(error: CabinetError): Int = when (error) {
            CabinetError.PURCHASE_FAILED -> R.string.purchase_error_purchase
            CabinetError.PAYMENT_FAILED -> R.string.purchase_error_topup
            CabinetError.INSUFFICIENT_BALANCE -> R.string.purchase_error_balance
            CabinetError.NOT_LOGGED_IN -> R.string.purchase_login_needed
            else -> AccountViewModel.errorText(error)
        }
    }
}
