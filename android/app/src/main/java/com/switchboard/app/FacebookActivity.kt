package com.switchboard.app

import android.annotation.SuppressLint
import android.content.Intent
import android.graphics.Bitmap
import android.graphics.Color
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.view.Gravity
import android.view.View
import android.webkit.CookieManager
import android.webkit.ValueCallback
import android.webkit.WebChromeClient
import android.webkit.WebResourceRequest
import android.webkit.WebView
import android.webkit.WebViewClient
import android.widget.LinearLayout
import android.widget.ProgressBar
import android.widget.TextView
import android.widget.Toast
import androidx.activity.OnBackPressedCallback
import androidx.activity.result.contract.ActivityResultContracts
import androidx.appcompat.app.AlertDialog
import androidx.appcompat.app.AppCompatActivity
import androidx.core.view.ViewCompat
import androidx.core.view.WindowInsetsCompat
import androidx.webkit.WebViewCompat
import androidx.webkit.WebViewFeature
import org.json.JSONObject

/**
 * Facebook with only Marketplace and Groups. It runs in its own process with its own cookies (see the
 * manifest), because logging a messaging account in clears the cookies of the main process.
 */
class FacebookActivity : AppCompatActivity() {
    companion object {
        const val EXTRA_TAB = "tab"
        private const val SITE = "https://www.facebook.com"
        private val TABS = linkedMapOf("marketplace" to "Marketplace", "groups" to "Groups")
        private var separated = false
    }

    private lateinit var web: WebView
    private val buttons = HashMap<String, TextView>()
    private var tab = "marketplace"
    private var fileCallback: ValueCallback<Array<Uri>>? = null

    private val filePicker = registerForActivityResult(ActivityResultContracts.StartActivityForResult()) { res ->
        fileCallback?.onReceiveValue(WebChromeClient.FileChooserParams.parseResult(res.resultCode, res.data))
        fileCallback = null
    }

    private fun home() = "$SITE/$tab/"
    /** Logged out, go to the login form first; Facebook then continues to the chosen part */
    private fun start() = if (loggedIn()) home() else "https://m.facebook.com/login/?next=" + Uri.encode(home())
    private var bounces = 0
    private var bouncedAt = 0L
    /** Back to the open part, but never round in circles */
    private fun bounce(url: String?) {
        val now = System.currentTimeMillis()
        bounces = if (now - bouncedAt < 8000) bounces + 1 else 1
        bouncedAt = now
        Uri.parse(url ?: "").path?.takeIf { it.length > 1 }?.let { toast("Blocked: ${it.take(40)}") }
        web.stopLoading()
        if (bounces <= 3) web.post { web.loadUrl(start()) }
    }
    private fun loggedIn() = CookieManager.getInstance().getCookie(SITE)?.contains(Regex("(^|;\\s*)c_user=\\d")) == true
    private fun toast(text: String) = Toast.makeText(this, text, Toast.LENGTH_SHORT).show()

    private fun open(name: String) {
        tab = if (name in TABS) name else "marketplace"
        paint()
        web.loadUrl(start())
    }
    private fun paint() {
        for ((name, b) in buttons) {
            val on = name == tab
            b.setTextColor(Color.parseColor(if (on) "#ffffff" else "#8b93a7"))
            b.setBackgroundColor(Color.parseColor(if (on) "#2a2150" else "#12151c"))
        }
    }

    private fun script(): String =
        resources.openRawResource(R.raw.fbguard).bufferedReader().use { it.readText() }
            .replace("__PATHS__", JSONObject.quote(FacebookRules.PATHS))
            .replace("__OUT__", JSONObject.quote(FacebookRules.OUT))

    /** True when the page may load here; otherwise it has been dealt with */
    private fun allow(url: String?): Boolean = when (FacebookRules.check(url, loggedIn())) {
        FacebookRules.Verdict.SHOW -> true
        FacebookRules.Verdict.HOME -> { web.post { web.loadUrl(home()) }; false }
        FacebookRules.Verdict.OUTSIDE -> {
            try { startActivity(Intent(Intent.ACTION_VIEW, Uri.parse(url)).addCategory(Intent.CATEGORY_BROWSABLE)) } catch (_: Exception) {}
            false
        }
        FacebookRules.Verdict.BLOCK -> { toast("Blocked: ${Uri.parse(url).let { u -> u.path?.takeIf { it.length > 1 } ?: u.scheme }?.take(40)}"); false }
    }

