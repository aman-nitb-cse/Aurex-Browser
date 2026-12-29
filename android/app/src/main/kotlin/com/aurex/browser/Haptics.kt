package com.aurex.browser

import android.content.Context
import android.os.Build
import android.os.Handler
import android.os.HandlerThread
import android.os.Looper
import android.os.Process
import android.os.SystemClock
import android.os.VibrationAttributes
import android.os.VibrationEffect
import android.os.Vibrator
import android.os.VibratorManager
import android.view.HapticFeedbackConstants
import android.view.View
import java.lang.ref.WeakReference

/** Every haptic event in Aurex maps to a distinct, zero-buzz mechanical LRA impulse. */
enum class Hx {
    SCROLL,
    BOUNDARY,
    PRESS,
    TICK,
    TAP,
    PAGE_SNAP,
    TOGGLE_ON,
    TOGGLE_OFF,
    WINDOW_OPEN,
    WINDOW_CLOSE,
    BACK,
    HOLD,
    DRAG_START,
    DRAG_END,
    THRESHOLD,
    SUCCESS,
    WARN,
    DESTRUCTIVE,
    ERROR
}

/**
 * Zero-Latency Mechanical Taptic Engine ported 1:1 from Aurex-browser-old:
 *  - Default Strong mode (intensity == 3, API 30+ with a View): routes directly through Android's
 *    kernel/ViewRootImpl `performHapticFeedback(..., FLAG_IGNORE_VIEW_SETTING)` fast-path
 *    (~1-2ms latency, identical to OS keyboard: `KEYBOARD_TAP`, `CLOCK_TICK`, `SEGMENT_FREQUENT_TICK`,
 *    `TOGGLE_ON`/`OFF`, `GESTURE_START`/`END`, `GESTURE_THRESHOLD_ACTIVATE`, `LONG_PRESS`, `CONFIRM`, `REJECT`).
 *  - Light / Medium intensity or detached surfaces: dispatches pre-built 0ms-attack `VibrationEffect`
 *    LRA primitives scaled by intensity (`0.48f` / `0.74f` / `1.00f`) on a dedicated
 *    `THREAD_PRIORITY_URGENT_DISPLAY` HandlerThread.
 */
object Haptics {
    @Volatile var enabled: Boolean = true
    /** 0 = Off, 1 = Light, 2 = Medium, 3 = Strong (default crisp tactile). */
    @Volatile var intensity: Int = 3
        private set

    private var vibrator: Vibrator? = null
    private var supportsClick = false
    private var supportsTick = false
    private var supportsLowTick = false
    private var supportsThud = false
    private var anchor: WeakReference<View>? = null
    private var lastAt = 0L
    private var lastTapAt = 0L
    private var lastTickAt = 0L
    private var lastHighAt = 0L
    private var inited = false
    private var hasMotor = false
    private var hasAmpControl = false
    @Volatile private var systemHapticsEnabled = true

    private var effects: Array<VibrationEffect?>? = null
    private var touchAttrs: Any? = null

    private val asyncHandler: Handler by lazy {
        val ht = HandlerThread("aurex-haptics", Process.THREAD_PRIORITY_URGENT_DISPLAY)
        ht.isDaemon = true
        ht.start()
        Handler(ht.looper)
    }

    fun init(ctx: Context) {
        if (inited) return
        inited = true
        runCatching {
            val app = ctx.applicationContext
            val v: Vibrator? = if (Build.VERSION.SDK_INT >= 31) {
                (app.getSystemService(Context.VIBRATOR_MANAGER_SERVICE) as? VibratorManager)?.defaultVibrator
            } else {
                @Suppress("DEPRECATION")
                app.getSystemService(Context.VIBRATOR_SERVICE) as? Vibrator
            }
            vibrator = v
            hasMotor = v != null && v.hasVibrator()
            hasAmpControl = Build.VERSION.SDK_INT >= 26 && v != null &&
                runCatching { v.hasAmplitudeControl() }.getOrDefault(false)
            refreshSystemSetting(app)
            if (hasMotor && v != null) {
                if (Build.VERSION.SDK_INT >= 33) {
                    touchAttrs = VibrationAttributes.Builder()
                        .setUsage(VibrationAttributes.USAGE_TOUCH)
                        .build()
                }
                if (Build.VERSION.SDK_INT >= 26) {
                    supportsClick = primitive(v, VibrationEffect.Composition.PRIMITIVE_CLICK)
                    supportsTick = primitive(v, VibrationEffect.Composition.PRIMITIVE_TICK)
                    if (Build.VERSION.SDK_INT >= 31) {
                        supportsLowTick = primitive(v, VibrationEffect.Composition.PRIMITIVE_LOW_TICK)
                        supportsThud = primitive(v, VibrationEffect.Composition.PRIMITIVE_THUD)
                    }
                    rebuildEffects()
                }
            }
        }
    }

