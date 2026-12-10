package com.aurex.browser

import android.app.Activity
import android.content.Intent
import android.net.Uri
import android.os.Build
import android.provider.Settings
import androidx.activity.compose.BackHandler
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.expandVertically
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.shrinkVertically
import androidx.compose.animation.slideInVertically
import androidx.compose.animation.slideOutVertically
import androidx.compose.animation.core.spring
import androidx.compose.animation.core.tween
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.verticalScroll
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/**
 * Dedicated Settings Page 19: Android Keystore AES-256-GCM Password Manager.
 * Requires Biometric / Device Lock before displaying or exporting any saved credentials.
 */
@Composable
internal fun PasswordsSettings(
    s: BrowserState,
    searchQuery: String = "",
    onUnlockChanged: (Boolean) -> Unit = {},
    onOpenSite: (String) -> Unit = {}
) {
    val ctx = LocalContext.current
    val act = ctx as? Activity
    val style = LocalGlassStyle.current
    val scope = rememberCoroutineScope()

    var unlocked by remember { mutableStateOf(!DeviceAuth.isAvailable(ctx)) }
    var authRequested by remember { mutableStateOf(false) }

    fun requestUnlock() {
        if (act == null || !DeviceAuth.isAvailable(ctx)) {
            unlocked = true
            return
        }
        DeviceAuth.verify(
            act,
            "Unlock Passwords",
            "Authenticate to access your encrypted Aurex vault"
        ) { ok -> unlocked = ok }
    }

    LaunchedEffect(unlocked) { onUnlockChanged(unlocked) }
    LaunchedEffect(Unit) {
        if (!unlocked && !authRequested) {
            authRequested = true
            requestUnlock()
        }
    }

    if (!unlocked) {
        Box(Modifier.fillMaxSize().padding(24.dp), contentAlignment = Alignment.Center) {
            Column(
                Modifier
                    .widthIn(max = 320.dp)
                    .groupedSurface(CardShape, reactive = true)
                    .padding(22.dp),
                horizontalAlignment = Alignment.CenterHorizontally,
                verticalArrangement = Arrangement.spacedBy(12.dp)
            ) {
                Box(
                    Modifier.size(52.dp).glassTile(CircleShape, 0.20f, style.accent),
                    contentAlignment = Alignment.Center
                ) {
                    Icon(AppleIcons.Lock, null, tint = style.accent, modifier = Modifier.size(26.dp))
                }
                Text("Vault locked", color = TextPrimary, fontSize = 18.sp, fontWeight = FontWeight.Bold)
                Text(
                    "Credentials are encrypted locally with Android Keystore AES-256-GCM.",
                    color = TextSecondary,
                    fontSize = 13.sp,
                    textAlign = androidx.compose.ui.text.style.TextAlign.Center
                )
                GlassPillButton("Unlock with biometrics", onClick = { requestUnlock() }, accent = true)
            }
        }
        return
    }

    val ver = PasswordVault.version
    val creds = remember(ver) { PasswordVault.all(ctx) }
    val dupIds = remember(creds) { PasswordVault.duplicateIds(creds) }
    val weakCount = remember(creds) { creds.count { PasswordVault.evaluateStrength(it.password).score <= 1 } }
    val saveOn = remember(ver) { PasswordVault.saveEnabled(ctx) }
    val afOn = remember(ver) { PasswordVault.autofillEnabled(ctx) }
    val bioAf = remember(ver) { PasswordVault.bioForAutofill(ctx) }
    val neverHosts = remember(ver) { PasswordVault.neverSaveHosts(ctx) }

    var showGen by remember { mutableStateOf(false) }
    var editingCred by remember { mutableStateOf<SavedCredential?>(null) }
    var addingNew by remember { mutableStateOf(false) }
    var confirmExportWarn by remember { mutableStateOf(false) }
    var confirmBreachCheck by remember { mutableStateOf(false) }
    var checkingBreach by remember { mutableStateOf(false) }
    var breachMap by remember { mutableStateOf<Map<String, Int>>(emptyMap()) }
    var breachChecked by remember { mutableStateOf(false) }
    var confirmClearAll by remember { mutableStateOf(false) }

    val exportCsvLauncher = rememberLauncherForActivityResult(
        ActivityResultContracts.CreateDocument("text/csv")
    ) { uri: Uri? ->
        if (uri == null) return@rememberLauncherForActivityResult
        val ok = runCatching {
            ctx.contentResolver.openOutputStream(uri)?.use { out ->
                out.write(PasswordVault.exportCsv(ctx).toByteArray(Charsets.UTF_8))
            }
            true
        }.getOrDefault(false)
        s.notify(if (ok) "Passwords exported (.csv)" else "Could not export passwords")
    }

    val importCsvLauncher = rememberLauncherForActivityResult(
        ActivityResultContracts.OpenDocument()
    ) { uri: Uri? ->
        if (uri == null) return@rememberLauncherForActivityResult
        val text = runCatching {
            ctx.contentResolver.openInputStream(uri)?.bufferedReader(Charsets.UTF_8)?.use { it.readText() }
        }.getOrNull()
        val count = if (text != null) PasswordVault.importCsv(ctx, text) else 0
        s.notify(if (count > 0) "Imported $count passwords" else "No valid passwords found in CSV")
    }

    val isFiltering = searchQuery.isNotBlank()
    val filtered = remember(creds, searchQuery) {
        val q = searchQuery.trim()
        if (q.isEmpty()) creds
        else creds.filter { it.host.contains(q, true) || it.username.contains(q, true) || it.url.contains(q, true) }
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
            if (!isFiltering) {
                // 1. Vault Health Summary Cards
                Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    PwStatTile("Saved", creds.size.toString(), style.accent, Modifier.weight(1f))
                    PwStatTile("Weak", weakCount.toString(), if (weakCount > 0) Color(0xFFFF9F0A) else Good, Modifier.weight(1f))
                    PwStatTile("Reused", dupIds.size.toString(), if (dupIds.isNotEmpty()) BadText else Good, Modifier.weight(1f))
                }

                // 2. Quick Actions Bar (Add Login + Generator)
                Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    GlassPillButton("+ Add login", onClick = { addingNew = true }, accent = true, modifier = Modifier.weight(1f))
                    GlassPillButton(if (showGen) "Hide generator" else "Generator", onClick = { showGen = !showGen }, modifier = Modifier.weight(1f))
                }

                // 3. Built-in Cryptographic Password Generator
                AnimatedVisibility(
                    visible = showGen,
                    enter = fadeIn(tween(140)) + expandVertically(spring(dampingRatio = 0.85f, stiffness = 500f)),
                    exit = fadeOut(tween(100)) + shrinkVertically(tween(130))
                ) {
                    PasswordGeneratorCard(onCopy = { pw -> s.copySecret(pw, "Generated password") })
                }
            }

            PwSectionLabel(if (isFiltering) "MATCHING LOGINS (${filtered.size})" else "SAVED LOGINS")
            if (filtered.isEmpty()) {
                Column(
                    Modifier
                        .fillMaxWidth()
                        .groupedSurface(CardShape, reactive = false)
                        .padding(20.dp),
                    horizontalAlignment = Alignment.CenterHorizontally
                ) {
                    Text(
                        if (creds.isEmpty()) "No saved passwords yet" else "No matching logins",
                        color = TextPrimary, fontSize = 15.sp, fontWeight = FontWeight.SemiBold
                    )
                    Spacer(Modifier.height(4.dp))
                    Text(
                        if (creds.isEmpty()) "Sign in on any website or tap + Add login to store credentials encrypted locally."
                        else "Try another search term.",
                        color = TextSecondary, fontSize = 12.5.sp,
                        textAlign = androidx.compose.ui.text.style.TextAlign.Center
                    )
                }
            } else {
                Column(
                    Modifier.fillMaxWidth(),
                    verticalArrangement = Arrangement.spacedBy(VerticalCardGap)
                ) {
                    filtered.forEach { cred ->
                        key(cred.id) {
                            SwipeActionRow(
                                enabled = s.swipeDlRightDelete || s.swipeDlLeftShare,
                                deleteOn = s.swipeDlRightDelete,
                                shareOn = s.swipeDlLeftShare,
                                canShare = cred.password.isNotBlank(),
                                onDelete = {
                                    PasswordVault.delete(ctx, cred.id)
                                    s.notify("Login removed")
                                },
                                onShare = { s.copySecret(cred.password, "Password") },
                                onShareBlocked = {},
                                cornerDp = VerticalCardRadius,
                                leftIcon = AppleIcons.ContentCopy,
                                leftDesc = "Copy password",
                                leftHaptic = Hx.SUCCESS
                            ) {
                                Box(
                                    Modifier
                                        .fillMaxWidth()
                                        .groupedSurface(VerticalCardShape, reactive = false)
                                ) {
                                    CredentialRow(
                                        cred = cred,
                                        isDuplicate = cred.id in dupIds,
                                        breachCount = breachMap[cred.id] ?: 0,
                                        onCopyUser = { s.copy(cred.username) },
                                        onCopyPass = { s.copySecret(cred.password, "Password") },
                                        onOpen = { onOpenSite(cred.url) },
                                        onEdit = { editingCred = cred },
                                        onDelete = {
                                            PasswordVault.delete(ctx, cred.id)
                                            s.notify("Login removed")
                                        }
                                    )
                                }
                            }
                        }
                    }
                }
            }

            if (!isFiltering) {
            // 5. Security Audit (Opt-In HIBP k-Anonymity Breach Check)
            PwSectionLabel("SECURITY CHECKUP")
            Column(
                Modifier
                    .fillMaxWidth()
                    .groupedSurface(CardShape, reactive = true)
            ) {
                val breachSub = when {
                    checkingBreach -> "Checking 5-char SHA-1 prefixes…"
                    breachChecked && breachMap.isEmpty() -> "No compromised passwords found"
                    breachChecked -> "${breachMap.size} password(s) appeared in known data breaches"
                    else -> "Opt-in HIBP check · only 5-char SHA-1 prefix is sent"
                }
                PwActionItem(
                    title = "Check compromised passwords",
                    sub = breachSub,
                    value = if (checkingBreach) "Checking…" else "Scan",
                    accentValue = !checkingBreach
                ) {
                    if (creds.isEmpty()) s.notify("No saved passwords to check")
                    else if (!checkingBreach) confirmBreachCheck = true
                }
            }

            // 6. Autofill & Behavior Settings
            PwSectionLabel("AUTOFILL & SECURITY")
            Column(
                Modifier
                    .fillMaxWidth()
                    .groupedSurface(CardShape, reactive = true)
            ) {
                PwToggleItem("Offer to save passwords", "Prompt after signing in (off in Private tabs)", saveOn) {
                    PasswordVault.setSaveEnabled(ctx, it)
                }
                PwSep()
                PwToggleItem("Autofill suggestions", "Show saved logins & generator on password fields", afOn) {
                    PasswordVault.setAutofillEnabled(ctx, it)
                }
                PwSep()
                PwToggleItem("Biometric before autofill", "Verify identity before filling a password", bioAf) {
                    PasswordVault.setBioForAutofill(ctx, it)
                }
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
                    PwSep()
                    PwActionItem(
                        title = "Android Autofill service",
                        sub = "Use Aurex Vault across Android apps & Passkeys",
                        value = "Configure"
                    ) {
                        runCatching {
                            val i = Intent(Settings.ACTION_REQUEST_SET_AUTOFILL_SERVICE)
                                .setData(Uri.parse("package:${ctx.packageName}"))
                                .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                            ctx.startActivity(i)
                        }.onFailure {
                            s.notify("Open Android Settings → Passwords & Autofill")
                        }
                    }
                }
                if (neverHosts.isNotEmpty()) {
                    PwSep()
                    PwActionItem(
                        title = "Reset never-saved sites",
                        sub = "${neverHosts.size} site(s) excluded from save prompts",
                        destructive = true
                    ) {
                        PasswordVault.clearNeverSaveHosts(ctx)
                        s.notify("Never-saved sites cleared")
                    }
                }
            }

            // 7. Import / Export (Standard CSV with explicit security warning)
            PwSectionLabel("IMPORT / EXPORT")
            Column(
                Modifier
                    .fillMaxWidth()
                    .groupedSurface(CardShape, reactive = true)
            ) {
                PwActionItem(
                    title = "Import passwords (.csv)",
                    sub = "Chrome, Firefox, Edge & Bitwarden CSV format",
                    value = "Open"
                ) {
                    runCatching { importCsvLauncher.launch(arrayOf("text/csv", "text/comma-separated-values", "text/plain", "*/*")) }
                        .onFailure { s.notify("File picker unavailable") }
                }
                PwSep()
                PwActionItem(
                    title = "Export passwords (.csv)",
                    sub = "Saves unencrypted CSV — keep file private",
                    value = "Export",
                    destructive = true
                ) {
                    if (creds.isEmpty()) s.notify("No passwords to export")
                    else confirmExportWarn = true
                }
                if (creds.isNotEmpty()) {
                    PwSep()
                    PwActionItem(
                        title = "Delete all saved passwords",
                        sub = "Permanently wipe the local encrypted vault",
                        destructive = true
                    ) { confirmClearAll = true }
                }
            }

            Text(
                "All credentials stay encrypted locally in Android Keystore (AES-256-GCM) and are never uploaded or synced.",
                color = TextTertiary, fontSize = 12.sp, lineHeight = 16.sp,
                modifier = Modifier.padding(horizontal = 12.dp, vertical = 2.dp)
            )
            }
        }

        ScrollEdgeBlur(
            isTop = true,
            active = scrolled,
            height = 28.dp,
            strength = 0.80f,
            modifier = Modifier.align(Alignment.TopCenter)
        )

        // Add / Edit Login Dialog
        if (addingNew || editingCred != null) {
            CredentialEditorDialog(
                initial = editingCred,
                onSave = { host, user, pw ->
                    val ed = editingCred
                    val ok = if (ed != null) {
                        PasswordVault.updateById(ctx, ed.id, host, user, pw)
                    } else {
                        PasswordVault.upsert(ctx, host, "https://${PasswordVault.canonicalHost(host)}", user, pw)
                    }
                    if (ok) {
                        s.notify(if (ed != null) "Login updated" else "Login saved")
                        addingNew = false
                        editingCred = null
                    } else {
                        s.notify("Enter a valid website and password")
                    }
                },
                onDismiss = { addingNew = false; editingCred = null }
            )
        }

        // Security Warning before Unencrypted CSV Export
        if (confirmExportWarn) {
            GlassConfirmDialog(
                "Export unencrypted passwords?",
                "The exported .csv file contains all your passwords in plain text. Anyone with access to the file can read them. Delete it after importing elsewhere.",
                "Export CSV",
                destructive = true,
                onConfirm = {
                    confirmExportWarn = false
                    if (act != null && DeviceAuth.isAvailable(ctx)) {
                        DeviceAuth.verify(act, "Export passwords", "Authenticate to export unencrypted CSV") { ok ->
                            if (ok) runCatching { exportCsvLauncher.launch("aurex-passwords.csv") }
                        }
                    } else {
                        runCatching { exportCsvLauncher.launch("aurex-passwords.csv") }
                    }
                },
                onDismiss = { confirmExportWarn = false }
            )
        }

        // Explicit Consent Dialog before HIBP k-Anonymity Breach Scan
        if (confirmBreachCheck) {
            GlassConfirmDialog(
                "Check for compromised passwords?",
                "Aurex will send ONLY the first 5 characters of each password's SHA-1 hash to Have I Been Pwned (k-anonymity). Your actual passwords and full hashes never leave your device.",
                "Check now",
                onConfirm = {
                    confirmBreachCheck = false
                    checkingBreach = true
                    scope.launch {
                        val res = withContext(Dispatchers.IO) { PasswordVault.checkBreachesHibp(creds) }
                        checkingBreach = false
                        breachChecked = true
                        breachMap = res
                        s.notify(
                            if (res.isEmpty()) "All checked passwords look safe"
                            else "${res.size} compromised password(s) found"
                        )
                    }
                },
                onDismiss = { confirmBreachCheck = false }
            )
        }

        if (confirmClearAll) {
            GlassConfirmDialog(
                "Delete all saved passwords?",
                "All ${creds.size} login(s) will be permanently removed from this device. Export a backup first if needed.",
                "Delete all",
                destructive = true,
                onConfirm = {
                    confirmClearAll = false
                    if (act != null && DeviceAuth.isAvailable(ctx)) {
                        DeviceAuth.verify(act, "Delete all passwords", "Authenticate to clear your encrypted vault") { ok ->
                            if (ok) { PasswordVault.clearAll(ctx); s.notify("Password vault cleared") }
                        }
                    } else {
                        PasswordVault.clearAll(ctx)
                        s.notify("Password vault cleared")
                    }
                },
                onDismiss = { confirmClearAll = false }
            )
        }
    }
}

