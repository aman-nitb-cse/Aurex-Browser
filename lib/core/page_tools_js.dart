import 'dart:convert';

/// Cross-platform DOM JavaScript engines (works identically on Android, macOS, Windows, and WebKitGTK):
/// - Find-in-Page TreeWalker Highlighter (amber matches + glowing blue active match + smooth scroll)
/// - Smart Reader Mode Article Extractor (Readability heuristic -> structured blocks)
/// - Per-Tab Audio Muter (with MutationObserver for dynamically created players)
/// - Per-Tab Smooth Page Zoom (50% - 200%)
class PageToolsJs {
  static String findInPage(String query) {
    final safeQ = jsonEncode(query);
    return '''
(function() {
  var q = ($safeQ || '').trim();
  if (!window.__axFind) {
    window.__axFind = { marks: [], index: -1, clear: null, scrollActive: null };
  }
  function clearMarks() {
    var existing = document.querySelectorAll('mark.aurex-find-mark');
    for (var i = 0; i < existing.length; i++) {
      var m = existing[i];
      var parent = m.parentNode;
      if (parent) {
        parent.replaceChild(document.createTextNode(m.textContent || ''), m);
        parent.normalize();
      }
    }
    window.__axFind.marks = [];
    window.__axFind.index = -1;
  }
  function paintActive() {
    var list = window.__axFind.marks;
    var idx = window.__axFind.index;
    for (var i = 0; i < list.length; i++) {
      if (i === idx) {
        list[i].style.backgroundColor = '#0A84FF';
        list[i].style.color = '#FFFFFF';
        list[i].style.boxShadow = '0 0 0 2px rgba(10,132,255,0.45)';
      } else {
        list[i].style.backgroundColor = '#FFB340';
        list[i].style.color = '#11141C';
        list[i].style.boxShadow = 'none';
      }
    }
    if (idx >= 0 && idx < list.length) {
      try {
        list[idx].scrollIntoView({ behavior: 'smooth', block: 'center', inline: 'nearest' });
      } catch (_) {}
    }
  }
  window.__axFind.clear = clearMarks;
  window.__axFind.scrollActive = paintActive;

  clearMarks();
  if (!q || q.length < 1) return JSON.stringify({ current: 0, total: 0 });

  var lowerQ = q.toLowerCase();
  var skipTags = { SCRIPT: 1, STYLE: 1, NOSCRIPT: 1, TEXTAREA: 1, INPUT: 1, SELECT: 1, CODE: 0 };
  var walker = document.createTreeWalker(document.body || document.documentElement, NodeFilter.SHOW_TEXT, null);
  var nodes = [];
  var n;
  while ((n = walker.nextNode())) {
    var p = n.parentElement;
    if (!p || skipTags[p.tagName] === 1 || p.classList.contains('aurex-find-mark')) continue;
    var txt = n.nodeValue || '';
    if (txt.toLowerCase().indexOf(lowerQ) !== -1) nodes.push(n);
    if (nodes.length >= 400) break;
  }

  var marks = [];
  for (var ni = 0; ni < nodes.length; ni++) {
    var node = nodes[ni];
    var text = node.nodeValue || '';
    var lower = text.toLowerCase();
    var pos = 0;
    var idx = lower.indexOf(lowerQ, pos);
    if (idx === -1) continue;
    var frag = document.createDocumentFragment();
    while (idx !== -1 && marks.length < 600) {
      if (idx > pos) frag.appendChild(document.createTextNode(text.slice(pos, idx)));
      var mark = document.createElement('mark');
      mark.className = 'aurex-find-mark';
      mark.style.cssText = 'background:#FFB340;color:#11141C;border-radius:3px;padding:0 1px;';
      mark.textContent = text.slice(idx, idx + q.length);
      frag.appendChild(mark);
      marks.push(mark);
      pos = idx + q.length;
      idx = lower.indexOf(lowerQ, pos);
    }
    if (pos < text.length) frag.appendChild(document.createTextNode(text.slice(pos)));
    if (node.parentNode) node.parentNode.replaceChild(frag, node);
  }

  window.__axFind.marks = marks;
  window.__axFind.index = marks.length > 0 ? 0 : -1;
  paintActive();
  return JSON.stringify({ current: marks.length > 0 ? 1 : 0, total: marks.length });
})();
''';
  }

  static String stepFind(int delta) => '''
(function() {
  var st = window.__axFind;
  if (!st || !st.marks || st.marks.length === 0) return JSON.stringify({ current: 0, total: 0 });
  var len = st.marks.length;
  st.index = ((st.index + ($delta)) % len + len) % len;
  if (st.scrollActive) st.scrollActive();
  return JSON.stringify({ current: st.index + 1, total: len });
})();
''';

  static const String clearFindJs = '''
(function() {
  if (window.__axFind && window.__axFind.clear) window.__axFind.clear();
})();
''';

