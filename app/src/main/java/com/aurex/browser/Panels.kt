package com.aurex.browser

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.animateContentSize
import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.tween
import androidx.compose.animation.core.spring
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.RepeatMode
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.togetherWith
import androidx.compose.animation.expandVertically
import androidx.compose.animation.shrinkVertically
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.foundation.layout.RowScope
import android.content.Intent
import android.net.Uri
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.imeAnimationTarget
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.clickable

import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.grid.items
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.runtime.Composable
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.toArgb
import androidx.compose.runtime.derivedStateOf
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.layout.boundsInWindow
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import kotlinx.coroutines.launch

@Composable
fun PanelHost(s: BrowserState, panel: Panel, onClose: () -> Unit, onPanel: (Panel) -> Unit = {}) {
    val bgBackdrop = remember { GlassBackdrop() }
    Box(Modifier.fillMaxSize().edgeSwipeBack(enabled = s.swipeEdgeBack && panel != Panel.Settings, onBack = onClose)) {
        AppBackground()
        androidx.compose.runtime.CompositionLocalProvider(LocalGlassBackdrop provides bgBackdrop) {
            Box(Modifier.fillMaxSize().statusBarsPadding()) {
                when (panel) {
                    Panel.Tabs -> TabsPanel(s, onClose)
                    Panel.Bookmarks -> LibraryPanel(s, Panel.Bookmarks, onClose)
                    Panel.History -> LibraryPanel(s, Panel.History, onClose)
                    Panel.Downloads -> LibraryPanel(s, Panel.Downloads, onClose, onPanel)
                    Panel.Media -> MediaDockPanel(s, onClose, onPanel)
                    Panel.Settings -> SettingsPage(s, onClose)
                }
            }
        }
    }
}

// ── Library (bookmarks / history / downloads) ───────────────────────────────

