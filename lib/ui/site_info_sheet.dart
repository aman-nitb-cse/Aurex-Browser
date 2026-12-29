import 'package:flutter/material.dart';
import 'package:flutter/services.dart';
import 'package:liquid_glass_widgets/liquid_glass_widgets.dart' as lgw;
import '../core/browser_controller.dart';
import '../core/browser_models.dart';
import '../core/native_bridge.dart';
import '../theme/apple_icons.dart';
import '../theme/aurex_components.dart';
import '../theme/aurex_theme.dart';
import '../theme/favicon_avatar.dart';
import '../theme/glass_fx.dart';
import 'dark_mode_sheet.dart';
import 'distraction_ui.dart';

/// Compact, Aurex-signature Liquid Glass Site Info & Controls sheet.
/// Triggered by tapping the website's favicon in the address bar.
class SiteInfoSheet extends StatelessWidget {
  final BrowserController ctrl;
  final BrowserTab tab;
  const SiteInfoSheet({super.key, required this.ctrl, required this.tab});

  String _permLabel(int v) => switch (v) {
        1 => 'Allow',
        2 => 'Block',
        _ => 'Ask',
      };

  static String _fmtCertDate(int ms) {
    if (ms <= 0) return '';
    final dt = DateTime.fromMillisecondsSinceEpoch(ms);
    final m = dt.month.toString().padLeft(2, '0');
    final d = dt.day.toString().padLeft(2, '0');
    return '${dt.year}-$m-$d';
  }

