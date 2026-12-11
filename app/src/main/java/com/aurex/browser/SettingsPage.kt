package com.aurex.browser

import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.spring
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.slideInHorizontally
import androidx.compose.animation.slideOutHorizontally
import androidx.compose.animation.togetherWith
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.gestures.detectDragGesturesAfterLongPress
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.imeAnimationTarget
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.compositionLocalOf
import androidx.compose.ui.layout.Layout
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.verticalScroll
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.layout.boundsInWindow
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.layout.positionInRoot
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.withStyle
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import kotlinx.coroutines.launch
import kotlin.math.roundToInt
import androidx.activity.compose.BackHandler
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.widthIn
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow

// ── iOS-style building blocks ────────────────────────────────────────────────

private val INSET = 16.dp
private val INSET_ICON = 57.dp
private val cBlue = Color(0xFF0A84FF)
private val cGreen = Color(0xFF34C759)
private val cRed = Color(0xFFFF453A)
private val cOrange = Color(0xFFFF9F0A)
private val cPurple = Color(0xFFAF52DE)
private val cIndigo = Color(0xFF5E5CE6)
private val cTeal = Color(0xFF32ADE6)
private val cGray = Color(0xFF8E8E93)

private val PAGE_TITLES = listOf(
    "Appearance", "Toolbar", "Gestures", "Downloads", "Media",
    "Privacy", "Menu", "General", "Search engine", "About", "Open-source credits",
    "Language", "App language", "Website language",
    "Privacy dashboard", "Filter lists", "Site permissions", "DNS & security",
    "SponsorBlock", "Passwords", "Player settings", "Hidden distracting items"
)

/** Where the back arrow of a settings page leads. */
private fun backOf(p: Int): Int = when (p) {
    8, 12, 13 -> 7
    10 -> 9
    14, 15, 16, 17, 19, 21 -> 5
    18 -> 4
    else -> -1
}

private const val AUTHOR_NAME = "AMAN"
private const val AUTHOR_URL = "https://github.com/aman-nitb-cse"
private const val REPO_URL = "https://github.com/aman-nitb-cse/Aurex-Browser"
private const val ISSUES_URL = "https://github.com/aman-nitb-cse/Aurex-Browser/issues"
private const val TELEGRAM_URL = "https://t.me/aurex_oss"
private const val TELEGRAM_APP = "tg://resolve?domain=aurex_oss"

/** null = normal page; a string = the settings search is on and only rows matching it are drawn. */
private val LocalSettingsQuery = compositionLocalOf<String?> { null }

private class SBuilder {
    val items = mutableListOf<Pair<Dp, @Composable () -> Unit>>()
    /** What the settings search matches for each row ("" = the row is not searchable). */
    val keys = mutableListOf<String>()

    fun row(inset: Dp = INSET, key: String = "", content: @Composable () -> Unit) {
        items.add(inset to content)
        keys.add(key)
    }

    fun nav(title: String, icon: ImageVector?, tint: Color, value: String? = null, onClick: () -> Unit) =
        row(if (icon != null) INSET_ICON else INSET, title) {
            SRow(title, icon, tint, value, chevron = true, onClick = onClick)
        }

    fun act(
        title: String,
        icon: ImageVector? = null,
        tint: Color = cGray,
        value: String? = null,
        destructive: Boolean = false,
        onClick: () -> Unit
    ) = row(if (icon != null) INSET_ICON else INSET, title) {
        SRow(title, icon, tint, value, destructive = destructive, onClick = onClick)
    }

    fun info(title: String, value: String) = row(INSET, "$title $value") { SRow(title, value = value) }

    fun sw(title: String, checked: Boolean, sub: String? = null, enabled: Boolean = true, onChange: (Boolean) -> Unit) =
        row(INSET, title + " " + sub.orEmpty()) { SSwitch(title, checked, onChange, sub, enabled) }

    fun seg(title: String, options: List<String>, selected: Int, onSelect: (Int) -> Unit) =
        row(INSET, title + " " + options.joinToString(" ")) { SSeg(title, options, selected, onSelect) }

    fun slider(
        title: String,
        valueText: String,
        value: Float,
        range: ClosedFloatingPointRange<Float>,
        steps: Int = 0,
        onChange: (Float) -> Unit,
        onFinish: () -> Unit
    ) = row(INSET, title) {
        Column(Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 10.dp)) {
            Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                Text(title, color = TextPrimary, fontSize = 16.sp, letterSpacing = (-0.3).sp, modifier = Modifier.weight(1f))
                Text(valueText, color = LocalGlassStyle.current.accent, fontSize = 15.sp, fontWeight = FontWeight.SemiBold)
            }
            Spacer(Modifier.height(4.dp))
            GlassSlider(
                value = value,
                onValueChange = onChange,
                valueRange = range,
                steps = steps,
                onValueChangeFinished = onFinish,
                modifier = Modifier.fillMaxWidth()
            )
        }
    }
}

/** iOS inset-grouped card: optional small caps header above, one-line footer below. */
@Composable
private fun SGroup(header: String? = null, footer: String? = null, build: SBuilder.() -> Unit) {
    val b = SBuilder().apply(build)
    val q = LocalSettingsQuery.current
    // Settings search: only the rows whose text holds every typed word (the group title counts too).
    val shown: List<Int> = if (q == null) b.items.indices.toList() else {
        val words = q.split(' ').filter { it.isNotEmpty() }
        b.items.indices.filter { i ->
            b.keys[i].isNotEmpty() && words.all { w ->
                b.keys[i].contains(w, ignoreCase = true) || header?.contains(w, ignoreCase = true) == true
            }
        }
    }
    if (shown.isEmpty()) return
    Column(Modifier.fillMaxWidth()) {
        if (header != null) {
            Text(
                header.uppercase(), color = TextSecondary, fontSize = 12.sp,
                fontWeight = FontWeight.Medium, letterSpacing = 0.3.sp,
                modifier = Modifier.padding(start = 16.dp, bottom = 6.dp)
            )
        }
        val liquidScroll = LocalLiquidScroll.current
        Column(
            Modifier
                .fillMaxWidth()
                .then(
                    if (liquidScroll != null) Modifier.liquidScrollCard(liquidScroll, edgeScale = 0.032f, edgeTilt = 2.4f)
                    else Modifier
                )
                .groupedSurface(CardShape, reactive = true)
        ) {
            shown.forEachIndexed { n, i ->
                val (inset, content) = b.items[i]
                content()
                if (n < shown.lastIndex) {
                    Box(
                        Modifier
                            .padding(start = inset)
                            .fillMaxWidth()
                            .height(0.5.dp)
                            .background(Separator)
                    )
                }
            }
        }
        if (footer != null && q == null) {
            Text(
                footer, color = TextTertiary, fontSize = 12.sp, lineHeight = 16.sp,
                modifier = Modifier.padding(start = 16.dp, end = 16.dp, top = 6.dp)
            )
        }
    }
}

/** iOS app-icon style rounded tile with a white glyph. */
@Composable
private fun Squircle(icon: ImageVector, color: Color, size: Dp = 27.dp) {
    val shape = RoundedCornerShape(size * 0.28f)
    val lit = androidx.compose.ui.graphics.lerp(color, Color.White, 0.22f)
    Box(
        Modifier
            .size(size)
            .clip(shape)
            .background(Brush.verticalGradient(listOf(lit, color)))
            .border(
                0.6.dp,
                Brush.verticalGradient(listOf(Color.White.copy(alpha = 0.45f), Color.White.copy(alpha = 0.06f))),
                shape
            ),
        contentAlignment = Alignment.Center
    ) {
        Icon(icon, null, tint = Color.White, modifier = Modifier.size(size * 0.58f))
    }
}

@Composable
private fun SRow(
    title: String,
    icon: ImageVector? = null,
    tint: Color = cGray,
    value: String? = null,
    chevron: Boolean = false,
    destructive: Boolean = false,
    trailing: (@Composable () -> Unit)? = null,
    onClick: (() -> Unit)? = null
) {
    Row(
        Modifier
            .fillMaxWidth()
            .then(if (onClick != null) Modifier.clickableHaptic(onClick = onClick) else Modifier)
            .heightIn(min = 46.dp)
            .padding(horizontal = 16.dp, vertical = 6.dp),
        verticalAlignment = Alignment.CenterVertically
    ) {
        if (icon != null) {
            Squircle(icon, tint)
            Spacer(Modifier.width(12.dp))
        }
        Text(
            title,
            color = if (destructive) BadText else TextPrimary,
            fontSize = 16.sp, letterSpacing = (-0.3).sp,
            modifier = Modifier.weight(1f)
        )
        if (value != null) {
            Spacer(Modifier.width(8.dp))
            Text(
                value, color = TextSecondary, fontSize = 15.sp,
                maxLines = 1, overflow = TextOverflow.Ellipsis,
                modifier = Modifier.widthIn(max = 160.dp)
            )
        }
        trailing?.invoke()
        if (chevron) {
            Spacer(Modifier.width(4.dp))
            Icon(AppleIcons.ChevronRight, null, tint = TextTertiary, modifier = Modifier.size(15.dp))
        }
    }
}

@Composable
private fun SSwitch(title: String, checked: Boolean, onChange: (Boolean) -> Unit, sub: String? = null, enabled: Boolean = true) {
    Row(
        Modifier
            .fillMaxWidth()
            .then(
                if (enabled) Modifier.clickableHaptic(kind = if (checked) Hx.TOGGLE_OFF else Hx.TOGGLE_ON) { onChange(!checked) }
                else Modifier
            )
            .graphicsLayer { if (!enabled) alpha = 0.44f }
            .heightIn(min = 46.dp)
            .padding(horizontal = 16.dp, vertical = 6.dp),
        verticalAlignment = Alignment.CenterVertically
    ) {
        Column(Modifier.weight(1f)) {
            Text(title, color = TextPrimary, fontSize = 16.sp, letterSpacing = (-0.3).sp)
            if (sub != null) Text(sub, color = TextSecondary, fontSize = 12.5.sp, lineHeight = 16.5.sp)
        }
        Spacer(Modifier.width(12.dp))
        GlassToggle(checked)
    }
}

@Composable
private fun SSeg(title: String, options: List<String>, selected: Int, onSelect: (Int) -> Unit) {
    Column(Modifier.fillMaxWidth().padding(horizontal = 12.dp, vertical = 10.dp)) {
        Text(
            title, color = TextPrimary, fontSize = 16.sp, letterSpacing = (-0.3).sp,
            modifier = Modifier.padding(start = 4.dp, bottom = 8.dp)
        )
        GlassSegmented(options, selected, onSelect, Modifier.fillMaxWidth())
    }
}

/** Universal compact inline navigation header: title sits right next to the `<` back button. */
@Composable
private fun SHeader(title: String, root: Boolean, onBack: () -> Unit) {
    Row(
        Modifier
            .fillMaxWidth()
            .padding(start = 16.dp, end = 16.dp, top = 8.dp, bottom = 10.dp),
        verticalAlignment = Alignment.CenterVertically
    ) {
        Box(Modifier.liquidGlass(CircleShape, 1.02f, 0f, reactive = false)) {
            GlassIconButton(
                AppleIcons.ArrowBack, "Back", onBack,
                size = 44.dp, iconSize = 20.dp, filled = false
            )
        }
        Spacer(Modifier.width(12.dp))
        Text(
            if (root) "Settings" else title,
            color = TextPrimary,
            fontSize = if (root) 24.sp else 21.sp,
            fontWeight = FontWeight.Bold,
            letterSpacing = 0.2.sp,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
            modifier = Modifier.weight(1f)
        )
    }
}

@Composable
private fun SettingsScroll(content: @Composable ColumnScope.() -> Unit) {
    if (LocalSettingsQuery.current != null) {
        // Inside the settings search every page is a plain block (the search screen scrolls).
        Column(Modifier.fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(16.dp), content = content)
        return
    }
    val scroll = rememberScrollState()
    RegisterScrollStateForScrollCapture(scroll)
    val liquidScroll = rememberGlassScrollState()
    val scrolled by remember { androidx.compose.runtime.derivedStateOf { scroll.value > 8 } }
    CompositionLocalProvider(LocalLiquidScroll provides liquidScroll) {
    Box(Modifier.fillMaxSize(), contentAlignment = Alignment.TopCenter) {
        Column(
            Modifier
                .widthIn(max = 680.dp)
                .fillMaxSize()
                .liquidOverscrollJelly()
                .liquidScrollTrack(liquidScroll)
                .verticalScroll(scroll)
                .padding(horizontal = 16.dp)
                .padding(top = 6.dp, bottom = 108.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp),
            content = content
        )
        ScrollEdgeBlur(
            isTop = true,
            active = scrolled,
            height = 28.dp,
            strength = 0.80f,
            modifier = Modifier.align(Alignment.TopCenter)
        )
    }
    }
}

