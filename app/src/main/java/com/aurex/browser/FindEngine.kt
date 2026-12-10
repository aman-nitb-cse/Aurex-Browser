package com.aurex.browser

import android.webkit.WebView
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.spring
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.text.BasicText
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.graphics.TransformOrigin
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.TextLayoutResult
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import kotlinx.coroutines.delay
import org.json.JSONObject

/**
 * Adaptive Light/Dark color palette for Aurex's Unified Find experience (Browser + Universal File Viewer):
 *  - All matches: luminous golden-amber pill with soft outer glow (high contrast on both dark & light).
 *  - Active/current match: vivid electric orange pill with radiant halo & crisp ink so it pops immediately.
 */
internal data class FindGlowColors(
    val matchFill: Color,
    val matchGlow: Color,
    val matchRim: Color,
    val matchFg: Color,
    val activeFill: Color,
    val activeGlowInner: Color,
    val activeGlowOuter: Color,
    val activeRim: Color,
    val activeFg: Color,
    val badgeBg: Color,
    val badgeRim: Color,
    val badgeFg: Color,
    val noMatchBg: Color,
    val noMatchFg: Color
)

private val FindTnum = TextStyle(fontFeatureSettings = "tnum")

internal object FindGlowPalette {
    val Dark = FindGlowColors(
        matchFill = Color(0x52FFD60A),
        matchGlow = Color(0x36FFD60A),
        matchRim = Color(0x88FFD60A),
        matchFg = Color(0xFFFFF8D6),
        activeFill = Color(0xFFFF9F0A),
        activeGlowInner = Color(0x70FF9F0A),
        activeGlowOuter = Color(0x33FF9F0A),
        activeRim = Color(0xFFFFE57F),
        activeFg = Color(0xFF0A0D14),
        badgeBg = Color(0x30FF9F0A),
        badgeRim = Color(0x66FF9F0A),
        badgeFg = Color(0xFFFFBD4A),
        noMatchBg = Color(0x2AFF453A),
        noMatchFg = Color(0xFFFF6961)
    )

    val Light = FindGlowColors(
        matchFill = Color(0x66FFCC00),
        matchGlow = Color(0x38FFB800),
        matchRim = Color(0x99F59E0B),
        matchFg = Color(0xFF141824),
        activeFill = Color(0xFFFF7A00),
        activeGlowInner = Color(0x5EFF7A00),
        activeGlowOuter = Color(0x28FF7A00),
        activeRim = Color(0xFFFF5500),
        activeFg = Color(0xFFFFFFFF),
        badgeBg = Color(0x22FF7A00),
        badgeRim = Color(0x55FF7A00),
        badgeFg = Color(0xFFD95B00),
        noMatchBg = Color(0x1EFF3B30),
        noMatchFg = Color(0xFFD70015)
    )

    fun of(dark: Boolean): FindGlowColors = if (dark) Dark else Light
}

/** Fast, case-insensitive range finder returning `[start, endExclusive)` pairs. */
internal fun findAllMatchRanges(text: String, query: String, limit: Int = 500): List<Pair<Int, Int>> {
    if (query.isEmpty() || text.isEmpty()) return emptyList()
    val out = ArrayList<Pair<Int, Int>>()
    var pos = 0
    val qLen = query.length
    val n = text.length
    while (pos < n && out.size < limit) {
        val hit = text.indexOf(query, pos, ignoreCase = true)
        if (hit < 0) break
        out.add(hit to (hit + qLen))
        pos = hit + qLen
    }
    return out
}

/**
 * Renders text with true multi-layer glowing highlight pills behind EVERY match and a brighter
 * radiant halo + border behind the CURRENT active match (`activeLocalIndex`).
 */
