package com.aurex.browser

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.spring
import androidx.compose.animation.core.tween
import androidx.compose.animation.expandHorizontally
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.shrinkHorizontally
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.composed
import androidx.compose.ui.draw.drawWithContent
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp

/**
 * Tap + press-and-hold on one surface, with the same little press-in feel as [clickableHaptic].
 * Keeps its `pointerInput` node stable across selection changes (never cancels mid-drag!).
 */
fun Modifier.tapOrHold(
    onTap: () -> Unit,
    onHold: () -> Unit,
    tapKind: Hx = Hx.TAP,
    holdEnabled: Boolean = true
): Modifier = composed {
    val view = LocalView.current
    val tap by rememberUpdatedState(onTap)
    val hold by rememberUpdatedState(onHold)
    val kindNow by rememberUpdatedState(tapKind)
    var pressed by remember { mutableStateOf(false) }
    val scState = animateFloatAsState(
        if (pressed) 0.985f else 1f,
        spring(dampingRatio = 0.65f, stiffness = 1200f),
        label = "holdScale"
    )
    this
        .graphicsLayer { val s = scState.value; scaleX = s; scaleY = s }
        .pointerInput(holdEnabled) {
            detectTapGestures(
                onPress = {
                    pressed = true
                    try { tryAwaitRelease() } finally { pressed = false }
                },
                onLongPress = if (holdEnabled) ({ _: androidx.compose.ui.geometry.Offset ->
                    performHold(view)
                    hold()
                }) else null,
                onTap = {
                    Haptics.fire(view, kindNow)
                    tap()
                }
            )
        }
}

/**
 * Unified Apple-grade visual feedback for EVERY selectable vertical card across Aurex
 * (Bookmarks, History, Downloads, Tabs List, Quick Tab Tray, Continue Watching, Videos, Audio, Vault):
 *  - Subtle tactile spring pop when toggled selected/unselected during drag-select or tap
 *  - Smooth animated accent fill wash + crisp 1.5dp glowing selection ring
 */
fun Modifier.selectableCardHighlight(
    selected: Boolean,
    accent: Color,
    cornerRadius: Dp = VerticalCardRadius,
    drawBorder: Boolean = true
): Modifier = composed {
    val dark = LocalPalette.current.dark
    val selAState = animateFloatAsState(
        targetValue = if (selected) 1f else 0f,
        animationSpec = tween(140),
        label = "vCardSelA"
    )
    var everToggled by remember { mutableStateOf(false) }
    var lastSelected by remember { mutableStateOf(selected) }
    if (selected != lastSelected) {
        lastSelected = selected
        everToggled = true
    }
    val pop = if (everToggled && !PerfTier.low) remember { Animatable(1f) } else null
    if (pop != null) {
        LaunchedEffect(selected) {
            if (selected) {
                pop.snapTo(0.972f)
                pop.animateTo(1f, spring(dampingRatio = 0.64f, stiffness = 560f))
            } else {
                pop.snapTo(1.012f)
                pop.animateTo(1f, spring(dampingRatio = 0.74f, stiffness = 620f))
            }
        }
    }
    val fillAlpha = if (dark) 0.16f else 0.10f
    this
        .then(
            if (pop != null) {
                Modifier.graphicsLayer {
                    val sc = pop.value
                    if (sc != 1f) { scaleX = sc; scaleY = sc }
                }
            } else Modifier
        )
        .drawWithContent {
            drawContent()
            val sa = selAState.value.coerceIn(0f, 1f)
            if (sa > 0.005f) {
                val cr = CornerRadius(cornerRadius.toPx())
                drawRoundRect(accent.copy(alpha = fillAlpha * sa), cornerRadius = cr)
                if (drawBorder) {
                    drawRoundRect(
                        color = accent.copy(alpha = 0.78f * sa),
                        cornerRadius = cr,
                        style = Stroke(1.5.dp.toPx())
                    )
                }
            }
        }
}

/** Unified smooth animated `SelectDot` slot used identically across all vertical card rows. */
@Composable
fun SelectableDotSlot(
    selecting: Boolean,
    selected: Boolean,
    accent: Color,
    endSpace: Dp = 10.dp
) {
    AnimatedVisibility(
        visible = selecting,
        enter = fadeIn(tween(150)) + expandHorizontally(spring(dampingRatio = 0.85f, stiffness = 500f)),
        exit = fadeOut(tween(100)) + shrinkHorizontally(tween(150))
    ) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            SelectDot(selected, accent)
            if (endSpace > 0.dp) Spacer(Modifier.width(endSpace))
        }
    }
}

/** Round check mark shown at the start of a card while selecting. */
@Composable
fun SelectDot(selected: Boolean, accent: Color) {
    val fill by animateColorAsState(if (selected) accent else Color.Transparent, tween(180), label = "dotFill")
    val ring by animateColorAsState(if (selected) accent else TextTertiary, tween(180), label = "dotRing")
    val tickState = animateFloatAsState(
        if (selected) 1f else 0f, spring(dampingRatio = 0.55f, stiffness = 600f), label = "dotTick"
    )
    Box(
        Modifier
            .size(24.dp)
            .background(fill, CircleShape)
            .border(2.dp, ring, CircleShape),
        contentAlignment = Alignment.Center
    ) {
        Icon(
            AppleIcons.Check, null, tint = Color.White,
            modifier = Modifier.size(14.dp).graphicsLayer {
                val t = tickState.value
                scaleX = t; scaleY = t; alpha = t.coerceIn(0f, 1f)
            }
        )
    }
}