@Composable
private fun appVersion(): String {
    val ctx = androidx.compose.ui.platform.LocalContext.current
    return remember {
        try {
            ctx.packageManager.getPackageInfo(ctx.packageName, 0).versionName ?: ""
        } catch (e: Exception) {
            ""
        }
    }
}

// ── Entry ────────────────────────────────────────────────────────────────────

@OptIn(ExperimentalLayoutApi::class)
@Composable
fun SettingsPage(s: BrowserState, onClose: () -> Unit) {
    // -1 = root list, 0..19 = a section (same numbering the old tabs used).
    var page by remember { mutableIntStateOf(if (s.settingsTab in 1..PAGE_TITLES.lastIndex) s.settingsTab else -1) }
    LaunchedEffect(s.settingsTab) {
        if (s.settingsTab in 1..PAGE_TITLES.lastIndex && page != s.settingsTab) {
            page = s.settingsTab
        }
    }
    androidx.compose.runtime.DisposableEffect(Unit) {
        onDispose { s.settingsTab = 0 }
    }
    var confirmClear by remember { mutableStateOf(false) }
    var confirmReset by remember { mutableStateOf(false) }
    var showWallpaperEditor by remember { mutableStateOf(false) }
    // Search is the standard floating button (same as Downloads); results show while it holds a query.
    var query by remember { mutableStateOf("") }
    var pwQuery by remember { mutableStateOf("") }
    var pwUnlocked by remember { mutableStateOf(false) }
    // Bumped to fold the floating button back into a circle once a result was opened or search context switched.
    var fabKey by remember { mutableIntStateOf(0) }
    val searchState = rememberSearchFabState()
    val inPasswords = page == 19
    val searching = !inPasswords && query.isNotBlank()

    val spView = androidx.compose.ui.platform.LocalView.current
    fun go(p: Int) {
        if (p != page) {
            Haptics.fire(spView, if (p < page) Hx.WINDOW_CLOSE else Hx.TICK)
            if ((p == 19) != (page == 19)) {
                searchState.expanded = false
                if (p == 19) query = "" else { pwQuery = ""; pwUnlocked = false }
                fabKey++
            }
        }
        page = p
        s.settingsTab = if (p < 0) 0 else p
    }
    fun endSearch() { query = ""; pwQuery = ""; searchState.expanded = false; fabKey++ }
    BackHandler(enabled = page >= 0) { go(backOf(page)) }

    val parentBackdrop = LocalGlassBackdrop.current
    val settingsBackdrop = remember(parentBackdrop) { GlassBackdrop(parent = parentBackdrop) }
    Box(
        Modifier
            .fillMaxSize()
            .edgeSwipeBack(enabled = s.swipeEdgeBack && !searching && !searchState.expanded) {
                if (page >= 0) go(backOf(page)) else onClose()
            }
            .closeSearchOnEmptyTap(searchState)
    ) {
        GlassBackdropHost(settingsBackdrop, Modifier.fillMaxSize().windowInsetsPadding(WindowInsets.imeAnimationTarget)) {
        Column(Modifier.fillMaxSize()) {
            if (searching) {
                SettingsSearchView(
                    s = s,
                    query = query,
                    onBack = { endSearch() },
                    open = { p -> endSearch(); go(p) },
                    onClearData = { confirmClear = true },
                    onReset = { confirmReset = true },
                    onOpenWallpaper = { endSearch(); showWallpaperEditor = true }
                )
            } else AnimatedContent(
                targetState = page,
                modifier = Modifier.fillMaxSize(),
                transitionSpec = {
                    if (PerfTier.low) {
                        fadeIn(tween(95)) togetherWith fadeOut(tween(75))
                    } else {
                        val push = targetState > initialState
                        val slideSpec = AurexMotion.SlideInSpring
                        if (push) {
                            (slideInHorizontally(slideSpec) { it / 2 } + fadeIn(tween(110, easing = AurexMotion.EaseApple))) togetherWith
                                (slideOutHorizontally(slideSpec) { -it / 5 } + fadeOut(tween(85, easing = AurexMotion.EaseExit)))
                        } else {
                            (slideInHorizontally(slideSpec) { -it / 5 } + fadeIn(tween(110, easing = AurexMotion.EaseApple))) togetherWith
                                (slideOutHorizontally(slideSpec) { it / 2 } + fadeOut(tween(85, easing = AurexMotion.EaseExit)))
                        }
                    }
                },
                label = "settingsPage"
            ) { p ->
                val setScrollBridge = LocalViewerScrollBridge.current
                Column(Modifier.fillMaxSize()) {
                    Box(
                        Modifier
                            .fillMaxWidth()
                            .onGloballyPositioned { coords ->
                                if (coords.isAttached) {
                                    setScrollBridge?.updateActiveViewport(coords.boundsInWindow().bottom.toInt(), 0)
                                }
                            }
                    ) {
                        SHeader(
                            title = if (p < 0) "Settings" else PAGE_TITLES[p],
                            root = p < 0,
                            onBack = { if (p < 0) onClose() else go(backOf(p)) }
                        )
                    }
                    when (p) {
                        -1 -> SettingsRoot(s) { go(it) }
                        0 -> AppearanceSettings(s, onOpenWallpaper = { showWallpaperEditor = true })
                        1 -> ToolbarSettings(s)
                        2 -> SwipeSettings(s)
                        3 -> DownloadSettings(s)
                        4 -> MediaSettings(s, open = { go(it) })
                        5 -> PrivacySettings(s, onClearData = { confirmClear = true }, open = { go(it) })
                        6 -> MenuSettings(s)
                        7 -> GeneralSettings(s, onReset = { confirmReset = true }, open = { go(it) })
                        9 -> AboutSettings(s, onClose) { go(10) }
                        10 -> CreditsSettings(s, onClose)
                        11 -> GeneralSettings(s, onReset = { confirmReset = true }, open = { go(it) })
                        12 -> AppLanguageSettings()
                        13 -> WebLanguageSettings(s)
                        14 -> PrivacyDashboardSettings(s)
                        15 -> FilterListsSettings(s)
                        16 -> SitePermissionsSettings(s)
                        17 -> DnsSecuritySettings(s)
                        18 -> SponsorBlockSettings(s)
                        19 -> PasswordsSettings(
                            s = s,
                            searchQuery = pwQuery,
                            onUnlockChanged = { pwUnlocked = it },
                            onOpenSite = { url -> onClose(); s.newTab(url) }
                        )
                        20 -> PlayerSettings(s)
                        21 -> HiddenDistractingItemsSettings(
                            s = s,
                            onOpenSite = { url -> onClose(); s.newTab(url) }
                        )
                        else -> SearchSettings(s)
                    }
                }
            }
        }
        }
        // Registered after the page BackHandler on purpose: back folds the search first, then leaves the page.
        CompositionLocalProvider(LocalGlassBackdrop provides settingsBackdrop) {
            ScrollEdgeBlur(
                isTop = false,
                active = true,
                height = 72.dp,
                strength = 0.62f,
                modifier = Modifier.align(Alignment.BottomCenter)
            )
            if (!inPasswords || pwUnlocked) {
                key(fabKey, inPasswords) {
                    StandardSearchFab(
                        query = if (inPasswords) pwQuery else query,
                        onQuery = { if (inPasswords) pwQuery = it else query = it },
                        placeholder = if (inPasswords) "Search saved logins" else "Search settings",
                        state = searchState
                    )
                }
            }
        }
    }

    CompositionLocalProvider(LocalGlassBackdrop provides settingsBackdrop) {
    if (confirmClear) {
        GlassConfirmDialog(
            "Clear browsing data?",
            "History, cookies, cache and form data. Bookmarks, downloads and your Instagram / Facebook login stay (a fresh login on a \"new device\" can lock the account).",
            "Clear",
            destructive = true,
            onConfirm = { confirmClear = false; s.clearBrowsingData() },
            onDismiss = { confirmClear = false }
        )
    }
    if (confirmReset) {
        GlassConfirmDialog(
            "Reset all settings?",
            "Every preference returns to its default. Browsing data is kept.",
            "Reset",
            destructive = true,
            onConfirm = { confirmReset = false; s.resetSettings() },
            onDismiss = { confirmReset = false }
        )
    }
    if (showWallpaperEditor) {
        WallpaperEditorModal(
            onDismiss = { showWallpaperEditor = false },
            onSaved = { msg ->
                showWallpaperEditor = false
                s.notify(msg)
            }
        )
    }
    }
}

// ── Settings search ──────────────────────────────────────────────────────────

/** Pages searched, in the order their results appear (Toolbar and Menu are drag editors: their root rows lead there). */
private val SEARCH_PAGES = listOf(0, 5, 3, 4, 20, 2, 8, 7)

@Composable
private fun SettingsSearchView(
    s: BrowserState,
    query: String,
    onBack: () -> Unit,
    open: (Int) -> Unit,
    onClearData: () -> Unit,
    onReset: () -> Unit,
    onOpenWallpaper: () -> Unit
) {
    val q = query.trim()
    Column(Modifier.fillMaxSize()) {
        SHeader(title = "Search", root = false, onBack = onBack)
        val searchLiquid = rememberGlassScrollState()
        val searchScroll = rememberScrollState()
        RegisterScrollStateForScrollCapture(searchScroll)
        Column(
            Modifier
                .fillMaxSize()
                .liquidOverscrollJelly()
                .liquidScrollTrack(searchLiquid)
                .verticalScroll(searchScroll)
                .padding(horizontal = 16.dp)
                .padding(top = 12.dp, bottom = 108.dp)
        ) {
            CompositionLocalProvider(LocalSettingsQuery provides q, LocalLiquidScroll provides searchLiquid) {
                SearchResultsHost(q) {
                    SearchSection(null, null) { SettingsRoot(s) { open(it) } }
                    SEARCH_PAGES.forEach { p ->
                        SearchSection(PAGE_TITLES[p], { open(p) }) {
                            when (p) {
                                0 -> AppearanceSettings(s, onOpenWallpaper = onOpenWallpaper)
                                5 -> PrivacySettings(s, onClearData, open)
                                3 -> DownloadSettings(s)
                                4 -> MediaSettings(s, open)
                                20 -> PlayerSettings(s)
                                2 -> SwipeSettings(s)
                                8 -> SearchSettings(s)
                                else -> GeneralSettings(s, onReset, open)
                            }
                        }
                    }
                }
            }
        }
    }
}

/** A page's matching rows under its title; collapses to nothing when no row of that page matches. */
@Composable
private fun SearchSection(title: String?, onOpen: (() -> Unit)?, content: @Composable () -> Unit) {
    Layout(content = {
        if (title != null) {
            Text(
                title, color = TextSecondary, fontSize = 13.sp, fontWeight = FontWeight.SemiBold,
                modifier = Modifier
                    .padding(start = 6.dp, bottom = 8.dp)
                    .then(if (onOpen != null) Modifier.clickableHaptic(onClick = onOpen) else Modifier)
            )
        }
        content()
    }) { ms, c ->
        val loose = c.copy(minWidth = 0, minHeight = 0)
        val body = ms.last().measure(c.copy(minHeight = 0))
        if (body.height == 0) {
            layout(0, 0) {}
        } else {
            val head = if (ms.size > 1) ms.first().measure(loose) else null
            val gap = 18.dp.roundToPx()
            val h = (head?.height ?: 0) + body.height + gap
            layout(c.maxWidth, h) {
                head?.placeRelative(6, 0)
                body.placeRelative(0, head?.height ?: 0)
            }
        }
    }
}

