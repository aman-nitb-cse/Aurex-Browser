package com.aurex.browser

import android.view.View
import android.view.ViewGroup
import android.widget.FrameLayout
import androidx.activity.ComponentActivity
import androidx.activity.compose.BackHandler
import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.togetherWith
import androidx.compose.animation.core.animate
import androidx.compose.animation.core.Animatable
import androidx.compose.runtime.derivedStateOf
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.animation.core.FastOutSlowInEasing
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
import androidx.compose.animation.slideInVertically
import androidx.compose.animation.slideOutVertically
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.detectDragGesturesAfterLongPress
import androidx.compose.foundation.gestures.detectVerticalDragGestures
import androidx.compose.foundation.gestures.detectHorizontalDragGestures
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxScope
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.WindowInsetsSides
import androidx.compose.foundation.layout.displayCutout
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.ime
import androidx.compose.foundation.layout.imeAnimationTarget
import androidx.compose.ui.layout.layout
import androidx.compose.foundation.layout.navigationBars
import androidx.compose.foundation.layout.only
import androidx.compose.foundation.layout.statusBars
import androidx.compose.foundation.layout.union
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.requiredSize
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.safeDrawing
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateMapOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.runtime.withFrameNanos
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.draw.drawWithContent
import androidx.compose.ui.draw.shadow
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.draw.drawWithCache
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ColorFilter
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.graphics.TransformOrigin
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.toArgb
import androidx.compose.ui.input.pointer.PointerEventPass
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.layout.positionInRoot
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalSoftwareKeyboardController
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.text.TextRange
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.text.input.VisualTransformation
import androidx.compose.ui.text.input.TextFieldValue
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.viewinterop.AndroidView
import androidx.compose.ui.zIndex
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import androidx.compose.ui.input.pointer.util.VelocityTracker
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.ui.input.pointer.changedToUpIgnoreConsumed
import kotlin.math.abs
import kotlin.math.roundToInt
import android.os.Build

enum class Panel { Tabs, Bookmarks, History, Downloads, Media, Settings }

/** Toolbar actions users can show, hide and reorder. */
val TOOLBAR_ACTIONS = listOf(
    "newtab" to "New tab",
    "tabs" to "Tabs",
    "back" to "Back",
    "forward" to "Forward",
    "home" to "Home",
    "download" to "Downloads",
    "bookmark" to "Bookmark",
    "history" to "History",
    "private" to "Private tab",
    "close_tab" to "Close tab",
    "share" to "Share",
    "find" to "Find",
    "darksite" to "Dark mode",
    "desktop" to "Desktop",
    "reader" to "Reader",
    "split" to "Split screen",
    "screenshot" to "Screenshot",
    "menu" to "Menu"
)

// ── Root screen ──────────────────────────────────────────────────────────────

@OptIn(ExperimentalLayoutApi::class)
@Composable
fun MainScreen(s: BrowserState) {
    val act = LocalContext.current as? ComponentActivity
    val tab = s.tabs.getOrNull(s.current) ?: return
    val activeTab = s.focusedTab ?: tab
    val keyboard = LocalSoftwareKeyboardController.current

    var panel by remember { mutableStateOf<Panel?>(null) }
    var quickTabs by remember { mutableStateOf(false) }
    var menu by remember { mutableStateOf(false) }
    var editing by remember { mutableStateOf(false) }
    var findOpen by remember { mutableStateOf(false) }
    LaunchedEffect(s.findTriggerTick) { if (s.findTriggerTick > 0 && !activeTab.isHome) { panel = null; quickTabs = false; menu = false; editing = false; findOpen = true } }
    var findQuery by remember { mutableStateOf("") }
    var shownPanel by remember { mutableStateOf(Panel.Tabs) }
    val openPanel: (Panel) -> Unit = { targetPanel ->
        if (targetPanel != Panel.Media && !s.bare && !s.pipEntering && !s.pipMode &&
            s.fullscreen == null && s.shotSession == null && s.miniPipTabId < 0
        ) {
            val cur = s.tabs.getOrNull(s.current)
            if (cur != null && s.isVideoPlayingTab(cur) && s.canAutoMiniPip(cur)) {
                s.enterMiniPip(cur)
            }
        }
        shownPanel = targetPanel
        panel = targetPanel
    }
    LaunchedEffect(panel) {
        val p = panel
        val cur = s.tabs.getOrNull(s.current)
        if (p != null && p != Panel.Media && !s.bare && !s.pipEntering && !s.pipMode &&
            s.fullscreen == null && s.shotSession == null
        ) {
            if (s.miniPipTabId < 0 && cur != null && s.isVideoPlayingTab(cur) && s.canAutoMiniPip(cur)) {
                s.enterMiniPip(cur)
            }
        } else if (p == null || p == Panel.Media) {
            if (cur != null && s.miniPipTabId == cur.id) {
                s.exitMiniPip(returnToTab = false, pauseVideo = false)
            }
        }
    }
    val dragSign by remember { derivedStateOf { if (s.pageDrag > 0f) 1 else if (s.pageDrag < 0f) -1 else 0 } }

    LaunchedEffect(tab.id) {
        // A tab opened with editTabId starts with the address bar focused and the keyboard up (once unlocked).
        val wantEdit = s.editTabId == tab.id && !(tab.incognito && s.privateLocked)
        editing = wantEdit
        if (wantEdit) s.editTabId = -1
        quickTabs = false
        menu = false
        findOpen = false
        findQuery = ""
        s.barVisible = true
        s.cancelShot()
    }
    LaunchedEffect(activeTab.id, s.editTabId, panel, s.privateLocked) {
        if (panel == null && s.editTabId >= 0 && s.editTabId == activeTab.id && !(activeTab.incognito && s.privateLocked)) {
            menu = false
            findOpen = false
            s.barVisible = true
            editing = true
            s.editTabId = -1
        }
    }
    // Back on a normal tab: the next switch to a private tab asks for the phone lock again.
    LaunchedEffect(tab.incognito) { if (!tab.incognito) s.privateUnlocked = false }
    LaunchedEffect(s.openPanelRequest) {
        s.openPanelRequest?.let { p ->
            openPanel(p)
            s.openPanelRequest = null
        }
    }
    LaunchedEffect(s.closePanelsTick) {
        if (s.closePanelsTick > 0) {
            panel = null
            quickTabs = false
            menu = false
            findOpen = false
        }
    }
    LaunchedEffect(editing, quickTabs, menu, panel, findOpen, s.linkMenu, s.siteSecurityTab, s.homeShortcutPrompt, s.sitePermissionPrompt, s.securityWarning) {
        s.toolbarLocked = editing || quickTabs || menu || panel != null || findOpen || s.linkMenu != null || s.siteSecurityTab != null || s.homeShortcutPrompt != null || s.sitePermissionPrompt != null || s.securityWarning != null
    }
    // PiP starting (Home / gesture / back / PiP button) while something covers the page (Downloads, Settings,
    // Tabs, the menu, the address bar, the find bar, a sheet): close it all, so the PiP window shows the VIDEO
    // and returning from PiP lands on the page where the video plays instead of on that screen again.
    val overlaysOn = !s.bare && !s.pipEntering
    LaunchedEffect(s.pipEntering, s.pipMode) {
        if (s.pipEntering || s.pipMode) {
            panel = null
            quickTabs = false
            menu = false
            editing = false
            if (findOpen) { findOpen = false; findQuery = ""; s.clearFind(tab) }
            s.qualityPrompt = null
            s.linkMenu = null
            s.siteSecurityTab = null
            s.homeShortcutPrompt = null
            s.screenshot = null
            keyboard?.hide()
        }
    }
    LaunchedEffect(s.snack?.id) {
        if (s.snack != null) {
            delay(2300)
            s.snack = null
        }
    }

    BackHandler {
        when {
            s.inlinePlayer && !s.pipMode -> s.exitInlinePlayer()
            s.shotSession != null -> s.cancelShot()
            s.screenshot != null -> s.screenshot = null
            s.securityWarning != null -> s.securityWarning?.onBack?.invoke()
            s.sitePermissionPrompt != null -> s.sitePermissionPrompt?.onDecision?.invoke(false, false)
            s.homeShortcutPrompt != null -> s.homeShortcutPrompt = null
            s.siteSecurityTab != null -> s.siteSecurityTab = null
            s.linkMenu != null -> s.linkMenu = null
            s.jsDialog != null -> {
                s.jsDialog?.result?.invoke(false, null)
                s.jsDialog = null
            }
            panel != null -> panel = null
            quickTabs -> quickTabs = false
            menu -> menu = false
            s.fullscreen != null -> s.exitFullscreen()
            findOpen -> {
                findOpen = false; findQuery = ""; s.clearFind(tab); keyboard?.hide()
            }
            editing -> {
                editing = false; keyboard?.hide()
            }
            !activeTab.isHome && activeTab.progress < 0.99f -> s.stopLoading(activeTab)
            s.canGoBack(activeTab) -> s.navigateBack(activeTab)
            !activeTab.isHome -> s.navigateBack(activeTab)
            s.splitActive -> s.closeSplitScreen()
            activeTab.incognito || s.modeTabCount(false) > 1 -> s.closeTab(s.current)
            // closing the app while a video plays: the page video goes into PiP instead of being killed
            else -> if ((act as? MainActivity)?.exitWithPip() != true) act?.finish()
        }
    }

    val pageBackdrop = remember { GlassBackdrop() }
    val uiCopyHandler = remember { android.os.Handler(android.os.Looper.getMainLooper()) }
    // Never allow 3-dot Menu and Download Quality Sheet to overlap or fight over touches!
    LaunchedEffect(s.qualityPrompt) {
        if (s.qualityPrompt != null && menu) menu = false
    }
    LaunchedEffect(menu) {
        if (menu && s.qualityPrompt != null) s.qualityPrompt = null
    }

    LaunchedEffect(s.linkMenu) {
        if (s.linkMenu != null) {
            if (menu) menu = false
            if (editing) { editing = false; keyboard?.hide() }
        }
    }
    val anyWebWindowOpen = quickTabs || menu || s.linkMenu != null || s.qualityPrompt != null || findOpen || s.jsDialog != null || s.screenshot != null || (s.update.visible && s.update.info != null)
    val webCopyPool = remember { arrayOfNulls<android.graphics.Bitmap>(2) }
    var webCopySlot by remember { mutableIntStateOf(0) }

    // While a floating window is open over a webpage playing video (YouTube, Shorts, Reels):
    // continuously copy ONLY the unobstructed video region (strictly OUTSIDE the floating window -> 0 feedback!)
    // so the blurred Liquid Glass live-pulses & moves in real time with the playing video!
    LaunchedEffect(anyWebWindowOpen, tab.videoPlaying, tab.isHome) {
        if (!anyWebWindowOpen || tab.isHome || !tab.videoPlaying || PerfTier.low || PerfTier.thermalWarm || Build.VERSION.SDK_INT < Build.VERSION_CODES.S) {
            if (pageBackdrop.ambientBitmap != null) pageBackdrop.setAmbientVideoFrame(null)
            return@LaunchedEffect
        }
        val win = act?.window ?: return@LaunchedEffect
        val decor = win.decorView
        val intervalMs = if (PerfTier.balanced) 800L else 550L
        var inFlight = false
        while (!PerfTier.thermalWarm) {
            val vw = decor.width
            val vh = decor.height
            if (!inFlight && vw > 64 && vh > 64) {
                runCatching {
                    // Unobstructed top video zone (portrait YouTube) or left half (landscape): never overlaps right-bottom popover!
                    val srcRect = if (vh >= vw) {
                        android.graphics.Rect(0, (vh * 0.08f).toInt(), vw, (vh * 0.42f).toInt())
                    } else {
                        android.graphics.Rect(0, 0, (vw * 0.52f).toInt(), vh)
                    }
                    val bw = 120
                    val bh = 80
                    val slot = webCopySlot and 1
                    webCopySlot = slot xor 1
                    val existing = webCopyPool[slot]
                    val bmp = if (existing != null && !existing.isRecycled && existing.width == bw && existing.height == bh) {
                        existing
                    } else {
                        android.graphics.Bitmap.createBitmap(bw, bh, android.graphics.Bitmap.Config.RGB_565).also { webCopyPool[slot] = it }
                    }
                    inFlight = true
                    android.view.PixelCopy.request(win, srcRect, bmp, { res ->
                        inFlight = false
                        if (res == android.view.PixelCopy.SUCCESS) {
                            pageBackdrop.setAmbientVideoFrame(bmp)
                        }
                    }, uiCopyHandler)
                }.onFailure { inFlight = false }
            }
            delay(intervalMs)
        }
    }

    androidx.compose.runtime.SideEffect {
        pageBackdrop.allowScrollSnapshots = s.barVisible || editing || quickTabs || menu || s.toolbarLocked
    }
    androidx.compose.runtime.CompositionLocalProvider(
        LocalGlassBackdrop provides pageBackdrop
    ) {
    Box(Modifier.fillMaxSize()) {
        if (!s.bare && tab.isHome && (panel == null || panel == Panel.Media)) {
            AppBackground()
        } else {
            Box(Modifier.fillMaxSize().background(if (s.bare || LocalPalette.current.dark) Color.Black else LocalPalette.current.bg))
        }

        // Exact IME lifecycle tracking hoisted to MainScreen scope (flips only on open/close boundaries, NEVER per-frame!)
        val imeInsets = WindowInsets.ime
        val imeTargetInsets = WindowInsets.imeAnimationTarget
        val navInsets = WindowInsets.navigationBars
        val uiDensity = LocalDensity.current
        val imeTargetOpen by remember(imeTargetInsets, navInsets, uiDensity) {
            derivedStateOf { imeTargetInsets.getBottom(uiDensity) > navInsets.getBottom(uiDensity) + 4 }
        }
        val imeLiveOpen by remember(imeInsets, navInsets, uiDensity) {
            derivedStateOf { imeInsets.getBottom(uiDensity) > navInsets.getBottom(uiDensity) + 4 }
        }
        val mainImeOpen = imeTargetOpen || imeLiveOpen
        val mediaFabActive = !tab.isHome && !s.bare &&
            s.fullscreen == null && s.qualityPrompt == null && s.linkMenu == null && !menu &&
            tabShowsMediaFab(s, tab)

        Box(Modifier.fillMaxSize()) {
            // Live backdrop source: captures WebView webpages AND HomePage into a GPU RenderNode
            // so floating Liquid Glass chrome (toolbar, menu, FAB, quality sheet) blurs & refracts live.
            GlassBackdropHost(
                backdrop = pageBackdrop,
                modifier = Modifier.fillMaxSize(),
                enabled = ((tab.isHome && (anyWebWindowOpen || editing)) || tab.error != null || dragSign != 0) && !s.bare && panel == null && s.fullscreen == null && s.shotSession == null
            ) {
                androidx.compose.runtime.CompositionLocalProvider(LocalGlassBackdrop provides null) {
                    // Current page + (while swiping) its neighbour, each a card. They are keyed by
                    // tab id so a page keeps the very same WebView host when it changes role —
                    // no re-parenting at the end of the swipe, which is what used to blink.
                    val splitSec = if (!s.bare && s.fullscreen == null) s.splitSecondaryTab else null
                    if (splitSec != null) {
                        SplitScreenView(
                            s = s,
                            primary = tab,
                            secondary = splitSec,
                            ignoreWebIme = editing,
                            onSearch = { editing = true },
                            onPanel = openPanel,
                            onMenu = { menu = true }
                        )
                    } else {
                        val neighbour = if (dragSign != 0)
                            s.adjacentModeTab(if (dragSign > 0) -1 else 1)
                        else null
                        for (page in listOfNotNull(tab, neighbour).distinct()) {
                            key(page.id) {
                                val pageLockedPrivate = page.incognito && s.privateLocked
                                LaunchedEffect(page.id, pageLockedPrivate) {
                                    if (!pageLockedPrivate) s.ensureLoaded(page)
                                }
                                PageCard(
                                    s = s,
                                    page = page,
                                    isCurrent = page.id == tab.id,
                                    swiping = dragSign != 0,
                                    panelCoversPage = panel != null && panel != Panel.Media,
                                    ignoreWebIme = editing,
                                    liveBackdrop = if (page.id == tab.id && !page.isHome && page.error == null && panel == null && !s.bare && s.fullscreen == null && s.shotSession == null) pageBackdrop else null,
                                    onSearch = { editing = true },
                                    onPanel = openPanel,
                                    onMenu = { menu = true }
                                )
                            }
                        }
                    }
                }
            }

            // Edit mode (address bar + keyboard): a touch anywhere except the bar and the keyboard leaves
            // edit mode, like every browser. The keyboard closes and the toolbar drops back down. This
            // catcher sits under the chrome, so the address bar itself keeps working.
            if (editing && !s.bare) {
                Box(
                    Modifier
                        .fillMaxSize()
                        .pointerInput(Unit) {
                            awaitEachGesture {
                                val down = awaitFirstDown(requireUnconsumed = false)
                                down.consume()
                                Haptics.fire(null, Hx.TICK)
                                editing = false
                                keyboard?.hide()
                            }
                        }
                )
            }

            var editImeRide by remember { mutableStateOf(false) }
            LaunchedEffect(editing, mainImeOpen) {
                if (editing) {
                    editImeRide = true
                } else if (!mainImeOpen) {
                    editImeRide = false
                }
            }
            val hideBottomForWebIme = mainImeOpen && !editing && !editImeRide && !s.barTop
            if (!s.bare) {
                val chrome: @Composable () -> Unit = {
                    BrowserChrome(
                        s = s,
                        tab = activeTab,
                        editing = editing,
                        hideForKeyboard = hideBottomForWebIme,
                        onEditing = { if (it) quickTabs = false; editing = it },
                        onQuickTabs = { menu = false; findOpen = false; quickTabs = !quickTabs },
                        onMenu = { quickTabs = false; menu = true },
                        onPanel = { p -> quickTabs = false; openPanel(p) }
                    )
                }
                if (s.barTop) {
                    ScrollEdgeBlur(
                        isTop = true,
                        active = !tab.isHome && s.shotSession == null && s.fullscreen == null && (s.barVisible || editing || s.toolbarLocked || !s.autoHide || !s.overlayToolbar),
                        height = 44.dp,
                        strength = 0.28f,
                        modifier = Modifier.align(Alignment.TopCenter)
                    )
                    Box(
                        Modifier
                            .align(Alignment.TopCenter)
                            .fillMaxWidth()
                            .statusBarsPadding()
                    ) { chrome() }
                } else {
                    ScrollEdgeBlur(
                        isTop = false,
                        active = !hideBottomForWebIme && !tab.isHome && s.shotSession == null && s.fullscreen == null && (s.barVisible || editing || s.toolbarLocked || !s.autoHide || !s.overlayToolbar),
                        height = 44.dp,
                        strength = 0.26f,
                        modifier = Modifier.align(Alignment.BottomCenter)
                    )
                    // Fixed layout + pure-GPU translationY: 0 recompositions, 0 measure passes, 120 FPS 1:1 with keyboard!
                    Box(
                        Modifier
                            .align(Alignment.BottomCenter)
                            .fillMaxWidth()
                            .navigationBarsPadding()
                            .graphicsLayer {
                                if (editing || editImeRide) {
                                    val imePx = imeInsets.getBottom(this)
                                    val navPx = navInsets.getBottom(this)
                                    translationY = -(imePx - navPx).coerceAtLeast(0).toFloat()
                                }
                            }
                    ) { chrome() }
                }
            }

            // In-app player controls over the page's own full-window video.
            AnimatedVisibility(
                visible = s.inlinePlayer && !s.pipMode && !s.pipEntering,
                enter = fadeIn(tween(260, delayMillis = 120)),
                exit = fadeOut(tween(100))
            ) { InlinePlayerHost(s) }

            // Floating in-page media control, above the toolbar on the right.
            // It travels WITH the toolbar: same hide condition and the same spring as BrowserChrome, so when a
            // swipe hides the bar the media / download buttons slide down off the screen together with it
            // (fading and shrinking a little, exactly like the bar) and come back up with it.
            val fabBottom = if (s.barTop) 18.dp else toolbarFootprint(s.toolbarRows, s.compactUi) + 20.dp
            val canAutoHideBar = s.autoHide && s.overlayToolbar
            val chromeHidden = mainImeOpen || (canAutoHideBar && !s.barVisible && !s.toolbarLocked && !tab.isHome && !editing)
            val fabShowState = animateFloatAsState(
                if (chromeHidden) 0f else 1f,
                spring(dampingRatio = 0.82f, stiffness = 420f),
                label = "mediaFabWithBar"
            )
            val fabShown by remember { derivedStateOf { fabShowState.value > 0.04f } }
            AnimatedVisibility(
                visible = mediaFabActive && (!chromeHidden || fabShown),
                modifier = Modifier
                    .align(Alignment.BottomEnd)
                    .navigationBarsPadding()
                    .padding(end = 14.dp, bottom = fabBottom)
                    .graphicsLayer {
                        val f = fabShowState.value
                        translationY = (1f - f) * (fabBottom + 110.dp).toPx()
                        alpha = f.coerceIn(0f, 1f)
                        scaleX = 0.92f + 0.08f * f
                        scaleY = 0.92f + 0.08f * f
                        transformOrigin = TransformOrigin(1f, 1f)
                    },
                enter = fadeIn(tween(160, easing = AurexMotion.EaseApple)) + slideInVertically(AurexMotion.SlideInSpring) { it / 2 } + scaleIn(AurexMotion.SpringBloom, initialScale = 0.82f),
                exit = fadeOut(tween(120, easing = AurexMotion.EaseExit)) + slideOutVertically(tween(130, easing = AurexMotion.EaseExit)) { it / 2 } + scaleOut(tween(120), targetScale = 0.86f)
            ) {
                MediaFab(s, tab)
            }

            // Find bar
            if (findOpen && overlaysOn) {
                FindBar(
                    s = s,
                    tab = activeTab,
                    query = findQuery,
                    onQuery = { findQuery = it; s.find(activeTab, it) },
                    onClose = {
                        findOpen = false; findQuery = ""; s.clearFind(activeTab); keyboard?.hide()
                    }
                )
            }

        }

        // Soul-style instant bottom Quick Tab Tray (Tap Tabs icon -> quick strip; Hold Tabs icon -> full screen)
        if (overlaysOn) {
            QuickTabTray(
                visible = quickTabs,
                s = s,
                onDismiss = { quickTabs = false },
                onOpenFullTabs = { quickTabs = false; openPanel(Panel.Tabs) }
            )
        }

        // Right-side fluid three-dot drawer
        // (not composed at all while PiP starts / is open: removed at once, no exit animation inside the PiP window)
        if (overlaysOn) {
            BrowserMenu(
                visible = menu,
                s = s,
                tab = tab,
                onDismiss = { menu = false },
                onPanel = { p -> openPanel(p); menu = false },
                onFind = { menu = false; findOpen = true }
            )
        }

        // Window bloom + collapse haptics for every full-screen panel (Tabs, Bookmarks, History, Downloads, Media, Settings)
        val panelView = LocalView.current
        var prevPanelOpen by remember { mutableStateOf(false) }
        val isPanelOpen = panel != null
        LaunchedEffect(isPanelOpen) {
            if (isPanelOpen && !prevPanelOpen) Haptics.fire(panelView, Hx.WINDOW_OPEN)
            else if (!isPanelOpen && prevPanelOpen) Haptics.fire(panelView, Hx.WINDOW_CLOSE)
            prevPanelOpen = isPanelOpen
        }

        // Full screen panels — ultra-snappy spring enter + 95ms exit with Frame-0 touch pass-through!
        if (overlaysOn) AnimatedVisibility(
            visible = isPanelOpen,
            enter = if (PerfTier.low) fadeIn(tween(75))
                    else slideInVertically(AurexMotion.SlideInSpring) { it / 12 } +
                        fadeIn(tween(115, easing = AurexMotion.EaseApple)) +
                        scaleIn(initialScale = 0.968f, animationSpec = AurexMotion.SpringSnappy),
            exit  = if (PerfTier.low) fadeOut(tween(65))
                    else slideOutVertically(tween(90, easing = AurexMotion.EaseExit)) { it / 14 } +
                        scaleOut(targetScale = 0.978f, animationSpec = tween(85, easing = AurexMotion.EaseExit)) +
                        fadeOut(tween(85, easing = AurexMotion.EaseExit))
        ) {
            androidx.compose.runtime.CompositionLocalProvider(LocalWindowInteractive provides isPanelOpen) {
                PanelHost(s = s, panel = shownPanel, onClose = { panel = null }, onPanel = openPanel)
            }
        }

        // Universal In-App Floating PiP & Left-Aligned Audio-Only Pill:
        // Audio Pill hides smoothly whenever ANY UI window, panel, menu, sheet, dialog, or keyboard is open
        // (while the hidden 1dp WebView host stays alive so audio NEVER pauses!).
        val miniTab = s.miniPipTab
        val anyOverlayForAudioPill = isPanelOpen || quickTabs || menu || editing || findOpen || mainImeOpen ||
            s.inlinePlayer || s.qualityPrompt != null || s.linkMenu != null ||
            s.siteSecurityTab != null || s.homeShortcutPrompt != null || s.sitePermissionPrompt != null ||
            s.securityWarning != null || s.jsDialog != null || s.screenshot != null ||
            (s.update.visible && s.update.info != null)
        val toolbarCurrentlyHidden = s.autoHide && s.overlayToolbar && !s.barVisible && !s.toolbarLocked && !tab.isHome && !editing
        val panelCoversForPip = isPanelOpen && panel != Panel.Media
        val miniPipVisible = overlaysOn && s.fullscreen == null && s.shotSession == null &&
            miniTab != null && (miniTab.id != tab.id || panelCoversForPip) && miniTab.id != s.splitTabId
        val localVideoPipActive = overlaysOn && s.fullscreen == null && s.shotSession == null &&
            !miniPipVisible && LocalVideoPip.active
        val localVideoAsPip = localVideoPipActive && !LocalVideoPip.audioOnly
        val localVideoAsPill = localVideoPipActive && LocalVideoPip.audioOnly && !anyOverlayForAudioPill && !toolbarCurrentlyHidden
        val aurexAudioAsPill = overlaysOn && s.fullscreen == null && s.shotSession == null &&
            !miniPipVisible && !localVideoPipActive && AudioEngine.hasTrack && !anyOverlayForAudioPill && !toolbarCurrentlyHidden
        val audioPillShowing = (miniPipVisible && s.miniPipAudioOnly && !anyOverlayForAudioPill && !toolbarCurrentlyHidden) ||
            localVideoAsPill || aurexAudioAsPill
        if (s.playerHandoffBlackout || ((s.pipMode || s.pipEntering || LocalVideoPip.expandingFromSystemPip) && LocalVideoPip.active && !LocalVideoPip.audioOnly)) {
            val pipExo = if (LocalVideoPip.active && !LocalVideoPip.audioOnly) LocalVideoPip.player else null
            val isExpandingCover = (s.playerHandoffBlackout || LocalVideoPip.expandingFromSystemPip) && !s.pipMode
            val pipAr = LocalVideoPip.aspectRatio.coerceIn(0.45f, 2.35f)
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
                        modifier = if (isExpandingCover) Modifier.fillMaxWidth().aspectRatio(pipAr) else Modifier.fillMaxSize()
                    )
                }
            }
        } else if (miniPipVisible) {
            MiniPipOverlay(
                s = s,
                pipTab = miniTab,
                hideAudioPill = anyOverlayForAudioPill,
                toolbarHidden = toolbarCurrentlyHidden,
                mediaFabVisible = mediaFabActive && !toolbarCurrentlyHidden,
                onClosePanel = { panel = null }
            )
        } else if (localVideoAsPip) {
            key(LocalVideoPip.attachToken) {
                LocalVideoPipOverlay(
                    bottomClearDp = if (s.barTop) 18.dp else toolbarFootprint(s.toolbarRows, s.compactUi) + 16.dp
                )
            }
        } else if (localVideoAsPill || aurexAudioAsPill) {
            val ctx = LocalContext.current
            val isVidPill = localVideoAsPill
            AurexUnifiedAudioPill(
                s = s,
                title = if (isVidPill) LocalVideoPip.title else (AudioEngine.activeMeta?.title?.ifBlank { AudioEngine.currentTrack?.title ?: "Aurex Player" } ?: (AudioEngine.currentTrack?.title ?: "Aurex Player")),
                subtitle = if (isVidPill) "Aurex Player" else AudioEngine.activeMeta?.artist.orEmpty().ifBlank { "Aurex Player" },
                thumbBmp = if (isVidPill) LocalVideoPip.thumbBmp else AudioEngine.activeArtwork(LocalContext.current),
                isPlaying = if (isVidPill) LocalVideoPip.isPlaying else AudioEngine.isPlaying,
                isBuffering = if (isVidPill) LocalVideoPip.isBuffering else AudioEngine.isBuffering,
                hasVideo = isVidPill,
                hasNext = if (isVidPill) LocalVideoPip.hasNext else AudioEngine.queue.size > 1,
                mediaFabVisible = mediaFabActive && !toolbarCurrentlyHidden,
                onOpen = {
                    if (isVidPill) {
                        LocalVideoPip.openFullPlayer(ctx)
                    } else {
                        val i = android.content.Intent(ctx, AudioPlayerActivity::class.java)
                            .putExtra(AudioPlayerActivity.EXTRA_OPEN_CURRENT, true)
                            .addFlags(
                                android.content.Intent.FLAG_ACTIVITY_NEW_TASK or
                                    android.content.Intent.FLAG_ACTIVITY_REORDER_TO_FRONT or
                                    android.content.Intent.FLAG_ACTIVITY_SINGLE_TOP
                            )
                        val opts = android.app.ActivityOptions.makeCustomAnimation(ctx, R.anim.aurex_fast_enter, R.anim.aurex_fast_exit).toBundle()
                        runCatching { ctx.startActivity(i, opts) }.onFailure { runCatching { ctx.startActivity(i) } }
                    }
                },
                onRestorePip = { LocalVideoPip.restoreVideoPip() },
                onTogglePlay = { if (isVidPill) LocalVideoPip.togglePlay() else AudioEngine.togglePlayPause() },
                onNext = { if (isVidPill) LocalVideoPip.playNext() else AudioEngine.skipNext() },
                onDismiss = { if (isVidPill) LocalVideoPip.close() else AudioEngine.stopAndClear(ctx) }
            )
        }

        // Floating Password Autofill / Strong Password Generator Bar (sits cleanly above keyboard)
        val activeAf = s.autofillBanner?.takeIf {
            it.tabId == activeTab.id && !isPanelOpen && !menu && !editing && !s.bare && s.fullscreen == null && !s.inlinePlayer
        }
        PasswordAutofillBar(
            s = s,
            banner = activeAf,
            modifier = Modifier
                .align(Alignment.BottomCenter)
                .windowInsetsPadding(WindowInsets.ime.union(WindowInsets.navigationBars))
                .padding(
                    start = 12.dp,
                    end = 12.dp,
                    bottom = if (mainImeOpen || s.barTop || toolbarCurrentlyHidden) 8.dp else toolbarFootprint(s.toolbarRows, s.compactUi) + 12.dp
                )
        )

        // Floating Save / Update Password Prompt Card (top-center, non-blocking)
        val activePwSave = s.pendingPasswordSave?.takeIf {
            !isPanelOpen && !menu && !s.bare && s.fullscreen == null && !s.inlinePlayer
        }
        SavePasswordPromptCard(
            s = s,
            prompt = activePwSave,
            modifier = Modifier
                .align(Alignment.TopCenter)
                .statusBarsPadding()
                .padding(
                    top = if (s.barTop) toolbarFootprint(s.toolbarRows, s.compactUi) + 14.dp else 10.dp,
                    start = 16.dp,
                    end = 16.dp
                )
        )

        s.quickVaultTabId?.let { qvTabId ->
            QuickVaultPickerDialog(
                s = s,
                tabId = qvTabId,
                onDismiss = { s.quickVaultTabId = null }
            )
        }

        // Floating Read-Aloud (TTS) Mini-Bar — appears cleanly when Text-to-Speech is active
        val ttsVisible = s.tts.active && !isPanelOpen && !menu && !editing && !mainImeOpen && !s.bare && s.fullscreen == null && !s.inlinePlayer
        AnimatedVisibility(
            visible = ttsVisible,
            modifier = Modifier
                .align(Alignment.BottomCenter)
                .navigationBarsPadding()
                .padding(
                    bottom = if (s.barTop || toolbarCurrentlyHidden) 14.dp else toolbarFootprint(s.toolbarRows, s.compactUi) + 14.dp,
                    start = 16.dp,
                    end = 16.dp
                ),
            enter = fadeIn(tween(150, easing = AurexMotion.EaseApple)) + slideInVertically(AurexMotion.SlideInSpring) { it / 2 } + scaleIn(AurexMotion.SpringFluid, initialScale = 0.92f),
            exit = fadeOut(tween(115, easing = AurexMotion.EaseExit)) + slideOutVertically(tween(125, easing = AurexMotion.EaseExit)) { it / 2 } + scaleOut(tween(115), targetScale = 0.94f)
        ) {
            val ttsStyle = LocalGlassStyle.current
            Row(
                Modifier
                    .widthIn(max = 360.dp)
                    .liquidGlass(Capsule, 1.16f, 0.04f, reactive = true)
                    .padding(horizontal = 8.dp, vertical = 6.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(4.dp)
            ) {
                GlassIconButton(
                    AppleIcons.ArrowBack, "Previous paragraph",
                    onClick = { s.tts.prev() },
                    size = 32.dp, iconSize = 15.dp, filled = false
                )
                Box(
                    Modifier
                        .size(34.dp)
                        .clip(CircleShape)
                        .background(ttsStyle.accent, CircleShape)
                        .clickableHaptic(kind = if (s.tts.playing) Hx.TOGGLE_OFF else Hx.TOGGLE_ON) { s.tts.togglePlay() },
                    contentAlignment = Alignment.Center
                ) {
                    Icon(
                        if (s.tts.playing) AppleIcons.Pause else AppleIcons.PlayArrow,
                        if (s.tts.playing) "Pause" else "Play",
                        tint = Color.White,
                        modifier = Modifier.size(18.dp)
                    )
                }
                GlassIconButton(
                    AppleIcons.ArrowForward, "Next paragraph",
                    onClick = { s.tts.next() },
                    size = 32.dp, iconSize = 15.dp, filled = false
                )
                Column(Modifier.weight(1f).padding(horizontal = 4.dp)) {
                    Text(
                        s.tts.title,
                        color = TextPrimary,
                        fontSize = 12.sp,
                        fontWeight = FontWeight.SemiBold,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis
                    )
                    Text(
                        "${(s.tts.chunkIndex + 1).coerceAtMost(s.tts.totalChunks.coerceAtLeast(1))} / ${s.tts.totalChunks.coerceAtLeast(1)}",
                        color = TextSecondary,
                        fontSize = 10.5.sp,
                        maxLines = 1
                    )
                }
                val spdTxt = if (s.tts.speed == 1f) "1x" else "${s.tts.speed}x"
                Box(
                    Modifier
                        .clip(Capsule)
                        .background(TextPrimary.copy(alpha = 0.10f), Capsule)
                        .clickableHaptic(kind = Hx.TICK) { s.tts.cycleSpeed() }
                        .padding(horizontal = 8.dp, vertical = 5.dp)
                ) {
                    Text(spdTxt, color = TextPrimary, fontSize = 11.sp, fontWeight = FontWeight.Bold, maxLines = 1)
                }
                GlassIconButton(
                    AppleIcons.Close, "Stop reading",
                    onClick = { s.tts.stop() },
                    size = 30.dp, iconSize = 14.dp, filled = false
                )
            }
        }

        // Snackbar: drawn AFTER the full-screen panels so toasts (e.g. "Link copied") show on top of them
        AnimatedVisibility(
            visible = s.snack != null && !s.bare,
            modifier = Modifier
                .align(Alignment.BottomCenter)
                .navigationBarsPadding()
                .padding(
                    bottom = when {
                        panel != null -> 28.dp
                        audioPillShowing && s.barTop -> 88.dp
                        audioPillShowing -> toolbarFootprint(s.toolbarRows, s.compactUi) + 90.dp
                        s.barTop -> 16.dp
                        else -> toolbarFootprint(s.toolbarRows, s.compactUi) + 16.dp
                    }
                )
                .padding(horizontal = 24.dp),
            enter = fadeIn(tween(145, easing = AurexMotion.EaseApple)) + slideInVertically(AurexMotion.SlideInSpring) { it / 2 } + scaleIn(AurexMotion.SpringBloom, initialScale = 0.91f),
            exit = fadeOut(tween(110, easing = AurexMotion.EaseExit)) + slideOutVertically(tween(120, easing = AurexMotion.EaseExit)) { it / 2 } + scaleOut(tween(110), targetScale = 0.94f)
        ) {
            Row(
                Modifier
                    .liquidWindowDrag(
                        maxPullDp = 42.dp,
                        dismissDir = LiquidDismissDir.ANY,
                        dismissThresholdDp = 58.dp,
                        onDismiss = { s.snack = null }
                    )
                    .liquidGlass(Capsule, 1.12f, reactive = true)
                    .padding(horizontal = 16.dp, vertical = 10.dp),
                verticalAlignment = Alignment.CenterVertically
            ) {
                Box(Modifier.size(7.dp).background(LocalGlassStyle.current.accent, CircleShape))
                Spacer(Modifier.width(9.dp))
                Text(s.snack?.text.orEmpty(), color = TextPrimary, fontSize = 12.sp)
            }
        }

        // Screenshot preview dialog
        s.shotSession?.let { session -> ShotHud(s, session) }
        s.screenshot?.let { shot -> ShotPreview(s, tab, shot) }

        // Long-press link / image context menu
        if (overlaysOn) s.linkMenu?.let { lm -> LinkContextMenuHost(s, tab, lm) }

        // Site Security & Certificate sheet (lock icon tap)
        if (overlaysOn) s.siteSecurityTab?.let { secTab ->
            SiteSecuritySheet(s = s, tab = secTab, onDismiss = { s.siteSecurityTab = null })
        }

        // Custom Home Screen Shortcut editor (edit name & icon image before pinning)
        if (overlaysOn) s.homeShortcutPrompt?.let { hsp ->
            HomeShortcutEditorDialog(
                prompt = hsp,
                onDismiss = { s.homeShortcutPrompt = null },
                onPin = { label, iconBmp, isCustom ->
                    s.homeShortcutPrompt = null
                    s.pinHomeShortcut(hsp.url, label, iconBmp, isCustom)
                }
            )
        }

        // Per-site permission prompt (Camera / Mic / Location / Notifications)
        s.sitePermissionPrompt?.let { pr -> SitePermissionPromptDialog(pr) }

        // Full-screen security warning (SSL / Safe Browsing / Badware / HTTPS-Only)
        s.securityWarning?.let { w -> SecurityWarningOverlay(w) }

        // JS dialogs
        s.jsDialog?.let { d -> JsDialogHost(s, d) }

        // Download quality sheet
        QualitySheetHost(s)

        // Fullscreen video from WebView (never over the in-app player: it would swallow the controls' touches)
        if (!s.inlinePlayer) s.fullscreen?.let { v ->
            val landscape = androidx.compose.ui.platform.LocalConfiguration.current.orientation ==
                android.content.res.Configuration.ORIENTATION_LANDSCAPE
            val fsWindow = (LocalContext.current as? android.app.Activity)?.window
            androidx.compose.runtime.DisposableEffect(landscape, fsWindow) {
                val c = fsWindow?.let { androidx.core.view.WindowCompat.getInsetsController(it, it.decorView) }
                if (landscape) {
                    // landscape video: no status / navigation bar, the whole screen is the video
                    c?.systemBarsBehavior =
                        androidx.core.view.WindowInsetsControllerCompat.BEHAVIOR_SHOW_TRANSIENT_BARS_BY_SWIPE
                    c?.hide(androidx.core.view.WindowInsetsCompat.Type.systemBars())
                } else {
                    c?.show(androidx.core.view.WindowInsetsCompat.Type.systemBars())
                }
                onDispose { c?.show(androidx.core.view.WindowInsetsCompat.Type.systemBars()) }
            }
            AndroidView(
                factory = { FrameLayout(it).apply { setBackgroundColor(android.graphics.Color.BLACK) } },
                // Never draw under the status bar / navigation bar / camera cutout.
                modifier = Modifier
                    .fillMaxSize()
                    .background(Color.Black)
                    .then(if (landscape) Modifier else Modifier.windowInsetsPadding(WindowInsets.safeDrawing)),
                update = { fl ->
                    if (fl.getChildAt(0) !== v) {
                        fl.removeAllViews()
                        (v.parent as? ViewGroup)?.removeView(v)
                        fl.addView(v, ViewGroup.LayoutParams(-1, -1))
                    }
                }
            )
        }

        // Update prompt rendered in-tree so it live-renders & refracts the exact screen behind it!
        UpdatePrompt(s.update)

        // Private tab lock: drawn last, so nothing of a private tab shows (or can be tapped) before the phone lock.
        PrivateLockCover(s)
    }
    }
}

