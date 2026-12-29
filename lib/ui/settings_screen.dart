import 'dart:async';
import 'dart:typed_data';
import 'package:flutter/material.dart';
import 'package:flutter/services.dart';
import '../core/browser_controller.dart';
import '../core/cloud_backup_service.dart';
import '../core/engines/media_tools_engine.dart';
import '../core/engines/player_prefs_engine.dart';
import '../core/engines/personalization_engine.dart';
import '../core/extractors/universal_extractor.dart';
import '../core/social_extractor.dart';
import '../core/browser_models.dart';
import '../core/lang_service.dart';
import '../core/engines/app_log.dart';
import '../core/engines/perf_tools.dart';
import '../core/native_bridge.dart';
import '../theme/apple_icons.dart';
import '../theme/aurex_components.dart';
import '../theme/aurex_logo.dart';
import '../theme/aurex_theme.dart';
import '../theme/expanding_search_fab.dart';
import '../theme/glass_fx.dart';
import '../theme/swipe_action_row.dart';
import 'aurex_toolbar.dart';
import 'dark_mode_sheet.dart';
import 'installed_webapps_screen.dart';
import 'media_hub_screen.dart';
import 'privacy_dashboard_screen.dart';
import 'sponsor_block_screen.dart';

Future<void> _performGoogleSignIn(BuildContext context, BrowserController ctrl) async {
  final res = await ctrl.signInGoogle();
  if (res.ok && context.mounted) {
    await showGoogleLoginSuccessDialog(
      context,
      name: res.account.name,
      email: res.account.email,
      photoUrl: res.account.photoUrl,
      accent: ctrl.accentColor,
    );
  }
}

const Color _cBlue = Color(0xFF0A84FF);
const Color _cPurple = Color(0xFF7D5CFF);
const Color _cTeal = Color(0xFF12A38F);
const Color _cGreen = Color(0xFF30B050);
const Color _cOrange = Color(0xFFFF6A1A);
const Color _cRed = Color(0xFFFF3B30);
const Color _cGray = Color(0xFF8E8E93);

String _fmtBackupTime(int ms) {
  final dt = DateTime.fromMillisecondsSinceEpoch(ms);
  final now = DateTime.now();
  final diff = now.difference(dt);
  if (diff.inSeconds < 60 && !diff.isNegative) return 'Just now';
  if (diff.inMinutes < 60 && !diff.isNegative) return '${diff.inMinutes}m ago';
  final today = DateTime(now.year, now.month, now.day);
  final thatDay = DateTime(dt.year, dt.month, dt.day);
  final dayDiff = today.difference(thatDay).inDays;
  if (dayDiff == 0) {
    if (diff.inHours < 6 && !diff.isNegative) return '${diff.inHours}h ago';
    final h12 = dt.hour == 0 ? 12 : (dt.hour > 12 ? dt.hour - 12 : dt.hour);
    final m = dt.minute.toString().padLeft(2, '0');
    final ap = dt.hour >= 12 ? 'PM' : 'AM';
    return '$h12:$m $ap';
  }
  if (dayDiff == 1) return 'Yesterday';
  const months = ['Jan', 'Feb', 'Mar', 'Apr', 'May', 'Jun', 'Jul', 'Aug', 'Sep', 'Oct', 'Nov', 'Dec'];
  final mon = months[(dt.month - 1).clamp(0, 11)];
  return dt.year == now.year ? '$mon ${dt.day}' : '$mon ${dt.day}, ${dt.year}';
}

/// Exact iOS 27 Glass Settings Root:
/// 36dp `<` + 23sp bold `Settings` + 36dp Search circle, followed by 3 clean grouped inset glass cards.
class SettingsScreen extends StatefulWidget {
  final BrowserController ctrl;
  const SettingsScreen({super.key, required this.ctrl});

  @override
  State<SettingsScreen> createState() => _SettingsScreenState();
}

class _SettingsScreenState extends State<SettingsScreen> {
  String _query = '';
  int _installedWebAppsCount = 0;
  final ExpandingSearchFabController _searchFabCtrl = ExpandingSearchFabController();

  @override
  void initState() {
    super.initState();
    unawaited(_refreshInstalledWebAppsCount());
    // Defer profile refresh until after the 380ms route slide settles so zero
    // platform-channel / notifyListeners work competes with push frames.
    Future<void>.delayed(const Duration(milliseconds: 420), () {
      if (mounted) widget.ctrl.refreshGoogleProfileIfNeeded();
    });
  }

  Future<void> _refreshInstalledWebAppsCount() async {
    final items = await NativeBridge.getInstalledWebApps();
    if (!mounted || items.length == _installedWebAppsCount) return;
    setState(() => _installedWebAppsCount = items.length);
  }

  @override
  void dispose() {
    _searchFabCtrl.dispose();
    super.dispose();
  }

  Future<void> _push(Widget page) {
    return Navigator.push(context, AurexPageRoute.push(page));
  }

  @override
  Widget build(BuildContext context) {
    final ctrl = widget.ctrl;
    final p = AurexPalette.of(context);

    return AnimatedBuilder(
      animation: Listenable.merge([ctrl.settingsRevision, ctrl.playerPrefs]),
      builder: (context, _) {
        final accent = ctrl.accentColor;
        final acc = ctrl.cloudAccount;
        final holdShortcutsOn = ctrl.holdTabsNewTab || ctrl.holdBookmarkList || ctrl.holdNewTabPrivate || ctrl.holdMenuSettings;
        final gesturesOn = [
          ctrl.pullToRefresh,
          ctrl.swipeLinkTabSwitch,
          ctrl.swipeTabClose,
          holdShortcutsOn,
        ].where((v) => v).length;
        final pcfgRoot = ctrl.playerPrefs.config;

        final googleAccountRow = SettingsRow(
          icon: AppleIcons.user,
          iconColor: _cBlue,
          title: acc.connected && acc.name.isNotEmpty ? acc.name : 'Google account',
          value: acc.connected ? (acc.email.isNotEmpty ? acc.email : 'Synced') : 'Backup and sync',
          chevron: true,
          onTap: () => _push(BackupRestoreScreen(ctrl: ctrl)),
        );

        final aurexPlayerRow = GlowPress(
          radius: 0,
          scaleOnPress: false,
          haptic: false,
          onTap: () {
            AurexHaptics.windowOpen();
            NativeBridge.openAurexPlayerWindow();
          },
          child: Padding(
            padding: const EdgeInsets.symmetric(horizontal: 16, vertical: 12),
            child: Row(
              children: [
                const AurexPlayerLogo(size: 34, shape: AurexLogoShape.circle),
                const SizedBox(width: 12),
                Expanded(
                  child: Column(
                    crossAxisAlignment: CrossAxisAlignment.start,
                    children: [
                      Text(
                        'Aurex Player',
                        style: TextStyle(
                          color: p.textPrimary,
                          fontSize: 16.5,
                          fontWeight: FontWeight.w600,
                          letterSpacing: -0.25,
                        ),
                      ),
                      const SizedBox(height: 1),
                      Text(
                        'Videos, music & playlists',
                        style: TextStyle(color: p.textSecondary, fontSize: 12.2),
                        maxLines: 1,
                        overflow: TextOverflow.ellipsis,
                      ),
                    ],
                  ),
                ),
                const SizedBox(width: 8),
                AppleIcon(AppleIcons.chevronRight, size: 18.5, color: p.textTertiary.withValues(alpha: 0.55)),
              ],
            ),
          ),
        );

        final appearanceRow = SettingsRow(
          icon: AppleIcons.palette,
          iconColor: const Color(0xFFAF52DE),
          title: ctrl.t('Appearance'),
          chevron: true,
          onTap: () {
            unawaited(ctrl.refreshIslandCapabilities());
            _push(AppearanceSettingsScreen(ctrl: ctrl));
          },
        );

        final toolbarRow = SettingsRow(
          icon: AppleIcons.toolbarBar,
          iconColor: const Color(0xFF32ADE6),
          title: ctrl.t('Toolbar'),
          value: '${ctrl.toolbarItems.length}',
          chevron: true,
          onTap: () => _push(ToolbarCustomizerScreen(ctrl: ctrl)),
        );

        final menuRow = SettingsRow(
          icon: AppleIcons.moreVert,
          iconColor: _cGray,
          title: ctrl.t('Menu'),
          value: '${ctrl.menuListOrder.length}',
          chevron: true,
          onTap: () => _push(MenuCustomizerScreen(ctrl: ctrl)),
        );

        final gesturesRow = SettingsRow(
          icon: AppleIcons.swipe,
          iconColor: const Color(0xFFFF9F0A),
          title: ctrl.t('Gestures'),
          value: '$gesturesOn on',
          chevron: true,
          onTap: () => _push(GesturesSettingsScreen(ctrl: ctrl)),
        );

        final languageRow = SettingsRow(
          icon: AppleIcons.language,
          iconColor: _cBlue,
          title: ctrl.t('Language'),
          value: ctrl.lang.effectiveAppLang.nativeName,
          chevron: true,
          onTap: () => _push(LanguageSettingsScreen(ctrl: ctrl)),
        );

        final privacyRow = SettingsRow(
          icon: AppleIcons.shield,
          iconColor: const Color(0xFF34C759),
          title: ctrl.t('Privacy'),
          value: ctrl.adblock ? 'Adblock on' : 'Adblock off',
          chevron: true,
          onTap: () => _push(PrivacyDashboardScreen(ctrl: ctrl)),
        );

        final downloadsRow = SettingsRow(
          icon: AppleIcons.download,
          iconColor: _cBlue,
          title: ctrl.t('Downloads'),
          value: ctrl.videoDownload ? null : 'Video off',
          chevron: true,
          onTap: () => _push(DownloadSettingsScreen(ctrl: ctrl)),
        );

        final mediaRow = SettingsRow(
          icon: AppleIcons.playCircle,
          iconColor: const Color(0xFFFF453A),
          title: 'Media & Player',
          value: '${pcfgRoot.doubleTapSeekSec}s · ${PlayerPrefsEngine.holdSpeedLabel(pcfgRoot.holdSpeed)}',
          chevron: true,
          onTap: () => _push(MediaSettingsScreen(ctrl: ctrl)),
        );

        final generalRow = SettingsRow(
          icon: AppleIcons.settings,
          iconColor: _cGray,
          title: ctrl.t('General'),
          chevron: true,
          onTap: () => _push(GeneralSettingsScreen(ctrl: ctrl)),
        );

        final installedWebAppsRow = SettingsRow(
          icon: AppleIcons.addHome,
          iconColor: _cPurple,
          title: 'Installed Web Apps',
          value: '$_installedWebAppsCount',
          chevron: true,
          onTap: () => _push(InstalledWebAppsScreen(ctrl: ctrl)).then((_) => _refreshInstalledWebAppsCount()),
        );

        final aboutRow = SettingsRow(
          icon: AppleIcons.info,
          iconColor: _cBlue,
          title: ctrl.t('About'),
          chevron: true,
          onTap: () => _push(AboutSettingsScreen(ctrl: ctrl)),
        );

        final allEntries = <({String keys, Widget row})>[
          (
            keys: 'google account cloud backup restore drive sync export import axb appdata',
            row: googleAccountRow,
          ),
          (
            keys: 'aurex player media hub videos music audio playlists vault',
            row: aurexPlayerRow,
          ),
          (
            keys: 'appearance theme auto light dark glass tint strength background glow text size reduced motion haptics feel tactile accent color wallpaper compact ${ctrl.systemIslandSupported ? 'dynamic island ' : ''}oled dark websites studio sepia warmth contrast brightness schedule bold text',
            row: appearanceRow,
          ),
          (
            keys: 'toolbar icons position top bottom single double row left right overlay floating customize',
            row: toolbarRow,
          ),
          (
            keys: 'menu window customize reorder hide show tools popup items action list',
            row: menuRow,
          ),
          (
            keys: 'gestures swipe address bar pull refresh auto hide hibernate sleep idle tabs',
            row: gesturesRow,
          ),
          (
            keys: 'language 36 offline glossary translation hindi arabic spanish french website app language',
            row: languageRow,
          ),
          (
            keys: 'privacy security adblock popup cookie third party tracker gpc dnt fingerprint shield adult filter https doh dns permission auto reset filter lists lock private biometric hidden distracting items distraction hide elements',
            row: privacyRow,
          ),
          (
            keys: 'downloads wifi only speed limit concurrent queue schedule night parallel parts chunks 1dm best quality video detect hls file visibility delete local storage hidden',
            row: downloadsRow,
          ),
          (
            keys: 'media player settings playback aurex player fullscreen video quality auto landscape online watch history media button fab download background play auto pip picture in picture sponsorblock launcher icon remember speed brightness volume resume double tap seek hold swipe gestures auto play next',
            row: mediaRow,
          ),
          (
            keys: 'general search engine new tab mode homepage auto close tabs open in apps network aware default browser custom tabs clear on exit history cookies cache diagnostics crashvault ram reset defaults',
            row: generalRow,
          ),
          if (_installedWebAppsCount > 0)
            (
              keys: 'installed web apps shortcuts pwa home screen links',
              row: installedWebAppsRow,
            ),
          (
            keys: 'about aurex version auto update check github credits license gpl copy crash logs',
            row: aboutRow,
          ),
        ];

        final filteredRows = _query.isEmpty
            ? const <Widget>[]
            : allEntries
                .where((e) => _query.split(' ').where((w) => w.isNotEmpty).every((w) => e.keys.contains(w)))
                .map((e) => e.row)
                .toList();

        return PopScope(
          canPop: _query.isEmpty && !_searchFabCtrl.expanded,
          onPopInvokedWithResult: (didPop, _) {
            if (didPop) return;
            if (_query.isNotEmpty || _searchFabCtrl.expanded) {
              AurexHaptics.tick();
              _searchFabCtrl.requestClose();
              if (_query.isNotEmpty) setState(() => _query = '');
            }
          },
          child: AurexGlassScaffold(
            title: ctrl.t('Settings'),
            onClose: () => Navigator.pop(context),
            dark: p.dark,
            pureOled: ctrl.pureOled,
            wallpaperId: ctrl.wallpaperId,
            bottomOverlay: ExpandingSearchFab(
              query: _query,
              onQuery: (v) => setState(() => _query = v.trim().toLowerCase()),
              placeholder: ctrl.t('Search settings'),
              accent: accent,
              controller: _searchFabCtrl,
            ),
            body: AurexScrollEdgeWrapper(
              child: Builder(
                builder: (listCtx) {
                  final listItems = <Widget>[
                    ...(_query.isNotEmpty
                        ? [
                                        if (filteredRows.isEmpty)
                                          Padding(
                                            padding: const EdgeInsets.symmetric(vertical: 42),
                                            child: AurexEmptyState(
                                              icon: AppleIcons.search,
                                              title: 'No matching settings',
                                              subtitle: 'Try searching for theme, privacy, downloads, or language.',
                                            ),
                                          )
                                        else
                                          SettingsGroup(children: filteredRows),
                                      ]
                                    : [
                                        // Card 1: Google Account Banner
                                        SettingsGroup(
                                          children: [
                                            GlowPress(
                                              radius: 0,
                                              scaleOnPress: false,
                                              haptic: false,
                                              onTap: () => _push(BackupRestoreScreen(ctrl: ctrl)),
                                              child: Padding(
                                                padding: const EdgeInsets.symmetric(horizontal: 16, vertical: 14),
                                                child: Row(
                                                  children: [
                                                    GoogleAccountAvatar(
                                                      connected: acc.connected,
                                                      name: acc.name,
                                                      email: acc.email,
                                                      photoUrl: acc.photoUrl,
                                                      size: acc.connected ? 56 : 48,
                                                      showSyncDot: acc.connected,
                                                    ),
                                                    const SizedBox(width: 14),
                                                    Expanded(
                                                      child: Column(
                                                        crossAxisAlignment: CrossAxisAlignment.start,
                                                        children: [
                                                          Text(
                                                            acc.connected
                                                                ? (acc.name.isNotEmpty ? acc.name : (acc.email.isNotEmpty ? acc.email.split('@').first : 'Google Account'))
                                                                : 'Sign in with Google',
                                                            style: TextStyle(
                                                              color: p.textPrimary,
                                                              fontSize: acc.connected ? 17.5 : 16.5,
                                                              fontWeight: FontWeight.w700,
                                                              letterSpacing: -0.3,
                                                            ),
                                                            maxLines: 1,
                                                            overflow: TextOverflow.ellipsis,
                                                          ),
                                                          const SizedBox(height: 2),
                                                          Text(
                                                            acc.connected ? acc.email : 'Back up settings, bookmarks & tabs',
                                                            style: TextStyle(color: p.textSecondary, fontSize: 12.5),
                                                            maxLines: 1,
                                                            overflow: TextOverflow.ellipsis,
                                                          ),
                                                          if (acc.connected) ...[
                                                            const SizedBox(height: 5),
                                                            Container(
                                                              padding: const EdgeInsets.symmetric(horizontal: 8.5, vertical: 2.5),
                                                              decoration: BoxDecoration(
                                                                color: (acc.lastBackupMs > 0 ? p.good : accent).withAlpha(38),
                                                                borderRadius: BorderRadius.circular(99),
                                                              ),
                                                              child: Row(
                                                                mainAxisSize: MainAxisSize.min,
                                                                children: [
                                                                  const GoogleDriveLogo(size: 12),
                                                                  const SizedBox(width: 5),
                                                                  Text(
                                                                    acc.lastBackupMs > 0 ? 'Synced · ${_fmtBackupTime(acc.lastBackupMs)}' : 'Google Drive connected',
                                                                    style: TextStyle(color: acc.lastBackupMs > 0 ? p.goodText : accent, fontSize: 11.5, fontWeight: FontWeight.w600),
                                                                  ),
                                                                ],
                                                              ),
                                                            ),
                                                          ],
                                                        ],
                                                      ),
                                                    ),
                                                    const SizedBox(width: 8),
                                                    if (!acc.connected)
                                                      GlassPillButton(
                                                        text: ctrl.googleSigningIn ? 'Signing in…' : 'Sign in',
                                                        leading: ctrl.googleSigningIn
                                                            ? const SizedBox(width: 14, height: 14, child: CircularProgressIndicator(strokeWidth: 2, color: Colors.white))
                                                            : const GoogleBrandBadge(size: 20, circular: true, child: GoogleBrandLogo(size: 12)),
                                                        accent: true,
                                                        accentColor: accent,
                                                        enabled: !ctrl.googleSigningIn,
                                                        padding: const EdgeInsets.symmetric(horizontal: 13, vertical: 8),
                                                        onTap: () => _performGoogleSignIn(context, ctrl),
                                                      )
                                                    else
                                                      AppleIcon(AppleIcons.chevronRight, size: 18.5, color: p.textTertiary.withValues(alpha: 0.55)),
                                                  ],
                                                ),
                                              ),
                                            ),
                                          ],
                                        ),
                                        const SizedBox(height: 12),

                                        // Card 2: Aurex Player
                                        SettingsGroup(children: [aurexPlayerRow]),
                                        const SizedBox(height: 12),

                                        // Card 3 (Group 1): Appearance, Toolbar, Menu, Gestures
                                        SettingsGroup(
                                          children: [
                                            appearanceRow,
                                            toolbarRow,
                                            menuRow,
                                            gesturesRow,
                                          ],
                                        ),
                                        const SizedBox(height: 12),

                                        // Card 4 (Group 2): Privacy, Downloads, Media & Player
                                        SettingsGroup(
                                          children: [
                                            privacyRow,
                                            downloadsRow,
                                            mediaRow,
                                          ],
                                        ),
                                        const SizedBox(height: 12),

                                        // Card 5 (Group 3): General, Installed Web Apps (if any), About
                                        SettingsGroup(
                                          children: [
                                            generalRow,
                                            if (_installedWebAppsCount > 0) installedWebAppsRow,
                                            aboutRow,
                                          ],
                                        ),
                                        const SizedBox(height: 18),
                                        Center(
                                          child: Row(
                                            mainAxisSize: MainAxisSize.min,
                                            children: [
                                              Text('Aurex · Built by AMAN ', style: TextStyle(color: p.textTertiary, fontSize: 12)),
                                              AppleIcon(AppleIcons.favorite, size: 12, color: const Color(0xFFFF453A)),
                                            ],
                                          ),
                                        ),
                                        ]),
                  ];
                  return ListView.builder(
                    scrollCacheExtent: const ScrollCacheExtent.pixels(480),
                    physics: const AurexBouncingScrollPhysics(parent: AlwaysScrollableScrollPhysics()),
                    padding: EdgeInsets.fromLTRB(14, AurexGlassScaffold.scrollTopPadding(listCtx), 14, MediaQuery.paddingOf(listCtx).bottom + 98),
                    itemCount: listItems.length,
                    itemBuilder: (_, i) => listItems[i],
                  );
                },
              ),
            ),
          ),
        );
      },
    );
  }
}