  /// Smart Readability-style DOM Extractor for Distraction-Free Reader Mode.
  static const String extractReaderArticleJs = r'''
(function() {
  try {
    var title = '';
    var h1 = document.querySelector('article h1, main h1, h1');
    if (h1 && h1.innerText && h1.innerText.trim().length > 3) {
      title = h1.innerText.trim();
    } else {
      title = (document.title || location.hostname || 'Article').trim();
    }

    var bylineEl = document.querySelector('[rel="author"], .author, .byline, meta[name="author"]');
    var byline = '';
    if (bylineEl) {
      byline = (bylineEl.getAttribute && bylineEl.getAttribute('content')) || bylineEl.innerText || '';
      byline = byline.trim().slice(0, 80);
    }

    // Score candidate containers to find main article body
    var root = document.querySelector('article') || document.querySelector('main') || document.querySelector('[role="main"]');
    if (!root || (root.innerText || '').trim().length < 240) {
      var best = document.body;
      var bestScore = 0;
      var cands = document.querySelectorAll('article, main, section, div');
      for (var i = 0; i < cands.length && i < 250; i++) {
        var el = cands[i];
        var cls = ((el.className || '') + ' ' + (el.id || '')).toLowerCase();
        if (/nav|header|footer|sidebar|menu|comment|cookie|modal|popup|banner|ad-/.test(cls)) continue;
        var ps = el.querySelectorAll('p');
        if (ps.length < 2) continue;
        var textLen = 0;
        for (var j = 0; j < ps.length; j++) textLen += (ps[j].innerText || '').trim().length;
        if (textLen > bestScore) {
          bestScore = textLen;
          best = el;
        }
      }
      root = best || document.body;
    }

    var blocks = [];
    var seen = Object.create(null);
    var totalWords = 0;
    var nodes = root.querySelectorAll('h1, h2, h3, p, blockquote, pre, li');
    for (var k = 0; k < nodes.length && blocks.length < 260; k++) {
      var nd = nodes[k];
      if (nd.closest && nd.closest('nav, header, footer, aside, .sidebar, .comments, .related, script, style')) continue;
      var tag = nd.tagName.toLowerCase();
      var txt = (nd.innerText || '').replace(/\s+/g, ' ').trim();
      if (!txt || txt.length < 12) continue;
      if (tag === 'h1' && txt === title) continue;
      if (seen[txt]) continue;
      seen[txt] = true;

      var kind = 'p';
      if (tag === 'h1' || tag === 'h2' || tag === 'h3') kind = 'h2';
      else if (tag === 'blockquote') kind = 'quote';
      else if (tag === 'pre') kind = 'code';
      else if (tag === 'li') kind = 'li';

      totalWords += txt.split(/\s+/).length;
      blocks.push({ type: kind, text: txt });
    }

    if (blocks.length === 0) {
      var fallbackText = (document.body && document.body.innerText || '').trim();
      var parts = fallbackText.split(/\n{2,}/);
      for (var fi = 0; fi < parts.length && blocks.length < 80; fi++) {
        var chunk = parts[fi].replace(/\s+/g, ' ').trim();
        if (chunk.length >= 25) {
          totalWords += chunk.split(/\s+/).length;
          blocks.push({ type: 'p', text: chunk });
        }
      }
    }

    var readMins = Math.max(1, Math.round(totalWords / 210));
    return JSON.stringify({
      title: title,
      byline: byline,
      siteName: location.hostname.replace(/^www\./, ''),
      url: location.href,
      readMinutes: readMins,
      wordCount: totalWords,
      blocks: blocks
    });
  } catch (e) {
    return JSON.stringify({ title: document.title || 'Article', siteName: location.hostname, url: location.href, readMinutes: 1, wordCount: 0, blocks: [] });
  }
})();
''';

  static String setAudioMutedJs(bool muted) => '''
(function() {
  window.__axMuted = ${muted ? 'true' : 'false'};
  function applyMute() {
    document.querySelectorAll('video, audio').forEach(function(el) {
      el.muted = window.__axMuted;
    });
  }
  applyMute();
  if (!window.__axMuteObserver && window.MutationObserver && document.body) {
    window.__axMuteObserver = new MutationObserver(function() {
      if (window.__axMuted) applyMute();
    });
    window.__axMuteObserver.observe(document.body, { childList: true, subtree: true });
  }
})();
''';

  static String setPageZoomJs(int percent) {
    final p = percent.clamp(50, 200);
    return '''
(function() {
  document.documentElement.style.zoom = '$p%';
})();
''';
  }

  /// Hands-free smooth 60/120 FPS Auto-Scroll Teleprompter (0=off, 1=slow, 2=medium, 3=fast).
  static String setAutoScrollJs(int speed) {
    final pxPerSec = speed == 1 ? 38 : (speed == 2 ? 82 : (speed == 3 ? 165 : 0));
    return '''
(function() {
  if (window.__axAutoScrollRaf) {
    cancelAnimationFrame(window.__axAutoScrollRaf);
    window.__axAutoScrollRaf = null;
  }
  window.__axAutoScrollSpeed = $pxPerSec;
  if ($pxPerSec <= 0) return;

  if (!window.__axAutoScrollTouchBound) {
    window.__axAutoScrollTouchBound = true;
    var pauseUntil = 0;
    window.__axAutoScrollPauseUntil = function() { return pauseUntil; };
    window.addEventListener('touchstart', function() { pauseUntil = performance.now() + 2600; }, { passive: true });
    window.addEventListener('wheel', function() { pauseUntil = performance.now() + 2200; }, { passive: true });
  }

  var lastTs = performance.now();
  function tick(now) {
    var spd = window.__axAutoScrollSpeed || 0;
    if (spd <= 0) return;
    var dt = Math.min(0.06, Math.max(0, (now - lastTs) / 1000));
    lastTs = now;
    var paused = window.__axAutoScrollPauseUntil && now < window.__axAutoScrollPauseUntil();
    if (!paused) {
      window.scrollBy(0, spd * dt);
    }
    window.__axAutoScrollRaf = requestAnimationFrame(tick);
  }
  window.__axAutoScrollRaf = requestAnimationFrame(tick);
})();
''';
  }

