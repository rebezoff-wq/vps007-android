package com.v2ray.ang.ui.purchase

import android.content.Context
import android.content.Intent
import android.widget.Toast
import androidx.activity.compose.BackHandler
import androidx.activity.result.contract.ActivityResultContracts
import androidx.activity.viewModels
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Button
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextDecoration
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.v2ray.ang.R
import com.v2ray.ang.ui.account.AccountActivity
import com.v2ray.ang.ui.base.BaseComponentActivity
import com.v2ray.ang.ui.compose.AppTopBar
import com.v2ray.ang.ui.compose.NavigationBarsSpacer
import com.v2ray.ang.ui.compose.Vps007Colors

/**
 * «Продлить»: choose a period and pay without leaving the app. Returns RESULT_OK after a purchase
 * so the main screen reloads the server list.
 */
class PurchaseActivity : BaseComponentActivity() {

    private val viewModel: PurchaseViewModel by viewModels()

    private val paymentLauncher = registerForActivityResult(ActivityResultContracts.StartActivityForResult()) {
        viewModel.onAction(PurchaseAction.PaymentPageClosed(PaymentWebActivity.parseResult(it.data)))
    }

    private val loginLauncher = registerForActivityResult(ActivityResultContracts.StartActivityForResult()) {
        viewModel.onAction(PurchaseAction.Reload)
    }

    @Composable
    override fun ScreenContent() {
        val state by viewModel.uiState.collectAsStateWithLifecycle()

        LaunchedEffect(state.openPaymentUrl) {
            state.openPaymentUrl?.let {
                paymentLauncher.launch(PaymentWebActivity.intent(this@PurchaseActivity, it))
                viewModel.onAction(PurchaseAction.PaymentPageOpened)
            }
        }
        LaunchedEffect(state.completed) {
            if (state.completed) {
                Toast.makeText(this@PurchaseActivity, R.string.purchase_done, Toast.LENGTH_LONG).show()
                setResult(RESULT_OK)
                finish()
            }
        }
        BackHandler(enabled = state.step != PurchaseStep.CHOOSE_PERIOD) { viewModel.onAction(PurchaseAction.Back) }

        PurchaseScreen(
            state = state,
            onAction = viewModel::onAction,
            onLogin = { loginLauncher.launch(AccountActivity.intent(this)) },
            onBackClick = {
                if (state.step == PurchaseStep.CHOOSE_PERIOD) finish() else viewModel.onAction(PurchaseAction.Back)
            },
        )
    }

    companion object {
        fun intent(context: Context) = Intent(context, PurchaseActivity::class.java)
    }
}

@Composable
private fun PurchaseScreen(
    state: PurchaseUiState,
    onAction: (PurchaseAction) -> Unit,
    onLogin: () -> Unit,
    onBackClick: () -> Unit,
) {
    Scaffold(
        contentWindowInsets = WindowInsets(0),
        topBar = {
            AppTopBar(
                title = stringResource(R.string.purchase_title),
                onBackClick = onBackClick,
                isLoading = state.loading || state.busy,
            )
        }
    ) { innerPadding ->
        Column(
            modifier = Modifier
                .fillMaxSize()
                .padding(innerPadding)
                .verticalScroll(rememberScrollState())
                .padding(horizontal = 16.dp, vertical = 12.dp),
            verticalArrangement = Arrangement.spacedBy(10.dp),
        ) {
            state.errorRes?.let { res ->
                ErrorBox(stringResource(res)) { onAction(PurchaseAction.DismissError) }
            }
            when {
                !state.loggedIn -> LoginNeeded(onLogin)
                state.step == PurchaseStep.CHOOSE_PERIOD -> PeriodList(state, onAction)
                state.step == PurchaseStep.PAY -> PayContent(state, onAction)
                else -> WaitingContent(state, onAction)
            }
            NavigationBarsSpacer()
        }
    }
}

@Composable
private fun LoginNeeded(onLogin: () -> Unit) {
    Text(stringResource(R.string.purchase_login_needed), color = Vps007Colors.Text2)
    Button(onClick = onLogin, modifier = Modifier.fillMaxWidth()) {
        Text(stringResource(R.string.purchase_login))
    }
}

@Composable
private fun BalanceLine(balanceKopeks: Long) {
    if (balanceKopeks > 0) {
        Text(
            text = stringResource(R.string.purchase_balance, formatRublesKopeks(balanceKopeks)),
            color = Vps007Colors.Muted,
            fontSize = 13.sp,
        )
    }
}

