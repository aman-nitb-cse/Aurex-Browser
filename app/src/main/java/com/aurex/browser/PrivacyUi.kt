package com.aurex.browser

import android.text.format.DateUtils
import androidx.activity.compose.BackHandler
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.spring
import androidx.compose.foundation.background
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
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp

// ── Address-Bar Site Security & Certificate Sheet ────────────────────────────

@Composable
internal fun SiteSecuritySheet(
    s: BrowserState,
    tab: Tab,
    onDismiss: () -> Unit
) {
    val style = LocalGlassStyle.current
    val view = LocalView.current
    val host = hostOf(tab.url).lowercase().removePrefix("www.")
    val cert = remember(tab.url, tab.web) { extractSiteCertInfo(tab.web, tab.url) }
    // Touch reactive version so per-site toggles & permissions update instantaneously
    val ver = s.sitePrivacy.version
    val rule = remember(host, ver) { s.sitePrivacy.get(host) }
    var showCertDetails by remember { mutableStateOf(false) }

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
                .padding(horizontal = 18.dp, vertical = 16.dp)
                .widthIn(max = 376.dp)
                .heightIn(max = 620.dp)
                .graphicsLayer {
                    val p = enter.value.coerceIn(0f, 1f)
                    alpha = p
                    val sc = 0.92f + 0.08f * p
                    scaleX = sc; scaleY = sc
                }
                .liquidGlass(CardShape, 1.24f, 0.06f, reactive = false, blurProgress = { 1f })
                .clickable(remember { MutableInteractionSource() }, null) {}
                .padding(14.dp)
        ) {
            // Header: Connection security status + close
            Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                Box(
                    Modifier
                        .size(38.dp)
                        .glassTile(
                            CircleShape,
                            0.18f,
                            if (cert.isHttps || cert.isLocal) Good else Bad
                        ),
                    contentAlignment = Alignment.Center
                ) {
                    Icon(
                        if (cert.isHttps || cert.isLocal) AppleIcons.Lock else AppleIcons.ErrorOutline,
                        null,
                        tint = if (cert.isHttps || cert.isLocal) GoodText else BadText,
                        modifier = Modifier.size(19.dp)
                    )
                }
                Spacer(Modifier.width(10.dp))
                Column(Modifier.weight(1f)) {
                    Text(
                        host.ifBlank { "Current page" },
                        color = TextPrimary,
                        fontSize = 15.sp,
                        fontWeight = FontWeight.SemiBold,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis
                    )
                    Text(
                        when {
                            cert.isHttps -> "Connection is secure · ${tab.blockedOnTab} blocked"
                            cert.isLocal -> "Local page"
                            else -> "Not secure (HTTP) · ${tab.blockedOnTab} blocked"
                        },
                        color = if (cert.isHttps || cert.isLocal) GoodText else BadText,
                        fontSize = 12.sp,
                        maxLines = 1
                    )
                }
                GlassIconButton(AppleIcons.Close, "Close", onClick = onDismiss, size = 32.dp, iconSize = 15.dp, filled = false)
            }

            Spacer(Modifier.height(10.dp))
            Box(Modifier.fillMaxWidth().height(0.5.dp).background(Separator))
            Spacer(Modifier.height(8.dp))

            Column(
                Modifier
                    .fillMaxWidth()
                    .weight(1f, fill = false)
                    .verticalScroll(rememberScrollState()),
                verticalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                // Expandable Certificate Info
                Column(
                    Modifier
                        .fillMaxWidth()
                        .clip(RoundedCornerShape(16.dp))
                        .background(TextPrimary.copy(alpha = 0.05f), RoundedCornerShape(16.dp))
                        .clickableHaptic { showCertDetails = !showCertDetails }
                        .padding(horizontal = 12.dp, vertical = 10.dp)
                ) {
                    Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                        Icon(AppleIcons.Shield, null, tint = if (cert.isHttps) GoodText else BadText, modifier = Modifier.size(16.dp))
                        Spacer(Modifier.width(8.dp))
                        Text("Certificate & TLS", color = TextPrimary, fontSize = 13.5.sp, fontWeight = FontWeight.SemiBold, modifier = Modifier.weight(1f))
                        Text(
                            if (cert.isHttps) "HTTPS" else if (cert.isLocal) "Local" else "HTTP",
                            color = if (cert.isHttps) GoodText else TextSecondary,
                            fontSize = 12.sp,
                            fontWeight = FontWeight.Medium
                        )
                        Spacer(Modifier.width(4.dp))
                        Icon(
                            if (showCertDetails) AppleIcons.ChevronUp else AppleIcons.ChevronDown,
                            null, tint = TextTertiary, modifier = Modifier.size(15.dp)
                        )
                    }
                    if (showCertDetails) {
                        Spacer(Modifier.height(8.dp))
                        CertLine("Issued to", cert.issuedTo)
                        CertLine("Issued by", cert.issuedBy)
                        if (cert.validFrom.isNotEmpty()) CertLine("Valid from", cert.validFrom)
                        if (cert.validUntil.isNotEmpty()) CertLine("Expires", cert.validUntil)
                    }
                }

                if (host.isNotEmpty() && !cert.isLocal) {
                    // Per-site Protection Controls
                    Column(
                        Modifier
                            .fillMaxWidth()
                            .clip(RoundedCornerShape(16.dp))
                            .background(TextPrimary.copy(alpha = 0.05f), RoundedCornerShape(16.dp))
                            .padding(horizontal = 12.dp, vertical = 4.dp)
                    ) {
                        SiteMiniSwitch("Ad & tracker blocking", !rule.adblockOff && s.adblock) { on ->
                            s.sitePrivacy.setAdblockOff(host, !on)
                            tab.web?.reload()
                        }
                        Box(Modifier.fillMaxWidth().height(0.5.dp).background(Separator))
                        SiteMiniSwitch("Fingerprinting shield", !rule.fingerprintOff && s.fingerprintShield) { on ->
                            s.sitePrivacy.setFingerprintOff(host, !on)
                            tab.web?.reload()
                        }
                        Box(Modifier.fillMaxWidth().height(0.5.dp).background(Separator))
                        SiteMiniSwitch("Allow popups on this site", s.isSiteTrusted(host)) { on ->
                            s.setSiteTrusted(host, on)
                        }
                    }

                    // Individual Site Permissions
                    Column(
                        Modifier
                            .fillMaxWidth()
                            .clip(RoundedCornerShape(16.dp))
                            .background(TextPrimary.copy(alpha = 0.05f), RoundedCornerShape(16.dp))
                            .padding(horizontal = 12.dp, vertical = 8.dp),
                        verticalArrangement = Arrangement.spacedBy(6.dp)
                    ) {
                        Text("PERMISSIONS", color = TextSecondary, fontSize = 12.sp, fontWeight = FontWeight.Medium, letterSpacing = 0.3.sp)
                        PermKind.values().forEach { kind ->
                            val curVal = s.sitePrivacy.permissionOf(host, kind)
                            Row(
                                Modifier
                                    .fillMaxWidth()
                                    .clip(RoundedCornerShape(10.dp))
                                    .clickableHaptic {
                                        val next = (curVal + 1) % 3
                                        s.sitePrivacy.setPermission(host, kind, next)
                                    }
                                    .padding(vertical = 5.dp),
                                verticalAlignment = Alignment.CenterVertically
                            ) {
                                Text(kind.label, color = TextPrimary, fontSize = 13.5.sp, modifier = Modifier.weight(1f))
                                val badgeColor = when (curVal) {
                                    SitePerm.ALLOW -> GoodText
                                    SitePerm.BLOCK -> BadText
                                    else -> TextSecondary
                                }
                                Text(
                                    SitePerm.label(curVal),
                                    color = badgeColor,
                                    fontSize = 12.5.sp,
                                    fontWeight = FontWeight.SemiBold
                                )
                            }
                        }
                    }

                    // Safari-style Distraction Control (Hide items + Show/Manage hidden items for this website)
                    val dcVer = s.distractions.version
                    val dcCount = remember(host, tab.incognito, dcVer) {
                        s.distractions.countFor(host, tab.incognito)
                    }
                    Column(
                        Modifier
                            .fillMaxWidth()
                            .groupedSurface(CardShape, reactive = false)
                            .padding(horizontal = 12.dp, vertical = 10.dp),
                        verticalArrangement = Arrangement.spacedBy(8.dp)
                    ) {
                        Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                            Icon(AppleIcons.VisibilityOff, null, tint = style.accent, modifier = Modifier.size(16.dp))
                            Spacer(Modifier.width(8.dp))
                            Column(Modifier.weight(1f)) {
                                Text("Distraction Control", color = TextPrimary, fontSize = 13.5.sp, fontWeight = FontWeight.SemiBold)
                                Text(
                                    if (dcCount > 0) "$dcCount ${if (dcCount == 1) "item" else "items"} hidden on $host"
                                    else "Select & dissolve popups, banners or widgets",
                                    color = TextTertiary,
                                    fontSize = 11.sp,
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis
                                )
                            }
                            if (dcCount > 0) {
                                Text(
                                    "Manage",
                                    color = style.accent,
                                    fontSize = 12.sp,
                                    fontWeight = FontWeight.SemiBold,
                                    modifier = Modifier
                                        .clip(Capsule)
                                        .clickableHaptic {
                                            onDismiss()
                                            s.hiddenItemsManagerIncognito = tab.incognito
                                            s.hiddenItemsManagerHost = host
                                        }
                                        .padding(horizontal = 8.dp, vertical = 3.dp)
                                )
                            }
                        }
                        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                            GlassPillButton(
                                if (dcCount > 0) "Hide more" else "Hide Distracting Items",
                                onClick = {
                                    onDismiss()
                                    s.startDistractionMode(tab)
                                },
                                icon = AppleIcons.VisibilityOff,
                                accent = dcCount == 0,
                                modifier = Modifier.weight(1f)
                            )
                            if (dcCount > 0) {
                                GlassPillButton(
                                    "Show Hidden",
                                    onClick = {
                                        s.restoreAllHiddenItems(host, tab.incognito)
                                        onDismiss()
                                    },
                                    icon = AppleIcons.Visibility,
                                    accentColor = style.accent
                                )
                            }
                        }
                    }

                    // Website-specific zoom & font scale (remembered per host)
                    val zoomCtx = LocalContext.current
                    val zoomVer = SiteZoomPrefs.version
                    val customSiteZoom = remember(host, zoomVer) { SiteZoomPrefs.get(zoomCtx, host) }
                    val shownZoom = customSiteZoom ?: s.textZoom
                    Column(
                        Modifier
                            .fillMaxWidth()
                            .groupedSurface(CardShape, reactive = false)
                            .padding(horizontal = 12.dp, vertical = 9.dp)
                    ) {
                        Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                            Column(Modifier.weight(1f)) {
                                Text("Page zoom", color = TextPrimary, fontSize = 13.5.sp, fontWeight = FontWeight.Medium)
                                Text(
                                    if (customSiteZoom != null) "Custom for $host" else "Using default (${s.textZoom}%)",
                                    color = TextTertiary, fontSize = 11.sp, maxLines = 1, overflow = TextOverflow.Ellipsis
                                )
                            }
                            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                                GlassIconButton(
                                    AppleIcons.Remove, "Zoom out",
                                    onClick = { s.setSiteZoom(host, (shownZoom - 10).coerceAtLeast(60)) },
                                    size = 30.dp, iconSize = 15.dp, filled = false
                                )
                                Text(
                                    "$shownZoom%",
                                    color = if (customSiteZoom != null) style.accent else TextPrimary,
                                    fontSize = 13.sp,
                                    fontWeight = FontWeight.Bold,
                                    modifier = Modifier
                                        .clip(Capsule)
                                        .clickableHaptic { if (customSiteZoom != null) s.setSiteZoom(host, null) }
                                        .padding(horizontal = 6.dp, vertical = 3.dp)
                                )
                                GlassIconButton(
                                    AppleIcons.Add, "Zoom in",
                                    onClick = { s.setSiteZoom(host, (shownZoom + 10).coerceAtMost(200)) },
                                    size = 30.dp, iconSize = 15.dp, filled = false
                                )
                            }
                        }
                    }

                    // Website-specific Desktop / Mobile view (remembered per host)
                    val deskVer = SiteDesktopPrefs.version
                    val customDesk = remember(host, deskVer) { SiteDesktopPrefs.get(zoomCtx, host) }
                    val deskIdx = when (customDesk) {
                        null -> 0
                        false -> 1
                        true -> 2
                    }
                    Column(
                        Modifier
                            .fillMaxWidth()
                            .groupedSurface(CardShape, reactive = false)
                            .padding(horizontal = 12.dp, vertical = 9.dp),
                        verticalArrangement = Arrangement.spacedBy(7.dp)
                    ) {
                        Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                            Text("Site view", color = TextPrimary, fontSize = 13.5.sp, fontWeight = FontWeight.Medium, modifier = Modifier.weight(1f))
                            Text(
                                when (customDesk) {
                                    true -> "Always Desktop"
                                    false -> "Always Mobile"
                                    null -> if (s.desktop) "Default (Desktop)" else "Default (Mobile)"
                                },
                                color = if (customDesk != null) style.accent else TextTertiary,
                                fontSize = 11.sp,
                                fontWeight = FontWeight.Medium
                            )
                        }
                        GlassSegmented(
                            options = listOf("Default", "Mobile", "Desktop"),
                            selected = deskIdx,
                            onSelect = { idx ->
                                val next: Boolean? = when (idx) {
                                    1 -> false
                                    2 -> true
                                    else -> null
                                }
                                s.setSiteDesktop(host, next)
                            },
                            modifier = Modifier.fillMaxWidth()
                        )
                    }

                    Row(
                        Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.spacedBy(8.dp)
                    ) {
                        GlassPillButton(
                            "Clear site cookies",
                            onClick = { s.clearCookiesForSite(host) },
                            modifier = Modifier.weight(1f)
                        )
                        if (rule.hasExplicitPerm) {
                            GlassPillButton(
                                "Reset",
                                onClick = { s.sitePrivacy.resetSitePermissions(host); s.notify("Permissions reset") },
                                accentColor = style.accent
                            )
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun CertLine(label: String, value: String) {
    Row(Modifier.fillMaxWidth().padding(vertical = 2.dp)) {
        Text(label, color = TextTertiary, fontSize = 11.5.sp, modifier = Modifier.width(72.dp))
        Text(value, color = TextSecondary, fontSize = 11.5.sp, maxLines = 2, overflow = TextOverflow.Ellipsis, modifier = Modifier.weight(1f))
    }
}

@Composable
private fun SiteMiniSwitch(title: String, checked: Boolean, onChange: (Boolean) -> Unit) {
    Row(
        Modifier
            .fillMaxWidth()
            .clickableHaptic(kind = if (checked) Hx.TOGGLE_OFF else Hx.TOGGLE_ON) { onChange(!checked) }
            .padding(vertical = 8.dp),
        verticalAlignment = Alignment.CenterVertically
    ) {
        Text(title, color = TextPrimary, fontSize = 13.5.sp, modifier = Modifier.weight(1f))
        GlassToggle(checked)
    }
}

// ── Per-Site Permission Prompt Dialog ────────────────────────────────────────

@Composable
internal fun SitePermissionPromptDialog(prompt: SitePermissionPrompt) {
    var rememberChoice by remember(prompt) { mutableStateOf(true) }
    val permNames = prompt.kinds.joinToString(" & ") { it.label }
    val scrimColor = scrim(0.50f)
    BackHandler(enabled = true) { prompt.onDecision(false, false) }
    GlassLiveWindowLease(active = true)

    Box(
        Modifier
            .fillMaxSize()
            .drawBehind { drawRect(scrimColor) }
            .clickable(remember { MutableInteractionSource() }, null) { prompt.onDecision(false, false) },
        contentAlignment = Alignment.Center
    ) {
        Column(
            Modifier
                .padding(22.dp)
                .widthIn(max = 340.dp)
                .liquidGlass(CardShape, 1.24f, 0.06f, reactive = false, blurProgress = { 1f })
                .clickable(remember { MutableInteractionSource() }, null) {}
                .padding(18.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp)
        ) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Box(
                    Modifier.size(38.dp).glassTile(CircleShape, 0.18f, LocalGlassStyle.current.accent),
                    contentAlignment = Alignment.Center
                ) {
                    Icon(AppleIcons.Security, null, tint = LocalGlassStyle.current.accent, modifier = Modifier.size(19.dp))
                }
                Spacer(Modifier.width(10.dp))
                Column(Modifier.weight(1f)) {
                    Text(prompt.host, color = TextPrimary, fontSize = 15.sp, fontWeight = FontWeight.SemiBold, maxLines = 1, overflow = TextOverflow.Ellipsis)
                    Text("Wants to use $permNames", color = TextSecondary, fontSize = 13.sp)
                }
            }
            SiteMiniSwitch("Remember for this site", rememberChoice) { rememberChoice = it }
            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp, Alignment.End)) {
                GlassPillButton("Block", onClick = { prompt.onDecision(false, rememberChoice) }, accentColor = Bad)
                GlassPillButton("Allow", onClick = { prompt.onDecision(true, rememberChoice) }, accent = true)
            }
        }
    }
}

