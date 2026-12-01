package com.aurex.browser

import androidx.activity.compose.BackHandler
import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.spring
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.scaleOut
import androidx.compose.animation.scaleIn
import androidx.compose.animation.togetherWith
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.WindowInsetsSides
import androidx.compose.foundation.layout.displayCutout
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.ime
import androidx.compose.foundation.layout.navigationBars
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.only
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBars
import androidx.compose.foundation.layout.union
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.GridItemSpan
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.foundation.lazy.grid.items
import androidx.compose.foundation.lazy.grid.rememberLazyGridState
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.verticalScroll
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.shadow
import androidx.compose.ui.draw.drawWithContent
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.input.pointer.PointerEventPass
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.input.pointer.positionChange
import androidx.compose.ui.layout.layout
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import kotlin.math.abs
import kotlinx.coroutines.delay

internal fun tabGroupIcon(key: String): ImageVector = when (key) {
    "work" -> AppleIcons.Tabs
    "star" -> AppleIcons.Star
    "video" -> AppleIcons.Movie
    "code" -> AppleIcons.Code
    "book" -> AppleIcons.Book
    "news" -> AppleIcons.Article
    "search" -> AppleIcons.Search
    else -> AppleIcons.FolderZip
}

/** Distinct Amber-Gold highlight for the active/current tab so multi-selected Blue tabs stand out clearly. */
private val CurrentTabColor = Color(0xFFFF9F0A)

private enum class TabsOverlay { NONE, TOOLS, CLOSED, SESSIONS }