// ── Dedicated Sub-Page: Appearance (Exact iOS 27 Glass Board 1:1) ────────────

class AppearanceSettingsScreen extends StatelessWidget {
  final BrowserController ctrl;
  const AppearanceSettingsScreen({super.key, required this.ctrl});

  @override
  Widget build(BuildContext context) {
    final p = AurexPalette.of(context);
    return AnimatedBuilder(
      animation: ctrl.settingsRevision,
      builder: (context, _) {
        final dark = p.dark;
        final accent = ctrl.accentColor;

        final topPad = AurexGlassScaffold.scrollTopPadding(context);
        final botPad = MediaQuery.paddingOf(context).bottom + 36;
        return AurexGlassScaffold(
          title: ctrl.t('Appearance'),
          onClose: () => Navigator.pop(context),
          dark: dark,
          pureOled: ctrl.pureOled,
          wallpaperId: ctrl.wallpaperId,
          customImagePath: ctrl.customWallpaperPath,
          customDim: ctrl.wallpaperDim,
          customBlur: ctrl.wallpaperBlur,
          wallpaperRev: ctrl.wallpaperRev,
          body: AurexScrollEdgeWrapper(
            child: Builder(
              builder: (_) {
                final items = <Widget>[
                          DarkWebsitesThemeGroup(ctrl: ctrl),
                          const SizedBox(height: 18),
                          SettingsGroup(
                            header: 'DISPLAY',
                            children: [
                              GlassSwitchRow(
                                icon: AppleIcons.settings,
                                iconColor: _cGray,
                                title: ctrl.t('Compact interface'),
                                value: ctrl.compactUi,
                                onChanged: ctrl.setCompactUi,
                              ),
                              SettingsSliderRow(
                                icon: AppleIcons.sparkles,
                                iconColor: const Color(0xFF5856D6),
                                title: 'Glass',
                                value: ctrl.glassStrength,
                                min: 0.0,
                                max: 1.0,
                                valueText: '${(ctrl.glassStrength * 100).round()}%',
                                accent: accent,
                                onChanged: ctrl.setGlassStrength,
                              ),
                              SettingsSliderRow(
                                icon: AppleIcons.textFields,
                                iconColor: _cTeal,
                                title: 'Text',
                                value: ctrl.defaultTextZoom.clamp(60, 180).toDouble(),
                                min: 60.0,
                                max: 180.0,
                                valueText: '${ctrl.defaultTextZoom}%',
                                accent: accent,
                                onChanged: (v) {
                                  final z = (v / 5).round() * 5;
                                  if (z != ctrl.defaultTextZoom) {
                                    ctrl.defaultTextZoom = z.clamp(60, 180);
                                    ctrl.saveSettings();
                                    for (final w in ctrl.webControllers.values) {
                                      w.setTextZoom(ctrl.defaultTextZoom);
                                    }
                                    ctrl.notifyChanged();
                                  }
                                },
                              ),
                            ],
                          ),
                          const SizedBox(height: 18),
                          SettingsGroup(
                            header: 'START PAGE',
                            children: [
                              Padding(
                                padding: const EdgeInsets.fromLTRB(14, 14, 14, 14),
                                child: Column(
                                  crossAxisAlignment: CrossAxisAlignment.start,
                                  children: [
                                    Row(
                                      children: [
                                        Text(ctrl.t('Wallpaper'), style: TextStyle(color: p.textPrimary, fontSize: 15, fontWeight: FontWeight.w600)),
                                        const Spacer(),
                                        AurexSectionActionPill(
                                          label: ctrl.customWallpaperPath.isNotEmpty ? 'Change photo' : ctrl.t('Gallery'),
                                          showChevron: false,
                                          accent: accent,
                                          onTap: ctrl.pickCustomWallpaper,
                                        ),
                                      ],
                                    ),
                                    const SizedBox(height: 12),
                                    Row(
                                      children: [for (int idx = 0; idx < 3; idx++) ...[
                                        if (idx > 0) const SizedBox(width: 10),
                                        Expanded(
                                          child: Builder(builder: (_) {
                                            final wp = WallpaperPreset.all[idx];
                                            final sel = ctrl.customWallpaperPath.isEmpty && ctrl.wallpaperId == wp.id;
                                            return GlowPress(
                                              onTap: () {
                                                ctrl.wallpaperId = wp.id;
                                                if (ctrl.customWallpaperPath.isNotEmpty) {
                                                  ctrl.clearCustomWallpaper();
                                                } else {
                                                  ctrl.saveSettings();
                                                  ctrl.notifyThemeChanged();
                                                }
                                              },
                                              radius: 16,
                                              child: AnimatedContainer(
                                                duration: AurexMotion.fast,
                                                curve: AurexMotion.easeApple,
                                                height: 92,
                                                decoration: BoxDecoration(
                                                  borderRadius: BorderRadius.circular(16),
                                                  gradient: LinearGradient(
                                                    begin: const Alignment(-0.35, -1.0),
                                                    end: const Alignment(0.35, 1.0),
                                                    colors: dark ? [wp.dark1, wp.dark2, wp.dark3] : [wp.light1, wp.light2, wp.light3],
                                                  ),
                                                  border: Border.all(
                                                    color: sel ? accent : p.separator,
                                                    width: sel ? 2.2 : 0.7,
                                                  ),
                                                ),
                                                child: Stack(
                                                  children: [
                                                    if (sel)
                                                      Positioned(
                                                        top: 7,
                                                        right: 7,
                                                        child: Container(
                                                          width: 18,
                                                          height: 18,
                                                          decoration: BoxDecoration(
                                                            color: accent,
                                                            shape: BoxShape.circle,
                                                          ),
                                                          alignment: Alignment.center,
                                                          child: const AppleIcon(AppleIcons.check, size: 11, color: Colors.white),
                                                        ),
                                                      ),
                                                    Align(
                                                      alignment: Alignment.bottomCenter,
                                                      child: Padding(
                                                        padding: const EdgeInsets.only(bottom: 8),
                                                        child: Text(
                                                          wp.name,
                                                          style: TextStyle(
                                                            color: dark ? Colors.white : const Color(0xFF12141C),
                                                            fontSize: 12,
                                                            fontWeight: FontWeight.w600,
                                                            letterSpacing: -0.1,
                                                          ),
                                                        ),
                                                      ),
                                                    ),
                                                  ],
                                                ),
                                              ),
                                            );
                                          }),
                                        ),
                                      ]],
                                    ),
                                    if (ctrl.customWallpaperPath.isNotEmpty) ...[
                                      const SizedBox(height: 10),
                                      Row(
                                        children: [
                                          Expanded(
                                            child: Text('Custom photo active', style: TextStyle(color: p.textPrimary, fontSize: 13, fontWeight: FontWeight.w600)),
                                          ),
                                          AurexSectionActionPill(
                                            label: ctrl.t('Remove'),
                                            showChevron: false,
                                            accent: p.badText,
                                            onTap: ctrl.clearCustomWallpaper,
                                          ),
                                        ],
                                      ),
                                      Row(
                                        children: [
                                          ConstrainedBox(
                                            constraints: const BoxConstraints(minWidth: 40),
                                            child: Text('Dim', style: TextStyle(color: p.textPrimary, fontSize: 14, fontWeight: FontWeight.w500)),
                                          ),
                                          const SizedBox(width: 12),
                                          Expanded(
                                            child: GlassSlider(
                                              value: ctrl.wallpaperDim,
                                              min: 0.0,
                                              max: 0.75,
                                              accent: accent,
                                              onChanged: (v) {
                                                ctrl.wallpaperDim = v;
                                                ctrl.saveSettings();
                                                ctrl.notifyChanged();
                                              },
                                            ),
                                          ),
                                          const SizedBox(width: 8),
                                          SizedBox(
                                            width: 44,
                                            child: Text(
                                              '${(ctrl.wallpaperDim * 100).round()}%',
                                              textAlign: TextAlign.right,
                                              style: TextStyle(color: accent, fontSize: 13.5, fontWeight: FontWeight.w700, fontFeatures: const [FontFeature.tabularFigures()]),
                                            ),
                                          ),
                                        ],
                                      ),
                                      Row(
                                        children: [
                                          ConstrainedBox(
                                            constraints: const BoxConstraints(minWidth: 40),
                                            child: Text('Blur', style: TextStyle(color: p.textPrimary, fontSize: 14, fontWeight: FontWeight.w500)),
                                          ),
                                          const SizedBox(width: 12),
                                          Expanded(
                                            child: GlassSlider(
                                              value: ctrl.wallpaperBlur,
                                              min: 0.0,
                                              max: 20.0,
                                              accent: accent,
                                              onChanged: (v) {
                                                ctrl.wallpaperBlur = v;
                                                ctrl.saveSettings();
                                                ctrl.notifyChanged();
                                              },
                                            ),
                                          ),
                                          const SizedBox(width: 8),
                                          SizedBox(
                                            width: 44,
                                            child: Text(
                                              '${ctrl.wallpaperBlur.round()}',
                                              textAlign: TextAlign.right,
                                              style: TextStyle(color: accent, fontSize: 13.5, fontWeight: FontWeight.w700, fontFeatures: const [FontFeature.tabularFigures()]),
                                            ),
                                          ),
                                        ],
                                      ),
                                    ],
                                  ],
                                ),
                              ),
                              GlassSwitchRow(
                                title: ctrl.t('Date'),
                                value: ctrl.showHomeDate,
                                onChanged: (v) {
                                  ctrl.showHomeDate = v;
                                  ctrl.saveSettings();
                                  ctrl.notifyChanged();
                                },
                              ),
                              GlassSwitchRow(
                                title: ctrl.t('Clock'),
                                value: ctrl.showHomeClock,
                                onChanged: (v) {
                                  ctrl.showHomeClock = v;
                                  ctrl.saveSettings();
                                  ctrl.notifyChanged();
                                },
                              ),
                              GlassSwitchRow(
                                title: ctrl.t('Bookmarks'),
                                value: ctrl.showHomeSites,
                                onChanged: (v) {
                                  ctrl.showHomeSites = v;
                                  ctrl.saveSettings();
                                  ctrl.notifyChanged();
                                },
                              ),
                              GlassSwitchRow(
                                title: ctrl.t('Frequently visited'),
                                value: ctrl.showHomeFrequent,
                                onChanged: (v) {
                                  ctrl.showHomeFrequent = v;
                                  ctrl.saveSettings();
                                  ctrl.notifyChanged();
                                },
                              ),
                              GlassSwitchRow(
                                title: ctrl.t('Recent history'),
                                value: ctrl.showRecent,
                                onChanged: (v) {
                                  ctrl.showRecent = v;
                                  ctrl.saveSettings();
                                  ctrl.notifyChanged();
                                },
                              ),
                              Padding(
                                padding: const EdgeInsets.fromLTRB(14, 12, 14, 14),
                                child: Column(
                                  crossAxisAlignment: CrossAxisAlignment.start,
                                  children: [
                                    Text('Accent colour', style: TextStyle(color: p.textPrimary, fontSize: 15, fontWeight: FontWeight.w500)),
                                    const SizedBox(height: 12),
                                    Row(
                                      mainAxisAlignment: MainAxisAlignment.spaceBetween,
                                      children: AurexAccents.redesignPresets.map((cVal) {
                                        final c = Color(cVal);
                                        final sel = ctrl.accentColorValue == cVal;
                                        return GlowPress(
                                          onTap: () {
                                            ctrl.accentColorValue = cVal;
                                            ctrl.saveSettings();
                                            ctrl.notifyThemeChanged();
                                          },
                                          radius: 22,
                                          child: Container(
                                            width: 44,
                                            height: 44,
                                            padding: const EdgeInsets.all(3),
                                            decoration: BoxDecoration(
                                              shape: BoxShape.circle,
                                              border: sel ? Border.all(color: c, width: 2.0) : null,
                                            ),
                                            child: Container(
                                              decoration: BoxDecoration(
                                                shape: BoxShape.circle,
                                                color: c,
                                                border: Border.all(color: Colors.white.withAlpha(150), width: 0.6),
                                              ),
                                            ),
                                          ),
                                        );
                                      }).toList(),
                                    ),
                                  ],
                                ),
                              ),
                            ],
                          ),
                          const SizedBox(height: 18),
                          SettingsGroup(
                            header: 'FEEL',
                            children: [
                              SettingsChoiceRow(
                                icon: AppleIcons.vibration,
                                iconColor: _cOrange,
                                title: 'Haptics',
                                options: const ['Off', 'Light', 'Med', 'High'],
                                selected: ctrl.hapticsEnabled ? ctrl.hapticLevel.clamp(1, 3) : 0,
                                accent: accent,
                                segmentWidth: 196.0,
                                onSelect: (idx) => ctrl.setHapticsSettings(
                                  enabled: idx > 0,
                                  level: idx == 0 ? ctrl.hapticLevel : idx,
                                ),
                              ),
                              GlassSwitchRow(
                                icon: AppleIcons.bolt,
                                iconColor: _cTeal,
                                title: 'Reduced motion',
                                value: ctrl.reducedMotion,
                                onChanged: (v) => ctrl.setReducedMotion(v),
                              ),
                              if (ctrl.systemIslandSupported)
                                GlassSwitchRow(
                                  icon: AppleIcons.dynamicIsland,
                                  iconColor: const Color(0xFF2C2C2E),
                                  title: 'Dynamic Island',
                                  value: ctrl.dynamicIsland,
                                  onChanged: (v) async {
                                    ctrl.setDynamicIsland(v);
                                    if (v) {
                                      await NativeBridge.ensureNotificationPermission();
                                      if (ctrl.supportsLiveUpdates && !ctrl.canPostLiveUpdates) {
                                        await NativeBridge.openLiveUpdatesSettings();
                                      }
                                      unawaited(ctrl.refreshIslandCapabilities());
                                    }
                                  },
                                ),
                            ],
                          ),
                ];
                return ListView.builder(
                  scrollCacheExtent: const ScrollCacheExtent.pixels(480),
                  physics: const AurexBouncingScrollPhysics(parent: AlwaysScrollableScrollPhysics()),
                  padding: EdgeInsets.fromLTRB(14, topPad, 14, botPad),
                  itemCount: items.length,
                  itemBuilder: (_, i) => items[i],
                );
              },
            ),
          ),
        );
      },
    );
  }
}