  void _showCertDetailsSheet(BuildContext context, String host, bool isHttps, bool isInternal, Color accent) {
    final p = AurexPalette.of(context);
    final uri = Uri.tryParse(tab.url);
    final scheme = (uri?.scheme ?? (isHttps ? 'https' : 'http')).toUpperCase();
    final port = (uri != null && uri.hasPort) ? '${uri.port}' : (isHttps ? '443 (Default TLS)' : '80 (Plaintext)');
    final statusColor = isInternal ? accent : (isHttps ? p.goodText : p.badText);
    final statusTitle = isInternal
        ? 'Internal Aurex page'
        : (isHttps ? 'Connection is secure' : 'Connection is not secure');
    final certFuture = (!isInternal && isHttps)
        ? (ctrl.webControllers[tab.id]?.getCertificateInfo() ?? Future<Map<String, dynamic>?>.value(null))
        : Future<Map<String, dynamic>?>.value(null);

    showAurexModalSheet<void>(
      context: context,
      builder: (ctx) => Padding(
        padding: EdgeInsets.fromLTRB(12, 0, 12, 12 + MediaQuery.paddingOf(ctx).bottom),
        child: lgw.GlassBackdropGroup(
          child: GlassSurface(
            radius: kSheetRadius,
            variant: GlassVariant.liquid,
            padding: const EdgeInsets.fromLTRB(16, 10, 16, 16),
            child: FutureBuilder<Map<String, dynamic>?>(
              future: certFuture,
              builder: (ctx, snap) {
                final cert = snap.data;
                final issuedToCn = (cert?['issuedToCn'] as String?)?.trim() ?? '';
                final issuedToOrg = (cert?['issuedToOrg'] as String?)?.trim() ?? '';
                final issuedByCn = (cert?['issuedByCn'] as String?)?.trim() ?? '';
                final issuedByOrg = (cert?['issuedByOrg'] as String?)?.trim() ?? '';
                final validFrom = _fmtCertDate((cert?['validFromMs'] as num?)?.toInt() ?? 0);
                final validTo = _fmtCertDate((cert?['validToMs'] as num?)?.toInt() ?? 0);
                final sha256 = (cert?['sha256'] as String?)?.trim() ?? '';
                final issuedToLabel = issuedToCn.isNotEmpty
                    ? (issuedToOrg.isNotEmpty && issuedToOrg != issuedToCn ? '$issuedToCn ($issuedToOrg)' : issuedToCn)
                    : (issuedToOrg.isNotEmpty ? issuedToOrg : (isHttps ? host : 'None'));
                final issuedByLabel = issuedByCn.isNotEmpty
                    ? (issuedByOrg.isNotEmpty && issuedByOrg != issuedByCn ? '$issuedByCn ($issuedByOrg)' : issuedByCn)
                    : (issuedByOrg.isNotEmpty ? issuedByOrg : 'System trust store');
                final validityLabel = (validFrom.isNotEmpty && validTo.isNotEmpty) ? '$validFrom → $validTo' : '';
                final shortFp = sha256.length > 23 ? '${sha256.substring(0, 23)}…' : sha256;

                return Column(
                  mainAxisSize: MainAxisSize.min,
                  crossAxisAlignment: CrossAxisAlignment.stretch,
                  children: [
                    const SheetHandle(),
                    Row(
                      children: [
                        SettingsSquircle(
                          icon: isInternal
                              ? AppleIcons.bolt
                              : (isHttps ? AppleIcons.lock : AppleIcons.errorOutline),
                          color: statusColor,
                          size: 38,
                        ),
                        const SizedBox(width: 12),
                        Expanded(
                          child: Column(
                            crossAxisAlignment: CrossAxisAlignment.start,
                            children: [
                              Text(
                                statusTitle,
                                style: TextStyle(
                                  color: statusColor,
                                  fontSize: 16,
                                  fontWeight: FontWeight.w700,
                                  letterSpacing: -0.25,
                                ),
                              ),
                              const SizedBox(height: 1.5),
                              Text(
                                host.isEmpty ? 'Local page' : host,
                                style: TextStyle(color: p.textSecondary, fontSize: 12.5),
                                maxLines: 1,
                                overflow: TextOverflow.ellipsis,
                              ),
                            ],
                          ),
                        ),
                        GlassIconButton(
                          icon: AppleIcons.close,
                          semanticLabel: 'Close',
                          size: 32,
                          iconSize: 15,
                          filled: false,
                          onTap: () => Navigator.pop(ctx),
                        ),
                      ],
                    ),
                    const SizedBox(height: 14),
                    SettingsGroup(
                      nested: true,
                      children: [
                        _certRow(p, 'Protocol', isInternal ? '$scheme (Local)' : (isHttps ? 'HTTPS (TLS encrypted)' : '$scheme (Unencrypted)')),
                        _certRow(p, 'Host', host.isEmpty ? '—' : host),
                        _certRow(p, 'Port', port),
                        if (!isInternal && isHttps) ...[
                          _certRow(p, 'Issued to', issuedToLabel),
                          _certRow(p, 'Issued by', issuedByLabel),
                          if (validityLabel.isNotEmpty) _certRow(p, 'Valid', validityLabel),
                          if (shortFp.isNotEmpty)
                            GestureDetector(
                              behavior: HitTestBehavior.opaque,
                              onTap: () {
                                AurexHaptics.tick();
                                Clipboard.setData(ClipboardData(text: sha256));
                                ctrl.notify('SHA-256 fingerprint copied');
                              },
                              child: _certRow(p, 'SHA-256', shortFp),
                            ),
                        ] else
                          _certRow(p, 'Certificate', isInternal ? 'Built-in origin' : 'None (HTTP)'),
                        _certRow(p, 'Blocked', '${tab.blockedOnTab} on this tab'),
                      ],
                    ),
                    if (tab.url.isNotEmpty) ...[
                      const SizedBox(height: 12),
                      GlassPillButton(
                        text: 'Copy full URL',
                        icon: AppleIcons.copy,
                        accent: true,
                        accentColor: accent,
                        onTap: () {
                          AurexHaptics.tick();
                          Clipboard.setData(ClipboardData(text: tab.url));
                          ctrl.notify(ctrl.t('Link copied'));
                          Navigator.pop(ctx);
                        },
                      ),
                    ],
                  ],
                );
              },
            ),
          ),
        ),
      ),
    );
  }

  Widget _certRow(AurexPalette p, String label, String value) {
    return Padding(
      padding: const EdgeInsets.symmetric(horizontal: 14, vertical: 10),
      child: Row(
        children: [
          SizedBox(
            width: 112,
            child: Text(
              label,
              style: TextStyle(color: p.textSecondary, fontSize: 13, fontWeight: FontWeight.w500),
            ),
          ),
          Expanded(
            child: Text(
              value,
              textAlign: TextAlign.right,
              style: TextStyle(color: p.textPrimary, fontSize: 13, fontWeight: FontWeight.w600),
              maxLines: 2,
              overflow: TextOverflow.ellipsis,
            ),
          ),
        ],
      ),
    );
  }

