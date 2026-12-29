import 'package:flutter/material.dart';
import '../core/browser_controller.dart';
import '../core/browser_models.dart';
import '../core/engines/ad_blocker_engine.dart' show BlockCategory;
import '../core/engines/dns_engine.dart';
import '../core/engines/privacy_engine.dart' show BlockedEvent;
import '../core/native_bridge.dart';
import '../theme/apple_icons.dart';
import '../theme/aurex_components.dart';
import '../theme/aurex_theme.dart';
import '../theme/glass_fx.dart';
import 'distraction_ui.dart';

String _shortDnsLabel(int providerId) => switch (providerId) {
      0 => 'System DNS',
      1 => 'Cloudflare',
      2 => 'Quad9',
      3 => 'AdGuard',
      4 => 'Google',
      5 => 'Custom DNS',
      6 => 'Cloudflare TLS',
      7 => 'Quad9 TLS',
      8 => 'AdGuard TLS',
      _ => 'System DNS',
    };

String _dnsFriendlyDescription(DohProvider pr, String customDohUrl) => switch (pr.id) {
      0 => 'Device default',
      1 => 'Fast · Recommended',
      2 => 'Malware protection',
      3 => 'Blocks ads & trackers',
      4 => 'Fast · Global',
      5 => customDohUrl.isNotEmpty ? customDohUrl : 'Custom DoH / DoT',
      6 => 'Fast · Recommended',
      7 => 'Malware protection',
      8 => 'Blocks ads & trackers',
      _ => pr.endpoint,
    };

/// Clean, compact Privacy & Security hub.
class PrivacyDashboardScreen extends StatelessWidget {
  final BrowserController ctrl;
  const PrivacyDashboardScreen({super.key, required this.ctrl});

  static String _compactNum(int n) {
    if (n >= 1000000) return '${(n / 1000000).toStringAsFixed(1)}M';
    if (n >= 10000) return '${(n / 1000).toStringAsFixed(1)}K';
    return '$n';
  }