// ── Dedicated Sub-Page: Gestures ─────────────────────────────────────────────

class GesturesSettingsScreen extends StatelessWidget {
  final BrowserController ctrl;
  const GesturesSettingsScreen({super.key, required this.ctrl});

  @override
  Widget build(BuildContext context) {
    final p = AurexPalette.of(context);
    return AnimatedBuilder(
      animation: ctrl.settingsRevision,
      builder: (context, _) {
        final topPad = AurexGlassScaffold.scrollTopPadding(context);
        final botPad = MediaQuery.paddingOf(context).bottom + 36;
        return AurexGlassScaffold(
          title: ctrl.t('Gestures'),
          onClose: () => Navigator.pop(context),
          dark: p.dark,
          pureOled: ctrl.pureOled,
          wallpaperId: ctrl.wallpaperId,
          body: AurexScrollEdgeWrapper(
            child: ListView(
              scrollCacheExtent: const ScrollCacheExtent.pixels(640),
              physics: const AurexBouncingScrollPhysics(parent: AlwaysScrollableScrollPhysics()),
              padding: EdgeInsets.fromLTRB(14, topPad, 14, botPad),
              children: [
                        SettingsGroup(
                          header: 'BROWSING',
                          children: [
                            GlassSwitchRow(
                              icon: AppleIcons.refresh,
                              iconColor: _cGreen,
                              title: ctrl.t('Pull to refresh'),
                              value: ctrl.pullToRefresh,
                              onChanged: (v) {
                                ctrl.pullToRefresh = v;
                                ctrl.pushPrivacyFlagsToAllTabs();
                              },
                            ),
                            GlassSwitchRow(
                              icon: AppleIcons.swipe,
                              iconColor: _cOrange,
                              title: ctrl.t('Swipe address bar'),
                              value: ctrl.swipeLinkTabSwitch,
                              onChanged: (v) {
                                ctrl.swipeLinkTabSwitch = v;
                                ctrl.saveSettings();
                                ctrl.notifyChanged();
                              },
                            ),
                            GlassSwitchRow(
                              icon: AppleIcons.close,
                              iconColor: _cRed,
                              title: ctrl.t('Swipe up on Tabs to close'),
                              value: ctrl.swipeTabClose,
                              onChanged: (v) {
                                ctrl.swipeTabClose = v;
                                ctrl.saveSettings();
                                ctrl.notifyChanged();
                              },
                            ),
                          ],
                        ),
                        const SizedBox(height: 18),
                        SettingsGroup(
                          header: 'SHORTCUTS',
                          children: [
                            GlassSwitchRow(
                              icon: AppleIcons.bolt,
                              iconColor: _cBlue,
                              title: 'Toolbar long-press shortcuts',
                              value: ctrl.holdTabsNewTab || ctrl.holdBookmarkList || ctrl.holdNewTabPrivate || ctrl.holdMenuSettings,
                              onChanged: (v) {
                                ctrl.holdTabsNewTab = v;
                                ctrl.holdBookmarkList = v;
                                ctrl.holdNewTabPrivate = v;
                                ctrl.holdMenuSettings = v;
                                ctrl.saveSettings();
                                ctrl.notifyChanged();
                              },
                            ),
                          ],
                        ),
              ],
            ),
          ),
        );
      },
    );
  }
}

// ── Dedicated Sub-Page: Download Settings ────────────────────────────────────

class DownloadSettingsScreen extends StatelessWidget {
  final BrowserController ctrl;
  const DownloadSettingsScreen({super.key, required this.ctrl});

  @override
  Widget build(BuildContext context) {
    final p = AurexPalette.of(context);
    return AnimatedBuilder(
      animation: Listenable.merge([ctrl.settingsRevision, ctrl.downloads]),
      builder: (context, _) {
        final accent = ctrl.accentColor;
        final speedLabel = ctrl.downloadSpeedLimitKbps <= 0
            ? 'Unlimited'
            : (ctrl.downloadSpeedLimitKbps >= 1024
                ? '${ctrl.downloadSpeedLimitKbps ~/ 1024} MB/s'
                : '${ctrl.downloadSpeedLimitKbps} KB/s');

        final topPad = AurexGlassScaffold.scrollTopPadding(context);
        final botPad = MediaQuery.paddingOf(context).bottom + 36;
        return AurexGlassScaffold(
          title: ctrl.t('Downloads'),
          onClose: () => Navigator.pop(context),
          dark: p.dark,
          pureOled: ctrl.pureOled,
          wallpaperId: ctrl.wallpaperId,
          body: AurexScrollEdgeWrapper(
            child: Builder(
              builder: (_) {
                final items = <Widget>[
                        SettingsGroup(
                          children: [
                            GlassSwitchRow(
                              icon: AppleIcons.download,
                              iconColor: _cBlue,
                              title: 'Video download',
                              value: ctrl.videoDownload,
                              onChanged: (v) {
                                ctrl.videoDownload = v;
                                ctrl.saveSettings();
                                ctrl.notifyChanged();
                              },
                            ),
                            if (ctrl.videoDownload) ...[
                              GlassSwitchRow(
                                icon: AppleIcons.highQuality,
                                iconColor: _cOrange,
                                title: 'Always best quality',
                                value: ctrl.alwaysBestQuality,
                                onChanged: (v) {
                                  ctrl.alwaysBestQuality = v;
                                  ctrl.saveSettings();
                                  ctrl.notifyChanged();
                                },
                              ),
                              GlassSwitchRow(
                                icon: AppleIcons.video,
                                iconColor: _cPurple,
                                title: 'Detect videos & HLS streams',
                                value: ctrl.videoDetect,
                                onChanged: (v) {
                                  ctrl.videoDetect = v;
                                  ctrl.pushPrivacyFlagsToAllTabs();
                                },
                              ),
                            ],
                          ],
                        ),
                        const SizedBox(height: 18),
                        SettingsGroup(
                          header: 'QUEUE & SPEED',
                          children: [
                            SettingsRow(
                              icon: AppleIcons.cloudDownload,
                              iconColor: _cBlue,
                              title: 'Simultaneous downloads',
                              value: '${ctrl.maxConcurrentDownloads}',
                              onTap: () {
                                AurexHaptics.tick();
                                ctrl.maxConcurrentDownloads = (ctrl.maxConcurrentDownloads % 5) + 1;
                                ctrl.saveSettings();
                                ctrl.notifyChanged();
                              },
                            ),
                            SettingsRow(
                              icon: AppleIcons.speed,
                              iconColor: _cGreen,
                              title: 'Speed limit',
                              value: speedLabel,
                              onTap: () {
                                AurexHaptics.tick();
                                const caps = [0, 256, 512, 1024, 2048, 5120];
                                final idx = caps.indexOf(ctrl.downloadSpeedLimitKbps);
                                ctrl.downloadSpeedLimitKbps = caps[(idx + 1) % caps.length];
                                ctrl.saveSettings();
                                ctrl.notifyChanged();
                              },
                            ),
                            SettingsRow(
                              icon: AppleIcons.history,
                              iconColor: _cPurple,
                              title: 'Download schedule',
                              value: switch (ctrl.downloadScheduleMode) { 1 => 'Wi-Fi only', 2 => 'Night window', _ => 'Immediate' },
                              onTap: () {
                                AurexHaptics.tick();
                                ctrl.downloadScheduleMode = (ctrl.downloadScheduleMode + 1) % 3;
                                ctrl.wifiOnlyDownloads = ctrl.downloadScheduleMode == 1;
                                ctrl.saveSettings();
                                ctrl.notifyChanged();
                              },
                            ),
                            SettingsChoiceRow(
                              icon: AppleIcons.bolt,
                              iconColor: _cBlue,
                              title: 'Parts',
                              options: const ['Auto', '4×', '16×', '32×'],
                              selected: switch (ctrl.maxDownloadParts) {
                                0 => 0,
                                4 => 1,
                                16 => 2,
                                32 => 3,
                                _ => 0,
                              },
                              accent: accent,
                              segmentWidth: 188.0,
                              onSelect: (idx) {
                                const vals = [0, 4, 16, 32];
                                ctrl.maxDownloadParts = vals[idx];
                                ctrl.saveSettings();
                                ctrl.notifyChanged();
                              },
                            ),
                          ],
                        ),
                        const SizedBox(height: 18),
                        SettingsGroup(
                          header: 'STORAGE',
                          children: [
                            GlassSwitchRow(
                              icon: AppleIcons.folderZip,
                              iconColor: accent,
                              title: 'Files visibility',
                              value: ctrl.downloads.fileVisibility,
                              onChanged: (v) {
                                AurexHaptics.toggle(v);
                                unawaited(ctrl.downloads.setFileVisibility(v));
                              },
                            ),
                            GlassSwitchRow(
                              icon: AppleIcons.delete,
                              iconColor: p.bad,
                              title: 'Delete local files',
                              value: ctrl.downloads.deleteLocalFiles,
                              onChanged: (v) {
                                AurexHaptics.toggle(v);
                                unawaited(ctrl.downloads.setDeleteLocalFiles(v));
                              },
                            ),
                          ],
                        ),
                ];
                return ListView.builder(
                  scrollCacheExtent: const ScrollCacheExtent.pixels(480),
                  physics: const AurexBouncingScrollPhysics(parent: AlwaysScrollableScrollPhysics()),
                  padding: EdgeInsets.fromLTRB(14, topPad, 14, botPad),
                  itemCount: items.length,
                  itemBuilder: (_, i) => items[i],
                );
              },
            ),
          ),
        );
      },
    );
  }
}

// ── Dedicated Sub-Page: Media Settings ───────────────────────────────────────

class MediaSettingsScreen extends StatelessWidget {
  final BrowserController ctrl;
  const MediaSettingsScreen({super.key, required this.ctrl});