@Composable
private fun PwSectionLabel(text: String) {
    Text(
        text, color = TextSecondary, fontSize = 12.sp, fontWeight = FontWeight.Medium,
        letterSpacing = 0.3.sp, modifier = Modifier.padding(start = 16.dp, top = 2.dp)
    )
}

@Composable
private fun PwSep() {
    Box(Modifier.padding(start = 16.dp).fillMaxWidth().height(0.5.dp).background(Separator))
}

@Composable
private fun PwStatTile(label: String, value: String, color: Color, modifier: Modifier = Modifier) {
    Column(
        modifier.groupedSurface(CardShape, reactive = false).padding(12.dp),
        horizontalAlignment = Alignment.Start
    ) {
        Text(value, color = color, fontSize = 20.sp, fontWeight = FontWeight.Bold, maxLines = 1)
        Text(label, color = TextSecondary, fontSize = 11.5.sp, maxLines = 1)
    }
}

@Composable
private fun PwToggleItem(title: String, sub: String, checked: Boolean, onChange: (Boolean) -> Unit) {
    Row(
        Modifier
            .fillMaxWidth()
            .clickableHaptic(kind = if (checked) Hx.TOGGLE_OFF else Hx.TOGGLE_ON) { onChange(!checked) }
            .padding(horizontal = 16.dp, vertical = 11.dp),
        verticalAlignment = Alignment.CenterVertically
    ) {
        Column(Modifier.weight(1f)) {
            Text(title, color = TextPrimary, fontSize = 15.5.sp, maxLines = 1, overflow = TextOverflow.Ellipsis)
            Text(sub, color = TextSecondary, fontSize = 12.sp, maxLines = 1, overflow = TextOverflow.Ellipsis)
        }
        Spacer(Modifier.width(12.dp))
        GlassToggle(checked)
    }
}

