import 'dart:convert';
import 'package:flutter/material.dart';
import 'package:flutter/services.dart';
import '../native_bridge.dart';
import 'perf_tools.dart';
import '../../theme/apple_icons.dart';
import '../../theme/aurex_components.dart';
import '../../theme/aurex_theme.dart';
import '../../theme/glass_fx.dart';

/// Adaptive Light/Dark glow palette for Aurex's Unified Find experience (Browser)
/// matching Kotlin `FindEngine.kt` (`FindGlowColors` / `FindGlowPalette`).
class FindGlowColors {
  final Color matchFill;
  final Color matchGlow;
  final Color matchRim;
  final Color matchFg;
  final Color activeFill;
  final Color activeGlowInner;
  final Color activeGlowOuter;
  final Color activeRim;
  final Color activeFg;
  final Color badgeBg;
  final Color badgeRim;
  final Color badgeFg;
  final Color noMatchBg;
  final Color noMatchFg;

  const FindGlowColors({
    required this.matchFill,
    required this.matchGlow,
    required this.matchRim,
    required this.matchFg,
    required this.activeFill,
    required this.activeGlowInner,
    required this.activeGlowOuter,
    required this.activeRim,
    required this.activeFg,
    required this.badgeBg,
    required this.badgeRim,
    required this.badgeFg,
    required this.noMatchBg,
    required this.noMatchFg,
  });
}

class FindGlowPalette {
  static const dark = FindGlowColors(
    matchFill: Color(0x52FFD60A),
    matchGlow: Color(0x36FFD60A),
    matchRim: Color(0x88FFD60A),
    matchFg: Color(0xFFFFF8D6),
    activeFill: Color(0xFFFF9F0A),
    activeGlowInner: Color(0x70FF9F0A),
    activeGlowOuter: Color(0x33FF9F0A),
    activeRim: Color(0xFFFFE57F),
    activeFg: Color(0xFF0A0D14),
    badgeBg: Color(0x30FF9F0A),
    badgeRim: Color(0x66FF9F0A),
    badgeFg: Color(0xFFFFBD4A),
    noMatchBg: Color(0x2AFF453A),
    noMatchFg: Color(0xFFFF6961),
  );

  static const light = FindGlowColors(
    matchFill: Color(0x66FFCC00),
    matchGlow: Color(0x38FFB800),
    matchRim: Color(0x99F59E0B),
    matchFg: Color(0xFF141824),
    activeFill: Color(0xFFFF7A00),
    activeGlowInner: Color(0x5EFF7A00),
    activeGlowOuter: Color(0x28FF7A00),
    activeRim: Color(0xFFFF5500),
    activeFg: Color(0xFFFFFFFF),
    badgeBg: Color(0x22FF7A00),
    badgeRim: Color(0x55FF7A00),
    badgeFg: Color(0xFFD95B00),
    noMatchBg: Color(0x1EFF3B30),
    noMatchFg: Color(0xFFD70015),
  );

  static FindGlowColors of(bool isDark) => isDark ? dark : light;
}

/// Fast match range finder supporting case sensitivity, whole-word, and safe regex modes.
List<({int start, int end})> findAllMatchRanges(
  String text,
  String query, {
  int limit = 500,
  bool caseSensitive = false,
  bool wholeWord = false,
  bool useRegex = false,
}) {
  if (query.isEmpty || text.isEmpty) return const [];
  if (useRegex || wholeWord) {
    try {
      final rawPat = useRegex ? query : RegExp.escape(query);
      final pat = wholeWord ? '\\b(?:$rawPat)\\b' : rawPat;
      final rx = RegExp(pat, caseSensitive: caseSensitive, unicode: true);
      final out = <({int start, int end})>[];
      for (final m in rx.allMatches(text)) {
        if (m.end <= m.start) continue;
        out.add((start: m.start, end: m.end));
        if (out.length >= limit) break;
      }
      return out;
    } catch (_) {
      return const [];
    }
  }
  final hay = caseSensitive ? text : text.toLowerCase();
  final needle = caseSensitive ? query : query.toLowerCase();
  final qLen = needle.length;
  final n = hay.length;
  final out = <({int start, int end})>[];
  var pos = 0;
  while (pos < n && out.length < limit) {
    final hit = hay.indexOf(needle, pos);
    if (hit < 0) break;
    out.add((start: hit, end: hit + qLen));
    pos = hit + qLen;
  }
  return out;
}

