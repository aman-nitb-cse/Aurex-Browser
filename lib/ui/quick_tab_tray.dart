import 'dart:async';
import 'package:flutter/material.dart';
import 'package:flutter/physics.dart';
import '../core/browser_controller.dart';
import '../core/browser_models.dart';
import '../core/native_bridge.dart';
import '../theme/apple_icons.dart';
import '../theme/aurex_components.dart';
import '../theme/aurex_theme.dart';
import '../theme/drag_select.dart';
import '../theme/favicon_avatar.dart';
import '../theme/swipe_action_row.dart';
import 'tab_manager_sheet.dart';

const Color _kQtSplitColor = Color(0xFF30D158);
const Color _kQtPrivatePurple = Color(0xFFBF5AF2);
const Color _kQtCurrentColor = Color(0xFFFF9F0A);

class QuickTabTraySheet extends StatefulWidget {
  final BrowserController ctrl;
  final VoidCallback onExpandFullTabs;

  const QuickTabTraySheet({
    super.key,
    required this.ctrl,
    required this.onExpandFullTabs,
  });

  @override
  State<QuickTabTraySheet> createState() => _QuickTabTraySheetState();
}

class _QuickTabTraySheetState extends State<QuickTabTraySheet> with SingleTickerProviderStateMixin {
  late bool _showPrivate;
  late bool _cardView;
  bool _selecting = false;
  bool _showToolsMenu = false;
  final Set<int> _selectedIds = {};
  final DragSelectController<int> _dragSelect = DragSelectController<int>();
  final ScrollController _vListCtrl = ScrollController();
  final ScrollController _hListCtrl = ScrollController();
  late final AnimationController _modeAnim;
  late final Animation<double> _modeCurve;

  @override
  void initState() {
    super.initState();
    _showPrivate = widget.ctrl.activeTab.incognito &&
        (!widget.ctrl.lockPrivateTabs || widget.ctrl.privateUnlocked);
    _cardView = widget.ctrl.quickTabCards;
    _modeAnim = AnimationController(
      vsync: this,
      duration: const Duration(milliseconds: 200),
      value: 1.0,
    );
    _modeCurve = CurvedAnimation(parent: _modeAnim, curve: Curves.easeOutCubic);
    WidgetsBinding.instance.addPostFrameCallback((_) => _scrollToActiveQuickTab());
  }

  void _scrollToActiveQuickTab() {
    if (!mounted) return;
    final ctrl = widget.ctrl;
    final activeId = ctrl.focusedTab.id;
    final filtered = <int>[];
    for (var i = 0; i < ctrl.tabs.length; i++) {
      if (ctrl.tabs[i].incognito == _showPrivate) filtered.add(i);
    }
    if (_cardView) {
      if (!_hListCtrl.hasClients) return;
      final pos = filtered.indexWhere((i) => ctrl.tabs[i].id == activeId);
      if (pos < 0) return;
      final vpW = _hListCtrl.position.viewportDimension;
      final itemW = 114.0;
      final target = (pos * (itemW + 9.0) - (vpW - itemW) * 0.5)
          .clamp(0.0, _hListCtrl.position.maxScrollExtent);
      if (target > 1.0) _hListCtrl.jumpTo(target);
    } else {
      if (!_vListCtrl.hasClients) return;
      final ordered = ctrl.barTop ? filtered : filtered.reversed.toList();
      final pos = ordered.indexWhere((i) => ctrl.tabs[i].id == activeId);
      if (pos < 0) return;
      final vpH = _vListCtrl.position.viewportDimension;
      final itemH = 56.0;
      final target = (pos * (itemH + 8.0) - (vpH - itemH) * 0.5)
          .clamp(0.0, _vListCtrl.position.maxScrollExtent);
      if (target > 1.0) _vListCtrl.jumpTo(target);
    }
  }

  void _playModeReveal() {
    if (!mounted) return;
    _modeAnim.forward(from: 0.0);
  }

  @override
  void dispose() {
    _modeAnim.dispose();
    _dragSelect.dispose();
    _vListCtrl.dispose();
    _hListCtrl.dispose();
    super.dispose();
  }

  Future<void> _togglePrivate(bool priv) async {
    if (priv == _showPrivate) return;
    if (priv) {
      final ok = await widget.ctrl.requirePrivateUnlock();
      if (!ok || !mounted) return;
    }
    _dragSelect.endStroke();
    if (_vListCtrl.hasClients) _vListCtrl.jumpTo(0.0);
    if (_hListCtrl.hasClients) _hListCtrl.jumpTo(0.0);
    setState(() {
      _showPrivate = priv;
      _selecting = false;
      _showToolsMenu = false;
      _selectedIds.clear();
    });
    _playModeReveal();
  }

  void _toggleSel(int id) {
    setState(() {
      if (_selectedIds.contains(id)) {
        _selectedIds.remove(id);
        if (_selectedIds.isEmpty) _selecting = false;
      } else {
        _selecting = true;
        _selectedIds.add(id);
      }
      if (_selecting) _showToolsMenu = false;
    });
  }

  void _startDragSelect(int id) {
    final pre = Set<int>.from(_selectedIds);
    final adding = !_selectedIds.contains(id);
    setState(() {
      _selecting = true;
      _showToolsMenu = false;
      if (adding) {
        _selectedIds.add(id);
      } else {
        _selectedIds.remove(id);
      }
    });
    _dragSelect.startStroke(id, adding: adding, preStrokeSelected: pre);
  }

  Future<void> _confirmCloseAll() async {
    final ctrl = widget.ctrl;
    final hasPinned = ctrl.tabs.any((t) => t.pinned);
    final ok = await showGlassConfirmDialog(
      context,
      title: ctrl.t('Close all tabs?'),
      message: hasPinned
          ? 'Unpinned tabs will close (pinned tabs stay safe and closed tabs can be reopened).'
          : 'Every open tab will close and can be reopened from Recently closed.',
      confirmLabel: ctrl.t('Close all'),
      cancelLabel: ctrl.t('Cancel'),
      destructive: true,
    );
    if (ok) {
      ctrl.closeAllTabs(incognitoOnly: false);
      if (mounted) Navigator.pop(context);
    }
  }

