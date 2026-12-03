package pro.tvplayer.app

import android.annotation.SuppressLint
import android.graphics.Color
import android.net.Uri
import android.os.Bundle
import android.os.Message
import android.util.Log
import android.view.KeyEvent
import android.view.View
import android.view.ViewGroup
import android.view.WindowManager
import android.webkit.WebChromeClient
import android.webkit.WebResourceRequest
import android.webkit.WebResourceResponse
import android.webkit.WebSettings
import android.webkit.WebView
import android.webkit.WebViewClient
import android.widget.FrameLayout
import androidx.appcompat.app.AppCompatActivity

/**
 * Phase 0 validation spike.
 *
 * Single-screen WebView that loads a vidfast.vc embed and applies the smooth-UX
 * hardening described in the plan (autoplay, popup/ad blocking, fullscreen, D-pad back).
 * Goal: install on a real Android TV (home network) and confirm end-to-end playback.
 *
 * Override the content via adb, e.g.:
 *   adb shell am start -n pro.tvplayer.app/.SpikeWebViewActivity \
 *     -e url "https://vidfast.vc/movie/tt1645170"
 */
class SpikeWebViewActivity : AppCompatActivity() {

    private lateinit var rootLayout: FrameLayout
    private lateinit var webView: WebView

    private var customView: View? = null
    private var customViewCallback: WebChromeClient.CustomViewCallback? = null

    // Hosts we never want to load (popup/ad/resolver domains observed during testing).
    // Top-level navigations to these are cancelled; sub-resource requests are blocked.
    private val adHostSuffixes = listOf(
        // NOTE: do not add ".top" - vidfast serves its HLS playlists from *.top hosts
        // (e.g. moon.goldenkite.top); blocking it breaks playback with a CORS error.
        ".cfd", ".cyou", ".sbs", ".click", ".life", ".quest", ".bond",
        "doubleclick.net", "googlesyndication.com", "adservice.google.com",
        "popads.net", "propellerads.com", "onclickads", "adnxs.com"
    )

    private var blockingEnabled = true

    // The streaming content must stay on these hosts.
    private val allowedNavHosts = listOf("vidfast.vc", "vidfast.pro") // .pro = old domain, may still redirect

