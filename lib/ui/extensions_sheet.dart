import 'dart:math' as math;
import 'package:flutter/material.dart';
import 'package:flutter/services.dart';
import 'package:liquid_glass_widgets/liquid_glass_widgets.dart' as lgw;
import '../core/browser_controller.dart';
import '../core/browser_models.dart';
import '../core/engines/extension_engine.dart';
import '../core/native_bridge.dart';
import '../theme/apple_icons.dart';
import '../theme/aurex_components.dart';
import '../theme/aurex_theme.dart';
import '../theme/glass_fx.dart';
import 'extension_popup_sheet.dart';

/// Shows the Apple iOS 27 Liquid Glass Extensions Manager sheet.
Future<void> showExtensionsSheet({
  required BuildContext context,
  required BrowserController ctrl,
  required BrowserTab tab,
}) async {
  final selected = await showAurexModalSheet<BrowserExtension>(
    context: context,
    builder: (_) => ExtensionsSheet(ctrl: ctrl, tab: tab),
  );
  if (selected != null && context.mounted) {
    await showExtensionPopupSheet(
      context: context,
      ctrl: ctrl,
      tab: tab,
      extension: selected,
      onManageTap: () {
        if (context.mounted) {
          showExtensionsSheet(context: context, ctrl: ctrl, tab: tab);
        }
      },
    );
  }
}

/// Opens a specific extension's settings sheet directly (e.g. from long-press / hold).
Future<void> showExtensionDetailsSheet({
  required BuildContext context,
  required BrowserController ctrl,
  required BrowserTab tab,
  required BrowserExtension extension,
}) async {
  final action = await showAurexModalSheet<String>(
    context: context,
    builder: (detailsCtx) => _ExtensionDetailsSheet(
      ctrl: ctrl,
      tab: tab,
      extId: extension.id,
      onOpenPopup: () => Navigator.pop(detailsCtx, 'popup'),
      onOpenTab: (url) => Navigator.pop(detailsCtx, 'tab:$url'),
    ),
  );
  if (!context.mounted || action == null) return;
  if (action == 'popup') {
    await showExtensionPopupSheet(
      context: context,
      ctrl: ctrl,
      tab: tab,
      extension: extension,
      onManageTap: () {
        if (context.mounted) {
          showExtensionsSheet(context: context, ctrl: ctrl, tab: tab);
        }
      },
    );
  } else if (action.startsWith('tab:')) {
    ctrl.openNewTab(url: action.substring(4), incognito: tab.incognito);
  }
}

class ExtensionsSheet extends StatefulWidget {
  final BrowserController ctrl;
  final BrowserTab tab;
  const ExtensionsSheet({super.key, required this.ctrl, required this.tab});

  @override
  State<ExtensionsSheet> createState() => _ExtensionsSheetState();
}

class _ExtensionsSheetState extends State<ExtensionsSheet> {
  final TextEditingController _storeCtrl = TextEditingController();
  final TextEditingController _searchCtrl = TextEditingController();
  bool _showInstallPanel = false;
  String? _statusError;
  String _query = '';
  int _filterIdx = 0; // 0: All, 1: Active, 2: Pinned, 3: Scripts

  static const _filterLabels = ['All', 'Active', 'Pinned', 'Scripts'];

  @override
  void initState() {
    super.initState();
    if (!widget.ctrl.extensions.isLoaded) {
      widget.ctrl.extensions.load();
    }
  }

  @override
  void dispose() {
    _storeCtrl.dispose();
    _searchCtrl.dispose();
    super.dispose();
  }

  Future<void> _installFromStore() async {
    final raw = _storeCtrl.text.trim();
    if (raw.isEmpty) {
      setState(() => _statusError = 'Paste a Store URL or Extension ID');
      return;
    }
    setState(() => _statusError = null);
    AurexHaptics.tick();
    final res = await widget.ctrl.extensions.installFromStore(raw);
    if (!mounted) return;
    if (res['ok'] == true) {
      final name = (res['extension']?['name'] ?? 'Extension').toString();
      _storeCtrl.clear();
      setState(() => _showInstallPanel = false);
      AurexHaptics.success();
      widget.ctrl.notify('Installed $name');
    } else {
      setState(() => _statusError = (res['error'] ?? 'Install failed').toString());
    }
  }

  Future<void> _pickFile() async {
    setState(() => _statusError = null);
    AurexHaptics.tick();
    final res = await widget.ctrl.extensions.pickAndInstallFile();
    if (!mounted) return;
    if (res['ok'] == true) {
      final name = (res['extension']?['name'] ?? 'Extension').toString();
      setState(() => _showInstallPanel = false);
      AurexHaptics.success();
      widget.ctrl.notify('Installed $name');
    } else {
      final err = (res['error'] ?? '').toString();
      if (err.isNotEmpty && err != 'Cancelled') {
        setState(() => _statusError = err);
      }
    }
  }

  void _openChromeWebStore() {
    AurexHaptics.tick();
    Navigator.pop(context);
    widget.ctrl.openNewTab(
      url: 'https://chromewebstore.google.com/',
      incognito: widget.tab.incognito,
    );
  }

  Future<void> _updateAll() async {
    AurexHaptics.tick();
    final res = await widget.ctrl.extensions.updateAllStoreExtensions();
    if (!mounted) return;
    final updated = (res['updated'] as num?)?.toInt() ?? 0;
    final checked = (res['checked'] as num?)?.toInt() ?? 0;
    if (checked == 0) {
      widget.ctrl.notify('No store extensions to update');
    } else {
      widget.ctrl.notify('Updated $updated of $checked');
    }
  }

  void _openPopup(BrowserExtension ext) {
    Navigator.pop(context, ext);
  }

  Future<void> _openDetails(BrowserExtension ext) async {
    AurexHaptics.tick();
    final action = await showAurexModalSheet<String>(
      context: context,
      builder: (detailsCtx) => _ExtensionDetailsSheet(
        ctrl: widget.ctrl,
        tab: widget.tab,
        extId: ext.id,
        onOpenPopup: () => Navigator.pop(detailsCtx, 'popup'),
        onOpenTab: (url) => Navigator.pop(detailsCtx, 'tab:$url'),
      ),
    );
    if (!mounted || action == null) return;
    if (action == 'popup') {
      _openPopup(ext);
    } else if (action.startsWith('tab:')) {
      final url = action.substring(4);
      Navigator.pop(context);
      widget.ctrl.openNewTab(url: url, incognito: widget.tab.incognito);
    }
  }