  /// Smart Page Resource Grabber: extracts Images, Videos, Downloadable Files (PDF/ZIP/APK/etc) & Links.
  static const String extractPageResourcesJs = r'''
(function() {
  try {
    var seen = Object.create(null);
    var out = [];
    var fileReg = /\.(pdf|zip|rar|7z|tar|gz|apk|dmg|exe|msi|deb|AppImage|docx|pptx|xlsx|csv|epub|mp3|wav|flac|iso)(\?|#|$)/i;
    var vidReg = /\.(mp4|webm|mkv|mov|m3u8|mpd)(\?|#|$)/i;
    var imgReg = /\.(png|jpe?g|webp|gif|avif|svg)(\?|#|$)/i;

    function push(kind, url, label) {
      if (!url || typeof url !== 'string') return;
      try { url = new URL(url, location.href).href; } catch (_) { return; }
      if (!/^https?:\/\//i.test(url)) return;
      var k = kind + '|' + url;
      if (seen[k]) return;
      seen[k] = true;
      var cleanLbl = (label || '').replace(/\s+/g, ' ').trim();
      if (!cleanLbl) {
        try {
          var u = new URL(url);
          cleanLbl = decodeURIComponent(u.pathname.split('/').filter(Boolean).pop() || u.hostname);
        } catch (_) { cleanLbl = url; }
      }
      out.push({ kind: kind, url: url, label: cleanLbl.slice(0, 90) });
    }

    document.querySelectorAll('video, video source').forEach(function(el) {
      push('video', el.currentSrc || el.src || el.getAttribute('src'), document.title);
    });

    document.querySelectorAll('img').forEach(function(img) {
      var src = img.currentSrc || img.src || img.getAttribute('data-src') || '';
      var w = img.naturalWidth || img.width || 0;
      var h = img.naturalHeight || img.height || 0;
      if (src && (w === 0 || w >= 48) && (h === 0 || h >= 48)) {
        push('image', src, img.alt || img.title);
      }
    });

    var links = document.querySelectorAll('a[href]');
    for (var i = 0; i < links.length && out.length < 240; i++) {
      var a = links[i];
      var href = a.href || a.getAttribute('href') || '';
      var lbl = a.innerText || a.title || '';
      if (vidReg.test(href)) push('video', href, lbl);
      else if (fileReg.test(href)) push('file', href, lbl);
      else if (imgReg.test(href)) push('image', href, lbl);
      else push('link', href, lbl);
    }

    return JSON.stringify(out.slice(0, 220));
  } catch (_) {
    return '[]';
  }
})();
''';

  /// Clears localStorage, sessionStorage & accessible cookies for the current webpage origin only.
  static const String clearCurrentSiteStorageJs = r'''
(function() {
  try { localStorage.clear(); } catch (_) {}
  try { sessionStorage.clear(); } catch (_) {}
  try {
    document.cookie.split(';').forEach(function(c) {
      var eq = c.indexOf('=');
      var name = (eq > -1 ? c.substr(0, eq) : c).trim();
      if (name) {
        document.cookie = name + '=;expires=Thu, 01 Jan 1970 00:00:00 GMT;path=/';
      }
    });
  } catch (_) {}
})();
''';

  /// Auto-discovers RSS & Atom feeds linked in the current webpage `<head>`.
  static const String discoverFeedsJs = r'''
(function() {
  try {
    var out = [];
    var seen = Object.create(null);
    var links = document.querySelectorAll('link[rel~="alternate"][href]');
    for (var i = 0; i < links.length; i++) {
      var l = links[i];
      var t = (l.getAttribute('type') || '').toLowerCase();
      if (t.indexOf('rss') === -1 && t.indexOf('atom') === -1 && t.indexOf('xml') === -1) continue;
      var href = '';
      try { href = new URL(l.getAttribute('href'), location.href).href; } catch (_) {}
      if (!href || !/^https?:\/\//i.test(href) || seen[href]) continue;
      seen[href] = true;
      out.push({ title: (l.getAttribute('title') || document.title || location.hostname).trim(), url: href });
    }
    return JSON.stringify(out);
  } catch (_) {
    return '[]';
  }
})();
''';

  /// Highlights the user's current text selection in-place and returns the highlighted text.
  static String highlightSelectionJs(String colorHex) {
    final safeCol = jsonEncode(colorHex);
    return '''
(function() {
  try {
    var sel = window.getSelection ? window.getSelection() : null;
    if (!sel || sel.rangeCount === 0) return '';
    var txt = (sel.toString() || '').replace(/\s+/g, ' ').trim();
    if (!txt || txt.length < 3) return '';
    var range = sel.getRangeAt(0);
    var mark = document.createElement('mark');
    mark.className = 'aurex-web-hl';
    mark.style.cssText = 'background:' + $safeCol + ';color:#10141F;border-radius:4px;padding:0 2px;';
    try {
      range.surroundContents(mark);
    } catch (_) {
      var frag = range.extractContents();
      mark.appendChild(frag);
      range.insertNode(mark);
    }
    sel.removeAllRanges();
    return txt.slice(0, 420);
  } catch (_) {
    return '';
  }
})();
''';
  }