@OptIn(androidx.compose.foundation.ExperimentalFoundationApi::class, ExperimentalLayoutApi::class)
@Composable
private fun LibraryPanel(s: BrowserState, panel: Panel, onClose: () -> Unit, onPanel: (Panel) -> Unit = {}) {
    var query by remember { mutableStateOf("") }
    var confirmClear by remember { mutableStateOf(false) }
    var deleteTarget by remember { mutableStateOf<DlItem?>(null) }
    val tab = s.tabs.getOrNull(s.current)
    val ctx = LocalContext.current

    // Hold a download to start selecting; tap more to add / remove; share or delete them together.
    var selected by remember { mutableStateOf(emptySet<Int>()) }
    var confirmBulkDelete by remember { mutableStateOf(false) }
    var confirmClearFinished by remember { mutableStateOf(false) }
    var dlOptionsOpen by remember { mutableStateOf(false) }
    var bmOptionsOpen by remember { mutableStateOf(false) }
    var bmPrivate by remember(panel) {
        mutableStateOf(panel == Panel.Bookmarks && tab?.incognito == true)
    }
    var bmOpenFolder by remember(panel, bmPrivate) { mutableStateOf<String?>(null) }
    var bmReorderMode by remember(panel, bmPrivate, bmOpenFolder) { mutableStateOf(false) }
    var editBookmarkTarget by remember { mutableStateOf<Bookmark?>(null) }
    var addingBookmarkInPanel by remember { mutableStateOf(false) }
    var bmMoveTargets by remember { mutableStateOf<List<Bookmark>?>(null) }
    var bmFolderEditor by remember { mutableStateOf<Pair<Boolean, String?>?>(null) }
    var bmDeleteFolderTarget by remember { mutableStateOf<String?>(null) }

    val bmExportLauncher = rememberLauncherForActivityResult(
        ActivityResultContracts.CreateDocument("text/html")
    ) { uri: Uri? ->
        if (uri == null) return@rememberLauncherForActivityResult
        val ok = runCatching {
            ctx.contentResolver.openOutputStream(uri)?.use { out ->
                out.write(BookmarkCodec.exportHtml((if (bmPrivate) s.privateBookmarks else s.bookmarks).toList()).toByteArray(Charsets.UTF_8))
            }
            true
        }.getOrDefault(false)
        s.notify(if (ok) "Bookmarks exported (.html)" else "Could not export bookmarks")
    }

    val bmImportLauncher = rememberLauncherForActivityResult(
        ActivityResultContracts.OpenDocument()
    ) { uri: Uri? ->
        if (uri == null) return@rememberLauncherForActivityResult
        val text = runCatching {
            ctx.contentResolver.openInputStream(uri)?.bufferedReader(Charsets.UTF_8)?.use { it.readText() }
        }.getOrNull()
        val count = if (text != null) s.importBookmarksHtml(text, bmPrivate) else 0
        s.notify(if (count > 0) "Imported $count bookmarks" else "No new bookmarks found in file")
    }
    // Hold + drag over the cards selects a range; the list scrolls by itself near the top / bottom edge.
    val dlListState = androidx.compose.foundation.lazy.rememberLazyListState()
    val dragSel = remember { DragSelect() }
    var dlCategory by remember(panel) { mutableStateOf(DlCategory.ALL) }
    var clipDismissed by remember(panel) { mutableStateOf("") }
    var clipUrl by remember(panel) { mutableStateOf<String?>(null) }
    val lowFreeBytes = remember(panel, s.downloads.items.size) {
        if (panel == Panel.Downloads && DownloadTools.isLowStorage(ctx)) DownloadTools.freeBytes(ctx) else -1L
    }
    LaunchedEffect(panel) {
        if (panel != Panel.Downloads) return@LaunchedEffect
        val cm = runCatching { ctx.getSystemService(android.content.ClipboardManager::class.java) }.getOrNull()
        val rawClip = runCatching { cm?.primaryClip?.getItemAt(0)?.coerceToText(ctx)?.toString() }.getOrNull()
        val detected = DownloadTools.extractDownloadableClipboardUrl(rawClip)
        clipUrl = if (detected != null && detected != clipDismissed && s.downloads.items.none { it.url == detected }) {
            detected
        } else null
    }
    val dlList by remember(panel) {
        derivedStateOf {
            if (panel != Panel.Downloads) emptyList()
            else s.downloads.items.filter { d ->
                (dlCategory == DlCategory.ALL || DlCategory.of(d) == dlCategory) &&
                    (query.isBlank() || d.name.contains(query, true) || d.url.contains(query, true))
            }
        }
    }
    var bmSelected by remember(panel, bmPrivate, bmOpenFolder) { mutableStateOf(emptySet<Int>()) }
    val bmDragSel = remember { DragSelect() }
    val bmFoldersList by remember(panel, bmPrivate) {
        derivedStateOf {
            if (panel != Panel.Bookmarks) emptyList()
            else s.bookmarkFoldersFor(bmPrivate).toList()
        }
    }
    val bmAllInVault by remember(panel, bmPrivate) {
        derivedStateOf {
            if (panel != Panel.Bookmarks) emptyList()
            else (if (bmPrivate) s.privateBookmarks else s.bookmarks).toList()
        }
    }
    val bmList by remember(panel, bmPrivate, bmOpenFolder) {
        derivedStateOf {
            if (panel != Panel.Bookmarks) emptyList()
            else {
                val base = bmAllInVault
                val curFolder = bmOpenFolder
                if (query.isNotBlank()) {
                    base.filter { bm ->
                        (curFolder == null || bm.folder.equals(curFolder, true)) &&
                            (bm.title.contains(query, true) || bm.url.contains(query, true) || bm.folder.contains(query, true))
                    }
                } else if (curFolder != null) {
                    base.filter { it.folder.equals(curFolder, true) }
                } else {
                    base.filter { it.folder.isBlank() }
                }
            }
        }
    }
    val bmSelItems by remember(panel, bmPrivate, bmOpenFolder) {
        derivedStateOf {
            if (panel != Panel.Bookmarks || bmSelected.isEmpty()) emptyList()
            else bmList.filter { it.url.hashCode() in bmSelected }
        }
    }
    val bmSelecting = bmSelItems.isNotEmpty()
    LaunchedEffect(bmSelecting) { if (bmSelecting) { bmOptionsOpen = false; bmReorderMode = false } }
    LaunchedEffect(query) { if (query.isNotBlank() && bmReorderMode) bmReorderMode = false }
    fun toggleBmSel(id: Int) { bmSelected = if (id in bmSelected) bmSelected - id else bmSelected + id }

    var hiSelected by remember(panel) { mutableStateOf(emptySet<Int>()) }
    val hiDragSel = remember { DragSelect() }
    var hiClearMenuOpen by remember(panel) { mutableStateOf(false) }
    val hiList by remember(panel) {
        derivedStateOf {
            if (panel != Panel.History) emptyList()
            else s.history.filter {
                query.isBlank() || it.title.contains(query, true) || it.url.contains(query, true)
            }
        }
    }
    val hiSelItems by remember(panel) {
        derivedStateOf {
            if (panel != Panel.History || hiSelected.isEmpty()) emptyList()
            else s.history.filter { it.id in hiSelected }
        }
    }
    val hiSelecting = hiSelItems.isNotEmpty()
    LaunchedEffect(hiSelecting) { if (hiSelecting) hiClearMenuOpen = false }
    fun toggleHiSel(id: Int) { hiSelected = if (id in hiSelected) hiSelected - id else hiSelected + id }

    val selItems by remember(panel) {
        derivedStateOf {
            if (panel != Panel.Downloads || selected.isEmpty()) emptyList()
            else s.downloads.items.filter { it.id in selected }
        }
    }
    val selecting = selItems.isNotEmpty()
    LaunchedEffect(selecting) { if (selecting) dlOptionsOpen = false }
    fun toggleSel(id: Int) { selected = if (id in selected) selected - id else selected + id }
    androidx.activity.compose.BackHandler(
        enabled = selecting || hiSelecting || bmSelecting || bmReorderMode || bmOpenFolder != null ||
            dlOptionsOpen || bmOptionsOpen || hiClearMenuOpen ||
            bmMoveTargets != null || bmFolderEditor != null || bmDeleteFolderTarget != null
    ) {
        when {
            bmDeleteFolderTarget != null -> bmDeleteFolderTarget = null
            bmFolderEditor != null -> bmFolderEditor = null
            bmMoveTargets != null -> bmMoveTargets = null
            dlOptionsOpen -> dlOptionsOpen = false
            bmOptionsOpen -> bmOptionsOpen = false
            hiClearMenuOpen -> hiClearMenuOpen = false
            bmReorderMode -> bmReorderMode = false
            bmSelecting -> bmSelected = emptySet()
            bmOpenFolder != null -> bmOpenFolder = null
            hiSelecting -> hiSelected = emptySet()
            else -> selected = emptySet()
        }
    }

    val title = when (panel) {
        Panel.Bookmarks -> bmOpenFolder ?: "Bookmarks"
        Panel.History -> "History"
        else -> "Downloads"
    }
    val subtitle = when (panel) {
        Panel.Bookmarks -> {
            val fCount = bmFoldersList.size
            val prefix = if (bmPrivate) "Private · " else ""
            if (bmOpenFolder != null) "$prefix${bmList.size} ${if (bmList.size == 1) "bookmark" else "bookmarks"}"
            else {
                val baseTxt = "$prefix${bmAllInVault.size} saved"
                if (fCount > 0) "$baseTxt · $fCount ${if (fCount == 1) "folder" else "folders"}" else baseTxt
            }
        }
        Panel.History -> "${s.history.size} visited"
        else -> {
            val run = s.downloads.items.filter { it.status == DlStatus.RUNNING }
            val bps = run.sumOf { it.speed }
            if (run.isEmpty()) "${s.downloads.items.size} total"
            else "${run.size} active" + (if (bps > 0) " · ${formatSpeed(bps)}" else "") + " · ${s.downloads.items.size} total"
        }
    }

    val searchState = rememberSearchFabState()
    val parentBackdrop = LocalGlassBackdrop.current
    val libBackdrop = remember(parentBackdrop) { GlassBackdrop(parent = parentBackdrop) }
    val liquidScroll = rememberGlassScrollState()
    val density = LocalDensity.current
    var headerPx by remember { mutableIntStateOf(0) }
    val headerDp = if (headerPx > 0) with(density) { headerPx.toDp() } else (if (panel == Panel.Downloads) 96.dp else 132.dp)
    val bmListState = androidx.compose.foundation.lazy.rememberLazyListState()
    val hiListState = androidx.compose.foundation.lazy.rememberLazyListState()
    val scrolledTop by remember(panel) {
        derivedStateOf {
            when (panel) {
                Panel.Bookmarks -> bmListState.canScrollBackward
                Panel.History -> hiListState.canScrollBackward
                else -> dlListState.canScrollBackward
            }
        }
    }

    Box(Modifier.fillMaxSize().closeSearchOnEmptyTap(searchState)) {
    // Layer 1: Full-bleed scrolling list captured into GPU RenderNode for floating header + search FAB blur.
    GlassBackdropHost(libBackdrop, Modifier.fillMaxSize().windowInsetsPadding(WindowInsets.imeAnimationTarget)) {
    androidx.compose.runtime.CompositionLocalProvider(LocalLiquidScroll provides liquidScroll) {
        when (panel) {
            Panel.Bookmarks -> {
                RegisterLazyListForScrollCapture(bmListState)
                val list = bmList
                val bmIds = remember(list) { list.map { it.url.hashCode() } }
                val folders = bmFoldersList
                val accent = if (bmPrivate) Color(0xFFBF5AF2) else LocalGlassStyle.current.accent
                val dark = LocalPalette.current.dark
                val showFoldersSection = bmOpenFolder == null && query.isBlank()
                val folderReorder = remember(bmPrivate, folders.size) { ReorderState() }
                val bmReorder = remember(bmPrivate, bmOpenFolder, list.size) { ReorderState() }
                val folderCounts = remember(bmAllInVault, folders) {
                    val counts = HashMap<String, Int>()
                    bmAllInVault.forEach { b ->
                        if (b.folder.isNotBlank()) {
                            val k = b.folder.lowercase(java.util.Locale.US)
                            counts[k] = (counts[k] ?: 0) + 1
                        }
                    }
                    counts
                }
                LazyColumn(
                    state = bmListState,
                    modifier = Modifier
                        .fillMaxSize()
                        .liquidOverscrollJelly()
                        .liquidScrollTrack(liquidScroll)
                        .dragSelect(
                            ds = bmDragSel,
                            listState = bmListState,
                            ids = { bmIds },
                            selection = { bmSelected },
                            onSelection = { bmSelected = it },
                            enabled = !bmReorderMode
                        ),
                    contentPadding = PaddingValues(
                        start = 16.dp, end = 16.dp,
                        top = headerDp + 6.dp,
                        bottom = if (bmSelecting) 128.dp else 104.dp
                    ),
                    verticalArrangement = Arrangement.spacedBy(VerticalCardGap)
                ) {
                    if (bmOpenFolder == null) {
                        item(key = "bmSeg", contentType = "bmHeader") {
                            Box(Modifier.fillMaxWidth().padding(bottom = 2.dp)) {
                                GlassSegmented(
                                    options = listOf("Normal  ${s.bookmarks.size}", "Private  ${s.privateBookmarks.size}"),
                                    selected = if (bmPrivate) 1 else 0,
                                    onSelect = { sel ->
                                        if (sel == 1 && !bmPrivate) {
                                            s.requirePrivate { bmOpenFolder = null; bmReorderMode = false; bmPrivate = true }
                                        } else if (sel == 0) {
                                            bmOpenFolder = null; bmReorderMode = false; bmPrivate = false
                                        }
                                    },
                                    modifier = Modifier.fillMaxWidth()
                                )
                            }
                        }
                    }
                    if (bmReorderMode && query.isBlank()) {
                        item(key = "bmReorderBanner", contentType = "bmBanner") {
                            Row(
                                Modifier
                                    .fillMaxWidth()
                                    .clip(RoundedCornerShape(14.dp))
                                    .background(accent.copy(alpha = if (dark) 0.16f else 0.10f), RoundedCornerShape(14.dp))
                                    .padding(horizontal = 12.dp, vertical = 8.dp),
                                verticalAlignment = Alignment.CenterVertically
                            ) {
                                Icon(AppleIcons.DragHandle, null, tint = accent, modifier = Modifier.size(16.dp))
                                Spacer(Modifier.width(8.dp))
                                Text("Drag ≡ handle up or down to reorder", color = TextPrimary, fontSize = 12.5.sp, fontWeight = FontWeight.Medium, modifier = Modifier.weight(1f))
                                Box(
                                    Modifier.clip(Capsule).background(accent, Capsule).clickableHaptic(kind = Hx.TOGGLE_ON) { bmReorderMode = false }.padding(horizontal = 12.dp, vertical = 5.dp)
                                ) {
                                    Text("Done", color = Color.White, fontSize = 12.sp, fontWeight = FontWeight.Bold)
                                }
                            }
                        }
                    }
                    if (showFoldersSection && !bmSelecting) {
                        item(key = "bmFolderHeader", contentType = "bmSection") {
                            Row(
                                Modifier.fillMaxWidth().padding(top = 2.dp, bottom = 1.dp, start = 2.dp, end = 2.dp),
                                verticalAlignment = Alignment.CenterVertically
                            ) {
                                Text(if (folders.isEmpty()) "Organize with folders" else "Folders", color = TextSecondary, fontSize = 12.sp, fontWeight = FontWeight.SemiBold, modifier = Modifier.weight(1f))
                                Row(
                                    Modifier
                                        .clip(Capsule)
                                        .background(accent.copy(alpha = if (dark) 0.16f else 0.11f), Capsule)
                                        .clickableHaptic(kind = Hx.TAP) { bmFolderEditor = false to null }
                                        .padding(horizontal = 10.dp, vertical = 5.dp),
                                    verticalAlignment = Alignment.CenterVertically,
                                    horizontalArrangement = Arrangement.spacedBy(4.dp)
                                ) {
                                    Icon(AppleIcons.Add, null, tint = accent, modifier = Modifier.size(14.dp))
                                    Text("New folder", color = accent, fontSize = 12.sp, fontWeight = FontWeight.SemiBold)
                                }
                            }
                        }
                        if (folders.isNotEmpty()) {
                            itemsIndexed(folders, key = { _, f -> "bmf_$f" }, contentType = { _, _ -> "bmFolder" }) { fIdx, fName ->
                                val fCnt = folderCounts[fName.lowercase(java.util.Locale.US)] ?: 0
                                val renderFolderCard: @Composable (Boolean, Modifier?) -> Unit = { dragging, handleMod ->
                                    Row(
                                        Modifier
                                            .fillMaxWidth()
                                            .groupedSurface(VerticalCardShape, reactive = false)
                                            .then(if (dragging) Modifier.border(1.4.dp, accent.copy(alpha = 0.75f), VerticalCardShape) else Modifier)
                                            .then(if (!bmReorderMode) Modifier.clickableHaptic(kind = Hx.TAP) { bmOpenFolder = fName } else Modifier)
                                            .padding(start = 12.dp, end = 8.dp, top = 10.dp, bottom = 10.dp),
                                        verticalAlignment = Alignment.CenterVertically
                                    ) {
                                        Box(
                                            Modifier.size(38.dp).clip(RoundedCornerShape(11.dp)).background(accent.copy(alpha = if (dark) 0.20f else 0.13f)),
                                            contentAlignment = Alignment.Center
                                        ) { Icon(AppleIcons.FolderZip, null, tint = accent, modifier = Modifier.size(20.dp)) }
                                        Spacer(Modifier.width(12.dp))
                                        Column(Modifier.weight(1f)) {
                                            Text(fName, color = TextPrimary, fontSize = 15.5.sp, fontWeight = FontWeight.SemiBold, maxLines = 1, overflow = TextOverflow.Ellipsis)
                                            Text(if (fCnt == 0) "Empty folder" else "$fCnt ${if (fCnt == 1) "bookmark" else "bookmarks"}", color = TextSecondary, fontSize = 12.sp, maxLines = 1)
                                        }
                                        if (bmReorderMode && handleMod != null) {
                                            Box(handleMod.size(38.dp).clip(CircleShape), contentAlignment = Alignment.Center) {
                                                Icon(AppleIcons.DragHandle, "Drag to reorder folder", tint = accent, modifier = Modifier.size(20.dp))
                                            }
                                        } else {
                                            GlassIconButton(AppleIcons.Edit, "Rename folder", onClick = { bmFolderEditor = true to fName }, size = 32.dp, iconSize = 15.dp, filled = false)
                                            GlassIconButton(AppleIcons.Delete, "Delete folder", onClick = { bmDeleteFolderTarget = fName }, size = 32.dp, iconSize = 15.dp, filled = false)
                                            Icon(AppleIcons.ChevronRight, null, tint = TextTertiary, modifier = Modifier.size(18.dp))
                                        }
                                    }
                                }
                                if (bmReorderMode) {
                                    DragReorderRow(item = fName, index = fIdx, items = folders, onReorder = { from, to -> s.reorderBookmarkFolder(from, to, bmPrivate) }, state = folderReorder, itemSpacing = VerticalCardGap) { _, dragging, handleMod ->
                                        renderFolderCard(dragging, handleMod)
                                    }
                                } else {
                                    Box(Modifier.animateItem(placementSpec = spring(dampingRatio = 0.85f, stiffness = 440f))) { renderFolderCard(false, null) }
                                }
                            }
                        }
                    }
                    if (list.isEmpty()) {
                        if (!showFoldersSection || folders.isEmpty() || query.isNotBlank()) {
                            item(key = "bmEmpty", contentType = "bmEmpty") {
                                Box(Modifier.fillMaxWidth().padding(top = 40.dp)) {
                                    EmptyState(
                                        if (bmOpenFolder != null) AppleIcons.FolderZip else AppleIcons.Bookmark,
                                        when { query.isNotBlank() -> "No matches"; bmOpenFolder != null -> "Folder is empty"; bmPrivate -> "No private bookmarks yet"; else -> "No bookmarks yet" },
                                        when { query.isNotBlank() -> "Try a different search."; bmOpenFolder != null -> "Tap ⋯ → Add bookmark, or hold bookmarks in the main list and move them here."; else -> "Hold any bookmark to multi-select, or tap ⋯ to add or import bookmarks." }
                                    )
                                }
                            }
                        }
                    } else {
                        if (showFoldersSection && folders.isNotEmpty()) {
                            item(key = "bmMainSection", contentType = "bmSection") {
                                Text("Bookmarks", color = TextSecondary, fontSize = 12.sp, fontWeight = FontWeight.SemiBold, modifier = Modifier.padding(top = 4.dp, bottom = 1.dp, start = 2.dp))
                            }
                        }
                        itemsIndexed(list, key = { _, it -> it.url }, contentType = { _, _ -> "bmRow" }) { idx, bm ->
                            val bmId = bm.url.hashCode()
                            val isSel = bmId in bmSelected
                            val renderBmRow: @Composable (Boolean, Modifier?) -> Unit = { dragging, handleMod ->
                                Row(
                                    Modifier
                                        .fillMaxWidth()
                                        .then(if (!bmReorderMode) Modifier.liquidScrollCard(liquidScroll, edgeScale = 0.020f, edgeTilt = 1.5f) else Modifier)
                                        .groupedSurface(VerticalCardShape, reactive = false)
                                        .then(if (dragging) Modifier.border(1.4.dp, accent.copy(alpha = 0.78f), VerticalCardShape) else Modifier.selectableCardHighlight(selected = isSel, accent = accent))
                                        .then(
                                            if (!bmReorderMode) {
                                                Modifier.tapOrHold(
                                                    onTap = {
                                                        if (bmSelecting) toggleBmSel(bmId)
                                                        else { s.openBookmark(bm, bmPrivate); onClose() }
                                                    },
                                                    onHold = {},
                                                    holdEnabled = false,
                                                    tapKind = if (bmSelecting) (if (isSel) Hx.TOGGLE_OFF else Hx.TOGGLE_ON) else Hx.TAP
                                                )
                                            } else Modifier
                                        )
                                        .padding(start = 14.dp, end = 10.dp, top = 11.dp, bottom = 11.dp),
                                    verticalAlignment = Alignment.CenterVertically
                                ) {
                                    SelectableDotSlot(selecting = bmSelecting, selected = isSel, accent = accent, endSpace = 12.dp)
                                    SiteBadge(hostOf(bm.url), 36.dp)
                                    Spacer(Modifier.width(12.dp))
                                    Column(Modifier.weight(1f)) {
                                        Text(bm.title.ifBlank { hostOf(bm.url) }, color = TextPrimary, fontSize = 16.sp, letterSpacing = (-0.3).sp, maxLines = 1, overflow = TextOverflow.Ellipsis)
                                        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                                            if (query.isNotBlank() && bm.folder.isNotBlank()) {
                                                Text(
                                                    bm.folder, color = accent, fontSize = 10.5.sp, fontWeight = FontWeight.SemiBold, maxLines = 1,
                                                    modifier = Modifier.clip(Capsule).background(accent.copy(alpha = 0.14f), Capsule).padding(horizontal = 6.dp, vertical = 1.dp)
                                                )
                                            }
                                            Text(hostOf(bm.url).ifBlank { bm.url }, color = TextSecondary, fontSize = 12.sp, maxLines = 1, overflow = TextOverflow.Ellipsis, modifier = Modifier.weight(1f, fill = false))
                                        }
                                    }
                                    if (bmReorderMode && handleMod != null) {
                                        Box(handleMod.size(38.dp).clip(CircleShape), contentAlignment = Alignment.Center) {
                                            Icon(AppleIcons.DragHandle, "Drag to reorder", tint = accent, modifier = Modifier.size(20.dp))
                                        }
                                    } else if (!bmSelecting) {
                                        GlassIconButton(AppleIcons.Edit, "Edit bookmark", onClick = { editBookmarkTarget = bm }, size = 32.dp, iconSize = 15.dp, filled = false)
                                        GlassIconButton(AppleIcons.Delete, "Remove bookmark", onClick = { s.removeBookmark(bm, bmPrivate) }, size = 32.dp, iconSize = 15.dp, filled = false)
                                    }
                                }
                            }
                            if (bmReorderMode && query.isBlank()) {
                                DragReorderRow(
                                    item = bm, index = idx, items = list,
                                    onReorder = { from, to -> if (from in list.indices && to in list.indices) s.reorderBookmarkByUrl(list[from].url, list[to].url, bmPrivate) },
                                    state = bmReorder, itemSpacing = VerticalCardGap
                                ) { _, dragging, handleMod -> renderBmRow(dragging, handleMod) }
                            } else {
                                SwipeActionRow(
                                    enabled = (s.swipeDlRightDelete || s.swipeDlLeftShare) && !bmSelecting && !bmDragSel.active,
                                    deleteOn = s.swipeDlRightDelete, shareOn = s.swipeDlLeftShare, canShare = bm.url.isNotBlank(),
                                    onDelete = { s.removeBookmark(bm, bmPrivate) }, onShare = { s.share(bm.url) }, onShareBlocked = {},
                                    cornerDp = VerticalCardRadius,
                                    modifier = Modifier.animateItem(placementSpec = spring(dampingRatio = 0.85f, stiffness = 440f)).trackRow(bmId, bmDragSel)
                                ) { renderBmRow(false, null) }
                            }
                        }
                    }
                }
            }

            Panel.History -> {
                val list = hiList
                if (list.isEmpty()) {
                    Box(Modifier.fillMaxSize().padding(top = headerDp)) {
                        EmptyState(
                            AppleIcons.History,
                            if (query.isBlank()) "History is empty" else "No matches",
                            if (query.isBlank()) "Pages you visit will appear here. Private tabs never save history."
                            else "Try a different search."
                        )
                    }
                } else {
                    RegisterLazyListForScrollCapture(hiListState)
                    val accent = LocalGlassStyle.current.accent
                    LazyColumn(
                        state = hiListState,
                        modifier = Modifier
                            .fillMaxSize()
                            .liquidOverscrollJelly()
                            .liquidScrollTrack(liquidScroll)
                            .dragSelect(
                                ds = hiDragSel,
                                listState = hiListState,
                                ids = remember(list) { val ids = list.map { it.id }; { ids } },
                                selection = { hiSelected },
                                onSelection = { hiSelected = it }
                            ),
                        contentPadding = PaddingValues(
                            start = 16.dp, end = 16.dp,
                            top = headerDp + 6.dp,
                            bottom = if (hiSelecting) 128.dp else 104.dp
                        ),
                        verticalArrangement = Arrangement.spacedBy(VerticalCardGap)
                    ) {
                        itemsIndexed(list, key = { _, it -> it.id }, contentType = { _, _ -> "hiRow" }) { i, h ->
                            val isSel = h.id in hiSelected
                            SwipeActionRow(
                                enabled = (s.swipeDlRightDelete || s.swipeDlLeftShare) && !hiSelecting && !hiDragSel.active,
                                deleteOn = s.swipeDlRightDelete,
                                shareOn = s.swipeDlLeftShare,
                                canShare = h.url.isNotBlank(),
                                onDelete = { s.deleteHistory(h) },
                                onShare = { s.share(h.url) },
                                onShareBlocked = {},
                                cornerDp = VerticalCardRadius,
                                modifier = Modifier
                                    .animateItem(placementSpec = spring(dampingRatio = 0.85f, stiffness = 440f))
                                    .trackRow(h.id, hiDragSel)
                            ) {
                                HistorySelectableRow(
                                    index = i,
                                    count = list.size,
                                    entry = h,
                                    selecting = hiSelecting,
                                    selected = isSel,
                                    accent = accent,
                                    onTap = {
                                        if (hiSelecting) toggleHiSel(h.id)
                                        else {
                                            tab?.let { s.load(it, h.url) }
                                            onClose()
                                        }
                                    },
                                    onRemove = { s.deleteHistory(h) }
                                )
                            }
                        }
                    }
                }
            }

            else -> {
                val allDl = s.downloads.items
                val list = dlList
                val catCounts by remember(panel) {
                    derivedStateOf {
                        val map = HashMap<DlCategory, Int>(DlCategory.values().size)
                        map[DlCategory.ALL] = allDl.size
                        allDl.forEach { d ->
                            val c = DlCategory.of(d)
                            map[c] = (map[c] ?: 0) + 1
                        }
                        map
                    }
                }
                RegisterLazyListForScrollCapture(dlListState)
                LaunchedEffect(dlCategory) {
                    dlListState.scrollToItem(0)
                }
                LazyColumn(
                    state = dlListState,
                    modifier = Modifier
                        .fillMaxSize()
                        .liquidOverscrollJelly()
                        .liquidScrollTrack(liquidScroll)
                        .dragSelect(
                            ds = dragSel,
                            listState = dlListState,
                            ids = remember(list) { val ids = list.map { it.id }; { ids } },
                            selection = { selected },
                            onSelection = { selected = it }
                        ),
                    contentPadding = PaddingValues(start = 16.dp, end = 16.dp, top = headerDp + 8.dp, bottom = if (selecting) 128.dp else 108.dp)
                ) {
                    item(key = "dlCats", contentType = "dlHeaderStrip") {
                        val accent = LocalGlassStyle.current.accent
                        val dark = LocalPalette.current.dark
                        Row(
                            Modifier
                                .fillMaxWidth()
                                .padding(bottom = 10.dp)
                                .horizontalScroll(rememberScrollState()),
                            horizontalArrangement = Arrangement.spacedBy(7.dp)
                        ) {
                            DlCategory.values().forEach { cat ->
                                val sel = dlCategory == cat
                                val count = catCounts[cat] ?: 0
                                val (catIcon, catTint) = dlCategoryVisual(cat, accent)
                                val hasItems = cat == DlCategory.ALL || count > 0
                                Row(
                                    Modifier
                                        .clip(Capsule)
                                        .background(
                                            when {
                                                sel -> catTint
                                                hasItems -> TextPrimary.copy(alpha = if (dark) 0.11f else 0.08f)
                                                else -> TextPrimary.copy(alpha = if (dark) 0.055f else 0.045f)
                                            },
                                            Capsule
                                        )
                                        .border(
                                            0.75.dp,
                                            if (sel) Color.White.copy(alpha = 0.36f)
                                            else Separator.copy(alpha = if (hasItems) 1f else 0.55f),
                                            Capsule
                                        )
                                        .clickableHaptic(kind = Hx.TICK) { dlCategory = cat }
                                        .padding(horizontal = 11.dp, vertical = 6.5.dp),
                                    verticalAlignment = Alignment.CenterVertically,
                                    horizontalArrangement = Arrangement.spacedBy(5.dp)
                                ) {
                                    Icon(
                                        catIcon,
                                        null,
                                        tint = if (sel) Color.White
                                        else if (hasItems) catTint
                                        else TextTertiary,
                                        modifier = Modifier.size(14.dp)
                                    )
                                    Text(
                                        cat.label,
                                        color = if (sel) Color.White
                                        else if (hasItems) TextPrimary
                                        else TextSecondary,
                                        fontSize = 12.5.sp,
                                        fontWeight = if (sel) FontWeight.Bold else FontWeight.Medium,
                                        maxLines = 1
                                    )
                                    if (count > 0) {
                                        Box(
                                            Modifier
                                                .clip(Capsule)
                                                .background(
                                                    if (sel) Color.White.copy(alpha = 0.24f)
                                                    else TextPrimary.copy(alpha = if (dark) 0.14f else 0.10f),
                                                    Capsule
                                                )
                                                .padding(horizontal = 5.5.dp, vertical = 1.dp),
                                            contentAlignment = Alignment.Center
                                        ) {
                                            Text(
                                                "$count",
                                                color = if (sel) Color.White else TextSecondary,
                                                fontSize = 10.5.sp,
                                                fontWeight = FontWeight.SemiBold,
                                                maxLines = 1
                                            )
                                        }
                                    }
                                }
                            }
                        }
                    }
                        if (lowFreeBytes >= 0L) {
                            item(key = "dlLowSpace", contentType = "dlBanner") {
                                Row(
                                    Modifier
                                        .fillMaxWidth()
                                        .padding(bottom = 10.dp)
                                        .clip(CardShape)
                                        .background(Color(0xFFFF9F0A).copy(alpha = 0.16f), CardShape)
                                        .border(0.8.dp, Color(0xFFFF9F0A).copy(alpha = 0.45f), CardShape)
                                        .padding(horizontal = 12.dp, vertical = 9.dp),
                                    verticalAlignment = Alignment.CenterVertically,
                                    horizontalArrangement = Arrangement.spacedBy(8.dp)
                                ) {
                                    Icon(AppleIcons.ErrorOutline, null, tint = Color(0xFFFF9F0A), modifier = Modifier.size(17.dp))
                                    Text(
                                        "Low storage · only ${formatBytes(lowFreeBytes)} free",
                                        color = TextPrimary,
                                        fontSize = 12.5.sp,
                                        fontWeight = FontWeight.Medium,
                                        modifier = Modifier.weight(1f)
                                    )
                                }
                            }
                        }
                        val detectedClip = clipUrl
                        if (detectedClip != null) {
                            item(key = "dlClipboard", contentType = "dlBanner") {
                                val accent = LocalGlassStyle.current.accent
                                Row(
                                    Modifier
                                        .fillMaxWidth()
                                        .padding(bottom = 10.dp)
                                        .groupedSurface(CardShape, reactive = true)
                                        .padding(horizontal = 12.dp, vertical = 10.dp),
                                    verticalAlignment = Alignment.CenterVertically,
                                    horizontalArrangement = Arrangement.spacedBy(8.dp)
                                ) {
                                    Icon(AppleIcons.Download, null, tint = accent, modifier = Modifier.size(18.dp))
                                    Column(Modifier.weight(1f)) {
                                        Text("Link in clipboard", color = TextPrimary, fontSize = 13.sp, fontWeight = FontWeight.SemiBold, maxLines = 1)
                                        Text(detectedClip, color = TextSecondary, fontSize = 11.5.sp, maxLines = 1, overflow = TextOverflow.Ellipsis)
                                    }
                                    GlassPillButton("Download", onClick = {
                                        clipDismissed = detectedClip
                                        clipUrl = null
                                        if (YtDlpEngine.isItemUrl(detectedClip) && s.videoDownload) {
                                            s.downloads.startUniversal(detectedClip, YtQuality.BEST, null, useCookies = false)
                                            s.notify("Download started")
                                        } else {
                                            s.downloads.start(detectedClip, null, null, null)
                                            s.notify("Download started")
                                        }
                                    }, accent = true)
                                    GlassIconButton(
                                        AppleIcons.Close, "Dismiss",
                                        onClick = { clipDismissed = detectedClip; clipUrl = null },
                                        size = 28.dp, iconSize = 14.dp, filled = false
                                    )
                                }
                            }
                        }
                    if (list.isEmpty()) {
                        item(key = "dlEmptyFilter", contentType = "dlEmpty") {
                            val accent = LocalGlassStyle.current.accent
                            val (emptyIcon, _) = dlCategoryVisual(dlCategory, accent)
                            val emptyTitle = when {
                                query.isNotBlank() -> "No matches"
                                dlCategory == DlCategory.ALL -> "No downloads"
                                dlCategory == DlCategory.VIDEO -> "No videos"
                                dlCategory == DlCategory.AUDIO -> "No audio"
                                dlCategory == DlCategory.DOC -> "No documents"
                                dlCategory == DlCategory.IMAGE -> "No images"
                                dlCategory == DlCategory.ARCHIVE -> "No archives"
                                dlCategory == DlCategory.APK -> "No APKs"
                                else -> "No other files"
                            }
                            val emptySub = when {
                                query.isNotBlank() -> "Try a different search or category."
                                dlCategory == DlCategory.ALL -> "Fast parallel downloads with a built-in HLS downloader. Start from any link, video or audio."
                                else -> "Downloaded ${dlCategory.label.lowercase()} will appear here."
                            }
                            Box(Modifier.fillMaxWidth().padding(top = 44.dp)) {
                                EmptyState(emptyIcon, emptyTitle, emptySub)
                            }
                        }
                    }
                    items(list, key = { it.id }, contentType = { "dlCard" }) { d ->
                        Box(
                            Modifier
                                .animateItem(placementSpec = spring(dampingRatio = 0.85f, stiffness = 420f))
                                .trackRow(d.id, dragSel)
                                .liquidScrollCard(liquidScroll, edgeScale = 0.028f, edgeTilt = 2.0f)
                                .padding(bottom = VerticalCardGap)
                        ) {
                            SwipeActionRow(
                                enabled = !selecting && !dragSel.active,
                                deleteOn = s.swipeDlRightDelete,
                                shareOn = s.swipeDlLeftShare,
                                canShare = d.status == DlStatus.DONE,
                                onDelete = { s.downloads.deleteWithFile(d, s.deleteLocalFiles) },
                                onShare = {
                                    if (d.file.exists()) DownloadManager.share(ctx, d)
                                    else s.notify("File not found")
                                },
                                onShareBlocked = { s.notify("Only finished downloads can be shared") },
                                cornerDp = VerticalCardRadius
                            ) {
                                DownloadCard(
                                    s, d,
                                    onAskDelete = { deleteTarget = it },
                                    selecting = selecting,
                                    selected = d.id in selected,
                                    onToggle = { toggleSel(d.id) }
                                )
                            }
                        }
                    }
                }
            }
        }
    }
    }

    // Layer 2: Floating Apple Liquid Glass header + bottom SearchFab + progressive ScrollEdgeBlurs.
    androidx.compose.runtime.CompositionLocalProvider(LocalGlassBackdrop provides libBackdrop) {
        ScrollEdgeBlur(
            isTop = true,
            active = scrolledTop,
            height = headerDp + 16.dp,
            strength = 0.94f,
            modifier = Modifier.align(Alignment.TopCenter)
        )
        val panelScrollBridge = LocalViewerScrollBridge.current
        var headerBottomWinPx by remember { mutableIntStateOf(0) }
        LaunchedEffect(panel, headerBottomWinPx) {
            if (headerBottomWinPx > 0) panelScrollBridge?.updateActiveViewport(headerBottomWinPx, 0)
        }
        Box(
            Modifier
                .align(Alignment.TopCenter)
                .fillMaxWidth()
                .onSizeChanged { headerPx = it.height }
                .onGloballyPositioned { coords ->
                    if (coords.isAttached) {
                        headerBottomWinPx = coords.boundsInWindow().bottom.toInt()
                    }
                }
        ) {
            val bs = 44.dp
            val headerActions: @Composable RowScope.() -> Unit = {
                if (panel == Panel.Downloads) {
                    val hasRunning = s.downloads.items.any { it.status == DlStatus.RUNNING }
                    val hasPaused = !hasRunning && s.downloads.items.any { it.status == DlStatus.PAUSED || it.status == DlStatus.FAILED }
                    if (hasRunning) {
                        GlassIconButton(
                            AppleIcons.Pause, "Pause all",
                            onClick = { s.downloads.pauseAll() },
                            size = bs, iconSize = 20.dp, filled = false
                        )
                        Spacer(Modifier.width(2.dp))
                    } else if (hasPaused) {
                        GlassIconButton(
                            AppleIcons.PlayArrow, "Resume all",
                            onClick = { s.downloads.resumeAll() },
                            size = bs, iconSize = 20.dp, filled = false
                        )
                        Spacer(Modifier.width(2.dp))
                    }
                }
                if (panel != Panel.Bookmarks) {
                    GlassIconButton(
                        AppleIcons.DeleteSweep,
                        if (panel == Panel.History) "Clear history" else "Clear finished",
                        onClick = {
                            if (panel == Panel.History) hiClearMenuOpen = !hiClearMenuOpen
                            else if (s.downloads.items.any { it.status == DlStatus.DONE || it.status == DlStatus.FAILED }) {
                                confirmClearFinished = true
                            }
                        },
                        size = bs, iconSize = 20.dp, filled = false
                    )
                }
                if (panel == Panel.Downloads) {
                    GlassIconButton(
                        AppleIcons.MoreVert, "Download options",
                        onClick = { dlOptionsOpen = !dlOptionsOpen },
                        size = bs, iconSize = 19.dp, filled = false
                    )
                }
                if (panel == Panel.Bookmarks) {
                    val canReorder = query.isBlank() && (bmList.size > 1 || (bmOpenFolder == null && bmFoldersList.size > 1))
                    if (canReorder || bmReorderMode) {
                        val bmAcc = if (bmPrivate) Color(0xFFBF5AF2) else LocalGlassStyle.current.accent
                        GlassIconButton(
                            AppleIcons.SwapVert,
                            if (bmReorderMode) "Done reordering" else "Reorder bookmarks",
                            onClick = { bmReorderMode = !bmReorderMode },
                            size = bs, iconSize = 20.dp,
                            tint = if (bmReorderMode) bmAcc else TextPrimary,
                            filled = false
                        )
                        Spacer(Modifier.width(2.dp))
                    }
                    GlassIconButton(
                        AppleIcons.MoreVert, "Bookmark options",
                        onClick = { bmOptionsOpen = !bmOptionsOpen },
                        size = bs, iconSize = 19.dp, filled = false
                    )
                }
            }
            if (panel == Panel.Downloads) {
                val run = s.downloads.items.filter { it.status == DlStatus.RUNNING }
                androidx.compose.animation.AnimatedContent(
                    targetState = selecting,
                    transitionSpec = { fadeIn(tween(115, easing = AurexMotion.EaseApple)) togetherWith fadeOut(tween(80, easing = AurexMotion.EaseExit)) },
                    label = "dlHeader"
                ) { sel ->
                    if (sel) {
                        UnifiedSelectionHeader(
                            count = selItems.size,
                            total = dlList.size,
                            allSelected = dlList.isNotEmpty() && dlList.all { it.id in selected },
                            onCancel = { selected = emptySet() },
                            onToggleSelectAll = {
                                selected = if (dlList.isNotEmpty() && dlList.all { it.id in selected }) emptySet()
                                else dlList.map { it.id }.toSet()
                            }
                        )
                    } else {
                        DownloadsHeader(title, run.size, run.sumOf { it.speed }, s.downloads.items.size, onClose, headerActions)
                    }
                }
            } else if (panel == Panel.History) {
                androidx.compose.animation.AnimatedContent(
                    targetState = hiSelecting,
                    transitionSpec = { fadeIn(tween(110, easing = AurexMotion.EaseApple)) togetherWith fadeOut(tween(75, easing = AurexMotion.EaseExit)) },
                    label = "hiHeader"
                ) { sel ->
                    if (sel) {
                        UnifiedSelectionHeader(
                            count = hiSelItems.size,
                            total = hiList.size,
                            allSelected = hiList.isNotEmpty() && hiList.all { it.id in hiSelected },
                            onCancel = { hiSelected = emptySet() },
                            onToggleSelectAll = {
                                hiSelected = if (hiList.isNotEmpty() && hiList.all { it.id in hiSelected }) emptySet()
                                else hiList.map { it.id }.toSet()
                            }
                        )
                    } else {
                        ScreenHeader(title, subtitle, onClose, headerActions)
                    }
                }
            } else {
                androidx.compose.animation.AnimatedContent(
                    targetState = bmSelecting,
                    transitionSpec = { fadeIn(tween(110, easing = AurexMotion.EaseApple)) togetherWith fadeOut(tween(75, easing = AurexMotion.EaseExit)) },
                    label = "bmHeader"
                ) { sel ->
                    if (sel) {
                        UnifiedSelectionHeader(
                            count = bmSelItems.size,
                            total = bmList.size,
                            allSelected = bmList.isNotEmpty() && bmList.all { it.url.hashCode() in bmSelected },
                            onCancel = { bmSelected = emptySet() },
                            onToggleSelectAll = {
                                bmSelected = if (bmList.isNotEmpty() && bmList.all { it.url.hashCode() in bmSelected }) emptySet()
                                else bmList.map { it.url.hashCode() }.toSet()
                            }
                        )
                    } else {
                        ScreenHeader(
                            title = title,
                            subtitle = subtitle,
                            onClose = {
                                when {
                                    bmReorderMode -> bmReorderMode = false
                                    bmOpenFolder != null -> bmOpenFolder = null
                                    else -> onClose()
                                }
                            },
                            trailing = headerActions
                        )
                    }
                }
            }
        }

        val anyPanelSel = (panel == Panel.Downloads && selecting) ||
            (panel == Panel.History && hiSelecting) ||
            (panel == Panel.Bookmarks && bmSelecting)
        ScrollEdgeBlur(
            isTop = false,
            active = true,
            height = if (anyPanelSel) 96.dp else 74.dp,
            strength = 0.65f,
            modifier = Modifier.align(Alignment.BottomCenter)
        )
        if (panel == Panel.Downloads && selecting) {
            val canShareDl = selItems.any { it.status == DlStatus.DONE && it.file.exists() }
            UnifiedSelectionActionBar(
                modifier = Modifier
                    .align(Alignment.BottomCenter)
                    .comfortableNavBarsPadding()
                    .padding(horizontal = 16.dp, vertical = 12.dp)
            ) {
                UnifiedSelectionAction(AppleIcons.Share, "Share", TextPrimary, enabled = canShareDl) {
                    val ready = selItems.filter { it.status == DlStatus.DONE && it.file.exists() }
                    if (ready.isEmpty()) s.notify("Only finished downloads can be shared")
                    else DownloadManager.shareMany(ctx, ready)
                }
                UnifiedSelectionAction(AppleIcons.Delete, "Delete", BadText) {
                    confirmBulkDelete = true
                }
            }
        } else if (panel == Panel.Bookmarks && bmSelecting) {
            val canOpen = bmSelItems.any { it.url.startsWith("http://", true) || it.url.startsWith("https://", true) }
            UnifiedSelectionActionBar(
                modifier = Modifier
                    .align(Alignment.BottomCenter)
                    .comfortableNavBarsPadding()
                    .padding(horizontal = 16.dp, vertical = 12.dp)
            ) {
                UnifiedSelectionAction(
                    AppleIcons.Tabs,
                    if (bmPrivate) "Private" else "Open",
                    if (bmPrivate) Color(0xFFBF5AF2) else LocalGlassStyle.current.accent,
                    enabled = canOpen
                ) {
                    val chosen = bmSelItems.toList()
                    bmSelected = emptySet()
                    s.openBookmarksMany(chosen, bmPrivate)
                    onClose()
                }
                UnifiedSelectionAction(AppleIcons.FolderZip, "Move", TextPrimary) {
                    bmMoveTargets = bmSelItems.toList()
                }
                UnifiedSelectionAction(AppleIcons.Share, "Share", TextPrimary, enabled = canOpen) {
                    val chosen = bmSelItems.toList()
                    bmSelected = emptySet()
                    s.shareBookmarksMany(chosen)
                }
                UnifiedSelectionAction(AppleIcons.Delete, "Delete", BadText) {
                    val chosen = bmSelItems.toList()
                    bmSelected = emptySet()
                    s.removeBookmarksMany(chosen, bmPrivate)
                }
            }
        } else if (panel == Panel.History && hiSelecting) {
            val canOpen = hiSelItems.any { it.url.startsWith("http://", true) || it.url.startsWith("https://", true) }
            UnifiedSelectionActionBar(
                modifier = Modifier
                    .align(Alignment.BottomCenter)
                    .comfortableNavBarsPadding()
                    .padding(horizontal = 16.dp, vertical = 12.dp)
            ) {
                UnifiedSelectionAction(AppleIcons.Tabs, "Reopen", LocalGlassStyle.current.accent, enabled = canOpen) {
                    val chosen = hiSelItems.toList()
                    hiSelected = emptySet()
                    s.reopenHistoryMany(chosen)
                    onClose()
                }
                UnifiedSelectionAction(AppleIcons.Bookmark, "Bookmark", TextPrimary, enabled = canOpen) {
                    val chosen = hiSelItems.toList()
                    hiSelected = emptySet()
                    s.bookmarkHistoryMany(chosen)
                }
                UnifiedSelectionAction(AppleIcons.Share, "Share", TextPrimary, enabled = canOpen) {
                    val chosen = hiSelItems.toList()
                    hiSelected = emptySet()
                    s.shareHistoryMany(chosen)
                }
                UnifiedSelectionAction(AppleIcons.Delete, "Delete", BadText) {
                    val chosen = hiSelItems.toList()
                    hiSelected = emptySet()
                    s.deleteHistoryMany(chosen)
                }
            }
        } else {
            StandardSearchFab(
                query = query,
                onQuery = { query = it },
                placeholder = "Search $title",
                state = searchState
            )
        }
    }
    }

    androidx.compose.runtime.CompositionLocalProvider(LocalGlassBackdrop provides libBackdrop) {
    if (panel == Panel.History) {
        LiquidFloatingWindow(
            visible = hiClearMenuOpen,
            onDismiss = { hiClearMenuOpen = false },
            fromTop = true,
            anchorOffset = 64.dp
        ) {
            val cHour = s.historyCountWithin(3_600_000L)
            val cDay = s.historyCountWithin(86_400_000L)
            val cWeek = s.historyCountWithin(7L * 86_400_000L)
            val cMonth = s.historyCountWithin(30L * 86_400_000L)
            val cAll = s.history.size
            Column(Modifier.fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(3.dp)) {
                Text(
                    "Clear history",
                    color = TextSecondary,
                    fontSize = 11.5.sp,
                    fontWeight = FontWeight.SemiBold,
                    modifier = Modifier.padding(horizontal = 10.dp, vertical = 4.dp)
                )
                HistoryClearRangeRow("Last hour", cHour, false) {
                    hiClearMenuOpen = false
                    s.clearHistoryWithin(3_600_000L, "last hour")
                }
                HistoryClearRangeRow("Last 24 hours", cDay, false) {
                    hiClearMenuOpen = false
                    s.clearHistoryWithin(86_400_000L, "last 24 hours")
                }
                HistoryClearRangeRow("Last 7 days", cWeek, false) {
                    hiClearMenuOpen = false
                    s.clearHistoryWithin(7L * 86_400_000L, "last 7 days")
                }
                HistoryClearRangeRow("Last 30 days", cMonth, false) {
                    hiClearMenuOpen = false
                    s.clearHistoryWithin(30L * 86_400_000L, "last 30 days")
                }
                Box(Modifier.fillMaxWidth().padding(vertical = 2.dp).height(0.5.dp).background(Separator))
                HistoryClearRangeRow("All time", cAll, true) {
                    hiClearMenuOpen = false
                    if (cAll > 0) confirmClear = true
                    else s.notify("History is already empty")
                }
            }
        }
    }

    if (confirmClear) {
        GlassConfirmDialog(
            "Clear all history?",
            "All visited pages will be removed. Bookmarks and downloads stay.",
            "Clear all",
            destructive = true,
            onConfirm = { confirmClear = false; s.clearHistory() },
            onDismiss = { confirmClear = false }
        )
    }

    if (panel == Panel.Bookmarks) {
        LiquidFloatingWindow(
            visible = bmOptionsOpen,
            onDismiss = { bmOptionsOpen = false },
            fromTop = true,
            anchorOffset = 64.dp
        ) {
            Column(Modifier.fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                Row(
                    Modifier
                        .fillMaxWidth()
                        .clip(RoundedCornerShape(13.dp))
                        .clickableHaptic { bmOptionsOpen = false; addingBookmarkInPanel = true }
                        .padding(horizontal = 8.dp, vertical = 8.dp),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Icon(AppleIcons.Add, null, tint = LocalGlassStyle.current.accent, modifier = Modifier.size(18.dp))
                    Spacer(Modifier.width(10.dp))
                    Text("Add bookmark", color = TextPrimary, fontSize = 13.5.sp, fontWeight = FontWeight.Medium)
                }
                Box(Modifier.fillMaxWidth().height(0.5.dp).background(Separator))
                Row(
                    Modifier
                        .fillMaxWidth()
                        .clip(RoundedCornerShape(13.dp))
                        .clickableHaptic { bmOptionsOpen = false; bmFolderEditor = false to null }
                        .padding(horizontal = 8.dp, vertical = 8.dp),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Icon(AppleIcons.FolderZip, null, tint = LocalGlassStyle.current.accent, modifier = Modifier.size(18.dp))
                    Spacer(Modifier.width(10.dp))
                    Text("New folder", color = TextPrimary, fontSize = 13.5.sp, fontWeight = FontWeight.Medium)
                }
                Box(Modifier.fillMaxWidth().height(0.5.dp).background(Separator))
                Row(
                    Modifier
                        .fillMaxWidth()
                        .clip(RoundedCornerShape(13.dp))
                        .clickableHaptic { bmOptionsOpen = false; bmReorderMode = !bmReorderMode }
                        .padding(horizontal = 8.dp, vertical = 8.dp),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Icon(AppleIcons.SwapVert, null, tint = LocalGlassStyle.current.accent, modifier = Modifier.size(18.dp))
                    Spacer(Modifier.width(10.dp))
                    Text(if (bmReorderMode) "Done reordering" else "Reorder bookmarks", color = TextPrimary, fontSize = 13.5.sp, fontWeight = FontWeight.Medium)
                }
                Box(Modifier.fillMaxWidth().height(0.5.dp).background(Separator))
                Row(
                    Modifier
                        .fillMaxWidth()
                        .clip(RoundedCornerShape(13.dp))
                        .clickableHaptic {
                            bmOptionsOpen = false
                            runCatching { bmExportLauncher.launch("aurex-bookmarks.html") }
                                .onFailure { s.notify("File picker unavailable") }
                        }
                        .padding(horizontal = 8.dp, vertical = 8.dp),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Icon(AppleIcons.Share, null, tint = LocalGlassStyle.current.accent, modifier = Modifier.size(18.dp))
                    Spacer(Modifier.width(10.dp))
                    Text("Export bookmarks (.html)", color = TextPrimary, fontSize = 13.5.sp, fontWeight = FontWeight.Medium)
                }
                Box(Modifier.fillMaxWidth().height(0.5.dp).background(Separator))
                Row(
                    Modifier
                        .fillMaxWidth()
                        .clip(RoundedCornerShape(13.dp))
                        .clickableHaptic {
                            bmOptionsOpen = false
                            runCatching { bmImportLauncher.launch(arrayOf("text/html", "text/plain", "*/*")) }
                                .onFailure { s.notify("File picker unavailable") }
                        }
                        .padding(horizontal = 8.dp, vertical = 8.dp),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Icon(AppleIcons.Download, null, tint = LocalGlassStyle.current.accent, modifier = Modifier.size(18.dp))
                    Spacer(Modifier.width(10.dp))
                    Text("Import bookmarks (.html)", color = TextPrimary, fontSize = 13.5.sp, fontWeight = FontWeight.Medium)
                }
            }
        }
    }

    if (addingBookmarkInPanel || editBookmarkTarget != null) {
        val targetBm = editBookmarkTarget
        BookmarkEditDialog(
            existing = targetBm,
            privateMode = bmPrivate,
            availableFolders = bmFoldersList,
            initialFolder = targetBm?.folder ?: bmOpenFolder.orEmpty(),
            onCreateFolder = { name -> s.createBookmarkFolder(name, bmPrivate) },
            onDismiss = { addingBookmarkInPanel = false; editBookmarkTarget = null },
            onDelete = targetBm?.let { target ->
                { s.removeBookmark(target, bmPrivate); editBookmarkTarget = null; s.notify("Bookmark removed") }
            },
            onSave = { title, url, folder ->
                val ok = if (targetBm != null) s.updateBookmark(targetBm, title, url, bmPrivate, folder)
                else s.addCustomBookmark(url, title, bmPrivate, folder)
                if (ok) { addingBookmarkInPanel = false; editBookmarkTarget = null }
            }
        )
    }

    bmFolderEditor?.let { (isRename, oldName) ->
        var draft by remember(isRename, oldName) { mutableStateOf(oldName.orEmpty()) }
        val bmAcc = if (bmPrivate) Color(0xFFBF5AF2) else LocalGlassStyle.current.accent
        Box(
            Modifier.fillMaxSize().background(scrim(0.48f)).clickable(remember { MutableInteractionSource() }, null) { bmFolderEditor = null },
            contentAlignment = Alignment.Center
        ) {
            Column(
                Modifier
                    .statusBarsPadding()
                    .comfortableNavOrImePadding()
                    .padding(horizontal = 20.dp)
                    .widthIn(max = 356.dp)
                    .liquidGlass(CardShape, 1.24f, 0.06f, reactive = false, blurProgress = { 1f })
                    .clickable(remember { MutableInteractionSource() }, null) {}
                    .padding(18.dp),
                verticalArrangement = Arrangement.spacedBy(12.dp)
            ) {
                Text(if (isRename) "Rename folder" else if (bmPrivate) "New private folder" else "New folder", color = TextPrimary, fontSize = 17.sp, fontWeight = FontWeight.Bold)
                Box(Modifier.fillMaxWidth().glassTile(RoundedCornerShape(12.dp), 0.13f).padding(horizontal = 12.dp, vertical = 10.dp)) {
                    if (draft.isEmpty()) Text("Folder name", color = TextTertiary, fontSize = 14.sp)
                    androidx.compose.foundation.text.BasicTextField(
                        value = draft,
                        onValueChange = { if (it.length <= 40) draft = it },
                        singleLine = true,
                        textStyle = TextStyle(color = TextPrimary, fontSize = 14.5.sp, fontWeight = FontWeight.Medium),
                        cursorBrush = androidx.compose.ui.graphics.SolidColor(bmAcc),
                        modifier = Modifier.fillMaxWidth()
                    )
                }
                Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.End) {
                    GlassPillButton("Cancel", onClick = { bmFolderEditor = null })
                    Spacer(Modifier.width(8.dp))
                    GlassPillButton(if (isRename) "Rename" else "Create", onClick = {
                        if (isRename && oldName != null) {
                            if (s.renameBookmarkFolder(oldName, draft, bmPrivate)) {
                                if (bmOpenFolder.equals(oldName, true)) bmOpenFolder = draft.trim().take(40)
                                bmFolderEditor = null
                            }
                        } else if (s.createBookmarkFolder(draft, bmPrivate) != null) bmFolderEditor = null
                    }, accent = true)
                }
            }
        }
    }

    bmMoveTargets?.let { targets ->
        val bmAcc = if (bmPrivate) Color(0xFFBF5AF2) else LocalGlassStyle.current.accent
        var newFolderMode by remember { mutableStateOf(false) }
        var newFolderName by remember { mutableStateOf("") }
        Box(
            Modifier.fillMaxSize().background(scrim(0.48f)).clickable(remember { MutableInteractionSource() }, null) { bmMoveTargets = null },
            contentAlignment = Alignment.Center
        ) {
            Column(
                Modifier
                    .statusBarsPadding()
                    .comfortableNavOrImePadding()
                    .padding(horizontal = 20.dp)
                    .widthIn(max = 368.dp)
                    .liquidGlass(CardShape, 1.24f, 0.06f, reactive = false, blurProgress = { 1f })
                    .clickable(remember { MutableInteractionSource() }, null) {}
                    .padding(18.dp),
                verticalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                Text(if (targets.size == 1) "Move bookmark to folder" else "Move ${targets.size} bookmarks to folder", color = TextPrimary, fontSize = 16.5.sp, fontWeight = FontWeight.Bold)
                Row(
                    Modifier.fillMaxWidth().clip(RoundedCornerShape(13.dp)).background(TextPrimary.copy(alpha = 0.06f), RoundedCornerShape(13.dp))
                        .clickableHaptic { s.moveBookmarksToFolder(targets, "", bmPrivate); bmSelected = emptySet(); bmMoveTargets = null }
                        .padding(horizontal = 12.dp, vertical = 10.dp),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Icon(AppleIcons.Bookmark, null, tint = bmAcc, modifier = Modifier.size(18.dp))
                    Spacer(Modifier.width(10.dp))
                    Text("Main (No folder)", color = TextPrimary, fontSize = 14.sp, fontWeight = FontWeight.Medium)
                }
                bmFoldersList.forEach { fname ->
                    Row(
                        Modifier.fillMaxWidth().clip(RoundedCornerShape(13.dp)).background(TextPrimary.copy(alpha = 0.06f), RoundedCornerShape(13.dp))
                            .clickableHaptic { s.moveBookmarksToFolder(targets, fname, bmPrivate); bmSelected = emptySet(); bmMoveTargets = null }
                            .padding(horizontal = 12.dp, vertical = 10.dp),
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Icon(AppleIcons.FolderZip, null, tint = bmAcc, modifier = Modifier.size(18.dp))
                        Spacer(Modifier.width(10.dp))
                        Text(fname, color = TextPrimary, fontSize = 14.sp, fontWeight = FontWeight.Medium, maxLines = 1, overflow = TextOverflow.Ellipsis)
                    }
                }
                if (newFolderMode) {
                    Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        Box(Modifier.weight(1f).glassTile(RoundedCornerShape(12.dp), 0.13f).padding(horizontal = 10.dp, vertical = 8.dp)) {
                            if (newFolderName.isEmpty()) Text("New folder name", color = TextTertiary, fontSize = 13.5.sp)
                            androidx.compose.foundation.text.BasicTextField(
                                value = newFolderName,
                                onValueChange = { if (it.length <= 40) newFolderName = it },
                                singleLine = true,
                                textStyle = TextStyle(color = TextPrimary, fontSize = 14.sp, fontWeight = FontWeight.Medium),
                                cursorBrush = androidx.compose.ui.graphics.SolidColor(bmAcc),
                                modifier = Modifier.fillMaxWidth()
                            )
                        }
                        GlassPillButton("Move", onClick = {
                            val created = s.createBookmarkFolder(newFolderName, bmPrivate)
                            if (created != null) { s.moveBookmarksToFolder(targets, created, bmPrivate); bmSelected = emptySet(); bmMoveTargets = null }
                        }, accent = true)
                    }
                } else {
                    Row(
                        Modifier.fillMaxWidth().clip(RoundedCornerShape(13.dp)).background(bmAcc.copy(alpha = 0.14f), RoundedCornerShape(13.dp))
                            .clickableHaptic { newFolderMode = true; newFolderName = "" }
                            .padding(horizontal = 12.dp, vertical = 10.dp),
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Icon(AppleIcons.Add, null, tint = bmAcc, modifier = Modifier.size(18.dp))
                        Spacer(Modifier.width(10.dp))
                        Text("Create new folder & move", color = bmAcc, fontSize = 14.sp, fontWeight = FontWeight.SemiBold)
                    }
                }
            }
        }
    }

    bmDeleteFolderTarget?.let { folderToDel ->
        val countInFolder = bmAllInVault.count { it.folder.equals(folderToDel, true) }
        Box(
            Modifier.fillMaxSize().background(scrim(0.48f)).clickable(remember { MutableInteractionSource() }, null) { bmDeleteFolderTarget = null },
            contentAlignment = Alignment.Center
        ) {
            Column(
                Modifier
                    .statusBarsPadding()
                    .comfortableNavBarsPadding()
                    .padding(horizontal = 20.dp)
                    .widthIn(max = 356.dp)
                    .liquidGlass(CardShape, 1.24f, 0.06f, reactive = false, blurProgress = { 1f })
                    .clickable(remember { MutableInteractionSource() }, null) {}
                    .padding(18.dp),
                verticalArrangement = Arrangement.spacedBy(10.dp)
            ) {
                Text("Delete \"$folderToDel\"?", color = TextPrimary, fontSize = 17.sp, fontWeight = FontWeight.Bold)
                Text(
                    if (countInFolder == 0) "This empty folder will be removed."
                    else "This folder contains $countInFolder ${if (countInFolder == 1) "bookmark" else "bookmarks"}. Choose what to do with them.",
                    color = TextSecondary, fontSize = 13.5.sp
                )
                if (countInFolder > 0) {
                    GlassPillButton(
                        "Keep bookmarks in Main list",
                        onClick = {
                            s.deleteBookmarkFolder(folderToDel, deleteBookmarks = false, privateMode = bmPrivate)
                            if (bmOpenFolder.equals(folderToDel, true)) bmOpenFolder = null
                            bmDeleteFolderTarget = null
                        },
                        accent = true,
                        modifier = Modifier.fillMaxWidth()
                    )
                }
                Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.End, verticalAlignment = Alignment.CenterVertically) {
                    GlassPillButton("Cancel", onClick = { bmDeleteFolderTarget = null })
                    Spacer(Modifier.width(8.dp))
                    GlassPillButton(
                        if (countInFolder > 0) "Delete all" else "Delete",
                        onClick = {
                            s.deleteBookmarkFolder(folderToDel, deleteBookmarks = true, privateMode = bmPrivate)
                            if (bmOpenFolder.equals(folderToDel, true)) bmOpenFolder = null
                            bmDeleteFolderTarget = null
                        },
                        accentColor = BadText
                    )
                }
            }
        }
    }

    if (panel == Panel.Downloads) {
        LiquidFloatingWindow(
            visible = dlOptionsOpen,
            onDismiss = { dlOptionsOpen = false },
            fromTop = true,
            anchorOffset = 64.dp
        ) {
            Column(
                Modifier.fillMaxWidth(),
                verticalArrangement = Arrangement.spacedBy(4.dp)
            ) {
                Row(
                    Modifier
                        .fillMaxWidth()
                        .clip(RoundedCornerShape(13.dp))
                        .clickableHaptic(kind = if (s.deleteLocalFiles) Hx.TOGGLE_OFF else Hx.TOGGLE_ON) {
                            s.deleteLocalFiles = !s.deleteLocalFiles
                            s.save()
                        }
                        .padding(horizontal = 8.dp, vertical = 7.dp),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Column(Modifier.weight(1f)) {
                        Text(
                            "Delete local files",
                            color = TextPrimary,
                            fontSize = 13.5.sp,
                            fontWeight = FontWeight.Medium,
                            maxLines = 1
                        )
                        Text(
                            if (s.deleteLocalFiles) "Also delete from device storage"
                            else "Keep saved files in local memory",
                            color = TextSecondary,
                            fontSize = 11.sp,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis
                        )
                    }
                    Spacer(Modifier.width(8.dp))
                    GlassToggle(s.deleteLocalFiles)
                }
                Box(Modifier.fillMaxWidth().height(0.5.dp).background(Separator))
                Row(
                    Modifier
                        .fillMaxWidth()
                        .clip(RoundedCornerShape(13.dp))
                        .clickableHaptic {
                            dlOptionsOpen = false
                            if (!DownloadTools.openDownloadsFolder(ctx)) s.notify("Open Files → Downloads/AurexBrowser")
                        }
                        .padding(horizontal = 8.dp, vertical = 8.dp),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Icon(AppleIcons.FolderZip, null, tint = LocalGlassStyle.current.accent, modifier = Modifier.size(18.dp))
                    Spacer(Modifier.width(10.dp))
                    Text(
                        "Open downloads folder",
                        color = TextPrimary,
                        fontSize = 13.5.sp,
                        fontWeight = FontWeight.Medium,
                        maxLines = 1
                    )
                }
                Box(Modifier.fillMaxWidth().height(0.5.dp).background(Separator))
                Row(
                    Modifier
                        .fillMaxWidth()
                        .clip(RoundedCornerShape(13.dp))
                        .clickableHaptic {
                            dlOptionsOpen = false
                            s.settingsTab = 3
                            onPanel(Panel.Settings)
                        }
                        .padding(horizontal = 8.dp, vertical = 8.dp),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Icon(AppleIcons.Settings, null, tint = LocalGlassStyle.current.accent, modifier = Modifier.size(18.dp))
                    Spacer(Modifier.width(10.dp))
                    Text(
                        "Download settings",
                        color = TextPrimary,
                        fontSize = 13.5.sp,
                        fontWeight = FontWeight.Medium,
                        maxLines = 1
                    )
                }
            }
        }
    }

    if (confirmClearFinished) {
        val delDisk = s.deleteLocalFiles
        GlassConfirmDialog(
            if (delDisk) "Delete all finished downloads?" else "Clear finished downloads?",
            if (delDisk) "All completed and failed files will be permanently deleted from local storage."
            else "Completed and failed items will be cleared from the list. Saved files stay in local storage.",
            if (delDisk) "Delete all" else "Clear list",
            destructive = delDisk,
            onConfirm = { confirmClearFinished = false; s.downloads.clearFinished(delDisk) },
            onDismiss = { confirmClearFinished = false }
        )
    }

    if (confirmBulkDelete) {
        val delDisk = s.deleteLocalFiles
        val noun = if (selItems.size == 1) "download" else "downloads"
        GlassConfirmDialog(
            if (delDisk) "Delete ${selItems.size} $noun?" else "Remove ${selItems.size} $noun?",
            if (delDisk) "They will be removed from the list and deleted from this device."
            else "They will be removed from the list only. Saved files stay in local storage.",
            if (delDisk) "Delete" else "Remove",
            destructive = delDisk,
            onConfirm = {
                confirmBulkDelete = false
                val toDelete = selItems.toList()
                selected = emptySet()
                s.downloads.deleteMany(toDelete, deleteFile = delDisk)
            },
            onDismiss = { confirmBulkDelete = false }
        )
    }

    deleteTarget?.let { target ->
        val delDisk = s.deleteLocalFiles
        GlassConfirmDialog(
            if (delDisk) "Delete download?" else "Remove download?",
            if (delDisk) "\"${target.name}\" will be removed from the list and deleted from this device."
            else "\"${target.name}\" will be removed from the list only. Saved file stays in local storage.",
            if (delDisk) "Delete" else "Remove",
            destructive = delDisk,
            onConfirm = { deleteTarget = null; s.downloads.deleteWithFile(target, deleteFile = delDisk) },
            onDismiss = { deleteTarget = null }
        )
    }
    }
}

