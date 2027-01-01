package dev.agentphone.app

import android.app.Activity
import android.net.Uri
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.view.Gravity
import android.view.View
import android.view.WindowManager
import android.webkit.CookieManager
import android.webkit.RenderProcessGoneDetail
import android.webkit.WebResourceError
import android.webkit.WebResourceRequest
import android.webkit.WebResourceResponse
import android.webkit.WebView
import android.webkit.WebViewClient
import android.widget.Button
import android.widget.FrameLayout
import android.widget.LinearLayout
import android.widget.ProgressBar
import android.widget.ScrollView
import android.widget.TextView
import android.widget.Toast
import dev.agentphone.dsh.runtime.SessionResult
import dev.agentphone.mcp.Redaction
import java.net.URI

class DshWebActivity : Activity() {
    private companion object {
        // 与同一进程内运行的 Node 会话关联，Activity 退出后可恢复页面历史。
        var savedSession: String? = null
        var savedPage: Bundle? = null
    }

    private val handler = Handler(Looper.getMainLooper())
    private val sessions by lazy { AndroidDshSessions.get(applicationContext) }
    private lateinit var screen: FrameLayout
    private lateinit var statusPanel: ScrollView
    private lateinit var statusText: TextView
    private lateinit var progress: ProgressBar
    private lateinit var retry: Button
    private var web: WebView? = null
    private var webSession: String? = null
    private var showingFailure = false
    private val monitor = object : Runnable {
        override fun run() {
            if (isFinishing || isDestroyed) return
            val failure = sessions.status as? SessionResult.Failed
            if (failure != null && webSession != null) {
                savedPage = null
                savedSession = null
                releaseWeb(false)
                showFailure(failure.code, failure.message, failure.retryable)
            }
            handler.postDelayed(this, 500)
        }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        window.setFlags(WindowManager.LayoutParams.FLAG_FULLSCREEN, WindowManager.LayoutParams.FLAG_FULLSCREEN)
        screen = FrameLayout(this)
        progress = ProgressBar(this)
        statusText = TextView(this).apply {
            gravity = Gravity.CENTER
            val inset = (16 * resources.displayMetrics.density).toInt()
            setPadding(inset, inset, inset, inset)
        }
        retry = Button(this).apply {
            text = "重试"
            setOnClickListener { startSession() }
        }
        val content = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            gravity = Gravity.CENTER
            addView(progress)
            addView(statusText, LinearLayout.LayoutParams(-1, -2))
            addView(retry)
        }
        statusPanel = ScrollView(this).apply {
            isFillViewport = true
            addView(content)
        }
        screen.addView(statusPanel, FrameLayout.LayoutParams(-1, -1))
        setContentView(screen)
        startSession()
    }

    override fun onStart() {
        super.onStart()
        handler.post(monitor)
    }

    override fun onStop() {
        handler.removeCallbacks(monitor)
        super.onStop()
    }

    private fun startSession() {
        showingFailure = false
        statusText.gravity = Gravity.CENTER
        statusText.text = "正在打开应用…"
        statusPanel.visibility = View.VISIBLE
        progress.visibility = View.VISIBLE
        retry.visibility = View.GONE
        sessions.start().whenComplete { result, _ ->
            runOnUiThread {
                if (isFinishing || isDestroyed) return@runOnUiThread
                when (result) {
                    is SessionResult.Running -> openPage(result)
                    is SessionResult.Failed -> showFailure(result.code, result.message, result.retryable)
                    null -> showFailure("START_FAILED", "无法启动本地运行时", true)
                }
            }
        }
    }

    @Suppress("SetJavaScriptEnabled")
    private fun openPage(result: SessionResult.Running) {
        if (!isLoopback(result.webUrl)) {
            showFailure("WEB_URL_INVALID", "本机网页地址无效", false)
            return
        }
        if (webSession != result.sessionId || showingFailure) releaseWeb(false)
        val view = web ?: try {
            WebView(this).apply {
                settings.javaScriptEnabled = true
                settings.domStorageEnabled = true
                settings.allowFileAccess = false
                settings.allowContentAccess = false
                settings.mixedContentMode = android.webkit.WebSettings.MIXED_CONTENT_NEVER_ALLOW
                CookieManager.getInstance().setAcceptThirdPartyCookies(this, false)
                webViewClient = LocalPageClient()
                web = this
                webSession = result.sessionId
                screen.addView(this, 0, FrameLayout.LayoutParams(-1, -1))
                val restored = if (savedSession == result.sessionId) savedPage?.let { restoreState(it) } else null
                if (restored == null) loadUrl(result.webUrl)
            }
        } catch (e: Exception) {
            releaseWeb(false)
            val detail = Redaction.text(e.toString(), result.webUrl.substringAfter("?token=", "")).take(1024)
            showFailure("WEBVIEW_FAILED", "无法打开网页\n$detail", true)
            return
        }
        view.visibility = View.VISIBLE
        statusPanel.visibility = View.GONE
    }

    private inner class LocalPageClient : WebViewClient() {
        // Older WebView providers (e.g. Chromium 113) lack AbortSignal.any
        // and friends that the dsh web frontend calls; without them the
        // workspace list never loads. Inject small standard polyfills as
        // early as the client callbacks allow and again on finish.
        override fun onPageStarted(view: WebView, url: String, favicon: android.graphics.Bitmap?) {
            view.evaluateJavascript(WEB_POLYFILLS, null)
        }

        override fun onPageFinished(view: WebView, url: String) {
            view.evaluateJavascript(WEB_POLYFILLS, null)
        }

        override fun shouldOverrideUrlLoading(view: WebView, request: WebResourceRequest): Boolean =
            blockNavigation(request.url)

        @Deprecated("旧 WebView 导航回调")
        override fun shouldOverrideUrlLoading(view: WebView, url: String): Boolean =
            blockNavigation(Uri.parse(url))

        private fun blockNavigation(uri: Uri): Boolean {
            if (isLoopback(uri.toString())) return false
            Toast.makeText(this@DshWebActivity, "[WEB_NAVIGATION_BLOCKED] 已拦截外部页面", Toast.LENGTH_SHORT).show()
            return true
        }

        override fun shouldInterceptRequest(view: WebView, request: WebResourceRequest): WebResourceResponse? {
            if (isLoopback(request.url.toString())) return null
            return WebResourceResponse("text/plain", "UTF-8", 403, "Forbidden", emptyMap(), null)
        }

        override fun onRenderProcessGone(view: WebView, detail: RenderProcessGoneDetail): Boolean {
            if (view === web) pageFailed()
            return true
        }

        override fun onReceivedError(view: WebView, request: WebResourceRequest, error: WebResourceError) {
            if (request.isForMainFrame && view === web) pageFailed()
        }

        override fun onReceivedHttpError(view: WebView, request: WebResourceRequest, errorResponse: WebResourceResponse) {
            if (request.isForMainFrame && view === web) pageFailed()
        }
    }

    private fun pageFailed() {
        savedPage = null
        savedSession = null
        releaseWeb(false)
        showFailure("WEB_PAGE_FAILED", "无法加载本机网页", true)
    }

    private fun showFailure(code: String, message: String, retryable: Boolean) {
        showingFailure = true
        web?.visibility = View.GONE
        statusPanel.visibility = View.VISIBLE
        progress.visibility = View.GONE
        statusText.gravity = Gravity.START
        statusText.text = "[$code] $message"
        statusPanel.scrollTo(0, 0)
        retry.visibility = if (retryable) View.VISIBLE else View.GONE
    }

    @Deprecated("Activity 的返回键回调")
    override fun onBackPressed() {
        val page = web
        if (!showingFailure && page?.canGoBack() == true) page.goBack() else finish()
    }

    private fun releaseWeb(save: Boolean) {
        val view = web ?: return
        if (save && !showingFailure) {
            savedSession = webSession
            savedPage = Bundle().takeIf { view.saveState(it) != null }
        }
        web = null
        webSession = null
        screen.removeView(view)
        view.destroy()
    }

    override fun onDestroy() {
        handler.removeCallbacks(monitor)
        releaseWeb(true)
        super.onDestroy()
    }
}