@OptIn(ExperimentalFoundationApi::class)
@Composable
internal fun TabsPanel(s: BrowserState, onClose: () -> Unit, onPrivateChanged: (Boolean) -> Unit = {}) {
    val style = LocalGlassStyle.current
    val dark = LocalPalette.current.dark
    var confirmCloseAll by remember { mutableStateOf(false) }
    var tabMode by remember { mutableIntStateOf(if (s.tabs.getOrNull(s.current)?.incognito == true) 1 else 0) }
    val mode = tabMode.coerceIn(0, 1)
    val showPrivate = mode == 1
    LaunchedEffect(showPrivate) { onPrivateChanged(showPrivate) }

    var searchQuery by remember { mutableStateOf("") }
    val searchState = rememberSearchFabState()
    var selectedGroupId by remember { mutableStateOf<Int?>(null) }
    var overlay by remember { mutableStateOf(TabsOverlay.NONE) }
    var actionTab by remember { mutableStateOf<Tab?>(null) }
    var editingGroup by remember { mutableStateOf<TabGroup?>(null) }
    var creatingGroup by remember { mutableStateOf(false) }
    var assignAfterCreateTab by remember { mutableStateOf<Tab?>(null) }
    var assignAfterCreateTabs by remember { mutableStateOf<List<Tab>>(emptyList()) }
    var selectedIds by remember { mutableStateOf(emptySet<Int>()) }
    var showBulkGroup by remember { mutableStateOf(false) }
    val dragSel = remember { DragSelect() }

    DisposableEffect(Unit) {
        onDispose { if (s.tabs.getOrNull(s.current)?.incognito != true) s.privateUnlocked = false }
    }

    val allTabs = s.tabs.toList()
    val groups = s.tabGroups.toList()
    val groupMap = remember(groups) { groups.associateBy { it.id } }
    val normalCount = allTabs.count { !it.incognito }
    val privateCount = allTabs.count { it.incognito }
    val modeTabs = allTabs.filter { it.incognito == showPrivate }
    val dupCount = remember(modeTabs) { s.duplicateTabCount(showPrivate) }
    val memStats = remember(allTabs.size, allTabs.count { it.web != null }) { s.tabMemoryStats() }

    // Clear stale group selection if that group was deleted
    LaunchedEffect(groups, showPrivate) {
        if (showPrivate) selectedGroupId = null
        else if (selectedGroupId != null && groups.none { it.id == selectedGroupId }) selectedGroupId = null
    }

    val q = searchQuery.trim()
    val filteredTabs = modeTabs.filter { t ->
        val grpOk = showPrivate || selectedGroupId == null || t.groupId == selectedGroupId
        val qOk = q.isEmpty() ||
            t.title.contains(q, ignoreCase = true) ||
            t.url.contains(q, ignoreCase = true) ||
            hostOf(t.url).contains(q, ignoreCase = true) ||
            (t.groupId?.let { groupMap[it]?.name?.contains(q, ignoreCase = true) } == true)
        grpOk && qOk
    }

    val pinnedTabs = filteredTabs.filter { it.pinned }
    val regularTabs = filteredTabs.filter { !it.pinned }

    fun uniqueKeyed(list: List<Tab>): List<Pair<Any, Tab>> {
        val used = HashSet<Any>()
        return list.map { tab ->
            var k: Any = tab.id
            var n = 1
            while (!used.add(k)) k = "${tab.id}#${++n}"
            k to tab
        }
    }

    val keyedRegular = uniqueKeyed(regularTabs)
    val selTabs = filteredTabs.filter { it.id in selectedIds }
    val selecting = selTabs.isNotEmpty()
    fun toggleSel(id: Int) { selectedIds = if (id in selectedIds) selectedIds - id else selectedIds + id }
    LaunchedEffect(mode, selectedGroupId) { selectedIds = emptySet() }

    val parentBackdrop = LocalGlassBackdrop.current
    val tabsBackdrop = remember(parentBackdrop) { GlassBackdrop(parent = parentBackdrop) }
    val liquidScroll = rememberGlassScrollState()
    val density = LocalDensity.current
    var headerPx by remember { mutableIntStateOf(0) }
    val headerDp = if (headerPx > 0) with(density) { headerPx.toDp() } else 124.dp
    var scrolledTop by remember { mutableStateOf(false) }
    LaunchedEffect(mode, filteredTabs.isEmpty(), s.tabViewMode) {
        if (filteredTabs.isEmpty()) scrolledTop = false
    }

    BackHandler(enabled = selecting || showBulkGroup || overlay != TabsOverlay.NONE || actionTab != null || creatingGroup || editingGroup != null) {
        when {
            creatingGroup || editingGroup != null -> {
                creatingGroup = false; editingGroup = null; assignAfterCreateTab = null; assignAfterCreateTabs = emptyList()
            }
            showBulkGroup -> showBulkGroup = false
            actionTab != null -> actionTab = null
            overlay != TabsOverlay.NONE -> overlay = TabsOverlay.NONE
            selecting -> selectedIds = emptySet()
        }
    }

    val viewModeLabel = if (s.tabViewMode == 1) "List" else "Grid"

    Box(Modifier.fillMaxSize().closeSearchOnEmptyTap(searchState)) {
        // Layer 1: Full-bleed scrolling tabs captured into GPU RenderNode for live Liquid Glass refraction
        GlassBackdropHost(tabsBackdrop, Modifier.fillMaxSize()) {
            if (filteredTabs.isEmpty()) {
                Box(Modifier.fillMaxSize().padding(top = headerDp)) {
                    EmptyState(
                        if (q.isNotEmpty()) AppleIcons.Search else if (!showPrivate) AppleIcons.Add else AppleIcons.Incognito,
                        when {
                            q.isNotEmpty() -> "No matching tabs"
                            selectedGroupId != null -> "Empty group"
                            !showPrivate -> "No normal tabs"
                            else -> "No private tabs"
                        },
                        when {
                            q.isNotEmpty() -> "Try a different keyword."
                            selectedGroupId != null -> "Swipe left on any tab to add it here."
                            !showPrivate -> "Tap New tab to get started."
                            else -> "Tap New tab for a private session."
                        }
                    )
                }
            } else if (s.tabViewMode == 0) {
                key(mode, selectedGroupId) {
                    val gridState = rememberLazyGridState()
                    val canBack by remember { derivedStateOf { gridState.canScrollBackward } }
                    LaunchedEffect(canBack) { scrolledTop = canBack }
                    val screenW = androidx.compose.ui.platform.LocalConfiguration.current.screenWidthDp
                    val gridCols = when {
                        screenW >= 840 -> 4
                        screenW >= 600 -> 3
                        else -> 2
                    }
                    LazyVerticalGrid(
                        columns = GridCells.Fixed(gridCols),
                        state = gridState,
                        contentPadding = PaddingValues(
                            start = 16.dp, end = 16.dp,
                            top = headerDp + 8.dp, bottom = 118.dp
                        ),
                        horizontalArrangement = Arrangement.spacedBy(10.dp),
                        verticalArrangement = Arrangement.spacedBy(10.dp),
                        modifier = Modifier
                            .fillMaxSize()
                            .liquidOverscrollJelly()
                            .liquidScrollTrack(liquidScroll)
                            .dragSelectGrid(
                                ds = dragSel,
                                gridState = gridState,
                                ids = { regularTabs.map { it.id } },
                                selection = { selectedIds },
                                onSelection = { selectedIds = it }
                            )
                    ) {
                        if (pinnedTabs.isNotEmpty()) {
                            item(span = { GridItemSpan(gridCols) }, key = "pinned_strip") {
                                PinnedTabsStrip(
                                    s = s,
                                    pinned = pinnedTabs,
                                    selecting = selecting,
                                    selectedIds = selectedIds,
                                    onSelect = { tab ->
                                        if (selecting) toggleSel(tab.id)
                                        else { s.selectTab(tab); onClose() }
                                    },
                                    onHold = { tab -> toggleSel(tab.id) }
                                )
                            }
                        }
                        items(keyedRegular, key = { it.first }, contentType = { "tabGridCard" }) { entry ->
                            val tab = entry.second
                            val isCurrent = s.tabs.indexOf(tab) == s.current
                            val isSplitSec = s.splitTabId == tab.id
                            val grp = tab.groupId?.let { groupMap[it] }
                            val isSelected = tab.id in selectedIds
                            Box(
                                Modifier
                                    .animateItem(placementSpec = spring(dampingRatio = 0.82f, stiffness = 440f))
                                    .trackRow(tab.id, dragSel)
                                    .liquidScrollCard(liquidScroll)
                            ) {
                                SwipeTabCard(
                                    enabled = !selecting,
                                    onClose = {
                                        val idx = s.tabs.indexOf(tab)
                                        if (idx >= 0) s.closeTab(idx)
                                    },
                                    onMenu = { actionTab = tab }
                                ) {
                                    TabGridCard(
                                        tab = tab,
                                        isCurrent = isCurrent,
                                        isSplitSec = isSplitSec,
                                        group = grp,
                                        accent = style.accent,
                                        selecting = selecting,
                                        selected = isSelected,
                                        onToggle = { toggleSel(tab.id) },
                                        onSelect = { s.selectTab(tab); onClose() }
                                    )
                                }
                            }
                        }
                    }
                }
            } else {
                // Vertical List (1)
                key(mode, selectedGroupId) {
                    val listState = rememberLazyListState()
                    val canBack by remember { derivedStateOf { listState.canScrollBackward } }
                    LaunchedEffect(canBack) { scrolledTop = canBack }
                    LazyColumn(
                        state = listState,
                        contentPadding = PaddingValues(
                            start = 16.dp, end = 16.dp,
                            top = headerDp + 8.dp, bottom = 118.dp
                        ),
                        verticalArrangement = Arrangement.spacedBy(9.dp),
                        modifier = Modifier
                            .fillMaxSize()
                            .liquidOverscrollJelly()
                            .liquidScrollTrack(liquidScroll)
                            .dragSelect(
                                ds = dragSel,
                                listState = listState,
                                ids = { regularTabs.map { it.id } },
                                selection = { selectedIds },
                                onSelection = { selectedIds = it }
                            )
                    ) {
                        if (pinnedTabs.isNotEmpty()) {
                            item(key = "pinned_strip_list") {
                                PinnedTabsStrip(
                                    s = s,
                                    pinned = pinnedTabs,
                                    selecting = selecting,
                                    selectedIds = selectedIds,
                                    onSelect = { tab ->
                                        if (selecting) toggleSel(tab.id)
                                        else { s.selectTab(tab); onClose() }
                                    },
                                    onHold = { tab -> toggleSel(tab.id) }
                                )
                            }
                        }
                        items(keyedRegular, key = { it.first }, contentType = { "tabRow" }) { entry ->
                            val tab = entry.second
                            val isCurrent = s.tabs.indexOf(tab) == s.current
                            val isSplitSec = s.splitTabId == tab.id
                            val grp = tab.groupId?.let { groupMap[it] }
                            val isSelected = tab.id in selectedIds
                            Box(
                                Modifier
                                    .animateItem(placementSpec = spring(dampingRatio = 0.82f, stiffness = 440f))
                                    .trackRow(tab.id, dragSel)
                                    .liquidScrollCard(liquidScroll)
                            ) {
                                SwipeTabCard(
                                    enabled = !selecting,
                                    onClose = {
                                        val idx = s.tabs.indexOf(tab)
                                        if (idx >= 0) s.closeTab(idx)
                                    },
                                    onMenu = { actionTab = tab },
                                    cornerDp = 26.dp
                                ) {
                                    TabListRow(
                                        tab = tab,
                                        isCurrent = isCurrent,
                                        isSplitSec = isSplitSec,
                                        group = grp,
                                        accent = style.accent,
                                        selecting = selecting,
                                        selected = isSelected,
                                        onToggle = { toggleSel(tab.id) },
                                        onSelect = { s.selectTab(tab); onClose() }
                                    )
                                }
                            }
                        }
                    }
                }
            }
        }

        // Layer 2: Floating Apple Liquid Glass header + bottom bar + overlays
        CompositionLocalProvider(LocalGlassBackdrop provides tabsBackdrop) {
            ScrollEdgeBlur(
                isTop = true,
                active = scrolledTop,
                height = headerDp + 16.dp,
                strength = 0.94f,
                modifier = Modifier.align(Alignment.TopCenter)
            )
            Column(
                Modifier
                    .align(Alignment.TopCenter)
                    .fillMaxWidth()
                    .onSizeChanged { headerPx = it.height }
            ) {
                val memSub = "${memStats.activeWebViews} active · ${memStats.sleepingTabs} sleeping · ${memStats.appRamMb} MB"
                AnimatedContent(
                    targetState = selecting,
                    transitionSpec = { fadeIn(tween(165, easing = AurexMotion.EaseApple)) togetherWith fadeOut(tween(105, easing = AurexMotion.EaseExit)) },
                    label = "tabsHeader"
                ) { isSel ->
                    if (isSel) {
                        val allSel = filteredTabs.isNotEmpty() && filteredTabs.all { it.id in selectedIds }
                        TabSelectionHeader(
                            count = selTabs.size,
                            total = filteredTabs.size,
                            allSelected = allSel,
                            onCancel = { selectedIds = emptySet() },
                            onSelectAll = {
                                selectedIds = if (allSel) emptySet() else filteredTabs.map { it.id }.toSet()
                            }
                        )
                    } else {
                        ScreenHeader("Tabs", memSub, onClose) {
                            GlassIconButton(
                                if (s.tabViewMode == 0) AppleIcons.Tabs else AppleIcons.Article,
                                "Switch view ($viewModeLabel)",
                                onClick = {
                                    s.tabViewMode = if (s.tabViewMode == 0) 1 else 0
                                    s.save()
                                },
                                size = 42.dp, iconSize = 18.dp, filled = false
                            )
                            GlassIconButton(
                                AppleIcons.MoreVert, "Tab tools",
                                onClick = { overlay = if (overlay == TabsOverlay.TOOLS) TabsOverlay.NONE else TabsOverlay.TOOLS },
                                size = 42.dp, iconSize = 19.dp, filled = false
                            )
                        }
                    }
                }
                GlassSegmented(
                    options = listOf("Normal  $normalCount", "Private  $privateCount"),
                    selected = mode,
                    onSelect = { sel ->
                        if (sel == 1 && !showPrivate) s.requirePrivate { tabMode = 1 }
                        else tabMode = sel
                    },
                    modifier = Modifier.padding(horizontal = 16.dp, vertical = 3.dp)
                )
                // Smart Chips Row: Groups + Reopen Closed + Merge Duplicates
                val showChips = !showPrivate && (groups.isNotEmpty() || s.recentlyClosed.isNotEmpty() || dupCount > 0)
                if (showChips) {
                    Row(
                        Modifier
                            .fillMaxWidth()
                            .horizontalScroll(rememberScrollState())
                            .padding(horizontal = 16.dp, vertical = 3.dp),
                        horizontalArrangement = Arrangement.spacedBy(7.dp),
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        if (groups.isNotEmpty()) {
                            TabFilterChip(
                                label = "All",
                                selected = selectedGroupId == null,
                                color = style.accent,
                                onClick = { selectedGroupId = null }
                            )
                            groups.forEach { g ->
                                val cnt = modeTabs.count { it.groupId == g.id }
                                TabFilterChip(
                                    label = "${g.name} $cnt",
                                    selected = selectedGroupId == g.id,
                                    color = Color(g.color),
                                    icon = tabGroupIcon(g.icon),
                                    onClick = { selectedGroupId = if (selectedGroupId == g.id) null else g.id },
                                    onLongPress = { editingGroup = g }
                                )
                            }
                        }
                        if (s.recentlyClosed.isNotEmpty()) {
                            TabFilterChip(
                                label = "Reopen (${s.recentlyClosed.size})",
                                selected = false,
                                color = Good,
                                icon = AppleIcons.History,
                                onClick = { overlay = TabsOverlay.CLOSED }
                            )
                        }
                        if (dupCount > 0) {
                            TabFilterChip(
                                label = "Merge $dupCount dupes",
                                selected = false,
                                color = Color(0xFFFF9F0A),
                                onClick = { s.mergeDuplicateTabs(showPrivate) }
                            )
                        }
                    }
                }
            }

            ScrollEdgeBlur(
                isTop = false,
                active = filteredTabs.isNotEmpty(),
                height = 96.dp,
                strength = 0.85f,
                modifier = Modifier.align(Alignment.BottomCenter)
            )
            if (selecting) {
                val allPinned = selTabs.all { it.pinned }
                val canShare = selTabs.any { it.url.startsWith("http", true) }
                TabSelectionActionBar(
                    showGroup = !showPrivate,
                    allPinned = allPinned,
                    canShare = canShare,
                    onGroup = { showBulkGroup = true },
                    onPinToggle = {
                        s.pinTabs(selTabs, !allPinned)
                        selectedIds = emptySet()
                    },
                    onSleep = {
                        s.sleepTabs(selTabs)
                        selectedIds = emptySet()
                    },
                    onShare = {
                        s.shareTabs(selTabs)
                        selectedIds = emptySet()
                    },
                    onDelete = {
                        s.closeTabs(selTabs)
                        selectedIds = emptySet()
                    },
                    modifier = Modifier
                        .align(Alignment.BottomCenter)
                        .navigationBarsPadding()
                        .padding(horizontal = 16.dp, vertical = 14.dp)
                )
            } else {
                if (!searchState.expanded) {
                    Box(
                        Modifier
                            .align(Alignment.BottomStart)
                            .navigationBarsPadding()
                            .padding(start = 16.dp, bottom = 14.dp)
                            .height(54.dp)
                            .liquidWindowDrag(
                                maxPullDp = 34.dp,
                                dismissDir = LiquidDismissDir.DOWN,
                                dismissThresholdDp = 48.dp,
                                onDismiss = onClose
                            )
                            .liquidGlass(Capsule, 1.18f, 0.04f, reactive = true)
                            .padding(horizontal = 6.dp),
                        contentAlignment = Alignment.Center
                    ) {
                        GlassPillButton(
                            "New tab",
                            onClick = {
                                val nt = s.openUserNewTab(showPrivate)
                                if (!showPrivate && selectedGroupId != null) s.assignTabToGroup(nt, selectedGroupId)
                                onClose()
                            },
                            icon = AppleIcons.Add,
                            accent = true
                        )
                    }
                }
                StandardSearchFab(
                    query = searchQuery,
                    onQuery = { searchQuery = it },
                    placeholder = "Search tabs",
                    state = searchState
                )
            }

            // Tools Floating Menu
            LiquidFloatingWindow(
                visible = overlay == TabsOverlay.TOOLS,
                onDismiss = { overlay = TabsOverlay.NONE },
                fromTop = true,
                anchorOffset = 64.dp
            ) {
                Column(
                    Modifier
                        .fillMaxWidth()
                        .verticalScroll(rememberScrollState()),
                    verticalArrangement = Arrangement.spacedBy(2.dp)
                ) {
                    TabToolRow(AppleIcons.Tabs, "Group by domain") {
                        overlay = TabsOverlay.NONE; s.autoGroupByDomain(showPrivate)
                    }
                    TabToolRow(AppleIcons.DarkMode, "Sleep idle tabs") {
                        overlay = TabsOverlay.NONE; s.suspendAllIdleTabs()
                    }
                    TabToolRow(AppleIcons.Bookmark, "Saved sessions", s.savedSessions.size.takeIf { it > 0 }?.toString()) {
                        overlay = TabsOverlay.SESSIONS
                    }
                    TabToolRow(AppleIcons.FitScreen, if (s.splitActive) "Exit split screen" else "Split screen") {
                        overlay = TabsOverlay.NONE
                        if (s.splitActive) s.closeSplitScreen() else s.openSplitScreen()
                        onClose()
                    }
                    TabToolRow(AppleIcons.DeleteSweep, "Close all tabs", destructive = true) {
                        overlay = TabsOverlay.NONE; confirmCloseAll = true
                    }
                }
            }

            // Recently Closed Sheet
            if (overlay == TabsOverlay.CLOSED) {
                RecentlyClosedDialog(
                    s = s,
                    onRestore = { entry -> s.restoreClosedTab(entry); overlay = TabsOverlay.NONE; onClose() },
                    onDismiss = { overlay = TabsOverlay.NONE }
                )
            }

            // Saved Sessions Sheet
            if (overlay == TabsOverlay.SESSIONS) {
                SavedSessionsDialog(
                    s = s,
                    onRestore = { sess -> s.restoreSavedSession(sess); overlay = TabsOverlay.NONE; onClose() },
                    onDismiss = { overlay = TabsOverlay.NONE }
                )
            }

            // Tab Quick-Action Menu (long-press or ... button on a tab card)
            actionTab?.let { target ->
                TabQuickActionDialog(
                    s = s,
                    tab = target,
                    dark = dark,
                    onOpenSplit = {
                        actionTab = null
                        s.setSplitTab(target)
                        onClose()
                    },
                    onNewGroupForTab = {
                        assignAfterCreateTab = target
                        actionTab = null
                        creatingGroup = true
                    },
                    onDismiss = { actionTab = null }
                )
            }

            // Bulk Group Picker for multi-selected tabs
            if (showBulkGroup && selTabs.isNotEmpty()) {
                BulkGroupDialog(
                    groups = groups,
                    count = selTabs.size,
                    anyGrouped = selTabs.any { it.groupId != null },
                    onPickGroup = { gid ->
                        s.groupTabs(selTabs, gid)
                        showBulkGroup = false
                        selectedIds = emptySet()
                    },
                    onNewGroup = {
                        assignAfterCreateTabs = selTabs
                        showBulkGroup = false
                        creatingGroup = true
                    },
                    onDismiss = { showBulkGroup = false }
                )
            }

            // Create / Edit Group Dialog
            if (creatingGroup || editingGroup != null) {
                TabGroupEditorDialog(
                    initial = editingGroup,
                    onSave = { name, color, icon ->
                        val ed = editingGroup
                        if (ed != null) {
                            s.updateTabGroup(ed.id, name, color, icon)
                        } else {
                            val created = s.createTabGroup(name, color, icon)
                            assignAfterCreateTab?.let { t -> s.assignTabToGroup(t, created.id) }
                            if (assignAfterCreateTabs.isNotEmpty()) {
                                s.groupTabs(assignAfterCreateTabs, created.id)
                                selectedIds = emptySet()
                            }
                        }
                        creatingGroup = false; editingGroup = null; assignAfterCreateTab = null; assignAfterCreateTabs = emptyList()
                    },
                    onDelete = editingGroup?.let { ed ->
                        {
                            s.deleteTabGroup(ed.id)
                            editingGroup = null
                        }
                    },
                    onDismiss = {
                        creatingGroup = false; editingGroup = null; assignAfterCreateTab = null; assignAfterCreateTabs = emptyList()
                    }
                )
            }

            if (confirmCloseAll) {
                val hasPinned = s.tabs.any { it.pinned }
                GlassConfirmDialog(
                    "Close all tabs?",
                    if (hasPinned) "Unpinned tabs will close (pinned tabs stay safe and closed tabs can be reopened)."
                    else "Every open tab will close and can be reopened from Recently closed.",
                    "Close all",
                    destructive = true,
                    onConfirm = { confirmCloseAll = false; s.closeAllTabs(includePinned = false); onClose() },
                    onDismiss = { confirmCloseAll = false }
                )
            }
        }
    }
}