private fun dlCategoryVisual(cat: DlCategory, accent: Color): Pair<ImageVector, Color> = when (cat) {
    DlCategory.ALL -> Pair(AppleIcons.Download, accent)
    DlCategory.VIDEO -> Pair(AppleIcons.Movie, Color(0xFFBF5AF2))
    DlCategory.AUDIO -> Pair(AppleIcons.MusicNote, MusicRed)
    DlCategory.DOC -> Pair(AppleIcons.Article, Color(0xFFFF9F0A))
    DlCategory.IMAGE -> Pair(AppleIcons.Image, Color(0xFF30D158))
    DlCategory.ARCHIVE -> Pair(AppleIcons.Archive, Color(0xFF40C8E0))
    DlCategory.APK -> Pair(AppleIcons.Android, Color(0xFF34C759))
    DlCategory.OTHER -> Pair(AppleIcons.Doc, Color(0xFF8E8E93))
}

private fun fileTypeIcon(d: DlItem): Pair<ImageVector, Color> {
    val ext = DlCategory.primaryExt(d)
    return when (DlCategory.of(d)) {
        DlCategory.VIDEO -> Pair(AppleIcons.Movie, Color(0xFFBF5AF2))
        DlCategory.AUDIO -> Pair(AppleIcons.MusicNote, MusicRed)
        DlCategory.IMAGE -> Pair(AppleIcons.Image, Color(0xFF30D158))
        DlCategory.APK -> Pair(AppleIcons.Android, Color(0xFF34C759))
        DlCategory.ARCHIVE -> when (ext) {
            "iso", "img", "dmg" -> Pair(AppleIcons.Installer, Color(0xFF40C8E0))
            else -> Pair(AppleIcons.Archive, Color(0xFF40C8E0))
        }
        DlCategory.DOC -> when (ext) {
            "xls", "xlsx", "ods", "csv", "tsv", "numbers" -> Pair(AppleIcons.Sheet, Color(0xFF30D158))
            "ppt", "pptx", "odp", "key" -> Pair(AppleIcons.Slides, Color(0xFFFF6B35))
            "epub", "mobi", "azw", "azw3", "djvu" -> Pair(AppleIcons.Book, Color(0xFFAF52DE))
            "json", "xml", "yaml", "yml", "html", "htm" -> Pair(AppleIcons.Code, Color(0xFF5AC8FA))
            else -> Pair(AppleIcons.Article, Color(0xFFFF9F0A))
        }
        else -> when (ext) {
            "exe", "msi", "deb", "rpm", "appimage" -> Pair(AppleIcons.Installer, Color(0xFF64D2FF))
            "kt", "java", "py", "js", "ts", "c", "cpp", "sh", "lua", "css", "sql" -> Pair(AppleIcons.Code, Color(0xFF5AC8FA))
            else -> Pair(AppleIcons.Doc, Color(0xFF0A84FF))
        }
    }
}