/** Covers the screen while a private tab is open but the phone lock has not been passed; asks for it right away. */
@Composable
private fun PrivateLockCover(s: BrowserState) {
    val locked = s.privateLocked
    LaunchedEffect(locked) {
        if (locked) s.requirePrivate(onCancel = { s.leavePrivate() }) { }
    }
    if (!locked) return
    val lockBackdrop = remember { GlassBackdrop() }
    Box(
        Modifier
            .fillMaxSize()
            // Swallows every touch so the page underneath can't be used while locked.
            .pointerInput(Unit) {
                awaitPointerEventScope {
                    while (true) awaitPointerEvent().changes.forEach { it.consume() }
                }
            },
        contentAlignment = Alignment.Center
    ) {
        AppBackground()
        androidx.compose.runtime.CompositionLocalProvider(
            LocalGlassBackdrop provides lockBackdrop
        ) {
            Column(
                horizontalAlignment = Alignment.CenterHorizontally,
                modifier = Modifier
                    .padding(horizontal = 28.dp)
                    .widthIn(max = 360.dp)
                    .liquidWindowDrag(maxPullDp = 44.dp)
                    .liquidGlass(CardShape, 1.2f, 0.04f, reactive = false)
                    .padding(horizontal = 28.dp, vertical = 30.dp)
            ) {
                Box(
                    Modifier.size(76.dp).liquidGlass(CircleShape, 0.95f, reactive = true),
                    contentAlignment = Alignment.Center
                ) {
                    Icon(AppleIcons.Incognito, null, tint = Color(0xFFBF5AF2), modifier = Modifier.size(40.dp))
                }
                Spacer(Modifier.height(16.dp))
                Text("Private tabs are locked", color = TextPrimary, fontSize = 19.sp, fontWeight = FontWeight.Bold)
                Spacer(Modifier.height(6.dp))
                Text("Use your phone lock to continue", color = TextSecondary, fontSize = 13.sp)
                Spacer(Modifier.height(22.dp))
                GlassPillButton(
                    "Unlock",
                    onClick = { s.requirePrivate(onCancel = { s.leavePrivate() }) { } },
                    icon = AppleIcons.LockOpen,
                    accent = true
                )
                Spacer(Modifier.height(10.dp))
                GlassPillButton("Back to normal tabs", onClick = { s.cancelPrivateUnlock() })
            }
        }
    }
}

private val PageCardGap = 14.dp
private val PageCardRadius = 26.dp

/** Non-Compose per-frame state holder for zero-blink 120 FPS pure-GPU keyboard slide. */
internal class ImeSlideTracker {
    var lastOpenImePx: Int = 0
    var sessionActive: Boolean = false
    var tapY: Float = -1f
    var tapViewH: Float = 0f
}

/**
 * One page of the browser. While the link pill is swiped the current page and its
 * neighbour behave like cards: separated by a gap, rounded, the leaving one
 * shrinking slightly and the arriving one growing into place.
 */
@OptIn(ExperimentalLayoutApi::class)
@Composable
internal fun PageCard(
    s: BrowserState,
    page: Tab,
    isCurrent: Boolean,
    swiping: Boolean = false,
    liveBackdrop: GlassBackdrop? = null,
    inSplitPane: Boolean = false,
    panelCoversPage: Boolean = false,
    ignoreWebIme: Boolean = false,
    onSearch: () -> Unit,
    onPanel: (Panel) -> Unit,
    onMenu: () -> Unit
) {
    Box(
        Modifier
            .fillMaxSize()
            .graphicsLayer {
                val d = s.pageDrag
                val span = size.width + PageCardGap.toPx()
                val f = (abs(d) / span).coerceIn(0f, 1f)
                val dir = if (d > 0f) 1f else -1f
                val sc = if (isCurrent) 1f - 0.05f * f else 0.95f + 0.05f * f
                translationX = if (isCurrent) d else d - dir * span
                transformOrigin = TransformOrigin(if (dir > 0f) 0f else 1f, 0.5f)
                scaleX = sc
                scaleY = sc
                // Corners only exist while a swipe is in progress.
                clip = d != 0f
                shape = RoundedCornerShape(PageCardRadius.toPx() * minOf(1f, f * 6f))
            }
    ) {
        val cardBgBackdrop = if (page.isHome) remember { GlassBackdrop() } else null
        // Only paint opaque card backdrop while swiping between tabs so normal resting HomePage stays 0 Hz idle!
        if (page.isHome && (!isCurrent || swiping)) {
            AppBackground()
        }
        // Zero-Blink 120 FPS Pure-GPU Keyboard Shift + Floating/Docked Toolbar Inset:
        //  - WebView height stays 100% CONSTANT during keyboard open, typing, and close (0 Chromium Blink
        //    reflows, 0 async surface mismatch, 0 black void, 0 blink!).
        //  - Pure-GPU graphicsLayer translationY glides the website smoothly UP 1:1 with the rising keyboard
        //    and smoothly DOWN 1:1 with the closing keyboard, keeping top-of-page inputs stationary and
        //    lifting bottom/mid inputs (like Gemini / ChatGPT / comment boxes) cleanly above the keyboard.
        //  - Floating toolbar ON  -> toolbar overlaps full-height webpage (zero scroll resize).
        //  - Floating toolbar OFF -> webpage starts cleanly below top bar / ends cleanly above bottom bar.
        val fullBleed = inSplitPane || page.isHome || s.bare || s.fullscreen != null
        // Fixed docked insets when Floating toolbar is OFF: NEVER shifts WebView top/bottom mid-scroll!
        val topBarInset = if (
            !fullBleed && !s.overlayToolbar && s.barTop
        ) toolbarFootprint(s.toolbarRows, s.compactUi) + 10.dp else 0.dp
        val dockedBottomDp = if (
            !fullBleed && !s.overlayToolbar && !s.barTop
        ) toolbarFootprint(s.toolbarRows, s.compactUi) + 10.dp else 0.dp
        val imeInsets = WindowInsets.ime
        val imeTargetInsets = WindowInsets.imeAnimationTarget
        val navInsets = WindowInsets.navigationBars
        val imeTracker = remember(page.id) { ImeSlideTracker() }
        val webInsetModifier = if (fullBleed) {
            Modifier
        } else {
            Modifier
                .windowInsetsPadding(
                    WindowInsets.statusBars
                        .union(WindowInsets.displayCutout.only(WindowInsetsSides.Horizontal))
                )
                .padding(top = topBarInset)
                .clipToBounds()
                .graphicsLayer {
                    if (ignoreWebIme) {
                        translationY = 0f
                    } else {
                        val navPx = navInsets.getBottom(this)
                        val dockedPx = dockedBottomDp.roundToPx()
                        val restBottomPx = navPx + dockedPx
                        val liveImePx = imeInsets.getBottom(this)
                        val targetImePx = imeTargetInsets.getBottom(this)
                        if (targetImePx > restBottomPx) imeTracker.lastOpenImePx = targetImePx

                        val keyboardActive = liveImePx > navPx + 2 || targetImePx > navPx + 2
                        if (!keyboardActive) {
                            imeTracker.sessionActive = false
                            imeTracker.tapY = -1f
                            translationY = 0f
                        } else {
                            if (!imeTracker.sessionActive) {
                                imeTracker.sessionActive = true
                                val recentTap = (android.os.SystemClock.uptimeMillis() - page.lastUserTouchAt) <= 2_500L
                                imeTracker.tapY = if (recentTap && page.lastTouchY >= 0f) page.lastTouchY else -1f
                                imeTracker.tapViewH = page.lastTouchViewH.takeIf { it > 0f } ?: size.height
                            }
                            val liveOverlapPx = (liveImePx - restBottomPx).coerceAtLeast(0)
                            val fullImePx = maxOf(targetImePx, imeTracker.lastOpenImePx, liveImePx)
                            val maxShiftPx = (fullImePx - restBottomPx).coerceAtLeast(0).toFloat()
                            val targetShift = if (imeTracker.tapY >= 0f && imeTracker.tapViewH > 0f && maxShiftPx > 0f) {
                                val clearance = 96.dp.toPx()
                                val kbTopInWeb = imeTracker.tapViewH - maxShiftPx
                                ((imeTracker.tapY + clearance) - kbTopInWeb).coerceIn(0f, maxShiftPx)
                            } else {
                                0f
                            }
                            val frac = if (maxShiftPx > 0f) (liveOverlapPx.toFloat() / maxShiftPx).coerceIn(0f, 1f) else 0f
                            translationY = -targetShift * frac
                        }
                    }
                }
                .layout { measurable, constraints ->
                    val navPx = navInsets.getBottom(this)
                    val dockedPx = dockedBottomDp.roundToPx()
                    val bottomPx = (navPx + dockedPx)
                        .coerceIn(0, (constraints.maxHeight - 1).coerceAtLeast(0))
                    val childConstraints = constraints.copy(
                        minHeight = (constraints.minHeight - bottomPx).coerceAtLeast(0),
                        maxHeight = (constraints.maxHeight - bottomPx).coerceAtLeast(1)
                    )
                    val placeable = measurable.measure(childConstraints)
                    layout(constraints.maxWidth, constraints.maxHeight) {
                        placeable.placeRelative(0, 0)
                    }
                }
        }
        val ownedByMiniPip = page.id == s.miniPipTabId && (!isCurrent || panelCoversPage)
        if (!ownedByMiniPip) {
            WebHost(
                tab = page,
                alpha = if (page.isHome) 0f else 1f,
                liveBackdrop = liveBackdrop,
                modifier = webInsetModifier
            )
        }
        if (s.pullToRefresh && !page.isHome && page.error == null && !s.bare && s.fullscreen == null) {
            val ptrTopOffset = if (!fullBleed && s.barTop && !s.overlayToolbar) topBarInset + 10.dp
                               else if (!fullBleed && s.barTop) toolbarFootprint(s.toolbarRows, s.compactUi) + 16.dp
                               else 14.dp
            PullToRefreshBadge(
                page = page,
                modifier = Modifier
                    .align(Alignment.TopCenter)
                    .statusBarsPadding()
                    .padding(top = ptrTopOffset)
            )
        }
        if (page.isHome && cardBgBackdrop != null) {
            androidx.compose.runtime.CompositionLocalProvider(LocalGlassBackdrop provides cardBgBackdrop) {
                HomePage(s = s, tab = page, onSearch = onSearch, onPanel = onPanel, onMenu = onMenu)
            }
        }
        if (page.error != null && !page.isHome) {
            ErrorPage(
                page.error.orEmpty(),
                onAllow = if (page.error.orEmpty().startsWith("Blocked by the adult") && AdultFilter.canAllow(page.url)) {
                    { s.allowAdultSite(page) }
                } else null
            ) {
                if (page.error.orEmpty().startsWith("Blocked")) {
                    // "Page blocked" screen: Go back to the page before it (or the start page).
                    page.error = null
                    s.navigateBack(page)
                } else {
                    s.reloadTab(page)
                }
            }
        }
    }
}


/** Zero-Material3 Liquid Glass pull-to-refresh indicator (composed ONLY when Pull to refresh is enabled). */
@Composable
private fun PullToRefreshBadge(page: Tab, modifier: Modifier = Modifier) {
    val style = LocalGlassStyle.current
    val rawP = page.ptrProgress
    val refreshing = page.ptrRefreshing
    // Clear refreshing state once page load settles (with a brief 420ms minimum visibility & 2.2s safety cap).
    LaunchedEffect(refreshing) {
        if (!refreshing) return@LaunchedEffect
        val started = android.os.SystemClock.uptimeMillis()
        delay(420)
        while (page.progress < 0.99f && android.os.SystemClock.uptimeMillis() - started < 2_200L) {
            delay(120)
        }
        page.ptrRefreshing = false
    }
    val targetP = when {
        refreshing -> 1f
        else -> rawP.coerceIn(0f, 1.30f)
    }
    val animPState = animateFloatAsState(
        targetValue = targetP,
        animationSpec = if (rawP > 0f && !refreshing) {
            spring(dampingRatio = 1f, stiffness = 4800f)
        } else {
            AurexMotion.SpringBloom
        },
        label = "ptrProgress"
    )
    val visible by remember { derivedStateOf { animPState.value > 0.02f || refreshing } }
    if (!visible) return

    val armed = !refreshing && rawP >= 1f
    val armedPopState = animateFloatAsState(
        if (armed) 1f else 0f,
        AurexMotion.SpringSnappy,
        label = "ptrArmedPop"
    )
    val accent = style.accent
    Box(
        modifier
            .size(44.dp)
            .graphicsLayer {
                val p = animPState.value.coerceIn(0f, 1.30f)
                val c = p.coerceIn(0f, 1f)
                val pullTravel = 56.dp.toPx() * p
                translationY = -36.dp.toPx() * (1f - c) + pullTravel * 0.56f
                val sc = (0.64f + 0.36f * c) * (1f + 0.08f * armedPopState.value)
                scaleX = sc
                scaleY = sc
                alpha = (c * 1.45f).coerceIn(0f, 1f)
            }
            .groupedSurface(CircleShape, reactive = false)
            .drawWithContent {
                val armedA = armedPopState.value.coerceIn(0f, 1f)
                if (armedA > 0.01f) {
                    drawCircle(accent.copy(alpha = 0.94f * armedA))
                }
                drawContent()
                if (!refreshing) {
                    val prog = animPState.value.coerceIn(0f, 1f)
                    if (prog > 0.02f) {
                        val sw = 2.4.dp.toPx()
                        val inset = sw * 0.5f + 0.8.dp.toPx()
                        val arcSize = Size(size.width - inset * 2f, size.height - inset * 2f)
                        drawArc(
                            color = if (armedA > 0.5f) Color.White.copy(alpha = 0.88f) else accent.copy(alpha = 0.92f),
                            startAngle = -90f,
                            sweepAngle = 360f * prog,
                            useCenter = false,
                            topLeft = Offset(inset, inset),
                            size = arcSize,
                            style = androidx.compose.ui.graphics.drawscope.Stroke(
                                width = sw,
                                cap = androidx.compose.ui.graphics.StrokeCap.Round
                            )
                        )
                    }
                }
            },
        contentAlignment = Alignment.Center
    ) {
        if (refreshing) {
            CircularProgressIndicator(Modifier.size(20.dp), color = accent, strokeWidth = 2.3.dp)
        } else {
            Icon(
                AppleIcons.Refresh,
                contentDescription = "Refresh",
                tint = if (armed) Color.White else TextPrimary,
                modifier = Modifier
                    .size(20.dp)
                    .graphicsLayer {
                        rotationZ = animPState.value * 300f
                    }
            )
        }
    }
}

@Composable
private fun WebHost(
    tab: Tab,
    alpha: Float,
    liveBackdrop: GlassBackdrop? = null,
    modifier: Modifier = Modifier
) {
    val clearBg = LocalPalette.current.bg.toArgb()
    androidx.compose.runtime.DisposableEffect(liveBackdrop, tab.web, alpha, clearBg) {
        val aw = tab.web as? AurexWebView
        if (liveBackdrop != null && alpha > 0f && aw != null) {
            liveBackdrop.attachWebView(aw, clearBg)
            aw.onBackdropDirty = { settleOnly -> liveBackdrop.scheduleWebSnapshot(settleOnly = settleOnly) }
        } else {
            aw?.onBackdropDirty = null
            liveBackdrop?.attachWebView(null)
        }
        onDispose {
            (tab.web as? AurexWebView)?.onBackdropDirty = null
            liveBackdrop?.attachWebView(null)
        }
    }
    key(tab.id) {
        AndroidView(
            factory = { ctx ->
                FrameLayout(ctx).apply { setBackgroundColor(android.graphics.Color.TRANSPARENT) }
            },
            modifier = modifier
                .fillMaxSize()
                .graphicsLayer { this.alpha = alpha },
            update = { fl ->
                fl.visibility = if (alpha == 0f) View.GONE else View.VISIBLE
                val w = tab.web
                if (w == null) { fl.removeAllViews(); return@AndroidView }
                if (fl.getChildAt(0) !== w) {
                    val prevParent = w.parent as? ViewGroup
                    fl.removeAllViews()
                    prevParent?.removeView(w)
                    fl.addView(w, ViewGroup.LayoutParams(-1, -1))
                    val awRep = w as? AurexWebView
                    val keepPlaying = prevParent != null && (tab.videoPlaying || tab.audioPlaying || awRep?.backgroundMediaActive == true)
                    if (keepPlaying) {
                        runCatching {
                            w.settings.mediaPlaybackRequiresUserGesture = false
                            w.onResume()
                            w.resumeTimers()
                            val resumeJs = "(function(){try{var p=window.__lqPip;if(p&&p.resume)p.resume();}catch(e){}})()"
                            w.evaluateJavascript(resumeJs, null)
                            w.postDelayed({ runCatching { w.evaluateJavascript(resumeJs, null) } }, 180L)
                            w.postDelayed({ runCatching { w.evaluateJavascript(resumeJs, null) } }, 480L)
                        }
                    }
                }
                if (liveBackdrop != null && alpha > 0f) {
                    liveBackdrop.attachWebView(w, clearBg)
                    (w as? AurexWebView)?.onBackdropDirty = { settleOnly -> liveBackdrop.scheduleWebSnapshot(settleOnly = settleOnly) }
                }
            }
        )
    }
}

// ── Shared Safari-style chrome ──────────────────────────────────────────────

internal const val TOOLBAR_TOP_CAP = 4
internal val ToolbarBarHeight = 60.dp
internal val ToolbarDoubleHeight = 102.dp
internal val ToolbarCompactHeight = 48.dp
internal val ToolbarCompactDoubleHeight = 84.dp
private val ToolbarSlotGap = 3.dp
private const val TOOLBAR_DROP_ID = "__toolbar_drop__"

internal fun toolbarFootprint(rows: Int, compact: Boolean = false): Dp = when {
    compact && rows == 1 -> ToolbarCompactDoubleHeight
    compact -> ToolbarCompactHeight
    rows == 1 -> ToolbarDoubleHeight
    else -> ToolbarBarHeight
}

internal data class ToolbarDrop(val id: String, val index: Int, val leftOfLink: Boolean, val lower: Boolean = false)

/**
 * Shared geometry and transient state for dragging a control from the Settings
 * tray into the live toolbar preview. The preview registers its bounds and slot
 * rectangles; the tray uses a frozen snapshot for the duration of one drag so
 * the insertion target cannot wobble while the placeholder moves the bar.
 */
internal class ToolbarEditState {
    var dragId by mutableStateOf<String?>(null)
        private set
    var dropIndex by mutableIntStateOf(-1)
        private set
    var dropLeft by mutableStateOf(false)
        private set
    var dropLower by mutableStateOf(false)
        private set
    var liveTop = 0
    private var frozenTop = 0
    var pointer by mutableStateOf(Offset.Zero)
        private set

    val slots = mutableStateMapOf<String, Rect>()
    /** Where each toolbox tile sits, so a drag can start from the right spot. */
    val trayOrigins = mutableStateMapOf<String, Rect>()
    var barBounds = Rect.Zero
    var topRowBounds = Rect.Zero
    var extraRowBounds = Rect.Zero
    var addressBounds = Rect.Zero

    private var frozenSlots: Map<String, Rect> = emptyMap()
    private var frozenBar = Rect.Zero
    private var frozenTopRow = Rect.Zero
    private var frozenAddress = Rect.Zero
    private var frozenItems: List<String> = emptyList()
    private var frozenRows = 0
    private var frozenLeft = 0

    fun beginTrayDrag(
        id: String,
        at: Offset,
        items: List<String>,
        rows: Int,
        leftOfLink: Int
    ) {
        dragId = id
        pointer = at
        dropIndex = -1
        dropLeft = false
        frozenSlots = slots.toMap()
        frozenBar = barBounds
        frozenTopRow = topRowBounds
        frozenAddress = addressBounds
        frozenItems = items.toList()
        frozenRows = rows
        frozenLeft = leftOfLink.coerceIn(0, minOf(items.size, TOOLBAR_TOP_CAP))
        frozenTop = liveTop
    }

    fun moveTrayDrag(at: Offset) {
        pointer = at
        val next = resolveDrop(at)
        if (next != dropIndex) dropIndex = next
    }

    fun finishTrayDrag(): ToolbarDrop? {
        val id = dragId
        val index = dropIndex
        val left = dropLeft
        val lower = dropLower
        reset()
        return if (id != null && index >= 0) ToolbarDrop(id, index, left, lower) else null
    }

    fun reset() {
        dragId = null
        dropIndex = -1
        dropLeft = false
        dropLower = false
        pointer = Offset.Zero
        frozenItems = emptyList()
        frozenSlots = emptyMap()
        frozenBar = Rect.Zero
        frozenTopRow = Rect.Zero
        frozenAddress = Rect.Zero
        frozenRows = 0
        frozenLeft = 0
    }

    private fun resolveDrop(pos: Offset): Int {
        val items = frozenItems
        if (frozenBar.width <= 0f || !frozenBar.contains(pos)) {
            dropLeft = false
            dropLower = false
            return -1
        }

        val topCount = frozenTop.coerceIn(0, items.size)
        val leftCount = frozenLeft.coerceIn(0, topCount)
        val lowerRow = frozenRows == 1 &&
            frozenTopRow.height > 0f && pos.y >= frozenTopRow.bottom
        if (lowerRow) {
            dropLeft = false
            dropLower = true
            val lower = items.drop(topCount)
            if (lower.isEmpty()) return topCount
            var insert = nearestInsertion(
                lower.mapIndexedNotNull { i, id ->
                    frozenSlots[id]?.let { topCount + i to it }
                },
                pos
            )
            insert = insert.coerceIn(topCount, items.size)
            return insert
        }

        dropLower = false
        // The address pill itself is a valid target: drop on its left half to
        // place a control before the link, or on its right half to place it
        // after the link. This works even when no left-side control exists yet.
        val overLeftHalf = frozenAddress.width <= 0f || pos.x < frozenAddress.center.x
        if (overLeftHalf) {
            dropLeft = true
            val leftSlots = items.take(leftCount).mapIndexedNotNull { i, id ->
                frozenSlots[id]?.let { i to it }
            }
            return nearestInsertion(leftSlots, pos).coerceIn(0, leftCount)
        }

        dropLeft = false
        val rightSlots = items.drop(leftCount).take(topCount - leftCount)
            .mapIndexedNotNull { i, id -> frozenSlots[id]?.let { leftCount + i to it } }
        if (rightSlots.isEmpty()) return leftCount
        return nearestInsertion(rightSlots, pos).coerceIn(leftCount, topCount)
    }

    private fun nearestInsertion(slots: List<Pair<Int, Rect>>, pos: Offset): Int {
        if (slots.isEmpty()) return 0
        var bestIndex = slots.first().first
        var bestRect = slots.first().second
        var bestDistance = Float.MAX_VALUE
        slots.forEach { (index, rect) ->
            val dx = pos.x - rect.center.x
            val dy = pos.y - rect.center.y
            val distance = dx * dx + dy * dy
            if (distance < bestDistance) {
                bestDistance = distance
                bestIndex = index
                bestRect = rect
            }
        }
        return bestIndex + if (pos.x > bestRect.center.x) 1 else 0
    }
}

private fun toolbarIds(s: BrowserState): List<String> {
    val valid = TOOLBAR_ACTIONS.map { it.first }.filter { it != "menu" }.toSet()
    return s.toolbarItems.filter { it in valid && it != "menu" }.distinct()
}

private class ToolbarDragState {
    var draggingId by mutableStateOf<String?>(null)
    var startIndex by mutableIntStateOf(-1)
    var targetIndex by mutableIntStateOf(-1)
    var dragOffset by mutableStateOf(Offset.Zero)
    var removeArmed by mutableStateOf(false)
    var barOrigin by mutableStateOf(Offset.Zero)
    var barHeight by mutableFloatStateOf(0f)
    /** Bumped after every reorder so the card can glide into its new slot. */
    var snapToken by mutableIntStateOf(0)
    var snapOffset by mutableStateOf(Offset.Zero)
    var snapFrom by mutableStateOf<Rect?>(null)
    var snappingId by mutableStateOf<String?>(null)
    val slots = mutableStateMapOf<String, Rect>()

    fun reset() {
        draggingId = null
        startIndex = -1
        targetIndex = -1
        dragOffset = Offset.Zero
        removeArmed = false
    }
}

@Composable
private fun BrowserChrome(
    s: BrowserState,
    tab: Tab,
    editing: Boolean,
    hideForKeyboard: Boolean = false,
    onEditing: (Boolean) -> Unit,
    onQuickTabs: () -> Unit = {},
    onMenu: () -> Unit,
    onPanel: (Panel) -> Unit
) {
    val style = LocalGlassStyle.current
    val keyboard = LocalSoftwareKeyboardController.current
    val focus = remember(tab.id) { FocusRequester() }
    // Built the moment editing starts, so the very first frame already shows the
    // link fully selected (no empty-field flash) like Chrome / Safari.
    var field by remember(tab.id, editing) {
        mutableStateOf(
            if (editing) TextFieldValue(tab.url, selection = TextRange(0, tab.url.length))
            else TextFieldValue("")
        )
    }
    val hidden = hideForKeyboard || (s.autoHide && s.overlayToolbar && !s.barVisible && !s.toolbarLocked && !tab.isHome && !editing)
    val barHeight = toolbarFootprint(s.toolbarRows, s.compactUi)

    // Floating toolbar slides completely out of sight while scrolling down, then springs back on scroll-up.
    val visibleAnimState = animateFloatAsState(
        if (hidden) 0f else 1f,
        if (PerfTier.low) tween(110) else spring(dampingRatio = 0.84f, stiffness = 540f),
        label = "chromeVisibility"
    )
    val barInteractive = !hidden || editing

    fun submit() {
        if (field.text.isNotBlank()) s.load(tab, field.text)
        onEditing(false)
        keyboard?.hide()
    }

    // Keep ToolbarBar composed in the tree and slide/fade purely on GPU (zero composition jank on scroll hide/show!)
    androidx.compose.runtime.CompositionLocalProvider(LocalWindowInteractive provides barInteractive) {
    Box(Modifier.fillMaxWidth(), contentAlignment = if (s.barTop) Alignment.TopCenter else Alignment.BottomCenter) {
        Box(
            Modifier
                .widthIn(max = 780.dp)
                .fillMaxWidth()
                .padding(horizontal = 8.dp, vertical = 5.dp)
                .graphicsLayer {
                    val v = visibleAnimState.value
                    val c = v.coerceIn(0f, 1f)
                    alpha = c
                    translationY = (if (s.barTop) -1f else 1f) * (1f - c) * (barHeight + (if (s.barTop) 56.dp else 36.dp)).toPx()
                    scaleX = 0.86f + 0.14f * v
                    scaleY = 0.84f + 0.16f * v
                    transformOrigin = TransformOrigin(0.5f, if (s.barTop) 0f else 1f)
                },
            contentAlignment = Alignment.Center
        ) {
            AnimatedContent(
                targetState = editing,
                transitionSpec = {
                    (fadeIn(tween(120)) + scaleIn(spring(dampingRatio = 0.84f, stiffness = 620f), initialScale = 0.965f)) togetherWith
                        (fadeOut(tween(85)) + scaleOut(tween(85), targetScale = 0.98f))
                },
                label = "chromeEditMorph"
            ) { isEdit ->
                if (isEdit) {
                    val editCtx = LocalContext.current
                    var clipGoUrl by remember(tab.id) { mutableStateOf<String?>(null) }
                    // Request focus on the exact first frame BasicTextField enters composition (0ms keyboard lag!)
                    LaunchedEffect(tab.id) {
                        runCatching { focus.requestFocus() }
                        keyboard?.show()
                        val cm = runCatching { editCtx.getSystemService(android.content.ClipboardManager::class.java) }.getOrNull()
                        val raw = runCatching { cm?.primaryClip?.getItemAt(0)?.coerceToText(editCtx)?.toString()?.trim() }.getOrNull()
                        clipGoUrl = if (!raw.isNullOrBlank() && raw.length in 10..1024 && !raw.contains(' ') && !raw.contains('\n') &&
                            (raw.startsWith("http://", true) || raw.startsWith("https://", true)) && raw != tab.url
                        ) raw else null
                    }
                    Column(Modifier.fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                        val cUrl = clipGoUrl
                        if (cUrl != null && !s.barTop) {
                            Row(
                                Modifier
                                    .fillMaxWidth()
                                    .liquidGlass(Capsule, 1.08f, 0.03f, reactive = true)
                                    .clickableHaptic(kind = Hx.TAP) {
                                        s.load(tab, cUrl)
                                        onEditing(false)
                                        keyboard?.hide()
                                    }
                                    .padding(horizontal = 12.dp, vertical = 7.dp),
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.spacedBy(8.dp)
                            ) {
                                Icon(AppleIcons.ContentCopy, null, tint = style.accent, modifier = Modifier.size(15.dp))
                                Text("Link you copied", color = style.accent, fontSize = 11.5.sp, fontWeight = FontWeight.SemiBold, maxLines = 1)
                                Text(cUrl, color = TextSecondary, fontSize = 11.5.sp, maxLines = 1, overflow = TextOverflow.Ellipsis, modifier = Modifier.weight(1f))
                            }
                        }
                    Row(
                        Modifier
                            .fillMaxWidth()
                            .height(if (s.compactUi) 46.dp else 54.dp)
                            .liquidGlassBar(Capsule)
                            .padding(horizontal = 6.dp),
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        SafariButton(
                            SafariGlyph.Close, "Cancel editing",
                            onClick = { onEditing(false); keyboard?.hide() },
                            size = 38.dp, glyphSize = 17.dp
                        )
                        BasicTextField(
                            value = field,
                            onValueChange = { field = it },
                            singleLine = true,
                            textStyle = TextStyle(color = TextPrimary, fontSize = 15.sp, fontWeight = FontWeight.Medium),
                            cursorBrush = SolidColor(style.accent),
                            keyboardOptions = KeyboardOptions(
                                imeAction = ImeAction.Go,
                                keyboardType = KeyboardType.Uri
                            ),
                            keyboardActions = KeyboardActions(onGo = { submit() }),
                            modifier = Modifier
                                .weight(1f)
                                .padding(horizontal = 9.dp)
                                .focusRequester(focus),
                            decorationBox = { inner ->
                                Box {
                                    if (field.text.isEmpty()) {
                                        Text("Search or enter website", color = TextTertiary, fontSize = 15.sp)
                                    }
                                    inner()
                                }
                            }
                        )
                        GlassIconButton(
                            AppleIcons.Search, "Search",
                            onClick = { submit() },
                            size = 38.dp, iconSize = 19.dp, filled = false, accent = true
                        )
                        Spacer(Modifier.width(4.dp))
                    }
                        if (cUrl != null && s.barTop) {
                            Row(
                                Modifier
                                    .fillMaxWidth()
                                    .liquidGlass(Capsule, 1.08f, 0.03f, reactive = true)
                                    .clickableHaptic(kind = Hx.TAP) {
                                        s.load(tab, cUrl)
                                        onEditing(false)
                                        keyboard?.hide()
                                    }
                                    .padding(horizontal = 12.dp, vertical = 7.dp),
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.spacedBy(8.dp)
                            ) {
                                Icon(AppleIcons.ContentCopy, null, tint = style.accent, modifier = Modifier.size(15.dp))
                                Text("Link you copied", color = style.accent, fontSize = 11.5.sp, fontWeight = FontWeight.SemiBold, maxLines = 1)
                                Text(cUrl, color = TextSecondary, fontSize = 11.5.sp, maxLines = 1, overflow = TextOverflow.Ellipsis, modifier = Modifier.weight(1f))
                            }
                        }
                    }
                } else {
                    ToolbarBar(
                        s = s,
                        tab = tab,
                        rows = s.toolbarRows,
                        onLinkTap = { onEditing(true) },
                        onQuickTabs = onQuickTabs,
                        onPanel = onPanel,
                        onMenu = onMenu
                    )
                }
            }
        }
    }
    }
}

/**
 * One shared toolbar used by both the real chrome and the Settings preview.
 * The real bar and the preview can never drift apart because they are the same
 * composable, with identical sizes and materials.
 */
@Composable
internal fun ToolbarBar(
    s: BrowserState,
    tab: Tab,
    rows: Int,
    onLinkTap: () -> Unit,
    onQuickTabs: () -> Unit = {},
    onPanel: (Panel) -> Unit,
    onMenu: () -> Unit,
    modifier: Modifier = Modifier,
    editable: Boolean = false,
    preview: Boolean = false,
    edit: ToolbarEditState? = null,
    onMove: (Int, Int) -> Unit = { _, _ -> },
    onRemove: (String) -> Unit = {}
) {
    val all = toolbarIds(s)
    val doubleRow = rows == 1
    // A double row parks the overflow on the second row; a single row fits
    // every control on the bar and simply shrinks the slots when it gets busy.
    val maxTop = if (doubleRow) s.topCount(all.size) else all.size
    val cap = minOf(all.size, maxTop)
    edit?.liveTop = cap
    val lowerDrop = doubleRow && edit?.dropLower == true
    val rawDrop = edit?.let {
        if (it.dragId != null && it.dropIndex in 0..all.size) it.dropIndex else -1
    } ?: -1
    // The drop marker always stays on a visible row: a single row never
    // overflows, a double row may park it in the second row.
    val dropAt = when {
        rawDrop < 0 -> -1
        lowerDrop -> rawDrop.coerceIn(cap, all.size)
        doubleRow -> rawDrop.coerceIn(0, cap)
        else -> rawDrop.coerceIn(0, all.size)
    }
    val topItems: List<String> = if (dropAt >= 0 && !lowerDrop && dropAt <= cap) {
        all.take(dropAt) + TOOLBAR_DROP_ID + all.drop(dropAt).take(cap - dropAt)
    } else {
        all.take(cap)
    }
    val extraItems: List<String> = when {
        !doubleRow -> emptyList()
        lowerDrop && dropAt >= 0 -> all.subList(cap, dropAt) + TOOLBAR_DROP_ID + all.drop(dropAt)
        else -> all.drop(cap)
    }
    val topCount = topItems.size
    // Slots shrink a little as the row fills up, so the link always keeps a
    // comfortable width and every control stays visible.
    val slotSize = when {
        topCount <= 4 -> 32.dp
        topCount <= 6 -> 29.dp
        topCount <= 8 -> 26.dp
        else -> 24.dp
    }
    val requestedLeft = s.toolbarLeft.coerceIn(0, TOOLBAR_TOP_CAP)
    val displayLeft = if (dropAt >= 0 && edit?.dropLeft == true) {
        (dropAt + 1).coerceIn(0, topCount)
    } else {
        requestedLeft.coerceIn(0, topCount)
    }
    val left = topItems.take(displayLeft)
    val right = topItems.drop(displayLeft)
    val drag = remember { ToolbarDragState() }

    // Card-style glide: after a reorder the control eases into its new slot
    // instead of jumping, exactly like a card being dropped on a board.
    LaunchedEffect(drag.snapToken) {
        val from = drag.snapOffset
        if (from == Offset.Zero) return@LaunchedEffect
        val start = System.currentTimeMillis()
        while (true) {
            val t = ((System.currentTimeMillis() - start) / 300f).coerceIn(0f, 1f)
            val eased = 1f - (1f - t) * (1f - t)
            drag.snapOffset = Offset(from.x * (1f - eased), from.y * (1f - eased))
            if (t >= 1f) break
            withFrameNanos { }
        }
        drag.snapOffset = Offset.Zero
        drag.snappingId = null
    }

    Box(
        modifier
            .fillMaxWidth()
            .onGloballyPositioned { coords ->
                val origin = coords.positionInRoot()
                drag.barOrigin = origin
                drag.barHeight = coords.size.height.toFloat()
                edit?.barBounds = Rect(
                    origin.x, origin.y,
                    origin.x + coords.size.width,
                    origin.y + coords.size.height
                )
            }
    ) {
        Column(
            Modifier
                .fillMaxWidth()
                .liquidGlassBar(RoundedCornerShape(if (s.compactUi) 26.dp else 32.dp))
                .padding(horizontal = if (s.compactUi) 6.dp else 8.dp, vertical = if (s.compactUi) 4.dp else 7.dp),
            verticalArrangement = Arrangement.spacedBy(if (s.compactUi) 2.dp else 4.dp)
        ) {
            Row(
                Modifier
                    .fillMaxWidth()
                    .height(if (s.compactUi) 38.dp else 46.dp)
                    .onGloballyPositioned { coords ->
                        val origin = coords.positionInRoot()
                        edit?.topRowBounds = Rect(
                            origin.x, origin.y,
                            origin.x + coords.size.width,
                            origin.y + coords.size.height
                        )
                    },
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(ToolbarSlotGap)
            ) {
                left.forEach { id ->
                    key(id) {
                        if (id == TOOLBAR_DROP_ID) {
                            ToolbarDropSlot()
                        } else {
                            ToolbarIconSlot(
                                s, tab, id, all.indexOf(id), all, all,
                                editable, preview, drag, edit, slotSize,
                                onPanel, onMenu, onQuickTabs, onMove, onRemove
                            )
                        }
                    }
                }
                AddressPill(
                    s = s,
                    tab = tab,
                    onEditing = onLinkTap,
                    modifier = Modifier
                        .weight(1f)
                        .onGloballyPositioned { coords ->
                            val origin = coords.positionInRoot()
                            edit?.addressBounds = Rect(
                                origin.x, origin.y,
                                origin.x + coords.size.width,
                                origin.y + coords.size.height
                            )
                        }
                )
                right.forEach { id ->
                    key(id) {
                        if (id == TOOLBAR_DROP_ID) {
                            ToolbarDropSlot()
                        } else {
                            ToolbarIconSlot(
                                s, tab, id, all.indexOf(id), all, all,
                                editable, preview, drag, edit, slotSize,
                                onPanel, onMenu, onQuickTabs, onMove, onRemove
                            )
                        }
                    }
                }
                // The menu (⋮) is always the last control on the right edge.
                Spacer(Modifier.width(5.dp))
                ToolbarActionButton(
                    s, tab, "menu", onPanel, onMenu,
                    size = if (s.compactUi) 32.dp else 36.dp, preview = preview
                )
            }
            if (rows == 1) {
                Row(
                    Modifier
                        .fillMaxWidth()
                        .height(if (s.compactUi) 32.dp else 38.dp)
                        .onGloballyPositioned { coords ->
                            val origin = coords.positionInRoot()
                            edit?.extraRowBounds = Rect(
                                origin.x, origin.y,
                                origin.x + coords.size.width,
                                origin.y + coords.size.height
                            )
                        },
                    horizontalArrangement = Arrangement.spacedBy(
                        ToolbarSlotGap, Alignment.CenterHorizontally
                    ),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    if (extraItems.isEmpty() && editable && dropAt < 0) {
                        // Empty second row: a drop target for adding a control below.
                        Box(
                            Modifier.weight(1f).height(38.dp),
                            contentAlignment = Alignment.Center
                        ) {
                            Box(
                                Modifier.size(30.dp)
                                    .background(LocalGlassStyle.current.accent.copy(alpha = 0.10f), CircleShape)
                            )
                            Text(
                                "+", color = LocalGlassStyle.current.accent.copy(alpha = 0.6f), fontSize = 20.sp,
                                fontWeight = FontWeight.Bold
                            )
                        }
                    }
                    extraItems.forEach { id ->
                        key(id) {
                            if (id == TOOLBAR_DROP_ID) {
                                ToolbarDropSlot()
                            } else {
                                ToolbarIconSlot(
                                    s, tab, id, all.indexOf(id), all, all,
                                    editable, preview, drag, edit, slotSize,
                                    onPanel, onMenu, onQuickTabs, onMove, onRemove
                                )
                            }
                        }
                    }
                }
            }
        }

        // Drop-outside-to-remove hint, drawn in the same liquid glass language.
        AnimatedVisibility(
            visible = drag.removeArmed,
            modifier = Modifier.align(Alignment.BottomCenter).offset(y = 16.dp),
            enter = fadeIn(tween(120)) + scaleIn(initialScale = 0.88f),
            exit = fadeOut(tween(90))
        ) {
            Row(
                Modifier.liquidGlass(Capsule, 1.2f).padding(horizontal = 12.dp, vertical = 7.dp),
                verticalAlignment = Alignment.CenterVertically
            ) {
                Box(Modifier.size(6.dp).background(Bad, CircleShape))
                Spacer(Modifier.width(7.dp))
                Text("Release to remove", color = BadText, fontSize = 11.sp, fontWeight = FontWeight.SemiBold)
            }
        }
    }
}

