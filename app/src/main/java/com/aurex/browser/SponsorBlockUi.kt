package com.aurex.browser

import android.net.Uri
import androidx.activity.compose.BackHandler
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.spring
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.verticalScroll
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.platform.LocalClipboardManager
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp

/**
 * Dedicated SponsorBlock Settings page (Page 18 in SettingsPage):
 *  - Master ON/OFF toggle + live skipped-segments & time-saved stats card
 *  - All 8 official categories with color dots & 1-tap action cycling (Auto-skip / Manual / Seekbar / Off)
 *  - Behavior switches (Skip toast, Seekbar markers, Skip once, Skip Shorts, Min duration)
 *  - YouTube Channel Whitelist (add/remove @handles or channel names)
 *  - Full JSON Import / Export (Save .json file, Load .json file, Copy JSON, Paste JSON)
 *  - Custom API Server URL, Cache Clear, and Reset to Defaults
 */
@Composable
internal fun SponsorBlockSettings(s: BrowserState) {
    val ctx = LocalContext.current
    val view = LocalView.current
    val clipboard = LocalClipboardManager.current
    val style = LocalGlassStyle.current

    val ver = SponsorBlock.version
    val cfg = remember(ver) { SponsorBlock.config(ctx) }

    var showAddChannel by remember { mutableStateOf(false) }
    var showImportPaste by remember { mutableStateOf(false) }
    var showServerDialog by remember { mutableStateOf(false) }
    var confirmReset by remember { mutableStateOf(false) }

    val exportLauncher = rememberLauncherForActivityResult(
        ActivityResultContracts.CreateDocument("application/json")
    ) { uri: Uri? ->
        if (uri == null) return@rememberLauncherForActivityResult
        val ok = runCatching {
            ctx.contentResolver.openOutputStream(uri)?.use { out ->
                out.write(SponsorBlock.exportJson(ctx).toByteArray(Charsets.UTF_8))
            }
            true
        }.getOrDefault(false)
        s.notify(if (ok) "SponsorBlock settings exported" else "Could not export settings")
    }

    val importLauncher = rememberLauncherForActivityResult(
        ActivityResultContracts.OpenDocument()
    ) { uri: Uri? ->
        if (uri == null) return@rememberLauncherForActivityResult
        val text = runCatching {
            ctx.contentResolver.openInputStream(uri)?.bufferedReader(Charsets.UTF_8)?.use { it.readText() }
        }.getOrNull()
        if (text != null && SponsorBlock.importJson(ctx, text)) {
            s.syncSponsorBlockFromConfig()
            s.notify("SponsorBlock settings imported")
        } else {
            s.notify("Invalid SponsorBlock JSON file")
        }
    }

    val liquidScroll = rememberGlassScrollState()
    val scroll = rememberScrollState()
    RegisterScrollStateForScrollCapture(scroll)
    val scrolled = scroll.value > 0

    Box(Modifier.fillMaxSize()) {
        Column(
            Modifier
                .fillMaxSize()
                .liquidOverscrollJelly()
                .liquidScrollTrack(liquidScroll)
                .verticalScroll(scroll)
                .padding(horizontal = 16.dp)
                .padding(top = 6.dp, bottom = 108.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp)
        ) {
            // 1. Live Stats Banner (Segments skipped + Time saved)
            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                SbStatCard(
                    title = "Segments skipped",
                    value = cfg.skippedCount.toString(),
                    color = Color(0xFF34C759),
                    modifier = Modifier.weight(1f)
                )
                SbStatCard(
                    title = "Time saved",
                    value = SponsorBlock.formatTimeSaved(cfg.timeSavedSec),
                    color = style.accent,
                    modifier = Modifier.weight(1f)
                )
            }

            // 2. Master Toggle Card
            Column(
                Modifier
                    .fillMaxWidth()
                    .groupedSurface(CardShape, reactive = true)
            ) {
                Row(
                    Modifier
                        .fillMaxWidth()
                        .clickableHaptic(kind = if (cfg.enabled) Hx.TOGGLE_OFF else Hx.TOGGLE_ON) {
                            s.updateSponsorBlock(!cfg.enabled)
                        }
                        .padding(horizontal = 16.dp, vertical = 12.dp),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Column(Modifier.weight(1f)) {
                        Text(
                            "Enable SponsorBlock",
                            color = TextPrimary,
                            fontSize = 16.sp,
                            fontWeight = FontWeight.SemiBold,
                            letterSpacing = (-0.3).sp
                        )
                        Text(
                            if (cfg.enabled) "Active · ${cfg.activeCount()} categories enabled" else "Disabled on YouTube & Player",
                            color = TextSecondary,
                            fontSize = 12.5.sp
                        )
                    }
                    Spacer(Modifier.width(12.dp))
                    GlassToggle(cfg.enabled)
                }
            }

            // 3. All 8 Official Categories (tap any row to cycle Auto-skip -> Manual skip -> Seekbar only -> Off)
            SbSectionHeader("CATEGORIES · TAP TO CHANGE ACTION")
            Column(
                Modifier
                    .fillMaxWidth()
                    .groupedSurface(CardShape, reactive = true)
                    .graphicsLayer { alpha = if (cfg.enabled) 1f else 0.55f }
            ) {
                SbCategory.values().forEachIndexed { idx, cat ->
                    val act = cfg.actionOf(cat)
                    val dotColor = Color(cat.colorArgb)
                    val badgeBg = when (act) {
                        SbAction.SKIP -> dotColor.copy(alpha = 0.22f)
                        SbAction.MANUAL -> style.accent.copy(alpha = 0.20f)
                        SbAction.SHOW -> TextPrimary.copy(alpha = 0.10f)
                        SbAction.OFF -> Color.Transparent
                    }
                    val badgeInk = when (act) {
                        SbAction.SKIP -> dotColor
                        SbAction.MANUAL -> style.accent
                        SbAction.SHOW -> TextSecondary
                        SbAction.OFF -> TextTertiary
                    }
                    Row(
                        Modifier
                            .fillMaxWidth()
                            .clickableHaptic(kind = Hx.TICK) {
                                SponsorBlock.updateConfig(ctx, clearSegCache = true) { c ->
                                    val m = LinkedHashMap(c.actions)
                                    m[cat.id] = act.next()
                                    c.copy(actions = m)
                                }
                                s.refreshSponsorBlockOnOpenTabs()
                            }
                            .padding(horizontal = 14.dp, vertical = 11.dp),
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Box(
                            Modifier
                                .size(11.dp)
                                .clip(CircleShape)
                                .background(dotColor, CircleShape)
                                .border(0.7.dp, Color.White.copy(alpha = 0.35f), CircleShape)
                        )
                        Spacer(Modifier.width(12.dp))
                        Column(Modifier.weight(1f)) {
                            Text(
                                cat.title,
                                color = TextPrimary,
                                fontSize = 15.sp,
                                fontWeight = FontWeight.Medium,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis
                            )
                            Text(
                                cat.desc,
                                color = TextTertiary,
                                fontSize = 11.5.sp,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis
                            )
                        }
                        Spacer(Modifier.width(8.dp))
                        Box(
                            Modifier
                                .clip(Capsule)
                                .background(badgeBg, Capsule)
                                .border(
                                    0.7.dp,
                                    if (act == SbAction.OFF) Separator else badgeInk.copy(alpha = 0.35f),
                                    Capsule
                                )
                                .padding(horizontal = 9.dp, vertical = 4.dp)
                        ) {
                            Text(
                                act.label,
                                color = badgeInk,
                                fontSize = 11.5.sp,
                                fontWeight = FontWeight.SemiBold,
                                maxLines = 1
                            )
                        }
                    }
                    if (idx < SbCategory.values().lastIndex) {
                        Box(Modifier.padding(start = 37.dp).fillMaxWidth().height(0.5.dp).background(Separator))
                    }
                }
            }

            // 4. Behavior Settings
            SbSectionHeader("BEHAVIOR")
            Column(
                Modifier
                    .fillMaxWidth()
                    .groupedSurface(CardShape, reactive = true)
            ) {
                SbSwitchRow(
                    title = "Show skip toast",
                    sub = "Notify when a segment is skipped",
                    checked = cfg.showToast
                ) { on ->
                    SponsorBlock.updateConfig(ctx) { it.copy(showToast = on) }
                    s.refreshSponsorBlockOnOpenTabs()
                }
                SbDivider()
                SbSwitchRow(
                    title = "Seekbar segment markers",
                    sub = "Highlight colored segments on video timeline",
                    checked = cfg.showSeekbar
                ) { on ->
                    SponsorBlock.updateConfig(ctx) { it.copy(showSeekbar = on) }
                    s.refreshSponsorBlockOnOpenTabs()
                }
                SbDivider()
                SbSwitchRow(
                    title = "Skip once per video",
                    sub = "Allow rewinding back into skipped segments",
                    checked = cfg.skipOnce
                ) { on ->
                    SponsorBlock.updateConfig(ctx) { it.copy(skipOnce = on) }
                    s.refreshSponsorBlockOnOpenTabs()
                }
                SbDivider()
                SbSwitchRow(
                    title = "Skip on YouTube Shorts",
                    sub = "Apply SponsorBlock on /shorts/ videos",
                    checked = cfg.skipShorts
                ) { on ->
                    SponsorBlock.updateConfig(ctx) { it.copy(skipShorts = on) }
                    s.refreshSponsorBlockOnOpenTabs()
                }
                SbDivider()
                val minLabel = if (cfg.minDurationSec <= 0f) "Off" else "${cfg.minDurationSec.toInt()}s"
                SbActionRow(
                    title = "Minimum segment duration",
                    sub = "Ignore segments shorter than this",
                    value = minLabel
                ) {
                    val opts = SponsorBlock.MIN_DURATION_OPTIONS
                    val curIdx = opts.indexOfFirst { kotlin.math.abs(it - cfg.minDurationSec) < 0.1f }.coerceAtLeast(0)
                    val nextVal = opts[(curIdx + 1) % opts.size]
                    SponsorBlock.updateConfig(ctx, clearSegCache = true) { it.copy(minDurationSec = nextVal) }
                    s.refreshSponsorBlockOnOpenTabs()
                }
            }

            // 5. Channel Whitelist
            SbSectionHeader("CHANNEL WHITELIST")
            Column(
                Modifier
                    .fillMaxWidth()
                    .groupedSurface(CardShape, reactive = true)
            ) {
                SbActionRow(
                    title = "Add whitelisted channel",
                    sub = "Never skip sponsors on favorite creators",
                    value = "+ Add",
                    accentValue = true
                ) { showAddChannel = true }
                cfg.whitelist.forEach { ch ->
                    SbDivider()
                    Row(
                        Modifier
                            .fillMaxWidth()
                            .padding(horizontal = 16.dp, vertical = 10.dp),
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Text(
                            ch,
                            color = TextPrimary,
                            fontSize = 14.5.sp,
                            fontWeight = FontWeight.Medium,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                            modifier = Modifier.weight(1f)
                        )
                        GlassIconButton(
                            AppleIcons.Close, "Remove channel",
                            onClick = {
                                SponsorBlock.updateConfig(ctx) { c ->
                                    c.copy(whitelist = c.whitelist.filterNot { it.equals(ch, true) })
                                }
                                s.refreshSponsorBlockOnOpenTabs()
                            },
                            size = 28.dp, iconSize = 14.dp, filled = false
                        )
                    }
                }
            }

            // 6. Import / Export Settings (File + Clipboard JSON)
            SbSectionHeader("IMPORT / EXPORT")
            Column(
                Modifier
                    .fillMaxWidth()
                    .groupedSurface(CardShape, reactive = true)
            ) {
                SbActionRow(
                    title = "Export settings to file",
                    sub = "Save aurex-sponsorblock.json backup",
                    value = ".json",
                    accentValue = true
                ) {
                    runCatching { exportLauncher.launch("aurex-sponsorblock.json") }
                        .onFailure { s.notify("File picker unavailable") }
                }
                SbDivider()
                SbActionRow(
                    title = "Import settings from file",
                    sub = "Supports Aurex, ReVanced & SponsorBlock JSON",
                    value = "Open"
                ) {
                    runCatching { importLauncher.launch(arrayOf("application/json", "text/plain", "*/*")) }
                        .onFailure { s.notify("File picker unavailable") }
                }
                SbDivider()
                SbActionRow(
                    title = "Copy settings JSON",
                    sub = "Copy full configuration to clipboard",
                    value = "Copy"
                ) {
                    s.copy(SponsorBlock.exportJson(ctx))
                }
                SbDivider()
                SbActionRow(
                    title = "Paste & import JSON",
                    sub = "Restore configuration from clipboard text",
                    value = "Paste"
                ) { showImportPaste = true }
            }

            // 7. Advanced & Maintenance
            SbSectionHeader("ADVANCED")
            Column(
                Modifier
                    .fillMaxWidth()
                    .groupedSurface(CardShape, reactive = true)
            ) {
                val hostLabel = hostOf(cfg.apiServer).ifBlank { cfg.apiServer }
                SbActionRow(
                    title = "API server",
                    sub = "SHA-256 hash prefix lookup (private)",
                    value = hostLabel
                ) { showServerDialog = true }
                SbDivider()
                SbActionRow(
                    title = "Clear segment cache",
                    sub = "Fetch freshly submitted segments immediately",
                    value = "Clear"
                ) {
                    SponsorBlock.clearCache()
                    s.refreshSponsorBlockOnOpenTabs()
                    s.notify("SponsorBlock cache cleared")
                }
                if (cfg.skippedCount > 0 || cfg.timeSavedSec > 0.0) {
                    SbDivider()
                    SbActionRow(
                        title = "Reset skip statistics",
                        sub = "Zero out skipped segments & saved time",
                        destructive = true
                    ) {
                        SponsorBlock.resetStats(ctx)
                        s.notify("SponsorBlock stats reset")
                    }
                }
                SbDivider()
                SbActionRow(
                    title = "Reset SponsorBlock defaults",
                    sub = "Restore default categories, behavior & server",
                    destructive = true
                ) { confirmReset = true }
            }

            Text(
                "Uses SponsorBlock's SHA-256 4-character hash prefix API so your watched video IDs are never sent in plain text.",
                color = TextTertiary,
                fontSize = 12.sp,
                lineHeight = 16.sp,
                modifier = Modifier.padding(horizontal = 12.dp, vertical = 2.dp)
            )
        }

        ScrollEdgeBlur(
            isTop = true,
            active = scrolled,
            height = 28.dp,
            strength = 0.80f,
            modifier = Modifier.align(Alignment.TopCenter)
        )

        // Dialogs
        if (showAddChannel) {
            SbTextInputDialog(
                title = "Whitelist channel",
                subtitle = "Enter a YouTube @handle or channel name.",
                placeholder = "@veritasium or Channel Name",
                initial = "",
                confirmLabel = "Add",
                onConfirm = { raw ->
                    val clean = SponsorBlock.normalizeChannel(raw)
                    if (clean.isNotEmpty()) {
                        SponsorBlock.updateConfig(ctx) { c ->
                            if (c.whitelist.any { it.equals(clean, true) }) c
                            else c.copy(whitelist = c.whitelist + clean)
                        }
                        s.refreshSponsorBlockOnOpenTabs()
                        s.notify("Whitelisted $clean")
                    }
                    showAddChannel = false
                },
                onDismiss = { showAddChannel = false }
            )
        }

        if (showImportPaste) {
            SbTextInputDialog(
                title = "Import SponsorBlock JSON",
                subtitle = "Paste Aurex, ReVanced or official SponsorBlock JSON.",
                placeholder = "{ \"enabled\": true, \"categories\": { ... } }",
                initial = "",
                confirmLabel = "Import",
                multiline = true,
                extraLabel = "Paste",
                onExtra = { clipboard.getText()?.text.orEmpty() },
                onConfirm = { raw ->
                    if (SponsorBlock.importJson(ctx, raw)) {
                        s.syncSponsorBlockFromConfig()
                        s.notify("SponsorBlock settings imported")
                        showImportPaste = false
                    } else {
                        Haptics.fire(view, Hx.WARN)
                        s.notify("Invalid SponsorBlock JSON")
                    }
                },
                onDismiss = { showImportPaste = false }
            )
        }

        if (showServerDialog) {
            SbTextInputDialog(
                title = "SponsorBlock API server",
                subtitle = "Default: ${SponsorBlock.DEFAULT_SERVER}",
                placeholder = SponsorBlock.DEFAULT_SERVER,
                initial = cfg.apiServer,
                confirmLabel = "Save",
                extraLabel = "Default",
                onExtra = { SponsorBlock.DEFAULT_SERVER },
                onConfirm = { raw ->
                    val normalized = SponsorBlock.normalizeServerUrl(raw)
                    SponsorBlock.updateConfig(ctx, clearSegCache = true) { it.copy(apiServer = normalized) }
                    s.refreshSponsorBlockOnOpenTabs()
                    s.notify("API server updated")
                    showServerDialog = false
                },
                onDismiss = { showServerDialog = false }
            )
        }

        if (confirmReset) {
            GlassConfirmDialog(
                "Reset SponsorBlock?",
                "All categories, behavior toggles, whitelist and server will return to defaults.",
                "Reset",
                destructive = true,
                onConfirm = {
                    confirmReset = false
                    SponsorBlock.resetConfig(ctx, keepStats = false)
                    s.syncSponsorBlockFromConfig()
                    s.notify("SponsorBlock reset to defaults")
                },
                onDismiss = { confirmReset = false }
            )
        }
    }
}

