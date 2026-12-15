import 'dart:convert';

/// Cross-platform Find-in-Page TreeWalker Highlighter (works identically on Android & macOS).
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
  var skipTags = { SCRIPT: 1, STYLE: 1, NOSCRIPT: 1, TEXTAREA: 1, INPUT: 1, SELECT: 1 };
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
}