  Widget _quickTile({
    required AurexPalette p,
    required AppleIconData icon,
    required String label,
    required String status,
    required bool active,
    required Color activeColor,
    required VoidCallback onTap,
    VoidCallback? onLongPress,
  }) {
    final bg = active
        ? activeColor.withAlpha(p.dark ? 42 : 24)
        : (p.dark ? const Color(0x16FFFFFF) : const Color(0x0B000000));
    final border = active
        ? activeColor.withAlpha(p.dark ? 82 : 52)
        : (p.dark ? const Color(0x1EFFFFFF) : const Color(0x12000000));
    final fg = active ? activeColor : p.textSecondary;

    return GlowPress(
      radius: 16,
      onTap: onTap,
      onLongPress: onLongPress,
      child: AnimatedContainer(
        duration: AurexMotion.fast,
        curve: AurexMotion.easeApple,
        padding: const EdgeInsets.symmetric(horizontal: 12, vertical: 10),
        decoration: BoxDecoration(
          color: bg,
          borderRadius: BorderRadius.circular(16),
          border: Border.all(color: border, width: 0.75),
        ),
        child: Row(
          children: [
            Container(
              width: 30,
              height: 30,
              decoration: BoxDecoration(
                borderRadius: BorderRadius.circular(9),
                color: active
                    ? activeColor.withAlpha(p.dark ? 52 : 34)
                    : (p.dark ? const Color(0x1AFFFFFF) : const Color(0x0E000000)),
              ),
              alignment: Alignment.center,
              child: AppleIcon(icon, size: 15.5, color: fg),
            ),
            const SizedBox(width: 9),
            Expanded(
              child: Column(
                crossAxisAlignment: CrossAxisAlignment.start,
                mainAxisSize: MainAxisSize.min,
                children: [
                  Text(
                    label,
                    style: TextStyle(
                      color: p.textPrimary,
                      fontSize: 13,
                      fontWeight: FontWeight.w600,
                      letterSpacing: -0.15,
                      height: 1.15,
                    ),
                    maxLines: 1,
                    overflow: TextOverflow.ellipsis,
                  ),
                  const SizedBox(height: 1.5),
                  Text(
                    status,
                    style: TextStyle(
                      color: active ? activeColor : p.textTertiary,
                      fontSize: 11,
                      fontWeight: FontWeight.w600,
                      height: 1.15,
                    ),
                    maxLines: 1,
                    overflow: TextOverflow.ellipsis,
                  ),
                ],
              ),
            ),
          ],
        ),
      ),
    );
  }

  Widget _permTile({
    required AurexPalette p,
    required AppleIconData icon,
    required String label,
    required int state,
    required VoidCallback onTap,
  }) {
    final col = state == 1 ? p.goodText : (state == 2 ? p.badText : p.textSecondary);
    return GlowPress(
      radius: 12,
      onTap: onTap,
      child: Padding(
        padding: const EdgeInsets.symmetric(horizontal: 11, vertical: 9.5),
        child: Row(
          children: [
            AppleIcon(icon, size: 15, color: col),
            const SizedBox(width: 8),
            Expanded(
              child: Text(
                label,
                style: TextStyle(
                  color: p.textPrimary,
                  fontSize: 13.2,
                  fontWeight: FontWeight.w500,
                ),
                maxLines: 1,
                overflow: TextOverflow.ellipsis,
              ),
            ),
            const SizedBox(width: 4),
            AnimatedContainer(
              duration: AurexMotion.fast,
              curve: AurexMotion.easeSpring,
              padding: const EdgeInsets.symmetric(horizontal: 7.5, vertical: 2.5),
              decoration: BoxDecoration(
                color: col.withAlpha(p.dark ? 38 : 24),
                borderRadius: BorderRadius.circular(99),
              ),
              child: Text(
                _permLabel(state),
                style: TextStyle(
                  color: col,
                  fontSize: 11,
                  fontWeight: FontWeight.w700,
                ),
              ),
            ),
          ],
        ),
      ),
    );
  }

