package com.aurex.browser

import android.net.Uri
import java.util.Locale

/**
 * Chrome Web Store Direct-Install & Mobile-Friendly Layout Bridge.
 *
 * When a user visits `chromewebstore.google.com` or `chrome.google.com/webstore`:
 * 1. AurexWebViewFactory automatically serves Desktop Chrome UA + Client Hints so
 *    the Store renders real "Add to Chrome" controls instead of "Available on Desktop".
 * 2. This bridge injects responsive mobile-width CSS (inspired by Bare Browser) and
 *    intercepts the Store's primary CTA button ("Add to Chrome" / "Switch to Chrome")
 *    so 1 tap triggers Aurex's native Laptop-style Install Confirmation & CRX3 installer.
 */
object AurexWebStoreBridge {

    private val DETAIL_ID_REGEX = Regex("/detail/(?:[^/]+/)?([a-p]{32})(?:[/?#]|$)", RegexOption.IGNORE_CASE)

    fun isChromeWebStoreUrl(url: String?): Boolean {
        if (url.isNullOrBlank()) return false
        val host = runCatching { Uri.parse(url).host?.lowercase(Locale.US) }.getOrNull() ?: return false
        if (host == "chromewebstore.google.com") return true
        if (host == "chrome.google.com") {
            val path = runCatching { Uri.parse(url).path?.lowercase(Locale.US) }.getOrNull().orEmpty()
            return path.startsWith("/webstore")
        }
        return false
    }

    fun extractStoreDetailId(url: String?): String? {
        if (!isChromeWebStoreUrl(url)) return null
        val m = DETAIL_ID_REGEX.find(url.orEmpty()) ?: return null
        return m.groupValues[1].lowercase(Locale.US)
    }

