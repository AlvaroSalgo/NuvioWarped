package com.nuvio.tv.core.warp

import android.app.Activity
import android.app.Application
import android.content.Context
import android.content.SharedPreferences
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.util.Log
import android.widget.Toast
import com.nuvio.tv.R
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.withContext
import java.io.BufferedReader
import java.io.File
import java.io.IOException
import java.io.InputStreamReader
import java.net.HttpURLConnection
import java.net.InetSocketAddress
import java.net.Proxy
import java.net.ProxySelector
import java.net.SocketAddress
import java.net.URI
import java.net.URL
import java.text.SimpleDateFormat
import java.util.ArrayDeque
import java.util.Date
import java.util.Locale
import java.util.concurrent.TimeUnit

/**
 * NuvioWarped: runs the bundled Cloudflare WARP helper (libwarp.so, from AnantPlay) and routes the
 * app's own traffic through the local HTTP proxy it opens. No VpnService: only this app is affected.
 *
 * Routing: a process-wide [ProxySelector] covers every OkHttp/Ktor/HttpURLConnection client that does
 * not set its own proxy. Playback clients use [playbackProxySelector]; mpv uses [mpvProxyFor]; WebViews
 * use [WarpWebView]. Local and LAN hosts, and hosts on the bypass list, always go direct. If the helper
 * is down or cannot connect, traffic goes direct (DIRECT is always the last route offered).
 */
object WarpManager {
    enum class State { OFF, CONNECTING, ON, FAILED }

    data class Status(val state: State = State.OFF, val detail: String = "")

    private const val TAG = "warp"
    private const val PREFS = "nuvio_warp"
    private const val KEY_ENABLED = "enabled"
    private const val KEY_PLAYBACK = "playback"
    private const val KEY_BYPASS = "bypass"
    private const val IDLE_PAUSE_MS = 2 * 60 * 1000L

    private lateinit var app: Application
    private lateinit var prefs: SharedPreferences
    private val main = Handler(Looper.getMainLooper())

    private val _status = MutableStateFlow(Status())
    val status: StateFlow<Status> = _status.asStateFlow()

    @Volatile private var port = 0
    @Volatile private var bypass: Set<String> = emptySet()
    @Volatile private var playbackEnabled = true

    // One helper at a time: every start gets a generation number; only the current one touches shared state.
    private var gen = 0
    private var running = false
    private var proc: Process? = null

    private val history = ArrayDeque<String>()

    val isEnabled: Boolean get() = ::prefs.isInitialized && prefs.getBoolean(KEY_ENABLED, false)
    val isPlaybackEnabled: Boolean get() = playbackEnabled
    val bypassHosts: Set<String> get() = bypass

    /** Port of the local WARP proxy while it is up, else null. */
    val activePort: Int? get() = port.takeIf { it > 0 && _status.value.state == State.ON }

    fun init(application: Application) {
        if (::app.isInitialized) return
        app = application
        prefs = application.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
        playbackEnabled = prefs.getBoolean(KEY_PLAYBACK, true)
        bypass = parseHosts(prefs.getString(KEY_BYPASS, "").orEmpty())
        ProxySelector.setDefault(WarpProxySelector(ProxySelector.getDefault(), playback = false))
        application.registerActivityLifecycleCallbacks(IdleWatcher)
        if (isEnabled) start()
    }

    // ── Settings ────────────────────────────────────────────────────────────

    fun setEnabled(enabled: Boolean) {
        prefs.edit().putBoolean(KEY_ENABLED, enabled).apply()
        if (enabled) start() else stop()
    }

    fun setPlaybackEnabled(enabled: Boolean) {
        playbackEnabled = enabled
        prefs.edit().putBoolean(KEY_PLAYBACK, enabled).apply()
    }

    fun setBypassHosts(text: String) {
        bypass = parseHosts(text)
        prefs.edit().putString(KEY_BYPASS, bypass.joinToString("\n")).apply()
        WarpWebView.reapply()
    }

    private fun parseHosts(text: String): Set<String> = text
        .split(',', ';', '\n', ' ')
        .map { it.trim().lowercase(Locale.ROOT).removePrefix("https://").removePrefix("http://").substringBefore('/') }
        .filter { it.isNotEmpty() }
        .toSet()