  @override
  Widget build(BuildContext context) {
    final p = AurexPalette.of(context);
    final host = hostOfUrl(tab.url);
    final isInternal = tab.url.startsWith('https://aurex-ext.local/') ||
        tab.url.startsWith('file://') ||
        tab.url.startsWith('about:') ||
        tab.url.startsWith('data:');
    final isHttps = tab.url.startsWith('https://') && !isInternal;
    final accent = tab.incognito ? const Color(0xFFBF5AF2) : ctrl.accentColor;
    final secColor = isInternal ? accent : (isHttps ? p.goodText : p.badText);
    final secLabel = isInternal
        ? 'Internal page'
        : (isHttps ? 'Secure HTTPS' : 'Not secure');

    return AnimatedBuilder(
      animation: Listenable.merge([ctrl, ctrl.blockedRevision, ctrl.distractions]),
      builder: (context, _) {
        final isDesk = ctrl.isDesktopFor(tab);
        final isDark = ctrl.isDarkWebFor(tab);
        final adOn = ctrl.isAdblockForHost(host);
        final popAllowed = ctrl.isPopupAllowedForHost(host);
        final zoomPct = ctrl.textZoomForTab(tab);
        final hiddenCount = ctrl.distractions.countFor(host, tab.incognito);
        final hasModifiedPerms = host.isNotEmpty &&
            const ['camera', 'microphone', 'location', 'notifications']
                .any((k) => ctrl.getSitePermission(host, k) != 0);

        return DraggableScrollableSheet(
          initialChildSize: 0.62,
          minChildSize: 0.44,
          maxChildSize: 0.88,
          expand: false,
          builder: (_, sc) {
            return Padding(
              padding: EdgeInsets.fromLTRB(12, 0, 12, 12 + MediaQuery.paddingOf(context).bottom),
              child: lgw.GlassBackdropGroup(
                child: GlassSurface(
                  radius: kSheetRadius,
                  variant: GlassVariant.liquid,
                  padding: EdgeInsets.zero,
                  child: AurexSheetScrollOverlay(
                    topRadius: kSheetRadius,
                    headerPadding: const EdgeInsets.fromLTRB(16, 8, 14, 11),
                    header: Column(
                      mainAxisSize: MainAxisSize.min,
                      children: [
                        const SheetHandle(),
                        Row(
                          children: [
                            SiteBadge(host: host.isEmpty ? 'Site' : host, size: 38, letter: tab.displayTitle),
                            const SizedBox(width: 11),
                            Expanded(
                              child: Column(
                                crossAxisAlignment: CrossAxisAlignment.start,
                                children: [
                                  Text(
                                    host.isEmpty ? 'Site Info' : host,
                                    style: TextStyle(
                                      color: p.textPrimary,
                                      fontSize: 16,
                                      fontWeight: FontWeight.w700,
                                      letterSpacing: -0.25,
                                    ),
                                    maxLines: 1,
                                    overflow: TextOverflow.ellipsis,
                                  ),
                                  const SizedBox(height: 2),
                                  GlowPress(
                                    radius: 8,
                                    onTap: () {
                                      AurexHaptics.tick();
                                      _showCertDetailsSheet(context, host, isHttps, isInternal, accent);
                                    },
                                    child: Padding(
                                      padding: const EdgeInsets.symmetric(vertical: 1.5),
                                      child: Row(
                                        mainAxisSize: MainAxisSize.min,
                                        children: [
                                          isInternal
                                              ? AppleIcon(AppleIcons.bolt, size: 12, color: secColor)
                                              : (isHttps
                                                  ? SafariGlyph(SafariGlyphKind.lock, size: 11.5, tint: secColor, strokeWidth: 2.0)
                                                  : AppleIcon(AppleIcons.errorOutline, size: 12.5, color: secColor)),
                                          const SizedBox(width: 4.5),
                                          Flexible(
                                            child: Text(
                                              tab.blockedOnTab > 0
                                                  ? '$secLabel · ${tab.blockedOnTab} blocked'
                                                  : secLabel,
                                              style: TextStyle(
                                                color: secColor,
                                                fontSize: 12,
                                                fontWeight: FontWeight.w600,
                                              ),
                                              maxLines: 1,
                                              overflow: TextOverflow.ellipsis,
                                            ),
                                          ),
                                          const SizedBox(width: 2.5),
                                          AppleIcon(AppleIcons.chevronRight, size: 11, color: secColor.withAlpha(185)),
                                        ],
                                      ),
                                    ),
                                  ),
                                ],
                              ),
                            ),
                            if (tab.url.isNotEmpty)
                              GlassIconButton(
                                icon: AppleIcons.copy,
                                semanticLabel: 'Copy URL',
                                size: 32,
                                iconSize: 15,
                                filled: false,
                                tint: p.textSecondary,
                                onTap: () {
                                  AurexHaptics.tick();
                                  Clipboard.setData(ClipboardData(text: tab.url));
                                  ctrl.notify(ctrl.t('Link copied'));
                                },
                              ),
                            GlassIconButton(
                              icon: AppleIcons.close,
                              semanticLabel: ctrl.t('Close'),
                              size: 32,
                              iconSize: 15.5,
                              filled: false,
                              onTap: () => Navigator.pop(context),
                            ),
                          ],
                        ),
                      ],
                    ),
                    scrollableBody: AurexScrollEdgeWrapper(
                      child: ListView(
                        controller: sc,
                        physics: const AurexBouncingScrollPhysics(parent: AlwaysScrollableScrollPhysics()),
                        padding: const EdgeInsets.fromLTRB(16, 82, 16, 18),
                        children: [
                          // 1. Compact 2×2 Quick Controls Grid
                          Row(
                            children: [
                              Expanded(
                                child: _quickTile(
                                  p: p,
                                  icon: AppleIcons.shield,
                                  label: ctrl.t('Ad blocker'),
                                  status: adOn ? 'On' : 'Paused',
                                  active: adOn,
                                  activeColor: p.goodText,
                                  onTap: () {
                                    AurexHaptics.tick();
                                    ctrl.toggleSiteAdblock(tab, !adOn);
                                  },
                                ),
                              ),
                              const SizedBox(width: 8),
                              Expanded(
                                child: _quickTile(
                                  p: p,
                                  icon: AppleIcons.darkMode,
                                  label: ctrl.t('Dark mode'),
                                  status: isDark ? ctrl.effectiveDarkPresetFor(tab).label : 'Off',
                                  active: isDark,
                                  activeColor: const Color(0xFFBF5AF2),
                                  onTap: () {
                                    AurexHaptics.tick();
                                    ctrl.toggleDarkForTab(tab);
                                  },
                                  onLongPress: () {
                                    AurexHaptics.tick();
                                    Navigator.pop(context);
                                    showAurexModalSheet<void>(
                                      context: context,
                                      builder: (_) => QuickDarkModeSheet(ctrl: ctrl, tab: tab),
                                    );
                                  },
                                ),
                              ),
                            ],
                          ),
                          const SizedBox(height: 8),
                          Row(
                            children: [
                              Expanded(
                                child: _quickTile(
                                  p: p,
                                  icon: AppleIcons.desktopWindows,
                                  label: ctrl.t('Desktop site'),
                                  status: isDesk ? 'On' : 'Mobile',
                                  active: isDesk,
                                  activeColor: accent,
                                  onTap: () {
                                    AurexHaptics.tick();
                                    ctrl.toggleDesktopForTab(tab);
                                  },
                                ),
                              ),
                              const SizedBox(width: 8),
                              Expanded(
                                child: _quickTile(
                                  p: p,
                                  icon: AppleIcons.openInBrowser,
                                  label: 'Popups',
                                  status: popAllowed ? 'Allowed' : 'Blocked',
                                  active: popAllowed,
                                  activeColor: p.warnText,
                                  onTap: () {
                                    AurexHaptics.tick();
                                    ctrl.toggleSitePopups(tab, !popAllowed);
                                  },
                                ),
                              ),
                            ],
                          ),
                          const SizedBox(height: 14),

                          // 2. Page & Privacy Controls
                          SettingsGroup(
                            header: 'Page & Privacy',
                            nested: true,
                            children: [
                              // Compact Text Size Stepper
                              Padding(
                                padding: const EdgeInsets.symmetric(horizontal: 16, vertical: 10),
                                child: Row(
                                  children: [
                                    SettingsSquircle(icon: AppleIcons.textFields, color: accent, size: 34),
                                    const SizedBox(width: 12),
                                    Expanded(
                                      child: Text(
                                        ctrl.t('Text size'),
                                        style: TextStyle(
                                          color: p.textPrimary,
                                          fontSize: 15,
                                          fontWeight: FontWeight.w500,
                                        ),
                                      ),
                                    ),
                                    GlassIconButton(
                                      icon: AppleIcons.remove,
                                      semanticLabel: 'Zoom out',
                                      size: 28,
                                      iconSize: 14.5,
                                      onTap: () => ctrl.adjustSiteZoom(tab, -10),
                                    ),
                                    GlowPress(
                                      radius: 8,
                                      onTap: () {
                                        AurexHaptics.tick();
                                        ctrl.resetSiteZoom(tab);
                                      },
                                      child: Padding(
                                        padding: const EdgeInsets.symmetric(horizontal: 10, vertical: 4),
                                        child: AnimatedSwitcher(
                                          duration: AurexMotion.fast,
                                          switchInCurve: AurexMotion.easeSpring,
                                          switchOutCurve: AurexMotion.easeExit,
                                          child: Text(
                                            '$zoomPct%',
                                            key: ValueKey(zoomPct),
                                            style: TextStyle(
                                              color: accent,
                                              fontSize: 13.5,
                                              fontWeight: FontWeight.w700,
                                              fontFeatures: const [FontFeature.tabularFigures()],
                                            ),
                                          ),
                                        ),
                                      ),
                                    ),
                                    GlassIconButton(
                                      icon: AppleIcons.add,
                                      semanticLabel: 'Zoom in',
                                      size: 28,
                                      iconSize: 14.5,
                                      onTap: () => ctrl.adjustSiteZoom(tab, 10),
                                    ),
                                  ],
                                ),
                              ),
                              SettingsRow(
                                icon: AppleIcons.palette,
                                iconColor: const Color(0xFF5E5CE6),
                                title: 'Customize dark mode',
                                value: ctrl.darkSiteRuleFor(tab) != null ? 'Custom' : 'Tune',
                                chevron: true,
                                onTap: () {
                                  AurexHaptics.tick();
                                  Navigator.pop(context);
                                  showAurexModalSheet<void>(
                                    context: context,
                                    builder: (_) => QuickDarkModeSheet(ctrl: ctrl, tab: tab),
                                  );
                                },
                              ),
                              if (host.isNotEmpty)
                                SettingsRow(
                                  icon: AppleIcons.desktopWindows,
                                  iconColor: const Color(0xFF0A84FF),
                                  title: 'User-Agent',
                                  value: uaPresetLabel(ctrl.uaPresetFor(tab)),
                                  valueColor: ctrl.uaPresetFor(tab) == 'auto' ? null : accent,
                                  chevron: true,
                                  onTap: () {
                                    AurexHaptics.tick();
                                    Navigator.pop(context);
                                    showAurexModalSheet<void>(
                                      context: context,
                                      builder: (_) => _SiteUserAgentSheet(ctrl: ctrl, tab: tab),
                                    );
                                  },
                                ),
                              if (host.isNotEmpty)
                                SettingsRow(
                                  icon: AppleIcons.visibilityOff,
                                  iconColor: accent,
                                  title: 'Hide distracting items',
                                  value: hiddenCount > 0 ? '$hiddenCount hidden' : 'Pick',
                                  chevron: true,
                                  onTap: () {
                                    AurexHaptics.tick();
                                    Navigator.pop(context);
                                    ctrl.startDistractionMode(tab);
                                  },
                                ),
                              if (host.isNotEmpty && hiddenCount > 0)
                                SettingsRow(
                                  icon: AppleIcons.refresh,
                                  iconColor: p.goodText,
                                  title: 'Manage hidden items',
                                  value: '$hiddenCount',
                                  valueColor: accent,
                                  chevron: true,
                                  onTap: () {
                                    AurexHaptics.tick();
                                    Navigator.pop(context);
                                    showAurexModalSheet<void>(
                                      context: context,
                                      builder: (_) => HiddenItemsManagerSheet(
                                        ctrl: ctrl,
                                        focusHost: host,
                                        incognito: tab.incognito,
                                      ),
                                    );
                                  },
                                ),
                              GlassSwitchRow(
                                icon: AppleIcons.security,
                                iconColor: const Color(0xFF12A38F),
                                title: 'Fingerprint shield',
                                value: !ctrl.sitePrivacyStore.get(host).fingerprintOff,
                                onChanged: (v) async {
                                  await ctrl.sitePrivacyStore.setFingerprintOff(host, !v);
                                  ctrl.notify(v ? 'Fingerprint shield on for $host' : 'Fingerprint shield paused on $host');
                                  ctrl.notifyChanged();
                                },
                              ),
                            ],
                          ),
                          const SizedBox(height: 14),

                          // 3. Compact 2×2 Site Permissions Grid
                          Padding(
                            padding: const EdgeInsets.only(left: 12, right: 8, bottom: 7),
                            child: Row(
                              children: [
                                Expanded(
                                  child: Text(
                                    ctrl.t('Site permissions').toUpperCase(),
                                    style: TextStyle(
                                      color: p.textSecondary.withValues(alpha: p.dark ? 0.72 : 0.78),
                                      fontSize: 11.5,
                                      fontWeight: FontWeight.w600,
                                      letterSpacing: 0.75,
                                    ),
                                  ),
                                ),
                                if (hasModifiedPerms)
                                  AurexSectionActionPill(
                                    label: 'Reset',
                                    showChevron: false,
                                    accent: accent,
                                    onTap: () {
                                      AurexHaptics.tick();
                                      ctrl.resetSitePermissionsForHost(host);
                                    },
                                  ),
                              ],
                            ),
                          ),
                          GlassSurface(
                            radius: kNestedRadius,
                            variant: GlassVariant.nested,
                            useBlur: false,
                            padding: const EdgeInsets.symmetric(horizontal: 4, vertical: 3),
                            child: Column(
                              children: [
                                Row(
                                  children: [
                                    Expanded(
                                      child: _permTile(
                                        p: p,
                                        icon: AppleIcons.camera,
                                        label: 'Camera',
                                        state: ctrl.getSitePermission(host, 'camera'),
                                        onTap: () {
                                          AurexHaptics.tick();
                                          final cur = ctrl.getSitePermission(host, 'camera');
                                          ctrl.setSitePermission(host, 'camera', (cur + 1) % 3);
                                        },
                                      ),
                                    ),
                                    Container(
                                      width: 0.6,
                                      height: 24,
                                      color: p.dark ? const Color(0x1EFFFFFF) : const Color(0x14000000),
                                    ),
                                    Expanded(
                                      child: _permTile(
                                        p: p,
                                        icon: AppleIcons.mic,
                                        label: 'Mic',
                                        state: ctrl.getSitePermission(host, 'microphone'),
                                        onTap: () {
                                          AurexHaptics.tick();
                                          final cur = ctrl.getSitePermission(host, 'microphone');
                                          ctrl.setSitePermission(host, 'microphone', (cur + 1) % 3);
                                        },
                                      ),
                                    ),
                                  ],
                                ),
                                const GlassDivider(indent: 10),
                                Row(
                                  children: [
                                    Expanded(
                                      child: _permTile(
                                        p: p,
                                        icon: AppleIcons.location,
                                        label: 'Location',
                                        state: ctrl.getSitePermission(host, 'location'),
                                        onTap: () {
                                          AurexHaptics.tick();
                                          final cur = ctrl.getSitePermission(host, 'location');
                                          ctrl.setSitePermission(host, 'location', (cur + 1) % 3);
                                        },
                                      ),
                                    ),
                                    Container(
                                      width: 0.6,
                                      height: 24,
                                      color: p.dark ? const Color(0x1EFFFFFF) : const Color(0x14000000),
                                    ),
                                    Expanded(
                                      child: _permTile(
                                        p: p,
                                        icon: AppleIcons.notifications,
                                        label: 'Alerts',
                                        state: ctrl.getSitePermission(host, 'notifications'),
                                        onTap: () {
                                          AurexHaptics.tick();
                                          final cur = ctrl.getSitePermission(host, 'notifications');
                                          ctrl.setSitePermission(host, 'notifications', (cur + 1) % 3);
                                        },
                                      ),
                                    ),
                                  ],
                                ),
                              ],
                            ),
                          ),
                          const SizedBox(height: 14),

                          // 4. Connection & Site Data
                          SettingsGroup(
                            nested: true,
                            children: [
                              SettingsRow(
                                icon: isInternal
                                    ? AppleIcons.bolt
                                    : (isHttps ? AppleIcons.lock : AppleIcons.errorOutline),
                                iconColor: secColor,
                                title: 'Connection & certificate',
                                value: isInternal ? 'Local' : (isHttps ? 'HTTPS' : 'HTTP'),
                                valueColor: secColor,
                                chevron: true,
                                onTap: () {
                                  AurexHaptics.tick();
                                  _showCertDetailsSheet(context, host, isHttps, isInternal, accent);
                                },
                              ),
                              if (host.isNotEmpty)
                                SettingsRow(
                                  icon: AppleIcons.cookie,
                                  iconColor: p.badText,
                                  title: 'Clear cookies for $host',
                                  destructive: true,
                                  onTap: () async {
                                    AurexHaptics.tick();
                                    await NativeBridge.clearCookiesForHost(host);
                                    ctrl.notify('Cookies cleared for $host');
                                    if (context.mounted) Navigator.pop(context);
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
            );
          },
        );
      },
    );
  }
}

class _SiteUserAgentSheet extends StatefulWidget {
  final BrowserController ctrl;
  final BrowserTab tab;
  const _SiteUserAgentSheet({required this.ctrl, required this.tab});

  @override
  State<_SiteUserAgentSheet> createState() => _SiteUserAgentSheetState();
}

class _SiteUserAgentSheetState extends State<_SiteUserAgentSheet> {
  late String _selected;
  late final TextEditingController _customCtrl;

  @override
  void initState() {
    super.initState();
    _selected = widget.ctrl.uaPresetFor(widget.tab);
    _customCtrl = TextEditingController(text: widget.ctrl.customUaFor(widget.tab));
  }

  @override
  void dispose() {
    _customCtrl.dispose();
    super.dispose();
  }

  void _apply(String presetId) {
    if (presetId == 'custom') {
      setState(() => _selected = 'custom');
      return;
    }
    AurexHaptics.tick();
    widget.ctrl.setUserAgentForTab(widget.tab, presetId);
    Navigator.pop(context);
  }

  void _applyCustom() {
    final text = _customCtrl.text.trim();
    if (text.isEmpty) {
      widget.ctrl.notify('Enter a User-Agent string first');
      return;
    }
    AurexHaptics.tick();
    widget.ctrl.setUserAgentForTab(widget.tab, 'custom', customUa: text);
    Navigator.pop(context);
  }

  @override
  Widget build(BuildContext context) {
    final p = AurexPalette.of(context);
    final accent = widget.ctrl.accentColor;
    final host = hostOfUrl(widget.tab.url);
    final bottomInset = MediaQuery.of(context).viewInsets.bottom;
    final bottomPad = MediaQuery.of(context).padding.bottom;
    return Padding(
      padding: EdgeInsets.fromLTRB(12, 0, 12, (bottomInset > 0 ? bottomInset : bottomPad) + 12),
      child: lgw.GlassBackdropGroup(
        child: GlassSurface(
          radius: 26,
          variant: GlassVariant.liquid,
          padding: const EdgeInsets.fromLTRB(14, 10, 14, 14),
          child: SingleChildScrollView(
            child: Column(
              mainAxisSize: MainAxisSize.min,
              crossAxisAlignment: CrossAxisAlignment.stretch,
              children: [
                Center(
                  child: Container(
                    width: 36,
                    height: 4,
                    margin: const EdgeInsets.only(bottom: 10),
                    decoration: BoxDecoration(
                      color: p.textTertiary.withAlpha(110),
                      borderRadius: BorderRadius.circular(2),
                    ),
                  ),
                ),
                Row(
                  children: [
                    Expanded(
                      child: Column(
                        crossAxisAlignment: CrossAxisAlignment.start,
                        children: [
                          Text(
                            'User-Agent',
                            style: TextStyle(
                              color: p.textPrimary,
                              fontSize: 17,
                              fontWeight: FontWeight.w700,
                              letterSpacing: -0.2,
                            ),
                          ),
                          if (host.isNotEmpty)
                            Text(
                              host,
                              maxLines: 1,
                              overflow: TextOverflow.ellipsis,
                              style: TextStyle(color: p.textSecondary, fontSize: 12.5),
                            ),
                        ],
                      ),
                    ),
                    GlassIconButton(
                      icon: AppleIcons.close,
                      semanticLabel: 'Close',
                      size: 32,
                      iconSize: 16,
                      onTap: () => Navigator.pop(context),
                    ),
                  ],
                ),
                const SizedBox(height: 12),
                SettingsGroup(
                  nested: true,
                  children: [
                    for (final opt in kUaPresets)
                      SettingsRow(
                        icon: opt.id == 'chrome_desktop'
                            ? AppleIcons.desktopWindows
                            : opt.id == 'custom'
                                ? AppleIcons.edit
                                : AppleIcons.language,
                        iconColor: _selected == opt.id ? accent : p.textSecondary,
                        title: opt.label,
                        subtitle: opt.subtitle,
                        trailing: _selected == opt.id
                            ? AppleIcon(AppleIcons.check, size: 18, color: accent)
                            : null,
                        onTap: () => _apply(opt.id),
                      ),
                  ],
                ),
                if (_selected == 'custom') ...[
                  const SizedBox(height: 12),
                  GlassSurface(
                    radius: 16,
                    padding: const EdgeInsets.fromLTRB(14, 10, 14, 12),
                    child: Column(
                      crossAxisAlignment: CrossAxisAlignment.stretch,
                      children: [
                        TextField(
                          controller: _customCtrl,
                          minLines: 2,
                          maxLines: 3,
                          style: TextStyle(color: p.textPrimary, fontSize: 13),
                          decoration: InputDecoration(
                            hintText: 'Mozilla/5.0 ...',
                            hintStyle: TextStyle(color: p.textTertiary, fontSize: 13),
                            border: InputBorder.none,
                            isDense: true,
                            contentPadding: EdgeInsets.zero,
                          ),
                        ),
                        const SizedBox(height: 10),
                        GlassPrimaryButton(
                          text: 'Apply & Reload',
                          accentColor: accent,
                          onTap: _applyCustom,
                        ),
                      ],
                    ),
                  ),
                ],
              ],
            ),
          ),
        ),
      ),
    );
  }
}
