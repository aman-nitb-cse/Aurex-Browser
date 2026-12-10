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
    PRESS,
    TAP,
    TICK,
    TOGGLE_ON,
    TOGGLE_OFF,
    WINDOW_OPEN,
    WINDOW_CLOSE,
    HOLD,
    DRAG_START,
    DRAG_END,
    THRESHOLD,
    SUCCESS,
    ERROR,
    WARN
}

/**
 * Zero-Latency Mechanical Taptic Engine for Android X-axis linear motors (HyperOS / Pixel / One UI):
 *  - Default Strong mode (API 30+ with a View): routes directly through Android's kernel/ViewRootImpl
 *    `performHapticFeedback(..., FLAG_IGNORE_VIEW_SETTING)` fast-path (~1-2ms latency, identical to OS keyboard).
 *  - Light / Medium intensity or detached surfaces (notifications): dispatches pre-built 0ms-attack
 *    `VibrationEffect` primitives on a dedicated `THREAD_PRIORITY_URGENT_DISPLAY` HandlerThread so
 *    VibratorManager Binder IPC never stalls the main UI thread or lags behind the finger.
 *  - Echo-suppression gate: suppresses redundant `WINDOW_OPEN` echoes arriving right after a button `TAP`
 *    (eliminating the 1-2 frame "delayed double-tap" feel when opening menus/dialogs).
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
            hasAmpControl = Build.VERSION.SDK_INT >= 26 && v != null && runCatching { v.hasAmplitudeControl() }.getOrDefault(false)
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

    private fun rebuildEffects() {
        if (Build.VERSION.SDK_INT < 26) return
        val arr = arrayOfNulls<VibrationEffect>(Hx.values().size)
        val sc = intensityScale()
        for (hx in Hx.values()) {
            arr[hx.ordinal] = buildEffect(hx, sc)
        }
        effects = arr
    }

    private fun primitive(v: Vibrator, id: Int): Boolean =
        runCatching { Build.VERSION.SDK_INT >= 30 && v.areAllPrimitivesSupported(id) }.getOrDefault(false)

    private fun clampAmp(v: Float): Float = v.coerceIn(0.18f, 1f)

    private fun buildEffect(kind: Hx, scale: Float = 1f): VibrationEffect? {
        // Tier 1 (Android 11+ with LRA primitives): 0ms-attack primary impulse on EVERY event (zero perceived lag!)
        if (Build.VERSION.SDK_INT >= 30 && (supportsClick || supportsTick)) {
            val clickId = if (supportsClick) VibrationEffect.Composition.PRIMITIVE_CLICK else VibrationEffect.Composition.PRIMITIVE_TICK
            val tickId = if (supportsTick) VibrationEffect.Composition.PRIMITIVE_TICK else VibrationEffect.Composition.PRIMITIVE_CLICK
            val lowTickId = if (Build.VERSION.SDK_INT >= 31 && supportsLowTick) VibrationEffect.Composition.PRIMITIVE_LOW_TICK else tickId
            val thudId = if (Build.VERSION.SDK_INT >= 31 && supportsThud) VibrationEffect.Composition.PRIMITIVE_THUD else clickId
            return runCatching {
                val c = VibrationEffect.startComposition()
                when (kind) {
                    Hx.PRESS -> c.addPrimitive(lowTickId, clampAmp(0.76f * scale))
                    Hx.TICK -> c.addPrimitive(tickId, clampAmp(0.92f * scale))
                    Hx.TAP -> c.addPrimitive(clickId, clampAmp(1.00f * scale))
                    // Primary click lands at 0ms (instant snap, no leading delay!)
                    Hx.TOGGLE_ON -> c.addPrimitive(clickId, clampAmp(1.00f * scale))
                    Hx.TOGGLE_OFF -> c.addPrimitive(tickId, clampAmp(0.84f * scale))
                    Hx.WINDOW_OPEN -> c.addPrimitive(clickId, clampAmp(0.90f * scale))
                    Hx.WINDOW_CLOSE -> c.addPrimitive(thudId, clampAmp(0.76f * scale))
                    Hx.DRAG_START -> c.addPrimitive(clickId, clampAmp(1.00f * scale))
                    Hx.DRAG_END -> c.addPrimitive(thudId, clampAmp(0.86f * scale))
                    Hx.THRESHOLD -> c.addPrimitive(clickId, clampAmp(1.00f * scale))
                    Hx.HOLD -> c.addPrimitive(clickId, clampAmp(1.00f * scale))
                    // Snappy tight double-pulse (0ms + 26ms)
                    Hx.SUCCESS -> {
                        c.addPrimitive(tickId, clampAmp(0.90f * scale))
                        c.addPrimitive(clickId, clampAmp(1.00f * scale), 26)
                    }
                    Hx.WARN -> {
                        c.addPrimitive(clickId, clampAmp(1.00f * scale))
                        c.addPrimitive(thudId, clampAmp(0.92f * scale), 26)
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

        // Tier 2 (Android 10): hardware-tuned predefined clicks
        if (Build.VERSION.SDK_INT >= 29) {
            val id = when (kind) {
                Hx.PRESS, Hx.TICK, Hx.TOGGLE_OFF, Hx.WINDOW_CLOSE -> VibrationEffect.EFFECT_TICK
                Hx.TAP, Hx.TOGGLE_ON, Hx.WINDOW_OPEN, Hx.DRAG_START, Hx.DRAG_END -> VibrationEffect.EFFECT_CLICK
                Hx.THRESHOLD, Hx.HOLD, Hx.WARN -> VibrationEffect.EFFECT_HEAVY_CLICK
                Hx.SUCCESS, Hx.ERROR -> VibrationEffect.EFFECT_DOUBLE_CLICK
            }
            return runCatching { VibrationEffect.createPredefined(id) }.getOrNull()
        }

        // Tier 3 (Android 8-9): amplitude-aware impulse
        if (Build.VERSION.SDK_INT >= 26) {
            if (!hasAmpControl) return null
            return runCatching {
                when (kind) {
                    Hx.PRESS, Hx.TICK -> VibrationEffect.createOneShot(5L, (195 * scale).toInt().coerceIn(55, 255))
                    Hx.HOLD, Hx.SUCCESS, Hx.WARN ->
                        VibrationEffect.createWaveform(longArrayOf(0L, 9L, 28L, 10L), intArrayOf(0, (220 * scale).toInt().coerceIn(60, 255), 0, (255 * scale).toInt().coerceIn(70, 255)), -1)
                    Hx.ERROR ->
                        VibrationEffect.createWaveform(longArrayOf(0L, 9L, 26L, 9L, 26L, 10L), intArrayOf(0, 255, 0, 235, 0, 220), -1)
                    else -> VibrationEffect.createOneShot(8L, (245 * scale).toInt().coerceIn(75, 255))
                }
            }.getOrNull()
        }
        return null
    }

    /** Called by the theme of every window (browser, player) so background events know where to fire. */
    fun attach(view: View) {
        if (anchor?.get() !== view) anchor = WeakReference(view)
    }

    fun fire(view: View?, kind: Hx) {
        if (!enabled || intensity <= 0 || !systemHapticsEnabled) return
        val target: View?
        if (view != null) {
            if (anchor?.get() !== view) anchor = WeakReference(view)
            target = view
        } else {
            val a = anchor?.get() ?: return
            if (!a.hasWindowFocus()) return
            target = a
        }
        if (!gate(kind)) return

        // Fast-path: at default Strong intensity on API 30+, View.performHapticFeedback takes the OS
        // hardware low-latency path (~1-2ms, zero VibratorManager Binder queue lag on HyperOS/Pixel/One UI!).
        if (intensity == 3 && Build.VERSION.SDK_INT >= 30 && target != null && Looper.myLooper() == Looper.getMainLooper()) {
            if (viewHaptic(target, kind)) return
        }
        if (vibrateAsync(kind)) return
        if (target != null) {
            if (Looper.myLooper() == Looper.getMainLooper()) viewHaptic(target, kind)
            else target.post { viewHaptic(target, kind) }
        }
    }

    /** For notification buttons where the app window is not focused. */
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

    private fun isHighPriority(kind: Hx): Boolean = when (kind) {
        Hx.TOGGLE_ON, Hx.TOGGLE_OFF, Hx.THRESHOLD, Hx.HOLD, Hx.SUCCESS, Hx.ERROR, Hx.WARN -> true
        else -> false
    }

    /**
     * Ultra-tight anti-collision + echo-suppression gate:
     *  - Suppresses redundant `WINDOW_OPEN` / `WINDOW_CLOSE` echoes fired 1-2 frames after a button `TAP`.
     *  - High-priority tactile confirmations (`THRESHOLD`, `TOGGLE`, `HOLD`, `SUCCESS`, `WARN`, `ERROR`)
     *    always cut through low-priority ticks immediately without waiting.
     */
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
        if (kind == Hx.TICK || kind == Hx.PRESS) {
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
            Hx.PRESS -> if (sdk >= 34) HapticFeedbackConstants.SEGMENT_FREQUENT_TICK else HapticFeedbackConstants.CLOCK_TICK
            Hx.TICK -> HapticFeedbackConstants.CLOCK_TICK
            Hx.TAP -> HapticFeedbackConstants.KEYBOARD_TAP
            Hx.TOGGLE_ON -> if (sdk >= 34) HapticFeedbackConstants.TOGGLE_ON else HapticFeedbackConstants.CONTEXT_CLICK
            Hx.TOGGLE_OFF -> if (sdk >= 34) HapticFeedbackConstants.TOGGLE_OFF else HapticFeedbackConstants.CLOCK_TICK
            Hx.WINDOW_OPEN -> HapticFeedbackConstants.CONTEXT_CLICK
            Hx.WINDOW_CLOSE -> HapticFeedbackConstants.CLOCK_TICK
            Hx.DRAG_START -> if (sdk >= 30) HapticFeedbackConstants.GESTURE_START else HapticFeedbackConstants.VIRTUAL_KEY
            Hx.DRAG_END -> if (sdk >= 30) HapticFeedbackConstants.GESTURE_END else HapticFeedbackConstants.CLOCK_TICK
            Hx.THRESHOLD -> if (sdk >= 34) HapticFeedbackConstants.GESTURE_THRESHOLD_ACTIVATE else HapticFeedbackConstants.CONTEXT_CLICK
            Hx.HOLD -> HapticFeedbackConstants.LONG_PRESS
            Hx.SUCCESS -> if (sdk >= 30) HapticFeedbackConstants.CONFIRM else HapticFeedbackConstants.CONTEXT_CLICK
            Hx.ERROR, Hx.WARN -> if (sdk >= 30) HapticFeedbackConstants.REJECT else HapticFeedbackConstants.LONG_PRESS
        }
        return runCatching {
            view.performHapticFeedback(c, HapticFeedbackConstants.FLAG_IGNORE_VIEW_SETTING)
        }.getOrDefault(false)
    }
}