@Composable
internal fun GlowingFindText(
    text: AnnotatedString,
    query: String,
    activeLocalIndex: Int,
    dark: Boolean,
    style: TextStyle,
    modifier: Modifier = Modifier,
    softWrap: Boolean = true,
    maxLines: Int = Int.MAX_VALUE,
    overflow: TextOverflow = TextOverflow.Clip
) {
    val pal = FindGlowPalette.of(dark)
    val raw = text.text
    val ranges = remember(raw, query) {
        if (query.isBlank()) emptyList() else findAllMatchRanges(raw, query)
    }

    // Keep original glyph widths untouched (color-only SpanStyle) so layout & word-wrapping NEVER jitter!
    val styledText = remember(text, ranges, activeLocalIndex, dark) {
        if (ranges.isEmpty()) text
        else buildAnnotatedString {
            append(text)
            ranges.forEachIndexed { idx, (s, e) ->
                val isCur = idx == activeLocalIndex
                addStyle(
                    SpanStyle(color = if (isCur) pal.activeFg else pal.matchFg),
                    s,
                    e
                )
            }
        }
    }

    var layoutRef by remember { mutableStateOf<TextLayoutResult?>(null) }

    BasicText(
        text = styledText,
        style = style,
        softWrap = softWrap,
        maxLines = maxLines,
        overflow = overflow,
        onTextLayout = { layoutRef = it },
        modifier = modifier.drawBehind {
            val lr = layoutRef ?: return@drawBehind
            if (ranges.isEmpty()) return@drawBehind
            val layoutStr = lr.layoutInput.text.text
            if (layoutStr != raw) return@drawBehind
            val maxOff = (layoutStr.length - 1).coerceAtLeast(0)
            val padX = 1.dp.toPx()
            val padY = 0.5.dp.toPx()
            val cr = CornerRadius(4.dp.toPx())
            val glowInnerSpread = 2.dp.toPx()
            val glowOuterSpread = 4.dp.toPx()
            val passiveGlowSpread = 1.dp.toPx()
            val isJustified = style.textAlign == TextAlign.Justify
            val layoutWidthF = lr.size.width.toFloat()

            ranges.forEachIndexed { idx, (startRaw, endRaw) ->
                if (startRaw > maxOff || endRaw <= startRaw) return@forEachIndexed
                val start = startRaw.coerceIn(0, maxOff)
                val endInc = (endRaw - 1).coerceIn(start, maxOff)
                val isCur = idx == activeLocalIndex
                val firstLine = lr.getLineForOffset(start)
                val lastLine = lr.getLineForOffset(endInc)

                for (line in firstLine..lastLine) {
                    val lineStart = lr.getLineStart(line).coerceIn(0, maxOff)
                    val lineEndExc = lr.getLineEnd(line, visibleEnd = true).coerceIn(lineStart + 1, layoutStr.length)
                    val segStart = if (line == firstLine) start else lineStart
                    val segEndInc = (if (line == lastLine) endInc else (lineEndExc - 1)).coerceIn(segStart, maxOff)

                    // Self-calibrating Justify compensation:
                    // Android StaticLayout stretches justified lines to `lr.size.width`, whereas
                    // `getBoundingBox()` & `getLineRight()` both report the UNJUSTIFIED width.
                    // Computing `slack = lr.size.width - getBoundingBox(lastVis).right` auto-calibrates
                    // on every Android version (0 if future OS includes justify, exact slack otherwise!).
                    var shiftStart = 0f
                    var shiftEnd = 0f
                    if (isJustified && line < lr.lineCount - 1) {
                        val lastCh = layoutStr[lineEndExc - 1]
                        val endsHardBreak = lastCh == '\n' || lastCh == '\r'
                        if (!endsHardBreak) {
                            var lastVis = (lineEndExc - 1).coerceIn(lineStart, maxOff)
                            while (lastVis > lineStart && layoutStr[lastVis].isWhitespace()) lastVis--
                            val measuredRight = lr.getBoundingBox(lastVis).right
                            val slack = layoutWidthF - measuredRight
                            if (slack > 1.5f) {
                                var totalSpaces = 0
                                var spacesBeforeStart = 0
                                var spacesUpToEnd = 0
                                for (k in lineStart..lastVis) {
                                    val ch = layoutStr[k]
                                    if (ch == ' ' || ch == '\u00A0') {
                                        totalSpaces++
                                        if (k < segStart) spacesBeforeStart++
                                        if (k <= segEndInc) spacesUpToEnd++
                                    }
                                }
                                if (totalSpaces > 0) {
                                    val perSpace = slack / totalSpaces.toFloat()
                                    shiftStart = spacesBeforeStart * perSpace
                                    shiftEnd = spacesUpToEnd * perSpace
                                }
                            }
                        }
                    }

                    val b1 = lr.getBoundingBox(segStart)
                    val b2 = lr.getBoundingBox(segEndInc)
                    val left = minOf(b1.left + shiftStart, b2.left + shiftEnd) - padX
                    val right = maxOf(b1.right + shiftStart, b2.right + shiftEnd) + padX
                    val top = minOf(b1.top, b2.top) - padY
                    val bottom = maxOf(b1.bottom, b2.bottom) + padY
                    val w = (right - left).coerceAtLeast(2f)
                    val h = (bottom - top).coerceAtLeast(2f)

                    if (isCur) {
                        drawRoundRect(
                            color = pal.activeGlowOuter,
                            topLeft = Offset(left - glowOuterSpread, top - glowOuterSpread * 0.65f),
                            size = Size(w + glowOuterSpread * 2f, h + glowOuterSpread * 1.3f),
                            cornerRadius = CornerRadius(cr.x + glowOuterSpread * 0.55f)
                        )
                        drawRoundRect(
                            color = pal.activeGlowInner,
                            topLeft = Offset(left - glowInnerSpread, top - glowInnerSpread * 0.55f),
                            size = Size(w + glowInnerSpread * 2f, h + glowInnerSpread * 1.1f),
                            cornerRadius = CornerRadius(cr.x + glowInnerSpread * 0.45f)
                        )
                        drawRoundRect(
                            color = pal.activeFill,
                            topLeft = Offset(left, top),
                            size = Size(w, h),
                            cornerRadius = cr
                        )
                        drawRoundRect(
                            color = pal.activeRim,
                            topLeft = Offset(left, top),
                            size = Size(w, h),
                            cornerRadius = cr,
                            style = Stroke(width = 1.dp.toPx())
                        )
                    } else {
                        drawRoundRect(
                            color = pal.matchGlow,
                            topLeft = Offset(left - passiveGlowSpread, top - passiveGlowSpread * 0.5f),
                            size = Size(w + passiveGlowSpread * 2f, h + passiveGlowSpread),
                            cornerRadius = CornerRadius(cr.x + passiveGlowSpread * 0.4f)
                        )
                        drawRoundRect(
                            color = pal.matchFill,
                            topLeft = Offset(left, top),
                            size = Size(w, h),
                            cornerRadius = cr
                        )
                        drawRoundRect(
                            color = pal.matchRim,
                            topLeft = Offset(left, top),
                            size = Size(w, h),
                            cornerRadius = cr,
                            style = Stroke(width = 0.7.dp.toPx())
                        )
                    }
                }
            }
        }
    )
}