@Composable
private fun SbSectionHeader(label: String) {
    Text(
        label,
        color = TextSecondary,
        fontSize = 12.sp,
        fontWeight = FontWeight.Medium,
        letterSpacing = 0.3.sp,
        modifier = Modifier.padding(start = 16.dp, top = 2.dp)
    )
}

@Composable
private fun SbDivider() {
    Box(Modifier.padding(start = 16.dp).fillMaxWidth().height(0.5.dp).background(Separator))
}

@Composable
private fun SbStatCard(title: String, value: String, color: Color, modifier: Modifier = Modifier) {
    Column(
        modifier
            .groupedSurface(CardShape, reactive = false)
            .padding(14.dp)
    ) {
        Text(value, color = color, fontSize = 22.sp, fontWeight = FontWeight.Bold, maxLines = 1)
        Spacer(Modifier.height(2.dp))
        Text(title, color = TextSecondary, fontSize = 12.sp, maxLines = 1, overflow = TextOverflow.Ellipsis)
    }
}

@Composable
private fun SbSwitchRow(title: String, sub: String, checked: Boolean, onChange: (Boolean) -> Unit) {
    Row(
        Modifier
            .fillMaxWidth()
            .clickableHaptic(kind = if (checked) Hx.TOGGLE_OFF else Hx.TOGGLE_ON) { onChange(!checked) }
            .padding(horizontal = 16.dp, vertical = 11.dp),
        verticalAlignment = Alignment.CenterVertically
    ) {
        Column(Modifier.weight(1f)) {
            Text(title, color = TextPrimary, fontSize = 15.5.sp, letterSpacing = (-0.25).sp, maxLines = 1, overflow = TextOverflow.Ellipsis)
            Text(sub, color = TextSecondary, fontSize = 12.sp, maxLines = 1, overflow = TextOverflow.Ellipsis)
        }
        Spacer(Modifier.width(12.dp))
        GlassToggle(checked)
    }
}