/** Used as TEXT colour, so light mode gets the darker accessible variants. */
@Composable
private fun speedColor(bps: Long): Color {
    val p = LocalPalette.current
    return when {
        bps < 204_800L -> p.badText // Red for < 200 KB/s
        bps < 2_097_152L -> p.warnText // Orange for 200 KB/s - 2 MB/s
        else -> p.goodText // Green for > 2 MB/s
    }
}

/** Time left in whole minutes only ("3 min left"); anything under a minute reads "1 min left". */
private fun etaMinutes(seconds: Long): String {
    val mins = ((seconds + 59L) / 60L).coerceAtLeast(1L)
    return "$mins min left"
}

/** Tabular digits: numbers keep their width while they tick (no jitter in speed / size / percent). */
private val Tnum = TextStyle(fontFeatureSettings = "tnum")

/** Downloads header: roomy back button + large title, with a live "active / speed / total" status line. */
@Composable
private fun DownloadsHeader(
    title: String,
    active: Int,
    bps: Long,
    total: Int,
    onClose: () -> Unit,
    trailing: (@Composable RowScope.() -> Unit)? = null
) {
    val style = LocalGlassStyle.current
    val enter = remember { Animatable(0f) }
    LaunchedEffect(Unit) { enter.animateTo(1f, spring(dampingRatio = 0.85f, stiffness = 460f)) }
    Row(
        Modifier
            .fillMaxWidth()
            .graphicsLayer { alpha = enter.value.coerceIn(0f, 1f); translationY = -8.dp.toPx() * (1f - enter.value) }
            .padding(start = 16.dp, end = 16.dp, top = 8.dp, bottom = 10.dp),
        verticalAlignment = Alignment.CenterVertically
    ) {
        Box(Modifier.liquidGlass(CircleShape, 1.02f, 0f, reactive = false)) {
            GlassIconButton(AppleIcons.ArrowBack, "Back", onClick = onClose, size = 44.dp, iconSize = 20.dp, filled = false)
        }
        Spacer(Modifier.width(12.dp))
        Column(Modifier.weight(1f)) {
            Text(
                title, color = TextPrimary, fontSize = 24.sp, fontWeight = FontWeight.Bold,
                letterSpacing = 0.2.sp, maxLines = 1, overflow = TextOverflow.Ellipsis
            )
            Spacer(Modifier.height(2.dp))
            Row(verticalAlignment = Alignment.CenterVertically) {
                if (active > 0) {
                    Row(
                        Modifier
                            .background(style.accent.copy(alpha = 0.16f), Capsule)
                            .padding(horizontal = 9.dp, vertical = 3.dp),
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        StatusDot(style.accent, true)
                        Spacer(Modifier.width(6.dp))
                        Text(
                            "$active active", color = style.accent, fontSize = 12.5.sp,
                            fontWeight = FontWeight.SemiBold, maxLines = 1, softWrap = false
                        )
                    }
                    if (bps > 0) {
                        Spacer(Modifier.width(10.dp))
                        Text(
                            formatSpeed(bps), color = speedColor(bps), fontSize = 13.sp,
                            fontWeight = FontWeight.SemiBold, style = Tnum, maxLines = 1, softWrap = false
                        )
                    }
                    Text("   ·   ", color = TextTertiary, fontSize = 13.sp, maxLines = 1)
                }
                Text("$total total", color = TextSecondary, fontSize = 13.sp, maxLines = 1, softWrap = false)
            }
        }
        if (trailing != null) {
            Spacer(Modifier.width(10.dp))
            Row(
                Modifier
                    .animateContentSize(spring(dampingRatio = 0.80f, stiffness = 440f))
                    .liquidGlass(Capsule, 1.02f, 0f, reactive = false)
                    .padding(horizontal = 2.dp),
                verticalAlignment = Alignment.CenterVertically
            ) { trailing() }
        }
    }
}