/// Renders text with glowing amber highlight pills behind every match and a vivid electric-orange
/// active match highlight matching Kotlin `GlowingFindText`.
class GlowingFindText extends StatelessWidget {
  final String text;
  final String query;
  final int activeLocalIndex;
  final TextStyle? style;
  final TextAlign textAlign;
  final int? maxLines;
  final TextOverflow overflow;

  const GlowingFindText({
    super.key,
    required this.text,
    required this.query,
    this.activeLocalIndex = -1,
    this.style,
    this.textAlign = TextAlign.start,
    this.maxLines,
    this.overflow = TextOverflow.clip,
  });

  @override
  Widget build(BuildContext context) {
    final baseStyle = style ?? DefaultTextStyle.of(context).style;
    if (query.isEmpty) {
      return Text(text, style: baseStyle, textAlign: textAlign, maxLines: maxLines, overflow: overflow);
    }
    final ranges = findAllMatchRanges(text, query);
    if (ranges.isEmpty) {
      return Text(text, style: baseStyle, textAlign: textAlign, maxLines: maxLines, overflow: overflow);
    }
    final dark = AurexPalette.of(context).dark;
    final pal = FindGlowPalette.of(dark);
    final spans = <InlineSpan>[];
    var cursor = 0;
    for (var i = 0; i < ranges.length; i++) {
      final r = ranges[i];
      if (r.start > cursor) {
        spans.add(TextSpan(text: text.substring(cursor, r.start)));
      }
      final isCur = i == activeLocalIndex;
      spans.add(
        WidgetSpan(
          alignment: PlaceholderAlignment.baseline,
          baseline: TextBaseline.alphabetic,
          child: Container(
            padding: const EdgeInsets.symmetric(horizontal: 2.0, vertical: 0.5),
            decoration: BoxDecoration(
              color: isCur ? pal.activeFill : pal.matchFill,
              borderRadius: BorderRadius.circular(4.0),
              border: Border.all(
                color: isCur ? pal.activeRim : pal.matchRim,
                width: isCur ? 1.15 : 0.75,
              ),
              boxShadow: AurexPerfTier.instance.lightGpu
                  ? null
                  : [
                      BoxShadow(
                        color: isCur ? pal.activeGlowInner : pal.matchGlow,
                        blurRadius: isCur ? 6.0 : 3.0,
                        spreadRadius: isCur ? 1.0 : 0.2,
                      ),
                      if (isCur)
                        BoxShadow(
                          color: pal.activeGlowOuter,
                          blurRadius: 12.0,
                          spreadRadius: 2.0,
                        ),
                    ],
            ),
            child: Text(
              text.substring(r.start, r.end),
              style: baseStyle.copyWith(
                color: isCur ? pal.activeFg : pal.matchFg,
                fontWeight: isCur ? FontWeight.w700 : baseStyle.fontWeight,
                height: 1.1,
              ),
            ),
          ),
        ),
      );
      cursor = r.end;
    }
    if (cursor < text.length) {
      spans.add(TextSpan(text: text.substring(cursor)));
    }
    return Text.rich(
      TextSpan(style: baseStyle, children: spans),
      textAlign: textAlign,
      maxLines: maxLines,
      overflow: overflow,
    );
  }
}

/// Unified Apple Liquid Glass Find Bar matching Kotlin `UnifiedFindBar` (`FindEngine.kt`).
/// Features amber/red semantic glow rim, inline tabular-nums `cur/total` badge, circular 40dp
/// Prev/Next/Close controls, swipe-down-to-dismiss, `numericOnly` page-jump mode, and haptics.
class UnifiedFindBar extends StatefulWidget {
  final TextEditingController? controller;
  final String query;
  final ValueChanged<String> onQueryChange;
  final int current;
  final int total;
  final VoidCallback onPrev;
  final VoidCallback onNext;
  final VoidCallback onClose;
  final String placeholder;
  final bool numericOnly;
  final bool swipeDownToDismiss;