  Future<void> _openTabQuickActions(int tabIdx, BrowserTab tab) async {
    setState(() => _showToolsMenu = false);
    await showTabQuickActionDialog(
      context,
      widget.ctrl,
      tabIdx,
      tab,
      onOpenSplitDone: () {
        if (mounted) Navigator.pop(context);
      },
      onChanged: () {
        if (mounted) setState(() {});
      },
    );
  }

  @override
  Widget build(BuildContext context) {
    final ctrl = widget.ctrl;
    final p = AurexPalette.of(context);

    return AnimatedBuilder(
      animation: Listenable.merge([ctrl.tabsRevision, ctrl.themeRevision, ctrl.mediaRevision]),
      builder: (context, _) {
        final modeAccent = _showPrivate ? _kQtPrivatePurple : ctrl.accentColor;
        final normalCount = ctrl.tabs.where((t) => !t.incognito).length;
        final privateCount = ctrl.tabs.where((t) => t.incognito).length;
        final groupMap = {for (final g in ctrl.tabGroups) g.id: g};

        final pinned = <int>[];
        final regular = <int>[];
        for (var i = 0; i < ctrl.tabs.length; i++) {
          final t = ctrl.tabs[i];
          if (t.incognito != _showPrivate) continue;
          if (t.pinned) {
            pinned.add(i);
          } else {
            regular.add(i);
          }
        }
        final orderedRows = !ctrl.barTop
            ? [...regular.reversed, ...pinned.reversed]
            : [...pinned, ...regular];
        final orderedCards = [...pinned, ...regular];
        final modeTabIds = orderedCards.map((i) => ctrl.tabs[i].id).toSet();
        _selectedIds.removeWhere((id) => !modeTabIds.contains(id));
        if (_selectedIds.isEmpty && _selecting && !_dragSelect.isDragging) _selecting = false;
        _dragSelect.pruneMissing(modeTabIds);

        final selectedTabs = ctrl.tabs.where((t) => _selectedIds.contains(t.id)).toList();
        final allSel = orderedCards.isNotEmpty && orderedCards.every((i) => _selectedIds.contains(ctrl.tabs[i].id));
        final curId = ctrl.tabs.isNotEmpty ? ctrl.tabs[ctrl.currentIndex.clamp(0, ctrl.tabs.length - 1)].id : -1;
        final otherModeTabs = orderedCards
            .map((i) => ctrl.tabs[i])
            .where((t) => t.id != curId && !t.pinned)
            .toList();
        final dupCount = ctrl.duplicateTabCount(_showPrivate);

        return PopScope(
          canPop: !_selecting && !_showToolsMenu,
          onPopInvokedWithResult: (didPop, _) {
            if (didPop) return;
            if (_showToolsMenu) {
              setState(() => _showToolsMenu = false);
            } else if (_selecting) {
              setState(() {
                _selecting = false;
                _selectedIds.clear();
              });
            }
          },
          child: SafeArea(
            child: Padding(
              padding: const EdgeInsets.fromLTRB(10, 0, 10, 10),
              child: GestureDetector(
                behavior: HitTestBehavior.translucent,
                onTap: _showToolsMenu ? () => setState(() => _showToolsMenu = false) : null,
                child: Column(
                  mainAxisSize: MainAxisSize.min,
                  crossAxisAlignment: CrossAxisAlignment.end,
                  children: [
                    // 3-Dot Floating Tools Window (exact 1:1 with QuickTabTrayBody L2903-2962)
                    AnimatedSwitcher(
                      duration: AurexMotion.fast,
                      switchInCurve: AurexMotion.easeApple,
                      switchOutCurve: AurexMotion.easeExit,
                      child: _showToolsMenu
                          ? Padding(
                              key: const ValueKey('qt_tools'),
                              padding: const EdgeInsets.only(bottom: 8),
                              child: ConstrainedBox(
                                constraints: const BoxConstraints(maxWidth: 268),
                                child: GlassSurface(
                                  radius: kCardRadius,
                                  variant: GlassVariant.liquid,
                                  padding: const EdgeInsets.all(6),
                                  child: Column(
                                    mainAxisSize: MainAxisSize.min,
                                    children: [
                                      TabToolActionRow(
                                        icon: AppleIcons.fitScreen,
                                        label: ctrl.splitActive ? 'Exit split screen' : ctrl.t('Split screen'),
                                        accent: modeAccent,
                                        onTap: () {
                                          setState(() => _showToolsMenu = false);
                                          if (ctrl.splitActive) {
                                            ctrl.closeSplitScreen();
                                          } else {
                                            ctrl.openSplitScreen();
                                          }
                                          Navigator.pop(context);
                                        },
                                      ),
                                      if (dupCount > 0)
                                        TabToolActionRow(
                                          icon: AppleIcons.copy,
                                          label: 'Merge duplicates',
                                          badge: '$dupCount',
                                          accent: modeAccent,
                                          onTap: () {
                                            setState(() => _showToolsMenu = false);
                                            ctrl.mergeDuplicateTabs(_showPrivate);
                                          },
                                        ),
                                      if (otherModeTabs.isNotEmpty || orderedCards.isNotEmpty)
                                        const Padding(
                                          padding: EdgeInsets.symmetric(vertical: 2),
                                          child: GlassDivider(),
                                        ),
                                      if (otherModeTabs.isNotEmpty)
                                        TabToolActionRow(
                                          icon: AppleIcons.close,
                                          label: _showPrivate ? 'Close other private tabs' : 'Close other tabs',
                                          badge: '${otherModeTabs.length}',
                                          accent: modeAccent,
                                          destructive: true,
                                          onTap: () {
                                            setState(() => _showToolsMenu = false);
                                            AurexHaptics.destructive();
                                            ctrl.bulkCloseTabs(otherModeTabs.map((t) => t.id).toSet());
                                          },
                                        ),
                                      if (orderedCards.isNotEmpty)
                                        TabToolActionRow(
                                          icon: AppleIcons.deleteSweep,
                                          label: _showPrivate ? 'Close all private tabs' : 'Close all tabs',
                                          accent: modeAccent,
                                          destructive: true,
                                          onTap: () {
                                            setState(() => _showToolsMenu = false);
                                            if (_showPrivate) {
                                              AurexHaptics.destructive();
                                              ctrl.closeAllTabs(incognitoOnly: true);
                                            } else {
                                              _confirmCloseAll();
                                            }
                                          },
                                        ),
                                    ],
                                  ),
                                ),
                              ),
                            )
                          : const SizedBox.shrink(key: ValueKey('qt_tools_none')),
                    ),

                    // Main QuickTabTray Glass Card
                    GlassSurface(
                      radius: kCardRadius,
                      variant: GlassVariant.liquid,
                      padding: const EdgeInsets.fromLTRB(11, 10, 11, 10),
                      child: Column(
                        mainAxisSize: MainAxisSize.min,
                        children: [
                          const SheetHandle(),
                          // Top Bar: Morphs between Normal/Private + View + 3-Dot AND Multi-Select Header
                          AnimatedSwitcher(
                            duration: const Duration(milliseconds: 150),
                            child: _selecting
                                ? Row(
                                    key: const ValueKey('qt_hdr_sel'),
                                    children: [
                                      GlassCircleButton(
                                        icon: AppleIcons.close,
                                        semanticLabel: 'Cancel selection',
                                        size: 34,
                                        iconSize: 16,
                                        onTap: () {
                                          AurexHaptics.tick();
                                          setState(() {
                                            _selecting = false;
                                            _selectedIds.clear();
                                          });
                                        },
                                      ),
                                      const SizedBox(width: 8),
                                      Expanded(
                                        child: Text(
                                          '${selectedTabs.length} selected',
                                          style: TextStyle(
                                            color: p.textPrimary,
                                            fontSize: 15.5,
                                            fontWeight: FontWeight.w700,
                                          ),
                                          maxLines: 1,
                                          overflow: TextOverflow.ellipsis,
                                        ),
                                      ),
                                      GestureDetector(
                                        onTap: () {
                                          AurexHaptics.tick();
                                          setState(() {
                                            if (allSel) {
                                              _selectedIds.clear();
                                              _selecting = false;
                                            } else {
                                              _selectedIds
                                                ..clear()
                                                ..addAll(modeTabIds);
                                            }
                                          });
                                        },
                                        child: Container(
                                          padding: const EdgeInsets.symmetric(horizontal: 11, vertical: 6),
                                          decoration: BoxDecoration(
                                            color: ctrl.accentColor.withValues(alpha: 0.16),
                                            borderRadius: BorderRadius.circular(999),
                                          ),
                                          child: Text(
                                            allSel ? 'Deselect all' : 'Select all (${orderedCards.length})',
                                            style: TextStyle(
                                              color: ctrl.accentColor,
                                              fontSize: 12,
                                              fontWeight: FontWeight.w600,
                                            ),
                                            maxLines: 1,
                                          ),
                                        ),
                                      ),
                                    ],
                                  )
                                : Row(
                                    key: const ValueKey('qt_hdr_norm'),
                                    children: [
                                      Expanded(
                                        child: GlassSegmented(
                                          options: [
                                            '${ctrl.t('Normal')}  $normalCount',
                                            '${ctrl.t('Private')}  $privateCount',
                                          ],
                                          selected: _showPrivate ? 1 : 0,
                                          accent: modeAccent,
                                          onSelect: (idx) => _togglePrivate(idx == 1),
                                        ),
                                      ),
                                      const SizedBox(width: 7),
                                      GlassCircleButton(
                                        icon: _cardView ? AppleIcons.article : AppleIcons.tabs,
                                        semanticLabel: _cardView ? 'Switch to vertical list' : 'Switch to square cards',
                                        size: 34,
                                        iconSize: 16,
                                        onTap: () {
                                          AurexHaptics.tick();
                                          _dragSelect.endStroke();
                                          setState(() => _cardView = !_cardView);
                                          _playModeReveal();
                                          WidgetsBinding.instance.addPostFrameCallback((_) => _scrollToActiveQuickTab());
                                          ctrl.quickTabCards = _cardView;
                                          unawaited(ctrl.saveSettings());
                                        },
                                      ),
                                      const SizedBox(width: 7),
                                      GlassCircleButton(
                                        icon: AppleIcons.moreVert,
                                        semanticLabel: 'Tab tools',
                                        size: 34,
                                        iconSize: 16,
                                        tint: _showToolsMenu ? modeAccent : p.textPrimary,
                                        onTap: () {
                                          AurexHaptics.tick();
                                          setState(() => _showToolsMenu = !_showToolsMenu);
                                        },
                                      ),
                                    ],
                                  ),
                          ),
                          const SizedBox(height: 9),

                          // Tabs Body: Single active ListView inside AnimatedSize + clean enter fade/scale.
                          // Never mounts two ListViews simultaneously, eliminating GlobalKey/ScrollController collisions.
                          AnimatedSize(
                            duration: const Duration(milliseconds: 240),
                            curve: Curves.easeOutCubic,
                            alignment: ctrl.barTop ? Alignment.topCenter : Alignment.bottomCenter,
                            clipBehavior: Clip.hardEdge,
                            child: FadeTransition(
                              opacity: _modeCurve,
                              child: ScaleTransition(
                                scale: Tween<double>(begin: 0.97, end: 1.0).animate(_modeCurve),
                                alignment: ctrl.barTop ? Alignment.topCenter : Alignment.bottomCenter,
                                child: orderedCards.isEmpty
                                    ? Container(
                                        key: ValueKey('qt_body_empty_$_showPrivate'),
                                        width: double.infinity,
                                        height: 86,
                                        decoration: BoxDecoration(
                                          color: p.textPrimary.withValues(alpha: p.dark ? 0.08 : 0.05),
                                          borderRadius: BorderRadius.circular(18),
                                        ),
                                        alignment: Alignment.center,
                                        child: Row(
                                          mainAxisSize: MainAxisSize.min,
                                          children: [
                                            AppleIcon(
                                              _showPrivate ? AppleIcons.incognito : AppleIcons.tabs,
                                              size: 18,
                                              color: p.textSecondary,
                                            ),
                                            const SizedBox(width: 8),
                                            Text(
                                              _showPrivate ? 'No private tabs open' : 'No tabs open',
                                              style: TextStyle(
                                                color: p.textSecondary,
                                                fontSize: 13,
                                                fontWeight: FontWeight.w500,
                                              ),
                                            ),
                                          ],
                                        ),
                                      )
                                    : (!_cardView
                                        ? DragSelectRegion<int>(
                                            key: ValueKey('qt_body_list_$_showPrivate'),
                                            controller: _dragSelect,
                                            scrollController: _vListCtrl,
                                            axis: DragSelectAxis.vertical,
                                            reverseLayout: !ctrl.barTop,
                                            autoScrollEdgeExtent: 54.0,
                                            orderedIds: orderedRows.map((i) => ctrl.tabs[i].id).toList(growable: false),
                                            onStrokeEnd: () => setState(() {
                                              if (_selectedIds.isEmpty) _selecting = false;
                                            }),
                                            onApply: (id, select) {
                                              setState(() {
                                                _selecting = true;
                                                _showToolsMenu = false;
                                                if (select) {
                                                  _selectedIds.add(id);
                                                } else {
                                                  _selectedIds.remove(id);
                                                }
                                              });
                                            },
                                            child: ConstrainedBox(
                                              constraints: const BoxConstraints(maxHeight: 286),
                                              child: ListView.separated(
                                                controller: _vListCtrl,
                                                padding: EdgeInsets.zero,
                                                shrinkWrap: true,
                                                reverse: !ctrl.barTop,
                                                physics: _dragSelect.isDragging
                                                    ? const NeverScrollableScrollPhysics()
                                                    : const AurexBouncingScrollPhysics(parent: AlwaysScrollableScrollPhysics()),
                                                itemCount: orderedRows.length,
                                                separatorBuilder: (_, __) => const SizedBox(height: 8),
                                                itemBuilder: (_, idx) => _buildQuickListRow(orderedRows[idx], groupMap, p, ctrl.accentColor),
                                              ),
                                            ),
                                          )
                                        : DragSelectRegion<int>(
                                            key: ValueKey('qt_body_cards_$_showPrivate'),
                                            controller: _dragSelect,
                                            scrollController: _hListCtrl,
                                            axis: DragSelectAxis.horizontal,
                                            autoScrollEdgeExtent: 54.0,
                                            orderedIds: orderedCards.map((i) => ctrl.tabs[i].id).toList(growable: false),
                                            onStrokeEnd: () => setState(() {
                                              if (_selectedIds.isEmpty) _selecting = false;
                                            }),
                                            onApply: (id, select) {
                                              setState(() {
                                                _selecting = true;
                                                _showToolsMenu = false;
                                                if (select) {
                                                  _selectedIds.add(id);
                                                } else {
                                                  _selectedIds.remove(id);
                                                }
                                              });
                                            },
                                            child: AurexHorizontalFade(
                                              child: SizedBox(
                                                height: 162,
                                                child: ListView.separated(
                                                  controller: _hListCtrl,
                                                  cacheExtent: 640,
                                                  scrollDirection: Axis.horizontal,
                                                  padding: const EdgeInsets.symmetric(horizontal: 2, vertical: 6),
                                                  physics: _dragSelect.isDragging
                                                      ? const NeverScrollableScrollPhysics()
                                                      : const AurexBouncingScrollPhysics(parent: AlwaysScrollableScrollPhysics()),
                                                  itemCount: orderedCards.length,
                                                  separatorBuilder: (_, __) => const SizedBox(width: 9),
                                                  itemBuilder: (_, idx) => _buildSquareCard(orderedCards[idx], groupMap, p, ctrl.accentColor),
                                                ),
                                              ),
                                            ),
                                          )),
                              ),
                            ),
                          ),

                          const SizedBox(height: 9),

                          // Bottom Action Bar: Morphs cleanly into Full-Tabs TabSelectionActionBar while selecting!
                          AnimatedSwitcher(
                            duration: const Duration(milliseconds: 150),
                            child: _selecting && _selectedIds.isNotEmpty
                                ? UnifiedSelectionActionBar(
                                    key: const ValueKey('qt_bot_sel'),
                                    children: [
                                      if (!_showPrivate)
                                        UnifiedSelectionAction(
                                          icon: AppleIcons.folderZip,
                                          label: ctrl.t('Group'),
                                          tint: ctrl.accentColor,
                                          onTap: () => showTabBulkGroupSheet(
                                            context,
                                            ctrl,
                                            Set<int>.from(_selectedIds),
                                            onDone: () {
                                              if (mounted) {
                                                setState(() {
                                                  _selecting = false;
                                                  _selectedIds.clear();
                                                });
                                              }
                                            },
                                          ),
                                        ),
                                      UnifiedSelectionAction(
                                        icon: AppleIcons.star,
                                        label: selectedTabs.every((t) => t.pinned) ? ctrl.t('Unpin') : ctrl.t('Pin'),
                                        tint: p.textPrimary,
                                        onTap: () {
                                          ctrl.bulkTogglePin(_selectedIds);
                                          setState(() {
                                            _selecting = false;
                                            _selectedIds.clear();
                                          });
                                        },
                                      ),
                                      UnifiedSelectionAction(
                                        icon: AppleIcons.share,
                                        label: ctrl.t('Share'),
                                        tint: p.textPrimary,
                                        enabled: selectedTabs.any((t) => t.url.startsWith('http')),
                                        onTap: () {
                                          final urls = selectedTabs
                                              .where((t) => t.url.startsWith('http'))
                                              .map((t) => t.url)
                                              .join('\n');
                                          if (urls.isNotEmpty) NativeBridge.shareText(urls);
                                          setState(() {
                                            _selecting = false;
                                            _selectedIds.clear();
                                          });
                                        },
                                      ),
                                      UnifiedSelectionAction(
                                        icon: AppleIcons.delete,
                                        label: ctrl.t('Delete'),
                                        tint: p.badText,
                                        onTap: () {
                                          ctrl.bulkCloseTabs(_selectedIds);
                                          setState(() {
                                            _selecting = false;
                                            _selectedIds.clear();
                                          });
                                        },
                                      ),
                                    ],
                                  )
                                : Row(
                                    key: const ValueKey('qt_bot_norm'),
                                    children: [
                                      Expanded(
                                        child: GlowPress(
                                          radius: 999,
                                          onTap: () {
                                            ctrl.openUserNewTab(incognito: _showPrivate);
                                            Navigator.pop(context);
                                          },
                                          child: Container(
                                            height: 38,
                                            decoration: BoxDecoration(
                                              color: modeAccent,
                                              borderRadius: BorderRadius.circular(999),
                                            ),
                                            padding: const EdgeInsets.symmetric(horizontal: 12),
                                            child: Row(
                                              mainAxisAlignment: MainAxisAlignment.center,
                                              children: [
                                                const AppleIcon(AppleIcons.add, size: 16, color: Colors.white),
                                                const SizedBox(width: 5),
                                                Text(
                                                  _showPrivate ? 'New private' : ctrl.t('New tab'),
                                                  style: const TextStyle(
                                                    color: Colors.white,
                                                    fontSize: 13,
                                                    fontWeight: FontWeight.w600,
                                                  ),
                                                  maxLines: 1,
                                                ),
                                              ],
                                            ),
                                          ),
                                        ),
                                      ),
                                      if (!_showPrivate && ctrl.recentlyClosed.isNotEmpty) ...[
                                        const SizedBox(width: 7),
                                        GlassCircleButton(
                                          icon: AppleIcons.history,
                                          semanticLabel: 'Recently closed tabs',
                                          size: 38,
                                          iconSize: 17,
                                          onTap: () {
                                            AurexHaptics.tick();
                                            setState(() => _showToolsMenu = false);
                                            showTabRecentlyClosedSheet(
                                              context,
                                              ctrl,
                                              onRestored: () {
                                                if (mounted) Navigator.pop(context);
                                              },
                                            );
                                          },
                                        ),
                                      ],
                                      const SizedBox(width: 7),
                                      GlassCircleButton(
                                        icon: AppleIcons.fullscreen,
                                        semanticLabel: 'Full tab manager',
                                        size: 38,
                                        iconSize: 17,
                                        onTap: () {
                                          AurexHaptics.windowOpen();
                                          Navigator.pop(context);
                                          widget.onExpandFullTabs();
                                        },
                                      ),
                                    ],
                                  ),
                          ),
                        ],
                      ),
                    ),
                  ],
                ),
              ),
            ),
          ),
        );
      },
    );
  }

