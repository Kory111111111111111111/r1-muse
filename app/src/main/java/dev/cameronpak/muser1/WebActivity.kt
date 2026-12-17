package dev.cameronpak.muser1

import android.app.Activity
import android.graphics.Color
import android.graphics.drawable.GradientDrawable
import android.graphics.drawable.StateListDrawable
import android.os.Build
import android.os.Bundle
import android.view.Gravity
import android.view.View
import android.webkit.WebChromeClient
import android.webkit.WebView
import android.webkit.WebViewClient
import android.widget.FrameLayout
import android.widget.TextView
import android.window.OnBackInvokedCallback
import android.window.OnBackInvokedDispatcher

/**
 * Page viewer for links Muse puts in the chat. The r1 has no browser and no Back key, so the round
 * button closes the page and a tap of the side button goes back.
 */
class WebActivity : Activity() {
    private lateinit var web: WebView
    private var backCallback: OnBackInvokedCallback? = null
    override fun onCreate(state: Bundle?) {
        super.onCreate(state)
        val url = intent.getStringExtra("url").orEmpty()
        // A Space: its files come from this app's own copy of the bundle, fetched from the workspace as needed.
        val slug = intent.getStringExtra("space").orEmpty()
        val space = SpaceFiles.slug.matches(slug)
        if (!space && !url.startsWith("https://") && !url.startsWith("http://")) { finish(); return }
        val density = resources.displayMetrics.density
        val progress = View(this).apply {
            setBackgroundColor(MuseTheme.accentBright(this@WebActivity))
            pivotX = 0f
            scaleX = 0f
        }
        web = WebView(this).apply {
            settings.javaScriptEnabled = true
            settings.domStorageEnabled = true
            settings.useWideViewPort = true
            settings.loadWithOverviewMode = true
            settings.builtInZoomControls = true
            settings.displayZoomControls = false
            settings.allowFileAccess = false
            if (space) { settings.builtInZoomControls = false; settings.mediaPlaybackRequiresUserGesture = false }
            webViewClient = if (!space) WebViewClient() /* links stay inside this viewer */ else object : WebViewClient() {
                override fun shouldInterceptRequest(view: WebView, request: android.webkit.WebResourceRequest): android.webkit.WebResourceResponse? {
                    if (request.url.host != SpaceFiles.host(slug)) return null // the open web, such as a font
                    val path = request.url.path.orEmpty().trimStart('/').ifBlank { "index.html" }
                    val bytes = if (request.method == "GET") SpaceFiles.read(this@WebActivity, slug, path) else null
                    android.util.Log.i("MuseR1", "space file: " + (if (bytes == null) "missing" else "ok") + " ." + path.substringAfterLast('.', "") + " " + request.method)
                    return if (bytes == null) android.webkit.WebResourceResponse("text/plain", "UTF-8", 404, "Not Found", emptyMap(), java.io.ByteArrayInputStream(ByteArray(0)))
                    else android.webkit.WebResourceResponse(SpaceFiles.mime(path), if (SpaceFiles.mime(path).startsWith("text/") || path.endsWith(".json")) "UTF-8" else null, java.io.ByteArrayInputStream(bytes))
                }
            }
            webChromeClient = object : WebChromeClient() {
                override fun onProgressChanged(view: WebView?, newProgress: Int) {
                    progress.visibility = if (newProgress in 1..99) View.VISIBLE else View.GONE
                    progress.scaleX = (newProgress / 100f).coerceIn(0f, 1f)
                }
            }
            setBackgroundColor(Color.WHITE)
        }
        val closeNormal = GradientDrawable().apply { shape = GradientDrawable.OVAL; setColor(MuseTheme.alpha(MuseTheme.panel, 215)) }
        val closePressed = GradientDrawable().apply { shape = GradientDrawable.OVAL; setColor(MuseTheme.mix(MuseTheme.panel, MuseTheme.ink, MuseTheme.State.PRESSED)) }
        val close = TextView(this).apply {
            text = "\u2715"; textSize = 18f; setTextColor(MuseTheme.ink); gravity = Gravity.CENTER
            background = StateListDrawable().apply {
                addState(intArrayOf(android.R.attr.state_pressed), closePressed)
                addState(intArrayOf(), closeNormal)
            }
            contentDescription = "Close page"
            setOnClickListener { MuseTheme.haptic(this, MuseTheme.Haptic.TAP); finish() }
        }
        val size = (48 * density).toInt()
        setContentView(FrameLayout(this).apply {
            setBackgroundColor(MuseTheme.background)
            addView(web, FrameLayout.LayoutParams(-1, -1))
            addView(progress, FrameLayout.LayoutParams(-1, (3 * density).toInt().coerceAtLeast(2), Gravity.TOP))
            addView(close, FrameLayout.LayoutParams(size, size, Gravity.TOP or Gravity.END).apply { topMargin = (10 * density).toInt(); rightMargin = (10 * density).toInt() })
        })
        if (Build.VERSION.SDK_INT >= 33) {
            backCallback = OnBackInvokedCallback { handleBack() }.also {
                onBackInvokedDispatcher.registerOnBackInvokedCallback(OnBackInvokedDispatcher.PRIORITY_DEFAULT, it)
            }
        }
        @Suppress("DEPRECATION")
        window.decorView.systemUiVisibility = View.SYSTEM_UI_FLAG_FULLSCREEN or View.SYSTEM_UI_FLAG_HIDE_NAVIGATION or View.SYSTEM_UI_FLAG_IMMERSIVE_STICKY
        web.loadUrl(if (space) "https://" + SpaceFiles.host(slug) + "/index.html" else url)
    }
    private fun handleBack() {
        if (::web.isInitialized && web.canGoBack()) web.goBack() else finish()
    }
    @Deprecated("Deprecated in Java")
    override fun onBackPressed() { handleBack() }
    override fun onDestroy() {
        if (Build.VERSION.SDK_INT >= 33) backCallback?.let { onBackInvokedDispatcher.unregisterOnBackInvokedCallback(it) }
        if (::web.isInitialized) web.destroy()
        super.onDestroy()
    }
}
