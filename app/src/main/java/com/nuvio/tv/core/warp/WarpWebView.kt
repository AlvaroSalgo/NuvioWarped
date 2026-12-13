package com.nuvio.tv.core.warp

import android.os.Handler
import android.os.Looper
import androidx.webkit.ProxyConfig
import androidx.webkit.ProxyController
import androidx.webkit.WebViewFeature

/**
 * NuvioWarped: points the app's WebViews (CloudStream's Cloudflare solver) at the WARP proxy.
 * ProxyController loads the WebView engine (tens of MB), so nothing is done until a WebView is
 * about to be used ([prepare]); after that the override follows WARP's state.
 */
object WarpWebView {
    private val main = Handler(Looper.getMainLooper())
    @Volatile private var used = false

    /** Call before creating a WebView; runs [then] once the proxy setting is in effect. */
    fun prepare(then: () -> Unit = {}) {
        used = true
        main.post { apply(then) }
    }

    /** Like [prepare], but off the main thread waits (up to 3 s) until the setting is in effect. */
    fun prepareBlocking() {
        if (Looper.myLooper() == Looper.getMainLooper()) { prepare(); return }
        val latch = java.util.concurrent.CountDownLatch(1)
        prepare { latch.countDown() }
        latch.await(3, java.util.concurrent.TimeUnit.SECONDS)
    }

    /** Re-applies after WARP or the bypass list changed (no-op until a WebView was used). */
    fun reapply() {
        if (used) main.post { apply {} }
    }

    private fun apply(then: () -> Unit) {
        runCatching {
            if (!WebViewFeature.isFeatureSupported(WebViewFeature.PROXY_OVERRIDE)) { then(); return }
            val port = WarpManager.activePort
            val controller = ProxyController.getInstance()
            if (port == null) {
                controller.clearProxyOverride({ main.post(it) }, { then() })
                return
            }
            val builder = ProxyConfig.Builder().addProxyRule("127.0.0.1:$port").bypassSimpleHostnames()
            listOf(
                "localhost", "127.0.0.0/8", "10.0.0.0/8", "172.16.0.0/12", "192.168.0.0/16", "169.254.0.0/16", "*.local"
            ).forEach(builder::addBypassRule)
            WarpManager.bypassHosts.forEach { host ->
                builder.addBypassRule(host)
                builder.addBypassRule("*.$host")
            }
            controller.setProxyOverride(builder.build(), { main.post(it) }, { then() })
        }.onFailure {
            WarpManager.log("webview proxy: ${it.message}")
            then()
        }
    }
}