  const UnifiedFindBar({
    super.key,
    this.controller,
    required this.query,
    required this.onQueryChange,
    required this.current,
    required this.total,
    required this.onPrev,
    required this.onNext,
    required this.onClose,
    this.placeholder = 'Find…',
    this.numericOnly = false,
    this.swipeDownToDismiss = true,
  });

  @override
  State<UnifiedFindBar> createState() => _UnifiedFindBarState();
}

class _UnifiedFindBarState extends State<UnifiedFindBar> {
  late final TextEditingController _ctrl;
  late final bool _ownsCtrl;
  final FocusNode _focusNode = FocusNode();

  @override
  void initState() {
    super.initState();
    _ownsCtrl = widget.controller == null;
    _ctrl = widget.controller ?? TextEditingController(text: widget.query);
    AurexHaptics.windowOpen();
    Future<void>.delayed(const Duration(milliseconds: 65), () {
      if (mounted) _focusNode.requestFocus();
    });
  }

  @override
  void didUpdateWidget(covariant UnifiedFindBar oldWidget) {
    super.didUpdateWidget(oldWidget);
    if (widget.query != _ctrl.text) {
      _ctrl.value = TextEditingValue(
        text: widget.query,
        selection: TextSelection.collapsed(offset: widget.query.length),
      );
    }
  }

  @override
  void dispose() {
    AurexHaptics.windowClose();
    _focusNode.dispose();
    if (_ownsCtrl) _ctrl.dispose();
    super.dispose();
  }

