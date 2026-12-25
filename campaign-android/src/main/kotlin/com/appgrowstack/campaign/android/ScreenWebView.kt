package com.appgrowstack.campaign.android

import android.annotation.SuppressLint
import android.content.Context
import android.net.Uri
import android.os.Build
import android.view.HapticFeedbackConstants
import android.view.View
import android.view.ViewGroup
import android.webkit.CookieManager
import android.webkit.GeolocationPermissions
import android.webkit.JsPromptResult
import android.webkit.JsResult
import android.webkit.PermissionRequest
import android.webkit.RenderProcessGoneDetail
import android.webkit.ValueCallback
import android.webkit.WebChromeClient
import android.webkit.WebResourceRequest
import android.webkit.WebResourceResponse
import android.webkit.WebSettings
import android.webkit.WebView
import android.webkit.WebViewClient
import androidx.webkit.JavaScriptReplyProxy
import androidx.webkit.WebMessageCompat
import androidx.webkit.WebSettingsCompat
import androidx.webkit.WebViewCompat
import androidx.webkit.WebViewFeature
import android.content.Intent
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import com.appgrowstack.campaign.RemoteScreenHostRules
import com.appgrowstack.campaign.RemoteScreenKind
import com.appgrowstack.campaign.RemoteScreenOrigin
import com.appgrowstack.campaign.RemoteScreenPage
import com.appgrowstack.campaign.RemoteScreenRun
import com.appgrowstack.campaign.RemoteScreenSpareSlot
import com.appgrowstack.campaign.RemoteScreenSpares
import com.appgrowstack.campaign.RemoteScreenSurface
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.ByteArrayInputStream

