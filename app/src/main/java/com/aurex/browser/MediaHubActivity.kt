package com.aurex.browser

import android.app.PictureInPictureParams
import android.content.BroadcastReceiver
import android.content.IntentFilter
import android.content.pm.PackageManager
import android.content.res.Configuration
import androidx.compose.ui.viewinterop.AndroidView
import androidx.lifecycle.Lifecycle
import android.content.Context
import android.content.Intent
import android.graphics.Bitmap
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.provider.Settings
import androidx.activity.ComponentActivity
import androidx.activity.SystemBarStyle
import androidx.activity.compose.BackHandler
import androidx.activity.enableEdgeToEdge
import androidx.activity.result.IntentSenderRequest
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.FastOutLinearInEasing
import androidx.compose.animation.core.LinearEasing
import androidx.compose.animation.core.RepeatMode
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.spring
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.scaleIn
import androidx.compose.animation.scaleOut
import androidx.compose.animation.slideInHorizontally
import androidx.compose.animation.slideInVertically
import androidx.compose.animation.slideOutHorizontally
import androidx.compose.animation.slideOutVertically
import androidx.compose.animation.togetherWith
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.runtime.Composable
import kotlinx.coroutines.launch
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.key
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.withFrameNanos
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.layout.boundsInWindow
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.input.nestedscroll.NestedScrollConnection
import androidx.compose.ui.input.nestedscroll.NestedScrollSource
import androidx.compose.ui.input.nestedscroll.nestedScroll
import androidx.compose.ui.input.pointer.PointerEventPass
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.input.pointer.positionChange
import androidx.compose.ui.input.pointer.util.VelocityTracker
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.unit.Velocity
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalSoftwareKeyboardController
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import kotlin.math.abs
import androidx.compose.ui.unit.sp
import kotlinx.coroutines.delay
import java.text.DateFormat
import java.util.Date
import java.util.Locale

/**
 * Standalone multi-window Media Player (`taskAffinity = com.aurex.browser.media`):
 *  - Runs independently alongside Aurex Browser in Split-Screen, Floating Window, and Recents.
 *  - Supports Videos (Folders · All videos · Web-series Playlists) and Audio (Songs · Folders · Playlists).
 *  - Full Hold-to-Select + drag scroll up/down multi-selection (`DragSelect`) and unified
 *    Right = Delete / Left = Share swipe controls (`SwipeActionRow`).
 *  - Zero repeated delete permission popups via optional 1-time All files access (`MANAGE_EXTERNAL_STORAGE`).
 */
class MediaHubActivity : ComponentActivity() {
    companion object {
        @Volatile var live: MediaHubActivity? = null
            private set

        /** Locks the Private Video Vault immediately (e.g., if user pressed Home while playing a hidden video). */
        fun lockVaultNow() {
            val act = live ?: return
            if (android.os.Looper.myLooper() == android.os.Looper.getMainLooper()) {
                if (act.vaultUnlocked) act.setVaultUnlockedState(false)
            } else {
                act.runOnUiThread {
                    if (!act.isDestroyed && act.vaultUnlocked) act.setVaultUnlockedState(false)
                }
            }
        }

        fun absorbOnlinePipToBrowser(): Boolean {
            val act = live ?: return false
            return if (android.os.Looper.myLooper() == android.os.Looper.getMainLooper()) {
                act.handoffOnlinePipToBrowser()
            } else {
                var ok = false
                act.runOnUiThread { ok = act.handoffOnlinePipToBrowser() }
                ok
            }
        }

        fun absorbLocalPipToBrowser(): Boolean {
            val act = live ?: return false
            return if (android.os.Looper.myLooper() == android.os.Looper.getMainLooper()) {
                act.handoffLocalPipToBrowser()
            } else {
                var ok = false
                act.runOnUiThread { ok = act.handoffLocalPipToBrowser() }
                ok
            }
        }

        fun dismissOrphanPipIfNeeded() {
            val act = live ?: return
            if (android.os.Looper.myLooper() == android.os.Looper.getMainLooper()) {
                act.dismissOrphanPip()
            } else {
                act.runOnUiThread { act.dismissOrphanPip() }
            }
        }

        fun dismissSystemPipForMediaTakeover() {
            val act = live ?: return
            if (android.os.Looper.myLooper() == android.os.Looper.getMainLooper()) {
                act.dismissSystemPipForTakeover()
            } else {
                act.runOnUiThread { act.dismissSystemPipForTakeover() }
            }
        }
    }

    private var themeModeState by mutableIntStateOf(ThemeModes.AUTO)
    private var glassState by mutableFloatStateOf(0.86f)
    private var bgGlowState by mutableFloatStateOf(1.0f)
    private var hapticsState by mutableStateOf(true)
    private var hapticLevelState by mutableIntStateOf(3)
    private var glowState by mutableStateOf(true)
    private var swipeRightDeleteState by mutableStateOf(true)
    private var swipeLeftShareState by mutableStateOf(true)

    private var permTick by mutableIntStateOf(0)
    private var scanTick by mutableIntStateOf(0)
    private var toastText by mutableStateOf<String?>(null)
    private var toastId by mutableIntStateOf(0)
    private var vaultUnlocked by mutableStateOf(false)
    private var playingFromVault = false
    private var sharingFromVault = false
    private var pipModeState by mutableStateOf(false)
    private var autoPipEnabled = true
    private var suppressPip = false
    private var suppressPipToken = 0
    private var audioModeFromPip = false
    private var dismissingPipForTakeover = false
    private var returningToHubFromPip = false
    private var pipTransitioningAtMs = 0L
    private var pipEnterRequestedAtMs = 0L
    private var lastPipKey = ""

    private fun hasActiveLocalVideoPip(): Boolean =
        LocalVideoPip.active && !LocalVideoPip.audioOnly && !LocalVideoPip.expandingToFull

    private fun hasActiveOnlineVideoPip(): Boolean =
        OnlineVideoPip.active && !OnlineVideoPip.audioOnly && !OnlineVideoPip.expandingToFull

    private val pendingPipCloseRun = Runnable {
        if (!isDestroyed && !isFinishing &&
            (Build.VERSION.SDK_INT < 26 || !isInPictureInPictureMode) &&
            !lifecycle.currentState.isAtLeast(Lifecycle.State.STARTED) &&
            !audioModeFromPip && !dismissingPipForTakeover
        ) {
            if (LocalVideoPip.active && !LocalVideoPip.audioOnly) LocalVideoPip.close()
            else if (OnlineVideoPip.active && !OnlineVideoPip.audioOnly) OnlineVideoPip.close()
        }
    }

    private val pipReceiver = object : BroadcastReceiver() {
        override fun onReceive(context: Context?, intent: Intent?) {
            if (Build.VERSION.SDK_INT < 26 || !isInPictureInPictureMode) return
            val isLocalPip = LocalVideoPip.active && !LocalVideoPip.audioOnly
            val isOnlinePip = !isLocalPip && OnlineVideoPip.active && !OnlineVideoPip.audioOnly
            if (!isLocalPip && !isOnlinePip) return
            when (intent?.action) {
                MainActivity.ACTION_PIP_PLAY_PAUSE -> {
                    if (!PipSupport.acceptTap(MainActivity.ACTION_PIP_PLAY_PAUSE)) return
                    Haptics.fireDetached(Hx.TAP)
                    if (isLocalPip) LocalVideoPip.togglePlay() else OnlineVideoPip.togglePlay()
                    updatePipParams(force = true)
                }
                MainActivity.ACTION_PIP_AUDIO -> {
                    if (!PipSupport.acceptTap(MainActivity.ACTION_PIP_AUDIO)) return
                    Haptics.fireDetached(Hx.TAP)
                    if (isLocalPip) LocalVideoPip.enterAudioOnly() else OnlineVideoPip.enterAudioOnly()
                    audioModeFromPip = true
                    moveTaskToBack(true)
                }
                MainActivity.ACTION_PIP_NEXT -> {
                    if (!PipSupport.acceptTap(MainActivity.ACTION_PIP_NEXT)) return
                    val canNext = if (isLocalPip) LocalVideoPip.hasNext else OnlineVideoPip.hasNext
                    if (!canNext) return
                    Haptics.fireDetached(Hx.TAP)
                    if (isLocalPip) LocalVideoPip.playNext() else OnlineVideoPip.playNext()
                    updatePipParams(force = true)
                }
                MainActivity.ACTION_PIP_CLOSE -> {
                    if (isLocalPip) LocalVideoPip.close() else OnlineVideoPip.close()
                    moveTaskToBack(true)
                }
            }
        }
    }

    private fun canAutoPipLocalVideo(): Boolean =
        autoPipEnabled && !suppressPip && (
            (hasActiveLocalVideoPip() && LocalVideoPip.isPlaying) ||
            (hasActiveOnlineVideoPip() && OnlineVideoPip.isPlaying)
        )

    private fun buildPipParams(): PictureInPictureParams {
        val useOnline = !hasActiveLocalVideoPip() && hasActiveOnlineVideoPip()
        val ar = (if (useOnline) OnlineVideoPip.aspectRatio else LocalVideoPip.aspectRatio).coerceIn(0.45f, 2.35f)
        val wHint = (ar * 1000f).toInt().coerceAtLeast(450)
        val playingNow = if (useOnline) OnlineVideoPip.isPlaying else LocalVideoPip.isPlaying
        val nextNow = if (useOnline) OnlineVideoPip.hasNext else LocalVideoPip.hasNext
        val srcRect = if (useOnline) OnlineVideoPip.savedScreenRect else LocalVideoPip.savedScreenRect
        val metaTitle = if (useOnline) OnlineVideoPip.title else LocalVideoPip.title
        val metaSub = if (useOnline) OnlineVideoPip.hostLabel.ifBlank { "Aurex Player" } else "Aurex Player"
        val b = PictureInPictureParams.Builder()
            .setAspectRatio(PipSupport.aspect(wHint, 1000))
            .setActions(PipSupport.buildActions(this, playingNow, false, nextNow))
        srcRect?.takeIf { it.width() > 40 && it.height() > 40 }?.let { b.setSourceRectHint(it) }
        PipSupport.applyMeta(b, metaTitle, metaSub)
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
            b.setAutoEnterEnabled(canAutoPipLocalVideo())
            b.setSeamlessResizeEnabled(true)
        }
        return b.build()
    }

    private fun updatePipParams(force: Boolean = false) {
        if (Build.VERSION.SDK_INT < 26 || isDestroyed) return
        if (!packageManager.hasSystemFeature(PackageManager.FEATURE_PICTURE_IN_PICTURE)) return
        val key = "${LocalVideoPip.active}|${LocalVideoPip.audioOnly}|${LocalVideoPip.isPlaying}|${LocalVideoPip.hasNext}|${LocalVideoPip.rectVersion}|" +
            "${OnlineVideoPip.active}|${OnlineVideoPip.audioOnly}|${OnlineVideoPip.isPlaying}|${OnlineVideoPip.hasNext}|${OnlineVideoPip.rectVersion}|${canAutoPipLocalVideo()}"
        if (!force && key == lastPipKey) return
        lastPipKey = key
        runCatching { setPictureInPictureParams(buildPipParams()) }
    }

    private fun suppressAutoPipTemporarily() {
        suppressPip = true
        val tok = ++suppressPipToken
        updatePipParams(force = true)
        window?.decorView?.postDelayed({
            if (tok == suppressPipToken && !isDestroyed) {
                suppressPip = false
                updatePipParams(force = true)
            }
        }, 1_400L)
    }

    internal fun handoffOnlinePipToBrowser(): Boolean {
        if (Build.VERSION.SDK_INT < 26 || !isInPictureInPictureMode) return false
        if (!OnlineVideoPip.active || OnlineVideoPip.audioOnly) return false
        dismissingPipForTakeover = true
        pipModeState = false
        runCatching { moveTaskToBack(true) }
        return true
    }

    internal fun handoffLocalPipToBrowser(): Boolean {
        if (Build.VERSION.SDK_INT < 26 || !isInPictureInPictureMode) return false
        if (!LocalVideoPip.active || LocalVideoPip.audioOnly) return false
        val dv = window?.decorView
        if (dv != null && dv.width > 40 && dv.height > 40) {
            val loc = IntArray(2)
            dv.getLocationOnScreen(loc)
            if (loc[0] != 0 || loc[1] != 0) {
                LocalVideoPip.recordScreenBounds(android.graphics.Rect(loc[0], loc[1], loc[0] + dv.width, loc[1] + dv.height))
            }
        }
        dismissingPipForTakeover = true
        LocalVideoPip.markSilentReuse()
        pipModeState = false
        runCatching { moveTaskToBack(true) }
        return true
    }

    internal fun dismissOrphanPip() {
        if (Build.VERSION.SDK_INT >= 26 && isInPictureInPictureMode) {
            val hasAny = hasActiveLocalVideoPip() || hasActiveOnlineVideoPip()
            if (!hasAny) {
                dismissingPipForTakeover = true
                pipModeState = false
                runCatching { moveTaskToBack(true) }
            }
        }
    }

    internal fun dismissSystemPipForTakeover() {
        suppressAutoPipTemporarily()
        audioModeFromPip = false
        returningToHubFromPip = false
        window?.decorView?.removeCallbacks(pendingPipCloseRun)
        if (Build.VERSION.SDK_INT >= 26 && isInPictureInPictureMode) {
            dismissingPipForTakeover = true
            pipModeState = false
            runCatching { moveTaskToBack(true) }
            window?.decorView?.postDelayed({
                if (!isDestroyed && !isFinishing && isInPictureInPictureMode &&
                    MediaCoordinator.activeOwner != MediaOwner.LOCAL_VIDEO_PIP
                ) {
                    runCatching { moveTaskToBack(true) }
                    window?.decorView?.postDelayed({
                        if (!isDestroyed && !isFinishing && isInPictureInPictureMode &&
                            MediaCoordinator.activeOwner != MediaOwner.LOCAL_VIDEO_PIP
                        ) {
                            runCatching { finish() }
                        }
                    }, 220L)
                }
            }, 180L)
        }
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        setIntent(intent)
        if (!PerfTier.low && Build.VERSION.SDK_INT >= 34) {
            runCatching {
                overrideActivityTransition(
                    OVERRIDE_TRANSITION_OPEN,
                    R.anim.aurex_player_land_close_enter,
                    R.anim.aurex_player_land_close_exit,
                    android.graphics.Color.BLACK
                )
            }
            window?.decorView?.postDelayed({
                if (!isDestroyed && Build.VERSION.SDK_INT >= 34) {
                    runCatching { clearOverrideActivityTransition(OVERRIDE_TRANSITION_OPEN) }
                }
            }, 300L)
        }
        if (Build.VERSION.SDK_INT >= 26 && isInPictureInPictureMode) {
            // User explicitly tapped Aurex Player launcher icon -> stay inside Aurex Player Hub with In-App PiP!
            returningToHubFromPip = true
            if (LocalVideoPip.active) LocalVideoPip.markSilentReuse()
            if (OnlineVideoPip.active) OnlineVideoPip.markSilentReuse()
        }
    }

    override fun startActivity(intent: Intent?, options: Bundle?) {
        suppressAutoPipTemporarily()
        super.startActivity(intent, options)
    }

    @Suppress("DEPRECATION")
    override fun startActivityForResult(intent: Intent, requestCode: Int, options: Bundle?) {
        suppressAutoPipTemporarily()
        super.startActivityForResult(intent, requestCode, options)
    }

    @Suppress("DEPRECATION")
    override fun startIntentSenderForResult(
        intent: android.content.IntentSender,
        requestCode: Int,
        fillInIntent: Intent?,
        flagsMask: Int,
        flagsValues: Int,
        extraFlags: Int,
        options: Bundle?
    ) {
        suppressAutoPipTemporarily()
        super.startIntentSenderForResult(intent, requestCode, fillInIntent, flagsMask, flagsValues, extraFlags, options)
    }

    private fun tryEnterPipOnLeave(fromPause: Boolean = false): Boolean {
        if (Build.VERSION.SDK_INT < 26 || isInPictureInPictureMode) return false
        if (isFinishing || isChangingConfigurations || DeviceAuth.promptActive) return false
        if (audioModeFromPip || dismissingPipForTakeover || !canAutoPipLocalVideo()) return false
        if (fromPause && isInMultiWindowMode) return false
        val nowUp = android.os.SystemClock.uptimeMillis()
        if (nowUp - pipEnterRequestedAtMs < 900L) return true
        if (nowUp - pipTransitioningAtMs < 1_200L) return true
        if (fromPause && !PipSupport.isScreenInteractiveAndUnlocked(this)) return false
        if (!packageManager.hasSystemFeature(PackageManager.FEATURE_PICTURE_IN_PICTURE)) return false
        pipModeState = true
        val ok = runCatching { enterPictureInPictureMode(buildPipParams()) }.getOrDefault(false)
        if (ok) pipEnterRequestedAtMs = nowUp else pipModeState = false
        return ok
    }

    @android.annotation.TargetApi(31)
    override fun onPictureInPictureUiStateChanged(uiState: android.app.PictureInPictureUiState) {
        super.onPictureInPictureUiStateChanged(uiState)
        if (uiState.isTransitioningToPip && canAutoPipLocalVideo()) {
            pipTransitioningAtMs = android.os.SystemClock.uptimeMillis()
            if (vaultUnlocked) setVaultUnlockedState(false)
            pipModeState = true
            window?.decorView?.postDelayed({
                if (!isDestroyed) pipModeState = isInPictureInPictureMode
            }, 1_400L)
        } else if (!isInPictureInPictureMode) {
            pipTransitioningAtMs = 0L
        }
    }

    @android.annotation.TargetApi(31)
    override fun onPictureInPictureRequested(): Boolean {
        if (tryEnterPipOnLeave(fromPause = false)) return true
        return super.onPictureInPictureRequested()
    }

    override fun onUserLeaveHint() {
        super.onUserLeaveHint()
        tryEnterPipOnLeave(fromPause = false)
    }

    override fun onPause() {
        // Handles navigation-pill Quick Switch, Recents -> other app, & notification switches where Android skips onUserLeaveHint().
        tryEnterPipOnLeave(fromPause = true)
        super.onPause()
    }

    override fun onPictureInPictureModeChanged(isInPictureInPictureMode: Boolean, newConfig: Configuration) {
        super.onPictureInPictureModeChanged(isInPictureInPictureMode, newConfig)
        pipTransitioningAtMs = 0L
        pipEnterRequestedAtMs = 0L
        pipModeState = isInPictureInPictureMode
        if (isInPictureInPictureMode) {
            val anyLivePip = hasActiveLocalVideoPip() || hasActiveOnlineVideoPip()
            if (!anyLivePip) {
                dismissingPipForTakeover = true
                pipModeState = false
                runCatching { moveTaskToBack(true) }
                return
            }
            if (vaultUnlocked) setVaultUnlockedState(false)
            window?.decorView?.removeCallbacks(pendingPipCloseRun)
            audioModeFromPip = false
            returningToHubFromPip = false
            updatePipParams(force = true)
        } else {
            if (dismissingPipForTakeover) {
                dismissingPipForTakeover = false
                updatePipParams(force = true)
                return
            }
            if (audioModeFromPip) {
                audioModeFromPip = false
                updatePipParams(force = true)
                return
            }
            if (returningToHubFromPip) {
                returningToHubFromPip = false
                if (LocalVideoPip.active) LocalVideoPip.markSilentReuse()
                if (OnlineVideoPip.active) OnlineVideoPip.markSilentReuse()
                updatePipParams(force = true)
                return
            }
            if (LocalVideoPip.active && !LocalVideoPip.audioOnly) {
                if (lifecycle.currentState.isAtLeast(Lifecycle.State.STARTED)) {
                    LocalVideoPip.openFullPlayer(this, seamlessCut = true)
                } else {
                    window?.decorView?.removeCallbacks(pendingPipCloseRun)
                    window?.decorView?.postDelayed(pendingPipCloseRun, 340L)
                }
            } else if (OnlineVideoPip.active && !OnlineVideoPip.audioOnly) {
                if (lifecycle.currentState.isAtLeast(Lifecycle.State.STARTED)) {
                    OnlineVideoPip.openFullPlayer(this, seamlessCut = true)
                } else {
                    window?.decorView?.removeCallbacks(pendingPipCloseRun)
                    window?.decorView?.postDelayed(pendingPipCloseRun, 340L)
                }
            }
        }
    }

    private var pendingAfterAllFiles: List<MediaEntry>? = null

    private val permLauncher = registerForActivityResult(ActivityResultContracts.RequestMultiplePermissions()) { result ->
        permTick++
        scanTick++
        val anyGranted = result.values.any { it }
        if (anyGranted) {
            Haptics.fire(null, Hx.SUCCESS)
            showToast("Local media access enabled")
        } else {
            Haptics.fire(null, Hx.WARN)
            showToast("Permission needed to scan device folders")
        }
    }

    private val deleteConsentLauncher = registerForActivityResult(ActivityResultContracts.StartIntentSenderForResult()) { res ->
        if (res.resultCode == RESULT_OK) {
            Haptics.fire(null, Hx.SUCCESS)
            showToast("Deleted")
            scanTick++
        }
    }

    private val vaultConsentLauncher = registerForActivityResult(ActivityResultContracts.StartIntentSenderForResult()) { res ->
        if (res.resultCode == RESULT_OK) {
            val committed = VideoVault.commitPending(this)
            Haptics.fire(null, Hx.SUCCESS)
            showToast(if (committed == 1) "Video hidden · Long-pull to unlock" else "Hidden $committed videos · Long-pull to unlock")
            scanTick++
        } else {
            VideoVault.rollbackPending(this)
        }
    }

    private fun setVaultUnlockedState(open: Boolean) {
        vaultUnlocked = open
        window.clearFlags(android.view.WindowManager.LayoutParams.FLAG_SECURE)
        if (!open) VideoVault.clearThumbCache()
    }

    private fun executeHideVideos(targets: List<MediaEntry>) {
        val vids = targets.filter { it.isVideo }
        if (vids.isEmpty()) return
        showToast(if (vids.size == 1) "Hiding video…" else "Hiding ${vids.size} videos…")
        Thread {
            val res = kotlinx.coroutines.runBlocking {
                VideoVault.hideEntries(this@MediaHubActivity, vids)
            }
            runOnUiThread {
                if (isFinishing || isDestroyed) return@runOnUiThread
                when (res) {
                    is VaultHideResult.Hidden -> {
                        Haptics.fire(null, Hx.SUCCESS)
                        showToast(if (res.count == 1) "Video hidden · Long-pull to unlock" else "Hidden ${res.count} videos · Long-pull to unlock")
                        scanTick++
                    }
                    is VaultHideResult.NeedsConsent -> {
                        if (res.directCount > 0) scanTick++
                        runCatching {
                            vaultConsentLauncher.launch(IntentSenderRequest.Builder(res.sender).build())
                        }.onFailure {
                            VideoVault.rollbackPending(this@MediaHubActivity)
                            Haptics.fire(null, Hx.ERROR)
                            showToast("Could not hide video")
                        }
                    }
                    VaultHideResult.Failed -> {
                        Haptics.fire(null, Hx.ERROR)
                        showToast("Could not hide video")
                    }
                }
            }
        }.start()
    }

    private fun syncPrefs() {
        val sp = getSharedPreferences("liquid", Context.MODE_PRIVATE)
        themeModeState = sp.getInt("themeMode", ThemeModes.AUTO).coerceIn(ThemeModes.AUTO, ThemeModes.DARK)
        glassState = sp.getFloat("glass", 0.86f)
        bgGlowState = sp.getFloat("bgGlow", 1.0f).coerceIn(0f, 1f)
        hapticsState = sp.getBoolean("haptics", true)
        hapticLevelState = sp.getInt("hapticLevel", if (hapticsState) 3 else 0).coerceIn(0, 3)
        glowState = sp.getBoolean("glow", true)
        swipeRightDeleteState = sp.getBoolean("swipeDlDelete", true)
        swipeLeftShareState = sp.getBoolean("swipeDlShare", true)
        val bgPlay = sp.getBoolean("backgroundPlay", true)
        autoPipEnabled = bgPlay && sp.getBoolean("autoPip", true)
        PerfTier.applyReducedMotion(sp.getBoolean("reducedMotion", false))
    }

    private fun showToast(msg: String) {
        toastText = msg
        toastId++
    }

    private fun executeDelete(targets: List<MediaEntry>) {
        when (val res = MediaHubStore.deleteEntries(this, targets)) {
            is MediaDeleteResult.Deleted -> {
                Haptics.fire(null, Hx.SUCCESS)
                showToast(if (res.count == 1) "File deleted" else "Deleted ${res.count} files")
                scanTick++
            }
            is MediaDeleteResult.NeedsConsent -> {
                if (res.deletedDirectCount > 0) scanTick++
                runCatching {
                    deleteConsentLauncher.launch(IntentSenderRequest.Builder(res.sender).build())
                }.onFailure {
                    Haptics.fire(null, Hx.ERROR)
                    showToast("Could not delete file")
                }
            }
            MediaDeleteResult.Failed -> {
                Haptics.fire(null, Hx.ERROR)
                showToast("Could not delete file")
            }
        }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        if (resources.configuration.smallestScreenWidthDp < 600) {
            requestedOrientation = android.content.pm.ActivityInfo.SCREEN_ORIENTATION_PORTRAIT
        }
        live = this
        PerfTier.init(applicationContext)
        Haptics.init(applicationContext)
        AppLang.init(applicationContext)
        NotifIsland.init(applicationContext)
        AudioEngine.init(applicationContext)
        syncPrefs()
        val pipFilter = IntentFilter().apply {
            addAction(MainActivity.ACTION_PIP_PLAY_PAUSE)
            addAction(MainActivity.ACTION_PIP_AUDIO)
            addAction(MainActivity.ACTION_PIP_NEXT)
            addAction(MainActivity.ACTION_PIP_CLOSE)
        }
        androidx.core.content.ContextCompat.registerReceiver(
            this, pipReceiver, pipFilter, androidx.core.content.ContextCompat.RECEIVER_NOT_EXPORTED
        )
        val hubInitDark = when (themeModeState) {
            ThemeModes.LIGHT -> false
            ThemeModes.DARK -> true
            else -> (resources.configuration.uiMode and android.content.res.Configuration.UI_MODE_NIGHT_MASK) ==
                android.content.res.Configuration.UI_MODE_NIGHT_YES
        }
        val hubBarStyle = if (hubInitDark) {
            SystemBarStyle.dark(android.graphics.Color.TRANSPARENT)
        } else {
            SystemBarStyle.light(android.graphics.Color.TRANSPARENT, android.graphics.Color.TRANSPARENT)
        }
        enableEdgeToEdge(statusBarStyle = hubBarStyle, navigationBarStyle = hubBarStyle)
        SystemNavBarHelper.apply(this, hubInitDark, hideGesturePill = true)
        val scrollBridge = ViewerScrollBridge()
        val hubComposeView = androidx.compose.ui.platform.ComposeView(this)
        hubComposeView.setViewCompositionStrategy(androidx.compose.ui.platform.ViewCompositionStrategy.DisposeOnViewTreeLifecycleDestroyed)
        hubComposeView.setContent {
                androidx.compose.runtime.CompositionLocalProvider(LocalViewerScrollBridge provides scrollBridge) {
            AurexTheme(
                accent = Color(0xFF0A84FF),
                glass = glassState,
                haptics = hapticsState,
                glow = glowState,
                mode = themeModeState,
                hapticLevel = hapticLevelState,
                bgGlow = bgGlowState
            ) {
                LaunchedEffect(
                    LocalVideoPip.active,
                    LocalVideoPip.audioOnly,
                    LocalVideoPip.isPlaying,
                    LocalVideoPip.hasNext,
                    LocalVideoPip.rectVersion,
                    OnlineVideoPip.active,
                    OnlineVideoPip.audioOnly,
                    OnlineVideoPip.isPlaying,
                    OnlineVideoPip.hasNext,
                    OnlineVideoPip.rectVersion
                ) {
                    updatePipParams()
                }
                if (pipModeState && LocalVideoPip.active && !LocalVideoPip.audioOnly) {
                    val pipExo = LocalVideoPip.player
                    Box(Modifier.fillMaxSize().background(Color.Black), contentAlignment = Alignment.Center) {
                        if (pipExo != null) {
                            AndroidView(
                                factory = { c ->
                                    android.view.TextureView(c).apply {
                                        tag = pipExo
                                        pipExo.setVideoTextureView(this)
                                    }
                                },
                                update = { tv ->
                                    if (tv.tag !== pipExo) {
                                        tv.tag = pipExo
                                        runCatching { pipExo.setVideoTextureView(tv) }
                                    }
                                },
                                modifier = Modifier.fillMaxSize()
                            )
                        }
                    }
                } else if (pipModeState && OnlineVideoPip.active && !OnlineVideoPip.audioOnly) {
                    val pipWeb = OnlineVideoPip.webView
                    Box(Modifier.fillMaxSize().background(Color.Black), contentAlignment = Alignment.Center) {
                        if (pipWeb != null) {
                            AndroidView(
                                factory = { c ->
                                    android.widget.FrameLayout(c).apply {
                                        setBackgroundColor(android.graphics.Color.BLACK)
                                    }
                                },
                                update = { fl ->
                                    if (fl.getChildAt(0) !== pipWeb) {
                                        fl.removeAllViews()
                                        (pipWeb.parent as? android.view.ViewGroup)?.removeView(pipWeb)
                                        fl.addView(pipWeb, android.view.ViewGroup.LayoutParams(-1, -1))
                                        runCatching {
                                            pipWeb.backgroundMediaActive = true
                                            pipWeb.onResume()
                                            pipWeb.resumeTimers()
                                            pipWeb.ensureSeamlessPlayAfterAttach(wasPlaying = OnlineVideoPip.wantPlaying || OnlineVideoPip.isPlaying)
                                            pipWeb.evaluateJavascript(
                                                "(function(){try{var p=window.__lqPip;if(p){p.enter&&p.enter(true);p.revive&&p.revive(false);}}catch(e){}})()",
                                                null
                                            )
                                        }
                                    }
                                },
                                modifier = Modifier.fillMaxSize()
                            )
                        }
                    }
                } else {
                MediaHubScreen(
                    permTick = permTick,
                    scanTick = scanTick,
                    swipeDeleteOn = swipeRightDeleteState,
                    swipeShareOn = swipeLeftShareState,
                    toastText = toastText,
                    toastId = toastId,
                    onClearToast = { toastText = null },
                    onToast = { showToast(it) },
                    onRequestPermission = {
                        val perms = MediaHubStore.requiredPermissions()
                        val needSettings = perms.all { p ->
                            !shouldShowRequestPermissionRationale(p) &&
                                getSharedPreferences("liquid", Context.MODE_PRIVATE).getBoolean("mh_perm_asked_v1", false) &&
                                androidx.core.content.ContextCompat.checkSelfPermission(this, p) != android.content.pm.PackageManager.PERMISSION_GRANTED
                        }
                        if (needSettings) {
                            runCatching {
                                startActivity(
                                    Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS, Uri.parse("package:$packageName"))
                                        .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                                )
                            }
                        } else {
                            getSharedPreferences("liquid", Context.MODE_PRIVATE).edit()
                                .putBoolean("mh_perm_asked_v1", true).apply()
                            permLauncher.launch(perms)
                        }
                    },
                    onOpenAllFilesAccess = { pending ->
                        pendingAfterAllFiles = pending
                        MediaHubStore.markAllFilesAccessAsked(this)
                        if (!MediaHubStore.openAllFilesAccessSettings(this)) {
                            pendingAfterAllFiles = null
                            executeDelete(pending)
                        }
                    },
                    vaultUnlocked = vaultUnlocked,
                    onSetVaultUnlocked = { setVaultUnlockedState(it) },
                    onHideVideos = { targets -> executeHideVideos(targets) },
                    onLaunchVaultPlayer = { items, idx ->
                        playingFromVault = true
                        VideoVault.launchVaultPlayer(this, items, idx)
                    },
                    onMarkVaultSharing = { sharingFromVault = true },
                    onDeleteEntries = { targets -> executeDelete(targets) },
                    onRefresh = { scanTick++ },
                    onFinish = { finish() }
                )
                }
            }
        }
            }
        setContentView(ViewerScrollCaptureHost(this, scrollBridge, hubComposeView))
    }

    override fun finish() {
        if (android.os.Build.VERSION.SDK_INT >= 34) {
            runCatching { overrideActivityTransition(OVERRIDE_TRANSITION_CLOSE, R.anim.aurex_fast_enter, R.anim.aurex_fast_exit) }
        }
        super.finish()
        if (android.os.Build.VERSION.SDK_INT < 34) {
            @Suppress("DEPRECATION")
            runCatching { overridePendingTransition(R.anim.aurex_fast_enter, R.anim.aurex_fast_exit) }
        }
    }

    override fun onStop() {
        super.onStop()
        // Auto-lock the Private Video Vault whenever leaving Aurex Player (unless playing a vault video or sharing)
        if (!playingFromVault && !sharingFromVault && vaultUnlocked) {
            setVaultUnlockedState(false)
        }
    }

    override fun onDestroy() {
        if (live === this) live = null
        window?.decorView?.removeCallbacks(pendingPipCloseRun)
        runCatching { unregisterReceiver(pipReceiver) }
        if (OnlineVideoPip.active && !OnlineVideoPip.expandingToFull) {
            if (isFinishing) {
                if (!BrowserState.handoffOnlinePipIfLive()) {
                    OnlineVideoPip.close(pauseVideo = true, dismissCard = true)
                }
            } else {
                OnlineVideoPip.webView?.let { w ->
                    runCatching { (w.parent as? android.view.ViewGroup)?.removeView(w) }
                }
            }
        }
        VideoVault.clearShareCache(this)
        super.onDestroy()
    }

    override fun onStart() {
        super.onStart()
        window?.decorView?.removeCallbacks(pendingPipCloseRun)
    }

    override fun onResume() {
        super.onResume()
        window?.decorView?.removeCallbacks(pendingPipCloseRun)
        suppressPip = false
        dismissingPipForTakeover = false
        returningToHubFromPip = false
        pipTransitioningAtMs = 0L
        pipEnterRequestedAtMs = 0L
        playingFromVault = false
        sharingFromVault = false
        pipModeState = Build.VERSION.SDK_INT >= 26 && isInPictureInPictureMode
        val absorbed = PlayerActivity.absorbToInternalPip() ||
            MainActivity.absorbLocalPipToMediaHub() ||
            MainActivity.absorbOnlinePipToMediaHub()
        if (!absorbed) {
            if (LocalVideoPip.active && !LocalVideoPip.audioOnly) LocalVideoPip.markSilentReuse()
            if (OnlineVideoPip.active && !OnlineVideoPip.audioOnly) OnlineVideoPip.markSilentReuse()
        }
        syncPrefs()
        syncHubNavBar()
        updatePipParams(force = true)
        PerfTier.refreshSystemMotion(this)
        Haptics.refreshSystemSetting(this)
        permTick++
        val pending = pendingAfterAllFiles
        if (pending != null) {
            pendingAfterAllFiles = null
            if (MediaHubStore.hasInstantDeleteAccess()) {
                executeDelete(pending)
                return
            }
        }
        // Keep process-wide cache silently synced in background (zero Frame-0 jump or sudden video pop-in!).
        if (!vaultUnlocked) {
            MediaHubStore.startLiveSync(this)
            MediaHubStore.requestBackgroundSync(this, force = false)
        }
    }

    private fun syncHubNavBar() {
        val isDark = when (themeModeState) {
            ThemeModes.LIGHT -> false
            ThemeModes.DARK -> true
            else -> (resources.configuration.uiMode and android.content.res.Configuration.UI_MODE_NIGHT_MASK) ==
                android.content.res.Configuration.UI_MODE_NIGHT_YES
        }
        SystemNavBarHelper.apply(this, isDark, hideGesturePill = true, updateWindowBg = false)
    }

    override fun onWindowFocusChanged(hasFocus: Boolean) {
        super.onWindowFocusChanged(hasFocus)
        if (hasFocus && (Build.VERSION.SDK_INT < 26 || !isInPictureInPictureMode)) {
            syncHubNavBar()
        }
    }
}

