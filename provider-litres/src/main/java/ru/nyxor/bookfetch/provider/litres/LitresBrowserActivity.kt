package ru.nyxor.bookfetch.provider.litres

import android.app.Activity
import android.app.AlertDialog
import android.content.Intent
import android.net.Uri
import android.os.Bundle
import android.os.Build
import android.view.WindowInsets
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

/** Visible official website only. No separate API request, cookie export or custom headers. */
class LitresBrowserActivity : Activity() {
    private var browser: WebView? = null
    private var clearing = false

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        if (!BuildConfig.DEBUG || !BuildConfig.LITRES_AUTH_QA ||
            packageName != "ru.nyxor.bookfetch.litresqa") {
            finish()
            return
        }
        WebView.setWebContentsDebuggingEnabled(false)
        val root = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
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
        val nav = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL }
        for ((label, destination) in listOf(
            R.string.litres_website_home to LitresWebsiteDestination.HOME,
            R.string.litres_website_catalog to LitresWebsiteDestination.CATALOG,
            R.string.litres_website_library to LitresWebsiteDestination.LIBRARY
        )) {
            nav.addView(Button(this).apply {
                setText(label)
                setOnClickListener {
                    if (!clearing) browser?.loadUrl(destination.url)
                }
            }, LinearLayout.LayoutParams(0, -2, 1f))
        }
        root.addView(nav)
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
        view.loadUrl(LitresWebsiteDestination.fromExtra(
            intent.getStringExtra(LitresWebsiteDestination.EXTRA)).url)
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
        destroyBrowser()
        super.onDestroy()
    }
}