@Composable
private fun PwActionItem(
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
                title, color = if (destructive) BadText else TextPrimary,
                fontSize = 15.5.sp, maxLines = 1, overflow = TextOverflow.Ellipsis
            )
            if (sub != null) {
                Text(sub, color = TextSecondary, fontSize = 12.sp, maxLines = 2, overflow = TextOverflow.Ellipsis)
            }
        }
        if (value != null) {
            Spacer(Modifier.width(10.dp))
            Text(
                value,
                color = if (destructive) BadText else if (accentValue) style.accent else TextSecondary,
                fontSize = 14.sp,
                fontWeight = if (accentValue || destructive) FontWeight.SemiBold else FontWeight.Medium
            )
        }
    }
}

@Composable
private fun CredentialRow(
    cred: SavedCredential,
    isDuplicate: Boolean,
    breachCount: Int,
    onCopyUser: () -> Unit,
    onCopyPass: () -> Unit,
    onOpen: () -> Unit,
    onEdit: () -> Unit,
    onDelete: () -> Unit
) {
    var expanded by remember(cred.id) { mutableStateOf(false) }
    var revealed by remember(cred.id) { mutableStateOf(false) }
    val strength = remember(cred.password) { PasswordVault.evaluateStrength(cred.password) }
    val strengthColor = when (strength.score) {
        0, 1 -> BadText
        2 -> Color(0xFFFF9F0A)
        else -> Good
    }

    Column(Modifier.fillMaxWidth()) {
        Row(
            Modifier
                .fillMaxWidth()
                .clickableHaptic { expanded = !expanded }
                .padding(horizontal = 14.dp, vertical = 11.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            SiteBadge(cred.host, 34.dp)
            Spacer(Modifier.width(11.dp))
            Column(Modifier.weight(1f)) {
                Text(cred.host, color = TextPrimary, fontSize = 15.sp, fontWeight = FontWeight.SemiBold, maxLines = 1, overflow = TextOverflow.Ellipsis)
                Text(
                    cred.username.ifBlank { "No username" },
                    color = TextSecondary, fontSize = 12.5.sp, maxLines = 1, overflow = TextOverflow.Ellipsis
                )
                if (breachCount > 0 || isDuplicate || strength.score <= 1) {
                    Spacer(Modifier.height(3.dp))
                    Row(horizontalArrangement = Arrangement.spacedBy(5.dp)) {
                        if (breachCount > 0) PwMiniBadge("Breached", BadText)
                        if (isDuplicate) PwMiniBadge("Reused", Color(0xFFFF9F0A))
                        if (strength.score <= 1) PwMiniBadge(strength.label, BadText)
                    }
                }
            }
            GlassIconButton(AppleIcons.ContentCopy, "Copy password", onClick = onCopyPass, size = 32.dp, iconSize = 15.dp, filled = false)
        }
        AnimatedVisibility(visible = expanded) {
            Column(
                Modifier.fillMaxWidth().padding(start = 14.dp, end = 14.dp, bottom = 12.dp),
                verticalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                Row(
                    Modifier
                        .fillMaxWidth()
                        .clip(RoundedCornerShape(12.dp))
                        .background(TextPrimary.copy(alpha = 0.06f), RoundedCornerShape(12.dp))
                        .padding(horizontal = 10.dp, vertical = 8.dp),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Column(Modifier.weight(1f)) {
                        Text(
                            if (revealed) cred.password else "•".repeat(cred.password.length.coerceIn(8, 18)),
                            color = TextPrimary, fontSize = 13.5.sp, fontWeight = FontWeight.Medium, maxLines = 2
                        )
                        Text(
                            "${strength.label} · ${strength.hint}",
                            color = strengthColor, fontSize = 11.sp, fontWeight = FontWeight.Medium
                        )
                    }
                    GlassPillButton(if (revealed) "Hide" else "Show", onClick = { revealed = !revealed })
                }
                Row(
                    Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()),
                    horizontalArrangement = Arrangement.spacedBy(6.dp)
                ) {
                    GlassPillButton("Open site", onClick = onOpen)
                    if (cred.username.isNotBlank()) GlassPillButton("Copy user", onClick = onCopyUser)
                    GlassPillButton("Copy pass", onClick = onCopyPass, accent = true)
                    GlassPillButton("Edit", onClick = onEdit)
                    GlassPillButton("Delete", onClick = onDelete, accentColor = Bad)
                }
            }
        }
    }
}