  @override
  Widget build(BuildContext context) {
    final p = AurexPalette.of(context);
    return AnimatedBuilder(
      animation: Listenable.merge([ctrl.settingsRevision, ctrl.playerPrefs]),
      builder: (context, _) {
        final accent = ctrl.accentColor;
        final pcfg = ctrl.playerPrefs.config;
        const qualityPresets = <(int, String)>[
          (0, 'Auto'),
          (2160, '4K'),
          (1440, '1440p'),
          (1080, '1080p'),
          (720, '720p'),
          (480, '480p'),
          (360, '360p'),
        ];
        final topPad = AurexGlassScaffold.scrollTopPadding(context, hasSubtitle: true);
        final botPad = MediaQuery.paddingOf(context).bottom + 48;
        return AurexGlassScaffold(
          title: 'Media & Player',
          subtitle: '${pcfg.doubleTapSeekSec}s · ${PlayerPrefsEngine.holdSpeedLabel(pcfg.holdSpeed)}',
          onClose: () => Navigator.pop(context),
          dark: p.dark,
          pureOled: ctrl.pureOled,
          wallpaperId: ctrl.wallpaperId,
          body: AurexScrollEdgeWrapper(
            child: ListView(
              scrollCacheExtent: const ScrollCacheExtent.pixels(640),
              physics: const AurexBouncingScrollPhysics(parent: AlwaysScrollableScrollPhysics()),
              padding: EdgeInsets.fromLTRB(14, topPad, 14, botPad),
              children: [
                        SettingsGroup(
                          header: 'SYSTEM INTEGRATION',
                          children: [
                            GlassSwitchRow(
                              icon: AppleIcons.movie,
                              iconColor: _cBlue,
                              title: 'Aurex Player app icon',
                              value: ctrl.mediaLauncherEnabled,
                              onChanged: (v) => ctrl.toggleMediaLauncherIcon(v),
                            ),
                          ],
                        ),
                        const SizedBox(height: 18),
                        SettingsGroup(
                          header: 'PLAYBACK',
                          children: [
                            GlassSwitchRow(
                              icon: AppleIcons.fullscreen,
                              iconColor: _cBlue,
                              title: 'Aurex Player',
                              subtitle: 'Open fullscreen web videos in Aurex Player',
                              value: ctrl.useAurexPlayer,
                              onChanged: (v) {
                                ctrl.useAurexPlayer = v;
                                ctrl.saveSettings();
                                ctrl.pushPrivacyFlagsToAllTabs();
                                ctrl.notifyChanged();
                              },
                            ),
                            GlassSwitchRow(
                              icon: AppleIcons.playCircle,
                              iconColor: _cRed,
                              title: 'Floating media button',
                              value: ctrl.mediaFab,
                              onChanged: (v) { ctrl.mediaFab = v; ctrl.saveSettings(); ctrl.notifyChanged(); },
                            ),
                            GlassSwitchRow(
                              icon: AppleIcons.audiotrack,
                              iconColor: kMusicRed,
                              title: ctrl.t('Background playback'),
                              value: ctrl.backgroundPlay,
                              onChanged: (v) {
                                ctrl.backgroundPlay = v;
                                ctrl.pushPrivacyFlagsToAllTabs();
                              },
                            ),
                            if (ctrl.backgroundPlay)
                              GlassSwitchRow(
                                icon: AppleIcons.pictureInPictureAlt,
                                iconColor: _cBlue,
                                title: ctrl.t('Auto picture-in-picture'),
                                value: ctrl.autoPip,
                                onChanged: (v) {
                                  ctrl.autoPip = v;
                                  ctrl.saveSettings();
                                  ctrl.notifyChanged();
                                },
                              )
                            else
                              Opacity(
                                opacity: 0.48,
                                child: IgnorePointer(
                                  ignoring: true,
                                  child: GlassSwitchRow(
                                    icon: AppleIcons.pictureInPictureAlt,
                                    iconColor: _cBlue,
                                    title: ctrl.t('Auto picture-in-picture'),
                                    value: ctrl.autoPip,
                                    onChanged: (_) {},
                                  ),
                                ),
                              ),
                            GlassSwitchRow(
                              icon: AppleIcons.history,
                              iconColor: _cTeal,
                              title: 'Online watch history',
                              value: ctrl.saveOnlineVideoHistory,
                              onChanged: (v) => ctrl.setSaveOnlineVideoHistory(v),
                            ),
                          ],
                        ),
                        const SizedBox(height: 18),
                        SettingsGroup(
                          children: [
                            SettingsRow(
                              icon: AppleIcons.bolt,
                              iconColor: _cGreen,
                              title: 'SponsorBlock',
                              value: '${ctrl.sponsorBlockEngine.enabled ? 'On' : 'Off'} · ${ctrl.sponsorBlockEngine.skippedCount}',
                              chevron: true,
                              onTap: () => Navigator.push(context, AurexPageRoute.push(SponsorBlockScreen(ctrl: ctrl))),
                            ),
                          ],
                        ),
                        const SizedBox(height: 18),
                        SettingsGroup(
                          header: 'VIDEO QUALITY',
                          children: [
                            Column(
                              crossAxisAlignment: CrossAxisAlignment.start,
                              children: [
                                Padding(
                                  padding: const EdgeInsets.fromLTRB(16, 12, 16, 10),
                                  child: Text('Preferred resolution', style: TextStyle(color: p.textPrimary, fontSize: 15, fontWeight: FontWeight.w500)),
                                ),
                                AurexHorizontalFade(
                                  child: SingleChildScrollView(
                                    scrollDirection: Axis.horizontal,
                                    physics: const AurexBouncingScrollPhysics(),
                                    padding: const EdgeInsets.fromLTRB(16, 0, 16, 14),
                                    child: Row(
                                      children: [
                                        for (int i = 0; i < qualityPresets.length; i++) ...[
                                          if (i > 0) const SizedBox(width: 7),
                                          Builder(
                                            builder: (_) {
                                              final (qVal, qLbl) = qualityPresets[i];
                                              return GlowPress(
                                                onTap: () async {
                                                  AurexHaptics.tick();
                                                  ctrl.defaultVideoQuality = qVal;
                                                  await SiteQualityPrefs.setDefault(qVal);
                                                  ctrl.saveSettings();
                                                  ctrl.notifyChanged();
                                                },
                                                radius: 99,
                                                child: AnimatedContainer(
                                                  duration: AurexMotion.fast,
                                                  curve: AurexMotion.easeApple,
                                                  padding: const EdgeInsets.symmetric(horizontal: 13, vertical: 7),
                                                  decoration: BoxDecoration(
                                                    color: ctrl.defaultVideoQuality == qVal
                                                        ? accent
                                                        : (p.dark ? Colors.white.withAlpha(18) : Colors.black.withAlpha(12)),
                                                    borderRadius: BorderRadius.circular(99),
                                                    border: Border.all(
                                                      color: ctrl.defaultVideoQuality == qVal ? accent : p.separator,
                                                      width: 0.7,
                                                    ),
                                                  ),
                                                  child: Text(
                                                    qLbl,
                                                    style: TextStyle(
                                                      color: ctrl.defaultVideoQuality == qVal ? Colors.white : p.textPrimary,
                                                      fontSize: 13,
                                                      fontWeight: FontWeight.w600,
                                                    ),
                                                  ),
                                                ),
                                              );
                                            },
                                          ),
                                        ],
                                      ],
                                    ),
                                  ),
                                ),
                              ],
                            ),
                          ],
                        ),
                        const SizedBox(height: 18),
                        SettingsGroup(
                          header: 'PLAYER CONTROLS & GESTURES',
                          children: [
                            SettingsChoiceRow(
                              icon: AppleIcons.skipNext,
                              iconColor: _cBlue,
                              title: 'Seek',
                              options: const ['5s', '10s', '15s', '30s'],
                              selected: const [5, 10, 15, 30].indexOf(pcfg.doubleTapSeekSec).clamp(0, 3),
                              accent: accent,
                              segmentWidth: 186.0,
                              onSelect: (idx) {
                                const secs = [5, 10, 15, 30];
                                unawaited(ctrl.playerPrefs.setDoubleTapSeekSec(secs[idx]));
                              },
                            ),
                            SettingsChoiceRow(
                              icon: AppleIcons.speed,
                              iconColor: _cOrange,
                              title: 'Hold speed',
                              options: const ['1.5×', '2×', '2.5×', '3×'],
                              selected: const [1.5, 2.0, 2.5, 3.0].indexWhere((s) => (pcfg.holdSpeed - s).abs() < 0.05).clamp(0, 3),
                              accent: accent,
                              segmentWidth: 194.0,
                              onSelect: (idx) {
                                const speeds = [1.5, 2.0, 2.5, 3.0];
                                unawaited(ctrl.playerPrefs.setHoldSpeed(speeds[idx]));
                              },
                            ),
                            GlassSwitchRow(
                              icon: AppleIcons.swipe,
                              iconColor: _cPurple,
                              title: 'Swipe gestures',
                              value: pcfg.swipeGestures,
                              onChanged: (v) => ctrl.playerPrefs.setSwipeGestures(v),
                            ),
                            GlassSwitchRow(
                              icon: AppleIcons.fullscreen,
                              iconColor: _cTeal,
                              title: 'Auto fullscreen landscape',
                              value: ctrl.autoLandscape,
                              onChanged: (v) => ctrl.setAutoLandscape(v),
                            ),
                            GlassSwitchRow(
                              icon: AppleIcons.skipNext,
                              iconColor: _cGreen,
                              title: 'Auto-play next',
                              value: pcfg.autoPlayNext,
                              onChanged: (v) => ctrl.playerPrefs.setAutoPlayNext(v),
                            ),
                          ],
                        ),
                        const SizedBox(height: 18),
                        SettingsGroup(
                          header: 'REMEMBER',
                          children: [
                            GlassSwitchRow(
                              icon: AppleIcons.speed,
                              iconColor: _cBlue,
                              title: 'Remember video speed',
                              value: pcfg.rememberSpeed,
                              onChanged: (v) => ctrl.playerPrefs.setRememberSpeed(v),
                            ),
                            GlassSwitchRow(
                              icon: AppleIcons.sun,
                              iconColor: _cOrange,
                              title: 'Remember brightness',
                              value: pcfg.rememberBrightness,
                              onChanged: (v) => ctrl.playerPrefs.setRememberBrightness(v),
                            ),
                            GlassSwitchRow(
                              icon: AppleIcons.audiotrack,
                              iconColor: _cTeal,
                              title: 'Remember volume',
                              value: pcfg.rememberVolume,
                              onChanged: (v) => ctrl.playerPrefs.setRememberVolume(v),
                            ),
                            GlassSwitchRow(
                              icon: AppleIcons.playArrow,
                              iconColor: _cGreen,
                              title: 'Resume playback',
                              value: pcfg.resumePlayback,
                              onChanged: (v) => ctrl.playerPrefs.setResumePlayback(v),
                            ),
                          ],
                        ),
                        const SizedBox(height: 18),
                        SettingsGroup(
                          children: [
                            SettingsRow(
                              icon: AppleIcons.refresh,
                              iconColor: _cGray,
                              title: 'Reset player settings',
                              onTap: () async {
                                AurexHaptics.tick();
                                await ctrl.playerPrefs.reset();
                                ctrl.notify('Player settings reset');
                              },
                            ),
                          ],
                        ),
              ],
            ),
          ),
        );
      },
    );
  }
}

// ── Dedicated Sub-Page: General Settings ─────────────────────────────────────

class GeneralSettingsScreen extends StatelessWidget {
  final BrowserController ctrl;
  const GeneralSettingsScreen({super.key, required this.ctrl});

  Future<void> _showAddSearchEngineDialog(BuildContext context, AurexPalette p, Color accent) async {
    AurexHaptics.windowOpen();
    final nc = TextEditingController();
    final uc = TextEditingController();
    await showAurexDialog<void>(
      context: context,
      builder: (ctx) => Center(
        child: Material(
          type: MaterialType.transparency,
          child: Padding(
            padding: const EdgeInsets.all(20),
            child: ConstrainedBox(
              constraints: const BoxConstraints(maxWidth: 344),
              child: GlassSurface(
                radius: kHeroRadius,
                variant: GlassVariant.liquid,
                padding: const EdgeInsets.all(18),
                child: Column(
                  mainAxisSize: MainAxisSize.min,
                  crossAxisAlignment: CrossAxisAlignment.start,
                  children: [
                    Text('Add Search Engine', style: TextStyle(color: p.textPrimary, fontSize: 17, fontWeight: FontWeight.w700)),
                    const SizedBox(height: 12),
                    GlassSurface(
                      radius: 14,
                      variant: GlassVariant.nested,
                      useBlur: false,
                      padding: const EdgeInsets.symmetric(horizontal: 12, vertical: 2),
                      child: TextField(
                        controller: nc,
                        autofocus: true,
                        style: TextStyle(color: p.textPrimary, fontSize: 14),
                        decoration: InputDecoration(hintText: 'Name (e.g. Perplexity)', hintStyle: TextStyle(color: p.textTertiary), border: InputBorder.none),
                      ),
                    ),
                    const SizedBox(height: 10),
                    GlassSurface(
                      radius: 14,
                      variant: GlassVariant.nested,
                      useBlur: false,
                      padding: const EdgeInsets.symmetric(horizontal: 12, vertical: 2),
                      child: TextField(
                        controller: uc,
                        style: TextStyle(color: p.textPrimary, fontSize: 14),
                        decoration: InputDecoration(hintText: 'https://example.com/search?q=%s', hintStyle: TextStyle(color: p.textTertiary), border: InputBorder.none),
                      ),
                    ),
                    const SizedBox(height: 16),
                    Row(
                      mainAxisAlignment: MainAxisAlignment.end,
                      children: [
                        GlassPillButton(text: ctrl.t('Cancel'), onTap: () => Navigator.pop(ctx)),
                        const SizedBox(width: 8),
                        GlassPillButton(
                          text: ctrl.t('Add'),
                          icon: AppleIcons.add,
                          accent: true,
                          accentColor: accent,
                          onTap: () {
                            ctrl.addCustomSearchEngine(nc.text, uc.text);
                            Navigator.pop(ctx);
                          },
                        ),
                      ],
                    ),
                  ],
                ),
              ),
            ),
          ),
        ),
      ),
    );
    disposeAfterRouteExit([nc, uc]);
  }

  @override
  Widget build(BuildContext context) {
    final p = AurexPalette.of(context);
    return AnimatedBuilder(
      animation: ctrl.settingsRevision,
      builder: (context, _) {
        final accent = ctrl.accentColor;
        final topPad = AurexGlassScaffold.scrollTopPadding(context);
        final botPad = MediaQuery.paddingOf(context).bottom + 36;
        return AurexGlassScaffold(
          title: ctrl.t('General'),
          onClose: () => Navigator.pop(context),
          dark: p.dark,
          pureOled: ctrl.pureOled,
          wallpaperId: ctrl.wallpaperId,
          body: AurexScrollEdgeWrapper(
            child: Builder(
              builder: (_) {
                final items = <Widget>[
                        SettingsGroup(
                          children: [
                            SettingsRow(
                              icon: AppleIcons.openInBrowser,
                              iconColor: ctrl.isDefaultBrowser ? _cGreen : _cBlue,
                              title: ctrl.t('Default browser'),
                              value: ctrl.isDefaultBrowser ? 'Active' : 'Set default',
                              valueColor: ctrl.isDefaultBrowser ? p.goodText : null,
                              chevron: !ctrl.isDefaultBrowser,
                              onTap: ctrl.requestDefaultBrowser,
                            ),
                            SettingsRow(
                              icon: AppleIcons.search,
                              iconColor: _cBlue,
                              title: ctrl.t('Search engine'),
                              value: ctrl.allSearchEngines[ctrl.searchEngineIndex.clamp(0, ctrl.allSearchEngines.length - 1)].name,
                              chevron: true,
                              onTap: () async {
                                final engines = ctrl.allSearchEngines;
                                final picked = await showGlassPickerSheet<int>(
                                  context,
                                  title: ctrl.t('Search engine'),
                                  selected: ctrl.searchEngineIndex.clamp(0, engines.length - 1),
                                  accent: accent,
                                  options: [
                                    ...List.generate(
                                      engines.length,
                                      (i) => (value: i, label: engines[i].name, subtitle: engines[i].isCustom ? engines[i].searchUrl : null),
                                    ),
                                    (value: -1, label: '+ Add custom engine', subtitle: null),
                                  ],
                                );
                                if (picked == -1) {
                                  if (context.mounted) await _showAddSearchEngineDialog(context, p, accent);
                                } else if (picked != null) {
                                  ctrl.searchEngineIndex = picked;
                                  ctrl.saveSettings();
                                  ctrl.notifyChanged();
                                }
                              },
                            ),
                            ...List.generate(ctrl.customSearchEngines.length, (i) {
                              final ce = ctrl.customSearchEngines[i];
                              return SettingsRow(
                                title: ce.name,
                                subtitle: ce.searchUrl,
                                trailing: GlassIconButton(
                                  icon: AppleIcons.delete,
                                  semanticLabel: 'Remove engine',
                                  size: 30,
                                  iconSize: 15,
                                  filled: false,
                                  tint: p.badText,
                                  onTap: () => ctrl.removeCustomSearchEngine(i),
                                ),
                              );
                            }),
                            SettingsRow(
                              icon: AppleIcons.language,
                              iconColor: _cBlue,
                              title: 'App language',
                              value: ctrl.lang.effectiveAppLang.nativeName,
                              chevron: true,
                              onTap: () => Navigator.push(context, AurexPageRoute.push(LanguageSettingsScreen(ctrl: ctrl, initialTab: 0))),
                            ),
                            SettingsRow(
                              icon: AppleIcons.language,
                              iconColor: _cTeal,
                              title: 'Website language',
                              value: ctrl.lang.webLangChoice == 'match' ? 'Match app' : LangService.byCode(ctrl.lang.codeFor(ctrl.lang.webLangChoice)).nativeName,
                              chevron: true,
                              onTap: () => Navigator.push(context, AurexPageRoute.push(LanguageSettingsScreen(ctrl: ctrl, initialTab: 1))),
                            ),
                          ],
                        ),
                        const SizedBox(height: 18),
                        SettingsGroup(
                          header: 'BROWSING',
                          children: [
                            GlassSwitchRow(
                              icon: AppleIcons.openInBrowser,
                              iconColor: _cBlue,
                              title: 'Open links in apps',
                              value: ctrl.openInApps,
                              onChanged: (v) { ctrl.openInApps = v; ctrl.saveSettings(); ctrl.notifyChanged(); },
                            ),
                            GlassSwitchRow(
                              icon: AppleIcons.tabs,
                              iconColor: _cTeal,
                              title: 'Open app links in Custom Tabs',
                              value: ctrl.customTabsEnabled,
                              onChanged: (v) { ctrl.customTabsEnabled = v; ctrl.saveSettings(immediate: true); ctrl.notifyChanged(); },
                            ),
                            GlassSwitchRow(
                              icon: AppleIcons.bolt,
                              iconColor: _cBlue,
                              title: 'Instant open links',
                              value: ctrl.instantOpenLinks,
                              onChanged: (v) { ctrl.instantOpenLinks = v; ctrl.saveSettings(immediate: true); ctrl.notifyChanged(); },
                            ),
                            GlassSwitchRow(
                              icon: AppleIcons.cookie,
                              iconColor: _cGreen,
                              title: 'Auto-dismiss cookie banners',
                              value: ctrl.autoDismissCookies,
                              onChanged: (v) { ctrl.autoDismissCookies = v; ctrl.saveSettings(immediate: true); ctrl.notifyChanged(); },
                            ),
                            GlassSwitchRow(
                              icon: AppleIcons.bolt,
                              iconColor: _cGreen,
                              title: 'Network-aware prefetching',
                              value: ctrl.networkAware,
                              onChanged: (v) { ctrl.networkAware = v; ctrl.saveSettings(); ctrl.notifyChanged(); },
                            ),
                          ],
                        ),
                        const SizedBox(height: 18),
                        SettingsGroup(
                          header: 'TABS',
                          children: [
                            GlassSwitchRow(
                              icon: AppleIcons.bedtime,
                              iconColor: _cPurple,
                              title: ctrl.t('Sleep idle tabs'),
                              value: ctrl.tabHibernationEnabled,
                              onChanged: (v) {
                                ctrl.tabHibernationEnabled = v;
                                ctrl.saveSettings();
                                ctrl.notifyChanged();
                              },
                            ),
                            SettingsChoiceRow(
                              icon: AppleIcons.add,
                              iconColor: _cTeal,
                              title: 'New tab',
                              options: const ['Start', 'Search', 'URL'],
                              selected: ctrl.newTabMode.clamp(0, 2),
                              accent: accent,
                              segmentWidth: 174.0,
                              onSelect: (idx) {
                                ctrl.newTabMode = idx;
                                ctrl.saveSettings();
                                ctrl.notifyChanged();
                              },
                            ),
                            if (ctrl.newTabMode == NewTabModes.customUrl)
                              SettingsRow(
                                icon: AppleIcons.language,
                                iconColor: _cTeal,
                                title: 'Custom homepage URL',
                                value: ctrl.newTabCustomUrl.isEmpty ? 'Not set' : ctrl.newTabCustomUrl,
                                chevron: true,
                                onTap: () async {
                                  final url = await showGlassInputDialog(context, title: 'Custom Homepage URL', initialValue: ctrl.newTabCustomUrl, hint: 'https://example.com', confirmLabel: ctrl.t('Save'), accent: accent);
                                  if (url != null) { ctrl.newTabCustomUrl = url.trim(); ctrl.saveSettings(); ctrl.notifyChanged(); }
                                },
                              ),
                            SettingsChoiceRow(
                              icon: AppleIcons.history,
                              iconColor: _cOrange,
                              title: 'Auto-close',
                              options: const ['Off', '1d', '7d', '30d'],
                              selected: switch (ctrl.autoCloseTabsDays) { 1 => 1, 7 => 2, 30 => 3, _ => 0 },
                              accent: accent,
                              segmentWidth: 186.0,
                              onSelect: (idx) {
                                const days = [0, 1, 7, 30];
                                ctrl.autoCloseTabsDays = days[idx];
                                ctrl.saveSettings();
                                ctrl.notifyChanged();
                              },
                            ),
                          ],
                        ),
                        const SizedBox(height: 18),
                        SettingsGroup(
                          header: 'CLEAR ON EXIT',
                          children: [
                            GlassSwitchRow(
                              icon: AppleIcons.history,
                              iconColor: _cOrange,
                              title: 'Clear history on exit',
                              value: ctrl.clearOnExitHistory,
                              onChanged: (v) {
                                ctrl.clearOnExitHistory = v;
                                ctrl.saveSettings();
                                ctrl.notifyChanged();
                              },
                            ),
                            GlassSwitchRow(
                              icon: AppleIcons.cookie,
                              iconColor: _cRed,
                              title: 'Clear cookies on exit',
                              value: ctrl.clearOnExitCookies,
                              onChanged: (v) {
                                ctrl.clearOnExitCookies = v;
                                ctrl.saveSettings();
                                ctrl.notifyChanged();
                              },
                            ),
                            GlassSwitchRow(
                              icon: AppleIcons.delete,
                              iconColor: _cGray,
                              title: 'Clear cache on exit',
                              value: ctrl.clearOnExitCache,
                              onChanged: (v) {
                                ctrl.clearOnExitCache = v;
                                ctrl.saveSettings();
                                ctrl.notifyChanged();
                              },
                            ),
                          ],
                        ),
                        const SizedBox(height: 18),
                        SettingsGroup(
                          header: 'STORAGE & RESET',
                          children: [
                            SettingsRow(
                              icon: AppleIcons.delete,
                              iconColor: _cOrange,
                              title: 'Clean cache',
                              onTap: () async {
                                AurexHaptics.tick();
                                await ctrl.clearAllCacheNow();
                              },
                            ),
                            SettingsRow(
                              icon: AppleIcons.info,
                              iconColor: ctrl.lastCrashSummary.isNotEmpty ? _cRed : _cGray,
                              title: 'CrashVault & Diagnostics',
                              subtitle: ctrl.lastCrashSummary.isNotEmpty ? 'Crash log recorded' : null,
                              chevron: true,
                              onTap: () => Navigator.push(context, AurexPageRoute.push(DiagnosticsScreen(ctrl: ctrl))),
                            ),
                            SettingsRow(
                              icon: AppleIcons.refresh,
                              iconColor: _cRed,
                              title: 'Reset all settings',
                              destructive: true,
                              onTap: () async {
                                final ok = await showGlassConfirmDialog(
                                  context,
                                  title: 'Reset all settings?',
                                  message: 'Resets appearance, toolbar, privacy, downloads and media preferences to factory defaults. Your bookmarks and files remain untouched.',
                                  confirmLabel: 'Reset',
                                  cancelLabel: ctrl.t('Cancel'),
                                  destructive: true,
                                );
                                if (ok) await ctrl.resetSettings();
                              },
                            ),
                          ],
                        ),
                ];
                return ListView.builder(
                  scrollCacheExtent: const ScrollCacheExtent.pixels(480),
                  physics: const AurexBouncingScrollPhysics(parent: AlwaysScrollableScrollPhysics()),
                  padding: EdgeInsets.fromLTRB(14, topPad, 14, botPad),
                  itemCount: items.length,
                  itemBuilder: (_, i) => items[i],
                );
              },
            ),
          ),
        );
      },
    );
  }
}