/** Main action (pause / resume / retry) as a tonal circle; progress itself lives in the bar under the row. */
@Composable
private fun ProgressRing(progress: Float, color: Color, icon: ImageVector, desc: String, onClick: () -> Unit) {
    Box(
        Modifier
            .size(44.dp)
            .background(color.copy(alpha = 0.15f), CircleShape)
            .clip(CircleShape)
            .clickableHaptic { onClick() },
        contentAlignment = Alignment.Center
    ) {
        Icon(icon, desc, tint = color, modifier = Modifier.size(20.dp))
    }
}

@Composable
private fun StatusDot(color: Color, pulsing: Boolean) {
    val aState = if (pulsing && !PerfTier.low) {
        rememberInfiniteTransition(label = "dot").animateFloat(
            initialValue = 0.35f, targetValue = 1f,
            animationSpec = infiniteRepeatable(tween(800), RepeatMode.Reverse), label = "dotA"
        )
    } else null
    Box(Modifier.size(6.dp).graphicsLayer { alpha = aState?.value?.coerceIn(0f, 1f) ?: 1f }.background(color, CircleShape))
}

/** True only when this download really is divided into parts (or HLS segments). A single stream has nothing to show. */
private fun hasParts(d: DlItem): Boolean =
    d.segmentTotal > 1 || d.partProgress.size >= 2

