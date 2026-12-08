package ru.nyxor.bookfetch.provider.litres

import android.app.Activity
import android.app.AlertDialog
import android.content.Intent
import android.net.Uri
import android.os.Bundle
import android.os.Build
import android.view.WindowInsets
import android.view.View
import android.webkit.WebResourceError
import android.webkit.WebResourceResponse
import android.webkit.SslErrorHandler
import android.net.http.SslError
import android.webkit.CookieManager
import android.webkit.WebResourceRequest
import android.webkit.WebSettings
import android.webkit.WebStorage
import android.webkit.WebView
import android.webkit.WebViewClient
import android.widget.Button
import android.widget.LinearLayout
import android.widget.TextView
import android.widget.Toast

/** Official website session and an explicit, read-only account probe. No cookie export or custom API headers. */
class LitresBrowserActivity : Activity() {
    private var browser: WebView? = null
    private var clearing = false
    private var probe: WebView? = null
    private var probeTimeout: Runnable? = null
    private val handler = android.os.Handler(android.os.Looper.getMainLooper())
    private var rootLayout: LinearLayout? = null
    private var statusView: TextView? = null

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        if (!BuildConfig.DEBUG || !BuildConfig.LITRES_AUTH_QA ||
            packageName != "ru.nyxor.bookfetch.litresqa") {
            finish()
            return
        }
        WebView.setWebContentsDebuggingEnabled(false)
        val root = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
        rootLayout = root
        if (Build.VERSION.SDK_INT >= 30) {
            window.setDecorFitsSystemWindows(false)
            root.setOnApplyWindowInsetsListener { view, insets ->
                val bars = insets.getInsets(WindowInsets.Type.systemBars() or WindowInsets.Type.displayCutout())
                val ime = insets.getInsets(WindowInsets.Type.ime())
                view.setPadding(bars.left, bars.top, bars.right, maxOf(bars.bottom, ime.bottom))
                insets
            }
        }
        val origin = TextView(this).apply { text = "https://www.litres.ru/" }
        root.addView(origin)
        val bar = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL }
        fun action(label: Int, run: () -> Unit) {
            bar.addView(Button(this).apply {
                setText(label)
                setOnClickListener { if (!clearing) run() }
            }, LinearLayout.LayoutParams(0, -2, 1f))
        }
        action(R.string.litres_browser_close) { finish() }
        action(R.string.litres_browser_external) {
            try { startActivity(Intent(Intent.ACTION_VIEW, Uri.parse(LitresBrowserPolicy.HOME))) }
            catch (_: android.content.ActivityNotFoundException) {
                Toast.makeText(this, R.string.litres_browser_no_external, Toast.LENGTH_SHORT).show()
            }
        }
        action(R.string.litres_browser_clear) {
            AlertDialog.Builder(this).setMessage(R.string.litres_browser_clear_confirm)
                .setNegativeButton(android.R.string.cancel, null)
                .setPositiveButton(android.R.string.ok) { _, _ -> clearLocalSession() }.show()
        }
        root.addView(bar)
        val checkBar = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
        checkBar.addView(Button(this).apply {
            setText(R.string.litres_browser_check)
            setOnClickListener { if (!clearing && probe == null) checkAccount() }
        })
        statusView = TextView(this).also { checkBar.addView(it) }
        root.addView(checkBar)
        renderCheckStatus()
        val view = WebView(this)
        browser = view
        view.settings.apply {
            javaScriptEnabled = true
            domStorageEnabled = true
            allowFileAccess = false
            allowContentAccess = false
            mixedContentMode = WebSettings.MIXED_CONTENT_NEVER_ALLOW
            javaScriptCanOpenWindowsAutomatically = false
            setSupportMultipleWindows(false)
        }
        CookieManager.getInstance().apply {
            setAcceptCookie(true)
            setAcceptThirdPartyCookies(view, false)
        }
        view.webViewClient = object : WebViewClient() {
            override fun shouldOverrideUrlLoading(view: WebView, request: WebResourceRequest): Boolean {
                if (!request.isForMainFrame) return false
                val allowed = LitresBrowserPolicy.allows(request.url.toString())
                if (!allowed) Toast.makeText(this@LitresBrowserActivity,
                    R.string.litres_browser_navigation_blocked, Toast.LENGTH_LONG).show()
                return !allowed
            }
            override fun onPageStarted(view: WebView, url: String, favicon: android.graphics.Bitmap?) {
                if (!LitresBrowserPolicy.allows(url)) {
                    view.stopLoading()
                    origin.setText(R.string.litres_browser_navigation_blocked)
                } else {
                    origin.text = "https://" + Uri.parse(url).host
                }
            }
        }
        view.setDownloadListener { _, _, _, _, _ ->
            Toast.makeText(this, R.string.litres_browser_no_downloads, Toast.LENGTH_SHORT).show()
        }
        root.addView(view, LinearLayout.LayoutParams(-1, 0, 1f))
        setContentView(root)
        if (Build.VERSION.SDK_INT >= 30) root.requestApplyInsets()
        view.loadUrl(LitresBrowserPolicy.HOME)
    }

    private fun renderCheckStatus() {
        statusView?.setText(when (LitresBrowserCheck.result) {
            LitresBrowserCheckResult.NOT_CHECKED -> R.string.litres_browser_unverified
            LitresBrowserCheckResult.CHECKING -> R.string.litres_browser_checking
            LitresBrowserCheckResult.VERIFIED -> R.string.litres_browser_verified
            LitresBrowserCheckResult.SIGN_IN_REQUIRED -> R.string.litres_browser_signin_required
            LitresBrowserCheckResult.REFUSED -> R.string.litres_browser_refused
            LitresBrowserCheckResult.UNAVAILABLE -> R.string.litres_browser_unavailable
            LitresBrowserCheckResult.UNRECOGNIZED -> R.string.litres_browser_unrecognized
        })
    }

    private fun finishProbe(result: LitresBrowserCheckResult) {
        val view = probe ?: return
        probe = null
        probeTimeout?.let(handler::removeCallbacks)
        probeTimeout = null
        view.stopLoading()
        (view.parent as? android.view.ViewGroup)?.removeView(view)
        view.destroy()
        LitresBrowserCheck.update(result)
        renderCheckStatus()
    }

    /** One explicit request to the account endpoint, using the existing browser cookie jar. */
    private fun checkAccount() {
        if (LitresBrowserCheck.result == LitresBrowserCheckResult.REFUSED) {
            renderCheckStatus()
            return
        }
        val root = rootLayout ?: return
        CookieManager.getInstance().flush()
        LitresBrowserCheck.update(LitresBrowserCheckResult.CHECKING)
        renderCheckStatus()
        val view = WebView(this).apply {
            visibility = View.INVISIBLE
            settings.javaScriptEnabled = false
            settings.allowFileAccess = false
            settings.allowContentAccess = false
            settings.mixedContentMode = WebSettings.MIXED_CONTENT_NEVER_ALLOW
            settings.cacheMode = WebSettings.LOAD_NO_CACHE
        }
        probe = view
        CookieManager.getInstance().setAcceptThirdPartyCookies(view, false)
        root.addView(view, LinearLayout.LayoutParams(1, 1))
        view.webViewClient = object : WebViewClient() {
            override fun shouldOverrideUrlLoading(v: WebView, request: WebResourceRequest): Boolean {
                if (!request.isForMainFrame) return true
                if (request.url.toString() == LitresBrowserCheckProtocol.URL) return false
                handler.post { if (probe === v) finishProbe(LitresBrowserCheckResult.SIGN_IN_REQUIRED) }
                return true
            }
            override fun onPageStarted(v: WebView, url: String, favicon: android.graphics.Bitmap?) {
                if (url != LitresBrowserCheckProtocol.URL) {
                    v.stopLoading()
                    handler.post { if (probe === v) finishProbe(LitresBrowserCheckResult.UNRECOGNIZED) }
                }
            }
            override fun onReceivedHttpError(v: WebView, request: WebResourceRequest, errorResponse: WebResourceResponse) {
                if (request.isForMainFrame) handler.post {
                    if (probe === v) finishProbe(LitresBrowserCheckProtocol.http(errorResponse.statusCode))
                }
            }
            override fun onReceivedError(v: WebView, request: WebResourceRequest, error: WebResourceError) {
                if (request.isForMainFrame) handler.post {
                    if (probe === v) finishProbe(LitresBrowserCheckResult.UNAVAILABLE)
                }
            }
            override fun onReceivedSslError(v: WebView, ssl: SslErrorHandler, error: SslError) {
                ssl.cancel()
                handler.post { if (probe === v) finishProbe(LitresBrowserCheckResult.UNAVAILABLE) }
            }
            override fun onPageFinished(v: WebView, url: String) {
                if (probe !== v || url != LitresBrowserCheckProtocol.URL ||
                    v.url != LitresBrowserCheckProtocol.URL) return
                // Read only a boolean from the JSON document. Never return account fields to Kotlin.
                v.evaluateJavascript("""(function(){try{
                    var r=JSON.parse(document.body.innerText), d=r.payload&&r.payload.data;
                    if(r.status!==200 || !d || typeof d!=='object')return false;
                    var p=d.profile||{};
                    var has=function(s){return typeof s==='string' && s.trim().length>0;};
                    return (typeof d.id==='number' && d.id>0)||has(d.login)||has(p.email)||has(p.nickname);
                }catch(e){return false;}})()""") { raw ->
                    handler.post {
                        if (probe === v) finishProbe(LitresBrowserCheckProtocol.response(raw))
                    }
                }
            }
        }
        probeTimeout = Runnable { if (probe === view) finishProbe(LitresBrowserCheckResult.UNAVAILABLE) }
        handler.postDelayed(requireNotNull(probeTimeout), 20000)
        view.loadUrl(LitresBrowserCheckProtocol.URL)
    }

    private fun destroyBrowser() {
        val view = browser ?: return
        browser = null
        view.stopLoading()
        (view.parent as? android.view.ViewGroup)?.removeView(view)
        view.destroy()
    }

    private fun clearLocalSession() {
        if (clearing) return
        clearing = true
        finishProbe(LitresBrowserCheckResult.NOT_CHECKED)
        LitresBrowserCheck.update(LitresBrowserCheckResult.NOT_CHECKED)
        browser?.clearCache(true)
        browser?.clearHistory()
        destroyBrowser()
        WebStorage.getInstance().deleteAllData()
        CookieManager.getInstance().removeAllCookies {
            CookieManager.getInstance().flush()
            if (!isDestroyed) {
                Toast.makeText(this, R.string.litres_browser_clear_done, Toast.LENGTH_SHORT).show()
                finish()
            }
        }
    }

    override fun onPause() {
        super.onPause()
        browser?.onPause()
        if (!clearing && browser != null) CookieManager.getInstance().flush()
    }

    override fun onResume() {
        super.onResume()
        browser?.onResume()
    }

    override fun onDestroy() {
        if (probe != null) finishProbe(LitresBrowserCheckResult.NOT_CHECKED)
        destroyBrowser()
        super.onDestroy()
    }
}