@OptIn(ExperimentalFoundationApi::class)
@Composable
private fun TabFilterChip(
    label: String,
    selected: Boolean,
    color: Color,
    icon: ImageVector? = null,
    onClick: () -> Unit,
    onLongPress: (() -> Unit)? = null
) {
    val dark = LocalPalette.current.dark
    val bg = if (selected) color.copy(alpha = if (dark) 0.30f else 0.20f)
             else if (dark) Color.White.copy(alpha = 0.08f) else Color.Black.copy(alpha = 0.06f)
    val border = if (selected) color.copy(alpha = 0.78f) else Color.White.copy(alpha = if (dark) 0.14f else 0.35f)
    Row(
        Modifier
            .clip(Capsule)
            .background(bg, Capsule)
            .border(0.8.dp, border, Capsule)
            .combinedClickable(
                onClick = onClick,
                onLongClick = onLongPress
            )
            .padding(horizontal = 11.dp, vertical = 6.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(5.dp)
    ) {
        if (icon != null) {
            Icon(icon, null, tint = if (selected) color else color.copy(alpha = 0.9f), modifier = Modifier.size(13.dp))
        } else {
            Box(Modifier.size(7.dp).background(color, CircleShape))
        }
        Text(
            label,
            color = if (selected) TextPrimary else TextSecondary,
            fontSize = 12.sp,
            fontWeight = if (selected) FontWeight.SemiBold else FontWeight.Medium,
            maxLines = 1
        )
    }
}

@Composable
private fun TabSelectionHeader(
    count: Int,
    total: Int,
    allSelected: Boolean,
    onCancel: () -> Unit,
    onSelectAll: () -> Unit
) {
    val style = LocalGlassStyle.current
    Row(
        Modifier
            .fillMaxWidth()
            .padding(start = 16.dp, end = 16.dp, top = 8.dp, bottom = 10.dp),
        verticalAlignment = Alignment.CenterVertically
    ) {
        Box(Modifier.liquidGlass(CircleShape, 1.02f, 0f, reactive = false)) {
            GlassIconButton(AppleIcons.Close, "Cancel selection", onClick = onCancel, size = 44.dp, iconSize = 20.dp, filled = false)
        }
        Spacer(Modifier.width(12.dp))
        Column(Modifier.weight(1f)) {
            Text(
                "$count selected",
                color = TextPrimary,
                fontSize = 24.sp,
                fontWeight = FontWeight.Bold,
                letterSpacing = 0.2.sp,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis
            )
            Spacer(Modifier.height(2.dp))
            Row(
                Modifier
                    .clip(Capsule)
                    .background(style.accent.copy(alpha = 0.16f), Capsule)
                    .clickableHaptic { onSelectAll() }
                    .padding(horizontal = 10.dp, vertical = 3.dp)
            ) {
                Text(
                    if (allSelected) "Deselect all" else "Select all ($total)",
                    color = style.accent,
                    fontSize = 12.sp,
                    fontWeight = FontWeight.SemiBold,
                    maxLines = 1,
                    softWrap = false
                )
            }
        }
    }
}

@Composable
private fun TabSelectionActionBar(
    showGroup: Boolean,
    allPinned: Boolean,
    canShare: Boolean,
    onGroup: () -> Unit,
    onPinToggle: () -> Unit,
    onSleep: () -> Unit,
    onShare: () -> Unit,
    onDelete: () -> Unit,
    modifier: Modifier = Modifier
) {
    val style = LocalGlassStyle.current
    Row(
        modifier
            .fillMaxWidth()
            .liquidGlass(Capsule, 1.20f, 0.04f, reactive = true)
            .padding(horizontal = 10.dp, vertical = 7.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.SpaceEvenly
    ) {
        if (showGroup) {
            SelectionDockAction(AppleIcons.FolderZip, "Group", style.accent, true, onGroup)
        }
        SelectionDockAction(AppleIcons.Star, if (allPinned) "Unpin" else "Pin", TextPrimary, true, onPinToggle)
        SelectionDockAction(AppleIcons.DarkMode, "Sleep", TextPrimary, true, onSleep)
        SelectionDockAction(AppleIcons.Share, "Share", TextPrimary, canShare, onShare)
        SelectionDockAction(AppleIcons.Delete, "Delete", Bad, true, onDelete)
    }
}

@Composable
private fun SelectionDockAction(
    icon: ImageVector,
    label: String,
    tint: Color,
    enabled: Boolean,
    onClick: () -> Unit
) {
    Column(
        Modifier
            .clip(RoundedCornerShape(14.dp))
            .then(if (enabled) Modifier.clickableHaptic(onClick = onClick) else Modifier)
            .padding(horizontal = 10.dp, vertical = 4.dp)
            .graphicsLayer { alpha = if (enabled) 1f else 0.38f },
        horizontalAlignment = Alignment.CenterHorizontally
    ) {
        Icon(icon, label, tint = tint, modifier = Modifier.size(20.dp))
        Spacer(Modifier.height(2.dp))
        Text(
            label,
            color = if (tint == Bad) BadText else TextSecondary,
            fontSize = 11.sp,
            fontWeight = FontWeight.Medium,
            maxLines = 1
        )
    }
}

@Composable
private fun BulkGroupDialog(
    groups: List<TabGroup>,
    count: Int,
    anyGrouped: Boolean,
    onPickGroup: (Int?) -> Unit,
    onNewGroup: () -> Unit,
    onDismiss: () -> Unit
) {
    val scrimColor = scrim(0.48f)
    Box(
        Modifier
            .fillMaxSize()
            .drawBehind { drawRect(scrimColor) }
            .clickable(remember { MutableInteractionSource() }, null, onClick = onDismiss),
        contentAlignment = Alignment.Center
    ) {
        Column(
            Modifier
                .padding(20.dp)
                .widthIn(max = 350.dp)
                .heightIn(max = 440.dp)
                .liquidGlass(CardShape, 1.24f, 0.06f, reactive = false, blurProgress = { 1f })
                .clickable(remember { MutableInteractionSource() }, null) {}
                .padding(16.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp)
        ) {
            Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                Text(
                    "Group $count ${if (count == 1) "tab" else "tabs"}",
                    color = TextPrimary,
                    fontSize = 17.sp,
                    fontWeight = FontWeight.SemiBold,
                    modifier = Modifier.weight(1f)
                )
                GlassIconButton(AppleIcons.Close, "Close", onClick = onDismiss, size = 32.dp, iconSize = 15.dp, filled = false)
            }
            Column(
                Modifier.fillMaxWidth().weight(1f, fill = false).verticalScroll(rememberScrollState()),
                verticalArrangement = Arrangement.spacedBy(6.dp)
            ) {
                TabToolRow(AppleIcons.Add, "New group", onClick = onNewGroup)
                groups.forEach { g ->
                    Row(
                        Modifier
                            .fillMaxWidth()
                            .clip(RoundedCornerShape(13.dp))
                            .background(Color(g.color).copy(alpha = 0.12f), RoundedCornerShape(13.dp))
                            .clickableHaptic { onPickGroup(g.id) }
                            .padding(horizontal = 10.dp, vertical = 9.dp),
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Icon(tabGroupIcon(g.icon), null, tint = Color(g.color), modifier = Modifier.size(18.dp))
                        Spacer(Modifier.width(10.dp))
                        Text(g.name, color = TextPrimary, fontSize = 14.sp, fontWeight = FontWeight.Medium, maxLines = 1, overflow = TextOverflow.Ellipsis)
                    }
                }
                if (anyGrouped) {
                    Box(Modifier.fillMaxWidth().padding(vertical = 2.dp).height(0.5.dp).background(Separator))
                    TabToolRow(AppleIcons.Close, "Remove from group", destructive = true) { onPickGroup(null) }
                }
            }
            if (groups.isEmpty()) {
                Text(
                    "Create a new group to organize selected tabs.",
                    color = TextTertiary,
                    fontSize = 12.sp
                )
            }
        }
    }
}

@Composable
private fun PinnedTabsStrip(
    s: BrowserState,
    pinned: List<Tab>,
    selecting: Boolean,
    selectedIds: Set<Int>,
    onSelect: (Tab) -> Unit,
    onHold: (Tab) -> Unit
) {
    val style = LocalGlassStyle.current
    Column(Modifier.fillMaxWidth().padding(bottom = 4.dp)) {
        Text(
            "PINNED",
            color = TextTertiary,
            fontSize = 11.sp,
            fontWeight = FontWeight.SemiBold,
            letterSpacing = 0.5.sp,
            modifier = Modifier.padding(start = 4.dp, bottom = 6.dp)
        )
        Row(
            Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()),
            horizontalArrangement = Arrangement.spacedBy(8.dp)
        ) {
            pinned.forEach { tab ->
                val isCurrent = s.tabs.indexOf(tab) == s.current
                val isSelected = tab.id in selectedIds
                val chipShape = RoundedCornerShape(16.dp)
                Row(
                    Modifier
                        .widthIn(min = 108.dp, max = 164.dp)
                        .liquidGlass(chipShape, 0.96f, 0.04f, reactive = false, optical = false)
                        .then(if (isSelected) Modifier.background(style.accent.copy(alpha = 0.20f), chipShape) else Modifier)
                        .then(
                            when {
                                isSelected -> Modifier.border(2.2.dp, style.accent, chipShape)
                                isCurrent && !selecting -> Modifier.border(1.8.dp, CurrentTabColor, chipShape)
                                isCurrent -> Modifier.border(1.dp, CurrentTabColor.copy(alpha = 0.35f), chipShape)
                                else -> Modifier
                            }
                        )
                        .tapOrHold(
                            onTap = { onSelect(tab) },
                            onHold = { onHold(tab) },
                            tapKind = if (selecting) (if (isSelected) Hx.TOGGLE_OFF else Hx.TOGGLE_ON) else Hx.TAP,
                            holdEnabled = !selecting
                        )
                        .padding(horizontal = 10.dp, vertical = 8.dp),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    if (selecting) {
                        SelectDot(isSelected, style.accent)
                        Spacer(Modifier.width(6.dp))
                    } else {
                        SiteBadge(if (tab.isHome) "Aurex" else hostOf(tab.url), 22.dp, bitmap = tab.favicon)
                        Spacer(Modifier.width(7.dp))
                    }
                    Text(
                        if (tab.isHome) "New tab" else tab.title,
                        color = TextPrimary,
                        fontSize = 12.5.sp,
                        fontWeight = FontWeight.SemiBold,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                        modifier = Modifier.weight(1f)
                    )
                    if (!selecting && tab.isSleeping) {
                        Spacer(Modifier.width(4.dp))
                        Icon(AppleIcons.DarkMode, null, tint = TextTertiary, modifier = Modifier.size(12.dp))
                    }
                }
            }
        }
    }
}