/** Stacks the sections; shows "No settings found" when every section collapsed to nothing. */
@Composable
private fun SearchResultsHost(q: String, sections: @Composable () -> Unit) {
    Layout(content = {
        sections()
        Text(
            "No settings found for \"$q\"",
            color = TextTertiary, fontSize = 15.sp, textAlign = TextAlign.Center,
            modifier = Modifier.fillMaxWidth().padding(top = 40.dp)
        )
    }) { ms, c ->
        val loose = c.copy(minHeight = 0)
        val ps = ms.map { it.measure(loose) }
        val body = ps.dropLast(1)
        val bodyH = body.sumOf { it.height }
        if (bodyH == 0) {
            val m = ps.last()
            layout(c.maxWidth, m.height) { m.placeRelative(0, 0) }
        } else {
            layout(c.maxWidth, bodyH) {
                var y = 0
                body.forEach { it.placeRelative(0, y); y += it.height }
            }
        }
    }
}

// ── Root list ────────────────────────────────────────────────────────────────

@Composable
private fun SettingsRoot(s: BrowserState, open: (Int) -> Unit) {
    val style = LocalGlassStyle.current
    val sbCtx = androidx.compose.ui.platform.LocalContext.current
    val themeName = listOf("Auto", "Light", "Dark").getOrElse(s.themeMode) { "Auto" }
    val swipesOn = listOf(
        s.pullToRefresh, s.swipeLinkTabSwitch, s.swipeDlRightDelete, s.swipeDlLeftShare
    ).count { it }

    SettingsScroll {
        SGroup {
            row(INSET_ICON, "Aurex Player Media Player local videos music audio songs folders playlists") {
                Row(
                    Modifier
                        .fillMaxWidth()
                        .clickableHaptic(kind = Hx.WINDOW_OPEN) {
                            val launch = android.content.Intent(sbCtx, MediaHubActivity::class.java)
                                .addFlags(android.content.Intent.FLAG_ACTIVITY_NEW_TASK)
                            val opts = android.app.ActivityOptions.makeCustomAnimation(
                                sbCtx, R.anim.aurex_fast_enter, R.anim.aurex_fast_exit
                            ).toBundle()
                            runCatching { sbCtx.startActivity(launch, opts) }
                                .onFailure { runCatching { sbCtx.startActivity(launch) } }
                        }
                        .padding(horizontal = 16.dp, vertical = 12.dp),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    androidx.compose.foundation.Image(
                        painter = androidx.compose.ui.res.painterResource(R.drawable.ic_media_player_logo),
                        contentDescription = "Aurex Player",
                        contentScale = androidx.compose.ui.layout.ContentScale.Crop,
                        modifier = Modifier
                            .size(38.dp)
                            .clip(CircleShape)
                            .border(0.75.dp, Color.White.copy(alpha = 0.28f), CircleShape)
                    )
                    Spacer(Modifier.width(13.dp))
                    Column(Modifier.weight(1f)) {
                        Text(
                            "Aurex Player",
                            color = TextPrimary,
                            fontSize = 16.5.sp,
                            fontWeight = FontWeight.SemiBold,
                            letterSpacing = (-0.25).sp
                        )
                        Text(
                            "Videos, music & playlists",
                            color = TextSecondary,
                            fontSize = 12.sp,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis
                        )
                    }
                    Spacer(Modifier.width(8.dp))
                    Icon(AppleIcons.ChevronRight, null, tint = TextTertiary, modifier = Modifier.size(18.dp))
                }
            }
        }
        SGroup {
            nav("Appearance", AppleIcons.Palette, cPurple, themeName) { open(0) }
            nav("Toolbar", AppleIcons.ToolbarBar, cTeal, "${s.toolbarItems.size + 1}") { open(1) }
            nav("Menu", AppleIcons.MoreVert, cGray, "${s.menuPinned.size}") { open(6) }
            nav("Gestures", AppleIcons.Swipe, cOrange, "$swipesOn on") { open(2) }
        }
        val pCfgRoot = remember(PlayerPrefs.version) { PlayerPrefs.config(sbCtx) }
        SGroup {
            nav("Privacy", AppleIcons.Shield, cGreen, if (s.adblock) "Adblock on" else "Adblock off") { open(5) }
            nav("Downloads", AppleIcons.Download, cBlue, if (s.videoDownload) null else "Video off") { open(3) }
            nav("Media", AppleIcons.PlayCircle, cRed) { open(4) }
            row(INSET_ICON, "Player settings remember speed brightness volume resume double tap seek hold swipe gestures auto landscape next") {
                SRow(
                    "Player settings",
                    AppleIcons.Video,
                    cOrange,
                    "${pCfgRoot.doubleTapSeekSec}s · ${PlayerPrefs.holdSpeedLabel(pCfgRoot.holdSpeed)}",
                    chevron = true
                ) { open(20) }
            }
        }
        SGroup {
            nav("General", AppleIcons.Settings, cGray) { open(7) }
            nav("About", AppleIcons.Info, cBlue) { open(9) }
        }
        Text(
            androidx.compose.ui.text.buildAnnotatedString {
                append("Aurex · Built by $AUTHOR_NAME ")
                withStyle(androidx.compose.ui.text.SpanStyle(color = cRed)) { append("\u2665") }
            },
            color = TextTertiary, fontSize = 12.sp, textAlign = TextAlign.Center,
            modifier = Modifier.fillMaxWidth().padding(top = 4.dp)
        )
    }
}


// ── Language ─────────────────────────────────────────────────────────────────

/** "Auto · हिन्दी" while a setting is on Auto, else just the language. */
private fun autoLabel(choice: String, name: String): String =
    if (choice == AppLang.AUTO) "Auto · $name" else name

@Composable
private fun AppLanguageSettings() {
    val deviceSub = if (AppLang.deviceSupported()) AppLang.deviceName()
        else "English (${AppLang.deviceName()} unavailable)"
    val activeCode = AppLang.ui
    SettingsScroll {
        if (activeCode != "en") {
            val dl = AppLang.packOf(activeCode)
            val busy = dl.phase == LangPhase.QUEUED || dl.phase == LangPhase.DOWNLOADING || dl.phase == LangPhase.TRANSLATING
            val statusVal = when (dl.phase) {
                LangPhase.QUEUED -> "Waiting…"
                LangPhase.DOWNLOADING -> "Downloading"
                LangPhase.TRANSLATING -> "${(dl.progress * 100).toInt()}%"
                else -> AppLang.nameOfUi()
            }
            SGroup(footer = "Re-translate using improved glossary & offline engine") {
                act("Refresh translations", AppleIcons.Refresh, cBlue, value = statusVal) {
                    if (!busy) AppLang.refreshPack(activeCode)
                }
            }
        }
        SGroup(footer = "Downloads ~30 MB once per language for offline use.") {
            row(INSET, "Auto Device language") {
                AppLangRow(AppLang.AUTO, "Auto", deviceSub)
            }
            Langs.ALL.forEach { l ->
                row(INSET, l.english + " " + l.native) {
                    AppLangRow(l.code, l.native, if (l.native == l.english) null else l.english)
                }
            }
        }
    }
}

@Composable
private fun WebLanguageSettings(s: BrowserState) {
    fun pick(code: String) { if (AppLang.web != code) { AppLang.updateWeb(code); s.applyWebLanguage() } }
    SettingsScroll {
        SGroup(footer = "Reload a page to apply.") {
            row(INSET, "Auto App language") {
                WebLangRow(
                    AppLang.AUTO, "Auto", AppLang.nameOfWebAuto(),
                    AppLang.web == AppLang.AUTO
                ) { pick(AppLang.AUTO) }
            }
            Langs.ALL.forEach { l ->
                row(INSET, l.english + " " + l.native) {
                    WebLangRow(
                        l.code, l.native, if (l.native == l.english) null else l.english,
                        AppLang.web == l.code
                    ) { pick(l.code) }
                }
            }
        }
    }
}

// ── About ────────────────────────────────────────────────────────────────────

@Composable
private fun AboutSettings(s: BrowserState, onClose: () -> Unit, openCredits: () -> Unit) {
    val version = appVersion()
    val ctx = androidx.compose.ui.platform.LocalContext.current
    // Web links open as a normal tab of the browser itself; Settings folds away so the tab is visible.
    fun inApp(url: String) { onClose(); s.newTab(url) }
    fun openTelegram() {
        val ok = runCatching {
            ctx.startActivity(
                android.content.Intent(android.content.Intent.ACTION_VIEW, android.net.Uri.parse(TELEGRAM_APP))
                    .addFlags(android.content.Intent.FLAG_ACTIVITY_NEW_TASK)
            )
        }.isSuccess
        if (!ok) inApp(TELEGRAM_URL)       // no Telegram app: the public page in a tab
    }
    SettingsScroll {
        SGroup {
            row {
                Column(
                    Modifier.fillMaxWidth().padding(vertical = 22.dp, horizontal = 16.dp),
                    horizontalAlignment = Alignment.CenterHorizontally
                ) {
                    AurexLogo(76.dp)
                    Spacer(Modifier.height(12.dp))
                    Text("Aurex", color = TextPrimary, fontSize = 24.sp, fontWeight = FontWeight.SemiBold)
                    Spacer(Modifier.height(2.dp))
                    if (version.isNotBlank()) {
                        Spacer(Modifier.height(2.dp))
                        Text("Version $version", color = TextSecondary, fontSize = 13.sp)
                    }
                }
            }
        }
        SGroup(header = "Updates") {
            val u = s.update
            act(
                "Check for updates", AppleIcons.Refresh, cGreen,
                value = when {
                    u.checking -> "Checking…"
                    u.info != null -> "v${u.info?.version} available"
                    else -> u.status
                }
            ) {
                if (!u.checking) {
                    u.check(manual = true) { r ->
                        if (r is Updater.Result.UpToDate) s.notify("Aurex is up to date")
                        else if (r is Updater.Result.Failed) s.notify("Couldn't check for updates")
                    }
                }
            }
            sw("Check automatically", u.auto) { u.toggleAuto(it) }
        }
        SGroup(header = "Open source") {
            act("Developer", AppleIcons.Star, cOrange, value = AUTHOR_NAME) { inApp(AUTHOR_URL) }
            act("Source code", AppleIcons.Code, cGray, value = "GitHub") { inApp(REPO_URL) }
            act("Report an issue", AppleIcons.ErrorOutline, cRed) { inApp(ISSUES_URL) }
            act("Telegram", AppleIcons.Share, cBlue, value = "@aurex_oss") { openTelegram() }
        }
        SGroup {
            nav("Open-source credits", AppleIcons.Book, cPurple) { openCredits() }
        }
    }
}


// ── Open-source credits ──────────────────────────────────────────────────────

private class Credit(val name: String, val what: String, val license: String, val url: String)

private val CREDIT_ENGINES = listOf(
    Credit("Ghost-Downloader-3", "Multi-thread dynamic chunk splitting, stall-watchdog & checkpoint resume design", "GPL-3.0", "https://github.com/XiaoYouChR/Ghost-Downloader-3"),
    Credit("Super-Video-Downloader", "HLS/DASH stream extraction, website video sniffing & remux architecture", "MIT", "https://github.com/alexch33/super-video-downloader"),
    Credit("SponsorBlock", "Crowdsourced YouTube sponsor, intro, outro & filler segment skipping", "LGPL-3.0", "https://sponsor.ajay.app"),
    Credit("yt-dlp", "Universal video & audio extraction engine", "Unlicense", "https://github.com/yt-dlp/yt-dlp"),
    Credit("youtubedl-android", "Runs yt-dlp inside Android (JunkFood02, yausername)", "GPL-3.0", "https://github.com/JunkFood02/youtubedl-android"),
    Credit("FFmpeg & FFprobe", "Lossless HLS/TS remuxing, HDR merging & MP3/audio conversion", "LGPL / GPL", "https://ffmpeg.org"),
    Credit("Python", "Embedded runtime powering yt-dlp", "PSF", "https://www.python.org"),
    Credit("QuickJS", "Lightweight JavaScript engine bundled for yt-dlp signature extraction", "MIT", "https://bellard.org/quickjs/"),
    Credit("Chromium", "Web rendering engine behind Android System WebView", "BSD-3-Clause", "https://www.chromium.org")
)