// ── Full-Screen Security Warning Overlay (SSL / Safe Browsing / Badware / HTTPS-Only) ─

@Composable
internal fun SecurityWarningOverlay(warning: SecurityWarningState) {
    val isSevere = warning.kind != WarningKind.HTTPS_ONLY
    val tint = if (isSevere) Bad else Color(0xFFFF9F0A)
    BackHandler(enabled = true) { warning.onBack() }
    Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
        AppBackground()
        Column(
            Modifier
                .statusBarsPadding()
                .navigationBarsPadding()
                .padding(24.dp)
                .widthIn(max = 376.dp)
                .liquidGlass(CardShape, 1.22f, 0.05f, reactive = false, blurProgress = { 1f })
                .padding(24.dp),
            horizontalAlignment = Alignment.CenterHorizontally
        ) {
            Box(
                Modifier.size(72.dp).glassTile(CircleShape, 0.22f, tint),
                contentAlignment = Alignment.Center
            ) {
                Icon(
                    if (isSevere) AppleIcons.Shield else AppleIcons.LockOpen,
                    null,
                    tint = tint,
                    modifier = Modifier.size(34.dp)
                )
            }
            Spacer(Modifier.height(16.dp))
            Text(
                warning.title,
                color = TextPrimary,
                fontSize = 20.sp,
                fontWeight = FontWeight.Bold,
                textAlign = TextAlign.Center
            )
            Spacer(Modifier.height(6.dp))
            Text(
                warning.host,
                color = tint,
                fontSize = 13.5.sp,
                fontWeight = FontWeight.SemiBold,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis
            )
            Spacer(Modifier.height(10.dp))
            Text(
                warning.detail,
                color = TextSecondary,
                fontSize = 13.sp,
                lineHeight = 18.sp,
                textAlign = TextAlign.Center
            )
            Spacer(Modifier.height(22.dp))
            GlassPillButton(
                "Back to safety",
                onClick = warning.onBack,
                icon = AppleIcons.Shield,
                accent = true,
                modifier = Modifier.fillMaxWidth()
            )
            if (warning.canBypass) {
                Spacer(Modifier.height(10.dp))
                GlassPillButton(
                    "Continue anyway (once)",
                    onClick = warning.onProceed,
                    modifier = Modifier.fillMaxWidth()
                )
            }
        }
    }
}