private enum class MediaHubTab { VIDEOS, AUDIO }

@Composable
private fun MediaHubScreen(
    permTick: Int,
    scanTick: Int,
    swipeDeleteOn: Boolean,
    swipeShareOn: Boolean,
    toastText: String?,
    toastId: Int,
    onClearToast: () -> Unit,
    onToast: (String) -> Unit,
    onRequestPermission: () -> Unit,
    onOpenAllFilesAccess: (List<MediaEntry>) -> Unit,
    vaultUnlocked: Boolean,
    onSetVaultUnlocked: (Boolean) -> Unit,
    onHideVideos: (List<MediaEntry>) -> Unit,
    onLaunchVaultPlayer: (List<VaultVideoItem>, Int) -> Unit,
    onMarkVaultSharing: () -> Unit,
    onDeleteEntries: (List<MediaEntry>) -> Unit,
    onRefresh: () -> Unit,
    onFinish: () -> Unit
) {
    val ctx = LocalContext.current
    val view = LocalView.current
    val style = LocalGlassStyle.current
    val backdrop = remember { GlassBackdrop() }
    val scrollTrack = rememberGlassScrollState()

    var activeTab by remember { mutableStateOf(MediaHubTab.VIDEOS) }
    var videoSubMode by remember { mutableIntStateOf(0) } // 0 = Folders, 1 = All videos, 2 = Playlists
    var audioSubMode by remember { mutableIntStateOf(0) } // 0 = Folders, 1 = Songs, 2 = Playlists
    var openContinueWatching by remember { mutableStateOf(false) }
    var cwFilter by remember { mutableIntStateOf(0) } // 0 = All, 1 = Online, 2 = Local
    var actionEntryFromCw by remember { mutableStateOf(false) }
    var openVideoFolderKey by remember { mutableStateOf<String?>(null) }
    var openVideoPlaylistId by remember { mutableStateOf<String?>(null) }
    var openAudioFolderKey by remember { mutableStateOf<String?>(null) }
    var openAudioPlaylistId by remember { mutableStateOf<String?>(null) } // "__fav__" or playlist id

    var sortMode by remember { mutableStateOf(MediaHubStore.savedSortMode(ctx)) }
    var sortAsc by remember { mutableStateOf(MediaHubStore.savedSortAsc(ctx, sortMode)) }
    var showSortMenu by remember { mutableStateOf(false) }
    var searchOpen by remember { mutableStateOf(false) }
    var searchQuery by remember { mutableStateOf("") }

    val videos = MediaHubStore.cachedVideos
    val audios = MediaHubStore.cachedAudios
    var scanning by remember { mutableStateOf(!MediaHubStore.hasCachedScan) }

    var favUris by remember { mutableStateOf(MediaHubStore.favoriteUris(ctx)) }
    var videoPlaylists by remember { mutableStateOf(MediaHubStore.playlists(ctx, isVideo = true)) }
    var audioPlaylists by remember { mutableStateOf(MediaHubStore.playlists(ctx, isVideo = false)) }
    var recentUris by remember { mutableStateOf(MediaHubStore.recentUris(ctx)) }
    var recentTsMap by remember { mutableStateOf(MediaHubStore.recentTimestamps(ctx)) }
    var onlineWatchList by remember { mutableStateOf(MediaHubStore.cachedOnlineWatch.ifEmpty { MediaHubStore.onlineWatchHistory(ctx) }) }
    var progressTick by remember { mutableIntStateOf(0) }

    // Multi-selection state (Hold-to-Select + drag scroll up/down via DragSelect!)
    var selectedIds by remember { mutableStateOf(emptySet<Int>()) }
    val dragSel = remember { DragSelect() }

    var actionEntry by remember { mutableStateOf<MediaEntry?>(null) }
    var infoEntry by remember { mutableStateOf<MediaEntry?>(null) }
    var confirmDeleteEntries by remember { mutableStateOf<List<MediaEntry>?>(null) }
    var allFilesPromptTargets by remember { mutableStateOf<List<MediaEntry>?>(null) }
    var playlistPickerTargets by remember { mutableStateOf<Pair<Boolean, List<MediaEntry>>?>(null) }
    var newPlaylistIsVideo by remember { mutableStateOf<Boolean?>(null) }
    var renamePlaylistTarget by remember { mutableStateOf<Pair<Boolean, MediaPlaylist>?>(null) }
    var deletePlaylistTarget by remember { mutableStateOf<Pair<Boolean, MediaPlaylist>?>(null) }
    var showAppIconDialog by remember { mutableStateOf(false) }
    var showVaultPinDialog by remember { mutableStateOf(false) }
    var vaultBusy by remember { mutableStateOf(false) }
    var confirmDeleteVaultItems by remember { mutableStateOf<List<VaultVideoItem>?>(null) }
    val uiScope = rememberCoroutineScope()
    var appIconEnabled by remember(permTick) { mutableStateOf(MediaHubStore.isAppIconEnabled(ctx)) }

    val hasVideoPerm = remember(permTick) { MediaHubStore.hasVideoPermission(ctx) }
    val hasAudioPerm = remember(permTick) { MediaHubStore.hasAudioPermission(ctx) }

    // Clear selection whenever user switches tabs, sub-views, or folders
    LaunchedEffect(activeTab, vaultUnlocked, openContinueWatching, cwFilter, videoSubMode, audioSubMode, openVideoFolderKey, openVideoPlaylistId, openAudioFolderKey, openAudioPlaylistId) {
        selectedIds = emptySet()
        if (activeTab != MediaHubTab.VIDEOS && vaultUnlocked) {
            onSetVaultUnlocked(false)
        }
        if (activeTab != MediaHubTab.VIDEOS && openContinueWatching) {
            openContinueWatching = false
        }
    }

    var lastVaultPromptAt by remember { mutableLongStateOf(0L) }
    fun findHostActivity(c: Context): android.app.Activity? {
        var cur: Context? = c
        while (cur is android.content.ContextWrapper) {
            if (cur is android.app.Activity) return cur
            cur = cur.baseContext
        }
        return cur as? android.app.Activity
    }

    fun requestUnlockVault() {
        if (vaultUnlocked) return
        val now = android.os.SystemClock.uptimeMillis()
        if (now - lastVaultPromptAt < 750L) return
        lastVaultPromptAt = now
        val act = findHostActivity(ctx)
        if (act != null && DeviceAuth.isAvailable(act)) {
            DeviceAuth.verify(
                act,
                "Hidden videos",
                "Authenticate with biometric or password to unlock"
            ) { ok ->
                if (ok) {
                    Haptics.fire(view, Hx.SUCCESS)
                    onSetVaultUnlocked(true)
                } else {
                    Haptics.fire(view, Hx.ERROR)
                }
            }
        } else {
            showVaultPinDialog = true
        }
    }

    LaunchedEffect(scanTick) {
        if (!MediaHubStore.hasCachedScan) scanning = true
        if (!MediaHubStore.hasCachedScan || scanTick > 0) {
            MediaHubStore.scan(ctx)
        } else {
            MediaHubStore.startLiveSync(ctx)
        }
        favUris = MediaHubStore.favoriteUris(ctx)
        videoPlaylists = MediaHubStore.playlists(ctx, isVideo = true)
        audioPlaylists = MediaHubStore.playlists(ctx, isVideo = false)
        recentUris = MediaHubStore.recentUris(ctx)
        recentTsMap = MediaHubStore.recentTimestamps(ctx)
        onlineWatchList = MediaHubStore.onlineWatchHistory(ctx)
        progressTick++
        scanning = false
    }
    LaunchedEffect(MediaHubStore.hasCachedScan) {
        if (MediaHubStore.hasCachedScan) scanning = false
    }
    LaunchedEffect(MediaHubStore.favoritesVersion) {
        favUris = MediaHubStore.favoriteUris(ctx)
    }
    LaunchedEffect(MediaHubStore.recentVersion) {
        recentUris = MediaHubStore.recentUris(ctx)
        recentTsMap = MediaHubStore.recentTimestamps(ctx)
        progressTick++
    }
    // Sync Continue Watching & recent progress immediately on EVERY onResume() (zero wait or scroll-to-refresh!)
    LaunchedEffect(permTick) {
        recentUris = MediaHubStore.recentUris(ctx)
        recentTsMap = MediaHubStore.recentTimestamps(ctx)
        onlineWatchList = MediaHubStore.onlineWatchHistory(ctx)
        progressTick++
    }
    LaunchedEffect(MediaHubStore.onlineHistoryVersion) {
        onlineWatchList = MediaHubStore.cachedOnlineWatch.ifEmpty { MediaHubStore.onlineWatchHistory(ctx) }
    }
    LaunchedEffect(onlineWatchList) {
        if (onlineWatchList.isEmpty()) return@LaunchedEffect
        val onlineNow = NetworkAdvisor.isOnline(ctx)
        val slowNow = !onlineNow || NetworkAdvisor.isSlowOrDataSaver(ctx)
        if (onlineNow && !slowNow) {
            onlineWatchList.take(if (PerfTier.low) 2 else 4).forEach { item ->
                if (item.host.isNotBlank()) AurexDns.prewarm(item.host)
            }
        }
        MediaThumbCache.prefetchOnlineThumbs(
            ctx,
            onlineWatchList.take(if (PerfTier.low) 4 else 8).map { it.pageUrl },
            diskOnly = slowNow
        )
    }

    // One-time Home screen shortcut popup ("Aurex Player" + given logo)
    LaunchedEffect(Unit) {
        if (MediaHubStore.shouldShowFirstTimeShortcutPrompt(ctx)) {
            delay(360L)
            showAppIconDialog = true
        }
    }

    LaunchedEffect(toastId) {
        if (toastText != null) {
            delay(2_200L)
            onClearToast()
        }
    }

    // Derived filtered & sorted data
    val q = searchQuery.trim()
    val vaultVideos = remember(VideoVault.version, vaultUnlocked, q, sortMode, sortAsc) {
        if (!vaultUnlocked) emptyList()
        else {
            val raw = VideoVault.list(ctx)
            val filtered = if (q.isEmpty()) raw else raw.filter { it.title.contains(q, true) }
            val cmp = Comparator<VaultVideoItem> { a, b ->
                val primary = when (sortMode) {
                    MediaSort.NEWEST -> a.hiddenAtMs.compareTo(b.hiddenAtMs)
                    MediaSort.NAME -> a.title.compareTo(b.title, ignoreCase = true)
                    MediaSort.SIZE -> a.sizeBytes.compareTo(b.sizeBytes)
                    MediaSort.DURATION -> a.durationMs.compareTo(b.durationMs)
                }
                if (primary != 0) (if (sortAsc) primary else -primary)
                else a.title.compareTo(b.title, ignoreCase = true)
            }
            filtered.sortedWith(cmp)
        }
    }
    val videoByUri = remember(videos) { videos.associateBy { it.uri } }
    val audioByUri = remember(audios) { audios.associateBy { it.uri } }

    val filteredVideos = remember(videos, q, sortMode, sortAsc) {
        val base = if (q.isEmpty()) videos else videos.filter {
            it.title.contains(q, true) || it.folderName.contains(q, true)
        }
        MediaHubStore.sortEntries(base, sortMode, sortAsc)
    }
    val videoFolders = remember(filteredVideos, sortMode, sortAsc) {
        MediaHubStore.buildFolders(filteredVideos, sortMode, sortAsc)
    }
    val openVideoFolder = remember(videoFolders, openVideoFolderKey) {
        openVideoFolderKey?.let { k -> videoFolders.firstOrNull { it.key == k } }
    }
    val openFolderVideos = remember(filteredVideos, openVideoFolderKey, sortMode, sortAsc) {
        val k = openVideoFolderKey ?: return@remember emptyList()
        MediaHubStore.sortEntries(filteredVideos.filter { it.folderKey == k }, sortMode, sortAsc)
    }
    val sortedVideoPlaylists = remember(videoPlaylists, videoByUri, q, sortMode, sortAsc) {
        val base = if (q.isEmpty()) videoPlaylists else videoPlaylists.filter { it.name.contains(q, true) }
        MediaHubStore.sortPlaylists(base, videoByUri, sortMode, sortAsc)
    }
    val openVideoPlaylistObj = remember(videoPlaylists, openVideoPlaylistId) {
        openVideoPlaylistId?.let { id -> videoPlaylists.firstOrNull { it.id == id } }
    }
    val openVideoPlaylistItems = remember(openVideoPlaylistObj, videoByUri, q, sortMode, sortAsc) {
        val base = openVideoPlaylistObj?.uris?.mapNotNull { videoByUri[it] }
            ?.filter { q.isEmpty() || it.title.contains(q, true) || it.folderName.contains(q, true) }
            .orEmpty()
        MediaHubStore.sortEntries(base, sortMode, sortAsc)
    }

    val allContinueWatching = remember(videos, recentUris, recentTsMap, onlineWatchList, progressTick) {
        val merged = ArrayList<ContinueWatchItem>()
        val seenLocal = HashSet<String>()
        val legacyBaseMs = System.currentTimeMillis() - 72L * 3_600_000L
        recentUris.forEachIndexed { idx, u ->
            val item = videoByUri[u] ?: return@forEachIndexed
            if (seenLocal.add(u)) {
                val playedTs = recentTsMap[u] ?: 0L
                val effectiveTs = if (playedTs > 0L) playedTs else (legacyBaseMs - idx * 60_000L)
                merged.add(ContinueWatchItem.Local(item, MediaHubStore.savedProgressMs(ctx, item), effectiveTs))
            }
        }
        for (v in videos) {
            if (v.uri in seenLocal) continue
            val pos = MediaHubStore.savedProgressMs(ctx, v)
            if (pos > 4_000L) {
                seenLocal.add(v.uri)
                val playedTs = recentTsMap[v.uri] ?: 0L
                val effectiveTs = if (playedTs > 0L) playedTs else minOf(v.dateModifiedSec * 1000L, legacyBaseMs)
                merged.add(ContinueWatchItem.Local(v, pos, effectiveTs))
            }
        }
        for (o in onlineWatchList) {
            merged.add(ContinueWatchItem.Online(o))
        }
        merged.sortByDescending { it.sortAtMs }
        merged
    }
    val continueWatching = remember(allContinueWatching) { allContinueWatching.take(12) }
    val filteredContinueWatching = remember(allContinueWatching, cwFilter, q, sortMode, sortAsc) {
        val byKind = when (cwFilter) {
            1 -> allContinueWatching.filterIsInstance<ContinueWatchItem.Online>()
            2 -> allContinueWatching.filterIsInstance<ContinueWatchItem.Local>()
            else -> allContinueWatching
        }
        val bySearch = if (q.isEmpty()) byKind else byKind.filter { cw ->
            when (cw) {
                is ContinueWatchItem.Online ->
                    cw.item.title.contains(q, true) || cw.item.host.contains(q, true) || friendlySiteName(cw.item.host).contains(q, true)
                is ContinueWatchItem.Local ->
                    cw.entry.title.contains(q, true) || cw.entry.folderName.contains(q, true)
            }
        }
        val cmp = when (sortMode) {
            MediaSort.NEWEST -> compareBy<ContinueWatchItem> { it.sortAtMs }
            MediaSort.NAME -> compareBy<ContinueWatchItem> { it.displayTitle.lowercase() }
            MediaSort.DURATION -> compareBy<ContinueWatchItem> { it.totalDurationMs }
            MediaSort.SIZE -> compareBy<ContinueWatchItem> { (it as? ContinueWatchItem.Local)?.entry?.sizeBytes ?: 0L }
        }
        if (sortAsc) bySearch.sortedWith(cmp) else bySearch.sortedWith(cmp.reversed())
    }

    val filteredAudios = remember(audios, q, sortMode, sortAsc) {
        val base = if (q.isEmpty()) audios else audios.filter {
            it.title.contains(q, true) || it.folderName.contains(q, true)
        }
        MediaHubStore.sortEntries(base, sortMode, sortAsc)
    }
    val audioFolders = remember(filteredAudios, sortMode, sortAsc) {
        MediaHubStore.buildFolders(filteredAudios, sortMode, sortAsc)
    }
    val openAudioFolder = remember(audioFolders, openAudioFolderKey) {
        openAudioFolderKey?.let { k -> audioFolders.firstOrNull { it.key == k } }
    }
    val openFolderAudios = remember(filteredAudios, openAudioFolderKey, sortMode, sortAsc) {
        val k = openAudioFolderKey ?: return@remember emptyList()
        MediaHubStore.sortEntries(filteredAudios.filter { it.folderKey == k }, sortMode, sortAsc)
    }
    val favAudios = remember(filteredAudios, favUris, sortMode, sortAsc) {
        MediaHubStore.sortEntries(filteredAudios.filter { it.uri in favUris }, sortMode, sortAsc)
    }
    val sortedAudioPlaylists = remember(audioPlaylists, audioByUri, q, sortMode, sortAsc) {
        val base = if (q.isEmpty()) audioPlaylists else audioPlaylists.filter { it.name.contains(q, true) }
        MediaHubStore.sortPlaylists(base, audioByUri, sortMode, sortAsc)
    }
    val openAudioPlaylistObj = remember(audioPlaylists, openAudioPlaylistId) {
        if (openAudioPlaylistId != null && openAudioPlaylistId != "__fav__") {
            audioPlaylists.firstOrNull { it.id == openAudioPlaylistId }
        } else null
    }
    val openAudioPlaylistTracks = remember(openAudioPlaylistId, openAudioPlaylistObj, favAudios, audioByUri, q, sortMode, sortAsc) {
        when (openAudioPlaylistId) {
            null -> emptyList()
            "__fav__" -> favAudios
            else -> {
                val base = openAudioPlaylistObj?.uris?.mapNotNull { audioByUri[it] }
                    ?.filter { q.isEmpty() || it.title.contains(q, true) || it.folderName.contains(q, true) }
                    .orEmpty()
                MediaHubStore.sortEntries(base, sortMode, sortAsc)
            }
        }
    }

    // Active selectable list for the current view (for Select All & bulk action bar)
    val activeSelectableList: List<MediaEntry> = when {
        activeTab == MediaHubTab.VIDEOS && openVideoFolderKey != null -> openFolderVideos
        activeTab == MediaHubTab.VIDEOS && openVideoPlaylistId != null -> openVideoPlaylistItems
        activeTab == MediaHubTab.VIDEOS && videoSubMode == 1 -> filteredVideos
        activeTab == MediaHubTab.AUDIO && openAudioFolderKey != null -> openFolderAudios
        activeTab == MediaHubTab.AUDIO && openAudioPlaylistId != null -> openAudioPlaylistTracks
        activeTab == MediaHubTab.AUDIO && audioSubMode == 1 -> filteredAudios
        else -> emptyList()
    }
    val inVault = activeTab == MediaHubTab.VIDEOS && vaultUnlocked
    val inContinueWatching = activeTab == MediaHubTab.VIDEOS && !vaultUnlocked && openContinueWatching
    val selectedEntries = remember(inVault, inContinueWatching, activeSelectableList, selectedIds) {
        if (inVault || inContinueWatching || selectedIds.isEmpty()) emptyList() else activeSelectableList.filter { it.selectId in selectedIds }
    }
    val selectedVaultItems = remember(inVault, vaultVideos, selectedIds) {
        if (!inVault || selectedIds.isEmpty()) emptyList() else vaultVideos.filter { it.selectId in selectedIds }
    }
    val selectedCwItems = remember(inContinueWatching, filteredContinueWatching, selectedIds) {
        if (!inContinueWatching || selectedIds.isEmpty()) emptyList() else filteredContinueWatching.filter { it.selectId in selectedIds }
    }
    val selecting = when {
        inVault -> selectedVaultItems.isNotEmpty()
        inContinueWatching -> selectedCwItems.isNotEmpty()
        else -> selectedEntries.isNotEmpty()
    }
    val selectedCount = when {
        inVault -> selectedVaultItems.size
        inContinueWatching -> selectedCwItems.size
        else -> selectedEntries.size
    }
    val allSelected = when {
        inVault -> selecting && vaultVideos.isNotEmpty() && selectedVaultItems.size == vaultVideos.size
        inContinueWatching -> selecting && filteredContinueWatching.isNotEmpty() && selectedCwItems.size == filteredContinueWatching.size
        else -> selecting && activeSelectableList.isNotEmpty() && selectedEntries.size == activeSelectableList.size
    }

    fun toggleSelect(id: Int) {
        selectedIds = if (id in selectedIds) selectedIds - id else selectedIds + id
    }

    /**
     * Unified smart delete pipeline:
     *  - On swipe-right (`skipConfirm = true`): instant silent delete when permitted, or 1-time All-files-access prompt / direct OS consent (zero double popups!).
     *  - On bulk delete (`skipConfirm = false`): if Android needs All-files-access/OS consent, triggers that directly without double confirm; otherwise 1 clean confirm dialog.
     */
    fun requestDelete(targets: List<MediaEntry>, skipConfirm: Boolean) {
        if (targets.isEmpty()) return
        val allSilent = targets.all { MediaHubStore.canDeleteSilently(it) }
        if (MediaHubStore.shouldOfferAllFilesAccess(ctx, targets)) {
            allFilesPromptTargets = targets
            return
        }
        if (!allSilent) {
            // Android's own single MediaStore confirmation dialog will ask once — no redundant Aurex confirm dialog!
            onDeleteEntries(targets)
            return
        }
        if (skipConfirm) {
            onDeleteEntries(targets)
        } else {
            confirmDeleteEntries = targets
        }
    }

    val insideCustomPlaylistObj: Pair<Boolean, MediaPlaylist>? = when {
        activeTab == MediaHubTab.VIDEOS && openVideoPlaylistObj != null -> true to openVideoPlaylistObj
        activeTab == MediaHubTab.AUDIO && openAudioPlaylistObj != null -> false to openAudioPlaylistObj
        else -> null
    }

    val insideDrillDown = (activeTab == MediaHubTab.VIDEOS && (vaultUnlocked || openContinueWatching || openVideoFolderKey != null || openVideoPlaylistId != null)) ||
        (activeTab == MediaHubTab.AUDIO && (openAudioFolderKey != null || openAudioPlaylistId != null))

    val headerTitle = when {
        activeTab == MediaHubTab.VIDEOS && vaultUnlocked -> "Hidden videos"
        activeTab == MediaHubTab.VIDEOS && openContinueWatching -> "Continue watching"
        activeTab == MediaHubTab.VIDEOS && openVideoFolder != null -> openVideoFolder.name
        activeTab == MediaHubTab.VIDEOS && openVideoPlaylistObj != null -> openVideoPlaylistObj.name
        activeTab == MediaHubTab.AUDIO && openAudioFolder != null -> openAudioFolder.name
        activeTab == MediaHubTab.AUDIO && openAudioPlaylistId == "__fav__" -> "Favorites"
        activeTab == MediaHubTab.AUDIO && openAudioPlaylistObj != null -> openAudioPlaylistObj.name
        else -> "Aurex Player"
    }
    val headerSubtitle = when {
        activeTab == MediaHubTab.VIDEOS && vaultUnlocked ->
            "${vaultVideos.size} ${if (vaultVideos.size == 1) "private video" else "private videos"} · Locked"
        activeTab == MediaHubTab.VIDEOS && openContinueWatching -> {
            val onCnt = allContinueWatching.count { it is ContinueWatchItem.Online }
            val locCnt = allContinueWatching.size - onCnt
            "${filteredContinueWatching.size} ${if (filteredContinueWatching.size == 1) "video" else "videos"} · $onCnt online · $locCnt local"
        }
        activeTab == MediaHubTab.VIDEOS && openVideoFolder != null ->
            "${openFolderVideos.size} ${if (openFolderVideos.size == 1) "video" else "videos"} · ${formatBytes(openVideoFolder.totalSize)}"
        activeTab == MediaHubTab.VIDEOS && openVideoPlaylistObj != null ->
            "${openVideoPlaylistItems.size} ${if (openVideoPlaylistItems.size == 1) "episode" else "episodes"}"
        activeTab == MediaHubTab.AUDIO && openAudioFolder != null ->
            "${openFolderAudios.size} ${if (openFolderAudios.size == 1) "song" else "songs"} · ${formatBytes(openAudioFolder.totalSize)}"
        activeTab == MediaHubTab.AUDIO && openAudioPlaylistId != null ->
            "${openAudioPlaylistTracks.size} ${if (openAudioPlaylistTracks.size == 1) "song" else "songs"}"
        activeTab == MediaHubTab.VIDEOS ->
            if (scanning && videos.isEmpty()) "Scanning videos…"
            else "${filteredVideos.size} ${if (filteredVideos.size == 1) "video" else "videos"} · ${videoFolders.size} ${if (videoFolders.size == 1) "folder" else "folders"}"
        else ->
            if (scanning && audios.isEmpty()) "Scanning audio…"
            else "${filteredAudios.size} ${if (filteredAudios.size == 1) "song" else "songs"} · ${audioPlaylists.size + 1} playlists"
    }

    val tabAccent = if (activeTab == MediaHubTab.AUDIO) MusicRed else style.accent

    // Debounce video launches (420 ms) so rapid double-taps never spawn duplicate player transitions.
    var lastVideoLaunchAtMs by remember { mutableLongStateOf(0L) }
    fun guardVideoLaunch(block: () -> Unit) {
        val now = android.os.SystemClock.uptimeMillis()
        if (now - lastVideoLaunchAtMs < 240L) return
        lastVideoLaunchAtMs = now
        block()
    }

    fun copyOnlineLink(item: OnlineWatchItem, fireHaptic: Boolean = true) {
        val link = item.pageUrl.ifBlank { item.streamUrl }.trim()
        if (link.isNotBlank()) {
            val cm = ctx.getSystemService(Context.CLIPBOARD_SERVICE) as? android.content.ClipboardManager
            cm?.setPrimaryClip(android.content.ClipData.newPlainText("URL", link))
            if (fireHaptic) Haptics.fire(view, Hx.SUCCESS)
            onToast("Link copied")
        }
    }

    fun copyLocalVideoLink(entry: MediaEntry, fireHaptic: Boolean = true) {
        val dlUrl = DownloadManager.current?.items?.firstOrNull { dl ->
            dl.publicUri == entry.uri ||
                (entry.path != null && dl.file.absolutePath == entry.path)
        }?.url?.takeIf { it.startsWith("http://", true) || it.startsWith("https://", true) }
        if (!dlUrl.isNullOrBlank()) {
            val cm = ctx.getSystemService(Context.CLIPBOARD_SERVICE) as? android.content.ClipboardManager
            cm?.setPrimaryClip(android.content.ClipData.newPlainText("URL", dlUrl))
            if (fireHaptic) Haptics.fire(view, Hx.SUCCESS)
            onToast("Link copied")
        } else {
            if (fireHaptic) Haptics.fire(view, Hx.TICK)
            onToast("No web link for local video")
        }
    }

    BackHandler {
        when {
            confirmDeleteVaultItems != null -> confirmDeleteVaultItems = null
            showVaultPinDialog -> showVaultPinDialog = false
            showAppIconDialog -> {
                MediaHubStore.markShortcutPromptShown(ctx)
                showAppIconDialog = false
            }
            allFilesPromptTargets != null -> allFilesPromptTargets = null
            confirmDeleteEntries != null -> confirmDeleteEntries = null
            deletePlaylistTarget != null -> deletePlaylistTarget = null
            infoEntry != null -> infoEntry = null
            playlistPickerTargets != null -> playlistPickerTargets = null
            newPlaylistIsVideo != null -> newPlaylistIsVideo = null
            renamePlaylistTarget != null -> renamePlaylistTarget = null
            actionEntry != null -> actionEntry = null
            showSortMenu -> showSortMenu = false
            selecting -> {
                Haptics.fire(view, Hx.TICK)
                selectedIds = emptySet()
            }
            searchOpen -> { searchOpen = false; searchQuery = "" }
            activeTab == MediaHubTab.VIDEOS && vaultUnlocked -> {
                Haptics.fire(view, Hx.WINDOW_CLOSE)
                onSetVaultUnlocked(false)
            }
            activeTab == MediaHubTab.VIDEOS && openContinueWatching -> {
                Haptics.fire(view, Hx.TAP)
                openContinueWatching = false
            }
            activeTab == MediaHubTab.VIDEOS && openVideoFolderKey != null -> {
                Haptics.fire(view, Hx.TAP); openVideoFolderKey = null
            }
            activeTab == MediaHubTab.VIDEOS && openVideoPlaylistId != null -> {
                Haptics.fire(view, Hx.TAP); openVideoPlaylistId = null
            }
            activeTab == MediaHubTab.AUDIO && openAudioFolderKey != null -> {
                Haptics.fire(view, Hx.TAP); openAudioFolderKey = null
            }
            activeTab == MediaHubTab.AUDIO && openAudioPlaylistId != null -> {
                Haptics.fire(view, Hx.TAP); openAudioPlaylistId = null
            }
            else -> onFinish()
        }
    }

    Box(Modifier.fillMaxSize()) {
        // Layer 1: Live GPU-recorded backdrop host (AppBackground + scrolling content)
        GlassBackdropHost(backdrop = backdrop, modifier = Modifier.fillMaxSize()) {
            AppBackground()
            val topPad = 70.dp
            val miniAudioUp = !selecting && !searchOpen && (
        AudioEngine.hasTrack ||
        (LocalVideoPip.active && LocalVideoPip.audioOnly) ||
        (OnlineVideoPip.active && OnlineVideoPip.audioOnly)
    )
            val bottomPad = when {
                selecting -> 116.dp
                miniAudioUp -> 178.dp
                else -> 106.dp
            }
            val isWide = LocalConfiguration.current.screenWidthDp >= 600
            val folderCols = if (isWide) 3 else 2

            val navState = remember(activeTab, vaultUnlocked, openContinueWatching, openVideoFolderKey, openVideoPlaylistId, openAudioFolderKey, openAudioPlaylistId) {
                listOf(activeTab.name, if (vaultUnlocked) "vault" else "", if (openContinueWatching) "cw" else "", openVideoFolderKey.orEmpty(), openVideoPlaylistId.orEmpty(), openAudioFolderKey.orEmpty(), openAudioPlaylistId.orEmpty()).joinToString("|")
            }

            AnimatedContent(
                targetState = navState,
                transitionSpec = {
                    val tDepth = targetState.split('|').drop(1).count { it.isNotEmpty() }
                    val iDepth = initialState.split('|').drop(1).count { it.isNotEmpty() }
                    when {
                        PerfTier.low -> fadeIn(tween(85)) togetherWith fadeOut(tween(70))
                        tDepth > iDepth -> (slideInHorizontally(AurexMotion.SlideInSpring) { it / 5 } + fadeIn(tween(115, easing = AurexMotion.EaseApple))) togetherWith
                            (slideOutHorizontally(tween(90, easing = AurexMotion.EaseExit)) { -it / 8 } + fadeOut(tween(80, easing = AurexMotion.EaseExit)))
                        tDepth < iDepth -> (slideInHorizontally(AurexMotion.SlideInSpring) { -it / 5 } + fadeIn(tween(115, easing = AurexMotion.EaseApple))) togetherWith
                            (slideOutHorizontally(tween(90, easing = AurexMotion.EaseExit)) { it / 8 } + fadeOut(tween(80, easing = AurexMotion.EaseExit)))
                        else -> (fadeIn(tween(115, easing = AurexMotion.EaseApple)) + scaleIn(AurexMotion.SpringSnappy, 0.985f)) togetherWith
                            fadeOut(tween(80, easing = AurexMotion.EaseExit))
                    }
                },
                label = "mediaHubContent"
            ) { _ ->
                if (activeTab == MediaHubTab.VIDEOS) {
                    if (vaultUnlocked) {
                        HiddenVideoVaultView(
                            items = vaultVideos,
                            topPad = topPad,
                            bottomPad = bottomPad,
                            accent = style.accent,
                            scrollTrack = scrollTrack,
                            dragSel = dragSel,
                            selectedIds = selectedIds,
                            onSelectedIds = { selectedIds = it },
                            selecting = selecting,
                            swipeDeleteOn = swipeDeleteOn,
                            swipeShareOn = swipeShareOn,
                            busy = vaultBusy,
                            onTapItem = { idx, item ->
                                if (selecting) toggleSelect(item.selectId)
                                else onLaunchVaultPlayer(vaultVideos, idx)
                            },
                            onUnhide = { item ->
                                if (!vaultBusy) {
                                    vaultBusy = true
                                    uiScope.launch {
                                        val restored = VideoVault.unhideItems(ctx, listOf(item))
                                        vaultBusy = false
                                        if (restored > 0) {
                                            Haptics.fire(view, Hx.SUCCESS)
                                            onToast("Restored to Movies/Aurex")
                                            onRefresh()
                                        } else {
                                            Haptics.fire(view, Hx.ERROR)
                                            onToast("Could not restore video")
                                        }
                                    }
                                }
                            },
                            onShare = { item ->
                                if (!vaultBusy) {
                                    vaultBusy = true
                                    onMarkVaultSharing()
                                    uiScope.launch {
                                        val ok = VideoVault.shareItems(ctx, listOf(item))
                                        vaultBusy = false
                                        if (!ok) {
                                            Haptics.fire(view, Hx.ERROR)
                                            onToast("Could not share video")
                                        }
                                    }
                                }
                            },
                            onDelete = { item -> confirmDeleteVaultItems = listOf(item) }
                        )
                    } else if (openContinueWatching) {
                        val cwListState = rememberLazyListState()
                        RegisterLazyListForScrollCapture(cwListState)
                        LaunchedEffect(cwFilter, sortMode, sortAsc) { cwListState.scrollToItem(0) }
                        val onlineCount = remember(allContinueWatching) { allContinueWatching.count { it is ContinueWatchItem.Online } }
                        val localCount = allContinueWatching.size - onlineCount
                        fun refreshCwState() {
                            recentUris = MediaHubStore.recentUris(ctx)
                            recentTsMap = MediaHubStore.recentTimestamps(ctx)
                            onlineWatchList = MediaHubStore.onlineWatchHistory(ctx)
                            progressTick++
                        }
                        val cwIds = remember(filteredContinueWatching) { filteredContinueWatching.map { it.selectId } }
                        LazyColumn(
                            state = cwListState,
                            modifier = Modifier
                                .fillMaxSize()
                                .statusBarsPadding()
                                .navigationBarsPadding()
                                .edgeSwipeBack(enabled = !selecting && !dragSel.active) {
                                    Haptics.fire(view, Hx.TAP)
                                    openContinueWatching = false
                                }
                                .liquidOverscrollJelly()
                                .liquidScrollTrack(scrollTrack)
                                .dragSelect(
                                    ds = dragSel,
                                    listState = cwListState,
                                    ids = { cwIds },
                                    selection = { selectedIds },
                                    onSelection = { selectedIds = it }
                                ),
                            contentPadding = PaddingValues(start = 16.dp, end = 16.dp, top = 64.dp, bottom = bottomPad),
                            verticalArrangement = Arrangement.spacedBy(10.dp)
                        ) {
                            item(key = "cwControls") {
                                GlassSegmented(
                                    options = listOf("All (${allContinueWatching.size})", "Online ($onlineCount)", "Local ($localCount)"),
                                    selected = cwFilter,
                                    onSelect = { cwFilter = it },
                                    modifier = Modifier.fillMaxWidth()
                                )
                            }
                            if (filteredContinueWatching.isEmpty()) {
                                item(key = "cwEmpty") {
                                    EmptyState(
                                        icon = AppleIcons.History,
                                        title = if (q.isNotEmpty()) "No matching history" else "Nothing in Continue watching",
                                        subtitle = when {
                                            q.isNotEmpty() -> "Try a different title, site, or folder name."
                                            cwFilter == 1 -> "Online videos watched in normal tabs appear here for 7 days."
                                            cwFilter == 2 -> "Local videos you play or pause will appear here."
                                            else -> "Videos you watch in Aurex Player or Browser appear here."
                                        }
                                    )
                                }
                            } else {
                                items(filteredContinueWatching, key = { it.itemKey }) { cw ->
                                    val isSel = cw.selectId in selectedIds
                                    SwipeActionRow(
                                        enabled = (swipeDeleteOn || swipeShareOn) && !selecting && !dragSel.active,
                                        deleteOn = swipeDeleteOn,
                                        shareOn = swipeShareOn,
                                        canShare = true,
                                        deleteIcon = AppleIcons.Delete,
                                        deleteDesc = "Remove from history",
                                        onDelete = {
                                            when (cw) {
                                                is ContinueWatchItem.Online -> MediaHubStore.removeOnlineWatch(ctx, cw.item.key)
                                                is ContinueWatchItem.Local -> MediaHubStore.removeLocalRecent(ctx, cw.entry)
                                            }
                                            refreshCwState()
                                            onToast("Removed from Continue watching")
                                        },
                                        onShare = {
                                            when (cw) {
                                                is ContinueWatchItem.Online -> MediaHubStore.shareOnlineLinks(ctx, listOf(cw.item))
                                                is ContinueWatchItem.Local -> MediaHubStore.shareEntries(ctx, listOf(cw.entry))
                                            }
                                        },
                                        onShareBlocked = {},
                                        cornerDp = VerticalCardRadius,
                                        modifier = Modifier
                                            .animateItem(placementSpec = spring(dampingRatio = 0.85f, stiffness = 440f))
                                            .trackRow(cw.selectId, dragSel)
                                    ) {
                                        ContinueWatchingHistoryRow(
                                            cw = cw,
                                            accent = style.accent,
                                            selecting = selecting,
                                            selected = isSel,
                                            scrollTrack = scrollTrack,
                                            onTap = {
                                                if (selecting) {
                                                    toggleSelect(cw.selectId)
                                                } else {
                                                    when (cw) {
                                                        is ContinueWatchItem.Online -> guardVideoLaunch { MediaHubStore.launchOnlineWatch(ctx, cw.item) }
                                                        is ContinueWatchItem.Local -> guardVideoLaunch {
                                                            MediaHubStore.launchVideo(ctx, cw.entry)
                                                            refreshCwState()
                                                        }
                                                    }
                                                }
                                            },
                                            onMore = {
                                                when (cw) {
                                                    is ContinueWatchItem.Online -> copyOnlineLink(cw.item)
                                                    is ContinueWatchItem.Local -> {
                                                        actionEntryFromCw = true
                                                        actionEntry = cw.entry
                                                    }
                                                }
                                            }
                                        )
                                    }
                                }
                            }
                        }
                    } else if (openVideoFolderKey != null || openVideoPlaylistId != null) {
                        val list = if (openVideoFolderKey != null) openFolderVideos else openVideoPlaylistItems
                        val listState = rememberLazyListState()
                        val vidSubIds = remember(list) { list.map { it.selectId } }
                        RegisterLazyListForScrollCapture(listState)
                        LaunchedEffect(sortMode, sortAsc) { listState.scrollToItem(0) }
                        LazyColumn(
                            state = listState,
                            modifier = Modifier
                                .fillMaxSize()
                                .statusBarsPadding()
                                .navigationBarsPadding()
                                .liquidOverscrollJelly()
                                .liquidScrollTrack(scrollTrack)
                                .dragSelect(
                                    ds = dragSel,
                                    listState = listState,
                                    ids = { vidSubIds },
                                    selection = { selectedIds },
                                    onSelection = { selectedIds = it }
                                ),
                            contentPadding = PaddingValues(start = 16.dp, end = 16.dp, top = 64.dp, bottom = bottomPad),
                            verticalArrangement = Arrangement.spacedBy(10.dp)
                        ) {
                            if (list.isEmpty()) {
                                item(key = "emptyVidSub") {
                                    EmptyState(
                                        AppleIcons.Video,
                                        if (openVideoPlaylistId != null) "No episodes yet" else "No videos here",
                                        if (openVideoPlaylistId != null) "Hold any videos in All videos or Folders to add episodes here."
                                        else "Try another search or folder."
                                    )
                                }
                            } else {
                                itemsIndexed(list, key = { _, it -> it.uri }) { idx, entry ->
                                    val prog = remember(entry.uri, progressTick) { MediaHubStore.savedProgressMs(ctx, entry) }
                                    val isSel = entry.selectId in selectedIds
                                    SwipeActionRow(
                                        enabled = (swipeDeleteOn || swipeShareOn) && !selecting && !dragSel.active,
                                        deleteOn = swipeDeleteOn,
                                        shareOn = swipeShareOn,
                                        canShare = true,
                                        springBackOnDelete = !MediaHubStore.canDeleteSilently(entry),
                                        onDelete = { requestDelete(listOf(entry), skipConfirm = true) },
                                        onShare = { MediaHubStore.shareEntries(ctx, listOf(entry)) },
                                        onShareBlocked = {},
                                        cornerDp = VerticalCardRadius,
                                        modifier = Modifier
                                            .animateItem(placementSpec = spring(dampingRatio = 0.85f, stiffness = 440f))
                                            .trackRow(entry.selectId, dragSel)
                                    ) {
                                        VideoMediaRow(
                                            entry = entry,
                                            progressMs = prog,
                                            accent = style.accent,
                                            selecting = selecting,
                                            selected = isSel,
                                            scrollTrack = scrollTrack,
                                            onTap = {
                                                if (selecting) toggleSelect(entry.selectId)
                                                else guardVideoLaunch {
                                                    MediaHubStore.launchVideoQueue(ctx, list, idx)
                                                    recentUris = MediaHubStore.recentUris(ctx)
                                                }
                                            },
                                            onMore = { actionEntry = entry }
                                        )
                                    }
                                }
                            }
                        }
                    } else {
                        // ── Videos Root (Long-Pull Down to Unlock Private Video Vault + Continue Watching + Folders / All videos / Playlists) ──
                        val rootVidState = rememberLazyListState()
                        RegisterLazyListForScrollCapture(rootVidState)
                        LaunchedEffect(sortMode, sortAsc) { rootVidState.scrollToItem(0) }
                        val density = LocalDensity.current
                        // True discreet Long-Pull: ~160dp finger drag before hint appears, ~310dp full pull to arm unlock!
                        val vaultTriggerPx = with(density) { 156.dp.toPx() }
                        val vaultMaxPullPx = with(density) { 196.dp.toPx() }
                        var vaultPullPx by remember { mutableFloatStateOf(0f) }
                        var vaultArmed by remember { mutableStateOf(false) }
                        LaunchedEffect(videoSubMode, selecting, searchOpen, vaultUnlocked) {
                            vaultPullPx = 0f
                            vaultArmed = false
                        }
                        val vaultPullAnimState = animateFloatAsState(
                            targetValue = vaultPullPx,
                            animationSpec = AurexMotion.SpringSnappy,
                            label = "vaultPullPx"
                        )
                        fun finishVaultPull() {
                            val shouldUnlock = vaultArmed || vaultPullPx >= vaultTriggerPx
                            vaultPullPx = 0f
                            vaultArmed = false
                            if (shouldUnlock) {
                                requestUnlockVault()
                            }
                        }
                        val vaultNestedScroll = remember(selecting, searchOpen, vaultTriggerPx, vaultMaxPullPx) {
                            object : NestedScrollConnection {
                                override fun onPreScroll(available: Offset, source: NestedScrollSource): Offset {
                                    if (source == NestedScrollSource.UserInput && vaultPullPx > 0f && available.y < 0f) {
                                        val next = (vaultPullPx + available.y * 0.72f).coerceAtLeast(0f)
                                        val consumedY = next - vaultPullPx
                                        vaultPullPx = next
                                        if (vaultPullPx < vaultTriggerPx) vaultArmed = false
                                        return Offset(0f, consumedY)
                                    }
                                    return Offset.Zero
                                }

                                override fun onPostScroll(consumed: Offset, available: Offset, source: NestedScrollSource): Offset {
                                    if (source != NestedScrollSource.UserInput || selecting || searchOpen) return Offset.Zero
                                    val atTop = !rootVidState.canScrollBackward
                                    if (atTop && available.y > 0f) {
                                        val next = (vaultPullPx + available.y * 0.50f).coerceIn(0f, vaultMaxPullPx)
                                        vaultPullPx = next
                                        val armedNow = next >= vaultTriggerPx
                                        if (armedNow && !vaultArmed) {
                                            vaultArmed = true
                                            Haptics.fire(view, Hx.THRESHOLD)
                                        } else if (!armedNow) {
                                            vaultArmed = false
                                        }
                                        return Offset(0f, available.y)
                                    }
                                    return Offset.Zero
                                }

                                override suspend fun onPreFling(available: Velocity): Velocity {
                                    if (vaultPullPx > 0f || vaultArmed) {
                                        finishVaultPull()
                                    }
                                    return Velocity.Zero
                                }
                            }
                        }
                        Box(
                            Modifier
                                .fillMaxSize()
                                .nestedScroll(vaultNestedScroll)
                                .pointerInput(selecting, searchOpen) {
                                    awaitPointerEventScope {
                                        while (true) {
                                            val ev = awaitPointerEvent(PointerEventPass.Final)
                                            if (vaultPullPx > 0f && ev.changes.none { it.pressed }) {
                                                finishVaultPull()
                                            }
                                        }
                                    }
                                }
                        ) {
                        LazyColumn(
                            state = rootVidState,
                            modifier = Modifier
                                .fillMaxSize()
                                .graphicsLayer {
                                    val vp = vaultPullAnimState.value
                                    if (vp > 0.5f) {
                                        translationY = (vp * 0.42f).coerceAtMost(72f * density.density)
                                    }
                                }
                                .statusBarsPadding()
                                .navigationBarsPadding()
                                .liquidScrollTrack(scrollTrack)
                                .dragSelect(
                                    ds = dragSel,
                                    listState = rootVidState,
                                    ids = remember(filteredVideos) { val ids = filteredVideos.map { it.selectId }; { ids } },
                                    selection = { selectedIds },
                                    onSelection = { selectedIds = it },
                                    enabled = videoSubMode == 1
                                ),
                            contentPadding = PaddingValues(start = 16.dp, end = 16.dp, top = topPad, bottom = bottomPad),
                            verticalArrangement = Arrangement.spacedBy(VerticalCardGap)
                        ) {
                            if (!hasVideoPerm) {
                                item(key = "vidPermCard") {
                                    PermissionPromptCard(
                                        accent = style.accent,
                                        title = "Access local videos & music",
                                        subtitle = "Allow permission to browse videos and songs stored on your device. Aurex Downloads work even without it.",
                                        onAllow = onRequestPermission
                                    )
                                }
                            }
                            if (q.isEmpty() && (!selecting || dragSel.active) && continueWatching.isNotEmpty()) {
                                item(key = "continueWatching") {
                                    val cwHeadKey = continueWatching.firstOrNull()?.itemKey
                                    val cwHeadAt = continueWatching.firstOrNull()?.sortAtMs ?: 0L
                                    // Fresh LazyListState(0, 0) when the newest video changes: lastKnownFirstItemKey is null on Frame 0,
                                    // so LazyRow never anchors to the previous first item and never hides new videos off-screen to the left.
                                    val cwRowState = remember(cwHeadKey) { LazyListState(0, 0) }
                                    LaunchedEffect(cwHeadKey, cwHeadAt, permTick) {
                                        if (cwHeadKey != null) {
                                            cwRowState.scrollToItem(0, 0)
                                            withFrameNanos { }
                                            if (cwRowState.firstVisibleItemIndex != 0 || cwRowState.firstVisibleItemScrollOffset != 0) {
                                                cwRowState.scrollToItem(0, 0)
                                            }
                                        }
                                    }
                                    Column(Modifier.fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(10.dp)) {
                                        AurexSectionHeader(
                                            title = "Continue watching",
                                            actionLabel = "Show all",
                                            onAction = {
                                                cwFilter = 0
                                                openContinueWatching = true
                                            },
                                            modifier = Modifier.padding(horizontal = 2.dp)
                                        )
                                        LazyRow(
                                            state = cwRowState,
                                            horizontalArrangement = Arrangement.spacedBy(10.dp),
                                            contentPadding = PaddingValues(horizontal = 2.dp)
                                        ) {
                                            items(continueWatching, key = { it.itemKey }) { cw ->
                                                SwipeUpDeleteCard(
                                                    itemKey = cw.itemKey,
                                                    onDelete = {
                                                        when (cw) {
                                                            is ContinueWatchItem.Online -> {
                                                                MediaHubStore.removeOnlineWatch(ctx, cw.item.key)
                                                                onlineWatchList = MediaHubStore.onlineWatchHistory(ctx)
                                                            }
                                                            is ContinueWatchItem.Local -> {
                                                                MediaHubStore.removeLocalRecent(ctx, cw.entry)
                                                                recentUris = MediaHubStore.recentUris(ctx)
                                                                recentTsMap = MediaHubStore.recentTimestamps(ctx)
                                                                progressTick++
                                                            }
                                                        }
                                                        onToast("Removed from Continue watching")
                                                    },
                                                    modifier = Modifier.animateItem(
                                                        placementSpec = spring(dampingRatio = 0.85f, stiffness = 440f)
                                                    )
                                                ) {
                                                    when (cw) {
                                                        is ContinueWatchItem.Local -> ContinueWatchingCard(
                                                            entry = cw.entry,
                                                            progressMs = cw.posMs,
                                                            accent = style.accent,
                                                            onPlay = {
                                                                guardVideoLaunch {
                                                                    MediaHubStore.launchVideo(ctx, cw.entry)
                                                                    recentUris = MediaHubStore.recentUris(ctx)
                                                                    recentTsMap = MediaHubStore.recentTimestamps(ctx)
                                                                }
                                                            },
                                                            onHold = { copyLocalVideoLink(cw.entry, fireHaptic = false) }
                                                        )
                                                        is ContinueWatchItem.Online -> OnlineContinueWatchingCard(
                                                            item = cw.item,
                                                            accent = style.accent,
                                                            onPlay = { guardVideoLaunch { MediaHubStore.launchOnlineWatch(ctx, cw.item) } },
                                                            onOpenWebsite = { MediaHubStore.openOnlineWebsite(ctx, cw.item) },
                                                            onHold = { copyOnlineLink(cw.item, fireHaptic = false) }
                                                        )
                                                    }
                                                }
                                            }
                                        }
                                    }
                                }
                            }
                            item(key = "vidSubSeg") {
                                GlassSegmented(
                                    options = listOf("Folders", "All videos", "Playlists"),
                                    selected = videoSubMode,
                                    onSelect = { videoSubMode = it },
                                    modifier = Modifier.fillMaxWidth()
                                )
                            }
                            when (videoSubMode) {
                                0 -> {
                                    if (filteredVideos.isEmpty()) {
                                        item(key = "vidEmptyF") {
                                            EmptyState(
                                                icon = AppleIcons.Video,
                                                title = if (scanning) "Scanning videos…" else if (q.isNotEmpty()) "No matching videos" else "No videos found",
                                                subtitle = if (hasVideoPerm) "Downloaded and local device videos will appear here."
                                                else "Grant local media access above to browse device videos, or download videos in Aurex Browser."
                                            )
                                        }
                                    } else {
                                        val rows = videoFolders.chunked(folderCols)
                                        items(rows, key = { r -> "vf_" + r.joinToString("_") { it.key } }) { rowItems ->
                                            Row(
                                                Modifier
                                                    .fillMaxWidth()
                                                    .animateItem(placementSpec = spring(dampingRatio = 0.85f, stiffness = 440f)),
                                                horizontalArrangement = Arrangement.spacedBy(10.dp)
                                            ) {
                                                rowItems.forEach { folder ->
                                                    VideoFolderCard(
                                                        folder = folder,
                                                        accent = style.accent,
                                                        scrollTrack = scrollTrack,
                                                        modifier = Modifier.weight(1f),
                                                        onClick = { openVideoFolderKey = folder.key }
                                                    )
                                                }
                                                repeat(folderCols - rowItems.size) { Spacer(Modifier.weight(1f)) }
                                            }
                                        }
                                    }

                                }
                                1 -> {
                                    if (filteredVideos.isEmpty()) {
                                        item(key = "vidEmptyAll") {
                                            EmptyState(
                                                icon = AppleIcons.Video,
                                                title = if (scanning) "Scanning videos…" else if (q.isNotEmpty()) "No matching videos" else "No videos found",
                                                subtitle = "Hold any video and drag to select multiple files."
                                            )
                                        }
                                    } else {
                                        itemsIndexed(filteredVideos, key = { _, it -> it.uri }) { idx, entry ->
                                            val prog = remember(entry.uri, progressTick) { MediaHubStore.savedProgressMs(ctx, entry) }
                                            val isSel = entry.selectId in selectedIds
                                            SwipeActionRow(
                                                enabled = (swipeDeleteOn || swipeShareOn) && !selecting && !dragSel.active,
                                                deleteOn = swipeDeleteOn,
                                                shareOn = swipeShareOn,
                                                canShare = true,
                                                springBackOnDelete = !MediaHubStore.canDeleteSilently(entry),
                                                onDelete = { requestDelete(listOf(entry), skipConfirm = true) },
                                                onShare = { MediaHubStore.shareEntries(ctx, listOf(entry)) },
                                                onShareBlocked = {},
                                                cornerDp = VerticalCardRadius,
                                                modifier = Modifier
                                                    .animateItem(placementSpec = spring(dampingRatio = 0.85f, stiffness = 440f))
                                                    .trackRow(entry.selectId, dragSel)
                                            ) {
                                                VideoMediaRow(
                                                    entry = entry,
                                                    progressMs = prog,
                                                    accent = style.accent,
                                                    selecting = selecting,
                                                    selected = isSel,
                                                    scrollTrack = scrollTrack,
                                                    onTap = {
                                                        if (selecting) toggleSelect(entry.selectId)
                                                        else guardVideoLaunch {
                                                            MediaHubStore.launchVideoQueue(ctx, filteredVideos, idx)
                                                            recentUris = MediaHubStore.recentUris(ctx)
                                                        }
                                                    },
                                                    onMore = { actionEntry = entry }
                                                )
                                            }
                                        }
                                    }
                                }
                                else -> {
                                    // ── Video Playlists (Web Series & Collections!) ──
                                    item(key = "newVidPlBar") {
                                        Row(
                                            Modifier.fillMaxWidth().padding(top = 2.dp),
                                            verticalAlignment = Alignment.CenterVertically
                                        ) {
                                            Text(
                                                "Series & playlists",
                                                color = TextSecondary,
                                                fontSize = 12.5.sp,
                                                fontWeight = FontWeight.SemiBold,
                                                modifier = Modifier.weight(1f).padding(start = 4.dp)
                                            )
                                            GlassPillButton(
                                                text = "+ New playlist",
                                                onClick = { newPlaylistIsVideo = true },
                                                accent = true
                                            )
                                        }
                                    }
                                    if (sortedVideoPlaylists.isEmpty()) {
                                        item(key = "noVidPl") {
                                            Box(
                                                Modifier
                                                    .fillMaxWidth()
                                                    .groupedSurface(CardShape, reactive = false)
                                                    .padding(horizontal = 18.dp, vertical = 24.dp),
                                                contentAlignment = Alignment.Center
                                            ) {
                                                Text(
                                                    "Group web series episodes or movies into playlists for back-to-back playback.",
                                                    color = TextSecondary,
                                                    fontSize = 13.sp,
                                                    lineHeight = 18.sp,
                                                    textAlign = TextAlign.Center
                                                )
                                            }
                                        }
                                    } else {
                                        items(sortedVideoPlaylists, key = { it.id }) { pl ->
                                            val plItems = pl.uris.mapNotNull { videoByUri[it] }
                                            SwipeActionRow(
                                                enabled = swipeDeleteOn,
                                                deleteOn = swipeDeleteOn,
                                                shareOn = false,
                                                canShare = false,
                                                springBackOnDelete = true,
                                                onDelete = { deletePlaylistTarget = true to pl },
                                                onShare = {},
                                                onShareBlocked = {},
                                                cornerDp = VerticalCardRadius,
                                                modifier = Modifier.animateItem(placementSpec = spring(dampingRatio = 0.85f, stiffness = 440f))
                                            ) {
                                                CustomPlaylistRow(
                                                    playlist = pl,
                                                    itemCount = plItems.size,
                                                    unitSingular = "episode",
                                                    unitPlural = "episodes",
                                                    accent = style.accent,
                                                    preview = plItems.firstOrNull(),
                                                    scrollTrack = scrollTrack,
                                                    onOpen = { openVideoPlaylistId = pl.id },
                                                    onPlay = {
                                                        if (plItems.isNotEmpty()) {
                                                            MediaHubStore.launchVideoQueue(ctx, plItems, 0)
                                                            recentUris = MediaHubStore.recentUris(ctx)
                                                        } else onToast("Playlist is empty")
                                                    },
                                                    onRename = { renamePlaylistTarget = true to pl }
                                                )
                                            }
                                        }
                                    }
                                }
                            }
                        }
                        // Discreet Long-Pull Private Video Vault indicator (0 recompositions when idle!)
                        val revealStart = 0.52f
                        val showVaultPill by remember(vaultTriggerPx) {
                            derivedStateOf { (vaultPullAnimState.value / vaultTriggerPx) > revealStart }
                        }
                        if (showVaultPill) {
                            val armedVis by remember(vaultTriggerPx) {
                                derivedStateOf { (vaultPullAnimState.value / vaultTriggerPx) >= 0.98f }
                            }
                            Row(
                                Modifier
                                    .align(Alignment.TopCenter)
                                    .statusBarsPadding()
                                    .padding(top = 64.dp)
                                    .graphicsLayer {
                                        val pf = (vaultPullAnimState.value / vaultTriggerPx).coerceIn(0f, 1f)
                                        val vis = ((pf - revealStart) / (1f - revealStart)).coerceIn(0f, 1f)
                                        alpha = vis
                                        translationY = (vis * 24f).coerceAtMost(24f)
                                        val sc = 0.88f + 0.12f * vis
                                        scaleX = sc
                                        scaleY = sc
                                    }
                                    .liquidGlass(Capsule, 1.18f, 0.05f, reactive = false)
                                    .padding(horizontal = 14.dp, vertical = 8.dp),
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.spacedBy(8.dp)
                            ) {
                                Box(
                                    Modifier
                                        .size(24.dp)
                                        .clip(CircleShape)
                                        .drawBehind {
                                            val pf = (vaultPullAnimState.value / vaultTriggerPx).coerceIn(0f, 1f)
                                            drawCircle(if (armedVis) style.accent else style.accent.copy(alpha = 0.18f + 0.35f * pf))
                                        },
                                    contentAlignment = Alignment.Center
                                ) {
                                    Icon(
                                        if (armedVis) AppleIcons.LockOpen else AppleIcons.Lock,
                                        null,
                                        tint = Color.White,
                                        modifier = Modifier.size(13.dp)
                                    )
                                }
                                Text(
                                    if (armedVis) "Release to unlock hidden videos" else "Keep pulling for hidden videos",
                                    color = TextPrimary,
                                    fontSize = 12.5.sp,
                                    fontWeight = FontWeight.SemiBold,
                                    maxLines = 1
                                )
                            }
                        }
                        }
                    }
                } else {
                    // ── Audio Tab (Folders · Songs · Playlists — NO Albums / NO Artists) ──
                    if (openAudioFolderKey != null || openAudioPlaylistId != null) {
                        val trackList = if (openAudioFolderKey != null) openFolderAudios else openAudioPlaylistTracks
                        val audSubState = rememberLazyListState()
                        RegisterLazyListForScrollCapture(audSubState)
                        LaunchedEffect(sortMode, sortAsc) { audSubState.scrollToItem(0) }
                        LazyColumn(
                            state = audSubState,
                            modifier = Modifier
                                .fillMaxSize()
                                .statusBarsPadding()
                                .navigationBarsPadding()
                                .liquidOverscrollJelly()
                                .liquidScrollTrack(scrollTrack)
                                .dragSelect(
                                    ds = dragSel,
                                    listState = audSubState,
                                    ids = remember(trackList) { val ids = trackList.map { it.selectId }; { ids } },
                                    selection = { selectedIds },
                                    onSelection = { selectedIds = it }
                                ),
                            contentPadding = PaddingValues(start = 16.dp, end = 16.dp, top = topPad, bottom = bottomPad),
                            verticalArrangement = Arrangement.spacedBy(10.dp)
                        ) {
                            if (trackList.isNotEmpty() && (!selecting || dragSel.active)) {
                                item(key = "audSubPlayBar") {
                                    AudioQuickPlayRow(
                                        onPlayAll = { MediaHubStore.launchAudioQueue(ctx, trackList, 0, shuffle = false) },
                                        onShuffle = {
                                            val start = trackList.indices.random()
                                            MediaHubStore.launchAudioQueue(ctx, trackList, start, shuffle = true)
                                        }
                                    )
                                }
                            }
                            if (trackList.isEmpty()) {
                                item(key = "audSubEmpty") {
                                    EmptyState(
                                        icon = AppleIcons.MusicNote,
                                        title = if (openAudioPlaylistId == "__fav__") "No favorite songs yet" else "No songs here",
                                        subtitle = if (openAudioPlaylistId == "__fav__") "Tap the star on any song to keep it here."
                                        else if (openAudioPlaylistId != null) "Hold songs in Songs or Folders to add them to this playlist."
                                        else "Try a different search."
                                    )
                                }
                            } else {
                                itemsIndexed(trackList, key = { _, it -> it.uri }) { idx, entry ->
                                    val isSel = entry.selectId in selectedIds
                                    SwipeActionRow(
                                        enabled = (swipeDeleteOn || swipeShareOn) && !selecting && !dragSel.active,
                                        deleteOn = swipeDeleteOn,
                                        shareOn = swipeShareOn,
                                        canShare = true,
                                        springBackOnDelete = !MediaHubStore.canDeleteSilently(entry),
                                        onDelete = { requestDelete(listOf(entry), skipConfirm = true) },
                                        onShare = { MediaHubStore.shareEntries(ctx, listOf(entry)) },
                                        onShareBlocked = {},
                                        cornerDp = VerticalCardRadius,
                                        modifier = Modifier
                                            .animateItem(placementSpec = spring(dampingRatio = 0.85f, stiffness = 440f))
                                            .trackRow(entry.selectId, dragSel)
                                    ) {
                                        AudioMediaRow(
                                            entry = entry,
                                            isFav = entry.uri in favUris,
                                            selecting = selecting,
                                            selected = isSel,
                                            scrollTrack = scrollTrack,
                                            onTap = {
                                                if (selecting) toggleSelect(entry.selectId)
                                                else MediaHubStore.launchAudioQueue(ctx, trackList, idx, shuffle = false)
                                            },
                                            onToggleFav = { favUris = MediaHubStore.toggleFavorite(ctx, entry.uri) },
                                            onMore = { actionEntry = entry }
                                        )
                                    }
                                }
                            }
                        }
                    } else {
                        val rootAudState = rememberLazyListState()
                        RegisterLazyListForScrollCapture(rootAudState)
                        LaunchedEffect(sortMode, sortAsc) { rootAudState.scrollToItem(0) }
                        LazyColumn(
                            state = rootAudState,
                            modifier = Modifier
                                .fillMaxSize()
                                .statusBarsPadding()
                                .navigationBarsPadding()
                                .liquidOverscrollJelly()
                                .liquidScrollTrack(scrollTrack)
                                .dragSelect(
                                    ds = dragSel,
                                    listState = rootAudState,
                                    ids = remember(filteredAudios) { val ids = filteredAudios.map { it.selectId }; { ids } },
                                    selection = { selectedIds },
                                    onSelection = { selectedIds = it },
                                    enabled = audioSubMode == 1
                                ),
                            contentPadding = PaddingValues(start = 16.dp, end = 16.dp, top = topPad, bottom = bottomPad),
                            verticalArrangement = Arrangement.spacedBy(VerticalCardGap)
                        ) {
                            if (!hasAudioPerm) {
                                item(key = "audPermCard") {
                                    PermissionPromptCard(
                                        accent = MusicRed,
                                        title = "Access local music & audio",
                                        subtitle = "Allow permission to organize local MP3, M4A, FLAC & OGG files into folders and playlists.",
                                        onAllow = onRequestPermission
                                    )
                                }
                            }
                            item(key = "audSubSeg") {
                                GlassSegmented(
                                    options = listOf("Folders", "Songs", "Playlists"),
                                    selected = audioSubMode,
                                    onSelect = { audioSubMode = it },
                                    modifier = Modifier.fillMaxWidth()
                                )
                            }
                            when (audioSubMode) {
                                0 -> {
                                    if (audioFolders.isEmpty()) {
                                        item(key = "audFEmpty") {
                                            EmptyState(AppleIcons.FolderZip, "No audio folders", "Grant local media access or download audio in Aurex.")
                                        }
                                    } else {
                                        items(audioFolders, key = { it.key }) { folder ->
                                            Box(Modifier.animateItem(placementSpec = spring(dampingRatio = 0.85f, stiffness = 440f))) {
                                                AudioFolderRow(
                                                    folder = folder,
                                                    scrollTrack = scrollTrack,
                                                    onClick = { openAudioFolderKey = folder.key }
                                                )
                                            }
                                        }
                                    }

                                }
                                1 -> {
                                    if (filteredAudios.isNotEmpty() && (!selecting || dragSel.active)) {
                                        item(key = "audPlayBar") {
                                            AudioQuickPlayRow(
                                                onPlayAll = { MediaHubStore.launchAudioQueue(ctx, filteredAudios, 0, shuffle = false) },
                                                onShuffle = {
                                                    val start = filteredAudios.indices.random()
                                                    MediaHubStore.launchAudioQueue(ctx, filteredAudios, start, shuffle = true)
                                                }
                                            )
                                        }
                                    }
                                    if (filteredAudios.isEmpty()) {
                                        item(key = "audEmpty") {
                                            EmptyState(
                                                icon = AppleIcons.MusicNote,
                                                title = if (scanning) "Scanning audio…" else if (q.isNotEmpty()) "No matching songs" else "No audio files found",
                                                subtitle = if (hasAudioPerm) "Downloaded and local songs will appear here."
                                                else "Grant local media access above to scan your music library."
                                            )
                                        }
                                    } else {
                                        itemsIndexed(filteredAudios, key = { _, it -> it.uri }) { idx, entry ->
                                            val isSel = entry.selectId in selectedIds
                                            SwipeActionRow(
                                                enabled = (swipeDeleteOn || swipeShareOn) && !selecting && !dragSel.active,
                                                deleteOn = swipeDeleteOn,
                                                shareOn = swipeShareOn,
                                                canShare = true,
                                                springBackOnDelete = !MediaHubStore.canDeleteSilently(entry),
                                                onDelete = { requestDelete(listOf(entry), skipConfirm = true) },
                                                onShare = { MediaHubStore.shareEntries(ctx, listOf(entry)) },
                                                onShareBlocked = {},
                                                cornerDp = VerticalCardRadius,
                                                modifier = Modifier
                                                    .animateItem(placementSpec = spring(dampingRatio = 0.85f, stiffness = 440f))
                                                    .trackRow(entry.selectId, dragSel)
                                            ) {
                                                AudioMediaRow(
                                                    entry = entry,
                                                    isFav = entry.uri in favUris,
                                                    selecting = selecting,
                                                    selected = isSel,
                                                    scrollTrack = scrollTrack,
                                                    onTap = {
                                                        if (selecting) toggleSelect(entry.selectId)
                                                        else MediaHubStore.launchAudioQueue(ctx, filteredAudios, idx, shuffle = false)
                                                    },
                                                    onToggleFav = { favUris = MediaHubStore.toggleFavorite(ctx, entry.uri) },
                                                    onMore = { actionEntry = entry }
                                                )
                                            }
                                        }
                                    }
                                }
                                else -> {
                                    item(key = "favPlaylistCard") {
                                        PlaylistHeroRow(
                                            icon = AppleIcons.Star,
                                            tint = MusicRed,
                                            title = "Favorites",
                                            subtitle = "${favAudios.size} ${if (favAudios.size == 1) "song" else "songs"}",
                                            canPlay = favAudios.isNotEmpty(),
                                            onOpen = { openAudioPlaylistId = "__fav__" },
                                            onPlay = { MediaHubStore.launchAudioQueue(ctx, favAudios, 0, shuffle = false) }
                                        )
                                    }
                                    item(key = "newPlBtn") {
                                        Row(
                                            Modifier.fillMaxWidth().padding(top = 2.dp),
                                            verticalAlignment = Alignment.CenterVertically
                                        ) {
                                            Text(
                                                "Your playlists",
                                                color = TextSecondary,
                                                fontSize = 12.5.sp,
                                                fontWeight = FontWeight.SemiBold,
                                                modifier = Modifier.weight(1f).padding(start = 4.dp)
                                            )
                                            GlassPillButton(
                                                text = "+ New playlist",
                                                onClick = { newPlaylistIsVideo = false },
                                                accentColor = MusicRed
                                            )
                                        }
                                    }
                                    if (sortedAudioPlaylists.isEmpty()) {
                                        item(key = "noCustomPl") {
                                            Box(
                                                Modifier
                                                    .fillMaxWidth()
                                                    .groupedSurface(CardShape, reactive = false)
                                                    .padding(horizontal = 18.dp, vertical = 22.dp),
                                                contentAlignment = Alignment.Center
                                            ) {
                                                Text(
                                                    "Create playlists to organize your music your way.",
                                                    color = TextSecondary,
                                                    fontSize = 13.sp,
                                                    textAlign = TextAlign.Center
                                                )
                                            }
                                        }
                                    } else {
                                        items(sortedAudioPlaylists, key = { it.id }) { pl ->
                                            val plTracks = pl.uris.mapNotNull { audioByUri[it] }
                                            SwipeActionRow(
                                                enabled = swipeDeleteOn,
                                                deleteOn = swipeDeleteOn,
                                                shareOn = false,
                                                canShare = false,
                                                springBackOnDelete = true,
                                                onDelete = { deletePlaylistTarget = false to pl },
                                                onShare = {},
                                                onShareBlocked = {},
                                                cornerDp = VerticalCardRadius,
                                                modifier = Modifier.animateItem(placementSpec = spring(dampingRatio = 0.85f, stiffness = 440f))
                                            ) {
                                                CustomPlaylistRow(
                                                    playlist = pl,
                                                    itemCount = plTracks.size,
                                                    unitSingular = "song",
                                                    unitPlural = "songs",
                                                    accent = MusicRed,
                                                    preview = plTracks.firstOrNull(),
                                                    scrollTrack = scrollTrack,
                                                    onOpen = { openAudioPlaylistId = pl.id },
                                                    onPlay = {
                                                        if (plTracks.isNotEmpty()) MediaHubStore.launchAudioQueue(ctx, plTracks, 0, shuffle = false)
                                                        else onToast("Playlist is empty")
                                                    },
                                                    onRename = { renamePlaylistTarget = false to pl }
                                                )
                                            }
                                        }
                                    }
                                }
                            }
                        }
                    }
                }
            }
        }

        // Layer 2: Floating Apple Liquid Glass Header + Bottom Dock + Popovers & Dialogs
        CompositionLocalProvider(LocalGlassBackdrop provides backdrop) {
            ScrollEdgeBlur(
                isTop = true,
                active = true,
                height = 88.dp,
                strength = 0.88f,
                modifier = Modifier.align(Alignment.TopCenter)
            )

            val mhScrollBridge = LocalViewerScrollBridge.current
            // Floating Header (morphs smoothly into Selection Header while selecting!)
            AnimatedContent(
                targetState = selecting,
                modifier = Modifier
                    .align(Alignment.TopCenter)
                    .statusBarsPadding()
                    .onGloballyPositioned { coords ->
                        if (coords.isAttached) {
                            mhScrollBridge?.updateActiveViewport(coords.boundsInWindow().bottom.toInt(), -1)
                        }
                    },
                transitionSpec = {
                    (fadeIn(tween(105, easing = AurexMotion.EaseApple)) + scaleIn(AurexMotion.SpringSnappy, 0.97f)) togetherWith
                        fadeOut(tween(75, easing = AurexMotion.EaseExit))
                },
                label = "mhHeaderMorph"
            ) { isSelMode ->
                if (isSelMode) {
                    val selTotal = when {
                        inVault -> vaultVideos.size
                        inContinueWatching -> filteredContinueWatching.size
                        else -> activeSelectableList.size
                    }
                    UnifiedSelectionHeader(
                        count = selectedCount,
                        total = selTotal,
                        allSelected = allSelected,
                        accent = tabAccent,
                        onCancel = { selectedIds = emptySet() },
                        onToggleSelectAll = {
                            selectedIds = if (allSelected) {
                                emptySet()
                            } else if (inVault) {
                                vaultVideos.map { it.selectId }.toSet()
                            } else if (inContinueWatching) {
                                filteredContinueWatching.map { it.selectId }.toSet()
                            } else {
                                activeSelectableList.map { it.selectId }.toSet()
                            }
                        }
                    )
                } else {
                    MediaHubTopBar(
                        title = headerTitle,
                        subtitle = headerSubtitle,
                        showBack = insideDrillDown,
                        scanning = scanning,
                        onBack = {
                            when {
                                activeTab == MediaHubTab.VIDEOS && vaultUnlocked -> {
                                    Haptics.fire(view, Hx.WINDOW_CLOSE)
                                    onSetVaultUnlocked(false)
                                }
                                activeTab == MediaHubTab.VIDEOS && openContinueWatching -> {
                                    Haptics.fire(view, Hx.TAP)
                                    openContinueWatching = false
                                }
                                activeTab == MediaHubTab.VIDEOS && openVideoFolderKey != null -> openVideoFolderKey = null
                                activeTab == MediaHubTab.VIDEOS && openVideoPlaylistId != null -> openVideoPlaylistId = null
                                activeTab == MediaHubTab.AUDIO && openAudioFolderKey != null -> openAudioFolderKey = null
                                activeTab == MediaHubTab.AUDIO && openAudioPlaylistId != null -> openAudioPlaylistId = null
                            }
                        },
                        onSort = { showSortMenu = true },
                        onRefresh = {
                            Haptics.fire(view, Hx.TAP)
                            onRefresh()
                        },
                        onSettings = {
                            if (vaultUnlocked) onSetVaultUnlocked(false)
                            Haptics.fire(view, Hx.WINDOW_OPEN)
                            val openIntent = Intent(ctx, MainActivity::class.java)
                                .putExtra(MainActivity.EXTRA_OPEN, "player_settings")
                                .addFlags(Intent.FLAG_ACTIVITY_REORDER_TO_FRONT or Intent.FLAG_ACTIVITY_SINGLE_TOP)
                            val opts = android.app.ActivityOptions.makeCustomAnimation(
                                ctx, R.anim.aurex_fast_enter, R.anim.aurex_fast_exit
                            ).toBundle()
                            runCatching { ctx.startActivity(openIntent, opts) }
                                .onFailure { runCatching { ctx.startActivity(openIntent) } }
                        }
                    )
                }
            }

            ScrollEdgeBlur(
                isTop = false,
                active = true,
                height = 96.dp,
                strength = 0.86f,
                modifier = Modifier.align(Alignment.BottomCenter)
            )

            // Unified In-App Floating Video PiP: NEVER unmount on batch-select so playback stays 100% seamless!
            val pipBottomClear = if (selecting) 104.dp else 92.dp
            if (LocalVideoPip.active && !LocalVideoPip.audioOnly) {
                key(LocalVideoPip.attachToken) {
                    LocalVideoPipOverlay(bottomClearDp = pipBottomClear)
                }
            } else if (OnlineVideoPip.active && !OnlineVideoPip.audioOnly) {
                key(OnlineVideoPip.attachToken) {
                    OnlineVideoPipOverlay(bottomClearDp = pipBottomClear)
                }
            }

            // Floating Now Playing Mini-Player Bar + Bottom Dock
            Column(
                modifier = Modifier
                    .align(Alignment.BottomCenter)
                    .comfortableNavOrImePadding()
                    .padding(horizontal = 16.dp, vertical = 12.dp),
                horizontalAlignment = Alignment.CenterHorizontally,
                verticalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                val isLocalVidAudio = LocalVideoPip.active && LocalVideoPip.audioOnly
                val isOnlineVidAudio = !isLocalVidAudio && OnlineVideoPip.active && OnlineVideoPip.audioOnly
                AnimatedVisibility(
                    visible = !selecting && !searchOpen && (AudioEngine.hasTrack || isLocalVidAudio || isOnlineVidAudio),
                    enter = fadeIn(tween(120, easing = AurexMotion.EaseApple)) +
                        slideInVertically(AurexMotion.SlideInSpring) { it / 2 } +
                        scaleIn(AurexMotion.SpringBloom, initialScale = 0.95f),
                    exit = fadeOut(tween(85, easing = AurexMotion.EaseExit)) +
                        slideOutVertically(tween(85, easing = AurexMotion.EaseExit)) { it / 2 }
                ) {
                    MediaNowPlayingMiniBar(
                        isVideoAudio = isLocalVidAudio || isOnlineVidAudio,
                        isOnlineVideoAudio = isOnlineVidAudio,
                        onOpen = {
                            Haptics.fire(view, Hx.WINDOW_OPEN)
                            when {
                                isLocalVidAudio -> LocalVideoPip.openFullPlayer(ctx)
                                isOnlineVidAudio -> OnlineVideoPip.openFullPlayer(ctx)
                                else -> {
                                    val openIntent = Intent(ctx, AudioPlayerActivity::class.java)
                                        .putExtra(AudioPlayerActivity.EXTRA_OPEN_CURRENT, true)
                                        .addFlags(Intent.FLAG_ACTIVITY_REORDER_TO_FRONT or Intent.FLAG_ACTIVITY_SINGLE_TOP)
                                    val opts = android.app.ActivityOptions.makeCustomAnimation(
                                        ctx, R.anim.aurex_fast_enter, R.anim.aurex_fast_exit
                                    ).toBundle()
                                    runCatching { ctx.startActivity(openIntent, opts) }
                                        .onFailure { runCatching { ctx.startActivity(openIntent) } }
                                }
                            }
                        },
                        onRestorePip = {
                            Haptics.fire(view, Hx.WINDOW_OPEN)
                            if (isOnlineVidAudio) OnlineVideoPip.restoreVideoPip() else LocalVideoPip.restoreVideoPip()
                        },
                        onToggle = {
                            val willPlay = when {
                                isLocalVidAudio -> !LocalVideoPip.isPlaying
                                isOnlineVidAudio -> !OnlineVideoPip.isPlaying
                                else -> !AudioEngine.isPlaying
                            }
                            Haptics.fire(view, if (willPlay) Hx.TOGGLE_ON else Hx.TOGGLE_OFF)
                            when {
                                isLocalVidAudio -> LocalVideoPip.togglePlay()
                                isOnlineVidAudio -> OnlineVideoPip.togglePlay()
                                else -> AudioEngine.togglePlayPause()
                            }
                        },
                        onNext = {
                            Haptics.fire(view, Hx.TICK)
                            when {
                                isLocalVidAudio -> LocalVideoPip.playNext()
                                isOnlineVidAudio -> OnlineVideoPip.playNext()
                                else -> AudioEngine.skipNext()
                            }
                        },
                        onClose = {
                            Haptics.fire(view, Hx.WINDOW_CLOSE)
                            when {
                                isLocalVidAudio -> LocalVideoPip.close()
                                isOnlineVidAudio -> OnlineVideoPip.close()
                                else -> AudioEngine.stopAndClear(ctx)
                            }
                        }
                    )
                }

                AnimatedContent(
                    targetState = selecting,
                transitionSpec = {
                    (fadeIn(tween(110, easing = AurexMotion.EaseApple)) + slideInVertically(AurexMotion.SlideInSpring) { it / 2 }) togetherWith
                        (fadeOut(tween(80, easing = AurexMotion.EaseExit)) + slideOutVertically(tween(80, easing = AurexMotion.EaseExit)) { it / 2 })
                },
                label = "mhBottomMorph"
            ) { isSelMode ->
                if (isSelMode && inVault) {
                    VaultBulkActionBar(
                        accent = style.accent,
                        onUnhide = {
                            val targets = selectedVaultItems
                            selectedIds = emptySet()
                            if (targets.isNotEmpty() && !vaultBusy) {
                                vaultBusy = true
                                uiScope.launch {
                                    val restored = VideoVault.unhideItems(ctx, targets)
                                    vaultBusy = false
                                    if (restored > 0) {
                                        Haptics.fire(view, Hx.SUCCESS)
                                        onToast(
                                            if (restored == 1) "Restored to Movies/Aurex"
                                            else "Restored $restored videos to Movies/Aurex"
                                        )
                                        onRefresh()
                                    } else {
                                        Haptics.fire(view, Hx.ERROR)
                                        onToast("Could not restore videos")
                                    }
                                }
                            }
                        },
                        onShare = {
                            val targets = selectedVaultItems
                            selectedIds = emptySet()
                            if (targets.isNotEmpty() && !vaultBusy) {
                                vaultBusy = true
                                onMarkVaultSharing()
                                uiScope.launch {
                                    val ok = VideoVault.shareItems(ctx, targets)
                                    vaultBusy = false
                                    if (!ok) {
                                        Haptics.fire(view, Hx.ERROR)
                                        onToast("Could not share videos")
                                    }
                                }
                            }
                        },
                        onDelete = {
                            val targets = selectedVaultItems
                            selectedIds = emptySet()
                            if (targets.isNotEmpty()) confirmDeleteVaultItems = targets
                        }
                    )
                } else if (isSelMode && inContinueWatching) {
                    val selLocal = selectedCwItems.filterIsInstance<ContinueWatchItem.Local>().map { it.entry }
                    val selOnline = selectedCwItems.filterIsInstance<ContinueWatchItem.Online>().map { it.item }
                    val allLocal = selectedCwItems.isNotEmpty() && selOnline.isEmpty()
                    ContinueWatchingBulkActionBar(
                        accent = style.accent,
                        showHide = allLocal,
                        showCopy = !allLocal && selOnline.isNotEmpty(),
                        onCopyOrHide = {
                            selectedIds = emptySet()
                            if (allLocal) {
                                onHideVideos(selLocal)
                            } else if (selOnline.isNotEmpty()) {
                                val links = selOnline.mapNotNull { it.pageUrl.ifBlank { it.streamUrl }.takeIf { u -> u.isNotBlank() } }.joinToString("\n")
                                if (links.isNotBlank()) {
                                    val cm = ctx.getSystemService(Context.CLIPBOARD_SERVICE) as? android.content.ClipboardManager
                                    cm?.setPrimaryClip(android.content.ClipData.newPlainText("URL", links))
                                    Haptics.fire(view, Hx.SUCCESS)
                                    onToast(if (selOnline.size == 1) "Link copied" else "${selOnline.size} links copied")
                                }
                            }
                        },
                        onShare = {
                            selectedIds = emptySet()
                            when {
                                selOnline.isNotEmpty() && selLocal.isEmpty() -> MediaHubStore.shareOnlineLinks(ctx, selOnline)
                                selLocal.isNotEmpty() && selOnline.isEmpty() -> MediaHubStore.shareEntries(ctx, selLocal)
                                selOnline.isNotEmpty() -> MediaHubStore.shareOnlineLinks(ctx, selOnline)
                            }
                        },
                        onRemove = {
                            val totalRemoved = selectedCwItems.size
                            if (selOnline.isNotEmpty()) MediaHubStore.removeOnlineWatches(ctx, selOnline.map { it.key }.toSet())
                            if (selLocal.isNotEmpty()) MediaHubStore.removeLocalRecents(ctx, selLocal)
                            recentUris = MediaHubStore.recentUris(ctx)
                            recentTsMap = MediaHubStore.recentTimestamps(ctx)
                            onlineWatchList = MediaHubStore.onlineWatchHistory(ctx)
                            progressTick++
                            selectedIds = emptySet()
                            Haptics.fire(view, Hx.WARN)
                            onToast(
                                if (totalRemoved == 1) "Removed from Continue watching"
                                else "Removed $totalRemoved items from Continue watching"
                            )
                        }
                    )
                } else if (isSelMode) {
                    val inPl = insideCustomPlaylistObj
                    MediaBulkActionBar(
                        accent = tabAccent,
                        inCustomPlaylist = inPl != null,
                        canHide = selectedEntries.isNotEmpty() && selectedEntries.all { it.isVideo },
                        onHide = {
                            val targets = selectedEntries
                            selectedIds = emptySet()
                            onHideVideos(targets)
                        },
                        onPlaylist = {
                            val targets = selectedEntries
                            if (inPl != null) {
                                val (isVid, pl) = inPl
                                val uris = targets.map { it.uri }.toSet()
                                if (isVid) videoPlaylists = MediaHubStore.removeManyFromPlaylist(ctx, true, pl.id, uris)
                                else audioPlaylists = MediaHubStore.removeManyFromPlaylist(ctx, false, pl.id, uris)
                                selectedIds = emptySet()
                                Haptics.fire(view, Hx.TOGGLE_OFF)
                                onToast("Removed ${targets.size} from ${pl.name}")
                            } else if (targets.isNotEmpty()) {
                                playlistPickerTargets = (targets.first().isVideo) to targets
                            }
                        },
                        onShare = {
                            val targets = selectedEntries
                            selectedIds = emptySet()
                            MediaHubStore.shareEntries(ctx, targets)
                        },
                        onDelete = {
                            val targets = selectedEntries
                            selectedIds = emptySet()
                            requestDelete(targets, skipConfirm = false)
                        }
                    )
                } else {
                    MediaHubBottomDock(
                        activeTab = activeTab,
                        searchOpen = searchOpen,
                        searchQuery = searchQuery,
                        onSelectTab = { next ->
                            if (activeTab != next) {
                                Haptics.fire(view, Hx.TICK)
                                activeTab = next
                            } else {
                                if (next == MediaHubTab.VIDEOS) {
                                    if (vaultUnlocked) onSetVaultUnlocked(false)
                                    openVideoFolderKey = null; openVideoPlaylistId = null
                                } else {
                                    openAudioFolderKey = null; openAudioPlaylistId = null
                                }
                            }
                        },
                        onSearchOpen = {
                            Haptics.fire(view, Hx.TAP)
                            searchOpen = true
                        },
                        onSearchQuery = { searchQuery = it },
                        onSearchClose = {
                            Haptics.fire(view, Hx.TICK)
                            searchOpen = false
                            searchQuery = ""
                        }
                    )
                }
            }
            }

            // ── Clean Sort Popover (NO ugly "Sort by" header text!) ──
            LiquidFloatingWindow(
                visible = showSortMenu,
                onDismiss = { showSortMenu = false },
                fromTop = true,
                anchorOffset = 64.dp
            ) {
                Column(Modifier.fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(2.dp)) {
                    MediaSort.values().forEach { opt ->
                        val sel = sortMode == opt
                        val optIcon = when (opt) {
                            MediaSort.NEWEST -> AppleIcons.History
                            MediaSort.NAME -> AppleIcons.Article
                            MediaSort.SIZE -> AppleIcons.Archive
                            MediaSort.DURATION -> AppleIcons.PlayCircle
                        }
                        val dirTag = when (opt) {
                            MediaSort.NEWEST -> if (sortAsc) "Oldest" else "Newest"
                            MediaSort.NAME -> if (sortAsc) "A–Z" else "Z–A"
                            MediaSort.SIZE -> if (sortAsc) "Smallest" else "Largest"
                            MediaSort.DURATION -> if (sortAsc) "Shortest" else "Longest"
                        }
                        GlowPress(
                            onClick = {
                                Haptics.fire(view, Hx.TICK)
                                if (sortMode == opt) {
                                    val flipped = !sortAsc
                                    sortAsc = flipped
                                    MediaHubStore.saveSort(ctx, opt, flipped)
                                } else {
                                    val defAsc = MediaHubStore.defaultAscFor(opt)
                                    sortMode = opt
                                    sortAsc = defAsc
                                    MediaHubStore.saveSort(ctx, opt, defAsc)
                                }
                                showSortMenu = false
                            },
                            shape = RoundedCornerShape(14.dp),
                            haptic = false,
                            modifier = Modifier
                                .fillMaxWidth()
                                .then(
                                    if (sel) Modifier.background(tabAccent.copy(alpha = 0.14f), RoundedCornerShape(14.dp))
                                    else Modifier
                                )
                        ) {
                            Row(
                                Modifier.fillMaxWidth().padding(horizontal = 10.dp, vertical = 9.dp),
                                verticalAlignment = Alignment.CenterVertically
                            ) {
                                Icon(
                                    optIcon,
                                    null,
                                    tint = if (sel) tabAccent else TextSecondary,
                                    modifier = Modifier.size(16.dp)
                                )
                                Spacer(Modifier.width(10.dp))
                                Text(
                                    opt.label,
                                    color = if (sel) tabAccent else TextPrimary,
                                    fontSize = 13.5.sp,
                                    fontWeight = if (sel) FontWeight.SemiBold else FontWeight.Medium,
                                    modifier = Modifier.weight(1f)
                                )
                                if (sel) {
                                    Text(
                                        dirTag,
                                        color = tabAccent.copy(alpha = 0.85f),
                                        fontSize = 11.sp,
                                        fontWeight = FontWeight.SemiBold
                                    )
                                    Spacer(Modifier.width(4.dp))
                                    Icon(
                                        if (sortAsc) AppleIcons.ChevronUp else AppleIcons.ChevronDown,
                                        null,
                                        tint = tabAccent,
                                        modifier = Modifier.size(14.dp)
                                    )
                                }
                            }
                        }
                    }
                }
            }

            // ── Clean Floating Item Action Menu (local files; NO popup window on Continue Watching online cards!) ──
            var shownActionEntry by remember { mutableStateOf<MediaEntry?>(null) }
    if (actionEntry != null) shownActionEntry = actionEntry
            LiquidFloatingWindow(
                visible = actionEntry != null,
                onDismiss = { actionEntry = null; actionEntryFromCw = false },
                fromTop = false,
                anchorOffset = 82.dp
            ) {
                val entry = shownActionEntry
                if (entry != null) {
                    val isFav = entry.uri in favUris
                    val inPl = insideCustomPlaylistObj
                    Column(Modifier.fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(2.dp)) {
                        Text(
                            entry.title,
                            color = TextSecondary,
                            fontSize = 11.5.sp,
                            fontWeight = FontWeight.SemiBold,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                            modifier = Modifier.padding(horizontal = 10.dp, vertical = 4.dp)
                        )
                        MediaActionRow(AppleIcons.PlayArrow, "Play", tabAccent) {
                            actionEntry = null
                            if (entry.isVideo) {
                                val list = activeSelectableList.ifEmpty { listOf(entry) }
                                val idx = list.indexOfFirst { it.uri == entry.uri }.coerceAtLeast(0)
                                MediaHubStore.launchVideoQueue(ctx, list, idx)
                                recentUris = MediaHubStore.recentUris(ctx)
                            } else {
                                val list = activeSelectableList.ifEmpty { listOf(entry) }
                                val idx = list.indexOfFirst { it.uri == entry.uri }.coerceAtLeast(0)
                                MediaHubStore.launchAudioQueue(ctx, list, idx)
                            }
                        }
                        if (entry.isVideo) {
                            val savedPos = MediaHubStore.savedProgressMs(ctx, entry)
                            if (savedPos > 4_000L) {
                                MediaActionRow(AppleIcons.Refresh, "Play from start (0:00)", TextPrimary) {
                                    actionEntry = null
                                    actionEntryFromCw = false
                                    MediaHubStore.resetLocalProgress(ctx, listOf(entry))
                                    progressTick++
                                    MediaHubStore.launchVideo(ctx, entry)
                                    recentUris = MediaHubStore.recentUris(ctx)
                                    recentTsMap = MediaHubStore.recentTimestamps(ctx)
                                }
                            }
                            if (actionEntryFromCw || savedPos > 4_000L || entry.uri in recentUris) {
                                MediaActionRow(AppleIcons.History, "Remove from Continue watching", WarnText) {
                                    actionEntry = null
                                    actionEntryFromCw = false
                                    MediaHubStore.removeLocalRecent(ctx, entry)
                                    recentUris = MediaHubStore.recentUris(ctx)
                                    recentTsMap = MediaHubStore.recentTimestamps(ctx)
                                    progressTick++
                                    Haptics.fire(view, Hx.WARN)
                                    onToast("Removed from Continue watching")
                                }
                            }
                            MediaActionRow(AppleIcons.MusicNote, "Play as audio", MusicRed) {
                                actionEntry = null
                                MediaHubStore.launchVideoAsAudio(ctx, entry)
                            }
                            MediaActionRow(AppleIcons.Lock, "Hide & lock", style.accent) {
                                actionEntry = null
                                onHideVideos(listOf(entry))
                            }
                        } else {
                            MediaActionRow(
                                AppleIcons.Star,
                                if (isFav) "Remove from Favorites" else "Add to Favorites",
                                if (isFav) MusicRed else TextPrimary
                            ) {
                                actionEntry = null
                                favUris = MediaHubStore.toggleFavorite(ctx, entry.uri)
                                Haptics.fire(view, if (isFav) Hx.TOGGLE_OFF else Hx.TOGGLE_ON)
                                onToast(if (isFav) "Removed from Favorites" else "Added to Favorites")
                            }
                        }
                        MediaActionRow(AppleIcons.QueueMusic, "Add to playlist", tabAccent) {
                            actionEntry = null
                            playlistPickerTargets = entry.isVideo to listOf(entry)
                        }
                        if (inPl != null && inPl.first == entry.isVideo) {
                            MediaActionRow(AppleIcons.Remove, "Remove from playlist", BadText) {
                                actionEntry = null
                                val (isVid, pl) = inPl
                                if (isVid) videoPlaylists = MediaHubStore.removeManyFromPlaylist(ctx, true, pl.id, setOf(entry.uri))
                                else audioPlaylists = MediaHubStore.removeManyFromPlaylist(ctx, false, pl.id, setOf(entry.uri))
                                Haptics.fire(view, Hx.TOGGLE_OFF)
                                onToast("Removed from ${pl.name}")
                            }
                        }
                        MediaActionRow(AppleIcons.Info, "File info", TextPrimary) {
                            actionEntry = null
                            infoEntry = entry
                        }
                        if (!swipeShareOn) {
                            MediaActionRow(AppleIcons.Share, "Share", TextPrimary) {
                                actionEntry = null
                                MediaHubStore.shareEntries(ctx, listOf(entry))
                            }
                        }
                        if (!swipeDeleteOn) {
                            Box(Modifier.fillMaxWidth().padding(horizontal = 8.dp, vertical = 2.dp).height(0.5.dp).background(Separator))
                            MediaActionRow(AppleIcons.Delete, "Delete", BadText, destructive = true) {
                                actionEntry = null
                                requestDelete(listOf(entry), skipConfirm = false)
                            }
                        }
                    }
                }
            }

            // ── One-Time Instant Delete Permission Popup (eliminates repeated Android delete dialogs!) ──
            allFilesPromptTargets?.let { targets ->
                InstantDeletePermissionDialog(
                    onEnableInstant = {
                        allFilesPromptTargets = null
                        onOpenAllFilesAccess(targets)
                    },
                    onDeleteOnce = {
                        MediaHubStore.markAllFilesAccessAsked(ctx)
                        allFilesPromptTargets = null
                        onDeleteEntries(targets)
                    },
                    onDismiss = { allFilesPromptTargets = null }
                )
            }

            // ── Fallback Vault PIN Dialog (used ONLY on phones with no OS screen lock) ──
            if (showVaultPinDialog) {
                VaultPinDialog(
                    hasPin = VideoVault.hasCustomPin(ctx),
                    accent = style.accent,
                    onUnlock = { pin ->
                        if (!VideoVault.hasCustomPin(ctx)) {
                            VideoVault.setCustomPin(ctx, pin)
                            showVaultPinDialog = false
                            Haptics.fire(view, Hx.SUCCESS)
                            onSetVaultUnlocked(true)
                            true
                        } else if (VideoVault.verifyCustomPin(ctx, pin)) {
                            showVaultPinDialog = false
                            Haptics.fire(view, Hx.SUCCESS)
                            onSetVaultUnlocked(true)
                            true
                        } else {
                            Haptics.fire(view, Hx.ERROR)
                            false
                        }
                    },
                    onDismiss = { showVaultPinDialog = false }
                )
            }

            // ── Confirm Permanent Delete inside Private Video Vault (single or batch) ──
            confirmDeleteVaultItems?.takeIf { it.isNotEmpty() }?.let { targets ->
                VaultConfirmDeleteDialog(
                    items = targets,
                    onConfirm = {
                        confirmDeleteVaultItems = null
                        uiScope.launch {
                            val n = VideoVault.deleteItems(ctx, targets)
                            Haptics.fire(view, Hx.SUCCESS)
                            onToast(if (n == 1) "Deleted permanently" else "Deleted $n videos permanently")
                        }
                    },
                    onDismiss = { confirmDeleteVaultItems = null }
                )
            }

            // ── Native Media Player App Icon Dialog (Works full-bleed on ALL Android OSes!) ──
            if (showAppIconDialog) {
                MediaAppIconDialog(
                    enabled = appIconEnabled,
                    onToggle = { turnOn ->
                        showAppIconDialog = false
                        val ok = MediaHubStore.setAppIconEnabled(ctx, turnOn)
                        appIconEnabled = MediaHubStore.isAppIconEnabled(ctx)
                        Haptics.fire(view, if (ok) (if (turnOn) Hx.SUCCESS else Hx.TOGGLE_OFF) else Hx.ERROR)
                        onToast(
                            if (!ok) "Could not update app icon"
                            else if (turnOn) "Aurex Player icon added to launcher"
                            else "Aurex Player icon hidden"
                        )
                    },
                    onDismiss = {
                        MediaHubStore.markShortcutPromptShown(ctx)
                        showAppIconDialog = false
                    }
                )
            }

            // ── Add Single or Multi-Selected Items to Playlist Dialog (Video or Audio!) ──
            playlistPickerTargets?.let { (isVid, targets) ->
                val pls = if (isVid) videoPlaylists else audioPlaylists
                val pickAccent = if (isVid) style.accent else MusicRed
                val uris = targets.map { it.uri }
                PlaylistPickerDialog(
                    subtitle = if (targets.size == 1) targets.first().title else "${targets.size} selected",
                    playlists = pls,
                    accent = pickAccent,
                    onPick = { pl ->
                        if (isVid) videoPlaylists = MediaHubStore.addManyToPlaylist(ctx, true, pl.id, uris)
                        else audioPlaylists = MediaHubStore.addManyToPlaylist(ctx, false, pl.id, uris)
                        playlistPickerTargets = null
                        selectedIds = emptySet()
                        Haptics.fire(view, Hx.SUCCESS)
                        onToast("Added to ${pl.name}")
                    },
                    onCreateAndAdd = { name ->
                        val createdList = MediaHubStore.createPlaylist(ctx, isVid, name)
                        val newest = createdList.firstOrNull()
                        val updated = if (newest != null) MediaHubStore.addManyToPlaylist(ctx, isVid, newest.id, uris) else createdList
                        if (isVid) videoPlaylists = updated else audioPlaylists = updated
                        playlistPickerTargets = null
                        selectedIds = emptySet()
                        Haptics.fire(view, Hx.SUCCESS)
                        onToast("Added to ${newest?.name ?: name}")
                    },
                    onDismiss = { playlistPickerTargets = null }
                )
            }

            // ── Create / Rename Playlist Dialog (Video or Audio!) ──
            if (newPlaylistIsVideo != null || renamePlaylistTarget != null) {
                val isVid = renamePlaylistTarget?.first ?: newPlaylistIsVideo ?: false
                val editingPl = renamePlaylistTarget?.second
                val dlgAccent = if (isVid) style.accent else MusicRed
                PlaylistNameDialog(
                    title = if (editingPl == null) (if (isVid) "New video playlist" else "New playlist") else "Rename playlist",
                    placeholder = if (isVid) "Series or playlist name" else "Playlist name",
                    initial = editingPl?.name.orEmpty(),
                    confirmLabel = if (editingPl == null) "Create" else "Save",
                    accent = dlgAccent,
                    onSave = { name ->
                        if (editingPl == null) {
                            val updated = MediaHubStore.createPlaylist(ctx, isVid, name)
                            if (isVid) videoPlaylists = updated else audioPlaylists = updated
                            onToast("Playlist created")
                        } else {
                            val updated = MediaHubStore.renamePlaylist(ctx, isVid, editingPl.id, name)
                            if (isVid) videoPlaylists = updated else audioPlaylists = updated
                            onToast("Playlist renamed")
                        }
                        Haptics.fire(view, Hx.SUCCESS)
                        newPlaylistIsVideo = null
                        renamePlaylistTarget = null
                    },
                    onDismiss = {
                        newPlaylistIsVideo = null
                        renamePlaylistTarget = null
                    }
                )
            }

            // ── File Info Dialog ──
            infoEntry?.let { entry ->
                MediaInfoDialog(entry = entry, onDismiss = { infoEntry = null })
            }

            // ── Delete Confirm Dialog (only when silent/instant delete is active for bulk/menu delete) ──
            confirmDeleteEntries?.let { targets ->
                val totalSz = targets.sumOf { it.sizeBytes }
                GlassConfirmDialog(
                    title = if (targets.size == 1) "Delete file?" else "Delete ${targets.size} files?",
                    message = if (targets.size == 1) "${targets.first().title} (${formatBytes(totalSz)}) will be permanently deleted from your device."
                    else "${targets.size} selected files (${formatBytes(totalSz)}) will be permanently deleted from your device.",
                    confirmLabel = "Delete",
                    destructive = true,
                    onConfirm = {
                        confirmDeleteEntries = null
                        onDeleteEntries(targets)
                    },
                    onDismiss = { confirmDeleteEntries = null }
                )
            }

            // ── Delete Playlist Confirm Dialog ──
            deletePlaylistTarget?.let { (isVid, pl) ->
                GlassConfirmDialog(
                    title = "Delete playlist?",
                    message = "\"${pl.name}\" will be removed. Your media files stay untouched on your device.",
                    confirmLabel = "Delete",
                    destructive = true,
                    onConfirm = {
                        if (isVid) {
                            videoPlaylists = MediaHubStore.deletePlaylist(ctx, true, pl.id)
                            if (openVideoPlaylistId == pl.id) openVideoPlaylistId = null
                        } else {
                            audioPlaylists = MediaHubStore.deletePlaylist(ctx, false, pl.id)
                            if (openAudioPlaylistId == pl.id) openAudioPlaylistId = null
                        }
                        deletePlaylistTarget = null
                        onToast("Playlist deleted")
                    },
                    onDismiss = { deletePlaylistTarget = null }
                )
            }

            // ── Floating Liquid Glass Toast Pill ──
            AnimatedVisibility(
                visible = toastText != null,
                modifier = Modifier
                    .align(Alignment.BottomCenter)
                    .comfortableNavBarsPadding()
                    .padding(bottom = 84.dp, start = 24.dp, end = 24.dp),
                enter = fadeIn(tween(145, easing = AurexMotion.EaseApple)) +
                    slideInVertically(AurexMotion.SlideInSpring) { it / 2 } +
                    scaleIn(AurexMotion.SpringBloom, initialScale = 0.91f),
                exit = fadeOut(tween(110, easing = AurexMotion.EaseExit)) +
                    slideOutVertically(tween(120, easing = AurexMotion.EaseExit)) { it / 2 } +
                    scaleOut(tween(110), targetScale = 0.94f)
            ) {
                Row(
                    Modifier
                        .liquidWindowDrag(
                            maxPullDp = 40.dp,
                            dismissDir = LiquidDismissDir.ANY,
                            dismissThresholdDp = 52.dp,
                            onDismiss = onClearToast
                        )
                        .liquidGlass(Capsule, 1.12f, reactive = true)
                        .padding(horizontal = 16.dp, vertical = 10.dp),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Box(Modifier.size(7.dp).background(tabAccent, CircleShape))
                    Spacer(Modifier.width(9.dp))
                    Text(toastText.orEmpty(), color = TextPrimary, fontSize = 12.5.sp)
                }
            }
        }
    }


}