    fun diagnosticInfo(): String {
        val prims = buildList {
            if (supportsClick) add("click")
            if (supportsTick) add("tick")
            if (supportsLowTick) add("lowTick")
            if (supportsThud) add("thud")
        }.joinToString(",").ifEmpty { "none" }
        val mode = if (Build.VERSION.SDK_INT >= 30) "view-fastpath+lra-prims" else "predefined"
        return "mode=$mode · amp=$hasAmpControl · prims=$prims"
    }

    fun refreshSystemSetting(ctx: Context) {
        systemHapticsEnabled = runCatching {
            android.provider.Settings.System.getInt(
                ctx.contentResolver,
                android.provider.Settings.System.HAPTIC_FEEDBACK_ENABLED,
                1
            ) != 0
        }.getOrDefault(true)
    }

    fun applyIntensity(level: Int) {
        val clamped = level.coerceIn(0, 3)
        if (clamped == intensity) return
        intensity = clamped
        if (inited && hasMotor && Build.VERSION.SDK_INT >= 26) {
            rebuildEffects()
        }
    }

    private fun intensityScale(): Float = when (intensity) {
        1 -> 0.48f
        2 -> 0.74f
        else -> 1.00f
    }

    fun attach(view: View) {
        if (anchor?.get() !== view) anchor = WeakReference(view)
    }

    private fun primitive(v: Vibrator, id: Int): Boolean =
        runCatching { Build.VERSION.SDK_INT >= 30 && v.areAllPrimitivesSupported(id) }.getOrDefault(false)

    private fun clampAmp(v: Float): Float = v.coerceIn(0.18f, 1.0f)

    private fun rebuildEffects() {
        if (Build.VERSION.SDK_INT < 26) return
        val arr = arrayOfNulls<VibrationEffect>(Hx.values().size)
        val sc = intensityScale()
        for (hx in Hx.values()) {
            arr[hx.ordinal] = buildEffect(hx, sc)
        }
        effects = arr
    }

