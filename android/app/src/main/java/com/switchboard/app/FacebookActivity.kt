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
import android.widget.ArrayAdapter
import android.widget.CheckBox
import android.widget.EditText
import android.widget.LinearLayout
import android.widget.ProgressBar
import android.widget.Spinner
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
        private const val HOUR = 3600000L
        private val WITHIN = linkedMapOf(
            "Any time" to 0L, "Last hour" to HOUR, "Last 6 hours" to 6 * HOUR, "Last 24 hours" to 24 * HOUR,
            "Last 3 days" to 72 * HOUR, "Last week" to 168 * HOUR, "Last month" to 720 * HOUR,
        )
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

    // ---- filter on Groups
    private lateinit var filterButton: TextView
    private lateinit var filterStrip: LinearLayout
    private lateinit var filterText: TextView
    private val prefs by lazy { getSharedPreferences("fbfilter", MODE_PRIVATE) }
    private fun filter(): JSONObject? = JSONObject()
        .put("words", prefs.getString("words", "")).put("hide", prefs.getString("hide", ""))
        .put("any", prefs.getBoolean("any", false)).put("within", prefs.getLong("within", 0))
        .takeIf { it.getString("words").isNotBlank() || it.getString("hide").isNotBlank() || it.getLong("within") > 0 }
    private fun raw(id: Int) = resources.openRawResource(id).bufferedReader().use { it.readText() }
    private val filterScript by lazy { assets.open("ui/filter.js").bufferedReader().use { it.readText() } + "\n" + raw(R.raw.fbfilter) }
    private fun sendFilter() {
        if (FacebookRules.isFacebook(web.url)) web.evaluateJavascript("$filterScript\n;window.__sbFilter(${filter() ?: "null"});", null)
    }
    private val counter = object : Runnable {
        override fun run() {
            val f = filter()
            filterStrip.visibility = if (tab == "groups" && f != null) View.VISIBLE else View.GONE
            if (f != null && tab == "groups") web.evaluateJavascript("window.__sbCount?window.__sbCount():''") { r ->
                val count = (r ?: "").trim('"').takeIf { it.isNotBlank() && it != "null" }
                val parts = listOfNotNull(
                    f.getString("words").takeIf { it.isNotBlank() }, f.getString("hide").takeIf { it.isNotBlank() }?.let { "not $it" },
                    WITHIN.entries.firstOrNull { it.value == f.getLong("within") && it.value > 0 }?.key?.lowercase(),
                )
                filterText.text = "Filter: ${parts.joinToString(" · ")}" + (count?.let { "\n$it" } ?: "")
            }
            web.postDelayed(this, 1000)
        }
    }
    /** The group that is open, for searching all of it: /groups/<this>/ */
    private fun openGroup(): String? = Regex("^/groups/([A-Za-z0-9._-]+)").find(Uri.parse(web.url ?: "").path ?: "")?.groupValues?.get(1)
        ?.takeIf { it !in setOf("feed", "discover", "create", "joins", "search", "notifications", "you") }

    private fun editFilter() {
        val dp = resources.displayMetrics.density
        val box = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL; setPadding((22 * dp).toInt(), (8 * dp).toInt(), (22 * dp).toInt(), 0) }
        fun label(t: String) = box.addView(TextView(this).apply { text = t; textSize = 13f; setPadding(0, (10 * dp).toInt(), 0, 0) })
        fun field(key: String, example: String) = EditText(this).apply {
            setText(prefs.getString(key, "")); hint = example; textSize = 16f; maxLines = 3
            box.addView(this, LinearLayout.LayoutParams(-1, -2))
        }
        label("Show posts with these words or times")
        val words = field("words", "soccer, 7pm, 6-9pm")
        val any = CheckBox(this).apply { text = "Any one of them is enough"; isChecked = prefs.getBoolean("any", false); box.addView(this) }
        label("Hide posts with these words")
        val hide = field("hide", "selling, full")
        label("Posted")
        val within = Spinner(this).apply {
            adapter = ArrayAdapter(this@FacebookActivity, android.R.layout.simple_spinner_dropdown_item, WITHIN.keys.toList())
            setSelection(WITHIN.values.indexOf(prefs.getLong("within", 0)).coerceAtLeast(0))
            box.addView(this, LinearLayout.LayoutParams(-1, (48 * dp).toInt()))
        }
        fun save() {
            prefs.edit().putString("words", words.text.toString().trim()).putString("hide", hide.text.toString().trim())
                .putBoolean("any", any.isChecked).putLong("within", WITHIN.values.elementAt(within.selectedItemPosition)).apply()
            sendFilter()
        }
        val group = openGroup()
        val host = Uri.parse(web.url ?: SITE).host ?: "www.facebook.com"
        val dialog = AlertDialog.Builder(this).setTitle("Filter group posts").setView(android.widget.ScrollView(this).apply { addView(box) })
            .setPositiveButton("Filter") { _, _ ->
                save()
                // newest first, or old posts at the top would hide the ones asked for
                if (group != null && prefs.getLong("within", 0) > 0 && Uri.parse(web.url).path?.contains("/search") != true) web.loadUrl("https://$host/groups/$group/?sorting_setting=CHRONOLOGICAL")
            }
            .setNegativeButton("Cancel", null)
        if (group != null) dialog.setNeutralButton("Search whole group") { _, _ ->
            save()
            val q = words.text.toString().replace(Regex("[,;\\s]+"), " ").trim()
            if (q.isEmpty()) toast("Type a word to search for") else web.loadUrl("https://$host/groups/$group/search/?q=" + Uri.encode(q))
        }
        dialog.show()
    }

    private fun paint() {
        filterButton.visibility = if (tab == "groups") View.VISIBLE else View.GONE
        for ((name, b) in buttons) {
            val on = name == tab
            b.setTextColor(Color.parseColor(if (on) "#ffffff" else "#8b93a7"))
            b.setBackgroundColor(Color.parseColor(if (on) "#2a2150" else "#12151c"))
        }
    }

    private fun script(): String =
        raw(R.raw.fbguard)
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
        filterButton = button("🔍", "Filter group posts", 0f) { editFilter() }
        button("⋮", "Log out of Facebook", 0f) { askLogout() }
        val progress = ProgressBar(this, null, android.R.attr.progressBarStyleHorizontal).apply { max = 100 }
        web = WebView(this)
        root.addView(bar, LinearLayout.LayoutParams(-1, -2))
        filterText = TextView(this).apply {
            textSize = 13f; setTextColor(Color.parseColor("#c9cede")); setPadding((14 * dp).toInt(), (6 * dp).toInt(), 0, (8 * dp).toInt())
            setOnClickListener { editFilter() }
        }
        filterStrip = LinearLayout(this).apply {
            gravity = Gravity.CENTER_VERTICAL; visibility = View.GONE; setBackgroundColor(Color.parseColor("#2a2150"))
            addView(filterText, LinearLayout.LayoutParams(0, -2, 1f))
            addView(TextView(this@FacebookActivity).apply {
                text = "Clear"; textSize = 14f; setTextColor(Color.WHITE); setPadding((14 * dp).toInt(), (12 * dp).toInt(), (14 * dp).toInt(), (12 * dp).toInt())
                setOnClickListener { prefs.edit().clear().apply(); sendFilter(); filterStrip.visibility = View.GONE }
            })
        }
        root.addView(filterStrip, LinearLayout.LayoutParams(-1, -2))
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
                sendFilter()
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

    override fun onResume() { super.onResume(); web.removeCallbacks(counter); web.post(counter) }
    override fun onPause() { super.onPause(); web.removeCallbacks(counter); CookieManager.getInstance().flush() }
    override fun onDestroy() { fileCallback?.onReceiveValue(null); web.destroy(); super.onDestroy() }
}