// ── Top Floating Glass Header & Selection Header ─────────────────────────────

@Composable
private fun MediaHubTopBar(
    title: String,
    subtitle: String,
    showBack: Boolean,
    scanning: Boolean,
    onBack: () -> Unit,
    onSort: () -> Unit,
    onRefresh: () -> Unit,
    onSettings: () -> Unit,
    modifier: Modifier = Modifier
) {
    val enter = remember { Animatable(if (PerfTier.low) 1f else 0f) }
    LaunchedEffect(Unit) {
        if (!PerfTier.low) enter.animateTo(1f, spring(dampingRatio = 0.85f, stiffness = 460f))
    }
    // Refresh spin transition is strictly isolated inside SpinningRefreshIconButton (0 Hz idle!)

    Row(
        modifier
            .fillMaxWidth()
            .graphicsLayer {
                alpha = enter.value.coerceIn(0f, 1f)
                translationY = -8.dp.toPx() * (1f - enter.value)
            }
            .padding(start = 16.dp, end = 16.dp, top = 8.dp, bottom = 10.dp),
        verticalAlignment = Alignment.CenterVertically
    ) {
        if (showBack) {
            Box(Modifier.liquidGlass(CircleShape, 1.02f, 0f, reactive = false)) {
                GlassIconButton(
                    AppleIcons.ArrowBack, "Back",
                    onClick = onBack, size = 44.dp, iconSize = 20.dp, filled = false
                )
            }
        } else {
            Image(
                painter = painterResource(R.drawable.ic_media_player_logo),
                contentDescription = "Aurex Player",
                contentScale = ContentScale.Crop,
                modifier = Modifier
                    .size(44.dp)
                    .clip(CircleShape)
                    .border(0.75.dp, Color.White.copy(alpha = 0.28f), CircleShape)
            )
        }
        Spacer(Modifier.width(12.dp))
        Column(Modifier.weight(1f)) {
            Text(
                title,
                color = TextPrimary,
                fontSize = 24.sp,
                fontWeight = FontWeight.Bold,
                letterSpacing = 0.2.sp,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis
            )
            Text(
                subtitle,
                color = TextSecondary,
                fontSize = 12.5.sp,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis
            )
        }
        Spacer(Modifier.width(8.dp))
        Row(
            Modifier
                .liquidGlass(Capsule, 1.02f, 0f, reactive = false)
                .padding(horizontal = 2.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            GlassIconButton(
                AppleIcons.SwapVert, "Sort",
                onClick = onSort, size = 40.dp, iconSize = 19.dp, filled = false
            )
            SpinningRefreshIconButton(scanning = scanning, onClick = onRefresh)
            GlassIconButton(
                AppleIcons.Settings, "Player settings",
                onClick = onSettings,
                size = 40.dp,
                iconSize = 19.dp,
                filled = false
            )
        }
    }
}

@Composable
private fun SpinningRefreshIconButton(scanning: Boolean, onClick: () -> Unit) {
    val spinMod = if (scanning) {
        val spinAnim = rememberInfiniteTransition(label = "mhScanSpin")
        val spinDegState = spinAnim.animateFloat(
            initialValue = 0f,
            targetValue = 360f,
            animationSpec = infiniteRepeatable(tween(900, easing = LinearEasing), RepeatMode.Restart),
            label = "mhScanDeg"
        )
        Modifier.graphicsLayer { rotationZ = spinDegState.value }
    } else {
        Modifier
    }
    GlassIconButton(
        AppleIcons.Refresh, "Refresh",
        onClick = onClick,
        size = 40.dp,
        iconSize = 19.dp,
        filled = false,
        modifier = spinMod
    )
}

// ── Bottom Dock & Multi-Select Bulk Action Bar ───────────────────────────────

@Composable
private fun MediaBulkActionBar(
    accent: Color,
    inCustomPlaylist: Boolean,
    canHide: Boolean = false,
    onHide: () -> Unit = {},
    onPlaylist: () -> Unit,
    onShare: () -> Unit,
    onDelete: () -> Unit
) {
    UnifiedSelectionActionBar {
        UnifiedSelectionAction(
            if (inCustomPlaylist) AppleIcons.Remove else AppleIcons.QueueMusic,
            if (inCustomPlaylist) "Remove" else "Playlist",
            if (inCustomPlaylist) WarnText else TextPrimary,
            onClick = onPlaylist
        )
        if (canHide) {
            UnifiedSelectionAction(AppleIcons.Lock, "Hide", accent, onClick = onHide)
        }
        UnifiedSelectionAction(AppleIcons.Share, "Share", TextPrimary, onClick = onShare)
        UnifiedSelectionAction(AppleIcons.Delete, "Delete", BadText, onClick = onDelete)
    }
}

@Composable
private fun MediaHubBottomDock(
    activeTab: MediaHubTab,
    searchOpen: Boolean,
    searchQuery: String,
    onSelectTab: (MediaHubTab) -> Unit,
    onSearchOpen: () -> Unit,
    onSearchQuery: (String) -> Unit,
    onSearchClose: () -> Unit,
    modifier: Modifier = Modifier
) {
    val style = LocalGlassStyle.current
    val dark = LocalPalette.current.dark
    val keyboard = LocalSoftwareKeyboardController.current
    val focus = remember { FocusRequester() }

    LaunchedEffect(searchOpen) {
        if (searchOpen) {
            runCatching { focus.requestFocus() }
            keyboard?.show()
        } else {
            keyboard?.hide()
        }
    }

    AnimatedContent(
        targetState = searchOpen,
        modifier = modifier.widthIn(max = 520.dp).fillMaxWidth(),
        transitionSpec = {
            (fadeIn(tween(115, easing = AurexMotion.EaseApple)) + scaleIn(AurexMotion.SpringSnappy, 0.97f)) togetherWith
                (fadeOut(tween(80, easing = AurexMotion.EaseExit)) + scaleOut(tween(80, easing = AurexMotion.EaseExit), 0.98f))
        },
        label = "mhBottomDock"
    ) { searching ->
        if (searching) {
            Row(
                Modifier
                    .fillMaxWidth()
                    .height(50.dp)
                    .liquidGlass(Capsule, 1.12f, 0.04f, reactive = false)
                    .padding(horizontal = 14.dp),
                verticalAlignment = Alignment.CenterVertically
            ) {
                Icon(AppleIcons.Search, null, tint = TextSecondary, modifier = Modifier.size(18.dp))
                Spacer(Modifier.width(10.dp))
                Box(Modifier.weight(1f), contentAlignment = Alignment.CenterStart) {
                    if (searchQuery.isEmpty()) {
                        Text(
                            if (activeTab == MediaHubTab.VIDEOS) "Search videos or folders" else "Search songs or folders",
                            color = TextTertiary,
                            fontSize = 14.5.sp,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis
                        )
                    }
                    BasicTextField(
                        value = searchQuery,
                        onValueChange = onSearchQuery,
                        singleLine = true,
                        textStyle = TextStyle(color = TextPrimary, fontSize = 15.sp),
                        cursorBrush = SolidColor(if (activeTab == MediaHubTab.AUDIO) MusicRed else style.accent),
                        keyboardOptions = KeyboardOptions(imeAction = ImeAction.Search),
                        keyboardActions = KeyboardActions(onSearch = { keyboard?.hide() }),
                        modifier = Modifier.fillMaxWidth().focusRequester(focus)
                    )
                }
                GlassIconButton(
                    AppleIcons.Close, "Close search",
                    onClick = onSearchClose,
                    size = 34.dp,
                    iconSize = 16.dp,
                    filled = false
                )
            }
        } else {
            Row(
                Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(10.dp),
                verticalAlignment = Alignment.CenterVertically
            ) {
                val slidePosState = animateFloatAsState(
                    targetValue = if (activeTab == MediaHubTab.VIDEOS) 0f else 1f,
                    animationSpec = AurexMotion.SpringFluid,
                    label = "mhTabSlide"
                )
                val pillTint by animateColorAsState(
                    targetValue = if (activeTab == MediaHubTab.AUDIO) MusicRed else style.accent,
                    animationSpec = tween(220),
                    label = "mhTabTint"
                )
                BoxWithConstraints(
                    Modifier
                        .weight(1f)
                        .height(50.dp)
                        .liquidGlass(Capsule, 1.10f, 0.04f, reactive = false)
                        .padding(4.dp)
                ) {
                    val slotW = maxWidth / 2f
                    Box(
                        Modifier
                            .width(slotW)
                            .fillMaxHeight()
                            .graphicsLayer { translationX = slotW.toPx() * slidePosState.value }
                            .clip(Capsule)
                            .background(pillTint.copy(alpha = if (dark) 0.24f else 0.16f), Capsule)
                            .border(0.75.dp, pillTint.copy(alpha = 0.42f), Capsule)
                    )
                    Row(Modifier.fillMaxSize()) {
                        DockTabChip(
                            icon = AppleIcons.Video,
                            label = "Videos",
                            selected = activeTab == MediaHubTab.VIDEOS,
                            activeColor = style.accent,
                            modifier = Modifier.weight(1f).fillMaxHeight()
                        ) { onSelectTab(MediaHubTab.VIDEOS) }

                        DockTabChip(
                            icon = AppleIcons.MusicNote,
                            label = "Audio",
                            selected = activeTab == MediaHubTab.AUDIO,
                            activeColor = MusicRed,
                            modifier = Modifier.weight(1f).fillMaxHeight()
                        ) { onSelectTab(MediaHubTab.AUDIO) }
                    }
                }

                Box(Modifier.liquidGlass(CircleShape, 1.10f, 0.04f, reactive = false)) {
                    GlassIconButton(
                        AppleIcons.Search, "Search",
                        onClick = onSearchOpen,
                        size = 50.dp,
                        iconSize = 20.dp,
                        filled = false
                    )
                }
            }
        }
    }
}

@Composable
private fun DockTabChip(
    icon: ImageVector,
    label: String,
    selected: Boolean,
    activeColor: Color,
    modifier: Modifier = Modifier,
    onClick: () -> Unit
) {
    val fg by animateColorAsState(if (selected) activeColor else TextSecondary, tween(180), label = "mhChipFg")
    GlowPress(
        onClick = onClick,
        shape = Capsule,
        haptic = false,
        modifier = modifier
    ) {
        Row(
            Modifier.fillMaxSize(),
            horizontalArrangement = Arrangement.Center,
            verticalAlignment = Alignment.CenterVertically
        ) {
            Icon(icon, null, tint = fg, modifier = Modifier.size(18.dp))
            Spacer(Modifier.width(7.dp))
            Text(
                label,
                color = fg,
                fontSize = 14.sp,
                fontWeight = if (selected) FontWeight.SemiBold else FontWeight.Medium,
                maxLines = 1
            )
        }
    }
}

// ── Async Thumbnail ──────────────────────────────────────────────────────────

@Composable
private fun MediaThumbnail(
    entry: MediaEntry,
    fallbackIcon: ImageVector,
    fallbackTint: Color,
    modifier: Modifier = Modifier
) {
    val ctx = LocalContext.current
    val key = (if (entry.isVideo) "v:" else "a:") + entry.uri
    var bmp by remember(key) { mutableStateOf<Bitmap?>(MediaThumbCache.peek(key)) }
    LaunchedEffect(key) {
        if (bmp == null) bmp = MediaThumbCache.load(ctx, entry)
    }
    val img = remember(bmp) { bmp?.takeIf { !it.isRecycled }?.asImageBitmap() }
    val dark = LocalPalette.current.dark
    Box(
        modifier.background(
            Brush.linearGradient(
                listOf(
                    fallbackTint.copy(alpha = if (dark) 0.24f else 0.16f),
                    fallbackTint.copy(alpha = if (dark) 0.10f else 0.07f)
                )
            )
        ),
        contentAlignment = Alignment.Center
    ) {
        if (img != null) {
            Image(
                bitmap = img,
                contentDescription = null,
                contentScale = ContentScale.Crop,
                modifier = Modifier.fillMaxSize()
            )
        } else {
            Icon(fallbackIcon, null, tint = fallbackTint, modifier = Modifier.size(24.dp))
        }
    }
}

// ── Permission Card ──────────────────────────────────────────────────────────

@Composable
private fun PermissionPromptCard(
    accent: Color,
    title: String,
    subtitle: String,
    onAllow: () -> Unit
) {
    val dark = LocalPalette.current.dark
    Column(
        Modifier
            .fillMaxWidth()
            .groupedSurface(CardShape, reactive = false)
            .border(0.75.dp, accent.copy(alpha = if (dark) 0.34f else 0.22f), CardShape)
            .padding(16.dp),
        verticalArrangement = Arrangement.spacedBy(10.dp)
    ) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Box(
                Modifier
                    .size(40.dp)
                    .tintedGlass(CircleShape, accent, swell = 0.06f),
                contentAlignment = Alignment.Center
            ) {
                Icon(AppleIcons.FolderZip, null, tint = Color.White, modifier = Modifier.size(20.dp))
            }
            Spacer(Modifier.width(12.dp))
            Column(Modifier.weight(1f)) {
                Text(title, color = TextPrimary, fontSize = 15.5.sp, fontWeight = FontWeight.SemiBold)
                Spacer(Modifier.height(2.dp))
                Text(subtitle, color = TextSecondary, fontSize = 12.5.sp, lineHeight = 17.sp)
            }
        }
        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.End) {
            GlassPillButton("Allow local media", onClick = onAllow, icon = AppleIcons.Check, accentColor = accent)
        }
    }
}

