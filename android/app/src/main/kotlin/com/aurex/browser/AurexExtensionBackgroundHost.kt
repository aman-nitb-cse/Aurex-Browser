package com.aurex.browser

import android.annotation.SuppressLint
import android.content.Context
import android.graphics.Bitmap
import android.graphics.Canvas
import android.os.Handler
import android.os.Looper
import android.util.Base64
import android.util.Log
import android.webkit.ConsoleMessage
import android.webkit.JavascriptInterface
import android.webkit.RenderProcessGoneDetail
import android.webkit.WebChromeClient
import android.webkit.WebResourceRequest
import android.webkit.WebResourceResponse
import android.webkit.WebSettings
import android.webkit.WebView
import android.webkit.WebViewClient
import org.json.JSONArray
import org.json.JSONObject
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.io.File
import java.net.HttpURLConnection
import java.net.URL
import java.util.Locale
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.Executors

/**
 * Off-screen Background Script / Service Worker runner for installed
 * MV3 (`background.service_worker`) and MV2 (`background.scripts` / `background.page`)
 * WebExtensions.
 *
 * Wired directly to:
 *  - `AurexExtensionPortHub` (bidirectional `chrome.runtime.connect` / `onConnect` ports & broadcasts)
 *  - `AurexWebViewFactory` (multi-tab `chrome.tabs.*`, `chrome.scripting.*`, `storage.onChanged` broadcast)
 *  - CORS-free `fetch()` proxy for extension background network requests
 *  - Dynamic `chrome.declarativeNetRequest` & `chrome.scripting.registerContentScripts`
 *  - Live `chrome.webNavigation` & `chrome.contextMenus` registries
 *  - Real `_locales/<locale>/messages.json` i18n dictionary & full manifest JSON
 *  - Live console log capture into `AurexExtensionEngine.appendExtLog`
 */
object AurexExtensionBackgroundHost {

    data class ContextMenuItem(
        val extId: String,
        val id: String,
        val title: String,
        val contexts: List<String>
    )

    private const val TAG = "AurexExtBg"
    private val mainHandler = Handler(Looper.getMainLooper())
    private val runners = ConcurrentHashMap<String, BgRunner>()
    private val contextMenus = ConcurrentHashMap<String, MutableList<ContextMenuItem>>()
    private val fetchExec = Executors.newFixedThreadPool(4)

    @Volatile
    private var webViewFactory: AurexWebViewFactory? = null

    @Volatile
    var onBadgeChanged: ((extId: String, text: String, bgColor: String) -> Unit)? = null

    fun attachWebViewFactory(factory: AurexWebViewFactory?) {
        webViewFactory = factory
    }

    fun syncEnabled(context: Context) {
        val appCtx = context.applicationContext
        val enabledIds = AurexExtensionEngine.listEnabledBackgroundIds(appCtx)
        mainHandler.post {
            val toStop = runners.keys.filter { it !in enabledIds }
            for (id in toStop) {
                runners.remove(id)?.destroy()
                contextMenus.remove(id)
                AurexExtensionPortHub.closeAllForExtension(id)
            }
            for (id in enabledIds) {
                if (!runners.containsKey(id)) {
                    val meta = AurexExtensionEngine.getExtension(appCtx, id) ?: continue
                    if (meta.backgroundScripts.isEmpty() && meta.backgroundPage.isEmpty()) continue
                    runCatching {
                        runners[id] = BgRunner(appCtx, meta)
                    }.onFailure { err ->
                        Log.e(TAG, "Failed to start BgRunner for $id", err)
                    }
                }
            }
        }
    }

    fun reloadExtension(context: Context, extId: String): Boolean {
        val appCtx = context.applicationContext
        val meta = AurexExtensionEngine.getExtension(appCtx, extId) ?: return false
        AurexExtensionPortHub.closeAllForExtension(extId)
        contextMenus.remove(extId)
        mainHandler.post {
            runners.remove(extId)?.destroy()
            if (meta.enabled && (meta.backgroundScripts.isNotEmpty() || meta.backgroundPage.isNotEmpty())) {
                runCatching {
                    runners[extId] = BgRunner(appCtx, meta)
                }.onFailure { err ->
                    Log.e(TAG, "Failed to reload BgRunner for $extId", err)
                }
            }
        }
        return true
    }

    private const val PREF_LIFECYCLE = "aurex_ext_lifecycle"

    /**
     * Chrome WebExtensions spec: `chrome.runtime.onInstalled` must ONLY fire once
     * on actual fresh install (`reason: "install"`) or version upgrade (`reason: "update"`),
     * NEVER on every browser restart or background reload.
     *
     * For extensions already installed before this fix (`installedAtMs` > 2 min ago),
     * we record their current version without re-firing `install` so welcome/help tabs
     * (e.g. Dark Reader's `darkreader.org/help/...`) stop opening on launch.
     */
    internal fun consumeInstallEventJson(
        context: Context,
        meta: AurexExtensionEngine.ExtensionMeta
    ): String {
        val prefs = context.applicationContext.getSharedPreferences(PREF_LIFECYCLE, Context.MODE_PRIVATE)
        val key = "ver_${meta.id}"
        val prevVer = prefs.getString(key, null)
        val curVer = meta.version.ifBlank { "0" }
        if (prevVer == null) {
            prefs.edit().putString(key, curVer).apply()
            val ageMs = System.currentTimeMillis() - meta.installedAtMs
            if (ageMs > 2L * 60L * 1000L) {
                return "null"
            }
            return JSONObject().put("reason", "install").toString()
        }
        if (prevVer != curVer) {
            prefs.edit().putString(key, curVer).apply()
            return JSONObject()
                .put("reason", "update")
                .put("previousVersion", prevVer)
                .toString()
        }
        return "null"
    }

    fun clearLifecycleState(context: Context, extId: String) {
        runCatching {
            context.applicationContext
                .getSharedPreferences(PREF_LIFECYCLE, Context.MODE_PRIVATE)
                .edit()
                .remove("ver_$extId")
                .apply()
        }
    }

    fun stopExtension(extId: String) {
        AurexExtensionPortHub.closeAllForExtension(extId)
        contextMenus.remove(extId)
        mainHandler.post {
            runners.remove(extId)?.destroy()
        }
    }

    fun dispatchRuntimeMessage(
        extId: String,
        msgJson: String,
        senderJson: String,
        onReply: (String) -> Unit
    ) {
        val runner = runners[extId]
        if (runner == null) {
            onReply("null")
            return
        }
        runner.dispatchMessage(msgJson, senderJson, onReply)
    }

    fun notifyStorageChanged(extId: String, changesJson: String, areaName: String = "local") {
        runners[extId]?.notifyStorageChanged(changesJson, areaName)
        webViewFactory?.broadcastStorageChanged(extId, changesJson, areaName)
    }

    fun notifyTabUpdated(tabId: Int, url: String, title: String, status: String) {
        if (runners.isEmpty()) return
        for (runner in runners.values) {
            runner.notifyTabUpdated(tabId, url, title, status)
        }
    }

    fun notifyTabActivated(tabId: Int) {
        if (runners.isEmpty()) return
        for (runner in runners.values) {
            runner.notifyTabActivated(tabId)
        }
    }

    fun notifyTabRemoved(tabId: Int) {
        if (runners.isEmpty()) return
        for (runner in runners.values) {
            runner.notifyTabRemoved(tabId)
        }
    }

    fun notifyWebNavigation(eventName: String, tabId: Int, url: String) {
        if (runners.isEmpty()) return
        for (runner in runners.values) {
            runner.notifyWebNavigation(eventName, tabId, url)
        }
    }

    fun listContextMenus(contextType: String = "all"): List<Map<String, Any?>> {
        val want = contextType.trim().lowercase(Locale.US)
        val out = ArrayList<Map<String, Any?>>()
        for ((extId, list) in contextMenus) {
            synchronized(list) {
                for (item in list) {
                    val matches = want == "all" ||
                        item.contexts.isEmpty() ||
                        item.contexts.any { it == "all" || it == want }
                    if (matches) {
                        out.add(
                            mapOf(
                                "extId" to extId,
                                "id" to item.id,
                                "title" to item.title,
                                "contexts" to item.contexts
                            )
                        )
                    }
                }
            }
        }
        return out
    }

    fun dispatchContextMenuClick(
        extId: String,
        menuId: String,
        linkUrl: String,
        srcUrl: String,
        pageUrl: String,
        selectionText: String
    ) {
        val runner = runners[extId] ?: return
        val info = JSONObject().apply {
            put("menuItemId", menuId)
            if (linkUrl.isNotEmpty()) put("linkUrl", linkUrl)
            if (srcUrl.isNotEmpty()) put("srcUrl", srcUrl)
            if (pageUrl.isNotEmpty()) put("pageUrl", pageUrl)
            if (selectionText.isNotEmpty()) put("selectionText", selectionText)
            put("editable", false)
        }
        val pv = webViewFactory?.activePlatformWebView()
        val tab = JSONObject().apply {
            put("id", pv?.tabViewId() ?: 1)
            put("windowId", 1)
            put("active", true)
            put("url", pv?.pageUrl() ?: pageUrl)
            put("title", pv?.pageTitle() ?: "")
        }
        runner.notifyContextMenuClick(info.toString(), tab.toString())
    }

    fun notifyPortConnect(extId: String, portId: String, portName: String, senderJson: String) {
        val runner = runners[extId] ?: return
        runner.notifyPortConnect(portId, portName, senderJson)
    }

    fun notifyPortMessage(extId: String, portId: String, msgJson: String) {
        val runner = runners[extId] ?: return
        runner.notifyPortMessage(portId, msgJson)
    }

    fun notifyPortDisconnect(extId: String, portId: String) {
        val runner = runners[extId] ?: return
        runner.notifyPortDisconnect(portId)
    }

    private fun activeTabSnapshotJson(): String {
        val pv = webViewFactory?.activePlatformWebView() ?: return "[]"
        val obj = JSONObject().apply {
            put("id", pv.tabViewId())
            put("windowId", 1)
            put("index", 0)
            put("active", true)
            put("highlighted", true)
            put("currentWindow", true)
            put("incognito", pv.isIncognito)
            put("url", pv.pageUrl())
            put("title", pv.pageTitle())
            put("status", "complete")
        }
        return JSONArray().put(obj).toString()
    }