// ── Settings Page 14: Privacy Dashboard ──────────────────────────────────────

@Composable
internal fun PrivacyDashboardSettings(s: BrowserState) {
    val st = s.privacyStats
    val topDomains = remember(st.adsBlocked, st.trackersBlocked, st.badwareBlocked, st.recent.size) {
        st.topBlockedDomains(10)
    }
    val recent = st.recent.toList()
    val maxHit = (topDomains.firstOrNull()?.second ?: 1).coerceAtLeast(1)
    val dashScroll = rememberScrollState()
    RegisterScrollStateForScrollCapture(dashScroll)

    Column(
        Modifier
            .fillMaxSize()
            .verticalScroll(dashScroll)
            .padding(horizontal = 16.dp)
            .padding(top = 6.dp, bottom = 108.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp)
    ) {
        // 2x2 Breakdown Grid
        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(10.dp)) {
            DashStatCard("Ads blocked", "${st.adsBlocked}", Color(0xFF0A84FF), Modifier.weight(1f))
            DashStatCard("Trackers", "${st.trackersBlocked}", Color(0xFFBF5AF2), Modifier.weight(1f))
        }
        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(10.dp)) {
            DashStatCard("Popups & jumps", "${s.popupsBlocked + s.redirectsBlocked}", Color(0xFFFF9F0A), Modifier.weight(1f))
            DashStatCard("Threats", "${st.badwareBlocked + s.adultBlocked}", Color(0xFFFF453A), Modifier.weight(1f))
        }

        // Top Blocked Domains
        Column(
            Modifier
                .fillMaxWidth()
                .groupedSurface(CardShape, reactive = false)
                .padding(14.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp)
        ) {
            Text("TOP BLOCKED DOMAINS", color = TextSecondary, fontSize = 11.5.sp, fontWeight = FontWeight.SemiBold, letterSpacing = 0.4.sp)
            if (topDomains.isEmpty()) {
                Text("Browse websites to see blocked domains here.", color = TextTertiary, fontSize = 13.sp)
            } else {
                topDomains.forEach { (dom, cnt) ->
                    Column(Modifier.fillMaxWidth()) {
                        Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                            Text(dom, color = TextPrimary, fontSize = 13.sp, maxLines = 1, overflow = TextOverflow.Ellipsis, modifier = Modifier.weight(1f))
                            Text("$cnt", color = TextSecondary, fontSize = 12.5.sp, fontWeight = FontWeight.SemiBold)
                        }
                        Spacer(Modifier.height(3.dp))
                        val frac = (cnt.toFloat() / maxHit.toFloat()).coerceIn(0.06f, 1f)
                        Box(Modifier.fillMaxWidth().height(4.dp).clip(Capsule).background(TextPrimary.copy(alpha = 0.08f))) {
                            Box(Modifier.fillMaxWidth(frac).height(4.dp).clip(Capsule).background(LocalGlassStyle.current.accent))
                        }
                    }
                }
            }
        }

        // Recent Blocked Requests Log
        Column(
            Modifier
                .fillMaxWidth()
                .groupedSurface(CardShape, reactive = false)
                .padding(14.dp),
            verticalArrangement = Arrangement.spacedBy(6.dp)
        ) {
            Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                Text("RECENT BLOCKED REQUESTS", color = TextSecondary, fontSize = 11.5.sp, fontWeight = FontWeight.SemiBold, modifier = Modifier.weight(1f))
                if (recent.isNotEmpty() || st.adsBlocked + st.trackersBlocked + st.badwareBlocked > 0) {
                    Text(
                        "Reset",
                        color = BadText,
                        fontSize = 12.5.sp,
                        fontWeight = FontWeight.SemiBold,
                        modifier = Modifier.clip(Capsule).clickableHaptic { st.reset(); s.notify("Privacy stats reset") }.padding(horizontal = 8.dp, vertical = 2.dp)
                    )
                }
            }
            if (recent.isEmpty()) {
                Text("No blocked requests recorded this session.", color = TextTertiary, fontSize = 13.sp)
            } else {
                recent.take(25).forEach { ev ->
                    Row(Modifier.fillMaxWidth().padding(vertical = 3.dp), verticalAlignment = Alignment.CenterVertically) {
                        val c = when (ev.category) {
                            BlockCategory.TRACKER -> Color(0xFFBF5AF2)
                            BlockCategory.BADWARE -> BadText
                            BlockCategory.POPUP -> Color(0xFFFF9F0A)
                            BlockCategory.AD -> LocalGlassStyle.current.accent
                        }
                        Box(Modifier.size(7.dp).background(c, CircleShape))
                        Spacer(Modifier.width(8.dp))
                        Column(Modifier.weight(1f)) {
                            Text(ev.host, color = TextPrimary, fontSize = 12.5.sp, maxLines = 1, overflow = TextOverflow.Ellipsis)
                            if (ev.pageHost.isNotEmpty()) {
                                Text("on ${ev.pageHost} · ${timeAgo(ev.timeMs)}", color = TextTertiary, fontSize = 11.sp, maxLines = 1)
                            }
                        }
                        Text(ev.category.label, color = c, fontSize = 11.sp, fontWeight = FontWeight.SemiBold)
                    }
                }
            }
        }
    }
}