private val CREDIT_LIBS = listOf(
    Credit("AndroidX Media3 (ExoPlayer)", "Zero-buffer local playback, adaptive HLS/DASH streaming & Picture-in-Picture", "Apache-2.0", "https://github.com/androidx/media"),
    Credit("Jetpack Compose & AndroidX", "120 FPS Liquid Glass UI, WebKit, Core KTX and lifecycle", "Apache-2.0", "https://developer.android.com/jetpack"),
    Credit("OkHttp", "Parallel HTTP/1.1 multi-part downloader, HTTP/2 streaming pool & DoH client", "Apache-2.0", "https://github.com/square/okhttp"),
    Credit("Google ML Kit Translate", "On-device offline translation for 36 app languages", "Google APIs ToS", "https://developers.google.com/ml-kit/language/translation"),
    Credit("Jackson Databind", "JSON parsing for the bundled video extraction engine", "Apache-2.0", "https://github.com/FasterXML/jackson-databind"),
    Credit("Apache Commons Compress", "ZIP archive extraction for bundled downloader packages", "Apache-2.0", "https://commons.apache.org/proper/commons-compress/"),
    Credit("Kotlin & Coroutines", "Language and structured async concurrency", "Apache-2.0", "https://github.com/Kotlin/kotlinx.coroutines")
)

private val CREDIT_LISTS = listOf(
    Credit("EasyList & EasyPrivacy", "Ad and tracker filter rules", "GPL-3.0 / CC BY-SA", "https://easylist.to"),
    Credit("uBlock Origin filters (uAssets)", "Filters, privacy, badware, quick-fixes and unbreak lists", "GPL-3.0", "https://github.com/uBlockOrigin/uAssets"),
    Credit("AdGuard filters", "Base and Mobile Ads lists", "GPL-3.0", "https://github.com/AdguardTeam/AdguardFilters"),
    Credit("StevenBlack hosts", "Unified ad/malware blocklist and adult-site filter", "MIT", "https://github.com/StevenBlack/hosts"),
    Credit("Peter Lowe's ad-server list", "Ad-server host list (pgl.yoyo.org)", "Free to use", "https://pgl.yoyo.org/adservers/")
)

private val CREDIT_SERVICES = listOf(
    Credit("Cloudflare 1.1.1.1 (DoH)", "Encrypted DNS-over-HTTPS resolver", "Public DNS", "https://1.1.1.1"),
    Credit("Quad9 (DoH)", "Security-focused encrypted DNS with malware blocking", "Non-profit", "https://www.quad9.net"),
    Credit("AdGuard DNS (DoH)", "Privacy-preserving encrypted DNS resolver", "Public DNS", "https://adguard-dns.io")
)

@Composable
private fun CreditRow(c: Credit, onOpen: (String) -> Unit) {
    Row(
        Modifier
            .fillMaxWidth()
            .clickableHaptic(onClick = { onOpen(c.url) })
            .heightIn(min = 56.dp)
            .padding(horizontal = 16.dp, vertical = 9.dp),
        verticalAlignment = Alignment.CenterVertically
    ) {
        Column(Modifier.weight(1f)) {
            Text(c.name, color = TextPrimary, fontSize = 16.sp, letterSpacing = (-0.3).sp)
            Text(c.what, color = TextSecondary, fontSize = 13.sp)
        }
        Spacer(Modifier.width(8.dp))
        Text(
            c.license, color = TextTertiary, fontSize = 12.sp, textAlign = TextAlign.End,
            modifier = Modifier.widthIn(max = 92.dp)
        )
        Spacer(Modifier.width(4.dp))
        Icon(AppleIcons.ChevronRight, null, tint = TextTertiary, modifier = Modifier.size(15.dp))
    }
}

@Composable
private fun CreditsSettings(s: BrowserState, onClose: () -> Unit) {
    fun inApp(url: String) { onClose(); s.newTab(url) }
    SettingsScroll {
        SGroup(header = "Engines") {
            CREDIT_ENGINES.forEach { c -> row(key = c.name + " " + c.license) { CreditRow(c) { inApp(it) } } }
        }
        SGroup(header = "Libraries") {
            CREDIT_LIBS.forEach { c -> row(key = c.name + " " + c.license) { CreditRow(c) { inApp(it) } } }
        }
        SGroup(
            header = "Filter lists",
            footer = "Downloaded at runtime and refreshed regularly. Thank you to every maintainer."
        ) {
            CREDIT_LISTS.forEach { c -> row(key = c.name + " " + c.license) { CreditRow(c) { inApp(it) } } }
        }
        SGroup(
            header = "Privacy & DNS services",
            footer = "Optional encrypted DNS-over-HTTPS resolvers used only when enabled in DNS & security."
        ) {
            CREDIT_SERVICES.forEach { c -> row(key = c.name + " " + c.license) { CreditRow(c) { inApp(it) } } }
        }
        Text(
            "Each project belongs to its authors and stays under its own license. Tap a row to open it.",
            color = TextTertiary, fontSize = 12.sp, textAlign = TextAlign.Center,
            modifier = Modifier.fillMaxWidth().padding(horizontal = 12.dp)
        )
    }
}

// ── Appearance ───────────────────────────────────────────────────────────────

@Composable
private fun AppearanceSettings(s: BrowserState, onOpenWallpaper: () -> Unit) {
    val appCtx = androidx.compose.ui.platform.LocalContext.current
    val hasWp = remember(StartWallpaper.version) { StartWallpaper.hasWallpaper(appCtx) }
    SettingsScroll {
        SGroup(header = "Theme") {
            seg("Theme", listOf("Auto", "Light", "Dark"), s.themeMode) { s.themeMode = it; s.save() }
            sw("Dark websites", s.darkWeb != DarkWebModes.OFF, "Auto-detects dark sites and darkens light pages") { on ->
                s.setDarkWebMode(if (on) DarkWebModes.ON else DarkWebModes.OFF)
            }
        }
        SGroup(header = "Display") {
            sw("Compact interface", s.compactUi, "Slimmer toolbar and tighter layout") {
                s.compactUi = it; s.save()
            }
            slider(
                "Glass tint", "${((1f - s.glass) * 100).toInt()}%",
                s.glass, 0.35f..1f,
                onChange = { s.glass = it }, onFinish = { s.save() }
            )
            val glowPct = (s.bgGlow * 100f).roundToInt()
            slider(
                "Background glow", if (glowPct <= 0) "Off" else "$glowPct%",
                s.bgGlow, 0f..1f,
                onChange = { s.bgGlow = it }, onFinish = { s.save() }
            )
            slider(
                "Text size", "${s.textZoom}%",
                s.textZoom.toFloat(), 60f..180f, steps = 11,
                onChange = { s.textZoom = it.roundToInt() }, onFinish = { s.applySettings(); s.save() }
            )
        }
        SGroup(
            header = "Start page",
            footer = "Hold empty space on the start page to shake and rearrange or remove date, clock, bookmarks, and sections."
        ) {
            act(
                "Wallpaper",
                AppleIcons.Image,
                cTeal,
                value = if (hasWp) "Custom" else "None"
            ) { onOpenWallpaper() }
            sw("Date", s.showHomeDate) { s.showHomeDate = it; s.save() }
            sw("Clock", s.showHomeClock) { s.showHomeClock = it; s.save() }
            sw("Bookmarks", s.showHomeSites) { s.showHomeSites = it; s.save() }
            sw("Frequently visited", s.showHomeFrequent) { s.showHomeFrequent = it; s.save() }
            sw("Recent history", s.showRecent) { s.showRecent = it; s.save() }
        }
        SGroup(header = "Feel") {
            seg("Haptic feedback", listOf("Off", "Light", "Medium", "Strong"), s.hapticLevel) { lvl ->
                s.hapticLevel = lvl
                s.haptics = lvl > 0
                Haptics.applyIntensity(lvl)
                Haptics.enabled = lvl > 0
                s.save()
            }
            sw("Reduced motion", s.reducedMotion, "Lighter blur and minimal animations") { on ->
                s.reducedMotion = on
                PerfTier.applyReducedMotion(on)
                s.save()
            }
            sw("Dynamic Island", s.dynamicIsland) { on ->
                s.dynamicIsland = on
                NotifIsland.enabled = on
                s.save()
                runCatching { DownloadService.update(appCtx, s.downloads.items.toList()) }
            }
            if (s.dynamicIsland && NotifIsland.supportsAndroid16LiveUpdates && !NotifIsland.canPostLiveUpdates(appCtx)) {
                act("Allow Live Updates", AppleIcons.Bolt, cBlue, value = "Enable") {
                    NotifIsland.openLiveUpdatesSettings(appCtx)
                }
            }
        }
    }
}

// ── Toolbar ──────────────────────────────────────────────────────────────────

@Composable
private fun ToolbarSettings(s: BrowserState) {
    val chosen = s.toolbarItems.filter { it != "menu" }
    val rest = TOOLBAR_ACTIONS.filter { it.first != "menu" && it.first !in chosen }
    val tab = s.tabs.getOrNull(s.current)
    val edit = remember { ToolbarEditState() }
    var pageOrigin by remember { mutableStateOf(Offset.Zero) }

    Box(
        Modifier
            .fillMaxSize()
            .onGloballyPositioned { pageOrigin = it.positionInRoot() }
    ) {
        SettingsScroll {
            SGroup(
                header = "Preview",
                footer = "Drag or tap a control to customize."
            ) {
                row {
                    Column(Modifier.fillMaxWidth().padding(14.dp)) {
                        if (tab != null) {
                            ToolbarBar(
                                s = s,
                                tab = tab,
                                rows = s.toolbarRows,
                                onLinkTap = {},
                                onPanel = {},
                                onMenu = {},
                                editable = true,
                                preview = true,
                                edit = edit,
                                onMove = { from, to ->
                                    s.moveToolbarControl(from, to)
                                },
                                onRemove = { id ->
                                    s.removeToolbarControl(id)
                                    val name = TOOLBAR_ACTIONS.firstOrNull { it.first == id }?.second ?: id
                                    s.notify("$name removed")
                                }
                            )
                            Spacer(Modifier.height(10.dp))
                        } else {
                            Text("Open a tab to preview the toolbar.", color = TextTertiary, fontSize = 12.sp)
                        }
                        if (rest.isEmpty()) {
                            Text("Every control is on the bar.", color = TextTertiary, fontSize = 12.sp)
                        } else {
                            Text("Available · max $TOOLBAR_MAX_ITEMS icons on the bar", color = TextSecondary, fontSize = 12.sp, fontWeight = FontWeight.SemiBold)
                            Spacer(Modifier.height(7.dp))
                            rest.chunked(4).forEachIndexed { rowIndex, chunk ->
                                Row(
                                    Modifier.fillMaxWidth(),
                                    horizontalArrangement = Arrangement.spacedBy(8.dp)
                                ) {
                                    chunk.forEach { (id, label) ->
                                        ToolbarTrayControl(
                                            s = s,
                                            id = id,
                                            label = label,
                                            rows = s.toolbarRows,
                                            edit = edit,
                                            onDrop = { drop ->
                                                s.addToolbarControl(drop.id, drop.index, drop.leftOfLink, drop.lower)
                                                s.barVisible = true
                                            },
                                            onTap = {
                                                s.addToolbarControl(id, chosen.size, false, s.toolbarRows == 1)
                                                s.barVisible = true
                                            },
                                            modifier = Modifier.weight(1f)
                                        )
                                    }
                                    repeat(4 - chunk.size) { Spacer(Modifier.weight(1f)) }
                                }
                                if (rowIndex < rest.chunked(4).lastIndex) Spacer(Modifier.height(9.dp))
                            }
                        }
                    }
                }
            }

            SGroup(
                header = "Behavior",
                footer = if (s.overlayToolbar) "Toolbar floats over pages and auto-hides smoothly on scroll."
                else "Pages stay docked cleanly next to the toolbar with zero overlap."
            ) {
                seg("Toolbar position", listOf("Bottom", "Top"), if (s.barTop) 1 else 0) {
                    s.barTop = (it == 1); s.barVisible = true; s.save(); s.syncToolbarViewport()
                }
                sw("Floating toolbar", s.overlayToolbar, "Overlap website content") {
                    s.overlayToolbar = it; s.barVisible = true; s.save(); s.syncToolbarViewport()
                }
                if (s.overlayToolbar) {
                    sw("Auto-hide on scroll", s.autoHide) {
                        s.autoHide = it; s.barVisible = true; s.save()
                    }
                }
            }
            SGroup {
                act("Reset toolbar", AppleIcons.Refresh, cGray) { s.resetToolbar() }
            }
        }

        if (edit.dragId != null) {
            TrayDragGhost(edit = edit, pageOrigin = pageOrigin)
        }
    }
}