// ── Video Cards & Selectable Rows ────────────────────────────────────────────

private sealed class ContinueWatchItem {
    abstract val itemKey: String
    abstract val sortAtMs: Long
    abstract val displayTitle: String
    abstract val totalDurationMs: Long
    val selectId: Int get() = itemKey.hashCode()

    data class Local(val entry: MediaEntry, val posMs: Long, override val sortAtMs: Long) : ContinueWatchItem() {
        override val itemKey: String get() = "loc:${entry.uri}"
        override val displayTitle: String get() = entry.title
        override val totalDurationMs: Long get() = entry.durationMs
    }

    data class Online(val item: OnlineWatchItem) : ContinueWatchItem() {
        override val itemKey: String get() = "web:${item.key}"
        override val sortAtMs: Long get() = item.watchedAtMs
        override val displayTitle: String get() = item.title
        override val totalDurationMs: Long get() = item.durationMs
    }
}

private fun formatRelativeWatchedTime(tsMs: Long): String {
    if (tsMs <= 0L) return ""
    val diff = (System.currentTimeMillis() - tsMs).coerceAtLeast(0L)
    val mins = diff / 60_000L
    val hours = diff / 3_600_000L
    val days = diff / 86_400_000L
    return when {
        mins < 2L -> "Just now"
        mins < 60L -> "${mins}m ago"
        hours < 24L -> "${hours}h ago"
        days == 1L -> "Yesterday"
        days < 7L -> "${days}d ago"
        else -> "${days / 7}w ago"
    }
}

