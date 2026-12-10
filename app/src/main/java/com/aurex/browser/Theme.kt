package com.aurex.browser

import android.app.Activity
import android.os.Build
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.input.pointer.changedToUpIgnoreConsumed
import androidx.compose.ui.input.pointer.changedToUp
import androidx.compose.ui.input.pointer.PointerInputChange
import androidx.compose.ui.input.pointer.PointerId
import androidx.compose.ui.input.pointer.PointerEventPass
import androidx.compose.ui.input.pointer.AwaitPointerEventScope
import androidx.compose.ui.draw.drawWithContent
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.role
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.onClick as semanticsOnClick
import android.view.View
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.spring
import androidx.compose.animation.core.tween
import androidx.compose.foundation.background
import androidx.compose.foundation.interaction.collectIsPressedAsState
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.clickable
import androidx.compose.foundation.border
import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxScope
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.navigationBars
import androidx.compose.foundation.layout.ime
import androidx.compose.ui.layout.layout
import androidx.compose.ui.unit.constrainHeight
import androidx.compose.ui.unit.constrainWidth
import androidx.compose.ui.unit.offset
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.ReadOnlyComposable
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.graphics.toArgb
import androidx.compose.ui.graphics.nativeCanvas
import androidx.compose.runtime.withFrameNanos
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.rememberCoroutineScope
import kotlin.math.sin
import kotlin.math.cos
import androidx.compose.runtime.compositionLocalOf
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.composed
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawWithCache
import androidx.compose.ui.draw.drawBehind
import androidx.compose.animation.animateColorAsState
import androidx.compose.ui.draw.shadow
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.drawOutline
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Shape
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.core.view.WindowCompat
import androidx.core.view.WindowInsetsCompat
import androidx.core.view.WindowInsetsControllerCompat
import androidx.core.view.ViewCompat

// ── Unified 120 FPS Apple Fluid Motion Tokens (0-alloc shared specs) ────────

object AurexMotion {
    val EaseApple = androidx.compose.animation.core.CubicBezierEasing(0.20f, 1.0f, 0.34f, 1.0f)
    val EaseExit = androidx.compose.animation.core.CubicBezierEasing(0.36f, 0.0f, 0.72f, 0.0f)
    /** Emphasized standard (240ms controls stagger, 360ms rotate morph, 180ms play/pause morph). */
    val EaseEmphasizedStd = androidx.compose.animation.core.CubicBezierEasing(0.2f, 0.0f, 0.0f, 1.0f)

    val SpringPress = spring<Float>(dampingRatio = 0.82f, stiffness = 1100f)
    val SpringRelease = spring<Float>(dampingRatio = 0.78f, stiffness = 680f)
    val SpringSnappy = spring<Float>(dampingRatio = 0.88f, stiffness = 720f)
    val SpringFluid = spring<Float>(dampingRatio = 0.86f, stiffness = 580f)
    val SpringBloom = spring<Float>(dampingRatio = 0.82f, stiffness = 620f)
    val SpringBouncy = spring<Float>(dampingRatio = 0.66f, stiffness = 560f)

    val SlideInSpring = spring<androidx.compose.ui.unit.IntOffset>(dampingRatio = 0.88f, stiffness = 640f)
    val SizeSpring = spring<androidx.compose.ui.unit.IntSize>(dampingRatio = 0.86f, stiffness = 600f)
}

// ── Aurex glass design tokens ────────────────────────────────────────────────

val Capsule = RoundedCornerShape(percent = 50)
// iOS 27: one concentric radius system (26 -> 16 -> 12) used by every surface.
val CardShape = RoundedCornerShape(26.dp)
val VerticalCardRadius = 20.dp
val VerticalCardShape = RoundedCornerShape(VerticalCardRadius)
val VerticalCardGap = 10.dp
val TileShape = RoundedCornerShape(16.dp)
val SmallShape = RoundedCornerShape(12.dp)

/** UI theme mode: 0 = Auto / system, 1 = Light, 2 = Dark (pure OLED black). */
object ThemeModes {
    const val AUTO = 0
    const val LIGHT = 1
    const val DARK = 2
}

/** Dark-website mode: 1 = Smart Auto-Dark ON, 2 = OFF. */
object DarkWebModes {
    const val ON = 1
    const val OFF = 2
}

data class AurexPalette(
    val dark: Boolean,
    val bg: Color,
    val bgTop: Color,
    val bgBottom: Color,
    val glass: Color,
    val textPrimary: Color,
    val textSecondary: Color,
    val textTertiary: Color,
    val surfaceVariant: Color,
    val good: Color,
    val warn: Color,
    val bad: Color,
    /** Status colours for TEXT / thin glyphs: the fill colours above are too pale on white. */
    val goodText: Color,
    val warnText: Color,
    val badText: Color,
    /** Dim layer behind dialogs and sheets (lighter in light mode, a black wash looks heavy there). */
    val scrimScale: Float
)

/** Exact Daybreak dynamic wallpaper tokens (light & dark). */
object DaybreakWall {
    val PureDarkBase = Color.Black
    val PureLightBase = Color(0xFFECEFF6)

    // Light
    val LightBase = Color(0xFFEDF0F7)
    val Light1 = Color(0xFFA8CBFF) // luminous sky blue, top-left
    val Light2 = Color(0xFFD1BCFF) // luminous soft lavender, right
    val Light3 = Color(0xFFFFC8B5) // warm soft peach, bottom

    // Dark
    val DarkBase = Color(0xFF0A0C16)
    val Dark1 = Color(0xFF1D2A78)  // indigo, top-left
    val Dark2 = Color(0xFF4A2370)  // purple, right
    val Dark3 = Color(0xFF14486E)  // deep teal-blue, bottom
}

val DarkPalette = AurexPalette(
    dark = true,
    bg = DaybreakWall.DarkBase,
    bgTop = DaybreakWall.DarkBase,
    bgBottom = DaybreakWall.DarkBase,
    glass = Color(0xFF202638),
    textPrimary = Color(0xFFF4F6FC),
    textSecondary = Color(0xFFE2E6F8).copy(alpha = 0.78f),
    textTertiary = Color(0xFFB8C0DC).copy(alpha = 0.74f),
    surfaceVariant = Color(0xFF24283C),
    good = Color(0xFF30D158),
    warn = Color(0xFFFF9F0A),
    bad = Color(0xFFFF453A),
    goodText = Color(0xFF3AE068),
    warnText = Color(0xFFFFB340),
    badText = Color(0xFFFF5A52),
    scrimScale = 1f
)

val LightPalette = AurexPalette(
    dark = false,
    bg = DaybreakWall.LightBase,
    bgTop = DaybreakWall.LightBase,
    bgBottom = DaybreakWall.LightBase,
    glass = Color(0xFFFFFFFF),
    textPrimary = Color(0xFF12141C),
    textSecondary = Color(0xFF202434).copy(alpha = 0.72f),
    textTertiary = Color(0xFF3C4664).copy(alpha = 0.72f),
    surfaceVariant = Color(0xFFE0E5F0),
    good = Color(0xFF34C759),
    warn = Color(0xFFFF9500),
    bad = Color(0xFFFF3B30),
    goodText = Color(0xFF1B7434),
    warnText = Color(0xFFA84B00),
    badText = Color(0xFFCE0014),
    scrimScale = 0.52f
)

val LocalPalette = staticCompositionLocalOf { DarkPalette }

val TextPrimary: Color
    @Composable @ReadOnlyComposable get() = LocalPalette.current.textPrimary

val TextSecondary: Color
    @Composable @ReadOnlyComposable get() = LocalPalette.current.textSecondary

val TextTertiary: Color
    @Composable @ReadOnlyComposable get() = LocalPalette.current.textTertiary

val Good: Color
    @Composable @ReadOnlyComposable get() = LocalPalette.current.good

val Warn: Color
    @Composable @ReadOnlyComposable get() = LocalPalette.current.warn

val Bad: Color
    @Composable @ReadOnlyComposable get() = LocalPalette.current.bad

/** Use these (not Good / Warn / Bad) when the colour is applied to text or small glyphs. */
val GoodText: Color
    @Composable @ReadOnlyComposable get() = LocalPalette.current.goodText

val WarnText: Color
    @Composable @ReadOnlyComposable get() = LocalPalette.current.warnText

val BadText: Color
    @Composable @ReadOnlyComposable get() = LocalPalette.current.badText

/** Dim layer behind modal surfaces. [alpha] is the dark-mode strength; light mode scales it down. */
@Composable
@ReadOnlyComposable
fun scrim(alpha: Float): Color =
    Color.Black.copy(alpha = (alpha * LocalPalette.current.scrimScale).coerceIn(0f, 1f))

data class GlassStyle(
    val accent: Color,
    val opacity: Float,
    val haptics: Boolean,
    val glow: Boolean,
    val dark: Boolean = true,
    val bgGlow: Float = 1.0f
)

val LocalGlassStyle = compositionLocalOf { GlassStyle(Color(0xFF0A84FF), 0.86f, true, true, true, 1.0f) }

/**
 * False while a floating window or full-screen panel is playing its exit collapse animation:
 * immediately detaches all child pointer modifiers so touches pass 100% straight through on Frame 0!
 */
val LocalWindowInteractive = compositionLocalOf { true }

fun onAccent(accent: Color): Color = Color.White

/** Apple Music red: every audio / music element uses this one hue (icon, tile, ring, label). */
val MusicRed = Color(0xFFFA2D48)