/** A draggable control tile in the Settings tray. Tapping adds it to the bar. */
@Composable
private fun ToolbarTrayControl(
    s: BrowserState,
    id: String,
    label: String,
    rows: Int,
    edit: ToolbarEditState,
    onDrop: (ToolbarDrop) -> Unit,
    onTap: () -> Unit,
    modifier: Modifier = Modifier
) {
    val view = LocalView.current
    val style = LocalGlassStyle.current
    val origin = remember { mutableStateOf(Offset.Zero) }
    val items = s.toolbarItems.filter { it != "menu" }
    val latestDrop by rememberUpdatedState(onDrop)
    val dragging = edit.dragId == id

    val liftState = animateFloatAsState(
        if (dragging) -6f else 0f,
        spring(dampingRatio = 0.75f, stiffness = 700f),
        label = "trayLift"
    )
    val scaleState = animateFloatAsState(
        if (dragging) 0.94f else 1f,
        spring(dampingRatio = 0.8f, stiffness = 600f),
        label = "trayScale"
    )

    Column(
        modifier
            .onGloballyPositioned {
                val p = it.positionInRoot()
                origin.value = p
                edit.trayOrigins[id] = Rect(p.x, p.y, p.x + it.size.width, p.y + it.size.height)
            }
            .graphicsLayer {
                translationY = liftState.value
                val sc = scaleState.value
                scaleX = sc
                scaleY = sc
                alpha = if (dragging) 0.3f else 1f
                shadowElevation = if (dragging) 14.dp.toPx() else 0f
            }
            .pointerInput(id, items, rows) {
                detectDragGesturesAfterLongPress(
                    onDragStart = { local ->
                        performDragStart(view)
                        edit.beginTrayDrag(
                            id = id,
                            at = origin.value + local,
                            items = items,
                            rows = rows,
                            leftOfLink = s.toolbarLeft
                        )
                    },
                    onDrag = { change, _ ->
                        change.consume()
                        edit.moveTrayDrag(origin.value + change.position)
                    },
                    onDragEnd = {
                        edit.finishTrayDrag()?.let { latestDrop(it) }
                    },
                    onDragCancel = { edit.reset() }
                )
            }
            .padding(vertical = 2.dp),
        horizontalAlignment = Alignment.CenterHorizontally
    ) {
        Box(
            Modifier
                .size(44.dp)
                .glassTile(RoundedCornerShape(16.dp), 0.12f, style.accent),
            contentAlignment = Alignment.Center
        ) {
            // The very same artwork the toolbar shows, so both places match.
            ToolbarControlGlyph(
                id = id,
                size = 21.dp,
                tint = style.accent,
                strokeWidth = 1.8.dp
            )
        }
        Spacer(Modifier.height(4.dp))
        Text(
            label,
            color = TextSecondary,
            fontSize = 9.5.sp,
            maxLines = 1,
            overflow = androidx.compose.ui.text.style.TextOverflow.Ellipsis
        )
    }
}

/** Floating copy of a tray control while it is being dragged. */
@Composable
private fun TrayDragGhost(edit: ToolbarEditState, pageOrigin: Offset) {
    val style = LocalGlassStyle.current
    val id = edit.dragId ?: return
    Box(
        Modifier
            .offset {
                val p = edit.pointer
                IntOffset(
                    (p.x - pageOrigin.x - 25.dp.toPx()).roundToInt(),
                    (p.y - pageOrigin.y - 25.dp.toPx()).roundToInt()
                )
            }
            .size(50.dp)
            .liquidGlass(CircleShape, 1.2f)
            .padding(13.dp),
        contentAlignment = Alignment.Center
    ) {
        ToolbarControlGlyph(
            id = id,
            size = 24.dp,
            tint = style.accent,
            strokeWidth = 1.9.dp
        )
    }
}

// ── Downloads ────────────────────────────────────────────────────────────────

@Composable
private fun DownloadSettings(s: BrowserState) {
    val ctx = androidx.compose.ui.platform.LocalContext.current
    val on = s.videoDownload
    // The engine is only touched while the switch is on (even reading its version loads the library).
    LaunchedEffect(on) { if (on) YtDlpEngine.loadState(ctx) }
    val updateValue = if (YtDlpEngine.updating) "Checking…"
        else YtDlpEngine.updateStatus.takeIf { it.isNotBlank() && !(it.startsWith("Busy") && !YtDlpEngine.hasActiveDownloads()) }
    var mediaVisible by remember { mutableStateOf(MediaVisibility.isOn(ctx)) }

    SettingsScroll {
        SGroup {
            sw("Video download", on) { s.setVideoDownload(it) }
            if (on) {
                sw("Always best quality", s.alwaysBestQuality) {
                    s.alwaysBestQuality = it; s.save()
                }
            }
        }
        if (on) {
            SGroup(header = "Video engine") {
                info("Version", YtDlpEngine.engineVersion.ifBlank { "…" })
                if (YtDlpEngine.engineProblem.isNotBlank()) info("Problem", YtDlpEngine.engineProblem)
                act("Update engine", AppleIcons.Refresh, cBlue, value = updateValue) {
                    if (!YtDlpEngine.updating) {
                        YtDlpEngine.updateNow(ctx) { r ->
                            s.notify(
                                when (r) {
                                    "updated" -> "Video engine updated"
                                    "current" -> "Video engine is up to date"
                                    "busy" -> "Finish or pause the running downloads first"
                                    else -> "Couldn't update · check your connection"
                                }
                            )
                        }
                    }
                }
                act("Repair engine", AppleIcons.Refresh, cGray, value = if (YtDlpEngine.repairing) "Repairing…" else null) {
                    if (!YtDlpEngine.repairing) {
                        YtDlpEngine.repairNow(ctx) { ok ->
                            val ver = YtDlpEngine.engineVersion.takeIf { it.isNotBlank() && it != "bundled build" }
                            s.notify(
                                if (ok) (if (ver != null) "Video engine repaired ($ver)" else "Video engine repaired")
                                else "Pause active downloads first, or reopen Aurex and retry"
                            )
                        }
                    }
                }
            }
        }
        val dlVer = DlPrefs.version
        val maxConc = remember(dlVer) { DlPrefs.maxConcurrent(ctx) }
        val wifiOnly = remember(dlVer) { DlPrefs.wifiOnly(ctx) }
        val speedCap = remember(dlVer) { DlPrefs.speedLimitKbps(ctx) }
        val schedMode = remember(dlVer) { DlPrefs.scheduleMode(ctx) }
        val freeBytes = remember(dlVer) { DownloadTools.freeBytes(ctx) }

        SGroup(
            header = "Queue & speed",
            footer = if (wifiOnly) "Queued downloads pause on mobile data and resume automatically on Wi-Fi."
            else "Tap values to cycle simultaneous downloads, speed cap, or download schedule."
        ) {
            act("Simultaneous downloads", AppleIcons.Download, cBlue, value = "$maxConc") {
                DlPrefs.setMaxConcurrent(ctx, DlPrefs.nextConcurrent(maxConc))
                s.downloads.onSettingsChanged()
            }
            act("Speed limit", AppleIcons.Speed, cTeal, value = DlPrefs.speedLimitLabel(speedCap)) {
                DlPrefs.setSpeedLimitKbps(ctx, DlPrefs.nextSpeedLimit(speedCap))
            }
            act("Download schedule", AppleIcons.History, cIndigo, value = DlPrefs.scheduleLabel(schedMode)) {
                DlPrefs.setScheduleMode(ctx, DlPrefs.nextScheduleMode(schedMode))
                s.downloads.onSettingsChanged()
            }
            sw("Wi-Fi only", wifiOnly, "Queue downloads until Wi-Fi connects") {
                DlPrefs.setWifiOnly(ctx, it)
                s.downloads.onSettingsChanged()
            }
        }
        SGroup(
            header = "Storage",
            footer = (if (mediaVisible) "Visible in Downloads/AurexBrowser." else "Hidden from Gallery & File Manager.") +
                " " +
                (if (s.deleteLocalFiles) "Deleting removes local files too." else "Deleting keeps saved files on device.") +
                (if (freeBytes >= 0L) " · ${formatBytes(freeBytes)} free." else "")
        ) {
            sw("Files visibility", mediaVisible) {
                mediaVisible = it; MediaVisibility.set(ctx, it)
            }
            sw("Delete local files", s.deleteLocalFiles, "Also delete from device storage") {
                s.deleteLocalFiles = it; s.save()
            }
            act("Open downloads folder", AppleIcons.FolderZip, cBlue) {
                if (!DownloadTools.openDownloadsFolder(ctx)) s.notify("Open Files → Downloads/AurexBrowser")
            }
        }
    }
}

// ── Privacy ──────────────────────────────────────────────────────────────────

@Composable
private fun PrivacySettings(s: BrowserState, onClearData: () -> Unit, open: (Int) -> Unit = {}) {
    val pCtx = androidx.compose.ui.platform.LocalContext.current
    val siteHost = s.currentSiteHost()
    val dohName = DOH_PROVIDERS.getOrNull(s.dohMode)?.name?.substringBefore(' ') ?: "System"
    val permCount = remember(s.sitePrivacy.version) { s.sitePrivacy.allRules().size }
    val pwCount = remember(PasswordVault.version) { PasswordVault.all(pCtx).size }
    val hiddenCount = remember(s.distractions.version) { s.distractions.totalPersistentCount() }
    val hiddenSites = remember(s.distractions.version) { s.distractions.totalPersistentSites() }
    SettingsScroll {
        SGroup {
            row(INSET_ICON, "Passwords vault autofill biometric generator breach csv keystore passkey credentials") {
                SRow("Passwords", AppleIcons.Lock, cBlue, if (pwCount > 0) "$pwCount saved" else null, chevron = true) { open(19) }
            }
            nav("Privacy dashboard", AppleIcons.Shield, cGreen, "${s.blocked} blocked") { open(14) }
            nav("Filter lists", AppleIcons.Article, cBlue, "${s.blocker.ruleCount}") { open(15) }
            nav("Site permissions", AppleIcons.Security, cPurple, if (permCount > 0) "$permCount" else null) { open(16) }
            row(INSET_ICON, "Hidden distracting items hide remove elements popup banner distraction control reset") {
                SRow(
                    "Hidden distracting items",
                    AppleIcons.VisibilityOff,
                    cBlue,
                    value = if (hiddenCount > 0) "$hiddenCount · $hiddenSites ${if (hiddenSites == 1) "site" else "sites"}" else "None",
                    chevron = true
                ) { open(21) }
            }
            nav("DNS & security", AppleIcons.Lock, cTeal, dohName) { open(17) }
        }
        SGroup(header = "Protection") {
            sw("Adblock", s.adblock) {
                s.adblock = it; s.applySettings(); s.save()
            }
            sw("Popup & redirect blocker", s.popupBlock) {
                s.popupBlock = it; s.applySettings(); s.save()
            }
            sw("Block 3rd-party cookies", !s.thirdPartyCookies) {
                s.thirdPartyCookies = !it; s.applySettings(); s.save()
            }
            sw("HTTPS-Only Mode", s.httpsOnly) {
                s.httpsOnly = it; s.save()
            }
            sw("Fingerprinting protection", s.fingerprintShield) {
                s.fingerprintShield = it; s.applySettings(); s.save()
            }
            if (siteHost.isNotEmpty()) {
                sw("Trust " + siteHost, s.isSiteTrusted(siteHost)) {
                    s.setSiteTrusted(siteHost, it)
                }
            }
            if (s.trustedSites.isNotEmpty()) {
                act("Clear trusted sites", value = "${s.trustedSites.size}") { s.clearTrustedSites() }
            }
        }
        SGroup(
            header = "Locks & content",
            footer = "Protected by phone lock · ${s.adultBlocked} adult blocked"
        ) {
            sw("Lock private tabs", s.incognitoLock) { s.toggleIncognitoLock(it) }
            sw("Block adult content", s.blockAdult) { s.setAdultFilter(it) }
            if (s.adultAllowed.isNotEmpty()) {
                act("Clear allowed sites", value = "${s.adultAllowed.size}") { s.clearAdultAllowed() }
            }
            act("Update site list", value = "${AdultFilter.size}") {
                AdultFilter.loadBigList(true); s.notify("Updating the adult-site list")
            }
        }
        SGroup(header = "Data") {
            act("Clear cache", AppleIcons.DeleteSweep, cGray) { s.clearCache() }
            act("Clear cookies & site data", AppleIcons.Cookie, cGray) { s.clearCookies() }
            act("Clear browsing data", destructive = true, onClick = onClearData)
        }
    }
}