/**
 * Opened with the \/ arrow on a download that is not finished: into how many parts the file is divided,
 * how many of them are done, and a small bar for every part (each fills as that part downloads).
 * Videos that come as many small pieces (HLS) show the piece count and the parallel workers.
 * A download that is NOT divided shows nothing here (the caller does not even draw this block).
 */
@Composable
private fun PartsBlock(d: DlItem, color: Color) {
    if (!hasParts(d)) return
    val parts = d.partProgress.toList()
    val n = parts.size
    val running = d.status == DlStatus.RUNNING
    val finished = parts.count { it >= 0.999f }
    val isSegmented = d.kind == DlKind.HLS || d.segmentTotal > 1
    val summary = when {
        isSegmented -> "${d.segmentTotal} segments · ${d.segmentDone} done"
        else -> "$n parts · $finished done"
    }
    val detail = when {
        isSegmented && d.partsUsed > 0 -> "${d.partsUsed} parallel workers"
        n >= 2 && running && d.partsUsed > 0 -> "${d.partsUsed} connections at the moment"
        else -> ""
    }
    Column(Modifier.fillMaxWidth()) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Text(
                "Parts", color = TextSecondary, fontSize = 12.5.sp, fontWeight = FontWeight.SemiBold,
                modifier = Modifier.padding(end = 8.dp)
            )
            Text(
                summary, color = TextPrimary, fontSize = 13.sp, fontWeight = FontWeight.SemiBold,
                style = Tnum, maxLines = 1, overflow = TextOverflow.Ellipsis
            )
        }
        if (detail.isNotEmpty()) {
            Text(
                detail, color = TextTertiary, fontSize = 12.sp, style = Tnum,
                modifier = Modifier.padding(top = 2.dp)
            )
        }
        if (n > 0) {
            Spacer(Modifier.height(8.dp))
            // up to 48 cells; more parts (a very big file) are grouped, each cell showing the average of its group,
            // so the bar covers the WHOLE file instead of only its first 48 parts
            val shown = if (n <= 48) parts else List(48) { i ->
                val from = i * n / 48
                val to = ((i + 1) * n / 48).coerceAtLeast(from + 1).coerceAtMost(n)
                parts.subList(from, to).average().toFloat()
            }
            val perRow = if (shown.size <= 12) shown.size else 12
            shown.chunked(perRow).forEach { row ->
                Row(
                    Modifier.fillMaxWidth().padding(bottom = 4.dp),
                    horizontalArrangement = Arrangement.spacedBy(4.dp)
                ) {
                    row.forEach { p -> PartCell(p, color, Modifier.weight(1f)) }
                    repeat(perRow - row.size) { Spacer(Modifier.weight(1f)) }
                }
            }
        }
    }
}

@Composable
private fun PartCell(p: Float, color: Color, modifier: Modifier) {
    val fillState = animateFloatAsState(p.coerceIn(0f, 1f), tween(350), label = "partFill")
    val tintState = animateColorAsState(if (p >= 0.999f) Good else color, tween(250), label = "partTint")
    val track = TextPrimary.copy(alpha = 0.10f)
    Box(
        modifier
            .height(8.dp)
            .clip(RoundedCornerShape(3.dp))
            .drawBehind {
                drawRect(track)
                val f = fillState.value.coerceIn(0f, 1f)
                if (f > 0.002f) {
                    drawRect(tintState.value, size = androidx.compose.ui.geometry.Size(size.width * f, size.height))
                }
            }
    )
}

@Composable
private fun DlChip(icon: ImageVector, label: String, tint: Color, onClick: () -> Unit) {
    Row(
        Modifier
            .clip(Capsule)
            .background(TextPrimary.copy(alpha = 0.07f), Capsule)
            .clickableHaptic { onClick() }
            .padding(horizontal = 14.dp, vertical = 9.dp),
        verticalAlignment = Alignment.CenterVertically
    ) {
        Icon(icon, null, tint = tint, modifier = Modifier.size(16.dp))
        Spacer(Modifier.width(6.dp))
        Text(label, color = tint, fontSize = 13.sp, fontWeight = FontWeight.Medium, maxLines = 1)
    }
}