/** Unified Apple iOS 27 floating popover metrics (Menu, Download Quality, Player Options). */
val FloatingPopoverWidth = 232.dp
val FloatingPopoverMaxHeight = 356.dp
val FloatingPopoverShape = RoundedCornerShape(26.dp)
val FloatingPopoverMargin = 12.dp

/**
 * Device class, decided once at start-up. Low-end phones get cheaper glass (no elevation shadow,
 * fewer gradient passes) so scrolling and swiping stay at full frame rate.
 */
object PerfTier {
    const val TIER_LOW = 0
    const val TIER_BALANCED = 1
    const val TIER_HIGH = 2

    @Volatile
    var tier: Int = if (Build.VERSION.SDK_INT < 29) TIER_LOW else TIER_BALANCED
        private set

    /** User-toggled Reduced motion preference (lighter blur & crisp minimal motion). */
    var userReducedMotion by mutableStateOf(false)
        private set

    /** True when Android system "Remove animations" (ANIMATOR_DURATION_SCALE == 0) is active. */
    var systemReducedMotion by mutableStateOf(false)
        private set

    /** True when Android reports THERMAL_STATUS_MODERATE+ (reactive Compose state for instant GPU/shader cooldown). */
    var thermalWarm by mutableStateOf(false)
        private set

    /** True when OS Battery Saver / Power Saving mode is active on any OEM (One UI, HyperOS, Pixel, OxygenOS, ColorOS). */
    var powerSaveMode by mutableStateOf(false)
        private set

    @Volatile
    private var thermalRegistered: Boolean = false

    @Volatile
    private var powerReceiverRegistered: Boolean = false

    val reducedMotion: Boolean get() = userReducedMotion || systemReducedMotion
    val low: Boolean get() = tier == TIER_LOW || reducedMotion
    /** True on low-end hardware, reduced motion, OS Battery Saver, or thermally warm devices -> 0-FBO silky GPU path! */
    val lightGpu: Boolean get() = low || thermalWarm || powerSaveMode
    val balanced: Boolean get() = !low && tier == TIER_BALANCED
    val useAgsl: Boolean get() = !lightGpu && tier == TIER_HIGH &&
        Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU

    fun label(): String = when {
        userReducedMotion -> "Reduced"
        tier == TIER_LOW -> "Low-RAM"
        tier == TIER_BALANCED -> "Balanced"
        else -> "High"
    }

    fun applyReducedMotion(on: Boolean) {
        userReducedMotion = on
    }

    fun refreshSystemMotion(ctx: android.content.Context) {
        val scale = runCatching {
            android.provider.Settings.Global.getFloat(
                ctx.contentResolver,
                android.provider.Settings.Global.ANIMATOR_DURATION_SCALE,
                1f
            )
        }.getOrDefault(1f)
        systemReducedMotion = scale <= 0.01f
        powerSaveMode = runCatching {
            val pm = ctx.applicationContext.getSystemService(android.content.Context.POWER_SERVICE) as? android.os.PowerManager
            pm?.isPowerSaveMode == true
        }.getOrDefault(false)
    }

    /**
     * Automatic hardware + live OS thermal calibration:
     *  - TIER_LOW: 2-4 GB RAM devices, Android <= 9, <= 4 cores, or Android Go (`isLowRamDevice`)
     *  - TIER_BALANCED: 6 GB mid-range or Android 10-12 devices
     *  - TIER_HIGH: 8-16 GB Android 13+ devices (full AGSL Liquid Glass while thermally cool)
     */
    fun init(ctx: android.content.Context) {
        val app = ctx.applicationContext
        runCatching {
            val am = app.getSystemService(android.content.Context.ACTIVITY_SERVICE) as? android.app.ActivityManager ?: return@runCatching
            val info = android.app.ActivityManager.MemoryInfo()
            am.getMemoryInfo(info)
            val ramGb = info.totalMem / (1024f * 1024f * 1024f)
            val cores = Runtime.getRuntime().availableProcessors()
            val heapMb = am.memoryClass
            tier = when {
                am.isLowRamDevice || Build.VERSION.SDK_INT < 29 || ramGb < 4.35f || cores <= 4 || heapMb <= 192 -> TIER_LOW
                Build.VERSION.SDK_INT < Build.VERSION_CODES.TIRAMISU || ramGb < 6.2f || cores <= 6 || heapMb <= 256 -> TIER_BALANCED
                else -> TIER_HIGH
            }
        }
        refreshSystemMotion(app)
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q && !thermalRegistered) {
            thermalRegistered = true
            runCatching {
                val pm = app.getSystemService(android.content.Context.POWER_SERVICE) as? android.os.PowerManager ?: return@runCatching
                val main = android.os.Handler(android.os.Looper.getMainLooper())
                thermalWarm = pm.currentThermalStatus >= android.os.PowerManager.THERMAL_STATUS_MODERATE
                pm.addThermalStatusListener { status ->
                    val warm = status >= android.os.PowerManager.THERMAL_STATUS_MODERATE
                    main.post { thermalWarm = warm }
                }
            }
        }
        if (!powerReceiverRegistered) {
            powerReceiverRegistered = true
            runCatching {
                val main = android.os.Handler(android.os.Looper.getMainLooper())
                val rx = object : android.content.BroadcastReceiver() {
                    override fun onReceive(c: android.content.Context?, i: android.content.Intent?) {
                        val ps = runCatching {
                            val pm = app.getSystemService(android.content.Context.POWER_SERVICE) as? android.os.PowerManager
                            pm?.isPowerSaveMode == true
                        }.getOrDefault(false)
                        main.post { powerSaveMode = ps }
                    }
                }
                androidx.core.content.ContextCompat.registerReceiver(
                    app,
                    rx,
                    android.content.IntentFilter(android.os.PowerManager.ACTION_POWER_SAVE_MODE_CHANGED),
                    androidx.core.content.ContextCompat.RECEIVER_NOT_EXPORTED
                )
            }
        }
    }
}

fun performTap(view: View) = Haptics.fire(view, Hx.TAP)

/** One step / tick: slider positions, lens slots, reorder slots. */
fun performPress(view: View) = Haptics.fire(view, Hx.TICK)

fun performHold(view: View) = Haptics.fire(view, Hx.HOLD)

fun performToggle(view: View, on: Boolean) = Haptics.fire(view, if (on) Hx.TOGGLE_ON else Hx.TOGGLE_OFF)

fun performDragStart(view: View) = Haptics.fire(view, Hx.DRAG_START)

fun performThreshold(view: View) = Haptics.fire(view, Hx.THRESHOLD)

@Composable
fun AurexTheme(
    accent: Color,
    glass: Float,
    haptics: Boolean,
    glow: Boolean,
    mode: Int = ThemeModes.DARK,
    hapticLevel: Int = 3,
    bgGlow: Float = 1.0f,
    hideGesturePill: Boolean = true,
    manageSystemBars: Boolean = true,
    darkWindowBgArgb: Int? = 0xFF000000.toInt(),
    lightWindowBgArgb: Int? = 0xFFEDF0F7.toInt(),
    lightStatusBarOverride: Boolean? = null,
    content: @Composable () -> Unit
) {
    val hapticCtx = androidx.compose.ui.platform.LocalContext.current
    androidx.compose.runtime.remember { Haptics.init(hapticCtx) }
    val hapticView = androidx.compose.ui.platform.LocalView.current
    androidx.compose.runtime.SideEffect {
        Haptics.enabled = haptics && hapticLevel > 0
        Haptics.applyIntensity(hapticLevel)
        Haptics.attach(hapticView)
    }
    val systemDark = isSystemInDarkTheme()
    val dark = when (mode) {
        ThemeModes.LIGHT -> false
        ThemeModes.DARK -> true
        else -> systemDark
    }
    val palette = if (dark) DarkPalette else LightPalette
    // Apple system blue is fixed: matches original Aurex default across dark and light modes.
    val ink = if (dark) Color(0xFF0A84FF) else Color(0xFF007AFF)
    val baseTextStyle = remember(dark) {
        TextStyle(color = palette.textPrimary, fontSize = 15.sp, letterSpacing = (-0.24).sp)
    }
    val layoutDir = if (AppLang.isRtl(AppLang.ui)) {
        androidx.compose.ui.unit.LayoutDirection.Rtl
    } else {
        androidx.compose.ui.unit.LayoutDirection.Ltr
    }
    CompositionLocalProvider(
        LocalGlassStyle provides GlassStyle(ink, glass, haptics, glow, dark, bgGlow.coerceIn(0f, 1f)),
        LocalPalette provides palette,
        LocalTextStyle provides baseTextStyle,
        androidx.compose.ui.platform.LocalLayoutDirection provides layoutDir
    ) {
        if (manageSystemBars) {
            ApplySystemBars(
                dark = dark,
                hideGesturePill = hideGesturePill,
                windowBgArgb = if (dark) darkWindowBgArgb else lightWindowBgArgb,
                lightStatusBarOverride = lightStatusBarOverride
            )
        }
        content()
    }
}