@Composable
private fun PeriodList(state: PurchaseUiState, onAction: (PurchaseAction) -> Unit) {
    state.promo?.let { PromoBanner(it, claiming = state.promoClaiming, busy = state.busy, onAction = onAction) }
    Text(stringResource(R.string.purchase_choose_period), color = Vps007Colors.Text, fontSize = 18.sp, fontWeight = FontWeight.Bold)
    BalanceLine(state.balanceKopeks)
    val showTariffName = state.items.map { it.tariffId }.distinct().size > 1
    state.items.forEach { item ->
        PeriodRow(item, showTariffName, enabled = !state.busy) { onAction(PurchaseAction.Select(item.key)) }
    }
    if (!state.loading && state.items.isEmpty()) {
        TextButton(onClick = { onAction(PurchaseAction.Reload) }) { Text(stringResource(R.string.support_refresh)) }
    }
    Text(stringResource(R.string.purchase_hint), color = Vps007Colors.Muted, fontSize = 12.sp)
}

@Composable
private fun PeriodRow(item: PurchaseItem, showTariffName: Boolean, enabled: Boolean, onClick: () -> Unit) {
    val border = if (item.highlighted) Vps007Colors.Gold.copy(alpha = 0.7f) else Vps007Colors.Line
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .background(Vps007Colors.Surface, RoundedCornerShape(14.dp))
            .border(1.dp, border, RoundedCornerShape(14.dp))
            .clickable(enabled = enabled, role = Role.Button, onClick = onClick)
            .padding(horizontal = 16.dp, vertical = 14.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Column(Modifier.weight(1f)) {
            Text(item.label, color = Vps007Colors.Text, fontWeight = FontWeight.SemiBold, fontSize = 16.sp)
            val sub = listOfNotNull(
                item.tariffName.takeIf { showTariffName && it.isNotBlank() },
                item.pricePerMonthKopeks.takeIf { item.days > 31 && it > 0 }
                    ?.let { stringResource(R.string.purchase_per_month, formatRublesKopeks(it)) },
            )
            if (sub.isNotEmpty()) Text(sub.joinToString(" · "), color = Vps007Colors.Muted, fontSize = 12.sp)
        }
        Column(horizontalAlignment = Alignment.End) {
            OldPrice(item)
            Text(formatRublesKopeks(item.priceKopeks), color = Vps007Colors.Gold, fontWeight = FontWeight.Bold, fontSize = 17.sp)
        }
    }
}

/** Crossed-out price before the personal discount; nothing without one. */
@Composable
private fun OldPrice(item: PurchaseItem) {
    if (item.originalPriceKopeks > item.priceKopeks) {
        Text(
            text = formatRublesKopeks(item.originalPriceKopeks),
            color = Vps007Colors.Muted,
            fontSize = 12.sp,
            textDecoration = TextDecoration.LineThrough,
        )
    }
}

/**
 * The bot's personal discount: offered → «Получить скидку» (prices reload with it), activated →
 * a note that the prices below already include it.
 */
@Composable
private fun PromoBanner(promo: PromoState, claiming: Boolean, busy: Boolean, onAction: (PurchaseAction) -> Unit) {
    Column(
        modifier = Modifier
            .fillMaxWidth()
            .background(Vps007Colors.Gold.copy(alpha = 0.12f), RoundedCornerShape(14.dp))
            .border(1.dp, Vps007Colors.Gold.copy(alpha = 0.8f), RoundedCornerShape(14.dp))
            .padding(14.dp),
        verticalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        when (promo) {
            is PromoState.Available -> {
                Text(stringResource(R.string.promo_offer_title, promo.percent), color = Vps007Colors.Gold, fontWeight = FontWeight.Bold, fontSize = 16.sp)
                Text(stringResource(R.string.promo_offer_text), color = Vps007Colors.Text2, fontSize = 13.sp)
                Text(stringResource(R.string.promo_min_period), color = Vps007Colors.Text2, fontSize = 12.sp)
                Button(
                    onClick = { onAction(PurchaseAction.ClaimPromo(promo.offerId)) },
                    enabled = !claiming && !busy,
                    modifier = Modifier.fillMaxWidth(),
                ) {
                    Text(stringResource(if (claiming) R.string.promo_claiming else R.string.promo_offer_button))
                }
            }
            is PromoState.Active -> {
                Text(stringResource(R.string.promo_active_title, promo.percent), color = Vps007Colors.Gold, fontWeight = FontWeight.Bold, fontSize = 16.sp)
                Text(stringResource(R.string.promo_prices_include), color = Vps007Colors.Text2, fontSize = 13.sp)
                Text(stringResource(R.string.promo_min_period), color = Vps007Colors.Text2, fontSize = 12.sp)
            }
        }
    }
}