    val WEBSTORE_BRIDGE_JS: String = """
(function(){
  if (window !== window.top) return;
  if (window.__axWebStoreInstalled) {
    try { window.__axWebStoreScan && window.__axWebStoreScan(); } catch(e) {}
    return;
  }
  window.__axWebStoreInstalled = true;

  var B = window.AurexWebStore;
  if (!B) return;

  // 1. Mobile-friendly responsive polish for Desktop Chrome Web Store on phone screens
  (function injectResponsiveCss() {
    if (document.getElementById('__ax_cws_css')) return;
    var st = document.createElement('style');
    st.id = '__ax_cws_css';
    st.textContent = [
      'html, body { max-width: 100vw !important; overflow-x: hidden !important; }',
      'header, main, section, [role="main"] { max-width: 100vw !important; box-sizing: border-box !important; }',
      '[data-ax-cws-btn="add"] {',
      '  background: linear-gradient(135deg, #0A84FF, #0066DD) !important;',
      '  color: #FFFFFF !important;',
      '  border: none !important;',
      '  border-radius: 999px !important;',
      '  box-shadow: 0 4px 14px rgba(10,132,255,0.38) !important;',
      '  cursor: pointer !important;',
      '  pointer-events: auto !important;',
      '  opacity: 1 !important;',
      '}',
      '[data-ax-cws-btn="installing"] {',
      '  background: linear-gradient(135deg, #3A3A3C, #2C2C2E) !important;',
      '  color: #FFFFFF !important;',
      '  border-radius: 999px !important;',
      '  pointer-events: none !important;',
      '  opacity: 0.9 !important;',
      '}',
      '[data-ax-cws-btn="installed"] {',
      '  background: rgba(255, 69, 58, 0.16) !important;',
      '  color: #FF453A !important;',
      '  border: 1px solid rgba(255, 69, 58, 0.45) !important;',
      '  border-radius: 999px !important;',
      '  cursor: pointer !important;',
      '  pointer-events: auto !important;',
      '  opacity: 1 !important;',
      '}',
      '.__ax-cws-badge {',
      '  display: inline-flex !important;',
      '  align-items: center !important;',
      '  padding: 2px 8px !important;',
      '  margin-left: 6px !important;',
      '  border-radius: 999px !important;',
      '  background: rgba(48, 209, 88, 0.18) !important;',
      '  color: #30D158 !important;',
      '  border: 1px solid rgba(48, 209, 88, 0.45) !important;',
      '  font: 700 11px/1.3 -apple-system, BlinkMacSystemFont, sans-serif !important;',
      '  vertical-align: middle !important;',
      '}'
    ].join('\n');
    (document.head || document.documentElement).appendChild(st);
  })();

  var extStates = {};
  var seenOgByUrl = {};

  function getDetailId() {
    var m = location.pathname.match(/\/detail\/(?:[^\/]+\/)?([a-p]{32})(?:[\/?#]|$)/i);
    return m ? m[1].toLowerCase() : '';
  }

  function isValidIconImg(img) {
    if (!img || img.offsetParent === null) return false;
    var src = img.currentSrc || img.src || '';
    if (!src || src.indexOf('chrome_web_store') !== -1 || src.indexOf('data:image/svg') === 0) return false;
    if (src.indexOf('googleusercontent.com') === -1 && src.indexOf('gstatic.com') === -1) return false;
    var r = img.getBoundingClientRect ? img.getBoundingClientRect() : null;
    if (!r || r.width < 32 || r.height < 32 || r.width > 192 || r.height > 192) return false;
    if (Math.abs(r.width - r.height) > 14) return false;
    return true;
  }

  function scrapeMeta(curExtId) {
    var title = '';
    var activeH1 = null;
    var h1s = document.querySelectorAll('h1');
    for (var j = h1s.length - 1; j >= 0; j--) {
      var h = h1s[j];
      if (!h || h.offsetParent === null) continue;
      var hr = h.getBoundingClientRect ? h.getBoundingClientRect() : null;
      if (!hr || hr.width < 10 || hr.height < 10) continue;
      var t = (h.textContent || '').trim();
      if (t && t.toLowerCase() !== 'search results' && t.toLowerCase() !== 'chrome web store') {
        title = t;
        activeH1 = h;
        break;
      }
    }
    if (!title) {
      title = (document.title || '').replace(/\s*[-–|]\s*Chrome Web Store.*$/i, '').trim();
    }

    var iconUrl = '';
    // 1. Prefer the live visible square icon directly beside the active detail page <h1>
    // (Chrome Web Store is an SPA and keeps stale <meta property="og:image"> from previous extensions!)
    if (activeH1) {
      var h1Rect = activeH1.getBoundingClientRect();
      var ancestor = activeH1.parentElement;
      var bestDist = 1e9;
      for (var depth = 0; depth < 5 && ancestor && ancestor !== document.body; depth++) {
        var candImgs = ancestor.querySelectorAll('img');
        for (var k = 0; k < candImgs.length; k++) {
          var ci = candImgs[k];
          if (!isValidIconImg(ci)) continue;
          var ir = ci.getBoundingClientRect();
          if (Math.abs(ir.top - h1Rect.top) > 180) continue;
          var dist = Math.hypot((ir.left + ir.width * 0.5) - h1Rect.left, (ir.top + ir.height * 0.5) - (h1Rect.top + h1Rect.height * 0.5));
          if (dist < bestDist) {
            bestDist = dist;
            iconUrl = ci.currentSrc || ci.src || '';
          }
        }
        if (iconUrl) break;
        ancestor = ancestor.parentElement;
      }
    }

    // 2. Fallback: visible square hero icon near top of viewport
    if (!iconUrl) {
      var imgs = document.querySelectorAll('img');
      var bestTop = 1e9;
      for (var i = 0; i < imgs.length; i++) {
        var img = imgs[i];
        if (!isValidIconImg(img)) continue;
        var r = img.getBoundingClientRect();
        if (r.top >= 36 && r.top <= 420 && r.top < bestTop) {
          bestTop = r.top;
          iconUrl = img.currentSrc || img.src || '';
        }
      }
    }

    // 3. Last resort only: og:image, ONLY if not already seen on a different SPA extension ID
    if (!iconUrl) {
      var ogImg = document.querySelector('meta[property="og:image"]');
      var ogVal = (ogImg && ogImg.content) ? ogImg.content : '';
      if (ogVal && ogVal.indexOf('chrome_web_store') === -1) {
        var prevId = seenOgByUrl[ogVal];
        if (!prevId || prevId === curExtId) {
          iconUrl = ogVal;
        }
      }
    }
    if (curExtId) {
      var curOg = document.querySelector('meta[property="og:image"]');
      if (curOg && curOg.content && !seenOgByUrl[curOg.content]) {
        seenOgByUrl[curOg.content] = curExtId;
      }
    }
    return { title: title || 'Chrome Extension', iconUrl: iconUrl };
  }

  function hideUnsupportedBanners() {
    var els = document.querySelectorAll('section, div[role="alert"], div[role="status"], aside, div');
    for (var i = 0; i < els.length; i++) {
      var el = els[i];
      if (!el || el.children.length > 5) continue;
      var txt = (el.textContent || '').trim();
      if (txt.length > 20 && txt.length < 180 &&
          (txt.indexOf('Item currently unavailable') !== -1 ||
           txt.indexOf('Switch to Chrome to install') !== -1)) {
        el.style.display = 'none';
      }
    }
  }

  function isTargetCta(el) {
    if (!el || el.nodeType !== 1) return false;
    var tag = el.tagName;
    if (tag !== 'BUTTON' && tag !== 'A' && el.getAttribute('role') !== 'button') return false;
    if (el.getAttribute('data-ax-cws-hooked') === '1') return true;
    var txt = (el.textContent || '').replace(/\s+/g, ' ').trim().toLowerCase();
    var aria = (el.getAttribute('aria-label') || '').replace(/\s+/g, ' ').trim().toLowerCase();
    if ((!txt && !aria) || txt.length > 64) return false;
    if (
      txt === 'add to chrome' ||
      txt === 'add to desktop' ||
      txt === 'switch to chrome' ||
      txt === 'available on chrome' ||
      txt === 'remove from chrome' ||
      txt === 'added to chrome' ||
      txt === 'get chrome' ||
      txt.indexOf('add to chrome') === 0 ||
      txt.indexOf('switch to chrome') === 0 ||
      aria.indexOf('add to chrome') >= 0 ||
      aria.indexOf('remove from chrome') >= 0
    ) return true;
    // Localized non-English Chrome Web Store primary CTA fallback inside detail header
    var hasChromeWord = txt.indexOf('chrome') >= 0 || aria.indexOf('chrome') >= 0;
    if (hasChromeWord && tag === 'BUTTON' && txt.length >= 6 && txt.length <= 42) {
      var rect = el.getBoundingClientRect ? el.getBoundingClientRect() : null;
      if (rect && rect.top >= 40 && rect.top <= 680 && rect.width >= 96 && rect.height >= 30) {
        return true;
      }
    }
    return false;
  }

  function applyBtnVisual(btn, extId) {
    var state = extStates[extId];
    if (!state) {
      var installed = false;
      try { installed = !!B.isInstalled(extId); } catch(e) {}
      state = installed ? 'installed' : 'idle';
    }
    btn.disabled = false;
    btn.removeAttribute('disabled');
    btn.removeAttribute('aria-disabled');

    var label = state === 'installing'
      ? 'Installing...'
      : (state === 'installed' ? 'Remove from Aurex' : 'Add to Aurex');
    var mode = state === 'installing' ? 'installing' : (state === 'installed' ? 'installed' : 'add');
    btn.setAttribute('data-ax-cws-btn', mode);
    btn.setAttribute('data-ax-cws-ext', extId);

    // Replace text node cleanly without destroying button layout wrappers
    var spans = btn.querySelectorAll('span');
    var updated = false;
    for (var i = spans.length - 1; i >= 0; i--) {
      if (spans[i].children.length === 0 && (spans[i].textContent || '').trim().length > 0) {
        if (spans[i].textContent !== label) spans[i].textContent = label;
        updated = true;
        break;
      }
    }
    if (!updated && btn.textContent !== label) {
      btn.textContent = label;
    }
  }

  function hookButton(btn, extId) {
    applyBtnVisual(btn, extId);
    if (btn.getAttribute('data-ax-cws-hooked') === '1') return;
    btn.setAttribute('data-ax-cws-hooked', '1');
    btn.addEventListener('click', function(ev) {
      ev.preventDefault();
      ev.stopImmediatePropagation();
      ev.stopPropagation();
      var curId = btn.getAttribute('data-ax-cws-ext') || getDetailId();
      if (!curId) return;
      var curState = btn.getAttribute('data-ax-cws-btn');
      if (curState === 'installing') return;
      var meta = scrapeMeta(curId);
      if (curState === 'installed') {
        try { B.requestRemove(curId, meta.title); } catch(e) {}
      } else {
        try { B.requestInstall(curId, meta.title, meta.iconUrl); } catch(e) {}
      }
    }, true);
  }

  function markInstalledCards() {
    try {
      var links = document.querySelectorAll('a[href*="/detail/"]');
      for (var i = 0; i < links.length && i < 80; i++) {
        var a = links[i];
        if (a.getAttribute('data-ax-card-chk') === '1') continue;
        var href = a.getAttribute('href') || '';
        var m = href.match(/\/detail\/(?:[^\/]+\/)?([a-p]{32})(?:[\/?#]|$)/i);
        if (!m) continue;
        a.setAttribute('data-ax-card-chk', '1');
        var cid = m[1].toLowerCase();
        var isInst = false;
        try { isInst = !!B.isInstalled(cid); } catch(e) {}
        if (isInst && !a.querySelector('.__ax-cws-badge')) {
          var badge = document.createElement('span');
          badge.className = '__ax-cws-badge';
          badge.textContent = 'Installed';
          var titleNode = a.querySelector('h2, h3, [role="heading"]') || a;
          titleNode.appendChild(badge);
        }
      }
    } catch(e) {}
  }

  function scan() {
    markInstalledCards();
    var extId = getDetailId();
    if (!extId) return;
    hideUnsupportedBanners();
    var candidates = document.querySelectorAll('button, a[role="button"], div[role="button"], [data-ax-cws-hooked="1"]');
    for (var i = 0; i < candidates.length; i++) {
      var el = candidates[i];
      if (isTargetCta(el)) {
        hookButton(el, extId);
      }
    }
  }

  window.__axWebStoreSetState = function(extId, state) {
    if (!extId) return;
    extStates[String(extId).toLowerCase()] = String(state || 'idle');
    scan();
  };

  window.__axWebStoreScan = scan;

  var timer = null;
  function scheduleScan() {
    if (timer) return;
    timer = setTimeout(function() {
      timer = null;
      scan();
    }, 120);
  }

  try {
    var mo = new MutationObserver(scheduleScan);
    mo.observe(document.documentElement || document.body, { childList: true, subtree: true });
  } catch(e) {}

  ['pushState', 'replaceState'].forEach(function(fn) {
    try {
      var orig = history[fn];
      history[fn] = function() {
        var r = orig.apply(this, arguments);
        scheduleScan();
        return r;
      };
    } catch(e) {}
  });
  window.addEventListener('popstate', scheduleScan);

  scan();
  setTimeout(scan, 450);
  setTimeout(scan, 1200);
})();
""".trimIndent()
}