// ── Gestures ─────────────────────────────────────────────────────────────────

@Composable
private fun SwipeSettings(s: BrowserState) {
    SettingsScroll {
        SGroup(header = "Browsing") {
            sw("Pull to refresh", s.pullToRefresh, "Pull down at top of page to reload") {
                s.pullToRefresh = it; s.save()
            }
            sw("Swipe address bar", s.swipeLinkTabSwitch, "Left/right for tabs · Swipe up for all tabs") {
                s.swipeLinkTabSwitch = it; s.save()
            }
        }
        SGroup(
            header = "Lists & Media",
            footer = "Applies to Start page, Downloads, Bookmarks, History & Aurex Player rows."
        ) {
            sw("Swipe right to delete", s.swipeDlRightDelete) {
                s.swipeDlRightDelete = it; s.save()
            }
            sw("Swipe left to share", s.swipeDlLeftShare) {
                s.swipeDlLeftShare = it; s.save()
            }
        }
    }
}

// ── Menu ─────────────────────────────────────────────────────────────────────

@Composable
private fun MenuSettings(s: BrowserState) {
    val style = LocalGlassStyle.current
    val dark = LocalPalette.current.dark
    val pinned = s.menuPinned.mapNotNull { MenuAction.byId(it) }
    val rest = MenuAction.values().filter { it !in pinned }
    val reorder = remember { ReorderState() }
    val ids = pinned.map { it.id }

    SettingsScroll {
        Column(Modifier.fillMaxWidth()) {
            Text(
                "IN MENU",
                color = TextSecondary, fontSize = 12.sp,
                fontWeight = FontWeight.Medium, letterSpacing = 0.3.sp,
                modifier = Modifier.padding(start = 16.dp, bottom = 6.dp)
            )
            if (pinned.isEmpty()) {
                Box(
                    Modifier
                        .fillMaxWidth()
                        .groupedSurface(CardShape)
                        .padding(16.dp)
                ) {
                    Text("Nothing here yet.", color = TextTertiary, fontSize = 15.sp)
                }
            } else {
                // Unclipped floating glass card stack: lifted item floats freely above neighbors with zero shadow clip!
                Column(
                    Modifier.fillMaxWidth(),
                    verticalArrangement = Arrangement.spacedBy(6.dp)
                ) {
                    pinned.forEachIndexed { index, action ->
                        key(action.id) {
                            DragReorderRow(
                                item = action.id,
                                index = index,
                                items = ids,
                                state = reorder,
                                itemSpacing = 6.dp,
                                onReorder = { from, to -> s.movePinned(pinned[from], to - from) },
                                modifier = Modifier.fillMaxWidth()
                            ) { _, dragging, handleMod ->
                                val cardShape = VerticalCardShape
                                SwipeActionRow(
                                    enabled = reorder.activeIndex < 0,
                                    deleteOn = true,
                                    shareOn = false,
                                    canShare = false,
                                    onDelete = { s.togglePinned(action) },
                                    onShare = {},
                                    onShareBlocked = {},
                                    cornerDp = VerticalCardRadius,
                                    deleteIcon = AppleIcons.VisibilityOff,
                                    deleteDesc = "Hide"
                                ) {
                                    Row(
                                        Modifier
                                            .fillMaxWidth()
                                            .groupedSurface(cardShape, reactive = false)
                                            .then(
                                                if (dragging) Modifier
                                                    .background(style.accent.copy(alpha = if (dark) 0.16f else 0.10f), cardShape)
                                                    .border(1.4.dp, style.accent.copy(alpha = 0.78f), cardShape)
                                                else Modifier
                                            )
                                            .padding(start = 12.dp, end = 6.dp, top = 7.dp, bottom = 7.dp),
                                        verticalAlignment = Alignment.CenterVertically
                                    ) {
                                        // Crisp slot position badge
                                        Box(
                                            Modifier
                                                .size(22.dp)
                                                .clip(CircleShape)
                                                .background(
                                                    if (dragging) style.accent
                                                    else TextPrimary.copy(alpha = if (dark) 0.10f else 0.08f)
                                                ),
                                            contentAlignment = Alignment.Center
                                        ) {
                                            Text(
                                                "${index + 1}",
                                                color = if (dragging) Color.White else TextSecondary,
                                                fontSize = 11.sp,
                                                fontWeight = FontWeight.Bold
                                            )
                                        }
                                        Spacer(Modifier.width(10.dp))
                                        Squircle(menuActionIcon(action), style.accent)
                                        Spacer(Modifier.width(11.dp))
                                        Text(
                                            action.label,
                                            color = TextPrimary,
                                            fontSize = 15.5.sp,
                                            fontWeight = if (dragging) FontWeight.SemiBold else FontWeight.Medium,
                                            letterSpacing = (-0.25).sp,
                                            maxLines = 1,
                                            overflow = TextOverflow.Ellipsis,
                                            modifier = Modifier.weight(1f)
                                        )
                                        // Quick 1-tap hide button
                                        GlassIconButton(
                                            AppleIcons.VisibilityOff, "Hide", { s.togglePinned(action) },
                                            size = 32.dp, iconSize = 16.dp, filled = false
                                        )
                                        Spacer(Modifier.width(2.dp))
                                        // Instant Apple SF Symbol `≡` drag handle (zero long-press delay!)
                                        Box(
                                            Modifier
                                                .size(width = 38.dp, height = 36.dp)
                                                .clip(RoundedCornerShape(12.dp))
                                                .then(
                                                    if (dragging) Modifier.background(style.accent.copy(alpha = 0.22f))
                                                    else Modifier
                                                )
                                                .then(handleMod),
                                            contentAlignment = Alignment.Center
                                        ) {
                                            Icon(
                                                AppleIcons.DragHandle,
                                                contentDescription = "Drag to reorder",
                                                tint = if (dragging) style.accent else TextSecondary,
                                                modifier = Modifier.size(19.dp)
                                            )
                                        }
                                    }
                                }
                            }
                        }
                    }
                }
            }
            Text(
                "Drag ≡ to reorder instantly, or swipe right to hide.",
                color = TextTertiary, fontSize = 12.sp, lineHeight = 16.sp,
                modifier = Modifier.padding(start = 16.dp, end = 16.dp, top = 7.dp)
            )
        }

        if (rest.isNotEmpty()) {
            SGroup(header = "Hidden") {
                rest.forEach { action ->
                    row(INSET_ICON) {
                        SRow(
                            action.label, menuActionIcon(action), cGray,
                            trailing = {
                                Icon(AppleIcons.Add, null, tint = style.accent, modifier = Modifier.size(19.dp))
                            },
                            onClick = { s.togglePinned(action) }
                        )
                    }
                }
            }
        }

        SGroup {
            if (rest.isNotEmpty()) {
                act("Show all") { s.showAllMenu() }
            }
            act("Reset to default") { s.resetMenu() }
        }
    }
}

// ── Media ────────────────────────────────────────────────────────────────────