@Composable
private fun DashStatCard(title: String, count: String, color: Color, modifier: Modifier = Modifier) {
    Column(
        modifier
            .groupedSurface(CardShape, reactive = false)
            .padding(14.dp)
    ) {
        Text(count, color = color, fontSize = 24.sp, fontWeight = FontWeight.Bold)
        Spacer(Modifier.height(2.dp))
        Text(title, color = TextSecondary, fontSize = 12.5.sp, maxLines = 1)
    }
}

// ── Settings Page 15: Customisable Filter Lists & Transparency ───────────────

@Composable
internal fun FilterListsSettings(s: BrowserState) {
    val b = s.blocker
    var addName by remember { mutableStateOf("") }
    var addUrl by remember { mutableStateOf("") }
    var showAdd by remember { mutableStateOf(false) }
    val intervalOpts = listOf(1, 2, 7)
    val intervalIdx = intervalOpts.indexOf(b.updateDays).coerceAtLeast(0)
    val lastText = when {
        b.updating -> "Updating…"
        b.lastUpdate == 0L -> "Pending"
        else -> DateUtils.getRelativeTimeSpanString(b.lastUpdate).toString()
    }
    val filterScroll = rememberScrollState()
    RegisterScrollStateForScrollCapture(filterScroll)

    Column(
        Modifier
            .fillMaxSize()
            .verticalScroll(filterScroll)
            .padding(horizontal = 16.dp)
            .padding(top = 6.dp, bottom = 108.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp)
    ) {
        // Status & Update Cadence
        Column(
            Modifier.fillMaxWidth().groupedSurface(CardShape, reactive = false).padding(14.dp),
            verticalArrangement = Arrangement.spacedBy(10.dp)
        ) {
            Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                Column(Modifier.weight(1f)) {
                    Text("${b.ruleCount} active rules", color = TextPrimary, fontSize = 16.sp, fontWeight = FontWeight.SemiBold)
                    Text("${b.hostCount} blocked hosts · Updated $lastText", color = TextSecondary, fontSize = 12.sp)
                }
                GlassPillButton(if (b.updating) "Updating" else "Update", onClick = { s.updateFilters() }, accent = true, enabled = !b.updating)
            }
            Text("Update frequency", color = TextSecondary, fontSize = 12.5.sp)
            GlassSegmented(
                options = listOf("Daily", "2 days", "Weekly"),
                selected = intervalIdx,
                onSelect = { b.setUpdateIntervalDays(intervalOpts[it]) },
                modifier = Modifier.fillMaxWidth()
            )
        }

        // Built-in Filter Lists (EasyList, EasyPrivacy, uBlock, AdGuard)
        Column(
            Modifier.fillMaxWidth().groupedSurface(CardShape, reactive = false).padding(horizontal = 14.dp, vertical = 6.dp)
        ) {
            Text("BUILT-IN LISTS", color = TextSecondary, fontSize = 11.5.sp, fontWeight = FontWeight.SemiBold, modifier = Modifier.padding(vertical = 6.dp))
            AdBlocker.BUILTIN_LISTS.forEachIndexed { idx, list ->
                val enabled = b.isBuiltinEnabled(list.id)
                val bytes = b.listFileBytes(list.id)
                Row(
                    Modifier
                        .fillMaxWidth()
                        .clickableHaptic { b.toggleBuiltinList(list.id, !enabled) }
                        .padding(vertical = 8.dp),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Column(Modifier.weight(1f)) {
                        Text(list.name, color = TextPrimary, fontSize = 14.5.sp, fontWeight = FontWeight.Medium)
                        val meta = buildString {
                            append(list.category).append(" · ").append(list.source)
                            if (bytes > 0L) append(" · ").append(formatBytes(bytes))
                        }
                        Text(meta, color = TextTertiary, fontSize = 11.5.sp, maxLines = 1, overflow = TextOverflow.Ellipsis)
                    }
                    Spacer(Modifier.width(8.dp))
                    GlassToggle(enabled)
                }
                if (idx < AdBlocker.BUILTIN_LISTS.lastIndex) {
                    Box(Modifier.fillMaxWidth().height(0.5.dp).background(Separator))
                }
            }
        }

        // Custom Filter Lists
        Column(
            Modifier.fillMaxWidth().groupedSurface(CardShape, reactive = false).padding(14.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp)
        ) {
            Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                Text("CUSTOM FILTER LISTS", color = TextSecondary, fontSize = 11.5.sp, fontWeight = FontWeight.SemiBold, modifier = Modifier.weight(1f))
                Text(
                    if (showAdd) "Cancel" else "+ Add URL",
                    color = LocalGlassStyle.current.accent,
                    fontSize = 12.5.sp,
                    fontWeight = FontWeight.SemiBold,
                    modifier = Modifier.clip(Capsule).clickableHaptic { showAdd = !showAdd }.padding(horizontal = 8.dp, vertical = 2.dp)
                )
            }
            if (showAdd) {
                PrivacyInputField(addName, { addName = it }, "List name (optional)")
                PrivacyInputField(addUrl, { addUrl = it }, "https://example.com/filters.txt")
                GlassPillButton("Add filter list", onClick = {
                    if (b.addCustomList(addName, addUrl)) {
                        addName = ""; addUrl = ""; showAdd = false
                        s.notify("Filter list added · updating")
                    } else {
                        s.notify("Enter a valid http(s) filter list URL")
                    }
                }, accent = true)
            }
            val custom = b.customLists.toList()
            if (custom.isEmpty() && !showAdd) {
                Text("Supports EasyList, uBlock Origin & Hosts formats.", color = TextTertiary, fontSize = 12.5.sp)
            } else {
                custom.forEach { c ->
                    Row(
                        Modifier
                            .fillMaxWidth()
                            .clip(RoundedCornerShape(12.dp))
                            .clickableHaptic { b.toggleCustomList(c.id, !c.enabled) }
                            .padding(vertical = 4.dp),
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Column(Modifier.weight(1f)) {
                            Text(c.name, color = TextPrimary, fontSize = 14.sp, fontWeight = FontWeight.Medium, maxLines = 1, overflow = TextOverflow.Ellipsis)
                            Text(c.url, color = TextTertiary, fontSize = 11.sp, maxLines = 1, overflow = TextOverflow.Ellipsis)
                        }
                        GlassToggle(c.enabled)
                        Spacer(Modifier.width(6.dp))
                        GlassIconButton(AppleIcons.Delete, "Remove list", onClick = { b.removeCustomList(c.id) }, size = 30.dp, iconSize = 15.dp, filled = false)
                    }
                }
            }
        }

        // Transparency & Privacy Practices
        Column(
            Modifier.fillMaxWidth().groupedSurface(CardShape, reactive = false).padding(14.dp),
            verticalArrangement = Arrangement.spacedBy(6.dp)
        ) {
            Text("TRANSPARENCY", color = TextSecondary, fontSize = 11.5.sp, fontWeight = FontWeight.SemiBold)
            Text(
                "All filtering runs 100% on-device. Filter lists download directly from EasyList, uBlock Origin (uAssets), AdGuard, StevenBlack & Peter Lowe every ${b.updateDays} day(s). Aurex collects zero telemetry, browsing history, or analytics.",
                color = TextSecondary,
                fontSize = 12.5.sp,
                lineHeight = 17.sp
            )
        }
    }
}