/**
 * Single unified bottom-anchored Apple Liquid Glass Find Sheet shared 1:1 between:
 *  - Main Browser WebView (`Ui.kt`)
 *  - Universal File Viewer (`FileViewerActivity.kt` — DOCX, DOC, PPT, PPTX, XLSX, CSV, Code, Text, HTML, MD, EPUB, Archive, PDF)
 *
 * Single-row thumb-friendly Liquid Glass capsule:
 *  - `[ 🔍  query …  42/71 ]  ( ^ )  ( v )  ( × )`
 *  - Generous 40dp circular touch targets with crisp separation so buttons are effortless to press on any screen.
 */
@Composable
internal fun UnifiedFindBar(
    query: String,
    onQueryChange: (String) -> Unit,
    current: Int,
    total: Int,
    onPrev: () -> Unit,
    onNext: () -> Unit,
    onClose: () -> Unit,
    placeholder: String = "Find…",
    numericOnly: Boolean = false,
    swipeDownToDismiss: Boolean = true,
    modifier: Modifier = Modifier
) {
    val view = LocalView.current
    val style = LocalGlassStyle.current
    val dark = LocalPalette.current.dark
    val pal = FindGlowPalette.of(dark)
    val focusRequester = remember { FocusRequester() }

    DisposableEffect(Unit) {
        Haptics.fire(view, Hx.WINDOW_OPEN)
        onDispose { Haptics.fire(view, Hx.WINDOW_CLOSE) }
    }

    LaunchedEffect(Unit) {
        delay(65L)
        runCatching { focusRequester.requestFocus() }
    }

    val enter = remember { Animatable(if (PerfTier.low) 1f else 0f) }
    LaunchedEffect(Unit) {
        if (!PerfTier.low) enter.animateTo(1f, spring(dampingRatio = 0.82f, stiffness = 460f))
    }

    val hasMatches = !numericOnly && query.isNotEmpty() && total > 0
    val noMatches = !numericOnly && query.isNotEmpty() && total <= 0
    val accentTint = when {
        hasMatches -> pal.badgeFg
        noMatches -> pal.noMatchFg
        else -> style.accent
    }
    val pillRim = when {
        hasMatches -> pal.badgeRim
        noMatches -> pal.noMatchFg.copy(alpha = 0.55f)
        else -> style.accent.copy(alpha = 0.50f)
    }

    val dragMod = if (swipeDownToDismiss) {
        Modifier.liquidWindowDrag(
            maxPullDp = 38.dp,
            dismissDir = LiquidDismissDir.DOWN,
            dismissThresholdDp = 48.dp,
            onDismiss = onClose
        )
    } else Modifier

    Row(
        modifier
            .fillMaxWidth()
            .graphicsLayer {
                val e = enter.value
                alpha = e.coerceIn(0f, 1f)
                translationY = 22.dp.toPx() * (1f - e)
                val sc = 0.96f + 0.04f * e
                scaleX = sc; scaleY = sc
                transformOrigin = TransformOrigin(0.5f, 1f)
            }
            .then(dragMod)
            .liquidGlass(Capsule, 1.16f, reactive = false, blurProgress = { 1f })
            .border(
                0.85.dp,
                if (dark) Color.White.copy(alpha = 0.16f) else Color(0xFF0F172A).copy(alpha = 0.10f),
                Capsule
            )
            .padding(horizontal = 6.dp, vertical = 6.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(5.dp)
    ) {
        // Left: Glowing search input capsule with inline tabular match counter (`42/71` / `0/0`)
        Row(
            Modifier
                .weight(1f)
                .height(42.dp)
                .clip(Capsule)
                .background(if (dark) Color(0x660B0F1A) else Color(0x140F172A), Capsule)
                .border(1.15.dp, pillRim, Capsule)
                .padding(start = 11.dp, end = 10.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            Icon(
                AppleIcons.Search,
                null,
                tint = accentTint,
                modifier = Modifier.size(16.dp)
            )
            Spacer(Modifier.width(7.dp))
            Box(Modifier.weight(1f), contentAlignment = Alignment.CenterStart) {
                if (query.isEmpty()) {
                    Text(
                        placeholder,
                        color = TextTertiary,
                        fontSize = 14.5.sp,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis
                    )
                }
                BasicTextField(
                    value = query,
                    onValueChange = { next ->
                        onQueryChange(if (numericOnly) next.filter { it.isDigit() }.take(5) else next)
                    },
                    singleLine = true,
                    textStyle = TextStyle(color = TextPrimary, fontSize = 14.5.sp, fontWeight = FontWeight.Medium),
                    cursorBrush = SolidColor(accentTint),
                    keyboardOptions = KeyboardOptions(
                        keyboardType = if (numericOnly) KeyboardType.Number else KeyboardType.Text,
                        imeAction = ImeAction.Search
                    ),
                    keyboardActions = KeyboardActions(onSearch = {
                        if (hasMatches) {
                            Haptics.fire(view, Hx.TICK)
                            onNext()
                        }
                    }),
                    modifier = Modifier
                        .fillMaxWidth()
                        .focusRequester(focusRequester)
                )
            }
            if (hasMatches || noMatches) {
                Spacer(Modifier.width(6.dp))
                val countStr = buildAnnotatedString {
                    if (hasMatches) {
                        val shownCur = current.coerceIn(1, total)
                        pushStyle(SpanStyle(color = pal.badgeFg, fontWeight = FontWeight.Bold, fontSize = 12.5.sp))
                        append(shownCur.toString())
                        pop()
                        pushStyle(SpanStyle(color = TextSecondary, fontWeight = FontWeight.Medium, fontSize = 12.sp))
                        append("/$total")
                        pop()
                    } else {
                        pushStyle(SpanStyle(color = pal.noMatchFg, fontWeight = FontWeight.SemiBold, fontSize = 12.sp))
                        append("0/0")
                        pop()
                    }
                }
                BasicText(text = countStr, style = FindTnum, maxLines = 1)
            }
        }

        val btnBg = TextPrimary.copy(alpha = if (dark) 0.11f else 0.08f)
        val btnRim = TextPrimary.copy(alpha = if (dark) 0.14f else 0.10f)

        // Comfortable 40dp Prev (^) & Next (v) circular buttons
        if (!numericOnly) {
            Box(
                Modifier
                    .size(40.dp)
                    .clip(CircleShape)
                    .background(btnBg, CircleShape)
                    .border(0.75.dp, btnRim, CircleShape),
                contentAlignment = Alignment.Center
            ) {
                GlassIconButton(
                    AppleIcons.ChevronUp, "Previous match",
                    onClick = onPrev,
                    enabled = hasMatches,
                    tint = if (hasMatches) TextPrimary else TextTertiary,
                    size = 40.dp, iconSize = 18.dp, filled = false
                )
            }
            Box(
                Modifier
                    .size(40.dp)
                    .clip(CircleShape)
                    .background(btnBg, CircleShape)
                    .border(0.75.dp, btnRim, CircleShape),
                contentAlignment = Alignment.Center
            ) {
                GlassIconButton(
                    AppleIcons.ChevronDown, "Next match",
                    onClick = onNext,
                    enabled = hasMatches,
                    tint = if (hasMatches) TextPrimary else TextTertiary,
                    size = 40.dp, iconSize = 18.dp, filled = false
                )
            }
        }

        // Comfortable 40dp Close (×) button with soft accent tint
        Box(
            Modifier
                .size(40.dp)
                .clip(CircleShape)
                .background(accentTint.copy(alpha = if (dark) 0.18f else 0.13f), CircleShape)
                .border(0.85.dp, accentTint.copy(alpha = 0.34f), CircleShape),
            contentAlignment = Alignment.Center
        ) {
            GlassIconButton(
                AppleIcons.Close, "Close find",
                onClick = onClose,
                tint = accentTint,
                size = 40.dp, iconSize = 18.dp, filled = false
            )
        }
    }
}

/**
 * Shared zero-DOM-mutation Glow Find Engine for WebViews (Browser pages + FileViewer HTML/Markdown/EPUB):
 *  - Uses CSS Custom Highlight API (`CSS.highlights`) for razor-sharp text contrast + a lightweight
 *    `position: fixed; pointer-events: none` Glow Layer that paints luminous glowing rounded pills
 *    behind ALL visible matches and a radiant pulsing glowing halo over the CURRENT active match!
 *  - Never modifies page DOM nodes (zero React/Vue/SPA breakage), scrolls active match smoothly to center.
 */
internal object WebGlowFind {
    private val ENGINE_JS = """
(function(){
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
window.__axFind={
  find:function(q,darkHint){
    state.dark=!!darkHint;
    state.q=q||'';
    state.ranges=[];
    state.idx=-1;
    if(!state.q.trim()){this.clear();return '0|0';}
    ensureStyle();
    ensureLayer();
    bindEvents();
    var needle=state.q.toLowerCase(),nLen=needle.length;
    var root=document.body||document.documentElement;
    if(!root)return '0|0';
    var tw=document.createTreeWalker(root,NodeFilter.SHOW_TEXT,null);
    var node;
    while((node=tw.nextNode())&&state.ranges.length<600){
      var v=node.nodeValue;
      if(!v||v.length<nLen)continue;
      var low=v.toLowerCase();
      if(low.indexOf(needle)<0)continue;
      if(!isVisibleNode(node))continue;
      var pos=0;
      while(state.ranges.length<600){
        var hit=low.indexOf(needle,pos);
        if(hit<0)break;
        try{
          var rg=document.createRange();
          rg.setStart(node,hit);
          rg.setEnd(node,hit+nLen);
          var rc=rg.getBoundingClientRect();
          if(rc&&(rc.width>0||rc.height>0))state.ranges.push(rg);
        }catch(e){}
        pos=hit+nLen;
      }
    }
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
})();
""".trimIndent()

    private fun parsePair(raw: String?): Pair<Int, Int>? {
        val clean = raw?.trim()?.trim('"') ?: return null
        val parts = clean.split('|')
        if (parts.size != 2) return null
        val cur = parts[0].toIntOrNull() ?: return null
        val tot = parts[1].toIntOrNull() ?: return null
        return cur to tot
    }

    fun find(wv: WebView?, query: String, dark: Boolean, onResult: (current1Based: Int, total: Int) -> Unit) {
        if (wv == null) { onResult(0, 0); return }
        if (query.isBlank()) { clear(wv); onResult(0, 0); return }
        val js = "$ENGINE_JS;window.__axFind.find(${JSONObject.quote(query)},${if (dark) "true" else "false"});"
        runCatching {
            wv.evaluateJavascript(js) { res ->
                val p = parsePair(res)
                if (p != null) {
                    onResult(p.first, p.second)
                } else {
                    // Fallback to Chromium native Find on frames/documents where JS cannot run
                    runCatching { wv.findAllAsync(query) }
                }
            }
        }.onFailure {
            runCatching { wv.findAllAsync(query) }
        }
    }

    fun step(wv: WebView?, forward: Boolean, onResult: (current1Based: Int, total: Int) -> Unit) {
        if (wv == null) return
        val dir = if (forward) 1 else -1
        runCatching {
            wv.evaluateJavascript("window.__axFind?window.__axFind.step($dir):'FALLBACK'") { res ->
                val p = parsePair(res)
                if (p != null && p.second > 0) {
                    onResult(p.first, p.second)
                } else {
                    runCatching { wv.findNext(forward) }
                }
            }
        }.onFailure {
            runCatching { wv.findNext(forward) }
        }
    }

    fun clear(wv: WebView?) {
        if (wv == null) return
        runCatching { wv.evaluateJavascript("window.__axFind&&window.__axFind.clear();", null) }
        runCatching { wv.clearMatches() }
    }
}
