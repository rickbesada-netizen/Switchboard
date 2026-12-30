package com.switchboard.app
import android.graphics.*
import android.util.Log
import androidx.test.platform.app.InstrumentationRegistry
import org.json.*
import org.junit.Assert.*
import org.junit.Test
class PhotoTextTest {
    @Test fun readsASign() {
        val c = InstrumentationRegistry.getInstrumentation().targetContext
        val b = Bitmap.createBitmap(1080, 1440, Bitmap.Config.ARGB_8888); val k = Canvas(b); k.drawColor(Color.rgb(150, 170, 190))
        val p = Paint(Paint.ANTI_ALIAS_FLAG); k.rotate(-6f, 800f, 500f)
        p.color = Color.WHITE; k.drawRect(720f, 470f, 890f, 510f, p); p.color = Color.rgb(60, 70, 80); k.drawRect(720f, 512f, 890f, 548f, p)
        p.textSize = 20f; k.drawText("South Yarra Station", 728f, 488f, p); p.textSize = 13f; k.drawText("on Toorak Rd", 765f, 505f, p); p.color = Color.WHITE; p.textSize = 22f; k.drawText("58  Toorak", 745f, 538f, p)
        PhotoText.prepare(c); var got = ""; val t = System.currentTimeMillis()
        while (got.isEmpty() && System.currentTimeMillis() - t < 240000) { got = PhotoText.read(b); if (got.isEmpty()) Thread.sleep(3000) }
        Log.i("PHOTOTEST", "read after ${System.currentTimeMillis() - t} ms: $got")
        val s = System.currentTimeMillis(); PhotoText.read(b); Log.i("PHOTOTEST", "second read ${System.currentTimeMillis() - s} ms")
        val a = JSONArray("""[{"text":"x","img":"https://evil.example/a.png"},{"text":"y","img":"","alt":"May be an image of 2 people and text that says '58 Toorak'"},{"text":"z"}]""")
        PhotoText.addTo(a, 10, 9); Log.i("PHOTOTEST", a.toString()); assertEquals(3, a.length()); assertFalse(a.getJSONObject(0).has("img")); assertTrue(a.getJSONObject(1).getString("text").contains("58 Toorak"))
        assertTrue("read: $got", got.contains("Toorak") && got.contains("58"))
    }
}
