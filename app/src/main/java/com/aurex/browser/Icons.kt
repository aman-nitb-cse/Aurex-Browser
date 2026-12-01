package com.aurex.browser

import androidx.compose.foundation.Canvas
import androidx.compose.ui.draw.drawWithCache
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.StrokeJoin
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.role
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import kotlin.math.min

enum class SafariGlyph {
    Back, Forward, Tabs, Download, More, Home, Lock, Search, Close, Share, Bookmark
}

/** Hand-drawn Safari-style glyphs: cached Path & Stroke per size (0 allocations per draw frame!). */
@Composable
fun SafariGlyph(
    glyph: SafariGlyph,
    modifier: Modifier = Modifier,
    size: Dp = 22.dp,
    tint: Color = TextPrimary,
    strokeWidth: Dp = 2.15.dp
) {
    Box(
        modifier
            .size(size)
            .drawWithCache {
                val s = min(this.size.width, this.size.height)
                val stroke = Stroke(width = strokeWidth.toPx(), cap = StrokeCap.Round, join = StrokeJoin.Round)
                fun p(vararg coords: Float): Path = Path().apply {
                    var i = 0
                    while (i + 1 < coords.size) {
                        if (i == 0) moveTo(coords[i] * s, coords[i + 1] * s)
                        else lineTo(coords[i] * s, coords[i + 1] * s)
                        i += 2
                    }
                }
                val paths: List<Path> = when (glyph) {
                    SafariGlyph.Back -> listOf(p(0.63f, 0.20f, 0.36f, 0.50f, 0.63f, 0.80f))
                    SafariGlyph.Forward -> listOf(p(0.37f, 0.20f, 0.64f, 0.50f, 0.37f, 0.80f))
                    SafariGlyph.Download -> listOf(
                        p(0.50f, 0.15f, 0.50f, 0.61f),
                        p(0.34f, 0.46f, 0.50f, 0.63f, 0.66f, 0.46f),
                        p(0.20f, 0.72f, 0.20f, 0.82f, 0.80f, 0.82f, 0.80f, 0.72f)
                    )
                    SafariGlyph.Home -> listOf(
                        p(0.18f, 0.48f, 0.50f, 0.18f, 0.82f, 0.48f),
                        p(0.27f, 0.44f, 0.27f, 0.82f, 0.73f, 0.82f, 0.73f, 0.44f)
                    )
                    SafariGlyph.Search -> listOf(p(0.62f, 0.62f, 0.82f, 0.82f))
                    SafariGlyph.Close -> listOf(
                        p(0.28f, 0.28f, 0.72f, 0.72f),
                        p(0.72f, 0.28f, 0.28f, 0.72f)
                    )
                    SafariGlyph.Share -> listOf(
                        p(0.50f, 0.72f, 0.50f, 0.20f),
                        p(0.34f, 0.35f, 0.50f, 0.19f, 0.66f, 0.35f),
                        p(0.24f, 0.46f, 0.24f, 0.82f, 0.76f, 0.82f, 0.76f, 0.46f)
                    )
                    SafariGlyph.Bookmark -> listOf(
                        p(0.30f, 0.16f, 0.70f, 0.16f, 0.70f, 0.84f, 0.50f, 0.66f, 0.30f, 0.84f, 0.30f, 0.16f)
                    )
                    else -> emptyList()
                }
                onDrawBehind {
                    when (glyph) {
                        SafariGlyph.Tabs -> drawRoundRect(
                            color = tint,
                            topLeft = Offset(0.11f * s, 0.20f * s),
                            size = Size(0.78f * s, 0.60f * s),
                            cornerRadius = CornerRadius(0.15f * s),
                            style = stroke
                        )
                        SafariGlyph.More -> {
                            val r = 0.065f * s
                            drawCircle(tint, radius = r, center = Offset(0.24f * s, 0.50f * s))
                            drawCircle(tint, radius = r, center = Offset(0.50f * s, 0.50f * s))
                            drawCircle(tint, radius = r, center = Offset(0.76f * s, 0.50f * s))
                        }
                        SafariGlyph.Lock -> {
                            drawRoundRect(
                                color = tint,
                                topLeft = Offset(0.24f * s, 0.44f * s),
                                size = Size(0.52f * s, 0.38f * s),
                                cornerRadius = CornerRadius(0.10f * s),
                                style = stroke
                            )
                            drawArc(
                                color = tint,
                                startAngle = 180f,
                                sweepAngle = 180f,
                                useCenter = false,
                                topLeft = Offset(0.32f * s, 0.16f * s),
                                size = Size(0.36f * s, 0.38f * s),
                                style = stroke
                            )
                        }
                        SafariGlyph.Search -> {
                            drawCircle(tint, radius = 0.24f * s, center = Offset(0.44f * s, 0.44f * s), style = stroke)
                            paths.forEach { drawPath(it, tint, style = stroke) }
                        }
                        else -> paths.forEach { drawPath(it, tint, style = stroke) }
                    }
                }
            }
    )
}