  /// Re-applies saved persistent highlights on page load using a fast TreeWalker search.
  static String applySavedHighlightsJs(List<Map<String, String>> items) {
    final encoded = jsonEncode(items);
    return '''
(function() {
  try {
    var list = $encoded;
    if (!list || !list.length || !document.body) return;
    var skip = { SCRIPT:1, STYLE:1, NOSCRIPT:1, TEXTAREA:1, INPUT:1 };
    for (var i = 0; i < list.length; i++) {
      var item = list[i];
      var target = (item.text || '').trim();
      var col = item.color || '#FACC15';
      if (target.length < 4) continue;
      var needle = target.slice(0, 72).toLowerCase();
      var walker = document.createTreeWalker(document.body, NodeFilter.SHOW_TEXT, null);
      var node;
      while ((node = walker.nextNode())) {
        var p = node.parentElement;
        if (!p || skip[p.tagName] || p.classList.contains('aurex-web-hl')) continue;
        var val = node.nodeValue || '';
        var idx = val.toLowerCase().indexOf(needle);
        if (idx === -1) continue;
        var end = Math.min(val.length, idx + target.length);
        var frag = document.createDocumentFragment();
        if (idx > 0) frag.appendChild(document.createTextNode(val.slice(0, idx)));
        var mark = document.createElement('mark');
        mark.className = 'aurex-web-hl';
        mark.style.cssText = 'background:' + col + ';color:#10141F;border-radius:4px;padding:0 2px;';
        mark.textContent = val.slice(idx, end);
        frag.appendChild(mark);
        if (end < val.length) frag.appendChild(document.createTextNode(val.slice(end)));
        if (node.parentNode) node.parentNode.replaceChild(frag, node);
        break;
      }
    }
  } catch (_) {}
})();
''';
  }

  /// Collects real Navigation Timing + top slow/large Network Resources for DevTools Perf tab.
  static const String collectPerfAndNetworkJs = r'''
(function() {
  try {
    var nav = (performance.getEntriesByType && performance.getEntriesByType('navigation')[0]) || null;
    var summary = {};
    if (nav) {
      summary = {
        protocol: nav.nextHopProtocol || 'http',
        dnsMs: Math.max(0, Math.round((nav.domainLookupEnd || 0) - (nav.domainLookupStart || 0))),
        tcpMs: Math.max(0, Math.round((nav.connectEnd || 0) - (nav.connectStart || 0))),
        ttfbMs: Math.max(0, Math.round((nav.responseStart || 0) - (nav.requestStart || 0))),
        domInteractiveMs: Math.max(0, Math.round(nav.domInteractive || 0)),
        loadCompleteMs: Math.max(0, Math.round(nav.loadEventEnd || nav.duration || 0)),
        transferKB: Math.round(((nav.transferSize || 0) / 1024) * 10) / 10
      };
    }
    var res = (performance.getEntriesByType && performance.getEntriesByType('resource')) || [];
    var byType = Object.create(null);
    var totalKB = 0;
    var items = [];
    for (var i = 0; i < res.length; i++) {
      var r = res[i];
      var kind = r.initiatorType || 'other';
      byType[kind] = (byType[kind] || 0) + 1;
      var kb = Math.round(((r.transferSize || r.encodedBodySize || 0) / 1024) * 10) / 10;
      totalKB += kb;
      var shortName = r.name;
      try {
        var u = new URL(r.name);
        shortName = (u.pathname.split('/').filter(Boolean).pop() || u.hostname) + (u.search ? '?…' : '');
      } catch (_) {}
      items.push({
        name: shortName.slice(0, 64),
        type: kind,
        ms: Math.round(r.duration || 0),
        kb: kb
      });
    }
    items.sort(function(a, b) { return b.ms - a.ms; });
    return JSON.stringify({
      summary: summary,
      totalRequests: res.length,
      totalTransferKB: Math.round(totalKB * 10) / 10,
      byType: byType,
      slowest: items.slice(0, 30)
    }, null, 2);
  } catch (e) {
    return JSON.stringify({ error: String(e) });
  }
})();
''';

  /// Desktop/Web fallback Text-to-Speech via browser `speechSynthesis`.
  static String webSpeechSpeakJs(String text, double rate) {
    final safeText = jsonEncode(text.length > 3500 ? text.substring(0, 3500) : text);
    final r = rate.clamp(0.5, 2.2);
    return '''
(function() {
  try {
    if (!window.speechSynthesis) return false;
    window.speechSynthesis.cancel();
    var u = new SpeechSynthesisUtterance($safeText);
    u.rate = $r;
    window.speechSynthesis.speak(u);
    return true;
  } catch (_) { return false; }
})();
''';
  }

  static const String webSpeechStopJs = r'''
(function() {
  try { if (window.speechSynthesis) window.speechSynthesis.cancel(); } catch (_) {}
})();
''';