// ── Dedicated Sub-Page: About Aurex ──────────────────────────────────────────

class AboutSettingsScreen extends StatelessWidget {
  final BrowserController ctrl;
  const AboutSettingsScreen({super.key, required this.ctrl});

  @override
  Widget build(BuildContext context) {
    final p = AurexPalette.of(context);
    return AnimatedBuilder(
      animation: ctrl.settingsRevision,
      builder: (context, _) {
        final accent = ctrl.accentColor;
        return AurexGlassScaffold(
          title: ctrl.t('About'),
          onClose: () => Navigator.pop(context),
          dark: p.dark,
          pureOled: ctrl.pureOled,
          wallpaperId: ctrl.wallpaperId,
          body: AurexScrollEdgeWrapper(
            child: ListView(
              scrollCacheExtent: const ScrollCacheExtent.pixels(640),
              physics: const AurexBouncingScrollPhysics(parent: AlwaysScrollableScrollPhysics()),
              padding: EdgeInsets.fromLTRB(14, AurexGlassScaffold.scrollTopPadding(context), 14, MediaQuery.paddingOf(context).bottom + 36),
              children: [
                    GlassSurface(
                      radius: kHeroRadius,
                      variant: GlassVariant.grouped,
                      useBlur: false,
                      padding: const EdgeInsets.symmetric(horizontal: 20, vertical: 24),
                      child: Column(
                        children: [
                          const AurexLogo(size: 76),
                          const SizedBox(height: 12),
                          Text('Aurex', style: TextStyle(color: p.textPrimary, fontSize: 21, fontWeight: FontWeight.w700, letterSpacing: -0.4)),
                          const SizedBox(height: 3),
                          Text('Version 5.0.0', style: TextStyle(color: p.textSecondary, fontSize: 13)),
                        ],
                      ),
                    ),
                    const SizedBox(height: 18),
                    SettingsGroup(
                      header: 'UPDATES',
                      children: [
                        SettingsRow(
                          icon: AppleIcons.refresh,
                          iconColor: accent,
                          title: 'Check for updates',
                          subtitle: ctrl.updateStatusText.isNotEmpty ? ctrl.updateStatusText : null,
                          chevron: true,
                          onTap: ctrl.checkUpdatesManual,
                        ),
                        GlassSwitchRow(
                          icon: AppleIcons.bolt,
                          iconColor: _cGreen,
                          title: 'Check automatically',
                          value: ctrl.autoUpdateCheck,
                          onChanged: (v) => ctrl.setAutoUpdateCheck(v),
                        ),
                      ],
                    ),
                    const SizedBox(height: 18),
                    SettingsGroup(
                      header: 'OPEN SOURCE',
                      children: [
                        SettingsRow(
                          icon: AppleIcons.user,
                          iconColor: _cPurple,
                          title: 'Developer',
                          value: 'AMAN',
                          onTap: () {},
                        ),
                        SettingsRow(
                          icon: AppleIcons.openInBrowser,
                          iconColor: _cBlue,
                          title: 'Source code',
                          value: 'GitHub',
                          chevron: true,
                          onTap: () => NativeBridge.openExternalUrl('https://github.com/Aman-nitb-cse/Aurex-Browser'),
                        ),
                      ],
                    ),
                    const SizedBox(height: 18),
                    SettingsGroup(
                      children: [
                        SettingsRow(
                          icon: AppleIcons.book,
                          iconColor: _cOrange,
                          title: 'Open-source credits',
                          chevron: true,
                          onTap: () => Navigator.push(context, AurexPageRoute.push(CreditsScreen(ctrl: ctrl))),
                        ),
                      ],
                    ),
                  ],
                ),
              ),
        );
      },
    );
  }
}

class BackupRestoreScreen extends StatefulWidget {
  final BrowserController ctrl;
  const BackupRestoreScreen({super.key, required this.ctrl});

  @override
  State<BackupRestoreScreen> createState() => _BackupRestoreScreenState();
}

class _BackupRestoreScreenState extends State<BackupRestoreScreen> {
  BrowserController get ctrl => widget.ctrl;
  bool _backingUp = false;
  double _syncSpinTurns = 0.0;

  Future<void> _exportWithOptionalPass(BuildContext context) async {
    final pass = await showGlassInputDialog(
      context,
      title: 'Export backup',
      subtitle: 'Optional passphrase (leave blank for instant restore on any Aurex device). Saves as .axb.',
      hint: 'Passphrase (optional)',
      confirmLabel: ctrl.t('Export'),
      cancelLabel: ctrl.t('Cancel'),
      obscureText: true,
      accent: ctrl.accentColor,
    );
    if (pass != null) {
      await ctrl.exportLocalBackupFile(passphrase: pass);
    }
  }

  Future<BackupScope?> _pickRestoreScope(BuildContext context, BackupManifest manifest, Color accent) async {
    var scope = BackupScope(
      includeSettings: manifest.hasSettings,
      includeBookmarks: manifest.bookmarkCount > 0,
      includeHistory: manifest.historyCount > 0,
      includeTabs: manifest.tabCount > 0,
    );
    AurexHaptics.windowOpen();
    return showAurexModalSheet<BackupScope>(
      context: context,
      builder: (ctx) => StatefulBuilder(
        builder: (ctx, setS) {
          final p = AurexPalette.of(ctx);
          return SafeArea(
            child: Padding(
              padding: const EdgeInsets.fromLTRB(12, 0, 12, 14),
              child: GlassSurface(
                radius: kSheetRadius,
                variant: GlassVariant.liquid,
                padding: const EdgeInsets.fromLTRB(14, 10, 14, 14),
                child: Column(
                  mainAxisSize: MainAxisSize.min,
                  crossAxisAlignment: CrossAxisAlignment.start,
                  children: [
                    const SheetHandle(),
                    AurexSectionHeader(title: 'Choose what to restore', compact: true, accent: accent),
                    Padding(
                      padding: const EdgeInsets.fromLTRB(4, 2, 4, 10),
                      child: Text(manifest.summaryLine(), style: TextStyle(color: p.textSecondary, fontSize: 12.5)),
                    ),
                    SettingsGroup(
                      nested: true,
                      children: [
                        if (manifest.hasSettings)
                          GlassSwitchRow(icon: AppleIcons.settings, iconColor: accent, title: ctrl.t('Settings'), value: scope.includeSettings, onChanged: (v) => setS(() => scope = scope.copyWith(includeSettings: v))),
                        if (manifest.bookmarkCount > 0)
                          GlassSwitchRow(icon: AppleIcons.bookmark, iconColor: const Color(0xFFFF9F0A), title: 'Bookmarks (${manifest.bookmarkCount})', value: scope.includeBookmarks, onChanged: (v) => setS(() => scope = scope.copyWith(includeBookmarks: v))),
                        if (manifest.historyCount > 0)
                          GlassSwitchRow(icon: AppleIcons.history, iconColor: const Color(0xFF7D5CFF), title: 'History (${manifest.historyCount})', value: scope.includeHistory, onChanged: (v) => setS(() => scope = scope.copyWith(includeHistory: v))),
                        if (manifest.tabCount > 0)
                          GlassSwitchRow(icon: AppleIcons.tabs, iconColor: const Color(0xFF12A38F), title: 'Open Tabs (${manifest.tabCount})', value: scope.includeTabs, onChanged: (v) => setS(() => scope = scope.copyWith(includeTabs: v))),
                      ],
                    ),
                    const SizedBox(height: 12),
                    GlassPrimaryButton(
                      text: ctrl.t('Restore'),
                      accentColor: accent,
                      enabled: !scope.isEmpty,
                      onTap: () { if (scope.isEmpty) return; Navigator.pop(ctx, scope); },
                    ),
                  ],
                ),
              ),
            ),
          );
        },
      ),
    );
  }

  Future<void> _importLocal(BuildContext context) async {
    final first = await ctrl.pickAndImportLocalBackup(previewOnly: true);
    Uint8List? raw = first.rawBytes;
    String pass = '';
    BackupManifest? manifest = first.manifest;
    if (!first.ok) {
      if (!first.needsPassphrase || raw == null) {
        ctrl.notify(first.message);
        return;
      }
      if (!context.mounted) return;
      final entered = await showGlassInputDialog(
        context,
        title: 'Encrypted Backup',
        subtitle: 'Enter the passphrase used when exporting this .axb backup file.',
        hint: 'Passphrase',
        confirmLabel: 'Decrypt',
        cancelLabel: ctrl.t('Cancel'),
        obscureText: true,
        accent: ctrl.accentColor,
      );
      if (entered == null || entered.isEmpty) return;
      pass = entered;
      final second = await ctrl.pickAndImportLocalBackup(preloadedBytes: raw, passphrase: pass, previewOnly: true);
      if (!second.ok) {
        ctrl.notify(second.message);
        return;
      }
      manifest = second.manifest;
    }
    if (!context.mounted || raw == null) return;
    final scope = manifest != null
        ? await _pickRestoreScope(context, manifest, ctrl.accentColor)
        : const BackupScope();
    if (scope == null || scope.isEmpty) return;
    final applied = await ctrl.pickAndImportLocalBackup(preloadedBytes: raw, passphrase: pass, scope: scope);
    if (!applied.ok) ctrl.notify(applied.message);
  }

  Future<void> _restoreFromDriveSelective(BuildContext context, Color accent) async {
    final res = await ctrl.fetchCloudBackupPreview();
    if (!context.mounted) return;
    if (!res.ok || res.data == null) {
      ctrl.notify(res.message);
      return;
    }
    final manifest = res.manifest ?? BackupManifest.fromSnapshot(res.data!);
    final confirmed = await _pickRestoreScope(context, manifest, accent);
    if (confirmed != null && !confirmed.isEmpty) {
      final summary = await ctrl.applyFullBackupSnapshot(res.data!, scope: confirmed);
      ctrl.notify(summary.summaryText());
    }
  }

  Widget _buildScopeTile({
    required BuildContext context,
    required AurexPalette p,
    required AppleIconData icon,
    required Color iconColor,
    required String title,
    required String subtitle,
    required bool selected,
    required ValueChanged<bool> onChanged,
  }) {
    final activeColor = p.good;
    return GlowPress(
      radius: 16,
      haptic: false,
      onTap: () {
        AurexHaptics.toggle(!selected);
        onChanged(!selected);
      },
      child: AnimatedContainer(
        duration: const Duration(milliseconds: 180),
        curve: Curves.easeOutCubic,
        padding: const EdgeInsets.symmetric(horizontal: 11, vertical: 10),
        decoration: BoxDecoration(
          borderRadius: BorderRadius.circular(16),
          color: selected
              ? iconColor.withValues(alpha: p.dark ? 0.14 : 0.08)
              : (p.dark ? Colors.white : Colors.black).withValues(alpha: p.dark ? 0.04 : 0.03),
          border: Border.all(
            color: selected
                ? iconColor.withValues(alpha: p.dark ? 0.34 : 0.24)
                : p.separator.withValues(alpha: p.dark ? 0.55 : 0.45),
            width: 0.85,
          ),
        ),
        child: Row(
          children: [
            Container(
              width: 30,
              height: 30,
              decoration: BoxDecoration(
                color: iconColor.withValues(alpha: selected ? 1.0 : 0.42),
                borderRadius: BorderRadius.circular(8.5),
              ),
              alignment: Alignment.center,
              child: AppleIcon(icon, size: 15.5, color: Colors.white),
            ),
            const SizedBox(width: 9),
            Expanded(
              child: Column(
                crossAxisAlignment: CrossAxisAlignment.start,
                mainAxisSize: MainAxisSize.min,
                children: [
                  Text(
                    title,
                    style: TextStyle(
                      color: selected ? p.textPrimary : p.textSecondary,
                      fontSize: 13.5,
                      fontWeight: FontWeight.w600,
                      letterSpacing: -0.2,
                      height: 1.15,
                    ),
                    maxLines: 1,
                    overflow: TextOverflow.ellipsis,
                  ),
                  const SizedBox(height: 1.5),
                  Text(
                    subtitle,
                    style: TextStyle(
                      color: p.textSecondary.withValues(alpha: 0.82),
                      fontSize: 11.2,
                      height: 1.15,
                    ),
                    maxLines: 1,
                    overflow: TextOverflow.ellipsis,
                  ),
                ],
              ),
            ),
            const SizedBox(width: 6),
            AnimatedContainer(
              duration: const Duration(milliseconds: 180),
              curve: Curves.easeOutCubic,
              width: 20,
              height: 20,
              decoration: BoxDecoration(
                shape: BoxShape.circle,
                color: selected ? activeColor : Colors.transparent,
                border: Border.all(
                  color: selected ? activeColor : p.textTertiary.withValues(alpha: 0.45),
                  width: 1.4,
                ),
              ),
              alignment: Alignment.center,
              child: selected
                  ? const AppleIcon(AppleIcons.check, size: 12.5, color: Colors.white)
                  : null,
            ),
          ],
        ),
      ),
    );
  }