/** Keeps status/navigation icons readable while the page draws edge to edge. */
/**
 * Universal multi-OS bottom navigation pill & system bar manager (Android 7–16, Pixel/AOSP,
 * Xiaomi HyperOS/MIUI, Samsung One UI, Oppo ColorOS, OnePlus OxygenOS, Vivo FuntouchOS, MagicOS):
 *  - Forces 100% transparent nav/status bars with `isNavigationBarContrastEnforced = false` so
 *    no OEM ROM ever draws a translucent gray/white rectangle behind the gesture pill.
 *  - Detects Gesture Navigation (bottom pill) vs 3-Button Navigation:
 *     * In Gesture Pill mode, `hideGesturePill = true` (used in immersive FileViewer) auto-hides the
 *       pill cleanly and re-hides it automatically if an OEM ROM or IME dismiss transiently reveals it.
 *     * In 3-Button Nav mode, system Back/Home/Recents buttons stay visible, transparent, and properly tinted.
 */
internal object SystemNavBarHelper {
    private const val TAG_WIN_BG = 0x5A3E7104
    @Volatile private var cachedOemGesture: Boolean? = null

    /**
     * Detects Gesture Navigation (bottom pill) vs 3-Button Navigation across EVERY Android OS:
     * Pixel/AOSP, Xiaomi HyperOS/MIUI (`force_fsg_nav_bar`), Samsung One UI (`navigation_bar_gesture_while_hidden`),
     * Oppo ColorOS / OnePlus OxygenOS (`hide_navigationbar_enable`), Vivo FuntouchOS/OriginOS (`navigation_gesture_on`),
     * Huawei EMUI / Honor MagicOS (`secure_gesture_navigation`), and live WindowInsets geometry (portrait + landscape).
     */
    fun isGestureNavigation(activity: Activity): Boolean {
        val rootInsets = ViewCompat.getRootWindowInsets(activity.window.decorView)
        if (rootInsets != null) {
            val gest = rootInsets.getInsetsIgnoringVisibility(WindowInsetsCompat.Type.systemGestures())
            val nav = rootInsets.getInsetsIgnoringVisibility(WindowInsetsCompat.Type.navigationBars())
            if (gest.left > 0 || gest.right > 0) return true
            val navEdge = maxOf(nav.bottom, nav.left, nav.right)
            if (navEdge <= 0) return true
            val navDp = navEdge / activity.resources.displayMetrics.density.coerceAtLeast(1f)
            if (navDp < 34f) return true
            if (navDp >= 38f) return false
        }
        cachedOemGesture?.let { return it }
        val cr = activity.contentResolver
        val detected = when {
            runCatching { android.provider.Settings.Global.getInt(cr, "force_fsg_nav_bar", 0) }.getOrDefault(0) == 1 -> true
            runCatching { android.provider.Settings.Global.getInt(cr, "navigation_bar_gesture_while_hidden", 0) }.getOrDefault(0) == 1 -> true
            runCatching { android.provider.Settings.Secure.getInt(cr, "hide_navigationbar_enable", 0) }.getOrDefault(0) in 2..3 -> true
            runCatching { android.provider.Settings.Secure.getInt(cr, "navigation_gesture_on", 0) }.getOrDefault(0) != 0 -> true
            runCatching { android.provider.Settings.Secure.getInt(cr, "secure_gesture_navigation", 0) }.getOrDefault(0) == 1 -> true
            else -> when (runCatching { android.provider.Settings.Secure.getInt(cr, "navigation_mode", -1) }.getOrDefault(-1)) {
                2 -> true
                0, 1 -> false
                else -> Build.VERSION.SDK_INT >= 29
            }
        }
        cachedOemGesture = detected
        return detected
    }

    fun apply(
        activity: Activity,
        dark: Boolean,
        hideGesturePill: Boolean = true,
        updateWindowBg: Boolean = true,
        windowBgArgb: Int? = null,
        lightStatusBarOverride: Boolean? = null
    ) {
        if (Build.VERSION.SDK_INT >= 26 && activity.isInPictureInPictureMode) return
        val window = activity.window ?: return
        val decor = window.decorView
        WindowCompat.setDecorFitsSystemWindows(window, false)
        @Suppress("DEPRECATION")
        run {
            window.statusBarColor = android.graphics.Color.TRANSPARENT
            window.navigationBarColor = android.graphics.Color.TRANSPARENT
            if (Build.VERSION.SDK_INT >= 29) {
                window.isStatusBarContrastEnforced = false
                window.isNavigationBarContrastEnforced = false
            }
            if (Build.VERSION.SDK_INT >= 30) {
                val lp = window.attributes
                if (lp.layoutInDisplayCutoutMode != android.view.WindowManager.LayoutParams.LAYOUT_IN_DISPLAY_CUTOUT_MODE_ALWAYS) {
                    lp.layoutInDisplayCutoutMode = android.view.WindowManager.LayoutParams.LAYOUT_IN_DISPLAY_CUTOUT_MODE_ALWAYS
                    window.attributes = lp
                }
            }
        }
        if (updateWindowBg) {
            val winBg = windowBgArgb ?: if (dark) 0xFF000000.toInt() else 0xFFEDF0F7.toInt()
            if (decor.getTag(TAG_WIN_BG) != winBg) {
                decor.setTag(TAG_WIN_BG, winBg)
                window.setBackgroundDrawable(android.graphics.drawable.ColorDrawable(winBg))
            }
        }
        val controller = WindowCompat.getInsetsController(window, decor)
        controller.isAppearanceLightStatusBars = lightStatusBarOverride ?: !dark
        controller.isAppearanceLightNavigationBars = !dark

        if (hideGesturePill && isGestureNavigation(activity)) {
            controller.systemBarsBehavior = WindowInsetsControllerCompat.BEHAVIOR_SHOW_TRANSIENT_BARS_BY_SWIPE
            controller.hide(WindowInsetsCompat.Type.navigationBars())
        }
    }
}

/**
 * Zero-recomposition ergonomic bottom clearance for floating toolbars & bottom docks:
 *  - Gesture pill hidden (`navBottom == 0dp`): reserves `16.dp` (+ bar margin -> ~21dp from bezel).
 *  - 3-Button Navigation or transient swipe-up (`navBottom > 16dp`): expands seamlessly to real nav height.
 *  - Reads WindowInsets strictly in the layout phase (0 recompositions during 120 FPS IME / swipe animations!).
 */
internal val ComfortNavBottomMin = 16.dp

internal fun Modifier.comfortableNavBarsPadding(minBottom: Dp = ComfortNavBottomMin): Modifier = composed {
    val navInsets = androidx.compose.foundation.layout.WindowInsets.navigationBars
    this.layout { measurable, constraints ->
        val left = navInsets.getLeft(this, layoutDirection).coerceAtLeast(0)
        val right = navInsets.getRight(this, layoutDirection).coerceAtLeast(0)
        val bottom = maxOf(navInsets.getBottom(this), minBottom.roundToPx()).coerceAtLeast(0)
        val hPad = left + right
        val placeable = measurable.measure(constraints.offset(-hPad, -bottom))
        val w = constraints.constrainWidth(placeable.width + hPad)
        val h = constraints.constrainHeight(placeable.height + bottom)
        layout(w, h) {
            placeable.place(left, 0)
        }
    }
}

internal fun Modifier.comfortableNavOrImePadding(minBottom: Dp = ComfortNavBottomMin): Modifier = composed {
    val navInsets = androidx.compose.foundation.layout.WindowInsets.navigationBars
    val imeInsets = androidx.compose.foundation.layout.WindowInsets.ime
    this.layout { measurable, constraints ->
        val left = navInsets.getLeft(this, layoutDirection).coerceAtLeast(0)
        val right = navInsets.getRight(this, layoutDirection).coerceAtLeast(0)
        val navB = navInsets.getBottom(this)
        val imeB = imeInsets.getBottom(this)
        val bottom = (if (imeB > navB) imeB else maxOf(navB, minBottom.roundToPx())).coerceAtLeast(0)
        val hPad = left + right
        val placeable = measurable.measure(constraints.offset(-hPad, -bottom))
        val w = constraints.constrainWidth(placeable.width + hPad)
        val h = constraints.constrainHeight(placeable.height + bottom)
        layout(w, h) {
            placeable.place(left, 0)
        }
    }
}

@Composable
fun ApplySystemBars(
    dark: Boolean,
    hideGesturePill: Boolean = true,
    windowBgArgb: Int? = if (dark) 0xFF000000.toInt() else 0xFFEDF0F7.toInt(),
    lightStatusBarOverride: Boolean? = null
) {
    val view = LocalView.current
    val density = androidx.compose.ui.platform.LocalDensity.current
    val navInsets = androidx.compose.foundation.layout.WindowInsets.navigationBars
    val imeInsets = androidx.compose.foundation.layout.WindowInsets.ime
    // Edge-triggered booleans via derivedStateOf: 0 recompositions across 30+ frames of 120 FPS IME animation!
    val navVisible by remember(density) { androidx.compose.runtime.derivedStateOf { navInsets.getBottom(density) > 0 } }
    val imeOpen by remember(density) { androidx.compose.runtime.derivedStateOf { imeInsets.getBottom(density) > 0 } }

    LaunchedEffect(dark, hideGesturePill, windowBgArgb, lightStatusBarOverride) {
        val activity = view.context as? Activity ?: return@LaunchedEffect
        SystemNavBarHelper.apply(
            activity = activity,
            dark = dark,
            hideGesturePill = hideGesturePill,
            updateWindowBg = windowBgArgb != null,
            windowBgArgb = windowBgArgb,
            lightStatusBarOverride = lightStatusBarOverride
        )
    }

    // Re-hide bottom gesture pill automatically 1.1s after transient swipe-up or IME close across every OEM ROM
    LaunchedEffect(hideGesturePill, navVisible, imeOpen, dark) {
        if (!hideGesturePill || imeOpen || !navVisible) return@LaunchedEffect
        val activity = view.context as? Activity ?: return@LaunchedEffect
        if (Build.VERSION.SDK_INT >= 26 && activity.isInPictureInPictureMode) return@LaunchedEffect
        if (!SystemNavBarHelper.isGestureNavigation(activity)) return@LaunchedEffect
        kotlinx.coroutines.delay(1100L)
        if (!activity.isFinishing && !activity.isDestroyed) {
            SystemNavBarHelper.apply(
                activity = activity,
                dark = dark,
                hideGesturePill = true,
                updateWindowBg = false,
                lightStatusBarOverride = lightStatusBarOverride
            )
        }
    }
}

