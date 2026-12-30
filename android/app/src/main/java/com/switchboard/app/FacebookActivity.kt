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
        private const val CHOOSE = -1L
        private val WITHIN = linkedMapOf(
            "Any time" to 0L, "Last hour" to HOUR, "Last 6 hours" to 6 * HOUR, "Last 24 hours" to 24 * HOUR,
            "Last 3 days" to 72 * HOUR, "Last week" to 168 * HOUR, "Last month" to 720 * HOUR, "Choose dates and times" to CHOOSE,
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
    private lateinit var radarButton: TextView
    private lateinit var filterStrip: LinearLayout
    private lateinit var collectStrip: LinearLayout
    private lateinit var collectText: TextView
    private val collected = LinkedHashMap<String, org.json.JSONObject>()
    private var collecting = false
    private var toSave = ""
    private val saveCsv = registerForActivityResult(androidx.activity.result.contract.ActivityResultContracts.CreateDocument("text/csv")) { save(it) }
    private val saveJson = registerForActivityResult(androidx.activity.result.contract.ActivityResultContracts.CreateDocument("application/json")) { save(it) }
    private lateinit var filterText: TextView
    private val prefs by lazy { getSharedPreferences("fbfilter", MODE_PRIVATE) }
    private fun filter(): JSONObject? = JSONObject()
        .put("words", prefs.getString("words", "")).put("hide", prefs.getString("hide", ""))
        .put("any", prefs.getBoolean("any", false)).put("within", maxOf(0L, prefs.getLong("within", 0)))
        .put("from", if (prefs.getLong("within", 0) == CHOOSE) prefs.getLong("from", 0) else 0L)
        .put("to", if (prefs.getLong("within", 0) == CHOOSE) prefs.getLong("to", 0) else 0L)
        .takeIf { it.getString("words").isNotBlank() || it.getString("hide").isNotBlank() || timed(it) }
    private fun timed(f: JSONObject) = f.getLong("within") > 0 || f.getLong("from") > 0 || f.getLong("to") > 0
    private fun moment(ms: Long): String = java.text.SimpleDateFormat("EEE d MMM, h:mm a", java.util.Locale.ENGLISH).format(java.util.Date(ms))
    /** Asks for a date and then a time */
    private fun pickMoment(start: Long, endOfDay: Boolean, done: (Long) -> Unit) {
        val c = java.util.Calendar.getInstance()
        if (start > 0) c.timeInMillis = start
        else { c.set(java.util.Calendar.HOUR_OF_DAY, if (endOfDay) 23 else 0); c.set(java.util.Calendar.MINUTE, if (endOfDay) 59 else 0) }
        android.app.DatePickerDialog(this, { _, y, m, d ->
            android.app.TimePickerDialog(this, { _, h, min ->
                c.set(y, m, d, h, min, if (endOfDay) 59 else 0)
                c.set(java.util.Calendar.MILLISECOND, 0)
                done(c.timeInMillis)
            }, c.get(java.util.Calendar.HOUR_OF_DAY), c.get(java.util.Calendar.MINUTE), false).show()
        }, c.get(java.util.Calendar.YEAR), c.get(java.util.Calendar.MONTH), c.get(java.util.Calendar.DAY_OF_MONTH))
            .apply { datePicker.maxDate = System.currentTimeMillis() }.show()
    }
    /** Facebook's own search can be told the days too; the filter then does the exact times */
    private fun searchDays(f: JSONObject?): String {
        if (f == null || !timed(f)) return ""
        val day = java.text.SimpleDateFormat("yyyy-MM-dd", java.util.Locale.US)
        val now = System.currentTimeMillis()
        val a = day.format(java.util.Date(if (f.getLong("within") > 0) now - f.getLong("within") else f.getLong("from").takeIf { it > 0 } ?: 1072915200000L))
        val b = day.format(java.util.Date(f.getLong("to").takeIf { it > 0 } ?: now))
        val args = JSONObject().put("start_year", a.take(4)).put("start_month", a.take(7)).put("start_day", a)
            .put("end_year", b.take(4)).put("end_month", b.take(7)).put("end_day", b)
        val all = JSONObject().put("rp_creation_time:0", JSONObject().put("name", "creation_time").put("args", args.toString()).toString())
        return "&filters=" + Uri.encode(android.util.Base64.encodeToString(all.toString().toByteArray(), android.util.Base64.NO_WRAP))
    }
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
                    f.getLong("from").takeIf { it > 0 }?.let { "from ${moment(it)}" }, f.getLong("to").takeIf { it > 0 }?.let { "to ${moment(it)}" },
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
        var from = prefs.getLong("from", 0)
        var to = prefs.getLong("to", 0)
        val range = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL; box.addView(this, LinearLayout.LayoutParams(-1, -2)) }
        fun edge(name: String, end: Boolean) = android.widget.Button(this).apply {
            isAllCaps = false
            fun show() { val v = if (end) to else from; text = "$name: " + if (v > 0) moment(v) else "tap to choose" }
            show()
            setOnClickListener { pickMoment(if (end) to else from, end) { if (end) to = it else from = it; show() } }
            range.addView(this, LinearLayout.LayoutParams(-1, -2))
        }
        edge("From", false)
        edge("To", true)
        within.onItemSelectedListener = object : android.widget.AdapterView.OnItemSelectedListener {
            override fun onItemSelected(p: android.widget.AdapterView<*>?, v: View?, i: Int, id: Long) {
                range.visibility = if (WITHIN.values.elementAt(i) == CHOOSE) View.VISIBLE else View.GONE
            }
            override fun onNothingSelected(p: android.widget.AdapterView<*>?) {}
        }
        fun save() {
            if (from > 0 && to > 0 && from > to) { val x = from; from = to; to = x }
            prefs.edit().putLong("from", from).putLong("to", to).apply()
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
                if (group != null && filter()?.let { timed(it) } == true && Uri.parse(web.url).path?.contains("/search") != true) web.loadUrl("https://$host/groups/$group/?sorting_setting=CHRONOLOGICAL")
            }
            .setNegativeButton("Cancel", null)
        if (group != null) dialog.setNeutralButton("Search whole group") { _, _ ->
            save()
            val q = words.text.toString().replace(Regex("[,;\\s]+"), " ").trim()
            if (q.isEmpty()) toast("Type a word to search for") else web.loadUrl("https://$host/groups/$group/search/?q=" + Uri.encode(q) + searchDays(filter()))
        }
        dialog.show()
    }

    private fun askRadar() {
        if (openGroup() == null || !FacebookRules.isFacebook(web.url)) { toast("Open the group first"); return }
        PhotoText.prepare(this)
        if (collecting) { finishCollecting(); return }
        AlertDialog.Builder(this).setTitle("Send to Inspector Radar")
            .setItems(arrayOf("Today's posts", "Older posts: I'll scroll back through them")) { _, which -> if (which == 0) sendToRadar() else startCollecting() }
            .setNegativeButton("Cancel", null).show()
    }

    /** Notes the posts the person scrolls past, until they tap Send. Nothing is loaded that they didn't scroll to. */
    private fun startCollecting() {
        collected.clear(); collecting = true; collectStrip.visibility = View.VISIBLE
        window.addFlags(android.view.WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
        showCollected(); drain(true)
    }

    private fun stopCollecting() {
        collecting = false; collected.clear(); collectStrip.visibility = View.GONE
        window.clearFlags(android.view.WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
        web.evaluateJavascript("window.__sbCollect && __sbCollect(false)", null)
    }

    private fun showCollected() {
        val oldest = collected.values.minOfOrNull { it.optLong("time") }
        collectText.text = if (oldest == null) "Scroll down through the group. Posts are noted as they go past." else
            "${collected.size} ${if (collected.size == 1) "post" else "posts"}, back to ${java.text.SimpleDateFormat("d MMM yyyy", java.util.Locale.getDefault()).format(java.util.Date(oldest))}. Keep scrolling, or tap Done."
    }

    /** Takes what the page has noted so far. The script goes in again each time, as opening another page removes it. */
    private fun drain(again: Boolean, then: () -> Unit = {}) {
        if (isDestroyed || !collecting) return
        val next = { if (again) web.postDelayed({ drain(true) }, 1500); then() }
        if (openGroup() == null || !FacebookRules.isFacebook(web.url)) { next(); return }
        web.evaluateJavascript("$filterScript\n;__sbCollect(true);__sbDrain();") { r ->
            try {
                val list = org.json.JSONArray(org.json.JSONTokener(r ?: "").nextValue() as? String ?: "[]")
                for (i in 0 until list.length()) {
                    val o = list.getJSONObject(i)
                    val key = o.getString("text") + "|" + o.optString("day") + "|" + o.getLong("time") / (if (o.optString("day").isEmpty()) 3_600_000L else 86_400_000L)
                    val had = collected[key] // a post's photo often loads after its words
                    if (had == null) { if (collected.size < 3000) collected[key] = o } else for (k in arrayOf("img", "alt")) if (!had.has(k) && o.has(k)) had.put(k, o.get(k))
                }
            } catch (_: org.json.JSONException) {}
            if (collecting) showCollected()
            next()
        }
    }

    /** How far out a post's time could be, either way, in milliseconds. */
    private fun slack(o: org.json.JSONObject) = when (o.optString("day")) { "week" -> 302_400_000L; "" -> if (o.optBoolean("rough")) 1_800_000L else 300_000L; else -> 43_200_000L }

    /** Whether two notes could be of one post. Just under the full reach for vague ones, as "1d" and "2d" touch but never overlap. */
    private fun sameTime(a: org.json.JSONObject, b: org.json.JSONObject): Boolean {
        val reach = slack(a) + slack(b)
        return kotlin.math.abs(a.getLong("time") - b.getLong("time")) <= if (minOf(slack(a), slack(b)) > 3_600_000L) reach / 10 * 9 else reach
    }

    /** Newest first. A post noted both cut short and in full counts once, in full. */
    private fun gathered(): List<org.json.JSONObject> {
        val kept = ArrayList<org.json.JSONObject>()
        for (o in collected.values.sortedWith(compareByDescending<org.json.JSONObject> { it.getString("text").length }.thenBy { slack(it) })) {
            val text = o.getString("text").trimEnd('.', '\u2026', ' ')
            if (kept.none { it.getString("text").startsWith(text) && sameTime(it, o) && (text.length > 40 || it.getString("text") == o.getString("text")) }) kept.add(o)
        }
        return kept.sortedByDescending { it.getLong("time") }
    }

    private fun finishCollecting() = drain(false) {
        if (collected.isEmpty()) { toast("No posts noted yet. Scroll through the group first"); return@drain }
        AlertDialog.Builder(this).setTitle("${gathered().size} posts noted")
            .setItems(arrayOf("Send to Inspector Radar", "Save as a spreadsheet (CSV)", "Save as JSON")) { _, which ->
                val name = "group-posts-" + java.text.SimpleDateFormat("yyyy-MM-dd", java.util.Locale.US).format(java.util.Date())
                try {
                    when (which) {
                        0 -> sendCollected()
                        1 -> { toSave = csv(); saveCsv.launch("$name.csv") }
                        else -> { toSave = json(); saveJson.launch("$name.json") }
                    }
                } catch (_: android.content.ActivityNotFoundException) { toast("This phone has no app for saving files") }
            }.setNegativeButton("Keep scrolling", null).show()
    }

    private fun save(uri: Uri?) {
        if (uri == null) return
        val text = toSave
        Thread {
            val ok = try { contentResolver.openOutputStream(uri, "wt")?.use { it.write(text.toByteArray()); true } ?: false } catch (_: java.io.IOException) { false } catch (_: SecurityException) { false }
            runOnUiThread { toast(if (ok) "Saved. You can still send them to Inspector Radar" else "Couldn't save the file") }
        }.start()
    }

    /** What is known about when a post was made: its date, its time, and how exact that is. */
    private fun whenPosted(o: org.json.JSONObject): Triple<String, String, String> {
        val at = java.util.Date(o.getLong("time"))
        fun f(p: String) = java.text.SimpleDateFormat(p, java.util.Locale.US).format(at)
        return when {
            o.optString("day") == "exact" -> Triple(f("yyyy-MM-dd"), "", "date only")
            o.optString("day") == "week" -> Triple(f("yyyy-MM-dd"), "", "within 4 days")
            o.optString("day") == "about" -> Triple(f("yyyy-MM-dd"), "", "within a day")
            o.optBoolean("rough") -> Triple(f("yyyy-MM-dd"), f("HH:mm"), "within an hour")
            else -> Triple(f("yyyy-MM-dd"), f("HH:mm"), "exact")
        }
    }

    private fun csv(): String {
        // A leading = + - or @ would be run as a formula by a spreadsheet
        fun cell(v: String) = "\"" + (if (v.isNotEmpty() && v[0] in "=+-@") "'" + v else v).replace("\"", "\"\"") + "\""
        return "\uFEFFDate,Time,How exact,Post\r\n" + gathered().joinToString("") { o -> val (d, t, e) = whenPosted(o); listOf(d, t, e, o.getString("text")).joinToString(",") { cell(it) } + "\r\n" }
    }

    private fun json(): String = org.json.JSONArray(gathered().map { o -> val (d, t, e) = whenPosted(o); org.json.JSONObject().put("date", d).put("time", if (t.isEmpty()) org.json.JSONObject.NULL else t).put("exactness", e).put("text", o.getString("text")) }).toString(2)

    /** Reads the signs in the posts' photos, off the main thread, and then carries on. */
    private fun withPhotos(posts: org.json.JSONArray, seconds: Long, most: Int, then: (org.json.JSONArray) -> Unit) {
        if ((0 until posts.length()).any { posts.getJSONObject(it).has("img") }) toast("Reading the signs in the photos\u2026")
        Thread { PhotoText.addTo(posts, seconds, most); runOnUiThread { if (!isDestroyed) then(posts) } }.start()
    }

    // Copies, so the noted posts still have their photos if sending fails.
    private fun sendCollected() = withPhotos(org.json.JSONArray(org.json.JSONArray(gathered()).toString()), 60, 200) { posts ->
        val bytes = java.io.ByteArrayOutputStream()
        java.util.zip.GZIPOutputStream(bytes).use { it.write(posts.toString().toByteArray()) }
        val count = posts.length()
        try {
            startActivity(Intent("app.inspectorradar.POSTS").setClassName("app.inspectorradar", "app.inspectorradar.MainActivity").putExtra("postsGz", bytes.toByteArray()))
            toast("Sent $count posts to Inspector Radar"); stopCollecting()
        } catch (_: android.content.ActivityNotFoundException) { toast("Install or update Inspector Radar first") }
    }

    /** Hands today's posts that are loaded in the open group to the Inspector Radar app. Only ever runs on a tap. */
    private fun sendToRadar() {
        if (openGroup() == null || !FacebookRules.isFacebook(web.url)) { toast("Open the group first"); return }
        val midnight = java.util.Calendar.getInstance().apply {
            set(java.util.Calendar.HOUR_OF_DAY, 0); set(java.util.Calendar.MINUTE, 0); set(java.util.Calendar.SECOND, 0); set(java.util.Calendar.MILLISECOND, 0)
        }.timeInMillis
        web.evaluateJavascript("$filterScript\n;JSON.stringify(window.__sbPosts($midnight));") { r ->
            val posts = try { org.json.JSONTokener(r ?: "").nextValue() as? String } catch (_: org.json.JSONException) { null }
            val count = try { org.json.JSONArray(posts ?: "[]").length() } catch (_: org.json.JSONException) { 0 }
            if (count == 0) { toast("No posts from today on this page. Scroll down to load some, then try again"); return@evaluateJavascript }
            withPhotos(org.json.JSONArray(posts), 20, 60) { ready ->
                try {
                    startActivity(Intent("app.inspectorradar.POSTS").setClassName("app.inspectorradar", "app.inspectorradar.MainActivity").putExtra("posts", ready.toString()))
                    toast("Sent $count ${if (count == 1) "post" else "posts"} to Inspector Radar")
                } catch (_: android.content.ActivityNotFoundException) { toast("Install or update Inspector Radar first") }
            }
        }
    }

    private fun paint() {
        filterButton.visibility = if (tab == "groups") View.VISIBLE else View.GONE
        radarButton.visibility = filterButton.visibility
        if (tab != "groups" && collecting) stopCollecting()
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
        radarButton = button("📍", "Send to Inspector Radar", 0f) { askRadar() }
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
        collectText = TextView(this).apply { textSize = 13f; setTextColor(Color.WHITE); setPadding((14 * dp).toInt(), (8 * dp).toInt(), 0, (8 * dp).toInt()) }
        collectStrip = LinearLayout(this).apply {
            gravity = Gravity.CENTER_VERTICAL; visibility = View.GONE; setBackgroundColor(Color.parseColor("#1d5fc4"))
            addView(collectText, LinearLayout.LayoutParams(0, -2, 1f))
            for ((label, action) in listOf<Pair<String, () -> Unit>>("Done" to { finishCollecting() }, "Cancel" to { stopCollecting() })) addView(TextView(this@FacebookActivity).apply {
                text = label; textSize = 15f; setTextColor(Color.WHITE); setTypeface(null, android.graphics.Typeface.BOLD); setPadding((14 * dp).toInt(), (14 * dp).toInt(), (14 * dp).toInt(), (14 * dp).toInt())
                setOnClickListener { action() }
            })
        }
        root.addView(collectStrip, LinearLayout.LayoutParams(-1, -2))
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