  @override
  Widget build(BuildContext context) {
    final p = AurexPalette.of(context);
    return AnimatedBuilder(
      animation: ctrl.settingsRevision,
      builder: (context, _) {
        final accent = ctrl.accentColor;
        final acc = ctrl.cloudAccount;
        final displayName = acc.name.isNotEmpty
            ? acc.name
            : (acc.email.isNotEmpty ? acc.email.split('@').first : 'Google Drive');
        final statusLine = acc.lastBackupMs > 0
            ? 'Synced ${_fmtBackupTime(acc.lastBackupMs)}${acc.lastBackupSizeBytes > 0 ? " · ${formatBytes(acc.lastBackupSizeBytes)}" : ""}'
            : 'Google Drive connected';
        final openTabCount = ctrl.tabs.where((t) => !t.incognito).length;

        return AurexGlassScaffold(
          title: 'Cloud backup',
          onClose: () => Navigator.pop(context),
          dark: p.dark,
          pureOled: ctrl.pureOled,
          wallpaperId: ctrl.wallpaperId,
          trailing: acc.connected
              ? [
                  GlassCircleButton(
                    icon: AppleIcons.refresh,
                    semanticLabel: 'Refresh backup status',
                    size: 40,
                    iconSize: 18,
                    onTap: () {
                      AurexHaptics.tick();
                      ctrl.syncCloudMeta();
                    },
                  ),
                ]
              : const [],
          body: AurexScrollEdgeWrapper(
            child: ListView(
              scrollCacheExtent: const ScrollCacheExtent.pixels(640),
              physics: const AurexBouncingScrollPhysics(parent: AlwaysScrollableScrollPhysics()),
              padding: EdgeInsets.fromLTRB(
                14,
                AurexGlassScaffold.scrollTopPadding(context),
                14,
                MediaQuery.paddingOf(context).bottom + 28,
              ),
              children: [
                // ── 1. Unified Aurex Profile & Google Drive Hero Card (Vault-aligned) ──
                GlassSurface(
                  radius: 26,
                  variant: GlassVariant.grouped,
                  useBlur: false,
                  padding: const EdgeInsets.all(16),
                  child: Column(
                    crossAxisAlignment: CrossAxisAlignment.stretch,
                    children: [
                      Row(
                        children: [
                          if (acc.connected)
                            GoogleAccountAvatar(
                              connected: true,
                              name: acc.name,
                              email: acc.email,
                              photoUrl: acc.photoUrl,
                              size: 52,
                              showSyncDot: true,
                            )
                          else
                            const GoogleBrandBadge(size: 50, child: GoogleDriveLogo(size: 28)),
                          const SizedBox(width: 14),
                          Expanded(
                            child: Column(
                              crossAxisAlignment: CrossAxisAlignment.start,
                              children: [
                                Text(
                                  acc.connected ? displayName : 'Google Drive Backup',
                                  style: TextStyle(
                                    color: p.textPrimary,
                                    fontSize: 17.5,
                                    fontWeight: FontWeight.w700,
                                    letterSpacing: -0.35,
                                    height: 1.15,
                                  ),
                                  maxLines: 1,
                                  overflow: TextOverflow.ellipsis,
                                ),
                                const SizedBox(height: 2.5),
                                Text(
                                  acc.connected
                                      ? acc.email
                                      : 'Encrypted backup across your devices',
                                  style: TextStyle(
                                    color: p.textSecondary.withValues(alpha: p.dark ? 0.80 : 0.84),
                                    fontSize: 13.0,
                                    height: 1.18,
                                  ),
                                  maxLines: 1,
                                  overflow: TextOverflow.ellipsis,
                                ),
                                if (acc.connected) ...[
                                  const SizedBox(height: 5),
                                  Row(
                                    children: [
                                      const GoogleDriveLogo(size: 12),
                                      const SizedBox(width: 5),
                                      Expanded(
                                        child: Text(
                                          statusLine,
                                          style: TextStyle(
                                            color: acc.lastBackupMs > 0 ? p.goodText : accent,
                                            fontSize: 11.5,
                                            fontWeight: FontWeight.w600,
                                            height: 1.15,
                                          ),
                                          maxLines: 1,
                                          overflow: TextOverflow.ellipsis,
                                        ),
                                      ),
                                    ],
                                  ),
                                ],
                              ],
                            ),
                          ),
                        ],
                      ),
                      const SizedBox(height: 14),
                      if (acc.connected)
                        Row(
                          children: [
                            Expanded(
                              child: GlowPress(
                                radius: 999,
                                enabled: !_backingUp,
                                onTap: _backingUp
                                    ? null
                                    : () async {
                                        setState(() {
                                          _backingUp = true;
                                          _syncSpinTurns += 1.0;
                                        });
                                        try {
                                          await ctrl.backupToDrive();
                                        } finally {
                                          if (mounted) setState(() => _backingUp = false);
                                        }
                                      },
                                child: Container(
                                  height: 42,
                                  decoration: BoxDecoration(
                                    borderRadius: BorderRadius.circular(999),
                                    color: accent.withValues(alpha: p.dark ? 0.22 : 0.12),
                                    border: Border.all(
                                      color: accent.withValues(alpha: p.dark ? 0.34 : 0.24),
                                      width: 0.85,
                                    ),
                                  ),
                                  child: Row(
                                    mainAxisAlignment: MainAxisAlignment.center,
                                    children: [
                                      AnimatedRotation(
                                        turns: _syncSpinTurns,
                                        duration: MediaQuery.disableAnimationsOf(context)
                                            ? Duration.zero
                                            : const Duration(milliseconds: 520),
                                        curve: Curves.easeOutCubic,
                                        child: AppleIcon(
                                          AppleIcons.refresh,
                                          size: 16,
                                          color: p.dark ? const Color(0xFF66B5FF) : accent,
                                        ),
                                      ),
                                      const SizedBox(width: 7),
                                      Text(
                                        _backingUp ? 'Backing up…' : 'Back up now',
                                        style: TextStyle(
                                          color: p.dark ? const Color(0xFF66B5FF) : accent,
                                          fontSize: 13.8,
                                          fontWeight: FontWeight.w600,
                                          letterSpacing: -0.15,
                                        ),
                                      ),
                                    ],
                                  ),
                                ),
                              ),
                            ),
                            const SizedBox(width: 10),
                            Expanded(
                              child: GlowPress(
                                radius: 999,
                                onTap: () => _restoreFromDriveSelective(context, accent),
                                child: Container(
                                  height: 42,
                                  decoration: BoxDecoration(
                                    borderRadius: BorderRadius.circular(999),
                                    color: (p.dark ? Colors.white : Colors.black)
                                        .withValues(alpha: p.dark ? 0.08 : 0.05),
                                    border: Border.all(
                                      color: p.separator.withValues(alpha: p.dark ? 0.7 : 0.6),
                                      width: 0.85,
                                    ),
                                  ),
                                  child: Row(
                                    mainAxisAlignment: MainAxisAlignment.center,
                                    children: [
                                      AppleIcon(
                                        AppleIcons.cloudDownload,
                                        size: 16,
                                        color: p.textPrimary,
                                      ),
                                      const SizedBox(width: 7),
                                      Text(
                                        'Restore',
                                        style: TextStyle(
                                          color: p.textPrimary,
                                          fontSize: 13.8,
                                          fontWeight: FontWeight.w600,
                                          letterSpacing: -0.15,
                                        ),
                                      ),
                                    ],
                                  ),
                                ),
                              ),
                            ),
                          ],
                        )
                      else
                        GlassPrimaryButton(
                          text: ctrl.googleSigningIn ? 'Connecting…' : 'Connect Google Drive',
                          leading: ctrl.googleSigningIn
                              ? const SizedBox(
                                  width: 17,
                                  height: 17,
                                  child: CircularProgressIndicator(strokeWidth: 2.2, color: Colors.white),
                                )
                              : const GoogleBrandBadge(size: 24, circular: true, child: GoogleBrandLogo(size: 14)),
                          accentColor: accent,
                          enabled: !ctrl.googleSigningIn,
                          onTap: () => _performGoogleSignIn(context, ctrl),
                        ),
                    ],
                  ),
                ),

                const SizedBox(height: 16),

                // ── 2. Include in Backup (Compact 2x2 Grid) ──
                Padding(
                  padding: const EdgeInsets.fromLTRB(16, 0, 16, 6),
                  child: Text(
                    'INCLUDE IN BACKUP',
                    style: TextStyle(
                      color: p.textSecondary.withValues(alpha: 0.78),
                      fontSize: 11.5,
                      fontWeight: FontWeight.w700,
                      letterSpacing: 0.6,
                    ),
                  ),
                ),
                GlassSurface(
                  radius: 24,
                  variant: GlassVariant.grouped,
                  useBlur: false,
                  padding: const EdgeInsets.all(10),
                  child: Column(
                    children: [
                      Row(
                        children: [
                          Expanded(
                            child: _buildScopeTile(
                              context: context,
                              p: p,
                              icon: AppleIcons.star,
                              iconColor: const Color(0xFFFF6A1A),
                              title: ctrl.t('Bookmarks'),
                              subtitle: '${ctrl.bookmarks.length} saved',
                              selected: ctrl.backupSyncBookmarks,
                              onChanged: (v) {
                                ctrl.backupSyncBookmarks = v;
                                ctrl.saveSettings();
                                ctrl.notifyChanged();
                              },
                            ),
                          ),
                          const SizedBox(width: 8),
                          Expanded(
                            child: _buildScopeTile(
                              context: context,
                              p: p,
                              icon: AppleIcons.history,
                              iconColor: const Color(0xFF7D5CFF),
                              title: ctrl.t('History'),
                              subtitle: '${ctrl.history.length} visits',
                              selected: ctrl.backupSyncHistory,
                              onChanged: (v) {
                                ctrl.backupSyncHistory = v;
                                ctrl.saveSettings();
                                ctrl.notifyChanged();
                              },
                            ),
                          ),
                        ],
                      ),
                      const SizedBox(height: 8),
                      Row(
                        children: [
                          Expanded(
                            child: _buildScopeTile(
                              context: context,
                              p: p,
                              icon: AppleIcons.tabs,
                              iconColor: const Color(0xFF12A38F),
                              title: 'Open tabs',
                              subtitle: '$openTabCount open',
                              selected: ctrl.backupSyncTabs,
                              onChanged: (v) {
                                ctrl.backupSyncTabs = v;
                                ctrl.saveSettings();
                                ctrl.notifyChanged();
                              },
                            ),
                          ),
                          const SizedBox(width: 8),
                          Expanded(
                            child: _buildScopeTile(
                              context: context,
                              p: p,
                              icon: AppleIcons.settings,
                              iconColor: _cGray,
                              title: ctrl.t('Settings'),
                              subtitle: 'Preferences',
                              selected: ctrl.backupSyncSettings,
                              onChanged: (v) {
                                ctrl.backupSyncSettings = v;
                                ctrl.saveSettings();
                                ctrl.notifyChanged();
                              },
                            ),
                          ),
                        ],
                      ),
                    ],
                  ),
                ),

                const SizedBox(height: 16),

                // ── 3. Automatic Backup (only when connected) ──
                if (acc.connected) ...[
                  SettingsGroup(
                    header: 'Automatic backup',
                    children: [
                      GlassSwitchRow(
                        leading: const GoogleBrandBadge(size: 32, child: GoogleDriveLogo(size: 18)),
                        title: 'Auto-backup to Drive',
                        value: acc.autoBackup,
                        onChanged: (v) => ctrl.setCloudAutoBackup(v),
                      ),
                      if (acc.autoBackup)
                        SettingsRow(
                          icon: AppleIcons.history,
                          iconColor: _cPurple,
                          title: 'Frequency',
                          value: CloudAccount.autoFreqLabel(acc.autoBackupFreq),
                          chevron: true,
                          onTap: () async {
                            final picked = await showGlassPickerSheet<int>(
                              context,
                              title: 'Auto-Backup Frequency',
                              selected: acc.autoBackupFreq,
                              accent: accent,
                              options: const [
                                (value: 0, label: 'Daily', subtitle: null),
                                (value: 1, label: 'Weekly', subtitle: null),
                                (value: 2, label: 'Monthly', subtitle: null),
                              ],
                            );
                            if (picked != null) await ctrl.setCloudAutoBackupFreq(picked);
                          },
                        ),
                    ],
                  ),
                  const SizedBox(height: 16),
                ],

                // ── 4. Local Backup (.axb — matches Vault Data section) ──
                SettingsGroup(
                  header: 'Local backup',
                  footer: !acc.connected
                      ? 'Backups are encrypted on this device before saving or uploading.'
                      : null,
                  children: [
                    SettingsRow(
                      icon: AppleIcons.share,
                      iconColor: _cTeal,
                      title: 'Export backup',
                      value: '.axb',
                      chevron: true,
                      onTap: () => _exportWithOptionalPass(context),
                    ),
                    SettingsRow(
                      icon: AppleIcons.download,
                      iconColor: _cGreen,
                      title: 'Import backup',
                      value: '.axb',
                      chevron: true,
                      onTap: () => _importLocal(context),
                    ),
                  ],
                ),

                // ── 5. Account & Cloud Management (when connected) ──
                if (acc.connected) ...[
                  const SizedBox(height: 16),
                  SettingsGroup(
                    header: 'Account',
                    footer: 'Backups are encrypted on this device before uploading to your private Google Drive storage.',
                    children: [
                      SettingsRow(
                        icon: AppleIcons.logout,
                        iconColor: p.bad,
                        title: 'Sign out',
                        subtitle: acc.email.isNotEmpty ? acc.email : 'Disconnect Google account',
                        destructive: true,
                        onTap: () async {
                          AurexHaptics.tick();
                          final ok = await showGlassConfirmDialog(
                            context,
                            title: 'Sign out of Google?',
                            message: 'Local bookmarks, history, and settings will stay on this device.',
                            confirmLabel: 'Sign out',
                            cancelLabel: ctrl.t('Cancel'),
                            destructive: true,
                          );
                          if (ok) {
                            AurexHaptics.windowClose();
                            await ctrl.signOutGoogle();
                          }
                        },
                      ),
                      SettingsRow(
                        icon: AppleIcons.delete,
                        iconColor: p.bad,
                        title: 'Delete cloud backup',
                        value: 'Drive',
                        valueColor: p.badText,
                        destructive: true,
                        onTap: () async {
                          final ok = await showGlassConfirmDialog(
                            context,
                            title: 'Delete cloud backup?',
                            message: 'Removes your encrypted Aurex backup from Google Drive. Local data stays safe.',
                            confirmLabel: ctrl.t('Delete'),
                            cancelLabel: ctrl.t('Cancel'),
                            destructive: true,
                          );
                          if (ok) await ctrl.deleteCloudBackup();
                        },
                      ),
                    ],
                  ),
                ],
              ],
            ),
          ),
        );
      },
    );
  }
}

// ── Sub-Page 2: 36 On-Device Languages (`LangUi.kt` 1:1) ─────────────────────

class LanguageSettingsScreen extends StatefulWidget {
  final BrowserController ctrl;
  final int initialTab;
  const LanguageSettingsScreen({super.key, required this.ctrl, this.initialTab = 0});

  @override
  State<LanguageSettingsScreen> createState() => _LanguageSettingsScreenState();
}

class _LanguageSettingsScreenState extends State<LanguageSettingsScreen> {
  late int _tab; // 0 = App Language, 1 = Website Language
  String _search = '';
  final ExpandingSearchFabController _searchFabCtrl = ExpandingSearchFabController();

  @override
  void initState() {
    super.initState();
    _tab = widget.initialTab;
  }

  @override
  void dispose() {
    _searchFabCtrl.dispose();
    super.dispose();
  }