private const val DAYBREAK_LOOP_MS = 14_000L

/**
 * Process-wide monotonic frame-delta clock for [AppBackground]:
 *  - Deduplicates VSync frames (`frameNanos <= prev`) so overlapping screens always run at exact 1x speed & stay 100% pixel-synced.
 *  - Ignores pause/background gaps (`dt > 100ms`) so returning from Android Recents / app switch resumes from the EXACT
 *    frozen snapshot phase with ZERO sudden jump!
 *  - Wraps seamlessly modulo 2π with pure integer harmonics for an invisible infinite loop.
 */
private object DaybreakClock {
    private const val TWO_PI = 2.0 * Math.PI
    private const val RAD_PER_NS = TWO_PI / (DAYBREAK_LOOP_MS * 1_000_000.0)
    private const val MAX_FRAME_GAP_NS = 100_000_000L
    private const val MAX_STEP_NS = 50_000_000L

    private var accumRad: Double = 0.0
    private var lastFrameNanos: Long = 0L

    val phaseState = mutableFloatStateOf(0f)

    private var lastEmitNanos: Long = 0L

    fun tick(frameNanos: Long, minEmitIntervalNs: Long = 0L) {
        val prev = lastFrameNanos
        if (prev == 0L) {
            lastFrameNanos = frameNanos
            lastEmitNanos = frameNanos
            return
        }
        if (frameNanos <= prev) return
        val dt = frameNanos - prev
        lastFrameNanos = frameNanos
        if (dt > MAX_FRAME_GAP_NS) {
            lastEmitNanos = frameNanos
            return
        }
        val clamped = if (dt > MAX_STEP_NS) MAX_STEP_NS else dt
        accumRad = (accumRad + clamped * RAD_PER_NS) % TWO_PI
        if (minEmitIntervalNs <= 0L || frameNanos - lastEmitNanos >= minEmitIntervalNs) {
            lastEmitNanos = frameNanos
            phaseState.floatValue = accumRad.toFloat()
        }
    }
}

private const val AGSL_DAYBREAK = """
uniform float2 uRes;
uniform float uPhase;
uniform float uStrength;
uniform float3 uBase;
uniform float3 uC1;
uniform float3 uC2;
uniform float3 uC3;

float glowField(float2 uv, float2 c, float2 r) {
    float2 d = (uv - c) / max(r, float2(0.001));
    float d2 = dot(d, d);
    float dist = sqrt(d2);
    float g = exp(-2.35 * d2);
    float cut = 1.0 - smoothstep(0.08, 1.32, dist);
    return g * cut;
}

half4 main(float2 fragCoord) {
    float2 uv = fragCoord / max(uRes, float2(1.0));
    float p = uPhase;
    float s1  = sin(p);
    float cs1 = cos(p);
    float s2  = sin(2.0 * p);
    float cs2 = cos(2.0 * p);
    float s1b  = sin(p + 2.0943951);
    float cs1b = cos(p + 2.0943951);
    float s1c  = sin(p + 4.1887902);
    float cs1c = cos(p + 4.1887902);

    // Subtle periodic liquid warp (pure integer harmonics in 2*pi -> 100% seamless loop, zero sudden jump!)
    float2 wuv = uv + float2(
        0.030 * sin(uv.y * 3.1415926 + p) + 0.014 * cos(uv.x * 3.1415926 - 2.0 * p),
        0.026 * cos(uv.x * 3.1415926 + p) + 0.012 * sin(uv.y * 3.1415926 + 2.0 * p)
    );

    float2 c3p = float2(0.42 + 0.22 * s1c, 0.92 + 0.10 * cs1c);
    float2 r3  = float2(0.76 + 0.07 * s2,  0.48 + 0.05 * s1);
    float w3   = glowField(wuv, c3p, r3) * uStrength;

    float2 c2p = float2(0.84 + 0.16 * cs1b, 0.30 + 0.16 * s1b);
    float2 r2  = float2(0.58 + 0.07 * cs1,  0.42 + 0.05 * s1b);
    float w2   = glowField(wuv, c2p, r2) * uStrength;

    float2 c1p = float2(0.20 + 0.20 * s1, 0.10 + 0.13 * cs1);
    float2 r1  = float2(0.64 + 0.07 * cs1b, 0.44 + 0.05 * cs2);
    float w1   = glowField(wuv, c1p, r1) * uStrength;

    // Linear-light blending eliminates muddy/tinted transition bands between glows.
    float3 lin = uBase * uBase;
    lin = mix(lin, uC3 * uC3, clamp(w3, 0.0, 1.0));
    lin = mix(lin, uC2 * uC2, clamp(w2, 0.0, 1.0));
    lin = mix(lin, uC1 * uC1, clamp(w1, 0.0, 1.0));
    float3 col = sqrt(max(lin, float3(0.0)));

    // Triangular Interleaved Gradient Noise dithering completely removes 8-bit OLED banding rings!
    float ign = fract(52.9829189 * fract(dot(fragCoord, float2(0.06711056, 0.00583715))));
    float tri = (ign < 0.5) ? (sqrt(2.0 * ign) - 1.0) : (1.0 - sqrt(2.0 * (1.0 - ign)));
    col = clamp(col + float3(tri * (1.20 / 255.0)), 0.0, 1.0);
    return half4(col, 1.0);
}
"""

private object DaybreakShaderPool {
    @Volatile private var failed = false

    fun createShader(): Any? {
        if (failed || Build.VERSION.SDK_INT < Build.VERSION_CODES.TIRAMISU) return null
        return try {
            android.graphics.RuntimeShader(AGSL_DAYBREAK)
        } catch (_: Throwable) {
            failed = true
            null
        }
    }

    fun drawAgsl(
        canvas: android.graphics.Canvas,
        shaderObj: Any,
        paint: android.graphics.Paint,
        w: Float,
        h: Float,
        phase: Float,
        strength: Float,
        base: Color,
        c1: Color,
        c2: Color,
        c3: Color
    ) {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.TIRAMISU) return
        val sh = shaderObj as android.graphics.RuntimeShader
        sh.setFloatUniform("uRes", w, h)
        sh.setFloatUniform("uPhase", phase)
        sh.setFloatUniform("uStrength", strength)
        sh.setFloatUniform("uBase", base.red, base.green, base.blue)
        sh.setFloatUniform("uC1", c1.red, c1.green, c1.blue)
        sh.setFloatUniform("uC2", c2.red, c2.green, c2.blue)
        sh.setFloatUniform("uC3", c3.red, c3.green, c3.blue)
        paint.shader = sh
        canvas.drawRect(0f, 0f, w, h, paint)
    }
}

private val GAUSSIAN_STOPS = floatArrayOf(0f, 0.16f, 0.34f, 0.52f, 0.70f, 0.86f, 1f)
private val GAUSSIAN_ALPHAS = floatArrayOf(1.00f, 0.90f, 0.68f, 0.42f, 0.20f, 0.055f, 0f)

/**
 * High-quality banding-free Daybreak dynamic background shared across Browser & Aurex Player:
 *  - `bgGlow == 0%`: pure OLED black (`#000000`) / crisp light (`#ECEFF6`), zero GPU work.
 *  - API 33+ (Android 13-16): single-pass 32-bit float AGSL `RuntimeShader` with Gaussian-Hermite falloff,
 *    linear-light mixing, liquid domain warp, and Triangular IGN dithering (zero concentric banding rings!).
 *  - API 24-32: native hardware-dithered 7-stop Gaussian `RadialGradient` fallback.
 *  - Driven by process-wide monotonic VSync phase (`DAYBREAK_LOOP_MS`) so the loop is C∞ seamless with
 *    zero start/end jump and 100% phase-locked across Home, Tabs, Settings, and Aurex Player.
 */
/** Zero-allocation unit RadialGradient cache for Android 7-12 (rebuilds ONLY when color/strength changes). */
private class DaybreakFallbackCache {
    private var keyArgb: Int = 0
    private var keyAlpha: Int = -1
    private var unitGrad: android.graphics.RadialGradient? = null
    private val stopsBuf = IntArray(GAUSSIAN_STOPS.size)
    private val matrix = android.graphics.Matrix()