@Composable
private fun SelectedSummary(item: PurchaseItem) {
    Column(
        modifier = Modifier
            .fillMaxWidth()
            .background(Vps007Colors.Surface, RoundedCornerShape(16.dp))
            .border(1.dp, Vps007Colors.Line2, RoundedCornerShape(16.dp))
            .padding(16.dp),
    ) {
        Text(item.label, color = Vps007Colors.Text, fontSize = 18.sp, fontWeight = FontWeight.Bold)
        OldPrice(item)
        Text(formatRublesKopeks(item.priceKopeks), color = Vps007Colors.Gold, fontSize = 22.sp, fontWeight = FontWeight.Bold)
    }
}

@Composable
private fun PayContent(state: PurchaseUiState, onAction: (PurchaseAction) -> Unit) {
    val item = state.selected ?: return
    SelectedSummary(item)
    BalanceLine(state.balanceKopeks)
    if (state.balanceKopeks >= item.priceKopeks) {
        Button(onClick = { onAction(PurchaseAction.PayFromBalance) }, enabled = !state.busy, modifier = Modifier.fillMaxWidth()) {
            Text(stringResource(R.string.purchase_pay_from_balance, formatRublesKopeks(item.priceKopeks)))
        }
    } else {
        Text(stringResource(R.string.purchase_choose_method), color = Vps007Colors.Text2)
        if (state.choices.isEmpty() && !state.loading) {
            Text(stringResource(R.string.purchase_error_no_methods), color = MaterialTheme.colorScheme.error)
        }
        state.choices.forEach { choice ->
            val amount = topUpAmountKopeks(item.priceKopeks, state.balanceKopeks, choice.minKopeks, choice.maxKopeks)
            Button(
                onClick = { onAction(PurchaseAction.PayWith(choice.key)) },
                enabled = !state.busy && amount != null,
                modifier = Modifier.fillMaxWidth(),
            ) {
                Text(
                    if (amount != null && amount > 0) {
                        stringResource(R.string.purchase_pay_with, choice.title, formatRublesKopeks(amount))
                    } else {
                        choice.title
                    },
                    textAlign = TextAlign.Center,
                )
            }
        }
        if (state.balanceKopeks > 0) {
            Text(stringResource(R.string.purchase_topup_note), color = Vps007Colors.Muted, fontSize = 12.sp)
        }
    }
    TextButton(onClick = { onAction(PurchaseAction.Back) }, enabled = !state.busy, modifier = Modifier.fillMaxWidth()) {
        Text(stringResource(R.string.purchase_other_period))
    }
}

@Composable
private fun WaitingContent(state: PurchaseUiState, onAction: (PurchaseAction) -> Unit) {
    state.selected?.let { SelectedSummary(it) }
    Column(
        modifier = Modifier.fillMaxWidth(),
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        if (state.busy) CircularProgressIndicator(modifier = Modifier.size(32.dp))
        Text(
            text = stringResource(R.string.purchase_waiting, formatRublesKopeks(state.pendingTopUpKopeks)),
            color = Vps007Colors.Text2,
            textAlign = TextAlign.Center,
        )
    }
    Spacer(Modifier.height(4.dp))
    OutlinedButton(onClick = { onAction(PurchaseAction.CheckPayment) }, enabled = !state.busy, modifier = Modifier.fillMaxWidth()) {
        Text(stringResource(R.string.purchase_check_payment))
    }
    TextButton(onClick = { onAction(PurchaseAction.Back) }, modifier = Modifier.fillMaxWidth()) {
        Text(stringResource(R.string.purchase_other_method))
    }
}

@Composable
private fun ErrorBox(text: String, onDismiss: () -> Unit) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .background(Vps007Colors.Danger.copy(alpha = 0.12f), RoundedCornerShape(12.dp))
            .padding(start = 12.dp, end = 4.dp, top = 6.dp, bottom = 6.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Text(text, color = Vps007Colors.Danger, modifier = Modifier.weight(1f))
        TextButton(onClick = onDismiss) { Text(stringResource(android.R.string.ok)) }
    }
}
