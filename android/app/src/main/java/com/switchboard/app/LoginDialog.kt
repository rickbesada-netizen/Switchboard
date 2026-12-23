package com.switchboard.app

import android.annotation.SuppressLint
import android.app.Dialog
import android.graphics.Color
import android.net.Uri
import android.os.Handler
import android.os.Looper
import android.view.Gravity
import android.view.ViewGroup
import android.view.WindowManager
import android.webkit.CookieManager
import android.webkit.WebResourceRequest
import android.webkit.WebView
import android.webkit.WebViewClient
import android.widget.Button
import android.widget.LinearLayout
import android.widget.TextView
import androidx.appcompat.app.AppCompatActivity
import androidx.core.view.ViewCompat
import androidx.core.view.WindowInsetsCompat

/**
 * Shows the real Instagram / Facebook login page. Once the site has signed you in, its cookies are handed
 * to Switchboard, which passes them to the server that runs your accounts. The password is typed into the
 * site's own page and is never read by the app.
 */
class LoginDialog(
    private val activity: AppCompatActivity,
    private val network: String,
    private val done: (String?) -> Unit,
) {
    companion object {
        private class Site(val label: String, val login: String, val home: String, val cookie: String)
        // Fixed list: the page can only ask for one of these, never for any address
        private val SITES = mapOf(
            "instagram" to Site("Instagram", "https://www.instagram.com/accounts/login/", "https://www.instagram.com", "sessionid"),
            "messenger" to Site("Facebook", "https://www.facebook.com/login", "https://www.facebook.com", "c_user"),
        )
    }

    private val main = Handler(Looper.getMainLooper())
    private var finished = false
    private var seenAt = 0L

    private fun value(cookies: String?, name: String): String? =
        cookies?.split(";")?.map { it.trim() }?.firstOrNull { it.startsWith("$name=") }?.substringAfter("=")?.takeIf { it.isNotBlank() }

    @SuppressLint("SetJavaScriptEnabled")
    fun show() {
        val site = SITES[network] ?: return done(null)
        val cm = CookieManager.getInstance()
        cm.setAcceptCookie(true)
        // start signed out, so every account gets its own login
        cm.removeAllCookies { main.post { if (!activity.isFinishing) open(site, cm) else done(null) } }
    }

    @SuppressLint("SetJavaScriptEnabled")
    private fun open(site: Site, cm: CookieManager) {
        val dialog = Dialog(activity, android.R.style.Theme_Black_NoTitleBar)
        val dp = activity.resources.displayMetrics.density
        val root = LinearLayout(activity).apply { orientation = LinearLayout.VERTICAL; setBackgroundColor(Color.parseColor("#12151c")) }
        val bar = LinearLayout(activity).apply { gravity = Gravity.CENTER_VERTICAL; setPadding((14 * dp).toInt(), 0, (6 * dp).toInt(), 0) }
        val title = TextView(activity).apply { text = "Log in to ${site.label}"; textSize = 17f; setTextColor(Color.WHITE) }
        val close = Button(activity, null, android.R.attr.borderlessButtonStyle).apply { text = "Cancel"; setTextColor(Color.parseColor("#9d8bff")) }
        bar.addView(title, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))
        bar.addView(close)
        val view = WebView(activity)
        root.addView(bar, LinearLayout.LayoutParams(-1, ViewGroup.LayoutParams.WRAP_CONTENT))
        root.addView(view, LinearLayout.LayoutParams(-1, 0, 1f))
        ViewCompat.setOnApplyWindowInsetsListener(root) { v, insets ->
            val b = insets.getInsets(WindowInsetsCompat.Type.systemBars() or WindowInsetsCompat.Type.displayCutout())
            val ime = insets.getInsets(WindowInsetsCompat.Type.ime())
            v.setPadding(b.left, b.top, b.right, maxOf(b.bottom, ime.bottom))
            WindowInsetsCompat.CONSUMED
        }

        view.settings.javaScriptEnabled = true
        view.settings.domStorageEnabled = true
        view.settings.allowFileAccess = false
        cm.setAcceptThirdPartyCookies(view, true)

        fun finish(cookies: String?) {
            if (finished) return
            finished = true
            main.removeCallbacksAndMessages(null)
            try { dialog.dismiss() } catch (_: Exception) {}
            view.stopLoading()
            view.destroy()
            cm.removeAllCookies(null) // the server uses this login from here on
            cm.flush()
            done(cookies)
        }

        view.webViewClient = object : WebViewClient() {
            // stay on the web page instead of jumping to the installed Instagram / Facebook app
            override fun shouldOverrideUrlLoading(v: WebView, req: WebResourceRequest): Boolean = req.url.scheme != "https"
        }
        val check = object : Runnable {
            override fun run() {
                if (finished) return
                val cookies = cm.getCookie(site.home)
                val path = view.url?.let { Uri.parse(it).path } ?: ""
                val extraStep = Regex("checkpoint|challenge|two_factor|two_step").containsMatchIn(path)
                if (value(cookies, site.cookie) != null && !extraStep) {
                    if (seenAt == 0L) { seenAt = System.currentTimeMillis(); title.text = "Logged in, finishing..." }
                    // a few seconds for the site to set the rest of its cookies
                    if (System.currentTimeMillis() - seenAt > 3500) { finish(cm.getCookie(site.home)); return }
                } else if (seenAt != 0L) { seenAt = 0L; title.text = "Log in to ${site.label}" }
                main.postDelayed(this, 700)
            }
        }
        close.setOnClickListener { finish(null) }
        dialog.setOnCancelListener { finish(null) }
        dialog.setContentView(root)
        dialog.window?.apply {
            setLayout(WindowManager.LayoutParams.MATCH_PARENT, WindowManager.LayoutParams.MATCH_PARENT)
            androidx.core.view.WindowCompat.setDecorFitsSystemWindows(this, false)
        }
        dialog.show()
        view.loadUrl(site.login)
        main.postDelayed(check, 1000)
    }
}