@Composable
private fun PwMiniBadge(text: String, color: Color) {
    Box(
        Modifier
            .clip(Capsule)
            .background(color.copy(alpha = 0.16f), Capsule)
            .padding(horizontal = 7.dp, vertical = 2.dp)
    ) {
        Text(text, color = color, fontSize = 10.sp, fontWeight = FontWeight.Bold, maxLines = 1)
    }
}

@Composable
private fun PasswordGeneratorCard(onCopy: (String) -> Unit) {
    val style = LocalGlassStyle.current
    var len by remember { mutableIntStateOf(20) }
    var upper by remember { mutableStateOf(true) }
    var digits by remember { mutableStateOf(true) }
    var symbols by remember { mutableStateOf(true) }
    var generated by remember { mutableStateOf(PasswordVault.generate(20, true, true, true, true)) }
    val strength = remember(generated) { PasswordVault.evaluateStrength(generated) }

    fun regen() { generated = PasswordVault.generate(len, upper, true, digits, symbols) }

    Column(
        Modifier
            .fillMaxWidth()
            .groupedSurface(CardShape, reactive = true)
            .padding(14.dp),
        verticalArrangement = Arrangement.spacedBy(10.dp)
    ) {
        Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
            Text("Password generator", color = TextPrimary, fontSize = 15.sp, fontWeight = FontWeight.Bold, modifier = Modifier.weight(1f))
            PwMiniBadge(strength.label, if (strength.score >= 3) Good else Color(0xFFFF9F0A))
        }
        Box(
            Modifier
                .fillMaxWidth()
                .clip(RoundedCornerShape(14.dp))
                .background(TextPrimary.copy(alpha = 0.08f), RoundedCornerShape(14.dp))
                .padding(horizontal = 12.dp, vertical = 10.dp)
        ) {
            Text(generated, color = TextPrimary, fontSize = 14.5.sp, fontWeight = FontWeight.SemiBold, maxLines = 2)
        }
        Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
            Text("Length", color = TextSecondary, fontSize = 13.sp, modifier = Modifier.weight(1f))
            GlassIconButton(AppleIcons.Remove, "Shorter", onClick = { len = (len - 2).coerceAtLeast(10); regen() }, size = 30.dp, iconSize = 15.dp, filled = false)
            Text("$len", color = style.accent, fontSize = 14.sp, fontWeight = FontWeight.Bold, modifier = Modifier.padding(horizontal = 10.dp))
            GlassIconButton(AppleIcons.Add, "Longer", onClick = { len = (len + 2).coerceAtMost(32); regen() }, size = 30.dp, iconSize = 15.dp, filled = false)
        }
        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(6.dp)) {
            listOf(
                Triple("A-Z", upper) { upper = !upper; regen() },
                Triple("0-9", digits) { digits = !digits; regen() },
                Triple("!@#", symbols) { symbols = !symbols; regen() }
            ).forEach { (lbl, on, toggle) ->
                Box(
                    Modifier
                        .weight(1f)
                        .clip(Capsule)
                        .background(if (on) style.accent else TextPrimary.copy(alpha = 0.09f), Capsule)
                        .clickableHaptic(kind = Hx.TICK, onClick = toggle)
                        .padding(vertical = 6.dp),
                    contentAlignment = Alignment.Center
                ) {
                    Text(lbl, color = if (on) Color.White else TextPrimary, fontSize = 12.sp, fontWeight = FontWeight.SemiBold)
                }
            }
        }
        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            GlassPillButton("Regenerate", onClick = { regen() }, modifier = Modifier.weight(1f))
            GlassPillButton("Copy", onClick = { onCopy(generated) }, accent = true, modifier = Modifier.weight(1f))
        }
    }
}