@Composable
private fun ContinueWatchingBulkActionBar(
    accent: Color,
    showHide: Boolean,
    showCopy: Boolean,
    onCopyOrHide: () -> Unit,
    onShare: () -> Unit,
    onRemove: () -> Unit
) {
    UnifiedSelectionActionBar {
        if (showHide) {
            UnifiedSelectionAction(AppleIcons.Lock, "Hide", accent, onClick = onCopyOrHide)
        } else if (showCopy) {
            UnifiedSelectionAction(AppleIcons.ContentCopy, "Copy", TextPrimary, onClick = onCopyOrHide)
        }
        UnifiedSelectionAction(AppleIcons.Share, "Share", TextPrimary, onClick = onShare)
        UnifiedSelectionAction(AppleIcons.Delete, "Remove", BadText, onClick = onRemove)
    }
}

@Composable
private fun ContinueWatchingHistoryRow(
    cw: ContinueWatchItem,
    accent: Color,
    selecting: Boolean,
    selected: Boolean,
    scrollTrack: GlassScrollState,
    onTap: () -> Unit,
    onMore: () -> Unit
) {
    val dark = LocalPalette.current.dark
    val ctx = LocalContext.current
    val cardShape = VerticalCardShape
    val isOnline = cw is ContinueWatchItem.Online
    val posMs = when (cw) {
        is ContinueWatchItem.Online -> cw.item.positionMs
        is ContinueWatchItem.Local -> cw.posMs
    }
    val durMs = cw.totalDurationMs
    val frac = if (durMs > 0L && posMs > 0L) (posMs.toFloat() / durMs.toFloat()).coerceIn(0.03f, 0.98f) else 0f
    val durLabel = MediaHubStore.formatDuration(durMs)
    val leftLabel = if (posMs > 5_000L && durMs > posMs) "${MediaHubStore.formatDuration(durMs - posMs)} left" else ""
    val agoLabel = remember(cw.sortAtMs) { formatRelativeWatchedTime(cw.sortAtMs) }

    val onlineItem = (cw as? ContinueWatchItem.Online)?.item
    var ytBmp by remember(onlineItem?.pageUrl) {
        mutableStateOf(onlineItem?.pageUrl?.let { u -> YtThumb.idOf(u)?.let { MediaThumbCache.peek("yt:$it") } })
    }
    LaunchedEffect(onlineItem?.pageUrl) {
        val pg = onlineItem?.pageUrl ?: return@LaunchedEffect
        if (ytBmp == null && YtThumb.idOf(pg) != null) {
            ytBmp = MediaThumbCache.loadOnlineThumb(ctx, pg)
        }
    }
    val onlineImgBmp = remember(ytBmp) { ytBmp?.takeIf { !it.isRecycled }?.asImageBitmap() }

    Box(
        Modifier
            .fillMaxWidth()
            .liquidScrollCard(scrollTrack, edgeScale = 0.022f)
            .groupedSurface(cardShape, reactive = false)
            .selectableCardHighlight(selected = selected, accent = accent)
            .tapOrHold(
                onHold = {},
                holdEnabled = false,
                tapKind = if (selecting) (if (selected) Hx.TOGGLE_OFF else Hx.TOGGLE_ON) else Hx.TAP,
                onTap = onTap
            )
    ) {
        Row(
            Modifier.fillMaxWidth().padding(start = 10.dp, end = 6.dp, top = 10.dp, bottom = 10.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            SelectableDotSlot(selecting = selecting, selected = selected, accent = accent, endSpace = 10.dp)
            Box(
                Modifier
                    .width(110.dp)
                    .aspectRatio(16f / 10f)
                    .clip(RoundedCornerShape(13.dp))
                    .background(
                        Brush.linearGradient(
                            listOf(
                                accent.copy(alpha = 0.24f),
                                Color(0xFF131826),
                                Color(0xFF0A0D16)
                            )
                        )
                    )
            ) {
                when (cw) {
                    is ContinueWatchItem.Local -> {
                        MediaThumbnail(cw.entry, AppleIcons.Video, accent, Modifier.fillMaxSize())
                        val resBadge = MediaHubStore.resTag(cw.entry.width, cw.entry.height)
                        if (resBadge.isNotEmpty()) {
                            Text(
                                resBadge,
                                color = Color.White,
                                fontSize = 8.5.sp,
                                fontWeight = FontWeight.Bold,
                                modifier = Modifier
                                    .align(Alignment.TopStart)
                                    .padding(4.dp)
                                    .clip(RoundedCornerShape(5.dp))
                                    .background(accent.copy(alpha = 0.85f))
                                    .padding(horizontal = 4.dp, vertical = 1.dp)
                            )
                        }
                    }
                    is ContinueWatchItem.Online -> {
                        val siteLabel = remember(cw.item.host) { friendlySiteName(cw.item.host) }
                        if (onlineImgBmp != null) {
                            Image(
                                bitmap = onlineImgBmp,
                                contentDescription = null,
                                contentScale = ContentScale.Crop,
                                modifier = Modifier.fillMaxSize()
                            )
                        } else {
                            Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
                                SiteBadge(cw.item.host.ifBlank { "Web" }, 34.dp, siteLabel)
                            }
                        }
                        Box(
                            Modifier
                                .align(Alignment.TopStart)
                                .padding(4.dp)
                                .clip(RoundedCornerShape(5.dp))
                                .background(accent.copy(alpha = 0.88f))
                                .padding(horizontal = 4.dp, vertical = 1.dp)
                        ) {
                            Text("WEB", color = Color.White, fontSize = 8.sp, fontWeight = FontWeight.Black, letterSpacing = 0.3.sp)
                        }
                    }
                }
                if (durLabel.isNotEmpty()) {
                    Text(
                        durLabel,
                        color = Color.White,
                        fontSize = 9.5.sp,
                        fontWeight = FontWeight.SemiBold,
                        modifier = Modifier
                            .align(Alignment.BottomEnd)
                            .padding(4.dp)
                            .clip(RoundedCornerShape(5.dp))
                            .background(Color.Black.copy(alpha = 0.68f))
                            .padding(horizontal = 4.dp, vertical = 1.5.dp)
                    )
                }
                if (frac > 0f) {
                    Box(
                        Modifier
                            .align(Alignment.BottomStart)
                            .fillMaxWidth()
                            .height(3.dp)
                            .background(Color.White.copy(alpha = 0.24f))
                    ) {
                        Box(Modifier.fillMaxWidth(frac).fillMaxHeight().background(accent))
                    }
                }
            }
            Spacer(Modifier.width(12.dp))
            Column(Modifier.weight(1f)) {
                Text(
                    cw.displayTitle,
                    color = TextPrimary,
                    fontSize = 14.sp,
                    fontWeight = FontWeight.SemiBold,
                    maxLines = 2,
                    overflow = TextOverflow.Ellipsis,
                    lineHeight = 18.sp
                )
                Spacer(Modifier.height(4.dp))
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(4.dp)
                ) {
                    if (isOnline) {
                        Icon(AppleIcons.Language, null, tint = accent, modifier = Modifier.size(11.5.dp))
                    }
                    val sourceLabel = when (cw) {
                        is ContinueWatchItem.Online -> friendlySiteName(cw.item.host)
                        is ContinueWatchItem.Local -> cw.entry.folderName
                    }
                    val metaText = listOfNotNull(
                        sourceLabel.takeIf { it.isNotBlank() },
                        leftLabel.takeIf { it.isNotBlank() },
                        agoLabel.takeIf { it.isNotBlank() }
                    ).joinToString(" · ")
                    Text(
                        metaText,
                        color = TextSecondary,
                        fontSize = 11.5.sp,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis
                    )
                }
            }
            if (!selecting) {
                GlassIconButton(
                    if (isOnline) AppleIcons.ContentCopy else AppleIcons.MoreVert,
                    if (isOnline) "Copy link" else "More",
                    onClick = onMore,
                    size = 36.dp,
                    iconSize = if (isOnline) 16.dp else 17.dp,
                    tint = TextSecondary,
                    filled = false
                )
            }
        }
    }
}