@Composable
private fun DownloadCard(
    s: BrowserState,
    d: DlItem,
    onAskDelete: (DlItem) -> Unit,
    selecting: Boolean = false,
    selected: Boolean = false,
    onToggle: () -> Unit = {}
) {
    val style = LocalGlassStyle.current
    val ctx = LocalContext.current
    val running = d.status == DlStatus.RUNNING
    val isDownloading = running && d.phase == DlPhase.DOWNLOADING
    val done = d.status == DlStatus.DONE
    var expanded by remember { mutableStateOf(false) }
    val (typeIcon, typeColor) = fileTypeIcon(d)
    val isAudio = typeIcon == AppleIcons.MusicNote
    val mainColor = if (isAudio) MusicRed else style.accent
    val statusColor by animateColorAsState(
        when (d.status) {
            DlStatus.DONE -> Good
            DlStatus.RUNNING -> mainColor
            DlStatus.PAUSED -> Warn
            DlStatus.FAILED -> Bad
            DlStatus.QUEUED -> TextSecondary
        },
        tween(250), label = "dlStatus"
    )
    val rawProgress = d.progress.coerceIn(0f, 1f)
    val progressState = animateFloatAsState(rawProgress, tween(420), label = "dlProgress")
    val chevronState = animateFloatAsState(if (expanded) 180f else 0f, spring(dampingRatio = 0.82f, stiffness = 500f), label = "dlChevron")
    val selAState = animateFloatAsState(if (selected) 1f else 0f, tween(160), label = "dlSel")

    // Tactile pop on selection change (0 per-item scroll entrance jitter!)
    val pop = remember { Animatable(1f) }
    var firstSelState by remember { mutableStateOf(true) }
    LaunchedEffect(selected) {
        if (firstSelState) { firstSelState = false; return@LaunchedEffect }
        if (selected) {
            pop.snapTo(0.965f)
            pop.animateTo(1f, spring(dampingRatio = 0.65f, stiffness = 540f))
        } else {
            pop.snapTo(1.015f)
            pop.animateTo(1f, spring(dampingRatio = 0.74f, stiffness = 600f))
        }
    }

    Column(
        Modifier
            .fillMaxWidth()
            .graphicsLayer {
                val sc = pop.value
                if (sc != 1f) { scaleX = sc; scaleY = sc }
            }
            .groupedSurface(VerticalCardShape, reactive = false)
            .selectableCardHighlight(selected = selected, accent = style.accent)
            .tapOrHold(
                onHold = {},
                holdEnabled = false,
                tapKind = if (selecting) (if (selected) Hx.TOGGLE_OFF else Hx.TOGGLE_ON) else Hx.TAP,
                onTap = {
                if (selecting) onToggle()
                else if (done) {
                    // videos and audio open in Aurex's own player; everything else in the system
                    if (d.file.exists() && MediaTools.isPlayable(d.file)) {
                        MediaTools.playLocal(ctx, d.file, d.name, style.accent.toArgb(), d.url)
                    } else {
                        DownloadManager.open(ctx, d)
                    }
                } else expanded = !expanded
                }
            )
            .padding(top = 14.dp, bottom = if (expanded) 0.dp else 14.dp)
    ) {
        Row(Modifier.padding(horizontal = 14.dp), verticalAlignment = Alignment.CenterVertically) {
            SelectableDotSlot(selecting = selecting, selected = selected, accent = mainColor, endSpace = 12.dp)
            FileThumb(
                file = d.file,
                ready = done,
                size = 56.dp,
                fallbackIcon = typeIcon,
                fallbackColor = typeColor,
                showPlay = done,
                sourceUrl = d.url,
                fileName = d.name,
                kindLabel = d.kindLabel
            )
            Spacer(Modifier.width(14.dp))
            Column(Modifier.weight(1f)) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Text(
                        d.name, color = TextPrimary, fontSize = 15.5.sp, fontWeight = FontWeight.SemiBold,
                        letterSpacing = (-0.2).sp, maxLines = 2, overflow = TextOverflow.Ellipsis,
                        modifier = Modifier.weight(1f, fill = false)
                    )
                    val tag = MediaTools.playerText(d.qualityLabel)
                    if (tag.isNotBlank()) {
                        Spacer(Modifier.width(6.dp))
                        Box(
                            Modifier
                                .background(mainColor.copy(alpha = 0.14f), Capsule)
                                .padding(horizontal = 7.dp, vertical = 2.dp)
                        ) {
                            Text(
                                tag, color = mainColor, fontSize = 10.5.sp, fontWeight = FontWeight.Bold,
                                letterSpacing = 0.3.sp, maxLines = 1, softWrap = false
                            )
                        }
                    }
                    if (done && d.shaVerified != null) {
                        val ok = d.shaVerified == true
                        val badgeCol = if (ok) Good else Bad
                        Spacer(Modifier.width(6.dp))
                        Box(
                            Modifier
                                .background(badgeCol.copy(alpha = 0.15f), Capsule)
                                .padding(horizontal = 7.dp, vertical = 2.dp)
                        ) {
                            Text(
                                if (ok) "Verified ✓" else "Mismatch ✗",
                                color = if (ok) GoodText else BadText,
                                fontSize = 10.5.sp,
                                fontWeight = FontWeight.Bold,
                                maxLines = 1,
                                softWrap = false
                            )
                        }
                    }
                }
                val note = d.statusNote?.takeIf { (running || d.status == DlStatus.QUEUED) && it.isNotBlank() }
                val etaStr = if (isDownloading && d.eta in 1L..86_400L) {
                    when {
                        d.eta < 60L -> "${d.eta}s left"
                        d.eta < 3600L -> "${(d.eta + 30L) / 60L}m left"
                        else -> "${d.eta / 3600L}h ${(d.eta % 3600L) / 60L}m left"
                    }
                } else ""
                val sizeDetail = when {
                    done -> formatBytes(maxOf(d.total, d.done))
                    d.status == DlStatus.FAILED -> d.error.orEmpty()
                    d.shownTotal > 0 -> formatBytes(d.done) + " of " + (if (d.totalIsEstimate) "~" else "") + formatBytes(d.shownTotal) + (if (etaStr.isNotEmpty()) " · $etaStr" else "")
                    d.done > 0 -> formatBytes(d.done)
                    else -> ""
                }
                val detail = if (note != null && sizeDetail.isNotEmpty() && running) sizeDetail else (note ?: sizeDetail)
                Spacer(Modifier.height(5.dp))
                Row(verticalAlignment = Alignment.CenterVertically) {
                    StatusDot(statusColor, running)
                    Spacer(Modifier.width(7.dp))
                    Text(
                        when (d.status) {
                            DlStatus.RUNNING -> when {
                                note != null -> note
                                d.phase == DlPhase.INITIALIZING -> "Initializing…"
                                d.phase == DlPhase.MERGING -> if (d.ytQuality.audio) "Converting audio…" else "Merging audio & video…"
                                d.phase == DlPhase.FINISHING -> "Saving file…"
                                rawProgress > 0.005f -> "Downloading · ${(rawProgress * 100).toInt()}%"
                                else -> "Downloading…"
                            }
                            DlStatus.DONE -> "Completed"
                            DlStatus.PAUSED -> "Paused"
                            DlStatus.FAILED -> "Failed"
                            DlStatus.QUEUED -> "Queued"
                        },
                        color = statusColor, fontSize = 13.5.sp, fontWeight = FontWeight.SemiBold,
                        style = Tnum, maxLines = 1, softWrap = false, overflow = TextOverflow.Ellipsis,
                        modifier = Modifier.weight(1f, fill = false)
                    )
                    if (detail.isNotEmpty() && (done || d.status == DlStatus.FAILED)) {
                        Text(" · ", color = TextTertiary, fontSize = 13.sp, maxLines = 1)
                        Text(
                            detail, color = TextSecondary, fontSize = 13.sp, style = Tnum, maxLines = 1,
                            overflow = TextOverflow.Ellipsis, modifier = Modifier.weight(1f, fill = false)
                        )
                    }
                }
                val showSpeedRow = isDownloading && d.speed > 0
                if ((detail.isNotEmpty() || showSpeedRow) && !done && d.status != DlStatus.FAILED) {
                    Spacer(Modifier.height(3.dp))
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        if (showSpeedRow) {
                            Text(
                                formatSpeed(d.speed), color = speedColor(d.speed), fontSize = 13.sp,
                                fontWeight = FontWeight.SemiBold, style = Tnum, maxLines = 1, softWrap = false
                            )
                            if (detail.isNotEmpty()) {
                                Text(" · ", color = TextTertiary, fontSize = 12.5.sp, maxLines = 1)
                            }
                        }
                        if (detail.isNotEmpty()) {
                            Text(
                                detail, color = TextSecondary, fontSize = 12.5.sp, style = Tnum, maxLines = 1,
                                overflow = TextOverflow.Ellipsis, modifier = Modifier.weight(1f, fill = false)
                            )
                        }
                    }
                }
            }
            Spacer(Modifier.width(10.dp))
            // main action: ring (pause / resume) while it is not finished, a check when it is
            androidx.compose.animation.Crossfade(targetState = done, animationSpec = tween(220), label = "dlAction") { isDone ->
                if (isDone) {
                    Box(
                        Modifier.size(44.dp).background(Good.copy(alpha = 0.15f), CircleShape),
                        contentAlignment = Alignment.Center
                    ) {
                        Icon(AppleIcons.Check, null, tint = Good, modifier = Modifier.size(20.dp))
                    }
                } else {
                    ProgressRing(
                        rawProgress, if (d.status == DlStatus.FAILED) Bad else mainColor,
                        when (d.status) {
                            DlStatus.RUNNING -> AppleIcons.Pause
                            DlStatus.FAILED -> AppleIcons.Refresh
                            else -> AppleIcons.PlayArrow
                        },
                        if (running) "Pause" else "Resume"
                    ) { if (running) s.downloads.pause(d) else s.downloads.resume(d) }
                }
            }
            Box(
                Modifier.size(36.dp).clickableHaptic(kind = Hx.TICK) { expanded = !expanded },
                contentAlignment = Alignment.Center
            ) {
                Icon(
                    AppleIcons.KeyboardArrowDown, "Details", tint = TextTertiary,
                    modifier = Modifier.size(20.dp).graphicsLayer { rotationZ = chevronState.value }
                )
            }
        }

        if (!done) {
            Spacer(Modifier.height(14.dp))
            Box(
                Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 14.dp)
                    .height(5.dp)
                    .clip(Capsule)
                    .background(TextPrimary.copy(alpha = 0.10f))
            ) {
                val barColor = if (d.status == DlStatus.FAILED) Bad else mainColor
                Box(
                    Modifier
                        .fillMaxSize()
                        .drawBehind {
                            val frac = progressState.value.coerceIn(0.01f, 1f)
                            val cr = androidx.compose.ui.geometry.CornerRadius(size.height / 2f)
                            drawRoundRect(barColor, size = androidx.compose.ui.geometry.Size(size.width * frac, size.height), cornerRadius = cr)
                        }
                )
            }
        }

        AnimatedVisibility(
            visible = expanded,
            enter = fadeIn(tween(160, easing = AurexMotion.EaseApple)) + expandVertically(AurexMotion.SizeSpring),
            exit = fadeOut(tween(110, easing = AurexMotion.EaseExit)) + shrinkVertically(tween(145, easing = AurexMotion.EaseExit))
        ) {
            Column(Modifier.fillMaxWidth().padding(top = 10.dp)) {
                d.error?.takeIf { d.status == DlStatus.FAILED }?.let {
                    Text(
                        it, color = BadText, fontSize = 12.5.sp, maxLines = 3, overflow = TextOverflow.Ellipsis,
                        modifier = Modifier.padding(horizontal = 14.dp)
                    )
                    Spacer(Modifier.height(10.dp))
                }
                // The \/ arrow: how this download is divided and how every part is doing.
                // (only when the download really is divided into parts; otherwise nothing is shown)
                if (!done && hasParts(d)) {
                    Box(Modifier.fillMaxWidth().padding(horizontal = 14.dp)) {
                        PartsBlock(d, mainColor)
                    }
                    Spacer(Modifier.height(14.dp))
                }
                val shaHash = d.verifiedSha256
                val shaMatch = d.shaVerified

                if (done && shaHash != null && shaMatch != null) {
                    val hash = shaHash
                    Row(
                        Modifier
                            .fillMaxWidth()
                            .padding(start = 14.dp, end = 14.dp, bottom = 10.dp)
                            .clip(RoundedCornerShape(12.dp))
                            .background(TextPrimary.copy(alpha = 0.06f), RoundedCornerShape(12.dp))
                            .padding(horizontal = 10.dp, vertical = 8.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(8.dp)
                    ) {
                        Column(Modifier.weight(1f)) {
                            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                                Text("SHA-256", color = TextSecondary, fontSize = 11.sp, fontWeight = FontWeight.SemiBold)
                                Text(
                                    if (shaMatch) "Match ✓" else "Mismatch ✗",
                                    color = if (shaMatch) Good else BadText,
                                    fontSize = 11.sp,
                                    fontWeight = FontWeight.Bold
                                )
                            }
                            Text(hash, color = TextPrimary, fontSize = 11.sp, maxLines = 2, overflow = TextOverflow.Ellipsis)
                        }
                        DlChip(AppleIcons.ContentCopy, "Copy", TextPrimary) { s.copy(hash) }
                    }
                }
                Row(
                    Modifier
                        .fillMaxWidth()
                        .excludeFromParentSwipe()
                        .horizontalScroll(rememberScrollState())
                        .padding(start = 14.dp, end = 14.dp, top = 4.dp, bottom = 14.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    if (isDownloading && d.eta > 0) {
                        Text(etaMinutes(d.eta), color = TextTertiary, fontSize = 13.sp, style = Tnum, maxLines = 1)
                    }
                    DlChip(AppleIcons.ContentCopy, "Copy link", TextPrimary) { s.copy(d.url) }
                    if (done) {
                        if (MediaTools.isVideoFile(d.file) && d.file.exists()) {
                            val hideScope = rememberCoroutineScope()
                            DlChip(AppleIcons.Lock, "Hide & lock", LocalGlassStyle.current.accent) {
                                hideScope.launch {
                                    val ok = VideoVault.hideDownload(ctx, s.downloads, d)
                                    if (ok) {
                                        Haptics.fire(null, Hx.SUCCESS)
                                        s.notify("Video hidden · Long-pull in Aurex Player to unlock")
                                    } else {
                                        Haptics.fire(null, Hx.ERROR)
                                        s.notify("Could not hide video")
                                    }
                                }
                            }
                        }
                        if (DownloadManager.isApk(d)) {
                            DlChip(AppleIcons.Installer, "Install", LocalGlassStyle.current.accent) { DownloadManager.open(ctx, d) }
                        } else {
                            DlChip(AppleIcons.OpenInBrowser, "Open with", TextPrimary) { DownloadManager.openExternal(ctx, d) }
                        }
                        DlChip(AppleIcons.Share, "Share", TextPrimary) { DownloadManager.share(ctx, d) }
                        DlChip(AppleIcons.FolderZip, "Folder", TextPrimary) {
                            if (!DownloadTools.openDownloadsFolder(ctx)) s.notify("Open Files → Downloads/AurexBrowser")
                        }
                    }
                    DlChip(AppleIcons.Delete, if (s.deleteLocalFiles) "Delete" else "Remove", Bad) { s.downloads.deleteWithFile(d, s.deleteLocalFiles) }
                }
            }
        }
    }
}