    @SuppressLint("SetJavaScriptEnabled")
    override fun onCreate(savedInstanceState: Bundle?) {
        if (!separated && Build.VERSION.SDK_INT >= 28) { // must come before the first WebView of this process
            try { WebView.setDataDirectorySuffix("facebook") } catch (_: IllegalStateException) {}
            separated = true
        }
        super.onCreate(savedInstanceState)
        val dp = resources.displayMetrics.density
        val root = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL; setBackgroundColor(Color.parseColor("#12151c")) }
        val bar = LinearLayout(this).apply { gravity = Gravity.CENTER_VERTICAL }
        fun button(label: String, about: String, weight: Float, onClick: () -> Unit) = TextView(this).apply {
            text = label; contentDescription = about; textSize = 15f; gravity = Gravity.CENTER
            setTextColor(Color.parseColor("#c9cede"))
            setPadding((14 * dp).toInt(), 0, (14 * dp).toInt(), 0)
            setOnClickListener { onClick() }
            bar.addView(this, LinearLayout.LayoutParams(if (weight > 0) 0 else -2, (50 * dp).toInt(), weight))
        }
        button("✕", "Back to Switchboard", 0f) { finish() }
        for ((name, label) in TABS) buttons[name] = button(label, label, 1f) { open(name) }
        button("⋮", "Log out of Facebook", 0f) { askLogout() }
        val progress = ProgressBar(this, null, android.R.attr.progressBarStyleHorizontal).apply { max = 100 }
        web = WebView(this)
        root.addView(bar, LinearLayout.LayoutParams(-1, -2))
        root.addView(progress, LinearLayout.LayoutParams(-1, (3 * dp).toInt()))
        root.addView(web, LinearLayout.LayoutParams(-1, 0, 1f))
        ViewCompat.setOnApplyWindowInsetsListener(root) { v, insets ->
            val b = insets.getInsets(WindowInsetsCompat.Type.systemBars() or WindowInsetsCompat.Type.displayCutout())
            val ime = insets.getInsets(WindowInsetsCompat.Type.ime())
            v.setPadding(b.left, b.top, b.right, maxOf(b.bottom, ime.bottom))
            WindowInsetsCompat.CONSUMED
        }
        androidx.core.view.WindowCompat.getInsetsController(window, root).isAppearanceLightStatusBars = false
        setContentView(root)

        with(web.settings) {
            javaScriptEnabled = true
            domStorageEnabled = true
            allowFileAccess = false
        }
        val cm = CookieManager.getInstance()
        cm.setAcceptCookie(true)
        cm.setAcceptThirdPartyCookies(web, true)
        val guard = script()
        val early = WebViewFeature.isFeatureSupported(WebViewFeature.DOCUMENT_START_SCRIPT)
        if (early) WebViewCompat.addDocumentStartJavaScript(web, guard, setOf("https://*.facebook.com", "https://facebook.com"))

        web.webViewClient = object : WebViewClient() {
            override fun shouldOverrideUrlLoading(view: WebView, req: WebResourceRequest): Boolean =
                req.isForMainFrame && !allow(req.url.toString())
            override fun onPageStarted(view: WebView, url: String, favicon: Bitmap?) {
                // arrives here without being asked first after a form (such as the login) was sent
                if (FacebookRules.check(url, loggedIn()) != FacebookRules.Verdict.SHOW) {
                    bounce(url)
                    return
                }
                if (!early) view.evaluateJavascript(guard, null)
            }
            override fun doUpdateVisitedHistory(view: WebView, url: String, isReload: Boolean) {
                // second check, in case the script inside the page missed a change of address
                view.postDelayed({
                    if (!isDestroyed && FacebookRules.check(view.url, loggedIn()) != FacebookRules.Verdict.SHOW) bounce(view.url)
                }, 1200)
                val path = Uri.parse(url).path ?: return
                TABS.keys.firstOrNull { path == "/$it" || path.startsWith("/$it/") }?.let { if (it != tab) { tab = it; paint() } }
            }
            override fun onPageFinished(view: WebView, url: String) {
                if (!early) view.evaluateJavascript(guard, null)
                cm.flush()
            }
        }
        web.webChromeClient = object : WebChromeClient() {
            override fun onProgressChanged(view: WebView, p: Int) {
                progress.progress = p
                progress.visibility = if (p in 1..99) View.VISIBLE else View.INVISIBLE
            }
            override fun onShowFileChooser(view: WebView, cb: ValueCallback<Array<Uri>>, params: FileChooserParams): Boolean {
                fileCallback?.onReceiveValue(null)
                fileCallback = cb
                return try {
                    val i = params.createIntent()
                    if (params.mode == FileChooserParams.MODE_OPEN_MULTIPLE) i.putExtra(Intent.EXTRA_ALLOW_MULTIPLE, true)
                    filePicker.launch(i); true
                } catch (e: Exception) { fileCallback = null; false }
            }
        }
        onBackPressedDispatcher.addCallback(this, object : OnBackPressedCallback(true) {
            override fun handleOnBackPressed() {
                val list = web.copyBackForwardList()
                val previous = if (list.currentIndex > 0) list.getItemAtIndex(list.currentIndex - 1).url else null
                if (previous != null && FacebookRules.check(previous, loggedIn()) == FacebookRules.Verdict.SHOW && !previous.contains("/login")) web.goBack()
                else finish()
            }
        })
        open(intent.getStringExtra(EXTRA_TAB) ?: "marketplace")
    }

    private fun askLogout() {
        AlertDialog.Builder(this).setTitle("Log out of Facebook here?")
            .setMessage("This only affects Marketplace and Groups. Your Messenger account in Switchboard stays connected.")
            .setPositiveButton("Log out") { _, _ -> CookieManager.getInstance().removeAllCookies { CookieManager.getInstance().flush(); web.clearHistory(); web.loadUrl(start()) } }
            .setNegativeButton("Cancel", null).show()
    }

    override fun onPause() { super.onPause(); CookieManager.getInstance().flush() }
    override fun onDestroy() { fileCallback?.onReceiveValue(null); web.destroy(); super.onDestroy() }
}