    @SuppressLint("SetJavaScriptEnabled")
    private class BgRunner(
        private val context: Context,
        private val meta: AurexExtensionEngine.ExtensionMeta
    ) {
        private val extId = meta.id
        private val extDir = AurexExtensionEngine.extensionDir(extId)
        private val webView = WebView(context)
        private val pendingReplies = ConcurrentHashMap<String, (String) -> Unit>()
        private var seq = 1
        @Volatile private var hibernated = false
        private var lastBadgeText = ""
        private var lastBadgeColor = ""
        private val idleRunnable = Runnable {
            if (!hibernated) {
                hibernated = true
                runCatching {
                    // Never call webView.onPause() or RENDERER_PRIORITY_WAIVED on the extension host WebView:
                    // on Android 16 + WebView 161 all WebViews share Chromium's renderer/Viz compositor,
                    // so pausing/waiving this hidden WebView every 50s can stall active browser tabs.
                    if (android.os.Build.VERSION.SDK_INT >= 26) {
                        webView.setRendererPriorityPolicy(WebView.RENDERER_PRIORITY_BOUND, false)
                    }
                }
            }
        }

        private fun wake() {
            mainHandler.removeCallbacks(idleRunnable)
            if (hibernated) {
                hibernated = false
                runCatching {
                    if (android.os.Build.VERSION.SDK_INT >= 26) {
                        webView.setRendererPriorityPolicy(WebView.RENDERER_PRIORITY_IMPORTANT, false)
                    }
                    webView.onResume()
                }
            }
            mainHandler.postDelayed(idleRunnable, 50_000L)
        }

        init {
            wake()
            webView.settings.apply {
                javaScriptEnabled = true
                domStorageEnabled = true
                databaseEnabled = true
                allowFileAccess = false
                allowContentAccess = false
                mixedContentMode = WebSettings.MIXED_CONTENT_NEVER_ALLOW
                cacheMode = WebSettings.LOAD_DEFAULT
            }
            webView.addJavascriptInterface(BgJsBridge(), "AurexBgBridge")
            webView.webChromeClient = object : WebChromeClient() {
                override fun onConsoleMessage(cm: ConsoleMessage?): Boolean {
                    if (cm != null) {
                        val lvl = cm.messageLevel()
                        val lvlStr = when (lvl) {
                            ConsoleMessage.MessageLevel.ERROR -> "error"
                            ConsoleMessage.MessageLevel.WARNING -> "warn"
                            else -> "log"
                        }
                        val detail = "${cm.message()} (${cm.sourceId()}:${cm.lineNumber()})"
                        AurexExtensionEngine.appendExtLog(extId, lvlStr, "bg", detail)
                        val msg = "[$extId] $detail"
                        val isDebug = (context.applicationInfo.flags and android.content.pm.ApplicationInfo.FLAG_DEBUGGABLE) != 0
                        when (lvl) {
                            ConsoleMessage.MessageLevel.ERROR -> Log.e(TAG, msg)
                            ConsoleMessage.MessageLevel.WARNING -> if (isDebug) Log.w(TAG, msg)
                            else -> if (isDebug) Log.d(TAG, msg)
                        }
                    }
                    return true
                }
            }
            webView.webViewClient = object : WebViewClient() {
                override fun shouldInterceptRequest(
                    view: WebView?,
                    request: WebResourceRequest?
                ): WebResourceResponse? {
                    val u = request?.url ?: return null
                    val scheme = u.scheme?.lowercase(Locale.US) ?: ""
                    val host = u.host?.lowercase(Locale.US) ?: ""
                    val targetRel: String? = when {
                        host == "aurex-ext.local" -> {
                            val segs = u.pathSegments
                            if (segs.size >= 2 && segs[0] == extId) segs.drop(1).joinToString("/") else null
                        }
                        scheme == "chrome-extension" && host == extId -> {
                            u.path?.removePrefix("/")
                        }
                        else -> null
                    }
                    if (!targetRel.isNullOrEmpty()) {
                        val cleanRel = targetRel.substringBefore('?').substringBefore('#')
                        if (cleanRel == "__aurex_bg_host__.html") {
                            val html = buildHostHtml()
                            return WebResourceResponse(
                                "text/html",
                                "utf-8",
                                ByteArrayInputStream(html.toByteArray(Charsets.UTF_8))
                            )
                        }
                        if (meta.backgroundPage.isNotEmpty() && cleanRel.equals(meta.backgroundPage, ignoreCase = true)) {
                            val target = File(extDir, cleanRel)
                            if (target.exists() && target.isFile) {
                                val raw = runCatching { target.readText(Charsets.UTF_8) }.getOrNull()
                                if (raw != null) {
                                    val injected = injectShimIntoHtml(raw)
                                    return WebResourceResponse(
                                        "text/html",
                                        "utf-8",
                                        ByteArrayInputStream(injected.toByteArray(Charsets.UTF_8))
                                    )
                                }
                            }
                        }
                        return AurexExtensionEngine.serveExtensionAsset(extId, cleanRel)
                    }
                    return null
                }

                override fun onRenderProcessGone(view: WebView?, detail: RenderProcessGoneDetail?): Boolean {
                    val crashed = if (android.os.Build.VERSION.SDK_INT >= 26) detail?.didCrash() == true else false
                    Log.w(TAG, "Extension background renderer gone for $extId (didCrash=$crashed)")
                    AurexCrashVault.recordRendererGone("ExtBg:$extId", crashed, extId)
                    runners.remove(extId)
                    AurexExtensionPortHub.closeAllForExtension(extId)
                    runCatching { destroy() }
                    return true
                }
            }
            if (meta.backgroundPage.isNotEmpty()) {
                webView.loadUrl("https://aurex-ext.local/$extId/${meta.backgroundPage}")
            } else {
                webView.loadUrl("https://aurex-ext.local/$extId/__aurex_bg_host__.html")
            }
        }

        private fun loadLocaleMessagesJson(): String =
            AurexExtensionEngine.getCachedLocaleMessagesJson(extId, compact = true)

        private fun buildShimJs(): String {
            val qId = JSONObject.quote(extId)
            val qName = JSONObject.quote(meta.name)
            val qVer = JSONObject.quote(meta.version)
            val qOpt = JSONObject.quote(meta.optionsPage)
            val i18nJson = loadLocaleMessagesJson()
            val manifestRaw = AurexExtensionEngine.getCachedManifestJson(extId)
                .takeIf { it.trimStart().startsWith("{") } ?: "{}"
            val onInstalledDetailsJson = consumeInstallEventJson(context, meta)
            return """
(function(){
  if (window.__axBgShimLoaded) return;
  window.__axBgShimLoaded = 1;
  var B = window.AurexBgBridge;
  var extId = $qId;
  var i18nMap = $i18nJson;
  var onInstalledDetails = $onInstalledDetailsJson;
  var onInstalledDispatched = false;
  var fullManifest = null;
  try { fullManifest = $manifestRaw; } catch(e) { fullManifest = { name: $qName, version: $qVer, manifest_version: ${meta.manifestVersion}, options_page: $qOpt || undefined }; }
  var msgListeners = [];
  var connectListeners = [];
  var storageListeners = [];
  var alarmListeners = [];
  var pendingConnectQueue = [];
  var pendingMsgQueue = [];
  var timers = {};
  var alarmMeta = {};
  var ports = {};
  var tabMsgPending = {};
  var tabMsgSeq = 1;
  var scriptPending = {};
  var scriptSeq = 1;
  var capturePending = {};
  var captureSeq = 1;
  var fetchPending = {};
  var fetchSeq = 1;

  window.addEventListener('error', function(ev) {
    try { console.error('[BG error]', ev && ev.message, ev && ev.filename, ev && ev.lineno, ev && ev.error && ev.error.stack); } catch(e) {}
  });
  window.addEventListener('unhandledrejection', function(ev) {
    try { console.error('[BG rejection]', ev && ev.reason && (ev.reason.stack || ev.reason.message || String(ev.reason))); } catch(e) {}
  });

  // CORS-free fetch proxy for external HTTP(S) requests from background scripts
  var origFetch = window.fetch ? window.fetch.bind(window) : null;
  window.__axBgFetchReply = function(reqId, status, statusText, headersJson, bodyB64, errMsg) {
    var entry = fetchPending[reqId];
    if (!entry) return;
    delete fetchPending[reqId];
    if (errMsg) {
      entry.reject(new TypeError(errMsg));
      return;
    }
    try {
      var bin = atob(bodyB64 || '');
      var bytes = new Uint8Array(bin.length);
      for (var i = 0; i < bin.length; i++) bytes[i] = bin.charCodeAt(i);
      var hdrs = new Headers();
      try {
        var parsed = JSON.parse(headersJson || '{}');
        Object.keys(parsed).forEach(function(k) { try { hdrs.set(k, String(parsed[k])); } catch(e) {} });
      } catch(e) {}
      entry.resolve(new Response(bytes, { status: status || 200, statusText: statusText || 'OK', headers: hdrs }));
    } catch(e) {
      entry.reject(e);
    }
  };
  window.fetch = function(input, init) {
    try {
      var u = (typeof input === 'string') ? input : (input && input.url ? String(input.url) : String(input || ''));
      if (/^https?:\/\//i.test(u) && u.indexOf('https://aurex-ext.local/') !== 0 && B && B.nativeFetchAsync) {
        var opts = init || {};
        var method = String(opts.method || (input && input.method) || 'GET').toUpperCase();
        var hdrObj = {};
        if (opts.headers) {
          if (opts.headers instanceof Headers) {
            opts.headers.forEach(function(v, k) { hdrObj[k] = v; });
          } else if (Array.isArray(opts.headers)) {
            opts.headers.forEach(function(p) { if (p && p.length >= 2) hdrObj[String(p[0])] = String(p[1]); });
          } else if (typeof opts.headers === 'object') {
            Object.keys(opts.headers).forEach(function(k) { hdrObj[k] = String(opts.headers[k]); });
          }
        }
        var bodyStr = (opts.body != null && typeof opts.body === 'string') ? opts.body : '';
        return new Promise(function(resolve, reject) {
          var rid = 'bf_' + (fetchSeq++);
          fetchPending[rid] = { resolve: resolve, reject: reject };
          try {
            B.nativeFetchAsync(rid, u, method, JSON.stringify(hdrObj), bodyStr);
          } catch(e) {
            delete fetchPending[rid];
            if (origFetch) origFetch(input, init).then(resolve, reject);
            else reject(e);
          }
        });
      }
    } catch(e) {}
    return origFetch ? origFetch(input, init) : Promise.reject(new TypeError('fetch unavailable'));
  };

  function makeEvent(listRef, onFirstListener) {
    var ls = listRef || [];
    return {
      addListener: function(fn) {
        if (typeof fn === 'function' && ls.indexOf(fn) === -1) {
          var wasEmpty = ls.length === 0;
          ls.push(fn);
          if (wasEmpty && typeof onFirstListener === 'function') {
            try { onFirstListener(); } catch(e) {}
          }
        }
      },
      removeListener: function(fn) { var i = ls.indexOf(fn); if (i >= 0) ls.splice(i, 1); },
      hasListener: function(fn) { return ls.indexOf(fn) >= 0; },
      hasListeners: function() { return ls.length > 0; },
      _emit: function() { var a = arguments; ls.slice().forEach(function(fn) { try { fn.apply(null, a); } catch(e) {} }); }
    };
  }

  function deliverMessageNow(reqId, msgJson, senderJson) {
    try {
      var msg = JSON.parse(msgJson || 'null');
      var sender = JSON.parse(senderJson || '{}');
      var responded = false;
      function sendResp(val) {
        if (responded) return;
        responded = true;
        try { B.replyMessage(reqId, JSON.stringify(val === undefined ? null : val)); } catch(e) {}
      }
      var keptAsync = false;
      for (var i = 0; i < msgListeners.length; i++) {
        try {
          var ret = msgListeners[i](msg, sender, sendResp);
          if (ret === true) keptAsync = true;
          else if (ret && typeof ret.then === 'function') {
            keptAsync = true;
            ret.then(sendResp, function(){ sendResp(null); });
          }
        } catch(e) { console.error('[BG onMessage]', e); }
      }
      if (!keptAsync && !responded) sendResp(null);
      else setTimeout(function(){ if (!responded) sendResp(null); }, 2500);
    } catch(e) {
      try { B.replyMessage(reqId, 'null'); } catch(e2) {}
    }
  }

  window.__axBgDispatch = function(reqId, msgJson, senderJson) {
    if (msgListeners.length === 0) {
      pendingMsgQueue.push([reqId, msgJson, senderJson]);
      setTimeout(function() {
        var idx = -1;
        for (var i = 0; i < pendingMsgQueue.length; i++) {
          if (pendingMsgQueue[i][0] === reqId) { idx = i; break; }
        }
        if (idx >= 0) {
          pendingMsgQueue.splice(idx, 1);
          try { B.replyMessage(reqId, 'null'); } catch(e) {}
        }
      }, 2200);
      return;
    }
    deliverMessageNow(reqId, msgJson, senderJson);
  };

  function deliverPortConnectNow(portId, portName, senderJson) {
    try {
      var sender = JSON.parse(senderJson || '{}');
      var onMsg = makeEvent();
      var onDisc = makeEvent();
      var port = {
        name: portName || '',
        sender: sender,
        onMessage: onMsg,
        onDisconnect: onDisc,
        postMessage: function(msg) {
          try { B.portPostMessage(portId, JSON.stringify(msg === undefined ? null : msg)); } catch(e) {}
        },
        disconnect: function() {
          delete ports[portId];
          try { B.portDisconnect(portId); } catch(e) {}
          onDisc._emit(port);
        }
      };
      ports[portId] = port;
      connectListeners.slice().forEach(function(fn) {
        try { fn(port); } catch(e) { console.error('[BG onConnect]', e); }
      });
    } catch(e) {}
  }

  window.__axBgPortConnect = function(portId, portName, senderJson) {
    if (connectListeners.length === 0) {
      pendingConnectQueue.push([portId, portName, senderJson]);
      return;
    }
    deliverPortConnectNow(portId, portName, senderJson);
  };

  window.__axBgPortMessage = function(portId, msgJson) {
    try {
      var port = ports[portId];
      if (!port) {
        setTimeout(function() {
          var p2 = ports[portId];
          if (p2) { try { p2.onMessage._emit(JSON.parse(msgJson || 'null'), p2); } catch(e) {} }
        }, 120);
        return;
      }
      var msg = JSON.parse(msgJson || 'null');
      port.onMessage._emit(msg, port);
    } catch(e) {}
  };

  window.__axBgPortDisconnect = function(portId) {
    try {
      var port = ports[portId];
      if (!port) return;
      delete ports[portId];
      port.onDisconnect._emit(port);
    } catch(e) {}
  };

  window.__axBgStorageChanged = function(changesJson, areaName) {
    try {
      var ch = JSON.parse(changesJson || '{}');
      var area = areaName || 'local';
      for (var i = 0; i < storageListeners.length; i++) {
        try { storageListeners[i](ch, area); } catch(e) {}
      }
    } catch(e) {}
  };

  window.__axBgTabReply = function(reqId, payloadJson) {
    try {
      var cb = tabMsgPending[reqId];
      if (!cb) return;
      delete tabMsgPending[reqId];
      cb(payloadJson ? JSON.parse(payloadJson) : undefined);
    } catch(e) {}
  };

  window.__axBgScriptReply = function(reqId, resultJson) {
    try {
      var cb = scriptPending[reqId];
      if (!cb) return;
      delete scriptPending[reqId];
      var val = undefined;
      try { val = JSON.parse(resultJson || 'null'); } catch(e) { val = resultJson; }
      cb([{ frameId: 0, result: val }]);
    } catch(e) {}
  };

  window.__axBgCaptureReply = function(reqId, dataUrl) {
    try {
      var cb = capturePending[reqId];
      if (!cb) return;
      delete capturePending[reqId];
      cb(dataUrl || '');
    } catch(e) {}
  };

  window.__axBgTabUpdated = function(tabId, url, title, status) {
    try {
      var changeInfo = { status: status, url: url, title: title };
      var tab = { id: tabId, windowId: 1, index: 0, active: true, highlighted: true, currentWindow: true, url: url, title: title, status: status };
      if (api && api.tabs && api.tabs.onUpdated && api.tabs.onUpdated._emit) {
        api.tabs.onUpdated._emit(tabId, changeInfo, tab);
      }
    } catch(e) {}
  };

  window.__axBgTabActivated = function(tabId) {
    try {
      if (api && api.tabs && api.tabs.onActivated && api.tabs.onActivated._emit) {
        api.tabs.onActivated._emit({ tabId: tabId, windowId: 1 });
      }
    } catch(e) {}
  };

  window.__axBgTabRemoved = function(tabId) {
    try {
      if (api && api.tabs && api.tabs.onRemoved && api.tabs.onRemoved._emit) {
        api.tabs.onRemoved._emit(tabId, { windowId: 1, isWindowClosing: false });
      }
    } catch(e) {}
  };

  window.__axBgWebNav = function(eventName, tabId, url) {
    try {
      var ev = api && api.webNavigation && api.webNavigation[eventName];
      if (ev && ev._emit) {
        ev._emit({ tabId: tabId, url: url, frameId: 0, parentFrameId: -1, timeStamp: Date.now() });
      }
    } catch(e) {}
  };

  window.__axBgCtxMenuClick = function(infoJson, tabJson) {
    try {
      var info = JSON.parse(infoJson || '{}');
      var tab = JSON.parse(tabJson || '{}');
      if (api && api.contextMenus && api.contextMenus.onClicked && api.contextMenus.onClicked._emit) {
        api.contextMenus.onClicked._emit(info, tab);
      }
    } catch(e) {}
  };

  function makeStore(area) {
    var a = area || 'local';
    return {
      QUOTA_BYTES: 10485760,
      QUOTA_BYTES_PER_ITEM: 8192,
      MAX_ITEMS: 512,
      get: function(keys, cb) {
        return new Promise(function(resolve) {
          try {
            var kJson = keys == null ? 'null' : JSON.stringify(keys);
            var raw = B.storageGetArea ? B.storageGetArea(a, kJson) : B.storageGet(kJson);
            var obj = JSON.parse(raw || '{}');
            if (typeof cb === 'function') try { cb(obj); } catch(e) {}
            resolve(obj);
          } catch(e) { if (typeof cb === 'function') try { cb({}); } catch(e2) {} resolve({}); }
        });
      },
      set: function(items, cb) {
        return new Promise(function(resolve) {
          try {
            var s = JSON.stringify(items || {});
            if (B.storageSetArea) B.storageSetArea(a, s); else B.storageSet(s);
          } catch(e) {}
          if (typeof cb === 'function') try { cb(); } catch(e) {}
          resolve();
        });
      },
      remove: function(keys, cb) {
        return new Promise(function(resolve) {
          try {
            var s = JSON.stringify(keys);
            if (B.storageRemoveArea) B.storageRemoveArea(a, s); else B.storageRemove(s);
          } catch(e) {}
          if (typeof cb === 'function') try { cb(); } catch(e) {}
          resolve();
        });
      },
      clear: function(cb) {
        return new Promise(function(resolve) {
          try {
            if (B.storageClearArea) B.storageClearArea(a); else B.storageClear();
          } catch(e) {}
          if (typeof cb === 'function') try { cb(); } catch(e) {}
          resolve();
        });
      },
      getBytesInUse: function(keys, cb) {
        var fn = typeof keys === 'function' ? keys : cb;
        if (typeof fn === 'function') try { fn(0); } catch(e) {}
        return Promise.resolve(0);
      }
    };
  }

  function queryTabs(q, cb) {
    if (typeof q === 'function') { cb = q; q = {}; }
    var arr = [];
    try {
      var raw = B.tabsQueryFiltered ? B.tabsQueryFiltered(JSON.stringify(q || {})) : B.tabsQuery();
      arr = JSON.parse(raw || '[]');
    } catch(e) { arr = []; }
    if (typeof cb === 'function') try { cb(arr); } catch(e) {}
    return Promise.resolve(arr);
  }

  function makeWinObj() {
    var arr = [];
    try { arr = JSON.parse((B.tabsQueryFiltered ? B.tabsQueryFiltered('{}') : B.tabsQuery()) || '[]'); } catch(e) { arr = []; }
    return { id: 1, focused: true, alwaysOnTop: false, incognito: false, type: 'normal', state: 'normal', tabs: arr };
  }

  var standardFonts = [
    { fontId: 'sans-serif', displayName: 'Sans Serif' },
    { fontId: 'serif', displayName: 'Serif' },
    { fontId: 'monospace', displayName: 'Monospace' },
    { fontId: 'Roboto', displayName: 'Roboto' },
    { fontId: 'Arial', displayName: 'Arial' },
    { fontId: 'Georgia', displayName: 'Georgia' },
    { fontId: 'Helvetica', displayName: 'Helvetica' },
    { fontId: 'Verdana', displayName: 'Verdana' },
    { fontId: 'Times New Roman', displayName: 'Times New Roman' },
    { fontId: 'Courier New', displayName: 'Courier New' }
  ];

  var sessionDnrRules = {};

  var api = {
    runtime: {
      id: extId,
      lastError: null,
      getURL: function(p) { return 'https://aurex-ext.local/' + extId + '/' + String(p || '').replace(/^\/+/, ''); },
      getManifest: function() { return fullManifest || { name: $qName, version: $qVer, manifest_version: ${meta.manifestVersion}, options_page: $qOpt || undefined }; },
      getPlatformInfo: function(cb) {
        var info = { os: 'android', arch: 'arm64', nacl_arch: 'arm' };
        if (typeof cb === 'function') try { cb(info); } catch(e) {}
        return Promise.resolve(info);
      },
      getContexts: function(filter, cb) {
        var list = [];
        if (typeof cb === 'function') try { cb(list); } catch(e) {}
        return Promise.resolve(list);
      },
      getBackgroundPage: function(cb) {
        if (typeof cb === 'function') try { cb(window); } catch(e) {}
        return Promise.resolve(window);
      },
      onInstalled: (function() {
        var ev = makeEvent();
        var origAdd = ev.addListener;
        ev.addListener = function(fn) {
          origAdd(fn);
          if (onInstalledDetails && !onInstalledDispatched) {
            onInstalledDispatched = true;
            var d = onInstalledDetails;
            onInstalledDetails = null;
            try { setTimeout(function(){ ev._emit(d); }, 50); } catch(e) {}
          }
        };
        return ev;
      })(),
      onStartup: { addListener: function(fn) { try { setTimeout(fn, 60); } catch(e) {} }, removeListener: function(){} },
      onSuspend: makeEvent(),
      onSuspendCanceled: makeEvent(),
      onRestartRequired: makeEvent(),
      onUpdateAvailable: makeEvent(),
      onMessage: makeEvent(msgListeners, function() {
        var q = pendingMsgQueue.splice(0);
        q.forEach(function(item) { deliverMessageNow(item[0], item[1], item[2]); });
      }),
      onMessageExternal: makeEvent(),
      onConnect: makeEvent(connectListeners, function() {
        var q = pendingConnectQueue.splice(0);
        q.forEach(function(item) { deliverPortConnectNow(item[0], item[1], item[2]); });
      }),
      onConnectExternal: makeEvent(),
      sendMessage: function(a, b, c) {
        var msg = a;
        var cb = (typeof b === 'function') ? b : (typeof c === 'function' ? c : null);
        if (typeof a === 'string' && b !== undefined && typeof b !== 'function') { msg = b; }
        try { B.broadcastMessage(JSON.stringify(msg === undefined ? null : msg)); } catch(e) {}
        if (typeof cb === 'function') try { cb(undefined); } catch(e) {}
        return Promise.resolve(undefined);
      },
      setUninstallURL: function(url, cb) { if (typeof cb === 'function') cb(); return Promise.resolve(); },
      requestUpdateCheck: function(cb) { var r = ['no_update', {}]; if (typeof cb === 'function') cb(r[0], r[1]); return Promise.resolve({ status: 'no_update' }); },
      restart: function() {},
      openOptionsPage: function(cb) {
        try { if ($qOpt) B.openTab('https://aurex-ext.local/' + extId + '/' + $qOpt); } catch(e) {}
        if (typeof cb === 'function') try { cb(); } catch(e) {}
        return Promise.resolve();
      }
    },
    extension: {
      getURL: function(p) { return api.runtime.getURL(p); },
      isAllowedIncognitoAccess: function(cb) { if (typeof cb === 'function') try { cb(true); } catch(e) {} return Promise.resolve(true); },
      isAllowedFileSchemeAccess: function(cb) { if (typeof cb === 'function') try { cb(false); } catch(e) {} return Promise.resolve(false); },
      getBackgroundPage: function() { return window; },
      getViews: function() { return []; }
    },
    storage: {
      local: makeStore('local'),
      sync: makeStore('sync'),
      session: (function() {
        var mem = {};
        return {
          get: function(keys, cb) {
            if (typeof keys === 'function') { cb = keys; keys = null; }
            var out = {};
            if (keys == null) { Object.keys(mem).forEach(function(k){ out[k] = mem[k]; }); }
            else if (typeof keys === 'string') { if (keys in mem) out[keys] = mem[keys]; }
            else if (Array.isArray(keys)) { keys.forEach(function(k){ if (k in mem) out[k] = mem[k]; }); }
            else if (typeof keys === 'object') { Object.keys(keys).forEach(function(k){ out[k] = (k in mem) ? mem[k] : keys[k]; }); }
            if (typeof cb === 'function') try { cb(out); } catch (e) {}
            return Promise.resolve(out);
          },
          set: function(items, cb) {
            if (items && typeof items === 'object') Object.keys(items).forEach(function(k){ mem[k] = items[k]; });
            if (typeof cb === 'function') try { cb(); } catch (e) {}
            return Promise.resolve();
          },
          remove: function(keys, cb) {
            var arr = Array.isArray(keys) ? keys : [keys];
            arr.forEach(function(k){ delete mem[k]; });
            if (typeof cb === 'function') try { cb(); } catch (e) {}
            return Promise.resolve();
          },
          clear: function(cb) {
            mem = {};
            if (typeof cb === 'function') try { cb(); } catch (e) {}
            return Promise.resolve();
          },
          getBytesInUse: function(keys, cb) {
            var c = typeof keys === 'function' ? keys : cb;
            if (typeof c === 'function') try { c(0); } catch (e) {}
            return Promise.resolve(0);
          }
        };
      })(),
      managed: makeStore('local'),
      onChanged: makeEvent(storageListeners)
    },
    alarms: {
      create: function(name, info) {
        var n = typeof name === 'string' ? name : '';
        var cfg = typeof name === 'object' ? name : (info || {});
        var delayMs = Math.max(1000, ((cfg.delayInMinutes || cfg.periodInMinutes || 1) * 60000));
        if (timers[n]) clearTimeout(timers[n]);
        var rec = { name: n, scheduledTime: Date.now() + delayMs, periodInMinutes: cfg.periodInMinutes };
        alarmMeta[n] = rec;
        timers[n] = setTimeout(function() {
          delete alarmMeta[n];
          for (var i = 0; i < alarmListeners.length; i++) {
            try { alarmListeners[i]({ name: n, scheduledTime: Date.now() }); } catch(e) {}
          }
        }, delayMs);
      },
      get: function(name, cb) {
        var r = alarmMeta[name] || undefined;
        if (typeof cb === 'function') try { cb(r); } catch(e) {}
        return Promise.resolve(r);
      },
      getAll: function(cb) {
        var arr = Object.keys(alarmMeta).map(function(k) { return alarmMeta[k]; });
        if (typeof cb === 'function') try { cb(arr); } catch(e) {}
        return Promise.resolve(arr);
      },
      clear: function(name, cb) {
        if (timers[name]) { clearTimeout(timers[name]); delete timers[name]; }
        delete alarmMeta[name];
        if (typeof cb === 'function') try { cb(true); } catch(e) {}
        return Promise.resolve(true);
      },
      clearAll: function(cb) {
        Object.keys(timers).forEach(function(k) { clearTimeout(timers[k]); delete timers[k]; });
        alarmMeta = {};
        if (typeof cb === 'function') try { cb(true); } catch(e) {}
        return Promise.resolve(true);
      },
      onAlarm: makeEvent(alarmListeners)
    },
    tabs: {
      TAB_ID_NONE: -1,
      query: function(q, cb) { return queryTabs(q, cb); },
      get: function(id, cb) {
        var arr = [];
        try { arr = JSON.parse((B.tabsQueryFiltered ? B.tabsQueryFiltered('{}') : B.tabsQuery()) || '[]'); } catch(e) {}
        var t = null;
        for (var i = 0; i < arr.length; i++) {
          if (arr[i] && arr[i].id === id) { t = arr[i]; break; }
        }
        if (!t) t = arr[0] || null;
        if (typeof cb === 'function') try { cb(t); } catch(e) {}
        return Promise.resolve(t);
      },
      sendMessage: function(tabId, msg, optsOrCb, maybeCb) {
        var cb = typeof optsOrCb === 'function' ? optsOrCb : (typeof maybeCb === 'function' ? maybeCb : null);
        return new Promise(function(resolve) {
          var rid = 'bt_' + (tabMsgSeq++);
          tabMsgPending[rid] = function(val) {
            if (typeof cb === 'function') try { cb(val); } catch(e) {}
            resolve(val);
          };
          var tid = typeof tabId === 'number' ? tabId : -1;
          try {
            if (B.tabsSendMessageToTab) B.tabsSendMessageToTab(tid, rid, JSON.stringify(msg === undefined ? null : msg));
            else B.tabsSendMessage(rid, JSON.stringify(msg === undefined ? null : msg));
          } catch(e) { resolve(undefined); }
          setTimeout(function() {
            if (tabMsgPending[rid]) {
              delete tabMsgPending[rid];
              if (typeof cb === 'function') try { cb(undefined); } catch(e) {}
              resolve(undefined);
            }
          }, 2200);
        });
      },
      connect: function(tabId, info) {
        var tid = typeof tabId === 'number' ? tabId : -1;
        var pname = (info && info.name) ? String(info.name) : '';
        var pid = 'bp_' + (tabMsgSeq++) + '_' + Date.now();
        var onMsg = makeEvent();
        var onDisc = makeEvent();
        var port = {
          name: pname,
          sender: { id: EXT_ID },
          onMessage: onMsg,
          onDisconnect: onDisc,
          postMessage: function(msg) {
            try { B.portPostMessage(pid, JSON.stringify(msg === undefined ? null : msg)); } catch(e) {}
          },
          disconnect: function() {
            delete ports[pid];
            try { B.portDisconnect(pid); } catch(e) {}
            onDisc._emit(port);
          }
        };
        ports[pid] = port;
        try {
          if (B && B.tabsConnectToTab) B.tabsConnectToTab(tid, pid, pname);
        } catch(e) {}
        return port;
      },
      create: function(opts, cb) {
        var u = (opts && opts.url) ? String(opts.url) : '';
        if (u) try { B.openTab(u); } catch(e) {}
        var t = { id: 2, url: u, active: true };
        if (typeof cb === 'function') try { cb(t); } catch(e) {}
        return Promise.resolve(t);
      },
      update: function(id, props, cb) {
        var tid = typeof id === 'number' ? id : -1;
        var p = typeof id === 'object' ? id : props;
        var fn = typeof props === 'function' ? props : cb;
        if (p && p.url) {
          try {
            if (B.updateTabUrl) B.updateTabUrl(tid, String(p.url));
            else B.openTab(String(p.url));
          } catch(e) {}
        }
        return queryTabs({}, function(a) { if (typeof fn === 'function') try { fn(a[0] || null); } catch(e) {} });
      },
      reload: function(id, cb) {
        var tid = typeof id === 'number' ? id : -1;
        var fn = typeof id === 'function' ? id : cb;
        try {
          if (B.reloadTabById) B.reloadTabById(tid);
          else B.reloadActiveTab();
        } catch(e) {}
        if (typeof fn === 'function') try { fn(); } catch(e) {}
        return Promise.resolve();
      },
      executeScript: function(tabId, details, cb) {
        var tid = typeof tabId === 'number' ? tabId : -1;
        var d = typeof tabId === 'object' ? tabId : details;
        var fn = typeof details === 'function' ? details : cb;
        var inj = { target: { tabId: tid } };
        if (d && d.file) inj.files = [d.file];
        if (d && d.code) inj.func = new Function(d.code);
        return api.scripting.executeScript(inj, fn);
      },
      insertCSS: function(tabId, details, cb) {
        var tid = typeof tabId === 'number' ? tabId : -1;
        var d = typeof tabId === 'object' ? tabId : details;
        var fn = typeof details === 'function' ? details : cb;
        return api.scripting.insertCSS({ target: { tabId: tid }, css: d && d.code, files: d && d.file ? [d.file] : [] }, fn);
      },
      removeCSS: function(tabId, details, cb) {
        var tid = typeof tabId === 'number' ? tabId : -1;
        var d = typeof tabId === 'object' ? tabId : details;
        var fn = typeof details === 'function' ? details : cb;
        return api.scripting.removeCSS({ target: { tabId: tid }, css: d && d.code, files: d && d.file ? [d.file] : [] }, fn);
      },
      captureVisibleTab: function(wId, opts, cb) {
        var fn = typeof wId === 'function' ? wId : (typeof opts === 'function' ? opts : cb);
        return new Promise(function(resolve) {
          if (!B || !B.captureVisibleTabAsync) {
            if (typeof fn === 'function') try { fn(''); } catch(e) {}
            resolve('');
            return;
          }
          var rid = 'cap_' + (captureSeq++);
          capturePending[rid] = function(dataUrl) {
            if (typeof fn === 'function') try { fn(dataUrl); } catch(e) {}
            resolve(dataUrl);
          };
          try { B.captureVisibleTabAsync(rid); } catch(e) {
            delete capturePending[rid];
            if (typeof fn === 'function') try { fn(''); } catch(e2) {}
            resolve('');
          }
          setTimeout(function() {
            if (capturePending[rid]) {
              delete capturePending[rid];
              if (typeof fn === 'function') try { fn(''); } catch(e) {}
              resolve('');
            }
          }, 3000);
        });
      },
      onCreated: makeEvent(),
      onUpdated: makeEvent(),
      onActivated: makeEvent(),
      onRemoved: makeEvent(),
      onReplaced: makeEvent(),
      onZoomChange: makeEvent(),
      onDetached: makeEvent(),
      onAttached: makeEvent()
    },
    windows: {
      WINDOW_ID_NONE: -1,
      WINDOW_ID_CURRENT: -2,
      getCurrent: function(opts, cb) {
        var fn = typeof opts === 'function' ? opts : cb;
        var w = makeWinObj();
        if (typeof fn === 'function') try { fn(w); } catch(e) {}
        return Promise.resolve(w);
      },
      getLastFocused: function(opts, cb) { return api.windows.getCurrent(opts, cb); },
      get: function(id, opts, cb) { return api.windows.getCurrent(opts, cb); },
      getAll: function(opts, cb) {
        var fn = typeof opts === 'function' ? opts : cb;
        var list = [makeWinObj()];
        if (typeof fn === 'function') try { fn(list); } catch(e) {}
        return Promise.resolve(list);
      },
      create: function(opts, cb) {
        var w = makeWinObj();
        if (typeof cb === 'function') try { cb(w); } catch(e) {}
        return Promise.resolve(w);
      },
      update: function(id, info, cb) {
        var w = makeWinObj();
        if (typeof cb === 'function') try { cb(w); } catch(e) {}
        return Promise.resolve(w);
      },
      remove: function(id, cb) { if (typeof cb === 'function') try { cb(); } catch(e) {} return Promise.resolve(); },
      onCreated: makeEvent(),
      onRemoved: makeEvent(),
      onFocusChanged: makeEvent()
    },
    commands: {
      getAll: function(cb) { if (typeof cb === 'function') try { cb([]); } catch(e) {} return Promise.resolve([]); },
      onCommand: makeEvent()
    },
    fontSettings: {
      getFontList: function(cb) {
        if (typeof cb === 'function') try { cb(standardFonts); } catch(e) {}
        return Promise.resolve(standardFonts);
      }
    },
    webNavigation: {
      onBeforeNavigate: makeEvent(),
      onCommitted: makeEvent(),
      onDOMContentLoaded: makeEvent(),
      onCompleted: makeEvent(),
      onErrorOccurred: makeEvent(),
      onHistoryStateUpdated: makeEvent()
    },
    management: {
      getSelf: function(cb) {
        var info = { id: extId, name: $qName, version: $qVer, enabled: true, installType: 'normal', type: 'extension' };
        if (typeof cb === 'function') try { cb(info); } catch(e) {}
        return Promise.resolve(info);
      }
    },
    offscreen: {
      Reason: { MATCH_MEDIA: 'MATCH_MEDIA', DOM_PARSER: 'DOM_PARSER', DOM_SCRAPING: 'DOM_SCRAPING', AUDIO_PLAYBACK: 'AUDIO_PLAYBACK', BLOBS: 'BLOBS', CLIPBOARD: 'CLIPBOARD', LOCAL_STORAGE: 'LOCAL_STORAGE', WORKERS: 'WORKERS' },
      hasDocument: function(cb) { if (typeof cb === 'function') try { cb(false); } catch(e) {} return Promise.resolve(false); },
      createDocument: function(params, cb) { if (typeof cb === 'function') try { cb(); } catch(e) {} return Promise.resolve(); },
      closeDocument: function(cb) { if (typeof cb === 'function') try { cb(); } catch(e) {} return Promise.resolve(); }
    },
    scripting: {
      executeScript: function(injection, cb) {
        return new Promise(function(resolve) {
          var tid = (injection && injection.target && typeof injection.target.tabId === 'number') ? injection.target.tabId : -1;
          var files = (injection && injection.files) || [];
          var funcSrc = (injection && typeof injection.func === 'function') ? String(injection.func) : '';
          var argsJson = (injection && Array.isArray(injection.args)) ? JSON.stringify(injection.args) : '[]';
          var world = (injection && injection.world === 'MAIN') ? 'MAIN' : 'ISOLATED';
          var rid = 'sc_' + (scriptSeq++);
          scriptPending[rid] = function(res) {
            if (typeof cb === 'function') try { cb(res); } catch(e) {}
            resolve(res);
          };
          try {
            if (B.scriptingExecuteWorldAsync) {
              B.scriptingExecuteWorldAsync(rid, tid, JSON.stringify(files), funcSrc, argsJson, world);
            } else if (B.scriptingExecuteAsync) {
              B.scriptingExecuteAsync(rid, tid, JSON.stringify(files), funcSrc, argsJson);
            } else {
              B.scriptingExecuteFiles(JSON.stringify(files));
              delete scriptPending[rid];
              if (typeof cb === 'function') try { cb([]); } catch(e) {}
              resolve([]);
            }
          } catch(e) {
            delete scriptPending[rid];
            if (typeof cb === 'function') try { cb([]); } catch(e2) {}
            resolve([]);
          }
          setTimeout(function() {
            if (scriptPending[rid]) {
              delete scriptPending[rid];
              if (typeof cb === 'function') try { cb([]); } catch(e) {}
              resolve([]);
            }
          }, 3000);
        });
      },
      insertCSS: function(injection, cb) {
        try {
          var tid = (injection && injection.target && typeof injection.target.tabId === 'number') ? injection.target.tabId : -1;
          var css = (injection && injection.css) || '';
          var files = (injection && injection.files) || [];
          if (B.scriptingInsertCssTab) B.scriptingInsertCssTab(tid, String(css), JSON.stringify(files));
          else B.scriptingInsertCss(String(css), JSON.stringify(files));
        } catch(e) {}
        if (typeof cb === 'function') try { cb(); } catch(e) {}
        return Promise.resolve();
      },
      removeCSS: function(injection, cb) {
        try {
          var tid = (injection && injection.target && typeof injection.target.tabId === 'number') ? injection.target.tabId : -1;
          var css = (injection && injection.css) || '';
          var files = (injection && injection.files) || [];
          if (B.scriptingRemoveCssTab) B.scriptingRemoveCssTab(tid, String(css), JSON.stringify(files));
        } catch(e) {}
        if (typeof cb === 'function') try { cb(); } catch(e) {}
        return Promise.resolve();
      },
      registerContentScripts: function(scripts, cb) {
        try { if (B.registerDynScripts) B.registerDynScripts(JSON.stringify(scripts || [])); } catch(e) {}
        if (typeof cb === 'function') try { cb(); } catch(e) {}
        return Promise.resolve();
      },
      unregisterContentScripts: function(filter, cb) {
        try {
          var ids = (filter && Array.isArray(filter.ids)) ? JSON.stringify(filter.ids) : '';
          if (B.unregisterDynScripts) B.unregisterDynScripts(ids);
        } catch(e) {}
        if (typeof cb === 'function') try { cb(); } catch(e) {}
        return Promise.resolve();
      },
      getRegisteredContentScripts: function(filter, cb) {
        var fn = typeof filter === 'function' ? filter : cb;
        var list = [];
        try { if (B.getDynScripts) list = JSON.parse(B.getDynScripts() || '[]'); } catch(e) {}
        if (typeof fn === 'function') try { fn(list); } catch(e) {}
        return Promise.resolve(list);
      },
      updateContentScripts: function(scripts, cb) {
        try { if (B.registerDynScripts) B.registerDynScripts(JSON.stringify(scripts || [])); } catch(e) {}
        if (typeof cb === 'function') try { cb(); } catch(e) {}
        return Promise.resolve();
      }
    },
    declarativeNetRequest: {
      MAX_NUMBER_OF_DYNAMIC_AND_SESSION_RULES: 5000,
      MAX_NUMBER_OF_REGEX_RULES: 1000,
      updateDynamicRules: function(opts, cb) {
        try {
          var rem = (opts && Array.isArray(opts.removeRuleIds)) ? JSON.stringify(opts.removeRuleIds) : '';
          var add = (opts && Array.isArray(opts.addRules)) ? JSON.stringify(opts.addRules) : '';
          if (B.dnrUpdateDynamicRules) B.dnrUpdateDynamicRules(rem, add);
        } catch(e) {}
        if (typeof cb === 'function') try { cb(); } catch(e) {}
        return Promise.resolve();
      },
      getDynamicRules: function(cb) {
        var list = [];
        try { if (B.dnrGetDynamicRules) list = JSON.parse(B.dnrGetDynamicRules() || '[]'); } catch(e) {}
        if (typeof cb === 'function') try { cb(list); } catch(e) {}
        return Promise.resolve(list);
      },
      updateSessionRules: function(opts, cb) {
        try {
          if (opts && Array.isArray(opts.removeRuleIds)) opts.removeRuleIds.forEach(function(id) { delete sessionDnrRules[id]; });
          if (opts && Array.isArray(opts.addRules)) opts.addRules.forEach(function(r) { if (r && r.id != null) sessionDnrRules[r.id] = r; });
        } catch(e) {}
        if (typeof cb === 'function') try { cb(); } catch(e) {}
        return Promise.resolve();
      },
      getSessionRules: function(cb) {
        var list = Object.keys(sessionDnrRules).map(function(k) { return sessionDnrRules[k]; });
        if (typeof cb === 'function') try { cb(list); } catch(e) {}
        return Promise.resolve(list);
      },
      updateEnabledRulesets: function(opts, cb) {
        try {
          var en = (opts && Array.isArray(opts.enableRulesetIds)) ? JSON.stringify(opts.enableRulesetIds) : '';
          var dis = (opts && Array.isArray(opts.disableRulesetIds)) ? JSON.stringify(opts.disableRulesetIds) : '';
          if (B.dnrUpdateEnabledRulesets) B.dnrUpdateEnabledRulesets(en, dis);
        } catch(e) {}
        if (typeof cb === 'function') try { cb(); } catch(e) {}
        return Promise.resolve();
      },
      getEnabledRulesets: function(cb) {
        var list = [];
        try { if (B.dnrGetEnabledRulesets) list = JSON.parse(B.dnrGetEnabledRulesets() || '[]'); } catch(e) {}
        if (typeof cb === 'function') try { cb(list); } catch(e) {}
        return Promise.resolve(list);
      }
    },
    action: {
      setBadgeText: function(d, cb){
        try { if (B.setBadgeText) B.setBadgeText(String((d && d.text) || '')); } catch(e) {}
        if (typeof cb === 'function') try { cb(); } catch(e) {}
        return Promise.resolve();
      },
      getBadgeText: function(d, cb){ if (typeof cb === 'function') cb(''); return Promise.resolve(''); },
      setBadgeBackgroundColor: function(d, cb){
        try {
          var c = d && d.color;
          var hex = '';
          if (typeof c === 'string') { hex = c; }
          else if (Array.isArray(c) && c.length >= 3) {
            var h = function(n){ return ('0' + (Math.max(0, Math.min(255, n|0))).toString(16)).slice(-2); };
            hex = '#' + h(c[0]) + h(c[1]) + h(c[2]);
          }
          if (B.setBadgeColor) B.setBadgeColor(hex);
        } catch(e) {}
        if (typeof cb === 'function') try { cb(); } catch(e) {}
        return Promise.resolve();
      },
      setIcon: function(d, cb){ if (typeof cb === 'function') cb(); return Promise.resolve(); },
      setTitle: function(d, cb){ if (typeof cb === 'function') cb(); return Promise.resolve(); },
      getTitle: function(d, cb){ if (typeof cb === 'function') cb($qName); return Promise.resolve($qName); },
      setPopup: function(d, cb){ if (typeof cb === 'function') cb(); return Promise.resolve(); },
      getPopup: function(d, cb){ if (typeof cb === 'function') cb(''); return Promise.resolve(''); },
      enable: function(id, cb){ if (typeof cb === 'function') cb(); return Promise.resolve(); },
      disable: function(id, cb){ if (typeof cb === 'function') cb(); return Promise.resolve(); },
      onClicked: makeEvent()
    },
    i18n: {
      getMessage: function(name, subs) {
        var v = i18nMap && i18nMap[name];
        if (!v) return String(name || '');
        if (subs != null) {
          var arr = Array.isArray(subs) ? subs : [subs];
          for (var i = 0; i < arr.length; i++) {
            v = v.replace(new RegExp('\\$' + (i + 1), 'g'), String(arr[i]));
          }
        }
        return v;
      },
      getUILanguage: function() { return navigator.language || 'en-US'; },
      getAcceptLanguages: function(cb) { var l = ['en-US', 'en']; if (typeof cb === 'function') try { cb(l); } catch(e) {} return Promise.resolve(l); }
    },
    permissions: {
      contains: function(p, cb) { if (typeof cb === 'function') try { cb(true); } catch(e) {} return Promise.resolve(true); },
      request: function(p, cb) { if (typeof cb === 'function') try { cb(true); } catch(e) {} return Promise.resolve(true); },
      remove: function(p, cb) { if (typeof cb === 'function') try { cb(true); } catch(e) {} return Promise.resolve(true); },
      getAll: function(cb) { var r = { permissions: ['storage', 'tabs', 'activeTab', 'scripting', 'alarms', 'contextMenus', 'fontSettings', 'declarativeNetRequest', 'webNavigation'], origins: ['<all_urls>'] }; if (typeof cb === 'function') try { cb(r); } catch(e) {} return Promise.resolve(r); },
      onAdded: makeEvent(),
      onRemoved: makeEvent()
    },
    contextMenus: {
      create: function(props, cb){
        var id = (props && props.id) ? String(props.id) : ('ctx_' + Date.now() + '_' + Math.floor(Math.random() * 9999));
        var title = (props && props.title) ? String(props.title) : $qName;
        var ctxs = (props && Array.isArray(props.contexts)) ? props.contexts : ['all'];
        try { if (B.ctxMenuCreate) B.ctxMenuCreate(id, title, JSON.stringify(ctxs)); } catch(e) {}
        if (typeof cb === 'function') try { cb(); } catch(e) {}
        return id;
      },
      update: function(id, props, cb){
        if (props && props.title) {
          var ctxs = Array.isArray(props.contexts) ? props.contexts : ['all'];
          try { if (B.ctxMenuCreate) B.ctxMenuCreate(String(id), String(props.title), JSON.stringify(ctxs)); } catch(e) {}
        }
        if (typeof cb === 'function') try { cb(); } catch(e) {}
        return Promise.resolve();
      },
      remove: function(id, cb){
        try { if (B.ctxMenuRemove) B.ctxMenuRemove(String(id)); } catch(e) {}
        if (typeof cb === 'function') try { cb(); } catch(e) {}
        return Promise.resolve();
      },
      removeAll: function(cb){
        try { if (B.ctxMenuRemoveAll) B.ctxMenuRemoveAll(); } catch(e) {}
        if (typeof cb === 'function') try { cb(); } catch(e) {}
        return Promise.resolve();
      },
      onClicked: makeEvent()
    }
  };
  api.browserAction = api.action;
  window.chrome = api;
  window.browser = api;
  window.self = window;
  if (!window.clients) {
    window.clients = {
      matchAll: function() { return Promise.resolve([]); },
      claim: function() { return Promise.resolve(); }
    };
  }
  if (!window.registration) {
    window.registration = { scope: 'https://aurex-ext.local/' + extId + '/' };
  }
})();
"""
        }

        private fun buildHostHtml(): String {
            val isModule = meta.backgroundModule
            val scriptsHtml = meta.backgroundScripts.joinToString("\n") { rel ->
                val typeAttr = if (isModule) " type=\"module\"" else ""
                "<script$typeAttr src=\"https://aurex-ext.local/$extId/$rel\"></script>"
            }
            return "<!doctype html><html><head><meta charset=\"utf-8\"><script>${buildShimJs()}</script></head><body>\n$scriptsHtml\n</body></html>"
        }

        private fun injectShimIntoHtml(html: String): String {
            val tag = "<script>${buildShimJs()}</script>"
            val headIdx = html.indexOf("<head", ignoreCase = true)
            if (headIdx >= 0) {
                val close = html.indexOf('>', headIdx)
                if (close >= 0) {
                    return html.substring(0, close + 1) + tag + html.substring(close + 1)
                }
            }
            return tag + html
        }

        fun dispatchMessage(msgJson: String, senderJson: String, onReply: (String) -> Unit) {
            mainHandler.post {
                wake()
                val reqId = "bg_${seq++}"
                pendingReplies[reqId] = onReply
                val qReq = JSONObject.quote(reqId)
                val qMsg = JSONObject.quote(msgJson)
                val qSender = JSONObject.quote(senderJson)
                webView.evaluateJavascript("window.__axBgDispatch&&window.__axBgDispatch($qReq,$qMsg,$qSender);", null)
                mainHandler.postDelayed({
                    pendingReplies.remove(reqId)?.invoke("null")
                }, 2600L)
            }
        }

        fun notifyStorageChanged(changesJson: String, areaName: String = "local") {
            mainHandler.post {
                wake()
                val q = JSONObject.quote(changesJson)
                val qArea = JSONObject.quote(areaName)
                webView.evaluateJavascript("window.__axBgStorageChanged&&window.__axBgStorageChanged($q,$qArea);", null)
            }
        }

        fun notifyTabUpdated(tabId: Int, url: String, title: String, status: String) {
            mainHandler.post {
                wake()
                val qU = JSONObject.quote(url)
                val qT = JSONObject.quote(title)
                val qS = JSONObject.quote(status)
                webView.evaluateJavascript("window.__axBgTabUpdated&&window.__axBgTabUpdated($tabId,$qU,$qT,$qS);", null)
            }
        }

        fun notifyTabActivated(tabId: Int) {
            mainHandler.post {
                wake()
                webView.evaluateJavascript("window.__axBgTabActivated&&window.__axBgTabActivated($tabId);", null)
            }
        }

        fun notifyTabRemoved(tabId: Int) {
            mainHandler.post {
                wake()
                webView.evaluateJavascript("window.__axBgTabRemoved&&window.__axBgTabRemoved($tabId);", null)
            }
        }

        fun notifyWebNavigation(eventName: String, tabId: Int, url: String) {
            mainHandler.post {
                wake()
                val qEv = JSONObject.quote(eventName)
                val qUrl = JSONObject.quote(url)
                webView.evaluateJavascript("window.__axBgWebNav&&window.__axBgWebNav($qEv,$tabId,$qUrl);", null)
            }
        }

        fun notifyContextMenuClick(infoJson: String, tabJson: String) {
            mainHandler.post {
                wake()
                val qInfo = JSONObject.quote(infoJson)
                val qTab = JSONObject.quote(tabJson)
                webView.evaluateJavascript("window.__axBgCtxMenuClick&&window.__axBgCtxMenuClick($qInfo,$qTab);", null)
            }
        }

        fun notifyPortConnect(portId: String, portName: String, senderJson: String) {
            mainHandler.post {
                wake()
                val qId = JSONObject.quote(portId)
                val qName = JSONObject.quote(portName)
                val qSender = JSONObject.quote(senderJson)
                webView.evaluateJavascript("window.__axBgPortConnect&&window.__axBgPortConnect($qId,$qName,$qSender);", null)
            }
        }

        fun notifyPortMessage(portId: String, msgJson: String) {
            mainHandler.post {
                wake()
                val qId = JSONObject.quote(portId)
                val qMsg = JSONObject.quote(msgJson)
                webView.evaluateJavascript("window.__axBgPortMessage&&window.__axBgPortMessage($qId,$qMsg);", null)
            }
        }

        fun notifyPortDisconnect(portId: String) {
            mainHandler.post {
                wake()
                val qId = JSONObject.quote(portId)
                webView.evaluateJavascript("window.__axBgPortDisconnect&&window.__axBgPortDisconnect($qId);", null)
            }
        }

        fun destroy() {
            mainHandler.removeCallbacks(idleRunnable)
            pendingReplies.clear()
            runCatching {
                webView.stopLoading()
                webView.destroy()
            }
        }

        private fun targetWebViewFor(tabId: Int): WebView? {
            if (tabId > 0) {
                webViewFactory?.platformWebView(tabId)?.getAurexWebView()?.let { return it }
            }
            return webViewFactory?.activeWebView()
        }

        private inner class BgJsBridge {
            @JavascriptInterface
            fun storageGet(keysJson: String?): String =
                AurexExtensionEngine.storageGetJson(context, extId, keysJson)

            @JavascriptInterface
            fun storageSet(itemsJson: String?): Boolean =
                AurexExtensionEngine.storageSetJson(context, extId, itemsJson.orEmpty())

            @JavascriptInterface
            fun storageRemove(keysJson: String?): Boolean =
                AurexExtensionEngine.storageRemoveJson(context, extId, keysJson.orEmpty())

            @JavascriptInterface
            fun storageClear(): Boolean = AurexExtensionEngine.storageClear(context, extId)

            @JavascriptInterface
            fun storageGetArea(area: String?, keysJson: String?): String =
                AurexExtensionEngine.storageGetJson(context, extId, keysJson, area ?: "local")

            @JavascriptInterface
            fun storageSetArea(area: String?, itemsJson: String?): Boolean =
                AurexExtensionEngine.storageSetJson(context, extId, itemsJson.orEmpty(), area ?: "local")

            @JavascriptInterface
            fun storageRemoveArea(area: String?, keysJson: String?): Boolean =
                AurexExtensionEngine.storageRemoveJson(context, extId, keysJson.orEmpty(), area ?: "local")

            @JavascriptInterface
            fun storageClearArea(area: String?): Boolean =
                AurexExtensionEngine.storageClear(context, extId, area ?: "local")

            @JavascriptInterface
            fun setBadgeText(text: String?) {
                lastBadgeText = text.orEmpty().trim()
                onBadgeChanged?.invoke(extId, lastBadgeText, lastBadgeColor)
            }

            @JavascriptInterface
            fun setBadgeColor(color: String?) {
                lastBadgeColor = color.orEmpty().trim()
                onBadgeChanged?.invoke(extId, lastBadgeText, lastBadgeColor)
            }

            @JavascriptInterface
            fun replyMessage(reqId: String?, payload: String?) {
                val cb = pendingReplies.remove(reqId.orEmpty()) ?: return
                cb(payload ?: "null")
            }

            @JavascriptInterface
            fun broadcastMessage(msgJson: String?) {
                AurexExtensionPortHub.broadcastFromBackground(extId, msgJson ?: "null")
            }

            @JavascriptInterface
            fun portPostMessage(portId: String?, msgJson: String?) {
                AurexExtensionPortHub.postFromBackground(extId, portId.orEmpty(), msgJson ?: "null")
            }

            @JavascriptInterface
            fun portDisconnect(portId: String?) {
                AurexExtensionPortHub.disconnectFromBackground(extId, portId.orEmpty())
            }

            @JavascriptInterface
            fun tabsQuery(): String = activeTabSnapshotJson()

            @JavascriptInterface
            fun tabsQueryFiltered(queryJson: String?): String =
                webViewFactory?.allTabsSnapshotJson(queryJson) ?: activeTabSnapshotJson()

            @JavascriptInterface
            fun tabsSendMessage(reqId: String?, msgJson: String?) {
                tabsSendMessageToTab(-1, reqId, msgJson)
            }

            @JavascriptInterface
            fun tabsSendMessageToTab(tabId: Int, reqId: String?, msgJson: String?) {
                val rid = reqId.orEmpty()
                val qId = JSONObject.quote(extId)
                val payload = msgJson ?: "null"
                mainHandler.post {
                    val wv = targetWebViewFor(tabId)
                    if (wv == null) {
                        val qReq = JSONObject.quote(rid)
                        webView.evaluateJavascript("window.__axBgTabReply&&window.__axBgTabReply($qReq,'null');", null)
                        return@post
                    }
                    val js = """
(function(){
 try{
  var list=(window.__axExtMsgListeners&&window.__axExtMsgListeners[$qId])||[];
  var msg=JSON.parse(${JSONObject.quote(payload)});
  var reply=null;
  for(var i=0;i<list.length;i++){
   try{list[i](msg,{id:$qId},function(r){reply=r;});}catch(e){}
  }
  return JSON.stringify(reply);
 }catch(e){return 'null';}
})();
"""
                    wv.evaluateJavascript(js) { raw ->
                        val qReq = JSONObject.quote(rid)
                        val qRaw = JSONObject.quote(raw ?: "null")
                        webView.evaluateJavascript("window.__axBgTabReply&&window.__axBgTabReply($qReq,$qRaw);", null)
                    }
                }
            }

            @JavascriptInterface
            fun tabsConnectToTab(tabId: Int, portId: String?, portName: String?) {
                val pid = portId.orEmpty()
                if (pid.isEmpty()) return
                val pname = portName.orEmpty()
                mainHandler.post {
                    val wv = targetWebViewFor(tabId)
                    if (wv == null) {
                        notifyPortDisconnect(pid)
                        return@post
                    }
                    val endpoint = object : AurexExtensionPortHub.ClientEndpoint {
                        override fun deliverPortMessage(portId: String, msgJson: String) {
                            val qP = JSONObject.quote(portId)
                            val qM = JSONObject.quote(msgJson)
                            wv.evaluateJavascript("window.__axDeliverPortMsg&&window.__axDeliverPortMsg($qP,$qM);", null)
                        }
                        override fun deliverPortDisconnect(portId: String) {
                            val qP = JSONObject.quote(portId)
                            wv.evaluateJavascript("window.__axDeliverPortDisconnect&&window.__axDeliverPortDisconnect($qP);", null)
                        }
                    }
                    AurexExtensionPortHub.registerBgInitiatedPort(extId, pid, pname, endpoint)
                    val qId = JSONObject.quote(extId)
                    val qPid = JSONObject.quote(pid)
                    val qName = JSONObject.quote(pname)
                    wv.evaluateJavascript("window.__axDeliverTabPortConnect&&window.__axDeliverTabPortConnect($qId,$qPid,$qName);", null)
                }
            }

            @JavascriptInterface
            fun scriptingExecuteFiles(filesJson: String?) {
                scriptingExecuteWorldAsync("", -1, filesJson, "", "[]", "ISOLATED")
            }

            @JavascriptInterface
            fun scriptingExecuteAsync(
                reqId: String?,
                tabId: Int,
                filesJson: String?,
                funcSrc: String?,
                argsJson: String?
            ) {
                scriptingExecuteWorldAsync(reqId, tabId, filesJson, funcSrc, argsJson, "ISOLATED")
            }

            @JavascriptInterface
            fun scriptingExecuteWorldAsync(
                reqId: String?,
                tabId: Int,
                filesJson: String?,
                funcSrc: String?,
                argsJson: String?,
                world: String?
            ) {
                val rid = reqId.orEmpty()
                val isMain = world.equals("MAIN", ignoreCase = true)
                val fileCode = StringBuilder()
                val arr = runCatching { JSONArray(filesJson ?: "[]") }.getOrNull()
                if (arr != null) {
                    for (i in 0 until arr.length()) {
                        val rel = arr.optString(i).removePrefix("/")
                        if (rel.isEmpty()) continue
                        val f = File(extDir, rel)
                        if (f.exists() && f.isFile && f.length() < 4 * 1024 * 1024) {
                            runCatching { fileCode.append(f.readText(Charsets.UTF_8)).append("\n;\n") }
                        }
                    }
                }
                val sb = StringBuilder()
                val hasFunc = !funcSrc.isNullOrBlank()
                if (fileCode.isNotEmpty()) {
                    if (isMain) {
                        sb.append("(function(){try{\n").append(fileCode).append("\n}catch(__e){}})();\n")
                    } else {
                        val shim = AurexExtensionEngine.buildContentShimForExt(extId)
                        sb.append("(function(){try{\n").append(shim).append("\n").append(fileCode).append("\n}catch(__e){console.warn('[AurexExt:").append(extId).append("]',__e);}})();\n")
                    }
                }
                if (hasFunc) {
                    val safeArgs = if (argsJson.isNullOrBlank()) "[]" else argsJson
                    if (isMain) {
                        sb.append("(function(){try{var __r=(${funcSrc}).apply(null,$safeArgs);return __r===undefined?null:__r;}catch(__e){return null;}})();")
                    } else {
                        val shim = AurexExtensionEngine.buildContentShimForExt(extId)
                        sb.append("(function(){try{\n").append(shim).append("\nvar __r=(${funcSrc}).apply(null,$safeArgs);return __r===undefined?null:__r;}catch(__e){return null;}})();")
                    }
                }
                if (sb.isEmpty()) {
                    if (rid.isNotEmpty()) {
                        mainHandler.post {
                            val qReq = JSONObject.quote(rid)
                            webView.evaluateJavascript("window.__axBgScriptReply&&window.__axBgScriptReply($qReq,'null');", null)
                        }
                    }
                    return
                }
                mainHandler.post {
                    val wv = targetWebViewFor(tabId)
                    if (wv == null) {
                        if (rid.isNotEmpty()) {
                            val qReq = JSONObject.quote(rid)
                            webView.evaluateJavascript("window.__axBgScriptReply&&window.__axBgScriptReply($qReq,'null');", null)
                        }
                        return@post
                    }
                    wv.evaluateJavascript(sb.toString()) { raw ->
                        if (rid.isNotEmpty()) {
                            val qReq = JSONObject.quote(rid)
                            val qRaw = JSONObject.quote(raw ?: "null")
                            webView.evaluateJavascript("window.__axBgScriptReply&&window.__axBgScriptReply($qReq,$qRaw);", null)
                        }
                    }
                }
            }

            @JavascriptInterface
            fun scriptingInsertCss(css: String?, filesJson: String?) {
                scriptingInsertCssTab(-1, css, filesJson)
            }

            @JavascriptInterface
            fun scriptingInsertCssTab(tabId: Int, css: String?, filesJson: String?) {
                val sb = StringBuilder()
                if (!css.isNullOrBlank()) sb.append(css).append("\n")
                val arr = runCatching { JSONArray(filesJson ?: "[]") }.getOrNull()
                if (arr != null) {
                    for (i in 0 until arr.length()) {
                        val rel = arr.optString(i).removePrefix("/")
                        if (rel.isEmpty()) continue
                        val f = File(extDir, rel)
                        if (f.exists() && f.isFile && f.length() < 2 * 1024 * 1024) {
                            runCatching { sb.append(f.readText(Charsets.UTF_8)).append("\n") }
                        }
                    }
                }
                val combined = sb.toString()
                if (combined.isBlank()) return
                val qCss = JSONObject.quote(combined)
                val qId = JSONObject.quote("__ax_inj_css_$extId")
                mainHandler.post {
                    targetWebViewFor(tabId)?.evaluateJavascript(
                        "(function(){try{var s=document.createElement('style');s.setAttribute('data-ax-ext',$qId);s.textContent=$qCss;(document.head||document.documentElement).appendChild(s);}catch(e){}})();",
                        null
                    )
                }
            }

            @JavascriptInterface
            fun scriptingRemoveCssTab(tabId: Int, css: String?, filesJson: String?) {
                val qId = JSONObject.quote("__ax_inj_css_$extId")
                mainHandler.post {
                    targetWebViewFor(tabId)?.evaluateJavascript(
                        "(function(){try{var els=document.querySelectorAll('style[data-ax-ext='+$qId+']');for(var i=0;i<els.length;i++)els[i].remove();}catch(e){}})();",
                        null
                    )
                }
            }

            @JavascriptInterface
            fun registerDynScripts(scriptsJson: String?) {
                AurexExtensionEngine.registerDynamicContentScripts(context, extId, scriptsJson ?: "[]")
            }

            @JavascriptInterface
            fun unregisterDynScripts(idsJson: String?) {
                AurexExtensionEngine.unregisterDynamicContentScripts(context, extId, idsJson)
            }

            @JavascriptInterface
            fun getDynScripts(): String = AurexExtensionEngine.getDynamicContentScriptsJson(extId)

            @JavascriptInterface
            fun dnrUpdateDynamicRules(removeIdsJson: String?, addRulesJson: String?) {
                AurexExtensionEngine.updateDynamicDnrRules(context, extId, removeIdsJson, addRulesJson)
            }

            @JavascriptInterface
            fun dnrGetDynamicRules(): String = AurexExtensionEngine.getDynamicDnrRulesJson(extId)

            @JavascriptInterface
            fun dnrUpdateEnabledRulesets(enableIdsJson: String?, disableIdsJson: String?) {
                AurexExtensionEngine.updateEnabledDnrRulesets(context, extId, enableIdsJson, disableIdsJson)
            }

            @JavascriptInterface
            fun dnrGetEnabledRulesets(): String = AurexExtensionEngine.getEnabledDnrRulesetsJson(extId)

            @JavascriptInterface
            fun ctxMenuCreate(id: String?, title: String?, contextsJson: String?) {
                val mid = id.orEmpty().trim()
                if (mid.isEmpty()) return
                val t = title.orEmpty().trim().ifEmpty { meta.name }
                val ctxs = ArrayList<String>()
                val arr = runCatching { JSONArray(contextsJson ?: "[\"all\"]") }.getOrNull()
                if (arr != null) {
                    for (i in 0 until arr.length()) {
                        val c = arr.optString(i).trim().lowercase(Locale.US)
                        if (c.isNotEmpty()) ctxs.add(c)
                    }
                }
                val list = contextMenus.getOrPut(extId) { mutableListOf() }
                synchronized(list) {
                    list.removeAll { it.id == mid }
                    list.add(ContextMenuItem(extId, mid, t, ctxs.ifEmpty { listOf("all") }))
                }
            }

            @JavascriptInterface
            fun ctxMenuRemove(id: String?) {
                val mid = id.orEmpty().trim()
                val list = contextMenus[extId] ?: return
                synchronized(list) { list.removeAll { it.id == mid } }
            }

            @JavascriptInterface
            fun ctxMenuRemoveAll() {
                contextMenus[extId]?.let { list -> synchronized(list) { list.clear() } }
            }

            @JavascriptInterface
            fun captureVisibleTabAsync(reqId: String?) {
                val rid = reqId.orEmpty()
                mainHandler.post {
                    val wv = webViewFactory?.activeWebView()
                    var dataUrl = ""
                    if (wv != null && wv.width > 0 && wv.height > 0) {
                        runCatching {
                            val scale = minOf(1f, 720f / maxOf(wv.width, wv.height).toFloat())
                            val w = maxOf(1, (wv.width * scale).toInt())
                            val h = maxOf(1, (wv.height * scale).toInt())
                            val bmp = Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888)
                            val c = Canvas(bmp)
                            c.scale(scale, scale)
                            wv.draw(c)
                            val out = ByteArrayOutputStream()
                            bmp.compress(Bitmap.CompressFormat.JPEG, 75, out)
                            bmp.recycle()
                            dataUrl = "data:image/jpeg;base64," + Base64.encodeToString(out.toByteArray(), Base64.NO_WRAP)
                        }
                    }
                    val qReq = JSONObject.quote(rid)
                    val qData = JSONObject.quote(dataUrl)
                    webView.evaluateJavascript("window.__axBgCaptureReply&&window.__axBgCaptureReply($qReq,$qData);", null)
                }
            }

            @JavascriptInterface
            fun nativeFetchAsync(
                reqId: String?,
                urlStr: String?,
                method: String?,
                headersJson: String?,
                body: String?
            ) {
                val rid = reqId.orEmpty()
                val u = urlStr.orEmpty().trim()
                fetchExec.execute {
                    try {
                        val conn = (URL(u).openConnection() as HttpURLConnection).apply {
                            requestMethod = (method ?: "GET").uppercase(Locale.US)
                            connectTimeout = 12_000
                            readTimeout = 20_000
                            instanceFollowRedirects = true
                            setRequestProperty("User-Agent", "Mozilla/5.0 (Linux; Android 15) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/136.0.0.0 Mobile Safari/537.36")
                        }
                        val hdrObj = runCatching { JSONObject(headersJson ?: "{}") }.getOrNull()
                        if (hdrObj != null) {
                            val keys = hdrObj.keys()
                            while (keys.hasNext()) {
                                val k = keys.next()
                                val v = hdrObj.optString(k, "")
                                if (k.isNotBlank() && v.isNotBlank()) conn.setRequestProperty(k, v)
                            }
                        }
                        if (!body.isNullOrEmpty() && (conn.requestMethod == "POST" || conn.requestMethod == "PUT" || conn.requestMethod == "PATCH")) {
                            conn.doOutput = true
                            conn.outputStream.use { it.write(body.toByteArray(Charsets.UTF_8)) }
                        }
                        val status = conn.responseCode
                        val statusText = conn.responseMessage ?: "OK"
                        val respHeaders = JSONObject()
                        conn.headerFields?.forEach { (k, v) ->
                            if (k != null && !v.isNullOrEmpty()) respHeaders.put(k, v.joinToString(", "))
                        }
                        val stream = if (status in 200..399) conn.inputStream else (conn.errorStream ?: ByteArrayInputStream(ByteArray(0)))
                        val out = ByteArrayOutputStream()
                        val buf = ByteArray(8192)
                        var total = 0
                        stream.use { ins ->
                            while (true) {
                                val r = ins.read(buf)
                                if (r <= 0) break
                                total += r
                                if (total > 8 * 1024 * 1024) break
                                out.write(buf, 0, r)
                            }
                        }
                        conn.disconnect()
                        val b64 = Base64.encodeToString(out.toByteArray(), Base64.NO_WRAP)
                        mainHandler.post {
                            val qReq = JSONObject.quote(rid)
                            val qSt = JSONObject.quote(statusText)
                            val qHdr = JSONObject.quote(respHeaders.toString())
                            val qBody = JSONObject.quote(b64)
                            webView.evaluateJavascript("window.__axBgFetchReply&&window.__axBgFetchReply($qReq,$status,$qSt,$qHdr,$qBody,'');", null)
                        }
                    } catch (e: Exception) {
                        val err = e.message ?: "Network error"
                        mainHandler.post {
                            val qReq = JSONObject.quote(rid)
                            val qErr = JSONObject.quote(err)
                            webView.evaluateJavascript("window.__axBgFetchReply&&window.__axBgFetchReply($qReq,0,'','{}','',$qErr);", null)
                        }
                    }
                }
            }

            @JavascriptInterface
            fun openTab(url: String?) {
                val u = url.orEmpty().trim()
                if (u.startsWith("http://") || u.startsWith("https://")) {
                    mainHandler.post {
                        webViewFactory?.activePlatformWebView()?.requestOpenNewTab(u)
                    }
                }
            }

            @JavascriptInterface
            fun updateTabUrl(tabId: Int, url: String?) {
                val u = url.orEmpty().trim()
                if (u.startsWith("http://") || u.startsWith("https://")) {
                    mainHandler.post {
                        targetWebViewFor(tabId)?.loadUrl(u)
                    }
                }
            }

            @JavascriptInterface
            fun reloadActiveTab() {
                reloadTabById(-1)
            }

            @JavascriptInterface
            fun reloadTabById(tabId: Int) {
                mainHandler.post {
                    targetWebViewFor(tabId)?.reload()
                }
            }
        }
    }
}