@Composable
private fun TabGridCard(
    tab: Tab,
    isCurrent: Boolean,
    isSplitSec: Boolean,
    group: TabGroup?,
    accent: Color,
    selecting: Boolean,
    selected: Boolean,
    onToggle: () -> Unit,
    onSelect: () -> Unit
) {
    val inner = RoundedCornerShape(18.dp)
    val ink = when {
        tab.incognito -> Color(0xFFBF5AF2)
        group != null -> Color(group.color)
        else -> accent
    }
    val selAState = animateFloatAsState(if (selected) 1f else 0f, tween(160), label = "tabGridSel")
    val pop = remember { Animatable(1f) }
    var firstSel by remember { mutableStateOf(true) }
    LaunchedEffect(selected) {
        if (firstSel) { firstSel = false; return@LaunchedEffect }
        if (selected) {
            pop.snapTo(0.95f)
            pop.animateTo(1f, spring(dampingRatio = 0.48f, stiffness = 540f))
        } else {
            pop.snapTo(1.02f)
            pop.animateTo(1f, spring(dampingRatio = 0.72f, stiffness = 620f))
        }
    }
    Column(
        Modifier
            .fillMaxWidth()
            .height(160.dp)
            .graphicsLayer { val s = pop.value; scaleX = s; scaleY = s }
            .groupedSurface(CardShape, reactive = false)
            .drawWithContent {
                drawContent()
                val sa = selAState.value.coerceIn(0f, 1f)
                if (sa > 0.005f) drawRoundRect(accent.copy(alpha = 0.20f * sa), cornerRadius = androidx.compose.ui.geometry.CornerRadius(26.dp.toPx()))
            }
            .then(
                when {
                    selected -> Modifier.border(2.4.dp, accent, CardShape)
                    isCurrent && !selecting -> Modifier.border(2.dp, CurrentTabColor, CardShape)
                    isCurrent -> Modifier.border(1.dp, CurrentTabColor.copy(alpha = 0.35f), CardShape)
                    isSplitSec && !selecting -> Modifier.border(1.5.dp, Color(0xFF30D158), CardShape)
                    else -> Modifier
                }
            )
            .tapOrHold(
                onTap = { if (selecting) onToggle() else onSelect() },
                onHold = {},
                holdEnabled = false,
                tapKind = if (selecting) (if (selected) Hx.TOGGLE_OFF else Hx.TOGGLE_ON) else Hx.TAP
            )
            .padding(9.dp)
    ) {
        Row(
            Modifier.fillMaxWidth().height(30.dp).padding(start = 4.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            if (!selecting && (isCurrent || isSplitSec || group != null)) {
                val dotColor = when {
                    isSplitSec -> Color(0xFF30D158)
                    isCurrent -> CurrentTabColor
                    else -> ink
                }
                Box(Modifier.size(7.dp).background(dotColor, CircleShape))
                Spacer(Modifier.width(5.dp))
            }
            Text(
                if (tab.isHome) "New tab" else tab.title,
                color = TextPrimary,
                fontSize = 14.sp,
                fontWeight = FontWeight.SemiBold,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
                modifier = Modifier.weight(1f)
            )
            if (selecting) {
                Spacer(Modifier.width(6.dp))
                SelectDot(selected, accent)
            }
        }
        Spacer(Modifier.height(6.dp))
        Box(
            Modifier
                .weight(1f)
                .fillMaxWidth()
                .clip(inner)
                .background(ink.copy(alpha = if (tab.incognito) 0.16f else 0.10f), inner),
            contentAlignment = Alignment.Center
        ) {
            Column(horizontalAlignment = Alignment.CenterHorizontally) {
                SiteBadge(if (tab.isHome) "Aurex" else hostOf(tab.url), 44.dp, bitmap = tab.favicon)
                Spacer(Modifier.height(7.dp))
                Row(verticalAlignment = Alignment.CenterVertically) {
                    if (tab.incognito) {
                        Icon(AppleIcons.Incognito, null, tint = ink, modifier = Modifier.size(13.dp))
                        Spacer(Modifier.width(4.dp))
                    } else if (tab.isSleeping) {
                        Icon(AppleIcons.DarkMode, null, tint = TextTertiary, modifier = Modifier.size(12.dp))
                        Spacer(Modifier.width(3.dp))
                    }
                    Text(
                        when {
                            tab.incognito -> "Private"
                            tab.isHome -> "Start page"
                            else -> hostOf(tab.url)
                        },
                        color = if (tab.incognito) ink else TextSecondary,
                        fontSize = 12.sp,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                        modifier = Modifier.padding(horizontal = 8.dp)
                    )
                }
                if (group != null) {
                    Text(group.name, color = ink, fontSize = 10.5.sp, fontWeight = FontWeight.SemiBold, maxLines = 1)
                } else if (tab.progress < 0.999f) {
                    Text("${(tab.progress * 100).toInt()}%", color = ink, fontSize = 11.sp, fontWeight = FontWeight.Medium)
                }
            }
        }
    }
}

@Composable
private fun TabListRow(
    tab: Tab,
    isCurrent: Boolean,
    isSplitSec: Boolean,
    group: TabGroup?,
    accent: Color,
    selecting: Boolean,
    selected: Boolean,
    onToggle: () -> Unit,
    onSelect: () -> Unit
) {
    val shape = CardShape
    val ink = when {
        tab.incognito -> Color(0xFFBF5AF2)
        group != null -> Color(group.color)
        else -> accent
    }
    val selAState = animateFloatAsState(if (selected) 1f else 0f, tween(160), label = "tabRowSel")
    val pop = remember { Animatable(1f) }
    var firstSel by remember { mutableStateOf(true) }
    LaunchedEffect(selected) {
        if (firstSel) { firstSel = false; return@LaunchedEffect }
        if (selected) {
            pop.snapTo(0.96f)
            pop.animateTo(1f, spring(dampingRatio = 0.48f, stiffness = 540f))
        } else {
            pop.snapTo(1.015f)
            pop.animateTo(1f, spring(dampingRatio = 0.72f, stiffness = 620f))
        }
    }
    Row(
        Modifier
            .fillMaxWidth()
            .graphicsLayer { val s = pop.value; scaleX = s; scaleY = s }
            .groupedSurface(shape, reactive = false)
            .drawWithContent {
                drawContent()
                val sa = selAState.value.coerceIn(0f, 1f)
                if (sa > 0.005f) drawRoundRect(accent.copy(alpha = 0.19f * sa), cornerRadius = androidx.compose.ui.geometry.CornerRadius(26.dp.toPx()))
            }
            .then(
                when {
                    selected -> Modifier.border(2.2.dp, accent, shape)
                    isCurrent && !selecting -> Modifier.border(2.dp, CurrentTabColor, shape)
                    isCurrent -> Modifier.border(1.dp, CurrentTabColor.copy(alpha = 0.35f), shape)
                    isSplitSec && !selecting -> Modifier.border(1.4.dp, Color(0xFF30D158), shape)
                    else -> Modifier
                }
            )
            .tapOrHold(
                onTap = { if (selecting) onToggle() else onSelect() },
                onHold = {},
                holdEnabled = false,
                tapKind = if (selecting) (if (selected) Hx.TOGGLE_OFF else Hx.TOGGLE_ON) else Hx.TAP
            )
            .padding(horizontal = 12.dp, vertical = 11.dp),
        verticalAlignment = Alignment.CenterVertically
    ) {
        if (selecting) {
            SelectDot(selected, accent)
            Spacer(Modifier.width(10.dp))
        }
        SiteBadge(if (tab.isHome) "Aurex" else hostOf(tab.url), 36.dp, bitmap = tab.favicon)
        Spacer(Modifier.width(10.dp))
        Column(Modifier.weight(1f)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                if (!selecting && (isCurrent || isSplitSec)) {
                    Box(Modifier.size(6.dp).background(if (isSplitSec) Color(0xFF30D158) else CurrentTabColor, CircleShape))
                    Spacer(Modifier.width(5.dp))
                }
                Text(
                    if (tab.isHome) "New tab" else tab.title,
                    color = TextPrimary,
                    fontSize = 14.5.sp,
                    fontWeight = FontWeight.SemiBold,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                    modifier = Modifier.weight(1f)
                )
            }
            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                Text(
                    if (tab.isHome) "Start page" else hostOf(tab.url),
                    color = TextSecondary,
                    fontSize = 12.sp,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                    modifier = Modifier.weight(1f, fill = false)
                )
                if (group != null) {
                    Text("· ${group.name}", color = ink, fontSize = 11.sp, fontWeight = FontWeight.SemiBold, maxLines = 1)
                }
                if (tab.isSleeping) {
                    Text("· Sleeping", color = TextTertiary, fontSize = 11.sp, maxLines = 1)
                }
            }
        }
    }
}

