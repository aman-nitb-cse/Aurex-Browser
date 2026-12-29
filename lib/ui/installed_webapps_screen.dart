import 'dart:convert';
import 'dart:typed_data';
import 'package:flutter/material.dart';
import '../core/browser_controller.dart';
import '../core/native_bridge.dart';
import '../theme/apple_icons.dart';
import '../theme/aurex_components.dart';
import '../theme/aurex_theme.dart';
import '../theme/favicon_avatar.dart';

class InstalledWebAppsScreen extends StatefulWidget {
  final BrowserController ctrl;
  const InstalledWebAppsScreen({super.key, required this.ctrl});

  @override
  State<InstalledWebAppsScreen> createState() => _InstalledWebAppsScreenState();
}

class _InstalledWebAppsScreenState extends State<InstalledWebAppsScreen> {
  List<Map<String, dynamic>> _apps = const [];
  bool _loading = true;

  @override
  void initState() {
    super.initState();
    _load();
  }

  Future<void> _load() async {
    final items = await NativeBridge.getInstalledWebApps();
    if (!mounted) return;
    setState(() {
      _apps = items;
      _loading = false;
    });
  }

  Widget _appIcon(Map<String, dynamic> app, {double size = 40}) {
    final b64 = (app['iconBase64'] as String?) ?? '';
    if (b64.isNotEmpty) {
      try {
        final bytes = Uint8List.fromList(base64Decode(b64));
        return ClipRRect(
          borderRadius: BorderRadius.circular(size * 0.26),
          child: Image.memory(
            bytes,
            width: size,
            height: size,
            cacheWidth: (size * 3).round(),
            cacheHeight: (size * 3).round(),
            fit: BoxFit.cover,
            gaplessPlayback: true,
          ),
        );
      } catch (_) {}
    }
    return SiteBadge(
      host: (app['host'] as String?) ?? '',
      size: size,
      letter: (app['title'] as String?) ?? 'W',
    );
  }

