package com.kmk.turkishtv

import android.annotation.SuppressLint
import android.app.Activity
import android.os.Build
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.view.Gravity
import android.view.KeyEvent
import android.view.View
import android.webkit.ConsoleMessage
import android.webkit.JavascriptInterface
import android.webkit.WebChromeClient
import android.webkit.WebSettings
import android.webkit.WebView
import android.webkit.WebViewClient
import android.widget.FrameLayout
import android.widget.LinearLayout
import android.widget.TextView

/**
 * Trailers, played in-app through YouTube's embedded player.
 *
 * Three things had to be right, and earlier attempts got each of them wrong
 * in turn:
 *
 *  - Handing the video to the YouTube TV app does not work: on a cold start
 *    it shows the account picker and loses the deep link, so you choose a
 *    profile and land on YouTube's home screen instead of the trailer.
 *  - The embed needs a REAL https origin. Building the page locally with
 *    loadDataWithBaseURL left the iframe's parent without one and YouTube
 *    refused to play. The page is served by our own server (/trailer/{id}),
 *    so the embed sees a legitimate origin and referrer.
 *  - The status text and the escape hatch were added to the frame BEFORE
 *    the WebView, so the opaque WebView was drawn over both. A trailer that
 *    failed gave a black screen, no message, and a button that was focusable
 *    but invisible. The overlay now goes on last, and is removed the moment
 *    the player reports it is actually playing.
 *
 * Extraction was ruled out: YouTube answers LOGIN_REQUIRED, "sign in to
 * confirm you're not a bot", to the VPS's datacenter IP.
 *
 * The server page reports player state back through the WahabTrailer
 * bridge, so this screen reacts to what happened rather than to a timer.
 * Every state is also written to the diagnostics log: a trailer failing on
 * a TV in another house is not something that can be reproduced here.
 */
class TrailerActivity : Activity() {

    companion object {
        /** backstop for the page's JS never running at all */
        private const val DEAD_PAGE_MS = 16_000L
    }

    private var web: WebView? = null
    private val handler = Handler(Looper.getMainLooper())
    private var ytId = ""
    private var title = ""
    private var playing = false
    private var settled = false

    private lateinit var panel: LinearLayout
    private lateinit var status: TextView
    private lateinit var fallback: TextView
    private var toast: TextView? = null