/**
 * Smooth 120 FPS swipe-UP-only dismiss wrapper for Continue Watching carousel cards:
 *  - Horizontal drag -> yields cleanly to the parent LazyRow.
 *  - Downward drag -> yields cleanly to parent LazyColumn / Private Vault pull-down.
 *  - Long-press -> yields cleanly to card's Hold-to-Copy-Link gesture.
 *  - Upward drag past threshold (or quick upward flick) -> glides card out & removes from history.
 */
@Composable
private fun SwipeUpDeleteCard(
    itemKey: Any,
    onDelete: () -> Unit,
    modifier: Modifier = Modifier,
    content: @Composable () -> Unit
) {
    val view = LocalView.current
    val scope = rememberCoroutineScope()
    val onDeleteNow by rememberUpdatedState(onDelete)
    val density = LocalDensity.current
    val threshPx = with(density) { 46.dp.toPx() }
    val flickMinPx = with(density) { 20.dp.toPx() }
    val cardShape = VerticalCardShape

    val offsetY = remember(itemKey) { Animatable(0f) }
    var liveY by remember(itemKey) { mutableFloatStateOf(0f) }
    var dragging by remember(itemKey) { mutableStateOf(false) }
    var armed by remember(itemKey) { mutableStateOf(false) }
    var closing by remember(itemKey) { mutableStateOf(false) }

    val curY = if (dragging) liveY else offsetY.value
    val swipeFrac = ((-curY) / threshPx).coerceIn(0f, 1f)
    val armedPopState = animateFloatAsState(
        if (armed) 1.22f else 1f,
        spring(dampingRatio = 0.48f, stiffness = 540f),
        label = "cwSwipeUpPop"
    )

    Box(
        modifier
            .pointerInput(itemKey) {
                val slop = viewConfiguration.touchSlop * 0.90f
                val longPressMs = viewConfiguration.longPressTimeoutMillis
                val tracker = VelocityTracker()
                awaitEachGesture {
                    val down = awaitFirstDown(requireUnconsumed = false, pass = PointerEventPass.Initial)
                    if (closing) return@awaitEachGesture
                    val downTime = down.uptimeMillis
                    tracker.resetTracking()
                    tracker.addPosition(downTime, down.position)
                    var started = false
                    var accX = 0f
                    var accY = 0f
                    armed = false

                    while (true) {
                        val ev = awaitPointerEvent(PointerEventPass.Initial)
                        val ch = ev.changes.firstOrNull { it.id == down.id } ?: break
                        if (!ch.pressed) {
                            if (started) ch.consume()
                            break
                        }
                        val delta = ch.positionChange()
                        tracker.addPosition(ch.uptimeMillis, ch.position)

                        if (!started) {
                            if (ch.isConsumed) break
                            if (ch.uptimeMillis - downTime >= longPressMs) break
                            accX += delta.x
                            accY += delta.y
                            if (abs(accX) > slop && abs(accX) >= abs(accY)) break
                            if (accY > slop && accY >= abs(accX)) break
                            if (accY < -slop && (-accY) > abs(accX) * 1.30f) {
                                started = true
                                dragging = true
                                ch.consume()
                                Haptics.fire(view, Hx.PRESS)
                                scope.launch { offsetY.stop() }
                                liveY = accY.coerceIn(-210f, 0f)
                            }
                        } else {
                            ch.consume()
                            val next = (liveY + delta.y).coerceIn(-210f, 0f)
                            liveY = next
                            val nowArmed = (-next) >= threshPx
                            if (nowArmed != armed) {
                                armed = nowArmed
                                Haptics.fire(view, if (nowArmed) Hx.THRESHOLD else Hx.TICK)
                            }
                        }
                    }

                    if (started && !closing) {
                        val finalY = liveY
                        val vy = tracker.calculateVelocity().y
                        val flickUp = finalY <= -flickMinPx && vy <= -550f
                        val shouldDelete = (-finalY) >= threshPx || flickUp
                        dragging = false
                        armed = false
                        if (shouldDelete) {
                            closing = true
                            Haptics.fire(view, Hx.WARN)
                            scope.launch {
                                offsetY.snapTo(finalY)
                                offsetY.animateTo(-250f, tween(145, easing = FastOutLinearInEasing))
                                onDeleteNow()
                            }
                        } else {
                            scope.launch {
                                offsetY.snapTo(finalY)
                                liveY = 0f
                                offsetY.animateTo(0f, spring(dampingRatio = 0.72f, stiffness = 520f))
                            }
                        }
                    }
                }
            }
    ) {
        if (swipeFrac > 0.06f) {
            Box(
                Modifier
                    .matchParentSize()
                    .clip(cardShape)
                    .background(Bad.copy(alpha = 0.16f + 0.24f * swipeFrac), cardShape),
                contentAlignment = Alignment.BottomCenter
            ) {
                Row(
                    Modifier
                        .padding(bottom = 14.dp)
                        .graphicsLayer {
                            val sc = (0.78f + 0.22f * swipeFrac) * armedPopState.value
                            scaleX = sc
                            scaleY = sc
                            alpha = (swipeFrac * 1.35f).coerceIn(0f, 1f)
                        },
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(5.dp)
                ) {
                    Icon(AppleIcons.Delete, "Remove from history", tint = Color.White, modifier = Modifier.size(16.dp))
                    Text("Remove", color = Color.White, fontSize = 12.sp, fontWeight = FontWeight.SemiBold)
                }
            }
        }
        Box(
            Modifier.graphicsLayer {
                if (curY != 0f) {
                    translationY = curY
                    val sc = 1f - 0.03f * swipeFrac
                    scaleX = sc
                    scaleY = sc
                    alpha = (1f - 0.45f * swipeFrac).coerceIn(0.35f, 1f)
                }
            }
        ) {
            content()
        }
    }
}

@Composable
private fun OnlineContinueWatchingCard(
    item: OnlineWatchItem,
    accent: Color,
    onPlay: () -> Unit,
    onOpenWebsite: () -> Unit,
    onHold: () -> Unit
) {
    val frac = if (item.durationMs > 0L && item.positionMs > 0L) {
        (item.positionMs.toFloat() / item.durationMs.toFloat()).coerceIn(0.03f, 0.98f)
    } else 0f
    val ctx = LocalContext.current
    val cardShape = VerticalCardShape
    val topShape = RoundedCornerShape(topStart = VerticalCardRadius, topEnd = VerticalCardRadius)
    val bottomShape = RoundedCornerShape(bottomStart = VerticalCardRadius, bottomEnd = VerticalCardRadius)
    var ytBmp by remember(item.pageUrl) {
        mutableStateOf(YtThumb.idOf(item.pageUrl)?.let { MediaThumbCache.peek("yt:$it") })
    }
    LaunchedEffect(item.pageUrl) {
        if (ytBmp == null && YtThumb.idOf(item.pageUrl) != null) {
            ytBmp = MediaThumbCache.loadOnlineThumb(ctx, item.pageUrl)
        }
    }
    val imgBmp = remember(ytBmp) { ytBmp?.takeIf { !it.isRecycled }?.asImageBitmap() }
    val siteLabel = remember(item.host) { friendlySiteName(item.host) }

    Column(
        Modifier
            .width(184.dp)
            .groupedSurface(cardShape, reactive = false)
    ) {
        // Thumbnail tap -> play video directly in player (long-press -> Copy video link)
        GlowPress(
            onClick = onPlay,
            onLongClick = onHold,
            longPressHaptic = Hx.SUCCESS,
            shape = topShape,
            modifier = Modifier
                .fillMaxWidth()
                .aspectRatio(16f / 9f)
                .clip(topShape)
                .background(
                    Brush.linearGradient(
                        listOf(
                            accent.copy(alpha = 0.28f),
                            Color(0xFF131826),
                            Color(0xFF0A0D16)
                        )
                    )
                )
        ) {
            Box(Modifier.fillMaxSize()) {
                if (imgBmp != null) {
                    Image(
                        bitmap = imgBmp,
                        contentDescription = null,
                        contentScale = ContentScale.Crop,
                        modifier = Modifier.fillMaxSize()
                    )
                } else {
                    Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
                        SiteBadge(item.host.ifBlank { "Web" }, 44.dp, siteLabel)
                    }
                }
                Box(
                    Modifier
                        .fillMaxSize()
                        .background(
                            Brush.verticalGradient(
                                0f to Color.Black.copy(alpha = 0.14f),
                                0.55f to Color.Transparent,
                                1f to Color.Black.copy(alpha = 0.76f)
                            )
                        )
                )
                Box(
                    Modifier
                        .align(Alignment.Center)
                        .size(34.dp)
                        .clip(CircleShape)
                        .background(Color.Black.copy(alpha = 0.54f), CircleShape)
                        .border(0.8.dp, Color.White.copy(alpha = 0.38f), CircleShape),
                    contentAlignment = Alignment.Center
                ) {
                    Icon(AppleIcons.PlayArrow, null, tint = Color.White, modifier = Modifier.size(18.dp))
                }
                val dur = MediaHubStore.formatDuration(item.durationMs)
                if (dur.isNotEmpty()) {
                    Text(
                        dur,
                        color = Color.White,
                        fontSize = 10.sp,
                        fontWeight = FontWeight.SemiBold,
                        modifier = Modifier
                            .align(Alignment.BottomEnd)
                            .padding(6.dp)
                            .clip(RoundedCornerShape(6.dp))
                            .background(Color.Black.copy(alpha = 0.65f))
                            .padding(horizontal = 5.dp, vertical = 2.dp)
                    )
                }
                if (frac > 0f) {
                    Box(
                        Modifier
                            .align(Alignment.BottomStart)
                            .fillMaxWidth()
                            .height(3.dp)
                            .background(Color.White.copy(alpha = 0.25f))
                    ) {
                        Box(Modifier.fillMaxWidth(frac).fillMaxHeight().background(accent))
                    }
                }
            }
        }
        // Name / site tap -> open website in Aurex Browser (long-press -> Copy video link)
        GlowPress(
            onClick = onOpenWebsite,
            onLongClick = onHold,
            longPressHaptic = Hx.SUCCESS,
            shape = bottomShape,
            contentAlignment = Alignment.CenterStart,
            modifier = Modifier
                .fillMaxWidth()
                .clip(bottomShape)
        ) {
            Column(Modifier.fillMaxWidth().padding(horizontal = 10.dp, vertical = 8.dp)) {
                Text(
                    item.title,
                    color = TextPrimary,
                    fontSize = 12.5.sp,
                    fontWeight = FontWeight.SemiBold,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(vertical = 1.dp)
                )
                Spacer(Modifier.height(2.dp))
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(4.dp)
                ) {
                    Icon(AppleIcons.Language, null, tint = accent, modifier = Modifier.size(11.dp))
                    Text(
                        if (item.positionMs > 5_000L && item.durationMs > item.positionMs)
                            "$siteLabel · ${MediaHubStore.formatDuration(item.durationMs - item.positionMs)} left"
                        else siteLabel,
                        color = TextSecondary,
                        fontSize = 10.5.sp,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis
                    )
                }
            }
        }
    }
}