  Widget _buildQuickListRow(int tabIdx, Map<int, TabGroup> groupMap, AurexPalette p, Color accent) {
    final ctrl = widget.ctrl;
    final t = ctrl.tabs[tabIdx];
    final isCurrent = tabIdx == ctrl.currentIndex;
    final isSplitSec = ctrl.splitTabId == t.id;
    final grp = t.groupId != null ? groupMap[t.groupId] : null;
    final isSel = _selectedIds.contains(t.id);
    final playingMedia = t.mediaState.playing;
    final host = t.isHome ? '' : hostOfUrl(t.url).replaceFirst('www.', '');

    final borderCol = isSel
        ? accent
        : (isCurrent && !_selecting
            ? _kQtCurrentColor
            : (isCurrent
                ? _kQtCurrentColor.withValues(alpha: 0.35)
                : (isSplitSec && !_selecting ? _kQtSplitColor : Colors.transparent)));
    final borderW = isSel ? 2.0 : (isCurrent && !_selecting ? 1.8 : (isCurrent ? 1.0 : (isSplitSec && !_selecting ? 1.4 : 0.0)));

    final displayTitle = t.customTitle.trim().isNotEmpty
        ? t.customTitle
        : (t.isHome
            ? (t.incognito ? 'Private start page' : 'Start page')
            : (t.title.trim().isNotEmpty ? t.title : host));

    return DragSelectTarget<int>(
      controller: _dragSelect,
      id: t.id,
      child: SwipeActionRow(
        itemKey: ValueKey('qt_row_${t.id}'),
        enabled: !_selecting && !_dragSelect.isDragging,
        canShare: !t.isHome && t.url.trim().isNotEmpty,
        cornerRadius: kVerticalCardRadius,
        onDelete: () {
          final idx = ctrl.tabs.indexWhere((x) => x.id == t.id);
          if (idx >= 0) ctrl.closeTab(idx);
        },
        onShare: () => NativeBridge.shareText(t.url),
        onShareBlocked: () => ctrl.notify('Nothing to share on Start page'),
        child: AnimatedScale(
          scale: isSel ? 0.965 : 1.0,
          duration: const Duration(milliseconds: 185),
          curve: AurexMotion.easeSpring,
          child: Stack(
            children: [
              GlowPress(
                radius: kVerticalCardRadius,
                haptic: false,
                onTap: () {
                  AurexHaptics.tick();
                  if (_selecting) {
                    _toggleSel(t.id);
                    return;
                  }
                  final liveIdx = ctrl.tabs.indexWhere((x) => x.id == t.id);
                  if (liveIdx >= 0) ctrl.selectTab(liveIdx);
                  Navigator.pop(context);
                },
          onLongPress: () => _startDragSelect(t.id),
          child: AnimatedContainer(
            duration: const Duration(milliseconds: 165),
            curve: Curves.easeOutCubic,
            decoration: BoxDecoration(
              borderRadius: BorderRadius.circular(kVerticalCardRadius),
              border: borderW > 0 ? Border.all(color: borderCol, width: borderW) : null,
            ),
            child: ClipRRect(
              borderRadius: BorderRadius.circular(kVerticalCardRadius - (borderW > 0 ? 1.0 : 0)),
              child: Stack(
                children: [
                  GlassSurface(
                    radius: kVerticalCardRadius - (borderW > 0 ? 1.0 : 0),
                    variant: GlassVariant.grouped,
                    useBlur: false,
                    tint: isSel ? accent.withValues(alpha: 0.20) : null,
                    padding: const EdgeInsets.fromLTRB(10, 9, 6, 9),
                    child: Row(
                      children: [
                        AnimatedSize(
                          duration: const Duration(milliseconds: 170),
                          curve: AurexMotion.easeApple,
                          child: _selecting
                              ? Padding(
                                  padding: const EdgeInsets.only(right: 9),
                                  child: SelectDot(selected: isSel, accent: accent, size: 18),
                                )
                              : const SizedBox.shrink(),
                        ),
                        SiteBadge(
                          host: t.isHome ? 'Aurex' : host,
                          size: 30,
                          letter: displayTitle,
                        ),
                        const SizedBox(width: 9),
                        Expanded(
                          child: Column(
                            crossAxisAlignment: CrossAxisAlignment.start,
                            mainAxisSize: MainAxisSize.min,
                            children: [
                              Row(
                                children: [
                                  if (!_selecting && (isCurrent || isSplitSec)) ...[
                                    Container(
                                      width: 6.5,
                                      height: 6.5,
                                      decoration: BoxDecoration(
                                        shape: BoxShape.circle,
                                        color: isSplitSec ? _kQtSplitColor : _kQtCurrentColor,
                                      ),
                                    ),
                                    const SizedBox(width: 5),
                                  ],
                                  if (t.pinned) ...[
                                    const AppleIcon(AppleIcons.star, size: 12, color: _kQtCurrentColor),
                                    const SizedBox(width: 4),
                                  ],
                                  Expanded(
                                    child: TabTitleMarquee(
                                      text: displayTitle,
                                      style: TextStyle(
                                        color: p.textPrimary,
                                        fontSize: 13.5,
                                        fontWeight: isCurrent ? FontWeight.w700 : FontWeight.w500,
                                      ),
                                    ),
                                  ),
                                ],
                              ),
                              const SizedBox(height: 1),
                              Row(
                                children: [
                                  Flexible(
                                    child: Text(
                                      t.isHome ? (t.incognito ? 'Private' : 'Home') : host,
                                      style: TextStyle(
                                        color: isCurrent && !_selecting ? _kQtCurrentColor : p.textSecondary,
                                        fontSize: 11,
                                        fontWeight: isCurrent && !_selecting ? FontWeight.w600 : FontWeight.w400,
                                      ),
                                      maxLines: 1,
                                      overflow: TextOverflow.ellipsis,
                                    ),
                                  ),
                                  if (grp != null) ...[
                                    const SizedBox(width: 6),
                                    Text(
                                      '· ${grp.name}',
                                      style: TextStyle(
                                        color: Color(grp.colorValue),
                                        fontSize: 10.5,
                                        fontWeight: FontWeight.w600,
                                      ),
                                      maxLines: 1,
                                    ),
                                  ],
                                ],
                              ),
                            ],
                          ),
                        ),
                        const SizedBox(width: 6),
                        if (playingMedia)
                          Container(
                            padding: const EdgeInsets.symmetric(horizontal: 6, vertical: 3),
                            decoration: BoxDecoration(
                              color: _kQtSplitColor.withValues(alpha: p.dark ? 0.18 : 0.14),
                              borderRadius: BorderRadius.circular(999),
                            ),
                            child: const AppleIcon(AppleIcons.audiotrack, size: 12, color: _kQtSplitColor),
                          )
                        else if (!t.isHome && t.progress < 0.999)
                          Text(
                            '${(t.progress * 100).round()}%',
                            style: TextStyle(color: accent, fontSize: 11, fontWeight: FontWeight.w600),
                          ),
                        if (!_selecting)
                          const SizedBox(width: 34),
                      ],
                    ),
                  ),
                  if (!t.isHome && t.progress < 0.999)
                    Positioned(
                      left: 0,
                      right: 0,
                      bottom: 0,
                      child: FractionallySizedBox(
                        alignment: Alignment.centerLeft,
                        widthFactor: t.progress.clamp(0.04, 1.0),
                        child: Container(height: 1.8, color: accent),
                      ),
                    ),
                ],
              ),
            ),
          ),
              ),
              if (!_selecting)
                Positioned(
                  top: 0,
                  bottom: 0,
                  right: 2,
                  child: Center(
                    child: Semantics(
                      button: true,
                      label: 'Tab options',
                      child: GestureDetector(
                        behavior: HitTestBehavior.opaque,
                        onTap: () {
                          AurexHaptics.tick();
                          final liveIdx = ctrl.tabs.indexWhere((x) => x.id == t.id);
                          if (liveIdx >= 0) _openTabQuickActions(liveIdx, t);
                        },
                        child: SizedBox(
                          width: 38,
                          height: 38,
                          child: Center(
                            child: AppleIcon(
                              AppleIcons.moreVert,
                              size: 16,
                              color: p.textSecondary,
                            ),
                          ),
                        ),
                      ),
                    ),
                  ),
                ),
            ],
          ),
        ),
      ),
    );
  }