@Composable
private fun CredentialEditorDialog(
    initial: SavedCredential?,
    onSave: (host: String, user: String, password: String) -> Unit,
    onDismiss: () -> Unit
) {
    val style = LocalGlassStyle.current
    var host by remember(initial) { mutableStateOf(initial?.host.orEmpty()) }
    var user by remember(initial) { mutableStateOf(initial?.username.orEmpty()) }
    var pass by remember(initial) { mutableStateOf(initial?.password.orEmpty()) }
    val strength = remember(pass) { PasswordVault.evaluateStrength(pass) }

    BackHandler(enabled = true) { onDismiss() }
    Box(
        Modifier
            .fillMaxSize()
            .background(scrim(0.46f))
            .clickable(remember { MutableInteractionSource() }, null) { onDismiss() },
        contentAlignment = Alignment.Center
    ) {
        Column(
            Modifier
                .padding(horizontal = 20.dp)
                .widthIn(max = 360.dp)
                .liquidGlass(CardShape, 1.24f, 0.06f, reactive = false, blurProgress = { 1f })
                .clickable(remember { MutableInteractionSource() }, null) {}
                .padding(16.dp),
            verticalArrangement = Arrangement.spacedBy(10.dp)
        ) {
            Text(if (initial == null) "Add login" else "Edit login", color = TextPrimary, fontSize = 16.sp, fontWeight = FontWeight.Bold)
            PwInputBox("Website (e.g. github.com)", host) { host = it }
            PwInputBox("Username or email", user) { user = it }
            PwInputBox("Password", pass) { pass = it }
            Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                Text(
                    if (pass.isEmpty()) "Enter or generate a strong password" else "${strength.label} · ${strength.hint}",
                    color = if (strength.score >= 3) Good else TextSecondary,
                    fontSize = 11.5.sp,
                    modifier = Modifier.weight(1f)
                )
                GlassPillButton("Generate", onClick = { pass = PasswordVault.generate(20) })
            }
            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp, Alignment.End)) {
                GlassPillButton("Cancel", onClick = onDismiss)
                GlassPillButton("Save", onClick = { onSave(host, user, pass) }, accent = true)
            }
        }
    }
}