/** A soft, borderless landing spot shown while a control is dragged in. */
@Composable
private fun ToolbarDropSlot() {
    val style = LocalGlassStyle.current
    Box(
        Modifier.width(32.dp).height(38.dp),
        contentAlignment = Alignment.Center
    ) {
        Box(
            Modifier
                .size(31.dp)
                .background(
                    Brush.radialGradient(
                        listOf(
                            style.accent.copy(alpha = 0.54f),
                            style.accent.copy(alpha = 0.22f),
                            Color.Transparent
                        )
                    ),
                    CircleShape
                )
        )
        Box(Modifier.size(2.2.dp).background(Color.White.copy(alpha = 0.92f), CircleShape))
    }
}

@Composable
private fun ToolbarIconSlot(
    s: BrowserState,
    tab: Tab,
    id: String,
    index: Int,
    all: List<String>,
    visibleIds: List<String>,
    editable: Boolean,
    preview: Boolean,
    drag: ToolbarDragState,
    edit: ToolbarEditState?,
    slotSize: Dp,
    onPanel: (Panel) -> Unit,
    onMenu: () -> Unit,
    onQuickTabs: () -> Unit = {},
    onMove: (Int, Int) -> Unit,
    onRemove: (String) -> Unit
) {
    val view = LocalView.current
    val dragging = drag.draggingId == id
    val topN = if (s.toolbarRows == 1) s.topCount(all.size) else all.size
    val startRow = if (drag.startIndex < topN) 0 else topN
    val targetRow = if (drag.targetIndex < topN) 0 else topN
    val sameRow = startRow == targetRow
    val shiftTarget = when {
        drag.draggingId == null || dragging || !sameRow -> 0f
        index > drag.startIndex && index <= drag.targetIndex -> -1f
        index < drag.startIndex && index >= drag.targetIndex -> 1f
        else -> 0f
    }
    val shiftState = animateFloatAsState(
        shiftTarget,
        spring(dampingRatio = 0.80f, stiffness = 620f),
        label = "slotShift"
    )
    val scaleState = animateFloatAsState(
        if (dragging) 1.14f else 1f,
        spring(dampingRatio = 0.68f, stiffness = 560f),
        label = "slotScale"
    )

    Box(
        Modifier
            .zIndex(if (dragging) 20f else 0f)
            .graphicsLayer {
                translationX = if (dragging) drag.dragOffset.x
                else shiftState.value * (slotSize + 3.dp).toPx() + drag.snapOffset.x
                translationY = if (dragging) drag.dragOffset.y else drag.snapOffset.y
                val sc = scaleState.value
                scaleX = sc
                scaleY = sc
                shadowElevation = if (dragging) 18.dp.toPx() else 0f
            }
            .onGloballyPositioned { coords ->
                val pos = coords.positionInRoot()
                val rect = Rect(
                    pos.x, pos.y,
                    pos.x + coords.size.width,
                    pos.y + coords.size.height
                )
                drag.slots[id] = rect
                // The tray drag needs the same geometry to work out exactly
                // where the control would land if it were dropped here.
                edit?.slots?.set(id, rect)
                // After a reorder the slot moved: remember the difference so the
                // control can glide into its new place instead of teleporting.
                val from = drag.snapFrom
                if (from != null && drag.snappingId == id) {
                    drag.snapOffset = Offset(from.left - rect.left, from.top - rect.top)
                    drag.snapFrom = null
                    drag.snapToken++
                }
            }
            .then(
                if (editable) Modifier.pointerInput(id, index, all) {
                    detectDragGesturesAfterLongPress(
                        onDragStart = {
                            drag.draggingId = id
                            drag.startIndex = index
                            drag.targetIndex = index
                            drag.dragOffset = Offset.Zero
                            drag.removeArmed = false
                            performDragStart(view)
                        },
                        onDrag = { change, amount ->
                            change.consume()
                            drag.dragOffset += amount
                            val own = drag.slots[id]
                            if (own != null) {
                                val px = own.left + change.position.x
                                val py = own.top + change.position.y
                                var best = index
                                var bestDist = Float.MAX_VALUE
                                visibleIds.forEachIndexed { i, other ->
                                    val r = drag.slots[other]
                                    if (r != null) {
                                        val dx = px - r.center.x
                                        val dy = py - r.center.y
                                        val d = dx * dx + dy * dy
                                        if (d < bestDist) {
                                            bestDist = d
                                            best = i
                                        }
                                    }
                                }
                                drag.targetIndex = best
                                // Pulling well clear of the bar arms the remove
                                // action, so an accidental nudge never deletes.
                                drag.removeArmed =
                                    py < drag.barOrigin.y - 34f ||
                                        py > drag.barOrigin.y + drag.barHeight + 34f
                            }
                        },
                        onDragEnd = {
                            val from = drag.startIndex
                            val to = drag.targetIndex
                            val remove = drag.removeArmed
                            val own = drag.slots[id]
                            drag.reset()
                            if (remove) {
                                onRemove(id)
                            } else if (from >= 0 && to >= 0 && from != to) {
                                onMove(from, to)
                                // Glide the card into its new slot.
                                drag.snapFrom = own
                                drag.snappingId = id
                                drag.snapToken++
                            }
                        },
                        onDragCancel = { drag.reset() }
                    )
                } else Modifier
            )
    ) {
        ToolbarActionButton(
            s, tab, id, onPanel, onMenu,
            onQuickTabs = onQuickTabs,
            size = slotSize, preview = preview
        )
    }
}

/**
 * The exact glyph a toolbar control draws. The Settings toolbox renders the
 * very same artwork so a control looks identical in both places.
 */
@Composable
internal fun ToolbarControlGlyph(
    id: String,
    size: Dp,
    tint: Color = TextPrimary,
    strokeWidth: Dp = 1.9.dp
) {
    when (id) {
        "back" -> SafariGlyph(SafariGlyph.Back, size = size, tint = tint, strokeWidth = strokeWidth)
        "forward" -> SafariGlyph(SafariGlyph.Forward, size = size, tint = tint, strokeWidth = strokeWidth)
        "home" -> SafariGlyph(SafariGlyph.Home, size = size, tint = tint, strokeWidth = strokeWidth)
        "download" -> SafariGlyph(SafariGlyph.Download, size = size, tint = tint, strokeWidth = strokeWidth)
        "bookmark" -> SafariGlyph(SafariGlyph.Bookmark, size = size, tint = tint, strokeWidth = strokeWidth)
        "share" -> SafariGlyph(SafariGlyph.Share, size = size, tint = tint, strokeWidth = strokeWidth)
        "menu" -> SafariGlyph(SafariGlyph.More, size = size, tint = tint, strokeWidth = strokeWidth)
        "newtab" -> Icon(AppleIcons.Add, null, tint = tint, modifier = Modifier.size(size))
        "tabs" -> Icon(AppleIcons.Tabs, null, tint = tint, modifier = Modifier.size(size))
        "private" -> Icon(AppleIcons.Incognito, null, tint = tint, modifier = Modifier.size(size))
        "close_tab" -> Icon(AppleIcons.Close, null, tint = tint, modifier = Modifier.size(size))
        "find" -> Icon(AppleIcons.Search, null, tint = tint, modifier = Modifier.size(size))
        "darksite" -> Icon(AppleIcons.DarkMode, null, tint = tint, modifier = Modifier.size(size))
        "reader" -> Icon(AppleIcons.Article, null, tint = tint, modifier = Modifier.size(size))
        "split" -> Icon(AppleIcons.FitScreen, null, tint = tint, modifier = Modifier.size(size))
        "desktop" -> Icon(AppleIcons.DesktopWindows, null, tint = tint, modifier = Modifier.size(size))
        "screenshot" -> Icon(AppleIcons.Screenshot, null, tint = tint, modifier = Modifier.size(size))
        "history" -> Icon(AppleIcons.History, null, tint = tint, modifier = Modifier.size(size))
        else -> Icon(AppleIcons.MoreVert, null, tint = tint, modifier = Modifier.size(size))
    }
}

@Composable
internal fun ToolbarActionButton(
    s: BrowserState,
    tab: Tab,
    id: String,
    onPanel: (Panel) -> Unit,
    onMenu: () -> Unit,
    onQuickTabs: () -> Unit = {},
    enabled: Boolean = true,
    size: Dp = 36.dp,
    preview: Boolean = false,
    forceEnabled: Boolean = false
) {
    val glyph = size * 0.55f
    val icon = size * 0.53f
    fun tap(action: () -> Unit): () -> Unit = if (preview) ({}) else action

    when (id) {
        "back" -> SafariButton(
            SafariGlyph.Back, "Back",
            onClick = tap { s.navigateBack(tab) },
            enabled = (forceEnabled || tab.canBack || s.canGoBack(tab) || !tab.isHome) && enabled,
            size = size, glyphSize = glyph
        )
        "forward" -> SafariButton(
            SafariGlyph.Forward, "Forward",
            onClick = tap { tab.web?.goForward() },
            enabled = (forceEnabled || tab.canForward) && enabled, size = size, glyphSize = glyph
        )
        "home" -> SafariButton(
            SafariGlyph.Home, "Home",
            onClick = tap { s.goHome(tab) },
            size = size, glyphSize = glyph
        )
        "download" -> {
            val activeDownloads by remember(s) {
                derivedStateOf { s.downloads.items.count { it.status == DlStatus.RUNNING } }
            }
            SafariButton(
                SafariGlyph.Download, "Downloads",
                onClick = tap { onPanel(Panel.Downloads) },
                size = size, glyphSize = glyph,
                badge = if (activeDownloads > 0) activeDownloads.toString() else null
            )
        }
        "tabs" -> Box(
            Modifier.pointerInput(s) {
                var totalY = 0f
                detectVerticalDragGestures(
                    onDragEnd = {
                        if (s.swipeTabClose && totalY < -30f) {
                            Haptics.fire(null, Hx.WARN)
                            s.closeCurrentTab()
                        }
                        totalY = 0f
                    },
                    onDragCancel = { totalY = 0f },
                    onVerticalDrag = { change, amount ->
                        change.consume()
                        totalY += amount
                    }
                )
            }
        ) {
            TabCounterButton(
                count = s.modeTabCount(tab.incognito).coerceAtLeast(1),
                onClick = tap { onQuickTabs() },
                size = size,
                // Hold Tabs button -> opens Full-Screen Tab Manager (while Tap opens instant bottom Quick Tab Tray!)
                onLongClick = if (!preview) ({
                    if (s.holdTabsNewTab) {
                        onPanel(Panel.Tabs)
                    } else {
                        val before = s.tabs.getOrNull(s.current)
                        val fresh = s.openUserNewTab(tab.incognito)
                        if (fresh !== before) s.editTabId = fresh.id
                    }
                }) else null
            )
        }
        "bookmark" -> SafariButton(
            SafariGlyph.Bookmark, if (s.isBookmarked(tab.url, tab.incognito)) "Remove bookmark" else "Bookmark",
            onClick = tap { if (!tab.isHome) s.toggleBookmark(tab) },
            onLongClick = if (!preview && s.holdBookmarkList) ({
                onPanel(Panel.Bookmarks)
            }) else null,
            tint = if (!tab.isHome && s.isBookmarked(tab.url, tab.incognito)) LocalGlassStyle.current.accent else null,
            size = size, glyphSize = glyph
        )
        "share" -> SafariButton(
            SafariGlyph.Share, "Share",
            onClick = tap { if (!tab.isHome) s.share(tab.url) },
            size = size, glyphSize = glyph
        )
        "newtab" -> GlassIconButton(
            AppleIcons.Add, "New tab",
            // Tap + -> always opens a Normal tab; Hold + -> opens an Incognito tab with keyboard ready!
            onClick = tap { s.openUserNewTab(false) },
            onLongClick = if (!preview && s.holdNewTabPrivate) ({
                s.requirePrivate {
                    val before = s.tabs.getOrNull(s.current)
                    val fresh = s.newTab("", incognito = true, defer = false, select = true)
                    if (fresh !== before) s.editTabId = fresh.id
                }
            }) else null,
            size = size, iconSize = icon, filled = true, enabled = enabled
        )
        "private" -> GlassIconButton(
            AppleIcons.Incognito, "Private tab",
            onClick = tap {
                s.requirePrivate { s.openUserNewTab(true) }
            },
            size = size, iconSize = icon, filled = true, enabled = enabled
        )
        "close_tab" -> GlassIconButton(
            AppleIcons.Close, "Close tab",
            onClick = tap { s.closeCurrentTab() },
            size = size, iconSize = icon, filled = true, enabled = enabled
        )
        "find" -> GlassIconButton(
            AppleIcons.Search, "Find in page",
            onClick = tap { if (!tab.isHome) s.findTriggerTick++ },
            size = size, iconSize = icon, filled = true, enabled = (forceEnabled || !tab.isHome) && enabled
        )
        "darksite" -> {
            val darkOn = !tab.isHome && s.darkOnFor(tab.url)
            GlassIconButton(
                AppleIcons.DarkMode, "Dark mode",
                onClick = tap { if (!tab.isHome) s.toggleDarkForSite(tab) },
                tint = if (darkOn) LocalGlassStyle.current.accent else TextPrimary,
                size = size, iconSize = icon, filled = true, enabled = (forceEnabled || !tab.isHome) && enabled
            )
        }
        "reader" -> GlassIconButton(
            AppleIcons.Article, "Reader",
            onClick = tap { s.readerMode(tab) },
            size = size, iconSize = icon, filled = true, enabled = (forceEnabled || !tab.isHome) && enabled
        )
        "split" -> GlassIconButton(
            AppleIcons.FitScreen, "Split screen",
            onClick = tap { if (s.splitActive) s.closeSplitScreen() else s.openSplitScreen() },
            tint = if (s.splitActive) LocalGlassStyle.current.accent else TextPrimary,
            size = size, iconSize = icon, filled = true, enabled = enabled
        )
        "desktop" -> {
            val deskOn = s.desktopOnFor(tab.url)
            GlassIconButton(
                AppleIcons.DesktopWindows, "Desktop site",
                onClick = tap { s.toggleDesktopForSite(tab) },
                tint = if (deskOn) LocalGlassStyle.current.accent else TextPrimary,
                size = size, iconSize = icon, filled = true, enabled = enabled
            )
        }
        "history" -> GlassIconButton(
            AppleIcons.History, "History",
            onClick = tap { onPanel(Panel.History) },
            size = size, iconSize = icon, filled = true, enabled = enabled
        )
        "screenshot" -> GlassIconButton(
            AppleIcons.Screenshot, "Long screenshot",
            onClick = tap { s.captureScreenshot(tab) },
            size = size, iconSize = icon, filled = true, enabled = (forceEnabled || !tab.isHome) && enabled
        )
        "menu" -> MenuDotsButton(
            onClick = tap(onMenu),
            size = size,
            // hold: straight into Settings
            onLongClick = if (!preview && s.holdMenuSettings) ({ onPanel(Panel.Settings) }) else null
        )
    }
}

/**
 * Is there a video on this tab worth offering a button for? Normal sites: the page script reports it
 * (videoActive). Instagram runs none of our scripts, so there the address of a reel / post / story
 * itself says it (pure string test, nothing is read from the page).
 */
private fun isUsefulPlayingVideo(tab: Tab): Boolean {
    if (isPureAudioSite(tab.url)) return false
    val playing = tab.videoPlaying || (tab.videoActive && !tab.videoPaused && !tab.audioPlaying)
    if (!playing) return false
    val dedicated = YtDlpEngine.isQualitySite(tab.url) || YtDlpEngine.isOkVideoPage(tab.url)
    if (!dedicated && tab.videoDurationSec in 1..2) return false
    if (!dedicated && tab.videoWidth > 0 && tab.videoHeight > 0 &&
        (tab.videoWidth < 140 || tab.videoHeight < 140)
    ) return false
    // Audible videos always qualify; silent/no-audio-track real videos (screen recordings, muted demos)
    // also qualify once accepted by BrowserState (substantial size or user-tapped) when no background audio is active.
    return tab.videoAudible || dedicated || tab.videoPlaying || (tab.videoWidth >= 260 && tab.videoHeight >= 160)
}

private fun isUsefulPlayingAudio(s: BrowserState, tab: Tab): Boolean {
    if (!tab.audioPlaying || tab.audioPaused || isUsefulPlayingVideo(tab)) return false
    if (isDrmAudioHost(tab.url)) return false
    val dedicated = YtDlpEngine.isQualitySite(tab.url)
    if (!dedicated && tab.audioDurationSec in 1..3) return false
    return s.playableMedia(tab) != null || dedicated || tab.audioDurationSec >= 10
}

/**
 * Show the floating Download / Media button ONLY when useful media is actively playing on [tab]
 * (never for muted loops, UI animations, GIFs, short SFX chimes, DRM audio-only apps, or paused/idle pages).
 */
private fun tabShowsMediaFab(s: BrowserState, tab: Tab): Boolean {
    val allowDl = s.videoDownload && s.downloadFab
    val handsOff = isHandsOffHost(tab.url)
    if (handsOff) {
        return allowDl && (VideoPage.instagramPermalink(tab.url) != null || YtDlpEngine.isItemUrl(tab.url))
    }
    val hasUsefulVideo = isUsefulPlayingVideo(tab)
    val hasUsefulAudio = !hasUsefulVideo && isUsefulPlayingAudio(s, tab)
    if (!hasUsefulVideo && !hasUsefulAudio) return false
    val allowPlay = s.mediaFab && hasUsefulVideo
    val canDl = allowDl && (
        s.playableMedia(tab) != null || YtDlpEngine.isQualitySite(tab.url) || hasUsefulVideo || (hasUsefulAudio && YtDlpEngine.canTry(tab.url))
    )
    return allowPlay || canDl
}

@Composable
private fun MediaFab(s: BrowserState, tab: Tab) {
    val ctx = LocalContext.current
    val handsOff = isHandsOffHost(tab.url)
    val hasUsefulVideo = !handsOff && isUsefulPlayingVideo(tab)
    val hasUsefulAudio = !handsOff && !hasUsefulVideo && isUsefulPlayingAudio(s, tab)
    val url = if (handsOff) null else s.playableMedia(tab)
    val audio = s.playableAudio(tab, url)
    val mime = if (url != null && (url in tab.hlsUrls || isHlsUrl(url))) "application/x-mpegURL" else null
    val allowDl = s.videoDownload && s.downloadFab
    val allowPlay = s.mediaFab && hasUsefulVideo
    val handsOffItem = handsOff && (VideoPage.instagramPermalink(tab.url) != null || YtDlpEngine.isItemUrl(tab.url))
    val blobDl = url == null && allowDl && (handsOffItem || hasUsefulVideo || (hasUsefulAudio && YtDlpEngine.canTry(tab.url)))
    val showDl = allowDl && (handsOffItem || hasUsefulVideo || hasUsefulAudio) && (url != null || blobDl)
    if (!showDl && !allowPlay) return
    Row(
        Modifier
            .liquidWindowDrag(maxPullDp = 36.dp)
            .liquidGlass(Capsule, 1.18f, 0f, reactive = false)
            .padding(4.dp),
        verticalAlignment = Alignment.CenterVertically
    ) {
        if (showDl) {
            GlassIconButton(
                AppleIcons.Download, "Download video",
                onClick = { if (url != null) s.download(url, mime) else s.downloadPlayingPage() },
                size = 38.dp, iconSize = 18.dp, filled = false
            )
            if (allowPlay) Spacer(Modifier.width(3.dp))
        }
        if (allowPlay) {
            if (url != null) {
                GlassIconButton(
                    AppleIcons.PlayArrow, "Open in player",
                    onClick = { s.openPlayer(ctx, tab, url, s.effectiveAccent, audio) },
                    size = 40.dp, iconSize = 23.dp, accent = true
                )
            } else {
                // Blob / MSE sites such as YouTube have no direct stream URL. The
                // page video can still be watched in system PiP.
                GlassIconButton(
                    AppleIcons.PlayArrow, "Open in player",
                    onClick = { s.openPlayer(ctx, tab, "blob:aurex-page", s.effectiveAccent, null) },
                    size = 40.dp, iconSize = 23.dp, accent = true
                )
            }
        }
    }
}

@Composable
internal fun AddressPill(
    s: BrowserState,
    tab: Tab,
    onEditing: () -> Unit,
    modifier: Modifier = Modifier
) {
    val url = tab.url
    val view = LocalView.current
    val density = LocalDensity.current.density
    val pageW = LocalConfiguration.current.screenWidthDp * density
    val scope = rememberCoroutineScope()
    val settle = remember { arrayOfNulls<kotlinx.coroutines.Job>(1) }
    val velocity = remember { VelocityTracker() }
    var pillW by remember { mutableFloatStateOf(1f) }
    var dragPx by remember { mutableFloatStateOf(0f) }
    var dragging by remember { mutableStateOf(false) }
    var crossed by remember { mutableStateOf(false) }
    val modeTabCount = s.modeTabCount(tab.incognito)
    val canSwipe = s.swipeLinkTabSwitch && modeTabCount > 1
    val cardGapPx = 10f * density          // gap between link cards in the pill
    val pageGapPx = PageCardGap.value * density   // gap between page cards (matches PageCard)

    /** v = pill offset in px. Pill and page share one progress so they move as a pair. */
    fun setDrag(v: Float) {
        dragPx = v
        val f = v / (pillW + cardGapPx)
        s.pageDrag = f * (pageW + pageGapPx)
    }

    /** Gained distance after which letting go switches tab. Deliberately tiny. */
    fun commitDistance() = minOf((pillW + cardGapPx) * 0.10f, 20f * density)

    fun startDrag() {
        settle[0]?.cancel()
        dragging = true
        crossed = false
    }

    fun dragBy(amount: Float) {
        val travel = pillW + cardGapPx
        // 1.8x gain: a short thumb movement already carries the card most of the way.
        var v = dragPx + amount * 1.8f
        // Circular carousel: carrying a card all the way over lands that tab and the finger keeps
        // going into the next one, and after the last tab comes the first again.
        var hops = 0
        val modeCount = s.modeTabCount(tab.incognito)
        while (abs(v) >= travel && modeCount > 1 && hops < modeCount) {
            val sign = if (v > 0f) 1f else -1f
            if (sign > 0f) s.switchToPrevTab() else s.switchToNextTab()
            v -= sign * travel
            hops++
            performTap(view)
        }
        setDrag(v.coerceIn(-travel, travel))
        val now = abs(dragPx) > commitDistance()
        if (now != crossed) { crossed = now; if (hops == 0) performThreshold(view) }
    }

    fun finishDrag(vx: Float, allowCommit: Boolean) {
        val v = dragPx
        val travel = pillW + cardGapPx
        val sign = if (v > 0f) 1f else -1f
        val flick = abs(vx) > 150f * density && vx * sign > 0f && abs(v) > 4f * density
        val commit = allowCommit && (abs(v) > commitDistance() || flick)
        dragging = false
        settle[0] = scope.launch {
            if (commit) {
                animate(
                    v, sign * travel,
                    initialVelocity = if (vx * sign > 0f) vx else 0f,
                    animationSpec = spring(dampingRatio = 1f, stiffness = 700f)
                ) { x, _ -> setDrag(x) }
                // Same frame: tab switches and the offsets reset, so nothing blinks.
                if (sign > 0f) s.switchToPrevTab() else s.switchToNextTab()
                setDrag(0f)
            } else {
                animate(
                    v, 0f,
                    animationSpec = spring(dampingRatio = 0.78f, stiffness = 460f)
                ) { x, _ -> setDrag(if (v > 0f) x.coerceAtLeast(0f) else x.coerceAtMost(0f)) }
            }
        }
    }

    // Only the sign matters for composition; the offset itself is read in draw lambdas.
    val dragSign by remember { derivedStateOf { if (dragPx > 0f) 1 else if (dragPx < 0f) -1 else 0 } }
    val neighbor = if (dragSign != 0)
        s.adjacentModeTab(if (dragSign > 0) -1 else 1)
    else null

    Box(
        modifier
            .height(40.dp)
            .onSizeChanged { pillW = it.width.toFloat().coerceAtLeast(1f) }
    ) {
        Box(
            Modifier
                .fillMaxSize()
                .clip(Capsule)
                .pointerInput(canSwipe, modeTabCount, tab.incognito) {
                    if (!canSwipe) return@pointerInput
                    // Own gesture loop with a small slop (6dp instead of the default 8dp+)
                    // so the card starts following the finger almost immediately.
                    val slop = viewConfiguration.touchSlop * 1.15f
                    awaitEachGesture {
                        val down = awaitFirstDown(requireUnconsumed = false)
                        velocity.resetTracking()
                        velocity.addPosition(down.uptimeMillis, down.position)
                        var started = false
                        var accX = 0f
                        var accY = 0f
                        while (true) {
                            val event = awaitPointerEvent()
                            val ch = event.changes.firstOrNull { it.id == down.id }
                            if (ch == null) {
                                if (started) finishDrag(0f, false)
                                return@awaitEachGesture
                            }
                            if (ch.changedToUpIgnoreConsumed()) {
                                if (started) finishDrag(velocity.calculateVelocity().x, true)
                                return@awaitEachGesture
                            }
                            velocity.addPosition(ch.uptimeMillis, ch.position)
                            val dx = ch.position.x - ch.previousPosition.x
                            val dy = ch.position.y - ch.previousPosition.y
                            if (!started) {
                                if (ch.isConsumed) return@awaitEachGesture
                                accX += dx
                                accY += dy
                                if (abs(accX) > slop && abs(accX) > abs(accY) * 1.2f) {
                                    started = true
                                    startDrag()
                                    dragBy(accX)
                                    ch.consume()
                                } else if (abs(accY) > slop * 1.6f) {
                                    return@awaitEachGesture
                                }
                            } else {
                                ch.consume()
                                dragBy(dx)
                            }
                        }
                    }
                }
                .pointerInput(url, view) {
                    detectTapGestures(
                        // Like every other browser: tap = edit the address, link pre-selected.
                        onTap = {
                            performTap(view)
                            onEditing()
                        },
                        onLongPress = {
                            if (url.isNotBlank()) { performHold(view); s.copy(url) }
                        }
                    )
                },
            contentAlignment = Alignment.Center
        ) {
            // Each link is its own glass card; the next one replaces the current one.
            for (t in listOfNotNull(tab, neighbor).distinct()) {
                key(t.id) {
                    val isCurrent = t.id == tab.id
                    Box(
                        Modifier
                            .fillMaxSize()
                            .graphicsLayer {
                                val d = dragPx
                                val span = pillW + cardGapPx
                                val f = (abs(d) / span).coerceIn(0f, 1f)
                                val dir = if (d > 0f) 1f else -1f
                                // The pill keeps its exact shape: it only slides and fades.
                                translationX = if (isCurrent) d else d - dir * span
                                alpha = if (isCurrent) 1f - 0.45f * f else 0.55f + 0.45f * f
                            }
                            .glassTile(Capsule, 0.085f)
                    ) {
                        if (isCurrent) {
                            AddressDownloadFill(s = s)
                        }
                        PillContent(t, onSecurityTap = { if (!t.isHome) s.siteSecurityTab = t })
                    }
                }
            }
            AddressPageProgressLine(
                tab = tab,
                modifier = Modifier.align(Alignment.BottomCenter).padding(horizontal = 14.dp, vertical = 2.dp)
            )
        }
    }
}

/** Translucent filled capsule sweep inside AddressPill while a file download is actively running. */
@Composable
private fun AddressDownloadFill(s: BrowserState) {
    val dlProgress by remember(s) {
        derivedStateOf {
            val active = s.downloads.items.filter { it.status == DlStatus.RUNNING }
            if (active.isEmpty()) -1f
            else (active.sumOf { it.progress.coerceIn(0f, 1f).toDouble() } / active.size).toFloat().coerceIn(0.02f, 1f)
        }
    }
    if (dlProgress < 0f) return
    val animP by animateFloatAsState(
        targetValue = dlProgress,
        animationSpec = tween(durationMillis = 220),
        label = "addrDlFill"
    )
    val accent = LocalGlassStyle.current.accent
    val dark = LocalPalette.current.dark
    Box(
        Modifier
            .fillMaxSize()
            .clip(Capsule)
            .drawBehind {
                val fw = (size.width * animP.coerceIn(0f, 1f)).coerceAtLeast(0f)
                if (fw > 1f) {
                    drawRect(
                        brush = Brush.horizontalGradient(
                            0f to accent.copy(alpha = if (dark) 0.24f else 0.16f),
                            0.85f to accent.copy(alpha = if (dark) 0.36f else 0.26f),
                            1f to accent.copy(alpha = if (dark) 0.50f else 0.36f),
                            endX = fw
                        ),
                        size = Size(fw, size.height)
                    )
                    val edgeW = 2.dp.toPx()
                    drawRect(
                        color = accent.copy(alpha = if (dark) 0.72f else 0.58f),
                        topLeft = Offset((fw - edgeW).coerceAtLeast(0f), 0f),
                        size = Size(edgeW, size.height)
                    )
                }
            }
    )
}

/** Crisp thin bottom line strictly for webpage loading progress (distinct from filled download progress). */
@Composable
private fun AddressPageProgressLine(tab: Tab, modifier: Modifier = Modifier) {
    val p = tab.progress.coerceIn(0f, 1f)
    if (!tab.isHome && p < 0.999f) {
        GlassProgressBar(p, modifier, height = 1.5.dp)
    }
}

@Composable
private fun PillContent(tab: Tab, onSecurityTap: () -> Unit = {}) {
    val view = LocalView.current
    val loading = tab.progress < 0.999f
    val isHttps = tab.url.startsWith("https://", true)
    Row(
        Modifier.fillMaxSize().padding(start = if (tab.isHome) 12.dp else 6.dp, end = 4.dp),
        verticalAlignment = Alignment.CenterVertically
    ) {
        if (tab.isHome) {
            SafariGlyph(SafariGlyph.Search, size = 15.dp, tint = TextSecondary)
            Spacer(Modifier.width(7.dp))
        } else {
            // Tapping the website's left logo/favicon opens the Site Security & Permissions menu
            Box(
                Modifier
                    .size(30.dp)
                    .pointerInput(tab.id, tab.url) {
                        detectTapGestures(onTap = {
                            performTap(view)
                            onSecurityTap()
                        })
                    },
                contentAlignment = Alignment.Center
            ) {
                SiteBadge(hostOf(tab.url), 19.dp, bitmap = tab.favicon)
            }
            Spacer(Modifier.width(4.dp))
        }
        val pillDisplay = if (tab.isHome) "Search or enter website" else prettyUrl(tab.url)
        Text(
            pillDisplay,
            color = if (tab.isHome) TextSecondary else TextPrimary,
            fontSize = 13.5.sp,
            fontWeight = if (tab.isHome) FontWeight.Normal else FontWeight.Medium,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
            modifier = Modifier.weight(1f)
        )
        if (!tab.isHome) {
            // Passive status badge: tapping on the lock falls through to the AddressPill and opens the link editor
            Box(
                Modifier.size(24.dp),
                contentAlignment = Alignment.Center
            ) {
                if (isHttps) {
                    SafariGlyph(SafariGlyph.Lock, size = 12.dp, tint = GoodText)
                } else {
                    Icon(AppleIcons.ErrorOutline, "Connection info", tint = BadText, modifier = Modifier.size(14.dp))
                }
            }
            // Reload — turns into stop while the page is loading, like every browser.
            Box(
                Modifier
                    .padding(start = 2.dp)
                    .size(32.dp)
                    .pointerInput(tab.id, loading) {
                        detectTapGestures(onTap = {
                            performTap(view)
                            if (loading) tab.web?.stopLoading()
                            else {
                                tab.error = null
                                tab.web?.reload()
                            }
                        })
                    },
                contentAlignment = Alignment.Center
            ) {
                Icon(
                    if (loading) AppleIcons.Close else AppleIcons.Refresh,
                    if (loading) "Stop loading" else "Reload",
                    tint = TextPrimary,
                    modifier = Modifier.size(17.5.dp)
                )
            }
        }
    }
}

// ── Three-dot fluid drawer ───────────────────────────────────────────────────

fun menuActionIcon(action: MenuAction): ImageVector = when (action) {
    MenuAction.DOWNLOADS -> AppleIcons.Download
    MenuAction.TABS -> AppleIcons.Tabs
    MenuAction.NEW_TAB -> AppleIcons.Add
    MenuAction.PRIVATE -> AppleIcons.Incognito
    MenuAction.BOOKMARK -> AppleIcons.Bookmark
    MenuAction.HISTORY -> AppleIcons.History
    MenuAction.SHARE -> AppleIcons.Share
    MenuAction.FIND -> AppleIcons.Search
    MenuAction.HOME -> AppleIcons.Home
    MenuAction.DESKTOP -> AppleIcons.DesktopWindows
    MenuAction.DARKSITE -> AppleIcons.DarkMode
    MenuAction.READER -> AppleIcons.Article
    MenuAction.TTS -> AppleIcons.Audiotrack
    MenuAction.PASSWORDS -> AppleIcons.Lock
    MenuAction.PRINT -> AppleIcons.Doc
    MenuAction.SPLIT -> AppleIcons.FitScreen
    MenuAction.ADD_HOME -> AppleIcons.AddHome
    MenuAction.SCREENSHOT -> AppleIcons.Screenshot
    MenuAction.SETTINGS -> AppleIcons.Settings
}

@Composable
private fun BrowserMenu(
    visible: Boolean,
    s: BrowserState,
    tab: Tab,
    onDismiss: () -> Unit,
    onPanel: (Panel) -> Unit,
    onFind: () -> Unit
) {
    val scroll = rememberScrollState()
    val atTop = s.barTop
    val pinned = s.menuPinned.mapNotNull { MenuAction.byId(it) }
    val dismiss = onDismiss

    // Single shared wave Animatable for all menu rows (1 animator total instead of 30+ simultaneous animators!)
    val wave = remember { Animatable(if (PerfTier.low) 1f else 0f) }
    LaunchedEffect(visible) {
        if (visible) {
            if (PerfTier.low) {
                wave.snapTo(1f)
            } else {
                wave.snapTo(0f)
                wave.animateTo(1f, tween(210, easing = androidx.compose.animation.core.FastOutSlowInEasing))
            }
        }
    }

    LiquidFloatingWindow(
        visible = visible,
        onDismiss = dismiss,
        fromTop = atTop,
        anchorOffset = toolbarFootprint(s.toolbarRows, s.compactUi) + 10.dp
    ) {
        Column(
            Modifier
                .fillMaxWidth()
                .weight(1f, fill = false)
                .verticalScroll(scroll),
            verticalArrangement = Arrangement.spacedBy(2.dp)
        ) {
            pinned.forEachIndexed { idx, action ->
                key(action.id) {
                    Column(
                        Modifier.graphicsLayer {
                            val p = wave.value
                            if (p < 0.999f) {
                                val slot = ((p * 1.45f) - (idx.coerceAtMost(8) * 0.045f)).coerceIn(0f, 1f)
                                val ease = 1f - (1f - slot) * (1f - slot)
                                alpha = ease
                                translationX = (1f - ease) * 10.dp.toPx()
                            }
                        }
                    ) {
                        MenuRow(
                            icon = menuActionIcon(action),
                            label = actionLabel(s, tab, action),
                            subtitle = null,
                            value = actionValue(s, action),
                            active = actionActive(s, tab, action),
                            accent = true,
                            onClick = { if (visible) performMenuAction(s, tab, action, dismiss, onPanel, onFind) }
                        )
                        if (idx == 2 && pinned.size > 3) {
                            Box(
                                Modifier
                                    .padding(horizontal = 10.dp, vertical = 2.dp)
                                    .fillMaxWidth()
                                    .height(0.5.dp)
                                    .background(Separator)
                            )
                        }
                    }
                }
            }

            if (pinned.isEmpty()) {
                Text(
                    "No actions selected yet.", color = TextTertiary, fontSize = 11.sp,
                    modifier = Modifier.padding(horizontal = 7.dp, vertical = 6.dp)
                )
            }
        }
    }
}