  @override
  Widget build(BuildContext context) {
    final p = AurexPalette.of(context);
    final scope = AurexGlassScope.of(context);
    final dark = p.dark;
    final pal = FindGlowPalette.of(dark);
    final q = _ctrl.text;
    final hasMatches = !widget.numericOnly && q.isNotEmpty && widget.total > 0;
    final noMatches = !widget.numericOnly && q.isNotEmpty && widget.total <= 0;
    final accentTint = hasMatches
        ? pal.badgeFg
        : (noMatches ? pal.noMatchFg : scope.accent);
    final pillRim = hasMatches
        ? pal.badgeRim
        : (noMatches ? pal.noMatchFg.withValues(alpha: 0.55) : scope.accent.withValues(alpha: 0.50));
    final btnBg = p.textPrimary.withValues(alpha: dark ? 0.11 : 0.08);
    final btnRim = p.textPrimary.withValues(alpha: dark ? 0.14 : 0.10);

    Widget bar = GlassSurface(
      radius: 28,
      variant: GlassVariant.liquid,
      padding: const EdgeInsets.all(6),
      child: Row(
        children: [
          Expanded(
            child: Container(
              height: 42,
              padding: const EdgeInsets.only(left: 11, right: 10),
              decoration: BoxDecoration(
                color: dark ? const Color(0x660B0F1A) : const Color(0x140F172A),
                borderRadius: BorderRadius.circular(21),
                border: Border.all(color: pillRim, width: 1.15),
              ),
              child: Row(
                children: [
                  AppleIcon(AppleIcons.search, size: 16, color: accentTint),
                  const SizedBox(width: 7),
                  Expanded(
                    child: TextField(
                      controller: _ctrl,
                      focusNode: _focusNode,
                      maxLines: 1,
                      keyboardType: widget.numericOnly ? TextInputType.number : TextInputType.text,
                      inputFormatters: widget.numericOnly
                          ? [FilteringTextInputFormatter.digitsOnly, LengthLimitingTextInputFormatter(5)]
                          : null,
                      textInputAction: TextInputAction.search,
                      cursorColor: accentTint,
                      style: TextStyle(color: p.textPrimary, fontSize: 14.5, fontWeight: FontWeight.w500),
                      decoration: InputDecoration(
                        hintText: widget.placeholder,
                        hintStyle: TextStyle(color: p.textTertiary, fontSize: 14.5),
                        border: InputBorder.none,
                        isDense: true,
                        contentPadding: EdgeInsets.zero,
                      ),
                      onChanged: widget.onQueryChange,
                      onSubmitted: (_) {
                        if (hasMatches) {
                          AurexHaptics.tick();
                          widget.onNext();
                        }
                      },
                    ),
                  ),
                  if (hasMatches || noMatches) ...[
                    const SizedBox(width: 6),
                    Text.rich(
                      TextSpan(
                        children: hasMatches
                            ? [
                                TextSpan(
                                  text: '${widget.current.clamp(1, widget.total)}',
                                  style: TextStyle(
                                    color: pal.badgeFg,
                                    fontWeight: FontWeight.w700,
                                    fontSize: 12.5,
                                    fontFeatures: const [FontFeature.tabularFigures()],
                                  ),
                                ),
                                TextSpan(
                                  text: '/${widget.total}',
                                  style: TextStyle(
                                    color: p.textSecondary,
                                    fontWeight: FontWeight.w500,
                                    fontSize: 12,
                                    fontFeatures: const [FontFeature.tabularFigures()],
                                  ),
                                ),
                              ]
                            : [
                                TextSpan(
                                  text: '0/0',
                                  style: TextStyle(
                                    color: pal.noMatchFg,
                                    fontWeight: FontWeight.w600,
                                    fontSize: 12,
                                    fontFeatures: const [FontFeature.tabularFigures()],
                                  ),
                                ),
                              ],
                      ),
                      maxLines: 1,
                    ),
                  ],
                ],
              ),
            ),
          ),
          if (!widget.numericOnly) ...[
            const SizedBox(width: 5),
            Container(
              width: 40,
              height: 40,
              decoration: BoxDecoration(
                color: btnBg,
                shape: BoxShape.circle,
                border: Border.all(color: btnRim, width: 0.75),
              ),
              child: GlassIconButton(
                icon: AppleIcons.chevronUp,
                semanticLabel: 'Previous match',
                size: 40,
                iconSize: 18,
                filled: false,
                enabled: hasMatches,
                tint: hasMatches ? p.textPrimary : p.textTertiary,
                onTap: () {
                  AurexHaptics.tick();
                  widget.onPrev();
                },
              ),
            ),
            const SizedBox(width: 5),
            Container(
              width: 40,
              height: 40,
              decoration: BoxDecoration(
                color: btnBg,
                shape: BoxShape.circle,
                border: Border.all(color: btnRim, width: 0.75),
              ),
              child: GlassIconButton(
                icon: AppleIcons.chevronDown,
                semanticLabel: 'Next match',
                size: 40,
                iconSize: 18,
                filled: false,
                enabled: hasMatches,
                tint: hasMatches ? p.textPrimary : p.textTertiary,
                onTap: () {
                  AurexHaptics.tick();
                  widget.onNext();
                },
              ),
            ),
          ],
          const SizedBox(width: 5),
          Container(
            width: 40,
            height: 40,
            decoration: BoxDecoration(
              color: accentTint.withValues(alpha: dark ? 0.18 : 0.13),
              shape: BoxShape.circle,
              border: Border.all(color: accentTint.withValues(alpha: 0.34), width: 0.85),
            ),
            child: GlassIconButton(
              icon: AppleIcons.close,
              semanticLabel: 'Close find',
              size: 40,
              iconSize: 18,
              filled: false,
              tint: accentTint,
              onTap: widget.onClose,
            ),
          ),
        ],
      ),
    );

    if (widget.swipeDownToDismiss) {
      bar = LiquidWindowDrag(
        maxPullDp: 38,
        dismissDir: LiquidDismissDir.down,
        dismissThresholdDp: 48,
        onDismiss: widget.onClose,
        child: bar,
      );
    }

    return bar;
  }
}