@Composable
private fun TabToolRow(
    icon: ImageVector,
    label: String,
    badge: String? = null,
    destructive: Boolean = false,
    onClick: () -> Unit
) {
    val style = LocalGlassStyle.current
    val tint = if (destructive) BadText else style.accent
    Row(
        Modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(13.dp))
            .clickableHaptic(onClick = onClick)
            .padding(horizontal = 8.dp, vertical = 7.dp),
        verticalAlignment = Alignment.CenterVertically
    ) {
        Icon(icon, null, tint = tint, modifier = Modifier.size(18.dp))
        Spacer(Modifier.width(10.dp))
        Text(
            label,
            color = if (destructive) BadText else TextPrimary,
            fontSize = 13.5.sp,
            fontWeight = FontWeight.Medium,
            maxLines = 1,
            modifier = Modifier.weight(1f)
        )
        if (badge != null) {
            Text(badge, color = TextSecondary, fontSize = 12.sp, fontWeight = FontWeight.SemiBold)
        }
    }
}

@Composable
private fun TabQuickActionDialog(
    s: BrowserState,
    tab: Tab,
    dark: Boolean,
    onOpenSplit: () -> Unit,
    onNewGroupForTab: () -> Unit,
    onDismiss: () -> Unit
) {
    val style = LocalGlassStyle.current
    val enter = remember { Animatable(0f) }
    LaunchedEffect(Unit) { enter.animateTo(1f, spring(dampingRatio = 0.78f, stiffness = 560f)) }
    val scrimColor = scrim(0.45f)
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
                .widthIn(max = 350.dp)
                .graphicsLayer {
                    val p = enter.value.coerceIn(0f, 1f)
                    alpha = p
                    val sc = 0.92f + 0.08f * p
                    scaleX = sc; scaleY = sc
                }
                .liquidGlass(CardShape, 1.22f, 0.06f, reactive = false, blurProgress = { 1f })
                .clickable(remember { MutableInteractionSource() }, null) {}
                .padding(14.dp),
            verticalArrangement = Arrangement.spacedBy(4.dp)
        ) {
            Row(Modifier.fillMaxWidth().padding(bottom = 4.dp), verticalAlignment = Alignment.CenterVertically) {
                SiteBadge(if (tab.isHome) "Aurex" else hostOf(tab.url), 30.dp, bitmap = tab.favicon)
                Spacer(Modifier.width(10.dp))
                Column(Modifier.weight(1f)) {
                    Text(
                        if (tab.isHome) "New tab" else tab.title,
                        color = TextPrimary, fontSize = 14.sp, fontWeight = FontWeight.SemiBold,
                        maxLines = 1, overflow = TextOverflow.Ellipsis
                    )
                    if (!tab.isHome) {
                        Text(hostOf(tab.url), color = TextTertiary, fontSize = 11.5.sp, maxLines = 1)
                    }
                }
                GlassIconButton(AppleIcons.Close, "Close", onClick = onDismiss, size = 30.dp, iconSize = 14.dp, filled = false)
            }
            Box(Modifier.fillMaxWidth().height(0.5.dp).background(Separator))
            TabToolRow(AppleIcons.Star, if (tab.pinned) "Unpin tab" else "Pin tab") {
                s.togglePinTab(tab); onDismiss()
            }
            TabToolRow(AppleIcons.FitScreen, "Open in split screen", onClick = onOpenSplit)
            if (tab.web != null && !tab.isHome && s.tabs.indexOf(tab) != s.current) {
                TabToolRow(AppleIcons.DarkMode, "Sleep tab") {
                    if (s.suspendTab(tab)) s.notify("Tab suspended")
                    onDismiss()
                }
            }
            if (!tab.incognito) {
                Text(
                    "GROUP",
                    color = TextTertiary, fontSize = 10.5.sp, fontWeight = FontWeight.SemiBold,
                    modifier = Modifier.padding(start = 8.dp, top = 6.dp, bottom = 2.dp)
                )
                Row(
                    Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()).padding(horizontal = 4.dp, vertical = 2.dp),
                    horizontalArrangement = Arrangement.spacedBy(6.dp)
                ) {
                    TabFilterChip(
                        label = "None",
                        selected = tab.groupId == null,
                        color = TextSecondary,
                        onClick = { s.assignTabToGroup(tab, null); onDismiss() }
                    )
                    s.tabGroups.forEach { g ->
                        TabFilterChip(
                            label = g.name,
                            selected = tab.groupId == g.id,
                            color = Color(g.color),
                            icon = tabGroupIcon(g.icon),
                            onClick = { s.assignTabToGroup(tab, g.id); onDismiss() }
                        )
                    }
                    TabFilterChip(
                        label = "+ New",
                        selected = false,
                        color = style.accent,
                        onClick = onNewGroupForTab
                    )
                }
            }
            if (dark && tab.isSleeping) {
                Text("Suspended to save RAM", color = TextTertiary, fontSize = 11.sp, modifier = Modifier.padding(start = 8.dp))
            }
        }
    }
}