@Composable
private fun SbActionRow(
    title: String,
    sub: String? = null,
    value: String? = null,
    accentValue: Boolean = false,
    destructive: Boolean = false,
    onClick: () -> Unit
) {
    val style = LocalGlassStyle.current
    Row(
        Modifier
            .fillMaxWidth()
            .clickableHaptic(kind = if (destructive) Hx.WARN else Hx.TAP, onClick = onClick)
            .padding(horizontal = 16.dp, vertical = 11.dp),
        verticalAlignment = Alignment.CenterVertically
    ) {
        Column(Modifier.weight(1f)) {
            Text(
                title,
                color = if (destructive) BadText else TextPrimary,
                fontSize = 15.5.sp,
                letterSpacing = (-0.25).sp,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis
            )
            if (sub != null) {
                Text(sub, color = TextSecondary, fontSize = 12.sp, maxLines = 1, overflow = TextOverflow.Ellipsis)
            }
        }
        if (value != null) {
            Spacer(Modifier.width(10.dp))
            Text(
                value,
                color = if (accentValue) style.accent else TextSecondary,
                fontSize = 14.sp,
                fontWeight = if (accentValue) FontWeight.SemiBold else FontWeight.Medium,
                maxLines = 1
            )
        }
    }
}

@Composable
private fun SbTextInputDialog(
    title: String,
    subtitle: String,
    placeholder: String,
    initial: String,
    confirmLabel: String,
    multiline: Boolean = false,
    extraLabel: String? = null,
    onExtra: (() -> String)? = null,
    onConfirm: (String) -> Unit,
    onDismiss: () -> Unit
) {
    val style = LocalGlassStyle.current
    val view = LocalView.current
    var text by remember(initial) { mutableStateOf(initial) }

    DisposableEffect(Unit) {
        Haptics.fire(view, Hx.WINDOW_OPEN)
        onDispose { Haptics.fire(view, Hx.WINDOW_CLOSE) }
    }
    BackHandler(enabled = true) { onDismiss() }
    GlassLiveWindowLease(active = true)

    val enter = remember { Animatable(0f) }
    LaunchedEffect(Unit) { enter.animateTo(1f, spring(dampingRatio = 0.78f, stiffness = 560f)) }
    val scrimColor = scrim(0.46f)

    Box(
        Modifier
            .fillMaxSize()
            .drawBehind { drawRect(scrimColor.copy(alpha = scrimColor.alpha * enter.value.coerceIn(0f, 1f))) }
            .clickable(remember { MutableInteractionSource() }, null, onClick = onDismiss),
        contentAlignment = Alignment.Center
    ) {
        Column(
            Modifier
                .statusBarsPadding()
                .navigationBarsPadding()
                .padding(horizontal = 20.dp)
                .widthIn(max = 368.dp)
                .graphicsLayer {
                    val p = enter.value.coerceIn(0f, 1f)
                    alpha = p
                    val sc = 0.92f + 0.08f * p
                    scaleX = sc; scaleY = sc
                }
                .liquidGlass(CardShape, 1.24f, 0.06f, reactive = false, blurProgress = { 1f })
                .clickable(remember { MutableInteractionSource() }, null) {}
                .padding(16.dp),
            verticalArrangement = Arrangement.spacedBy(10.dp)
        ) {
            Text(title, color = TextPrimary, fontSize = 16.sp, fontWeight = FontWeight.Bold)
            Text(subtitle, color = TextSecondary, fontSize = 12.5.sp)
            Box(
                Modifier
                    .fillMaxWidth()
                    .then(if (multiline) Modifier.heightIn(min = 96.dp, max = 180.dp) else Modifier)
                    .glassTile(RoundedCornerShape(14.dp), 0.12f)
                    .padding(horizontal = 12.dp, vertical = 10.dp)
            ) {
                if (text.isEmpty()) {
                    Text(placeholder, color = TextTertiary, fontSize = 13.5.sp, maxLines = if (multiline) 3 else 1)
                }
                BasicTextField(
                    value = text,
                    onValueChange = { text = it },
                    singleLine = !multiline,
                    textStyle = TextStyle(color = TextPrimary, fontSize = 13.5.sp),
                    cursorBrush = SolidColor(style.accent),
                    modifier = Modifier.fillMaxWidth()
                )
            }
            Row(
                Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(8.dp, Alignment.End),
                verticalAlignment = Alignment.CenterVertically
            ) {
                if (extraLabel != null && onExtra != null) {
                    GlassPillButton(extraLabel, onClick = { text = onExtra() })
                    Spacer(Modifier.weight(1f))
                }
                GlassPillButton("Cancel", onClick = onDismiss)
                GlassPillButton(confirmLabel, onClick = { onConfirm(text) }, accent = true)
            }
        }
    }
}