@Composable
private fun MenuRow(
    icon: ImageVector,
    label: String,
    subtitle: String? = null,
    value: String? = null,
    active: Boolean = false,
    accent: Boolean = false,
    onClick: () -> Unit
) {
    val style = LocalGlassStyle.current
    val dark = LocalPalette.current.dark
    val solidAccent = active || accent
    val iconTint = if (solidAccent) Color.White else TextPrimary
    val rowShape = RoundedCornerShape(14.dp)
    Row(
        Modifier
            .fillMaxWidth()
            .clip(rowShape)
            .then(if (active) Modifier.background(style.accent.copy(alpha = if (dark) 0.20f else 0.12f), rowShape) else Modifier)
            .clickableHaptic(onClick = onClick)
            .padding(horizontal = 7.dp, vertical = 6.dp),
        verticalAlignment = Alignment.CenterVertically
    ) {
        Box(
            Modifier
                .size(32.dp)
                .clip(CircleShape)
                .then(
                    if (solidAccent) Modifier.background(style.accent, CircleShape)
                    else Modifier.glassTile(CircleShape, 0.12f, Color.White)
                ),
            contentAlignment = Alignment.Center
        ) {
            Icon(
                icon, null,
                tint = iconTint,
                modifier = Modifier.size(17.dp)
            )
        }
        Spacer(Modifier.width(11.dp))
        Column(Modifier.weight(1f)) {
            Text(
                label, color = TextPrimary, fontSize = 14.sp,
                fontWeight = if (active) FontWeight.SemiBold else FontWeight.Medium,
                maxLines = 1, overflow = TextOverflow.Ellipsis
            )
            if (subtitle != null) {
                Text(subtitle, color = TextSecondary, fontSize = 10.5.sp, maxLines = 1)
            }
        }
        if (value != null) {
            Spacer(Modifier.width(6.dp))
            Box(
                Modifier
                    .clip(Capsule)
                    .background(
                        if (active) style.accent else (if (dark) Color.White.copy(alpha = 0.15f) else Color.Black.copy(alpha = 0.09f)),
                        Capsule
                    )
                    .padding(horizontal = 7.5.dp, vertical = 2.5.dp)
            ) {
                Text(
                    value,
                    color = if (active) Color.White else TextPrimary,
                    fontSize = 11.sp, fontWeight = FontWeight.SemiBold, maxLines = 1
                )
            }
        }
    }
}

@Composable
private fun actionLabel(s: BrowserState, tab: Tab, action: MenuAction): String = when (action) {
    MenuAction.BOOKMARK -> if (s.isBookmarked(tab.url, tab.incognito)) "Remove bookmark" else "Add bookmark"
    MenuAction.DARKSITE -> if (s.darkOnFor(tab.url)) "Dark mode · on" else "Dark mode · off"
    MenuAction.TTS -> if (s.tts.active) "Stop reading" else "Read aloud"
    else -> action.label
}

private fun actionValue(s: BrowserState, action: MenuAction): String? = when (action) {
    MenuAction.DOWNLOADS -> s.downloads.items.count { it.status == DlStatus.RUNNING }
        .takeIf { it > 0 }?.toString()
    MenuAction.TABS -> s.modeTabCount(s.tabs.getOrNull(s.current)?.incognito == true).coerceAtLeast(1).toString()
    MenuAction.DESKTOP -> if (s.desktopOnFor(s.tabs.getOrNull(s.current)?.url)) "On" else "Off"
    MenuAction.SPLIT -> if (s.splitActive) "On" else null
    else -> null
}

private fun actionActive(s: BrowserState, tab: Tab, action: MenuAction): Boolean = when (action) {
    MenuAction.DESKTOP -> s.desktopOnFor(tab.url)
    MenuAction.DARKSITE -> s.darkOnFor(tab.url)
    MenuAction.BOOKMARK -> s.isBookmarked(tab.url, tab.incognito)
    MenuAction.TTS -> s.tts.active
    MenuAction.SPLIT -> s.splitActive
    else -> false
}

private fun performMenuAction(
    s: BrowserState,
    tab: Tab,
    action: MenuAction,
    dismiss: () -> Unit,
    onPanel: (Panel) -> Unit,
    onFind: () -> Unit
) {
    when (action) {
        MenuAction.DOWNLOADS -> onPanel(Panel.Downloads)
        MenuAction.TABS -> onPanel(Panel.Tabs)
        MenuAction.NEW_TAB -> { dismiss(); s.openUserNewTab(false) }
        MenuAction.PRIVATE -> { dismiss(); s.requirePrivate { s.openUserNewTab(true) } }
        MenuAction.BOOKMARK -> { if (!tab.isHome) s.toggleBookmark(tab) }
        MenuAction.HISTORY -> onPanel(Panel.History)
        MenuAction.SHARE -> { if (!tab.isHome) s.share(tab.url); dismiss() }
        MenuAction.FIND -> onFind()
        MenuAction.HOME -> {
            s.goHome(tab)
            dismiss()
        }
        MenuAction.DESKTOP -> { dismiss(); s.toggleDesktopForSite(tab) }
        MenuAction.DARKSITE -> { dismiss(); if (!tab.isHome) s.toggleDarkForSite(tab) }
        MenuAction.READER -> { dismiss(); s.readerMode(tab) }
        MenuAction.TTS -> { dismiss(); s.readAloud(tab) }
        MenuAction.PASSWORDS -> { s.settingsTab = 19; onPanel(Panel.Settings) }
        MenuAction.PRINT -> { dismiss(); s.printOrExportPdf(tab) }
        MenuAction.SPLIT -> { dismiss(); if (s.splitActive) s.closeSplitScreen() else s.openSplitScreen() }
        MenuAction.ADD_HOME -> { dismiss(); s.addToHomeScreen(tab) }
        MenuAction.SCREENSHOT -> {
            dismiss()
            s.captureScreenshot(tab)
        }
        MenuAction.SETTINGS -> onPanel(Panel.Settings)
    }
}

// ── Find bar ─────────────────────────────────────────────────────────────────

@Composable
private fun FindBar(
    s: BrowserState,
    tab: Tab,
    query: String,
    onQuery: (String) -> Unit,
    onClose: () -> Unit
) {
    val fbView = LocalView.current
    androidx.compose.runtime.DisposableEffect(Unit) {
        Haptics.fire(fbView, Hx.WINDOW_OPEN)
        onDispose { Haptics.fire(fbView, Hx.WINDOW_CLOSE) }
    }
    GlassLiveWindowLease(active = true)
    // Spring entrance: the find bar glass pill slides down from above.
    val enter = remember { Animatable(0f) }
    LaunchedEffect(Unit) {
        enter.animateTo(1f, spring(dampingRatio = 0.80f, stiffness = 460f))
    }
    Box(
        Modifier
            .fillMaxWidth()
            .statusBarsPadding()
            .padding(top = if (s.barTop) toolbarFootprint(s.toolbarRows, s.compactUi) + 16.dp else 6.dp, start = 12.dp, end = 12.dp)
            .graphicsLayer {
                alpha = enter.value.coerceIn(0f, 1f)
                translationY = -16.dp.toPx() * (1f - enter.value)
                val sc = 0.97f + 0.03f * enter.value
                scaleX = sc; scaleY = sc
                transformOrigin = androidx.compose.ui.graphics.TransformOrigin(0.5f, 0f)
            },
        contentAlignment = Alignment.TopCenter
    ) {
        Row(
            Modifier
                .fillMaxWidth()
                .liquidWindowDrag(
                    maxPullDp = 40.dp,
                    dismissDir = LiquidDismissDir.UP,
                    dismissThresholdDp = 54.dp,
                    onDismiss = onClose
                )
                .liquidGlass(Capsule, 1.14f, reactive = false, blurProgress = { 1f })
                .padding(horizontal = 8.dp, vertical = 4.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            Icon(AppleIcons.Search, null, tint = TextSecondary, modifier = Modifier.padding(start = 8.dp).size(17.dp))
            BasicTextField(
                value = query,
                onValueChange = onQuery,
                singleLine = true,
                textStyle = TextStyle(color = TextPrimary, fontSize = 14.5.sp, fontWeight = FontWeight.Medium),
                cursorBrush = SolidColor(LocalGlassStyle.current.accent),
                keyboardOptions = KeyboardOptions(imeAction = ImeAction.Search),
                keyboardActions = KeyboardActions(onSearch = { s.findNext(tab, true) }),
                modifier = Modifier.weight(1f).padding(horizontal = 10.dp),
                decorationBox = { inner ->
                    Box {
                        if (query.isEmpty()) Text("Find in page", color = TextTertiary, fontSize = 14.5.sp)
                        inner()
                    }
                }
            )
            if (tab.findTotal > 0) {
                Box(
                    Modifier
                        .clip(Capsule)
                        .background(LocalGlassStyle.current.accent.copy(alpha = 0.16f), Capsule)
                        .padding(horizontal = 8.dp, vertical = 3.dp)
                ) {
                    Text(
                        "${tab.findCurrent}/${tab.findTotal}",
                        color = LocalGlassStyle.current.accent, fontSize = 11.5.sp, fontWeight = FontWeight.SemiBold
                    )
                }
            }
            Spacer(Modifier.width(6.dp))
            SafariButton(
                SafariGlyph.Back, "Previous match",
                { s.findNext(tab, false) }, size = 30.dp, glyphSize = 14.dp
            )
            SafariButton(
                SafariGlyph.Forward, "Next match",
                { s.findNext(tab, true) }, size = 30.dp, glyphSize = 14.dp
            )
            SafariButton(
                SafariGlyph.Close, "Close find",
                onClose, size = 30.dp, glyphSize = 14.dp
            )
        }
    }
}

// ── Home page (Unified Bookmarks, Frequently Visited & Recent History) ───────

private data class FrequentSite(val host: String, val title: String, val url: String, val visits: Int)

private val SEARCH_ENGINE_HOSTS: Set<String> by lazy {
    buildSet {
        ENGINES.forEach { e ->
            val eh = hostOf(e.url).lowercase().removePrefix("www.").removePrefix("m.")
            if (eh.isNotBlank()) add(eh)
        }
        addAll(
            listOf(
                "google.com", "google.co.in", "google.co.uk", "google.de", "google.fr", "google.ca", "google.com.au",
                "duckduckgo.com", "ddg.gg", "bing.com", "search.brave.com", "startpage.com",
                "ecosia.org", "search.yahoo.com", "yahoo.com", "qwant.com",
                "yandex.com", "yandex.ru", "ya.ru", "baidu.com", "ask.com", "kagi.com", "search.aol.com"
            )
        )
    }
}

/** Excludes search engines from Frequently Visited while still allowing web apps like docs.google.com or play.google.com. */
private fun isSearchEngineFrequentHost(host: String): Boolean {
    val h = host.lowercase().removePrefix("www.").removePrefix("m.").trim('.')
    if (h.isEmpty()) return true
    if (h in SEARCH_ENGINE_HOSTS) return true
    if (h.startsWith("google.") && h.length <= 15) return true
    if (h.endsWith(".duckduckgo.com") || h.endsWith(".bing.com") || h.endsWith(".startpage.com") ||
        h.endsWith(".ecosia.org") || h.endsWith(".search.yahoo.com") || h.endsWith(".qwant.com")
    ) return true
    return false
}

/** Crisp iOS-style circular minus (`−`) badge used across the Start Page while shaking. */
@Composable
private fun JiggleMinusBadge(
    contentDesc: String,
    onClick: () -> Unit,
    modifier: Modifier = Modifier
) {
    Box(
        modifier
            .size(21.dp)
            .clip(CircleShape)
            .background(Color(0xFFE53935), CircleShape)
            .border(1.2.dp, Color.White.copy(alpha = 0.88f), CircleShape)
            .clickableHaptic(kind = Hx.WARN, onClick = onClick),
        contentAlignment = Alignment.Center
    ) {
        Icon(AppleIcons.Remove, contentDesc, tint = Color.White, modifier = Modifier.size(12.dp))
    }
}

/**
 * Daybreak Date + 4-layer Liquid Glass Clock:
 *  - Respects the phone's 24-hour / 12-hour setting automatically (`DateFormat.is24HourFormat`).
 *  - Tight, zero-font-padding gap between Date and Time.
 *  - Date and Time shake independently in jiggle mode with individual `−` remove badges.
 *  - Updates once per minute cleanly (0% idle CPU/GPU between ticks).
 */
@Composable
private fun DaybreakClockHeader(
    showDate: Boolean,
    showClock: Boolean,
    hasWallpaper: Boolean,
    compact: Boolean,
    jiggleMode: Boolean,
    jiggleWave: androidx.compose.runtime.State<Float>?,
    onEnterJiggle: () -> Unit,
    onRemoveDate: () -> Unit,
    onRemoveClock: () -> Unit
) {
    val ctx = LocalContext.current
    val dark = LocalPalette.current.dark
    val darkLook = dark || hasWallpaper
    val is24h = android.text.format.DateFormat.is24HourFormat(ctx)
    var nowMs by remember { mutableLongStateOf(System.currentTimeMillis()) }
    LaunchedEffect(Unit) {
        while (true) {
            val now = System.currentTimeMillis()
            nowMs = now
            val wait = (60_000L - (now % 60_000L) + 60L).coerceIn(250L, 60_100L)
            delay(wait)
        }
    }
    val locale = java.util.Locale.getDefault()
    val dateFmt = remember(locale) { java.text.SimpleDateFormat("EEEE d MMMM", locale) }
    val timeFmt = remember(is24h, locale) {
        java.text.SimpleDateFormat(if (is24h) "HH:mm" else "h:mm", locale)
    }
    val minuteTick = nowMs / 60_000L
    val dateText = remember(minuteTick, locale) { dateFmt.format(java.util.Date(nowMs)) }
    val timeText = remember(minuteTick, is24h, locale) { timeFmt.format(java.util.Date(nowMs)) }

    val fontSize = if (compact) 76.sp else 90.sp
    val dateColor = if (hasWallpaper) Color.White.copy(alpha = 0.86f) else TextSecondary

    val fillBrush = remember(darkLook) {
        if (darkLook) {
            Brush.verticalGradient(
                0f to Color.White.copy(alpha = 0.94f),
                0.55f to Color(0xFFCEDBFF).copy(alpha = 0.60f),
                1f to Color(0xFF8CA0FF).copy(alpha = 0.38f)
            )
        } else {
            // Crisp translucent cool-indigo glass in Light mode so digits shine clearly over bright pastel glows
            Brush.verticalGradient(
                0f to Color(0xFF2B3863).copy(alpha = 0.84f),
                0.46f to Color(0xFF42548E).copy(alpha = 0.74f),
                1f to Color(0xFF5D6FA8).copy(alpha = 0.58f)
            )
        }
    }
    val glowShadowColor = if (darkLook) Color.Black.copy(alpha = 0.44f) else Color(0xFF3A4E94).copy(alpha = 0.16f)
    val depthSliverColor = if (darkLook) Color(0xFF1C2A6E).copy(alpha = 0.54f) else Color.White.copy(alpha = 0.82f)
    val rimColor = Color.White.copy(alpha = if (darkLook) 0.36f else 0.52f)
    val noPadPlatform = remember {
        @Suppress("DEPRECATION")
        androidx.compose.ui.text.PlatformTextStyle(includeFontPadding = false)
    }
    val baseStyle = TextStyle(
        fontSize = fontSize,
        lineHeight = fontSize * 0.94f,
        fontWeight = FontWeight.ExtraBold,
        letterSpacing = (-2.2).sp,
        fontFeatureSettings = "tnum",
        platformStyle = noPadPlatform
    )

    Column(
        modifier = Modifier.fillMaxWidth(),
        horizontalAlignment = Alignment.CenterHorizontally
    ) {
        if (showDate) {
            Box(
                modifier = Modifier
                    .graphicsLayer {
                        if (jiggleMode) {
                            val w = jiggleWave?.value ?: 0f
                            rotationZ = w * 1.95f
                            translationY = -abs(w) * 0.9.dp.toPx()
                        }
                    }
                    .then(
                        if (!jiggleMode) Modifier.pointerInput(Unit) {
                            detectTapGestures(onLongPress = { onEnterJiggle() })
                        } else Modifier
                    )
                    .padding(horizontal = 14.dp, vertical = 4.dp),
                contentAlignment = Alignment.Center
            ) {
                Text(
                    text = dateText,
                    style = TextStyle(
                        color = dateColor,
                        fontSize = if (compact) 15.5.sp else 17.5.sp,
                        fontWeight = FontWeight.SemiBold,
                        letterSpacing = 0.1.sp,
                        platformStyle = noPadPlatform
                    ),
                    maxLines = 1
                )
                if (jiggleMode) {
                    JiggleMinusBadge(
                        contentDesc = "Remove date",
                        onClick = onRemoveDate,
                        modifier = Modifier.align(Alignment.TopEnd).offset(x = 12.dp, y = (-6).dp)
                    )
                }
            }
        }
        if (showClock) {
            Box(
                modifier = Modifier
                    .offset(y = if (showDate) (-6).dp else 0.dp)
                    .graphicsLayer {
                        if (jiggleMode) {
                            val w = jiggleWave?.value ?: 0f
                            rotationZ = -w * 1.65f
                            translationY = -abs(w) * 1.0.dp.toPx()
                        }
                    }
                    .then(
                        if (!jiggleMode) Modifier.pointerInput(Unit) {
                            detectTapGestures(onLongPress = { onEnterJiggle() })
                        } else Modifier
                    )
                    .padding(horizontal = 14.dp, vertical = 2.dp),
                contentAlignment = Alignment.Center
            ) {
                if (!PerfTier.low) {
                    // Layer 1: Soft tinted ambient drop shadow beneath (skipped on low-end GPUs to avoid blur pass)
                    Text(
                        text = timeText,
                        style = baseStyle.copy(
                            color = Color.Transparent,
                            shadow = androidx.compose.ui.graphics.Shadow(
                                color = glowShadowColor,
                                offset = Offset(0f, if (darkLook) 10f else 8f),
                                blurRadius = if (darkLook) 24f else 18f
                            )
                        ),
                        maxLines = 1
                    )
                }
                // Layer 2: Subtle bevel highlight / depth sliver
                Text(
                    text = timeText,
                    style = baseStyle.copy(color = depthSliverColor),
                    modifier = Modifier.offset(
                        x = if (darkLook) 1.2.dp else 0.dp,
                        y = if (darkLook) 1.6.dp else 1.2.dp
                    ),
                    maxLines = 1
                )
                // Layer 3: Translucent gradient liquid glass fill
                Text(
                    text = timeText,
                    style = baseStyle.copy(brush = fillBrush),
                    maxLines = 1
                )
                if (!PerfTier.low) {
                    // Layer 4: Delicate inner-glass specular rim
                    Text(
                        text = timeText,
                        style = baseStyle.copy(
                            color = rimColor,
                            drawStyle = androidx.compose.ui.graphics.drawscope.Stroke(width = if (darkLook) 1.4f else 1.1f)
                        ),
                        modifier = Modifier.offset(x = (-0.4).dp, y = (-0.4).dp),
                        maxLines = 1
                    )
                }
                if (jiggleMode) {
                    JiggleMinusBadge(
                        contentDesc = "Remove clock",
                        onClick = onRemoveClock,
                        modifier = Modifier.align(Alignment.TopEnd).offset(x = 6.dp, y = 2.dp)
                    )
                }
            }
        }
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun HomePage(
    s: BrowserState,
    tab: Tab,
    onSearch: () -> Unit,
    onPanel: (Panel) -> Unit,
    onMenu: () -> Unit
) {
    val style = LocalGlassStyle.current
    val scroll = rememberScrollState()
    val homeScrolled by remember { derivedStateOf { scroll.value > 10 } }
    val enterAnim = remember(tab.id) { Animatable(if (PerfTier.low) 1f else 0f) }
    LaunchedEffect(tab.id) {
        if (enterAnim.value < 1f) {
            enterAnim.animateTo(1f, spring(dampingRatio = 0.84f, stiffness = 440f))
        }
    }
    @Suppress("UNUSED_EXPRESSION")
    onSearch
    @Suppress("UNUSED_EXPRESSION")
    onMenu
    val homeCtx = LocalContext.current
    val isPriv = tab.incognito
    val activeBookmarks = if (isPriv) s.privateBookmarks else s.bookmarks
    val isWideScreen = LocalConfiguration.current.screenWidthDp >= 600
    val bmCols = if (isWideScreen) 6 else 4
    val compact = s.compactUi
    val hasWallpaper = remember(StartWallpaper.version) { StartWallpaper.hasWallpaper(homeCtx) }
    val primaryInk = if (hasWallpaper) Color.White else TextPrimary
    val secondaryInk = if (hasWallpaper) Color.White.copy(alpha = 0.78f) else TextSecondary

    val frequentSites by remember(isPriv, isWideScreen) {
        derivedStateOf {
            if (isPriv || !s.showHomeFrequent || s.history.isEmpty()) emptyList()
            else {
                val weekCutoffMs = System.currentTimeMillis() - 7L * 24L * 60L * 60L * 1000L
                val counts = HashMap<String, Int>(24)
                val latestByHost = HashMap<String, HistoryEntry>(24)
                for (entry in s.history) {
                    if (entry.time < weekCutoffMs) continue
                    val u = entry.url
                    if (!u.startsWith("http://", true) && !u.startsWith("https://", true)) continue
                    val h = hostOf(u).lowercase().removePrefix("www.")
                    if (h.isBlank() || isSearchEngineFrequentHost(h)) continue
                    counts[h] = (counts[h] ?: 0) + 1
                    val prev = latestByHost[h]
                    if (prev == null || entry.time > prev.time) latestByHost[h] = entry
                }
                if (counts.isEmpty()) emptyList()
                else counts.entries
                    .sortedWith(
                        compareByDescending<Map.Entry<String, Int>> { it.value }
                            .thenByDescending { latestByHost[it.key]?.time ?: 0L }
                    )
                    .take(if (isWideScreen) 6 else 4)
                    .mapNotNull { (h, cnt) ->
                        val latest = latestByHost[h] ?: return@mapNotNull null
                        FrequentSite(
                            host = h,
                            title = latest.title.ifBlank { h },
                            url = latest.url,
                            visits = cnt
                        )
                    }
            }
        }
    }

    val homeView = LocalView.current
    var jiggleMode by remember(tab.id, isPriv) { mutableStateOf(false) }
    var draggingUrl by remember(tab.id, isPriv) { mutableStateOf<String?>(null) }
    var dragGhostCenterRoot by remember { mutableStateOf(Offset.Zero) }
    var homeRootOrigin by remember { mutableStateOf(Offset.Zero) }
    var bmGridOrigin by remember { mutableStateOf(Offset.Zero) }
    val bmSlotRects = remember(tab.id, isPriv) { HashMap<String, Rect>() }
    val nonEmptyRects = remember(tab.id, isPriv) { HashMap<String, Rect>() }

    val hasAnyStartItem = s.showHomeDate || s.showHomeClock ||
        (s.showHomeSites && activeBookmarks.isNotEmpty()) ||
        (!isPriv && s.showHomeFrequent && frequentSites.isNotEmpty()) ||
        (!isPriv && s.showRecent && s.history.isNotEmpty())

    LaunchedEffect(activeBookmarks.toList(), s.showHomeSites, hasAnyStartItem) {
        val liveUrls = activeBookmarks.map { it.url }.toHashSet()
        bmSlotRects.keys.retainAll(liveUrls)
        if (!s.showHomeSites) bmSlotRects.clear()
        if (jiggleMode && !hasAnyStartItem) {
            jiggleMode = false
            draggingUrl = null
        }
    }
    LaunchedEffect(s.showHomeSites, s.showHomeFrequent, s.showRecent, frequentSites, s.history.size, isPriv, jiggleMode) {
        val validNonEmpty = HashSet<String>()
        if (s.showHomeSites && !jiggleMode) validNonEmpty.add("add_tile")
        if (!isPriv && s.showHomeFrequent) {
            frequentSites.forEach { validNonEmpty.add("freq_${it.host}") }
        }
        if (!isPriv && s.showRecent && s.history.isNotEmpty()) validNonEmpty.add("recent_strip")
        nonEmptyRects.keys.retainAll(validNonEmpty)
    }

    var editBookmarkTarget by remember(tab.id) { mutableStateOf<Bookmark?>(null) }
    var addingBookmark by remember(tab.id) { mutableStateOf(false) }
    var holdFrequent by remember(tab.id) { mutableStateOf<FrequentSite?>(null) }
    var holdHistory by remember(tab.id) { mutableStateOf<HistoryEntry?>(null) }
    var bmShowAll by remember(tab.id, isPriv) { mutableStateOf(false) }
    var rcShowAll by remember(tab.id, isPriv) { mutableStateOf(false) }

    // Shared iOS-style jiggle wave — allocated ONLY while rearranging so normal browsing has 0 animation cost!
    val jiggleWave = if (jiggleMode && !PerfTier.low) {
        rememberInfiniteTransition(label = "homeBmJiggle").animateFloat(
            initialValue = -1f,
            targetValue = 1f,
            animationSpec = infiniteRepeatable(
                animation = tween(durationMillis = 125, easing = FastOutSlowInEasing),
                repeatMode = RepeatMode.Reverse
            ),
            label = "homeBmWave"
        )
    } else null

    BackHandler(enabled = jiggleMode || editBookmarkTarget != null || addingBookmark || holdFrequent != null || holdHistory != null) {
        when {
            editBookmarkTarget != null -> editBookmarkTarget = null
            addingBookmark -> addingBookmark = false
            holdFrequent != null -> holdFrequent = null
            holdHistory != null -> holdHistory = null
            jiggleMode -> { jiggleMode = false; draggingUrl = null }
        }
    }

    Box(
        Modifier
            .fillMaxSize()
            .onGloballyPositioned { homeRootOrigin = it.positionInRoot() }
            .pointerInput(tab.id, isPriv, hasAnyStartItem, jiggleMode) {
                // Tap & hold on any empty space on Home Screen -> starts iOS-style shake & customize mode!
                detectTapGestures(
                    onTap = {
                        if (jiggleMode) {
                            performTap(homeView)
                            jiggleMode = false
                            draggingUrl = null
                        }
                    },
                    onLongPress = { localOffset ->
                        if (jiggleMode || !hasAnyStartItem) return@detectTapGestures
                        if (editBookmarkTarget != null || addingBookmark || holdFrequent != null || holdHistory != null) return@detectTapGestures
                        val pressRoot = homeRootOrigin + localOffset
                        val onBookmarkTile = bmSlotRects.values.any { r ->
                            pressRoot.x in r.left..r.right && pressRoot.y in r.top..r.bottom
                        }
                        val onOtherTile = nonEmptyRects.values.any { r ->
                            pressRoot.x in r.left..r.right && pressRoot.y in r.top..r.bottom
                        }
                        if (!onBookmarkTile && !onOtherTile) {
                            performHold(homeView)
                            jiggleMode = true
                        }
                    }
                )
            },
        contentAlignment = Alignment.TopCenter
    ) {
        StartWallpaperBackground()
        Column(
            Modifier
                .widthIn(max = 680.dp)
                .fillMaxSize()
                .graphicsLayer {
                    val p = enterAnim.value.coerceIn(0f, 1f)
                    if (p < 0.999f) {
                        alpha = p
                        translationY = (1f - p) * 14.dp.toPx()
                    }
                }
                .liquidOverscrollJelly()
                .verticalScroll(scroll, enabled = draggingUrl == null)
                .windowInsetsPadding(
                    WindowInsets.statusBars
                        .union(WindowInsets.navigationBars)
                        .union(WindowInsets.imeAnimationTarget)
                )
                .padding(horizontal = 18.dp)
                .padding(
                    top = if (s.barTop) toolbarFootprint(s.toolbarRows, s.compactUi) + 18.dp else 14.dp,
                    bottom = when {
                        s.barTop -> 32.dp
                        s.toolbarRows == 1 -> 158.dp
                        else -> 108.dp
                    }
                )
        ) {
            if (jiggleMode) {
                Row(
                    Modifier.fillMaxWidth().padding(bottom = 6.dp),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Text(
                        "Tap − to remove · drag bookmarks to reorder",
                        color = secondaryInk,
                        fontSize = 11.5.sp,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                        modifier = Modifier.weight(1f)
                    )
                    Spacer(Modifier.width(8.dp))
                    Box(
                        Modifier
                            .clip(Capsule)
                            .background(style.accent, Capsule)
                            .clickableHaptic(kind = Hx.TOGGLE_ON) {
                                jiggleMode = false
                                draggingUrl = null
                            }
                            .padding(horizontal = 13.dp, vertical = 5.dp)
                    ) {
                        Text("Done", color = Color.White, fontSize = 12.5.sp, fontWeight = FontWeight.Bold)
                    }
                }
            } else if (isPriv) {
                Box(Modifier.fillMaxWidth().padding(bottom = 6.dp), contentAlignment = Alignment.Center) {
                    Text(
                        "Private Browsing",
                        color = Color(0xFFBF5AF2),
                        fontSize = 12.sp,
                        fontWeight = FontWeight.SemiBold,
                        modifier = Modifier
                            .clip(Capsule)
                            .background(Color(0xFFBF5AF2).copy(alpha = 0.14f), Capsule)
                            .padding(horizontal = 12.dp, vertical = 4.dp)
                    )
                }
            }

            // ── Daybreak Date & Liquid Glass Clock (both independently shakeable & removable) ──
            if (s.showHomeDate || s.showHomeClock) {
                Spacer(Modifier.height(if (jiggleMode) 4.dp else 14.dp))
                DaybreakClockHeader(
                    showDate = s.showHomeDate,
                    showClock = s.showHomeClock,
                    hasWallpaper = hasWallpaper,
                    compact = compact,
                    jiggleMode = jiggleMode,
                    jiggleWave = jiggleWave,
                    onEnterJiggle = {
                        performHold(homeView)
                        jiggleMode = true
                    },
                    onRemoveDate = {
                        s.showHomeDate = false
                        s.save()
                        s.notify("Date hidden · Re-enable in Settings → Appearance")
                    },
                    onRemoveClock = {
                        s.showHomeClock = false
                        s.save()
                        s.notify("Clock hidden · Re-enable in Settings → Appearance")
                    }
                )
            }

            // ── Unified Customizable Bookmarks Grid (4-up squircles + See All + Hold Empty Space to Shake & Rearrange!) ──
            if (s.showHomeSites) {
                val bmLimit = if (isWideScreen) 12 else 8
                val allBm = activeBookmarks.toList()
                val showBmToggle = !jiggleMode && allBm.size > bmLimit
                val visibleBm = if (jiggleMode || bmShowAll || allBm.size <= bmLimit) allBm else allBm.take(bmLimit)
                Spacer(Modifier.height(if (s.showHomeDate || s.showHomeClock) 16.dp else 6.dp))
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Text(
                        if (isPriv) "Private bookmarks" else "Bookmarks",
                        color = primaryInk,
                        fontSize = 19.sp,
                        fontWeight = FontWeight.SemiBold,
                        letterSpacing = (-0.25).sp,
                        modifier = Modifier.weight(1f)
                    )
                    if (jiggleMode) {
                        JiggleMinusBadge(
                            contentDesc = "Hide Bookmarks",
                            onClick = {
                                s.showHomeSites = false
                                s.save()
                                s.notify("Bookmarks hidden · Re-enable in Settings → Appearance")
                            }
                        )
                    } else {
                        if (showBmToggle) {
                            Text(
                                if (bmShowAll) "Show Less" else "See All",
                                color = style.accent, fontSize = 14.sp, fontWeight = FontWeight.Medium,
                                modifier = Modifier.clip(Capsule).clickableHaptic(kind = Hx.TICK) {
                                    bmShowAll = !bmShowAll
                                }.padding(horizontal = 8.dp, vertical = 4.dp)
                            )
                        } else {
                            Text(
                                "Manage",
                                color = style.accent, fontSize = 14.sp, fontWeight = FontWeight.Medium,
                                modifier = Modifier.clip(Capsule).clickableHaptic {
                                    onPanel(Panel.Bookmarks)
                                }.padding(horizontal = 8.dp, vertical = 4.dp)
                            )
                        }
                    }
                }

                Spacer(Modifier.height(10.dp))

                val squircle = RoundedCornerShape(17.dp)
                val gridEntries: List<Bookmark?> = if (jiggleMode) visibleBm else (visibleBm + listOf(null))
                val latestBookmarks by rememberUpdatedState(allBm)
                val deleteBadgeHitPx = with(LocalDensity.current) { 26.dp.toPx() }

                // Grid-owned pointerInput while shaking so dragging across rows NEVER disposes or cancels the gesture!
                Column(
                    Modifier
                        .fillMaxWidth()
                        .onGloballyPositioned { bmGridOrigin = it.positionInRoot() }
                        .then(
                            if (jiggleMode) Modifier.pointerInput(isPriv, tab.id) {
                                val slop = viewConfiguration.touchSlop * 0.55f
                                awaitEachGesture {
                                    val down = awaitFirstDown(requireUnconsumed = false)
                                    val downRoot = bmGridOrigin + down.position
                                    var hitUrl: String? = null
                                    var hitRect: Rect? = null
                                    for ((u, r) in bmSlotRects) {
                                        if (downRoot.x in r.left..r.right && downRoot.y in r.top..r.bottom) {
                                            hitUrl = u
                                            hitRect = r
                                            break
                                        }
                                    }
                                    val targetUrl = hitUrl ?: return@awaitEachGesture
                                    val startRect = hitRect ?: return@awaitEachGesture
                                    if (downRoot.x >= startRect.right - deleteBadgeHitPx && downRoot.y <= startRect.top + deleteBadgeHitPx) {
                                        return@awaitEachGesture
                                    }

                                    var dragging = false
                                    var lastSwapAt = 0L
                                    val startCenter = startRect.center

                                    while (true) {
                                        val ev = awaitPointerEvent()
                                        val ch = ev.changes.firstOrNull { it.id == down.id }
                                        if (ch == null || !ch.pressed) {
                                            if (dragging) {
                                                draggingUrl = null
                                                performTap(homeView)
                                            }
                                            break
                                        }
                                        val curRoot = bmGridOrigin + ch.position
                                        val dx = curRoot.x - downRoot.x
                                        val dy = curRoot.y - downRoot.y
                                        if (!dragging) {
                                            if (abs(dx) > slop || abs(dy) > slop) {
                                                dragging = true
                                                draggingUrl = targetUrl
                                                dragGhostCenterRoot = startCenter + Offset(dx, dy)
                                                performDragStart(homeView)
                                                ch.consume()
                                            }
                                        } else {
                                            ch.consume()
                                            val ghostCenter = startCenter + Offset(dx, dy)
                                            dragGhostCenterRoot = ghostCenter
                                            val now = android.os.SystemClock.uptimeMillis()
                                            if (now - lastSwapAt >= 130L) {
                                                var overUrl: String? = null
                                                var bestDist = Float.MAX_VALUE
                                                for ((u, r) in bmSlotRects) {
                                                    if (ghostCenter.x in r.left..r.right && ghostCenter.y in r.top..r.bottom) {
                                                        val ddx = ghostCenter.x - r.center.x
                                                        val ddy = ghostCenter.y - r.center.y
                                                        val d2 = ddx * ddx + ddy * ddy
                                                        if (d2 < bestDist) {
                                                            bestDist = d2
                                                            overUrl = u
                                                        }
                                                    }
                                                }
                                                if (overUrl != null && overUrl != targetUrl) {
                                                    val snapshot = latestBookmarks
                                                    val fromIdx = snapshot.indexOfFirst { it.url == targetUrl }
                                                    val toIdx = snapshot.indexOfFirst { it.url == overUrl }
                                                    if (fromIdx >= 0 && toIdx >= 0 && fromIdx != toIdx) {
                                                        s.reorderBookmark(fromIdx, toIdx, isPriv)
                                                        Haptics.fire(homeView, Hx.TICK)
                                                        lastSwapAt = now
                                                    }
                                                }
                                            }
                                        }
                                    }
                                }
                            } else Modifier
                        )
                ) {
                    val tileIconSize = if (compact) 52.dp else 58.dp
                    gridEntries.chunked(bmCols).forEachIndexed { rowIdx, row ->
                        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                            row.forEachIndexed { colIdx, bm ->
                                if (bm != null) {
                                    val flatIdx = rowIdx * bmCols + colIdx
                                    val label = bm.title.ifBlank { hostOf(bm.url).removePrefix("www.") }
                                    val isBeingDragged = draggingUrl == bm.url
                                    val phaseDir = if (flatIdx % 2 == 0) 1f else -1f
                                    Box(
                                        Modifier
                                            .weight(1f)
                                            .onGloballyPositioned { c ->
                                                if (c.isAttached) {
                                                    val p = c.positionInRoot()
                                                    bmSlotRects[bm.url] = Rect(p.x, p.y, p.x + c.size.width, p.y + c.size.height)
                                                }
                                            }
                                            .graphicsLayer {
                                                if (isBeingDragged) {
                                                    alpha = 0.20f
                                                    scaleX = 0.92f
                                                    scaleY = 0.92f
                                                } else if (jiggleMode) {
                                                    val w = jiggleWave?.value ?: 0f
                                                    rotationZ = w * phaseDir * (2.35f + (flatIdx % 3) * 0.25f)
                                                    translationY = -abs(w) * 1.1.dp.toPx()
                                                }
                                            }
                                    ) {
                                        if (jiggleMode) {
                                            Column(
                                                Modifier.fillMaxWidth().padding(vertical = 5.dp),
                                                horizontalAlignment = Alignment.CenterHorizontally
                                            ) {
                                                Box(Modifier.size(tileIconSize + 6.dp), contentAlignment = Alignment.Center) {
                                                    Box(
                                                        Modifier
                                                            .size(tileIconSize)
                                                            .border(1.0.dp, style.accent.copy(alpha = 0.50f), RoundedCornerShape(tileIconSize * 0.26f)),
                                                        contentAlignment = Alignment.Center
                                                    ) { SiteBadge(hostOf(bm.url), tileIconSize, label) }
                                                    if (!isBeingDragged) {
                                                        JiggleMinusBadge(
                                                            contentDesc = "Remove bookmark",
                                                            onClick = {
                                                                bmSlotRects.remove(bm.url)
                                                                s.removeBookmark(bm, isPriv)
                                                                s.notify("Bookmark removed")
                                                            },
                                                            modifier = Modifier.align(Alignment.TopEnd)
                                                        )
                                                    }
                                                }
                                                Spacer(Modifier.height(5.dp))
                                                Text(
                                                    label, color = primaryInk, fontSize = 12.sp,
                                                    fontWeight = FontWeight.Medium,
                                                    maxLines = 1, overflow = TextOverflow.Ellipsis
                                                )
                                            }
                                        } else {
                                            GlowPress(
                                                onClick = { s.load(tab, bm.url) },
                                                onLongClick = { editBookmarkTarget = bm },
                                                shape = TileShape,
                                                modifier = Modifier.fillMaxWidth()
                                            ) {
                                                Column(
                                                    Modifier.fillMaxWidth().padding(vertical = 5.dp),
                                                    horizontalAlignment = Alignment.CenterHorizontally
                                                ) {
                                                    SiteBadge(hostOf(bm.url), tileIconSize, label)
                                                    Spacer(Modifier.height(7.dp))
                                                    Text(
                                                        label, color = primaryInk, fontSize = 12.sp,
                                                        fontWeight = FontWeight.Medium,
                                                        maxLines = 1, overflow = TextOverflow.Ellipsis
                                                    )
                                                }
                                            }
                                        }
                                    }
                                } else {
                                    GlowPress(
                                        onClick = { addingBookmark = true },
                                        shape = TileShape,
                                        modifier = Modifier
                                            .weight(1f)
                                            .onGloballyPositioned { c ->
                                                if (c.isAttached) {
                                                    val p = c.positionInRoot()
                                                    nonEmptyRects["add_tile"] = Rect(p.x, p.y, p.x + c.size.width, p.y + c.size.height)
                                                }
                                            }
                                    ) {
                                        Column(
                                            Modifier.fillMaxWidth().padding(vertical = 5.dp),
                                            horizontalAlignment = Alignment.CenterHorizontally
                                        ) {
                                            Box(
                                                Modifier
                                                    .size(tileIconSize)
                                                    .groupedSurface(squircle, reactive = false),
                                                contentAlignment = Alignment.Center
                                            ) {
                                                Icon(AppleIcons.Add, "Add bookmark", tint = style.accent, modifier = Modifier.size(24.dp))
                                            }
                                            Spacer(Modifier.height(7.dp))
                                            Text(
                                                "Add", color = secondaryInk, fontSize = 12.sp,
                                                fontWeight = FontWeight.Medium,
                                                maxLines = 1, overflow = TextOverflow.Ellipsis
                                            )
                                        }
                                    }
                                }
                            }
                            repeat(bmCols - row.size) { Spacer(Modifier.weight(1f)) }
                        }
                        Spacer(Modifier.height(10.dp))
                    }
                }
            }

            // ── Frequently Visited (Daybreak 2-up Frosted Glass Cards · Hold to Edit / Bookmark / Delete) ──
            if (!isPriv && s.showHomeFrequent && frequentSites.isNotEmpty()) {
                val freqCols = if (isWideScreen) 3 else 2
                Spacer(Modifier.height(18.dp))
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Text(
                        "Frequently visited",
                        color = primaryInk,
                        fontSize = 19.sp,
                        fontWeight = FontWeight.SemiBold,
                        letterSpacing = (-0.25).sp,
                        modifier = Modifier.weight(1f)
                    )
                    if (jiggleMode) {
                        JiggleMinusBadge(
                            contentDesc = "Hide Frequently visited",
                            onClick = {
                                s.showHomeFrequent = false
                                s.save()
                                s.notify("Frequently visited hidden · Re-enable in Settings → Appearance")
                            }
                        )
                    }
                }
                Spacer(Modifier.height(10.dp))
                val cardShape = RoundedCornerShape(20.dp)
                frequentSites.chunked(freqCols).forEachIndexed { fRowIdx, row ->
                    Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                        row.forEachIndexed { fColIdx, site ->
                            key(site.host) {
                                val cleanLabel = site.host.substringBefore('.').replaceFirstChar { it.uppercaseChar() }.ifBlank { site.host }
                                val visitText = "${site.visits} ${if (site.visits == 1) "visit" else "visits"}"
                                val fPhase = if ((fRowIdx * freqCols + fColIdx) % 2 == 0) 1f else -1f
                                Box(
                                    Modifier
                                        .weight(1f)
                                        .onGloballyPositioned { c ->
                                            if (c.isAttached) {
                                                val p = c.positionInRoot()
                                                nonEmptyRects["freq_${site.host}"] = Rect(p.x, p.y, p.x + c.size.width, p.y + c.size.height)
                                            }
                                        }
                                        .graphicsLayer {
                                            if (jiggleMode) {
                                                val w = jiggleWave?.value ?: 0f
                                                rotationZ = w * fPhase * 1.15f
                                            }
                                        }
                                ) {
                                    SwipeActionRow(
                                        enabled = (s.swipeDlRightDelete || s.swipeDlLeftShare) && !jiggleMode,
                                        deleteOn = s.swipeDlRightDelete,
                                        shareOn = s.swipeDlLeftShare,
                                        canShare = site.url.isNotBlank(),
                                        onDelete = {
                                            s.deleteHistoryForHost(site.host)
                                            s.notify("Removed $cleanLabel")
                                        },
                                        onShare = { s.share(site.url) },
                                        onShareBlocked = {},
                                        cornerDp = 20.dp,
                                        iconPaddingDp = 16.dp,
                                        iconSizeDp = 20.dp,
                                        modifier = Modifier.fillMaxWidth().clip(cardShape)
                                    ) {
                                        GlowPress(
                                            onClick = { if (!jiggleMode) s.load(tab, site.url) },
                                            onLongClick = if (jiggleMode) null else ({ holdFrequent = site }),
                                            shape = cardShape,
                                            modifier = Modifier
                                                .fillMaxWidth()
                                                .groupedSurface(cardShape, reactive = false)
                                        ) {
                                            Row(
                                                Modifier
                                                    .fillMaxWidth()
                                                    .padding(horizontal = 11.dp, vertical = 11.dp),
                                                verticalAlignment = Alignment.CenterVertically
                                            ) {
                                                SiteBadge(site.host, 40.dp, cleanLabel)
                                                Spacer(Modifier.width(10.dp))
                                                Column(Modifier.weight(1f)) {
                                                    Text(
                                                        cleanLabel,
                                                        color = TextPrimary,
                                                        fontSize = 14.5.sp,
                                                        fontWeight = FontWeight.SemiBold,
                                                        maxLines = 1,
                                                        overflow = TextOverflow.Ellipsis
                                                    )
                                                    Text(
                                                        visitText,
                                                        color = TextSecondary,
                                                        fontSize = 12.sp,
                                                        maxLines = 1,
                                                        overflow = TextOverflow.Ellipsis
                                                    )
                                                }
                                            }
                                        }
                                    }
                                    if (jiggleMode) {
                                        JiggleMinusBadge(
                                            contentDesc = "Remove site",
                                            onClick = {
                                                s.deleteHistoryForHost(site.host)
                                                s.notify("Removed $cleanLabel")
                                            },
                                            modifier = Modifier.align(Alignment.TopEnd).offset(x = 4.dp, y = (-4).dp)
                                        )
                                    }
                                }
                            }
                        }
                        repeat(freqCols - row.size) { Spacer(Modifier.weight(1f)) }
                    }
                    Spacer(Modifier.height(10.dp))
                }
            }

            // ── Recently Visited (Daybreak Grouped Frosted Glass List · See All · Hold for Options) ──
            if (!isPriv && s.showRecent && s.history.isNotEmpty()) {
                val rcAllItems = s.history.take(12)
                val rcShown = if (rcShowAll) rcAllItems else rcAllItems.take(5)
                Spacer(Modifier.height(18.dp))
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Text(
                        "Recently visited",
                        color = primaryInk,
                        fontSize = 19.sp,
                        fontWeight = FontWeight.SemiBold,
                        letterSpacing = (-0.25).sp,
                        modifier = Modifier.weight(1f)
                    )
                    if (jiggleMode) {
                        JiggleMinusBadge(
                            contentDesc = "Hide Recently visited",
                            onClick = {
                                s.showRecent = false
                                s.save()
                                s.notify("Recently visited hidden · Re-enable in Settings → Appearance")
                            }
                        )
                    } else if (rcAllItems.size > 5) {
                        Text(
                            if (rcShowAll) "Show Less" else "See All",
                            color = style.accent,
                            fontSize = 14.sp,
                            fontWeight = FontWeight.Medium,
                            modifier = Modifier
                                .clip(Capsule)
                                .clickableHaptic(kind = Hx.TICK) { rcShowAll = !rcShowAll }
                                .padding(horizontal = 8.dp, vertical = 4.dp)
                        )
                    } else {
                        Text(
                            "History",
                            color = style.accent,
                            fontSize = 14.sp,
                            fontWeight = FontWeight.Medium,
                            modifier = Modifier
                                .clip(Capsule)
                                .clickableHaptic { onPanel(Panel.History) }
                                .padding(horizontal = 8.dp, vertical = 4.dp)
                        )
                    }
                }
                Spacer(Modifier.height(10.dp))
                val listShape = RoundedCornerShape(22.dp)
                Column(
                    Modifier
                        .fillMaxWidth()
                        .onGloballyPositioned { c ->
                            if (c.isAttached) {
                                val p = c.positionInRoot()
                                nonEmptyRects["recent_strip"] = Rect(p.x, p.y, p.x + c.size.width, p.y + c.size.height)
                            }
                        }
                        .clip(listShape)
                ) {
                    rcShown.forEachIndexed { rIdx, h ->
                        key(h.id) {
                            val hHost = hostOf(h.url).removePrefix("www.")
                            val hTitle = h.title.ifBlank { hHost }
                            val isFirst = rIdx == 0
                            val isLast = rIdx == rcShown.lastIndex
                            val rowShape = RoundedCornerShape(
                                topStart = if (isFirst) 22.dp else 0.dp,
                                topEnd = if (isFirst) 22.dp else 0.dp,
                                bottomStart = if (isLast) 22.dp else 0.dp,
                                bottomEnd = if (isLast) 22.dp else 0.dp
                            )
                            SwipeActionRow(
                                enabled = (s.swipeDlRightDelete || s.swipeDlLeftShare) && !jiggleMode,
                                deleteOn = s.swipeDlRightDelete,
                                shareOn = s.swipeDlLeftShare,
                                canShare = h.url.isNotBlank(),
                                onDelete = {
                                    s.deleteHistory(h)
                                    s.notify("Removed from history")
                                },
                                onShare = { s.share(h.url) },
                                onShareBlocked = {},
                                cornerDp = if (isFirst && isLast) 22.dp else 0.dp,
                                modifier = Modifier.fillMaxWidth().clip(rowShape)
                            ) {
                                Column(
                                    Modifier
                                        .fillMaxWidth()
                                        .groupedSurface(rowShape, reactive = false)
                                ) {
                                    GlowPress(
                                        onClick = { if (!jiggleMode) s.load(tab, h.url) },
                                        onLongClick = if (jiggleMode) null else ({ holdHistory = h }),
                                        shape = rowShape,
                                        modifier = Modifier.fillMaxWidth()
                                    ) {
                                        Row(
                                            Modifier
                                                .fillMaxWidth()
                                                .padding(horizontal = 14.dp, vertical = 10.dp),
                                            verticalAlignment = Alignment.CenterVertically
                                        ) {
                                            SiteBadge(hHost, 36.dp, hTitle)
                                            Spacer(Modifier.width(12.dp))
                                            Column(Modifier.weight(1f)) {
                                                Text(
                                                    hTitle,
                                                    color = TextPrimary,
                                                    fontSize = 15.sp,
                                                    fontWeight = FontWeight.Medium,
                                                    maxLines = 1,
                                                    overflow = TextOverflow.Ellipsis
                                                )
                                                Text(
                                                    hHost,
                                                    color = TextSecondary,
                                                    fontSize = 12.5.sp,
                                                    maxLines = 1,
                                                    overflow = TextOverflow.Ellipsis
                                                )
                                            }
                                            Spacer(Modifier.width(8.dp))
                                            if (jiggleMode) {
                                                JiggleMinusBadge(
                                                    contentDesc = "Remove history item",
                                                    onClick = {
                                                        s.deleteHistory(h)
                                                        s.notify("Removed from history")
                                                    }
                                                )
                                            } else {
                                                Text(
                                                    timeAgo(h.time),
                                                    color = TextTertiary,
                                                    fontSize = 12.sp,
                                                    maxLines = 1
                                                )
                                            }
                                        }
                                    }
                                    if (!isLast) {
                                        Box(
                                            Modifier
                                                .fillMaxWidth()
                                                .padding(start = 62.dp)
                                                .height(0.6.dp)
                                                .background(Separator)
                                        )
                                    }
                                }
                            }
                        }
                    }
                }
            }
        }

        ScrollEdgeBlur(
            isTop = true,
            active = homeScrolled,
            height = 56.dp,
            strength = 0.82f,
            modifier = Modifier.align(Alignment.TopCenter)
        )

        // ── Floating Lifted Ghost of the Bookmark Icon Currently Being Repositioned ──
        val draggedBm = draggingUrl?.let { u -> activeBookmarks.firstOrNull { it.url == u } }
        if (draggedBm != null) {
            val ghostLabel = draggedBm.title.ifBlank { hostOf(draggedBm.url).removePrefix("www.") }
            val ghostShape = RoundedCornerShape(18.dp)
            Box(
                Modifier
                    .align(Alignment.TopStart)
                    .zIndex(20f)
                    .offset {
                        val halfW = 42.dp.toPx()
                        val halfH = 42.dp.toPx()
                        IntOffset(
                            (dragGhostCenterRoot.x - homeRootOrigin.x - halfW).roundToInt(),
                            (dragGhostCenterRoot.y - homeRootOrigin.y - halfH).roundToInt()
                        )
                    }
                    .size(84.dp)
                    .graphicsLayer {
                        scaleX = 1.14f
                        scaleY = 1.14f
                        shadowElevation = 18.dp.toPx()
                    },
                contentAlignment = Alignment.Center
            ) {
                Column(horizontalAlignment = Alignment.CenterHorizontally) {
                    Box(
                        Modifier
                            .size(54.dp)
                            .glassTile(ghostShape, 0.28f, style.accent)
                            .border(1.4.dp, style.accent.copy(alpha = 0.85f), ghostShape),
                        contentAlignment = Alignment.Center
                    ) { SiteBadge(hostOf(draggedBm.url), 36.dp, ghostLabel) }
                    Spacer(Modifier.height(5.dp))
                    Text(
                        ghostLabel,
                        color = primaryInk,
                        fontSize = 11.5.sp,
                        fontWeight = FontWeight.SemiBold,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis
                    )
                }
            }
        }

        // ── Hold Frequently Visited Tile Menu (Open in new tab | Add to bookmarks | Remove from history) ──
        holdFrequent?.let { site ->
            Box(
                Modifier
                    .fillMaxSize()
                    .background(scrim(0.48f))
                    .clickable(remember { MutableInteractionSource() }, null) { holdFrequent = null },
                contentAlignment = Alignment.Center
            ) {
                Column(
                    Modifier
                        .padding(horizontal = 24.dp)
                        .widthIn(max = 336.dp)
                        .liquidGlass(CardShape, 1.24f, 0.06f, reactive = false, blurProgress = { 1f })
                        .clickable(remember { MutableInteractionSource() }, null) {}
                        .padding(14.dp),
                    verticalArrangement = Arrangement.spacedBy(4.dp)
                ) {
                    Row(
                        Modifier.fillMaxWidth().padding(horizontal = 6.dp, vertical = 4.dp),
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        SiteBadge(site.host, 34.dp, site.title)
                        Spacer(Modifier.width(10.dp))
                        Column(Modifier.weight(1f)) {
                            Text(
                                site.title.ifBlank { site.host },
                                color = TextPrimary, fontSize = 15.sp, fontWeight = FontWeight.Bold,
                                maxLines = 1, overflow = TextOverflow.Ellipsis
                            )
                            Text(
                                "${site.host} · ${site.visits} ${if (site.visits == 1) "visit" else "visits"}",
                                color = TextSecondary, fontSize = 11.5.sp,
                                maxLines = 1, overflow = TextOverflow.Ellipsis
                            )
                        }
                    }
                    Box(Modifier.fillMaxWidth().padding(vertical = 3.dp).height(0.5.dp).background(Separator))
                    MenuRow(AppleIcons.Add, "Open in new tab", accent = true) {
                        holdFrequent = null
                        s.newTab(site.url, incognito = false, defer = false, select = true)
                    }
                    MenuRow(AppleIcons.Bookmark, "Add to bookmarks", accent = true) {
                        holdFrequent = null
                        s.addCustomBookmark(site.url, site.title, privateMode = false)
                    }
                    Box(Modifier.fillMaxWidth().padding(vertical = 3.dp).height(0.5.dp).background(Separator))
                    Row(
                        Modifier
                            .fillMaxWidth()
                            .clip(RoundedCornerShape(14.dp))
                            .clickableHaptic(kind = Hx.WARN) {
                                s.deleteHistoryForHost(site.host)
                                holdFrequent = null
                            }
                            .padding(horizontal = 7.dp, vertical = 7.dp),
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Box(
                            Modifier.size(32.dp).background(Bad.copy(alpha = 0.18f), CircleShape),
                            contentAlignment = Alignment.Center
                        ) {
                            Icon(AppleIcons.Delete, null, tint = BadText, modifier = Modifier.size(17.dp))
                        }
                        Spacer(Modifier.width(11.dp))
                        Text("Remove from history", color = BadText, fontSize = 14.sp, fontWeight = FontWeight.SemiBold)
                    }
                }
            }
        }

        // ── Hold Recent History Chip Menu (Open in new tab | Add to bookmarks | Delete) ──
        holdHistory?.let { entry ->
            Box(
                Modifier
                    .fillMaxSize()
                    .background(scrim(0.48f))
                    .clickable(remember { MutableInteractionSource() }, null) { holdHistory = null },
                contentAlignment = Alignment.Center
            ) {
                Column(
                    Modifier
                        .padding(horizontal = 24.dp)
                        .widthIn(max = 336.dp)
                        .liquidGlass(CardShape, 1.24f, 0.06f, reactive = false, blurProgress = { 1f })
                        .clickable(remember { MutableInteractionSource() }, null) {}
                        .padding(14.dp),
                    verticalArrangement = Arrangement.spacedBy(4.dp)
                ) {
                    Row(
                        Modifier.fillMaxWidth().padding(horizontal = 6.dp, vertical = 4.dp),
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        SiteBadge(hostOf(entry.url), 34.dp)
                        Spacer(Modifier.width(10.dp))
                        Column(Modifier.weight(1f)) {
                            Text(
                                entry.title.ifBlank { hostOf(entry.url) },
                                color = TextPrimary, fontSize = 15.sp, fontWeight = FontWeight.Bold,
                                maxLines = 1, overflow = TextOverflow.Ellipsis
                            )
                            Text(
                                prettyUrl(entry.url),
                                color = TextSecondary, fontSize = 11.5.sp,
                                maxLines = 1, overflow = TextOverflow.Ellipsis
                            )
                        }
                    }
                    Box(Modifier.fillMaxWidth().padding(vertical = 3.dp).height(0.5.dp).background(Separator))
                    MenuRow(AppleIcons.Add, "Open in new tab", accent = true) {
                        holdHistory = null
                        s.newTab(entry.url, incognito = false, defer = false, select = true)
                    }
                    MenuRow(AppleIcons.Bookmark, "Add to bookmarks", accent = true) {
                        holdHistory = null
                        s.addCustomBookmark(entry.url, entry.title, privateMode = false)
                    }
                    Box(Modifier.fillMaxWidth().padding(vertical = 3.dp).height(0.5.dp).background(Separator))
                    Row(
                        Modifier
                            .fillMaxWidth()
                            .clip(RoundedCornerShape(14.dp))
                            .clickableHaptic(kind = Hx.WARN) {
                                s.deleteHistory(entry)
                                holdHistory = null
                                s.notify("Removed from history")
                            }
                            .padding(horizontal = 7.dp, vertical = 7.dp),
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Box(
                            Modifier.size(32.dp).background(Bad.copy(alpha = 0.18f), CircleShape),
                            contentAlignment = Alignment.Center
                        ) {
                            Icon(AppleIcons.Delete, null, tint = BadText, modifier = Modifier.size(17.dp))
                        }
                        Spacer(Modifier.width(11.dp))
                        Text("Delete from history", color = BadText, fontSize = 14.sp, fontWeight = FontWeight.SemiBold)
                    }
                }
            }
        }

        // ── Edit Bookmark / Add Custom Bookmark Dialog ──
        if (addingBookmark || editBookmarkTarget != null) {
            val editingBm = editBookmarkTarget
            BookmarkEditDialog(
                existing = editingBm,
                privateMode = isPriv,
                onDismiss = {
                    addingBookmark = false
                    editBookmarkTarget = null
                },
                onDelete = editingBm?.let { target ->
                    {
                        bmSlotRects.remove(target.url)
                        s.removeBookmark(target, isPriv)
                        editBookmarkTarget = null
                        s.notify("Bookmark removed")
                    }
                },
                onSave = { title, url ->
                    val ok = if (editingBm != null) {
                        s.updateBookmark(editingBm, title, url, isPriv)
                    } else {
                        s.addCustomBookmark(url, title, isPriv)
                    }
                    if (ok) {
                        addingBookmark = false
                        editBookmarkTarget = null
                    }
                }
            )
        }
    }
}

