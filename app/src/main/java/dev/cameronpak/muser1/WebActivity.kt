package dev.cameronpak.muser1

import android.app.Activity
import android.graphics.Color
import android.os.Bundle
import android.view.Gravity
import android.view.View
import android.webkit.WebView
import android.webkit.WebViewClient
import android.widget.FrameLayout
import android.widget.TextView

/**
 * Local addition: a plain page viewer for links Muse puts in the chat. The r1 has no browser and no
 * Back key: the round button closes the page, and a tap of the side button goes back.
 */
class WebActivity : Activity() {
    private lateinit var web: WebView
    override fun onCreate(state: Bundle?) {
        super.onCreate(state)
        val url = intent.getStringExtra("url").orEmpty()
        if (!url.startsWith("https://") && !url.startsWith("http://")) { finish(); return }
        web = WebView(this).apply {
            settings.javaScriptEnabled = true
            settings.domStorageEnabled = true
            settings.useWideViewPort = true
            settings.loadWithOverviewMode = true
            settings.builtInZoomControls = true
            settings.displayZoomControls = false
            webViewClient = WebViewClient() // links stay inside this viewer
            setBackgroundColor(Color.WHITE)
        }
        val density = resources.displayMetrics.density
        val close = TextView(this).apply {
            text = "\u2715"; textSize = 18f; setTextColor(MuseTheme.ink); gravity = Gravity.CENTER
            background = android.graphics.drawable.GradientDrawable().apply { shape = android.graphics.drawable.GradientDrawable.OVAL; setColor(MuseTheme.alpha(MuseTheme.panel, 210)) }
            contentDescription = "Close page"
            setOnClickListener { finish() }
        }
        val size = (46 * density).toInt()
        setContentView(FrameLayout(this).apply {
            setBackgroundColor(MuseTheme.background)
            addView(web, FrameLayout.LayoutParams(-1, -1))
            addView(close, FrameLayout.LayoutParams(size, size, Gravity.TOP or Gravity.END).apply { topMargin = (10 * density).toInt(); rightMargin = (10 * density).toInt() })
        })
        window.decorView.systemUiVisibility = View.SYSTEM_UI_FLAG_FULLSCREEN or View.SYSTEM_UI_FLAG_HIDE_NAVIGATION or View.SYSTEM_UI_FLAG_IMMERSIVE_STICKY
        web.loadUrl(url)
    }
    @Deprecated("Deprecated in Java")
    override fun onBackPressed() { if (::web.isInitialized && web.canGoBack()) web.goBack() else finish() }
    override fun onDestroy() { if (::web.isInitialized) web.destroy(); super.onDestroy() }
}
