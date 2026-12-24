package com.example.walkman

import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.webkit.CookieManager
import android.webkit.WebView
import android.webkit.WebViewClient
import androidx.appcompat.app.AppCompatActivity
import com.example.walkman.data.AppServices
import com.example.walkman.databinding.ActivityLoginBinding

/**
 * "Sign in with Google" in a WebView on music.youtube.com. Once Google's
 * session cookies (the SAPISID family) land, they are saved as the app's
 * session and this screen closes. The Finish button does the same check on
 * demand for flows that end somewhere unexpected.
 */
class LoginActivity : AppCompatActivity() {

    private lateinit var binding: ActivityLoginBinding
    private val handler = Handler(Looper.getMainLooper())
    private var poll: Runnable? = null
    private var finished = false
    @Volatile private var validating = false

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        AppServices.init(this)
        binding = ActivityLoginBinding.inflate(layoutInflater)
        setContentView(binding.root)

        val web = binding.webView
        web.settings.javaScriptEnabled = true
        web.settings.domStorageEnabled = true
        CookieManager.getInstance().setAcceptCookie(true)
        CookieManager.getInstance().setAcceptThirdPartyCookies(web, true)
        web.webViewClient = object : WebViewClient() {
            override fun onPageFinished(view: WebView?, url: String?) {
                CookieManager.getInstance().flush()
                checkCookies()
            }
        }
        web.loadUrl("https://music.youtube.com")

        binding.btnDone.setOnClickListener { checkCookies(finishAnyway = true) }
        binding.btnCancel.setOnClickListener { finish() }

        poll = object : Runnable {
            override fun run() {
                if (!finished) {
                    checkCookies()
                    handler.postDelayed(this, 2000)
                }
            }
        }
        handler.postDelayed(poll!!, 2000)
    }

    private fun checkCookies(finishAnyway: Boolean = false) {
        if (finished) return
        val store = AppServices.store
        // The three domains repeat cookie names with different values (HSID, SSID,
        // SIDCC…); keep the first (music.youtube.com's) value for each name.
        val cookies = com.example.walkman.data.SessionStore.dedupeCookieHeader(
            listOf(
                CookieManager.getInstance().getCookie("https://music.youtube.com"),
                CookieManager.getInstance().getCookie("https://www.youtube.com"),
                CookieManager.getInstance().getCookie("https://accounts.google.com")
            ).filterNotNull().joinToString("; ")
        )
        if (cookies.isNotBlank() && store.hasAuthCookie(cookies)) {
            store.cookie = cookies
            validateAndFinish()
        } else if (finishAnyway) {
            // Nothing usable yet: stay, the poll keeps watching.
            binding.btnDone.text = "Still waiting for sign-in…"
        }
    }

    /**
     * A SAPISID in the jar only means Google handed cookies over; it doesn't
     * prove YouTube takes them. Ask YouTube once (off the main thread): on a
     * signed-in answer the account's visitor id and account slot are stored
     * and this screen closes; otherwise keep waiting for the poll, the
     * WebView's cookies may still be rotating into place.
     */
    private fun validateAndFinish() {
        if (finished || validating) return
        validating = true
        Thread {
            val ok = runCatching { AppServices.api.validateSession() }
                .onFailure {
                    android.util.Log.w("WalkmanLogin", "session check failed: ${it.message}")
                }.getOrDefault(false)
            handler.post {
                validating = false
                if (ok && !finished) {
                    finished = true
                    setResult(RESULT_OK)
                    finish()
                } else if (!finished) {
                    binding.btnDone.text = "Still waiting for sign-in…"
                }
            }
        }.start()
    }

    override fun onDestroy() {
        poll?.let { handler.removeCallbacks(it) }
        binding.webView.destroy()
        super.onDestroy()
    }
}