@Composable
private fun TabGroupEditorDialog(
    initial: TabGroup?,
    onSave: (String, Int, String) -> Unit,
    onDelete: (() -> Unit)? = null,
    onDismiss: () -> Unit
) {
    var name by remember(initial) { mutableStateOf(initial?.name.orEmpty()) }
    var color by remember(initial) { mutableIntStateOf(initial?.color ?: TAB_GROUP_COLORS[0]) }
    var icon by remember(initial) { mutableStateOf(initial?.icon ?: "folder") }
    val scrimColor = scrim(0.48f)
    Box(
        Modifier
            .fillMaxSize()
            .drawBehind { drawRect(scrimColor) }
            .clickable(remember { MutableInteractionSource() }, null, onClick = onDismiss),
        contentAlignment = Alignment.Center
    ) {
        Column(
            Modifier
                .padding(20.dp)
                .widthIn(max = 350.dp)
                .liquidGlass(CardShape, 1.24f, 0.06f, reactive = false, blurProgress = { 1f })
                .clickable(remember { MutableInteractionSource() }, null) {}
                .padding(16.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp)
        ) {
            Text(
                if (initial == null) "New tab group" else "Edit group",
                color = TextPrimary, fontSize = 17.sp, fontWeight = FontWeight.SemiBold
            )
            Box(
                Modifier
                    .fillMaxWidth()
                    .clip(RoundedCornerShape(14.dp))
                    .background(TextPrimary.copy(alpha = 0.07f), RoundedCornerShape(14.dp))
                    .padding(horizontal = 12.dp, vertical = 10.dp)
            ) {
                BasicTextField(
                    value = name,
                    onValueChange = { name = it.take(24) },
                    singleLine = true,
                    textStyle = TextStyle(color = TextPrimary, fontSize = 15.sp, fontWeight = FontWeight.Medium),
                    cursorBrush = SolidColor(Color(color)),
                    modifier = Modifier.fillMaxWidth(),
                    decorationBox = { inner ->
                        Box {
                            if (name.isEmpty()) Text("Group name", color = TextTertiary, fontSize = 15.sp)
                            inner()
                        }
                    }
                )
            }
            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
                TAB_GROUP_COLORS.forEach { c ->
                    val sel = color == c
                    Box(
                        Modifier
                            .size(30.dp)
                            .clip(CircleShape)
                            .background(Color(c), CircleShape)
                            .then(if (sel) Modifier.border(2.5.dp, Color.White, CircleShape) else Modifier)
                            .clickableHaptic { color = c },
                        contentAlignment = Alignment.Center
                    ) {
                        if (sel) Icon(AppleIcons.Check, null, tint = Color.White, modifier = Modifier.size(14.dp))
                    }
                }
            }
            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
                TAB_GROUP_ICONS.forEach { ic ->
                    val sel = icon == ic
                    Box(
                        Modifier
                            .size(34.dp)
                            .clip(RoundedCornerShape(10.dp))
                            .background(
                                if (sel) Color(color).copy(alpha = 0.24f) else TextPrimary.copy(alpha = 0.06f),
                                RoundedCornerShape(10.dp)
                            )
                            .then(if (sel) Modifier.border(1.2.dp, Color(color), RoundedCornerShape(10.dp)) else Modifier)
                            .clickableHaptic { icon = ic },
                        contentAlignment = Alignment.Center
                    ) {
                        Icon(tabGroupIcon(ic), null, tint = if (sel) Color(color) else TextSecondary, modifier = Modifier.size(17.dp))
                    }
                }
            }
            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp, Alignment.End)) {
                if (onDelete != null) {
                    GlassPillButton("Delete", onClick = onDelete, accentColor = Bad)
                    Spacer(Modifier.weight(1f))
                }
                GlassPillButton("Cancel", onClick = onDismiss)
                GlassPillButton("Save", onClick = { onSave(name, color, icon) }, accent = true)
            }
        }
    }
}