@Composable
private fun PwInputBox(placeholder: String, value: String, onChange: (String) -> Unit) {
    val style = LocalGlassStyle.current
    Box(
        Modifier
            .fillMaxWidth()
            .glassTile(RoundedCornerShape(12.dp), 0.12f)
            .padding(horizontal = 12.dp, vertical = 9.dp)
    ) {
        if (value.isEmpty()) Text(placeholder, color = TextTertiary, fontSize = 13.5.sp)
        BasicTextField(
            value = value,
            onValueChange = onChange,
            singleLine = true,
            textStyle = TextStyle(color = TextPrimary, fontSize = 13.5.sp),
            cursorBrush = SolidColor(style.accent),
            modifier = Modifier.fillMaxWidth()
        )
    }
}

// ── In-Browser Floating Autofill / Generate Pill, Quick Vault & Save Prompt ──

@Composable
internal fun PasswordAutofillBar(
    s: BrowserState,
    banner: AutofillBannerState?,
    modifier: Modifier = Modifier
) {
    val style = LocalGlassStyle.current
    AnimatedVisibility(
        visible = banner != null,
        modifier = modifier,
        enter = fadeIn(tween(130)) + slideInVertically { it / 2 },
        exit = fadeOut(tween(100)) + slideOutVertically { it / 2 }
    ) {
        if (banner != null) {
            Row(
                Modifier
                    .widthIn(max = 560.dp)
                    .fillMaxWidth()
                    .liquidGlass(Capsule, 1.18f, 0.04f, reactive = true)
                    .padding(horizontal = 8.dp, vertical = 6.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(6.dp)
            ) {
                Icon(AppleIcons.Lock, null, tint = style.accent, modifier = Modifier.size(16.dp))
                Row(
                    Modifier.weight(1f).horizontalScroll(rememberScrollState()),
                    horizontalArrangement = Arrangement.spacedBy(6.dp),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    banner.matches.take(4).forEach { cred ->
                        val chipLabel = when {
                            cred.username.isNotBlank() -> cred.username
                            else -> cred.host
                        }
                        Box(
                            Modifier
                                .clip(Capsule)
                                .background(style.accent.copy(alpha = 0.22f), Capsule)
                                .border(0.75.dp, style.accent.copy(alpha = 0.50f), Capsule)
                                .clickableHaptic(kind = Hx.TAP) { s.autofillCredential(banner.tabId, cred) }
                                .padding(horizontal = 10.dp, vertical = 6.dp)
                        ) {
                            Text(
                                chipLabel,
                                color = TextPrimary, fontSize = 12.sp, fontWeight = FontWeight.SemiBold, maxLines = 1
                            )
                        }
                    }
                    if (banner.focusKind == 2 || (banner.focusKind == 1 && banner.matches.isEmpty())) {
                        Box(
                            Modifier
                                .clip(Capsule)
                                .background(Good.copy(alpha = 0.18f), Capsule)
                                .border(0.7.dp, Good.copy(alpha = 0.45f), Capsule)
                                .clickableHaptic(kind = Hx.TAP) { s.suggestAndFillStrongPassword(banner.tabId) }
                                .padding(horizontal = 10.dp, vertical = 6.dp)
                        ) {
                            Text("Generate", color = GoodText, fontSize = 12.sp, fontWeight = FontWeight.SemiBold, maxLines = 1)
                        }
                    }
                    Box(
                        Modifier
                            .clip(Capsule)
                            .background(TextPrimary.copy(alpha = 0.10f), Capsule)
                            .border(0.7.dp, Separator, Capsule)
                            .clickableHaptic(kind = Hx.TAP) { s.openQuickVaultPicker(banner.tabId) }
                            .padding(horizontal = 10.dp, vertical = 6.dp)
                    ) {
                        Text("Vault", color = TextPrimary, fontSize = 12.sp, fontWeight = FontWeight.Medium, maxLines = 1)
                    }
                }
                GlassIconButton(
                    AppleIcons.Close, "Dismiss autofill",
                    onClick = { s.autofillBanner = null },
                    size = 28.dp, iconSize = 14.dp, filled = false
                )
            }
        }
    }
}

/** In-browser searchable Vault Picker: lets the user 1-tap fill ANY saved login into the active webpage. */
@Composable
internal fun QuickVaultPickerDialog(
    s: BrowserState,
    tabId: Int,
    onDismiss: () -> Unit
) {
    val ctx = LocalContext.current
    val style = LocalGlassStyle.current
    var q by remember { mutableStateOf("") }
    val results = remember(q, PasswordVault.version) { PasswordVault.search(ctx, q) }

    BackHandler(enabled = true) { onDismiss() }
    Box(
        Modifier
            .fillMaxSize()
            .background(scrim(0.46f))
            .clickable(remember { MutableInteractionSource() }, null) { onDismiss() },
        contentAlignment = Alignment.Center
    ) {
        Column(
            Modifier
                .padding(horizontal = 18.dp, vertical = 24.dp)
                .widthIn(max = 370.dp)
                .fillMaxWidth()
                .liquidGlass(CardShape, 1.24f, 0.06f, reactive = false, blurProgress = { 1f })
                .clickable(remember { MutableInteractionSource() }, null) {}
                .padding(14.dp),
            verticalArrangement = Arrangement.spacedBy(10.dp)
        ) {
            Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                Icon(AppleIcons.Lock, null, tint = style.accent, modifier = Modifier.size(18.dp))
                Spacer(Modifier.width(8.dp))
                Text("Fill from Vault", color = TextPrimary, fontSize = 15.5.sp, fontWeight = FontWeight.Bold, modifier = Modifier.weight(1f))
                GlassPillButton("Generate", onClick = { s.suggestAndFillStrongPassword(tabId) })
                Spacer(Modifier.width(4.dp))
                GlassIconButton(AppleIcons.Close, "Close", onClick = onDismiss, size = 28.dp, iconSize = 14.dp, filled = false)
            }
            PwInputBox("Search site or username…", q) { q = it }
            if (results.isEmpty()) {
                Text(
                    if (q.isBlank()) "No saved logins yet." else "No matching logins.",
                    color = TextSecondary, fontSize = 13.sp,
                    modifier = Modifier.padding(vertical = 14.dp, horizontal = 4.dp)
                )
            } else {
                Column(
                    Modifier
                        .fillMaxWidth()
                        .height(240.dp)
                        .verticalScroll(rememberScrollState()),
                    verticalArrangement = Arrangement.spacedBy(6.dp)
                ) {
                    results.take(40).forEach { cred ->
                        Row(
                            Modifier
                                .fillMaxWidth()
                                .clip(RoundedCornerShape(14.dp))
                                .background(TextPrimary.copy(alpha = 0.07f), RoundedCornerShape(14.dp))
                                .clickableHaptic(kind = Hx.TAP) {
                                    s.autofillCredential(tabId, cred, bypassBio = true)
                                }
                                .padding(horizontal = 10.dp, vertical = 9.dp),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(10.dp)
                        ) {
                            SiteBadge(cred.host, 30.dp)
                            Column(Modifier.weight(1f)) {
                                Text(cred.host, color = TextPrimary, fontSize = 14.sp, fontWeight = FontWeight.SemiBold, maxLines = 1, overflow = TextOverflow.Ellipsis)
                                Text(cred.username.ifBlank { "No username" }, color = TextSecondary, fontSize = 12.sp, maxLines = 1, overflow = TextOverflow.Ellipsis)
                            }
                            Text("Fill", color = style.accent, fontSize = 12.5.sp, fontWeight = FontWeight.Bold)
                        }
                    }
                }
            }
        }
    }
}