    fun draw(
        canvas: android.graphics.Canvas,
        paint: android.graphics.Paint,
        w: Float,
        h: Float,
        cx: Float,
        cy: Float,
        rx: Float,
        ry: Float,
        color: Color,
        alphaScale: Float
    ) {
        if (rx <= 1f || ry <= 1f || alphaScale <= 0.004f) return
        val rgb = color.toArgb() and 0x00FFFFFF
        val aKey = (alphaScale * 255f).toInt().coerceIn(0, 255)
        var g = unitGrad
        if (g == null || rgb != keyArgb || aKey != keyAlpha) {
            keyArgb = rgb
            keyAlpha = aKey
            for (i in GAUSSIAN_ALPHAS.indices) {
                val a = (aKey * GAUSSIAN_ALPHAS[i]).toInt().coerceIn(0, 255)
                stopsBuf[i] = (a shl 24) or rgb
            }
            g = android.graphics.RadialGradient(
                0f, 0f, 1f, stopsBuf, GAUSSIAN_STOPS, android.graphics.Shader.TileMode.CLAMP
            )
            unitGrad = g
        }
        matrix.setScale(rx, ry)
        matrix.postTranslate(cx, cy)
        g.setLocalMatrix(matrix)
        paint.shader = g
        canvas.drawRect(0f, 0f, w, h, paint)
    }
}

/** Ultra-light 128x256 RGB_565 static Daybreak texture (~64KB) for low-end / battery-saver devices (1 drawBitmap vs 3 full-screen shaders!). */
internal object StaticDaybreakCache {
    private var key: Int = Int.MIN_VALUE
    private var bmp: android.graphics.Bitmap? = null
    private val paint = android.graphics.Paint(android.graphics.Paint.FILTER_BITMAP_FLAG or android.graphics.Paint.DITHER_FLAG)
    private val dstRect = android.graphics.RectF()

    fun draw(canvas: android.graphics.Canvas, w: Float, h: Float, dark: Boolean, strength: Float, base: Color, c1: Color, c2: Color, c3: Color) {
        val k = (if (dark) 1 else 0) * 100 + (strength * 20f).toInt()
        var b = bmp
        if (b == null || b.isRecycled || key != k) {
            key = k
            val bw = 128
            val bh = 256
            val out = if (b != null && !b.isRecycled && b.width == bw && b.height == bh) b
            else android.graphics.Bitmap.createBitmap(bw, bh, android.graphics.Bitmap.Config.RGB_565).also { bmp = it }
            val c = android.graphics.Canvas(out)
            c.drawColor(base.toArgb())
            val p = android.graphics.Paint(android.graphics.Paint.ANTI_ALIAS_FLAG or android.graphics.Paint.DITHER_FLAG)
            val fb = DaybreakFallbackCache()
            fb.draw(c, p, bw.toFloat(), bh.toFloat(), bw * 0.42f, bh * 0.92f, bw * 0.76f, bh * 0.48f, c3, strength)
            fb.draw(c, p, bw.toFloat(), bh.toFloat(), bw * 0.84f, bh * 0.30f, bw * 0.58f, bh * 0.42f, c2, strength)
            fb.draw(c, p, bw.toFloat(), bh.toFloat(), bw * 0.20f, bh * 0.10f, bw * 0.64f, bh * 0.44f, c1, strength)
            b = out
        }
        dstRect.set(0f, 0f, w, h)
        canvas.drawBitmap(b, null, dstRect, paint)
    }

    fun trim() {
        bmp = null
        key = Int.MIN_VALUE
    }
}

@Composable
fun AppBackground(modifier: Modifier = Modifier) {
    val dark = LocalPalette.current.dark
    val strength = LocalGlassStyle.current.bgGlow.coerceIn(0f, 1f)
    val baseMix = (strength * 2.5f).coerceIn(0f, 1f)
    val targetBase = if (dark) {
        androidx.compose.ui.graphics.lerp(DaybreakWall.PureDarkBase, DaybreakWall.DarkBase, baseMix)
    } else {
        androidx.compose.ui.graphics.lerp(DaybreakWall.PureLightBase, DaybreakWall.LightBase, baseMix)
    }
    if (LocalViewerScrollBridge.current?.capturingScrollShot == true) {
        Box(modifier.fillMaxSize().background(targetBase))
        return
    }
    val targetC1 = if (dark) DaybreakWall.Dark1 else DaybreakWall.Light1
    val targetC2 = if (dark) DaybreakWall.Dark2 else DaybreakWall.Light2
    val targetC3 = if (dark) DaybreakWall.Dark3 else DaybreakWall.Light3
    if (PerfTier.lightGpu) {
        Box(
            modifier
                .fillMaxSize()
                .background(targetBase)
                .drawBehind {
                    if (strength > 0.005f && size.width > 1f && size.height > 1f) {
                        StaticDaybreakCache.draw(
                            drawContext.canvas.nativeCanvas, size.width, size.height,
                            dark, strength, targetBase, targetC1, targetC2, targetC3
                        )
                    }
                }
        )
        return
    }
    val spec = tween<Color>(durationMillis = 450)
    val base by animateColorAsState(targetBase, spec, label = "daybreakBase")
    val c1 by animateColorAsState(targetC1, spec, label = "daybreakWall1")
    val c2 by animateColorAsState(targetC2, spec, label = "daybreakWall2")
    val c3 by animateColorAsState(targetC3, spec, label = "daybreakWall3")

    val agslShader = remember { DaybreakShaderPool.createShader() }
    val hasAgsl = agslShader != null && Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU
    val animateDrift = strength > 0.005f && !PerfTier.lightGpu
    // Cap mid-range balanced GPUs at 30 FPS drift (saves ~65% GPU fill-rate while looking 100% silky!)
    val minEmitNs = if (hasAgsl && !PerfTier.balanced) 0L else 33_333_333L
    val phaseState = DaybreakClock.phaseState
    LaunchedEffect(animateDrift, minEmitNs) {
        if (!animateDrift) return@LaunchedEffect
        while (true) {
            withFrameNanos { frameNanos ->
                DaybreakClock.tick(frameNanos, minEmitNs)
            }
        }
    }

    val nativePaint = remember {
        android.graphics.Paint(android.graphics.Paint.ANTI_ALIAS_FLAG or android.graphics.Paint.DITHER_FLAG).apply {
            isDither = true
        }
    }
    val fb1 = remember { DaybreakFallbackCache() }
    val fb2 = remember { DaybreakFallbackCache() }
    val fb3 = remember { DaybreakFallbackCache() }

    Box(
        modifier
            .fillMaxSize()
            .background(base)
            .drawBehind {
                if (strength <= 0.005f) return@drawBehind
                val w = size.width
                val h = size.height
                if (w <= 1f || h <= 1f) return@drawBehind
                val p = if (animateDrift) phaseState.floatValue else DaybreakClock.phaseState.floatValue
                val canvas = drawContext.canvas.nativeCanvas

                if (hasAgsl && agslShader != null) {
                    DaybreakShaderPool.drawAgsl(
                        canvas = canvas,
                        shaderObj = agslShader,
                        paint = nativePaint,
                        w = w,
                        h = h,
                        phase = p,
                        strength = strength,
                        base = base,
                        c1 = c1,
                        c2 = c2,
                        c3 = c3
                    )
                    return@drawBehind
                }

                // Android 7-12 zero-allocation dithered 7-stop Gaussian fallback (0 RadialGradient allocs/frame!)
                val s1 = sin(p.toDouble()).toFloat()
                val cs1 = cos(p.toDouble()).toFloat()
                val s2 = sin((p * 2f).toDouble()).toFloat()
                val cs2 = cos((p * 2f).toDouble()).toFloat()
                val s1b = sin((p + 2.0943951f).toDouble()).toFloat()
                val cs1b = cos((p + 2.0943951f).toDouble()).toFloat()
                val s1c = sin((p + 4.1887902f).toDouble()).toFloat()
                val cs1c = cos((p + 4.1887902f).toDouble()).toFloat()

                fb3.draw(
                    canvas, nativePaint, w, h,
                    cx = w * (0.42f + 0.22f * s1c), cy = h * (0.92f + 0.10f * cs1c),
                    rx = w * (0.76f + 0.07f * s2), ry = h * (0.48f + 0.05f * s1),
                    color = c3, alphaScale = strength
                )
                fb2.draw(
                    canvas, nativePaint, w, h,
                    cx = w * (0.84f + 0.16f * cs1b), cy = h * (0.30f + 0.16f * s1b),
                    rx = w * (0.58f + 0.07f * cs1), ry = h * (0.42f + 0.05f * s1b),
                    color = c2, alphaScale = strength
                )
                fb1.draw(
                    canvas, nativePaint, w, h,
                    cx = w * (0.20f + 0.20f * s1), cy = h * (0.10f + 0.13f * cs1),
                    rx = w * (0.64f + 0.07f * cs1b), ry = h * (0.44f + 0.05f * cs2),
                    color = c1, alphaScale = strength
                )
            }
    )
}

/**
 * Apple Liquid Glass edge, drawn once per size (cached) BEHIND the content:
 *  - a soft inner glow that falls off over ~3 dp, brighter at the top (the glass has thickness),
 *  - a two-tone hairline rim lit from the top left, the way iOS lights its glass,
 *  - a "counter light" on the opposite (bottom right) corner, the signature two-corner highlight.
 * White stops use alpha 0 instead of Color.Transparent so the gradients do not fade through grey.
 */