/** Shared frosted Liquid Glass dialog for adding or editing any Bookmark (Name & Website Link). */
@Composable
internal fun BookmarkEditDialog(
    existing: Bookmark?,
    privateMode: Boolean,
    onDismiss: () -> Unit,
    onDelete: (() -> Unit)? = null,
    onSave: (title: String, url: String) -> Unit
) {
    var typedTitle by remember(existing) { mutableStateOf(existing?.title.orEmpty()) }
    var typedUrl by remember(existing) { mutableStateOf(existing?.url.orEmpty()) }
    val accent = LocalGlassStyle.current.accent

    Box(
        Modifier
            .fillMaxSize()
            .background(scrim(0.48f))
            .clickable(remember { MutableInteractionSource() }, null, onClick = onDismiss),
        contentAlignment = Alignment.Center
    ) {
        Column(
            Modifier
                .statusBarsPadding()
                .navigationBarsPadding()
                .padding(horizontal = 20.dp)
                .widthIn(max = 368.dp)
                .liquidGlass(CardShape, 1.24f, 0.06f, reactive = false, blurProgress = { 1f })
                .clickable(remember { MutableInteractionSource() }, null) {}
                .padding(18.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp)
        ) {
            Text(
                when {
                    existing != null -> "Edit bookmark"
                    privateMode -> "Add private bookmark"
                    else -> "Add bookmark"
                },
                color = TextPrimary,
                fontSize = 17.sp,
                fontWeight = FontWeight.Bold
            )

            // Name field
            Column(Modifier.fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(5.dp)) {
                Text("Name", color = TextSecondary, fontSize = 12.sp, fontWeight = FontWeight.SemiBold)
                Box(Modifier.fillMaxWidth().glassTile(RoundedCornerShape(12.dp), 0.13f).padding(horizontal = 12.dp, vertical = 9.dp)) {
                    if (typedTitle.isEmpty()) Text("Site name (optional)", color = TextTertiary, fontSize = 13.5.sp)
                    BasicTextField(
                        value = typedTitle,
                        onValueChange = { if (it.length <= 64) typedTitle = it },
                        singleLine = true,
                        textStyle = TextStyle(color = TextPrimary, fontSize = 14.sp, fontWeight = FontWeight.Medium),
                        cursorBrush = SolidColor(accent),
                        modifier = Modifier.fillMaxWidth()
                    )
                }
            }

            // URL field
            Column(Modifier.fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(5.dp)) {
                Text("Website link", color = TextSecondary, fontSize = 12.sp, fontWeight = FontWeight.SemiBold)
                Box(Modifier.fillMaxWidth().glassTile(RoundedCornerShape(12.dp), 0.13f).padding(horizontal = 12.dp, vertical = 9.dp)) {
                    if (typedUrl.isEmpty()) Text("https://example.com", color = TextTertiary, fontSize = 13.5.sp)
                    BasicTextField(
                        value = typedUrl,
                        onValueChange = { typedUrl = it },
                        singleLine = true,
                        textStyle = TextStyle(color = TextPrimary, fontSize = 13.5.sp),
                        cursorBrush = SolidColor(accent),
                        modifier = Modifier.fillMaxWidth()
                    )
                }
            }

            Row(
                Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                if (existing != null && onDelete != null) {
                    GlassIconButton(
                        AppleIcons.Delete,
                        "Delete bookmark",
                        onClick = onDelete,
                        size = 40.dp,
                        iconSize = 18.dp,
                        tint = BadText,
                        filled = true
                    )
                }
                Spacer(Modifier.weight(1f))
                GlassPillButton("Cancel", onClick = onDismiss)
                GlassPillButton(
                    "Save",
                    onClick = { onSave(typedTitle, typedUrl) },
                    accent = true
                )
            }
        }
    }
}


// ── Error + dialog overlays ──────────────────────────────────────────────────

@Composable
private fun ErrorPage(message: String, onAllow: (() -> Unit)? = null, onRetry: () -> Unit) {
    val blocked = message.startsWith("Blocked")
    Box(
        Modifier.fillMaxSize(),
        contentAlignment = Alignment.Center
    ) {
        AppBackground()
        Column(
            Modifier
                .padding(horizontal = 24.dp)
                .widthIn(max = 370.dp)
                .liquidWindowDrag(maxPullDp = 42.dp)
                .liquidGlass(CardShape, 1.18f, 0.04f, reactive = false)
                .padding(26.dp),
            horizontalAlignment = Alignment.CenterHorizontally
        ) {
            Box(Modifier.size(76.dp).liquidGlass(CircleShape, 0.9f, reactive = true), contentAlignment = Alignment.Center) {
                Icon(if (blocked) AppleIcons.Shield else AppleIcons.ErrorOutline, null, tint = Bad, modifier = Modifier.size(34.dp))
            }
            Spacer(Modifier.height(18.dp))
            Text(if (blocked) "Page blocked" else "Can't open this page", color = TextPrimary, fontSize = 19.sp, fontWeight = FontWeight.Bold)
            Spacer(Modifier.height(6.dp))
            Text(
                message.ifBlank { "Check your connection and try again." },
                color = TextTertiary, fontSize = 12.sp, textAlign = TextAlign.Center
            )
            Spacer(Modifier.height(20.dp))
            GlassPillButton(
                if (blocked) "Go back" else "Try again", onRetry,
                icon = if (blocked) null else AppleIcons.Refresh, accent = true
            )
            if (onAllow != null) {
                Spacer(Modifier.height(10.dp))
                GlassPillButton("Allow this site", onAllow)
                Spacer(Modifier.height(6.dp))
                Text(
                    "Blocked by mistake? You can allow this site.",
                    color = TextTertiary, fontSize = 11.sp, textAlign = TextAlign.Center
                )
            }
        }
    }
}

@Composable
private fun LinkContextMenuHost(s: BrowserState, tab: Tab, lm: LinkContextMenuState) {
    val menuView = LocalView.current
    androidx.compose.runtime.DisposableEffect(Unit) {
        Haptics.fire(menuView, Hx.WINDOW_OPEN)
        onDispose { Haptics.fire(menuView, Hx.WINDOW_CLOSE) }
    }
    GlassLiveWindowLease(active = true)
    val enter = remember(lm) { Animatable(0f) }
    LaunchedEffect(lm) { enter.animateTo(1f, spring(dampingRatio = 0.78f, stiffness = 520f)) }
    val scrimColor = scrim(0.52f)
    val dragState = rememberGlassWindowDragState()
    val dismiss = { s.linkMenu = null }

    val hasLink = lm.url.isNotBlank()
    val isWebLink = lm.url.startsWith("http://", true) || lm.url.startsWith("https://", true)
    val imageUrl = lm.imageUrl?.takeIf { it.isNotBlank() }
    val isWebImage = imageUrl != null && (imageUrl.startsWith("http://", true) || imageUrl.startsWith("https://", true))
    val previewUrl = if (hasLink) lm.url else imageUrl.orEmpty()
    val isDataPreview = previewUrl.startsWith("data:", true)
    val headerTitle = lm.title.ifBlank {
        if (isDataPreview) "Image" else hostOf(previewUrl).ifBlank { previewUrl }
    }
    val headerSub = if (isDataPreview) "Embedded image" else previewUrl
    val targetTab = s.tabs.firstOrNull { it.id == lm.tabId } ?: tab

    Box(
        Modifier
            .fillMaxSize()
            .drawBehind { drawRect(scrimColor.copy(alpha = scrimColor.alpha * enter.value.coerceIn(0f, 1f))) }
            .clickable(remember { MutableInteractionSource() }, null) { dismiss() },
        contentAlignment = Alignment.Center
    ) {
        Column(
            Modifier
                .statusBarsPadding()
                .navigationBarsPadding()
                .padding(horizontal = 20.dp, vertical = 16.dp)
                .widthIn(max = 368.dp)
                .graphicsLayer {
                    val p = enter.value
                    alpha = p.coerceIn(0f, 1f)
                    val sc = 0.91f + 0.09f * p
                    scaleX = sc
                    scaleY = sc
                    translationY = 24.dp.toPx() * (1f - p)
                }
                .liquidWindowTransform(dragState, maxPullDp = 42.dp)
                .liquidGlass(CardShape, 1.22f, 0.05f, reactive = false, blurProgress = { 1f })
                .clickable(remember { MutableInteractionSource() }, null) {}
                .padding(start = 12.dp, end = 12.dp, top = 6.dp, bottom = 12.dp)
        ) {
            GlassGrabber(
                Modifier.liquidWindowHandle(
                    dragState,
                    maxPullDp = 42.dp,
                    dismissDir = LiquidDismissDir.DOWN,
                    dismissThresholdDp = 60.dp,
                    onDismiss = dismiss
                )
            )
            // Header: site badge + title/host + full URL preview + close button
            Row(
                Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 4.dp, vertical = 4.dp),
                verticalAlignment = Alignment.CenterVertically
            ) {
                SiteBadge(hostOf(previewUrl).ifBlank { "Link" }, 34.dp)
                Spacer(Modifier.width(10.dp))
                Column(Modifier.weight(1f)) {
                    Text(
                        headerTitle,
                        color = TextPrimary,
                        fontSize = 14.sp,
                        fontWeight = FontWeight.SemiBold,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis
                    )
                    Text(
                        headerSub,
                        color = TextTertiary,
                        fontSize = 11.5.sp,
                        lineHeight = 14.5.sp,
                        maxLines = 2,
                        overflow = TextOverflow.Ellipsis
                    )
                }
                Spacer(Modifier.width(6.dp))
                GlassIconButton(
                    AppleIcons.Close, "Close",
                    onClick = dismiss,
                    size = 32.dp, iconSize = 15.dp, filled = false
                )
            }
            Box(
                Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 4.dp, vertical = 6.dp)
                    .height(0.5.dp)
                    .background(Separator)
            )
            Column(
                Modifier
                    .fillMaxWidth()
                    .verticalScroll(rememberScrollState()),
                verticalArrangement = Arrangement.spacedBy(2.dp)
            ) {
                if (hasLink) {
                    if (isWebLink) {
                        MenuRow(
                            icon = AppleIcons.Add,
                            label = "Open link in new tab",
                            accent = true,
                            onClick = { dismiss(); s.openLinkInNewTab(targetTab, lm.url) }
                        )
                        MenuRow(
                            icon = AppleIcons.Tabs,
                            label = "Open link in background tab",
                            accent = true,
                            onClick = { dismiss(); s.openLinkInBackgroundTab(targetTab, lm.url) }
                        )
                    }
                    MenuRow(
                        icon = AppleIcons.Copy,
                        label = "Copy link address",
                        accent = true,
                        onClick = { dismiss(); s.copy(lm.url) }
                    )
                    MenuRow(
                        icon = AppleIcons.Share,
                        label = "Share link",
                        accent = true,
                        onClick = { dismiss(); s.share(lm.url) }
                    )
                    if (isWebLink) {
                        MenuRow(
                            icon = AppleIcons.Download,
                            label = "Download link",
                            accent = true,
                            onClick = { dismiss(); s.downloadLink(targetTab, lm.url, lm.title) }
                        )
                    }
                    if (imageUrl != null) {
                        Box(
                            Modifier
                                .fillMaxWidth()
                                .padding(horizontal = 8.dp, vertical = 4.dp)
                                .height(0.5.dp)
                                .background(Separator)
                        )
                        MenuRow(
                            icon = AppleIcons.Image,
                            label = "Copy image",
                            accent = true,
                            onClick = { dismiss(); s.copyImage(targetTab, imageUrl) }
                        )
                        if (isWebImage) {
                            MenuRow(
                                icon = AppleIcons.Download,
                                label = "Download image",
                                accent = true,
                                onClick = { dismiss(); s.downloadLink(targetTab, imageUrl) }
                            )
                        }
                    }
                } else if (imageUrl != null) {
                    if (isWebImage) {
                        MenuRow(
                            icon = AppleIcons.Add,
                            label = "Open image in new tab",
                            accent = true,
                            onClick = { dismiss(); s.openLinkInNewTab(targetTab, imageUrl) }
                        )
                    }
                    MenuRow(
                        icon = AppleIcons.Image,
                        label = "Copy image",
                        accent = true,
                        onClick = { dismiss(); s.copyImage(targetTab, imageUrl) }
                    )
                    if (isWebImage) {
                        MenuRow(
                            icon = AppleIcons.Copy,
                            label = "Copy image link",
                            accent = true,
                            onClick = { dismiss(); s.copy(imageUrl) }
                        )
                        MenuRow(
                            icon = AppleIcons.Share,
                            label = "Share image link",
                            accent = true,
                            onClick = { dismiss(); s.share(imageUrl) }
                        )
                        MenuRow(
                            icon = AppleIcons.Download,
                            label = "Download image",
                            accent = true,
                            onClick = { dismiss(); s.downloadLink(targetTab, imageUrl) }
                        )
                    }
                }
            }
        }
    }
}

@Composable
private fun JsDialogHost(s: BrowserState, d: JsDialogState) {
    val jsView = LocalView.current
    androidx.compose.runtime.DisposableEffect(Unit) {
        Haptics.fire(jsView, Hx.WINDOW_OPEN)
        onDispose { Haptics.fire(jsView, Hx.WINDOW_CLOSE) }
    }
    GlassLiveWindowLease(active = true)
    val style = LocalGlassStyle.current
    var input by remember(d) { mutableStateOf(d.defaultValue) }
    val enter = remember(d) { Animatable(0f) }
    LaunchedEffect(d) { enter.animateTo(1f, spring(dampingRatio = 0.76f, stiffness = 440f)) }
    val scrimColor = scrim(0.58f)
    Box(
        Modifier
            .fillMaxSize()
            .drawBehind { drawRect(scrimColor.copy(alpha = scrimColor.alpha * enter.value.coerceIn(0f, 1f))) }
            .clickable(remember { MutableInteractionSource() }, null) { s.jsDialog = null; d.result(false, null) },
        contentAlignment = Alignment.Center
    ) {
        Column(
            Modifier
                .padding(24.dp)
                .widthIn(max = 390.dp)
                .graphicsLayer {
                    val p = enter.value
                    alpha = p.coerceIn(0f, 1f)
                    val sc = 0.90f + 0.10f * p
                    scaleX = sc
                    scaleY = sc
                }
                .liquidWindowDrag(maxPullDp = 52.dp)
                .liquidGlass(CardShape, 1.22f, reactive = false, blurProgress = { 1f })
                .clickable(remember { MutableInteractionSource() }, null) {}
                .padding(20.dp)
        ) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Box(Modifier.size(34.dp).glassTile(CircleShape, 0.14f, style.accent), contentAlignment = Alignment.Center) {
                    Icon(AppleIcons.Search, null, tint = style.accent, modifier = Modifier.size(18.dp))
                }
                Spacer(Modifier.width(10.dp))
                Column {
                    Text(d.title, color = TextPrimary, fontSize = 16.sp, fontWeight = FontWeight.Bold)
                    Text(d.source, color = TextTertiary, fontSize = 10.sp)
                }
            }
            Spacer(Modifier.height(12.dp))
            Text(d.message, color = TextSecondary, fontSize = 13.sp, lineHeight = 19.sp)
            if (d.isPrompt) {
                Spacer(Modifier.height(12.dp))
                BasicTextField(
                    value = input,
                    onValueChange = { input = it },
                    singleLine = true,
                    textStyle = TextStyle(color = TextPrimary, fontSize = 13.sp),
                    cursorBrush = SolidColor(style.accent),
                    visualTransformation = if (d.secret) PasswordVisualTransformation() else VisualTransformation.None,
                    keyboardOptions = if (d.secret) KeyboardOptions(keyboardType = KeyboardType.NumberPassword) else KeyboardOptions.Default,
                    modifier = Modifier
                        .fillMaxWidth()
                        .glassTile(SmallShape, 0.09f)
                        .padding(12.dp)
                )
            }
            Spacer(Modifier.height(18.dp))
            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp, Alignment.End)) {
                GlassPillButton("Cancel", {
                    s.jsDialog = null; d.result(false, null)
                })
                GlassPillButton("OK", {
                    s.jsDialog = null; d.result(true, input)
                }, accent = true)
            }
        }
    }
}


// ── Universal In-App Floating Mini-PiP (Pro 120 FPS Matrix Resize Engine + 1:1 System PiP Parity) ──

/** Mutable non-Compose matrix holder so pointer hit-testing can invert live GPU transforms with 0 frame lag. */
private class PipTransformBox {
    var drawnX: Float = 0f
    var drawnY: Float = 0f
    var drawnScale: Float = 1f
}

/** Damped elastic rubber-band curve past [minV, maxV] (matches iOS / Android 14 PiP over-stretch feel). */
private fun pipElasticWidth(raw: Float, minV: Float, maxV: Float): Float = when {
    raw < minV -> {
        val over = minV - raw
        minV - minV * 0.10f * (1f - kotlin.math.exp((-over / (minV * 0.36f)).toDouble()).toFloat())
    }
    raw > maxV -> {
        val over = raw - maxV
        maxV + maxV * 0.075f * (1f - kotlin.math.exp((-over / (maxV * 0.36f)).toDouble()).toFloat())
    }
    else -> raw
}

/** Soft magnetic snap within ±10dp of Compact / Medium / Large presets while preserving free continuous sizing. */
private fun pipMagneticSnap(w: Float, minW: Float, compactW: Float, mediumW: Float, largeW: Float, maxW: Float): Float {
    val clamped = w.coerceIn(minW, maxW)
    val presets = floatArrayOf(compactW.coerceIn(minW, maxW), mediumW.coerceIn(minW, maxW), largeW.coerceIn(minW, maxW))
    for (p in presets) {
        if (abs(clamped - p) <= 10f) return p
    }
    return clamped
}

/** Discrete size tier index (0 = Small, 1 = Medium, 2 = Large) for subtle milestone haptic ticks & resize badge. */
private fun pipSizeTier(w: Float, compactW: Float, mediumW: Float, largeW: Float): Int {
    val d0 = abs(w - compactW)
    val d1 = abs(w - mediumW)
    val d2 = abs(w - largeW)
    return when {
        d0 <= d1 && d0 <= d2 -> 0
        d1 <= d2 -> 1
        else -> 2
    }
}

@Composable
private fun PipActionButton(
    contentDescription: String,
    size: Dp,
    hitWidth: Dp = size,
    hitHeight: Dp = size,
    enabled: Boolean = true,
    hapticKind: Hx = Hx.TAP,
    background: Color = Color.Transparent,
    backgroundBrush: Brush? = null,
    borderColor: Color = Color.Transparent,
    borderBrush: Brush? = null,
    modifier: Modifier = Modifier,
    onClick: () -> Unit,
    iconContent: @Composable () -> Unit
) {
    val view = LocalView.current
    val onClickNow by rememberUpdatedState(onClick)
    val enabledNow by rememberUpdatedState(enabled)
    var pressed by remember { mutableStateOf(false) }
    val scaleState = animateFloatAsState(
        if (pressed) 0.87f else 1f,
        if (pressed) AurexMotion.SpringPress else AurexMotion.SpringRelease,
        label = "pipBtnScale"
    )
    Box(
        modifier
            .width(maxOf(size, hitWidth))
            .height(maxOf(size, hitHeight))
            .pointerInput(hapticKind) {
                val maxDrift = viewConfiguration.touchSlop * 1.85f
                val maxDriftSq = maxDrift * maxDrift
                awaitEachGesture {
                    val down = awaitFirstDown(requireUnconsumed = false)
                    down.consume()
                    if (!enabledNow) {
                        while (true) {
                            val ev = awaitPointerEvent(PointerEventPass.Main)
                            val ch = ev.changes.firstOrNull { it.id == down.id } ?: break
                            ch.consume()
                            if (!ch.pressed) break
                        }
                        return@awaitEachGesture
                    }
                    pressed = true
                    Haptics.fire(view, Hx.PRESS)
                    val startPos = down.position
                    var validTap = false
                    try {
                        while (true) {
                            val ev = awaitPointerEvent(PointerEventPass.Main)
                            val ch = ev.changes.firstOrNull { it.id == down.id } ?: break
                            ch.consume()
                            val dx = ch.position.x - startPos.x
                            val dy = ch.position.y - startPos.y
                            if (!ch.pressed) {
                                validTap = (dx * dx + dy * dy) <= maxDriftSq * 1.6f
                                break
                            }
                            if (dx * dx + dy * dy > maxDriftSq * 2.2f) {
                                pressed = false
                                break
                            }
                        }
                    } finally {
                        pressed = false
                    }
                    if (validTap && enabledNow) {
                        Haptics.fire(view, hapticKind)
                        onClickNow()
                    }
                }
            },
        contentAlignment = Alignment.Center
    ) {
        Box(
            Modifier
                .size(size)
                .graphicsLayer {
                    val sc = scaleState.value
                    scaleX = sc
                    scaleY = sc
                    alpha = if (enabled) 1f else 0.36f
                }
                .clip(CircleShape)
                .then(
                    when {
                        backgroundBrush != null -> Modifier.background(backgroundBrush, CircleShape)
                        background.alpha > 0.005f -> Modifier.background(background, CircleShape)
                        else -> Modifier
                    }
                )
                .then(if (pressed) Modifier.background(Color.White.copy(alpha = 0.24f), CircleShape) else Modifier)
                .then(
                    when {
                        borderBrush != null -> Modifier.border(0.95.dp, borderBrush, CircleShape)
                        borderColor.alpha > 0.01f -> Modifier.border(0.9.dp, borderColor, CircleShape)
                        else -> Modifier
                    }
                ),
            contentAlignment = Alignment.Center
        ) {
            iconContent()
        }
    }
}