    // ── Routing ─────────────────────────────────────────────────────────────

    /** True for hosts that must never go through WARP: loopback, LAN, link-local, mDNS, single labels. */
    fun isLocalHost(host: String?): Boolean {
        if (host.isNullOrBlank()) return true
        val h = host.lowercase(Locale.ROOT).trim('[', ']')
        if (!h.contains('.') && !h.contains(':')) return true
        if (h == "localhost" || h.endsWith(".local") || h.endsWith(".localhost") || h.endsWith(".lan")) return true
        if (h == "::1" || h.startsWith("fe80:") || h.startsWith("fc") || h.startsWith("fd")) return h.contains(':')
        return Regex("^(127\\.|10\\.|192\\.168\\.|169\\.254\\.|172\\.(1[6-9]|2\\d|3[01])\\.).*").matches(h)
    }

    private fun isBypassed(host: String): Boolean {
        val h = host.lowercase(Locale.ROOT)
        return bypass.any { h == it || h.endsWith(".$it") }
    }

    /** The routes for [host]: WARP then direct, or direct only. */
    internal fun routesFor(host: String?, playback: Boolean): List<Proxy> {
        val p = port
        if (p <= 0 || _status.value.state != State.ON || isLocalHost(host) || isBypassed(host!!)) return listOf(Proxy.NO_PROXY)
        if (playback && !playbackEnabled) return listOf(Proxy.NO_PROXY)
        return listOf(Proxy(Proxy.Type.HTTP, InetSocketAddress("127.0.0.1", p)), Proxy.NO_PROXY)
    }

    /** For OkHttp clients that fetch media (ExoPlayer): honours the "playback via WARP" switch. */
    val playbackProxySelector: ProxySelector by lazy { WarpProxySelector(null, playback = true) }

    /** mpv `http-proxy` value for [url]: the WARP proxy, or "" for direct. */
    fun mpvProxyFor(url: String): String {
        val host = runCatching { URI(url).host }.getOrNull()
        val route = routesFor(host, playback = true).first()
        return if (route == Proxy.NO_PROXY) "" else "http://127.0.0.1:$port"
    }

    private class WarpProxySelector(private val fallback: ProxySelector?, private val playback: Boolean) : ProxySelector() {
        override fun select(uri: URI?): List<Proxy> {
            val scheme = uri?.scheme?.lowercase(Locale.ROOT)
            if (scheme != "http" && scheme != "https" && scheme != "ws" && scheme != "wss") {
                return fallback?.select(uri) ?: listOf(Proxy.NO_PROXY)
            }
            return routesFor(uri?.host, playback)
        }

        override fun connectFailed(uri: URI?, sa: SocketAddress?, ioe: IOException?) {
            log("proxy connect failed for ${uri?.host}: ${ioe?.message}")
        }
    }

    // ── Helper process ──────────────────────────────────────────────────────

    @Synchronized
    private fun start() {
        if (running) return
        running = true
        val mine = ++gen
        set(State.CONNECTING, "")
        Thread({ runHelper(mine) }, "warp").start()
    }

    private fun runHelper(mine: Int) {
        var p: Process? = null
        try {
            val bin = File(app.applicationInfo.nativeLibraryDir, "libwarp.so")
            if (!bin.exists()) {
                if (end(mine)) set(State.FAILED, "libwarp.so missing for this ABI")
                return
            }
            p = ProcessBuilder(bin.path, app.filesDir.path).redirectErrorStream(true).start()
            synchronized(this) {
                if (gen != mine) { p.destroy(); return }
                proc = p
            }
            val out = BufferedReader(InputStreamReader(p.inputStream))
            var line = out.readLine()
            while (line != null && line.startsWith("LOG ")) {
                log(line.substring(4))
                line = out.readLine()
            }
            if (line == null || !line.startsWith("READY ")) {
                if (line == null) {
                    val code = if (p.waitFor(3, TimeUnit.SECONDS)) p.exitValue().toString() else "still running"
                    log("helper ended without a word: exit $code, ${android.os.Build.SUPPORTED_ABIS.joinToString("/")}, ${bin.length()} bytes")
                }
                if (end(mine)) set(State.FAILED, line?.removePrefix("FAIL ") ?: "helper exited")
                p.destroy()
                return
            }
            synchronized(this) {
                if (gen != mine) { p.destroy(); return }
                port = line.substring(6).trim().toInt()
            }
            set(State.ON, "")
            WarpWebView.reapply()
            // Keep draining output so the helper never blocks on a full pipe.
            while (true) {
                line = out.readLine() ?: break
                log(line.removePrefix("LOG "))
            }
            if (end(mine)) set(State.FAILED, "helper stopped")
        } catch (e: Exception) {
            p?.destroy()
            if (end(mine)) set(State.FAILED, e.message ?: e.javaClass.simpleName)
        }
    }