private const val WEB_POLYFILLS = """
(function(){
  try{
    if(typeof AbortSignal!=='undefined' && typeof AbortSignal.any!=='function'){
      AbortSignal.any=function(signals){
        var c=new AbortController();
        function onAbort(){try{c.abort(this.reason);}catch(e){c.abort();}}
        for(var i=0;i<signals.length;i++){
          var s=signals[i];
          if(s.aborted){try{c.abort(s.reason);}catch(e){c.abort();}break;}
          s.addEventListener('abort',onAbort,{once:true});
        }
        return c.signal;
      };
    }
    if(typeof Promise!=='undefined' && typeof Promise.withResolvers!=='function'){
      Promise.withResolvers=function(){
        var resolve,reject;
        var promise=new Promise(function(res,rej){resolve=res;reject=rej;});
        return {promise:promise,resolve:resolve,reject:reject};
      };
    }
    if(typeof URL!=='undefined' && typeof URL.canParse!=='function'){
      URL.canParse=function(u,b){try{new URL(u,b);return true;}catch(e){return false;}};
    }
  }catch(e){}
})();
"""

private fun isLoopback(url: String): Boolean {
    val parsed = runCatching { URI(url) }.getOrNull() ?: return false
    return parsed.scheme in setOf("http", "https") && parsed.rawUserInfo == null &&
        parsed.host?.lowercase() in setOf("127.0.0.1", "localhost")
}
