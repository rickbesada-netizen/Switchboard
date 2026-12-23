package com.switchboard.app

import android.app.Activity
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.os.Handler
import android.os.Looper
import android.provider.Settings
import androidx.appcompat.app.AlertDialog
import androidx.core.app.NotificationCompat
import androidx.core.content.FileProvider
import okhttp3.Request
import org.json.JSONObject
import java.io.File
import java.util.concurrent.TimeUnit
import kotlin.concurrent.thread

/** Finds new versions on GitHub, downloads them inside the app and hands them to Android's installer. */
object Updater {
    const val EXTRA_UPDATE = "update"
    private const val REPO = "https://github.com/${MainActivity.REPO}/releases"
    private const val CHANNEL = "updates"
    private const val NOTE = 2
    private val main = Handler(Looper.getMainLooper())
    private val http by lazy { Prefs.http.newBuilder().connectTimeout(15, TimeUnit.SECONDS).readTimeout(60, TimeUnit.SECONDS).build() }

    @Volatile private var checkedAt = 0L
    @Volatile private var downloading = false
    private var dialog: AlertDialog? = null
    private var waiting: File? = null // downloaded, waiting for the "install unknown apps" permission

    private fun prefs(ctx: Context) = ctx.getSharedPreferences("switchboard-ui", 0)

    fun newer(a: String, b: String): Boolean {
        val x = a.split(".").map { it.toIntOrNull() ?: 0 }
        val y = b.split(".").map { it.toIntOrNull() ?: 0 }
        for (i in 0 until maxOf(x.size, y.size)) {
            val p = x.getOrElse(i) { 0 }; val q = y.getOrElse(i) { 0 }
            if (p != q) return p > q
        }
        return false
    }

    /**
     * The newest version number. Read from where /releases/latest redirects to: GitHub's API only allows 60
     * lookups an hour per address, and a mobile network shares one address between many people.
     */
    private fun latest(): String {
        val client = http.newBuilder().followRedirects(false).build()
        client.newCall(Request.Builder().url("$REPO/latest").head().build()).execute().use { res ->
            val to = res.header("Location") ?: throw Exception("GitHub answered ${res.code}")
            return Regex("/tag/v(\\d+(?:\\.\\d+)+)$").find(to)?.groupValues?.get(1) ?: throw Exception("No version found")
        }
    }

    private fun tell(page: ((JSONObject) -> Unit)?, state: String, version: String? = null, extra: JSONObject.() -> Unit = {}) {
        val o = JSONObject().put("state", state)
        if (version != null) o.put("version", version)
        o.extra()
        main.post { page?.invoke(o) }
    }

    /** From the app: on opening it, on coming back to it, and from the button in Settings (asked) */
    fun check(activity: Activity, asked: Boolean, page: (JSONObject) -> Unit) {
        val now = System.currentTimeMillis()
        if (downloading || (!asked && now - checkedAt < 10 * 60000L)) return
        checkedAt = now
        if (asked) tell(page, "checking")
        thread {
            try {
                val v = latest()
                if (!newer(v, BuildConfig.VERSION_NAME)) { tell(page, "latest"); clean(activity); return@thread }
                tell(page, "available", v)
                val p = prefs(activity)
                val later = p.getString("updLater", "") == v && now - p.getLong("updLaterAt", 0) < 12 * 3600000L
                if (asked || !later) main.post { offer(activity, v, page) }
            } catch (e: Exception) {
                checkedAt = 0
                if (asked) tell(page, "error") { put("error", e.message ?: "no connection") }
            }
        }
    }

    private fun offer(activity: Activity, v: String, page: (JSONObject) -> Unit) {
        if (activity.isFinishing || activity.isDestroyed || dialog?.isShowing == true) return
        dialog = AlertDialog.Builder(activity)
            .setTitle("Update available")
            .setMessage("Switchboard $v is ready to download (you have ${BuildConfig.VERSION_NAME}).")
            .setPositiveButton("Update") { _, _ -> download(activity, v, page) }
            .setNegativeButton("Later") { _, _ -> prefs(activity).edit().putString("updLater", v).putLong("updLaterAt", System.currentTimeMillis()).apply() }
            .show()
    }

    private fun folder(ctx: Context) = File(ctx.cacheDir, "updates").apply { mkdirs() }
    private fun clean(ctx: Context) { folder(ctx).listFiles()?.forEach { it.delete() } }