  @override
  Widget build(BuildContext context) {
    final p = AurexPalette.of(context);
    return AnimatedBuilder(
      animation: Listenable.merge([ctrl, ctrl.blockedRevision, ctrl.distractions]),
      builder: (context, _) {
        final dohShort = _shortDnsLabel(ctrl.dohProviderId);
        final hiddenCount = ctrl.distractions.totalPersistentCount;
        final hiddenSites = ctrl.distractions.totalPersistentSites;
        final cacheStr = formatBytes(ctrl.cacheSizeBytes);
        final isProtected = ctrl.adblock || ctrl.popupGuard;
        final shieldColor = isProtected ? const Color(0xFF34C759) : const Color(0xFFFF9F0A);

        final filterValue = () {
          if (!ctrl.adblock) return 'Off';
          final customRules = ctrl.customFilterLists
              .where((f) => f.enabled)
              .fold<int>(0, (s, f) => s + f.ruleCount);
          final totalRules = ctrl.nativeFilterRuleCount + customRules;
          if (totalRules > 0) {
            return '${BrowserController.formatCompactCount(totalRules)} rules';
          }
          final builtInOn = ctrl.nativeFilterLists.isEmpty
              ? 12
              : ctrl.nativeFilterLists.where((l) => l.enabled).length;
          final customOn = ctrl.customFilterLists.where((f) => f.enabled).length;
          return '${builtInOn + customOn} active';
        }();

        final topPad = AurexGlassScaffold.scrollTopPadding(context);
        final botPad = MediaQuery.paddingOf(context).bottom + 36;
        return AurexGlassScaffold(
          title: ctrl.t('Privacy'),
          onClose: () => Navigator.pop(context),
          dark: p.dark,
          pureOled: ctrl.pureOled,
          wallpaperId: ctrl.wallpaperId,
          body: AurexScrollEdgeWrapper(
            child: ListView(
              cacheExtent: 640,
              physics: const AurexBouncingScrollPhysics(parent: AlwaysScrollableScrollPhysics()),
              padding: EdgeInsets.fromLTRB(14, topPad, 14, botPad),
              children: [
                // 1. Top 5 Core Privacy Controls
                SettingsGroup(
                  children: [
                    SettingsRow(
                      icon: AppleIcons.shield,
                      iconColor: shieldColor,
                      title: 'Privacy dashboard',
                      value: isProtected ? '${_compactNum(ctrl.totalBlocked)} blocked' : 'Paused',
                      valueColor: isProtected ? null : shieldColor,
                      chevron: true,
                      onTap: () => Navigator.push(
                        context,
                        AurexPageRoute.push(PrivacyDashboardDetailScreen(ctrl: ctrl)),
                      ),
                    ),
                    SettingsRow(
                      icon: AppleIcons.lock,
                      iconColor: const Color(0xFF32ADE6),
                      title: ctrl.t('DNS & security'),
                      value: dohShort,
                      chevron: true,
                      onTap: () => Navigator.push(
                        context,
                        AurexPageRoute.push(DnsSecuritySettingsScreen(ctrl: ctrl)),
                      ),
                    ),
                    SettingsRow(
                      icon: AppleIcons.article,
                      iconColor: const Color(0xFF0A84FF),
                      title: ctrl.t('Filter lists'),
                      value: filterValue,
                      chevron: true,
                      onTap: () => Navigator.push(
                        context,
                        AurexPageRoute.push(FilterListsSettingsScreen(ctrl: ctrl)),
                      ),
                    ),
                    SettingsRow(
                      icon: AppleIcons.tune,
                      iconColor: const Color(0xFFAF52DE),
                      title: 'Site permissions',
                      value: ctrl.sitePermissions.isEmpty ? 'Default' : '${ctrl.sitePermissions.length}',
                      chevron: true,
                      onTap: () => Navigator.push(
                        context,
                        AurexPageRoute.push(SitePermissionsSettingsScreen(ctrl: ctrl)),
                      ),
                    ),
                    SettingsRow(
                      icon: AppleIcons.visibilityOff,
                      iconColor: const Color(0xFF5856D6),
                      title: 'Hidden page items',
                      value: hiddenCount > 0 ? '$hiddenCount · $hiddenSites ${hiddenSites == 1 ? "site" : "sites"}' : 'None',
                      chevron: true,
                      onTap: () => Navigator.push(
                        context,
                        AurexPageRoute.push(HiddenDistractingItemsSettingsScreen(ctrl: ctrl)),
                      ),
                    ),
                  ],
                ),
                const SizedBox(height: 16),

                // 2. Core Protection Toggles
                SettingsGroup(
                  header: 'Protection',
                  children: [
                    GlassSwitchRow(
                      title: 'Ad blocker',
                      value: ctrl.adblock,
                      onChanged: (v) {
                        ctrl.adblock = v;
                        ctrl.pushPrivacyFlagsToAllTabs();
                      },
                    ),
                    GlassSwitchRow(
                      title: 'Popup & redirect blocker',
                      value: ctrl.popupGuard,
                      onChanged: (v) {
                        ctrl.popupGuard = v;
                        ctrl.pushPrivacyFlagsToAllTabs();
                      },
                    ),
                    GlassSwitchRow(
                      title: 'Block tracking cookies',
                      value: !ctrl.thirdPartyCookies,
                      onChanged: (v) {
                        ctrl.thirdPartyCookies = !v;
                        ctrl.saveSettings();
                        ctrl.pushPrivacyFlagsToAllTabs();
                        ctrl.notifyChanged();
                      },
                    ),
                    GlassSwitchRow(
                      title: 'HTTPS-Only mode',
                      value: ctrl.httpsOnly,
                      onChanged: (v) {
                        ctrl.httpsOnly = v;
                        ctrl.pushPrivacyFlagsToAllTabs();
                      },
                    ),
                    GlassSwitchRow(
                      title: 'Fingerprinting shield',
                      value: ctrl.fingerprintShield,
                      onChanged: (v) {
                        ctrl.fingerprintShield = v;
                        ctrl.saveSettings();
                        ctrl.pushPrivacyFlagsToAllTabs();
                        ctrl.notifyChanged();
                      },
                    ),
                    GlassSwitchRow(
                      title: 'Global Privacy Control (GPC)',
                      value: ctrl.gpcEnabled,
                      onChanged: (v) {
                        ctrl.gpcEnabled = v;
                        ctrl.saveSettings();
                        ctrl.pushPrivacyFlagsToAllTabs();
                        ctrl.notifyChanged();
                      },
                    ),
                  ],
                ),
                const SizedBox(height: 16),

                // 3. Locks & Content
                SettingsGroup(
                  header: 'Locks & content',
                  children: [
                    GlassSwitchRow(
                      title: 'Lock private tabs',
                      value: ctrl.lockPrivateTabs,
                      onChanged: (v) async {
                        if (v) {
                          final ok = await NativeBridge.verifyDeviceAuth(
                            title: 'Enable Private Mode Lock',
                            subtitle: 'Confirm your device lock to protect Private Mode',
                          );
                          if (!ok) {
                            ctrl.notify('Set up a screen lock in Android Settings first');
                            return;
                          }
                        }
                        ctrl.lockPrivateTabs = v;
                        ctrl.privateUnlocked = false;
                        ctrl.saveSettings();
                        ctrl.notifyChanged();
                      },
                    ),
                    GlassSwitchRow(
                      title: 'Block adult content',
                      value: ctrl.adultFilter,
                      onChanged: (v) => ctrl.setAdultFilterGuarded(v),
                    ),
                  ],
                ),
                const SizedBox(height: 16),

                // 4. Browsing Data
                SettingsGroup(
                  header: 'Browsing data',
                  children: [
                    SettingsRow(
                      icon: AppleIcons.delete,
                      iconColor: const Color(0xFF32ADE6),
                      title: 'Clear cache',
                      value: cacheStr.isNotEmpty ? cacheStr : null,
                      onTap: () async {
                        await ctrl.clearAllCacheNow();
                      },
                    ),
                    SettingsRow(
                      icon: AppleIcons.cookie,
                      iconColor: const Color(0xFFFF9F0A),
                      title: 'Clear cookies & site data',
                      onTap: () async {
                        final ok = await showGlassConfirmDialog(
                          context,
                          title: 'Clear cookies & site data?',
                          message: 'You may be signed out of websites.',
                          confirmLabel: ctrl.t('Clear'),
                          cancelLabel: ctrl.t('Cancel'),
                          destructive: true,
                        );
                        if (ok) {
                          await NativeBridge.clearCookiesAndCache(cookies: true, cache: false);
                          ctrl.notify('Cookies & site data cleared');
                        }
                      },
                    ),
                    SettingsRow(
                      icon: AppleIcons.deleteSweep,
                      iconColor: const Color(0xFFFF453A),
                      title: 'Clear all browsing data',
                      destructive: true,
                      onTap: () async {
                        final ok = await showGlassConfirmDialog(
                          context,
                          title: 'Clear all browsing data?',
                          message: 'Clears history, cookies, site data, and browser cache. Bookmarks and downloads stay safe.',
                          confirmLabel: ctrl.t('Clear'),
                          cancelLabel: ctrl.t('Cancel'),
                          destructive: true,
                        );
                        if (ok) {
                          ctrl.clearHistory();
                          await NativeBridge.clearCookiesAndCache(cookies: true, cache: true);
                          await ctrl.clearAllCacheNow();
                          ctrl.notify('Browsing data cleared');
                        }
                      },
                    ),
                  ],
                ),
                const SizedBox(height: 16),

                // 5. Auto-Clear on Exit
                SettingsGroup(
                  header: 'Auto-clear on exit',
                  children: [
                    GlassSwitchRow(
                      title: 'History',
                      value: ctrl.clearOnExitHistory,
                      onChanged: (v) {
                        ctrl.clearOnExitHistory = v;
                        ctrl.saveSettings();
                        ctrl.notifyChanged();
                      },
                    ),
                    GlassSwitchRow(
                      title: 'Cookies & site data',
                      value: ctrl.clearOnExitCookies,
                      onChanged: (v) {
                        ctrl.clearOnExitCookies = v;
                        ctrl.saveSettings();
                        ctrl.notifyChanged();
                      },
                    ),
                    GlassSwitchRow(
                      title: 'Cache',
                      value: ctrl.clearOnExitCache,
                      onChanged: (v) {
                        ctrl.clearOnExitCache = v;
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

// ── Leaf 1: Privacy Dashboard Detail ─────────────────────────────────────────

class PrivacyDashboardDetailScreen extends StatefulWidget {
  final BrowserController ctrl;
  const PrivacyDashboardDetailScreen({super.key, required this.ctrl});

  @override
  State<PrivacyDashboardDetailScreen> createState() => _PrivacyDashboardDetailScreenState();
}

class _PrivacyDashboardDetailScreenState extends State<PrivacyDashboardDetailScreen> {
  int _tab = 0; // 0 = Overview, 1 = Activity
  BlockCategory? _logFilter;
  bool _showAllDomains = false;

  static String _formatCompactCount(int n) {
    if (n >= 1000000) return '${(n / 1000000).toStringAsFixed(1)}M';
    if (n >= 10000) return '${(n / 1000).toStringAsFixed(1)}K';
    return '$n';
  }

  static String _formatSavedTime(int blocked) {
    final secs = (blocked * 0.05).round();
    if (secs < 60) return '${secs}s';
    final mins = secs ~/ 60;
    if (mins < 60) return '${mins}m';
    final hrs = mins ~/ 60;
    final remM = mins % 60;
    return remM > 0 ? '${hrs}h ${remM}m' : '${hrs}h';
  }

  static String _formatRelativeTime(int timeMs) {
    if (timeMs <= 0) return '';
    final diffSec = (DateTime.now().millisecondsSinceEpoch - timeMs) ~/ 1000;
    if (diffSec < 10) return 'now';
    if (diffSec < 60) return '${diffSec}s';
    final diffMin = diffSec ~/ 60;
    if (diffMin < 60) return '${diffMin}m';
    final diffHr = diffMin ~/ 60;
    if (diffHr < 24) return '${diffHr}h';
    return '${diffHr ~/ 24}d';
  }

  static (String, Color) _categoryMeta(BlockCategory cat) => switch (cat) {
        BlockCategory.ad => ('Ad', const Color(0xFF0A84FF)),
        BlockCategory.tracker => ('Tracker', const Color(0xFF7D5CFF)),
        BlockCategory.popup => ('Popup', const Color(0xFFFF9F0A)),
        BlockCategory.badware => ('Threat', const Color(0xFFFF453A)),
      };

  @override
  Widget build(BuildContext context) {
    final ctrl = widget.ctrl;
    final p = AurexPalette.of(context);
    return AnimatedBuilder(
      animation: Listenable.merge([ctrl, ctrl.blockedRevision, ctrl.privacyStats, ctrl.sitePrivacyStore]),
      builder: (context, _) {
        final accent = ctrl.accentColor;
        final dohShort = _shortDnsLabel(ctrl.dohProviderId);
        final activeShields = (ctrl.adblock ? 1 : 0) +
            (ctrl.popupGuard ? 1 : 0) +
            (!ctrl.thirdPartyCookies ? 1 : 0) +
            (ctrl.httpsOnly ? 1 : 0) +
            (ctrl.fingerprintShield ? 1 : 0) +
            (ctrl.gpcEnabled ? 1 : 0) +
            (ctrl.adultFilter ? 1 : 0);
        final protected = ctrl.adblock || ctrl.popupGuard;
        final shieldColor = protected ? const Color(0xFF34C759) : const Color(0xFFFF9F0A);

        final activeTab = ctrl.tabs.isNotEmpty ? ctrl.focusedTab : null;
        final currentHost = (activeTab != null && activeTab.url.startsWith('http')) ? hostOfUrl(activeTab.url) : '';
        final currentPaused = currentHost.isNotEmpty && ctrl.siteAdblockOff.contains(currentHost);

        final mergedDomains = <String, int>{...ctrl.privacyStats.domainCounts};
        ctrl.blockedByDomain.forEach((k, v) {
          final cur = mergedDomains[k] ?? 0;
          if (v > cur) mergedDomains[k] = v;
        });
        final topDomains = mergedDomains.entries.toList()..sort((a, b) => b.value.compareTo(a.value));
        final maxHit = topDomains.isNotEmpty ? topDomains.first.value.clamp(1, 9999999) : 1;
        final visibleDomains = _showAllDomains ? topDomains.take(15).toList() : topDomains.take(5).toList();

        final allRecent = ctrl.privacyStats.recent;
        final filteredRecent = _logFilter == null
            ? allRecent.take(25).toList(growable: false)
            : allRecent.where((e) => e.category == _logFilter).take(25).toList(growable: false);

        final exceptionHosts = (<String>{...ctrl.siteAdblockOff, ...ctrl.sitePopupsAllowed}.toList()..sort());
        final dataSavedStr = formatBytes(ctrl.totalBlocked * 42 * 1024);
        final timeSavedStr = _formatSavedTime(ctrl.totalBlocked);

        final topPad = AurexGlassScaffold.scrollTopPadding(context);
        final botPad = MediaQuery.paddingOf(context).bottom + 36;
        return AurexGlassScaffold(
          title: 'Privacy dashboard',
          onClose: () => Navigator.pop(context),
          dark: p.dark,
          pureOled: ctrl.pureOled,
          wallpaperId: ctrl.wallpaperId,
          body: AurexScrollEdgeWrapper(
            child: ListView(
              cacheExtent: 640,
              physics: const AurexBouncingScrollPhysics(parent: AlwaysScrollableScrollPhysics()),
              padding: EdgeInsets.fromLTRB(14, topPad, 14, botPad),
              children: [
                // 1. Unified Summary + 4-Stat Card
                GlassSurface(
                  radius: 22,
                  variant: GlassVariant.grouped,
                  useBlur: false,
                  padding: const EdgeInsets.fromLTRB(14, 14, 14, 12),
                  child: Column(
                    crossAxisAlignment: CrossAxisAlignment.start,
                    children: [
                      Row(
                        children: [
                          SettingsSquircle(icon: AppleIcons.shield, color: shieldColor, size: 40),
                          const SizedBox(width: 11),
                          Expanded(
                            child: Column(
                              crossAxisAlignment: CrossAxisAlignment.start,
                              children: [
                                Row(
                                  children: [
                                    Flexible(
                                      child: Text(
                                        protected ? 'Protection active' : 'Protection paused',
                                        style: TextStyle(color: p.textPrimary, fontSize: 15.5, fontWeight: FontWeight.w700, letterSpacing: -0.25),
                                        maxLines: 1,
                                        overflow: TextOverflow.ellipsis,
                                      ),
                                    ),
                                    const SizedBox(width: 6),
                                    Container(
                                      padding: const EdgeInsets.symmetric(horizontal: 6.5, vertical: 2),
                                      decoration: BoxDecoration(
                                        color: shieldColor.withValues(alpha: 0.16),
                                        borderRadius: BorderRadius.circular(999),
                                      ),
                                      child: Text(
                                        '$activeShields/7 on',
                                        style: TextStyle(
                                          color: shieldColor,
                                          fontSize: 10.5,
                                          fontWeight: FontWeight.w700,
                                          fontFeatures: const [FontFeature.tabularFigures()],
                                        ),
                                      ),
                                    ),
                                  ],
                                ),
                                const SizedBox(height: 2),
                                Text(
                                  '~$dataSavedStr saved · ~$timeSavedStr faster',
                                  style: TextStyle(color: p.textSecondary, fontSize: 12),
                                  maxLines: 1,
                                  overflow: TextOverflow.ellipsis,
                                ),
                              ],
                            ),
                          ),
                          const SizedBox(width: 8),
                          Column(
                            crossAxisAlignment: CrossAxisAlignment.end,
                            children: [
                              Text(
                                _formatCompactCount(ctrl.totalBlocked),
                                style: TextStyle(
                                  color: p.textPrimary,
                                  fontSize: 22,
                                  fontWeight: FontWeight.w800,
                                  letterSpacing: -0.5,
                                  fontFeatures: const [FontFeature.tabularFigures()],
                                ),
                              ),
                              Text('blocked', style: TextStyle(color: p.textTertiary, fontSize: 10.5, fontWeight: FontWeight.w500)),
                            ],
                          ),
                        ],
                      ),
                      const SizedBox(height: 12),
                      Divider(height: 1, thickness: 0.6, color: p.separator),
                      const SizedBox(height: 10),
                      Row(
                        children: [
                          Expanded(child: _MiniStatCell(label: 'Ads', count: _formatCompactCount(ctrl.adsBlocked), color: const Color(0xFF0A84FF))),
                          _VertHairline(color: p.separator),
                          Expanded(child: _MiniStatCell(label: 'Trackers', count: _formatCompactCount(ctrl.trackersBlocked), color: const Color(0xFF7D5CFF))),
                          _VertHairline(color: p.separator),
                          Expanded(child: _MiniStatCell(label: 'Popups', count: _formatCompactCount(ctrl.popupsBlocked), color: const Color(0xFFFF9F0A))),
                          _VertHairline(color: p.separator),
                          Expanded(child: _MiniStatCell(label: 'Threats', count: _formatCompactCount(ctrl.adultBlocked), color: const Color(0xFFFF453A))),
                        ],
                      ),
                      if (currentHost.isNotEmpty && activeTab != null) ...[
                        const SizedBox(height: 10),
                        Divider(height: 1, thickness: 0.6, color: p.separator),
                        const SizedBox(height: 8),
                        Row(
                          children: [
                            Container(
                              width: 7,
                              height: 7,
                              decoration: BoxDecoration(
                                shape: BoxShape.circle,
                                color: currentPaused ? const Color(0xFFFF9F0A) : const Color(0xFF34C759),
                              ),
                            ),
                            const SizedBox(width: 7),
                            Text('This tab', style: TextStyle(color: p.textTertiary, fontSize: 11.5, fontWeight: FontWeight.w600)),
                            const SizedBox(width: 6),
                            Expanded(
                              child: Text(
                                currentHost,
                                style: TextStyle(color: p.textPrimary, fontSize: 12, fontWeight: FontWeight.w500),
                                maxLines: 1,
                                overflow: TextOverflow.ellipsis,
                              ),
                            ),
                            const SizedBox(width: 8),
                            Container(
                              padding: const EdgeInsets.symmetric(horizontal: 8, vertical: 2.5),
                              decoration: BoxDecoration(
                                color: (currentPaused ? const Color(0xFFFF9F0A) : accent).withValues(alpha: 0.14),
                                borderRadius: BorderRadius.circular(999),
                              ),
                              child: Text(
                                currentPaused ? 'Paused' : '${activeTab.blockedOnTab} blocked',
                                style: TextStyle(
                                  color: currentPaused ? const Color(0xFFFF9F0A) : accent,
                                  fontSize: 11,
                                  fontWeight: FontWeight.w700,
                                  fontFeatures: const [FontFeature.tabularFigures()],
                                ),
                              ),
                            ),
                          ],
                        ),
                      ],
                    ],
                  ),
                ),
                const SizedBox(height: 12),

                // 2. Unified Liquid Glass 2-Tab Switcher (Overview | Activity)
                GlassSegmented(
                  options: [
                    'Overview',
                    allRecent.isEmpty ? 'Activity' : 'Activity (${allRecent.length})',
                  ],
                  selected: _tab,
                  accent: accent,
                  onSelect: (i) => setState(() => _tab = i),
                ),
                const SizedBox(height: 12),

                if (_tab == 0) ...[
                  // Top Blocked Domains
                  SettingsGroup(
                    header: 'Top blocked domains',
                    children: [
                      if (visibleDomains.isEmpty)
                        Padding(
                          padding: const EdgeInsets.symmetric(horizontal: 14, vertical: 14),
                          child: Text(
                            'No blocked domains yet — browse any site to see live hits here.',
                            style: TextStyle(color: p.textSecondary, fontSize: 12.5),
                          ),
                        )
                      else
                        Padding(
                          padding: const EdgeInsets.fromLTRB(14, 12, 14, 12),
                          child: Column(
                            children: [
                              for (var i = 0; i < visibleDomains.length; i++) ...[
                                if (i > 0) const SizedBox(height: 9),
                                Builder(builder: (_) {
                                  final e = visibleDomains[i];
                                  final frac = (e.value / maxHit).clamp(0.06, 1.0);
                                  return Column(
                                    crossAxisAlignment: CrossAxisAlignment.start,
                                    children: [
                                      Row(
                                        children: [
                                          Expanded(
                                            child: Text(
                                              e.key,
                                              style: TextStyle(color: p.textPrimary, fontSize: 12.5, fontWeight: FontWeight.w500),
                                              maxLines: 1,
                                              overflow: TextOverflow.ellipsis,
                                            ),
                                          ),
                                          const SizedBox(width: 8),
                                          Text(
                                            '${e.value}',
                                            style: TextStyle(
                                              color: p.textSecondary,
                                              fontSize: 12,
                                              fontWeight: FontWeight.w600,
                                              fontFeatures: const [FontFeature.tabularFigures()],
                                            ),
                                          ),
                                        ],
                                      ),
                                      const SizedBox(height: 4),
                                      GlassProgressBar(progress: frac, height: 3.5, accent: accent),
                                    ],
                                  );
                                }),
                              ],
                              if (topDomains.length > 5) ...[
                                const SizedBox(height: 10),
                                GestureDetector(
                                  behavior: HitTestBehavior.opaque,
                                  onTap: () => setState(() => _showAllDomains = !_showAllDomains),
                                  child: Padding(
                                    padding: const EdgeInsets.symmetric(vertical: 2),
                                    child: Row(
                                      mainAxisAlignment: MainAxisAlignment.center,
                                      children: [
                                        Text(
                                          _showAllDomains ? 'Show less' : 'Show all (${topDomains.length})',
                                          style: TextStyle(color: accent, fontSize: 12, fontWeight: FontWeight.w600),
                                        ),
                                      ],
                                    ),
                                  ),
                                ),
                              ],
                            ],
                          ),
                        ),
                    ],
                  ),

                  if (exceptionHosts.isNotEmpty) ...[
                    const SizedBox(height: 14),
                    SettingsGroup(
                      header: 'Site exceptions',
                      children: [
                        for (var i = 0; i < exceptionHosts.length; i++) ...[
                          if (i > 0) Divider(height: 1, thickness: 0.5, indent: 14, color: p.separator),
                          Builder(builder: (_) {
                            final host = exceptionHosts[i];
                            final abOff = ctrl.siteAdblockOff.contains(host);
                            final popOn = ctrl.sitePopupsAllowed.contains(host);
                            final reason = abOff && popOn
                                ? 'Adblock paused · Popups allowed'
                                : (abOff ? 'Adblock paused' : 'Popups allowed');
                            return Padding(
                              padding: const EdgeInsets.symmetric(horizontal: 14, vertical: 9),
                              child: Row(
                                children: [
                                  Expanded(
                                    child: Column(
                                      crossAxisAlignment: CrossAxisAlignment.start,
                                      children: [
                                        Text(host, style: TextStyle(color: p.textPrimary, fontSize: 13, fontWeight: FontWeight.w500), maxLines: 1, overflow: TextOverflow.ellipsis),
                                        const SizedBox(height: 1),
                                        Text(reason, style: TextStyle(color: p.textSecondary, fontSize: 11.5)),
                                      ],
                                    ),
                                  ),
                                  const SizedBox(width: 8),
                                  GestureDetector(
                                    onTap: () => ctrl.restoreSiteException(host),
                                    child: Container(
                                      padding: const EdgeInsets.symmetric(horizontal: 10, vertical: 5),
                                      decoration: BoxDecoration(
                                        color: accent.withValues(alpha: 0.14),
                                        borderRadius: BorderRadius.circular(999),
                                      ),
                                      child: Text('Restore', style: TextStyle(color: accent, fontSize: 11.5, fontWeight: FontWeight.w600)),
                                    ),
                                  ),
                                ],
                              ),
                            );
                          }),
                        ],
                      ],
                    ),
                  ],

                  const SizedBox(height: 14),
                  SettingsGroup(
                    children: [
                      SettingsRow(
                        icon: AppleIcons.lock,
                        iconColor: const Color(0xFF32ADE6),
                        title: ctrl.t('DNS & security'),
                        value: dohShort,
                        chevron: true,
                        onTap: () => Navigator.push(
                          context,
                          AurexPageRoute.push(DnsSecuritySettingsScreen(ctrl: ctrl)),
                        ),
                      ),
                      SettingsRow(
                        icon: AppleIcons.refresh,
                        iconColor: const Color(0xFFFF453A),
                        title: 'Reset blocked statistics',
                        destructive: true,
                        onTap: () async {
                          final ok = await showGlassConfirmDialog(
                            context,
                            title: 'Reset privacy stats?',
                            message: 'Resets your blocked ads, trackers, domain hits, and recent activity log to zero.',
                            confirmLabel: ctrl.t('Reset'),
                            cancelLabel: ctrl.t('Cancel'),
                            destructive: true,
                          );
                          if (ok) ctrl.resetPrivacyStats();
                        },
                      ),
                    ],
                  ),
                ] else ...[
                  // Activity Log Tab
                  SettingsGroup(
                    children: [
                      Padding(
                        padding: const EdgeInsets.fromLTRB(12, 10, 12, 8),
                        child: SingleChildScrollView(
                          scrollDirection: Axis.horizontal,
                          physics: const BouncingScrollPhysics(),
                          child: Row(
                            children: [
                              _LogFilterPill(
                                label: 'All',
                                selected: _logFilter == null,
                                accent: accent,
                                onTap: () => setState(() => _logFilter = null),
                              ),
                              const SizedBox(width: 6),
                              _LogFilterPill(
                                label: 'Ads',
                                selected: _logFilter == BlockCategory.ad,
                                accent: const Color(0xFF0A84FF),
                                onTap: () => setState(() => _logFilter = BlockCategory.ad),
                              ),
                              const SizedBox(width: 6),
                              _LogFilterPill(
                                label: 'Trackers',
                                selected: _logFilter == BlockCategory.tracker,
                                accent: const Color(0xFF7D5CFF),
                                onTap: () => setState(() => _logFilter = BlockCategory.tracker),
                              ),
                              const SizedBox(width: 6),
                              _LogFilterPill(
                                label: 'Popups',
                                selected: _logFilter == BlockCategory.popup,
                                accent: const Color(0xFFFF9F0A),
                                onTap: () => setState(() => _logFilter = BlockCategory.popup),
                              ),
                              const SizedBox(width: 6),
                              _LogFilterPill(
                                label: 'Threats',
                                selected: _logFilter == BlockCategory.badware,
                                accent: const Color(0xFFFF453A),
                                onTap: () => setState(() => _logFilter = BlockCategory.badware),
                              ),
                            ],
                          ),
                        ),
                      ),
                      if (filteredRecent.isEmpty)
                        Padding(
                          padding: const EdgeInsets.fromLTRB(14, 6, 14, 14),
                          child: Text(
                            _logFilter == null
                                ? 'No recent blocked activity yet.'
                                : 'No ${_categoryMeta(_logFilter!).$1.toLowerCase()}s blocked recently.',
                            style: TextStyle(color: p.textSecondary, fontSize: 12.5),
                          ),
                        )
                      else
                        Padding(
                          padding: const EdgeInsets.fromLTRB(12, 2, 12, 10),
                          child: Column(
                            children: [
                              for (var i = 0; i < filteredRecent.length; i++) ...[
                                if (i > 0) Divider(height: 1, thickness: 0.5, color: p.separator),
                                _ActivityLogRow(
                                  event: filteredRecent[i],
                                  meta: _categoryMeta(filteredRecent[i].category),
                                  relTime: _formatRelativeTime(filteredRecent[i].timeMs),
                                ),
                              ],
                            ],
                          ),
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

// ── Leaf 2: Filter Lists ─────────────────────────────────────────────────────

class FilterListsSettingsScreen extends StatefulWidget {
  final BrowserController ctrl;
  const FilterListsSettingsScreen({super.key, required this.ctrl});

  @override
  State<FilterListsSettingsScreen> createState() => _FilterListsSettingsScreenState();
}

class _FilterListsSettingsScreenState extends State<FilterListsSettingsScreen> {
  String _category = 'All';

  BrowserController get ctrl => widget.ctrl;

  @override
  void initState() {
    super.initState();
    ctrl.loadFilterListsStatus();
  }

  static String _formatSyncTime(int ms) {
    if (ms <= 0) return 'Pending sync';
    final diff = DateTime.now().millisecondsSinceEpoch - ms;
    if (diff < 60000) return 'Just now';
    if (diff < 3600000) return '${diff ~/ 60000}m ago';
    if (diff < 86400000) return '${diff ~/ 3600000}h ago';
    return '${diff ~/ 86400000}d ago';
  }

  static String _categoryBucket(String raw) {
    final c = raw.toLowerCase();
    if (c.contains('ad')) return 'Ads';
    if (c.contains('track')) return 'Trackers';
    if (c.contains('annoy')) return 'Annoyances';
    return 'Security';
  }

  Future<void> _showAddFilterDialog(BuildContext context, AurexPalette p, Color accent) async {
    final nameCtrl = TextEditingController();
    final urlCtrl = TextEditingController();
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
                    Text('Add Filter List', style: TextStyle(color: p.textPrimary, fontSize: 17, fontWeight: FontWeight.w700)),
                    const SizedBox(height: 12),
                    GlassSurface(
                      radius: 14,
                      variant: GlassVariant.nested,
                      useBlur: false,
                      padding: const EdgeInsets.symmetric(horizontal: 12, vertical: 2),
                      child: TextField(
                        controller: nameCtrl,
                        style: TextStyle(color: p.textPrimary, fontSize: 14),
                        decoration: InputDecoration(hintText: 'List name (e.g. OISD Small)', hintStyle: TextStyle(color: p.textTertiary), border: InputBorder.none),
                      ),
                    ),
                    const SizedBox(height: 10),
                    GlassSurface(
                      radius: 14,
                      variant: GlassVariant.nested,
                      useBlur: false,
                      padding: const EdgeInsets.symmetric(horizontal: 12, vertical: 2),
                      child: TextField(
                        controller: urlCtrl,
                        autofocus: true,
                        style: TextStyle(color: p.textPrimary, fontSize: 14),
                        decoration: InputDecoration(hintText: 'https://… (EasyList / uBlock / hosts)', hintStyle: TextStyle(color: p.textTertiary), border: InputBorder.none),
                      ),
                    ),
                    const SizedBox(height: 16),
                    Row(
                      mainAxisAlignment: MainAxisAlignment.end,
                      children: [
                        GlassPillButton(text: ctrl.t('Cancel'), onTap: () => Navigator.pop(ctx)),
                        const SizedBox(width: 8),
                        GlassPillButton(
                          text: 'Add & Sync',
                          icon: AppleIcons.add,
                          accent: true,
                          accentColor: accent,
                          onTap: () {
                            Navigator.pop(ctx);
                            ctrl.addCustomFilterList(nameCtrl.text, urlCtrl.text);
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
    disposeAfterRouteExit([nameCtrl, urlCtrl]);
  }

  @override
  Widget build(BuildContext context) {
    final p = AurexPalette.of(context);
    return AnimatedBuilder(
      animation: ctrl,
      builder: (context, _) {
        final accent = ctrl.accentColor;
        final topPad = AurexGlassScaffold.scrollTopPadding(context);
        final botPad = MediaQuery.paddingOf(context).bottom + 32;
        const green = Color(0xFF34C759);

        final builtIn = ctrl.nativeFilterLists;
        final builtInOn = builtIn.where((l) => l.enabled).length;
        final enabledCustom = ctrl.customFilterLists.where((f) => f.enabled).toList();
        final customRules = enabledCustom.fold<int>(0, (s, f) => s + f.ruleCount);
        final totalRules = ctrl.nativeFilterRuleCount + customRules;
        final customLatestMs = ctrl.customFilterLists.fold<int>(0, (m, f) => f.updatedAtMs > m ? f.updatedAtMs : m);
        final latestMs = ctrl.nativeFilterLastUpdateMs > customLatestMs
            ? ctrl.nativeFilterLastUpdateMs
            : customLatestMs;
        final syncing = ctrl.filterListsSyncing;
        final intervalDays = ctrl.nativeFilterUpdateDays;

        final visibleBuiltIn = _category == 'All'
            ? builtIn
            : builtIn.where((l) => _categoryBucket(l.category) == _category).toList();

        final headline = !ctrl.adblock
            ? 'Ad blocking off'
            : totalRules > 0
                ? '${BrowserController.formatCompactCount(totalRules)} rules'
                : '$builtInOn/${builtIn.isEmpty ? 12 : builtIn.length} active';

        final subtitle = syncing
            ? 'Updating…'
            : latestMs > 0
                ? 'Updated ${_formatSyncTime(latestMs)}'
                : null;

        return AurexGlassScaffold(
          title: ctrl.t('Filter lists'),
          onClose: () => Navigator.pop(context),
          dark: p.dark,
          pureOled: ctrl.pureOled,
          wallpaperId: ctrl.wallpaperId,
          trailing: [
            GlassIconButton(
              icon: AppleIcons.add,
              semanticLabel: 'Add custom list',
              size: 36,
              iconSize: 17,
              filled: false,
              tint: accent,
              onTap: () => _showAddFilterDialog(context, p, accent),
            ),
          ],
          body: AurexScrollEdgeWrapper(
            child: ListView(
              cacheExtent: 640,
              physics: const AurexBouncingScrollPhysics(parent: AlwaysScrollableScrollPhysics()),
              padding: EdgeInsets.fromLTRB(14, topPad, 14, botPad),
              children: [
                // 1. Compact Status & Auto-Update Card
                SettingsGroup(
                  children: [
                    Padding(
                      padding: const EdgeInsets.symmetric(horizontal: 16, vertical: 12),
                      child: Row(
                        children: [
                          Container(
                            width: 8,
                            height: 8,
                            decoration: BoxDecoration(
                              shape: BoxShape.circle,
                              color: ctrl.adblock && (builtInOn > 0 || enabledCustom.isNotEmpty)
                                  ? green
                                  : p.textTertiary,
                            ),
                          ),
                          const SizedBox(width: 10),
                          Expanded(
                            child: Column(
                              crossAxisAlignment: CrossAxisAlignment.start,
                              mainAxisSize: MainAxisSize.min,
                              children: [
                                Text(
                                  headline,
                                  style: TextStyle(color: p.textPrimary, fontSize: 15, fontWeight: FontWeight.w600, letterSpacing: -0.2),
                                ),
                                if (subtitle != null) ...[
                                  const SizedBox(height: 1),
                                  Text(
                                    subtitle,
                                    style: TextStyle(color: p.textSecondary, fontSize: 12),
                                  ),
                                ],
                              ],
                            ),
                          ),
                          const SizedBox(width: 8),
                          GestureDetector(
                            onTap: syncing ? null : () => ctrl.refreshAllFilterLists(),
                            child: Container(
                              padding: const EdgeInsets.symmetric(horizontal: 11, vertical: 6),
                              decoration: BoxDecoration(
                                color: accent.withValues(alpha: syncing ? 0.08 : 0.16),
                                borderRadius: BorderRadius.circular(999),
                              ),
                              child: Row(
                                mainAxisSize: MainAxisSize.min,
                                children: [
                                  AppleIcon(
                                    AppleIcons.refresh,
                                    size: 13,
                                    color: syncing ? p.textTertiary : accent,
                                  ),
                                  const SizedBox(width: 4),
                                  Text(
                                    syncing ? 'Updating…' : 'Update',
                                    style: TextStyle(
                                      color: syncing ? p.textTertiary : accent,
                                      fontSize: 12,
                                      fontWeight: FontWeight.w600,
                                    ),
                                  ),
                                ],
                              ),
                            ),
                          ),
                        ],
                      ),
                    ),
                    SettingsChoiceRow(
                      title: 'Auto-update',
                      options: const ['Daily', '2d', 'Weekly'],
                      selected: intervalDays == 1 ? 0 : (intervalDays >= 7 ? 2 : 1),
                      accent: accent,
                      segmentWidth: 176.0,
                      onSelect: (i) => ctrl.setFilterUpdateInterval(i == 0 ? 1 : (i == 2 ? 7 : 2)),
                    ),
                  ],
                ),
                const SizedBox(height: 14),

                // 2. Category Filter Strip
                SingleChildScrollView(
                  scrollDirection: Axis.horizontal,
                  child: Row(
                    children: [
                      for (final cat in const ['All', 'Ads', 'Trackers', 'Annoyances', 'Security'])
                        Padding(
                          padding: const EdgeInsets.only(right: 6),
                          child: _LogFilterPill(
                            label: cat,
                            selected: _category == cat,
                            accent: accent,
                            onTap: () => setState(() => _category = cat),
                          ),
                        ),
                    ],
                  ),
                ),
                const SizedBox(height: 10),

                // 3. Built-in Filter Lists
                SettingsGroup(
                  header: 'Built-in ($builtInOn/${builtIn.isEmpty ? 12 : builtIn.length})',
                  children: visibleBuiltIn.isEmpty
                      ? [
                          Padding(
                            padding: const EdgeInsets.symmetric(horizontal: 16, vertical: 14),
                            child: Text(
                              builtIn.isEmpty ? 'Loading…' : 'No lists in this category',
                              style: TextStyle(color: p.textSecondary, fontSize: 13),
                            ),
                          ),
                        ]
                      : [
                          for (final item in visibleBuiltIn)
                            GlassSwitchRow(
                              title: item.name,
                              subtitle: [
                                if (_category == 'All') item.category,
                                if (item.cachedBytes > 0) formatBytes(item.cachedBytes),
                              ].join(' · '),
                              value: item.enabled,
                              onChanged: (v) => ctrl.toggleBuiltinFilterList(item.id, v),
                            ),
                        ],
                ),

                // 4. Custom Subscriptions (shown only when added)
                if (ctrl.customFilterLists.isNotEmpty) ...[
                  const SizedBox(height: 16),
                  SettingsGroup(
                    header: 'Custom (${ctrl.customFilterLists.length})',
                    children: ctrl.customFilterLists.map((fl) {
                      final sub = fl.ruleCount > 0
                          ? '${BrowserController.formatCompactCount(fl.ruleCount)} rules'
                          : (syncing && fl.enabled ? 'Syncing…' : (fl.enabled ? 'Pending' : 'Paused'));
                      return SettingsRow(
                        title: fl.name,
                        subtitle: sub,
                        trailing: Row(
                          mainAxisSize: MainAxisSize.min,
                          children: [
                            GlassToggle(value: fl.enabled, onChanged: (v) => ctrl.toggleCustomFilterList(fl, v)),
                            const SizedBox(width: 4),
                            GlassIconButton(
                              icon: AppleIcons.delete,
                              semanticLabel: 'Remove list',
                              size: 30,
                              iconSize: 15,
                              filled: false,
                              tint: p.badText,
                              onTap: () => ctrl.removeCustomFilterList(fl),
                            ),
                          ],
                        ),
                      );
                    }).toList(),
                  ),
                ],
                const SizedBox(height: 16),

                // 5. Community Lists
                SettingsGroup(
                  header: 'Community',
                  children: [
                    for (final rec in const [
                      ('OISD Small', 'Ads & trackers', 'https://small.oisd.nl/domainswild2'),
                      ('Fanboy Annoyances', 'Cookies & popups', 'https://easylist.to/easylist/fanboy-annoyance.txt'),
                      ('Peter Lowe List', 'Ad & tracking hosts', 'https://pgl.yoyo.org/adservers/serverlist.php?hostformat=adblockplus&showintro=0'),
                    ])
                      Builder(builder: (_) {
                        final added = ctrl.customFilterLists.any((f) => f.url.trim().toLowerCase() == rec.$3.toLowerCase());
                        return SettingsRow(
                          title: rec.$1,
                          subtitle: rec.$2,
                          trailing: added
                              ? Container(
                                  padding: const EdgeInsets.symmetric(horizontal: 9, vertical: 4),
                                  decoration: BoxDecoration(
                                    color: green.withValues(alpha: 0.14),
                                    borderRadius: BorderRadius.circular(999),
                                  ),
                                  child: const Text('Added', style: TextStyle(color: green, fontSize: 11.5, fontWeight: FontWeight.w600)),
                                )
                              : GestureDetector(
                                  onTap: () => ctrl.addCustomFilterList(rec.$1, rec.$3),
                                  child: Container(
                                    padding: const EdgeInsets.symmetric(horizontal: 11, vertical: 5),
                                    decoration: BoxDecoration(
                                      color: accent.withValues(alpha: 0.15),
                                      borderRadius: BorderRadius.circular(999),
                                    ),
                                    child: Text('Add', style: TextStyle(color: accent, fontSize: 12, fontWeight: FontWeight.w600)),
                                  ),
                                ),
                        );
                      }),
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

// ── Leaf 3: Site Permissions ─────────────────────────────────────────────────

class SitePermissionsSettingsScreen extends StatelessWidget {
  final BrowserController ctrl;
  const SitePermissionsSettingsScreen({super.key, required this.ctrl});

  @override
  Widget build(BuildContext context) {
    final p = AurexPalette.of(context);
    return AnimatedBuilder(
      animation: ctrl,
      builder: (context, _) {
        final accent = ctrl.accentColor;
        final entries = ctrl.sitePermissions.entries.toList()..sort((a, b) => a.key.compareTo(b.key));
        final topPad = AurexGlassScaffold.scrollTopPadding(context);
        final botPad = MediaQuery.paddingOf(context).bottom + 40;
        return AurexGlassScaffold(
          title: 'Site permissions',
          onClose: () => Navigator.pop(context),
          dark: p.dark,
          pureOled: ctrl.pureOled,
          wallpaperId: ctrl.wallpaperId,
          body: AurexScrollEdgeWrapper(
            child: ListView(
              cacheExtent: 640,
              physics: const AurexBouncingScrollPhysics(parent: AlwaysScrollableScrollPhysics()),
              padding: EdgeInsets.fromLTRB(14, topPad, 14, botPad),
              children: [
                          SettingsGroup(
                            header: 'Auto-cleanup',
                            children: [
                              SettingsRow(
                                icon: AppleIcons.history,
                                iconColor: const Color(0xFFAF52DE),
                                title: 'Auto-reset unused permissions',
                                value: ctrl.permAutoResetDays == 0 ? 'Off' : 'After ${ctrl.permAutoResetDays}d',
                                chevron: true,
                                onTap: () async {
                                  final picked = await showGlassPickerSheet<int>(
                                    context,
                                    title: 'Permission Auto-Reset',
                                    selected: ctrl.permAutoResetDays,
                                    accent: accent,
                                    options: const [
                                      (value: 0, label: 'Off', subtitle: null),
                                      (value: 7, label: 'After 7 days', subtitle: null),
                                      (value: 30, label: 'After 30 days', subtitle: 'Recommended'),
                                      (value: 90, label: 'After 90 days', subtitle: null),
                                    ],
                                  );
                                  if (picked != null) {
                                    ctrl.permAutoResetDays = picked;
                                    ctrl.saveSettings();
                                    ctrl.notifyChanged();
                                  }
                                },
                              ),
                            ],
                          ),
                          const SizedBox(height: 16),
                          SettingsGroup(
                            header: 'Sites (${entries.length})',
                            dividerIndent: 16,
                            children: entries.isEmpty
                                ? [
                                    Padding(
                                      padding: const EdgeInsets.all(14),
                                      child: Text(
                                        'No saved site permissions',
                                        style: TextStyle(color: p.textSecondary, fontSize: 13),
                                      ),
                                    ),
                                  ]
                                : entries.map((e) {
                                    final parts = e.key.split('|');
                                    final host = parts.isNotEmpty ? parts[0] : e.key;
                                    final kind = parts.length > 1 ? parts[1] : 'Permission';
                                    final decision = switch (e.value) { 1 => 'Allow', 2 => 'Block', _ => 'Ask' };
                                    return SettingsRow(
                                      title: host,
                                      subtitle: '$kind: $decision',
                                      trailing: GlassIconButton(
                                        icon: AppleIcons.delete,
                                        semanticLabel: 'Reset site permissions',
                                        size: 30,
                                        iconSize: 15,
                                        filled: false,
                                        tint: p.badText,
                                        onTap: () {
                                          ctrl.sitePermissions.remove(e.key);
                                          ctrl.saveSettings();
                                          ctrl.notifyChanged();
                                        },
                                      ),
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

// ── Leaf 4: DNS & Security ───────────────────────────────────────────────────

class DnsSecuritySettingsScreen extends StatefulWidget {
  final BrowserController ctrl;
  const DnsSecuritySettingsScreen({super.key, required this.ctrl});

  @override
  State<DnsSecuritySettingsScreen> createState() => _DnsSecuritySettingsScreenState();
}

class _DnsSecuritySettingsScreenState extends State<DnsSecuritySettingsScreen> {
  late int _protocolTab; // 0 = HTTPS (DoH), 1 = TLS (DoT)
  bool _testing = false;
  DohTestResult? _testResult;

  @override
  void initState() {
    super.initState();
    final cur = DnsEngine.providers[widget.ctrl.dohProviderId.clamp(0, DnsEngine.providers.length - 1)];
    _protocolTab = cur.isDot ? 1 : 0;
  }

  Future<void> _runTest() async {
    if (_testing) return;
    setState(() {
      _testing = true;
      _testResult = null;
    });
    final res = await widget.ctrl.testDohConnection();
    if (!mounted) return;
    setState(() {
      _testing = false;
      _testResult = res;
    });
    widget.ctrl.notify(res.detail);
  }

  Future<void> _openCustomDialog(Color accent) async {
    final ep = await showGlassInputDialog(
      context,
      title: 'Custom DNS Endpoint',
      initialValue: widget.ctrl.customDohUrl,
      hint: 'https://dns.example.com/dns-query or tls://dns.quad9.net:853',
      confirmLabel: widget.ctrl.t('Save'),
      accent: accent,
    );
    if (ep != null && ep.trim().isNotEmpty) {
      await widget.ctrl.setDohConfig(5, customUrl: ep.trim());
      if (mounted) setState(() => _testResult = null);
    }
  }

  @override
  Widget build(BuildContext context) {
    final ctrl = widget.ctrl;
    final p = AurexPalette.of(context);
    return AnimatedBuilder(
      animation: ctrl,
      builder: (context, _) {
        final accent = ctrl.accentColor;
        final active = DnsEngine.providers[ctrl.dohProviderId.clamp(0, DnsEngine.providers.length - 1)];
        final encrypted = active.id != 0;
        final statusColor = encrypted ? const Color(0xFF34C759) : const Color(0xFF32ADE6);
        final modeLabel = active.id == 0
            ? 'System'
            : (active.isDot || (active.id == 5 && DnsEngine.isDotEndpoint(ctrl.customDohUrl))
                ? 'DoT · Encrypted'
                : 'DoH · Encrypted');
        final customPr = DnsEngine.providers.firstWhere((x) => x.id == 5);
        final visibleProviders = _protocolTab == 0
            ? DnsEngine.providers.where((x) => !x.isDot).toList(growable: false)
            : [...DnsEngine.providers.where((x) => x.isDot), customPr];

        final topPad = AurexGlassScaffold.scrollTopPadding(context);
        final botPad = MediaQuery.paddingOf(context).bottom + 36;
        return AurexGlassScaffold(
          title: ctrl.t('DNS & security'),
          onClose: () => Navigator.pop(context),
          dark: p.dark,
          pureOled: ctrl.pureOled,
          wallpaperId: ctrl.wallpaperId,
          body: AurexScrollEdgeWrapper(
            child: ListView(
              cacheExtent: 640,
              physics: const AurexBouncingScrollPhysics(parent: AlwaysScrollableScrollPhysics()),
              padding: EdgeInsets.fromLTRB(14, topPad, 14, botPad),
              children: [
                // 1. Compact Active DNS Strip + Test
                SettingsGroup(
                  children: [
                    SettingsRow(
                      icon: AppleIcons.lock,
                      iconColor: statusColor,
                      title: active.name,
                      subtitle: modeLabel,
                      trailing: GestureDetector(
                        onTap: _testing ? null : _runTest,
                        child: Container(
                          padding: const EdgeInsets.symmetric(horizontal: 11, vertical: 6),
                          decoration: BoxDecoration(
                            color: accent.withValues(alpha: 0.16),
                            borderRadius: BorderRadius.circular(999),
                          ),
                          child: Row(
                            mainAxisSize: MainAxisSize.min,
                            children: [
                              AppleIcon(AppleIcons.bolt, size: 13, color: accent),
                              const SizedBox(width: 4),
                              Text(
                                _testing ? 'Testing…' : 'Test',
                                style: TextStyle(color: accent, fontSize: 12, fontWeight: FontWeight.w600),
                              ),
                            ],
                          ),
                        ),
                      ),
                    ),
                    if (_testResult != null)
                      Padding(
                        padding: const EdgeInsets.symmetric(horizontal: 16, vertical: 10),
                        child: Row(
                          children: [
                            Container(
                              width: 7,
                              height: 7,
                              decoration: BoxDecoration(
                                shape: BoxShape.circle,
                                color: _testResult!.ok ? const Color(0xFF34C759) : const Color(0xFFFF453A),
                              ),
                            ),
                            const SizedBox(width: 8),
                            Expanded(
                              child: Text(
                                _testResult!.detail,
                                style: TextStyle(
                                  color: _testResult!.ok ? const Color(0xFF34C759) : const Color(0xFFFF453A),
                                  fontSize: 12,
                                  fontWeight: FontWeight.w500,
                                ),
                                maxLines: 1,
                                overflow: TextOverflow.ellipsis,
                              ),
                            ),
                          ],
                        ),
                      ),
                  ],
                ),
                const SizedBox(height: 14),

                // 2. Protocol Switcher (HTTPS vs TLS)
                GlassSegmented(
                  options: const ['HTTPS (DoH)', 'TLS (DoT)'],
                  selected: _protocolTab,
                  accent: accent,
                  onSelect: (i) => setState(() => _protocolTab = i),
                ),
                const SizedBox(height: 14),

                // 3. Providers
                SettingsGroup(
                  header: 'Providers',
                  children: [
                    for (final pr in visibleProviders)
                      SettingsRow(
                        title: pr.name,
                        subtitle: _dnsFriendlyDescription(pr, ctrl.customDohUrl),
                        trailing: ctrl.dohProviderId == pr.id
                            ? AppleIcon(AppleIcons.check, size: 17, color: accent)
                            : null,
                        onTap: () async {
                          if (pr.id == 5) {
                            await _openCustomDialog(accent);
                          } else {
                            await ctrl.setDohConfig(pr.id);
                            if (mounted) setState(() => _testResult = null);
                          }
                        },
                      ),
                  ],
                ),
                const SizedBox(height: 16),

                // 4. Privacy Header
                SettingsGroup(
                  header: 'Privacy',
                  children: [
                    GlassSwitchRow(
                      title: 'Do Not Track (DNT)',
                      value: ctrl.dnt,
                      onChanged: (v) {
                        ctrl.dnt = v;
                        ctrl.saveSettings();
                        ctrl.pushPrivacyFlagsToAllTabs();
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

class _VertHairline extends StatelessWidget {
  final Color color;
  const _VertHairline({required this.color});

  @override
  Widget build(BuildContext context) => Container(width: 0.6, height: 28, color: color);
}

class _MiniStatCell extends StatelessWidget {
  final String label;
  final String count;
  final Color color;
  const _MiniStatCell({required this.label, required this.count, required this.color});

  @override
  Widget build(BuildContext context) {
    final p = AurexPalette.of(context);
    return Column(
      mainAxisSize: MainAxisSize.min,
      children: [
        Text(
          count,
          style: TextStyle(
            color: color,
            fontSize: 18,
            fontWeight: FontWeight.w700,
            fontFeatures: const [FontFeature.tabularFigures()],
          ),
          maxLines: 1,
        ),
        const SizedBox(height: 2),
        Row(
          mainAxisAlignment: MainAxisAlignment.center,
          mainAxisSize: MainAxisSize.min,
          children: [
            Container(width: 5, height: 5, decoration: BoxDecoration(shape: BoxShape.circle, color: color)),
            const SizedBox(width: 4),
            Flexible(
              child: Text(
                label,
                style: TextStyle(color: p.textSecondary, fontSize: 11, fontWeight: FontWeight.w500),
                maxLines: 1,
                overflow: TextOverflow.ellipsis,
              ),
            ),
          ],
        ),
      ],
    );
  }
}

class _LogFilterPill extends StatelessWidget {
  final String label;
  final bool selected;
  final Color accent;
  final VoidCallback onTap;
  const _LogFilterPill({required this.label, required this.selected, required this.accent, required this.onTap});

  @override
  Widget build(BuildContext context) {
    final p = AurexPalette.of(context);
    return GestureDetector(
      onTap: onTap,
      child: Container(
        padding: const EdgeInsets.symmetric(horizontal: 10, vertical: 4.5),
        decoration: BoxDecoration(
          color: selected ? accent.withValues(alpha: 0.18) : (p.dark ? Colors.white.withValues(alpha: 0.06) : Colors.black.withValues(alpha: 0.045)),
          borderRadius: BorderRadius.circular(999),
          border: Border.all(color: selected ? accent.withValues(alpha: 0.45) : Colors.transparent, width: 0.8),
        ),
        child: Text(
          label,
          style: TextStyle(
            color: selected ? accent : p.textSecondary,
            fontSize: 11.5,
            fontWeight: selected ? FontWeight.w700 : FontWeight.w500,
          ),
        ),
      ),
    );
  }
}

class _ActivityLogRow extends StatelessWidget {
  final BlockedEvent event;
  final (String, Color) meta;
  final String relTime;
  const _ActivityLogRow({required this.event, required this.meta, required this.relTime});

  @override
  Widget build(BuildContext context) {
    final p = AurexPalette.of(context);
    final (tag, color) = meta;
    final showSource = event.pageHost.isNotEmpty && event.pageHost != event.host;
    return Padding(
      padding: const EdgeInsets.symmetric(vertical: 7),
      child: Row(
        children: [
          Container(
            width: 54,
            padding: const EdgeInsets.symmetric(horizontal: 6, vertical: 2.5),
            alignment: Alignment.center,
            decoration: BoxDecoration(
              color: color.withValues(alpha: 0.14),
              borderRadius: BorderRadius.circular(6),
            ),
            child: Text(
              tag,
              style: TextStyle(color: color, fontSize: 10.5, fontWeight: FontWeight.w700),
              maxLines: 1,
            ),
          ),
          const SizedBox(width: 9),
          Expanded(
            child: Column(
              crossAxisAlignment: CrossAxisAlignment.start,
              children: [
                Text(
                  event.host,
                  style: TextStyle(color: p.textPrimary, fontSize: 12.5, fontWeight: FontWeight.w500),
                  maxLines: 1,
                  overflow: TextOverflow.ellipsis,
                ),
                if (showSource)
                  Text(
                    'on ${event.pageHost}',
                    style: TextStyle(color: p.textTertiary, fontSize: 11),
                    maxLines: 1,
                    overflow: TextOverflow.ellipsis,
                  ),
              ],
            ),
          ),
          if (relTime.isNotEmpty) ...[
            const SizedBox(width: 6),
            Text(
              relTime,
              style: TextStyle(
                color: p.textTertiary,
                fontSize: 11,
                fontFeatures: const [FontFeature.tabularFigures()],
              ),
            ),
          ],
        ],
      ),
    );
  }
}