  /// Bionic Reading Mode: bolds the optimal fixation prefix (~40%) of each word on live webpages.
  /// Reversible with zero layout corruption.
  static String setBionicReadingJs(bool enable) => enable
      ? r'''
(function() {
  if (window.__axBionicOn) return;
  window.__axBionicOn = true;
  try {
    var skip = { SCRIPT:1, STYLE:1, NOSCRIPT:1, CODE:1, PRE:1, TEXTAREA:1, INPUT:1, SELECT:1, SVG:1, BUTTON:1 };
    var root = document.querySelector('article, main, [role="main"]') || document.body;
    if (!root) return;
    var walker = document.createTreeWalker(root, NodeFilter.SHOW_TEXT, null);
    var nodes = [];
    var n;
    while ((n = walker.nextNode())) {
      var p = n.parentElement;
      if (!p || skip[p.tagName] || p.closest('script,style,code,pre,svg,nav,header,footer,.aurex-bionic-wrap')) continue;
      if ((n.nodeValue || '').trim().length >= 16) nodes.push(n);
      if (nodes.length >= 650) break;
    }
    for (var i = 0; i < nodes.length; i++) {
      var node = nodes[i];
      var text = node.nodeValue || '';
      var span = document.createElement('span');
      span.className = 'aurex-bionic-wrap';
      span.setAttribute('data-ax-bionic-orig', text);
      var tokens = text.split(/(\s+)/);
      for (var t = 0; t < tokens.length; t++) {
        var tok = tokens[t];
        if (!tok || /^\s+$/.test(tok)) {
          span.appendChild(document.createTextNode(tok));
          continue;
        }
        var len = tok.length;
        var cut = len <= 2 ? 1 : (len <= 4 ? 2 : Math.ceil(len * 0.42));
        var b = document.createElement('b');
        b.style.fontWeight = '700';
        b.textContent = tok.slice(0, cut);
        span.appendChild(b);
        if (cut < len) span.appendChild(document.createTextNode(tok.slice(cut)));
      }
      if (node.parentNode) node.parentNode.replaceChild(span, node);
    }
  } catch (_) {}
})();
'''
      : r'''
(function() {
  window.__axBionicOn = false;
  try {
    document.querySelectorAll('span.aurex-bionic-wrap').forEach(function(sp) {
      var orig = sp.getAttribute('data-ax-bionic-orig') || sp.textContent || '';
      if (sp.parentNode) sp.parentNode.replaceChild(document.createTextNode(orig), sp);
    });
  } catch (_) {}
})();
''';

  /// HTML5 In-Page Video Speed Booster (0.5x - 3.0x) with MutationObserver persistence.
  static String setVideoSpeedJs(double speed) {
    final s = speed.clamp(0.5, 3.0).toStringAsFixed(2);
    return '''
(function() {
  window.__axVideoSpeed = $s;
  function applySpd() {
    document.querySelectorAll('video').forEach(function(v) {
      try { v.playbackRate = window.__axVideoSpeed; } catch (_) {}
    });
  }
  applySpd();
  if (!window.__axVideoObs && window.MutationObserver && document.body) {
    window.__axVideoObs = new MutationObserver(function() {
      if (window.__axVideoSpeed && window.__axVideoSpeed !== 1) applySpd();
    });
    window.__axVideoObs.observe(document.body, { childList: true, subtree: true });
  }
  return document.querySelectorAll('video').length;
})();
''';
  }

  /// Toggles looping on all embedded HTML5 `<video>` players on the current webpage.
  static String setVideoLoopJs(bool loop) => '''
(function() {
  var on = ${loop ? 'true' : 'false'};
  document.querySelectorAll('video').forEach(function(v) { v.loop = on; });
  return document.querySelectorAll('video').length;
})();
''';

  /// Triggers standard HTML5 Picture-in-Picture on the primary playing `<video>` element.
  static const String requestVideoPipJs = r'''
(function() {
  try {
    var vids = Array.prototype.slice.call(document.querySelectorAll('video'));
    if (!vids.length) return false;
    var active = vids.find(function(v) { return !v.paused && v.readyState >= 2; }) || vids[0];
    if (document.pictureInPictureElement) {
      document.exitPictureInPicture().catch(function(){});
      return true;
    }
    if (active && active.requestPictureInPicture) {
      active.requestPictureInPicture().catch(function(){});
      return true;
    }
    if (active && active.webkitSetPresentationMode) {
      active.webkitSetPresentationMode('picture-in-picture');
      return true;
    }
    return false;
  } catch (_) { return false; }
})();
''';

  /// Applies or removes accessibility / eye-comfort CSS color filters cleanly.
  static String setPageColorFilterJs(String filterName) {
    final cssFilter = filterName == 'grayscale'
        ? 'grayscale(100%)'
        : (filterName == 'highContrast'
            ? 'contrast(135%) saturate(115%)'
            : (filterName == 'colorBlind' ? 'saturate(130%) hue-rotate(-14deg) contrast(108%)' : 'none'));
    return '''
(function() {
  var id = '__aurex_color_filter_style';
  var el = document.getElementById(id);
  if ('$cssFilter' === 'none') {
    if (el) el.remove();
    return;
  }
  if (!el) {
    el = document.createElement('style');
    el.id = id;
    (document.head || document.documentElement).appendChild(el);
  }
  el.textContent = 'html { filter: $cssFilter !important; }';
})();
''';
  }