    @SuppressLint("SetJavaScriptEnabled", "AddJavascriptInterface")
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)

        ytId = intent.getStringExtra("ytId") ?: run { finish(); return }
        title = intent.getStringExtra("title") ?: ""

        val root = FrameLayout(this).apply { setBackgroundColor(0xFF000000.toInt()) }

        // ---- the player, underneath ----
        val w = WebView(this)
        web = w
        w.settings.apply {
            javaScriptEnabled = true
            domStorageEnabled = true
            mediaPlaybackRequiresUserGesture = false
            loadWithOverviewMode = true
            useWideViewPort = true
            cacheMode = WebSettings.LOAD_DEFAULT
            // an old TV WebView can get served a layout the player refuses
            userAgentString = userAgentString.replace("; wv", "")
        }
        w.setBackgroundColor(0xFF000000.toInt())
        w.addJavascriptInterface(Bridge(), "WahabTrailer")
        w.webChromeClient = object : WebChromeClient() {
            override fun onConsoleMessage(m: ConsoleMessage?): Boolean {
                if (m != null && m.messageLevel() == ConsoleMessage.MessageLevel.ERROR) {
                    Diag.warn("trailer", "console", mapOf(
                        "msg" to m.message(), "line" to m.lineNumber()))
                }
                return true
            }
        }
        w.webViewClient = object : WebViewClient() {
            override fun onPageFinished(view: WebView?, url: String?) {
                Diag.log("trailer", "page loaded", mapOf("yt" to ytId))
            }
            override fun onReceivedError(view: WebView?, req: android.webkit.WebResourceRequest?,
                                         err: android.webkit.WebResourceError?) {
                if (req?.isForMainFrame != true) return
                Diag.error("trailer", "page failed", mapOf(
                    "yt" to ytId,
                    "code" to (if (Build.VERSION.SDK_INT >= 23) err?.errorCode else null)))
                giveUp("The trailer page could not be reached")
            }
        }
        root.addView(w, FrameLayout.LayoutParams(
            FrameLayout.LayoutParams.MATCH_PARENT, FrameLayout.LayoutParams.MATCH_PARENT))

        // ---- the overlay, on top, so it can actually be seen ----
        panel = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            gravity = Gravity.CENTER
            setBackgroundColor(0xFF000000.toInt())
        }
        status = TextView(this).apply {
            text = if (title.isEmpty()) "Loading trailer…" else "Loading trailer…\n$title"
            setTextColor(resources.getColor(R.color.text_soft))
            textSize = 15f
            gravity = Gravity.CENTER
        }
        fallback = TextView(this).apply {
            text = "▶  Open in the YouTube app"
            setTextColor(resources.getColor(R.color.btn_primary_text))
            setBackgroundResource(R.drawable.btn_primary)
            textSize = 15f
            isFocusable = true
            isClickable = true
            val p = Ui.dp(this@TrailerActivity, 18)
            setPadding(p, p / 2, p, p / 2)
            visibility = View.GONE
            setOnClickListener {
                Diag.log("trailer", "handed to youtube app", mapOf("yt" to ytId))
                Extras.openInYouTube(this@TrailerActivity, ytId, title)
                finish()
            }
        }
        panel.addView(status)
        panel.addView(fallback, LinearLayout.LayoutParams(
            LinearLayout.LayoutParams.WRAP_CONTENT, LinearLayout.LayoutParams.WRAP_CONTENT
        ).apply { topMargin = Ui.dp(this@TrailerActivity, 18); gravity = Gravity.CENTER })
        root.addView(panel, FrameLayout.LayoutParams(
            FrameLayout.LayoutParams.MATCH_PARENT, FrameLayout.LayoutParams.MATCH_PARENT))

        setContentView(root)

        Diag.log("trailer", "opening", mapOf(
            "yt" to ytId,
            "webview" to webViewVersion()))

        // served from our own https origin - the embed will not play without one
        w.loadUrl(Config.BASE_URL + "/trailer/" + ytId)

        // if the page's own JS never reports anything, nothing else will
        handler.postDelayed({
            if (!settled) {
                Diag.error("trailer", "no state from page", mapOf("yt" to ytId))
                giveUp("This TV's browser could not start the trailer")
            }
        }, DEAD_PAGE_MS)
    }

    /**
     * The remote drives the trailer.
     *
     * YouTube's embedded player only takes keyboard input when the iframe
     * itself has focus, which it never gets inside a WebView on a
     * television - so LEFT and RIGHT did nothing and the only way to skip
     * through a trailer was to hand it to the YouTube app. The keys are
     * intercepted here and sent to the player as commands instead.
     *
     * dispatchKeyEvent rather than onKeyDown: the WebView would otherwise
     * swallow the D-pad before the activity ever saw it.
     */
    override fun dispatchKeyEvent(event: KeyEvent): Boolean {
        if (event.action != KeyEvent.ACTION_DOWN || !playing) return super.dispatchKeyEvent(event)
        when (event.keyCode) {
            KeyEvent.KEYCODE_DPAD_RIGHT, KeyEvent.KEYCODE_MEDIA_FAST_FORWARD -> {
                js("wahabSeek(10)"); flash("⏩  +10s"); return true
            }
            KeyEvent.KEYCODE_DPAD_LEFT, KeyEvent.KEYCODE_MEDIA_REWIND -> {
                js("wahabSeek(-10)"); flash("⏪  −10s"); return true
            }
            KeyEvent.KEYCODE_DPAD_CENTER, KeyEvent.KEYCODE_ENTER,
            KeyEvent.KEYCODE_MEDIA_PLAY_PAUSE -> {
                js("wahabToggle()"); flash("⏯"); return true
            }
            KeyEvent.KEYCODE_DPAD_DOWN, KeyEvent.KEYCODE_MEDIA_PREVIOUS -> {
                js("wahabRestart()"); flash("↺  from the start"); return true
            }
        }
        return super.dispatchKeyEvent(event)
    }

    private fun js(call: String) {
        runCatching { web?.evaluateJavascript("try{$call}catch(e){}", null) }
    }

    /** a brief caption, so a press that changed nothing on screen still reads */
    private fun flash(text: String) {
        val t = toast ?: TextView(this).apply {
            setTextColor(resources.getColor(R.color.title_cream))
            textSize = 16f
            setShadowLayer(14f, 0f, 2f, 0xCC000000.toInt())
            val p = Ui.dp(this@TrailerActivity, 14)
            setPadding(p, p / 2, p, p / 2)
            setBackgroundColor(0x99000000.toInt())
            (web?.parent as? FrameLayout)?.addView(this, FrameLayout.LayoutParams(
                FrameLayout.LayoutParams.WRAP_CONTENT, FrameLayout.LayoutParams.WRAP_CONTENT
            ).apply { gravity = Gravity.BOTTOM or Gravity.CENTER_HORIZONTAL
                      bottomMargin = Ui.dp(this@TrailerActivity, 56) })
            toast = this
        }
        t.text = text
        t.alpha = 1f
        t.visibility = View.VISIBLE
        handler.removeCallbacks(hideFlash)
        handler.postDelayed(hideFlash, 1200)
    }

    private val hideFlash = Runnable {
        toast?.animate()?.alpha(0f)?.setDuration(300)?.withEndAction {
            toast?.visibility = View.GONE
        }?.start()
    }

    /** What the embedded player tells us. Called on the WebView's JS thread. */
    private inner class Bridge {
        @JavascriptInterface
        fun state(what: String, detail: String) {
            handler.post { onState(what, detail) }
        }
    }

    private fun onState(what: String, detail: String) {
        if (isFinishing) return
        when (what) {
            "playing" -> {
                if (playing) return
                playing = true
                settled = true
                Diag.log("trailer", "playing", mapOf("yt" to ytId))
                panel.visibility = View.GONE
                web?.requestFocus()
                // say once that the remote works here, because nothing on
                // screen suggests it does
                flash("◀ ▶  skip 10s   ·   OK  pause   ·   ▼  restart")
            }
            "ended" -> {
                Diag.log("trailer", "ended", mapOf("yt" to ytId))
                finish()
            }
            "error" -> {
                Diag.error("trailer", "player error", mapOf("yt" to ytId, "code" to detail))
                giveUp(explain(detail))
            }
            "noapi" -> {
                Diag.error("trailer", "iframe api never loaded", mapOf("yt" to ytId))
                giveUp("This TV's browser could not load YouTube's player")
            }
            "stalled" -> {
                if (playing) return
                Diag.warn("trailer", "stalled", mapOf("yt" to ytId))
                giveUp("The trailer did not start")
            }
            "js" -> Diag.error("trailer", "page script failed", mapOf("yt" to ytId, "err" to detail))
            else -> Diag.log("trailer", what, mapOf("yt" to ytId))
        }
    }

    /** YouTube's own error numbers, said in words the viewer can act on. */
    private fun explain(code: String): String = when (code.trim()) {
        "2" -> "YouTube did not recognise this trailer"
        "5" -> "This TV's browser could not play the trailer"
        "100" -> "This trailer has been removed from YouTube"
        "101", "150" -> "The channel does not allow this trailer to be embedded"
        else -> "The trailer could not be played"
    }

    /**
     * Show the message and the way out. The overlay is opaque, so whatever
     * half-drawn player state is underneath stops being the viewer's problem.
     */
    private fun giveUp(msg: String) {
        if (isFinishing || playing) return
        settled = true
        Diag.flushSoon()
        status.text = msg
        panel.visibility = View.VISIBLE
        status.visibility = View.VISIBLE
        fallback.visibility = View.VISIBLE
        fallback.requestFocus()
    }

    private fun webViewVersion(): String = runCatching {
        if (Build.VERSION.SDK_INT >= 26)
            WebView.getCurrentWebViewPackage()?.versionName ?: "unknown"
        else "pre-26"
    }.getOrDefault("unknown")

    override fun onPause() { super.onPause(); web?.onPause() }
    override fun onResume() { super.onResume(); web?.onResume() }

    override fun onDestroy() {
        handler.removeCallbacksAndMessages(null)
        web?.apply { loadUrl("about:blank"); destroy() }
        web = null
        super.onDestroy()
    }
}