    @SuppressLint("SetJavaScriptEnabled")
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)

        window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)

        rootLayout = FrameLayout(this).apply {
            setBackgroundColor(Color.BLACK)
            layoutParams = ViewGroup.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.MATCH_PARENT
            )
        }

        webView = WebView(this)
        rootLayout.addView(
            webView,
            FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.MATCH_PARENT
            )
        )
        setContentView(rootLayout)

        // Debug aid: `-e block false` disables request blocking to isolate blocker issues.
        blockingEnabled = intent?.getStringExtra("block")?.lowercase() != "false"
        // Allow chrome://inspect remote debugging on debuggable builds.
        if (applicationInfo.flags and android.content.pm.ApplicationInfo.FLAG_DEBUGGABLE != 0) {
            WebView.setWebContentsDebuggingEnabled(true)
        }

        configureWebView()

        val url = intent?.getStringExtra("url") ?: DEFAULT_URL
        webView.loadUrl(url)
    }

    @SuppressLint("SetJavaScriptEnabled")
    private fun configureWebView() {
        webView.settings.apply {
            javaScriptEnabled = true
            domStorageEnabled = true
            mediaPlaybackRequiresUserGesture = false // allow autoplay
            loadWithOverviewMode = true
            useWideViewPort = true
            cacheMode = WebSettings.LOAD_DEFAULT
            // Block popups that need user gesture; we also reject onCreateWindow below.
            javaScriptCanOpenWindowsAutomatically = false
            setSupportMultipleWindows(false)
            mixedContentMode = WebSettings.MIXED_CONTENT_COMPATIBILITY_MODE
            // Debug aid: `-e ua "<user agent>"` overrides the User-Agent for device-comparison tests.
            intent?.getStringExtra("ua")?.let { userAgentString = it }
        }
        webView.isFocusable = true
        webView.isFocusableInTouchMode = true

        webView.webViewClient = object : WebViewClient() {
            override fun shouldOverrideUrlLoading(
                view: WebView,
                request: WebResourceRequest
            ): Boolean {
                val host = request.url.host ?: return false
                // Cancel any top-level navigation away from the streaming site (ad redirects).
                val allowed = allowedNavHosts.any { host == it || host.endsWith(".$it") }
                return if (allowed) false else true // true = we handled it (i.e. blocked)
            }

            override fun shouldInterceptRequest(
                view: WebView,
                request: WebResourceRequest
            ): WebResourceResponse? {
                val host = request.url.host ?: return null
                if (blockingEnabled && isAdHost(host)) {
                    Log.d(TAG, "blocked request: $host")
                    // Empty response (WebView reports it as a failed load) so the ad never runs.
                    return WebResourceResponse("text/plain", "utf-8", null)
                }
                return null
            }

            override fun onPageFinished(view: WebView, url: String?) {
                // Injected on every page load; the script ignores repeat injections.
                view.evaluateJavascript(tvNavScript, null)
            }
        }

        webView.webChromeClient = object : WebChromeClient() {
            // Reject popups / new windows entirely.
            override fun onCreateWindow(
                view: WebView,
                isDialog: Boolean,
                isUserGesture: Boolean,
                resultMsg: Message
            ): Boolean = false

            // Fullscreen video support (player requests fullscreen).
            override fun onShowCustomView(view: View, callback: CustomViewCallback) {
                if (customView != null) {
                    callback.onCustomViewHidden()
                    return
                }
                customView = view
                customViewCallback = callback
                rootLayout.addView(
                    view,
                    FrameLayout.LayoutParams(
                        ViewGroup.LayoutParams.MATCH_PARENT,
                        ViewGroup.LayoutParams.MATCH_PARENT
                    )
                )
                webView.visibility = View.GONE
            }

            override fun onHideCustomView() {
                val view = customView ?: return
                rootLayout.removeView(view)
                customView = null
                customViewCallback?.onCustomViewHidden()
                customViewCallback = null
                webView.visibility = View.VISIBLE
            }
        }
    }

    private fun isAdHost(host: String): Boolean =
        adHostSuffixes.any { host == it.trimStart('.') || host.endsWith(it) }

    /** Page-side remote navigation (assets/tvnav.js): highlight + click the player's buttons. */
    private val tvNavScript: String by lazy {
        assets.open("tvnav.js").bufferedReader().use { it.readText() }
    }

    /**
     * Remote keys go to the injected navigator instead of the WebView, because the
     * player has no keyboard support of its own. Both DOWN and UP are consumed so
     * the page never sees half a key press. Back is left to [onKeyDown].
     */
    override fun dispatchKeyEvent(event: KeyEvent): Boolean {
        val name = when (event.keyCode) {
            KeyEvent.KEYCODE_DPAD_LEFT -> "left"
            KeyEvent.KEYCODE_DPAD_RIGHT -> "right"
            KeyEvent.KEYCODE_DPAD_UP -> "up"
            KeyEvent.KEYCODE_DPAD_DOWN -> "down"
            KeyEvent.KEYCODE_DPAD_CENTER, KeyEvent.KEYCODE_ENTER,
            KeyEvent.KEYCODE_NUMPAD_ENTER -> "enter"
            KeyEvent.KEYCODE_MEDIA_PLAY_PAUSE -> "playpause"
            KeyEvent.KEYCODE_MEDIA_PLAY -> "play"
            KeyEvent.KEYCODE_MEDIA_PAUSE -> "pause"
            KeyEvent.KEYCODE_MEDIA_FAST_FORWARD -> "ffwd"
            KeyEvent.KEYCODE_MEDIA_REWIND -> "rewind"
            else -> return super.dispatchKeyEvent(event)
        }
        if (event.action == KeyEvent.ACTION_DOWN) {
            webView.evaluateJavascript(
                "window.__tvnav && window.__tvnav.key('$name')", null
            )
        }
        return true
    }

    override fun onKeyDown(keyCode: Int, event: KeyEvent?): Boolean {
        if (keyCode == KeyEvent.KEYCODE_BACK) {
            // If in fullscreen video, exit fullscreen first.
            if (customView != null) {
                webView.webChromeClient?.onHideCustomView()
                return true
            }
            if (webView.canGoBack()) {
                webView.goBack()
                return true
            }
        }
        return super.onKeyDown(keyCode, event)
    }

    override fun onPause() {
        super.onPause()
        webView.onPause()
    }

    override fun onResume() {
        super.onResume()
        webView.onResume()
    }

    override fun onDestroy() {
        rootLayout.removeView(webView)
        webView.destroy()
        super.onDestroy()
    }

    companion object {
        private const val TAG = "TvPlayer"
        private const val DEFAULT_URL = "https://vidfast.vc/movie/tt1645170"
    }
}