// ── Settings Page 16: Site Permissions & Auto-Reset ──────────────────────────

@Composable
internal fun SitePermissionsSettings(s: BrowserState) {
    val ver = s.sitePrivacy.version
    val rules = remember(ver) { s.sitePrivacy.allRules() }
    val resetDays = listOf(0, 30, 60, 90)
    val resetIdx = resetDays.indexOf(s.permAutoResetDays).coerceAtLeast(0)
    val permScroll = rememberScrollState()
    RegisterScrollStateForScrollCapture(permScroll)

    Column(
        Modifier
            .fillMaxSize()
            .verticalScroll(permScroll)
            .padding(horizontal = 16.dp)
            .padding(top = 6.dp, bottom = 108.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp)
    ) {
        Column(
            Modifier.fillMaxWidth().groupedSurface(CardShape, reactive = false).padding(14.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp)
        ) {
            Text("Auto-reset unused permissions", color = TextPrimary, fontSize = 15.sp, fontWeight = FontWeight.Medium)
            GlassSegmented(
                options = listOf("Off", "30d", "60d", "90d"),
                selected = resetIdx,
                onSelect = {
                    s.permAutoResetDays = resetDays[it]
                    s.save()
                    if (s.permAutoResetDays > 0) s.pruneUnusedSitePermissions()
                },
                modifier = Modifier.fillMaxWidth()
            )
        }

        Column(
            Modifier.fillMaxWidth().groupedSurface(CardShape, reactive = false).padding(14.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp)
        ) {
            Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                Text("SITES (${rules.size})", color = TextSecondary, fontSize = 11.5.sp, fontWeight = FontWeight.SemiBold, modifier = Modifier.weight(1f))
                if (rules.any { it.hasExplicitPerm }) {
                    Text(
                        "Reset all",
                        color = BadText,
                        fontSize = 12.5.sp,
                        fontWeight = FontWeight.SemiBold,
                        modifier = Modifier.clip(Capsule).clickableHaptic { s.sitePrivacy.clearAllPermissions(); s.notify("All site permissions reset") }.padding(horizontal = 8.dp, vertical = 2.dp)
                    )
                }
            }
            if (rules.isEmpty()) {
                Text("Tap the site icon in the address bar on any website to configure Camera, Mic, Location, Notifications, and Shields.", color = TextTertiary, fontSize = 12.5.sp, lineHeight = 17.sp)
            } else {
                rules.forEachIndexed { idx, r ->
                    Row(Modifier.fillMaxWidth().padding(vertical = 6.dp), verticalAlignment = Alignment.CenterVertically) {
                        SiteBadge(r.host, 30.dp)
                        Spacer(Modifier.width(10.dp))
                        Column(Modifier.weight(1f)) {
                            Text(r.host, color = TextPrimary, fontSize = 14.sp, fontWeight = FontWeight.SemiBold, maxLines = 1, overflow = TextOverflow.Ellipsis)
                            val tags = ArrayList<String>()
                            if (r.adblockOff) tags.add("Adblock off")
                            if (r.fingerprintOff) tags.add("FP off")
                            if (r.camera != SitePerm.ASK) tags.add("Cam: ${SitePerm.label(r.camera)}")
                            if (r.mic != SitePerm.ASK) tags.add("Mic: ${SitePerm.label(r.mic)}")
                            if (r.location != SitePerm.ASK) tags.add("Loc: ${SitePerm.label(r.location)}")
                            if (r.notifications != SitePerm.ASK) tags.add("Notif: ${SitePerm.label(r.notifications)}")
                            Text(tags.joinToString(" · "), color = TextSecondary, fontSize = 11.5.sp, maxLines = 2, overflow = TextOverflow.Ellipsis)
                        }
                        GlassIconButton(
                            AppleIcons.Refresh, "Reset site",
                            onClick = {
                                s.sitePrivacy.setAdblockOff(r.host, false)
                                s.sitePrivacy.setFingerprintOff(r.host, false)
                                s.sitePrivacy.resetSitePermissions(r.host)
                            },
                            size = 30.dp, iconSize = 15.dp, filled = false
                        )
                    }
                    if (idx < rules.lastIndex) Box(Modifier.fillMaxWidth().height(0.5.dp).background(Separator))
                }
            }
        }
    }
}