    /** Marks generation [mine] finished; false if it was already replaced or stopped. */
    @Synchronized
    private fun end(mine: Int): Boolean {
        if (gen != mine) return false
        running = false
        proc = null
        port = 0
        return true
    }

    private fun stop(newState: State = State.OFF) {
        synchronized(this) {
            gen++
            running = false
            port = 0
            proc?.destroy()
            proc = null
        }
        set(newState, "")
        WarpWebView.reapply()
    }

    private fun set(state: State, detail: String) {
        log("state $state" + if (detail.isEmpty()) "" else ": $detail")
        val previous = _status.value.state
        _status.value = Status(state, detail)
        if (state == State.FAILED && previous != State.FAILED) {
            main.post { Toast.makeText(app, R.string.warp_failed_toast, Toast.LENGTH_LONG).show() }
        }
    }

    // ── Idle pause: no visible screen for 2 minutes → stop the helper, restart on return ──

    private object IdleWatcher : Application.ActivityLifecycleCallbacks {
        private var started = 0
        private var paused = false
        private val pauseRunnable = Runnable {
            if (started == 0 && running) {
                log("idle: pausing")
                paused = true
                stop()
            }
        }

        override fun onActivityStarted(activity: Activity) {
            started++
            main.removeCallbacks(pauseRunnable)
            // Back in the foreground: resume after an idle pause, or retry after a failure (blocks come and go).
            if (started == 1 && isEnabled && !running) start()
            paused = false
        }

        override fun onActivityStopped(activity: Activity) {
            started = (started - 1).coerceAtLeast(0)
            if (started == 0) main.postDelayed(pauseRunnable, IDLE_PAUSE_MS)
        }

        override fun onActivityCreated(activity: Activity, savedInstanceState: Bundle?) = Unit
        override fun onActivityResumed(activity: Activity) = Unit
        override fun onActivityPaused(activity: Activity) = Unit
        override fun onActivitySaveInstanceState(activity: Activity, outState: Bundle) = Unit
        override fun onActivityDestroyed(activity: Activity) = Unit
    }

    /** Retries after a failure (also used by Settings). */
    fun restart() {
        stop(State.OFF)
        if (isEnabled) start()
    }

    // ── Diagnostics ─────────────────────────────────────────────────────────

    /** Fetches Cloudflare's trace through WARP; returns e.g. "warp=on · ES · MAD". */
    suspend fun test(): Result<String> = withContext(Dispatchers.IO) {
        runCatching {
            val p = activePort ?: error(app.getString(R.string.warp_test_not_connected))
            val conn = URL("https://www.cloudflare.com/cdn-cgi/trace")
                .openConnection(Proxy(Proxy.Type.HTTP, InetSocketAddress("127.0.0.1", p))) as HttpURLConnection
            conn.connectTimeout = 8_000
            conn.readTimeout = 8_000
            val fields = conn.inputStream.bufferedReader().use { it.readText() }
                .lines().mapNotNull { l -> l.split('=', limit = 2).takeIf { it.size == 2 }?.let { it[0] to it[1] } }
                .toMap()
            conn.disconnect()
            listOfNotNull("warp=${fields["warp"] ?: "?"}", fields["loc"], fields["colo"]).joinToString(" · ")
        }
    }

    fun log(line: String) {
        Log.i(TAG, line)
        val stamp = SimpleDateFormat("HH:mm:ss", Locale.ROOT).format(Date())
        synchronized(history) {
            history.addLast("$stamp  $line")
            while (history.size > 200) history.removeFirst()
        }
    }

    fun logText(): String = synchronized(history) { history.joinToString("\n") }
}