  Future<void> _openEditor(Map<String, dynamic> initial) async {
    final app = Map<String, dynamic>.from(initial);
    final id = (app['id'] as String?) ?? '';
    if (id.isEmpty) return;

    await showAurexModalSheet<void>(
      context: context,
      builder: (ctx) => StatefulBuilder(
        builder: (ctx, setSheet) {
          final p = AurexPalette.of(ctx);
          final accent = widget.ctrl.accentColor;

          Future<void> savePatch(Map<String, dynamic> patch) async {
            app.addAll(patch);
            setSheet(() {});
            await NativeBridge.updateInstalledWebApp(id, patch);
            _load();
          }

          Future<void> rename() async {
            final tc = TextEditingController(text: (app['title'] as String?) ?? '');
            final res = await showAurexDialog<String>(
              context: ctx,
              builder: (dctx) => Center(
                child: Material(
                  type: MaterialType.transparency,
                  child: Padding(
                    padding: const EdgeInsets.all(20),
                    child: ConstrainedBox(
                      constraints: const BoxConstraints(maxWidth: 336),
                      child: GlassSurface(
                        radius: kSheetRadius,
                        variant: GlassVariant.liquid,
                        padding: const EdgeInsets.all(20),
                        child: Column(
                          mainAxisSize: MainAxisSize.min,
                          crossAxisAlignment: CrossAxisAlignment.start,
                          children: [
                            Text(
                              'Rename Web App',
                              style: TextStyle(color: p.textPrimary, fontSize: 16.5, fontWeight: FontWeight.w700),
                            ),
                            const SizedBox(height: 12),
                            GlassSurface(
                              radius: 14,
                              variant: GlassVariant.tile,
                              useBlur: false,
                              padding: const EdgeInsets.symmetric(horizontal: 12, vertical: 2),
                              child: TextField(
                                controller: tc,
                                autofocus: true,
                                style: TextStyle(color: p.textPrimary, fontSize: 15),
                                decoration: const InputDecoration(border: InputBorder.none),
                              ),
                            ),
                            const SizedBox(height: 14),
                            Row(
                              mainAxisAlignment: MainAxisAlignment.end,
                              children: [
                                GlassPillButton(text: 'Cancel', onTap: () => Navigator.pop(dctx)),
                                const SizedBox(width: 8),
                                GlassPillButton(
                                  text: 'Save',
                                  accent: true,
                                  accentColor: accent,
                                  onTap: () => Navigator.pop(dctx, tc.text.trim()),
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
            disposeAfterRouteExit([tc]);
            if (res != null && res.isNotEmpty) {
              await savePatch({'title': res});
              widget.ctrl.notify('Renamed to "$res"');
            }
          }

          Future<void> changeIcon() async {
            final res = await NativeBridge.pickWebAppIcon(id);
            if (res['ok'] == true) {
              final nextB64 = res['iconBase64'] as String?;
              if (nextB64 != null && nextB64.isNotEmpty) {
                app['iconBase64'] = nextB64;
                setSheet(() {});
              }
              _load();
              widget.ctrl.notify('App icon updated');
            }
          }

          return SafeArea(
            top: false,
            child: Padding(
              padding: const EdgeInsets.fromLTRB(12, 8, 12, 12),
              child: GlassSurface(
                radius: kSheetRadius,
                variant: GlassVariant.liquid,
                padding: const EdgeInsets.fromLTRB(14, 10, 14, 14),
                child: SingleChildScrollView(
                  physics: const ClampingScrollPhysics(),
                  child: Column(
                    mainAxisSize: MainAxisSize.min,
                    children: [
                      Center(
                        child: Container(
                          width: 36,
                          height: 4,
                          decoration: BoxDecoration(
                            color: p.textTertiary.withValues(alpha: 0.45),
                            borderRadius: BorderRadius.circular(2),
                          ),
                        ),
                      ),
                      const SizedBox(height: 10),
                      Row(
                        children: [
                          _appIcon(app, size: 40),
                          const SizedBox(width: 12),
                          Expanded(
                            child: Column(
                              crossAxisAlignment: CrossAxisAlignment.start,
                              children: [
                                Text(
                                  (app['title'] as String?) ?? 'Web App',
                                  style: TextStyle(color: p.textPrimary, fontSize: 16, fontWeight: FontWeight.w700),
                                  maxLines: 1,
                                  overflow: TextOverflow.ellipsis,
                                ),
                                Text(
                                  (app['host'] as String?) ?? '',
                                  style: TextStyle(color: p.textTertiary, fontSize: 12),
                                  maxLines: 1,
                                  overflow: TextOverflow.ellipsis,
                                ),
                              ],
                            ),
                          ),
                          GlassPillButton(
                            text: 'Open',
                            icon: AppleIcons.openInBrowser,
                            accent: true,
                            accentColor: accent,
                            onTap: () {
                              Navigator.pop(ctx);
                              NativeBridge.launchInstalledWebApp(id);
                            },
                          ),
                        ],
                      ),
                      const SizedBox(height: 12),
                      SettingsGroup(
                        children: [
                          SettingsRow(
                            icon: AppleIcons.edit,
                            iconColor: const Color(0xFF0A84FF),
                            title: 'App Name',
                            value: (app['title'] as String?) ?? '',
                            chevron: true,
                            onTap: rename,
                          ),
                          SettingsRow(
                            icon: AppleIcons.palette,
                            iconColor: const Color(0xFFBF5AF2),
                            title: 'App Icon',
                            value: 'Gallery',
                            chevron: true,
                            onTap: changeIcon,
                          ),
                        ],
                      ),
                      const SizedBox(height: 10),
                      SettingsGroup(
                        header: 'APPEARANCE',
                        children: [
                          GlassSwitchRow(
                            icon: AppleIcons.darkMode,
                            iconColor: const Color(0xFF5E5CE6),
                            title: 'Dark Mode',
                            value: app['darkMode'] != false,
                            onChanged: (v) => savePatch({'darkMode': v}),
                          ),
                          if (app['darkMode'] != false)
                            Padding(
                              padding: const EdgeInsets.fromLTRB(14, 6, 14, 12),
                              child: Row(
                                children: [
                                  for (final opt in const [
                                    ('auto', 'Auto', Color(0xFF5E5CE6)),
                                    ('charcoal', 'Dark', Color(0xFF181C22)),
                                    ('oled', 'AMOLED', Color(0xFF000000)),
                                    ('sepia', 'Warm', Color(0xFF35291D)),
                                  ])
                                    Expanded(
                                      child: Padding(
                                        padding: const EdgeInsets.symmetric(horizontal: 3),
                                        child: Builder(
                                          builder: (context) {
                                            final curPreset = ((app['darkPreset'] as String?) ?? 'auto').toLowerCase();
                                            final selected = curPreset == opt.$1 ||
                                                (opt.$1 == 'charcoal' && curPreset == 'midnight');
                                            return GestureDetector(
                                              onTap: () => savePatch({'darkPreset': opt.$1}),
                                              child: AnimatedContainer(
                                                duration: const Duration(milliseconds: 160),
                                                padding: const EdgeInsets.symmetric(vertical: 8),
                                                decoration: BoxDecoration(
                                                  color: selected
                                                      ? accent.withValues(alpha: 0.22)
                                                      : p.textPrimary.withValues(alpha: 0.05),
                                                  borderRadius: BorderRadius.circular(11),
                                                  border: Border.all(
                                                    color: selected
                                                        ? accent.withValues(alpha: 0.72)
                                                        : p.textPrimary.withValues(alpha: 0.10),
                                                    width: 1,
                                                  ),
                                                ),
                                                child: Row(
                                                  mainAxisAlignment: MainAxisAlignment.center,
                                                  mainAxisSize: MainAxisSize.min,
                                                  children: [
                                                    Container(
                                                      width: 9,
                                                      height: 9,
                                                      decoration: BoxDecoration(
                                                        color: opt.$3,
                                                        shape: BoxShape.circle,
                                                        border: Border.all(
                                                          color: Colors.white.withValues(alpha: 0.35),
                                                          width: 0.8,
                                                        ),
                                                      ),
                                                    ),
                                                    const SizedBox(width: 5),
                                                    Flexible(
                                                      child: Text(
                                                        opt.$2,
                                                        maxLines: 1,
                                                        overflow: TextOverflow.ellipsis,
                                                        style: TextStyle(
                                                          color: selected ? p.textPrimary : p.textSecondary,
                                                          fontSize: 12,
                                                          fontWeight: selected ? FontWeight.w700 : FontWeight.w500,
                                                        ),
                                                      ),
                                                    ),
                                                  ],
                                                ),
                                              ),
                                            );
                                          },
                                        ),
                                      ),
                                    ),
                                ],
                              ),
                            ),
                        ],
                      ),
                      const SizedBox(height: 10),
                      SettingsGroup(
                        header: 'PLAYBACK',
                        children: [
                          GlassSwitchRow(
                            icon: AppleIcons.musicNote,
                            iconColor: const Color(0xFFFF375F),
                            title: 'Background Playback',
                            subtitle: 'Keep audio & video playing in background',
                            value: app['bgPlayback'] != false,
                            onChanged: (v) => savePatch({'bgPlayback': v}),
                          ),
                          GlassSwitchRow(
                            icon: AppleIcons.pictureInPictureAlt,
                            iconColor: const Color(0xFF0A84FF),
                            title: 'Picture-in-Picture',
                            subtitle: 'Float video automatically on Home',
                            value: app['pipEnabled'] != false,
                            onChanged: (v) => savePatch({'pipEnabled': v}),
                          ),
                          GlassSwitchRow(
                            icon: AppleIcons.playCircle,
                            iconColor: const Color(0xFFBF5AF2),
                            title: 'Use Aurex Player',
                            subtitle: 'Cinema controls on fullscreen video',
                            value: app['useAurexPlayer'] != false,
                            onChanged: (v) => savePatch({'useAurexPlayer': v}),
                          ),
                        ],
                      ),
                      const SizedBox(height: 10),
                      SettingsGroup(
                        header: 'BROWSING',
                        children: [
                          GlassSwitchRow(
                            icon: AppleIcons.shield,
                            iconColor: const Color(0xFF30D158),
                            title: 'Ad Blocker',
                            value: app['adblock'] != false,
                            onChanged: (v) => savePatch({'adblock': v}),
                          ),
                          GlassSwitchRow(
                            icon: AppleIcons.desktopWindows,
                            iconColor: const Color(0xFFFF9F0A),
                            title: 'Desktop Site',
                            value: app['desktopMode'] == true,
                            onChanged: (v) => savePatch({'desktopMode': v}),
                          ),
                          GlassSwitchRow(
                            icon: AppleIcons.refresh,
                            iconColor: const Color(0xFF0A84FF),
                            title: 'Pull to Refresh',
                            subtitle: 'Swipe down at the top to reload',
                            value: app['pullToRefresh'] == true,
                            onChanged: (v) => savePatch({'pullToRefresh': v}),
                          ),
                          GlassSwitchRow(
                            icon: AppleIcons.openInBrowser,
                            iconColor: const Color(0xFF32ADE6),
                            title: 'Open links in this app',
                            value: app['captureLinks'] != false,
                            onChanged: (v) => savePatch({'captureLinks': v}),
                          ),
                        ],
                      ),
                      const SizedBox(height: 10),
                      SettingsGroup(
                        children: [
                          SettingsRow(
                            icon: AppleIcons.delete,
                            iconColor: const Color(0xFFFF453A),
                            title: 'Remove',
                            destructive: true,
                            onTap: () async {
                              Navigator.pop(ctx);
                              await NativeBridge.deleteInstalledWebApp(id);
                              _load();
                              widget.ctrl.notify('Removed from Installed Web Apps');
                            },
                          ),
                        ],
                      ),
                    ],
                  ),
                ),
              ),
            ),
          );
        },
      ),
    );
  }

  @override
  Widget build(BuildContext context) {
    final p = AurexPalette.of(context);
    final ctrl = widget.ctrl;
    final dark = p.dark;
    return AurexGlassScaffold(
      title: 'Installed Web Apps',
      dark: dark,
      pureOled: ctrl.pureOled,
      wallpaperId: ctrl.wallpaperId,
      customImagePath: ctrl.customWallpaperPath,
      customDim: ctrl.wallpaperDim,
      customBlur: ctrl.wallpaperBlur,
      wallpaperRev: ctrl.wallpaperRev,
      onClose: () => Navigator.pop(context),
      body: _loading
          ? const Center(child: CircularProgressIndicator.adaptive())
          : _apps.isEmpty
              ? Center(
                  child: Padding(
                    padding: const EdgeInsets.symmetric(horizontal: 28),
                    child: Column(
                      mainAxisSize: MainAxisSize.min,
                      children: [
                        AppleIcon(AppleIcons.addHome, size: 42, color: p.textTertiary),
                        const SizedBox(height: 12),
                        Text(
                          'No Installed Web Apps yet',
                          style: TextStyle(color: p.textPrimary, fontSize: 16, fontWeight: FontWeight.w700),
                        ),
                        const SizedBox(height: 6),
                        Text(
                          'Open any website and tap "Install as app" from the menu to manage its settings and links here.',
                          textAlign: TextAlign.center,
                          style: TextStyle(color: p.textSecondary, fontSize: 13.5, height: 1.35),
                        ),
                      ],
                    ),
                  ),
                )
              : ListView(
                  physics: const BouncingScrollPhysics(parent: AlwaysScrollableScrollPhysics()),
                  padding: EdgeInsets.fromLTRB(
                    16,
                    AurexGlassScaffold.scrollTopPadding(context),
                    16,
                    MediaQuery.paddingOf(context).bottom + 28,
                  ),
                  children: [
                    SettingsGroup(
                      header: 'WEB APPS (${_apps.length})',
                      children: [
                        for (final app in _apps)
                          InkWell(
                            onTap: () => _openEditor(app),
                            child: Padding(
                              padding: const EdgeInsets.symmetric(horizontal: 14, vertical: 11),
                              child: Row(
                                children: [
                                  _appIcon(app, size: 38),
                                  const SizedBox(width: 12),
                                  Expanded(
                                    child: Column(
                                      crossAxisAlignment: CrossAxisAlignment.start,
                                      children: [
                                        Text(
                                          (app['title'] as String?) ?? 'Web App',
                                          style: TextStyle(
                                            color: p.textPrimary,
                                            fontSize: 15,
                                            fontWeight: FontWeight.w600,
                                          ),
                                          maxLines: 1,
                                          overflow: TextOverflow.ellipsis,
                                        ),
                                        const SizedBox(height: 2),
                                        Text(
                                          '${(app['host'] as String?) ?? ''}${app['captureLinks'] != false ? ' · Captures links' : ''}',
                                          style: TextStyle(color: p.textTertiary, fontSize: 12),
                                          maxLines: 1,
                                          overflow: TextOverflow.ellipsis,
                                        ),
                                      ],
                                    ),
                                  ),
                                  AppleIcon(AppleIcons.chevronRight, size: 17, color: p.textTertiary),
                                ],
                              ),
                            ),
                          ),
                      ],
                    ),
                  ],
                ),
    );
  }
}