@Composable
private fun MediaSettings(s: BrowserState, open: (Int) -> Unit = {}) {
    val ctx = androidx.compose.ui.platform.LocalContext.current
    var mediaAppIcon by remember { mutableStateOf(MediaHubStore.isAppIconEnabled(ctx)) }
    var defTick by remember { mutableIntStateOf(0) }
    val owner = ctx as? androidx.lifecycle.LifecycleOwner
    androidx.compose.runtime.DisposableEffect(owner) {
        if (owner == null) {
            onDispose {}
        } else {
            val obs = androidx.lifecycle.LifecycleEventObserver { _, ev ->
                if (ev == androidx.lifecycle.Lifecycle.Event.ON_RESUME) {
                    mediaAppIcon = MediaHubStore.isAppIconEnabled(ctx)
                    defTick++
                }
            }
            owner.lifecycle.addObserver(obs)
            onDispose { owner.lifecycle.removeObserver(obs) }
        }
    }
    val defVidLabel = remember(defTick) { MediaHubStore.defaultMediaStatusLabel(ctx, isVideo = true) }
    val defAudLabel = remember(defTick) { MediaHubStore.defaultMediaStatusLabel(ctx, isVideo = false) }
    val siteQualities = remember(s.siteQualityVersion) { SiteQualityPrefs.allHosts(ctx) }
    val activeTabNow = s.tabs.getOrNull(s.current)
    // Never expose a Private/Incognito tab's website name inside Settings -> Media -> Video quality!
    val curHost = if (activeTabNow == null || activeTabNow.incognito) "" else SiteQualityPrefs.canonicalHost(activeTabNow.url)
    val curHostQ = remember(s.siteQualityVersion, curHost) { SiteQualityPrefs.forHost(ctx, curHost) }
    val onlineWatchCount = remember(MediaHubStore.onlineHistoryVersion, defTick) { MediaHubStore.onlineWatchHistory(ctx).size }

    SettingsScroll {
        SGroup(
            header = "System integration",
            footer = "Set both Default video & Default audio player right here — works simultaneously on HyperOS & all Android phones."
        ) {
            sw("Aurex Player app icon", mediaAppIcon, "Show in App Drawer & Home screen") { on ->
                if (MediaHubStore.setAppIconEnabled(ctx, on)) {
                    mediaAppIcon = MediaHubStore.isAppIconEnabled(ctx)
                    s.notify(if (mediaAppIcon) "Aurex Player icon added to launcher" else "Aurex Player icon hidden")
                }
            }
            act(
                "Default video player",
                AppleIcons.Video,
                cBlue,
                value = defVidLabel
            ) {
                s.notify(MediaHubStore.requestSetDefaultMedia(ctx, isVideo = true))
            }
            act(
                "Default audio player",
                AppleIcons.MusicNote,
                cRed,
                value = defAudLabel
            ) {
                s.notify(MediaHubStore.requestSetDefaultMedia(ctx, isVideo = false))
            }
            act(
                "System default apps",
                AppleIcons.Settings,
                cGray,
                value = "Android settings"
            ) {
                val intents = listOf(
                    android.content.Intent(android.provider.Settings.ACTION_MANAGE_DEFAULT_APPS_SETTINGS),
                    android.content.Intent(
                        android.provider.Settings.ACTION_APPLICATION_DETAILS_SETTINGS,
                        android.net.Uri.parse("package:${ctx.packageName}")
                    )
                )
                for (itIntent in intents) {
                    if (runCatching { ctx.startActivity(itIntent.addFlags(android.content.Intent.FLAG_ACTIVITY_NEW_TASK)) }.isSuccess) break
                }
            }
        }
        SGroup(header = "Playback") {
            sw("Floating media button", s.mediaFab) {
                s.mediaFab = it; s.save()
            }
            sw("Background playback", s.backgroundPlay) {
                s.updateBackgroundPlay(it)
            }
            sw(
                "Auto picture-in-picture",
                checked = s.effectiveAutoPip,
                sub = if (s.backgroundPlay) null else "Requires Background playback",
                enabled = s.backgroundPlay
            ) {
                s.autoPip = it; s.save()
            }
            sw("Autoplay", s.autoplay) {
                s.autoplay = it; s.applySettings(); s.save()
            }
            sw("Online watch history", s.saveOnlineVideoHistory) { on ->
                s.saveOnlineVideoHistory = on
                MediaHubStore.setSaveOnlineVideoHistory(ctx, on)
                s.save()
            }
            if (onlineWatchCount > 0) {
                act(
                    "Clear online watch history",
                    AppleIcons.DeleteSweep,
                    cGray,
                    value = "$onlineWatchCount ${if (onlineWatchCount == 1) "video" else "videos"}"
                ) {
                    MediaHubStore.clearOnlineWatchHistory(ctx)
                    s.notify("Online watch history cleared")
                }
            }
        }
        val sbVer = SponsorBlock.version
        val sbCfg = remember(sbVer) { SponsorBlock.config(ctx) }
        val sbStatus = if (sbCfg.enabled) "On · ${sbCfg.activeCount()}" else "Off"
        SGroup {
            row(INSET_ICON, "SponsorBlock sponsor selfpromo intro outro preview filler whitelist import export seekbar youtube") {
                SRow("SponsorBlock", AppleIcons.Bolt, cGreen, sbStatus, chevron = true) { open(18) }
            }
        }
        val style = LocalGlassStyle.current
        val ytQ = remember(s.siteQualityVersion) { SiteQualityPrefs.forHost(ctx, "youtube.com") }
        SGroup(
            header = "Video quality",
            footer = when (s.defaultVideoQuality) {
                SiteQualityPrefs.BEST -> "Best selects the highest resolution available (up to 4K). Per-website rules override default."
                0 -> "Auto adapts to your connection. Tap a preset or website below to lock its resolution."
                else -> "Applies automatically on YouTube & streaming sites. Per-website rules override default."
            }
        ) {
            row(INSET, "Preferred resolution Best Auto 4K 1440p 1080p 720p 480p 360p video quality") {
                Column(
                    Modifier
                        .fillMaxWidth()
                        .padding(horizontal = 16.dp, vertical = 12.dp),
                    verticalArrangement = Arrangement.spacedBy(10.dp)
                ) {
                    Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                        Squircle(AppleIcons.HighQuality, cBlue)
                        Spacer(Modifier.width(12.dp))
                        Column(Modifier.weight(1f)) {
                            Text("Preferred resolution", color = TextPrimary, fontSize = 16.sp, letterSpacing = (-0.3).sp)
                            Text(
                                if (s.defaultVideoQuality == SiteQualityPrefs.BEST) "Select highest quality available"
                                else if (s.defaultVideoQuality == 0) "Automatic per network"
                                else "Default target · ${SiteQualityPrefs.labelOf(s.defaultVideoQuality)}",
                                color = TextSecondary,
                                fontSize = 12.sp,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis
                            )
                        }
                        Spacer(Modifier.width(8.dp))
                        Text(
                            SiteQualityPrefs.labelOf(s.defaultVideoQuality),
                            color = style.accent,
                            fontSize = 15.sp,
                            fontWeight = FontWeight.SemiBold
                        )
                    }
                    Row(
                        Modifier
                            .fillMaxWidth()
                            .horizontalScroll(rememberScrollState()),
                        horizontalArrangement = Arrangement.spacedBy(6.dp)
                    ) {
                        SiteQualityPrefs.PRESETS.forEach { preset ->
                            val sel = s.defaultVideoQuality == preset
                            Box(
                                Modifier
                                    .clip(Capsule)
                                    .background(
                                        if (sel) style.accent else TextPrimary.copy(alpha = 0.09f),
                                        Capsule
                                    )
                                    .border(
                                        0.7.dp,
                                        if (sel) Color.White.copy(alpha = 0.35f) else Separator,
                                        Capsule
                                    )
                                    .clickableHaptic(kind = Hx.TICK) {
                                        s.defaultVideoQuality = preset
                                        SiteQualityPrefs.setDefaultQuality(ctx, preset)
                                        s.save()
                                        s.onVideoQualityChanged()
                                    }
                                    .padding(horizontal = 12.dp, vertical = 6.dp)
                            ) {
                                Text(
                                    SiteQualityPrefs.labelOf(preset),
                                    color = if (sel) Color.White else TextPrimary,
                                    fontSize = 12.5.sp,
                                    fontWeight = if (sel) FontWeight.Bold else FontWeight.Medium,
                                    maxLines = 1
                                )
                            }
                        }
                    }
                }
            }
            if (siteQualities.none { it.first == "youtube.com" }) {
                act(
                    "youtube.com",
                    AppleIcons.Video,
                    cRed,
                    value = if (ytQ > 0) SiteQualityPrefs.labelOf(ytQ) else "Default"
                ) {
                    val next = SiteQualityPrefs.nextPreset(ytQ)
                    SiteQualityPrefs.setForHost(ctx, "youtube.com", next)
                    s.siteQualityVersion++
                    s.onVideoQualityChanged()
                }
            }
            if (curHost.isNotEmpty() && curHost != "youtube.com" && siteQualities.none { it.first == curHost }) {
                act(
                    curHost,
                    AppleIcons.Video,
                    cTeal,
                    value = if (curHostQ > 0) SiteQualityPrefs.labelOf(curHostQ) else "Default"
                ) {
                    val next = SiteQualityPrefs.nextPreset(curHostQ)
                    SiteQualityPrefs.setForHost(ctx, curHost, next)
                    s.siteQualityVersion++
                    s.onVideoQualityChanged()
                }
            }
            siteQualities.forEach { (host, q) ->
                act(
                    host,
                    AppleIcons.Video,
                    if (host == "youtube.com") cRed else cTeal,
                    value = SiteQualityPrefs.labelOf(q)
                ) {
                    val next = SiteQualityPrefs.nextPreset(q)
                    SiteQualityPrefs.setForHost(ctx, host, next)
                    s.siteQualityVersion++
                    s.onVideoQualityChanged()
                }
            }
            if (siteQualities.isNotEmpty()) {
                act("Reset per-website quality", destructive = true) {
                    SiteQualityPrefs.clearAllHosts(ctx)
                    s.siteQualityVersion++
                    s.onVideoQualityChanged()
                    s.notify("Per-website video qualities reset")
                }
            }
        }
    }
}

// ── Search engine ────────────────────────────────────────────────────────────

@Composable
private fun SearchSettings(s: BrowserState) {
    val style = LocalGlassStyle.current
    val ctx = androidx.compose.ui.platform.LocalContext.current
    val ver = CustomSearchEngines.version
    val customEngines = remember(ver) { CustomSearchEngines.customList(ctx) }
    val allEngines = remember(ver) { CustomSearchEngines.all(ctx) }
    var showAdd by remember { mutableStateOf(false) }
    var newName by remember { mutableStateOf("") }
    var newUrl by remember { mutableStateOf("") }

    SettingsScroll {
        SGroup(header = "Built-in") {
            ENGINES.forEachIndexed { i, eng ->
                row(58.dp, eng.name + " search engine") {
                    Row(
                        Modifier
                            .fillMaxWidth()
                            .clickableHaptic { s.engine = i; s.save() }
                            .padding(horizontal = 16.dp, vertical = 8.dp),
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        SearchEngineIcon(eng.name, 30.dp)
                        Spacer(Modifier.width(12.dp))
                        Text(
                            eng.name, color = TextPrimary, fontSize = 16.sp,
                            letterSpacing = (-0.3).sp, modifier = Modifier.weight(1f)
                        )
                        if (s.engine == i) {
                            Icon(AppleIcons.Check, null, tint = style.accent, modifier = Modifier.size(20.dp))
                        }
                    }
                }
            }
        }
        SGroup(
            header = "Custom search engines",
            footer = "Use %s where the search query goes (e.g. https://kagi.com/search?q=%s)."
        ) {
            customEngines.forEachIndexed { ci, eng ->
                val idx = ENGINES.size + ci
                row(58.dp, eng.name + " custom search engine") {
                    Row(
                        Modifier
                            .fillMaxWidth()
                            .clickableHaptic { s.engine = idx; s.save() }
                            .padding(horizontal = 16.dp, vertical = 8.dp),
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        SearchEngineIcon(eng.name, 30.dp)
                        Spacer(Modifier.width(12.dp))
                        Column(Modifier.weight(1f)) {
                            Text(eng.name, color = TextPrimary, fontSize = 15.5.sp, maxLines = 1, overflow = TextOverflow.Ellipsis)
                            Text(hostOf(eng.url), color = TextSecondary, fontSize = 11.5.sp, maxLines = 1, overflow = TextOverflow.Ellipsis)
                        }
                        if (s.engine == idx) {
                            Icon(AppleIcons.Check, null, tint = style.accent, modifier = Modifier.size(20.dp))
                            Spacer(Modifier.width(6.dp))
                        }
                        GlassIconButton(
                            AppleIcons.Close, "Remove engine",
                            onClick = {
                                if (s.engine == idx) { s.engine = 0; s.save() }
                                else if (s.engine > idx) { s.engine = (s.engine - 1).coerceAtLeast(0); s.save() }
                                CustomSearchEngines.remove(ctx, eng.name)
                            },
                            size = 28.dp, iconSize = 14.dp, filled = false
                        )
                    }
                }
            }
            if (showAdd) {
                row(INSET, "Add custom search engine") {
                    Column(
                        Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 12.dp),
                        verticalArrangement = Arrangement.spacedBy(8.dp)
                    ) {
                        Box(
                            Modifier.fillMaxWidth().glassTile(RoundedCornerShape(12.dp), 0.12f).padding(horizontal = 12.dp, vertical = 9.dp)
                        ) {
                            if (newName.isEmpty()) Text("Name (e.g. Kagi, Perplexity)", color = TextTertiary, fontSize = 14.sp)
                            androidx.compose.foundation.text.BasicTextField(
                                value = newName,
                                onValueChange = { newName = it },
                                singleLine = true,
                                textStyle = androidx.compose.ui.text.TextStyle(color = TextPrimary, fontSize = 14.sp),
                                cursorBrush = androidx.compose.ui.graphics.SolidColor(style.accent),
                                modifier = Modifier.fillMaxWidth()
                            )
                        }
                        Box(
                            Modifier.fillMaxWidth().glassTile(RoundedCornerShape(12.dp), 0.12f).padding(horizontal = 12.dp, vertical = 9.dp)
                        ) {
                            if (newUrl.isEmpty()) Text("https://example.com/search?q=%s", color = TextTertiary, fontSize = 14.sp)
                            androidx.compose.foundation.text.BasicTextField(
                                value = newUrl,
                                onValueChange = { newUrl = it },
                                singleLine = true,
                                textStyle = androidx.compose.ui.text.TextStyle(color = TextPrimary, fontSize = 14.sp),
                                cursorBrush = androidx.compose.ui.graphics.SolidColor(style.accent),
                                modifier = Modifier.fillMaxWidth()
                            )
                        }
                        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp, Alignment.End)) {
                            GlassPillButton("Cancel", onClick = { showAdd = false; newName = ""; newUrl = "" })
                            GlassPillButton("Add", onClick = {
                                if (CustomSearchEngines.add(ctx, newName, newUrl)) {
                                    val updated = CustomSearchEngines.all(ctx)
                                    s.engine = (updated.lastIndex).coerceAtLeast(0)
                                    s.save()
                                    showAdd = false; newName = ""; newUrl = ""
                                    s.notify("Search engine added")
                                } else {
                                    s.notify("Enter a valid name and search URL")
                                }
                            }, accent = true)
                        }
                    }
                }
            } else {
                act("Add custom search engine", AppleIcons.Add, cBlue) { showAdd = true }
            }
        }
    }
    if (s.engine > allEngines.lastIndex) { s.engine = 0; s.save() }
}

@Composable
fun SearchEngineIcon(name: String, size: Dp = 32.dp) {
    val (bg, letter) = when (name.lowercase()) {
        "google" -> Pair(Color(0xFF4285F4), "G")
        "duckduckgo" -> Pair(Color(0xFFDE5833), "DDG")
        "brave" -> Pair(Color(0xFFFF5000), "B")
        "bing" -> Pair(Color(0xFF00838F), "b")
        "startpage" -> Pair(Color(0xFF6554AF), "S")
        "ecosia" -> Pair(Color(0xFF00897B), "E")
        "yahoo" -> Pair(Color(0xFF6001D2), "Y!")
        else -> Pair(Color(0xFF0A84FF), name.take(1).uppercase())
    }
    Box(
        Modifier
            .size(size)
            .clip(CircleShape)
            .background(
                Brush.linearGradient(
                    listOf(bg, bg.copy(alpha = 0.78f))
                )
            ),
        contentAlignment = Alignment.Center
    ) {
        Text(
            letter,
            color = Color.White,
            fontSize = if (letter.length > 2) 10.sp else 14.sp,
            fontWeight = FontWeight.Black
        )
    }
}