/** Fast (<0.2ms) ambient color extractor for the Audio Pill gradient: picks a rich moody shade from video artwork. */
private fun extractPillAmbientColor(bmp: android.graphics.Bitmap?): Color {
    if (bmp == null || bmp.isRecycled || bmp.width <= 0 || bmp.height <= 0) return Color(0xFF1D2434)
    return runCatching {
        val w = bmp.width
        val h = bmp.height
        val hsv = FloatArray(3)
        var bestR = 0f
        var bestG = 0f
        var bestB = 0f
        var bestW = 0f
        for (gy in 1..6) {
            val py = (h * gy / 7).coerceIn(0, h - 1)
            for (gx in 1..6) {
                val px = (w * gx / 7).coerceIn(0, w - 1)
                val pxColor = bmp.getPixel(px, py)
                val r = android.graphics.Color.red(pxColor)
                val g = android.graphics.Color.green(pxColor)
                val b = android.graphics.Color.blue(pxColor)
                android.graphics.Color.RGBToHSV(r, g, b, hsv)
                val sat = hsv[1]
                val lum = hsv[2]
                if (lum < 0.12f || lum > 0.94f) continue
                val weight = 0.25f + sat * sat * 2.2f + (1f - abs(lum - 0.52f)) * 0.6f
                bestR += r * weight
                bestG += g * weight
                bestB += b * weight
                bestW += weight
            }
        }
        if (bestW <= 0.01f) return@runCatching Color(0xFF1D2434)
        val avgR = (bestR / bestW).roundToInt().coerceIn(0, 255)
        val avgG = (bestG / bestW).roundToInt().coerceIn(0, 255)
        val avgB = (bestB / bestW).roundToInt().coerceIn(0, 255)
        android.graphics.Color.RGBToHSV(avgR, avgG, avgB, hsv)
        // Clamp into a deep, saturated Apple Music ambient tone so white text & icons stay 100% razor-sharp!
        hsv[1] = if (hsv[1] < 0.12f) 0.18f else hsv[1].coerceIn(0.48f, 0.86f)
        hsv[2] = hsv[2].coerceIn(0.32f, 0.46f)
        Color(android.graphics.Color.HSVToColor(hsv))
    }.getOrDefault(Color(0xFF1D2434))
}

/** Splits a video title into crisp primary title + short subtitle (e.g. "Song (Lyrical)" -> "Song" / "Lyrical"). */
private fun splitAudioPillTitle(rawTitle: String, fallbackHost: String): Pair<String, String> {
    val clean = rawTitle.trim()
    if (clean.isEmpty()) return fallbackHost to "Audio"
    val openParen = clean.indexOf('(')
    val closeParen = if (openParen > 2) clean.indexOf(')', openParen + 1) else -1
    if (openParen > 2 && closeParen > openParen + 1) {
        val main = clean.substring(0, openParen).trim().trimEnd('-', '|', '·')
        val inside = clean.substring(openParen + 1, closeParen).trim()
        if (main.length >= 2 && inside.isNotEmpty()) {
            val shortSub = inside.split(' ').take(2).joinToString(" ")
            return main to shortSub
        }
    }
    for (sep in listOf(" - ", " | ", " — ", " – ")) {
        val idx = clean.indexOf(sep)
        if (idx in 2..(clean.length - sep.length - 2)) {
            val main = clean.substring(0, idx).trim()
            val sub = clean.substring(idx + sep.length).trim()
            if (main.length >= 2 && sub.isNotEmpty()) return main to sub
        }
    }
    val prettyHost = fallbackHost.removePrefix("www.").removePrefix("m.").substringBefore('.').replaceFirstChar { it.uppercase() }
    return clean to prettyHost.ifBlank { "Audio" }
}

/** Zero-layout 120 FPS Apple Music / Dynamic Island live waveform (0% GPU/CPU when paused!). */
@Composable
private fun AudioEqualizerBars(
    playing: Boolean,
    color: Color,
    secondaryColor: Color = Color(0xFF5AC8FA),
    modifier: Modifier = Modifier
) {
    if (!playing) {
        Box(
            modifier
                .width(13.5.dp)
                .height(11.dp)
                .drawWithCache {
                    val bw = 2.1.dp.toPx()
                    val gap = 1.7.dp.toPx()
                    val dotH = 2.6.dp.toPx()
                    val cr = CornerRadius(bw * 0.5f, bw * 0.5f)
                    val totalW = bw * 4f + gap * 3f
                    val startX = (size.width - totalW) * 0.5f
                    val topY = (size.height - dotH) * 0.5f
                    val muted = color.copy(alpha = 0.62f)
                    onDrawBehind {
                        for (i in 0..3) {
                            drawRoundRect(
                                color = muted,
                                topLeft = Offset(startX + i * (bw + gap), topY),
                                size = Size(bw, dotH),
                                cornerRadius = cr
                            )
                        }
                    }
                }
        )
        return
    }
    val inf = rememberInfiniteTransition(label = "audioEq")
    val b0 = inf.animateFloat(
        initialValue = 0.26f, targetValue = 0.96f,
        animationSpec = infiniteRepeatable(tween(400, easing = LinearEasing), RepeatMode.Reverse),
        label = "eq0"
    )
    val b1 = inf.animateFloat(
        initialValue = 0.94f, targetValue = 0.24f,
        animationSpec = infiniteRepeatable(tween(510, easing = LinearEasing), RepeatMode.Reverse),
        label = "eq1"
    )
    val b2 = inf.animateFloat(
        initialValue = 0.36f, targetValue = 1.0f,
        animationSpec = infiniteRepeatable(tween(350, easing = LinearEasing), RepeatMode.Reverse),
        label = "eq2"
    )
    val b3 = inf.animateFloat(
        initialValue = 0.82f, targetValue = 0.28f,
        animationSpec = infiniteRepeatable(tween(460, easing = LinearEasing), RepeatMode.Reverse),
        label = "eq3"
    )
    Box(
        modifier
            .width(13.5.dp)
            .height(11.dp)
            .drawWithCache {
                val bw = 2.1.dp.toPx()
                val gap = 1.7.dp.toPx()
                val minH = 2.6.dp.toPx()
                val cr = CornerRadius(bw * 0.5f, bw * 0.5f)
                val totalW = bw * 4f + gap * 3f
                val startX = (size.width - totalW) * 0.5f
                val barBrush = Brush.verticalGradient(listOf(secondaryColor, color))
                onDrawBehind {
                    val h0 = (size.height * b0.value).coerceAtLeast(minH)
                    val h1 = (size.height * b1.value).coerceAtLeast(minH)
                    val h2 = (size.height * b2.value).coerceAtLeast(minH)
                    val h3 = (size.height * b3.value).coerceAtLeast(minH)
                    drawRoundRect(barBrush, Offset(startX, (size.height - h0) * 0.5f), Size(bw, h0), cr)
                    drawRoundRect(barBrush, Offset(startX + (bw + gap), (size.height - h1) * 0.5f), Size(bw, h1), cr)
                    drawRoundRect(barBrush, Offset(startX + 2f * (bw + gap), (size.height - h2) * 0.5f), Size(bw, h2), cr)
                    drawRoundRect(barBrush, Offset(startX + 3f * (bw + gap), (size.height - h3) * 0.5f), Size(bw, h3), cr)
                }
            }
    )
}