  @override
  Widget build(BuildContext context) {
    final ctrl = widget.ctrl;
    final p = AurexPalette.of(context);

    return AnimatedBuilder(
      animation: ctrl.settingsRevision,
      builder: (context, _) {
        final accent = ctrl.accentColor;
        final activeChoice = _tab == 0 ? ctrl.lang.appLangChoice : ctrl.lang.webLangChoice;
        final list = kAurexLanguages.where((l) {
          if (_search.isEmpty) return true;
          return l.englishName.toLowerCase().contains(_search) ||
              l.nativeName.toLowerCase().contains(_search) ||
              l.code.contains(_search);
        }).toList();

        return AurexGlassScaffold(
          title: ctrl.t('Language'),
          onClose: () => Navigator.pop(context),
          dark: p.dark,
          pureOled: ctrl.pureOled,
          wallpaperId: ctrl.wallpaperId,
          headerExtra: Padding(
            padding: const EdgeInsets.fromLTRB(16, 2, 16, 8),
            child: GlassSegmented(
              options: [ctrl.t('App language'), ctrl.t('Website language')],
              selected: _tab,
              accent: accent,
              onSelect: (idx) => setState(() => _tab = idx),
            ),
          ),
          bottomOverlay: ExpandingSearchFab(
            query: _search,
            onQuery: (v) => setState(() => _search = v.trim().toLowerCase()),
            placeholder: 'Search 36 languages…',
            accent: accent,
            controller: _searchFabCtrl,
          ),
          body: AurexScrollEdgeWrapper(
            child: ListView(
              scrollCacheExtent: const ScrollCacheExtent.pixels(640),
              physics: const AurexBouncingScrollPhysics(parent: AlwaysScrollableScrollPhysics()),
              padding: EdgeInsets.fromLTRB(16, AurexGlassScaffold.scrollTopPadding(context, extraHeight: 54), 16, MediaQuery.paddingOf(context).bottom + 98),
              children: [
                            SettingsGroup(
                              children: [
                                SettingsRow(
                                  title: 'Auto · ${_tab == 0 ? LangService.deviceName() : ctrl.lang.nameOfWebAuto()}',
                                  trailing: activeChoice == 'auto' ? AppleIcon(AppleIcons.check, size: 18, color: accent) : null,
                                  onTap: () => _tab == 0 ? ctrl.setAppLanguage('auto') : ctrl.setWebsiteLanguage('auto'),
                                ),
                              ],
                            ),
                            const SizedBox(height: 14),
                            SettingsGroup(
                              children: list.map((l) {
                                final selected = activeChoice == l.code;
                                return SettingsRow(
                                  title: l.nativeName,
                                  subtitle: l.englishName,
                                  trailing: selected ? AppleIcon(AppleIcons.check, size: 18, color: accent) : null,
                                  onTap: () => _tab == 0 ? ctrl.setAppLanguage(l.code) : ctrl.setWebsiteLanguage(l.code),
                                );
                              }).toList(),
                            ),
                          ],
                        ),
                      ),
        );
      },
    );
  }
}

// ── Sub-Page 3: CrashVault & Diagnostics ─────────────────────────────────────

class DiagnosticsScreen extends StatefulWidget {
  final BrowserController ctrl;
  const DiagnosticsScreen({super.key, required this.ctrl});

  @override
  State<DiagnosticsScreen> createState() => _DiagnosticsScreenState();
}

class _DiagnosticsScreenState extends State<DiagnosticsScreen> {
  String _report = '';
  bool _loading = true;

  @override
  void initState() {
    super.initState();
    _load();
  }

  Future<void> _load() async {
    setState(() => _loading = true);
    final c = widget.ctrl;
    await c.refreshCacheSize();
    final netLabel = await NetworkAdvisor.statusLabel();
    final tab = c.activeTab;
    final snapshot = <String, Object?>{
      'Tabs': '${c.tabs.length} total (${c.liveWebViewCount} live, ${c.sleepingTabCount} sleeping, ${c.tabs.where((t) => t.incognito).length} private) · activeTabId=${tab.id}',
      'Active tab': tab.isHome
          ? 'Home'
          : '${AppLog.url(tab.url, incognito: tab.incognito)} · loading=${tab.progress < 1.0} (${(tab.progress * 100).round()}%)',
      'Media/Player': 'useAurexPlayer=${c.useAurexPlayer} · bgPlay=${c.backgroundPlay} · autoPip=${c.autoPip} · inlinePip=${c.inlinePip != null} · inPip=${c.inPipMode} · audio=${c.audioState.active} · webAudioPill=${c.webAudioPillTabId != null} · inlineWebPlayer=${c.inInlineWebPlayer}',
      'Features': 'adblock=${c.adblock} · darkWeb=${c.darkWeb} · distraction=${c.distractionSession != null} · compact=${c.compactUi} · toolbarRows=${c.toolbarRows} · barTop=${c.barTop} · glass=${(c.glassStrength * 100).round()}% · reducedMotion=${c.reducedMotion}',
      'UI': 'inSubRoute=${c.inSubRoute} · pureOled=${c.pureOled}',
    };
    final rep = await AppLog.collectReport(
      coldStartMs: c.coldStartMs,
      perfTierLabel: AurexPerfTier.instance.label,
      networkLabel: netLabel,
      cacheBytes: c.cacheSizeBytes,
      stateSnapshot: snapshot,
    );
    if (mounted) {
      setState(() {
        _report = rep;
        _loading = false;
      });
    }
  }

  @override
  Widget build(BuildContext context) {
    final ctrl = widget.ctrl;
    final p = AurexPalette.of(context);
    final accent = ctrl.accentColor;

    return AurexGlassScaffold(
      title: 'Diagnostics',
      onClose: () => Navigator.pop(context),
      dark: p.dark,
      pureOled: ctrl.pureOled,
      wallpaperId: ctrl.wallpaperId,
      body: AurexScrollEdgeWrapper(
        child: ListView(
          scrollCacheExtent: const ScrollCacheExtent.pixels(640),
          physics: const AurexBouncingScrollPhysics(parent: AlwaysScrollableScrollPhysics()),
          padding: EdgeInsets.fromLTRB(16, AurexGlassScaffold.scrollTopPadding(context), 16, MediaQuery.paddingOf(context).bottom + 40),
          children: [
                    SettingsGroup(
                      header: 'Performance & storage',
                      children: [
                        SettingsRow(
                          title: 'Performance & RAM',
                          subtitle: 'Cold start: ${ctrl.coldStartMs} ms · ${ctrl.liveWebViewCount} live / ${ctrl.sleepingTabCount} sleeping tabs',
                          icon: AppleIcons.speed,
                          iconColor: _cGreen,
                          trailing: AurexSectionActionPill(
                            label: 'Trim RAM',
                            showChevron: false,
                            accent: accent,
                            onTap: () {
                              ctrl.trimMemory(aggressive: false);
                              ctrl.notify('Idle tabs hibernated & image cache trimmed');
                              setState(() {});
                            },
                          ),
                        ),
                        SettingsRow(
                          title: 'Browser Cache',
                          subtitle: formatBytes(ctrl.cacheSizeBytes).isEmpty ? '0 B used' : '${formatBytes(ctrl.cacheSizeBytes)} cached',
                          icon: AppleIcons.delete,
                          iconColor: _cOrange,
                          trailing: AurexSectionActionPill(
                            label: ctrl.t('Clear'),
                            showChevron: false,
                            accent: p.badText,
                            onTap: () async {
                              await ctrl.clearAllCacheNow();
                              await _load();
                            },
                          ),
                        ),
                      ],
                    ),
                    const SizedBox(height: 14),
                    Row(
                      children: [
                        Expanded(
                          child: GlassPillButton(
                            text: 'Copy log',
                            icon: AppleIcons.copy,
                            accent: true,
                            accentColor: accent,
                            enabled: _report.isNotEmpty,
                            padding: const EdgeInsets.symmetric(horizontal: 12, vertical: 10),
                            onTap: () {
                              Clipboard.setData(ClipboardData(text: _report));
                              ctrl.notify('Diagnostic report copied');
                            },
                          ),
                        ),
                        const SizedBox(width: 8),
                        Expanded(
                          child: GlassPillButton(
                            text: ctrl.t('Share'),
                            icon: AppleIcons.share,
                            enabled: _report.isNotEmpty,
                            padding: const EdgeInsets.symmetric(horizontal: 12, vertical: 10),
                            onTap: () => NativeBridge.shareText(_report),
                          ),
                        ),
                        const SizedBox(width: 8),
                        GlassIconButton(
                          icon: AppleIcons.delete,
                          semanticLabel: 'Clear logs',
                          size: 42,
                          iconSize: 18,
                          tint: p.badText,
                          onTap: () async {
                            await AppLog.clear();
                            ctrl.lastCrashSummary = '';
                            ctrl.notify('Logs cleared');
                            await _load();
                          },
                        ),
                      ],
                    ),
                    const SizedBox(height: 14),
                    GlassSurface(
                      radius: kVerticalCardRadius,
                      variant: GlassVariant.grouped,
                      useBlur: false,
                      padding: const EdgeInsets.all(14),
                      child: _loading
                          ? Center(child: Padding(padding: const EdgeInsets.all(18), child: CircularProgressIndicator(color: accent)))
                          : SelectableText(
                              _report.isEmpty ? 'No logs recorded yet.' : _report,
                              style: TextStyle(color: p.textPrimary, fontSize: 11.5, fontFamily: 'monospace', height: 1.45),
                            ),
                    ),
                  ],
                ),
              ),
    );
  }
}

// ── Sub-Page 4: Open-Source Credits ──────────────────────────────────────────

class CreditsScreen extends StatelessWidget {
  final BrowserController ctrl;
  const CreditsScreen({super.key, required this.ctrl});

  static const _libs = [
    ('Flutter', 'BSD 3-Clause · Cross-platform rendering engine'),
    ('AndroidX WebKit & Browser', 'Apache 2.0 · WebView Client Hints & Custom Tabs'),
    ('AndroidX Media3 ExoPlayer', 'Apache 2.0 · Native HLS/DASH/MP4 video & audio playback'),
    ('Google ML Kit Translate', 'On-device offline neural translation (36 languages)'),
    ('EasyList & OISD Rules', 'GPLv3 / MIT · Community ad & tracker filter rules'),
    ('SponsorBlock API', 'CC BY-NC-SA 4.0 · Crowdsourced YouTube segment skipping'),
    ('Rust aurex_core', 'MIT / Apache 2.0 · Native Rust adblock, crypto, SHA-256 & downloader engine'),
  ];

  @override
  Widget build(BuildContext context) {
    final p = AurexPalette.of(context);
    return AurexGlassScaffold(
      title: ctrl.t('Credits'),
      onClose: () => Navigator.pop(context),
      dark: p.dark,
      pureOled: ctrl.pureOled,
      wallpaperId: ctrl.wallpaperId,
      body: AurexScrollEdgeWrapper(
        child: ListView(
          scrollCacheExtent: const ScrollCacheExtent.pixels(640),
          physics: const AurexBouncingScrollPhysics(parent: AlwaysScrollableScrollPhysics()),
          padding: EdgeInsets.fromLTRB(16, AurexGlassScaffold.scrollTopPadding(context), 16, MediaQuery.paddingOf(context).bottom + 40),
          children: [
                    GlassSurface(
                      radius: kCardRadius,
                      variant: GlassVariant.grouped,
                      useBlur: false,
                      padding: const EdgeInsets.all(16),
                      child: Row(
                        children: [
                          const AurexLogo(size: 52),
                          const SizedBox(width: 14),
                          Expanded(
                            child: Column(
                              crossAxisAlignment: CrossAxisAlignment.start,
                              children: [
                                Text('Aurex Browser · GNU GPLv3', style: TextStyle(color: p.textPrimary, fontSize: 16, fontWeight: FontWeight.w700)),
                                const SizedBox(height: 4),
                                Text(
                                  'Built by Aman Kumar Patel (aman-nitb-cse). Free, open-source, zero telemetry, zero ads.',
                                  style: TextStyle(color: p.textSecondary, fontSize: 12.5, height: 1.38),
                                ),
                              ],
                            ),
                          ),
                        ],
                      ),
                    ),
                    const SizedBox(height: 16),
                    SettingsGroup(
                      header: 'Open-source components',
                      children: _libs.map((item) => SettingsRow(title: item.$1, subtitle: item.$2)).toList(),
                    ),
                  ],
                ),
              ),
    );
  }
}

// ── Sub-Page 5: Toolbar Customizer (`ToolbarSettings` 1:1) ───────────────────

({AppleIconData icon, Color color}) _menuActionStyle(MenuAction action, Color accent) => switch (action) {
  MenuAction.newTab => (icon: AppleIcons.add, color: _cBlue),
  MenuAction.privateTab => (icon: AppleIcons.incognito, color: _cPurple),
  MenuAction.history => (icon: AppleIcons.history, color: _cPurple),
  MenuAction.bookmark => (icon: AppleIcons.bookmark, color: _cOrange),
  MenuAction.mediaHub => (icon: AppleIcons.playCircle, color: _cRed),
  MenuAction.downloads => (icon: AppleIcons.download, color: _cBlue),
  MenuAction.find => (icon: AppleIcons.search, color: _cOrange),
  MenuAction.desktop => (icon: AppleIcons.desktopWindows, color: _cBlue),
  MenuAction.darkSite => (icon: AppleIcons.darkMode, color: _cPurple),
  MenuAction.distraction => (icon: AppleIcons.visibilityOff, color: _cBlue),
  MenuAction.share => (icon: AppleIcons.share, color: _cTeal),
  MenuAction.reader => (icon: AppleIcons.article, color: _cGreen),
  MenuAction.tts => (icon: AppleIcons.audiotrack, color: _cOrange),
  MenuAction.splitScreen => (icon: AppleIcons.splitScreen, color: _cTeal),
  MenuAction.screenshot => (icon: AppleIcons.screenshot, color: _cGreen),
  MenuAction.printPdf => (icon: AppleIcons.doc, color: _cBlue),
  MenuAction.addHome => (icon: AppleIcons.addHome, color: _cGreen),
  MenuAction.extensions => (icon: AppleIcons.extension, color: _cPurple),
  MenuAction.settings => (icon: AppleIcons.settings, color: _cGray),
};

class ToolbarCustomizerScreen extends StatefulWidget {
  final BrowserController ctrl;
  const ToolbarCustomizerScreen({super.key, required this.ctrl});

  @override
  State<ToolbarCustomizerScreen> createState() => _ToolbarCustomizerScreenState();
}

class _ToolbarCustomizerScreenState extends State<ToolbarCustomizerScreen> {
  String? _draggingToolbarId;