// ── General ──────────────────────────────────────────────────────────────────

@Composable
private fun GeneralSettings(s: BrowserState, onReset: () -> Unit, open: (Int) -> Unit = {}) {
    val ctx = androidx.compose.ui.platform.LocalContext.current
    val scope = rememberCoroutineScope()
    var logBusy by remember { mutableStateOf(false) }
    var cacheBytes by remember { mutableLongStateOf(-1L) }
    var customTabsEnabled by remember {
        mutableStateOf(
            ctx.getSharedPreferences("liquid", android.content.Context.MODE_PRIVATE)
                .getBoolean(PREF_CUSTOM_TABS_ENABLED, true)
        )
    }
    val allSearchEngines = remember(CustomSearchEngines.version) { CustomSearchEngines.all(ctx) }
    val engineName = allSearchEngines[s.engine.coerceIn(0, allSearchEngines.lastIndex)].name

    LaunchedEffect(Unit) {
        s.refreshDefaults()
        cacheBytes = kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.IO) {
            CacheManager.cacheSizeBytes(ctx)
        }
    }

    SettingsScroll {
        SGroup {
            nav(
                "Default browser",
                AppleIcons.Home,
                cBlue,
                value = if (s.isDefaultBrowser) "Default" else "Set default"
            ) { s.requestDefaultBrowser() }
            nav("Search engine", AppleIcons.Search, cIndigo, engineName) { open(8) }
            nav("App language", AppleIcons.Language, cBlue, autoLabel(AppLang.uiChoice, AppLang.nameOfUi())) { open(12) }
            nav("Website language", AppleIcons.Language, cTeal, autoLabel(AppLang.web, AppLang.nameOfWeb())) { open(13) }
        }
        SGroup(header = "Browsing") {
            sw("Open links in apps", s.openInApps) {
                s.openInApps = it; s.save()
            }
            sw("Open app links in Custom Tabs", customTabsEnabled, "Fast in-app browser for links from other apps") {
                customTabsEnabled = it
                ctx.getSharedPreferences("liquid", android.content.Context.MODE_PRIVATE)
                    .edit().putBoolean(PREF_CUSTOM_TABS_ENABLED, it).apply()
            }
            sw("Data saver", s.blockImages, "Block images") {
                s.blockImages = it; s.applySettings(); s.save()
            }
        }
        SGroup(header = "Tabs") {
            seg("Tabs position", listOf("Top", "Bottom"), if (s.tabsBottom) 1 else 0) { idx ->
                s.tabsBottom = (idx == 1)
                s.save()
            }
            seg("New tab opens", listOf("Start page", "Search", "Custom"), s.newTabBehavior) { m ->
                s.newTabBehavior = m
                s.save()
            }
            if (s.newTabBehavior == NewTabModes.CUSTOM_URL) {
                row(INSET, "Custom new tab URL homepage") {
                    val style = LocalGlassStyle.current
                    var draftUrl by remember(s.newTabCustomUrl) { mutableStateOf(s.newTabCustomUrl) }
                    Row(
                        Modifier
                            .fillMaxWidth()
                            .padding(horizontal = 16.dp, vertical = 10.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(8.dp)
                    ) {
                        Box(
                            Modifier
                                .weight(1f)
                                .glassTile(RoundedCornerShape(12.dp), 0.12f)
                                .padding(horizontal = 12.dp, vertical = 9.dp)
                        ) {
                            if (draftUrl.isEmpty()) Text("https://example.com", color = TextTertiary, fontSize = 13.5.sp)
                            androidx.compose.foundation.text.BasicTextField(
                                value = draftUrl,
                                onValueChange = { draftUrl = it },
                                singleLine = true,
                                textStyle = androidx.compose.ui.text.TextStyle(color = TextPrimary, fontSize = 13.5.sp),
                                cursorBrush = androidx.compose.ui.graphics.SolidColor(style.accent),
                                modifier = Modifier.fillMaxWidth()
                            )
                        }
                        GlassPillButton("Save", onClick = {
                            val cleaned = draftUrl.trim()
                            s.newTabCustomUrl = if (cleaned.isNotEmpty() && !cleaned.contains("://")) "https://$cleaned" else cleaned
                            s.save()
                            s.notify("New tab URL saved")
                        }, accent = true)
                    }
                }
            }
            val closeDays = listOf(0, 1, 7, 30)
            val closeIdx = closeDays.indexOf(s.autoCloseTabsDays).coerceAtLeast(0)
            seg("Auto-close inactive", listOf("Off", "1d", "7d", "30d"), closeIdx) {
                s.autoCloseTabsDays = closeDays[it]
                s.save()
                if (s.autoCloseTabsDays > 0) s.pruneInactiveTabs(force = true)
            }
        }
        SGroup(header = "Storage & reset") {
            act(
                "Clean cache",
                AppleIcons.DeleteSweep,
                cTeal,
                value = if (cacheBytes >= 0L) formatBytes(cacheBytes) else "…"
            ) {
                scope.launch {
                    s.hibernateIdleTabs(forceAggressive = true)
                    val freed = kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.IO) {
                        CacheManager.cleanSmart(ctx)
                    }
                    cacheBytes = kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.IO) {
                        CacheManager.cacheSizeBytes(ctx)
                    }
                    s.notify(if (freed > 1024L) "Freed ${formatBytes(freed)} & optimized RAM" else "Cache & RAM optimized")
                }
            }
            act("Copy log", AppleIcons.Copy, cBlue, value = if (logBusy) "Collecting…" else null) {
                if (!logBusy) {
                    logBusy = true
                    AppLog.collect(ctx) { text ->
                        logBusy = false
                        s.notify(if (AppLog.copy(ctx, text)) "Log copied" else "Couldn't copy the log")
                    }
                }
            }
            act("Reset all settings", AppleIcons.Refresh, cRed, destructive = true, onClick = onReset)
        }
    }
}


// ── Player settings ──────────────────────────────────────────────────────────

@Composable
private fun PlayerSettings(s: BrowserState) {
    val ctx = androidx.compose.ui.platform.LocalContext.current
    val style = LocalGlassStyle.current
    val cfg = remember(PlayerPrefs.version, s.autoLandscape) { PlayerPrefs.config(ctx) }
    val speedSub = if (cfg.rememberSpeed && kotlin.math.abs(cfg.savedSpeed - 1f) > 0.01f) {
        "Saved · ${PlayerPrefs.holdSpeedLabel(cfg.savedSpeed)}"
    } else "Keep playback speed across videos"
    val brightSub = if (cfg.rememberBrightness && cfg.savedBrightness >= 0.02f) {
        "Saved · ${(cfg.savedBrightness * 100f).roundToInt()}%"
    } else "Keep player brightness across videos"
    val volSub = if (cfg.rememberVolume && cfg.savedVolume >= 0f) {
        "Saved · ${(cfg.savedVolume * 100f).roundToInt()}%"
    } else "Keep player volume across videos"

    SettingsScroll {
        SGroup(header = "Remember") {
            sw("Remember video speed", cfg.rememberSpeed, speedSub) {
                PlayerPrefs.setRememberSpeed(ctx, it)
            }
            sw("Remember brightness", cfg.rememberBrightness, brightSub) {
                PlayerPrefs.setRememberBrightness(ctx, it)
            }
            sw("Remember volume", cfg.rememberVolume, volSub) {
                PlayerPrefs.setRememberVolume(ctx, it)
            }
            sw("Resume playback", cfg.resumePlayback, "Continue videos where you left off") {
                PlayerPrefs.setResumePlayback(ctx, it)
            }
        }
        SGroup(header = "Controls & gestures") {
            row(INSET, "Double-tap seek 5s 10s 15s 30s skip forward rewind player") {
                Column(
                    Modifier
                        .fillMaxWidth()
                        .padding(horizontal = 16.dp, vertical = 12.dp),
                    verticalArrangement = Arrangement.spacedBy(10.dp)
                ) {
                    Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                        Squircle(AppleIcons.SkipNext, cBlue)
                        Spacer(Modifier.width(12.dp))
                        Column(Modifier.weight(1f)) {
                            Text("Double-tap seek", color = TextPrimary, fontSize = 16.sp, letterSpacing = (-0.3).sp)
                            Text(
                                "Skip ±${cfg.doubleTapSeekSec} seconds on double-tap",
                                color = TextSecondary, fontSize = 12.sp, maxLines = 1, overflow = TextOverflow.Ellipsis
                            )
                        }
                    }
                    Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        PlayerPrefs.SEEK_OPTIONS.forEach { sec ->
                            val picked = cfg.doubleTapSeekSec == sec
                            Box(
                                Modifier
                                    .weight(1f)
                                    .height(34.dp)
                                    .clip(Capsule)
                                    .background(
                                        if (picked) style.accent else Color.White.copy(alpha = if (style.dark) 0.08f else 0.72f),
                                        Capsule
                                    )
                                    .border(
                                        0.75.dp,
                                        if (picked) style.accent.copy(alpha = 0.6f) else Separator,
                                        Capsule
                                    )
                                    .clickableHaptic(kind = Hx.TICK) { PlayerPrefs.setDoubleTapSeekSec(ctx, sec) },
                                contentAlignment = Alignment.Center
                            ) {
                                Text(
                                    "${sec}s",
                                    color = if (picked) Color.White else TextPrimary,
                                    fontSize = 13.sp,
                                    fontWeight = if (picked) FontWeight.SemiBold else FontWeight.Medium
                                )
                            }
                        }
                    }
                }
            }
            row(INSET, "Hold-to-speed 1.5x 2x 2.5x 3x long press fast forward playback speed") {
                Column(
                    Modifier
                        .fillMaxWidth()
                        .padding(horizontal = 16.dp, vertical = 12.dp),
                    verticalArrangement = Arrangement.spacedBy(10.dp)
                ) {
                    Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                        Squircle(AppleIcons.Speed, cOrange)
                        Spacer(Modifier.width(12.dp))
                        Column(Modifier.weight(1f)) {
                            Text("Hold-to-speed", color = TextPrimary, fontSize = 16.sp, letterSpacing = (-0.3).sp)
                            Text(
                                "Press & hold video for ${PlayerPrefs.holdSpeedLabel(cfg.holdSpeed)}",
                                color = TextSecondary, fontSize = 12.sp, maxLines = 1, overflow = TextOverflow.Ellipsis
                            )
                        }
                    }
                    Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        PlayerPrefs.HOLD_SPEED_OPTIONS.forEach { spd ->
                            val picked = kotlin.math.abs(cfg.holdSpeed - spd) < 0.05f
                            Box(
                                Modifier
                                    .weight(1f)
                                    .height(34.dp)
                                    .clip(Capsule)
                                    .background(
                                        if (picked) style.accent else Color.White.copy(alpha = if (style.dark) 0.08f else 0.72f),
                                        Capsule
                                    )
                                    .border(
                                        0.75.dp,
                                        if (picked) style.accent.copy(alpha = 0.6f) else Separator,
                                        Capsule
                                    )
                                    .clickableHaptic(kind = Hx.TICK) { PlayerPrefs.setHoldSpeed(ctx, spd) },
                                contentAlignment = Alignment.Center
                            ) {
                                Text(
                                    PlayerPrefs.holdSpeedLabel(spd),
                                    color = if (picked) Color.White else TextPrimary,
                                    fontSize = 13.sp,
                                    fontWeight = if (picked) FontWeight.SemiBold else FontWeight.Medium
                                )
                            }
                        }
                    }
                }
            }
            sw("Swipe gestures", cfg.swipeGestures, "Brightness, volume & horizontal seek") {
                PlayerPrefs.setSwipeGestures(ctx, it)
            }
        }
        SGroup(header = "Playback") {
            sw("Auto fullscreen landscape", cfg.autoLandscape, "Match screen orientation to video") {
                PlayerPrefs.setAutoLandscape(ctx, it)
                s.autoLandscape = it
                s.save()
            }
            sw("Auto-play next", cfg.autoPlayNext, "Continue to next video in queue") {
                PlayerPrefs.setAutoPlayNext(ctx, it)
            }
        }
        SGroup {
            act("Reset player settings", AppleIcons.Refresh, cGray) {
                PlayerPrefs.reset(ctx)
                s.autoLandscape = true
                s.save()
                s.notify("Player settings reset")
            }
        }
    }
}