    private fun buildEffect(kind: Hx, scale: Float = 1f): VibrationEffect? {
        if (Build.VERSION.SDK_INT >= 30 && (supportsClick || supportsTick)) {
            val clickId = if (supportsClick) VibrationEffect.Composition.PRIMITIVE_CLICK else VibrationEffect.Composition.PRIMITIVE_TICK
            val tickId = if (supportsTick) VibrationEffect.Composition.PRIMITIVE_TICK else VibrationEffect.Composition.PRIMITIVE_CLICK
            val lowTickId = if (Build.VERSION.SDK_INT >= 31 && supportsLowTick) VibrationEffect.Composition.PRIMITIVE_LOW_TICK else tickId
            val thudId = if (Build.VERSION.SDK_INT >= 31 && supportsThud) VibrationEffect.Composition.PRIMITIVE_THUD else clickId
            return runCatching {
                val c = VibrationEffect.startComposition()
                when (kind) {
                    Hx.SCROLL -> c.addPrimitive(lowTickId, clampAmp(0.68f * scale))
                    Hx.PRESS -> c.addPrimitive(lowTickId, clampAmp(0.76f * scale))
                    Hx.TICK -> c.addPrimitive(tickId, clampAmp(0.92f * scale))
                    Hx.TAP, Hx.PAGE_SNAP -> c.addPrimitive(clickId, clampAmp(1.00f * scale))
                    Hx.TOGGLE_ON -> c.addPrimitive(clickId, clampAmp(1.00f * scale))
                    Hx.TOGGLE_OFF -> c.addPrimitive(tickId, clampAmp(0.84f * scale))
                    Hx.WINDOW_OPEN -> c.addPrimitive(clickId, clampAmp(0.90f * scale))
                    Hx.WINDOW_CLOSE, Hx.BACK -> c.addPrimitive(thudId, clampAmp(0.76f * scale))
                    Hx.DRAG_START -> c.addPrimitive(clickId, clampAmp(1.00f * scale))
                    Hx.DRAG_END -> c.addPrimitive(thudId, clampAmp(0.86f * scale))
                    Hx.BOUNDARY, Hx.THRESHOLD, Hx.HOLD -> c.addPrimitive(clickId, clampAmp(1.00f * scale))
                    Hx.SUCCESS -> {
                        c.addPrimitive(tickId, clampAmp(0.90f * scale))
                        c.addPrimitive(clickId, clampAmp(1.00f * scale), 26)
                    }
                    Hx.WARN -> {
                        c.addPrimitive(clickId, clampAmp(1.00f * scale))
                        c.addPrimitive(thudId, clampAmp(0.92f * scale), 26)
                    }
                    Hx.DESTRUCTIVE -> {
                        c.addPrimitive(thudId, clampAmp(1.00f * scale))
                        c.addPrimitive(thudId, clampAmp(0.96f * scale), 28)
                    }
                    Hx.ERROR -> {
                        c.addPrimitive(clickId, clampAmp(1.00f * scale))
                        c.addPrimitive(clickId, clampAmp(0.90f * scale), 26)
                        c.addPrimitive(thudId, clampAmp(0.86f * scale), 26)
                    }
                }
                c.compose()
            }.getOrNull()
        }

        if (Build.VERSION.SDK_INT >= 29) {
            val id = when (kind) {
                Hx.SCROLL, Hx.PRESS, Hx.TICK, Hx.TOGGLE_OFF, Hx.WINDOW_CLOSE, Hx.BACK -> VibrationEffect.EFFECT_TICK
                Hx.TAP, Hx.PAGE_SNAP, Hx.TOGGLE_ON, Hx.WINDOW_OPEN, Hx.DRAG_START, Hx.DRAG_END -> VibrationEffect.EFFECT_CLICK
                Hx.BOUNDARY, Hx.THRESHOLD, Hx.HOLD, Hx.WARN, Hx.DESTRUCTIVE -> VibrationEffect.EFFECT_HEAVY_CLICK
                Hx.SUCCESS, Hx.ERROR -> VibrationEffect.EFFECT_DOUBLE_CLICK
            }
            return runCatching { VibrationEffect.createPredefined(id) }.getOrNull()
        }

        if (Build.VERSION.SDK_INT >= 26 && hasAmpControl) {
            return runCatching {
                when (kind) {
                    Hx.SCROLL, Hx.PRESS, Hx.TICK, Hx.WINDOW_CLOSE, Hx.BACK ->
                        VibrationEffect.createOneShot(5L, (195 * scale).toInt().coerceIn(55, 255))
                    Hx.HOLD, Hx.SUCCESS, Hx.WARN, Hx.DESTRUCTIVE ->
                        VibrationEffect.createWaveform(
                            longArrayOf(0L, 9L, 28L, 10L),
                            intArrayOf(0, (220 * scale).toInt().coerceIn(60, 255), 0, (255 * scale).toInt().coerceIn(70, 255)),
                            -1
                        )
                    Hx.ERROR ->
                        VibrationEffect.createWaveform(longArrayOf(0L, 9L, 26L, 9L, 26L, 10L), intArrayOf(0, 255, 0, 235, 0, 220), -1)
                    else -> VibrationEffect.createOneShot(8L, (245 * scale).toInt().coerceIn(75, 255))
                }
            }.getOrNull()
        }
        return null
    }

    fun fire(view: View?, kind: Hx) {
        if (!enabled || intensity <= 0 || !systemHapticsEnabled) return
        val target: View? = if (view != null) {
            if (anchor?.get() !== view) anchor = WeakReference(view)
            view
        } else {
            anchor?.get()
        }
        if (!gate(kind)) return

        // Exact Aurex-browser-old fast-path: at default Strong intensity on API 30+,
        // View.performHapticFeedback takes the OS hardware low-latency path (~1-2ms).
        if (intensity == 3 && Build.VERSION.SDK_INT >= 30 && target != null && Looper.myLooper() == Looper.getMainLooper()) {
            if (viewHaptic(target, kind)) return
        }
        if (vibrateAsync(kind)) return
        if (target != null) {
            if (Looper.myLooper() == Looper.getMainLooper()) viewHaptic(target, kind)
            else target.post { viewHaptic(target, kind) }
        }
    }

    fun fireDetached(kind: Hx) {
        if (!enabled || intensity <= 0 || !systemHapticsEnabled) return
        if (!gate(kind)) return
        if (vibrateAsync(kind)) return
        val v = vibrator ?: return
        asyncHandler.post {
            runCatching {
                @Suppress("DEPRECATION")
                v.vibrate(8L)
            }
        }
    }