@Composable
private fun ContinueWatchingCard(
    entry: MediaEntry,
    progressMs: Long,
    accent: Color,
    onPlay: () -> Unit,
    onHold: () -> Unit
) {
    val frac = if (entry.durationMs > 0L && progressMs > 0L) (progressMs.toFloat() / entry.durationMs.toFloat()).coerceIn(0.03f, 0.98f) else 0f
    val cardShape = VerticalCardShape
    GlowPress(
        onClick = onPlay,
        onLongClick = onHold,
        longPressHaptic = Hx.SUCCESS,
        shape = cardShape,
        modifier = Modifier
            .width(184.dp)
            .groupedSurface(cardShape, reactive = false)
    ) {
        Column(Modifier.fillMaxWidth()) {
            Box(
                Modifier
                    .fillMaxWidth()
                    .aspectRatio(16f / 9f)
                    .clip(RoundedCornerShape(topStart = 18.dp, topEnd = 18.dp))
            ) {
                MediaThumbnail(entry, AppleIcons.Video, accent, Modifier.fillMaxSize())
                Box(
                    Modifier
                        .fillMaxSize()
                        .background(
                            Brush.verticalGradient(
                                0f to Color.Transparent,
                                0.55f to Color.Transparent,
                                1f to Color.Black.copy(alpha = 0.72f)
                            )
                        )
                )
                Box(
                    Modifier
                        .align(Alignment.Center)
                        .size(34.dp)
                        .clip(CircleShape)
                        .background(Color.Black.copy(alpha = 0.52f), CircleShape)
                        .border(0.8.dp, Color.White.copy(alpha = 0.35f), CircleShape),
                    contentAlignment = Alignment.Center
                ) {
                    Icon(AppleIcons.PlayArrow, null, tint = Color.White, modifier = Modifier.size(18.dp))
                }
                val dur = MediaHubStore.formatDuration(entry.durationMs)
                if (dur.isNotEmpty()) {
                    Text(
                        dur,
                        color = Color.White,
                        fontSize = 10.sp,
                        fontWeight = FontWeight.SemiBold,
                        modifier = Modifier
                            .align(Alignment.BottomEnd)
                            .padding(6.dp)
                            .clip(RoundedCornerShape(6.dp))
                            .background(Color.Black.copy(alpha = 0.65f))
                            .padding(horizontal = 5.dp, vertical = 2.dp)
                    )
                }
                if (frac > 0f) {
                    Box(
                        Modifier
                            .align(Alignment.BottomStart)
                            .fillMaxWidth()
                            .height(3.dp)
                            .background(Color.White.copy(alpha = 0.25f))
                    ) {
                        Box(Modifier.fillMaxWidth(frac).fillMaxHeight().background(accent))
                    }
                }
            }
            Column(Modifier.padding(horizontal = 10.dp, vertical = 8.dp)) {
                Text(
                    entry.title,
                    color = TextPrimary,
                    fontSize = 12.5.sp,
                    fontWeight = FontWeight.SemiBold,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis
                )
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(4.dp)
                ) {
                    Icon(AppleIcons.FolderZip, null, tint = TextTertiary, modifier = Modifier.size(11.dp))
                    Text(
                        if (progressMs > 5_000L && entry.durationMs > progressMs)
                            "${MediaHubStore.formatDuration(entry.durationMs - progressMs)} left"
                        else entry.folderName,
                        color = TextSecondary,
                        fontSize = 10.5.sp,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis
                    )
                }
            }
        }
    }
}

