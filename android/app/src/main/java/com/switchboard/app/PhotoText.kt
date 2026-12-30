package com.switchboard.app

import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import com.google.android.gms.common.moduleinstall.ModuleInstall
import com.google.android.gms.common.moduleinstall.ModuleInstallRequest
import com.google.android.gms.tasks.Tasks
import com.google.mlkit.common.MlKit
import com.google.mlkit.vision.common.InputImage
import com.google.mlkit.vision.text.TextRecognition
import com.google.mlkit.vision.text.latin.TextRecognizerOptions
import org.json.JSONArray
import org.json.JSONObject
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit

/**
 * Reads the words on signs in the photos of noted posts, for Inspector Radar. It happens on the phone; the photo is
 * dropped straight after, and only the words are passed on.
 */
object PhotoText {
    private val http by lazy { okhttp3.OkHttpClient.Builder().callTimeout(12, TimeUnit.SECONDS).build() }
    private val reader by lazy { TextRecognition.getClient(TextRecognizerOptions.DEFAULT_OPTIONS) }

    /** The reader is a part of Google Play services that the phone fetches once. Asks for it early, so it's there when needed. */
    fun prepare(context: Context) {
        try {
            // Google starts this by itself only in an app's main process, and Facebook runs in its own.
            MlKit.initialize(context.applicationContext)
            ModuleInstall.getClient(context).installModules(ModuleInstallRequest.newBuilder().addApi(reader).build())
        } catch (_: Exception) {} catch (_: LinkageError) {}
    }

    /** The lines of text in a picture, joined by " / ". Empty if there are none or they can't be read. */
    fun read(picture: Bitmap): String = try {
        Tasks.await(reader.process(InputImage.fromBitmap(picture, 0)), 10, TimeUnit.SECONDS).textBlocks.flatMap { it.lines }.map { clean(it.text) }.filter { it.length > 1 }.distinct().joinToString(" / ")
    } catch (_: Exception) { "" } catch (_: LinkageError) { "" }

    private fun clean(s: String) = s.replace(Regex("[\\u27e6\\u27e7/\\s]+"), " ").trim()

    /** Only pictures from Facebook's own picture servers, and none that are unreasonably big. */
    private fun fetch(url: String): Bitmap? {
        val u = android.net.Uri.parse(url); val host = u.host ?: return null
        if (u.scheme != "https" || !(host.endsWith(".fbcdn.net") || host.endsWith(".fbsbx.com"))) return null
        return try {
            http.newCall(okhttp3.Request.Builder().url(url).build()).execute().use { r ->
                val body = r.body; if (!r.isSuccessful || body == null || body.contentLength() > 8_000_000) return null
                val bytes = body.bytes(); if (bytes.size > 8_000_000) return null
                val size = BitmapFactory.Options().apply { inJustDecodeBounds = true }; BitmapFactory.decodeByteArray(bytes, 0, bytes.size, size)
                var by = 1; while (maxOf(size.outWidth, size.outHeight) / by > 2400) by *= 2
                BitmapFactory.decodeByteArray(bytes, 0, bytes.size, BitmapFactory.Options().apply { inSampleSize = by })
            }
        } catch (_: Exception) { null } catch (_: OutOfMemoryError) { null }
    }

    /**
     * Adds what each post's photo says to the end of its text and takes the picture's address out. Slow, so not for the
     * main thread. Photos not read by the deadline are skipped; the posts themselves always come back.
     */
    fun addTo(posts: JSONArray, seconds: Long, most: Int): Int {
        val pool = Executors.newFixedThreadPool(3); var left = most
        val jobs = (0 until posts.length()).map { posts.getJSONObject(it) }.map { o ->
            val url = o.optString("img"); val alt = o.optString("alt"); o.remove("img"); o.remove("alt")
            // Facebook sometimes describes the words in a photo itself: "May be an image of 2 people and text that says '58 Toorak'".
            val said = Regex("text(?: that says)? ['\"\u2018\u201c](.+)['\"\u2019\u201d]").find(alt)?.groupValues?.get(1)?.let { clean(it) } ?: ""
            o to pool.submit<String> { if (url.isEmpty()) said else fetch(url)?.let { read(it) }?.ifEmpty { said } ?: said }.takeIf { (url.isNotEmpty() || said.isNotEmpty()) && left-- > 0 }
        }
        val end = System.nanoTime() + TimeUnit.SECONDS.toNanos(seconds); var found = 0
        for ((o, job) in jobs) {
            val words = try { job?.get(maxOf(1, end - System.nanoTime()), TimeUnit.NANOSECONDS) ?: "" } catch (_: Exception) { "" }
            if (words.isNotEmpty()) { found++; o.put("text", o.getString("text").take(300) + " \u27e6photo:" + words.take(180) + "\u27e7") }
        }
        pool.shutdownNow(); return found
    }
}