    fun fireByName(view: View?, name: String) {
        val hx = when (name.lowercase()) {
            "scroll" -> Hx.SCROLL
            "boundary" -> Hx.BOUNDARY
            "press" -> Hx.PRESS
            "tap" -> Hx.TAP
            "tick" -> Hx.TICK
            "page_snap" -> Hx.PAGE_SNAP
            "toggle_on" -> Hx.TOGGLE_ON
            "toggle_off" -> Hx.TOGGLE_OFF
            "window_open" -> Hx.WINDOW_OPEN
            "window_close" -> Hx.WINDOW_CLOSE
            "back" -> Hx.BACK
            "hold" -> Hx.HOLD
            "drag_start" -> Hx.DRAG_START
            "drag_end" -> Hx.DRAG_END
            "threshold" -> Hx.THRESHOLD
            "success" -> Hx.SUCCESS
            "warn" -> Hx.WARN
            "destructive" -> Hx.DESTRUCTIVE
            "error" -> Hx.ERROR
            else -> Hx.TAP
        }
        fire(view, hx)
    }

    private fun isHighPriority(kind: Hx): Boolean = when (kind) {
        Hx.TOGGLE_ON, Hx.TOGGLE_OFF, Hx.THRESHOLD, Hx.BOUNDARY, Hx.HOLD, Hx.SUCCESS, Hx.WARN, Hx.DESTRUCTIVE, Hx.ERROR -> true
        else -> false
    }

    private fun gate(kind: Hx): Boolean {
        val now = SystemClock.uptimeMillis()
        if ((kind == Hx.WINDOW_OPEN || kind == Hx.WINDOW_CLOSE) && now - lastTapAt < 65L) {
            return false
        }
        if (isHighPriority(kind)) {
            if (now - lastHighAt < 16L) return false
            lastHighAt = now
            lastAt = now
            return true
        }
        if (kind == Hx.SCROLL || kind == Hx.TICK || kind == Hx.PRESS) {
            if (now - lastTickAt < 12L || now - lastAt < 12L) return false
            lastTickAt = now
            lastAt = now
            return true
        }
        if (now - lastAt < 20L) return false
        lastAt = now
        if (kind == Hx.TAP) lastTapAt = now
        return true
    }

    private fun vibrateAsync(kind: Hx): Boolean {
        if (!hasMotor) return false
        val v = vibrator ?: return false
        if (Build.VERSION.SDK_INT < 26) return false
        val eff = effects?.getOrNull(kind.ordinal) ?: return false
        val attrs = touchAttrs
        asyncHandler.post {
            runCatching {
                if (Build.VERSION.SDK_INT >= 33 && attrs is VibrationAttributes) {
                    v.vibrate(eff, attrs)
                } else {
                    v.vibrate(eff)
                }
            }
        }
        return true
    }

    private fun viewHaptic(view: View, kind: Hx): Boolean {
        val sdk = Build.VERSION.SDK_INT
        val c = when (kind) {
            Hx.SCROLL, Hx.PRESS -> if (sdk >= 34) HapticFeedbackConstants.SEGMENT_FREQUENT_TICK else HapticFeedbackConstants.CLOCK_TICK
            Hx.TICK -> HapticFeedbackConstants.CLOCK_TICK
            Hx.TAP, Hx.PAGE_SNAP -> HapticFeedbackConstants.KEYBOARD_TAP
            Hx.TOGGLE_ON -> if (sdk >= 34) HapticFeedbackConstants.TOGGLE_ON else HapticFeedbackConstants.CONTEXT_CLICK
            Hx.TOGGLE_OFF -> if (sdk >= 34) HapticFeedbackConstants.TOGGLE_OFF else HapticFeedbackConstants.CLOCK_TICK
            Hx.WINDOW_OPEN -> HapticFeedbackConstants.CONTEXT_CLICK
            Hx.WINDOW_CLOSE, Hx.BACK -> HapticFeedbackConstants.CLOCK_TICK
            Hx.DRAG_START -> if (sdk >= 30) HapticFeedbackConstants.GESTURE_START else HapticFeedbackConstants.VIRTUAL_KEY
            Hx.DRAG_END -> if (sdk >= 30) HapticFeedbackConstants.GESTURE_END else HapticFeedbackConstants.CLOCK_TICK
            Hx.BOUNDARY, Hx.THRESHOLD -> if (sdk >= 34) HapticFeedbackConstants.GESTURE_THRESHOLD_ACTIVATE else HapticFeedbackConstants.CONTEXT_CLICK
            Hx.HOLD -> HapticFeedbackConstants.LONG_PRESS
            Hx.SUCCESS -> if (sdk >= 30) HapticFeedbackConstants.CONFIRM else HapticFeedbackConstants.CONTEXT_CLICK
            Hx.WARN, Hx.DESTRUCTIVE, Hx.ERROR -> if (sdk >= 30) HapticFeedbackConstants.REJECT else HapticFeedbackConstants.LONG_PRESS
        }
        return runCatching {
            view.performHapticFeedback(c, HapticFeedbackConstants.FLAG_IGNORE_VIEW_SETTING)
        }.getOrDefault(false)
    }
}