@Composable
private fun RecentlyClosedDialog(
    s: BrowserState,
    onRestore: (ClosedTab) -> Unit,
    onDismiss: () -> Unit
) {
    val list = s.recentlyClosed.toList()
    val scrimColor = scrim(0.48f)
    Box(
        Modifier
            .fillMaxSize()
            .drawBehind { drawRect(scrimColor) }
            .clickable(remember { MutableInteractionSource() }, null, onClick = onDismiss),
        contentAlignment = Alignment.Center
    ) {
        Column(
            Modifier
                .padding(20.dp)
                .widthIn(max = 368.dp)
                .heightIn(max = 460.dp)
                .liquidGlass(CardShape, 1.24f, 0.06f, reactive = false, blurProgress = { 1f })
                .clickable(remember { MutableInteractionSource() }, null) {}
                .padding(14.dp)
        ) {
            Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                Text("Recently closed", color = TextPrimary, fontSize = 17.sp, fontWeight = FontWeight.SemiBold, modifier = Modifier.weight(1f))
                if (list.isNotEmpty()) {
                    GlassPillButton("Clear", onClick = { s.clearRecentlyClosed() })
                    Spacer(Modifier.width(6.dp))
                }
                GlassIconButton(AppleIcons.Close, "Close", onClick = onDismiss, size = 32.dp, iconSize = 15.dp, filled = false)
            }
            Spacer(Modifier.height(10.dp))
            if (list.isEmpty()) {
                Text("No recently closed tabs.", color = TextTertiary, fontSize = 13.5.sp, modifier = Modifier.padding(vertical = 20.dp))
            } else {
                Column(Modifier.fillMaxWidth().weight(1f, fill = false).verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                    list.forEach { entry ->
                        Row(
                            Modifier
                                .fillMaxWidth()
                                .clip(RoundedCornerShape(14.dp))
                                .background(TextPrimary.copy(alpha = 0.05f), RoundedCornerShape(14.dp))
                                .clickableHaptic { onRestore(entry) }
                                .padding(horizontal = 10.dp, vertical = 9.dp),
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            SiteBadge(hostOf(entry.url), 28.dp)
                            Spacer(Modifier.width(10.dp))
                            Column(Modifier.weight(1f)) {
                                Text(entry.title, color = TextPrimary, fontSize = 13.5.sp, fontWeight = FontWeight.Medium, maxLines = 1, overflow = TextOverflow.Ellipsis)
                                Text("${hostOf(entry.url)} · ${timeAgo(entry.closedAt)}", color = TextTertiary, fontSize = 11.5.sp, maxLines = 1)
                            }
                            Icon(AppleIcons.Add, null, tint = LocalGlassStyle.current.accent, modifier = Modifier.size(16.dp))
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun SavedSessionsDialog(
    s: BrowserState,
    onRestore: (SavedSession) -> Unit,
    onDismiss: () -> Unit
) {
    val list = s.savedSessions.toList()
    var sessionName by remember { mutableStateOf("") }
    val scrimColor = scrim(0.48f)
    Box(
        Modifier
            .fillMaxSize()
            .drawBehind { drawRect(scrimColor) }
            .clickable(remember { MutableInteractionSource() }, null, onClick = onDismiss),
        contentAlignment = Alignment.Center
    ) {
        Column(
            Modifier
                .padding(20.dp)
                .widthIn(max = 368.dp)
                .heightIn(max = 480.dp)
                .liquidGlass(CardShape, 1.24f, 0.06f, reactive = false, blurProgress = { 1f })
                .clickable(remember { MutableInteractionSource() }, null) {}
                .padding(14.dp)
        ) {
            Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                Text("Saved sessions", color = TextPrimary, fontSize = 17.sp, fontWeight = FontWeight.SemiBold, modifier = Modifier.weight(1f))
                GlassIconButton(AppleIcons.Close, "Close", onClick = onDismiss, size = 32.dp, iconSize = 15.dp, filled = false)
            }
            Spacer(Modifier.height(10.dp))
            Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                Box(
                    Modifier
                        .weight(1f)
                        .clip(RoundedCornerShape(14.dp))
                        .background(TextPrimary.copy(alpha = 0.07f), RoundedCornerShape(14.dp))
                        .padding(horizontal = 12.dp, vertical = 9.dp)
                ) {
                    BasicTextField(
                        value = sessionName,
                        onValueChange = { sessionName = it.take(32) },
                        singleLine = true,
                        textStyle = TextStyle(color = TextPrimary, fontSize = 14.sp),
                        cursorBrush = SolidColor(LocalGlassStyle.current.accent),
                        modifier = Modifier.fillMaxWidth(),
                        decorationBox = { inner ->
                            Box {
                                if (sessionName.isEmpty()) Text("Session name…", color = TextTertiary, fontSize = 14.sp)
                                inner()
                            }
                        }
                    )
                }
                GlassPillButton("Save", onClick = {
                    if (s.saveCurrentSession(sessionName)) sessionName = ""
                }, accent = true)
            }
            Spacer(Modifier.height(12.dp))
            if (list.isEmpty()) {
                Text("No saved sessions yet.", color = TextTertiary, fontSize = 13.5.sp, modifier = Modifier.padding(vertical = 16.dp))
            } else {
                Column(Modifier.fillMaxWidth().weight(1f, fill = false).verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                    list.forEach { sess ->
                        Row(
                            Modifier
                                .fillMaxWidth()
                                .clip(RoundedCornerShape(14.dp))
                                .background(TextPrimary.copy(alpha = 0.05f), RoundedCornerShape(14.dp))
                                .clickableHaptic { onRestore(sess) }
                                .padding(horizontal = 10.dp, vertical = 9.dp),
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            Column(Modifier.weight(1f)) {
                                Text(sess.name, color = TextPrimary, fontSize = 14.sp, fontWeight = FontWeight.SemiBold, maxLines = 1, overflow = TextOverflow.Ellipsis)
                                Text("${sess.tabs.size} tabs · ${timeAgo(sess.savedAt)}", color = TextTertiary, fontSize = 11.5.sp)
                            }
                            GlassIconButton(AppleIcons.Delete, "Delete session", onClick = { s.deleteSavedSession(sess) }, size = 30.dp, iconSize = 15.dp, filled = false)
                        }
                    }
                }
            }
        }
    }
}

// ── In-App Split-Screen Dual Browser View ────────────────────────────────────

@Composable
internal fun SplitScreenView(
    s: BrowserState,
    primary: Tab,
    secondary: Tab,
    ignoreWebIme: Boolean = false,
    onSearch: () -> Unit,
    onPanel: (Panel) -> Unit,
    onMenu: () -> Unit
) {
    val style = LocalGlassStyle.current
    val dark = LocalPalette.current.dark
    val density = LocalDensity.current
    val view = LocalView.current
    val topBarInset = if (!s.overlayToolbar && s.barTop) toolbarFootprint(s.toolbarRows, s.compactUi) + 10.dp else 0.dp
    val dockedBottomDp = if (!s.overlayToolbar && !s.barTop) toolbarFootprint(s.toolbarRows, s.compactUi) + 10.dp else 0.dp
    val imeInsets = WindowInsets.ime
    val navInsets = WindowInsets.navigationBars

    var pillMenuOpen by remember { mutableStateOf(false) }
    var dividerDragging by remember { mutableStateOf(false) }

    // Auto-close expanded split pill after 4.5s of idle inactivity
    LaunchedEffect(pillMenuOpen) {
        if (pillMenuOpen) {
            delay(4_500L)
            pillMenuOpen = false
        }
    }
    BackHandler(enabled = pillMenuOpen) {
        Haptics.fire(view, Hx.WINDOW_CLOSE)
        pillMenuOpen = false
    }

    LaunchedEffect(primary.id) { s.ensureLoaded(primary) }
    LaunchedEffect(secondary.id) { s.ensureLoaded(secondary) }

    val frameBg = if (dark) Color.Black else Color(0xFFECEFF6)

    BoxWithConstraints(
        Modifier
            .fillMaxSize()
            .background(frameBg)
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
                    val shiftPx = (liveImePx - restBottomPx).coerceAtLeast(0).toFloat()
                    // In vertical split, only shift up when the bottom (secondary) pane is focused!
                    val shouldShift = s.splitFocusSecondary || size.width > size.height
                    translationY = if (shouldShift) -shiftPx else 0f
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
    ) {
        val horizontal = maxWidth > maxHeight
        val dividerThickness = 14.dp
        val divPx = with(density) { dividerThickness.toPx() }
        val totalAxisPx = with(density) { (if (horizontal) maxWidth else maxHeight).toPx() }.coerceAtLeast(1f)
        val panesAxisPx = (totalAxisPx - divPx).coerceAtLeast(1f)
        val ratio = s.splitRatio.coerceIn(0.25f, 0.75f)
        val dividerCenterPx = panesAxisPx * ratio + divPx * 0.5f

        val onRatioDrag: (Float) -> Unit = { deltaPx ->
            val prev = s.splitRatio
            val next = (prev + deltaPx / panesAxisPx).coerceIn(0.25f, 0.75f)
            if ((prev < 0.5f && next >= 0.5f) || (prev > 0.5f && next <= 0.5f)) {
                Haptics.fire(view, Hx.TICK)
            }
            s.splitRatio = next
        }

        val pane1: @Composable (Modifier) -> Unit = { mod ->
            SplitPaneBox(
                focused = !s.splitFocusSecondary,
                accent = style.accent,
                onFocus = {
                    s.splitFocusSecondary = false
                    if (pillMenuOpen) pillMenuOpen = false
                },
                modifier = mod
            ) {
                key(primary.id) {
                    PageCard(
                        s = s,
                        page = primary,
                        isCurrent = true,
                        inSplitPane = true,
                        onSearch = { s.splitFocusSecondary = false; pillMenuOpen = false; onSearch() },
                        onPanel = { pillMenuOpen = false; onPanel(it) },
                        onMenu = { pillMenuOpen = false; onMenu() }
                    )
                }
            }
        }
        val pane2: @Composable (Modifier) -> Unit = { mod ->
            SplitPaneBox(
                focused = s.splitFocusSecondary,
                accent = style.accent,
                onFocus = {
                    s.splitFocusSecondary = true
                    if (pillMenuOpen) pillMenuOpen = false
                },
                modifier = mod
            ) {
                key(secondary.id) {
                    PageCard(
                        s = s,
                        page = secondary,
                        isCurrent = true,
                        inSplitPane = true,
                        onSearch = { s.splitFocusSecondary = true; pillMenuOpen = false; onSearch() },
                        onPanel = { pillMenuOpen = false; onPanel(it) },
                        onMenu = { pillMenuOpen = false; onMenu() }
                    )
                }
            }
        }

        // Layer 1: Framed Rounded Split Panes + Slim Clean Divider Gap
        if (horizontal) {
            Row(Modifier.fillMaxSize().padding(vertical = 4.dp, horizontal = 4.dp)) {
                pane1(Modifier.fillMaxHeight().weight(ratio))
                Spacer(Modifier.width(dividerThickness))
                pane2(Modifier.fillMaxHeight().weight(1f - ratio))
            }
        } else {
            Column(Modifier.fillMaxSize().padding(horizontal = 4.dp, vertical = 2.dp)) {
                pane1(Modifier.fillMaxWidth().weight(ratio))
                Spacer(Modifier.height(dividerThickness))
                pane2(Modifier.fillMaxWidth().weight(1f - ratio))
            }
        }

        // Layer 2: Centered Minimal Pill Handle (generous 36dp touch zone for effortless tap & resize drag!)
        val handleScale = animateFloatAsState(
            if (dividerDragging) 1.18f else 1f,
            AurexMotion.SpringSnappy,
            label = "splitHandleScale"
        )
        val handleHitW = if (horizontal) 36.dp else 112.dp
        val handleHitH = if (horizontal) 112.dp else 36.dp
        val handleHitWPx = with(density) { handleHitW.toPx() }
        val handleHitHPx = with(density) { handleHitH.toPx() }
        val onDragNow by rememberUpdatedState(onRatioDrag)

        if (!pillMenuOpen) {
            Box(
                Modifier
                    .align(if (horizontal) Alignment.CenterStart else Alignment.TopCenter)
                    .graphicsLayer {
                        if (horizontal) translationX = dividerCenterPx - handleHitWPx * 0.5f
                        else translationY = dividerCenterPx - handleHitHPx * 0.5f
                    }
                    .width(handleHitW)
                    .height(handleHitH)
                    .pointerInput(horizontal) {
                        val slop = viewConfiguration.touchSlop * 0.9f
                        awaitEachGesture {
                            val down = awaitFirstDown(requireUnconsumed = false)
                            down.consume()
                            var dragging = false
                            var accAxis = 0f
                            var accCross = 0f
                            while (true) {
                                val ev = awaitPointerEvent(PointerEventPass.Main)
                                val ch = ev.changes.firstOrNull { it.id == down.id } ?: break
                                if (!ch.pressed) break
                                val delta = ch.positionChange()
                                val dAxis = if (horizontal) delta.x else delta.y
                                val dCross = if (horizontal) delta.y else delta.x
                                ch.consume()
                                if (!dragging) {
                                    accAxis += dAxis
                                    accCross += dCross
                                    if (abs(accAxis) > slop || abs(accCross) > slop * 1.4f) {
                                        dragging = true
                                        dividerDragging = true
                                        Haptics.fire(view, Hx.DRAG_START)
                                        onDragNow(accAxis)
                                    }
                                } else {
                                    onDragNow(dAxis)
                                }
                            }
                            if (dragging) {
                                dividerDragging = false
                                Haptics.fire(view, Hx.DRAG_END)
                                s.save()
                            } else {
                                Haptics.fire(view, Hx.WINDOW_OPEN)
                                pillMenuOpen = true
                            }
                        }
                    },
                contentAlignment = Alignment.Center
            ) {
                Box(
                    Modifier
                        .graphicsLayer {
                            val sc = handleScale.value
                            scaleX = sc
                            scaleY = sc
                        }
                        .width(if (horizontal) 4.dp else 44.dp)
                        .height(if (horizontal) 44.dp else 4.dp)
                        .clip(Capsule)
                        .background(
                            if (dividerDragging) style.accent
                            else if (dark) Color.White.copy(alpha = 0.88f)
                            else Color(0xFF0F172A).copy(alpha = 0.42f),
                            Capsule
                        )
                )
            }
        }

        // Layer 3: Expanded Frosted Glass Action Pill ([↓↑ Swap | × Close split]) floating cleanly over the divider!
        var pillW by remember { mutableFloatStateOf(0f) }
        var pillH by remember { mutableFloatStateOf(0f) }
        AnimatedVisibility(
            visible = pillMenuOpen,
            enter = fadeIn(tween(130, easing = AurexMotion.EaseApple)) +
                scaleIn(AurexMotion.SpringBloom, initialScale = 0.84f),
            exit = fadeOut(tween(110, easing = AurexMotion.EaseExit)) +
                scaleOut(tween(115, easing = AurexMotion.EaseExit), targetScale = 0.88f),
            modifier = Modifier
                .align(if (horizontal) Alignment.CenterStart else Alignment.TopCenter)
                .onSizeChanged {
                    pillW = it.width.toFloat()
                    pillH = it.height.toFloat()
                }
                .graphicsLayer {
                    val halfPill = if (horizontal) (pillW * 0.5f) else (pillH * 0.5f)
                    val margin = 10.dp.toPx()
                    val pos = (dividerCenterPx - halfPill).coerceIn(
                        margin,
                        (totalAxisPx - halfPill * 2f - margin).coerceAtLeast(margin)
                    )
                    if (horizontal) translationX = pos else translationY = pos
                }
        ) {
            SplitActionPill(
                horizontal = horizontal,
                dark = dark,
                onSwap = {
                    Haptics.fire(view, Hx.TOGGLE_ON)
                    pillMenuOpen = false
                    s.swapSplitPanes()
                },
                onClose = {
                    Haptics.fire(view, Hx.WINDOW_CLOSE)
                    pillMenuOpen = false
                    s.closeSplitScreen()
                }
            )
        }
    }
}

@Composable
private fun SplitPaneBox(
    focused: Boolean,
    accent: Color,
    onFocus: () -> Unit,
    modifier: Modifier = Modifier,
    content: @Composable () -> Unit
) {
    val dark = LocalPalette.current.dark
    val paneShape = RoundedCornerShape(16.dp)
    val idleRim = if (dark) Color.White.copy(alpha = 0.14f) else Color(0xFF0F172A).copy(alpha = 0.12f)
    Box(
        modifier
            .clip(paneShape)
            .pointerInput(onFocus) {
                awaitPointerEventScope {
                    while (true) {
                        val ev = awaitPointerEvent(PointerEventPass.Initial)
                        if (ev.changes.any { it.pressed }) onFocus()
                    }
                }
            }
            .border(
                width = if (focused) 1.75.dp else 0.85.dp,
                color = if (focused) accent.copy(alpha = 0.92f) else idleRim,
                shape = paneShape
            )
    ) {
        content()
    }
}

@Composable
private fun SplitActionPill(
    horizontal: Boolean,
    dark: Boolean,
    onSwap: () -> Unit,
    onClose: () -> Unit
) {
    val fill = remember(dark) {
        if (dark) {
            Brush.verticalGradient(
                0f to Color(0xFF2B3242).copy(alpha = 0.90f),
                0.55f to Color(0xFF202634).copy(alpha = 0.92f),
                1f to Color(0xFF191E2A).copy(alpha = 0.95f)
            )
        } else {
            Brush.verticalGradient(
                0f to Color.White.copy(alpha = 0.96f),
                1f to Color(0xFFF3F6FC).copy(alpha = 0.96f)
            )
        }
    }
    val rim = remember(dark) {
        if (dark) {
            Brush.verticalGradient(
                0f to Color.White.copy(alpha = 0.38f),
                0.5f to Color.White.copy(alpha = 0.16f),
                1f to Color.White.copy(alpha = 0.22f)
            )
        } else {
            Brush.verticalGradient(
                0f to Color.White,
                1f to Color(0xFF0F172A).copy(alpha = 0.14f)
            )
        }
    }
    val ink = if (dark) Color.White else Color(0xFF0B0E14)
    val sep = if (dark) Color.White.copy(alpha = 0.20f) else Color(0xFF0F172A).copy(alpha = 0.14f)

    Row(
        Modifier
            .height(44.dp)
            .shadow(12.dp, Capsule, clip = false)
            .clip(Capsule)
            .background(fill, Capsule)
            .border(0.95.dp, rim, Capsule)
            .padding(horizontal = 4.dp),
        verticalAlignment = Alignment.CenterVertically
    ) {
        Row(
            Modifier
                .fillMaxHeight()
                .clip(Capsule)
                .clickableHaptic(haptic = false, onClick = onSwap)
                .padding(horizontal = 14.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(7.dp)
        ) {
            Icon(
                if (horizontal) AppleIcons.SwapHoriz else AppleIcons.SwapVert,
                "Swap",
                tint = ink,
                modifier = Modifier.size(16.5.dp)
            )
            Text(
                "Swap",
                color = ink,
                fontSize = 14.sp,
                fontWeight = FontWeight.SemiBold,
                letterSpacing = (-0.2).sp,
                maxLines = 1
            )
        }
        Box(
            Modifier
                .width(1.dp)
                .height(20.dp)
                .background(sep)
        )
        Row(
            Modifier
                .fillMaxHeight()
                .clip(Capsule)
                .clickableHaptic(haptic = false, onClick = onClose)
                .padding(horizontal = 14.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(7.dp)
        ) {
            Icon(
                AppleIcons.Close,
                "Close split",
                tint = ink,
                modifier = Modifier.size(16.dp)
            )
            Text(
                "Close split",
                color = ink,
                fontSize = 14.sp,
                fontWeight = FontWeight.SemiBold,
                letterSpacing = (-0.2).sp,
                maxLines = 1
            )
        }
    }
}
