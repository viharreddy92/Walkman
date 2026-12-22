package com.example.walkman.ui

import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.os.Handler
import android.os.Looper
import android.util.LruCache
import android.widget.ImageView
import com.example.walkman.data.InnerTubeClient
import okhttp3.Request
import java.util.concurrent.Executors

/** Tiny thumbnail loader: memory cache + OkHttp, no extra dependency. */
object ArtworkLoader {
    private val io = Executors.newFixedThreadPool(4)
    private val main = Handler(Looper.getMainLooper())
    private val client = InnerTubeClient.defaultClient()
    private val cache: LruCache<String, Bitmap> = object : LruCache<String, Bitmap>(64 * 1024) {
        override fun sizeOf(key: String, value: Bitmap): Int = value.byteCount / 1024
    }

    fun loadInto(view: ImageView?, url: String?) {
        if (view == null) return
        if (url.isNullOrBlank()) {
            view.setImageBitmap(null)
            return
        }
        cache.get(url)?.let { view.setImageBitmap(it); return }
        view.setTag(url)
        io.execute {
            val bitmap = runCatching {
                val req = Request.Builder().url(url).get().build()
                client.newCall(req).execute().use { resp ->
                    if (!resp.isSuccessful) null
                    else BitmapFactory.decodeStream(resp.body.byteStream())
                }
            }.getOrNull() ?: return@execute
            cache.put(url, bitmap)
            main.post {
                if (view.getTag() == url) view.setImageBitmap(bitmap)
            }
        }
    }
}