/** Safari-style glass button used across the chrome and panels. */
@Composable
fun SafariButton(
    glyph: SafariGlyph,
    contentDescription: String,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    size: Dp = 42.dp,
    glyphSize: Dp = 20.dp,
    enabled: Boolean = true,
    accent: Boolean = false,
    badge: String? = null,
    tint: Color? = null,
    onLongClick: (() -> Unit)? = null
) {
    val style = LocalGlassStyle.current
    val description = contentDescription
    Box(
        modifier
            .size(size)
            .semantics {
                this.contentDescription = description
                role = Role.Button
            },
        contentAlignment = Alignment.Center
    ) {
        val bg = if (accent) {
            Modifier.background(style.accent, CircleShape)
        } else {
            Modifier.glassTile(CircleShape, 0.13f)
        }
        GlowPress(
            onClick = onClick,
            onLongClick = onLongClick,
            modifier = Modifier.fillMaxSize().then(bg),
            shape = CircleShape,
            enabled = enabled
        ) {
            SafariGlyph(
                glyph,
                size = glyphSize,
                tint = if (accent) onAccent(style.accent) else (tint ?: TextPrimary),
                strokeWidth = if (size < 34.dp) 1.95.dp else 2.2.dp
            )
        }
        if (badge != null) {
            Box(
                Modifier
                    .align(Alignment.TopEnd)
                    .offset(x = 2.dp, y = (-2).dp)
                    .heightIn(min = 15.dp)
                    .widthIn(min = 15.dp)
                    .background(style.accent, Capsule)
                    .padding(horizontal = 4.dp),
                contentAlignment = Alignment.Center
            ) {
                Text(
                    badge, color = onAccent(style.accent), fontSize = 8.5.sp,
                    fontWeight = FontWeight.Bold, lineHeight = 10.sp
                )
            }
        }
    }
}

/**
 * The tab control is a rounded rectangle with the live tab count inside,
 * exactly like the reference the user asked for.
 */
@Composable
fun TabCounterButton(
    count: Int,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    size: Dp = 38.dp,
    tint: Color = TextPrimary,
    onLongClick: (() -> Unit)? = null
) {
    Box(
        modifier
            .size(size)
            .semantics {
                contentDescription = "Tabs, $count open"
                role = Role.Button
            },
        contentAlignment = Alignment.Center
    ) {
        GlowPress(
            onClick = onClick,
            modifier = Modifier.fillMaxSize().glassTile(CircleShape, 0.13f),
            shape = CircleShape,
            onLongClick = onLongClick
        ) {
            Box(contentAlignment = Alignment.Center) {
                Box(
                    Modifier
                        .size(size * 0.54f)
                        .drawWithCache {
                            val s = this.size.minDimension
                            val tl = Offset(0.06f * s, 0.13f * s)
                            val sz = Size(0.88f * s, 0.74f * s)
                            val cr = CornerRadius(0.20f * s)
                            val st = Stroke(
                                width = (if (size < 34.dp) 1.9f else 2.1f) * density,
                                cap = StrokeCap.Round,
                                join = StrokeJoin.Round
                            )
                            onDrawBehind {
                                drawRoundRect(color = tint, topLeft = tl, size = sz, cornerRadius = cr, style = st)
                            }
                        }
                )
                Text(
                    if (count > 99) "99+" else "$count",
                    color = tint,
                    fontSize = if (count > 9) (size.value * 0.19f).sp else (size.value * 0.22f).sp,
                    fontWeight = FontWeight.Bold,
                    lineHeight = (size.value * 0.22f).sp,
                    maxLines = 1
                )
            }
        }
    }
}

/**
 * Aurex logo mark used on the start page (and anywhere a small brand mark is needed).
 * Same artwork as the launcher icon, see [AurexLogo].
 */
@Composable
fun AurexMark(size: Dp = 44.dp, modifier: Modifier = Modifier) {
    AurexLogo(size, modifier)
}

/**
 * Menu (three dots) button, iOS 27 style: a glossy accent bubble with a light top-to-bottom gradient,
 * a thin specular rim, a soft accent glow under it and a rounder, slightly larger ellipsis.
 */
@Composable
fun MenuDotsButton(
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    size: Dp = 36.dp,
    onLongClick: (() -> Unit)? = null
) {
    val style = LocalGlassStyle.current
    Box(
        modifier
            .size(size)
            .semantics {
                contentDescription = "Menu"
                role = Role.Button
            },
        contentAlignment = Alignment.Center
    ) {
        GlowPress(
            onClick = onClick,
            modifier = Modifier
                .fillMaxSize()
                .tintedGlass(CircleShape, style.accent, swell = 0.09f),
            shape = CircleShape,
            onLongClick = onLongClick,
            glassBody = true
        ) {
            Canvas(Modifier.size(size * 0.52f)) {
                val s = this.size.minDimension
                val r = 0.095f * s
                listOf(0.20f, 0.50f, 0.80f).forEach { x ->
                    drawCircle(Color.White, radius = r, center = Offset(x * s, 0.5f * s))
                }
            }
        }
    }
}
