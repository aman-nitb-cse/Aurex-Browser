import 'package:flutter/material.dart';
import '../core/browser_controller.dart';
import '../core/engines/distraction_engine.dart';
import '../theme/apple_icons.dart';
import '../theme/aurex_components.dart';
import '../theme/aurex_theme.dart';
import '../theme/favicon_avatar.dart';
import '../theme/glass_fx.dart';

/// Single-Row Auto-Hiding Bottom Liquid Glass Distraction Control Pill.
/// - Undo: tap = undo last hidden item, long-press = restore all hidden items on this site.
/// - SelectParent / SelectChild: 44dp outward/inward buttons to expand or shrink selection.
/// - Done: accent pill to exit Hide Distracting Items mode.
class DistractionHud extends StatefulWidget {
  final BrowserController ctrl;
  final DistractionSession session;
  const DistractionHud({super.key, required this.ctrl, required this.session});

  @override
  State<DistractionHud> createState() => _DistractionHudState();
}

class _DistractionHudState extends State<DistractionHud>
    with SingleTickerProviderStateMixin {
  late final AnimationController _enterCtrl = AnimationController(
    vsync: this,
    duration: const Duration(milliseconds: 280),
  );
  late final CurvedAnimation _enterCurve = CurvedAnimation(
    parent: _enterCtrl,
    curve: AurexMotion.easeSpring,
  );

  @override
  void initState() {
    super.initState();
    AurexHaptics.windowOpen();
    _enterCtrl.forward();
  }

  @override
  void dispose() {
    _enterCurve.dispose();
    _enterCtrl.dispose();
    super.dispose();
  }

  @override
  Widget build(BuildContext context) {
    final p = AurexPalette.of(context);
    final accent = widget.session.incognito
        ? const Color(0xFFBF5AF2)
        : widget.ctrl.accentColor;

    return AnimatedBuilder(
      animation: Listenable.merge([widget.ctrl, widget.ctrl.distractions, _enterCurve]),
      builder: (context, _) {
        final session = widget.session;
        final totalHidden = widget.ctrl.distractions
            .countFor(session.host, session.incognito);
        final canUndoOrReset = session.undoStack.isNotEmpty || totalHidden > 0;
        final visible = session.hudVisible;

        return SafeArea(
          top: false,
          child: Align(
            alignment: Alignment.bottomCenter,
            child: Padding(
              padding: const EdgeInsets.fromLTRB(12, 0, 12, 14),
              child: AnimatedSlide(
                duration: const Duration(milliseconds: 220),
                curve: AurexMotion.easeApple,
                offset: visible ? Offset.zero : const Offset(0, 1.45),
                child: AnimatedOpacity(
                  duration: const Duration(milliseconds: 180),
                  opacity: visible ? _enterCurve.value.clamp(0.0, 1.0) : 0.0,
                  child: Transform.scale(
                    scale: 0.90 + 0.10 * _enterCurve.value,
                    alignment: Alignment.bottomCenter,
                    child: IgnorePointer(
                      ignoring: !visible,
                      child: GlassSurface(
                        radius: 28,
                        variant: GlassVariant.liquid,
                        padding: const EdgeInsets.symmetric(horizontal: 7, vertical: 6),
                        child: Row(
                          mainAxisSize: MainAxisSize.min,
                          children: [
                            // Tap = Undo last · Hold = Restore all on this site
                            GestureDetector(
                              onLongPress: totalHidden > 0
                                  ? () {
                                      AurexHaptics.hold();
                                      widget.ctrl.restoreAllHiddenItems(
                                        session.host,
                                        session.incognito,
                                      );
                                    }
                                  : null,
                              child: GlassPillButton(
                                text: session.undoStack.isNotEmpty
                                    ? 'Undo · ${session.undoStack.length}'
                                    : 'Undo',
                                icon: AppleIcons.undo,
                                enabled: canUndoOrReset,
                                onTap: widget.ctrl.undoLastHiddenItem,
                              ),
                            ),
                            const SizedBox(width: 8),
                            // 44dp outward button: move to parent container
                            GlassIconButton(
                              icon: AppleIcons.selectParent,
                              semanticLabel: 'Move to parent container',
                              size: 44,
                              iconSize: 21,
                              tint: session.canExpand ? accent : p.textPrimary,
                              enabled: session.canExpand,
                              onTap: widget.ctrl.expandDistractionSelection,
                            ),
                            const SizedBox(width: 8),
                            // 44dp inward button: move to child element
                            GlassIconButton(
                              icon: AppleIcons.selectChild,
                              semanticLabel: 'Move to child element',
                              size: 44,
                              iconSize: 21,
                              tint: session.canShrink ? accent : p.textPrimary,
                              enabled: session.canShrink,
                              onTap: widget.ctrl.shrinkDistractionSelection,
                            ),
                            const SizedBox(width: 8),
                            GlassPillButton(
                              text: 'Done',
                              icon: AppleIcons.check,
                              accent: true,
                              accentColor: accent,
                              onTap: widget.ctrl.finishDistractionMode,
                            ),
                          ],
                        ),
                      ),
                    ),
                  ),
                ),
              ),
            ),
          ),
        );
      },
    );
  }
}