  Widget _buildSquareCard(int tabIdx, Map<int, TabGroup> groupMap, AurexPalette p, Color accent) {
    final ctrl = widget.ctrl;
    final t = ctrl.tabs[tabIdx];
    final isCurrent = tabIdx == ctrl.currentIndex;
    final isSplitSec = ctrl.splitTabId == t.id;
    final grp = t.groupId != null ? groupMap[t.groupId] : null;
    final isSel = _selectedIds.contains(t.id);
    final playingMedia = t.mediaState.playing;
    final host = t.isHome ? '' : hostOfUrl(t.url).replaceFirst('www.', '');
    final ink = t.incognito
        ? _kQtPrivatePurple
        : (grp != null ? Color(grp.colorValue) : accent);

    return DragSelectTarget<int>(
      controller: _dragSelect,
      id: t.id,
      child: _QuickSquareSwipeCard(
        key: ValueKey('qt_sq_${t.id}'),
        enabled: !_selecting && !_dragSelect.isDragging,
        onClose: () {
          final idx = ctrl.tabs.indexWhere((x) => x.id == t.id);
          if (idx >= 0) ctrl.closeTab(idx);
        },
        childBuilder: (armed) {
          final borderCol = isSel
              ? accent
              : (armed
                  ? p.bad.withValues(alpha: 0.85)
                  : (isCurrent && !_selecting
                      ? _kQtCurrentColor
                      : (isCurrent
                          ? _kQtCurrentColor.withValues(alpha: 0.35)
                          : (isSplitSec && !_selecting ? _kQtSplitColor : Colors.transparent))));
          final borderW = isSel ? 2.2 : (armed ? 2.0 : (isCurrent && !_selecting ? 2.0 : (isCurrent ? 1.0 : (isSplitSec && !_selecting ? 1.5 : 0.0))));
          final dotColor = isSplitSec
              ? _kQtSplitColor
              : (isCurrent ? _kQtCurrentColor : (grp != null ? ink : null));

          return AnimatedScale(
            scale: isSel ? 0.93 : 1.0,
            duration: const Duration(milliseconds: 190),
            curve: AurexMotion.easeSpring,
            child: GlowPress(
              radius: 22,
            haptic: false,
            onTap: () {
              AurexHaptics.tick();
              if (_selecting) {
                _toggleSel(t.id);
                return;
              }
              final liveIdx = ctrl.tabs.indexWhere((x) => x.id == t.id);
              if (liveIdx >= 0) ctrl.selectTab(liveIdx);
              Navigator.pop(context);
            },
            onLongPress: () => _startDragSelect(t.id),
            child: AnimatedContainer(
              duration: const Duration(milliseconds: 165),
              curve: Curves.easeOutCubic,
              width: 114,
              height: 148,
              decoration: BoxDecoration(
                borderRadius: BorderRadius.circular(20),
                border: borderW > 0 ? Border.all(color: borderCol, width: borderW) : null,
              ),
              child: ClipRRect(
                borderRadius: BorderRadius.circular(20 - (borderW > 0 ? 1.2 : 0)),
                child: Stack(
                  children: [
                    GlassSurface(
                      radius: 20 - (borderW > 0 ? 1.2 : 0),
                      variant: GlassVariant.grouped,
                      useBlur: false,
                      tint: isSel ? accent.withValues(alpha: 0.22) : null,
                      padding: const EdgeInsets.fromLTRB(5, 3, 4, 5),
                      child: Column(
                        children: [
                          SizedBox(
                            height: 20,
                            child: Row(
                              children: [
                                if (!_selecting && dotColor != null) ...[
                                  const SizedBox(width: 3),
                                  Container(
                                    width: 6,
                                    height: 6,
                                    decoration: BoxDecoration(shape: BoxShape.circle, color: dotColor),
                                  ),
                                  const SizedBox(width: 4),
                                ] else
                                  const SizedBox(width: 3),
                                Expanded(
                                  child: TabTitleMarquee(
                                    text: t.displayTitle,
                                    style: TextStyle(
                                      color: p.textPrimary,
                                      fontSize: 11,
                                      fontWeight: isCurrent ? FontWeight.w700 : FontWeight.w600,
                                      height: 1.1,
                                    ),
                                  ),
                                ),
                                AnimatedSwitcher(
                                  duration: const Duration(milliseconds: 160),
                                  switchInCurve: AurexMotion.easeSpring,
                                  switchOutCurve: AurexMotion.easeExit,
                                  transitionBuilder: (child, anim) => ScaleTransition(
                                    scale: anim,
                                    child: FadeTransition(opacity: anim, child: child),
                                  ),
                                  child: _selecting
                                      ? Padding(
                                          key: const ValueKey('qt_sq_sel'),
                                          padding: const EdgeInsets.only(left: 3),
                                          child: SelectDot(selected: isSel, accent: accent, size: 15),
                                        )
                                      : GlassIconButton(
                                          key: const ValueKey('qt_sq_cls'),
                                          icon: AppleIcons.close,
                                          semanticLabel: 'Close tab',
                                          size: 19,
                                          iconSize: 10,
                                          filled: false,
                                          onTap: () {
                                            AurexHaptics.tick();
                                            final idx = ctrl.tabs.indexWhere((x) => x.id == t.id);
                                            if (idx >= 0) ctrl.closeTab(idx);
                                          },
                                        ),
                                ),
                              ],
                            ),
                          ),
                          const SizedBox(height: 2),
                          Expanded(
                            child: ClipRRect(
                              borderRadius: BorderRadius.circular(13),
                              child: ValueListenableBuilder<int>(
                                valueListenable: ctrl.tabPreviewRevision,
                                builder: (_, __, ___) {
                                  final snap = t.isHome ? null : ctrl.tabSnapshotFor(t.id);
                                  if (snap != null) {
                                    return Stack(
                                      fit: StackFit.expand,
                                      children: [
                                        Image.memory(
                                          snap,
                                          fit: BoxFit.cover,
                                          alignment: Alignment.topCenter,
                                          cacheWidth: 360,
                                          gaplessPlayback: true,
                                          filterQuality: FilterQuality.medium,
                                        ),
                                        if (playingMedia || t.pinned || t.incognito)
                                          Positioned(
                                            right: 5,
                                            bottom: 5,
                                            child: Container(
                                              padding: const EdgeInsets.all(4),
                                              decoration: BoxDecoration(
                                                color: const Color(0xCC0D111C),
                                                shape: BoxShape.circle,
                                              ),
                                              child: AppleIcon(
                                                playingMedia
                                                    ? AppleIcons.audiotrack
                                                    : (t.pinned ? AppleIcons.star : AppleIcons.incognito),
                                                size: 10,
                                                color: playingMedia
                                                    ? _kQtSplitColor
                                                    : (t.pinned ? _kQtCurrentColor : ink),
                                              ),
                                            ),
                                          ),
                                      ],
                                    );
                                  }
                                  return Container(
                                    width: double.infinity,
                                    decoration: BoxDecoration(
                                      gradient: LinearGradient(
                                        begin: Alignment.topLeft,
                                        end: Alignment.bottomRight,
                                        colors: [
                                          ink.withValues(alpha: t.incognito ? 0.20 : (p.dark ? 0.14 : 0.10)),
                                          p.dark ? const Color(0xFF141824) : const Color(0xFFF2F5FB),
                                        ],
                                      ),
                                    ),
                                    padding: const EdgeInsets.symmetric(horizontal: 6),
                                    child: Column(
                                      mainAxisAlignment: MainAxisAlignment.center,
                                      children: [
                                        SiteBadge(
                                          host: t.isHome ? 'Aurex' : host,
                                          size: 32,
                                          letter: t.displayTitle,
                                        ),
                                        const SizedBox(height: 5),
                                        Row(
                                          mainAxisAlignment: MainAxisAlignment.center,
                                          mainAxisSize: MainAxisSize.min,
                                          children: [
                                            if (playingMedia) ...[
                                              const AppleIcon(AppleIcons.audiotrack, size: 10.5, color: _kQtSplitColor),
                                              const SizedBox(width: 3),
                                            ] else if (t.pinned) ...[
                                              const AppleIcon(AppleIcons.star, size: 10, color: _kQtCurrentColor),
                                              const SizedBox(width: 3),
                                            ] else if (t.incognito) ...[
                                              AppleIcon(AppleIcons.incognito, size: 10.5, color: ink),
                                              const SizedBox(width: 3),
                                            ],
                                            Flexible(
                                              child: Text(
                                                t.isHome ? (t.incognito ? 'Private' : 'Start') : host,
                                                style: TextStyle(
                                                  color: isCurrent && !_selecting ? _kQtCurrentColor : p.textSecondary,
                                                  fontSize: 10,
                                                  fontWeight: isCurrent && !_selecting ? FontWeight.w600 : FontWeight.w400,
                                                ),
                                                maxLines: 1,
                                                overflow: TextOverflow.ellipsis,
                                              ),
                                            ),
                                          ],
                                        ),
                                      ],
                                    ),
                                  );
                                },
                              ),
                            ),
                          ),
                        ],
                      ),
                    ),
                    if (!t.isHome && t.progress < 0.999)
                      Positioned(
                        left: 0,
                        right: 0,
                        bottom: 0,
                        child: FractionallySizedBox(
                          alignment: Alignment.centerLeft,
                          widthFactor: t.progress.clamp(0.05, 1.0),
                          child: Container(height: 1.8, color: accent),
                        ),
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
}

/// Vertical swipe UP/DOWN to close wrapper for QuickTabSquareCard
/// (exact 1:1 parity with Aurex-browser-old QuickTabSquareCard L3328-3439).
class _QuickSquareSwipeCard extends StatefulWidget {
  final bool enabled;
  final VoidCallback onClose;
  final Widget Function(bool armed) childBuilder;

  const _QuickSquareSwipeCard({
    super.key,
    required this.enabled,
    required this.onClose,
    required this.childBuilder,
  });

  @override
  State<_QuickSquareSwipeCard> createState() => _QuickSquareSwipeCardState();
}

class _QuickSquareSwipeCardState extends State<_QuickSquareSwipeCard> with SingleTickerProviderStateMixin {
  late final AnimationController _anim;
  double _dy = 0.0;
  bool _armed = false;
  bool _closing = false;

  static const double _thresh = 42.0;
  static const double _flickMin = 18.0;
  static const _springDesc = SpringDescription(mass: 1.0, stiffness: 520.0, damping: 31.0);

  @override
  void initState() {
    super.initState();
    _anim = AnimationController.unbounded(vsync: this)
      ..addListener(() {
        if (mounted) setState(() => _dy = _anim.value);
      });
  }

  @override
  void dispose() {
    _anim.dispose();
    super.dispose();
  }

  void _onDragStart(DragStartDetails _) {
    if (!widget.enabled || _closing) return;
    _anim.stop();
    AurexHaptics.dragStart();
  }

  void _onDragUpdate(DragUpdateDetails d) {
    if (!widget.enabled || _closing) return;
    final next = (_dy + d.delta.dy).clamp(-180.0, 180.0);
    final nowArmed = next.abs() >= _thresh;
    if (nowArmed != _armed) {
      _armed = nowArmed;
      if (nowArmed) {
        AurexHaptics.pageSnap();
      } else {
        AurexHaptics.tick();
      }
    }
    setState(() => _dy = next);
  }

  void _onDragEnd(DragEndDetails d) {
    if (!widget.enabled || _closing) return;
    final vy = d.velocity.pixelsPerSecond.dy;
    final flickClose = _dy.abs() >= _flickMin && vy.abs() >= 500.0 && (_dy * vy) > 0.0;
    final shouldClose = _dy.abs() >= _thresh || flickClose;
    if (shouldClose) {
      _closing = true;
      final dir = _dy >= 0.0 ? 1.0 : -1.0;
      AurexHaptics.destructive();
      _anim.value = _dy;
      _anim
          .animateTo(dir * 250.0, duration: const Duration(milliseconds: 145), curve: Curves.easeIn)
          .whenComplete(() {
        if (mounted) widget.onClose();
      });
    } else {
      _armed = false;
      _anim.animateWith(SpringSimulation(_springDesc, _dy, 0.0, vy));
    }
  }

  void _onDragCancel() {
    if (_closing) return;
    _armed = false;
    _anim.animateWith(SpringSimulation(_springDesc, _dy, 0.0, 0.0));
  }

  @override
  Widget build(BuildContext context) {
    final p = AurexPalette.of(context);
    final swipeFrac = (_dy.abs() / _thresh).clamp(0.0, 1.0);
    final cardAlpha = (1.0 - 0.62 * (_dy.abs() / 140.0).clamp(0.0, 1.0)).clamp(0.0, 1.0);
    final cardScale = 1.0 - 0.06 * swipeFrac;

    return GestureDetector(
      onVerticalDragStart: widget.enabled ? _onDragStart : null,
      onVerticalDragUpdate: widget.enabled ? _onDragUpdate : null,
      onVerticalDragEnd: widget.enabled ? _onDragEnd : null,
      onVerticalDragCancel: widget.enabled ? _onDragCancel : null,
      child: SizedBox(
        width: 114,
        height: 148,
        child: Stack(
          clipBehavior: Clip.none,
          children: [
            if (swipeFrac > 0.08)
              Positioned.fill(
                child: Container(
                  decoration: BoxDecoration(
                    color: p.bad.withValues(alpha: 0.14 + 0.18 * swipeFrac),
                    borderRadius: BorderRadius.circular(22),
                  ),
                  alignment: Alignment.center,
                  child: AnimatedScale(
                    scale: (0.76 + 0.24 * swipeFrac) * (_armed ? 1.24 : 1.0),
                    duration: const Duration(milliseconds: 140),
                    curve: Curves.easeOutBack,
                    child: Opacity(
                      opacity: swipeFrac,
                      child: Container(
                        width: 38,
                        height: 38,
                        decoration: BoxDecoration(
                          shape: BoxShape.circle,
                          color: _armed ? p.bad : p.bad.withValues(alpha: 0.24),
                        ),
                        alignment: Alignment.center,
                        child: AppleIcon(
                          AppleIcons.delete,
                          size: 19,
                          color: _armed ? Colors.white : p.badText,
                        ),
                      ),
                    ),
                  ),
                ),
              ),
            Transform.translate(
              offset: Offset(0, _dy),
              child: Transform.scale(
                scale: cardScale,
                child: cardAlpha >= 0.999
                    ? widget.childBuilder(_armed)
                    : Opacity(
                        opacity: cardAlpha,
                        child: widget.childBuilder(_armed),
                      ),
              ),
            ),
          ],
        ),
      ),
    );
  }
}