/**
 * One place to save the video or audio of the page that is open, for any site the internal
 * engine understands. Replaces hunting for raw stream links on YouTube / Instagram / etc.
 */
@Composable
internal fun UniversalDownloadCard(s: BrowserState, tab: Tab?) {
    val pageUrl = tab?.url.orEmpty()
    val clipboard = androidx.compose.ui.platform.LocalClipboardManager.current
    // Starts as the open page; can be replaced by any pasted link (any website).
    var typed by remember(pageUrl) { mutableStateOf(pageUrl) }
    val target = typed.trim()
    val ok = YtDlpEngine.canTry(target)
    val accent = LocalGlassStyle.current.accent
    Column(
        Modifier
            .fillMaxWidth()
            .padding(bottom = 8.dp)
            .liquidGlass(CardShape, 1.0f, reactive = true)
            .padding(12.dp)
    ) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Box(
                Modifier.size(38.dp).glassTile(CircleShape, 0.14f, accent),
                contentAlignment = Alignment.Center
            ) {
                Icon(AppleIcons.Download, null, tint = accent, modifier = Modifier.size(20.dp))
            }
            Spacer(Modifier.width(10.dp))
            Column(Modifier.weight(1f)) {
                Text("Download video or audio", color = TextPrimary, fontSize = 12.sp, fontWeight = FontWeight.SemiBold)
                Text(
                    "Paste a link or use the open page · YouTube, Instagram, X, TikTok and 1000+ more",
                    color = TextTertiary, fontSize = 9.5.sp
                )
            }
        }
        Spacer(Modifier.height(10.dp))
        Row(
            Modifier.fillMaxWidth().glassTile(SmallShape, 0.06f).padding(horizontal = 11.dp, vertical = 9.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            Box(Modifier.weight(1f)) {
                if (typed.isEmpty()) {
                    Text("Paste any video or page link", color = TextTertiary, fontSize = 11.sp)
                }
                androidx.compose.foundation.text.BasicTextField(
                    value = typed,
                    onValueChange = { typed = it },
                    singleLine = true,
                    textStyle = androidx.compose.ui.text.TextStyle(color = TextPrimary, fontSize = 11.sp),
                    cursorBrush = androidx.compose.ui.graphics.SolidColor(accent),
                    modifier = Modifier.fillMaxWidth()
                )
            }
            Spacer(Modifier.width(8.dp))
            Text(
                "Paste", color = accent, fontSize = 11.sp, fontWeight = FontWeight.Bold,
                modifier = Modifier.clickableHaptic {
                    clipboard.getText()?.text?.trim()?.takeIf { it.isNotEmpty() }?.let { typed = it }
                }
            )
        }
        Spacer(Modifier.height(10.dp))
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            listOf(YtQuality.BEST, YtQuality.P1080, YtQuality.P720, YtQuality.P480).forEach { q ->
                GlassPillButton(
                    q.label, { s.downloadUniversal(target, q) },
                    icon = if (q == YtQuality.BEST) AppleIcons.Movie else null,
                    accent = q == YtQuality.BEST, enabled = ok
                )
            }
        }
        Spacer(Modifier.height(8.dp))
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            listOf(YtQuality.MP3, YtQuality.M4A).forEach { q ->
                GlassPillButton(
                    q.label, { s.downloadUniversal(target, q) },
                    icon = AppleIcons.MusicNote, enabled = ok
                )
            }
        }
    }
}

fun launchPlayer(
    ctx: android.content.Context,
    tab: Tab?,
    url: String,
    accent: Int? = null,
    audioUrl: String? = null,
    /** > 0: start at this stream height (quality picked in the in-app player); the page is resolved for it. */
    height: Int = 0,
    /** true: open the player in landscape when the page video is landscape (quality switch must not drop into portrait). */
    keepLandscape: Boolean = false,
    /** Runs on the main thread right after the player activity was started (not before: the caller's UI stays until then). */
    onStarted: (() -> Unit)? = null
) {
    // YouTube changes videos without a page load, so the tab's stored address can be the home page.
    // Ask the page which video is playing: the player needs that watch link to resolve the stream
    // (a raw googlevideo link alone is "not a playable video file").
    VideoPage.resolve(tab) { page, title ->
        val cdn = url.startsWith("blob:") ||
            runCatching { android.net.Uri.parse(url).host.orEmpty().endsWith("googlevideo.com") }.getOrDefault(false)
        if (cdn && YtDlpEngine.isYoutubeUrl(page) && !YtDlpEngine.isItemUrl(page)) {
            android.widget.Toast.makeText(
                ctx, AppLang.translate("Couldn't tell which video is playing. Open the video page and try again."),
                android.widget.Toast.LENGTH_SHORT
            ).show()
            return@resolve
        }
        val pageUrl = page.ifBlank { tab?.url.orEmpty() }
        // Take over from the page video: read its position (and, for a quality switch, the picture it shows right now, so
        // the full player opens ON that picture instead of on black) and start the player there.
        val hiRes = MediaTools.plainHeight(height) >= 1440
        // A quality picked in the in-app player (keepLandscape): the full player is opaque and sits on top of the page, so a
        // page that kept playing under it was invisible - the player showed a frozen picture (no spinner), a time that did
        // not move and a play button, with the page's sound running underneath; then the picture jumped ahead when the new
        // stream arrived (and, after a slow 4K start, a second seek / stall). So the page is paused RIGHT NOW, on the exact
        // frame (position, picture and pause are taken in one step), and the new quality continues from that very second
        // with a spinner on top (see PlayerActivity "qualitySwitch"): no seek, no jump.
        // Any other start of the full player (plain "open in player") keeps the page playing until the player has data.
        PlayerSync.capture(tab, keep = !keepLandscape, frame = keepLandscape) { sync ->
        PlayerSync.setBridge(sync?.frame)
        // Where the in-app player's picture sits on screen: the full player starts its picture exactly there.
        val srcCy = tab?.web?.let { w ->
            if (!keepLandscape || w.height <= 0) -1f
            else { val loc = IntArray(2); w.getLocationOnScreen(loc); loc[1] + w.height / 2f }
        } ?: -1f
        val isConfirmedHls = tab != null && (url in tab.hlsUrls || url in tab.hlsMasterUrls)
        val mergedCookie = if (tab?.incognito == true) null else {
            siteCookie(url)?.takeIf { it.isNotBlank() } ?: siteCookie(pageUrl)
        }
        val intent = Intent(ctx, PlayerActivity::class.java)
            .putExtra("url", url)
            .putExtra("audioUrl", audioUrl)
            .putExtra("title", title.ifBlank { tab?.title ?: hostOf(url) })
            .putExtra("referer", tab?.mediaRef?.get(url) ?: pageUrl)   // the embed player's address when the link came from one
            .putExtra("pageUrl", pageUrl)
            .putExtra("ua", tab?.web?.settings?.userAgentString)
            .putExtra("cookie", mergedCookie)
            .putExtra("forceHls", isConfirmedHls || mediaKind(url) == "HLS")
            .putExtra("incognito", tab?.incognito == true)
        val tabSubs = tab?.let { t -> synchronized(t.subUrls) { ArrayList(t.subUrls.keys) } }.orEmpty()
        if (tabSubs.isNotEmpty()) intent.putStringArrayListExtra("subUrls", ArrayList(tabSubs))
        if (accent != null) intent.putExtra("accent", accent)
        if (height > 0) intent.putExtra("height", height)
        // A quality switch made from the in-app player keeps the screen EXACTLY as it is now: a landscape screen stays
        // landscape (never drops into portrait first), a portrait screen stays portrait. The video's own shape must not
        // decide this: a landscape (16:9) video playing in a portrait screen used to flip the phone sideways the moment
        // 4K / 2K was picked.
        val screenLandscape = ctx.resources.configuration.orientation == android.content.res.Configuration.ORIENTATION_LANDSCAPE
        if (keepLandscape) {
            intent.putExtra("keepOrient", true).putExtra("landscape", screenLandscape)
                // the buffer screen (dimmed last picture + spinner) is up from the player's very first frame
                .putExtra("qualitySwitch", true)
        }
        if (srcCy >= 0f) intent.putExtra("srcCenterY", srcCy)
        if (sync != null) {
            intent.putExtra("sync", true).putExtra("syncLive", sync.live)
                // Plain "open in player": the page keeps playing (sound continues) until the player has a picture, then it
                // hands over. A quality switch never does this: the page is already paused (see above).
                .putExtra("handoff", !keepLandscape && sync.playing && !sync.live && sync.ms >= 0)
            if (sync.ms >= 0) intent.putExtra("startMs", sync.ms)
            // the length the page video reports: the progress bar is right from the first frame, not after the lookup
            if (sync.durMs > 0) intent.putExtra("durMs", sync.durMs)
        }
        // A quality switch was paused by the capture above. Anything else that is not handing over (page paused / live /
        // 1440p+) is frozen where it is now, as before.
        if (!keepLandscape && hiRes && !(sync != null && sync.playing && !sync.live && sync.ms >= 0)) PlayerSync.take { }
        // no slide animation: the full player must appear in place of the in-app one, not open 'again' on top of it
        val started = runCatching {
            ctx.startActivity(intent, android.app.ActivityOptions.makeCustomAnimation(ctx, 0, 0).toBundle())
        }.isSuccess
        // Player did not open: the page video was never paused, nothing to give back.
        if (!started) { PlayerSync.clearBridge(); PlayerSync.release(-1L, sync?.playing == true, false) }
        else onStarted?.invoke()
        }
    }
}

// ── History Multi-Select & Time-Range Clear UI ───────────────────────────────

@Composable
private fun HistorySelectableRow(
    index: Int,
    count: Int,
    entry: HistoryEntry,
    selecting: Boolean,
    selected: Boolean,
    accent: Color,
    onTap: () -> Unit,
    onRemove: () -> Unit
) {
    @Suppress("UNUSED_EXPRESSION")
    index
    @Suppress("UNUSED_EXPRESSION")
    count
    val shape = VerticalCardShape
    val liquidScroll = LocalLiquidScroll.current
    val dark = LocalPalette.current.dark
    Column(
        Modifier
            .fillMaxWidth()
            .then(
                if (liquidScroll != null) Modifier.liquidScrollCard(liquidScroll, edgeScale = 0.020f, edgeTilt = 1.5f)
                else Modifier
            )
            .groupedSurface(shape, reactive = false)
            .selectableCardHighlight(selected = selected, accent = accent)
    ) {
        Row(
            Modifier
                .fillMaxWidth()
                .tapOrHold(
                    onTap = onTap,
                    onHold = {},
                    holdEnabled = false,
                    tapKind = if (selecting) (if (selected) Hx.TOGGLE_OFF else Hx.TOGGLE_ON) else Hx.TAP
                )
                .padding(start = 14.dp, end = 10.dp, top = 10.dp, bottom = 10.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            SelectableDotSlot(selecting = selecting, selected = selected, accent = accent, endSpace = 12.dp)
            SiteBadge(hostOf(entry.url), 34.dp)
            Spacer(Modifier.width(12.dp))
            Column(Modifier.weight(1f)) {
                Text(
                    entry.title.ifBlank { hostOf(entry.url) },
                    color = TextPrimary, fontSize = 16.5.sp, letterSpacing = (-0.35).sp,
                    maxLines = 1, overflow = TextOverflow.Ellipsis
                )
                Row {
                    Text(
                        hostOf(entry.url), color = TextSecondary, fontSize = 12.5.sp,
                        modifier = Modifier.weight(1f), maxLines = 1, overflow = TextOverflow.Ellipsis
                    )
                    Spacer(Modifier.width(8.dp))
                    Text(timeAgo(entry.time), color = TextTertiary, fontSize = 12.5.sp)
                }
            }
            if (!selecting) {
                GlassIconButton(
                    AppleIcons.Close, "Remove",
                    onClick = onRemove,
                    size = 32.dp, iconSize = 15.dp, filled = false
                )
            }
        }
    }
}

@Composable
private fun HistoryClearRangeRow(
    label: String,
    count: Int,
    destructive: Boolean,
    onClick: () -> Unit
) {
    val style = LocalGlassStyle.current
    Row(
        Modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(13.dp))
            .clickableHaptic(onClick = onClick)
            .padding(horizontal = 10.dp, vertical = 9.dp),
        verticalAlignment = Alignment.CenterVertically
    ) {
        Icon(
            if (destructive) AppleIcons.DeleteSweep else AppleIcons.History,
            null,
            tint = if (destructive) Bad else style.accent,
            modifier = Modifier.size(18.dp)
        )
        Spacer(Modifier.width(10.dp))
        Text(
            label,
            color = if (destructive) BadText else TextPrimary,
            fontSize = 13.5.sp,
            fontWeight = if (destructive) FontWeight.SemiBold else FontWeight.Medium,
            modifier = Modifier.weight(1f),
            maxLines = 1
        )
        Text(
            count.toString(),
            color = if (destructive) BadText.copy(alpha = 0.85f) else TextSecondary,
            fontSize = 12.sp,
            fontWeight = FontWeight.SemiBold
        )
    }
}