@Composable
private fun MiniPipOverlay(
    s: BrowserState,
    pipTab: Tab,
    hideAudioPill: Boolean = false,
    toolbarHidden: Boolean = false,
    mediaFabVisible: Boolean = false,
    onClosePanel: () -> Unit
) {
    val style = LocalGlassStyle.current
    val density = LocalDensity.current
    val scope = rememberCoroutineScope()
    val view = LocalView.current
    val shape = RoundedCornerShape(20.dp)

    // Smooth System-PiP entrance spring + haptic
    val enterAnim = remember(pipTab.id) { Animatable(0f) }
    LaunchedEffect(pipTab.id) {
        Haptics.fire(view, Hx.WINDOW_OPEN)
        enterAnim.animateTo(1f, spring(dampingRatio = 0.78f, stiffness = 520f))
    }

    // Strictly locked video aspect ratio:
    //  - Locked per tab so transient stream/rendition noise NEVER distorts the PiP box during resize.
    //  - Updates smoothly ONLY while idle when the real video aspect shifts > 8% (e.g. Next video 16:9 -> 9:16).
    var isDragging by remember { mutableStateOf(false) }
    var isResizing by remember { mutableStateOf(false) }
    var settlingAnim by remember { mutableStateOf(false) }
    var lockedAspect by remember(pipTab.id) {
        mutableFloatStateOf(
            if (pipTab.videoWidth > 16 && pipTab.videoHeight > 16) {
                (pipTab.videoWidth.toFloat() / pipTab.videoHeight.toFloat()).coerceIn(0.45f, 2.38f)
            } else {
                16f / 9f
            }
        )
    }
    LaunchedEffect(pipTab.videoWidth, pipTab.videoHeight, isResizing, isDragging, settlingAnim) {
        if (isResizing || isDragging || settlingAnim) return@LaunchedEffect
        if (pipTab.videoWidth > 16 && pipTab.videoHeight > 16) {
            val cand = (pipTab.videoWidth.toFloat() / pipTab.videoHeight.toFloat()).coerceIn(0.45f, 2.38f)
            if (abs(cand - lockedAspect) / lockedAspect.coerceAtLeast(0.45f) > 0.08f) {
                lockedAspect = cand
            }
        }
    }
    val aspect by animateFloatAsState(lockedAspect, spring(dampingRatio = 0.88f, stiffness = 420f), label = "miniPipAspect")
    val isPortraitVideo = lockedAspect < 0.85f

    var showControls by remember { mutableStateOf(false) }
    var interactionTick by remember { mutableIntStateOf(0) }
    var closingOut by remember { mutableStateOf(false) }
    var resizeBadgeText by remember { mutableStateOf("") }
    // Active corner/edge being held for visual glow feedback: -1/0/+1 on each axis
    var activeResizeX by remember { mutableIntStateOf(0) }
    var activeResizeY by remember { mutableIntStateOf(0) }
    // 0 = normal, -1 = stashed on left edge, 1 = stashed on right edge
    var stashedSide by remember(pipTab.id) { mutableIntStateOf(0) }
    // Remembers which horizontal edge the PiP is docked to (false = left, true = right)
    var dockedRight by remember(pipTab.id) { mutableStateOf(true) }

    // Authoritative 0ms reactive play/next state
    val aw = pipTab.web as? AurexWebView
    val isPlaying = s.miniPipPlaying
    val isBuffering = s.miniPipBuffering
    val hasNext = s.miniPipHasNext || pipTab.mediaHasNext || aw?.hasNextMedia == true || YtDlpEngine.isYoutubeUrl(pipTab.url) || isPureAudioSite(pipTab.url)

    // Smart auto-hide PiP controls: hides after 2.8s while playing (4.8s when paused) with zero clutter
    LaunchedEffect(showControls, interactionTick, isDragging, isResizing, isPlaying) {
        if (showControls && !isDragging && !isResizing) {
            delay(if (isPlaying) 2_800L else 4_800L)
            showControls = false
        }
    }

    // Animated closing helper (instant audio pause on X, smooth spring collapse on Expand)
    fun animateClose(returnToTab: Boolean, pauseVideo: Boolean) {
        if (closingOut) return
        closingOut = true
        showControls = false
        Haptics.fire(view, if (returnToTab) Hx.WINDOW_OPEN else Hx.WINDOW_CLOSE)
        if (pauseVideo) {
            s.exitMiniPip(returnToTab = false, pauseVideo = true)
            return
        }
        scope.launch {
            enterAnim.animateTo(0f, tween(115))
            if (returnToTab) onClosePanel()
            s.exitMiniPip(returnToTab = returnToTab, pauseVideo = false)
        }
    }

    BoxWithConstraints(
        Modifier
            .fillMaxSize()
            .statusBarsPadding()
            .navigationBarsPadding()
    ) {
        val padH = 12.dp
        val padV = 12.dp
        val availW = (maxWidth - padH * 2).coerceAtLeast(160.dp)
        val availH = (maxHeight - padV * 2).coerceAtLeast(160.dp)
        val bottomClear = if (s.barTop) 14.dp else toolbarFootprint(s.toolbarRows, s.compactUi) + 18.dp

        // Mathematically Aspect-Locked Bounds:
        //  - Every width in [minW, effectiveMaxW] produces height = width / aspect inside [minHFloor, maxAllowedH].
        //  - Height is NEVER independently clamped -> 0% aspect-ratio distortion at every single size!
        val minHFloor = if (isPortraitVideo) 136.dp else 96.dp
        val minWFloor = if (isPortraitVideo) 124.dp else 168.dp
        val maxAllowedH = (availH - bottomClear - 20.dp).coerceAtLeast(minHFloor)
        val rawMaxW = if (isPortraitVideo) minOf(232.dp, availW * 0.68f) else minOf(364.dp, availW)
        val effectiveMaxW = minOf(rawMaxW, maxAllowedH * aspect).coerceAtLeast(minWFloor)
        val minW = maxOf(minWFloor, minHFloor * aspect).coerceAtMost(effectiveMaxW)
        val compactW = (if (isPortraitVideo) 142.dp else 210.dp).coerceIn(minW, effectiveMaxW)
        val largeW = (if (isPortraitVideo) minOf(216.dp, effectiveMaxW) else minOf(336.dp, effectiveMaxW)).coerceIn(compactW, effectiveMaxW)
        val mediumW = ((compactW + largeW) / 2f).coerceIn(minW, effectiveMaxW)

        // Fixed high-res WebView layout size: WebView NEVER relayouts on resize -> ZERO Chromium surface blink!
        val webBaseW = effectiveMaxW
        val webBaseH = (webBaseW / aspect).coerceAtLeast(1.dp)

        // Restore user's remembered preferred PiP width if saved (else Compact default)
        val initialWDp = remember(pipTab.id, isPortraitVideo) {
            val savedFrac = s.miniPipWidthFrac
            if (savedFrac > 0.1f && !isPortraitVideo) {
                (availW.value * savedFrac).coerceIn(minW.value, effectiveMaxW.value)
            } else {
                compactW.value
            }
        }

        val padHPx = with(density) { padH.toPx() }
        val padVPx = with(density) { padV.toPx() }
        val fullWPx = with(density) { maxWidth.toPx() }
        val fullHPx = with(density) { maxHeight.toPx() }
        val initWPx = with(density) { initialWDp.dp.toPx() }
        val initHPx = initWPx / aspect
        val minXPx = padHPx
        val initMaxXPx = (fullWPx - padHPx - initWPx).coerceAtLeast(minXPx)
        val minYPx = padVPx
        val initMaxYPx = (fullHPx - with(density) { bottomClear.toPx() } - initHPx).coerceAtLeast(minYPx)

        // Zero-blink synchronous visual width + position states (no committedWDp swap -> 0 resize flash!)
        var liveW by remember(pipTab.id) { mutableFloatStateOf(initialWDp) }
        var liveX by remember(pipTab.id) { mutableFloatStateOf(initMaxXPx) }
        var liveY by remember(pipTab.id) { mutableFloatStateOf(initMaxYPx) }
        val wAnim = remember(pipTab.id) { Animatable(initialWDp) }
        val xAnim = remember(pipTab.id) { Animatable(initMaxXPx) }
        val yAnim = remember(pipTab.id) { Animatable(initMaxYPx) }
        val xform = remember(pipTab.id) { PipTransformBox() }

        val drawnWDp = (if (settlingAnim) wAnim.value else liveW)
            .coerceIn(minW.value * 0.85f, effectiveMaxW.value * 1.12f)
        val drawnHDp = (drawnWDp / aspect).coerceAtLeast(40f)

        // Reconcile bounds on screen rotation / toolbar change / portrait switch / stash change
        LaunchedEffect(fullWPx, fullHPx, bottomClear, isPortraitVideo, stashedSide) {
            if (!isDragging && !isResizing && !settlingAnim) {
                val safeW = liveW.coerceIn(minW.value, effectiveMaxW.value)
                val wPx = with(density) { safeW.dp.toPx() }
                val hPx = wPx / aspect
                val mx = (fullWPx - padHPx - wPx).coerceAtLeast(minXPx)
                val my = (fullHPx - with(density) { bottomClear.toPx() } - hPx).coerceAtLeast(minYPx)
                val tx = when (stashedSide) {
                    -1 -> -wPx + with(density) { 28.dp.toPx() }
                    1 -> fullWPx - with(density) { 28.dp.toPx() }
                    else -> if (dockedRight) mx else minXPx
                }
                val ty = liveY.coerceIn(minYPx, my)
                liveW = safeW
                liveX = tx
                liveY = ty
                wAnim.snapTo(safeW)
                xAnim.snapTo(tx)
                yAnim.snapTo(ty)
            }
        }

        // Latest reactive values for zero-restart pointerInput (gestures NEVER cancel mid-resize or rotation!)
        val fullWPxNow by rememberUpdatedState(fullWPx)
        val fullHPxNow by rememberUpdatedState(fullHPx)
        val padHPxNow by rememberUpdatedState(padHPx)
        val availWDpNow by rememberUpdatedState(availW.value)
        val minXPxNow by rememberUpdatedState(minXPx)
        val minYPxNow by rememberUpdatedState(minYPx)
        val bottomClearPxNow by rememberUpdatedState(with(density) { bottomClear.toPx() })
        val minWDpNow by rememberUpdatedState(minW.value)
        val maxWDpNow by rememberUpdatedState(effectiveMaxW.value)
        val compactWDpNow by rememberUpdatedState(compactW.value)
        val mediumWDpNow by rememberUpdatedState(mediumW.value)
        val largeWDpNow by rememberUpdatedState(largeW.value)
        val aspectNow by rememberUpdatedState(aspect)
        val isPortraitNow by rememberUpdatedState(isPortraitVideo)
        val stashedNow by rememberUpdatedState(stashedSide)
        val showControlsNow by rememberUpdatedState(showControls)
        val dockedRightNow by rememberUpdatedState(dockedRight)

        // Zero-blink spring settle: smoothly animates visual size & position while WebView stays untouched at webBaseW!
        fun springSettleResize(targetW: Float, targetX: Float, targetY: Float, persistSize: Boolean) {
            val clampedTargetW = targetW.coerceIn(minWDpNow, maxWDpNow)
            val startW = liveW
            val startX = liveX
            val startY = liveY
            scope.launch {
                settlingAnim = true
                wAnim.snapTo(startW)
                xAnim.snapTo(startX)
                yAnim.snapTo(startY)
                val spec = spring<Float>(dampingRatio = 0.78f, stiffness = 520f)
                val j1 = launch { wAnim.animateTo(clampedTargetW, spec) }
                val j2 = launch { xAnim.animateTo(targetX, spec) }
                val j3 = launch { yAnim.animateTo(targetY, spec) }
                j1.join(); j2.join(); j3.join()
                liveW = clampedTargetW
                liveX = targetX
                liveY = targetY
                settlingAnim = false
                if (persistSize && !isPortraitNow && availWDpNow > 0f) {
                    s.saveMiniPipWidthFrac(clampedTargetW / availWDpNow)
                }
            }
        }

        // Pure position spring (drag release / stash / unstash)
        fun springMoveTo(targetX: Float, targetY: Float) {
            val startW = liveW
            val startX = liveX
            val startY = liveY
            scope.launch {
                settlingAnim = true
                wAnim.snapTo(startW)
                xAnim.snapTo(startX)
                yAnim.snapTo(startY)
                val spec = spring<Float>(dampingRatio = 0.76f, stiffness = 480f)
                val j1 = launch { xAnim.animateTo(targetX, spec) }
                val j2 = launch { yAnim.animateTo(targetY, spec) }
                j1.join(); j2.join()
                liveX = targetX
                liveY = targetY
                settlingAnim = false
            }
        }

        // Keep WebView alive inside 1dp hidden host during Audio-Only mode so audio NEVER stops!
        if (s.miniPipAudioOnly) {
            // Kotlin-driven live metadata & state heartbeat (immune to Chromium hidden-tab setInterval throttling!)
            LaunchedEffect(pipTab.id, s.miniPipAudioOnly) {
                val syncJs = "(function(){try{var p=window.__lqPip;if(p&&p.reportAudio)p.reportAudio(false);}catch(e){}})()"
                while (s.miniPipAudioOnly && s.miniPipTabId == pipTab.id) {
                    delay(800L)
                    runCatching { pipTab.web?.evaluateJavascript(syncJs, null) }
                }
            }
            key(pipTab.id) {
                // Keep WebView at the exact screen size inside a 1dp clipped near-zero-alpha box so
                // Spotify / YouTube Music Desktop layouts & React frames NEVER throttle or unmount!
                val hostW = maxWidth.coerceAtLeast(360.dp)
                val hostH = maxHeight.coerceAtLeast(640.dp)
                val offW = with(density) { hostW.roundToPx() }
                val offH = with(density) { hostH.roundToPx() }
                Box(Modifier.size(1.dp).clipToBounds().graphicsLayer { alpha = 0.01f }) {
                    AndroidView(
                        factory = { ctx ->
                            FrameLayout(ctx).apply {
                                isFocusable = false
                                isFocusableInTouchMode = false
                                descendantFocusability = ViewGroup.FOCUS_BLOCK_DESCENDANTS
                            }
                        },
                        modifier = Modifier.requiredSize(hostW, hostH),
                        update = { fl ->
                            val w = pipTab.web ?: return@AndroidView
                            if (fl.getChildAt(0) !== w) {
                                fl.removeAllViews()
                                (w.parent as? ViewGroup)?.removeView(w)
                                fl.addView(w, ViewGroup.LayoutParams(offW, offH))
                                runCatching {
                                    w.settings.mediaPlaybackRequiresUserGesture = false
                                    (w as? AurexWebView)?.backgroundMediaActive = true
                                    w.onResume()
                                    w.resumeTimers()
                                }
                            }
                        }
                    )
                }
            }
            val ctx = LocalContext.current
            val audioBottom = if (s.barTop) 12.dp else toolbarFootprint(s.toolbarRows, s.compactUi) + 10.dp
            val audioEndPad = if (mediaFabVisible) 76.dp else 12.dp
            val displayTitle = VideoPage.clean(pipTab.title).ifBlank { pipTab.title.ifBlank { hostOf(pipTab.url) } }
            val (fallbackMain, fallbackSub) = remember(displayTitle, pipTab.url) {
                splitAudioPillTitle(displayTitle, hostOf(pipTab.url))
            }
            val pillMainTitle = pipTab.mediaTitle.ifBlank { fallbackMain }
            val pillSubBase = pipTab.mediaArtist.ifBlank { fallbackSub }
            val pillSub = when {
                isBuffering -> "Loading…"
                isPlaying -> pillSubBase
                else -> "Paused"
            }

            // Non-blocking artwork: prefers live MediaSession album cover (Spotify/YTM/SoundCloud/JioSaavn), falls back to video/page thumbnail!
            val artUrl = pipTab.mediaArtUrl
            var thumbTick by remember(pipTab.id) { mutableIntStateOf(0) }
            val lastArtRef = remember(pipTab.id) { arrayOfNulls<android.graphics.Bitmap>(1) }
            val thumbBmp = remember(pipTab.url, artUrl, thumbTick) {
                val live = if (artUrl.startsWith("http", true)) {
                    NotifArt.directThumbOrNull(ctx, artUrl) { view.post { thumbTick++ } }
                } else {
                    NotifArt.thumbOrNull(ctx, pipTab.url) { view.post { thumbTick++ } }
                }
                if (live != null) {
                    lastArtRef[0] = live
                    live
                } else {
                    lastArtRef[0] ?: NotifArt.thumbOrNull(ctx, pipTab.url) { view.post { thumbTick++ } }
                }
            }
            val thumbImage = remember(thumbBmp) { thumbBmp?.asImageBitmap() }
            val ambientColor = remember(thumbBmp) { extractPillAmbientColor(thumbBmp) }
            val pillBrush = remember(ambientColor) {
                val leftTint = androidx.compose.ui.graphics.lerp(ambientColor, Color(0xFF0E0B0A), 0.10f)
                val midTint = androidx.compose.ui.graphics.lerp(ambientColor, Color(0xFF0D0A09), 0.34f)
                val rightTint = androidx.compose.ui.graphics.lerp(ambientColor, Color(0xFF0A090B), 0.68f)
                Brush.horizontalGradient(
                    0.00f to leftTint,
                    0.50f to midTint,
                    1.00f to rightTint
                )
            }
            val pillRimBrush = remember {
                Brush.verticalGradient(
                    0.0f to Color.White.copy(alpha = 0.42f),
                    0.48f to Color.White.copy(alpha = 0.14f),
                    1.0f to Color.White.copy(alpha = 0.28f)
                )
            }

            // Travels WITH the toolbar: hides smoothly on scroll down & pops back with the toolbar on scroll up!
            val audioCardHidden = hideAudioPill || toolbarHidden
            val audioShowAnim = animateFloatAsState(
                if (audioCardHidden) 0f else 1f,
                AurexMotion.SpringFluid,
                label = "audioCardWithBar"
            )
            val audioCardRendered by remember { derivedStateOf { audioShowAnim.value > 0.03f } }

            if (!audioCardHidden || audioCardRendered) {
                val swipeOffset = remember(pipTab.id) { Animatable(0f) }
                var swipeLiveX by remember(pipTab.id) { mutableFloatStateOf(0f) }
                var swipeDragging by remember(pipTab.id) { mutableStateOf(false) }
                var dismissArmed by remember(pipTab.id) { mutableStateOf(false) }

                Box(
                    Modifier
                        .align(Alignment.BottomCenter)
                        .padding(start = 12.dp, end = audioEndPad, bottom = audioBottom)
                        .widthIn(min = 240.dp, max = 388.dp)
                        .fillMaxWidth()
                        .height(58.dp)
                        .graphicsLayer {
                            val show = audioShowAnim.value.coerceIn(0f, 1f)
                            val x = if (swipeDragging) swipeLiveX else swipeOffset.value
                            val w = size.width.coerceAtLeast(1f)
                            val swipeFrac = (abs(x) / w).coerceIn(0f, 1f)
                            translationX = x
                            translationY = (1f - show) * (audioBottom + 96.dp).toPx()
                            rotationZ = (x / w).coerceIn(-1f, 1f) * 3.0f
                            val sc = 0.92f + 0.08f * show
                            scaleX = sc
                            scaleY = sc
                            transformOrigin = TransformOrigin(0.5f, 1f)
                            alpha = show * (1f - 0.65f * swipeFrac).coerceIn(0.15f, 1f)
                        }
                        .pointerInput(pipTab.id) {
                            val slop = viewConfiguration.touchSlop * 1.2f
                            val tracker = VelocityTracker()
                            awaitEachGesture {
                                val down = awaitFirstDown(requireUnconsumed = false)
                                tracker.resetTracking()
                                tracker.addPosition(down.uptimeMillis, down.position)
                                var accX = 0f
                                var accY = 0f
                                var dragging = false
                                dismissArmed = false
                                val threshold = (size.width * 0.34f).coerceAtLeast(1f)

                                while (true) {
                                    val ev = awaitPointerEvent(PointerEventPass.Main)
                                    val ch = ev.changes.firstOrNull { it.id == down.id } ?: break
                                    if (!ch.pressed) break
                                    val dx = ch.position.x - ch.previousPosition.x
                                    val dy = ch.position.y - ch.previousPosition.y
                                    tracker.addPosition(ch.uptimeMillis, ch.position)

                                    if (!dragging) {
                                        if (ch.isConsumed) break
                                        accX += dx
                                        accY += dy
                                        if (abs(accY) > slop && abs(accY) >= abs(accX)) break
                                        if (abs(accX) > slop && abs(accX) > abs(accY) * 1.35f) {
                                            dragging = true
                                            swipeDragging = true
                                            ch.consume()
                                            Haptics.fire(view, Hx.DRAG_START)
                                            scope.launch { swipeOffset.stop() }
                                            swipeLiveX = accX
                                        }
                                    } else {
                                        ch.consume()
                                        val next = (swipeLiveX + dx).coerceIn(-size.width * 1.4f, size.width * 1.4f)
                                        val armedNow = abs(next) >= threshold
                                        if (armedNow && !dismissArmed) Haptics.fire(view, Hx.THRESHOLD)
                                        dismissArmed = armedNow
                                        swipeLiveX = next
                                    }
                                }

                                if (dragging) {
                                    val x = swipeLiveX
                                    val vx = tracker.calculateVelocity().x
                                    val dir = if (x >= 0f) 1f else -1f
                                    val flick = abs(x) > threshold * 0.40f && vx * dir > 580f
                                    dismissArmed = false
                                    scope.launch {
                                        swipeOffset.snapTo(x)
                                        swipeDragging = false
                                        swipeLiveX = 0f
                                        if (abs(x) >= threshold || flick) {
                                            Haptics.fire(view, Hx.WINDOW_CLOSE)
                                            swipeOffset.animateTo(dir * size.width * 1.35f, tween(150, easing = AurexMotion.EaseExit))
                                            s.exitMiniPip(returnToTab = false, pauseVideo = true)
                                        } else {
                                            Haptics.fire(view, Hx.DRAG_END)
                                            swipeOffset.animateTo(0f, AurexMotion.SpringFluid)
                                        }
                                    }
                                }
                            }
                        }
                        .shadow(12.dp, Capsule, clip = false)
                        .clip(Capsule)
                        .background(pillBrush, Capsule)
                        .border(0.95.dp, pillRimBrush, Capsule)
                ) {
                    Row(
                        Modifier
                            .fillMaxSize()
                            .padding(start = 7.dp, end = 9.dp),
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        // Left + Middle (Circular Artwork + Title + Waveform/Subtitle — tap opens video tab!)
                        Row(
                            Modifier
                                .weight(1f)
                                .fillMaxHeight()
                                .clip(Capsule)
                                .clickableHaptic(kind = Hx.WINDOW_OPEN) {
                                    onClosePanel()
                                    s.exitMiniPip(returnToTab = true, pauseVideo = false)
                                }
                                .padding(end = 6.dp),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(10.dp)
                        ) {
                            // Circular artwork thumbnail with crisp subtle glass rim
                            Box(
                                Modifier
                                    .size(44.dp)
                                    .clip(CircleShape)
                                    .background(Color.White.copy(alpha = 0.12f), CircleShape)
                                    .border(0.85.dp, Color.White.copy(alpha = 0.30f), CircleShape),
                                contentAlignment = Alignment.Center
                            ) {
                                if (thumbImage != null) {
                                    Image(
                                        bitmap = thumbImage,
                                        contentDescription = null,
                                        contentScale = ContentScale.Crop,
                                        modifier = Modifier.fillMaxSize()
                                    )
                                } else {
                                    Icon(
                                        AppleIcons.MusicNote,
                                        contentDescription = null,
                                        tint = Color.White,
                                        modifier = Modifier.size(20.dp)
                                    )
                                }
                            }

                            Column(
                                Modifier.weight(1f),
                                verticalArrangement = Arrangement.spacedBy(2.dp)
                            ) {
                                Text(
                                    pillMainTitle,
                                    color = Color.White,
                                    fontSize = 14.sp,
                                    fontWeight = FontWeight.Bold,
                                    letterSpacing = (-0.2).sp,
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis
                                )
                                Row(
                                    verticalAlignment = Alignment.CenterVertically,
                                    horizontalArrangement = Arrangement.spacedBy(5.dp)
                                ) {
                                    if (isBuffering) {
                                        CircularProgressIndicator(
                                            modifier = Modifier.size(11.dp),
                                            color = Color.White.copy(alpha = 0.88f),
                                            strokeWidth = 1.6.dp
                                        )
                                    } else {
                                        AudioEqualizerBars(
                                            playing = isPlaying && !audioCardHidden,
                                            color = Color.White,
                                            secondaryColor = Color.White.copy(alpha = 0.86f)
                                        )
                                    }
                                    Text(
                                        pillSub,
                                        color = Color.White.copy(alpha = 0.78f),
                                        fontSize = 12.sp,
                                        fontWeight = FontWeight.Medium,
                                        maxLines = 1,
                                        overflow = TextOverflow.Ellipsis
                                    )
                                }
                            }
                        }

                        // Right controls: PiP Restore | Prominent Solid White Play/Pause | Next
                        Row(
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(6.dp)
                        ) {
                            // Show PiP restore button ONLY when a real video exists (hidden for pure audio like Spotify!)
                            if (s.miniPipHasVideo) {
                                PipActionButton(
                                    contentDescription = "Switch to video PiP",
                                    size = 32.dp,
                                    hapticKind = Hx.WINDOW_OPEN,
                                    background = Color.Transparent,
                                    onClick = { s.miniPipRestoreFromAudioOnly() }
                                ) {
                                    Icon(
                                        AppleIcons.PictureInPictureAlt,
                                        contentDescription = null,
                                        tint = Color.White,
                                        modifier = Modifier.size(19.dp)
                                    )
                                }
                            }

                            PipActionButton(
                                contentDescription = if (isPlaying) "Pause" else "Play",
                                size = 40.dp,
                                hapticKind = if (isPlaying) Hx.TOGGLE_OFF else Hx.TOGGLE_ON,
                                background = Color.White,
                                onClick = { s.miniPipTogglePlay() }
                            ) {
                                AnimatedContent(
                                    targetState = if (isBuffering) 2 else if (isPlaying) 1 else 0,
                                    transitionSpec = {
                                        (fadeIn(tween(85)) + scaleIn(AurexMotion.SpringBloom, initialScale = 0.76f)) togetherWith
                                            (fadeOut(tween(60)) + scaleOut(tween(60), targetScale = 0.76f))
                                    },
                                    label = "audioPillPlayIcon"
                                ) { btnState ->
                                    if (btnState == 2) {
                                        CircularProgressIndicator(
                                            modifier = Modifier.size(18.dp),
                                            color = Color(0xFF0E1015),
                                            strokeWidth = 2.2.dp
                                        )
                                    } else {
                                        Image(
                                            painter = painterResource(if (btnState == 1) R.drawable.ic_pip_pause else R.drawable.ic_pip_play),
                                            contentDescription = null,
                                            colorFilter = ColorFilter.tint(Color(0xFF0E1015)),
                                            modifier = Modifier.size(19.dp)
                                        )
                                    }
                                }
                            }

                            PipActionButton(
                                contentDescription = "Next audio",
                                size = 32.dp,
                                enabled = hasNext,
                                hapticKind = Hx.TAP,
                                background = Color.Transparent,
                                onClick = { s.miniPipPlayNext() }
                            ) {
                                Image(
                                    painter = painterResource(R.drawable.ic_pip_next),
                                    contentDescription = null,
                                    colorFilter = ColorFilter.tint(Color.White),
                                    modifier = Modifier.size(19.dp)
                                )
                            }
                        }
                    }
                }
            }
            return@BoxWithConstraints
        }

        // Animated lift physics on drag & corner resize (no bottom cross button!)
        val windowScaleState = animateFloatAsState(
            when {
                isDragging -> 1.03f
                isResizing -> 1.015f
                else -> 1f
            },
            spring(dampingRatio = 0.78f, stiffness = 560f),
            label = "pipWinScale"
        )
        val borderAlphaState = animateFloatAsState(
            if (isResizing) 0.92f else 0.24f,
            tween(120),
            label = "pipBorderAlpha"
        )
        val isTinyPip = drawnWDp < 176f
        val isSmallPip = drawnWDp < 228f

        // Floating System-PiP-Grade Window:
        // Outer box sits at exact 1:1 native visual size (crisp 16dp corners, 1dp/2dp border, crisp controls),
        // while inner WebView stays permanently fixed at high-res `webBaseW x webBaseH` and GPU-downscales -> ZERO BLINK!
        Box(
            Modifier
                .size(drawnWDp.dp, drawnHDp.dp)
                .graphicsLayer {
                    val e = enterAnim.value.coerceIn(0f, 1f)
                    val curX = if (settlingAnim) xAnim.value else liveX
                    val curY = if (settlingAnim) yAnim.value else liveY
                    val centerExtra = (0.84f + 0.16f * e) * windowScaleState.value
                    val tx = curX + size.width * (1f - centerExtra) * 0.5f
                    val ty = curY + size.height * (1f - centerExtra) * 0.5f
                    xform.drawnX = tx
                    xform.drawnY = ty
                    xform.drawnScale = centerExtra
                    transformOrigin = TransformOrigin(0f, 0f)
                    translationX = tx
                    translationY = ty
                    scaleX = centerExtra
                    scaleY = centerExtra
                    shadowElevation = (if (isDragging || isResizing) 22.dp else 14.dp).toPx()
                    this.shape = shape
                    clip = true
                    alpha = e
                }
                .background(Color.Black, shape)
                .drawWithContent {
                    drawContent()
                    val ba = borderAlphaState.value.coerceIn(0f, 1f)
                    val sw = (if (isResizing) 2.dp else 1.dp).toPx()
                    val cr = CornerRadius(20.dp.toPx())
                    drawRoundRect(
                        color = if (isResizing) style.accent.copy(alpha = ba) else Color.White.copy(alpha = ba),
                        cornerRadius = cr,
                        style = androidx.compose.ui.graphics.drawscope.Stroke(sw)
                    )
                }
        ) {
            // 1. Fixed-Layout High-Res WebView + Pure-GPU Supersampled Scaling (0 WebView relayouts -> 0 resize blink!)
            Box(
                Modifier
                    .fillMaxSize()
                    .clipToBounds(),
                contentAlignment = Alignment.Center
            ) {
                Box(
                    Modifier
                        .requiredSize(webBaseW, webBaseH)
                        .graphicsLayer {
                            val sc = (drawnWDp / webBaseW.value.coerceAtLeast(1f)).coerceAtLeast(0.2f)
                            scaleX = sc
                            scaleY = sc
                        }
                ) {
                    key(pipTab.id) {
                        AndroidView(
                            factory = { ctx ->
                                FrameLayout(ctx).apply { setBackgroundColor(android.graphics.Color.BLACK) }
                            },
                            modifier = Modifier.fillMaxSize(),
                            update = { fl ->
                                val w = pipTab.web ?: return@AndroidView
                                if (fl.getChildAt(0) !== w) {
                                    fl.removeAllViews()
                                    (w.parent as? ViewGroup)?.removeView(w)
                                    fl.addView(w, ViewGroup.LayoutParams(-1, -1))
                                    runCatching {
                                        w.settings.mediaPlaybackRequiresUserGesture = false
                                        (w as? AurexWebView)?.backgroundMediaActive = true
                                        (w as? AurexWebView)?.armBackgroundTransition(4_200L, forcePlaying = true)
                                        w.onResume()
                                        w.resumeTimers()
                                        val js = "(function(){try{var p=window.__lqPip;if(p){p.enter&&p.enter();p.resume&&p.resume();}window.__aurexReport&&window.__aurexReport();}catch(e){}})()"
                                        w.evaluateJavascript(js, null)
                                        w.postDelayed({ runCatching { w.evaluateJavascript("(function(){try{var p=window.__lqPip;if(p&&p.resume)p.resume();}catch(e){}})()", null) } }, 220L)
                                        w.postDelayed({ runCatching { w.evaluateJavascript("(function(){try{var p=window.__lqPip;if(p&&p.resume)p.resume();}catch(e){}})()", null) } }, 620L)
                                    }
                                }
                            }
                        )
                    }
                }
            }

            // 2. Unified Zero-Lag Invariant-Space Gesture Surface (sits UNDER controls -> never blocks Audio/Play/Next!):
            //    - 1-Finger 4-Corner Resize (exact App-Close System PiP feel):
            //        * Hold (120ms) OR pull directly from ANY of the 4 corners -> pins opposite corner & resizes 1:1
            //          smoothly in horizontal, vertical, or diagonal drags (glowing corner arc + haptics!).
            //    - 1-Finger Body Drag -> smooth move + velocity edge-snap + left/right edge stash (NO bottom cross!).
            //    - 2-Finger Pinch-to-Resize (centroid anchor + elastic rubber-band + tier haptics)
            //    - 0ms Instant Tap (controls) + Double-Tap (zero-blink GPU spring Compact <-> Large)
            Box(
                Modifier
                    .fillMaxSize()
                    .pointerInput(pipTab.id) {
                        val tracker = VelocityTracker()
                        val stashPeekPx = with(density) { 28.dp.toPx() }
                        val minSpanPx = with(density) { 36.dp.toPx() }
                        val cornerZoneMaxPx = with(density) { 40.dp.toPx() }
                        val slop = viewConfiguration.touchSlop
                        val cornerHoldMs = 110L
                        var lastTapAtMs = 0L

                        fun toContainer(local: Offset): Offset = Offset(
                            xform.drawnX + local.x * xform.drawnScale,
                            xform.drawnY + local.y * xform.drawnScale
                        )

                        awaitEachGesture {
                            val down = awaitFirstDown(requireUnconsumed = false)
                            if (settlingAnim) {
                                liveW = wAnim.value
                                liveX = xAnim.value
                                liveY = yAnim.value
                                settlingAnim = false
                                scope.launch { wAnim.stop(); xAnim.stop(); yAnim.stop() }
                            }
                            val startDownC = toContainer(down.position)
                            var lastFingerC = startDownC
                            val dragStartLiveX = liveX
                            val dragStartLiveY = liveY
                            tracker.resetTracking()
                            tracker.addPosition(down.uptimeMillis, startDownC)

                            // Clean 4-corner hit zones (36dp, capped at 28% W x 34% H so center body always moves PiP!)
                            val curW0Px = with(density) { liveW.dp.toPx() }.coerceAtLeast(1f)
                            val curH0Px = (curW0Px / aspectNow.coerceAtLeast(0.45f)).coerceAtLeast(1f)
                            val vx0 = (down.position.x * xform.drawnScale).coerceIn(0f, curW0Px)
                            val vy0 = (down.position.y * xform.drawnScale).coerceIn(0f, curH0Px)

                            val cBandX = minOf(cornerZoneMaxPx, curW0Px * 0.30f)
                            val cBandY = minOf(cornerZoneMaxPx, curH0Px * 0.34f)
                            val inCornerL = vx0 <= cBandX
                            val inCornerR = vx0 >= curW0Px - cBandX
                            val inCornerT = vy0 <= cBandY
                            val inCornerB = vy0 >= curH0Px - cBandY
                            val isCornerHit = stashedNow == 0 && (inCornerL || inCornerR) && (inCornerT || inCornerB)
                            val cornerDirX = if (inCornerL) -1 else 1
                            val cornerDirY = if (inCornerT) -1 else 1
                            val downAtWall = android.os.SystemClock.uptimeMillis()

                            var moved = false
                            var pinching = false
                            var cornerResizing = false
                            var hitBound = false
                            var lastTier = -1
                            var upTimeMs = down.uptimeMillis

                            // Pinch baseline
                            var pStartSpan = 1f
                            var pStartW = 200f
                            var pRelX = 0.5f
                            var pRelY = 0.5f

                            // 1-Finger 4-Corner resize baseline (exact opposite-corner anchor + 1:1 C1-smooth tracking!)
                            var cAnchorX = 0f
                            var cAnchorY = 0f
                            var cStartFinger = Offset.Zero
                            var cStartW = 200f

                            fun beginCornerResize(fingerC: Offset, fromHold: Boolean) {
                                cornerResizing = true
                                moved = true
                                isDragging = false
                                isResizing = true
                                showControls = false
                                Haptics.fire(view, if (fromHold) Hx.HOLD else Hx.DRAG_START)

                                val curW = liveW
                                val curWPx = with(density) { curW.dp.toPx() }
                                val curHPx = curWPx / aspectNow.coerceAtLeast(0.45f)
                                cStartW = curW
                                cStartFinger = fingerC
                                activeResizeX = cornerDirX
                                activeResizeY = cornerDirY
                                cAnchorX = if (cornerDirX < 0) liveX + curWPx else liveX
                                cAnchorY = if (cornerDirY < 0) liveY + curHPx else liveY
                                lastTier = pipSizeTier(curW, compactWDpNow, mediumWDpNow, largeWDpNow)
                                resizeBadgeText = when (lastTier) { 0 -> "Small"; 1 -> "Medium"; else -> "Large" }
                            }

                            while (true) {
                                val ev = if (isCornerHit && !moved && !pinching && !cornerResizing) {
                                    val rem = (cornerHoldMs - (android.os.SystemClock.uptimeMillis() - downAtWall)).coerceAtLeast(1L)
                                    val timed = withTimeoutOrNull(rem) { awaitPointerEvent() }
                                    if (timed == null) {
                                        // Held on any of the 4 corners for 120ms -> arm corner resize with crisp haptic!
                                        beginCornerResize(lastFingerC, fromHold = true)
                                        continue
                                    }
                                    timed
                                } else {
                                    awaitPointerEvent()
                                }

                                val pressed = ev.changes.filter { it.pressed }
                                if (pressed.isEmpty()) {
                                    upTimeMs = ev.changes.firstOrNull()?.uptimeMillis ?: android.os.SystemClock.uptimeMillis()
                                    break
                                }

                                if (pressed.size >= 2) {
                                    val c0 = toContainer(pressed[0].position)
                                    val c1 = toContainer(pressed[1].position)
                                    val span = (c0 - c1).getDistance().coerceAtLeast(minSpanPx)
                                    val centroid = (c0 + c1) * 0.5f
                                    ev.changes.forEach { it.consume() }

                                    if (!pinching) {
                                        pinching = true
                                        cornerResizing = false
                                        activeResizeX = 0
                                        activeResizeY = 0
                                        moved = true
                                        isDragging = false
                                        isResizing = true
                                        showControls = false
                                        Haptics.fire(view, Hx.DRAG_START)
                                        if (stashedNow != 0) {
                                            stashedSide = 0
                                            s.miniPipRevive()
                                        }
                                        val curW = liveW
                                        val curWPx = with(density) { curW.dp.toPx() }
                                        val curHPx = curWPx / aspectNow.coerceAtLeast(0.45f)
                                        pStartSpan = span
                                        pStartW = curW
                                        pRelX = ((centroid.x - liveX) / curWPx.coerceAtLeast(1f)).coerceIn(0f, 1f)
                                        pRelY = ((centroid.y - liveY) / curHPx.coerceAtLeast(1f)).coerceIn(0f, 1f)
                                        lastTier = pipSizeTier(curW, compactWDpNow, mediumWDpNow, largeWDpNow)
                                    } else {
                                        val rawW = pStartW * (span / pStartSpan)
                                        val elasticW = pipElasticWidth(rawW, minWDpNow, maxWDpNow)
                                        val atBound = rawW <= minWDpNow || rawW >= maxWDpNow
                                        if (atBound && !hitBound) {
                                            hitBound = true
                                            Haptics.fire(view, Hx.THRESHOLD)
                                        } else if (!atBound) {
                                            hitBound = false
                                        }
                                        val tier = pipSizeTier(elasticW, compactWDpNow, mediumWDpNow, largeWDpNow)
                                        if (tier != lastTier) {
                                            lastTier = tier
                                            Haptics.fire(view, Hx.TICK)
                                        }
                                        resizeBadgeText = when (tier) { 0 -> "Small"; 1 -> "Medium"; else -> "Large" }
                                        val nextWPx = with(density) { elasticW.dp.toPx() }
                                        val nextHPx = nextWPx / aspectNow.coerceAtLeast(0.45f)
                                        val maxXAllow = (fullWPxNow - padHPxNow * 0.5f - nextWPx).coerceAtLeast(minXPxNow * 0.5f)
                                        val maxYAllow = (fullHPxNow - bottomClearPxNow * 0.6f - nextHPx).coerceAtLeast(minYPxNow)
                                        liveW = elasticW
                                        liveX = (centroid.x - pRelX * nextWPx).coerceIn(minXPxNow * 0.5f, maxXAllow)
                                        liveY = (centroid.y - pRelY * nextHPx).coerceIn(minYPxNow, maxYAllow)
                                    }
                                } else if (cornerResizing) {
                                    val ch = pressed.first()
                                    ch.consume()
                                    val curC = toContainer(ch.position)
                                    val a = aspectNow.coerceAtLeast(0.45f)
                                    // Smooth 1:1 outward corner tracking along horizontal, vertical, AND diagonal pulls!
                                    val u = (curC.x - cStartFinger.x) * cornerDirX
                                    val v = (curC.y - cStartFinger.y) * cornerDirY * a
                                    val denom = abs(u) + abs(v)
                                    val deltaWPx = if (denom > 0.001f) (u * abs(u) + v * abs(v)) / denom else 0f
                                    val deltaWDp = with(density) { deltaWPx.toDp().value }
                                    val rawW = cStartW + deltaWDp
                                    val elasticW = pipElasticWidth(rawW, minWDpNow, maxWDpNow)
                                    val atBound = rawW <= minWDpNow || rawW >= maxWDpNow
                                    if (atBound && !hitBound) {
                                        hitBound = true
                                        Haptics.fire(view, Hx.THRESHOLD)
                                    } else if (!atBound) {
                                        hitBound = false
                                    }
                                    val tier = pipSizeTier(elasticW, compactWDpNow, mediumWDpNow, largeWDpNow)
                                    if (tier != lastTier) {
                                        lastTier = tier
                                        Haptics.fire(view, Hx.TICK)
                                    }
                                    resizeBadgeText = when (tier) { 0 -> "Small"; 1 -> "Medium"; else -> "Large" }
                                    val nextWPx = with(density) { elasticW.dp.toPx() }
                                    val nextHPx = nextWPx / a
                                    val maxXAllow = (fullWPxNow - padHPxNow * 0.5f - nextWPx).coerceAtLeast(minXPxNow * 0.5f)
                                    val maxYAllow = (fullHPxNow - bottomClearPxNow * 0.6f - nextHPx).coerceAtLeast(minYPxNow)
                                    val rawX = if (cornerDirX < 0) cAnchorX - nextWPx else cAnchorX
                                    val rawY = if (cornerDirY < 0) cAnchorY - nextHPx else cAnchorY
                                    liveW = elasticW
                                    liveX = rawX.coerceIn(minXPxNow * 0.5f, maxXAllow)
                                    liveY = rawY.coerceIn(minYPxNow, maxYAllow)
                                } else if (!pinching) {
                                    val ch = pressed.first()
                                    val curC = toContainer(ch.position)
                                    lastFingerC = curC
                                    val totalDelta = curC - startDownC
                                    if (!moved && totalDelta.getDistance() > slop) {
                                        if (isCornerHit) {
                                            // Immediate 1-finger corner grab-and-drag -> resizes directly without moving window!
                                            ch.consume()
                                            beginCornerResize(startDownC, fromHold = false)
                                            continue
                                        }
                                        moved = true
                                        isDragging = true
                                        showControls = false
                                        Haptics.fire(view, Hx.DRAG_START)
                                        if (stashedNow != 0) {
                                            stashedSide = 0
                                            s.miniPipRevive()
                                        }
                                    }
                                    if (moved) {
                                        ch.consume()
                                        tracker.addPosition(ch.uptimeMillis, curC)
                                        val curWPx = with(density) { liveW.dp.toPx() }
                                        val curHPx = curWPx / aspectNow.coerceAtLeast(0.45f)
                                        val allowLeft = -curWPx * 0.58f
                                        val allowRight = fullWPxNow - curWPx * 0.42f
                                        val maxYDrag = (fullHPxNow - bottomClearPxNow - curHPx).coerceAtLeast(minYPxNow)
                                        liveX = (dragStartLiveX + totalDelta.x).coerceIn(allowLeft, allowRight)
                                        liveY = (dragStartLiveY + totalDelta.y).coerceIn(minYPxNow, maxYDrag)
                                    }
                                }
                            }

                            if (!moved && !pinching && !cornerResizing) {
                                // 0ms instant tap response (NO 300ms double-tap delay!)
                                val tapDuration = upTimeMs - down.uptimeMillis
                                if (tapDuration < 400L) {
                                    if (stashedNow != 0) {
                                        Haptics.fire(view, Hx.TAP)
                                        val curWPx = with(density) { liveW.dp.toPx() }
                                        val rightEdge = (fullWPxNow - padHPxNow - curWPx).coerceAtLeast(minXPxNow)
                                        val snapX = if (stashedNow < 0) minXPxNow else rightEdge
                                        dockedRight = stashedNow > 0
                                        stashedSide = 0
                                        s.miniPipRevive()
                                        springMoveTo(snapX, liveY)
                                    } else {
                                        val nowTap = android.os.SystemClock.uptimeMillis()
                                        val isDoubleTap = (nowTap - lastTapAtMs) in 40L..260L
                                        if (isDoubleTap) {
                                            lastTapAtMs = 0L
                                            showControls = false
                                            Haptics.fire(view, Hx.THRESHOLD)
                                            val targetW = if (liveW < mediumWDpNow) largeWDpNow else compactWDpNow
                                            val targetWPx = with(density) { targetW.dp.toPx() }
                                            val targetHPx = targetWPx / aspectNow.coerceAtLeast(0.45f)
                                            val maxXNext = (fullWPxNow - padHPxNow - targetWPx).coerceAtLeast(minXPxNow)
                                            val maxYNext = (fullHPxNow - bottomClearPxNow - targetHPx).coerceAtLeast(minYPxNow)
                                            val targetX = if (dockedRightNow) maxXNext else minXPxNow
                                            val targetY = liveY.coerceIn(minYPxNow, maxYNext)
                                            springSettleResize(targetW, targetX, targetY, persistSize = true)
                                        } else {
                                            lastTapAtMs = nowTap
                                            Haptics.fire(view, Hx.TAP)
                                            showControls = !showControlsNow
                                            interactionTick++
                                        }
                                    }
                                }
                            } else if (pinching || cornerResizing) {
                                isResizing = false
                                activeResizeX = 0
                                activeResizeY = 0
                                resizeBadgeText = ""
                                Haptics.fire(view, Hx.DRAG_END)
                                val finalW = pipMagneticSnap(liveW, minWDpNow, compactWDpNow, mediumWDpNow, largeWDpNow, maxWDpNow)
                                val finalWPx = with(density) { finalW.dp.toPx() }
                                val finalHPx = finalWPx / aspectNow.coerceAtLeast(0.45f)
                                val maxXNext = (fullWPxNow - padHPxNow - finalWPx).coerceAtLeast(minXPxNow)
                                val maxYNext = (fullHPxNow - bottomClearPxNow - finalHPx).coerceAtLeast(minYPxNow)
                                val curWPx = with(density) { liveW.dp.toPx() }
                                val snapRight = (liveX + curWPx / 2f) >= fullWPxNow / 2f
                                dockedRight = snapRight
                                val snapX = if (snapRight) maxXNext else minXPxNow
                                val snapY = liveY.coerceIn(minYPxNow, maxYNext)
                                springSettleResize(finalW, snapX, snapY, persistSize = true)
                            } else if (moved) {
                                val vel = tracker.calculateVelocity()
                                isDragging = false
                                val curWPx = with(density) { liveW.dp.toPx() }
                                val curHPx = curWPx / aspectNow.coerceAtLeast(0.45f)
                                val maxXNext = (fullWPxNow - padHPxNow - curWPx).coerceAtLeast(minXPxNow)
                                val maxYNext = (fullHPxNow - bottomClearPxNow - curHPx).coerceAtLeast(minYPxNow)
                                val curX = liveX
                                val curY = liveY.coerceIn(minYPxNow, maxYNext)
                                val stashLeft = curX < -curWPx * 0.28f || (curX < minXPxNow + 8f && vel.x < -1200f)
                                val stashRight = curX > fullWPxNow - curWPx * 0.72f || (curX > maxXNext - 8f && vel.x > 1200f)
                                val targetX = when {
                                    stashLeft -> {
                                        stashedSide = -1
                                        dockedRight = false
                                        Haptics.fire(view, Hx.TICK)
                                        -curWPx + stashPeekPx
                                    }
                                    stashRight -> {
                                        stashedSide = 1
                                        dockedRight = true
                                        Haptics.fire(view, Hx.TICK)
                                        fullWPxNow - stashPeekPx
                                    }
                                    else -> {
                                        stashedSide = 0
                                        Haptics.fire(view, Hx.DRAG_END)
                                        val mid = curX + curWPx / 2f + vel.x * 0.08f
                                        val toRight = mid >= fullWPxNow / 2f
                                        dockedRight = toRight
                                        if (toRight) maxXNext else minXPxNow
                                    }
                                }
                                springMoveTo(targetX, curY)
                            }
                        }
                    }
            )

            // 3. Edge-Stash Chevron Indicator
            AnimatedVisibility(
                visible = stashedSide != 0,
                enter = fadeIn(tween(120)),
                exit = fadeOut(tween(100)),
                modifier = Modifier.fillMaxSize()
            ) {
                Box(
                    Modifier
                        .fillMaxSize()
                        .background(Color.Black.copy(alpha = 0.70f))
                ) {
                    Icon(
                        if (stashedSide < 0) AppleIcons.ChevronRight else AppleIcons.ArrowBack,
                        "Unstash PiP",
                        tint = Color.White,
                        modifier = Modifier
                            .align(if (stashedSide < 0) Alignment.CenterEnd else Alignment.CenterStart)
                            .padding(horizontal = 5.dp)
                            .size(18.dp)
                    )
                }
            }

            // 4. Active Corner Glow Arc (invisible at rest — appears ONLY during corner hold-resize!)
            if (isResizing && activeResizeX != 0 && activeResizeY != 0 && stashedSide == 0) {
                val cornerAlign = when {
                    activeResizeX < 0 && activeResizeY < 0 -> Alignment.TopStart
                    activeResizeX > 0 && activeResizeY < 0 -> Alignment.TopEnd
                    activeResizeX < 0 && activeResizeY > 0 -> Alignment.BottomStart
                    else -> Alignment.BottomEnd
                }
                val arcShape = when {
                    activeResizeX < 0 && activeResizeY < 0 -> RoundedCornerShape(topStart = 14.dp)
                    activeResizeX > 0 && activeResizeY < 0 -> RoundedCornerShape(topEnd = 14.dp)
                    activeResizeX < 0 && activeResizeY > 0 -> RoundedCornerShape(bottomStart = 14.dp)
                    else -> RoundedCornerShape(bottomEnd = 14.dp)
                }
                Box(
                    Modifier
                        .align(cornerAlign)
                        .padding(3.dp)
                        .size(20.dp)
                        .border(2.5.dp, style.accent, arcShape)
                )
            }

            // 5. Live Size Tier Pill (shown ONLY while actively pinching or corner/border hold-resizing)
            AnimatedVisibility(
                visible = isResizing && resizeBadgeText.isNotEmpty() && stashedSide == 0,
                enter = fadeIn(tween(90)) + scaleIn(initialScale = 0.85f),
                exit = fadeOut(tween(120)),
                modifier = Modifier
                    .align(Alignment.TopCenter)
                    .padding(top = 7.dp)
            ) {
                Text(
                    resizeBadgeText,
                    color = Color.White,
                    fontSize = 10.5.sp,
                    fontWeight = FontWeight.SemiBold,
                    modifier = Modifier
                        .clip(Capsule)
                        .background(Color.Black.copy(alpha = 0.64f), Capsule)
                        .padding(horizontal = 8.dp, vertical = 2.dp)
                )
            }

            // 5b. Subtle centered frosted loading indicator while buffering & controls are hidden
            AnimatedVisibility(
                visible = isBuffering && !showControls && !isResizing && stashedSide == 0,
                enter = fadeIn(tween(120)),
                exit = fadeOut(tween(110)),
                modifier = Modifier.align(Alignment.Center)
            ) {
                Box(
                    Modifier
                        .size(38.dp)
                        .clip(CircleShape)
                        .background(Color(0xFF141822).copy(alpha = 0.76f), CircleShape)
                        .border(0.85.dp, Color.White.copy(alpha = 0.28f), CircleShape),
                    contentAlignment = Alignment.Center
                ) {
                    CircularProgressIndicator(Modifier.size(19.dp), color = Color.White, strokeWidth = 2.2.dp)
                }
            }

            // 6. Floating PiP Controls (Top-Left Expand, Top-Right Close, Bottom-Center 3-Button Frosted Pill)
            //    Auto-hides cleanly (2.8s playing / 4.8s paused) and uses generous hit areas so even tiny PiP taps never miss!
            AnimatedVisibility(
                visible = showControls && !isResizing && stashedSide == 0,
                enter = fadeIn(tween(130, easing = AurexMotion.EaseApple)) +
                    scaleIn(AurexMotion.SpringBloom, initialScale = 0.96f),
                exit = fadeOut(tween(125, easing = AurexMotion.EaseExit)),
                modifier = Modifier.fillMaxSize()
            ) {
                val isUltraNarrow = drawnWDp < 156f
                val cornerVisual = when { isUltraNarrow -> 26.dp; isTinyPip -> 28.dp; isSmallPip -> 32.dp; else -> 36.dp }
                val cornerHit = when { isUltraNarrow -> 36.dp; isTinyPip -> 40.dp; isSmallPip -> 42.dp; else -> 46.dp }
                val cornerIcon = when { isUltraNarrow -> 13.5.dp; isTinyPip -> 15.dp; isSmallPip -> 16.5.dp; else -> 18.dp }
                val cornerInset = if (isUltraNarrow || isTinyPip) 2.dp else 4.dp

                val pillH = when { isUltraNarrow -> 36.dp; isTinyPip -> 40.dp; isSmallPip -> 44.dp; else -> 50.dp }
                val playVisual = when { isUltraNarrow -> 30.dp; isTinyPip -> 34.dp; isSmallPip -> 38.dp; else -> 42.dp }
                val sideHitW = when { isUltraNarrow -> 33.dp; isTinyPip -> 38.dp; isSmallPip -> 44.dp; else -> 52.dp }
                val playHitW = when { isUltraNarrow -> 34.dp; isTinyPip -> 38.dp; isSmallPip -> 42.dp; else -> 48.dp }
                val sideIcon = when { isUltraNarrow -> 14.5.dp; isTinyPip -> 16.5.dp; isSmallPip -> 18.5.dp; else -> 20.5.dp }
                val playIcon = when { isUltraNarrow -> 15.5.dp; isTinyPip -> 17.5.dp; isSmallPip -> 19.5.dp; else -> 21.5.dp }
                val pillBottomPad = when { isUltraNarrow -> 5.dp; isTinyPip -> 6.dp; isSmallPip -> 8.dp; else -> 10.dp }

                val glassFill = remember {
                    Brush.verticalGradient(
                        0f to Color(0xFF333741).copy(alpha = 0.84f),
                        0.55f to Color(0xFF21242D).copy(alpha = 0.88f),
                        1f to Color(0xFF151820).copy(alpha = 0.92f)
                    )
                }
                val glassRim = remember {
                    Brush.verticalGradient(
                        0f to Color.White.copy(alpha = 0.44f),
                        0.48f to Color.White.copy(alpha = 0.16f),
                        1f to Color.White.copy(alpha = 0.28f)
                    )
                }
                val blueFill = remember(style.accent) {
                    val lit = androidx.compose.ui.graphics.lerp(style.accent, Color.White, 0.14f)
                    val deep = androidx.compose.ui.graphics.lerp(style.accent, Color.Black, 0.10f)
                    Brush.verticalGradient(0f to lit, 0.55f to style.accent, 1f to deep)
                }
                val blueRim = remember {
                    Brush.verticalGradient(
                        0f to Color.White.copy(alpha = 0.55f),
                        0.5f to Color.White.copy(alpha = 0.14f),
                        1f to Color.White.copy(alpha = 0.22f)
                    )
                }

                Box(
                    Modifier
                        .fillMaxSize()
                        .background(
                            Brush.verticalGradient(
                                0f to Color.Black.copy(alpha = 0.34f),
                                0.42f to Color.Black.copy(alpha = 0.08f),
                                1f to Color.Black.copy(alpha = 0.48f)
                            )
                        )
                ) {
                    // Top-Left: Frosted Glass Expand Circle (oversized 40-46dp corner hit zone!)
                    PipActionButton(
                        contentDescription = "Expand video",
                        size = cornerVisual,
                        hitWidth = cornerHit,
                        hitHeight = cornerHit,
                        hapticKind = Hx.WINDOW_OPEN,
                        backgroundBrush = glassFill,
                        borderBrush = glassRim,
                        modifier = Modifier
                            .align(Alignment.TopStart)
                            .padding(start = cornerInset, top = cornerInset),
                        onClick = { animateClose(returnToTab = true, pauseVideo = false) }
                    ) {
                        Icon(AppleIcons.Fullscreen, null, tint = Color.White, modifier = Modifier.size(cornerIcon))
                    }

                    // Top-Right: Frosted Glass Close Circle (oversized 40-46dp corner hit zone!)
                    PipActionButton(
                        contentDescription = "Close PiP",
                        size = cornerVisual,
                        hitWidth = cornerHit,
                        hitHeight = cornerHit,
                        hapticKind = Hx.WINDOW_CLOSE,
                        backgroundBrush = glassFill,
                        borderBrush = glassRim,
                        modifier = Modifier
                            .align(Alignment.TopEnd)
                            .padding(end = cornerInset, top = cornerInset),
                        onClick = { animateClose(returnToTab = false, pauseVideo = true) }
                    ) {
                        Icon(AppleIcons.Close, null, tint = Color.White, modifier = Modifier.size(cornerIcon))
                    }

                    // Bottom-Center: Compact 3-Button Frosted Glass Capsule [Audio | Apple Blue Play/Pause | Next]
                    Row(
                        Modifier
                            .align(Alignment.BottomCenter)
                            .padding(start = 6.dp, end = 6.dp, bottom = pillBottomPad)
                            .height(pillH)
                            .shadow(10.dp, Capsule, clip = false)
                            .clip(Capsule)
                            .background(glassFill, Capsule)
                            .border(0.95.dp, glassRim, Capsule)
                            .padding(horizontal = if (isUltraNarrow) 2.dp else 4.dp),
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        // Left: Audio-Only Mode (full-height generous hit slot!)
                        PipActionButton(
                            contentDescription = "Audio only",
                            size = sideHitW.coerceAtMost(pillH - 4.dp),
                            hitWidth = sideHitW,
                            hitHeight = pillH,
                            hapticKind = Hx.TOGGLE_ON,
                            background = Color.Transparent,
                            onClick = {
                                showControls = false
                                s.miniPipEnterAudioOnly()
                            }
                        ) {
                            Image(
                                painter = painterResource(R.drawable.ic_pip_audio),
                                contentDescription = null,
                                colorFilter = ColorFilter.tint(Color.White),
                                modifier = Modifier.size(sideIcon)
                            )
                        }

                        // Center: Prominent Apple System Blue Play / Pause Circle
                        PipActionButton(
                            contentDescription = if (isPlaying) "Pause" else "Play",
                            size = playVisual,
                            hitWidth = playHitW,
                            hitHeight = pillH,
                            hapticKind = if (isPlaying) Hx.TOGGLE_OFF else Hx.TOGGLE_ON,
                            backgroundBrush = blueFill,
                            borderBrush = blueRim,
                            onClick = {
                                interactionTick++
                                s.miniPipTogglePlay()
                            }
                        ) {
                            AnimatedContent(
                                targetState = if (isBuffering) 2 else if (isPlaying) 1 else 0,
                                transitionSpec = {
                                    (fadeIn(tween(85)) + scaleIn(AurexMotion.SpringBloom, initialScale = 0.76f)) togetherWith
                                        (fadeOut(tween(60)) + scaleOut(tween(60), targetScale = 0.76f))
                                },
                                label = "pipPlayIcon"
                            ) { btnState ->
                                if (btnState == 2) {
                                    CircularProgressIndicator(
                                        modifier = Modifier.size(playIcon),
                                        color = Color.White,
                                        strokeWidth = 2.2.dp
                                    )
                                } else {
                                    Image(
                                        painter = painterResource(if (btnState == 1) R.drawable.ic_pip_pause else R.drawable.ic_pip_play),
                                        contentDescription = null,
                                        colorFilter = ColorFilter.tint(Color.White),
                                        modifier = Modifier.size(playIcon)
                                    )
                                }
                            }
                        }

                        // Right: Next Video (full-height generous hit slot!)
                        PipActionButton(
                            contentDescription = "Next video",
                            size = sideHitW.coerceAtMost(pillH - 4.dp),
                            hitWidth = sideHitW,
                            hitHeight = pillH,
                            enabled = hasNext,
                            hapticKind = Hx.TAP,
                            background = Color.Transparent,
                            onClick = {
                                interactionTick++
                                s.miniPipPlayNext()
                            }
                        ) {
                            Image(
                                painter = painterResource(R.drawable.ic_pip_next),
                                contentDescription = null,
                                colorFilter = ColorFilter.tint(Color.White),
                                modifier = Modifier.size(sideIcon)
                            )
                        }
                    }
                }
            }
        }
    }
}


/**
 * GPU-native 120 FPS In-App Floating Video PiP for Aurex Player (`LocalVideoPip`):
 *  - Preserves EXACT screen-space position & size when silently converted from External System PiP
 *    (zero jump, zero controls flash, zero black frame via 1-VSync `TextureView` handoff).
 *  - Full feature parity with `MiniPipOverlay`:
 *      * 1-Finger 4-Corner Resize (hold 110ms OR grab-drag ANY of the 4 corners -> opposite corner pinned,
 *        glowing accent corner arc, Small/Medium/Large live size badge, elastic rubber-band, haptics!)
 *      * 2-Finger Pinch-to-Resize (centroid-anchored + elastic bounds + tier haptics)
 *      * 1-Finger Body Drag + VelocityTracker fling + spring edge-dock + left/right edge-stash
 *      * Instant Tap (controls) + Double-Tap (expand to Aurex Video Player)
 */