  /// Extracts top computed brand colors (HEX) & active typography fonts from the current webpage.
  static const String extractDesignPaletteJs = r'''
(function() {
  try {
    function rgbToHex(rgb) {
      var m = (rgb || '').match(/rgba?\((\d+),\s*(\d+),\s*(\d+)(?:,\s*([\d.]+))?\)/);
      if (!m) return '';
      if (m[4] !== undefined && parseFloat(m[4]) < 0.15) return '';
      var r = parseInt(m[1], 10), g = parseInt(m[2], 10), b = parseInt(m[3], 10);
      return '#' + [r, g, b].map(function(v) { return v.toString(16).padStart(2, '0'); }).join('').toUpperCase();
    }
    var colorCounts = Object.create(null);
    var fontCounts = Object.create(null);
    var els = document.querySelectorAll('body, header, nav, main, article, section, h1, h2, h3, p, a, button, div');
    for (var i = 0; i < els.length && i < 320; i++) {
      var st = window.getComputedStyle(els[i]);
      if (!st) continue;
      var bg = rgbToHex(st.backgroundColor);
      var fg = rgbToHex(st.color);
      var br = rgbToHex(st.borderColor);
      if (bg) colorCounts[bg] = (colorCounts[bg] || 0) + 2;
      if (fg) colorCounts[fg] = (colorCounts[fg] || 0) + 1;
      if (br) colorCounts[br] = (colorCounts[br] || 0) + 1;
      var ff = (st.fontFamily || '').split(',')[0].replace(/["']/g, '').trim();
      if (ff) {
        var key = ff + ' (' + st.fontSize + ')';
        fontCounts[key] = (fontCounts[key] || 0) + 1;
      }
    }
    var colors = Object.keys(colorCounts)
      .sort(function(a, b) { return colorCounts[b] - colorCounts[a]; })
      .slice(0, 18);
    var fonts = Object.keys(fontCounts)
      .sort(function(a, b) { return fontCounts[b] - fontCounts[a]; })
      .slice(0, 12);
    return JSON.stringify({ colors: colors, fonts: fonts });
  } catch (_) {
    return '{"colors":[],"fonts":[]}';
  }
})();
''';

  /// Extracts HTML `<table>` datasets on the current webpage for CSV / Markdown export.
  static const String extractHtmlTablesJs = r'''
(function() {
  try {
    var tables = document.querySelectorAll('table');
    var out = [];
    for (var ti = 0; ti < tables.length && out.length < 15; ti++) {
      var tbl = tables[ti];
      var trs = tbl.querySelectorAll('tr');
      if (trs.length < 2) continue;
      var rows = [];
      for (var ri = 0; ri < trs.length && rows.length < 200; ri++) {
        var cells = trs[ri].querySelectorAll('th, td');
        var row = [];
        for (var ci = 0; ci < cells.length && row.length < 30; ci++) {
          row.push((cells[ci].innerText || '').replace(/\s+/g, ' ').trim());
        }
        if (row.some(function(c) { return c.length > 0; })) rows.push(row);
      }
      if (rows.length >= 2) {
        var capEl = tbl.querySelector('caption');
        var cap = (capEl && capEl.innerText ? capEl.innerText.trim() : '') || ('Table ' + (out.length + 1));
        out.push({ index: out.length + 1, caption: cap.slice(0, 60), rows: rows });
      }
    }
    return JSON.stringify(out);
  } catch (_) {
    return '[]';
  }
})();
''';

  /// Reads all `localStorage` entries & accessible cookies for interactive DevTools editing.
  static const String readEditableStorageJs = r'''
(function() {
  try {
    var ls = [];
    if (window.localStorage) {
      for (var i = 0; i < localStorage.length && i < 120; i++) {
        var k = localStorage.key(i);
        if (k !== null) {
          var v = localStorage.getItem(k) || '';
          ls.push({ k: k, v: v.slice(0, 800) });
        }
      }
    }
    var ck = [];
    var raw = document.cookie || '';
    if (raw.trim()) {
      raw.split(';').forEach(function(part) {
        var eq = part.indexOf('=');
        if (eq > 0) {
          ck.push({ k: part.slice(0, eq).trim(), v: part.slice(eq + 1).trim() });
        }
      });
    }
    return JSON.stringify({ localStorage: ls, cookies: ck });
  } catch (_) {
    return '{"localStorage":[],"cookies":[]}';
  }
})();
''';

  static String setLocalStorageJs(String key, String value) {
    final sk = jsonEncode(key);
    final sv = jsonEncode(value);
    return '(function(){try{localStorage.setItem($sk,$sv);return true;}catch(_){return false;}})();';
  }

  static String removeLocalStorageJs(String key) {
    final sk = jsonEncode(key);
    return '(function(){try{localStorage.removeItem($sk);return true;}catch(_){return false;}})();';
  }

  static String setCookieJs(String key, String value) {
    final pair = jsonEncode('$key=$value; path=/');
    return '(function(){try{document.cookie=$pair;return true;}catch(_){return false;}})();';
  }

  static String deleteCookieJs(String key) {
    final pair = jsonEncode('$key=; expires=Thu, 01 Jan 1970 00:00:00 GMT; path=/');
    return '(function(){try{document.cookie=$pair;return true;}catch(_){return false;}})();';
  }