  @override
  Widget build(BuildContext context) {
    final ctrl = widget.ctrl;
    final p = AurexPalette.of(context);
    return AnimatedBuilder(
      animation: Listenable.merge([
        ctrl.toolbarRevision,
        ctrl.settingsRevision,
        ctrl.themeRevision,
      ]),
      builder: (context, _) {
        final accent = ctrl.accentColor;
        final items = ctrl.toolbarItems.contains('menu')
            ? ctrl.toolbarItems
            : [...ctrl.toolbarItems, 'menu'];
        final available = kAllToolbarActions.where((a) => !items.contains(a.id)).toList();
        final draggingRemovable = _draggingToolbarId != null && _draggingToolbarId != 'menu';

        return AurexGlassScaffold(
          title: ctrl.t('Toolbar'),
          onClose: () => Navigator.pop(context),
          dark: p.dark,
          pureOled: ctrl.pureOled,
          wallpaperId: ctrl.wallpaperId,
          headerExtra: Padding(
            padding: const EdgeInsets.fromLTRB(14, 4, 14, 12),
            child: AurexInteractiveToolbar(
              ctrl: ctrl,
              accent: accent,
              onToolbarDragChanged: (id) {
                if (_draggingToolbarId != id && mounted) {
                  setState(() => _draggingToolbarId = id);
                }
              },
            ),
          ),
          body: AurexScrollEdgeWrapper(
            child: Builder(
              builder: (listCtx) {
                final availableDropZone = DragTarget<String>(
                  onWillAcceptWithDetails: (details) =>
                      items.contains(details.data) && details.data != 'menu',
                  onAcceptWithDetails: (details) {
                    AurexHaptics.destructive();
                    ctrl.removeToolbarControl(details.data);
                    if (mounted) setState(() => _draggingToolbarId = null);
                  },
                  builder: (_, candidateData, __) {
                    final hoveringRemove = candidateData.isNotEmpty;
                    final showRemoveCue = hoveringRemove || draggingRemovable;
                    return AnimatedContainer(
                      duration: const Duration(milliseconds: 160),
                      curve: AurexMotion.easeSpring,
                      decoration: BoxDecoration(
                        borderRadius: BorderRadius.circular(24),
                        border: showRemoveCue
                            ? Border.all(
                                color: p.bad.withAlpha(hoveringRemove ? 200 : 105),
                                width: hoveringRemove ? 1.6 : 1.0,
                              )
                            : null,
                        color: hoveringRemove
                            ? p.bad.withAlpha(p.dark ? 28 : 16)
                            : Colors.transparent,
                      ),
                      child: SettingsGroup(
                        header: hoveringRemove
                            ? 'DROP HERE TO REMOVE'
                            : (draggingRemovable ? 'DRAG HERE TO REMOVE' : 'AVAILABLE ICONS'),
                        children: [
                          if (available.isEmpty)
                            Padding(
                              padding: const EdgeInsets.all(14),
                              child: Text(
                                'All icons are on your toolbar.',
                                style: TextStyle(color: p.textSecondary, fontSize: 13),
                              ),
                            )
                          else
                            Padding(
                              padding: const EdgeInsets.fromLTRB(10, 14, 10, 14),
                              child: Column(
                                mainAxisSize: MainAxisSize.min,
                                children: [
                                  for (int rowStart = 0; rowStart < available.length; rowStart += 4) ...[
                                    if (rowStart > 0) const SizedBox(height: 12),
                                    Row(
                                      crossAxisAlignment: CrossAxisAlignment.start,
                                      children: [
                                        for (int col = 0; col < 4; col++) ...[
                                          if (col > 0) const SizedBox(width: 6),
                                          Expanded(
                                            child: rowStart + col >= available.length
                                                ? const SizedBox.shrink()
                                                : Builder(
                                                    builder: (_) {
                                                      final a = available[rowStart + col];
                                                      final atLimit = items.length >= kToolbarMaxItems;
                                                      final shortLabel = a.label == 'Long screenshot' ? 'Screenshot' : a.label;
                                                      final iconWidget = IgnorePointer(
                                                        child: a.id == 'tabs'
                                                            ? AurexTabCounterButton(
                                                                count: ctrl.tabs.length,
                                                                size: 40,
                                                                onTap: () {},
                                                              )
                                                            : AurexToolbarCircleButton(
                                                                icon: AurexToolbarSpec.iconFor(a.id),
                                                                semanticLabel: a.label,
                                                                size: 40,
                                                                iconSize: AurexToolbarSpec.iconSizeFor(40),
                                                                enabled: !atLimit,
                                                                onTap: () {},
                                                              ),
                                                      );

                                                      final tileBody = Column(
                                                        mainAxisAlignment: MainAxisAlignment.center,
                                                        mainAxisSize: MainAxisSize.min,
                                                        children: [
                                                          iconWidget,
                                                          const SizedBox(height: 6),
                                                          Text(
                                                            shortLabel,
                                                            style: TextStyle(color: p.textSecondary, fontSize: 11, fontWeight: FontWeight.w500),
                                                            maxLines: 1,
                                                            overflow: TextOverflow.ellipsis,
                                                            textAlign: TextAlign.center,
                                                          ),
                                                        ],
                                                      );
                                                      final tile = atLimit ? Opacity(opacity: 0.42, child: tileBody) : tileBody;

                                                      if (atLimit) return tile;
                                                      final tappableTile = GestureDetector(
                                                        behavior: HitTestBehavior.opaque,
                                                        onTap: () {
                                                          AurexHaptics.tick();
                                                          ctrl.addToolbarControl(a.id);
                                                        },
                                                        child: tile,
                                                      );
                                                      return LongPressDraggable<String>(
                                                        data: a.id,
                                                        delay: const Duration(milliseconds: 110),
                                                        dragAnchorStrategy: pointerDragAnchorStrategy,
                                                        onDragStarted: AurexHaptics.dragStart,
                                                        feedback: Material(
                                                          color: Colors.transparent,
                                                          child: Transform.translate(
                                                            offset: const Offset(-22, -32),
                                                            child: Transform.scale(
                                                              scale: 1.15,
                                                              child: IgnorePointer(
                                                                child: a.id == 'tabs'
                                                                    ? AurexTabCounterButton(count: ctrl.tabs.length, size: 40, tint: accent, onTap: () {})
                                                                    : AurexToolbarCircleButton(
                                                                        icon: AurexToolbarSpec.iconFor(a.id),
                                                                        semanticLabel: a.label,
                                                                        size: 40,
                                                                        iconSize: AurexToolbarSpec.iconSizeFor(40),
                                                                        tint: accent,
                                                                        onTap: () {},
                                                                      ),
                                                              ),
                                                            ),
                                                          ),
                                                        ),
                                                        childWhenDragging: Opacity(opacity: 0.3, child: tile),
                                                        child: tappableTile,
                                                      );
                                                    },
                                                  ),
                                          ),
                                        ],
                                      ],
                                    ),
                                  ],
                                ],
                              ),
                            ),
                        ],
                      ),
                    );
                  },
                );
                final listItems = <Widget>[
                        availableDropZone,
                        const SizedBox(height: 14),
                        SettingsGroup(
                          header: ctrl.t('Behavior'),
                          children: [
                            SettingsChoiceRow(
                              icon: AppleIcons.toolbarBar,
                              iconColor: _cBlue,
                              title: ctrl.t('Toolbar position'),
                              options: [ctrl.t('Bottom'), ctrl.t('Top')],
                              selected: ctrl.barTop ? 1 : 0,
                              accent: accent,
                              segmentWidth: 148.0,
                              onSelect: (idx) {
                                AurexHaptics.tick();
                                ctrl.barTop = idx == 1;
                                ctrl.toolbarRevision.value++;
                                ctrl.saveSettings();
                                ctrl.notifyChanged();
                                ctrl.pushPrivacyFlagsToAllTabs();
                              },
                            ),
                            SettingsChoiceRow(
                              icon: AppleIcons.tabs,
                              iconColor: _cPurple,
                              title: 'Rows',
                              options: const ['Single', 'Double'],
                              selected: ctrl.toolbarRows == 2 ? 1 : 0,
                              accent: accent,
                              segmentWidth: 148.0,
                              onSelect: (idx) {
                                AurexHaptics.tick();
                                ctrl.toolbarRows = idx == 1 ? 2 : 1;
                                ctrl.toolbarRevision.value++;
                                ctrl.saveSettings();
                                ctrl.notifyChanged();
                              },
                            ),
                            GlassSwitchRow(
                              title: ctrl.t('Floating toolbar'),
                              value: ctrl.overlayToolbar,
                              onChanged: (v) {
                                ctrl.overlayToolbar = v;
                                if (!v) ctrl.barVisible = true;
                                ctrl.toolbarRevision.value++;
                                ctrl.saveSettings();
                                ctrl.notifyChanged();
                                ctrl.pushPrivacyFlagsToAllTabs();
                              },
                            ),
                            if (ctrl.overlayToolbar)
                              GlassSwitchRow(
                                title: ctrl.t('Auto-hide on scroll'),
                                value: ctrl.autoHideToolbar,
                                onChanged: (v) {
                                  ctrl.autoHideToolbar = v;
                                  if (!v) ctrl.barVisible = true;
                                  ctrl.toolbarRevision.value++;
                                  ctrl.saveSettings();
                                  ctrl.notifyChanged();
                                  ctrl.pushPrivacyFlagsToAllTabs();
                                },
                              ),
                          ],
                        ),
                        const SizedBox(height: 14),
                        SettingsGroup(
                          children: [
                            SettingsRow(
                              icon: AppleIcons.refresh,
                              iconColor: _cGray,
                              title: ctrl.t('Reset toolbar'),
                              onTap: () {
                                AurexHaptics.tick();
                                ctrl.resetToolbarDefaults();
                              },
                            ),
                          ],
                        ),
                ];
                return ListView.builder(
                  scrollCacheExtent: const ScrollCacheExtent.pixels(480),
                  physics: const AurexBouncingScrollPhysics(parent: AlwaysScrollableScrollPhysics()),
                  padding: EdgeInsets.fromLTRB(14, AurexGlassScaffold.scrollTopPadding(listCtx, hasSubtitle: true, extraHeight: ctrl.toolbarRows == 2 ? 124 : 72), 14, MediaQuery.paddingOf(listCtx).bottom + 36),
                  itemCount: listItems.length,
                  itemBuilder: (_, i) => listItems[i],
                );
              },
            ),
          ),
        );
      },
    );
  }
}

class MenuCustomizerScreen extends StatelessWidget {
  final BrowserController ctrl;
  const MenuCustomizerScreen({super.key, required this.ctrl});

  @override
  Widget build(BuildContext context) {
    final p = AurexPalette.of(context);
    final scope = AurexGlassScope.of(context);
    return AnimatedBuilder(
      animation: ctrl.settingsRevision,
      builder: (context, _) {
        final accent = ctrl.accentColor;
        final visible = ctrl.menuListOrder;
        final hidden = ctrl.hiddenMenuActions;
        final topPad = AurexGlassScaffold.scrollTopPadding(context, hasSubtitle: true);
        final botPad = MediaQuery.paddingOf(context).bottom + 40;
        final cardFill = p.groupedFill(scope.glassStrength);
        final borderCol = p.dark
            ? Colors.white.withValues(alpha: 0.10)
            : const Color(0xFF0F172A).withValues(alpha: 0.08);

        return AurexGlassScaffold(
          title: ctrl.t('Menu'),
          subtitle: '${visible.length} shown · ${hidden.length} hidden',
          onClose: () => Navigator.pop(context),
          dark: p.dark,
          pureOled: ctrl.pureOled,
          wallpaperId: ctrl.wallpaperId,
          body: AurexScrollEdgeWrapper(
            child: CustomScrollView(
              scrollCacheExtent: const ScrollCacheExtent.pixels(640),
              physics: const AurexBouncingScrollPhysics(parent: AlwaysScrollableScrollPhysics()),
              slivers: [
                SliverPadding(
                  padding: EdgeInsets.fromLTRB(16, topPad, 16, 0),
                  sliver: SliverToBoxAdapter(
                    child: Padding(
                      padding: const EdgeInsets.fromLTRB(6, 0, 6, 8),
                      child: Row(
                        children: [
                          Text(
                            'IN MENU (${visible.length})',
                            style: TextStyle(
                              color: p.textTertiary,
                              fontSize: 11,
                              fontWeight: FontWeight.w700,
                              letterSpacing: 0.6,
                            ),
                          ),
                          const Spacer(),
                          Text(
                            'Drag :: or swipe right to hide',
                            style: TextStyle(color: p.textTertiary, fontSize: 11),
                          ),
                        ],
                      ),
                    ),
                  ),
                ),
                if (visible.isEmpty)
                  SliverPadding(
                    padding: const EdgeInsets.symmetric(horizontal: 16),
                    sliver: SliverToBoxAdapter(
                      child: GlassSurface(
                        radius: kCardRadius,
                        variant: GlassVariant.grouped,
                        useBlur: false,
                        child: Padding(
                          padding: const EdgeInsets.symmetric(horizontal: 16, vertical: 22),
                          child: Center(
                            child: Text(
                              'All menu items hidden · tap + below to show',
                              style: TextStyle(color: p.textTertiary, fontSize: 13),
                              textAlign: TextAlign.center,
                            ),
                          ),
                        ),
                      ),
                    ),
                  )
                else
                  SliverPadding(
                    padding: const EdgeInsets.symmetric(horizontal: 16),
                    sliver: SliverReorderableList(
                      itemCount: visible.length,
                      onReorderStart: (_) => AurexHaptics.dragStart(),
                      onReorderItem: (oldIdx, newIdx) {
                        AurexHaptics.tick();
                        ctrl.reorderMenuList(oldIdx, newIdx);
                      },
                      proxyDecorator: (child, index, animation) => Material(
                        type: MaterialType.transparency,
                        elevation: 4,
                        shadowColor: Colors.black.withValues(alpha: 0.22),
                        borderRadius: BorderRadius.circular(14),
                        child: child,
                      ),
                      itemBuilder: (_, idx) {
                        final action = visible[idx];
                        final style = _menuActionStyle(action, accent);
                        final isFirst = idx == 0;
                        final isLast = idx == visible.length - 1;
                        final radius = BorderRadius.vertical(
                          top: isFirst ? const Radius.circular(kCardRadius) : Radius.zero,
                          bottom: isLast ? const Radius.circular(kCardRadius) : Radius.zero,
                        );

                        final row = DecoratedBox(
                          decoration: BoxDecoration(
                            color: cardFill,
                            borderRadius: radius,
                            border: Border(
                              left: BorderSide(color: borderCol, width: 0.7),
                              right: BorderSide(color: borderCol, width: 0.7),
                              top: isFirst ? BorderSide(color: borderCol, width: 0.7) : BorderSide.none,
                              bottom: isLast
                                  ? BorderSide(color: borderCol, width: 0.7)
                                  : BorderSide(color: p.separator, width: 0.5),
                            ),
                          ),
                          child: Padding(
                            padding: const EdgeInsets.symmetric(horizontal: 16, vertical: 10),
                            child: Row(
                              children: [
                                SettingsSquircle(icon: style.icon, color: style.color),
                                const SizedBox(width: 12),
                                Expanded(
                                  child: Text(
                                    action.label,
                                    style: TextStyle(color: p.textPrimary, fontSize: 15, fontWeight: FontWeight.w500),
                                    maxLines: 1,
                                    overflow: TextOverflow.ellipsis,
                                  ),
                                ),
                                GlowPress(
                                  onTap: () {
                                    AurexHaptics.tick();
                                    ctrl.hideMenuAction(action);
                                  },
                                  radius: 9,
                                  child: Padding(
                                    padding: const EdgeInsets.all(6),
                                    child: AppleIcon(AppleIcons.visibilityOff, size: 16, color: p.textTertiary),
                                  ),
                                ),
                                const SizedBox(width: 4),
                                ReorderableDragStartListener(
                                  index: idx,
                                  child: Padding(
                                    padding: const EdgeInsets.symmetric(horizontal: 4, vertical: 6),
                                    child: AppleIcon(AppleIcons.dragHandle, size: 19, color: p.textTertiary),
                                  ),
                                ),
                              ],
                            ),
                          ),
                        );

                        return RepaintBoundary(
                          key: ValueKey('mc_${action.id}'),
                          child: ClipRRect(
                            borderRadius: radius,
                            child: SwipeActionRow(
                              itemKey: ValueKey('mc_swipe_${action.id}'),
                              cornerRadius: 14,
                              deleteIcon: AppleIcons.visibilityOff,
                              deleteColor: p.warn,
                              onDelete: () => ctrl.hideMenuAction(action),
                              child: row,
                            ),
                          ),
                        );
                      },
                    ),
                  ),
                SliverPadding(
                  padding: EdgeInsets.fromLTRB(16, 0, 16, botPad),
                  sliver: SliverToBoxAdapter(
                    child: Column(
                      crossAxisAlignment: CrossAxisAlignment.start,
                      children: [
                        if (hidden.contains(MenuAction.settings))
                          Padding(
                            padding: const EdgeInsets.fromLTRB(6, 10, 6, 0),
                            child: Text(
                              'Tip: Long-press ⋯ on toolbar to open Settings anytime.',
                              style: TextStyle(color: p.textTertiary, fontSize: 11.5),
                            ),
                          ),
                        if (hidden.isNotEmpty) ...[
                          const SizedBox(height: 18),
                          Padding(
                            padding: const EdgeInsets.fromLTRB(6, 0, 6, 8),
                            child: Text(
                              'HIDDEN (${hidden.length})',
                              style: TextStyle(
                                color: p.textTertiary,
                                fontSize: 12,
                                fontWeight: FontWeight.w600,
                                letterSpacing: 0.35,
                              ),
                            ),
                          ),
                          GlassSurface(
                            radius: kCardRadius,
                            variant: GlassVariant.grouped,
                            useBlur: false,
                            child: Column(
                              children: [
                                for (var i = 0; i < hidden.length; i++) ...[
                                  (() {
                                    final action = hidden[i];
                                    final style = _menuActionStyle(action, accent);
                                    return Padding(
                                      padding: const EdgeInsets.symmetric(horizontal: 16, vertical: 10),
                                      child: Row(
                                        children: [
                                          Opacity(
                                            opacity: 0.55,
                                            child: SettingsSquircle(icon: style.icon, color: style.color),
                                          ),
                                          const SizedBox(width: 12),
                                          Expanded(
                                            child: Text(
                                              action.label,
                                              style: TextStyle(color: p.textSecondary, fontSize: 15, fontWeight: FontWeight.w500),
                                            ),
                                          ),
                                          GlassIconButton(
                                            icon: AppleIcons.add,
                                            semanticLabel: 'Show ${action.label}',
                                            size: 30,
                                            iconSize: 15,
                                            filled: false,
                                            tint: accent,
                                            onTap: () {
                                              AurexHaptics.tick();
                                              ctrl.showMenuAction(action);
                                            },
                                          ),
                                        ],
                                      ),
                                    );
                                  })(),
                                  if (i < hidden.length - 1) const GlassDivider(indent: 62),
                                ],
                              ],
                            ),
                          ),
                        ],
                        const SizedBox(height: 18),
                        SettingsGroup(
                          children: [
                            SettingsRow(
                              icon: AppleIcons.visibility,
                              iconColor: accent,
                              title: 'Show all',
                              onTap: () {
                                AurexHaptics.tick();
                                ctrl.showAllMenuActions();
                              },
                            ),
                            SettingsRow(
                              icon: AppleIcons.refresh,
                              iconColor: _cGray,
                              title: 'Reset to default',
                              onTap: () {
                                AurexHaptics.tick();
                                ctrl.resetMenuOrder();
                              },
                            ),
                          ],
                        ),
                      ],
                    ),
                  ),
                ),
              ],
            ),
          ),
        );
      },
    );
  }
}