@Composable
internal fun LocalVideoPipOverlay(
    bottomClearDp: Dp = 92.dp
) {
    val ctx = LocalContext.current
    val view = LocalView.current
    val style = LocalGlassStyle.current
    val scope = rememberCoroutineScope()
    val exo = LocalVideoPip.player ?: return
    val isPlaying = LocalVideoPip.isPlaying
    val isBuffering = LocalVideoPip.isBuffering
    val hasNext = LocalVideoPip.hasNext
    val aspect by animateFloatAsState(
        LocalVideoPip.aspectRatio.coerceIn(0.55f, 2.25f),
        AurexMotion.SpringFluid,
        label = "localPipAspect"
    )
    val isPortraitVideo = aspect < 0.92f

    // Consume silent adoption ONCE on mount: External -> Internal PiP mounts seamlessly in-place!
    val silentAdopt = remember { LocalVideoPip.consumeSilentAdopt() }
    var showControls by remember { mutableStateOf(!silentAdopt) }
    var interactionTick by remember { mutableIntStateOf(0) }
    var isDragging by remember { mutableStateOf(false) }
    var isResizing by remember { mutableStateOf(false) }
    var settlingAnim by remember { mutableStateOf(false) }
    var activeResizeX by remember { mutableIntStateOf(0) }
    var activeResizeY by remember { mutableIntStateOf(0) }
    var resizeBadgeText by remember { mutableStateOf("") }
    var dockedRight by remember { mutableStateOf(LocalVideoPip.savedDockedRight) }
    var stashedSide by remember { mutableIntStateOf(if (silentAdopt) 0 else LocalVideoPip.savedStashedSide) }

    LaunchedEffect(showControls, interactionTick, isPlaying, isDragging, isResizing) {
        if (showControls && isPlaying && !isDragging && !isResizing) {
            delay(2_800L)
            showControls = false
        }
    }

    val density = LocalDensity.current
    val statusTopPx = WindowInsets.statusBars.getTop(density)
    val rootScreenLoc = remember { IntArray(2) }
    runCatching { view.getLocationOnScreen(rootScreenLoc) }
    var containerScreenX by remember { mutableFloatStateOf(rootScreenLoc[0].toFloat()) }
    var containerScreenY by remember { mutableFloatStateOf((rootScreenLoc[1] + statusTopPx).toFloat()) }

    BoxWithConstraints(
        Modifier
            .fillMaxSize()
            .statusBarsPadding()
            .navigationBarsPadding()
            .onGloballyPositioned { coords ->
                runCatching { view.getLocationOnScreen(rootScreenLoc) }
                val rootPos = coords.positionInRoot()
                containerScreenX = rootScreenLoc[0] + rootPos.x
                containerScreenY = rootScreenLoc[1] + rootPos.y
            }
    ) {
        val padH = 12.dp
        val padV = 12.dp
        val padHPx = with(density) { padH.toPx() }
        val padVPx = with(density) { padV.toPx() }
        val stashPeekPx = with(density) { 28.dp.toPx() }
        val fullWPx = constraints.maxWidth.toFloat()
        val fullHPx = constraints.maxHeight.toFloat()
        val availW = (maxWidth - padH * 2).coerceAtLeast(160.dp)
        val availH = (maxHeight - padV * 2).coerceAtLeast(160.dp)
        val bottomGuardPx = with(density) { bottomClearDp.toPx() }

        // Aspect-locked size bounds (exact same tier math as MiniPipOverlay!)
        val minHFloor = if (isPortraitVideo) 136.dp else 96.dp
        val minWFloor = if (isPortraitVideo) 124.dp else 168.dp
        val maxAllowedH = (availH - bottomClearDp - 20.dp).coerceAtLeast(minHFloor)
        val rawMaxW = if (isPortraitVideo) minOf(232.dp, availW * 0.68f) else minOf(364.dp, availW)
        val effectiveMaxW = minOf(rawMaxW, maxAllowedH * aspect).coerceAtLeast(minWFloor)
        val minW = maxOf(minWFloor, minHFloor * aspect).coerceAtMost(effectiveMaxW)
        val compactW = (if (isPortraitVideo) 142.dp else 210.dp).coerceIn(minW, effectiveMaxW)
        val largeW = (if (isPortraitVideo) minOf(216.dp, effectiveMaxW) else minOf(336.dp, effectiveMaxW)).coerceIn(compactW, effectiveMaxW)
        val mediumW = ((compactW + largeW) / 2f).coerceIn(minW, effectiveMaxW)

        val preservedRect = remember { LocalVideoPip.savedScreenRect }
        val initWDp = remember {
            val fromRect = preservedRect?.let { r ->
                if (r.width() > 40) (r.width() / density.density) else 0f
            } ?: 0f
            val base = when {
                fromRect > 0f -> fromRect
                LocalVideoPip.savedWidthDp > 0f -> LocalVideoPip.savedWidthDp
                else -> compactW.value
            }
            base.coerceIn(minW.value, effectiveMaxW.value)
        }

        val initWPx = with(density) { initWDp.dp.toPx() }
        val initHPx = initWPx / aspect
        val initMaxXPx = (fullWPx - padHPx - initWPx).coerceAtLeast(padHPx)
        val initMaxYPx = (fullHPx - bottomGuardPx - initHPx).coerceAtLeast(padVPx)

        // Frame-0 exact screen-space coordinate mapping: External PiP stays at the EXACT same pixel!
        val initPos = remember {
            val r = preservedRect
            if (r != null && r.width() > 40 && r.height() > 40) {
                val rawX = (r.left - containerScreenX).coerceIn(padHPx, initMaxXPx)
                val rawY = (r.top - containerScreenY).coerceIn(padVPx, (fullHPx - initHPx).coerceAtLeast(padVPx))
                val rightSide = ((r.left + r.right) * 0.5f) >= (containerScreenX + fullWPx * 0.5f)
                dockedRight = rightSide
                rawX to rawY
            } else {
                val tx = if (dockedRight) initMaxXPx else padHPx
                tx to initMaxYPx
            }
        }

        var liveW by remember { mutableFloatStateOf(initWDp) }
        var liveX by remember { mutableFloatStateOf(initPos.first) }
        var liveY by remember { mutableFloatStateOf(initPos.second) }
        val wAnim = remember { Animatable(initWDp) }
        val xAnim = remember { Animatable(initPos.first) }
        val yAnim = remember { Animatable(initPos.second) }
        val xform = remember { PipTransformBox() }

        val drawnWDp = (if (settlingAnim) wAnim.value else liveW)
            .coerceIn(minW.value * 0.85f, effectiveMaxW.value * 1.12f)
        val drawnHDp = (drawnWDp / aspect).coerceAtLeast(48f)
        val cardWPx = with(density) { drawnWDp.dp.toPx() }
        val cardHPx = with(density) { drawnHDp.dp.toPx() }
        val maxXPx = (fullWPx - padHPx - cardWPx).coerceAtLeast(padHPx)
        val maxYPx = (fullHPx - bottomGuardPx - cardHPx).coerceAtLeast(padVPx)

        val enterAnim = remember { Animatable(if (silentAdopt) 1f else 0f) }

        fun syncPersistedBounds(cx: Float, cy: Float, wDpVal: Float) {
            val cwPx = with(density) { wDpVal.dp.toPx() }
            val chPx = cwPx / aspect.coerceAtLeast(0.45f)
            val sl = (containerScreenX + cx).roundToInt()
            val st = (containerScreenY + cy).roundToInt()
            LocalVideoPip.recordScreenBounds(
                rect = android.graphics.Rect(sl, st, sl + cwPx.roundToInt(), st + chPx.roundToInt()),
                widthDp = wDpVal,
                dockedRight = dockedRight,
                stashedSide = stashedSide
            )
        }

        LaunchedEffect(Unit) {
            if (!silentAdopt) {
                Haptics.fire(view, Hx.WINDOW_OPEN)
                enterAnim.animateTo(1f, AurexMotion.SpringBloom)
            }
            if (liveY > maxYPx + 2f) {
                settlingAnim = true
                yAnim.snapTo(liveY)
                yAnim.animateTo(maxYPx, AurexMotion.SpringFluid)
                liveY = maxYPx
                settlingAnim = false
                syncPersistedBounds(liveX, liveY, liveW)
            }
        }

        // Reconcile smoothly on rotation / toolbar height / stash changes (never jumps during silent adopt!)
        var firstReconcile by remember { mutableStateOf(true) }
        LaunchedEffect(fullWPx, fullHPx, bottomClearDp, isPortraitVideo, stashedSide) {
            if (firstReconcile) {
                firstReconcile = false
                syncPersistedBounds(liveX, liveY, liveW)
                return@LaunchedEffect
            }
            if (!isDragging && !isResizing && !settlingAnim) {
                val safeW = liveW.coerceIn(minW.value, effectiveMaxW.value)
                val wPx = with(density) { safeW.dp.toPx() }
                val hPx = wPx / aspect.coerceAtLeast(0.45f)
                val mx = (fullWPx - padHPx - wPx).coerceAtLeast(padHPx)
                val my = (fullHPx - bottomGuardPx - hPx).coerceAtLeast(padVPx)
                val tx = when (stashedSide) {
                    -1 -> -wPx + stashPeekPx
                    1 -> fullWPx - stashPeekPx
                    else -> if (dockedRight) mx else padHPx
                }
                val ty = liveY.coerceIn(padVPx, my)
                liveW = safeW; liveX = tx; liveY = ty
                wAnim.snapTo(safeW); xAnim.snapTo(tx); yAnim.snapTo(ty)
                syncPersistedBounds(tx, ty, safeW)
            }
        }

        val fullWPxNow by rememberUpdatedState(fullWPx)
        val fullHPxNow by rememberUpdatedState(fullHPx)
        val padHPxNow by rememberUpdatedState(padHPx)
        val minXPxNow by rememberUpdatedState(padHPx)
        val minYPxNow by rememberUpdatedState(padVPx)
        val bottomClearPxNow by rememberUpdatedState(bottomGuardPx)
        val minWDpNow by rememberUpdatedState(minW.value)
        val maxWDpNow by rememberUpdatedState(effectiveMaxW.value)
        val compactWDpNow by rememberUpdatedState(compactW.value)
        val mediumWDpNow by rememberUpdatedState(mediumW.value)
        val largeWDpNow by rememberUpdatedState(largeW.value)
        val aspectNow by rememberUpdatedState(aspect)
        val stashedNow by rememberUpdatedState(stashedSide)
        val dockedRightNow by rememberUpdatedState(dockedRight)

        val liftScale by animateFloatAsState(
            when {
                isDragging -> 1.032f
                isResizing -> 1.015f
                else -> 1f
            },
            AurexMotion.SpringSnappy,
            label = "localPipLift"
        )
        val borderAlpha by animateFloatAsState(
            if (isResizing) 0.92f else 0.28f,
            tween(120),
            label = "localPipBorderAlpha"
        )

        val cardShape = RoundedCornerShape(20.dp)
        val glassFill = remember {
            Brush.verticalGradient(listOf(Color(0xB8181A22), Color(0xCC0D0E14)))
        }
        val glassRim = remember {
            Brush.verticalGradient(listOf(Color.White.copy(alpha = 0.36f), Color.White.copy(alpha = 0.14f)))
        }
        val blueFill = remember {
            Brush.verticalGradient(listOf(Color(0xFF2898FF), Color(0xFF0A84FF)))
        }
        val blueRim = remember {
            Brush.verticalGradient(listOf(Color.White.copy(alpha = 0.45f), Color.White.copy(alpha = 0.14f)))
        }

        fun animateCloseOut(openFull: Boolean) {
            Haptics.fire(view, if (openFull) Hx.WINDOW_OPEN else Hx.WINDOW_CLOSE)
            if (openFull) {
                LocalVideoPip.openFullPlayer(ctx)
                return
            }
            scope.launch {
                enterAnim.animateTo(0f, tween(95, easing = AurexMotion.EaseExit))
                LocalVideoPip.close()
            }
        }

        fun settleToBounds(targetW: Float, targetX: Float, targetY: Float, saveW: Float = targetW) {
            val startW = liveW
            val startX = liveX
            val startY = liveY
            scope.launch {
                wAnim.snapTo(startW)
                xAnim.snapTo(startX)
                yAnim.snapTo(startY)
                settlingAnim = true
                val jw = launch { wAnim.animateTo(targetW, AurexMotion.SpringFluid) }
                val jx = launch { xAnim.animateTo(targetX, AurexMotion.SpringFluid) }
                val jy = launch { yAnim.animateTo(targetY, AurexMotion.SpringFluid) }
                jw.join(); jx.join(); jy.join()
                liveW = targetW
                liveX = targetX
                liveY = targetY
                settlingAnim = false
                syncPersistedBounds(targetX, targetY, saveW)
            }
        }

        Box(
            Modifier
                .graphicsLayer {
                    val p = enterAnim.value.coerceIn(0f, 1.04f)
                    val curX = if (settlingAnim) xAnim.value else liveX
                    val curY = if (settlingAnim) yAnim.value else liveY
                    val sc = (0.88f + 0.12f * p) * liftScale
                    xform.drawnX = curX
                    xform.drawnY = curY
                    xform.drawnScale = sc
                    translationX = curX
                    translationY = curY
                    scaleX = sc
                    scaleY = sc
                    alpha = p.coerceIn(0f, 1f)
                    shadowElevation = (if (isDragging || isResizing) 22.dp else 14.dp).toPx()
                    shape = cardShape
                    clip = true
                }
                .size(drawnWDp.dp, drawnHDp.dp)
                .background(Color.Black, cardShape)
                .drawWithContent {
                    drawContent()
                    val sw = (if (isResizing) 2.dp else 1.dp).toPx()
                    val cr = CornerRadius(20.dp.toPx())
                    drawRoundRect(
                        color = if (isResizing) style.accent.copy(alpha = borderAlpha) else Color.White.copy(alpha = borderAlpha),
                        cornerRadius = cr,
                        style = androidx.compose.ui.graphics.drawscope.Stroke(sw)
                    )
                }
        ) {
            // 1. GPU-native TextureView: zero HWC lag, perfect rounded corners & 1-VSync silent adoption!
            AndroidView(
                factory = { c ->
                    android.view.TextureView(c).apply {
                        val tv = this
                        surfaceTextureListener = object : android.view.TextureView.SurfaceTextureListener {
                            override fun onSurfaceTextureAvailable(st: android.graphics.SurfaceTexture, w: Int, h: Int) {
                                tv.tag = exo
                                runCatching { exo.setVideoTextureView(tv) }
                                LocalVideoPip.notifyInternalSurfaceReady()
                            }
                            override fun onSurfaceTextureSizeChanged(st: android.graphics.SurfaceTexture, w: Int, h: Int) = Unit
                            override fun onSurfaceTextureDestroyed(st: android.graphics.SurfaceTexture): Boolean = true
                            override fun onSurfaceTextureUpdated(st: android.graphics.SurfaceTexture) {
                                LocalVideoPip.notifyInternalSurfaceReady()
                            }
                        }
                        if (isAvailable) {
                            tag = exo
                            runCatching { exo.setVideoTextureView(this) }
                            LocalVideoPip.notifyInternalSurfaceReady()
                        }
                    }
                },
                update = { tv ->
                    if (tv.isAvailable && tv.tag !== exo) {
                        tv.tag = exo
                        runCatching { exo.setVideoTextureView(tv) }
                        LocalVideoPip.notifyInternalSurfaceReady()
                    }
                },
                modifier = Modifier.fillMaxSize()
            )

            // 2. Unified Gesture Surface (under controls): 1-Finger 4-Corner Resize + 2-Finger Pinch + Body Drag/Stash + Tap/DoubleTap
            Box(
                Modifier
                    .fillMaxSize()
                    .pointerInput(Unit) {
                        val tracker = androidx.compose.ui.input.pointer.util.VelocityTracker()
                        val minSpanPx = with(density) { 36.dp.toPx() }
                        val cornerZoneMaxPx = with(density) { 40.dp.toPx() }
                        val slop = viewConfiguration.touchSlop
                        val cornerHoldMs = 110L
                        var lastTapAtMs = 0L

                        fun toContainer(local: Offset): Offset = Offset(
                            xform.drawnX + local.x * xform.drawnScale,
                            xform.drawnY + local.y * xform.drawnScale
                        )

                        awaitEachGesture {
                            val down = awaitFirstDown(requireUnconsumed = false)
                            if (settlingAnim) {
                                liveW = wAnim.value
                                liveX = xAnim.value
                                liveY = yAnim.value
                                settlingAnim = false
                                scope.launch { wAnim.stop(); xAnim.stop(); yAnim.stop() }
                            }
                            val startDownC = toContainer(down.position)
                            var lastFingerC = startDownC
                            val dragStartLiveX = liveX
                            val dragStartLiveY = liveY
                            tracker.resetTracking()
                            tracker.addPosition(down.uptimeMillis, startDownC)

                            val curW0Px = with(density) { liveW.dp.toPx() }.coerceAtLeast(1f)
                            val curH0Px = (curW0Px / aspectNow.coerceAtLeast(0.45f)).coerceAtLeast(1f)
                            val vx0 = (down.position.x * xform.drawnScale).coerceIn(0f, curW0Px)
                            val vy0 = (down.position.y * xform.drawnScale).coerceIn(0f, curH0Px)

                            val cBandX = minOf(cornerZoneMaxPx, curW0Px * 0.30f)
                            val cBandY = minOf(cornerZoneMaxPx, curH0Px * 0.34f)
                            val inCornerL = vx0 <= cBandX
                            val inCornerR = vx0 >= curW0Px - cBandX
                            val inCornerT = vy0 <= cBandY
                            val inCornerB = vy0 >= curH0Px - cBandY
                            val isCornerHit = stashedNow == 0 && (inCornerL || inCornerR) && (inCornerT || inCornerB)
                            val cornerDirX = if (inCornerL) -1 else 1
                            val cornerDirY = if (inCornerT) -1 else 1
                            val downAtWall = android.os.SystemClock.uptimeMillis()

                            var moved = false
                            var pinching = false
                            var cornerResizing = false
                            var hitBound = false
                            var stashArmed = false
                            var lastTier = -1
                            var upTimeMs = down.uptimeMillis

                            var pStartSpan = 1f
                            var pStartW = 200f
                            var pRelX = 0.5f
                            var pRelY = 0.5f

                            var cAnchorX = 0f
                            var cAnchorY = 0f
                            var cStartFinger = Offset.Zero
                            var cStartW = 200f

                            fun beginCornerResize(fingerC: Offset, fromHold: Boolean) {
                                cornerResizing = true
                                moved = true
                                isDragging = false
                                isResizing = true
                                showControls = false
                                Haptics.fire(view, if (fromHold) Hx.HOLD else Hx.DRAG_START)

                                val curW = liveW
                                val curWPx = with(density) { curW.dp.toPx() }
                                val curHPx = curWPx / aspectNow.coerceAtLeast(0.45f)
                                cStartW = curW
                                cStartFinger = fingerC
                                activeResizeX = cornerDirX
                                activeResizeY = cornerDirY
                                cAnchorX = if (cornerDirX < 0) liveX + curWPx else liveX
                                cAnchorY = if (cornerDirY < 0) liveY + curHPx else liveY
                                lastTier = pipSizeTier(curW, compactWDpNow, mediumWDpNow, largeWDpNow)
                                resizeBadgeText = when (lastTier) { 0 -> "Small"; 1 -> "Medium"; else -> "Large" }
                            }

                            while (true) {
                                val ev = if (isCornerHit && !moved && !pinching && !cornerResizing) {
                                    val rem = (cornerHoldMs - (android.os.SystemClock.uptimeMillis() - downAtWall)).coerceAtLeast(1L)
                                    val timed = withTimeoutOrNull(rem) { awaitPointerEvent() }
                                    if (timed == null) {
                                        beginCornerResize(lastFingerC, fromHold = true)
                                        continue
                                    }
                                    timed
                                } else {
                                    awaitPointerEvent()
                                }

                                val pressed = ev.changes.filter { it.pressed }
                                if (pressed.isEmpty()) {
                                    upTimeMs = ev.changes.firstOrNull()?.uptimeMillis ?: android.os.SystemClock.uptimeMillis()
                                    break
                                }

                                if (pressed.size >= 2) {
                                    val c0 = toContainer(pressed[0].position)
                                    val c1 = toContainer(pressed[1].position)
                                    val span = (c0 - c1).getDistance().coerceAtLeast(minSpanPx)
                                    val centroid = (c0 + c1) * 0.5f
                                    ev.changes.forEach { it.consume() }

                                    if (!pinching) {
                                        pinching = true
                                        cornerResizing = false
                                        activeResizeX = 0
                                        activeResizeY = 0
                                        moved = true
                                        isDragging = false
                                        isResizing = true
                                        showControls = false
                                        Haptics.fire(view, Hx.DRAG_START)
                                        if (stashedNow != 0) stashedSide = 0
                                        val curW = liveW
                                        val curWPx = with(density) { curW.dp.toPx() }
                                        val curHPx = curWPx / aspectNow.coerceAtLeast(0.45f)
                                        pStartSpan = span
                                        pStartW = curW
                                        pRelX = ((centroid.x - liveX) / curWPx.coerceAtLeast(1f)).coerceIn(0f, 1f)
                                        pRelY = ((centroid.y - liveY) / curHPx.coerceAtLeast(1f)).coerceIn(0f, 1f)
                                        lastTier = pipSizeTier(curW, compactWDpNow, mediumWDpNow, largeWDpNow)
                                    } else {
                                        val rawW = pStartW * (span / pStartSpan)
                                        val elasticW = pipElasticWidth(rawW, minWDpNow, maxWDpNow)
                                        val atBound = rawW <= minWDpNow || rawW >= maxWDpNow
                                        if (atBound && !hitBound) {
                                            hitBound = true
                                            Haptics.fire(view, Hx.THRESHOLD)
                                        } else if (!atBound) {
                                            hitBound = false
                                        }
                                        val tier = pipSizeTier(elasticW, compactWDpNow, mediumWDpNow, largeWDpNow)
                                        if (tier != lastTier) {
                                            lastTier = tier
                                            Haptics.fire(view, Hx.TICK)
                                        }
                                        resizeBadgeText = when (tier) { 0 -> "Small"; 1 -> "Medium"; else -> "Large" }
                                        val nextWPx = with(density) { elasticW.dp.toPx() }
                                        val nextHPx = nextWPx / aspectNow.coerceAtLeast(0.45f)
                                        val maxXAllow = (fullWPxNow - padHPxNow * 0.5f - nextWPx).coerceAtLeast(minXPxNow * 0.5f)
                                        val maxYAllow = (fullHPxNow - bottomClearPxNow * 0.6f - nextHPx).coerceAtLeast(minYPxNow)
                                        liveW = elasticW
                                        liveX = (centroid.x - pRelX * nextWPx).coerceIn(minXPxNow * 0.5f, maxXAllow)
                                        liveY = (centroid.y - pRelY * nextHPx).coerceIn(minYPxNow, maxYAllow)
                                    }
                                } else if (cornerResizing) {
                                    val ch = pressed.first()
                                    ch.consume()
                                    val curC = toContainer(ch.position)
                                    val a = aspectNow.coerceAtLeast(0.45f)
                                    val u = (curC.x - cStartFinger.x) * cornerDirX
                                    val v = (curC.y - cStartFinger.y) * cornerDirY * a
                                    val denom = abs(u) + abs(v)
                                    val deltaWPx = if (denom > 0.001f) (u * abs(u) + v * abs(v)) / denom else 0f
                                    val deltaWDp = with(density) { deltaWPx.toDp().value }
                                    val rawW = cStartW + deltaWDp
                                    val elasticW = pipElasticWidth(rawW, minWDpNow, maxWDpNow)
                                    val atBound = rawW <= minWDpNow || rawW >= maxWDpNow
                                    if (atBound && !hitBound) {
                                        hitBound = true
                                        Haptics.fire(view, Hx.THRESHOLD)
                                    } else if (!atBound) {
                                        hitBound = false
                                    }
                                    val tier = pipSizeTier(elasticW, compactWDpNow, mediumWDpNow, largeWDpNow)
                                    if (tier != lastTier) {
                                        lastTier = tier
                                        Haptics.fire(view, Hx.TICK)
                                    }
                                    resizeBadgeText = when (tier) { 0 -> "Small"; 1 -> "Medium"; else -> "Large" }
                                    val nextWPx = with(density) { elasticW.dp.toPx() }
                                    val nextHPx = nextWPx / a
                                    val maxXAllow = (fullWPxNow - padHPxNow * 0.5f - nextWPx).coerceAtLeast(minXPxNow * 0.5f)
                                    val maxYAllow = (fullHPxNow - bottomClearPxNow * 0.6f - nextHPx).coerceAtLeast(minYPxNow)
                                    val rawX = if (cornerDirX < 0) cAnchorX - nextWPx else cAnchorX
                                    val rawY = if (cornerDirY < 0) cAnchorY - nextHPx else cAnchorY
                                    liveW = elasticW
                                    liveX = rawX.coerceIn(minXPxNow * 0.5f, maxXAllow)
                                    liveY = rawY.coerceIn(minYPxNow, maxYAllow)
                                } else if (!pinching) {
                                    val ch = pressed.first()
                                    val curC = toContainer(ch.position)
                                    lastFingerC = curC
                                    val totalDelta = curC - startDownC
                                    if (!moved && totalDelta.getDistance() > slop) {
                                        if (isCornerHit) {
                                            ch.consume()
                                            beginCornerResize(startDownC, fromHold = false)
                                            continue
                                        }
                                        moved = true
                                        isDragging = true
                                        showControls = false
                                        Haptics.fire(view, Hx.DRAG_START)
                                        if (stashedNow != 0) stashedSide = 0
                                    }
                                    if (moved) {
                                        ch.consume()
                                        tracker.addPosition(ch.uptimeMillis, curC)
                                        val curWPx = with(density) { liveW.dp.toPx() }
                                        val curHPx = curWPx / aspectNow.coerceAtLeast(0.45f)
                                        val allowLeft = -curWPx * 0.58f
                                        val allowRight = fullWPxNow - curWPx * 0.42f
                                        val maxYDrag = (fullHPxNow - bottomClearPxNow - curHPx).coerceAtLeast(minYPxNow)
                                        liveX = (dragStartLiveX + totalDelta.x).coerceIn(allowLeft, allowRight)
                                        liveY = (dragStartLiveY + totalDelta.y).coerceIn(minYPxNow, maxYDrag)
                                        val nearStash = liveX < -curWPx * 0.22f || liveX > (fullWPxNow - padHPxNow - curWPx) + curWPx * 0.22f
                                        if (nearStash && !stashArmed) {
                                            Haptics.fire(view, Hx.THRESHOLD)
                                            stashArmed = true
                                        } else if (!nearStash) {
                                            stashArmed = false
                                        }
                                    }
                                }
                            }

                            if (!moved && !pinching && !cornerResizing) {
                                if (stashedNow != 0) {
                                    val pullRight = stashedNow > 0
                                    stashedSide = 0
                                    dockedRight = pullRight
                                    Haptics.fire(view, Hx.TICK)
                                    val wPx = with(density) { liveW.dp.toPx() }
                                    val hPx = wPx / aspectNow.coerceAtLeast(0.45f)
                                    val mx = (fullWPxNow - padHPxNow - wPx).coerceAtLeast(minXPxNow)
                                    val my = (fullHPxNow - bottomClearPxNow - hPx).coerceAtLeast(minYPxNow)
                                    settleToBounds(liveW, if (pullRight) mx else minXPxNow, liveY.coerceIn(minYPxNow, my))
                                    showControls = true
                                    interactionTick++
                                } else if (upTimeMs - lastTapAtMs in 40L..290L) {
                                    lastTapAtMs = 0L
                                    animateCloseOut(openFull = true)
                                } else {
                                    lastTapAtMs = upTimeMs
                                    Haptics.fire(view, Hx.TAP)
                                    showControls = !showControls
                                    interactionTick++
                                }
                            } else if (pinching || cornerResizing) {
                                isResizing = false
                                activeResizeX = 0
                                activeResizeY = 0
                                resizeBadgeText = ""
                                val finalW = liveW.coerceIn(minWDpNow, maxWDpNow)
                                val wPx = with(density) { finalW.dp.toPx() }
                                val hPx = wPx / aspectNow.coerceAtLeast(0.45f)
                                val mx = (fullWPxNow - padHPxNow - wPx).coerceAtLeast(minXPxNow)
                                val my = (fullHPxNow - bottomClearPxNow - hPx).coerceAtLeast(minYPxNow)
                                val snapRight = (liveX + wPx * 0.5f) >= (fullWPxNow * 0.5f)
                                dockedRight = snapRight
                                Haptics.fire(view, Hx.DRAG_END)
                                settleToBounds(finalW, if (snapRight) mx else minXPxNow, liveY.coerceIn(minYPxNow, my), finalW)
                            } else {
                                isDragging = false
                                val vel = tracker.calculateVelocity()
                                val wPx = with(density) { liveW.dp.toPx() }
                                val hPx = wPx / aspectNow.coerceAtLeast(0.45f)
                                val mx = (fullWPxNow - padHPxNow - wPx).coerceAtLeast(minXPxNow)
                                val my = (fullHPxNow - bottomClearPxNow - hPx).coerceAtLeast(minYPxNow)
                                val projX = liveX + vel.x * 0.14f
                                val projY = (liveY + vel.y * 0.14f).coerceIn(minYPxNow, my)
                                val stashLeft = liveX < -wPx * 0.22f || (liveX < minXPxNow * 2f && vel.x < -1100f)
                                val stashRight = liveX > mx + wPx * 0.22f || (liveX > mx - padHPxNow * 2f && vel.x > 1100f)
                                val nextStash = when {
                                    stashLeft -> -1
                                    stashRight -> 1
                                    else -> 0
                                }
                                stashedSide = nextStash
                                if (nextStash == 0) {
                                    dockedRight = (projX + wPx * 0.5f) >= (fullWPxNow * 0.5f)
                                }
                                val targetX = when (nextStash) {
                                    -1 -> -wPx + stashPeekPx
                                    1 -> fullWPxNow - stashPeekPx
                                    else -> if (dockedRightNow || dockedRight) mx else minXPxNow
                                }
                                val finalX = if (nextStash == 0) (if (dockedRight) mx else minXPxNow) else targetX
                                Haptics.fire(view, if (nextStash != 0) Hx.THRESHOLD else Hx.TICK)
                                settleToBounds(liveW, finalX, projY)
                            }
                        }
                    }
            )

            // 3. Active Corner Glow Arc (appears ONLY during 1-finger corner resize!)
            if (isResizing && activeResizeX != 0 && activeResizeY != 0 && stashedSide == 0) {
                val cornerAlign = when {
                    activeResizeX < 0 && activeResizeY < 0 -> Alignment.TopStart
                    activeResizeX > 0 && activeResizeY < 0 -> Alignment.TopEnd
                    activeResizeX < 0 && activeResizeY > 0 -> Alignment.BottomStart
                    else -> Alignment.BottomEnd
                }
                val arcShape = when {
                    activeResizeX < 0 && activeResizeY < 0 -> RoundedCornerShape(topStart = 14.dp)
                    activeResizeX > 0 && activeResizeY < 0 -> RoundedCornerShape(topEnd = 14.dp)
                    activeResizeX < 0 && activeResizeY > 0 -> RoundedCornerShape(bottomStart = 14.dp)
                    else -> RoundedCornerShape(bottomEnd = 14.dp)
                }
                Box(
                    Modifier
                        .align(cornerAlign)
                        .padding(3.dp)
                        .size(20.dp)
                        .border(2.5.dp, style.accent, arcShape)
                )
            }

            // 4. Live Size Tier Pill (shown ONLY while actively resizing!)
            AnimatedVisibility(
                visible = isResizing && resizeBadgeText.isNotEmpty() && stashedSide == 0,
                enter = fadeIn(tween(90)) + scaleIn(initialScale = 0.85f),
                exit = fadeOut(tween(120)),
                modifier = Modifier
                    .align(Alignment.TopCenter)
                    .padding(top = 7.dp)
            ) {
                Text(
                    resizeBadgeText,
                    color = Color.White,
                    fontSize = 10.5.sp,
                    fontWeight = FontWeight.SemiBold,
                    modifier = Modifier
                        .clip(Capsule)
                        .background(Color.Black.copy(alpha = 0.64f), Capsule)
                        .padding(horizontal = 8.dp, vertical = 2.dp)
                )
            }

            // 5. Floating Controls Overlay (exact parity with MiniPipOverlay!)
            AnimatedVisibility(
                visible = showControls && stashedSide == 0 && !isDragging && !isResizing,
                enter = fadeIn(tween(105, easing = AurexMotion.EaseApple)),
                exit = fadeOut(tween(120, easing = AurexMotion.EaseExit)),
                modifier = Modifier.fillMaxSize()
            ) {
                Box(Modifier.fillMaxSize()) {
                    // Top-Left: Expand back to Aurex Player full screen
                    PipActionButton(
                        contentDescription = "Open in Aurex Player",
                        size = 30.dp,
                        hitWidth = 38.dp,
                        hitHeight = 38.dp,
                        hapticKind = Hx.WINDOW_OPEN,
                        backgroundBrush = glassFill,
                        borderBrush = glassRim,
                        modifier = Modifier.align(Alignment.TopStart).padding(start = 7.dp, top = 7.dp),
                        onClick = { animateCloseOut(openFull = true) }
                    ) {
                        Icon(AppleIcons.Fullscreen, null, tint = Color.White, modifier = Modifier.size(15.dp))
                    }

                    // Top-Right: Close PiP
                    PipActionButton(
                        contentDescription = "Close PiP",
                        size = 30.dp,
                        hitWidth = 38.dp,
                        hitHeight = 38.dp,
                        hapticKind = Hx.WINDOW_CLOSE,
                        backgroundBrush = glassFill,
                        borderBrush = glassRim,
                        modifier = Modifier.align(Alignment.TopEnd).padding(end = 7.dp, top = 7.dp),
                        onClick = { animateCloseOut(openFull = false) }
                    ) {
                        Icon(AppleIcons.Close, null, tint = Color.White, modifier = Modifier.size(15.dp))
                    }

                    // Bottom-Center: Identical 3-Button Frosted Glass Capsule [Audio | Apple Blue Play/Pause | Next]
                    Row(
                        Modifier
                            .align(Alignment.BottomCenter)
                            .padding(start = 6.dp, end = 6.dp, bottom = 7.dp)
                            .height(38.dp)
                            .shadow(10.dp, Capsule, clip = false)
                            .clip(Capsule)
                            .background(glassFill, Capsule)
                            .border(0.95.dp, glassRim, Capsule)
                            .padding(horizontal = 4.dp),
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        PipActionButton(
                            contentDescription = "Audio only",
                            size = 32.dp,
                            hitWidth = 38.dp,
                            hitHeight = 38.dp,
                            hapticKind = Hx.TOGGLE_ON,
                            background = Color.Transparent,
                            onClick = {
                                showControls = false
                                LocalVideoPip.enterAudioOnly()
                            }
                        ) {
                            Image(
                                painter = painterResource(R.drawable.ic_pip_audio),
                                contentDescription = null,
                                colorFilter = ColorFilter.tint(Color.White),
                                modifier = Modifier.size(17.dp)
                            )
                        }

                        PipActionButton(
                            contentDescription = if (isPlaying) "Pause" else "Play",
                            size = 32.dp,
                            hitWidth = 40.dp,
                            hitHeight = 38.dp,
                            hapticKind = if (isPlaying) Hx.TOGGLE_OFF else Hx.TOGGLE_ON,
                            backgroundBrush = blueFill,
                            borderBrush = blueRim,
                            onClick = {
                                interactionTick++
                                LocalVideoPip.togglePlay()
                            }
                        ) {
                            AnimatedContent(
                                targetState = if (isBuffering) 2 else if (isPlaying) 1 else 0,
                                transitionSpec = {
                                    (fadeIn(tween(80)) + scaleIn(AurexMotion.SpringBloom, initialScale = 0.78f)) togetherWith
                                        (fadeOut(tween(55)) + scaleOut(tween(55), targetScale = 0.78f))
                                },
                                label = "localPipPlayIcon"
                            ) { btnState ->
                                if (btnState == 2) {
                                    CircularProgressIndicator(
                                        modifier = Modifier.size(16.dp),
                                        color = Color.White,
                                        strokeWidth = 2.dp
                                    )
                                } else {
                                    Image(
                                        painter = painterResource(if (btnState == 1) R.drawable.ic_pip_pause else R.drawable.ic_pip_play),
                                        contentDescription = null,
                                        colorFilter = ColorFilter.tint(Color.White),
                                        modifier = Modifier.size(16.dp)
                                    )
                                }
                            }
                        }

                        PipActionButton(
                            contentDescription = "Next video",
                            size = 32.dp,
                            hitWidth = 38.dp,
                            hitHeight = 38.dp,
                            enabled = hasNext,
                            hapticKind = Hx.TICK,
                            background = Color.Transparent,
                            onClick = {
                                interactionTick++
                                LocalVideoPip.playNext()
                            }
                        ) {
                            Image(
                                painter = painterResource(R.drawable.ic_pip_next),
                                contentDescription = null,
                                colorFilter = ColorFilter.tint(Color.White.copy(alpha = if (hasNext) 1f else 0.36f)),
                                modifier = Modifier.size(17.dp)
                            )
                        }
                    }
                }
            }
        }
    }
}

/**
 * Unified Ambient-Tinted Audio Pill for Aurex Player (both Audio-Only Video & Music),
 * matching Aurex Browser's YouTube Audio Pill 1:1 (same height, ambient gradient, rim,
 * horizontal swipe-to-dismiss, PiP restore button when video, solid white Play/Pause, Next).
 */
@Composable
private fun BoxScope.AurexUnifiedAudioPill(
    s: BrowserState,
    title: String,
    subtitle: String,
    thumbBmp: android.graphics.Bitmap?,
    isPlaying: Boolean,
    isBuffering: Boolean,
    hasVideo: Boolean,
    hasNext: Boolean,
    mediaFabVisible: Boolean,
    onOpen: () -> Unit,
    onRestorePip: () -> Unit,
    onTogglePlay: () -> Unit,
    onNext: () -> Unit,
    onDismiss: () -> Unit
) {
    val view = LocalView.current
    val scope = rememberCoroutineScope()
    val audioBottom = if (s.barTop) 12.dp else toolbarFootprint(s.toolbarRows, s.compactUi) + 10.dp
    val audioEndPad = if (mediaFabVisible) 76.dp else 12.dp
    val thumbImage = remember(thumbBmp) { thumbBmp?.takeIf { !it.isRecycled }?.asImageBitmap() }
    val ambientColor = remember(thumbBmp) { extractPillAmbientColor(thumbBmp) }
    val pillBrush = remember(ambientColor) {
        val leftTint = androidx.compose.ui.graphics.lerp(ambientColor, Color(0xFF0E0B0A), 0.10f)
        val midTint = androidx.compose.ui.graphics.lerp(ambientColor, Color(0xFF0D0A09), 0.34f)
        val rightTint = androidx.compose.ui.graphics.lerp(ambientColor, Color(0xFF0A090B), 0.68f)
        Brush.horizontalGradient(0.00f to leftTint, 0.50f to midTint, 1.00f to rightTint)
    }
    val pillRimBrush = remember {
        Brush.verticalGradient(
            0.0f to Color.White.copy(alpha = 0.42f),
            0.48f to Color.White.copy(alpha = 0.14f),
            1.0f to Color.White.copy(alpha = 0.28f)
        )
    }
    val enterAnim = remember { Animatable(0f) }
    LaunchedEffect(Unit) {
        Haptics.fire(view, Hx.WINDOW_OPEN)
        enterAnim.animateTo(1f, AurexMotion.SpringBloom)
    }
    val swipeOffset = remember { Animatable(0f) }
    var swipeLiveX by remember { mutableFloatStateOf(0f) }
    var swipeDragging by remember { mutableStateOf(false) }
    var dismissArmed by remember { mutableStateOf(false) }
    val shownSub = when {
        isBuffering -> "Loading…"
        isPlaying -> subtitle
        else -> "Paused"
    }

    Box(
        Modifier
            .align(Alignment.BottomCenter)
            .navigationBarsPadding()
            .padding(start = 12.dp, end = audioEndPad, bottom = audioBottom)
            .widthIn(min = 240.dp, max = 388.dp)
            .fillMaxWidth()
            .height(58.dp)
            .graphicsLayer {
                val e = enterAnim.value.coerceIn(0f, 1.04f)
                val x = if (swipeDragging) swipeLiveX else swipeOffset.value
                val w = size.width.coerceAtLeast(1f)
                val swipeFrac = (abs(x) / w).coerceIn(0f, 1f)
                translationX = x
                translationY = (1f - e.coerceIn(0f, 1f)) * 28.dp.toPx()
                val sc = 0.93f + 0.07f * e
                scaleX = sc
                scaleY = sc
                rotationZ = (x / w).coerceIn(-1f, 1f) * 3.0f
                alpha = ((1f - swipeFrac * 0.72f) * e.coerceIn(0f, 1f)).coerceIn(0f, 1f)
            }
            .pointerInput(Unit) {
                detectHorizontalDragGestures(
                    onDragStart = {
                        swipeDragging = true
                        swipeLiveX = swipeOffset.value
                        dismissArmed = false
                        Haptics.fire(view, Hx.TICK)
                    },
                    onHorizontalDrag = { change, dragAmount ->
                        change.consume()
                        swipeLiveX += dragAmount
                        val armed = abs(swipeLiveX) > size.width * 0.34f
                        if (armed && !dismissArmed) Haptics.fire(view, Hx.THRESHOLD)
                        dismissArmed = armed
                    },
                    onDragEnd = {
                        val finalX = swipeLiveX
                        val shouldDismiss = abs(finalX) > size.width * 0.34f
                        scope.launch {
                            swipeOffset.snapTo(finalX)
                            swipeDragging = false
                            if (shouldDismiss) {
                                Haptics.fire(view, Hx.WINDOW_CLOSE)
                                swipeOffset.animateTo(if (finalX >= 0f) size.width * 1.15f else -size.width * 1.15f, tween(160))
                                onDismiss()
                            } else {
                                swipeOffset.animateTo(0f, AurexMotion.SpringFluid)
                            }
                        }
                    },
                    onDragCancel = {
                        scope.launch {
                            swipeOffset.snapTo(swipeLiveX)
                            swipeDragging = false
                            swipeOffset.animateTo(0f, AurexMotion.SpringFluid)
                        }
                    }
                )
            }
            .shadow(16.dp, Capsule, clip = false)
            .clip(Capsule)
            .background(pillBrush, Capsule)
            .border(0.95.dp, pillRimBrush, Capsule)
            .padding(start = 8.dp, end = 8.dp),
        contentAlignment = Alignment.Center
    ) {
        Row(
            Modifier.fillMaxWidth(),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(10.dp)
        ) {
            // Left: Artwork + Title + Subtitle (tap opens Aurex Player!)
            Row(
                Modifier
                    .weight(1f)
                    .clip(Capsule)
                    .clickableHaptic(kind = Hx.WINDOW_OPEN, onClick = onOpen)
                    .padding(vertical = 4.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(10.dp)
            ) {
                Box(
                    Modifier
                        .size(42.dp)
                        .clip(CircleShape)
                        .background(Color.White.copy(alpha = 0.14f), CircleShape)
                        .border(0.8.dp, Color.White.copy(alpha = 0.25f), CircleShape),
                    contentAlignment = Alignment.Center
                ) {
                    if (thumbImage != null) {
                        Image(
                            bitmap = thumbImage,
                            contentDescription = null,
                            contentScale = ContentScale.Crop,
                            modifier = Modifier.fillMaxSize()
                        )
                    } else {
                        Icon(AppleIcons.MusicNote, null, tint = Color.White, modifier = Modifier.size(20.dp))
                    }
                }
                Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
                    Text(
                        title,
                        color = Color.White,
                        fontSize = 14.sp,
                        fontWeight = FontWeight.Bold,
                        letterSpacing = (-0.2).sp,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis
                    )
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(5.dp)
                    ) {
                        if (isBuffering) {
                            CircularProgressIndicator(
                                modifier = Modifier.size(11.dp),
                                color = Color.White.copy(alpha = 0.88f),
                                strokeWidth = 1.6.dp
                            )
                        } else {
                            AudioEqualizerBars(
                                playing = isPlaying,
                                color = Color.White,
                                secondaryColor = Color.White.copy(alpha = 0.86f)
                            )
                        }
                        Text(
                            shownSub,
                            color = Color.White.copy(alpha = 0.78f),
                            fontSize = 12.sp,
                            fontWeight = FontWeight.Medium,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis
                        )
                    }
                }
            }

            // Right controls: PiP Restore (video only) | Prominent Solid White Play/Pause | Next
            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(6.dp)
            ) {
                if (hasVideo) {
                    PipActionButton(
                        contentDescription = "Switch to video PiP",
                        size = 32.dp,
                        hapticKind = Hx.WINDOW_OPEN,
                        background = Color.Transparent,
                        onClick = onRestorePip
                    ) {
                        Icon(
                            AppleIcons.PictureInPictureAlt,
                            contentDescription = null,
                            tint = Color.White,
                            modifier = Modifier.size(19.dp)
                        )
                    }
                }

                PipActionButton(
                    contentDescription = if (isPlaying) "Pause" else "Play",
                    size = 40.dp,
                    hapticKind = if (isPlaying) Hx.TOGGLE_OFF else Hx.TOGGLE_ON,
                    background = Color.White,
                    onClick = onTogglePlay
                ) {
                    AnimatedContent(
                        targetState = if (isBuffering) 2 else if (isPlaying) 1 else 0,
                        transitionSpec = {
                            (fadeIn(tween(85)) + scaleIn(AurexMotion.SpringBloom, initialScale = 0.76f)) togetherWith
                                (fadeOut(tween(60)) + scaleOut(tween(60), targetScale = 0.76f))
                        },
                        label = "aurexUnifiedPillPlay"
                    ) { btnState ->
                        if (btnState == 2) {
                            CircularProgressIndicator(
                                modifier = Modifier.size(18.dp),
                                color = Color(0xFF0E1015),
                                strokeWidth = 2.2.dp
                            )
                        } else {
                            Image(
                                painter = painterResource(if (btnState == 1) R.drawable.ic_pip_pause else R.drawable.ic_pip_play),
                                contentDescription = null,
                                colorFilter = ColorFilter.tint(Color(0xFF0E1015)),
                                modifier = Modifier.size(19.dp)
                            )
                        }
                    }
                }

                PipActionButton(
                    contentDescription = "Next",
                    size = 32.dp,
                    enabled = hasNext,
                    hapticKind = Hx.TAP,
                    background = Color.Transparent,
                    onClick = onNext
                ) {
                    Image(
                        painter = painterResource(R.drawable.ic_pip_next),
                        contentDescription = null,
                        colorFilter = ColorFilter.tint(Color.White.copy(alpha = if (hasNext) 1f else 0.36f)),
                        modifier = Modifier.size(19.dp)
                    )
                }
            }
        }
    }
}
