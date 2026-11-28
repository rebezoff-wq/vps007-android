package com.v2ray.ang.ui.purchase

import android.content.ActivityNotFoundException
import android.content.Context
import android.content.Intent
import android.graphics.Bitmap
import android.net.Uri
import android.webkit.WebResourceRequest
import android.webkit.WebView
import android.webkit.WebViewClient
import android.widget.Toast
import androidx.activity.compose.BackHandler
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.Scaffold
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.viewinterop.AndroidView
import com.v2ray.ang.AppConfig
import com.v2ray.ang.R
import com.v2ray.ang.ui.base.BaseComponentActivity
import com.v2ray.ang.ui.compose.AppTopBar
import com.v2ray.ang.util.LogUtil

/**
 * Shows the payment provider page (Platega: СБП / card) inside the app. Bank-app links (`intent:`,
 * `bankXXX://`, `sbp://`) go to the installed bank app; the provider's redirect back to the cabinet
 * result URL closes the page and returns [PaymentPageResult] to the caller.
 */
class PaymentWebActivity : BaseComponentActivity() {

    private var finished = false

    @Composable
    override fun ScreenContent() {
        val url = intent.getStringExtra(EXTRA_URL)
        if (url == null || !url.startsWith("https://", ignoreCase = true)) {
            LaunchedEffect(Unit) { finishWith(PaymentPageResult.CLOSED) }
            return
        }
        var webView by remember { mutableStateOf<WebView?>(null) }
        var loading by remember { mutableStateOf(true) }

        BackHandler {
            val view = webView
            if (view != null && view.canGoBack()) view.goBack() else finishWith(PaymentPageResult.CLOSED)
        }

        Scaffold(
            contentWindowInsets = WindowInsets(0),
            topBar = {
                AppTopBar(
                    title = stringResource(R.string.purchase_payment_page_title),
                    onBackClick = { finishWith(PaymentPageResult.CLOSED) },
                    isLoading = loading,
                )
            }
        ) { innerPadding ->
            AndroidView(
                modifier = Modifier
                    .fillMaxSize()
                    .padding(innerPadding)
                    .navigationBarsPadding(),
                factory = { context ->
                    WebView(context).apply {
                        // The provider page needs JavaScript; no JS bridge is exposed to it.
                        settings.javaScriptEnabled = true
                        settings.domStorageEnabled = true
                        settings.allowFileAccess = false
                        settings.allowContentAccess = false
                        webViewClient = object : WebViewClient() {
                            override fun shouldOverrideUrlLoading(view: WebView, request: WebResourceRequest): Boolean =
                                handleUrl(view, request.url.toString())

                            override fun onPageStarted(view: WebView, pageUrl: String?, favicon: Bitmap?) {
                                loading = true
                                pageUrl?.let { paymentReturnResult(it, AppConfig.CABINET_HOST) }?.let { finishWith(it) }
                            }

                            override fun onPageFinished(view: WebView, pageUrl: String?) {
                                loading = false
                            }
                        }
                        loadUrl(url)
                        webView = this
                    }
                },
            )
        }
    }

    /** True when the URL was handled here (return URL or external app), false to load it in the page. */
    private fun handleUrl(view: WebView, url: String): Boolean {
        paymentReturnResult(url, AppConfig.CABINET_HOST)?.let {
            finishWith(it)
            return true
        }
        val uri = Uri.parse(url)
        when (uri.scheme?.lowercase()) {
            "https", "http" -> return false
            "intent" -> {
                val intent = try {
                    Intent.parseUri(url, Intent.URI_INTENT_SCHEME)
                } catch (e: Exception) {
                    LogUtil.w(AppConfig.TAG, "Payment: bad intent link", e)
                    return true
                }
                // Only let the link open apps that accept browser links, never a named component.
                intent.addCategory(Intent.CATEGORY_BROWSABLE)
                intent.component = null
                intent.selector = null
                if (!startExternal(intent)) {
                    intent.getStringExtra("browser_fallback_url")
                        ?.takeIf { it.startsWith("https://", ignoreCase = true) }
                        ?.let { view.loadUrl(it) }
                }
            }
            else -> startExternal(Intent(Intent.ACTION_VIEW, uri).addCategory(Intent.CATEGORY_BROWSABLE))
        }
        return true
    }

    private fun startExternal(intent: Intent): Boolean = try {
        startActivity(intent)
        true
    } catch (e: ActivityNotFoundException) {
        Toast.makeText(this, R.string.purchase_bank_app_missing, Toast.LENGTH_LONG).show()
        false
    } catch (e: SecurityException) {
        LogUtil.w(AppConfig.TAG, "Payment: external link refused", e)
        false
    }

    private fun finishWith(result: PaymentPageResult) {
        if (finished) return
        finished = true
        setResult(RESULT_OK, Intent().putExtra(EXTRA_RESULT, result.name))
        finish()
    }

    companion object {
        private const val EXTRA_URL = "payment_url"
        const val EXTRA_RESULT = "payment_result"

        fun intent(context: Context, url: String) =
            Intent(context, PaymentWebActivity::class.java).putExtra(EXTRA_URL, url)

        fun parseResult(data: Intent?): PaymentPageResult =
            data?.getStringExtra(EXTRA_RESULT)
                ?.let { name -> PaymentPageResult.entries.firstOrNull { it.name == name } }
                ?: PaymentPageResult.CLOSED
    }
}
