package com.aurex.browser

import android.content.Context
import android.os.Build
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
 * Multi-primitive mechanical Taptic Engine for Android X-axis linear motors:
 *  - Probes hardware support for `PRIMITIVE_CLICK`, `PRIMITIVE_TICK`, `PRIMITIVE_LOW_TICK` (API 31+),
 *    and `PRIMITIVE_THUD` (API 31+) once in [init] and pre-builds every `VibrationEffect` (0 allocs/tap).
 *  - Routes all haptics through `VibrationAttributes.USAGE_TOUCH` (API 33+) for minimum-latency crispness.
 *  - Uses a priority-aware anti-collision gate so rapid scroll/slider ticks never swallow critical
 *    confirmations (`THRESHOLD`, `TOGGLE`, `HOLD`, `SUCCESS`, `ERROR`, `WARN`).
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
    private var lastTickAt = 0L
    private var lastHighAt = 0L
    private var inited = false
    private var hasMotor = false
    private var hasAmpControl = false
    @Volatile private var systemHapticsEnabled = true

    private var effects: Array<VibrationEffect?>? = null
    private var touchAttrs: Any? = null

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
        1 -> 0.50f
        2 -> 0.76f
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
        // Tier 1 (Android 11+ with LRA primitives): distinct multi-primitive tactile textures
        if (Build.VERSION.SDK_INT >= 30 && (supportsClick || supportsTick)) {
            val clickId = if (supportsClick) VibrationEffect.Composition.PRIMITIVE_CLICK else VibrationEffect.Composition.PRIMITIVE_TICK
            val tickId = if (supportsTick) VibrationEffect.Composition.PRIMITIVE_TICK else VibrationEffect.Composition.PRIMITIVE_CLICK
            val lowTickId = if (Build.VERSION.SDK_INT >= 31 && supportsLowTick) VibrationEffect.Composition.PRIMITIVE_LOW_TICK else tickId
            val thudId = if (Build.VERSION.SDK_INT >= 31 && supportsThud) VibrationEffect.Composition.PRIMITIVE_THUD else clickId
            return runCatching {
                val c = VibrationEffect.startComposition()
                when (kind) {
                    // Crisp micro-contact on drag start / subtle ticks
                    Hx.PRESS -> c.addPrimitive(lowTickId, clampAmp(0.78f * scale))
                    Hx.TICK -> c.addPrimitive(tickId, clampAmp(0.94f * scale))
                    // Strong, punchy single mechanical click for taps & rows
                    Hx.TAP -> c.addPrimitive(clickId, clampAmp(1.00f * scale))
                    // Distinct physical switch latch: crisp rise into solid snap
                    Hx.TOGGLE_ON -> {
                        c.addPrimitive(lowTickId, clampAmp(0.64f * scale))
                        c.addPrimitive(clickId, clampAmp(1.00f * scale), 18)
                    }
                    // Damped switch release: firm click settling into crisp micro-tick
                    Hx.TOGGLE_OFF -> {
                        c.addPrimitive(clickId, clampAmp(0.90f * scale))
                        c.addPrimitive(lowTickId, clampAmp(0.56f * scale), 16)
                    }
                    // Crisp bloom matching spring window reveal
                    Hx.WINDOW_OPEN -> {
                        c.addPrimitive(lowTickId, clampAmp(0.62f * scale))
                        c.addPrimitive(clickId, clampAmp(1.00f * scale), 20)
                    }
                    // Grounded tactile settle on sheet/panel close
                    Hx.WINDOW_CLOSE -> c.addPrimitive(thudId, clampAmp(0.76f * scale))
                    // Firm pickup & grounded drop for card drag-to-reorder
                    Hx.DRAG_START -> c.addPrimitive(clickId, clampAmp(1.00f * scale))
                    Hx.DRAG_END -> c.addPrimitive(thudId, clampAmp(0.88f * scale))
                    // Razor-sharp detent crossing (swipe-to-delete, slider endpoints, pull-to-dismiss)
                    Hx.THRESHOLD -> c.addPrimitive(clickId, clampAmp(1.00f * scale))
                    // Deep long-press confirmation
                    Hx.HOLD -> {
                        c.addPrimitive(thudId, clampAmp(0.98f * scale))
                        c.addPrimitive(clickId, clampAmp(1.00f * scale), 50)
                    }
                    // Ascending positive double-cadence (download done, save, verify match)
                    Hx.SUCCESS -> {
                        c.addPrimitive(tickId, clampAmp(0.86f * scale))
                        c.addPrimitive(clickId, clampAmp(1.00f * scale), 50)
                    }
                    // Grounded warning double-pulse (destructive confirm, delete)
                    Hx.WARN -> {
                        c.addPrimitive(clickId, clampAmp(1.00f * scale))
                        c.addPrimitive(thudId, clampAmp(0.94f * scale), 48)
                    }
                    // Distinct triple-staccato rejection cadence
                    Hx.ERROR -> {
                        c.addPrimitive(clickId, clampAmp(1.00f * scale))
                        c.addPrimitive(clickId, clampAmp(0.92f * scale), 46)
                        c.addPrimitive(thudId, clampAmp(0.88f * scale), 46)
                    }
                }
                c.compose()
            }.getOrNull()
        }

        // Tier 2 (Android 10): hardware-tuned predefined clicks
        if (Build.VERSION.SDK_INT >= 29) {
            val id = when (kind) {
                Hx.PRESS, Hx.TICK, Hx.WINDOW_CLOSE -> VibrationEffect.EFFECT_TICK
                Hx.TAP, Hx.TOGGLE_ON, Hx.TOGGLE_OFF, Hx.WINDOW_OPEN, Hx.DRAG_START, Hx.DRAG_END -> VibrationEffect.EFFECT_CLICK
                Hx.THRESHOLD, Hx.HOLD, Hx.WARN -> VibrationEffect.EFFECT_HEAVY_CLICK
                Hx.SUCCESS, Hx.ERROR -> VibrationEffect.EFFECT_DOUBLE_CLICK
            }
            return runCatching { VibrationEffect.createPredefined(id) }.getOrNull()
        }

        // Tier 3 (Android 8-9): amplitude-aware impulse; budget ERM motors without amplitude control fall back cleanly to OS View haptics!
        if (Build.VERSION.SDK_INT >= 26) {
            if (!hasAmpControl) return null
            return runCatching {
                when (kind) {
                    Hx.PRESS, Hx.TICK -> VibrationEffect.createOneShot(6L, (195 * scale).toInt().coerceIn(55, 255))
                    Hx.HOLD, Hx.SUCCESS, Hx.WARN ->
                        VibrationEffect.createWaveform(longArrayOf(0L, 10L, 52L, 11L), intArrayOf(0, (220 * scale).toInt().coerceIn(60, 255), 0, (255 * scale).toInt().coerceIn(70, 255)), -1)
                    Hx.ERROR ->
                        VibrationEffect.createWaveform(longArrayOf(0L, 10L, 45L, 10L, 45L, 12L), intArrayOf(0, 255, 0, 235, 0, 220), -1)
                    else -> VibrationEffect.createOneShot(10L, (245 * scale).toInt().coerceIn(75, 255))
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
        if (view != null) {
            if (anchor?.get() !== view) anchor = WeakReference(view)
        } else {
            val a = anchor?.get() ?: return
            if (!a.hasWindowFocus()) return
        }
        if (!gate(kind)) return
        if (vibrateNow(kind)) return
        val target = view ?: anchor?.get() ?: return
        if (android.os.Looper.myLooper() == android.os.Looper.getMainLooper()) viewHaptic(target, kind)
        else target.post { viewHaptic(target, kind) }
    }

    /** For notification buttons where the app window is not focused. */
    fun fireDetached(kind: Hx) {
        if (!enabled || intensity <= 0 || !systemHapticsEnabled) return
        if (!gate(kind)) return
        if (vibrateNow(kind)) return
        val v = vibrator ?: return
        runCatching {
            @Suppress("DEPRECATION")
            v.vibrate(10L)
        }
    }

    private fun isHighPriority(kind: Hx): Boolean = when (kind) {
        Hx.TOGGLE_ON, Hx.TOGGLE_OFF, Hx.THRESHOLD, Hx.HOLD, Hx.SUCCESS, Hx.ERROR, Hx.WARN -> true
        else -> false
    }

    /**
     * Priority-aware anti-collision gate:
     *  - Prevents colliding ticks from muddying the LRA motor into a buzz.
     *  - High-priority tactile confirmations bypass recent low-priority PRESS/TICK cooldowns so
     *    switches, thresholds, and success/error cues ALWAYS land crisply.
     */
    private fun gate(kind: Hx): Boolean {
        val now = SystemClock.uptimeMillis()
        if (isHighPriority(kind)) {
            if (now - lastHighAt < 24L) return false
            lastHighAt = now
            lastAt = now
            return true
        }
        if (kind == Hx.TICK || kind == Hx.PRESS) {
            if (now - lastTickAt < 18L || now - lastAt < 18L) return false
            lastTickAt = now
            lastAt = now
            return true
        }
        if (now - lastAt < 28L) return false
        lastAt = now
        return true
    }

    private fun vibrateNow(kind: Hx): Boolean {
        if (!hasMotor) return false
        val v = vibrator ?: return false
        if (Build.VERSION.SDK_INT >= 26) {
            val eff = effects?.getOrNull(kind.ordinal) ?: return false
            return runCatching {
                if (Build.VERSION.SDK_INT >= 33 && touchAttrs is VibrationAttributes) {
                    v.vibrate(eff, touchAttrs as VibrationAttributes)
                } else {
                    v.vibrate(eff)
                }
                true
            }.getOrDefault(false)
        }
        return false
    }

    private fun viewHaptic(view: View, kind: Hx) {
        val sdk = Build.VERSION.SDK_INT
        val c = when (kind) {
            Hx.PRESS, Hx.TICK -> if (sdk >= 34) HapticFeedbackConstants.SEGMENT_FREQUENT_TICK else HapticFeedbackConstants.CLOCK_TICK
            Hx.TOGGLE_ON -> if (sdk >= 34) HapticFeedbackConstants.TOGGLE_ON else HapticFeedbackConstants.CONTEXT_CLICK
            Hx.TOGGLE_OFF -> if (sdk >= 34) HapticFeedbackConstants.TOGGLE_OFF else HapticFeedbackConstants.CLOCK_TICK
            Hx.SUCCESS -> if (sdk >= 30) HapticFeedbackConstants.CONFIRM else HapticFeedbackConstants.CONTEXT_CLICK
            Hx.HOLD -> HapticFeedbackConstants.LONG_PRESS
            Hx.ERROR, Hx.WARN -> if (sdk >= 30) HapticFeedbackConstants.REJECT else HapticFeedbackConstants.LONG_PRESS
            else -> if (sdk >= 23) HapticFeedbackConstants.CONTEXT_CLICK else HapticFeedbackConstants.KEYBOARD_TAP
        }
        view.performHapticFeedback(c)
    }
}