  /// Extracts H1..H4 Table of Contents headings (tagging each with `data-ax-hid`) + SEO/OpenGraph metadata.
  static const String extractOutlineAndSeoJs = r'''
(function() {
  try {
    function meta(sel) {
      var el = document.querySelector(sel);
      return el ? (el.getAttribute('content') || el.getAttribute('href') || '').trim() : '';
    }
    var headings = [];
    var hid = 1;
    var hs = document.querySelectorAll('h1, h2, h3, h4');
    for (var i = 0; i < hs.length && headings.length < 80; i++) {
      var h = hs[i];
      var txt = (h.innerText || '').replace(/\s+/g, ' ').trim();
      if (txt.length < 2) continue;
      h.setAttribute('data-ax-hid', String(hid));
      var lvl = parseInt(h.tagName.substring(1), 10) || 2;
      headings.push({ id: hid, level: lvl, text: txt.slice(0, 120) });
      hid++;
    }
    var bodyText = (document.body && document.body.innerText) ? document.body.innerText.trim() : '';
    var words = bodyText ? bodyText.split(/\s+/).length : 0;
    return JSON.stringify({
      title: (document.title || '').trim(),
      description: meta('meta[name="description"]'),
      canonical: meta('link[rel="canonical"]'),
      ogTitle: meta('meta[property="og:title"]'),
      ogDescription: meta('meta[property="og:description"]'),
      ogImage: meta('meta[property="og:image"]'),
      lang: (document.documentElement.lang || '').trim(),
      wordCount: words,
      linkCount: document.links ? document.links.length : 0,
      imageCount: document.images ? document.images.length : 0,
      headings: headings
    });
  } catch (_) {
    return '{"headings":[]}';
  }
})();
''';

  /// Smoothly scrolls to a tagged heading and flashes a subtle Daybreak glow ring.
  static String scrollToHeadingJs(int hid) => '''
(function() {
  var el = document.querySelector('[data-ax-hid="$hid"]');
  if (!el) return false;
  try {
    el.scrollIntoView({ behavior: 'smooth', block: 'start' });
    var prev = el.style.outline;
    el.style.outline = '2px solid #0A84FF';
    el.style.outlineOffset = '4px';
    el.style.borderRadius = '6px';
    setTimeout(function() { el.style.outline = prev || ''; }, 1400);
    return true;
  } catch (_) { return false; }
})();
''';

  /// Inserts a reusable snippet cleanly into the active input/textarea/contenteditable element
  /// (dispatches real InputEvent so React/Vue/Angular forms update state).
  static String injectSnippetTextJs(String text) {
    final safe = jsonEncode(text);
    return '''
(function() {
  try {
    var val = $safe;
    var el = document.activeElement;
    if (!el || (el.tagName !== 'INPUT' && el.tagName !== 'TEXTAREA' && !el.isContentEditable)) {
      el = document.querySelector('textarea:not([disabled]), input[type="text"]:not([disabled]), input[type="email"]:not([disabled]), input[type="search"]:not([disabled]), input:not([type]):not([disabled]), [contenteditable="true"]');
    }
    if (!el) return false;
    el.focus();
    if (el.isContentEditable) {
      document.execCommand('insertText', false, val);
      return true;
    }
    var start = (typeof el.selectionStart === 'number') ? el.selectionStart : (el.value || '').length;
    var end = (typeof el.selectionEnd === 'number') ? el.selectionEnd : start;
    var cur = el.value || '';
    var next = cur.slice(0, start) + val + cur.slice(end);
    var proto = el.tagName === 'TEXTAREA' ? HTMLTextAreaElement.prototype : HTMLInputElement.prototype;
    var desc = Object.getOwnPropertyDescriptor(proto, 'value');
    if (desc && desc.set) desc.set.call(el, next);
    else el.value = next;
    el.dispatchEvent(new Event('input', { bubbles: true }));
    el.dispatchEvent(new Event('change', { bubbles: true }));
    return true;
  } catch (_) { return false; }
})();
''';
  }

  /// Per-Tab Web Audio API Equalizer & Volume Booster (100%–300% gain + 3-band Bass/Mid/Treble EQ).
  static String applyAudioEqJs({
    required int gainPercent,
    required double bassDb,
    required double midDb,
    required double trebleDb,
  }) {
    final g = (gainPercent.clamp(100, 300) / 100.0).toStringAsFixed(2);
    final b = bassDb.clamp(-12.0, 12.0).toStringAsFixed(1);
    final m = midDb.clamp(-12.0, 12.0).toStringAsFixed(1);
    final t = trebleDb.clamp(-12.0, 12.0).toStringAsFixed(1);
    return '''
(function() {
  try {
    var AC = window.AudioContext || window.webkitAudioContext;
    if (!AC) return 0;
    if (!window.__axAudio) {
      var ctx = new AC();
      var bass = ctx.createBiquadFilter();
      bass.type = 'lowshelf';
      bass.frequency.value = 180;
      var mid = ctx.createBiquadFilter();
      mid.type = 'peaking';
      mid.frequency.value = 1000;
      mid.Q.value = 1.0;
      var treble = ctx.createBiquadFilter();
      treble.type = 'highshelf';
      treble.frequency.value = 4200;
      var gain = ctx.createGain();
      bass.connect(mid);
      mid.connect(treble);
      treble.connect(gain);
      gain.connect(ctx.destination);
      window.__axAudio = { ctx: ctx, bass: bass, mid: mid, treble: treble, gain: gain, hooked: new WeakSet() };
    }
    var st = window.__axAudio;
    if (st.ctx.state === 'suspended') st.ctx.resume().catch(function(){});
    st.gain.gain.value = $g;
    st.bass.gain.value = $b;
    st.mid.gain.value = $m;
    st.treble.gain.value = $t;

    function attachAll() {
      var count = 0;
      document.querySelectorAll('video, audio').forEach(function(el) {
        count++;
        if (st.hooked.has(el)) return;
        try {
          var src = st.ctx.createMediaElementSource(el);
          src.connect(st.bass);
          st.hooked.add(el);
        } catch (_) {}
      });
      return count;
    }
    var hookedCount = attachAll();
    if (!window.__axAudioObs && window.MutationObserver && document.body) {
      window.__axAudioObs = new MutationObserver(function() { attachAll(); });
      window.__axAudioObs.observe(document.body, { childList: true, subtree: true });
    }
    return hookedCount;
  } catch (_) {
    return 0;
  }
})();
''';
  }

