import 'package:flutter/material.dart';
import 'package:flutter/services.dart';
import '../core/browser_controller.dart';
import '../core/browser_models.dart';
import '../core/native_bridge.dart';
import 'audio_studio_sheet.dart';
import 'glass_theme.dart';
import 'security_audit_sheet.dart';
import 'qr_handoff_sheet.dart';
import 'translate_sheet.dart';

/// Per-Site Shield & Privacy Control Center (opened by tapping the Shield / Lock badge in the Omnibar).
Future<void> showSiteShieldSheet(
  BuildContext context,
  BrowserController controller, {
  required void Function(String msg) onToast,
}) async {
  final tab = controller.activeTab;
  if (tab.isStartPage) return;

  await showModalBottomSheet<void>(
    context: context,
    useSafeArea: true,
    backgroundColor: Colors.transparent,
    builder: (ctx) => AnimatedBuilder(
      animation: controller,
      builder: (ctx, _) {
        final p = AurexPalette.of(ctx);
        final cur = controller.activeTab;
        final host = cur.host.isNotEmpty ? cur.host : cur.url;
        final shieldOn = controller.isAdBlockEnabledForHost(cur.host);
        final darkOn = controller.isForceDarkEnabledForHost(cur.host);

        final mq = MediaQuery.of(ctx);
        return Padding(
          padding: const EdgeInsets.fromLTRB(12, 8, 12, 14),
          child: ConstrainedBox(
            constraints: BoxConstraints(maxHeight: mq.size.height * 0.86),
            child: GlassCard(
              radius: AurexRadii.window,
              optical: true,
              opacityOverride: p.dark ? 0.92 : 0.96,
              padding: const EdgeInsets.fromLTRB(16, 12, 16, 16),
              child: SingleChildScrollView(
                child: Column(
                  mainAxisSize: MainAxisSize.min,
                  crossAxisAlignment: CrossAxisAlignment.start,
                  children: [
                Center(
                  child: Container(
                    width: 38,
                    height: 4.5,
                    margin: const EdgeInsets.only(bottom: 12),
                    decoration: BoxDecoration(
                      borderRadius: BorderRadius.circular(999),
                      color: p.textTertiary.withValues(alpha: 0.4),
                    ),
                  ),
                ),
                Row(
                  children: [
                    SiteFaviconAvatar(host: cur.host, title: cur.title, size: 38, radius: 11),
                    const SizedBox(width: 11),
                    Expanded(
                      child: Column(
                        crossAxisAlignment: CrossAxisAlignment.start,
                        children: [
                          Text(
                            host,
                            maxLines: 1,
                            overflow: TextOverflow.ellipsis,
                            style: TextStyle(color: p.textPrimary, fontSize: 16, fontWeight: FontWeight.w800),
                          ),
                          const SizedBox(height: 2),
                          Row(
                            children: [
                              Icon(
                                cur.isSecure ? Icons.lock_rounded : Icons.lock_open_rounded,
                                size: 13,
                                color: cur.isSecure ? p.goodText : p.warnText,
                              ),
                              const SizedBox(width: 4),
                              Text(
                                cur.isSecure
                                    ? 'HTTPS Secure · ${cur.blockedCount} blocked on page'
                                    : 'Unencrypted HTTP · ${cur.blockedCount} blocked',
                                style: TextStyle(
                                  color: cur.isSecure ? p.goodText : p.warnText,
                                  fontSize: 11.8,
                                  fontWeight: FontWeight.w600,
                                ),
                              ),
                            ],
                          ),
                        ],
                      ),
                    ),
                  ],
                ),
                const SizedBox(height: 14),
                GlassCard(
                  radius: 18,
                  padding: EdgeInsets.zero,
                  child: Column(
                    children: [
                      _SiteToggleRow(
                        icon: Icons.shield_rounded,
                        color: shieldOn ? p.good : p.warn,
                        title: 'Aurex Shield for this site',
                        subtitle: shieldOn ? 'Blocking ads & trackers on $host' : 'Whitelisted — ads allowed on $host',
                        value: shieldOn,
                        onChanged: (v) => controller.setSiteAdBlockOverride(cur.host, v),
                      ),
                      Divider(height: 0.6, indent: 54, color: p.separator),
                      _SiteToggleRow(
                        icon: Icons.dark_mode_rounded,
                        color: p.indigo,
                        title: 'Force Dark Mode here',
                        subtitle: darkOn ? 'Smart dark CSS active on $host' : 'Original site colors on $host',
                        value: darkOn,
                        onChanged: (v) => controller.setSiteForceDarkOverride(cur.host, v),
                      ),
                      Divider(height: 0.6, indent: 54, color: p.separator),
                      _SiteToggleRow(
                        icon: Icons.desktop_mac_rounded,
                        color: p.accent,
                        title: 'Desktop Site',
                        subtitle: cur.desktopMode ? 'Requesting desktop layout' : 'Mobile viewport',
                        value: cur.desktopMode,
                        onChanged: (_) => controller.toggleDesktopModeActive(),
                      ),
                      Divider(height: 0.6, indent: 54, color: p.separator),
                      _SiteToggleRow(
                        icon: cur.isMuted ? Icons.volume_off_rounded : Icons.volume_up_rounded,
                        color: cur.isMuted ? p.bad : p.teal,
                        title: 'Mute Tab Audio',
                        subtitle: cur.isMuted ? 'All video/audio muted in this tab' : 'Sound enabled',
                        value: cur.isMuted,
                        onChanged: (_) => controller.toggleMuteActive(),
                      ),
                      Divider(height: 0.6, indent: 54, color: p.separator),
                      _SiteToggleRow(
                        icon: Icons.format_bold_rounded,
                        color: p.purple,
                        title: 'Bionic Reading',
                        subtitle: cur.bionicReading ? 'Fixation bolding active on page' : 'Faster scanning on long articles',
                        value: cur.bionicReading,
                        onChanged: (_) => controller.toggleBionicReadingActive(),
                      ),
                    ],
                  ),
                ),
                const SizedBox(height: 10),
                Row(
                  children: [
                    Expanded(
                      child: TintedGlassButton(
                        label: cur.audioGainPercent > 100 ? 'Audio ${cur.audioGainPercent}%' : 'Audio EQ',
                        icon: Icons.graphic_eq_rounded,
                        color: p.purple,
                        height: 38,
                        onTap: () {
                          Navigator.pop(ctx);
                          showAudioStudioSheet(context, controller, onToast: onToast);
                        },
                      ),
                    ),
                    const SizedBox(width: 8),
                    Expanded(
                      child: TintedGlassButton(
                        label: 'Security Audit',
                        icon: Icons.verified_user_rounded,
                        color: p.good,
                        height: 38,
                        onTap: () {
                          Navigator.pop(ctx);
                          showSecurityAuditSheet(context, controller, onToast: onToast);
                        },
                      ),
                    ),
                  ],
                ),
                const SizedBox(height: 10),
                Text('IN-PAGE VIDEO SPEED & TOOLS', style: TextStyle(color: p.textSecondary, fontSize: 10.5, fontWeight: FontWeight.w700, letterSpacing: 0.5)),
                const SizedBox(height: 6),
                SizedBox(
                  height: 32,
                  child: ListView(
                    scrollDirection: Axis.horizontal,
                    children: [
                      ...[0.75, 1.0, 1.25, 1.5, 2.0, 2.5, 3.0].map((spd) {
                        final sel = (cur.videoSpeed - spd).abs() < 0.05;
                        return Padding(
                          padding: const EdgeInsets.only(right: 6),
                          child: GestureDetector(
                            onTap: () async {
                              final cnt = await controller.setVideoSpeedActive(spd);
                              onToast(cnt > 0 ? 'Video speed set to ${spd}x ✓' : 'Speed ${spd}x queued for videos');
                            },
                            child: Container(
                              padding: const EdgeInsets.symmetric(horizontal: 10),
                              alignment: Alignment.center,
                              decoration: BoxDecoration(
                                borderRadius: BorderRadius.circular(999),
                                color: sel ? p.purple : p.glass.withValues(alpha: 0.65),
                                border: Border.all(color: sel ? Colors.white38 : p.separator),
                              ),
                              child: Text(
                                '${spd}x',
                                style: TextStyle(
                                  color: sel ? Colors.white : p.textPrimary,
                                  fontSize: 11.5,
                                  fontWeight: FontWeight.w700,
                                ),
                              ),
                            ),
                          ),
                        );
                      }),
                      Padding(
                        padding: const EdgeInsets.only(right: 6),
                        child: GestureDetector(
                          onTap: () async {
                            await controller.toggleVideoLoopActive();
                            onToast(controller.activeTab.videoLoop ? 'Video loop ON ✓' : 'Video loop OFF');
                          },
                          child: Container(
                            padding: const EdgeInsets.symmetric(horizontal: 10),
                            alignment: Alignment.center,
                            decoration: BoxDecoration(
                              borderRadius: BorderRadius.circular(999),
                              color: cur.videoLoop ? p.teal : p.glass.withValues(alpha: 0.65),
                              border: Border.all(color: cur.videoLoop ? Colors.white38 : p.separator),
                            ),
                            child: Text('Loop', style: TextStyle(color: cur.videoLoop ? Colors.white : p.textPrimary, fontSize: 11.5, fontWeight: FontWeight.w700)),
                          ),
                        ),
                      ),
                      Padding(
                        padding: const EdgeInsets.only(right: 6),
                        child: GestureDetector(
                          onTap: () async {
                            final ok = await controller.requestVideoPipActive();
                            if (ctx.mounted) Navigator.pop(ctx);
                            onToast(ok ? 'Picture-in-Picture toggled ✓' : 'Play an HTML5 video first for PiP');
                          },
                          child: Container(
                            padding: const EdgeInsets.symmetric(horizontal: 10),
                            alignment: Alignment.center,
                            decoration: BoxDecoration(
                              borderRadius: BorderRadius.circular(999),
                              color: p.glass.withValues(alpha: 0.65),
                              border: Border.all(color: p.separator),
                            ),
                            child: Text('PiP', style: TextStyle(color: p.textPrimary, fontSize: 11.5, fontWeight: FontWeight.w700)),
                          ),
                        ),
                      ),
                      GestureDetector(
                        onTap: () async {
                          if (ctx.mounted) Navigator.pop(ctx);
                          final saved = await controller.captureVideoFrameActive();
                          onToast(saved != null ? 'Video frame saved: $saved ✓' : 'No active video frame found (or DRM protected)');
                        },
                        child: Container(
                          padding: const EdgeInsets.symmetric(horizontal: 10),
                          alignment: Alignment.center,
                          decoration: BoxDecoration(
                            borderRadius: BorderRadius.circular(999),
                            color: p.glass.withValues(alpha: 0.65),
                            border: Border.all(color: p.separator),
                          ),
                          child: Text('Frame PNG', style: TextStyle(color: p.accent, fontSize: 11.5, fontWeight: FontWeight.w700)),
                        ),
                      ),
                    ],
                  ),
                ),
                const SizedBox(height: 10),
                Text('AUTO-REFRESH TAB', style: TextStyle(color: p.textSecondary, fontSize: 10.5, fontWeight: FontWeight.w700, letterSpacing: 0.5)),
                const SizedBox(height: 6),
                SizedBox(
                  height: 32,
                  child: ListView(
                    scrollDirection: Axis.horizontal,
                    children: const [(0, 'Off'), (10, '10s'), (30, '30s'), (60, '1m'), (300, '5m')].map((opt) {
                      final sel = cur.autoRefreshSec == opt.$1;
                      return Padding(
                        padding: const EdgeInsets.only(right: 6),
                        child: GestureDetector(
                          onTap: () {
                            controller.setAutoRefreshActive(opt.$1);
                            onToast(opt.$1 == 0 ? 'Auto-Refresh stopped' : 'Auto-Refreshing every ${opt.$2} ✓');
                          },
                          child: Container(
                            padding: const EdgeInsets.symmetric(horizontal: 12),
                            alignment: Alignment.center,
                            decoration: BoxDecoration(
                              borderRadius: BorderRadius.circular(999),
                              color: sel ? p.good : p.glass.withValues(alpha: 0.65),
                              border: Border.all(color: sel ? Colors.white38 : p.separator),
                            ),
                            child: Text(
                              opt.$2,
                              style: TextStyle(
                                color: sel ? Colors.white : p.textPrimary,
                                fontSize: 11.5,
                                fontWeight: sel ? FontWeight.w700 : FontWeight.w500,
                              ),
                            ),
                          ),
                        ),
                      );
                    }).toList(),
                  ),
                ),
                const SizedBox(height: 10),
                Text('EYE COMFORT & COLOR FILTER', style: TextStyle(color: p.textSecondary, fontSize: 10.5, fontWeight: FontWeight.w700, letterSpacing: 0.5)),
                const SizedBox(height: 6),
                SizedBox(
                  height: 32,
                  child: ListView(
                    scrollDirection: Axis.horizontal,
                    children: PageColorFilter.values.map((flt) {
                      final sel = cur.colorFilter == flt;
                      return Padding(
                        padding: const EdgeInsets.only(right: 6),
                        child: GestureDetector(
                          onTap: () {
                            controller.setPageColorFilterActive(flt);
                            onToast('Color Filter: ${flt.label}');
                          },
                          child: Container(
                            padding: const EdgeInsets.symmetric(horizontal: 11),
                            alignment: Alignment.center,
                            decoration: BoxDecoration(
                              borderRadius: BorderRadius.circular(999),
                              color: sel ? p.indigo : p.glass.withValues(alpha: 0.65),
                              border: Border.all(color: sel ? Colors.white38 : p.separator),
                            ),
                            child: Text(
                              flt.label,
                              style: TextStyle(
                                color: sel ? Colors.white : p.textPrimary,
                                fontSize: 11.5,
                                fontWeight: sel ? FontWeight.w700 : FontWeight.w500,
                              ),
                            ),
                          ),
                        ),
                      );
                    }).toList(),
                  ),
                ),
                const SizedBox(height: 10),
                Text('USER AGENT PROFILE', style: TextStyle(color: p.textSecondary, fontSize: 10.5, fontWeight: FontWeight.w700, letterSpacing: 0.5)),
                const SizedBox(height: 6),
                SizedBox(
                  height: 32,
                  child: ListView(
                    scrollDirection: Axis.horizontal,
                    children: UserAgentProfile.values.map((ua) {
                      final sel = cur.userAgentProfile == ua;
                      return Padding(
                        padding: const EdgeInsets.only(right: 6),
                        child: GestureDetector(
                          onTap: () {
                            controller.setUserAgentProfileActive(ua);
                            onToast('User-Agent: ${ua.label}');
                          },
                          child: Container(
                            padding: const EdgeInsets.symmetric(horizontal: 11),
                            alignment: Alignment.center,
                            decoration: BoxDecoration(
                              borderRadius: BorderRadius.circular(999),
                              color: sel ? p.accent : p.glass.withValues(alpha: 0.65),
                              border: Border.all(color: sel ? Colors.white38 : p.separator),
                            ),
                            child: Text(
                              ua.label,
                              style: TextStyle(
                                color: sel ? Colors.white : p.textPrimary,
                                fontSize: 11.5,
                                fontWeight: sel ? FontWeight.w700 : FontWeight.w500,
                              ),
                            ),
                          ),
                        ),
                      );
                    }).toList(),
                  ),
                ),
                const SizedBox(height: 12),
                Row(
                  children: [
                    Expanded(
                      child: TintedGlassButton(
                        label: 'Clean URL',
                        icon: Icons.copy_rounded,
                        height: 40,
                        onTap: () {
                          final clean = controller.cleanUrlForPrivacy(cur.url);
                          Clipboard.setData(ClipboardData(text: clean));
                          Navigator.pop(ctx);
                          onToast('Clean URL copied ✓');
                        },
                      ),
                    ),
                    const SizedBox(width: 7),
                    Expanded(
                      child: TintedGlassButton(
                        label: 'Read Later',
                        icon: Icons.bookmark_add_rounded,
                        color: p.teal,
                        height: 40,
                        onTap: () async {
                          Navigator.pop(ctx);
                          final item = await controller.saveActiveToReadingList();
                          onToast(item != null ? 'Saved offline to Reading List ✓' : 'Could not extract article');
                        },
                      ),
                    ),
                    const SizedBox(width: 7),
                    GlassIconButton(
                      icon: Icons.translate_rounded,
                      size: 40,
                      iconSize: 18,
                      tooltip: 'Translate Webpage',
                      onTap: () {
                        Navigator.pop(ctx);
                        showTranslateSheet(context, controller, onToast: onToast);
                      },
                    ),
                    const SizedBox(width: 6),
                    GlassIconButton(
                      icon: Icons.qr_code_2_rounded,
                      size: 40,
                      iconSize: 18,
                      tooltip: 'QR Link Handoff',
                      onTap: () {
                        Navigator.pop(ctx);
                        showQrHandoffSheet(context, controller, onToast: onToast);
                      },
                    ),
                    const SizedBox(width: 6),
                    GlassIconButton(
                      icon: Icons.print_rounded,
                      size: 40,
                      iconSize: 18,
                      tooltip: 'Print / Save PDF',
                      onTap: () {
                        Navigator.pop(ctx);
                        controller.printActivePage();
                      },
                    ),
                    const SizedBox(width: 6),
                    GlassIconButton(
                      icon: Icons.download_for_offline_rounded,
                      size: 40,
                      iconSize: 18,
                      tooltip: 'Save Offline HTML',
                      onTap: () async {
                        Navigator.pop(ctx);
                        final saved = await controller.saveOfflineHtmlActive();
                        onToast(saved != null ? 'Saved HTML: $saved ✓' : 'Could not save page');
                      },
                    ),
                  ],
                ),
                const SizedBox(height: 8),
                Row(
                  mainAxisAlignment: MainAxisAlignment.spaceBetween,
                  children: [
                    TextButton.icon(
                      icon: Icon(Icons.cleaning_services_rounded, size: 15, color: p.warnText),
                      label: Text('Clear Site Data', style: TextStyle(color: p.warnText, fontSize: 12, fontWeight: FontWeight.w700)),
                      onPressed: () async {
                        Navigator.pop(ctx);
                        await controller.clearCurrentSiteDataActive();
                        onToast('Cleared cookies & storage for $host ✓');
                      },
                    ),
                    TextButton.icon(
                      icon: Icon(Icons.block_rounded, size: 15, color: p.badText),
                      label: Text('Block Domain', style: TextStyle(color: p.badText, fontSize: 12, fontWeight: FontWeight.w700)),
                      onPressed: () async {
                        Navigator.pop(ctx);
                        await controller.addCustomBlockHost(cur.host);
                        onToast('Added $host to custom blocklist ✓');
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

class _SiteToggleRow extends StatelessWidget {
  final IconData icon;
  final Color color;
  final String title;
  final String subtitle;
  final bool value;
  final ValueChanged<bool> onChanged;

  const _SiteToggleRow({
    required this.icon,
    required this.color,
    required this.title,
    required this.subtitle,
    required this.value,
    required this.onChanged,
  });

  @override
  Widget build(BuildContext context) {
    final p = AurexPalette.of(context);
    return Padding(
      padding: const EdgeInsets.symmetric(horizontal: 12, vertical: 10),
      child: Row(
        children: [
          SquircleIcon(icon: icon, color: color, size: 30),
          const SizedBox(width: 11),
          Expanded(
            child: Column(
              crossAxisAlignment: CrossAxisAlignment.start,
              children: [
                Text(title, style: TextStyle(color: p.textPrimary, fontSize: 14, fontWeight: FontWeight.w600)),
                Text(subtitle, maxLines: 1, overflow: TextOverflow.ellipsis, style: TextStyle(color: p.textSecondary, fontSize: 11.5)),
              ],
            ),
          ),
          const SizedBox(width: 8),
          GlassToggle(value: value, onChanged: onChanged),
        ],
      ),
    );
  }
}