@SuppressLint("SetJavaScriptEnabled")
public class RemoteScreenWebView internal constructor(context: Context) : RemoteScreenSurface {
    public val view: WebView = WebView(context.applicationContext)
    private val app = context.applicationContext
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)

    @Volatile private var run: RemoteScreenRun? = null
    @Volatile private var page: Pair<String, ByteArray>? = null
    @Volatile private var policy: String = RemoteScreenHostRules.CONTENT_SECURITY_POLICY
    private var replyTo: JavaScriptReplyProxy? = null
    private val waiting = mutableListOf<String>()

    override var isGone: Boolean = false
        private set

    override var warm: Boolean = false
        internal set
    internal var insets: RemoteScreenPage.Insets = RemoteScreenPage.Insets()
    internal var contentHeight: Double? by mutableStateOf(null)
        private set
    private var fitsContent = false

    public val canBridge: Boolean = WebViewFeature.isFeatureSupported(WebViewFeature.WEB_MESSAGE_LISTENER) &&
        WebViewFeature.isFeatureSupported(WebViewFeature.DOCUMENT_START_SCRIPT)

    init {
        view.layoutParams = ViewGroup.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT)
        view.settings.apply {
            javaScriptEnabled = true
            domStorageEnabled = false
            allowFileAccess = false
            allowContentAccess = false
            setGeolocationEnabled(false)
            javaScriptCanOpenWindowsAutomatically = false
            setSupportMultipleWindows(false)
            setSupportZoom(false)
            builtInZoomControls = false
            displayZoomControls = false
            mediaPlaybackRequiresUserGesture = false
            cacheMode = WebSettings.LOAD_NO_CACHE
            textZoom = textZoom(context.resources.configuration.fontScale)
        }
        if (WebViewFeature.isFeatureSupported(WebViewFeature.ALGORITHMIC_DARKENING)) {
            WebSettingsCompat.setAlgorithmicDarkeningAllowed(view.settings, false)
        }
        CookieManager.getInstance().setAcceptThirdPartyCookies(view, false)
        view.isLongClickable = false
        view.setOnLongClickListener { true }
        view.isHapticFeedbackEnabled = true
        view.overScrollMode = View.OVER_SCROLL_NEVER
        view.isVerticalScrollBarEnabled = false
        view.isHorizontalScrollBarEnabled = false
        view.setBackgroundColor(android.graphics.Color.TRANSPARENT)
        view.webViewClient = Client()
        view.webChromeClient = Chrome()
        view.setRendererPriorityPolicy(WebView.RENDERER_PRIORITY_IMPORTANT, false)
        val origins = setOf(RemoteScreenPage.ORIGIN)
        if (WebViewFeature.isFeatureSupported(WebViewFeature.DOCUMENT_START_SCRIPT)) {
            WebViewCompat.addDocumentStartJavaScript(view, RemoteScreenPage.DOCUMENT_START_SCRIPT, origins)
            WebViewCompat.addDocumentStartJavaScript(view, RemoteScreenContentHeight.SCRIPT, origins)
        }
        if (canBridge) {
            WebViewCompat.addWebMessageListener(view, RemoteScreenPage.BRIDGE_OBJECT, origins) { _, message, origin, isMainFrame, reply ->
                onMessage(message, origin, isMainFrame, reply)
            }
            WebViewCompat.addWebMessageListener(view, RemoteScreenContentHeight.OBJECT, origins) { _, message, _, isMainFrame, _ ->
                if (isMainFrame) RemoteScreenContentHeight.parse(message.data)?.let { contentHeight = it }
            }
        }
        view.loadUrl(RemoteScreenPage.url("0".repeat(64)))
    }

    override suspend fun start(run: RemoteScreenRun) {
        this.run = run
        if (!canBridge) return run.broken()
        val plan = run.plan
        val context = run.context()
        scope.launch {
            WebViewCompat.addDocumentStartJavaScript(view, RemoteScreenPage.contextScript(context), setOf(RemoteScreenPage.ORIGIN))
            val html = withContext(Dispatchers.IO) { plan.file.readText(Charsets.UTF_8) }
            policy = RemoteScreenHostRules.contentSecurityPolicy(plan.screen.scriptSha256)
            page = plan.screen.sha256 to RemoteScreenPage.page(html, insets).let { if (run.isHeld) RemoteScreenPage.held(it) else it }.toByteArray(Charsets.UTF_8)
            view.loadUrl(RemoteScreenPage.url(plan.screen.sha256))
        }
    }

    private fun onMessage(message: WebMessageCompat, origin: Uri, isMainFrame: Boolean, reply: JavaScriptReplyProxy) {
        val current = run ?: return
        val data = message.data ?: return
        if (replyTo !== reply) {
            replyTo = reply
            val queued = waiting.toList()
            waiting.clear()
            queued.forEach { runCatching { reply.postMessage(it) } }
        }
        scope.launch {
            val answer = current.receive(data, RemoteScreenOrigin(isMainFrame, origin.toString())) ?: return@launch
            if (run === current) runCatching { reply.postMessage(answer) }
        }
    }

    override suspend fun deliver(message: String) {
        withContext(Dispatchers.Main.immediate) {
            val proxy = replyTo
            if (proxy == null) waiting += message else runCatching { proxy.postMessage(message) }
        }
    }

    override fun pause() {
        view.evaluateJavascript(RemoteScreenPage.PAUSE_SCRIPT, null)
    }

    override fun resume() {
        view.evaluateJavascript(RemoteScreenPage.RESUME_SCRIPT, null)
    }

    override fun openUrl(url: String) {
        app.startActivity(Intent(Intent.ACTION_VIEW, Uri.parse(url)).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
    }

    override fun haptic(kind: String) {
        val constant = when (kind) {
            "selection" -> HapticFeedbackConstants.CLOCK_TICK
            "success" -> if (Build.VERSION.SDK_INT >= 30) HapticFeedbackConstants.CONFIRM else HapticFeedbackConstants.VIRTUAL_KEY
            else -> HapticFeedbackConstants.KEYBOARD_TAP
        }
        view.performHapticFeedback(constant)
    }

    internal fun zoomText(textZoom: Int) {
        if (view.settings.textZoom != textZoom) view.settings.textZoom = textZoom
    }

    internal fun fitContent() {
        fitsContent = true
        view.isVerticalScrollBarEnabled = false
        view.isNestedScrollingEnabled = false
        view.scrollTo(0, 0)
    }

    internal fun size(width: Int, height: Int) {
        if (width > 0 && height > 0) view.layout(0, 0, width, height)
    }

    public fun detach() {
        (view.parent as? ViewGroup)?.removeView(view)
    }

    override fun destroy() {
        run = null
        scope.cancel()
        detach()
        view.stopLoading()
        view.destroy()
    }

    private inner class Client : WebViewClient() {
        override fun shouldOverrideUrlLoading(view: WebView, request: WebResourceRequest): Boolean = true

        override fun shouldInterceptRequest(view: WebView, request: WebResourceRequest): WebResourceResponse {
            val url = request.url.toString()
            val sha = RemoteScreenPage.shaOf(url)
            val served = page
            if (sha != null && request.isForMainFrame) {
                if (served != null && served.first == sha) {
                    return WebResourceResponse("text/html", "utf-8", 200, "OK", mapOf(
                        "Content-Security-Policy" to policy,
                        "Cache-Control" to "no-store",
                        "X-Content-Type-Options" to "nosniff",
                    ), ByteArrayInputStream(served.second))
                }
                return WebResourceResponse("text/html", "utf-8", 200, "OK", mapOf(
                    "Content-Security-Policy" to "default-src 'none'",
                ), ByteArrayInputStream(ByteArray(0)))
            }
            return WebResourceResponse("text/plain", "utf-8", 404, "Not Found", emptyMap(), ByteArrayInputStream(ByteArray(0)))
        }

        override fun onPageFinished(view: WebView, url: String) {
            val current = run ?: return
            if (RemoteScreenPage.shaOf(url) != current.plan.screen.sha256) return
            if (fitsContent) {
                view.evaluateJavascript(RemoteScreenContentHeight.NO_SCROLL_SCRIPT, null)
                view.scrollTo(0, 0)
            }
            current.pageLoaded()
        }

        override fun onRenderProcessGone(view: WebView, detail: RenderProcessGoneDetail): Boolean {
            isGone = true
            run?.gone()
            return true
        }
    }

    private class Chrome : WebChromeClient() {
        override fun onPermissionRequest(request: PermissionRequest) = request.deny()
        override fun onGeolocationPermissionsShowPrompt(origin: String?, callback: GeolocationPermissions.Callback) = callback.invoke(origin, false, false)
        override fun onShowFileChooser(webView: WebView?, filePathCallback: ValueCallback<Array<Uri>>?, fileChooserParams: FileChooserParams?): Boolean {
            filePathCallback?.onReceiveValue(null)
            return true
        }
        override fun onJsAlert(view: WebView?, url: String?, message: String?, result: JsResult): Boolean { result.cancel(); return true }
        override fun onJsConfirm(view: WebView?, url: String?, message: String?, result: JsResult): Boolean { result.cancel(); return true }
        override fun onJsPrompt(view: WebView?, url: String?, message: String?, defaultValue: String?, result: JsPromptResult): Boolean { result.cancel(); return true }
        override fun onJsBeforeUnload(view: WebView?, url: String?, message: String?, result: JsResult): Boolean { result.confirm(); return true }
        override fun onCreateWindow(view: WebView?, isDialog: Boolean, isUserGesture: Boolean, resultMsg: android.os.Message?): Boolean = false
    }
}

internal fun textZoom(fontScale: Float): Int = (fontScale * 100).toInt()

public class RemoteScreenWebViews(private val context: Context) {
    private val spares = RemoteScreenSpares { RemoteScreenWebView(context) }

    public fun warm() {
        RemoteScreenSpareSlot.entries.forEach(spares::warm)
    }

    public fun take(kind: RemoteScreenKind, insets: RemoteScreenPage.Insets, width: Int, height: Int): RemoteScreenWebView {
        val slot = RemoteScreenSpareSlot.of(kind)
        val taken = spares.take(slot)
        val web = taken.value
        web.warm = taken.warm
        web.insets = insets
        web.size(width, height)
        web.view.post { spares.warm(slot) }
        return web
    }
}