/// Per-Website Hidden Items Manager Sheet (Revert individual items or whole site).
class HiddenItemsManagerSheet extends StatelessWidget {
  final BrowserController ctrl;
  final String focusHost;
  final bool incognito;

  const HiddenItemsManagerSheet({
    super.key,
    required this.ctrl,
    required this.focusHost,
    required this.incognito,
  });

  @override
  Widget build(BuildContext context) {
    final p = AurexPalette.of(context);
    final accent = incognito ? const Color(0xFFBF5AF2) : ctrl.accentColor;
    final normFocus = DistractionStore.hostKey(focusHost);

    return AnimatedBuilder(
      animation: Listenable.merge([ctrl, ctrl.distractions]),
      builder: (context, _) {
        final List<MapEntry<String, List<HiddenItem>>> sections;
        if (normFocus.isNotEmpty) {
          final list = ctrl.distractions.itemsFor(normFocus, incognito);
          sections = list.isNotEmpty ? [MapEntry(normFocus, list)] : const [];
        } else {
          sections = ctrl.distractions.allPersistentEntries();
        }
        final total = sections.fold<int>(0, (s, e) => s + e.value.length);

        return SafeArea(
          child: Padding(
            padding: const EdgeInsets.fromLTRB(12, 0, 12, 14),
            child: ConstrainedBox(
              constraints: BoxConstraints(
                maxHeight: MediaQuery.sizeOf(context).height * 0.72,
              ),
              child: GlassSurface(
                radius: kSheetRadius,
                variant: GlassVariant.liquid,
                padding: const EdgeInsets.fromLTRB(16, 10, 16, 16),
                child: Column(
                  mainAxisSize: MainAxisSize.min,
                  children: [
                    const SheetHandle(),
                    Row(
                      children: [
                        Container(
                          width: 38,
                          height: 38,
                          decoration: BoxDecoration(
                            shape: BoxShape.circle,
                            color: accent.withAlpha(p.dark ? 44 : 28),
                          ),
                          alignment: Alignment.center,
                          child: AppleIcon(AppleIcons.visibilityOff, size: 19, color: accent),
                        ),
                        const SizedBox(width: 10),
                        Expanded(
                          child: Column(
                            crossAxisAlignment: CrossAxisAlignment.start,
                            children: [
                              Text(
                                normFocus.isNotEmpty
                                    ? 'Hidden on $normFocus'
                                    : 'Hidden Distracting Items',
                                style: TextStyle(
                                  color: p.textPrimary,
                                  fontSize: 15.5,
                                  fontWeight: FontWeight.w700,
                                ),
                                maxLines: 1,
                                overflow: TextOverflow.ellipsis,
                              ),
                              const SizedBox(height: 1),
                              Text(
                                total == 0
                                    ? 'No hidden elements'
                                    : normFocus.isNotEmpty
                                        ? '$total ${total == 1 ? "item" : "items"} hidden'
                                        : '$total ${total == 1 ? "item" : "items"} across ${sections.length} ${sections.length == 1 ? "site" : "sites"}',
                                style: TextStyle(color: p.textSecondary, fontSize: 12),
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
                          onTap: () => Navigator.pop(context),
                        ),
                      ],
                    ),
                    const SizedBox(height: 10),
                    const GlassDivider(),
                    const SizedBox(height: 10),
                    if (sections.isEmpty)
                      Padding(
                        padding: const EdgeInsets.symmetric(vertical: 22, horizontal: 8),
                        child: Column(
                          children: [
                            AppleIcon(AppleIcons.visibility, size: 28, color: p.textTertiary),
                            const SizedBox(height: 8),
                            Text(
                              'Everything is visible',
                              style: TextStyle(
                                color: p.textPrimary,
                                fontSize: 14.5,
                                fontWeight: FontWeight.w600,
                              ),
                            ),
                            const SizedBox(height: 4),
                            Text(
                              'Use Hide distracting items from the menu or site icon to dissolve popups, banners, and clutter.',
                              textAlign: TextAlign.center,
                              style: TextStyle(color: p.textSecondary, fontSize: 12.5, height: 1.38),
                            ),
                          ],
                        ),
                      )
                    else ...[
                      Flexible(
                        child: AurexScrollEdgeWrapper(
                          child: ListView.separated(
                            shrinkWrap: true,
                            physics: const AurexBouncingScrollPhysics(
                                                          ),
                            itemCount: sections.length,
                            separatorBuilder: (_, __) => const SizedBox(height: 10),
                            itemBuilder: (_, sIdx) {
                              final entry = sections[sIdx];
                              final host = entry.key;
                              final items = entry.value;
                              final isIncogHost = incognito && host == normFocus;
                              return GlassSurface(
                                radius: 16,
                                variant: GlassVariant.nested,
                                useBlur: false,
                                padding: const EdgeInsets.symmetric(horizontal: 12, vertical: 8),
                                child: Column(
                                  children: [
                                    Row(
                                      children: [
                                        Expanded(
                                          child: Text(
                                            host,
                                            style: TextStyle(
                                              color: p.textPrimary,
                                              fontSize: 13.5,
                                              fontWeight: FontWeight.w600,
                                            ),
                                            maxLines: 1,
                                            overflow: TextOverflow.ellipsis,
                                          ),
                                        ),
                                        GlowPress(
                                          radius: 99,
                                          onTap: () {
                                            AurexHaptics.tick();
                                            ctrl.restoreAllHiddenItems(host, isIncogHost);
                                          },
                                          child: Padding(
                                            padding: const EdgeInsets.symmetric(horizontal: 8, vertical: 3),
                                            child: Text(
                                              'Restore all',
                                              style: TextStyle(
                                                color: accent,
                                                fontSize: 12,
                                                fontWeight: FontWeight.w600,
                                              ),
                                            ),
                                          ),
                                        ),
                                      ],
                                    ),
                                    const SizedBox(height: 6),
                                    for (var i = 0; i < items.length; i++) ...[
                                      if (i > 0) const GlassDivider(),
                                      Padding(
                                        padding: const EdgeInsets.symmetric(vertical: 4),
                                        child: Row(
                                          children: [
                                            Expanded(
                                              child: Column(
                                                crossAxisAlignment: CrossAxisAlignment.start,
                                                children: [
                                                  Text(
                                                    items[i].label,
                                                    style: TextStyle(
                                                      color: p.textPrimary,
                                                      fontSize: 13,
                                                      fontWeight: FontWeight.w500,
                                                    ),
                                                    maxLines: 1,
                                                    overflow: TextOverflow.ellipsis,
                                                  ),
                                                  Text(
                                                    items[i].selector,
                                                    style: TextStyle(
                                                      color: p.textTertiary,
                                                      fontSize: 10.5,
                                                    ),
                                                    maxLines: 1,
                                                    overflow: TextOverflow.ellipsis,
                                                  ),
                                                ],
                                              ),
                                            ),
                                            const SizedBox(width: 8),
                                            GlassIconButton(
                                              icon: AppleIcons.visibility,
                                              semanticLabel: 'Restore item',
                                              size: 30,
                                              iconSize: 15,
                                              filled: false,
                                              onTap: () {
                                                AurexHaptics.tick();
                                                ctrl.revertHiddenItem(host, items[i].selector, isIncogHost);
                                              },
                                            ),
                                          ],
                                        ),
                                      ),
                                    ],
                                  ],
                                ),
                              );
                            },
                          ),
                        ),
                      ),
                      const SizedBox(height: 12),
                      Row(
                        children: [
                          if (normFocus.isNotEmpty) ...[
                            Expanded(
                              child: GlassPillButton(
                                text: 'Hide more',
                                icon: AppleIcons.visibilityOff,
                                accent: true,
                                accentColor: accent,
                                onTap: () {
                                  Navigator.pop(context);
                                  ctrl.startDistractionMode(ctrl.focusedTab);
                                },
                              ),
                            ),
                            const SizedBox(width: 8),
                            GlassPillButton(
                              text: 'Show All',
                              icon: AppleIcons.visibility,
                              onTap: () {
                                ctrl.restoreAllHiddenItems(normFocus, incognito);
                                Navigator.pop(context);
                              },
                            ),
                          ] else
                            Expanded(
                              child: GlassPillButton(
                                text: 'Restore all sites',
                                icon: AppleIcons.visibility,
                                onTap: () {
                                  ctrl.clearAllHiddenItems();
                                  Navigator.pop(context);
                                },
                              ),
                            ),
                        ],
                      ),
                    ],
                  ],
                ),
              ),
            ),
          ),
        );
      },
    );
  }
}

/// Settings sub-screen under Privacy: Hidden Distracting Items across all websites.
class HiddenDistractingItemsSettingsScreen extends StatefulWidget {
  final BrowserController ctrl;
  const HiddenDistractingItemsSettingsScreen({super.key, required this.ctrl});

  @override
  State<HiddenDistractingItemsSettingsScreen> createState() =>
      _HiddenDistractingItemsSettingsScreenState();
}

class _HiddenDistractingItemsSettingsScreenState
    extends State<HiddenDistractingItemsSettingsScreen> {
  String? _expandedHost;

  @override
  Widget build(BuildContext context) {
    final p = AurexPalette.of(context);
    final accent = widget.ctrl.accentColor;

    return AnimatedBuilder(
      animation: Listenable.merge([widget.ctrl, widget.ctrl.distractions]),
      builder: (context, _) {
        final entries = widget.ctrl.distractions.allPersistentEntries();
        final totalItems = entries.fold<int>(0, (s, e) => s + e.value.length);

        final topPad = AurexGlassScaffold.scrollTopPadding(context);
        final botPad = MediaQuery.paddingOf(context).bottom + 36;
        return AurexGlassScaffold(
          title: 'Hidden distracting items',
          onClose: () => Navigator.pop(context),
          dark: p.dark,
          pureOled: widget.ctrl.pureOled,
          wallpaperId: widget.ctrl.wallpaperId,
          body: AurexScrollEdgeWrapper(
            child: ListView(
              cacheExtent: 640,
              physics: const AurexBouncingScrollPhysics(parent: AlwaysScrollableScrollPhysics()),
              padding: EdgeInsets.fromLTRB(14, topPad, 14, botPad),
              children: [
                          if (entries.isEmpty)
                            GlassSurface(
                              radius: kCardRadius,
                              variant: GlassVariant.grouped,
                              useBlur: false,
                              padding: const EdgeInsets.symmetric(horizontal: 18, vertical: 28),
                              child: Column(
                                children: [
                                  Container(
                                    width: 48,
                                    height: 48,
                                    decoration: BoxDecoration(
                                      shape: BoxShape.circle,
                                      color: accent.withAlpha(p.dark ? 42 : 26),
                                    ),
                                    alignment: Alignment.center,
                                    child: AppleIcon(AppleIcons.visibilityOff, size: 22, color: accent),
                                  ),
                                  const SizedBox(height: 10),
                                  Text(
                                    'No hidden items',
                                    style: TextStyle(
                                      color: p.textPrimary,
                                      fontSize: 15.5,
                                      fontWeight: FontWeight.w600,
                                    ),
                                  ),
                                  const SizedBox(height: 5),
                                  Text(
                                    'Open the menu on any website and tap Hide distracting items to remove banners, popups, or clutter.',
                                    textAlign: TextAlign.center,
                                    style: TextStyle(
                                      color: p.textSecondary,
                                      fontSize: 12.5,
                                      height: 1.4,
                                    ),
                                  ),
                                ],
                              ),
                            )
                          else ...[
                            SettingsGroup(
                              header: 'WEBSITES (${entries.length})',
                              headerTrailing: Text(
                                '$totalItems ${totalItems == 1 ? "item" : "items"} hidden',
                                style: TextStyle(
                                  color: p.textTertiary,
                                  fontSize: 11.5,
                                  fontWeight: FontWeight.w500,
                                ),
                              ),
                              children: [
                                for (var idx = 0; idx < entries.length; idx++) ...[
                                  if (idx > 0) const GlassDivider(indent: 52),
                                  _SiteHiddenRow(
                                    ctrl: widget.ctrl,
                                    host: entries[idx].key,
                                    items: entries[idx].value,
                                    expanded: _expandedHost == entries[idx].key,
                                    accent: accent,
                                    onToggleExpand: () {
                                      setState(() {
                                        _expandedHost = _expandedHost == entries[idx].key
                                            ? null
                                            : entries[idx].key;
                                      });
                                    },
                                    onResetHost: () {
                                      if (_expandedHost == entries[idx].key) {
                                        setState(() => _expandedHost = null);
                                      }
                                      widget.ctrl.restoreAllHiddenItems(entries[idx].key, false);
                                    },
                                    onOpenSite: () {
                                      widget.ctrl.openNewTab(url: 'https://${entries[idx].key}', select: true);
                                      Navigator.of(context).popUntil((r) => r.isFirst);
                                    },
                                  ),
                                ],
                              ],
                            ),
                            const SizedBox(height: 14),
                            SettingsGroup(
                              children: [
                                SettingsRow(
                                  icon: AppleIcons.refresh,
                                  iconColor: p.badText,
                                  title: 'Reset all websites',
                                  value: '$totalItems hidden',
                                  destructive: true,
                                  onTap: () async {
                                    final ok = await showGlassConfirmDialog(
                                      context,
                                      title: 'Reset all hidden items?',
                                      message:
                                          'Restore all $totalItems hidden ${totalItems == 1 ? "item" : "items"} across ${entries.length} ${entries.length == 1 ? "website" : "websites"}?',
                                      confirmLabel: 'Reset all',
                                      cancelLabel: widget.ctrl.t('Cancel'),
                                      destructive: true,
                                    );
                                    if (ok) {
                                      setState(() => _expandedHost = null);
                                      widget.ctrl.clearAllHiddenItems();
                                    }
                                  },
                                ),
                              ],
                            ),
                            const SizedBox(height: 10),
                            Padding(
                              padding: const EdgeInsets.symmetric(horizontal: 10),
                              child: Text(
                                'Tap a website to restore individual items. Hidden items in Private tabs clear automatically when closed.',
                                style: TextStyle(color: p.textTertiary, fontSize: 12, height: 1.38),
                              ),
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

class _SiteHiddenRow extends StatelessWidget {
  final BrowserController ctrl;
  final String host;
  final List<HiddenItem> items;
  final bool expanded;
  final Color accent;
  final VoidCallback onToggleExpand;
  final VoidCallback onResetHost;
  final VoidCallback onOpenSite;

  const _SiteHiddenRow({
    required this.ctrl,
    required this.host,
    required this.items,
    required this.expanded,
    required this.accent,
    required this.onToggleExpand,
    required this.onResetHost,
    required this.onOpenSite,
  });

  @override
  Widget build(BuildContext context) {
    final p = AurexPalette.of(context);
    return Padding(
      padding: const EdgeInsets.symmetric(horizontal: 12, vertical: 6),
      child: Column(
        children: [
          GlowPress(
            radius: 12,
            onTap: () {
              AurexHaptics.tick();
              onToggleExpand();
            },
            child: Padding(
              padding: const EdgeInsets.symmetric(vertical: 4),
              child: Row(
                children: [
                  SiteBadge(host: host, size: 30, letter: host),
                  const SizedBox(width: 10),
                  Expanded(
                    child: Column(
                      crossAxisAlignment: CrossAxisAlignment.start,
                      children: [
                        Text(
                          host,
                          style: TextStyle(
                            color: p.textPrimary,
                            fontSize: 14,
                            fontWeight: FontWeight.w600,
                          ),
                          maxLines: 1,
                          overflow: TextOverflow.ellipsis,
                        ),
                        Text(
                          '${items.length} ${items.length == 1 ? "item" : "items"} hidden',
                          style: TextStyle(color: p.textSecondary, fontSize: 11.5),
                        ),
                      ],
                    ),
                  ),
                  const SizedBox(width: 8),
                  GlowPress(
                    radius: 99,
                    onTap: () {
                      AurexHaptics.tick();
                      onResetHost();
                    },
                    child: Container(
                      padding: const EdgeInsets.symmetric(horizontal: 11, vertical: 6),
                      decoration: BoxDecoration(
                        borderRadius: BorderRadius.circular(99),
                        color: accent.withAlpha(p.dark ? 36 : 24),
                      ),
                      child: Row(
                        mainAxisSize: MainAxisSize.min,
                        children: [
                          AppleIcon(AppleIcons.refresh, size: 13, color: accent),
                          const SizedBox(width: 4),
                          Text(
                            'Reset',
                            style: TextStyle(
                              color: accent,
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
          ),
          AnimatedCrossFade(
            duration: const Duration(milliseconds: 200),
            sizeCurve: AurexMotion.easeApple,
            crossFadeState:
                expanded ? CrossFadeState.showSecond : CrossFadeState.showFirst,
            firstChild: const SizedBox.shrink(),
            secondChild: Padding(
              padding: const EdgeInsets.only(left: 40, top: 6, bottom: 4),
              child: GlassSurface(
                radius: 12,
                variant: GlassVariant.nested,
                useBlur: false,
                padding: const EdgeInsets.symmetric(horizontal: 10, vertical: 6),
                child: Column(
                  children: [
                    for (var i = 0; i < items.length; i++) ...[
                      if (i > 0) const GlassDivider(),
                      Padding(
                        padding: const EdgeInsets.symmetric(vertical: 2),
                        child: Row(
                          children: [
                            Expanded(
                              child: Text(
                                items[i].label,
                                style: TextStyle(color: p.textSecondary, fontSize: 12.5),
                                maxLines: 1,
                                overflow: TextOverflow.ellipsis,
                              ),
                            ),
                            GlassIconButton(
                              icon: AppleIcons.visibility,
                              semanticLabel: 'Restore item',
                              size: 28,
                              iconSize: 14,
                              filled: false,
                              onTap: () {
                                AurexHaptics.tick();
                                ctrl.revertHiddenItem(host, items[i].selector, false);
                              },
                            ),
                          ],
                        ),
                      ),
                    ],
                    const GlassDivider(),
                    GlowPress(
                      radius: 8,
                      onTap: () {
                        AurexHaptics.tick();
                        onOpenSite();
                      },
                      child: Padding(
                        padding: const EdgeInsets.symmetric(vertical: 5),
                        child: Row(
                          children: [
                            AppleIcon(AppleIcons.openInBrowser, size: 13, color: accent),
                            const SizedBox(width: 5),
                            Expanded(
                              child: Text(
                                'Open $host',
                                style: TextStyle(
                                  color: accent,
                                  fontSize: 12,
                                  fontWeight: FontWeight.w600,
                                ),
                                maxLines: 1,
                                overflow: TextOverflow.ellipsis,
                              ),
                            ),
                          ],
                        ),
                      ),
                    ),
                  ],
                ),
              ),
            ),
          ),
        ],
      ),
    );
  }
}