internal fun Modifier.glassEdge(
    shape: Shape,
    dark: Boolean,
    touch: GlassTouch? = null,
    /** True when live GPU AGSL refraction is active: draws only a crisp 0.75dp Apple hairline (zero thick white border!). */
    subtle: Boolean = false
): Modifier = drawWithCache {
    val outline = shape.createOutline(size, layoutDirection, this)
    val none = Color.White.copy(alpha = 0f)
    val rim = (if (subtle) 0.80.dp else 0.90.dp).toPx()
    val warm = Color(1f, 0.97f, 0.93f)
    val cool = Color(0.84f, 0.91f, 1f)

    val glowA = if (subtle) 0f else (if (dark) 0.03f else 0.12f)
    val glow = Brush.verticalGradient(
        0f to Color.White.copy(alpha = glowA),
        1f to Color.White.copy(alpha = glowA * 0.30f)
    )
    val top = Brush.verticalGradient(
        0f to (if (dark) Color.White.copy(alpha = if (subtle) 0.30f else 0.34f) else Color(0xFF0F172A).copy(alpha = if (subtle) 0.10f else 0.12f)),
        0.52f to (if (dark) Color.White.copy(alpha = if (subtle) 0.15f else 0.18f) else Color(0xFF0F172A).copy(alpha = 0.08f)),
        1f to (if (dark) Color.White.copy(alpha = if (subtle) 0.14f else 0.16f) else Color(0xFF0F172A).copy(alpha = 0.15f))
    )
    val glowStrokes = arrayOf(
        Stroke(1.8.dp.toPx()),
        Stroke(3.4.dp.toPx())
    )
    val rimStroke = Stroke(rim * 2f)
    val touchRimStroke = Stroke(rim * 2.2f)
    val maxDim = maxOf(size.width, size.height)

    val a = Offset(0f, 0f)
    val b = Offset(size.width, size.height)
    val cachedTopLeft = Brush.linearGradient(
        0f to warm.copy(alpha = if (dark) (if (subtle) 0.26f else 0.34f) else 0.82f),
        0.28f to none,
        1f to none,
        start = a, end = b
    )
    val cachedBottomRight = Brush.linearGradient(
        0f to none,
        0.72f to none,
        1f to cool.copy(alpha = if (dark) (if (subtle) 0.18f else 0.24f) else 0.68f),
        start = a, end = b
    )

    onDrawWithContent {

        val pr = touch?.press?.value?.coerceIn(0f, 1.25f) ?: 0f
        val rp = touch?.ripple?.value?.coerceIn(0f, 1f) ?: 0f

        // Live fingertip liquid mercury orb following finger inside the glass
        if (touch != null && pr > 0.01f) {
            val at = Offset(touch.x, touch.y)
            val pClamped = pr.coerceIn(0f, 1f)
            drawRect(
                Brush.radialGradient(
                    0f to Color.White.copy(alpha = (if (dark) 0.22f else 0.40f) * pClamped),
                    0.42f to cool.copy(alpha = (if (dark) 0.10f else 0.18f) * pClamped),
                    1f to none,
                    center = at, radius = (maxDim * 0.58f).coerceAtLeast(1f)
                )
            )
        }

        // Expanding concentric liquid caustic ripple wave (runs on ALL cards — 0 FBO, 120 FPS!)
        if (touch != null && rp > 0.01f && rp < 0.99f) {
            val at = Offset(touch.x, touch.y)
            val fade = (1f - rp) * (1f - rp)
            val ringR = (maxDim * 0.95f * rp).coerceAtLeast(4f)
            val peakA = (if (dark) 0.28f else 0.46f) * fade
            drawCircle(
                brush = Brush.radialGradient(
                    0.00f to none,
                    0.70f to none,
                    0.86f to cool.copy(alpha = peakA * 0.72f),
                    0.93f to Color.White.copy(alpha = peakA),
                    1.00f to none,
                    center = at,
                    radius = ringR
                ),
                radius = ringR,
                center = at
            )
        }

        if (!subtle && glowA > 0f) {
            for (i in glowStrokes.indices) {
                drawOutline(outline, glow, alpha = 1f - i * 0.45f, style = glowStrokes[i])
            }
        }
        drawOutline(outline, top, style = rimStroke)
        cachedTopLeft?.let { drawOutline(outline, it, style = rimStroke) }
        cachedBottomRight?.let { drawOutline(outline, it, style = rimStroke) }

        // Rim splash shimmer when the expanding liquid wave hits the glass border
        if (touch != null && rp > 0.12f && rp < 0.92f) {
            val splash = kotlin.math.sin(((rp - 0.12f) / 0.80f) * Math.PI).toFloat().coerceIn(0f, 1f)
            drawOutline(
                outline,
                Brush.radialGradient(
                    0f to Color.White.copy(alpha = (if (dark) 0.42f else 0.75f) * splash),
                    0.7f to cool.copy(alpha = (if (dark) 0.22f else 0.40f) * splash),
                    1f to none,
                    center = Offset(touch.x, touch.y),
                    radius = (maxDim * (0.45f + 0.55f * rp)).coerceAtLeast(1f)
                ),
                style = touchRimStroke
            )
        }
        if (touch != null && pr > 0.01f) {
            val pClamped = pr.coerceIn(0f, 1f)
            drawOutline(
                outline,
                Brush.radialGradient(
                    0f to Color.White.copy(alpha = (if (dark) 0.72f else 0.98f) * pClamped),
                    1f to none,
                    center = Offset(touch.x, touch.y), radius = (maxDim * 0.48f).coerceAtLeast(1f)
                ),
                style = touchRimStroke
            )
        }
        drawContent()
    }
}

/**
 * The Aurex glass surface. Layers, bottom to top: soft depth shadow, tinted body, light falling
 * diagonally from the top left plus a faint refraction glow along the bottom, then [glassEdge].
 * Phones in the low [PerfTier] get the plain tinted body and a single two-tone border.
 */

fun Modifier.liquidGlass(
    shape: Shape = CardShape,
    level: Float = 1f,
    extraOpacity: Float = 0f,
    /** Cards: lean/dip under the finger, touch-following highlight, tilt-driven specular. */
    reactive: Boolean = false,
    /** 0..1 optical crystallization progress (read in draw phase — zero recomposition). */
    blurProgress: () -> Float = { 1f },
    /** True = full GPU RenderEffect blur + AGSL 3D Snell refraction; false = fast 0-FBO frosted glass for repeating items. */
    optical: Boolean = true
): Modifier = composed {
    val s = LocalGlassStyle.current
    val p = LocalPalette.current
    val dark = p.dark
    val highFidelity = Build.VERSION.SDK_INT >= 29 && !PerfTier.lightGpu
    val hasLiveBackdrop = optical && LocalGlassBackdrop.current != null &&
        Build.VERSION.SDK_INT >= Build.VERSION_CODES.S && !PerfTier.lightGpu
    val lv = level.coerceIn(0.4f, 1.5f)

    // Single unified Apple iOS 27 Liquid Glass formula across EVERY button, orb, toolbar, menu & sheet:
    // identical blur radius, identical translucent frost, identical delicate specular rim everywhere!
    val sliderT = ((s.opacity - 0.35f) / 0.65f).coerceIn(0f, 1f)
    val base = if (hasLiveBackdrop) {
        val lo = if (dark) 0.56f else 0.58f
        val hi = if (dark) 0.78f else 0.78f
        (lo + (hi - lo) * sliderT + extraOpacity * 0.12f).coerceIn(0.54f, 0.86f)
    } else {
        val lo = if (dark) 0.82f else 0.88f
        val hi = if (dark) 0.94f else 0.97f
        (lo + (hi - lo) * sliderT + extraOpacity * 0.08f).coerceIn(0.80f, 0.97f)
    }

    val fill = if (dark) p.glass.copy(alpha = base)
               else Color.White.copy(alpha = base)
    val shadowDp = if (highFidelity) (9f + lv * 4.5f).dp else (2f + lv * 1.5f).dp
    // One single consistent GPU blur radius across the entire UI (matches 3-dot Menu & Quality Sheet identically!)
    val blurDp = (9.5f + 4.5f * sliderT).coerceIn(9.5f, 14.0f)

    val enableTouch = LocalWindowInteractive.current && highFidelity && (reactive || hasLiveBackdrop)
    val touch = if (enableTouch) remember { GlassTouch() } else null
    val scope = if (touch != null) rememberCoroutineScope() else null
    val root: Modifier = when {
        reactive && touch != null && scope != null -> this.glassPressTilt(touch, scope)
        hasLiveBackdrop && touch != null && scope != null -> this.glassPressObserve(touch, scope)
        else -> this
    }

    // Skip shadows on low-end / thermal / battery-saver & dark non-backdrop surfaces (eliminates 20+ HWUI shadow passes!)
    val drawShadow = !PerfTier.lightGpu && (!dark || hasLiveBackdrop)
    var m: Modifier = (
        if (!drawShadow) root
        else root.shadow(
            elevation = shadowDp,
            shape = shape,
            clip = false,
            ambientColor = Color.Black.copy(alpha = if (dark) 0.28f else 0.10f),
            spotColor = Color.Black.copy(alpha = if (dark) 0.38f else 0.16f)
        )
    ).clip(shape)

    if (hasLiveBackdrop) {
        m = m.liquidBackdrop(
            shape = shape,
            dark = dark,
            tint = fill,
            blurDp = blurDp,
            refractionScale = (0.85f + 0.25f * lv),
            blurProgress = blurProgress,
            touch = touch
        )
    } else {
        m = m.background(fill)
    }

    if (highFidelity) {
        val none = Color.White.copy(alpha = 0f)
        // Keep dark-mode overlay sheen whisper-thin so cards never look milky or whitish-frosted
        val sheenScale = when {
            hasLiveBackdrop -> 0.20f
            dark -> 0.16f
            else -> 0.72f
        }
        m = m.background(
            Brush.linearGradient(
                0f to Color.White.copy(alpha = (if (dark) 0.10f else 0.40f) * sheenScale),
                0.34f to none,
                1f to Color.White.copy(alpha = (if (dark) 0.03f else 0.12f) * sheenScale)
            )
        )
        if (!hasLiveBackdrop && !dark) {
            m = m.background(
                Brush.verticalGradient(
                    0f to Color.White.copy(alpha = 0.30f),
                    0.30f to none,
                    0.78f to none,
                    1f to Color.White.copy(alpha = 0.16f)
                )
            )
        }
        m.glassEdge(shape, dark, touch, subtle = hasLiveBackdrop || dark)
    } else {
        m.border(
            width = 0.85.dp,
            color = if (dark) Color.White.copy(alpha = 0.20f) else Color(0xFF0F172A).copy(alpha = 0.12f),
            shape = shape
        )
    }
}