  List<BrowserExtension> _applyFilters(List<BrowserExtension> all) {
    final q = _query.trim().toLowerCase();
    return all.where((e) {
      if (_filterIdx == 1 && !e.enabled) return false;
      if (_filterIdx == 2 && !e.pinned) return false;
      if (_filterIdx == 3 && e.kind != 'userscript') return false;
      if (q.isNotEmpty) {
        final hay = '${e.name} ${e.id}'.toLowerCase();
        if (!hay.contains(q)) return false;
      }
      return true;
    }).toList(growable: false);
  }

  @override
  Widget build(BuildContext context) {
    final p = AurexPalette.of(context);
    final accent = widget.tab.incognito ? const Color(0xFFBF5AF2) : widget.ctrl.accentColor;
    final rawHost = hostOfUrl(widget.tab.url).replaceFirst('www.', '');
    final host = rawHost == 'aurex-ext.local' ? '' : rawHost;
    final maxH = MediaQuery.sizeOf(context).height * 0.82;

    return AnimatedBuilder(
      animation: widget.ctrl.extensions,
      builder: (context, _) {
        final exts = widget.ctrl.extensions;
        final all = exts.items;
        final activeOnSite = exts.matchingForUrl(widget.tab.url);
        final activeIds = activeOnSite.map((e) => e.id).toSet();
        final filtered = _applyFilters(all).toList(growable: false)
          ..sort((a, b) {
            if (a.pinned != b.pinned) return a.pinned ? -1 : 1;
            final aAct = activeIds.contains(a.id);
            final bAct = activeIds.contains(b.id);
            if (aAct != bAct) return aAct ? -1 : 1;
            if (a.enabled != b.enabled) return a.enabled ? -1 : 1;
            return a.name.toLowerCase().compareTo(b.name.toLowerCase());
          });
        final enabledCount = exts.enabledItems.length;
        final hasStoreExts = all.any((e) => RegExp(r'^[a-p]{32}$').hasMatch(e.id));

        final headerSubtitle = all.isEmpty
            ? 'Chrome Web Store · CRX · ZIP'
            : (host.isNotEmpty && activeOnSite.isNotEmpty)
                ? '$enabledCount on · ${activeOnSite.length} active'
                : '$enabledCount of ${all.length} on';

        return AurexKeyboardAvoid(
          extraBottom: 12 + MediaQuery.paddingOf(context).bottom,
          child: Padding(
            padding: const EdgeInsets.symmetric(horizontal: 12),
            child: ConstrainedBox(
              constraints: BoxConstraints(maxHeight: maxH),
              child: lgw.GlassBackdropGroup(
                child: GlassSurface(
                  radius: kSheetRadius,
                  variant: GlassVariant.liquid,
                  padding: EdgeInsets.zero,
                  child: AurexSheetScrollOverlay(
                    topRadius: kSheetRadius,
                    headerPadding: const EdgeInsets.fromLTRB(16, 8, 16, 10),
                    header: Column(
                      mainAxisSize: MainAxisSize.min,
                      children: [
                        const SheetHandle(),
                        Row(
                          children: [
                            SettingsSquircle(
                              icon: AppleIcons.extension,
                              color: accent,
                              size: 34,
                            ),
                            const SizedBox(width: 11),
                            Expanded(
                              child: Column(
                                crossAxisAlignment: CrossAxisAlignment.start,
                                children: [
                                  Text(
                                    'Extensions',
                                    style: TextStyle(
                                      color: p.textPrimary,
                                      fontSize: 17.5,
                                      fontWeight: FontWeight.w700,
                                      letterSpacing: -0.35,
                                    ),
                                  ),
                                  const SizedBox(height: 1),
                                  Text(
                                    headerSubtitle,
                                    style: TextStyle(
                                      color: p.textSecondary,
                                      fontSize: 12.0,
                                      fontWeight: FontWeight.w500,
                                    ),
                                    maxLines: 1,
                                    overflow: TextOverflow.ellipsis,
                                  ),
                                ],
                              ),
                            ),
                            GlowPress(
                              radius: 99,
                              onTap: () {
                                AurexHaptics.tick();
                                setState(() {
                                  _showInstallPanel = !_showInstallPanel;
                                  _statusError = null;
                                });
                              },
                              child: Container(
                                padding: const EdgeInsets.symmetric(horizontal: 11, vertical: 6),
                                decoration: BoxDecoration(
                                  color: accent.withAlpha(p.dark ? 44 : 24),
                                  borderRadius: BorderRadius.circular(99),
                                  border: Border.all(
                                    color: accent.withAlpha(p.dark ? 78 : 50),
                                    width: 0.7,
                                  ),
                                ),
                                child: Row(
                                  mainAxisSize: MainAxisSize.min,
                                  children: [
                                    AppleIcon(
                                      _showInstallPanel ? AppleIcons.close : AppleIcons.add,
                                      size: 13,
                                      color: accent,
                                    ),
                                    const SizedBox(width: 4),
                                    Text(
                                      _showInstallPanel ? 'Done' : 'Add',
                                      style: TextStyle(
                                        color: accent,
                                        fontSize: 12.2,
                                        fontWeight: FontWeight.w700,
                                      ),
                                    ),
                                  ],
                                ),
                              ),
                            ),
                            const SizedBox(width: 4),
                            GlassIconButton(
                              icon: AppleIcons.close,
                              semanticLabel: 'Close',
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
                        shrinkWrap: true,
                        cacheExtent: 640,
                        physics: const AurexBouncingScrollPhysics(),
                        padding: const EdgeInsets.fromLTRB(16, 80, 16, 20),
                        children: [
                          // Compact Install Panel (auto-open when empty)
                          RepaintBoundary(
                            child: ClipRect(
                              child: AnimatedSize(
                                duration: AurexMotion.standard,
                                curve: AurexMotion.easeApple,
                                child: (_showInstallPanel || all.isEmpty)
                                    ? Padding(
                                        padding: const EdgeInsets.only(bottom: 14),
                                        child: _buildInstallSection(p, accent, exts.isInstalling),
                                      )
                                    : const SizedBox.shrink(),
                              ),
                            ),
                          ),

                          if (all.isNotEmpty) ...[
                            if (all.length >= 4) ...[
                              GlassSurface(
                                radius: 13,
                                variant: GlassVariant.nested,
                                useBlur: false,
                                padding: const EdgeInsets.symmetric(horizontal: 10, vertical: 1),
                                child: TextField(
                                  controller: _searchCtrl,
                                  onChanged: (v) => setState(() => _query = v),
                                  style: TextStyle(color: p.textPrimary, fontSize: 13.5),
                                  decoration: InputDecoration(
                                    prefixIcon: Padding(
                                      padding: const EdgeInsets.only(right: 6),
                                      child: AppleIcon(AppleIcons.search, size: 16, color: p.textTertiary),
                                    ),
                                    prefixIconConstraints: const BoxConstraints(minWidth: 26, minHeight: 26),
                                    suffixIcon: _query.isNotEmpty
                                        ? GestureDetector(
                                            onTap: () {
                                              _searchCtrl.clear();
                                              setState(() => _query = '');
                                            },
                                            child: AppleIcon(AppleIcons.close, size: 14.5, color: p.textTertiary),
                                          )
                                        : null,
                                    hintText: 'Search...',
                                    hintStyle: TextStyle(color: p.textTertiary, fontSize: 13.5),
                                    isDense: true,
                                    contentPadding: const EdgeInsets.symmetric(vertical: 9),
                                    border: InputBorder.none,
                                  ),
                                ),
                              ),
                              const SizedBox(height: 9),
                              GlassSegmented(
                                options: _filterLabels,
                                selected: _filterIdx,
                                onSelect: (idx) => setState(() => _filterIdx = idx),
                                accent: accent,
                                height: 34,
                                fontSize: 12.2,
                                compact: true,
                              ),
                              const SizedBox(height: 12),
                            ],
                            SettingsGroup(
                              header: 'Installed (${filtered.length})',
                              headerTrailing: hasStoreExts
                                  ? AurexSectionActionPill(
                                      label: exts.isInstalling ? 'Updating...' : 'Update',
                                      showChevron: false,
                                      accent: accent,
                                      onTap: exts.isInstalling ? () {} : _updateAll,
                                    )
                                  : null,
                              nested: true,
                              dividerIndent: 62,
                              children: filtered.isEmpty
                                  ? [
                                      Padding(
                                        padding: const EdgeInsets.symmetric(horizontal: 16, vertical: 20),
                                        child: Center(
                                          child: Text(
                                            'No matches',
                                            style: TextStyle(color: p.textSecondary, fontSize: 13.2),
                                          ),
                                        ),
                                      ),
                                    ]
                                  : [
                                      for (final ext in filtered)
                                        _buildExtensionListItem(
                                          p,
                                          accent,
                                          ext,
                                          host,
                                          highlightActive: host.isNotEmpty && activeIds.contains(ext.id),
                                        ),
                                    ],
                            ),
                          ],

                          if (all.isEmpty)
                            const Padding(
                              padding: EdgeInsets.only(top: 8, bottom: 6),
                              child: AurexEmptyState(
                                icon: AppleIcons.extension,
                                title: 'No Extensions',
                                subtitle: 'Browse Chrome Web Store or import a file above.',
                              ),
                            ),
                        ],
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

  Widget _buildInstallSection(AurexPalette p, Color accent, bool busy) {
    final tileBg = p.dark ? const Color(0x16FFFFFF) : const Color(0x0B000000);
    final tileBorder = p.dark ? const Color(0x1EFFFFFF) : const Color(0x12000000);

    return GlassSurface(
      radius: 20,
      variant: GlassVariant.nested,
      useBlur: false,
      padding: const EdgeInsets.all(12),
      child: Column(
        crossAxisAlignment: CrossAxisAlignment.stretch,
        children: [
          Row(
            children: [
              Expanded(
                flex: 6,
                child: GlowPress(
                  radius: 13,
                  onTap: busy ? null : _openChromeWebStore,
                  child: Container(
                    padding: const EdgeInsets.symmetric(horizontal: 10, vertical: 10),
                    decoration: BoxDecoration(
                      color: tileBg,
                      borderRadius: BorderRadius.circular(13),
                      border: Border.all(color: tileBorder, width: 0.7),
                    ),
                    child: Row(
                      mainAxisAlignment: MainAxisAlignment.center,
                      children: [
                        const _ChromeLogo(size: 18),
                        const SizedBox(width: 7),
                        Flexible(
                          child: Text(
                            'Chrome Web Store',
                            maxLines: 1,
                            overflow: TextOverflow.ellipsis,
                            style: TextStyle(
                              color: p.textPrimary,
                              fontSize: 12.8,
                              fontWeight: FontWeight.w600,
                              letterSpacing: -0.2,
                            ),
                          ),
                        ),
                      ],
                    ),
                  ),
                ),
              ),
              const SizedBox(width: 8),
              Expanded(
                flex: 4,
                child: GlowPress(
                  radius: 13,
                  onTap: busy ? null : _pickFile,
                  child: Container(
                    padding: const EdgeInsets.symmetric(horizontal: 10, vertical: 10),
                    decoration: BoxDecoration(
                      color: tileBg,
                      borderRadius: BorderRadius.circular(13),
                      border: Border.all(color: tileBorder, width: 0.7),
                    ),
                    child: Row(
                      mainAxisAlignment: MainAxisAlignment.center,
                      children: [
                        if (busy)
                          SizedBox(
                            width: 14,
                            height: 14,
                            child: CircularProgressIndicator(strokeWidth: 2, color: accent),
                          )
                        else
                          const AppleIcon(AppleIcons.folderZip, size: 16, color: Color(0xFF5E5CE6)),
                        const SizedBox(width: 6),
                        Flexible(
                          child: Text(
                            busy ? 'Installing...' : 'Import',
                            maxLines: 1,
                            overflow: TextOverflow.ellipsis,
                            style: TextStyle(
                              color: p.textPrimary,
                              fontSize: 12.8,
                              fontWeight: FontWeight.w600,
                              letterSpacing: -0.2,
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
          const SizedBox(height: 9),
          Row(
            children: [
              Expanded(
                child: Container(
                  decoration: BoxDecoration(
                    color: tileBg,
                    borderRadius: BorderRadius.circular(12),
                  ),
                  padding: const EdgeInsets.symmetric(horizontal: 11),
                  child: TextField(
                    controller: _storeCtrl,
                    enabled: !busy,
                    style: TextStyle(color: p.textPrimary, fontSize: 13),
                    decoration: InputDecoration(
                      hintText: 'Store URL or Extension ID',
                      hintStyle: TextStyle(color: p.textTertiary, fontSize: 12.8),
                      isDense: true,
                      contentPadding: const EdgeInsets.symmetric(vertical: 9.5),
                      border: InputBorder.none,
                    ),
                    onSubmitted: (_) => _installFromStore(),
                  ),
                ),
              ),
              const SizedBox(width: 8),
              GlassPillButton(
                text: busy ? '...' : 'Get',
                accent: true,
                accentColor: accent,
                enabled: !busy,
                padding: const EdgeInsets.symmetric(horizontal: 14, vertical: 8.5),
                onTap: _installFromStore,
              ),
            ],
          ),
          if (_statusError != null) ...[
            const SizedBox(height: 7),
            Text(
              _statusError!,
              style: TextStyle(color: p.badText, fontSize: 11.8, fontWeight: FontWeight.w600),
            ),
          ],
        ],
      ),
    );
  }

  Widget _buildExtensionListItem(
    AurexPalette p,
    Color accent,
    BrowserExtension ext,
    String host, {
    bool highlightActive = false,
  }) {
    final isPausedHere = host.isNotEmpty && ext.isPausedOnHost(host);
    final isActiveHere = ext.enabled && highlightActive && !isPausedHere;

    final String statusLabel;
    final Color statusColor;
    if (!ext.enabled) {
      statusLabel = 'Off';
      statusColor = p.textTertiary;
    } else if (isPausedHere) {
      statusLabel = 'Paused';
      statusColor = p.warnText;
    } else if (isActiveHere) {
      statusLabel = 'Active';
      statusColor = p.goodText;
    } else {
      statusLabel = 'v${ext.version}';
      statusColor = p.textSecondary.withValues(alpha: p.dark ? 0.72 : 0.78);
    }

    return RepaintBoundary(
      child: Padding(
        padding: const EdgeInsets.fromLTRB(12, 4, 12, 4),
        child: Row(
          children: [
            Expanded(
              child: GlowPress(
                radius: 14,
                scaleOnPress: false,
                haptic: true,
                onTap: () {
                  if (ext.hasPopup) {
                    _openPopup(ext);
                  } else {
                    _openDetails(ext);
                  }
                },
                onLongPress: () => _openDetails(ext),
                child: Padding(
                  padding: const EdgeInsets.symmetric(horizontal: 2, vertical: 6),
                  child: Row(
                    children: [
                      Stack(
                        clipBehavior: Clip.none,
                        children: [
                          ExtensionSquircleIcon(ext: ext, size: 38, accent: accent),
                          if (isActiveHere || (ext.enabled && isPausedHere))
                            Positioned(
                              right: -2,
                              bottom: -2,
                              child: Container(
                                width: 10,
                                height: 10,
                                decoration: BoxDecoration(
                                  color: isPausedHere ? p.warnText : p.goodText,
                                  shape: BoxShape.circle,
                                  border: Border.all(
                                    color: p.dark ? const Color(0xFF1C1C1E) : Colors.white,
                                    width: 1.6,
                                  ),
                                ),
                              ),
                            ),
                        ],
                      ),
                      const SizedBox(width: 12),
                      Expanded(
                        child: Column(
                          crossAxisAlignment: CrossAxisAlignment.start,
                          mainAxisSize: MainAxisSize.min,
                          children: [
                            Text(
                              ext.name,
                              style: TextStyle(
                                color: ext.enabled ? p.textPrimary : p.textSecondary,
                                fontSize: 15.0,
                                fontWeight: FontWeight.w600,
                                letterSpacing: -0.2,
                                height: 1.18,
                              ),
                              maxLines: 1,
                              overflow: TextOverflow.ellipsis,
                            ),
                            const SizedBox(height: 2.5),
                            Row(
                              children: [
                                if (ext.pinned) ...[
                                  const AppleIcon(AppleIcons.pin, size: 10.5, color: Color(0xFFFF9F0A)),
                                  const SizedBox(width: 4),
                                ],
                                Flexible(
                                  child: Text(
                                    statusLabel,
                                    style: TextStyle(
                                      color: statusColor,
                                      fontSize: 12.0,
                                      fontWeight: (isActiveHere || isPausedHere) ? FontWeight.w600 : FontWeight.w500,
                                      height: 1.15,
                                    ),
                                    maxLines: 1,
                                    overflow: TextOverflow.ellipsis,
                                  ),
                                ),
                              ],
                            ),
                          ],
                        ),
                      ),
                    ],
                  ),
                ),
              ),
            ),
            const SizedBox(width: 6),
            GlassIconButton(
              icon: AppleIcons.tune,
              semanticLabel: 'Settings for ${ext.name}',
              size: 40,
              iconSize: 18.5,
              filled: true,
              tint: p.textSecondary,
              onTap: () => _openDetails(ext),
            ),
            const SizedBox(width: 8),
            GlassToggle(
              value: ext.enabled,
              onChanged: (v) async {
                await widget.ctrl.extensions.toggle(ext.id, v);
                widget.ctrl.webControllers[widget.tab.id]?.reload();
              },
            ),
          ],
        ),
      ),
    );
  }
}

/// Compact Liquid Glass Extension Details & Management Sheet.
/// Primary controls up front with zero verbose subtitles; power-user tools cleanly tucked in Advanced.
class _ExtensionDetailsSheet extends StatefulWidget {
  final BrowserController ctrl;
  final BrowserTab tab;
  final String extId;
  final VoidCallback onOpenPopup;
  final ValueChanged<String> onOpenTab;

  const _ExtensionDetailsSheet({
    required this.ctrl,
    required this.tab,
    required this.extId,
    required this.onOpenPopup,
    required this.onOpenTab,
  });

  @override
  State<_ExtensionDetailsSheet> createState() => _ExtensionDetailsSheetState();
}

class _ExtensionDetailsSheetState extends State<_ExtensionDetailsSheet> {
  bool _updating = false;
  bool _showAdvanced = false;

  Future<void> _runScriptNow(BrowserExtension ext) async {
    AurexHaptics.tick();
    final script = await NativeBridge.extBuildManualRunScript(ext.id);
    if (script.isEmpty) {
      widget.ctrl.notify('No runnable script in ${ext.name}');
      return;
    }
    final wv = widget.ctrl.webControllers[widget.tab.id];
    if (wv == null) {
      widget.ctrl.notify('Open a webpage first');
      return;
    }
    await wv.evaluateJs(script);
    widget.ctrl.notify('Ran ${ext.name}');
    if (mounted) Navigator.pop(context);
  }

  Future<void> _checkUpdate(BrowserExtension ext) async {
    if (_updating) return;
    setState(() => _updating = true);
    AurexHaptics.tick();
    final res = await widget.ctrl.extensions.updateOne(ext.id);
    if (!mounted) return;
    setState(() => _updating = false);
    if (res['ok'] == true) {
      final ver = (res['version'] ?? ext.version).toString();
      widget.ctrl.notify(
        res['updated'] == true ? 'Updated to v$ver' : 'Up to date (v$ver)',
      );
    } else {
      widget.ctrl.notify((res['error'] ?? 'Update failed').toString());
    }
  }

  Future<void> _clearData(BrowserExtension ext) async {
    final ok = await showGlassConfirmDialog(
      context,
      title: 'Clear Storage?',
      message: 'Resets saved data for ${ext.name}.',
      confirmLabel: 'Clear',
      destructive: true,
    );
    if (!ok || !mounted) return;
    await widget.ctrl.extensions.clearStorage(ext.id);
    widget.ctrl.notify('Cleared storage');
  }

  Future<void> _removeExtension(BrowserExtension ext) async {
    final ok = await showGlassConfirmDialog(
      context,
      title: 'Remove ${ext.name}?',
      message: 'Uninstalls this extension and its data.',
      confirmLabel: 'Remove',
      destructive: true,
    );
    if (!ok || !mounted) return;
    await widget.ctrl.extensions.remove(ext.id);
    widget.ctrl.notify('Removed ${ext.name}');
    if (mounted) Navigator.pop(context);
  }

  void _showPausedSites(BrowserExtension ext) {
    final p = AurexPalette.of(context);
    showAurexModalSheet<void>(
      context: context,
      builder: (ctx) => SafeArea(
        child: Padding(
          padding: const EdgeInsets.fromLTRB(12, 0, 12, 12),
          child: GlassSurface(
            radius: kSheetRadius,
            variant: GlassVariant.liquid,
            padding: const EdgeInsets.fromLTRB(16, 10, 16, 16),
            child: AnimatedBuilder(
              animation: widget.ctrl.extensions,
              builder: (_, __) {
                final cur = widget.ctrl.extensions.findById(ext.id) ?? ext;
                final paused = cur.pausedHosts;
                return Column(
                  mainAxisSize: MainAxisSize.min,
                  crossAxisAlignment: CrossAxisAlignment.start,
                  children: [
                    const SheetHandle(),
                    Row(
                      children: [
                        Expanded(
                          child: Text(
                            'Paused Sites',
                            style: TextStyle(color: p.textPrimary, fontSize: 16.5, fontWeight: FontWeight.w700),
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
                    const SizedBox(height: 10),
                    if (paused.isEmpty)
                      Padding(
                        padding: const EdgeInsets.symmetric(vertical: 16),
                        child: Center(
                          child: Text(
                            'No paused sites',
                            style: TextStyle(color: p.textSecondary, fontSize: 13.2),
                          ),
                        ),
                      )
                    else
                      SettingsGroup(
                        nested: true,
                        children: [
                          for (final h in paused)
                            SettingsRow(
                              icon: AppleIcons.language,
                              iconColor: p.warnText,
                              title: h,
                              trailing: AurexSectionActionPill(
                                label: 'Resume',
                                showChevron: false,
                                accent: widget.ctrl.accentColor,
                                onTap: () async {
                                  await widget.ctrl.extensions.setSitePaused(cur.id, h, false);
                                  widget.ctrl.notify('Resumed on $h');
                                },
                              ),
                            ),
                        ],
                      ),
                  ],
                );
              },
            ),
          ),
        ),
      ),
    );
  }

  void _showLogs(BrowserExtension ext) {
    AurexHaptics.tick();
    showAurexModalSheet<void>(
      context: context,
      builder: (_) => _ExtensionLogsSheet(ctrl: widget.ctrl, ext: ext),
    );
  }

  Widget _buildQuickAction({
    required AurexPalette p,
    required AppleIconData icon,
    required String label,
    required VoidCallback onTap,
    Color? activeColor,
  }) {
    final isActive = activeColor != null;
    final fg = isActive ? activeColor : p.textPrimary;
    final iconCol = isActive ? activeColor : p.textSecondary;
    final bg = isActive
        ? activeColor.withAlpha(p.dark ? 36 : 20)
        : (p.dark ? const Color(0x16FFFFFF) : const Color(0x0B000000));
    final border = isActive
        ? activeColor.withAlpha(p.dark ? 66 : 42)
        : (p.dark ? const Color(0x1EFFFFFF) : const Color(0x12000000));

    return Expanded(
      child: GlowPress(
        radius: 14,
        onTap: onTap,
        child: Container(
          padding: const EdgeInsets.symmetric(horizontal: 8, vertical: 10),
          decoration: BoxDecoration(
            color: bg,
            borderRadius: BorderRadius.circular(14),
            border: Border.all(color: border, width: 0.7),
          ),
          child: Column(
            mainAxisSize: MainAxisSize.min,
            children: [
              AppleIcon(icon, size: 17, color: iconCol),
              const SizedBox(height: 4),
              Text(
                label,
                maxLines: 1,
                overflow: TextOverflow.ellipsis,
                style: TextStyle(
                  color: fg,
                  fontSize: 11.5,
                  fontWeight: FontWeight.w600,
                  letterSpacing: -0.1,
                ),
              ),
            ],
          ),
        ),
      ),
    );
  }

  @override
  Widget build(BuildContext context) {
    final p = AurexPalette.of(context);
    final accent = widget.tab.incognito ? const Color(0xFFBF5AF2) : widget.ctrl.accentColor;
    final rawHost = hostOfUrl(widget.tab.url).replaceFirst('www.', '');
    final host = rawHost == 'aurex-ext.local' ? '' : rawHost;
    final maxH = MediaQuery.sizeOf(context).height * 0.84;

    return AnimatedBuilder(
      animation: widget.ctrl.extensions,
      builder: (context, _) {
        final ext = widget.ctrl.extensions.findById(widget.extId);
        if (ext == null) {
          return const SizedBox.shrink();
        }
        final isPausedHere = host.isNotEmpty && ext.isPausedOnHost(host);
        final isStoreExt = RegExp(r'^[a-p]{32}$').hasMatch(ext.id);
        final shortId = ext.id.length > 14 ? '${ext.id.substring(0, 6)}...${ext.id.substring(ext.id.length - 4)}' : ext.id;

        final maxPinned = ExtensionController.maxPinnedForWidth(MediaQuery.sizeOf(context).width);
        final pinSlotsFull = !ext.pinned && widget.ctrl.extensions.pinnedCount >= maxPinned;

        final quickActions = <Widget>[
          _buildQuickAction(
            p: p,
            icon: AppleIcons.pin,
            label: ext.pinned ? 'Pinned' : (pinSlotsFull ? 'Pin ($maxPinned/$maxPinned)' : 'Pin'),
            activeColor: ext.pinned ? const Color(0xFFFF9F0A) : null,
            onTap: () async {
              if (pinSlotsFull) {
                AurexHaptics.warn();
                widget.ctrl.notify('Max $maxPinned extensions can be pinned — unpin one first');
                return;
              }
              AurexHaptics.tick();
              await widget.ctrl.extensions.setPinned(ext.id, !ext.pinned, maxPinned: maxPinned);
            },
          ),
          if (ext.hasDistinctOptionsPage)
            _buildQuickAction(
              p: p,
              icon: AppleIcons.tune,
              label: 'Options',
              onTap: () => widget.onOpenTab('https://aurex-ext.local/${ext.id}/${ext.optionsPage}'),
            )
          else if (ext.hasPopup)
            _buildQuickAction(
              p: p,
              icon: AppleIcons.openInBrowser,
              label: 'Full Tab',
              onTap: () => widget.onOpenTab('https://aurex-ext.local/${ext.id}/${ext.popupPath}'),
            ),
          if (!ext.hasPopup && ext.hasContentScripts && !widget.tab.isHome)
            _buildQuickAction(
              p: p,
              icon: AppleIcons.playArrow,
              label: 'Run',
              activeColor: p.goodText,
              onTap: () => _runScriptNow(ext),
            ),
        ];

        return Padding(
          padding: EdgeInsets.fromLTRB(12, 0, 12, 12 + MediaQuery.paddingOf(context).bottom),
          child: ConstrainedBox(
            constraints: BoxConstraints(maxHeight: maxH),
            child: lgw.GlassBackdropGroup(
              child: GlassSurface(
                radius: kSheetRadius,
                variant: GlassVariant.liquid,
                padding: EdgeInsets.zero,
                child: AurexSheetScrollOverlay(
                  topRadius: kSheetRadius,
                  headerPadding: const EdgeInsets.fromLTRB(16, 8, 16, 10),
                  header: Column(
                    mainAxisSize: MainAxisSize.min,
                    children: [
                      const SheetHandle(),
                      Row(
                        children: [
                          ExtensionSquircleIcon(ext: ext, size: 38, accent: accent),
                          const SizedBox(width: 11),
                          Expanded(
                            child: Column(
                              crossAxisAlignment: CrossAxisAlignment.start,
                              children: [
                                Text(
                                  ext.name,
                                  style: TextStyle(
                                    color: p.textPrimary,
                                    fontSize: 16.5,
                                    fontWeight: FontWeight.w700,
                                    letterSpacing: -0.3,
                                  ),
                                  maxLines: 1,
                                  overflow: TextOverflow.ellipsis,
                                ),
                                const SizedBox(height: 1.5),
                                Text(
                                  'v${ext.version} · ${ext.kindLabel}',
                                  style: TextStyle(color: p.textSecondary, fontSize: 12.0),
                                  maxLines: 1,
                                  overflow: TextOverflow.ellipsis,
                                ),
                              ],
                            ),
                          ),
                          if (ext.hasPopup) ...[
                            const SizedBox(width: 8),
                            GlassPillButton(
                              text: 'Open',
                              accent: true,
                              accentColor: accent,
                              padding: const EdgeInsets.symmetric(horizontal: 12, vertical: 6.5),
                              onTap: widget.onOpenPopup,
                            ),
                          ],
                          const SizedBox(width: 4),
                          GlassIconButton(
                            icon: AppleIcons.close,
                            semanticLabel: 'Close',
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
                      shrinkWrap: true,
                      physics: const AurexBouncingScrollPhysics(),
                      padding: const EdgeInsets.fromLTRB(16, 82, 16, 20),
                      children: [
                        // 1-Tap Quick Actions Row
                        Row(
                          children: [
                            for (int i = 0; i < quickActions.length; i++) ...[
                              if (i > 0) const SizedBox(width: 8),
                              quickActions[i],
                            ],
                          ],
                        ),
                        const SizedBox(height: 14),

                        // Core Controls (Zero subtitles)
                        SettingsGroup(
                          nested: true,
                          children: [
                            GlassSwitchRow(
                              icon: AppleIcons.extension,
                              iconColor: accent,
                              title: 'Enabled',
                              value: ext.enabled,
                              onChanged: (v) async {
                                await widget.ctrl.extensions.toggle(ext.id, v);
                                widget.ctrl.webControllers[widget.tab.id]?.reload();
                              },
                            ),
                            if (host.isNotEmpty)
                              GlassSwitchRow(
                                icon: AppleIcons.language,
                                iconColor: isPausedHere ? p.warnText : p.goodText,
                                title: 'Active on $host',
                                value: !isPausedHere,
                                onChanged: (v) async {
                                  await widget.ctrl.extensions.setSitePaused(ext.id, host, !v);
                                  widget.ctrl.webControllers[widget.tab.id]?.reload();
                                },
                              ),
                            GlassSwitchRow(
                              icon: AppleIcons.incognito,
                              iconColor: const Color(0xFFBF5AF2),
                              title: 'Allow in Incognito',
                              value: ext.allowInIncognito,
                              onChanged: (v) async {
                                await widget.ctrl.extensions.setAllowInIncognito(ext.id, v);
                              },
                            ),
                            if (ext.pausedHosts.isNotEmpty)
                              SettingsRow(
                                icon: AppleIcons.pause,
                                iconColor: p.warnText,
                                title: 'Paused Sites',
                                value: '${ext.pausedHosts.length}',
                                chevron: true,
                                onTap: () => _showPausedSites(ext),
                              ),
                          ],
                        ),
                        const SizedBox(height: 12),

                        // Collapsible Advanced Section (smooth animated expand/collapse)
                        SettingsGroup(
                          nested: true,
                          children: [
                            Column(
                              mainAxisSize: MainAxisSize.min,
                              children: [
                                SettingsRow(
                                  icon: AppleIcons.settings,
                                  iconColor: const Color(0xFF8E8E93),
                                  title: 'Advanced',
                                  trailing: AnimatedRotation(
                                    turns: _showAdvanced ? 0.5 : 0.0,
                                    duration: const Duration(milliseconds: 260),
                                    curve: Curves.easeOutCubic,
                                    child: AppleIcon(
                                      AppleIcons.chevronDown,
                                      size: 16,
                                      color: p.textTertiary,
                                    ),
                                  ),
                                  onTap: () {
                                    AurexHaptics.tick();
                                    setState(() => _showAdvanced = !_showAdvanced);
                                  },
                                ),
                                AnimatedSize(
                                  duration: const Duration(milliseconds: 280),
                                  reverseDuration: const Duration(milliseconds: 220),
                                  curve: Curves.easeOutCubic,
                                  alignment: Alignment.topCenter,
                                  clipBehavior: Clip.hardEdge,
                                  child: _showAdvanced
                                      ? AnimatedOpacity(
                                          opacity: _showAdvanced ? 1.0 : 0.0,
                                          duration: const Duration(milliseconds: 200),
                                          curve: Curves.easeOut,
                                          child: Column(
                                            mainAxisSize: MainAxisSize.min,
                                            children: [
                                              const GlassDivider(indent: 62, endIndent: 16),
                                              if (isStoreExt) ...[
                                                SettingsRow(
                                                  icon: AppleIcons.cloudDownload,
                                                  iconColor: const Color(0xFF30D158),
                                                  title: _updating ? 'Checking...' : 'Check for Update',
                                                  chevron: !_updating,
                                                  trailing: _updating
                                                      ? SizedBox(
                                                          width: 16,
                                                          height: 16,
                                                          child: CircularProgressIndicator(strokeWidth: 2, color: accent),
                                                        )
                                                      : null,
                                                  onTap: _updating ? null : () => _checkUpdate(ext),
                                                ),
                                                const GlassDivider(indent: 62, endIndent: 16),
                                              ],
                                              if (ext.hasBackground) ...[
                                                SettingsRow(
                                                  icon: AppleIcons.refresh,
                                                  iconColor: accent,
                                                  title: 'Reload Background',
                                                  chevron: true,
                                                  onTap: () async {
                                                    await widget.ctrl.extensions.reloadBackground(ext.id);
                                                    widget.ctrl.notify('Reloaded background');
                                                  },
                                                ),
                                                const GlassDivider(indent: 62, endIndent: 16),
                                              ],
                                              SettingsRow(
                                                icon: AppleIcons.code,
                                                iconColor: const Color(0xFF0A84FF),
                                                title: 'Console Logs',
                                                chevron: true,
                                                onTap: () => _showLogs(ext),
                                              ),
                                              const GlassDivider(indent: 62, endIndent: 16),
                                              SettingsRow(
                                                icon: AppleIcons.delete,
                                                iconColor: p.warnText,
                                                title: 'Clear Storage',
                                                chevron: true,
                                                onTap: () => _clearData(ext),
                                              ),
                                              const GlassDivider(indent: 62, endIndent: 16),
                                              SettingsRow(
                                                icon: AppleIcons.shield,
                                                iconColor: const Color(0xFF5E5CE6),
                                                title: 'Site Access',
                                                value: ext.runsOnAllSites
                                                    ? 'All sites'
                                                    : (ext.matches.isEmpty ? 'On click' : '${ext.matches.length} rules'),
                                              ),
                                              if (ext.permissions.isNotEmpty) ...[
                                                const GlassDivider(indent: 62, endIndent: 16),
                                                Padding(
                                                  padding: const EdgeInsets.fromLTRB(16, 10, 16, 12),
                                                  child: Wrap(
                                                    spacing: 6,
                                                    runSpacing: 6,
                                                    children: ext.permissions.map((perm) {
                                                      return Container(
                                                        padding: const EdgeInsets.symmetric(horizontal: 8.5, vertical: 3.5),
                                                        decoration: BoxDecoration(
                                                          color: p.dark ? const Color(0x18FFFFFF) : const Color(0x0D000000),
                                                          borderRadius: BorderRadius.circular(99),
                                                        ),
                                                        child: Text(
                                                          perm,
                                                          style: TextStyle(
                                                            color: p.textSecondary,
                                                            fontSize: 11,
                                                            fontWeight: FontWeight.w600,
                                                          ),
                                                        ),
                                                      );
                                                    }).toList(),
                                                  ),
                                                ),
                                              ],
                                              const GlassDivider(indent: 62, endIndent: 16),
                                              SettingsRow(
                                                icon: AppleIcons.copy,
                                                iconColor: const Color(0xFF8E8E93),
                                                title: 'ID',
                                                value: shortId,
                                                valueColor: accent,
                                                onTap: () {
                                                  Clipboard.setData(ClipboardData(text: ext.id));
                                                  widget.ctrl.notify('Copied ID');
                                                },
                                              ),
                                            ],
                                          ),
                                        )
                                      : const SizedBox(width: double.infinity, height: 0),
                                ),
                              ],
                            ),
                          ],
                        ),
                        const SizedBox(height: 12),

                        // Destructive Remove
                        SettingsGroup(
                          nested: true,
                          children: [
                            SettingsRow(
                              icon: AppleIcons.delete,
                              iconColor: p.badText,
                              title: 'Remove Extension',
                              destructive: true,
                              onTap: () => _removeExtension(ext),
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
      },
    );
  }
}

class _ExtensionLogsSheet extends StatefulWidget {
  final BrowserController ctrl;
  final BrowserExtension ext;
  const _ExtensionLogsSheet({required this.ctrl, required this.ext});

  @override
  State<_ExtensionLogsSheet> createState() => _ExtensionLogsSheetState();
}

class _ExtensionLogsSheetState extends State<_ExtensionLogsSheet> {
  List<Map<String, dynamic>> _logs = const [];
  bool _loading = true;

  @override
  void initState() {
    super.initState();
    _refresh();
  }

  Future<void> _refresh() async {
    setState(() => _loading = true);
    final items = await widget.ctrl.extensions.getLogs(widget.ext.id);
    if (!mounted) return;
    setState(() {
      _logs = items.reversed.toList(growable: false);
      _loading = false;
    });
  }

  Future<void> _clear() async {
    AurexHaptics.tick();
    await widget.ctrl.extensions.clearLogs(widget.ext.id);
    await _refresh();
  }

  String _fmtTime(int tsMs) {
    if (tsMs <= 0) return '';
    final dt = DateTime.fromMillisecondsSinceEpoch(tsMs);
    String two(int n) => n < 10 ? '0$n' : '$n';
    return '${two(dt.hour)}:${two(dt.minute)}:${two(dt.second)}';
  }

  @override
  Widget build(BuildContext context) {
    final p = AurexPalette.of(context);
    final accent = widget.ctrl.accentColor;
    final maxH = MediaQuery.sizeOf(context).height * 0.66;

    return Padding(
      padding: EdgeInsets.fromLTRB(12, 0, 12, 12 + MediaQuery.paddingOf(context).bottom),
      child: SizedBox(
        height: maxH,
        child: GlassSurface(
          radius: kSheetRadius,
          variant: GlassVariant.liquid,
          padding: const EdgeInsets.fromLTRB(16, 10, 16, 16),
          child: Column(
            children: [
              const SheetHandle(),
              Row(
                children: [
                  Expanded(
                    child: Column(
                      crossAxisAlignment: CrossAxisAlignment.start,
                      children: [
                        Text(
                          '${widget.ext.name} Logs',
                          style: TextStyle(color: p.textPrimary, fontSize: 16, fontWeight: FontWeight.w700),
                          maxLines: 1,
                          overflow: TextOverflow.ellipsis,
                        ),
                        Text(
                          '${_logs.length} events',
                          style: TextStyle(color: p.textSecondary, fontSize: 11.8),
                        ),
                      ],
                    ),
                  ),
                  GlassIconButton(
                    icon: AppleIcons.refresh,
                    semanticLabel: 'Refresh logs',
                    size: 32,
                    iconSize: 15,
                    filled: false,
                    onTap: _refresh,
                  ),
                  const SizedBox(width: 4),
                  GlassIconButton(
                    icon: AppleIcons.delete,
                    semanticLabel: 'Clear logs',
                    size: 32,
                    iconSize: 15,
                    filled: false,
                    onTap: _clear,
                  ),
                  const SizedBox(width: 4),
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
              const SizedBox(height: 12),
              Expanded(
                child: _loading
                    ? Center(child: CircularProgressIndicator(strokeWidth: 2, color: accent))
                    : _logs.isEmpty
                        ? const AurexEmptyState(
                            icon: AppleIcons.code,
                            title: 'No Logs',
                            subtitle: 'Events appear when the extension runs.',
                          )
                        : ListView.separated(
                            physics: const AurexBouncingScrollPhysics(),
                            addAutomaticKeepAlives: false,
                            addRepaintBoundaries: true,
                            itemCount: _logs.length,
                            separatorBuilder: (_, __) => const SizedBox(height: 6),
                            itemBuilder: (_, i) {
                              final e = _logs[i];
                              final lvl = (e['level'] ?? 'I').toString();
                              final src = (e['source'] ?? 'bg').toString();
                              final msg = (e['message'] ?? '').toString();
                              final ts = (e['tsMs'] as num?)?.toInt() ?? 0;
                              final isErr = lvl == 'E' || lvl == 'error';
                              final isWarn = lvl == 'W' || lvl == 'warn';
                              final badgeColor = isErr ? p.badText : (isWarn ? p.warnText : accent);
                              return GestureDetector(
                                onTap: () {
                                  AurexHaptics.tick();
                                  Clipboard.setData(ClipboardData(text: msg));
                                  widget.ctrl.notify('Copied log');
                                },
                                child: Container(
                                  padding: const EdgeInsets.all(10),
                                  decoration: BoxDecoration(
                                    color: p.dark ? const Color(0x16FFFFFF) : const Color(0x0A000000),
                                    borderRadius: BorderRadius.circular(14),
                                  ),
                                  child: Column(
                                    crossAxisAlignment: CrossAxisAlignment.start,
                                    children: [
                                      Row(
                                        children: [
                                          Container(
                                            padding: const EdgeInsets.symmetric(horizontal: 6.5, vertical: 1.5),
                                            decoration: BoxDecoration(
                                              color: badgeColor.withAlpha(36),
                                              borderRadius: BorderRadius.circular(99),
                                            ),
                                            child: Text(
                                              '${src.toUpperCase()} · ${lvl.toUpperCase()}',
                                              style: TextStyle(
                                                color: badgeColor,
                                                fontSize: 9.5,
                                                fontWeight: FontWeight.w800,
                                              ),
                                            ),
                                          ),
                                          const Spacer(),
                                          Text(
                                            _fmtTime(ts),
                                            style: TextStyle(color: p.textTertiary, fontSize: 10.5),
                                          ),
                                        ],
                                      ),
                                      const SizedBox(height: 5),
                                      Text(
                                        msg,
                                        style: TextStyle(
                                          color: p.textPrimary,
                                          fontSize: 11.8,
                                          fontFamily: 'monospace',
                                          height: 1.38,
                                        ),
                                      ),
                                    ],
                                  ),
                                ),
                              );
                            },
                          ),
              ),
            ],
          ),
        ),
      ),
    );
  }
}

/// Crisp vector Google Chrome 4-color wheel logo (zero external asset overhead).
class _ChromeLogo extends StatelessWidget {
  final double size;
  const _ChromeLogo({this.size = 18});

  @override
  Widget build(BuildContext context) {
    return SizedBox(
      width: size,
      height: size,
      child: CustomPaint(painter: _ChromeLogoPainter()),
    );
  }
}

class _ChromeLogoPainter extends CustomPainter {
  @override
  void paint(Canvas canvas, Size size) {
    final r = size.width / 2;
    final c = Offset(r, r);
    final innerR = r * 0.44;

    // Clip to outer circle for razor-sharp wheel edges.
    canvas.save();
    canvas.clipPath(Path()..addOval(Rect.fromCircle(center: c, radius: r)));

    // Base 3 outer sectors (Red top, Yellow right-bottom, Green left-bottom).
    void drawArm(Color color, double startDeg, double tangentDeg) {
      final startRad = startDeg * math.pi / 180.0;
      final tanRad = tangentDeg * math.pi / 180.0;
      final tx = c.dx + innerR * math.cos(tanRad);
      final ty = c.dy + innerR * math.sin(tanRad);
      final dx = -math.sin(tanRad);
      final dy = math.cos(tanRad);
      final path = Path()
        ..moveTo(c.dx, c.dy)
        ..arcTo(Rect.fromCircle(center: c, radius: r * 1.05), startRad, 120.0 * math.pi / 180.0, false)
        ..lineTo(tx + dx * r * 1.4, ty + dy * r * 1.4)
        ..lineTo(tx, ty)
        ..close();
      canvas.drawPath(path, Paint()..color = color..isAntiAlias = true);
    }

    // Fill clean 3-way Chrome wheel.
    canvas.drawCircle(c, r, Paint()..color = const Color(0xFF34A853)..isAntiAlias = true);
    drawArm(const Color(0xFFEA4335), -150.0, -90.0);
    drawArm(const Color(0xFFFBBC05), -30.0, 30.0);
    drawArm(const Color(0xFF34A853), 90.0, 150.0);

    // Crisp white inner ring + Google Blue center dot.
    canvas.drawCircle(c, innerR, Paint()..color = Colors.white..isAntiAlias = true);
    canvas.drawCircle(c, innerR * 0.78, Paint()..color = const Color(0xFF4285F4)..isAntiAlias = true);
    canvas.restore();
  }

  @override
  bool shouldRepaint(covariant CustomPainter oldDelegate) => false;
}