@Composable
private fun VideoFolderCard(
    folder: MediaFolder,
    accent: Color,
    scrollTrack: GlassScrollState,
    modifier: Modifier = Modifier,
    onClick: () -> Unit
) {
    val cardShape = VerticalCardShape
    GlowPress(
        onClick = onClick,
        shape = cardShape,
        modifier = modifier
            .liquidScrollCard(scrollTrack, edgeScale = 0.025f)
            .groupedSurface(cardShape, reactive = false)
    ) {
        Column(Modifier.fillMaxWidth()) {
            Box(
                Modifier
                    .fillMaxWidth()
                    .aspectRatio(16f / 10f)
                    .clip(RoundedCornerShape(topStart = 20.dp, topEnd = 20.dp))
            ) {
                MediaThumbnail(folder.preview, AppleIcons.FolderZip, accent, Modifier.fillMaxSize())
                Box(
                    Modifier
                        .fillMaxSize()
                        .background(
                            Brush.verticalGradient(
                                0f to Color.Transparent,
                                0.55f to Color.Transparent,
                                1f to Color.Black.copy(alpha = 0.65f)
                            )
                        )
                )
                Row(
                    Modifier
                        .align(Alignment.BottomStart)
                        .padding(8.dp)
                        .clip(Capsule)
                        .background(Color.Black.copy(alpha = 0.58f), Capsule)
                        .border(0.6.dp, Color.White.copy(alpha = 0.24f), Capsule)
                        .padding(horizontal = 8.dp, vertical = 3.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(4.dp)
                ) {
                    Icon(AppleIcons.Video, null, tint = Color.White, modifier = Modifier.size(11.dp))
                    Text("${folder.count}", color = Color.White, fontSize = 11.sp, fontWeight = FontWeight.Bold)
                }

            }
            Column(Modifier.padding(horizontal = 11.dp, vertical = 9.dp)) {
                Text(
                    folder.name,
                    color = TextPrimary,
                    fontSize = 14.sp,
                    fontWeight = FontWeight.SemiBold,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis
                )
                Spacer(Modifier.height(1.dp))
                Text(
                    "${folder.count} ${if (folder.count == 1) "video" else "videos"} · ${formatBytes(folder.totalSize)}",
                    color = TextSecondary,
                    fontSize = 11.sp,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis
                )
            }
        }
    }
}

@Composable
private fun VideoMediaRow(
    entry: MediaEntry,
    progressMs: Long,
    accent: Color,
    selecting: Boolean,
    selected: Boolean,
    scrollTrack: GlassScrollState,
    onTap: () -> Unit,
    onMore: () -> Unit
) {
    val dark = LocalPalette.current.dark
    val frac = if (entry.durationMs > 0L && progressMs > 0L) (progressMs.toFloat() / entry.durationMs.toFloat()).coerceIn(0.03f, 0.98f) else 0f
    val resBadge = MediaHubStore.resTag(entry.width, entry.height)
    val dur = MediaHubStore.formatDuration(entry.durationMs)
    val cardShape = VerticalCardShape
    Box(
        Modifier
            .fillMaxWidth()
            .liquidScrollCard(scrollTrack, edgeScale = 0.022f)
            .groupedSurface(cardShape, reactive = false)
            .selectableCardHighlight(selected = selected, accent = accent)
            .tapOrHold(
                onHold = {},
                holdEnabled = false,
                tapKind = if (selecting) (if (selected) Hx.TOGGLE_OFF else Hx.TOGGLE_ON) else Hx.TAP,
                onTap = onTap
            )
    ) {
        Row(
            Modifier.fillMaxWidth().padding(start = 10.dp, end = 6.dp, top = 10.dp, bottom = 10.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            SelectableDotSlot(selecting = selecting, selected = selected, accent = accent, endSpace = 10.dp)
            Box(
                Modifier
                    .width(104.dp)
                    .aspectRatio(16f / 10f)
                    .clip(RoundedCornerShape(13.dp))
            ) {
                MediaThumbnail(entry, AppleIcons.Video, accent, Modifier.fillMaxSize())
                if (dur.isNotEmpty()) {
                    Text(
                        dur,
                        color = Color.White,
                        fontSize = 9.5.sp,
                        fontWeight = FontWeight.SemiBold,
                        modifier = Modifier
                            .align(Alignment.BottomEnd)
                            .padding(4.dp)
                            .clip(RoundedCornerShape(5.dp))
                            .background(Color.Black.copy(alpha = 0.68f))
                            .padding(horizontal = 4.dp, vertical = 1.5.dp)
                    )
                }
                if (resBadge.isNotEmpty()) {
                    Text(
                        resBadge,
                        color = Color.White,
                        fontSize = 8.5.sp,
                        fontWeight = FontWeight.Bold,
                        modifier = Modifier
                            .align(Alignment.TopStart)
                            .padding(4.dp)
                            .clip(RoundedCornerShape(5.dp))
                            .background(accent.copy(alpha = 0.85f))
                            .padding(horizontal = 4.dp, vertical = 1.dp)
                    )
                }
                if (frac > 0f) {
                    Box(
                        Modifier
                            .align(Alignment.BottomStart)
                            .fillMaxWidth()
                            .height(3.dp)
                            .background(Color.White.copy(alpha = 0.24f))
                    ) {
                        Box(Modifier.fillMaxWidth(frac).fillMaxHeight().background(accent))
                    }
                }
            }
            Spacer(Modifier.width(12.dp))
            Column(Modifier.weight(1f)) {
                Text(
                    entry.title,
                    color = TextPrimary,
                    fontSize = 14.5.sp,
                    fontWeight = FontWeight.SemiBold,
                    maxLines = 2,
                    overflow = TextOverflow.Ellipsis,
                    lineHeight = 18.5.sp
                )
                Spacer(Modifier.height(3.dp))
                Text(
                    "${entry.folderName} · ${formatBytes(entry.sizeBytes)}",
                    color = TextSecondary,
                    fontSize = 11.5.sp,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis
                )
            }
            if (!selecting) {
                GlassIconButton(
                    AppleIcons.MoreVert, "More",
                    onClick = onMore,
                    size = 36.dp,
                    iconSize = 17.dp,
                    tint = TextSecondary,
                    filled = false
                )
            }
        }
    }
}

// ── Audio Rows, Folders & Playlists ──────────────────────────────────────────

@Composable
private fun AudioQuickPlayRow(
    onPlayAll: () -> Unit,
    onShuffle: () -> Unit,
    accentColor: Color = MusicRed
) {
    Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(10.dp)) {
        GlassPillButton(
            text = "Play all",
            onClick = onPlayAll,
            icon = AppleIcons.PlayArrow,
            accentColor = accentColor,
            modifier = Modifier.weight(1f)
        )
        GlassPillButton(
            text = "Shuffle",
            onClick = onShuffle,
            icon = AppleIcons.Shuffle,
            modifier = Modifier.weight(1f)
        )
    }
}

@Composable
private fun AudioMediaRow(
    entry: MediaEntry,
    isFav: Boolean,
    selecting: Boolean,
    selected: Boolean,
    scrollTrack: GlassScrollState,
    onTap: () -> Unit,
    onToggleFav: () -> Unit,
    onMore: () -> Unit
) {
    val view = LocalView.current
    val dark = LocalPalette.current.dark
    val favScaleState = animateFloatAsState(
        targetValue = if (isFav) 1.12f else 1f,
        animationSpec = AurexMotion.SpringBouncy,
        label = "mhFavScale"
    )
    val dur = MediaHubStore.formatDuration(entry.durationMs)
    val cardShape = VerticalCardShape
    Box(
        Modifier
            .fillMaxWidth()
            .liquidScrollCard(scrollTrack, edgeScale = 0.020f)
            .groupedSurface(cardShape, reactive = false)
            .selectableCardHighlight(selected = selected, accent = MusicRed)
            .tapOrHold(
                onHold = {},
                holdEnabled = false,
                tapKind = if (selecting) (if (selected) Hx.TOGGLE_OFF else Hx.TOGGLE_ON) else Hx.TAP,
                onTap = onTap
            )
    ) {
        Row(
            Modifier.fillMaxWidth().padding(start = 10.dp, end = 4.dp, top = 9.dp, bottom = 9.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            SelectableDotSlot(selecting = selecting, selected = selected, accent = MusicRed, endSpace = 10.dp)
            MediaThumbnail(
                entry = entry,
                fallbackIcon = AppleIcons.MusicNote,
                fallbackTint = MusicRed,
                modifier = Modifier.size(48.dp).clip(RoundedCornerShape(13.dp))
            )
            Spacer(Modifier.width(12.dp))
            Column(Modifier.weight(1f)) {
                Text(
                    entry.title,
                    color = TextPrimary,
                    fontSize = 14.5.sp,
                    fontWeight = FontWeight.SemiBold,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis
                )
                Spacer(Modifier.height(2.dp))
                val meta = buildString {
                    append(entry.folderName)
                    if (dur.isNotEmpty()) append(" · ").append(dur)
                    append(" · ").append(formatBytes(entry.sizeBytes))
                }
                Text(meta, color = TextSecondary, fontSize = 11.5.sp, maxLines = 1, overflow = TextOverflow.Ellipsis)
            }
            if (!selecting) {
                GlassIconButton(
                    AppleIcons.Star,
                    if (isFav) "Remove from Favorites" else "Add to Favorites",
                    onClick = {
                        Haptics.fire(view, if (isFav) Hx.TOGGLE_OFF else Hx.TOGGLE_ON)
                        onToggleFav()
                    },
                    size = 36.dp,
                    iconSize = 17.dp,
                    tint = if (isFav) MusicRed else TextTertiary,
                    filled = false,
                    modifier = Modifier.graphicsLayer { val s = favScaleState.value; scaleX = s; scaleY = s }
                )
                GlassIconButton(
                    AppleIcons.MoreVert, "More",
                    onClick = onMore,
                    size = 36.dp,
                    iconSize = 17.dp,
                    tint = TextSecondary,
                    filled = false
                )
            }
        }
    }
}

@Composable
private fun AudioFolderRow(
    folder: MediaFolder,
    scrollTrack: GlassScrollState,
    onClick: () -> Unit
) {
    val cardShape = VerticalCardShape
    GlowPress(
        onClick = onClick,
        shape = cardShape,
        modifier = Modifier
            .fillMaxWidth()
            .liquidScrollCard(scrollTrack, edgeScale = 0.020f)
            .groupedSurface(cardShape, reactive = false)
    ) {
        Row(
            Modifier.fillMaxWidth().padding(horizontal = 12.dp, vertical = 11.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            Box(
                Modifier
                    .size(44.dp)
                    .tintedGlass(RoundedCornerShape(13.dp), MusicRed, swell = 0.06f),
                contentAlignment = Alignment.Center
            ) {
                Icon(AppleIcons.FolderZip, null, tint = Color.White, modifier = Modifier.size(21.dp))
            }
            Spacer(Modifier.width(12.dp))
            Column(Modifier.weight(1f)) {
                Text(
                    folder.name,
                    color = TextPrimary,
                    fontSize = 15.sp,
                    fontWeight = FontWeight.SemiBold,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis
                )
                Text(
                    "${folder.count} ${if (folder.count == 1) "song" else "songs"} · ${formatBytes(folder.totalSize)}",
                    color = TextSecondary,
                    fontSize = 12.sp,
                    maxLines = 1
                )
            }
            Icon(AppleIcons.ChevronRight, null, tint = TextTertiary, modifier = Modifier.size(18.dp))
        }
    }
}

@Composable
private fun PlaylistHeroRow(
    icon: ImageVector,
    tint: Color,
    title: String,
    subtitle: String,
    canPlay: Boolean,
    onOpen: () -> Unit,
    onPlay: () -> Unit
) {
    val cardShape = RoundedCornerShape(22.dp)
    GlowPress(
        onClick = onOpen,
        shape = cardShape,
        modifier = Modifier
            .fillMaxWidth()
            .groupedSurface(cardShape, reactive = false)
            .border(0.75.dp, tint.copy(alpha = 0.30f), cardShape)
    ) {
        Row(
            Modifier.fillMaxWidth().padding(14.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            Box(
                Modifier
                    .size(48.dp)
                    .tintedGlass(RoundedCornerShape(15.dp), tint, swell = 0.08f),
                contentAlignment = Alignment.Center
            ) {
                Icon(icon, null, tint = Color.White, modifier = Modifier.size(22.dp))
            }
            Spacer(Modifier.width(13.dp))
            Column(Modifier.weight(1f)) {
                Text(title, color = TextPrimary, fontSize = 16.sp, fontWeight = FontWeight.Bold)
                Text(subtitle, color = TextSecondary, fontSize = 12.5.sp)
            }
            if (canPlay) {
                GlassIconButton(
                    AppleIcons.PlayArrow, "Play",
                    onClick = onPlay,
                    size = 38.dp,
                    iconSize = 18.dp,
                    tint = tint,
                    filled = true
                )
            } else {
                Icon(AppleIcons.ChevronRight, null, tint = TextTertiary, modifier = Modifier.size(18.dp))
            }
        }
    }
}

@Composable
private fun CustomPlaylistRow(
    playlist: MediaPlaylist,
    itemCount: Int,
    unitSingular: String,
    unitPlural: String,
    accent: Color,
    preview: MediaEntry?,
    scrollTrack: GlassScrollState,
    onOpen: () -> Unit,
    onPlay: () -> Unit,
    onRename: () -> Unit
) {
    val cardShape = VerticalCardShape
    GlowPress(
        onClick = onOpen,
        onLongClick = onRename,
        shape = cardShape,
        modifier = Modifier
            .fillMaxWidth()
            .liquidScrollCard(scrollTrack, edgeScale = 0.020f)
            .groupedSurface(cardShape, reactive = false)
    ) {
        Row(
            Modifier.fillMaxWidth().padding(start = 12.dp, end = 6.dp, top = 10.dp, bottom = 10.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            if (preview != null) {
                MediaThumbnail(
                    entry = preview,
                    fallbackIcon = AppleIcons.QueueMusic,
                    fallbackTint = accent,
                    modifier = Modifier.size(46.dp).clip(RoundedCornerShape(13.dp))
                )
            } else {
                Box(
                    Modifier
                        .size(46.dp)
                        .glassTile(RoundedCornerShape(13.dp), 0.14f, accent),
                    contentAlignment = Alignment.Center
                ) {
                    Icon(AppleIcons.QueueMusic, null, tint = accent, modifier = Modifier.size(20.dp))
                }
            }
            Spacer(Modifier.width(12.dp))
            Column(Modifier.weight(1f)) {
                Text(
                    playlist.name,
                    color = TextPrimary,
                    fontSize = 15.sp,
                    fontWeight = FontWeight.SemiBold,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis
                )
                Text(
                    "$itemCount ${if (itemCount == 1) unitSingular else unitPlural}",
                    color = TextSecondary,
                    fontSize = 12.sp
                )
            }
            if (itemCount > 0) {
                GlassIconButton(
                    AppleIcons.PlayArrow, "Play",
                    onClick = onPlay,
                    size = 34.dp,
                    iconSize = 16.dp,
                    tint = accent,
                    filled = false
                )
            }
            GlassIconButton(
                AppleIcons.Edit, "Rename",
                onClick = onRename,
                size = 34.dp,
                iconSize = 15.dp,
                tint = TextSecondary,
                filled = false
            )
        }
    }
}

// ── Floating Action Menu Row ─────────────────────────────────────────────────

@Composable
private fun MediaActionRow(
    icon: ImageVector,
    label: String,
    tint: Color,
    destructive: Boolean = false,
    onClick: () -> Unit
) {
    GlowPress(
        onClick = onClick,
        shape = RoundedCornerShape(14.dp),
        modifier = Modifier.fillMaxWidth()
    ) {
        Row(
            Modifier.fillMaxWidth().padding(horizontal = 10.dp, vertical = 9.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            Icon(icon, null, tint = if (destructive) BadText else tint, modifier = Modifier.size(17.dp))
            Spacer(Modifier.width(10.dp))
            Text(
                label,
                color = if (destructive) BadText else TextPrimary,
                fontSize = 13.5.sp,
                fontWeight = FontWeight.Medium,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis
            )
        }
    }
}

// ── One-Time Instant Delete Access Modal ─────────────────────────────────────

@Composable
private fun InstantDeletePermissionDialog(
    onEnableInstant: () -> Unit,
    onDeleteOnce: () -> Unit,
    onDismiss: () -> Unit
) {
    val view = LocalView.current
    DisposableEffect(Unit) {
        Haptics.fire(view, Hx.WINDOW_OPEN)
        onDispose { Haptics.fire(view, Hx.WINDOW_CLOSE) }
    }
    BackHandler(enabled = true) { onDismiss() }
    GlassLiveWindowLease(active = true)
    val enter = remember { Animatable(0f) }
    LaunchedEffect(Unit) {
        if (PerfTier.low) enter.animateTo(1f, tween(120))
        else enter.animateTo(1f, AurexMotion.SpringBloom)
    }
    val scrimColor = scrim(0.52f)
    Box(
        Modifier
            .fillMaxSize()
            .drawBehind { drawRect(scrimColor.copy(alpha = scrimColor.alpha * enter.value.coerceIn(0f, 1f))) }
            .clickable(remember { MutableInteractionSource() }, null, onClick = onDismiss),
        contentAlignment = Alignment.Center
    ) {
        Column(
            Modifier
                .padding(22.dp)
                .widthIn(max = 336.dp)
                .graphicsLayer {
                    val p = enter.value
                    alpha = p.coerceIn(0f, 1f)
                    val sc = 0.90f + 0.10f * p
                    scaleX = sc; scaleY = sc
                }
                .liquidWindowDrag(
                    maxPullDp = 52.dp,
                    dismissDir = LiquidDismissDir.DOWN,
                    dismissThresholdDp = 96.dp,
                    onDismiss = onDismiss
                )
                .liquidGlass(FloatingPopoverShape, 1.22f, 0.08f, reactive = false, blurProgress = { 1f })
                .liquidEntranceSheen()
                .clickable(remember { MutableInteractionSource() }, null) {}
                .padding(20.dp),
            horizontalAlignment = Alignment.CenterHorizontally
        ) {
            Box(
                Modifier
                    .size(52.dp)
                    .tintedGlass(CircleShape, LocalGlassStyle.current.accent, swell = 0.06f),
                contentAlignment = Alignment.Center
            ) {
                Icon(AppleIcons.Delete, null, tint = Color.White, modifier = Modifier.size(24.dp))
            }
            Spacer(Modifier.height(14.dp))
            Text(
                "Delete without asking every time?",
                color = TextPrimary,
                fontSize = 17.5.sp,
                fontWeight = FontWeight.Bold,
                textAlign = TextAlign.Center,
                letterSpacing = (-0.2).sp
            )
            Spacer(Modifier.height(8.dp))
            Text(
                "Allow All files access once so Aurex Player can delete videos and songs instantly without Android asking every time.",
                color = TextSecondary,
                fontSize = 13.5.sp,
                lineHeight = 19.sp,
                textAlign = TextAlign.Center
            )
            Spacer(Modifier.height(18.dp))
            Column(Modifier.fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                GlassPillButton(
                    "Allow instant delete",
                    onClick = onEnableInstant,
                    icon = AppleIcons.Check,
                    accent = true,
                    modifier = Modifier.fillMaxWidth()
                )
                GlassPillButton(
                    "Delete this time only",
                    onClick = onDeleteOnce,
                    modifier = Modifier.fillMaxWidth()
                )
            }
        }
    }
}

// ── Native Media Player App Icon Dialog (Zero white border on ALL OSes) ──────

@Composable
private fun MediaAppIconDialog(
    enabled: Boolean,
    onToggle: (Boolean) -> Unit,
    onDismiss: () -> Unit
) {
    val view = LocalView.current
    DisposableEffect(Unit) {
        Haptics.fire(view, Hx.WINDOW_OPEN)
        onDispose { Haptics.fire(view, Hx.WINDOW_CLOSE) }
    }
    BackHandler(enabled = true) { onDismiss() }
    GlassLiveWindowLease(active = true)
    val enter = remember { Animatable(0f) }
    LaunchedEffect(Unit) {
        if (PerfTier.low) enter.animateTo(1f, tween(120))
        else enter.animateTo(1f, AurexMotion.SpringBloom)
    }
    val scrimColor = scrim(0.52f)
    Box(
        Modifier
            .fillMaxSize()
            .drawBehind { drawRect(scrimColor.copy(alpha = scrimColor.alpha * enter.value.coerceIn(0f, 1f))) }
            .clickable(remember { MutableInteractionSource() }, null, onClick = onDismiss),
        contentAlignment = Alignment.Center
    ) {
        Column(
            Modifier
                .padding(22.dp)
                .widthIn(max = 336.dp)
                .graphicsLayer {
                    val p = enter.value
                    alpha = p.coerceIn(0f, 1f)
                    val sc = 0.90f + 0.10f * p
                    scaleX = sc; scaleY = sc
                }
                .liquidWindowDrag(
                    maxPullDp = 52.dp,
                    dismissDir = LiquidDismissDir.DOWN,
                    dismissThresholdDp = 96.dp,
                    onDismiss = onDismiss
                )
                .liquidGlass(FloatingPopoverShape, 1.22f, 0.08f, reactive = false, blurProgress = { 1f })
                .liquidEntranceSheen()
                .clickable(remember { MutableInteractionSource() }, null) {}
                .padding(20.dp),
            horizontalAlignment = Alignment.CenterHorizontally
        ) {
            Image(
                painter = painterResource(R.drawable.ic_media_player_logo),
                contentDescription = "Aurex Player",
                contentScale = ContentScale.Crop,
                modifier = Modifier
                    .size(66.dp)
                    .clip(CircleShape)
                    .border(1.dp, Color.White.copy(alpha = 0.30f), CircleShape)
            )
            Spacer(Modifier.height(14.dp))
            Text(
                if (enabled) "Aurex Player icon is active" else "Add Aurex Player app icon?",
                color = TextPrimary,
                fontSize = 18.sp,
                fontWeight = FontWeight.Bold,
                textAlign = TextAlign.Center,
                letterSpacing = (-0.2).sp
            )
            Spacer(Modifier.height(8.dp))
            Text(
                if (enabled) "Available in your App Drawer & Home screen as a standalone native app icon. You can hide it anytime."
                else "Adds a native full-bleed Aurex Player icon to your launcher — opens in its own window with no white border on any Android OS.",
                color = TextSecondary,
                fontSize = 13.5.sp,
                lineHeight = 19.sp,
                textAlign = TextAlign.Center
            )
            Spacer(Modifier.height(18.dp))
            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                GlassPillButton(if (enabled) "Close" else "Not now", onClick = onDismiss, modifier = Modifier.weight(1f))
                if (enabled) {
                    GlassPillButton("Hide icon", onClick = { onToggle(false) }, accentColor = Bad, modifier = Modifier.weight(1f))
                } else {
                    GlassPillButton("Add icon", onClick = { onToggle(true) }, icon = AppleIcons.AddHome, accent = true, modifier = Modifier.weight(1f))
                }
            }
        }
    }
}

// ── Playlist Picker & Name Dialogs ───────────────────────────────────────────

@Composable
private fun PlaylistPickerDialog(
    subtitle: String,
    playlists: List<MediaPlaylist>,
    accent: Color,
    onPick: (MediaPlaylist) -> Unit,
    onCreateAndAdd: (String) -> Unit,
    onDismiss: () -> Unit
) {
    val view = LocalView.current
    DisposableEffect(Unit) {
        Haptics.fire(view, Hx.WINDOW_OPEN)
        onDispose { Haptics.fire(view, Hx.WINDOW_CLOSE) }
    }
    BackHandler(enabled = true) { onDismiss() }
    GlassLiveWindowLease(active = true)
    val enter = remember { Animatable(0f) }
    LaunchedEffect(Unit) {
        if (PerfTier.low) enter.animateTo(1f, tween(120))
        else enter.animateTo(1f, AurexMotion.SpringBloom)
    }
    var newName by remember { mutableStateOf("") }
    val scrimColor = scrim(0.50f)
    Box(
        Modifier
            .fillMaxSize()
            .drawBehind { drawRect(scrimColor.copy(alpha = scrimColor.alpha * enter.value.coerceIn(0f, 1f))) }
            .clickable(remember { MutableInteractionSource() }, null, onClick = onDismiss),
        contentAlignment = Alignment.Center
    ) {
        Column(
            Modifier
                .padding(20.dp)
                .widthIn(max = 336.dp)
                .imePadding()
                .graphicsLayer {
                    val p = enter.value
                    alpha = p.coerceIn(0f, 1f)
                    val sc = 0.90f + 0.10f * p
                    scaleX = sc; scaleY = sc
                }
                .liquidGlass(FloatingPopoverShape, 1.22f, 0.08f, reactive = false, blurProgress = { 1f })
                .liquidEntranceSheen()
                .clickable(remember { MutableInteractionSource() }, null) {}
                .padding(18.dp)
        ) {
            Text("Add to playlist", color = TextPrimary, fontSize = 17.5.sp, fontWeight = FontWeight.Bold)
            Spacer(Modifier.height(3.dp))
            Text(subtitle, color = TextSecondary, fontSize = 12.5.sp, maxLines = 1, overflow = TextOverflow.Ellipsis)
            Spacer(Modifier.height(12.dp))
            if (playlists.isNotEmpty()) {
                Column(
                    Modifier.fillMaxWidth().heightIn(max = 210.dp).verticalScroll(rememberScrollState()),
                    verticalArrangement = Arrangement.spacedBy(4.dp)
                ) {
                    playlists.forEach { pl ->
                        GlowPress(
                            onClick = { onPick(pl) },
                            shape = RoundedCornerShape(14.dp),
                            modifier = Modifier
                                .fillMaxWidth()
                                .glassTile(RoundedCornerShape(14.dp), 0.08f)
                        ) {
                            Row(
                                Modifier.fillMaxWidth().padding(horizontal = 12.dp, vertical = 10.dp),
                                verticalAlignment = Alignment.CenterVertically
                            ) {
                                Icon(AppleIcons.QueueMusic, null, tint = accent, modifier = Modifier.size(17.dp))
                                Spacer(Modifier.width(10.dp))
                                Text(pl.name, color = TextPrimary, fontSize = 14.sp, modifier = Modifier.weight(1f), maxLines = 1, overflow = TextOverflow.Ellipsis)
                                Text("${pl.uris.size}", color = TextTertiary, fontSize = 12.sp)
                            }
                        }
                    }
                }
                Spacer(Modifier.height(12.dp))
            }
            Row(
                Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(8.dp),
                verticalAlignment = Alignment.CenterVertically
            ) {
                Box(
                    Modifier
                        .weight(1f)
                        .clip(RoundedCornerShape(14.dp))
                        .background(TextPrimary.copy(alpha = 0.08f), RoundedCornerShape(14.dp))
                        .padding(horizontal = 12.dp, vertical = 10.dp)
                ) {
                    if (newName.isEmpty()) Text("New playlist name", color = TextTertiary, fontSize = 13.5.sp)
                    BasicTextField(
                        value = newName,
                        onValueChange = { newName = it },
                        singleLine = true,
                        textStyle = TextStyle(color = TextPrimary, fontSize = 14.sp),
                        cursorBrush = SolidColor(accent),
                        keyboardOptions = KeyboardOptions(imeAction = ImeAction.Done),
                        keyboardActions = KeyboardActions(onDone = {
                            if (newName.isNotBlank()) onCreateAndAdd(newName)
                        }),
                        modifier = Modifier.fillMaxWidth()
                    )
                }
                GlassPillButton(
                    "Add",
                    onClick = { if (newName.isNotBlank()) onCreateAndAdd(newName) },
                    accentColor = accent,
                    enabled = newName.isNotBlank()
                )
            }
        }
    }
}

@Composable
private fun PlaylistNameDialog(
    title: String,
    placeholder: String,
    initial: String,
    confirmLabel: String,
    accent: Color,
    onSave: (String) -> Unit,
    onDismiss: () -> Unit
) {
    val view = LocalView.current
    DisposableEffect(Unit) {
        Haptics.fire(view, Hx.WINDOW_OPEN)
        onDispose { Haptics.fire(view, Hx.WINDOW_CLOSE) }
    }
    BackHandler(enabled = true) { onDismiss() }
    GlassLiveWindowLease(active = true)
    val enter = remember { Animatable(0f) }
    val focus = remember { FocusRequester() }
    LaunchedEffect(Unit) {
        if (PerfTier.low) enter.animateTo(1f, tween(120))
        else enter.animateTo(1f, AurexMotion.SpringBloom)
        runCatching { focus.requestFocus() }
    }
    var draft by remember(initial) { mutableStateOf(initial) }
    val scrimColor = scrim(0.50f)
    Box(
        Modifier
            .fillMaxSize()
            .drawBehind { drawRect(scrimColor.copy(alpha = scrimColor.alpha * enter.value.coerceIn(0f, 1f))) }
            .clickable(remember { MutableInteractionSource() }, null, onClick = onDismiss),
        contentAlignment = Alignment.Center
    ) {
        Column(
            Modifier
                .padding(20.dp)
                .widthIn(max = 328.dp)
                .imePadding()
                .graphicsLayer {
                    val p = enter.value
                    alpha = p.coerceIn(0f, 1f)
                    val sc = 0.90f + 0.10f * p
                    scaleX = sc; scaleY = sc
                }
                .liquidGlass(FloatingPopoverShape, 1.22f, 0.08f, reactive = false, blurProgress = { 1f })
                .liquidEntranceSheen()
                .clickable(remember { MutableInteractionSource() }, null) {}
                .padding(18.dp)
        ) {
            Text(title, color = TextPrimary, fontSize = 17.5.sp, fontWeight = FontWeight.Bold)
            Spacer(Modifier.height(12.dp))
            Box(
                Modifier
                    .fillMaxWidth()
                    .clip(RoundedCornerShape(14.dp))
                    .background(TextPrimary.copy(alpha = 0.08f), RoundedCornerShape(14.dp))
                    .padding(horizontal = 12.dp, vertical = 11.dp)
            ) {
                if (draft.isEmpty()) Text(placeholder, color = TextTertiary, fontSize = 14.sp)
                BasicTextField(
                    value = draft,
                    onValueChange = { draft = it },
                    singleLine = true,
                    textStyle = TextStyle(color = TextPrimary, fontSize = 14.5.sp),
                    cursorBrush = SolidColor(accent),
                    keyboardOptions = KeyboardOptions(imeAction = ImeAction.Done),
                    keyboardActions = KeyboardActions(onDone = {
                        if (draft.isNotBlank()) onSave(draft)
                    }),
                    modifier = Modifier.fillMaxWidth().focusRequester(focus)
                )
            }
            Spacer(Modifier.height(16.dp))
            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp, Alignment.End)) {
                GlassPillButton("Cancel", onDismiss)
                GlassPillButton(
                    confirmLabel,
                    onClick = { if (draft.isNotBlank()) onSave(draft) },
                    accentColor = accent,
                    enabled = draft.isNotBlank()
                )
            }
        }
    }
}

// ── File Info Dialog ─────────────────────────────────────────────────────────

@Composable
private fun MediaInfoDialog(
    entry: MediaEntry,
    onDismiss: () -> Unit
) {
    val view = LocalView.current
    DisposableEffect(Unit) {
        Haptics.fire(view, Hx.WINDOW_OPEN)
        onDispose { Haptics.fire(view, Hx.WINDOW_CLOSE) }
    }
    BackHandler(enabled = true) { onDismiss() }
    GlassLiveWindowLease(active = true)
    val enter = remember { Animatable(0f) }
    LaunchedEffect(Unit) {
        if (PerfTier.low) enter.animateTo(1f, tween(120))
        else enter.animateTo(1f, AurexMotion.SpringBloom)
    }
    val dateStr = remember(entry.dateModifiedSec) {
        if (entry.dateModifiedSec > 0L) {
            runCatching { DateFormat.getDateTimeInstance(DateFormat.MEDIUM, DateFormat.SHORT, Locale.getDefault()).format(Date(entry.dateModifiedSec * 1000L)) }
                .getOrDefault("—")
        } else "—"
    }
    val scrimColor = scrim(0.50f)
    Box(
        Modifier
            .fillMaxSize()
            .drawBehind { drawRect(scrimColor.copy(alpha = scrimColor.alpha * enter.value.coerceIn(0f, 1f))) }
            .clickable(remember { MutableInteractionSource() }, null, onClick = onDismiss),
        contentAlignment = Alignment.Center
    ) {
        Column(
            Modifier
                .padding(20.dp)
                .widthIn(max = 336.dp)
                .graphicsLayer {
                    val p = enter.value
                    alpha = p.coerceIn(0f, 1f)
                    val sc = 0.90f + 0.10f * p
                    scaleX = sc; scaleY = sc
                }
                .liquidWindowDrag(
                    maxPullDp = 48.dp,
                    dismissDir = LiquidDismissDir.DOWN,
                    dismissThresholdDp = 90.dp,
                    onDismiss = onDismiss
                )
                .liquidGlass(FloatingPopoverShape, 1.22f, 0.08f, reactive = false, blurProgress = { 1f })
                .liquidEntranceSheen()
                .clickable(remember { MutableInteractionSource() }, null) {}
                .padding(18.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp)
        ) {
            Text("File info", color = TextPrimary, fontSize = 17.5.sp, fontWeight = FontWeight.Bold)
            InfoKvRow("Name", entry.title)
            InfoKvRow("Folder", entry.folderName)
            InfoKvRow("Size", formatBytes(entry.sizeBytes))
            if (entry.durationMs > 0L) InfoKvRow("Duration", MediaHubStore.formatDuration(entry.durationMs))
            if (entry.isVideo && entry.width > 0 && entry.height > 0) {
                val qTag = MediaHubStore.resTag(entry.width, entry.height)
                InfoKvRow("Resolution", if (qTag.isNotEmpty()) "${entry.width} × ${entry.height} ($qTag)" else "${entry.width} × ${entry.height}")
            }
            if (entry.mime.isNotBlank()) InfoKvRow("Format", entry.mime)
            InfoKvRow("Modified", dateStr)
            Spacer(Modifier.height(4.dp))
            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.End) {
                GlassPillButton("Done", onDismiss, accent = true)
            }
        }
    }
}

@Composable
private fun InfoKvRow(k: String, v: String) {
    Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.Top) {
        Text(k, color = TextSecondary, fontSize = 12.5.sp, modifier = Modifier.width(82.dp))
        Text(v, color = TextPrimary, fontSize = 13.sp, fontWeight = FontWeight.Medium, modifier = Modifier.weight(1f))
    }
}


// ── Floating Apple Liquid Glass Now Playing Mini-Player Bar ──────────────────

@Composable
private fun MediaNowPlayingMiniBar(
    isVideoAudio: Boolean = false,
    isOnlineVideoAudio: Boolean = false,
    onOpen: () -> Unit,
    onRestorePip: () -> Unit = {},
    onToggle: () -> Unit,
    onNext: () -> Unit,
    onClose: () -> Unit
) {
    if (!isVideoAudio && AudioEngine.currentTrack == null) return
    val meta = if (isVideoAudio) null else AudioEngine.activeMeta
    val playing = when {
        isOnlineVideoAudio -> OnlineVideoPip.isPlaying
        isVideoAudio -> LocalVideoPip.isPlaying
        else -> AudioEngine.isPlaying
    }
    val title = when {
        isOnlineVideoAudio -> OnlineVideoPip.title.ifBlank { "Online video" }
        isVideoAudio -> LocalVideoPip.title
        else -> meta?.title?.ifBlank { AudioEngine.currentTrack?.title ?: "Aurex Player" } ?: (AudioEngine.currentTrack?.title ?: "Aurex Player")
    }
    val artist = when {
        isOnlineVideoAudio -> OnlineVideoPip.hostLabel.ifBlank { "Aurex Player" }
        isVideoAudio -> "Aurex Player"
        else -> meta?.artist.orEmpty().ifBlank { "Aurex Player" }
    }
    val rawArt = when {
        isOnlineVideoAudio -> OnlineVideoPip.thumbBmp
        isVideoAudio -> LocalVideoPip.thumbBmp
        else -> meta?.artBmp
    }
    val artImg = remember(rawArt) { rawArt?.takeIf { !it.isRecycled }?.asImageBitmap() }
    val dur = if (isVideoAudio) 1L else AudioEngine.durationMs.coerceAtLeast(1L)
    val frac = if (!isVideoAudio && AudioEngine.durationMs > 0L) (AudioEngine.positionMs.toFloat() / dur.toFloat()).coerceIn(0f, 1f) else 0f
    val hasNext = when {
        isOnlineVideoAudio -> OnlineVideoPip.hasNext
        isVideoAudio -> LocalVideoPip.hasNext
        else -> AudioEngine.queue.size > 1
    }
    val barShape = RoundedCornerShape(22.dp)

    Box(
        Modifier
            .widthIn(max = 520.dp)
            .fillMaxWidth()
            .liquidGlass(barShape, 1.14f, 0.05f, reactive = false)
            .clip(barShape)
            .clickableHaptic(onClick = onOpen)
    ) {
        Row(
            Modifier
                .fillMaxWidth()
                .padding(start = 10.dp, end = 6.dp, top = 8.dp, bottom = 10.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            Box(
                Modifier
                    .size(40.dp)
                    .clip(RoundedCornerShape(11.dp))
                    .background(MusicRed.copy(alpha = 0.22f)),
                contentAlignment = Alignment.Center
            ) {
                if (artImg != null) {
                    Image(
                        bitmap = artImg,
                        contentDescription = null,
                        contentScale = ContentScale.Crop,
                        modifier = Modifier.fillMaxSize()
                    )
                } else {
                    Icon(AppleIcons.MusicNote, null, tint = MusicRed, modifier = Modifier.size(19.dp))
                }
            }
            Spacer(Modifier.width(10.dp))
            Column(Modifier.weight(1f)) {
                Text(
                    title,
                    color = TextPrimary,
                    fontSize = 13.5.sp,
                    fontWeight = FontWeight.SemiBold,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis
                )
                Text(
                    artist,
                    color = TextSecondary,
                    fontSize = 11.sp,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis
                )
            }
            if (isVideoAudio) {
                GlassIconButton(
                    AppleIcons.PictureInPictureAlt,
                    "Switch to video PiP",
                    onClick = onRestorePip,
                    size = 34.dp,
                    iconSize = 18.dp,
                    tint = TextPrimary,
                    filled = false
                )
            }
            GlassIconButton(
                if (playing) AppleIcons.Pause else AppleIcons.PlayArrow,
                if (playing) "Pause" else "Play",
                onClick = onToggle,
                size = 36.dp,
                iconSize = 19.dp,
                tint = MusicRed,
                filled = false
            )
            if (hasNext) {
                GlassIconButton(
                    AppleIcons.SkipNext,
                    "Next",
                    onClick = onNext,
                    size = 34.dp,
                    iconSize = 18.dp,
                    tint = TextPrimary,
                    filled = false
                )
            }
            GlassIconButton(
                AppleIcons.Close,
                "Stop playback",
                onClick = onClose,
                size = 32.dp,
                iconSize = 15.dp,
                tint = TextSecondary,
                filled = false
            )
        }
        if (frac > 0.005f) {
            Box(
                Modifier
                    .align(Alignment.BottomStart)
                    .fillMaxWidth()
                    .height(2.dp)
                    .background(TextPrimary.copy(alpha = 0.08f))
            ) {
                Box(
                    Modifier
                        .fillMaxWidth(frac)
                        .fillMaxHeight()
                        .background(MusicRed)
                )
            }
        }
    }
}


@Composable
private fun VaultBulkActionBar(
    accent: Color,
    onUnhide: () -> Unit,
    onShare: () -> Unit,
    onDelete: () -> Unit
) {
    UnifiedSelectionActionBar {
        UnifiedSelectionAction(AppleIcons.Visibility, "Unhide", accent, onClick = onUnhide)
        UnifiedSelectionAction(AppleIcons.Share, "Share", TextPrimary, onClick = onShare)
        UnifiedSelectionAction(AppleIcons.Delete, "Delete", BadText, onClick = onDelete)
    }
}

@Composable
private fun HiddenVideoVaultView(
    items: List<VaultVideoItem>,
    topPad: Dp,
    bottomPad: Dp,
    accent: Color,
    scrollTrack: GlassScrollState,
    dragSel: DragSelect,
    selectedIds: Set<Int>,
    onSelectedIds: (Set<Int>) -> Unit,
    selecting: Boolean,
    swipeDeleteOn: Boolean,
    swipeShareOn: Boolean,
    busy: Boolean,
    onTapItem: (Int, VaultVideoItem) -> Unit,
    onUnhide: (VaultVideoItem) -> Unit,
    onShare: (VaultVideoItem) -> Unit,
    onDelete: (VaultVideoItem) -> Unit
) {
    val ctx = LocalContext.current
    val listState = rememberLazyListState()
    RegisterLazyListForScrollCapture(listState)
    LazyColumn(
        state = listState,
        modifier = Modifier
            .fillMaxSize()
            .statusBarsPadding()
            .navigationBarsPadding()
            .liquidOverscrollJelly()
            .liquidScrollTrack(scrollTrack)
            .dragSelect(
                ds = dragSel,
                listState = listState,
                ids = remember(items) { val ids = items.map { it.selectId }; { ids } },
                selection = { selectedIds },
                onSelection = onSelectedIds
            ),
        contentPadding = PaddingValues(start = 16.dp, end = 16.dp, top = topPad, bottom = bottomPad),
        verticalArrangement = Arrangement.spacedBy(10.dp)
    ) {
        if (items.isEmpty()) {
            item(key = "vaultEmpty") {
                EmptyState(
                    icon = AppleIcons.Lock,
                    title = "No hidden videos yet",
                    subtitle = "Tap ⋯ → Hide & lock on any video in Aurex Player or Downloads to keep it privately locked here."
                )
            }
        } else {
            itemsIndexed(items, key = { _, it -> it.id }) { idx, item ->
                val isSel = item.selectId in selectedIds
                SwipeActionRow(
                    enabled = (swipeDeleteOn || swipeShareOn) && !busy && !selecting && !dragSel.active,
                    deleteOn = swipeDeleteOn,
                    shareOn = swipeShareOn,
                    canShare = !busy,
                    springBackOnDelete = true,
                    onDelete = { onDelete(item) },
                    onShare = { onShare(item) },
                    onShareBlocked = {},
                    cornerDp = VerticalCardRadius,
                    modifier = Modifier
                        .animateItem(placementSpec = spring(dampingRatio = 0.85f, stiffness = 440f))
                        .trackRow(item.selectId, dragSel)
                ) {
                    VaultVideoRow(
                        ctx = ctx,
                        item = item,
                        accent = accent,
                        selecting = selecting,
                        selected = isSel,
                        busy = busy,
                        scrollTrack = scrollTrack,
                        onTap = { onTapItem(idx, item) },
                        onUnhide = { onUnhide(item) }
                    )
                }
            }
        }
    }
}

@Composable
private fun VaultVideoRow(
    ctx: Context,
    item: VaultVideoItem,
    accent: Color,
    selecting: Boolean,
    selected: Boolean,
    busy: Boolean,
    scrollTrack: GlassScrollState,
    onTap: () -> Unit,
    onUnhide: () -> Unit
) {
    val dark = LocalPalette.current.dark
    var bmp by remember(item.id) { mutableStateOf(VideoVault.peekThumb(item.id)) }
    LaunchedEffect(item.id) {
        if (bmp == null) bmp = VideoVault.loadThumb(ctx, item)
    }
    val img = remember(bmp) { bmp?.takeIf { !it.isRecycled }?.asImageBitmap() }
    val dur = MediaHubStore.formatDuration(item.durationMs)
    val resTag = MediaHubStore.resTag(item.width, item.height)
    val meta = buildList {
        if (resTag.isNotEmpty()) add(resTag)
        if (dur.isNotEmpty()) add(dur)
        if (item.sizeBytes > 0L) add(formatBytes(item.sizeBytes))
    }.joinToString(" · ")
    val shape = VerticalCardShape

    Box(
        Modifier
            .fillMaxWidth()
            .liquidScrollCard(scrollTrack, edgeScale = 0.020f)
            .groupedSurface(shape, reactive = false)
            .selectableCardHighlight(selected = selected, accent = accent)
            .tapOrHold(
                onHold = {},
                holdEnabled = false,
                tapKind = if (selecting) (if (selected) Hx.TOGGLE_OFF else Hx.TOGGLE_ON) else Hx.TAP,
                onTap = onTap
            )
    ) {
        Row(
            Modifier
                .fillMaxWidth()
                .padding(start = 10.dp, end = 8.dp, top = 10.dp, bottom = 10.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            SelectableDotSlot(selecting = selecting, selected = selected, accent = accent, endSpace = 10.dp)
            Box(
                Modifier
                    .width(96.dp)
                    .height(60.dp)
                    .clip(RoundedCornerShape(12.dp))
                    .background(Color(0xFF10131C)),
                contentAlignment = Alignment.Center
            ) {
                if (img != null) {
                    Image(
                        bitmap = img,
                        contentDescription = null,
                        contentScale = ContentScale.Crop,
                        modifier = Modifier.fillMaxSize()
                    )
                } else {
                    Icon(AppleIcons.Video, null, tint = accent.copy(alpha = 0.85f), modifier = Modifier.size(22.dp))
                }
                if (dur.isNotEmpty()) {
                    Text(
                        dur,
                        color = Color.White,
                        fontSize = 10.sp,
                        fontWeight = FontWeight.Bold,
                        modifier = Modifier
                            .align(Alignment.BottomEnd)
                            .padding(4.dp)
                            .clip(RoundedCornerShape(6.dp))
                            .background(Color.Black.copy(alpha = 0.70f), RoundedCornerShape(6.dp))
                            .padding(horizontal = 5.dp, vertical = 1.5.dp)
                    )
                }
            }
            Spacer(Modifier.width(11.dp))
            Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(3.dp)) {
                Text(
                    item.title,
                    color = TextPrimary,
                    fontSize = 14.sp,
                    fontWeight = FontWeight.SemiBold,
                    maxLines = 2,
                    overflow = TextOverflow.Ellipsis
                )
                if (meta.isNotEmpty()) {
                    Text(
                        meta,
                        color = TextSecondary,
                        fontSize = 11.5.sp,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis
                    )
                }
            }
            if (!selecting) {
                Spacer(Modifier.width(4.dp))
                GlassIconButton(
                    AppleIcons.Visibility,
                    "Unhide video",
                    onClick = { if (!busy) onUnhide() },
                    size = 34.dp,
                    iconSize = 17.dp,
                    tint = accent,
                    filled = false
                )
            }
        }
    }
}

@Composable
private fun VaultPinDialog(
    hasPin: Boolean,
    accent: Color,
    onUnlock: (String) -> Boolean,
    onDismiss: () -> Unit
) {
    var pin by remember { mutableStateOf("") }
    var err by remember { mutableStateOf<String?>(null) }
    Box(
        Modifier
            .fillMaxSize()
            .background(Color.Black.copy(alpha = 0.48f))
            .clickable(remember { MutableInteractionSource() }, null) { onDismiss() },
        contentAlignment = Alignment.Center
    ) {
        Column(
            Modifier
                .padding(horizontal = 24.dp)
                .widthIn(max = 340.dp)
                .fillMaxWidth()
                .liquidGlass(CardShape, 1.18f, 0.05f, reactive = false)
                .clickable(remember { MutableInteractionSource() }, null) {}
                .padding(18.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp)
        ) {
            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                Box(
                    Modifier
                        .size(34.dp)
                        .clip(CircleShape)
                        .background(accent.copy(alpha = 0.16f), CircleShape),
                    contentAlignment = Alignment.Center
                ) {
                    Icon(AppleIcons.Lock, null, tint = accent, modifier = Modifier.size(18.dp))
                }
                Column(Modifier.weight(1f)) {
                    Text(
                        if (hasPin) "Enter Vault PIN" else "Create Vault PIN",
                        color = TextPrimary,
                        fontSize = 16.5.sp,
                        fontWeight = FontWeight.Bold
                    )
                    Text(
                        if (hasPin) "Unlock your private hidden videos" else "No phone screen lock detected · Set a 4–6 digit PIN",
                        color = TextSecondary,
                        fontSize = 11.5.sp
                    )
                }
            }
            BasicTextField(
                value = pin,
                onValueChange = { raw ->
                    pin = raw.filter { it.isDigit() }.take(6)
                    err = null
                },
                singleLine = true,
                textStyle = androidx.compose.ui.text.TextStyle(
                    color = TextPrimary,
                    fontSize = 18.sp,
                    fontWeight = FontWeight.Bold,
                    letterSpacing = 6.sp,
                    textAlign = TextAlign.Center
                ),
                keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.NumberPassword),
                visualTransformation = PasswordVisualTransformation(),
                cursorBrush = SolidColor(accent),
                modifier = Modifier
                    .fillMaxWidth()
                    .clip(RoundedCornerShape(14.dp))
                    .background(Color.White.copy(alpha = 0.08f), RoundedCornerShape(14.dp))
                    .border(0.8.dp, if (err != null) BadText else Separator, RoundedCornerShape(14.dp))
                    .padding(horizontal = 14.dp, vertical = 12.dp)
            )
            if (err != null) {
                Text(err.orEmpty(), color = BadText, fontSize = 12.sp, fontWeight = FontWeight.Medium)
            }
            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                GlassPillButton("Cancel", onDismiss, modifier = Modifier.weight(1f))
                GlassPillButton(
                    if (hasPin) "Unlock" else "Save",
                    onClick = {
                        if (pin.length < 4) {
                            err = "Enter at least 4 digits"
                        } else if (!onUnlock(pin)) {
                            err = "Incorrect PIN"
                            pin = ""
                        }
                    },
                    accentColor = accent,
                    modifier = Modifier.weight(1f)
                )
            }
        }
    }
}

@Composable
private fun VaultConfirmDeleteDialog(
    items: List<VaultVideoItem>,
    onConfirm: () -> Unit,
    onDismiss: () -> Unit
) {
    val count = items.size
    val heading = if (count == 1) "Delete permanently?" else "Delete $count videos?"
    val body = if (count == 1) {
        "\"${items.first().title}\" will be permanently removed from your Private Vault and cannot be recovered."
    } else {
        "$count hidden videos will be permanently removed from your Private Vault and cannot be recovered."
    }
    Box(
        Modifier
            .fillMaxSize()
            .background(Color.Black.copy(alpha = 0.48f))
            .clickable(remember { MutableInteractionSource() }, null) { onDismiss() },
        contentAlignment = Alignment.Center
    ) {
        Column(
            Modifier
                .padding(horizontal = 24.dp)
                .widthIn(max = 340.dp)
                .fillMaxWidth()
                .liquidGlass(CardShape, 1.18f, 0.05f, reactive = false)
                .clickable(remember { MutableInteractionSource() }, null) {}
                .padding(18.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp)
        ) {
            Text(heading, color = TextPrimary, fontSize = 16.5.sp, fontWeight = FontWeight.Bold)
            Text(
                body,
                color = TextSecondary,
                fontSize = 13.sp,
                lineHeight = 18.sp
            )
            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                GlassPillButton("Cancel", onDismiss, modifier = Modifier.weight(1f))
                GlassPillButton("Delete", onConfirm, icon = AppleIcons.Delete, accentColor = Bad, modifier = Modifier.weight(1f))
            }
        }
    }
}