/**
 * Apple's tinted ("prominent") liquid glass - what the blue buttons are on iOS 26. Not a flat paint:
 *  - a lit body: lighter on top, deeper at the bottom, a little see-through,
 *  - a soft coloured glow under the control (the glass tints the light it throws),
 *  - the same lit rim, counter-light and tilt-driven specular as [liquidGlass],
 *  - interactive press: the control swells under the finger, a bloom follows the finger, and it
 *    wobbles back on release ([glassPressSwell]). [swell] is the scale gained at full press: keep it
 *    small on wide controls (a 0.07 swell on a 140 dp pill is +10 dp).
 * Low-tier phones get the lit body + border and the swell, without the extra gradient passes.
 */
fun Modifier.tintedGlass(shape: Shape, tint: Color, swell: Float = 0.075f): Modifier = composed {
    val dark = LocalPalette.current.dark
    val highFidelity = Build.VERSION.SDK_INT >= 29 && !PerfTier.lightGpu
    val touch = if (LocalWindowInteractive.current && highFidelity) remember { GlassTouch() } else null
    val scope = if (touch != null) rememberCoroutineScope() else null

    val none = Color.White.copy(alpha = 0f)
    val lit = androidx.compose.ui.graphics.lerp(tint, Color.White, if (dark) 0.28f else 0.32f)
    val deep = androidx.compose.ui.graphics.lerp(tint, Color.Black, if (dark) 0.14f else 0.08f)

    var m: Modifier = if (touch != null && scope != null) this.glassPressSwell(touch, scope, swell) else this
    if (!PerfTier.lightGpu) {
        m = m.shadow(
            elevation = if (highFidelity) 10.dp else 3.dp,
            shape = shape,
            clip = false,
            ambientColor = tint.copy(alpha = 0.38f),
            spotColor = tint.copy(alpha = 0.56f)
        )
    }
    m = m
        .clip(shape)
        .background(
            Brush.verticalGradient(
                0f to lit.copy(alpha = 0.88f),
                0.55f to tint.copy(alpha = 0.84f),
                1f to deep.copy(alpha = 0.90f)
            )
        )
    if (highFidelity) {
        m = m.background(
            Brush.verticalGradient(
                0f to Color.White.copy(alpha = if (dark) 0.26f else 0.34f),
                0.38f to none,
                0.76f to none,
                1f to Color.White.copy(alpha = if (dark) 0.16f else 0.20f)
            )
        )
        m.glassEdge(shape, dark, touch)
    } else {
        m.border(
            width = 0.75.dp,
            brush = Brush.verticalGradient(
                0f to Color.White.copy(alpha = 0.58f),
                1f to Color.White.copy(alpha = 0.14f)
            ),
            shape = shape
        )
    }
}

val Separator: Color
    @Composable @ReadOnlyComposable get() =
        if (LocalPalette.current.dark) Color.White.copy(alpha = 0.13f) else Color(0xFF0F172A).copy(alpha = 0.10f)

/**
 * Universal Aurex Frosted Glass Card Surface (exact match to the floating right-bottom menu card):
 *  - Dark mode: cool dark slate frosted gradient (`#242B3A` -> `#1B202C`) with crisp `0.95dp` silver-white glass rim.
 *  - Light mode: crisp elevated frosted white card over `#ECEFF6` canvas with clean specular rim.
 *  - 0-FBO GPU-friendly draw path so every list (Settings, Downloads, Bookmarks, History, Privacy, Passwords, Media)
 *    matches the floating Liquid Glass cards identically at rock-solid 120 FPS!
 */
fun Modifier.groupedSurface(shape: Shape = CardShape, reactive: Boolean = false): Modifier = composed {
    val p = LocalPalette.current
    val s = LocalGlassStyle.current
    val dark = p.dark
    val glow = s.bgGlow.coerceIn(0f, 1f)
    if (PerfTier.lightGpu) {
        val fillCol = if (dark) Color(0xFF212639).copy(alpha = 0.90f - 0.14f * glow)
                      else Color(0xFFFAFCFF).copy(alpha = 0.96f - 0.12f * glow)
        val rimCol = if (dark) Color.White.copy(alpha = 0.16f) else Color(0xFF28325A).copy(alpha = 0.12f)
        return@composed this.clip(shape).background(fillCol).border(0.85.dp, rimCol, shape)
    }
    val highFidelity = Build.VERSION.SDK_INT >= 29

    val touch = if (LocalWindowInteractive.current && reactive && highFidelity) remember { GlassTouch() } else null
    val scope = if (touch != null) rememberCoroutineScope() else null
    val root: Modifier = if (touch != null && scope != null) this.glassPressTilt(touch, scope) else this

    // Smoothly adapts card translucency from solid-frosted at 0% glow to translucent Daybreak glass at 100% glow.
    val glowStep = (glow * 20f).toInt()
    val fillBrush = remember(dark, glowStep) {
        val t = glowStep / 20f
        if (dark) {
            val topA = 0.90f - 0.34f * t
            val midA = 0.90f - 0.32f * t
            val botA = 0.93f - 0.28f * t
            Brush.verticalGradient(
                0f to Color(0xFF2E344B).copy(alpha = topA),
                0.48f to Color(0xFF23283D).copy(alpha = midA),
                1f to Color(0xFF1A1E30).copy(alpha = botA)
            )
        } else {
            // Matches daybreak-background.css (--glass: rgba(255,255,255,0.58)) at 100% glow for true frosted translucency
            val topA = 0.96f - 0.30f * t
            val botA = 0.94f - 0.38f * t
            Brush.verticalGradient(
                0f to Color.White.copy(alpha = topA),
                1f to Color(0xFFF4F7FF).copy(alpha = botA)
            )
        }
    }
    val rim = remember(dark, glowStep) {
        val t = glowStep / 20f
        if (dark) {
            Brush.verticalGradient(
                0f to Color.White.copy(alpha = 0.28f - 0.06f * t),
                0.50f to Color.White.copy(alpha = 0.14f),
                1f to Color.White.copy(alpha = 0.11f)
            )
        } else {
            Brush.verticalGradient(
                0f to Color.White.copy(alpha = 0.95f),
                0.55f to Color.White.copy(alpha = 0.72f * t + 0.20f * (1f - t)),
                1f to Color(0xFF28325A).copy(alpha = 0.14f)
            )
        }
    }
    val base: Modifier = (
        if (!PerfTier.low) {
            root.shadow(
                elevation = if (dark) 6.dp else 7.dp,
                shape = shape,
                clip = false,
                ambientColor = if (dark) Color.Black.copy(alpha = 0.24f) else Color(0xFF28325A).copy(alpha = 0.10f),
                spotColor = if (dark) Color.Black.copy(alpha = 0.34f) else Color(0xFF28325A).copy(alpha = 0.18f)
            )
        } else root
    ).clip(shape).background(fillBrush)

    base.border(if (dark) 0.95.dp else 1.05.dp, rim, shape)
}

/**
 * Floating toolbar: deeper glass plus a thin specular streak along the top edge and a fainter
 * reflection along the bottom edge (light bouncing back through the glass).
 */
fun Modifier.liquidGlassBar(shape: Shape = Capsule, blurProgress: () -> Float = { 1f }): Modifier = composed {
    val dark = LocalPalette.current.dark
    val highFidelity = Build.VERSION.SDK_INT >= 29 && !PerfTier.low
    val barTouch = if (highFidelity) remember { GlassTouch() } else null
    val barScope = if (barTouch != null) rememberCoroutineScope() else null
    val pulseMod = if (barTouch != null && barScope != null) this.glassBarPulse(barTouch, barScope) else this
    pulseMod
        .liquidGlass(shape, 1.08f, 0f, reactive = false, blurProgress = blurProgress)
        .drawWithCache {
            if (PerfTier.low) {
                onDrawWithContent { drawContent() }
            } else {
                val h = 1.25.dp.toPx()
                val clear = Color.White.copy(alpha = 0f)
                val cyan = Color(0xFF8BE2FF)
                val topY = h
                val botY = size.height - h * 2.2f
                val w1 = size.width * 0.78f
                val w2 = size.width * 0.58f
                val s1 = androidx.compose.ui.geometry.Size(w1, h)
                val s2 = androidx.compose.ui.geometry.Size(w2, h)
                val topStreak = Brush.horizontalGradient(
                    0f to clear,
                    0.50f to Color.White.copy(alpha = if (dark) 0.46f else 0.96f),
                    1f to clear
                )
                val botStreak = Brush.horizontalGradient(
                    0f to clear,
                    0.50f to cyan.copy(alpha = if (dark) 0.24f else 0.50f),
                    1f to clear
                )
                onDrawWithContent {
                    drawContent()
                    drawRect(brush = topStreak, topLeft = Offset(size.width * 0.11f, topY), size = s1)
                    drawRect(brush = botStreak, topLeft = Offset(size.width * 0.21f, botY), size = s2)
                }
            }
        }
}