@Composable
internal fun SavePasswordPromptCard(
    s: BrowserState,
    prompt: PendingPasswordPrompt?,
    modifier: Modifier = Modifier
) {
    val style = LocalGlassStyle.current
    AnimatedVisibility(
        visible = prompt != null,
        modifier = modifier,
        enter = fadeIn(tween(150)) + slideInVertically { -it / 2 },
        exit = fadeOut(tween(110)) + slideOutVertically { -it / 2 }
    ) {
        if (prompt != null) {
            var editedUser by remember(prompt) { mutableStateOf(prompt.username) }
            val strength = remember(prompt.password) { PasswordVault.evaluateStrength(prompt.password) }
            val stColor = when (strength.score) {
                0, 1 -> BadText
                2 -> Color(0xFFFF9F0A)
                else -> Good
            }
            Column(
                Modifier
                    .widthIn(max = 368.dp)
                    .fillMaxWidth()
                    .liquidGlass(CardShape, 1.22f, 0.05f, reactive = true)
                    .padding(14.dp),
                verticalArrangement = Arrangement.spacedBy(10.dp)
            ) {
                Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                    Box(Modifier.size(34.dp).glassTile(CircleShape, 0.18f, style.accent), contentAlignment = Alignment.Center) {
                        Icon(AppleIcons.Lock, null, tint = style.accent, modifier = Modifier.size(17.dp))
                    }
                    Column(Modifier.weight(1f)) {
                        Text(
                            if (prompt.isUpdate) "Update saved password?" else "Save password?",
                            color = TextPrimary, fontSize = 14.5.sp, fontWeight = FontWeight.Bold
                        )
                        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                            Text(prompt.host, color = TextSecondary, fontSize = 12.sp, maxLines = 1, overflow = TextOverflow.Ellipsis)
                            PwMiniBadge(strength.label, stColor)
                        }
                    }
                    GlassIconButton(
                        AppleIcons.Close, "Dismiss",
                        onClick = { s.pendingPasswordSave = null },
                        size = 28.dp, iconSize = 14.dp, filled = false
                    )
                }
                PwInputBox("Username or email (optional)", editedUser) { editedUser = it }
                Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    GlassPillButton("Never", onClick = { s.neverSavePasswordPrompt(prompt) })
                    Spacer(Modifier.weight(1f))
                    GlassPillButton("Not now", onClick = { s.pendingPasswordSave = null })
                    GlassPillButton(
                        if (prompt.isUpdate) "Update" else "Save",
                        onClick = { s.confirmSavePasswordPrompt(prompt.copy(username = editedUser.trim())) },
                        accent = true
                    )
                }
            }
        }
    }
}