// ── Settings Page 17: DNS (DoH / DoT), HTTPS-Only, GPC & Clear on Exit ───────

@Composable
internal fun DnsSecuritySettings(s: BrowserState) {
    val ctx = LocalContext.current
    val privateDns = remember { AurexDns.systemPrivateDnsStatus(ctx) }
    var customDoh by remember(s.dohCustomUrl) { mutableStateOf(s.dohCustomUrl) }
    val dnsScroll = rememberScrollState()
    RegisterScrollStateForScrollCapture(dnsScroll)

    Column(
        Modifier
            .fillMaxSize()
            .verticalScroll(dnsScroll)
            .padding(horizontal = 16.dp)
            .padding(top = 6.dp, bottom = 108.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp)
    ) {
        // Secure Connections & Headers
        Column(
            Modifier.fillMaxWidth().groupedSurface(CardShape, reactive = false).padding(horizontal = 14.dp, vertical = 4.dp)
        ) {
            SiteMiniSwitch("HTTPS-Only Mode", s.httpsOnly) { s.httpsOnly = it; s.save() }
            Box(Modifier.fillMaxWidth().height(0.5.dp).background(Separator))
            SiteMiniSwitch("Fingerprinting protection", s.fingerprintShield) {
                s.fingerprintShield = it; s.applySettings(); s.save()
            }
            Box(Modifier.fillMaxWidth().height(0.5.dp).background(Separator))
            SiteMiniSwitch("Global Privacy Control (GPC)", s.gpcEnabled) {
                s.gpcEnabled = it; s.applySettings(); s.save()
            }
        }

        // DNS-over-HTTPS (DoH) for Aurex Engine + Android Private DNS (DoT/DoH) for WebView
        Column(
            Modifier.fillMaxWidth().groupedSurface(CardShape, reactive = false).padding(14.dp),
            verticalArrangement = Arrangement.spacedBy(6.dp)
        ) {
            Text("DNS-OVER-HTTPS (DOH)", color = TextSecondary, fontSize = 11.5.sp, fontWeight = FontWeight.SemiBold)
            DOH_PROVIDERS.forEach { p ->
                val sel = s.dohMode == p.id
                Row(
                    Modifier
                        .fillMaxWidth()
                        .clip(RoundedCornerShape(12.dp))
                        .clickableHaptic {
                            s.dohMode = p.id
                            s.applyDohSettings()
                        }
                        .padding(vertical = 8.dp, horizontal = 4.dp),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Text(p.name, color = TextPrimary, fontSize = 14.sp, modifier = Modifier.weight(1f))
                    if (sel) Icon(AppleIcons.Check, null, tint = LocalGlassStyle.current.accent, modifier = Modifier.size(18.dp))
                }
            }
            if (s.dohMode == 4) {
                PrivacyInputField(customDoh, { customDoh = it }, "https://dns.example.com/dns-query")
                GlassPillButton("Save DoH URL", onClick = {
                    val u = customDoh.trim()
                    if (u.startsWith("https://", true)) {
                        s.dohCustomUrl = u
                        s.applyDohSettings()
                        s.notify("Custom DoH saved")
                    } else {
                        s.notify("DoH endpoint must start with https://")
                    }
                }, accent = true)
            }
            Box(Modifier.fillMaxWidth().padding(vertical = 4.dp).height(0.5.dp).background(Separator))
            Row(
                Modifier
                    .fillMaxWidth()
                    .clip(RoundedCornerShape(12.dp))
                    .clickableHaptic { AurexDns.openPrivateDnsSettings(ctx) }
                    .padding(vertical = 6.dp, horizontal = 4.dp),
                verticalAlignment = Alignment.CenterVertically
            ) {
                Column(Modifier.weight(1f)) {
                    Text("Android Private DNS (DoT/DoH)", color = TextPrimary, fontSize = 14.sp, fontWeight = FontWeight.Medium)
                    Text(privateDns, color = if (privateDns.startsWith("Active")) GoodText else TextSecondary, fontSize = 12.sp)
                }
                Icon(AppleIcons.ChevronRight, null, tint = TextTertiary, modifier = Modifier.size(16.dp))
            }
        }

        // Clear Data on Exit
        Column(
            Modifier.fillMaxWidth().groupedSurface(CardShape, reactive = false).padding(horizontal = 14.dp, vertical = 6.dp)
        ) {
            Text("CLEAR ON EXIT", color = TextSecondary, fontSize = 11.5.sp, fontWeight = FontWeight.SemiBold, modifier = Modifier.padding(vertical = 4.dp))
            SiteMiniSwitch("Clear history on exit", s.clearOnExitHistory) { s.clearOnExitHistory = it; s.save() }
            Box(Modifier.fillMaxWidth().height(0.5.dp).background(Separator))
            SiteMiniSwitch("Clear cookies on exit", s.clearOnExitCookies) { s.clearOnExitCookies = it; s.save() }
            Box(Modifier.fillMaxWidth().height(0.5.dp).background(Separator))
            SiteMiniSwitch("Clear cache on exit", s.clearOnExitCache) { s.clearOnExitCache = it; s.save() }
        }
    }
}

@Composable
private fun PrivacyInputField(value: String, onChange: (String) -> Unit, placeholder: String) {
    Box(
        Modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(13.dp))
            .background(TextPrimary.copy(alpha = 0.07f), RoundedCornerShape(13.dp))
            .padding(horizontal = 12.dp, vertical = 9.dp)
    ) {
        BasicTextField(
            value = value,
            onValueChange = onChange,
            singleLine = true,
            textStyle = TextStyle(color = TextPrimary, fontSize = 14.sp),
            cursorBrush = SolidColor(LocalGlassStyle.current.accent),
            modifier = Modifier.fillMaxWidth(),
            decorationBox = { inner ->
                Box {
                    if (value.isEmpty()) Text(placeholder, color = TextTertiary, fontSize = 14.sp)
                    inner()
                }
            }
        )
    }
}