/// Pure-Dart zero-DOM-mutation Glow Find Engine for WebViews matching Kotlin `WebGlowFind`.
class WebGlowFindEngine {
  static const String engineJs = r'''(function(){
if(window.__axFind)return;
var CSS_ID='__ax_find_css',LAY_ID='__ax_find_glow_layer';
var state={q:'',ranges:[],idx:-1,dark:false,raf:0,bound:false};
function isDarkBg(){
  try{
    var el=document.body||document.documentElement;
    var bg=getComputedStyle(el).backgroundColor||'';
    var m=bg.match(/rgba?\((\d+),\s*(\d+),\s*(\d+)(?:,\s*([\d.]+))?/);
    if(m&&(m[4]===undefined||parseFloat(m[4])>0.2)){
      var lum=0.299*+m[1]+0.587*+m[2]+0.114*+m[3];
      return lum<130;
    }
  }catch(e){}
  return !!state.dark;
}
function ensureStyle(){
  var d=isDarkBg();
  var st=document.getElementById(CSS_ID);
  if(!st){st=document.createElement('style');st.id=CSS_ID;(document.head||document.documentElement).appendChild(st);}
  st.textContent=
    '::highlight(ax-find-all){background-color:'+(d?'rgba(255,214,10,0.34)':'rgba(255,204,0,0.42)')+';color:'+(d?'#FFF8D6':'#141824')+';}'+
    '::highlight(ax-find-cur){background-color:'+(d?'#FF9F0A':'#FF7A00')+';color:'+(d?'#0A0D14':'#FFFFFF')+';}'+
    '#'+LAY_ID+'{position:fixed;inset:0;pointer-events:none;z-index:2147483645;overflow:hidden;}'+
    '.__ax_fg{position:fixed;border-radius:5px;pointer-events:none;box-sizing:border-box;transition:opacity .12s ease;}'+
    '.__ax_fg_all{background:'+(d?'rgba(255,214,10,0.16)':'rgba(255,204,0,0.18)')+';border:1px solid '+(d?'rgba(255,214,10,0.55)':'rgba(245,158,11,0.58)')+';box-shadow:0 0 8px 1px '+(d?'rgba(255,214,10,0.34)':'rgba(255,184,0,0.30)')+';}'+
    '.__ax_fg_cur{background:'+(d?'rgba(255,159,10,0.22)':'rgba(255,122,0,0.18)')+';border:1.5px solid '+(d?'#FFE57F':'#FF5500')+';box-shadow:0 0 0 2px '+(d?'rgba(255,159,10,0.75)':'rgba(255,122,0,0.68)')+',0 0 14px 4px '+(d?'rgba(255,159,10,0.62)':'rgba(255,122,0,0.48)')+',0 0 28px 8px '+(d?'rgba(255,159,10,0.28)':'rgba(255,122,0,0.22)')+';animation:__axFindPulse 1.6s ease-in-out infinite;}'+
    '@keyframes __axFindPulse{0%,100%{transform:scale(1);opacity:1}50%{transform:scale(1.035);opacity:.88}}';
}
function ensureLayer(){
  var lay=document.getElementById(LAY_ID);
  if(!lay){lay=document.createElement('div');lay.id=LAY_ID;(document.body||document.documentElement).appendChild(lay);}
  return lay;
}
function paintGlow(){
  state.raf=0;
  var lay=document.getElementById(LAY_ID);
  if(!state.ranges.length){if(lay)lay.textContent='';return;}
  if(!lay)lay=ensureLayer();
  var frag=document.createDocumentFragment();
  var vh=window.innerHeight||800,vw=window.innerWidth||400,drawn=0;
  function addRects(rg,isCur){
    try{
      var rs=rg.getClientRects();
      for(var j=0;j<rs.length;j++){
        var r=rs[j];
        if(r.width<1||r.height<1||r.bottom<-20||r.top>vh+20||r.right<-20||r.left>vw+20)continue;
        var d=document.createElement('div');
        d.className=isCur?'__ax_fg __ax_fg_cur':'__ax_fg __ax_fg_all';
        d.style.left=(r.left-2)+'px';
        d.style.top=(r.top-1)+'px';
        d.style.width=(r.width+4)+'px';
        d.style.height=(r.height+2)+'px';
        frag.appendChild(d);
        drawn++;
        if(!isCur&&drawn>80)break;
      }
    }catch(e){}
  }
  for(var i=0;i<state.ranges.length&&drawn<=80;i++){
    if(i===state.idx)continue;
    addRects(state.ranges[i],false);
  }
  if(state.idx>=0&&state.idx<state.ranges.length)addRects(state.ranges[state.idx],true);
  lay.textContent='';
  lay.appendChild(frag);
}
function schedPaint(){if(!state.raf)state.raf=requestAnimationFrame(paintGlow);}
function bindEvents(){
  if(state.bound)return;
  state.bound=true;
  window.addEventListener('scroll',schedPaint,{passive:true,capture:true});
  window.addEventListener('resize',schedPaint,{passive:true});
}
function unbindEvents(){
  if(!state.bound)return;
  state.bound=false;
  window.removeEventListener('scroll',schedPaint,true);
  window.removeEventListener('resize',schedPaint);
  if(state.raf){cancelAnimationFrame(state.raf);state.raf=0;}
}
function applyHighlights(){
  if(typeof CSS!=='undefined'&&CSS.highlights&&typeof Highlight!=='undefined'){
    CSS.highlights.delete('ax-find-all');
    CSS.highlights.delete('ax-find-cur');
    if(state.ranges.length){
      var others=[];
      for(var i=0;i<state.ranges.length;i++)if(i!==state.idx)others.push(state.ranges[i]);
      if(others.length)CSS.highlights.set('ax-find-all',new Highlight(...others));
      if(state.idx>=0&&state.idx<state.ranges.length)CSS.highlights.set('ax-find-cur',new Highlight(state.ranges[state.idx]));
    }
  }
  schedPaint();
}
function scrollCurIntoView(){
  if(state.idx<0||state.idx>=state.ranges.length)return;
  try{
    var rg=state.ranges[state.idx];
    var rect=rg.getBoundingClientRect();
    if(rect&&(rect.width>0||rect.height>0)){
      var targetY=window.scrollY+rect.top-(window.innerHeight*0.42);
      window.scrollTo({top:Math.max(0,targetY),behavior:'smooth'});
    }else if(rg.startContainer&&rg.startContainer.parentElement){
      rg.startContainer.parentElement.scrollIntoView({behavior:'smooth',block:'center'});
    }
    setTimeout(schedPaint,180);
    setTimeout(schedPaint,420);
  }catch(e){}
}
function isVisibleNode(node){
  var el=node.parentElement;
  if(!el)return false;
  var tn=el.tagName;
  if(tn==='SCRIPT'||tn==='STYLE'||tn==='NOSCRIPT'||tn==='TEMPLATE'||tn==='TEXTAREA'||tn==='TITLE')return false;
  if(el.closest&&el.closest('#'+LAY_ID))return false;
  var cs=getComputedStyle(el);
  if(cs.display==='none'||cs.visibility==='hidden'||parseFloat(cs.opacity)===0)return false;
  return true;
}
function walkTextNodes(root,cb){
  if(!root)return;
  var tw=document.createTreeWalker(root,NodeFilter.SHOW_TEXT|NodeFilter.SHOW_ELEMENT,null);
  var node;
  while((node=tw.nextNode())){
    if(state.ranges.length>=600)return;
    if(node.nodeType===3){
      cb(node);
    }else if(node.nodeType===1&&node.shadowRoot){
      walkTextNodes(node.shadowRoot,cb);
    }
  }
}
function isWordCh(ch){return /[A-Za-z0-9_]/.test(ch||'');}
window.__axFind={
  find:function(q,darkHint,opts){
    state.dark=!!darkHint;
    state.q=q||'';
    state.ranges=[];
    state.idx=-1;
    opts=opts||{};
    var caseSensitive=!!opts.caseSensitive;
    var wholeWord=!!opts.wholeWord;
    var useRegex=!!opts.useRegex;
    if(!state.q.trim()){this.clear();return '0|0';}
    ensureStyle();
    ensureLayer();
    bindEvents();
    var root=document.body||document.documentElement;
    if(!root)return '0|0';
    var re=null;
    if(useRegex){
      try{
        var pat=wholeWord?('\\b(?:'+state.q+')\\b'):state.q;
        re=new RegExp(pat,caseSensitive?'g':'gi');
      }catch(e){return '0|0';}
    }
    var needle=caseSensitive?state.q:state.q.toLowerCase(),nLen=needle.length;
    walkTextNodes(root,function(node){
      var v=node.nodeValue;
      if(!v||(!useRegex&&v.length<nLen))return;
      if(!isVisibleNode(node))return;
      if(useRegex&&re){
        re.lastIndex=0;
        var m;
        while(state.ranges.length<600&&(m=re.exec(v))!==null){
          if(m[0].length===0){re.lastIndex++;continue;}
          try{
            var rg=document.createRange();
            rg.setStart(node,m.index);
            rg.setEnd(node,m.index+m[0].length);
            var rc=rg.getBoundingClientRect();
            if(rc&&(rc.width>0||rc.height>0))state.ranges.push(rg);
          }catch(e){}
        }
        return;
      }
      var hay=caseSensitive?v:v.toLowerCase();
      if(hay.indexOf(needle)<0)return;
      var pos=0;
      while(state.ranges.length<600){
        var hit=hay.indexOf(needle,pos);
        if(hit<0)break;
        var end=hit+nLen;
        var ok=true;
        if(wholeWord){
          var beforeOk=hit===0||!isWordCh(v.charAt(hit-1));
          var afterOk=end>=v.length||!isWordCh(v.charAt(end));
          ok=beforeOk&&afterOk;
        }
        if(ok){
          try{
            var rg2=document.createRange();
            rg2.setStart(node,hit);
            rg2.setEnd(node,end);
            var rc2=rg2.getBoundingClientRect();
            if(rc2&&(rc2.width>0||rc2.height>0))state.ranges.push(rg2);
          }catch(e){}
        }
        pos=end;
      }
    });
    if(state.ranges.length){
      state.idx=0;
      applyHighlights();
      scrollCurIntoView();
      return '1|'+state.ranges.length;
    }
    applyHighlights();
    return '0|0';
  },
  step:function(dir){
    var tot=state.ranges.length;
    if(!tot)return '0|0';
    state.idx=((state.idx+(dir>=0?1:-1))%tot+tot)%tot;
    applyHighlights();
    scrollCurIntoView();
    return (state.idx+1)+'|'+tot;
  },
  clear:function(){
    state.q='';state.ranges=[];state.idx=-1;
    unbindEvents();
    if(typeof CSS!=='undefined'&&CSS.highlights){
      CSS.highlights.delete('ax-find-all');
      CSS.highlights.delete('ax-find-cur');
    }
    var lay=document.getElementById(LAY_ID);
    if(lay)lay.remove();
    return '0|0';
  }
};
})();''';