    /** A complete Switchboard package, newer than this one (Android itself checks that the signature matches) */
    @Suppress("DEPRECATION")
    private fun good(ctx: Context, f: File): Boolean {
        val i = ctx.packageManager.getPackageArchiveInfo(f.path, 0) ?: return false
        return i.packageName == ctx.packageName && i.versionCode > BuildConfig.VERSION_CODE
    }

    private fun download(activity: Activity, v: String, page: (JSONObject) -> Unit) {
        if (downloading) return
        downloading = true
        tell(page, "downloading", v)
        thread {
            try {
                val file = File(folder(activity), "Switchboard-$v.apk")
                if (!file.exists() || !good(activity, file)) {
                    clean(activity)
                    val part = File(folder(activity), "part")
                    http.newCall(Request.Builder().url("$REPO/download/v$v/Switchboard.apk").build()).execute().use { res ->
                        if (!res.isSuccessful) throw Exception("GitHub answered ${res.code}")
                        val body = res.body ?: throw Exception("empty download")
                        val total = body.contentLength()
                        var done = 0L
                        var shown = -1
                        part.outputStream().use { out ->
                            body.byteStream().use { input ->
                                val buf = ByteArray(64 * 1024)
                                while (true) {
                                    val n = input.read(buf)
                                    if (n < 0) break
                                    out.write(buf, 0, n)
                                    done += n
                                    val pc = if (total > 0) (done * 100 / total).toInt() else 0
                                    if (pc != shown) { shown = pc; tell(page, "downloading", v) { put("percent", pc) } }
                                }
                            }
                        }
                        if (total > 0 && done != total) throw Exception("the download was cut off")
                    }
                    if (!good(activity, part)) throw Exception("the download is damaged")
                    if (!part.renameTo(file)) throw Exception("could not save the download")
                }
                tell(page, "available", v)
                main.post { install(activity, file) }
            } catch (e: Exception) {
                tell(page, "error", v) { put("error", e.message ?: "download failed") }
            } finally { downloading = false }
        }
    }

    private fun install(activity: Activity, file: File) {
        if (!activity.packageManager.canRequestPackageInstalls()) {
            waiting = file
            AlertDialog.Builder(activity)
                .setTitle("One-time permission")
                .setMessage("Android needs your OK before Switchboard can install its own updates. Turn on the switch on the next screen, then come back.")
                .setPositiveButton("Continue") { _, _ ->
                    try { activity.startActivity(Intent(Settings.ACTION_MANAGE_UNKNOWN_APP_SOURCES, Uri.parse("package:${activity.packageName}"))) } catch (_: Exception) { browser(activity) }
                }
                .setNegativeButton("Cancel") { _, _ -> waiting = null }.show()
            return
        }
        waiting = null
        try {
            val uri = FileProvider.getUriForFile(activity, "${activity.packageName}.files", file)
            activity.startActivity(Intent(Intent.ACTION_VIEW).setDataAndType(uri, "application/vnd.android.package-archive")
                .addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_ACTIVITY_NEW_TASK))
        } catch (_: Exception) { browser(activity) }
    }
    private fun browser(activity: Activity) {
        try { activity.startActivity(Intent(Intent.ACTION_VIEW, Uri.parse("$REPO/latest/download/Switchboard.apk"))) } catch (_: Exception) {}
    }

    /** Back in the app: carry on if the permission was just given */
    fun resume(activity: Activity) {
        val f = waiting ?: return
        if (activity.packageManager.canRequestPackageInstalls() && f.exists()) install(activity, f)
    }

    /** While the app is closed: one notification for each new version. Call off the main thread. */
    fun checkInBackground(ctx: Context) {
        if (MainActivity.visible) return
        val v = try { latest() } catch (_: Exception) { return }
        if (!newer(v, BuildConfig.VERSION_NAME) || prefs(ctx).getString("updNotified", "") == v) return
        val nm = ctx.getSystemService(NotificationManager::class.java)
        nm.createNotificationChannel(NotificationChannel(CHANNEL, "App updates", NotificationManager.IMPORTANCE_DEFAULT))
        val open = PendingIntent.getActivity(ctx, NOTE, Intent(ctx, MainActivity::class.java).putExtra(EXTRA_UPDATE, true).addFlags(Intent.FLAG_ACTIVITY_SINGLE_TOP),
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT)
        val n = NotificationCompat.Builder(ctx, CHANNEL).setSmallIcon(R.drawable.ic_stat_sb)
            .setContentTitle("Switchboard update").setContentText("Version $v is available. Tap to update.")
            .setAutoCancel(true).setContentIntent(open).build()
        try { nm.notify(NOTE, n) } catch (_: SecurityException) { return }
        prefs(ctx).edit().putString("updNotified", v).apply()
    }
}