  /// Frontend DevTools: Toggle crisp CSS Layout Debug Outlines on every container/block.
  static String setLayoutOutlineJs(bool enable) => enable
      ? r'''
(function() {
  var id = '__aurex_layout_outline_css';
  if (document.getElementById(id)) return;
  var s = document.createElement('style');
  s.id = id;
  s.textContent = '* { outline: 1px solid rgba(10, 132, 255, 0.34) !important; } div, section, article, main, header, footer { outline-color: rgba(48, 209, 88, 0.45) !important; } a, button, input { outline-color: rgba(255, 159, 10, 0.55) !important; }';
  (document.head || document.documentElement).appendChild(s);
})();
'''
      : r'''
(function() {
  var el = document.getElementById('__aurex_layout_outline_css');
  if (el) el.remove();
})();
''';

  /// Frontend DevTools: Interactive Element Box-Model Inspector HUD (hover/tap to inspect tag, W×H, font & colors).
  static String setBoxModelInspectorJs(bool enable) => enable
      ? r'''
(function() {
  if (window.__axBoxInspectOn) return;
  window.__axBoxInspectOn = true;
  var hud = document.createElement('div');
  hud.id = '__aurex_box_hud';
  hud.style.cssText = 'position:fixed;left:10px;right:10px;top:10px;z-index:2147483647;background:rgba(16,20,34,0.92);color:#F4F6FC;font:12px/1.4 monospace;padding:10px 12px;border-radius:14px;border:1px solid rgba(10,132,255,0.65);pointer-events:none;box-shadow:0 8px 24px rgba(0,0,0,0.38);';
  hud.textContent = 'Inspector active — tap or hover any element';
  document.documentElement.appendChild(hud);

  var lastEl = null, prevOutline = '';
  function inspect(el) {
    if (!el || el === hud || el === document.documentElement || el === document.body) return;
    if (lastEl) lastEl.style.outline = prevOutline;
    lastEl = el;
    prevOutline = el.style.outline;
    el.style.outline = '2px solid #0A84FF';
    var r = el.getBoundingClientRect();
    var st = window.getComputedStyle(el);
    var tag = el.tagName.toLowerCase();
    var idPart = el.id ? '#' + el.id : '';
    var cls = (typeof el.className === 'string' && el.className.trim())
      ? '.' + el.className.trim().split(/\s+/).slice(0, 2).join('.')
      : '';
    var ff = (st.fontFamily || '').split(',')[0].replace(/["']/g, '');
    hud.textContent = tag + idPart + cls + '  |  ' + Math.round(r.width) + 'x' + Math.round(r.height) + 'px  |  ' + st.fontSize + ' ' + ff + '  |  bg:' + st.backgroundColor;
  }
  window.__axBoxMove = function(e) { inspect(e.target); };
  window.__axBoxClick = function(e) { e.preventDefault(); e.stopPropagation(); inspect(e.target); };
  document.addEventListener('mousemove', window.__axBoxMove, true);
  document.addEventListener('click', window.__axBoxClick, true);
  window.__axBoxCleanup = function() {
    if (lastEl) lastEl.style.outline = prevOutline;
    if (hud.parentNode) hud.parentNode.removeChild(hud);
  };
})();
'''
      : r'''
(function() {
  if (!window.__axBoxInspectOn) return;
  window.__axBoxInspectOn = false;
  if (window.__axBoxMove) document.removeEventListener('mousemove', window.__axBoxMove, true);
  if (window.__axBoxClick) document.removeEventListener('click', window.__axBoxClick, true);
  if (window.__axBoxCleanup) window.__axBoxCleanup();
})();
''';

  /// Injects or updates a live style tweak stylesheet (`#__aurex_live_tweaks_css`).
  static String applyLiveCssJs(String css) {
    final safeCss = jsonEncode(css);
    return '''
(function() {
  var id = '__aurex_live_tweaks_css';
  var el = document.getElementById(id);
  var css = $safeCss;
  if (!css || !css.trim()) {
    if (el) el.remove();
    return;
  }
  if (!el) {
    el = document.createElement('style');
    el.id = id;
    (document.head || document.documentElement).appendChild(el);
  }
  el.textContent = css;
})();
''';
  }

  /// Captures the current frame of the active HTML5 `<video>` as a PNG data URL.
  static const String captureVideoFrameJs = r'''
(function() {
  try {
    var vids = Array.prototype.slice.call(document.querySelectorAll('video'));
    if (!vids.length) return '';
    var v = vids.find(function(el) { return !el.paused && el.videoWidth > 0; }) ||
            vids.find(function(el) { return el.videoWidth > 0; });
    if (!v) return '';
    var c = document.createElement('canvas');
    c.width = v.videoWidth;
    c.height = v.videoHeight;
    var ctx = c.getContext('2d');
    ctx.drawImage(v, 0, 0, c.width, c.height);
    return c.toDataURL('image/png');
  } catch (_) { return ''; }
})();
''';
}