/** Frosted glassmorphic inset fill for rows, chips and pills with high-contrast smoked backing in dark mode. */
fun Modifier.glassTile(
    shape: Shape = TileShape,
    alpha: Float = 0.075f,
    tint: Color = Color.White
): Modifier = composed {
    val p = LocalPalette.current
    val dark = p.dark
    val darkUnderlay = Color(0xFF1E2432)
    val rim = Brush.verticalGradient(
        0f to Color.White.copy(alpha = if (dark) 0.22f else 0.88f),
        1f to (if (dark) Color.White.copy(alpha = 0.06f) else Color.Black.copy(alpha = 0.08f))
    )
    if (dark && tint == Color.White) {
        // Smoked dark quartz prevents bright thumbnails underneath from turning chips into pale unreadable grey!
        val smokeA = (0.36f + alpha * 1.4f).coerceIn(0.42f, 0.66f)
        this
            .clip(shape)
            .background(darkUnderlay.copy(alpha = smokeA))
            .background(Color.White.copy(alpha = 0.055f))
            .border(0.65.dp, rim, shape)
    } else if (dark) {
        this
            .clip(shape)
            .background(darkUnderlay.copy(alpha = 0.38f))
            .background(tint.copy(alpha = (alpha * 1.55f).coerceIn(0.16f, 0.36f)))
            .border(0.65.dp, rim, shape)
    } else {
        val base = if (tint == Color.White) {
            Color(0xFF0F172A).copy(alpha = (0.065f + alpha * 0.30f).coerceIn(0.065f, 0.13f))
        } else {
            tint.copy(alpha = (alpha * 1.15f).coerceIn(0.13f, 0.28f))
        }
        val lightRim = if (tint == Color.White) {
            Color(0xFF0F172A).copy(alpha = 0.10f)
        } else {
            tint.copy(alpha = 0.24f)
        }
        this
            .clip(shape)
            .background(base)
            .border(0.75.dp, lightRim, shape)
    }
}

/** Press scale + coloured liquid bloom used by every control in the app. */
@Composable
fun GlowPress(
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    shape: Shape = TileShape,
    enabled: Boolean = true,
    haptic: Boolean = true,
    contentAlignment: Alignment = Alignment.Center,
    onLongClick: (() -> Unit)? = null,
    /** True when the caller's background is a [tintedGlass] body: that body swells itself, so the label must not shrink / dim. */
    glassBody: Boolean = false,
    longPressHaptic: Hx = Hx.HOLD,
    content: @Composable BoxScope.() -> Unit
) {
    val style = LocalGlassStyle.current
    val view = LocalView.current
    var pressed by remember { mutableStateOf(false) }
    val currentOnClick by rememberUpdatedState(onClick)
    val currentOnLong by rememberUpdatedState(onLongClick)
    val hasLong = onLongClick != null

    val interactive = enabled && LocalWindowInteractive.current
    val lowTier = PerfTier.low
    val dark = LocalPalette.current.dark
    val animMod = if (lowTier) {
        Modifier
            .then(if (!enabled) Modifier.graphicsLayer { alpha = 0.42f } else Modifier)
            .clip(shape)
            .drawWithContent {
                drawContent()
                if (pressed && interactive && !glassBody) {
                    drawRect(if (dark) Color.White.copy(alpha = 0.12f) else Color.Black.copy(alpha = 0.065f))
                }
            }
    } else {
        val scaleState = animateFloatAsState(
            if (pressed && interactive && !glassBody) 0.964f else 1f,
            if (pressed) AurexMotion.SpringPress else AurexMotion.SpringRelease,
            label = "pressScale"
        )
        val glowState = animateFloatAsState(
            if (pressed && interactive && !glassBody) 1f else 0f,
            tween(if (pressed) 40 else 150),
            label = "pressGlow"
        )
        Modifier
            .graphicsLayer {
                val sc = scaleState.value
                if (sc != 1f) {
                    scaleX = sc
                    scaleY = sc
                }
                if (!enabled) alpha = 0.42f
            }
            .clip(shape)
            .drawWithContent {
                drawContent()
                val g = glowState.value.coerceIn(0f, 1f)
                if (g > 0.01f) {
                    drawRect(if (dark) Color.White.copy(alpha = 0.12f * g) else Color.Black.copy(alpha = 0.065f * g))
                }
            }
    }
    Box(
        modifier
            .then(animMod)
            .semantics { role = Role.Button; semanticsOnClick { if (interactive) currentOnClick(); true } }
            .then(
                if (!interactive) Modifier
                else Modifier.pointerInput(haptic, style.haptics, hasLong, longPressHaptic) {
                    val tapMaxDrift = viewConfiguration.touchSlop * 1.60f
                    val holdMaxDrift = viewConfiguration.touchSlop * 1.00f
                    awaitEachGesture {
                        val down = awaitFirstDown(requireUnconsumed = true)
                        pressed = true
                        if (!hasLong) {
                            val up = awaitSlopTolerantUp(down.id, down.position, tapMaxDrift)
                            pressed = false
                            if (up != null) {
                                up.consume()
                                if (haptic) performTap(view)
                                currentOnClick()
                            }
                        } else {
                            var up: PointerInputChange? = null
                            var cancelledByMove = false
                            val held = withTimeoutOrNull(viewConfiguration.longPressTimeoutMillis) {
                                up = awaitSlopTolerantUp(down.id, down.position, holdMaxDrift)
                                if (up == null) cancelledByMove = true
                                false
                            } ?: true
                            if (held && !cancelledByMove) {
                                pressed = false
                                Haptics.fire(view, longPressHaptic)
                                currentOnLong?.invoke()
                                // Consume remaining move/up events cleanly so no parent swipe triggers after hold!
                                while (true) {
                                    val ev = awaitPointerEvent(PointerEventPass.Main)
                                    val ch = ev.changes.firstOrNull { it.id == down.id } ?: break
                                    ch.consume()
                                    if (!ch.pressed) break
                                }
                            } else {
                                pressed = false
                                val u = up
                                if (u != null) {
                                    u.consume()
                                    if (haptic) performTap(view)
                                    currentOnClick()
                                }
                            }
                        }
                    }
                }
            ),
        contentAlignment = contentAlignment
    ) {
        content()
    }
}

/**
 * Reliable, slop-tolerant tap finisher:
 *  - Never cancels a rapid tap if the thumb rolls 1-2px past a small icon edge.
 *  - Cancels immediately if a parent scroll/swipe/drag takes ownership of the movement.
 */
private suspend fun AwaitPointerEventScope.awaitSlopTolerantUp(
    pointerId: PointerId,
    startPos: Offset,
    maxDriftPx: Float
): PointerInputChange? {
    val maxDriftSq = maxDriftPx * maxDriftPx
    while (true) {
        val event = awaitPointerEvent(PointerEventPass.Main)
        val ch = event.changes.firstOrNull { it.id == pointerId } ?: return null
        if (ch.isConsumed) return null
        if (ch.changedToUp()) return ch
        if (ch.changedToUpIgnoreConsumed()) return null
        val dx = ch.position.x - startPos.x
        val dy = ch.position.y - startPos.y
        if (dx * dx + dy * dy > maxDriftSq) return null
    }
}

/** Instant-response tap backed by native Compose clickable; completely hit-test transparent while parent window closes. */
fun Modifier.clickableHaptic(haptic: Boolean = true, kind: Hx = Hx.TAP, onClick: () -> Unit): Modifier = composed {
    val interactive = LocalWindowInteractive.current
    val view = LocalView.current
    val currentOnClick by rememberUpdatedState(onClick)
    val dark = LocalPalette.current.dark
    val interactionSource = remember { MutableInteractionSource() }
    val pressed by interactionSource.collectIsPressedAsState()
    val lowTier = PerfTier.low
    val glowState = animateFloatAsState(
        if (pressed && interactive) 1f else 0f,
        tween(if (pressed) 35 else if (lowTier) 80 else 140),
        label = "tapGlow"
    )
    val scState = animateFloatAsState(
        if (pressed && interactive) 0.978f else 1f,
        if (lowTier) tween(if (pressed) 32 else 75)
        else if (pressed) AurexMotion.SpringPress
        else AurexMotion.SpringRelease,
        label = "tapScale"
    )
    this
        .graphicsLayer {
            val s = scState.value
            if (s != 1f) {
                scaleX = s
                scaleY = s
            }
        }
        .drawWithContent {
            drawContent()
            val g = glowState.value.coerceIn(0f, 1f)
            if (g > 0.01f) drawRect((if (dark) Color.White.copy(alpha = 0.13f * g) else Color.Black.copy(alpha = 0.065f * g)))
        }
        .then(
            if (!interactive) Modifier
            else Modifier.clickable(
                interactionSource = interactionSource,
                indication = null
            ) {
                if (haptic) Haptics.fire(view, kind)
                currentOnClick()
            }
        )
}