  static ({int current, int total})? _parsePair(String raw) {
    var clean = raw.trim();
    if (clean.startsWith('"') && clean.endsWith('"') && clean.length >= 2) {
      clean = clean.substring(1, clean.length - 1);
    }
    final parts = clean.split('|');
    if (parts.length < 2) return null;
    final cur = int.tryParse(parts[0]);
    final tot = int.tryParse(parts[1]);
    if (cur == null || tot == null) return null;
    return (current: cur, total: tot);
  }

  static Future<({int current, int total})> find(
    AurexWebViewController wv,
    String query, {
    required bool dark,
    bool caseSensitive = false,
    bool wholeWord = false,
    bool useRegex = false,
  }) async {
    if (query.isEmpty) {
      await clear(wv);
      return (current: 0, total: 0);
    }
    final opts = jsonEncode({
      'caseSensitive': caseSensitive,
      'wholeWord': wholeWord,
      'useRegex': useRegex,
    });
    final js =
        '$engineJs;window.__axFind&&window.__axFind.find(${jsonEncode(query)},${dark ? "true" : "false"},$opts);';
    final raw = await wv.evaluateJs(js);
    final parsed = _parsePair(raw);
    if (parsed != null) return parsed;
    await wv.findAll(query);
    return (current: 0, total: 0);
  }

  static Future<({int current, int total})> step(
    AurexWebViewController wv, {
    required bool forward,
  }) async {
    final dir = forward ? 1 : -1;
    final raw = await wv.evaluateJs('window.__axFind?window.__axFind.step($dir):"0|0";');
    final parsed = _parsePair(raw);
    if (parsed != null) return parsed;
    await wv.findNext(forward);
    return (current: 0, total: 0);
  }

  static Future<void> clear(AurexWebViewController wv) async {
    await wv.evaluateJs('if(window.__axFind)window.__axFind.clear();');
    await wv.clearFind();
  }
}
