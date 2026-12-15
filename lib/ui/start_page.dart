import 'package:flutter/material.dart';
import 'package:flutter/services.dart';
import 'package:uuid/uuid.dart';
import '../core/browser_controller.dart';
import '../core/browser_models.dart';
import 'aurex_player_screen.dart';
import 'glass_theme.dart';
import 'reader_view_screen.dart';

class AurexStartPage extends StatefulWidget {
  final BrowserController controller;
  final bool isPrivate;
  final VoidCallback onFocusSearch;
  final ValueChanged<String> onOpenUrl;
  final ValueChanged<String>? onQuickBangTap;
  final VoidCallback? onOpenFeeds;
  final VoidCallback? onOpenFocus;
  final VoidCallback? onOpenDoc;

  const AurexStartPage({
    super.key,
    required this.controller,
    required this.isPrivate,
    required this.onFocusSearch,
    required this.onOpenUrl,
    this.onQuickBangTap,
    this.onOpenFeeds,
    this.onOpenFocus,
    this.onOpenDoc,
  });

  @override
  State<AurexStartPage> createState() => _AurexStartPageState();
}

class _AurexStartPageState extends State<AurexStartPage> with WidgetsBindingObserver {
  String? _clipboardUrl;

  @override
  void initState() {
    super.initState();
    WidgetsBinding.instance.addObserver(this);
    _checkClipboardUrl();
  }

  @override
  void dispose() {
    WidgetsBinding.instance.removeObserver(this);
    super.dispose();
  }

  @override
  void didChangeAppLifecycleState(AppLifecycleState state) {
    if (state == AppLifecycleState.resumed) _checkClipboardUrl();
  }

  Future<void> _checkClipboardUrl() async {
    if (widget.isPrivate || !widget.controller.startPageWidgetsEnabled) return;
    try {
      final data = await Clipboard.getData(Clipboard.kTextPlain);
      final raw = (data?.text ?? '').trim();
      final isUrl = (raw.startsWith('http://') || raw.startsWith('https://')) && !raw.contains(' ') && raw.length <= 2048;
      if (mounted) {
        setState(() => _clipboardUrl = isUrl ? raw : null);
      }
    } catch (_) {}
  }

  String _greetingLabel() {
    final h = DateTime.now().hour;
    if (h < 5) return 'Late Night';
    if (h < 12) return 'Good Morning';
    if (h < 17) return 'Good Afternoon';
    if (h < 21) return 'Good Evening';
    return 'Good Night';
  }

  List<Color>? _presetGradientColors(StartWallpaperPreset preset) {
    switch (preset) {
      case StartWallpaperPreset.midnight:
        return const [Color(0xFF04060D), Color(0xFF0D1429), Color(0xFF050812)];
      case StartWallpaperPreset.aurora:
        return const [Color(0xFF081B26), Color(0xFF0F3D3E), Color(0xFF1E1B4B)];
      case StartWallpaperPreset.sunset:
        return const [Color(0xFF2B102F), Color(0xFF6B1D4A), Color(0xFF1F1638)];
      case StartWallpaperPreset.ocean:
        return const [Color(0xFF061A33), Color(0xFF0C4A6E), Color(0xFF082F49)];
      case StartWallpaperPreset.daybreak:
      case StartWallpaperPreset.custom:
        return null;
    }
  }

  Future<void> _addShortcutDialog(BuildContext context) async {
    final p = AurexPalette.of(context);
    final titleCtrl = TextEditingController();
    final urlCtrl = TextEditingController();
    final folderCtrl = TextEditingController(text: 'Quick Access');
    try {
      await showModalBottomSheet<void>(
        context: context,
        isScrollControlled: true,
        useSafeArea: true,
        backgroundColor: Colors.transparent,
        builder: (ctx) {
          final mq = MediaQuery.of(ctx);
          return Padding(
            padding: EdgeInsets.only(left: 14, right: 14, bottom: mq.viewInsets.bottom + 14),
            child: GlassCard(
              radius: AurexRadii.card,
              optical: true,
              padding: const EdgeInsets.all(18),
              child: Column(
                mainAxisSize: MainAxisSize.min,
                crossAxisAlignment: CrossAxisAlignment.start,
                children: [
                  Text('Add Shortcut', style: TextStyle(color: p.textPrimary, fontSize: 18, fontWeight: FontWeight.bold)),
                  const SizedBox(height: 12),
                  TextField(
                    controller: titleCtrl,
                    style: TextStyle(color: p.textPrimary),
                    decoration: InputDecoration(
                      labelText: 'Title',
                      labelStyle: TextStyle(color: p.textSecondary),
                      filled: true,
                      fillColor: p.dark ? Colors.white.withValues(alpha: 0.06) : const Color(0xFF0F172A).withValues(alpha: 0.05),
                      border: OutlineInputBorder(borderRadius: BorderRadius.circular(14), borderSide: BorderSide(color: p.separator)),
                    ),
                  ),
                  const SizedBox(height: 10),
                  TextField(
                    controller: urlCtrl,
                    style: TextStyle(color: p.textPrimary),
                    decoration: InputDecoration(
                      labelText: 'Website URL (e.g. github.com)',
                      labelStyle: TextStyle(color: p.textSecondary),
                      filled: true,
                      fillColor: p.dark ? Colors.white.withValues(alpha: 0.06) : const Color(0xFF0F172A).withValues(alpha: 0.05),
                      border: OutlineInputBorder(borderRadius: BorderRadius.circular(14), borderSide: BorderSide(color: p.separator)),
                    ),
                  ),
                  const SizedBox(height: 10),
                  TextField(
                    controller: folderCtrl,
                    style: TextStyle(color: p.textPrimary),
                    decoration: InputDecoration(
                      labelText: 'Folder',
                      labelStyle: TextStyle(color: p.textSecondary),
                      filled: true,
                      fillColor: p.dark ? Colors.white.withValues(alpha: 0.06) : const Color(0xFF0F172A).withValues(alpha: 0.05),
                      border: OutlineInputBorder(borderRadius: BorderRadius.circular(14), borderSide: BorderSide(color: p.separator)),
                    ),
                  ),
                  const SizedBox(height: 14),
                  SizedBox(
                    width: double.infinity,
                    child: TintedGlassButton(
                      label: 'Add to Start Page',
                      icon: Icons.add_rounded,
                      onTap: () {
                        final rawUrl = urlCtrl.text.trim();
                        if (rawUrl.isEmpty) return;
                        final resolved = widget.controller.resolveOmnibarInput(rawUrl);
                        final t = titleCtrl.text.trim().isNotEmpty
                            ? titleCtrl.text.trim()
                            : (Uri.tryParse(resolved)?.host.replaceFirst('www.', '') ?? rawUrl);
                        widget.controller.upsertBookmark(
                          BookmarkItem(
                            id: const Uuid().v4(),
                            title: t,
                            url: resolved,
                            folder: folderCtrl.text.trim().isNotEmpty ? folderCtrl.text.trim() : 'General',
                            showOnStartPage: true,
                            createdAtMs: DateTime.now().millisecondsSinceEpoch,
                          ),
                        );
                        Navigator.pop(ctx);
                      },
                    ),
                  ),
                ],
              ),
            ),
          );
        },
      );
    } finally {
      titleCtrl.dispose();
      urlCtrl.dispose();
      folderCtrl.dispose();
    }
  }

  @override
  Widget build(BuildContext context) {
    final p = AurexPalette.of(context);
    final controller = widget.controller;
    final isPrivate = widget.isPrivate;
    final shortcuts = controller.startPageShortcuts;
    final watchItems = isPrivate ? const <WatchHistoryItem>[] : controller.watchHistory.take(6).toList();
    final unreadArticles = isPrivate ? const <ReadingListItem>[] : controller.readingList.where((r) => !r.isRead).take(6).toList();
    final width = MediaQuery.sizeOf(context).width;
    final isWide = width >= 840;
    final crossCount = isWide ? 6 : 4;

    final presetGrad = isPrivate ? null : _presetGradientColors(controller.wallpaperPreset);
    final hasCustomPhoto = !isPrivate &&
        controller.wallpaperPreset == StartWallpaperPreset.custom &&
        controller.customWallpaperBytes != null;
    final showWidgets = !isPrivate && controller.startPageWidgetsEnabled;

    return Stack(
      fit: StackFit.expand,
      children: [
        if (hasCustomPhoto) ...[
          Image.memory(
            controller.customWallpaperBytes!,
            fit: BoxFit.cover,
            gaplessPlayback: true,
          ),
          ColoredBox(color: Colors.black.withValues(alpha: 0.44)),
        ] else if (presetGrad != null)
          DecoratedBox(
            decoration: BoxDecoration(
              gradient: LinearGradient(
                begin: Alignment.topLeft,
                end: Alignment.bottomRight,
                colors: presetGrad,
              ),
            ),
          ),

        Center(
          child: ConstrainedBox(
            constraints: const BoxConstraints(maxWidth: 740),
            child: ListView(
              padding: EdgeInsets.fromLTRB(20, isWide ? 40 : 28, 20, isWide ? 48 : 112),
              physics: const BouncingScrollPhysics(),
              children: [
                // Brand Hero + Greeting
                Center(
                  child: Column(
                    children: [
                      ClipRRect(
                        borderRadius: BorderRadius.circular(20),
                        child: Image.asset('assets/logo.png', width: 62, height: 62, fit: BoxFit.cover),
                      ),
                      const SizedBox(height: 12),
                      Text(
                        isPrivate ? 'Private Browsing' : (showWidgets ? _greetingLabel() : 'Aurex Browser'),
                        style: TextStyle(
                          color: hasCustomPhoto ? Colors.white : p.textPrimary,
                          fontSize: 25,
                          fontWeight: FontWeight.w800,
                          letterSpacing: -0.6,
                        ),
                      ),
                      const SizedBox(height: 6),
                      Container(
                        padding: const EdgeInsets.symmetric(horizontal: 13, vertical: 6),
                        decoration: BoxDecoration(
                          borderRadius: BorderRadius.circular(999),
                          color: (isPrivate ? p.purple : p.good).withValues(alpha: p.dark || hasCustomPhoto ? 0.22 : 0.12),
                          border: Border.all(
                            color: (isPrivate ? p.purple : p.good).withValues(alpha: 0.36),
                            width: 0.85,
                          ),
                        ),
                        child: Row(
                          mainAxisSize: MainAxisSize.min,
                          children: [
                            Icon(
                              isPrivate ? Icons.visibility_off_rounded : Icons.shield_rounded,
                              size: 14.5,
                              color: isPrivate ? p.purple : p.goodText,
                            ),
                            const SizedBox(width: 6),
                            Text(
                              isPrivate
                                  ? 'Zero history · Ephemeral cookies'
                                  : (controller.adBlockEnabled
                                      ? 'Aurex Shield ON · ${controller.totalAdsBlocked} blocked · ${controller.totalHttpsUpgrades} HTTPS'
                                      : 'Aurex Shield Paused'),
                              style: TextStyle(
                                color: hasCustomPhoto ? Colors.white : (isPrivate ? p.textPrimary : p.goodText),
                                fontSize: 12,
                                fontWeight: FontWeight.w600,
                              ),
                            ),
                          ],
                        ),
                      ),
                    ],
                  ),
                ),

                const SizedBox(height: 20),

                // Quick Search Capsule
                GlassCard(
                  radius: AurexRadii.capsule,
                  padding: const EdgeInsets.symmetric(horizontal: 16, vertical: 13),
                  onTap: widget.onFocusSearch,
                  child: Row(
                    children: [
                      Icon(Icons.search_rounded, color: p.accent, size: 21),
                      const SizedBox(width: 11),
                      Expanded(
                        child: Text(
                          'Search ${controller.searchEngine.label}, URL, or !bang…',
                          style: TextStyle(color: p.textTertiary, fontSize: 14.5),
                        ),
                      ),
                      Icon(Icons.arrow_forward_rounded, color: p.textTertiary, size: 18),
                    ],
                  ),
                ),

                // 1-Tap Quick-Bang & Power Tools Strip
                if (showWidgets) ...[
                  const SizedBox(height: 12),
                  SizedBox(
                    height: 34,
                    child: ListView(
                      scrollDirection: Axis.horizontal,
                      children: [
                        ...const [
                          ('!yt ', 'YouTube', Icons.play_arrow_rounded),
                          ('!gh ', 'GitHub', Icons.code_rounded),
                          ('!lc ', 'LeetCode', Icons.terminal_rounded),
                          ('!w ', 'Wiki', Icons.menu_book_rounded),
                        ].map((b) => Padding(
                              padding: const EdgeInsets.only(right: 7),
                              child: GestureDetector(
                                onTap: () => widget.onQuickBangTap?.call(b.$1),
                                child: Container(
                                  padding: const EdgeInsets.symmetric(horizontal: 11),
                                  alignment: Alignment.center,
                                  decoration: BoxDecoration(
                                    borderRadius: BorderRadius.circular(999),
                                    color: p.glass.withValues(alpha: p.dark ? 0.72 : 0.86),
                                    border: Border.all(color: p.separator),
                                  ),
                                  child: Row(
                                    mainAxisSize: MainAxisSize.min,
                                    children: [
                                      Icon(b.$3, size: 14, color: p.accent),
                                      const SizedBox(width: 5),
                                      Text(b.$2, style: TextStyle(color: p.textPrimary, fontSize: 11.8, fontWeight: FontWeight.w600)),
                                    ],
                                  ),
                                ),
                              ),
                            )),
                        if (widget.onOpenFeeds != null)
                          Padding(
                            padding: const EdgeInsets.only(right: 7),
                            child: GestureDetector(
                              onTap: widget.onOpenFeeds,
                              child: Container(
                                padding: const EdgeInsets.symmetric(horizontal: 11),
                                alignment: Alignment.center,
                                decoration: BoxDecoration(
                                  borderRadius: BorderRadius.circular(999),
                                  color: p.warn.withValues(alpha: p.dark ? 0.18 : 0.12),
                                  border: Border.all(color: p.warn.withValues(alpha: 0.35)),
                                ),
                                child: Row(
                                  mainAxisSize: MainAxisSize.min,
                                  children: [
                                    Icon(Icons.rss_feed_rounded, size: 14, color: p.warn),
                                    const SizedBox(width: 5),
                                    Text('Feeds', style: TextStyle(color: p.textPrimary, fontSize: 11.8, fontWeight: FontWeight.w700)),
                                  ],
                                ),
                              ),
                            ),
                          ),
                        if (widget.onOpenFocus != null)
                          Padding(
                            padding: const EdgeInsets.only(right: 7),
                            child: GestureDetector(
                              onTap: widget.onOpenFocus,
                              child: Container(
                                padding: const EdgeInsets.symmetric(horizontal: 11),
                                alignment: Alignment.center,
                                decoration: BoxDecoration(
                                  borderRadius: BorderRadius.circular(999),
                                  color: p.good.withValues(alpha: p.dark ? 0.18 : 0.12),
                                  border: Border.all(color: p.good.withValues(alpha: 0.35)),
                                ),
                                child: Row(
                                  mainAxisSize: MainAxisSize.min,
                                  children: [
                                    Icon(Icons.self_improvement_rounded, size: 14, color: p.goodText),
                                    const SizedBox(width: 5),
                                    Text('Focus', style: TextStyle(color: p.textPrimary, fontSize: 11.8, fontWeight: FontWeight.w700)),
                                  ],
                                ),
                              ),
                            ),
                          ),
                        if (widget.onOpenDoc != null)
                          GestureDetector(
                            onTap: widget.onOpenDoc,
                            child: Container(
                              padding: const EdgeInsets.symmetric(horizontal: 11),
                              alignment: Alignment.center,
                              decoration: BoxDecoration(
                                borderRadius: BorderRadius.circular(999),
                                color: p.indigo.withValues(alpha: p.dark ? 0.18 : 0.12),
                                border: Border.all(color: p.indigo.withValues(alpha: 0.35)),
                              ),
                              child: Row(
                                mainAxisSize: MainAxisSize.min,
                                children: [
                                  Icon(Icons.description_rounded, size: 14, color: p.indigo),
                                  const SizedBox(width: 5),
                                  Text('Open Doc', style: TextStyle(color: p.textPrimary, fontSize: 11.8, fontWeight: FontWeight.w700)),
                                ],
                              ),
                            ),
                          ),
                      ],
                    ),
                  ),
                ],

                // Instant Clipboard "Open Copied Link" Pill (100% local)
                if (showWidgets && _clipboardUrl != null) ...[
                  const SizedBox(height: 12),
                  GlassCard(
                    radius: 18,
                    padding: const EdgeInsets.symmetric(horizontal: 12, vertical: 9),
                    onTap: () {
                      final u = _clipboardUrl!;
                      setState(() => _clipboardUrl = null);
                      widget.onOpenUrl(u);
                    },
                    child: Row(
                      children: [
                        SquircleIcon(icon: Icons.content_paste_go_rounded, color: p.accent, size: 30),
                        const SizedBox(width: 10),
                        Expanded(
                          child: Column(
                            crossAxisAlignment: CrossAxisAlignment.start,
                            children: [
                              Text('Open Copied Link', style: TextStyle(color: p.accent, fontSize: 11.5, fontWeight: FontWeight.w700)),
                              Text(
                                _clipboardUrl!,
                                maxLines: 1,
                                overflow: TextOverflow.ellipsis,
                                style: TextStyle(color: p.textPrimary, fontSize: 12.8, fontWeight: FontWeight.w600),
                              ),
                            ],
                          ),
                        ),
                        GestureDetector(
                          onTap: () => setState(() => _clipboardUrl = null),
                          child: Padding(
                            padding: const EdgeInsets.all(4),
                            child: Icon(Icons.close_rounded, size: 17, color: p.textTertiary),
                          ),
                        ),
                      ],
                    ),
                  ),
                ],

                // Compact Privacy & Activity Stats Strip
                if (showWidgets && (controller.totalAdsBlocked > 0 || controller.totalTrackersStripped > 0 || controller.readingList.isNotEmpty)) ...[
                  const SizedBox(height: 14),
                  GlassCard(
                    radius: 18,
                    padding: const EdgeInsets.symmetric(horizontal: 12, vertical: 10),
                    child: Row(
                      children: [
                        Expanded(
                          child: _MiniStat(value: '${controller.totalAdsBlocked}', label: 'Blocked', color: p.goodText),
                        ),
                        Container(width: 0.7, height: 26, color: p.separator),
                        Expanded(
                          child: _MiniStat(value: '${controller.totalTrackersStripped}', label: 'Cleaned', color: p.teal),
                        ),
                        Container(width: 0.7, height: 26, color: p.separator),
                        Expanded(
                          child: _MiniStat(value: '${controller.unreadReadingCount}', label: 'Unread', color: p.accent),
                        ),
                        Container(width: 0.7, height: 26, color: p.separator),
                        Expanded(
                          child: _MiniStat(value: '${controller.pageNotes.length + controller.webHighlights.length}', label: 'Notes', color: p.warnText),
                        ),
                      ],
                    ),
                  ),
                ],

                // Offline Reading List Strip (unread articles saved for later)
                if (unreadArticles.isNotEmpty) ...[
                  const SizedBox(height: 22),
                  Text(
                    'READING LIST · OFFLINE',
                    style: TextStyle(
                      color: hasCustomPhoto ? Colors.white70 : p.textSecondary,
                      fontSize: 11.5,
                      fontWeight: FontWeight.w700,
                      letterSpacing: 0.6,
                    ),
                  ),
                  const SizedBox(height: 10),
                  SizedBox(
                    height: 82,
                    child: ListView.separated(
                      scrollDirection: Axis.horizontal,
                      itemCount: unreadArticles.length,
                      separatorBuilder: (_, __) => const SizedBox(width: 10),
                      itemBuilder: (ctx, i) {
                        final r = unreadArticles[i];
                        return SizedBox(
                          width: 224,
                          child: GlassCard(
                            radius: 16,
                            padding: const EdgeInsets.all(10),
                            onTap: () => Navigator.push(
                              context,
                              MaterialPageRoute(
                                builder: (_) => ReaderViewScreen(
                                  article: r.toArticle(),
                                  glowStrength: controller.bgGlow,
                                ),
                              ),
                            ),
                            child: Column(
                              crossAxisAlignment: CrossAxisAlignment.start,
                              children: [
                                Row(
                                  children: [
                                    SquircleIcon(icon: Icons.menu_book_rounded, color: p.teal, size: 26),
                                    const SizedBox(width: 8),
                                    Expanded(
                                      child: Text(
                                        r.title,
                                        maxLines: 1,
                                        overflow: TextOverflow.ellipsis,
                                        style: TextStyle(color: p.textPrimary, fontSize: 12.8, fontWeight: FontWeight.w700),
                                      ),
                                    ),
                                  ],
                                ),
                                const Spacer(),
                                Text(
                                  '${r.siteName.isNotEmpty ? '${r.siteName} · ' : ''}${r.readMinutes} min read',
                                  maxLines: 1,
                                  overflow: TextOverflow.ellipsis,
                                  style: TextStyle(color: p.textSecondary, fontSize: 11.2),
                                ),
                              ],
                            ),
                          ),
                        );
                      },
                    ),
                  ),
                ],

                // Continue Watching Strip
                if (watchItems.isNotEmpty) ...[
                  const SizedBox(height: 22),
                  Text(
                    'CONTINUE WATCHING',
                    style: TextStyle(
                      color: hasCustomPhoto ? Colors.white70 : p.textSecondary,
                      fontSize: 11.5,
                      fontWeight: FontWeight.w700,
                      letterSpacing: 0.6,
                    ),
                  ),
                  const SizedBox(height: 10),
                  SizedBox(
                    height: 82,
                    child: ListView.separated(
                      scrollDirection: Axis.horizontal,
                      itemCount: watchItems.length,
                      separatorBuilder: (_, __) => const SizedBox(width: 10),
                      itemBuilder: (ctx, i) {
                        final w = watchItems[i];
                        return SizedBox(
                          width: 210,
                          child: GlassCard(
                            radius: 16,
                            padding: const EdgeInsets.all(10),
                            onTap: () => Navigator.push(
                              context,
                              MaterialPageRoute(
                                builder: (_) => AurexPlayerScreen(
                                  controller: controller,
                                  mediaUrl: w.url,
                                  title: w.title,
                                  kind: w.kind,
                                  isPrivate: isPrivate,
                                  startPositionSec: w.positionSec,
                                ),
                              ),
                            ),
                            child: Column(
                              crossAxisAlignment: CrossAxisAlignment.start,
                              children: [
                                Row(
                                  children: [
                                    SquircleIcon(icon: Icons.play_arrow_rounded, color: p.purple, size: 26),
                                    const SizedBox(width: 8),
                                    Expanded(
                                      child: Text(
                                        w.title,
                                        maxLines: 1,
                                        overflow: TextOverflow.ellipsis,
                                        style: TextStyle(color: p.textPrimary, fontSize: 12.8, fontWeight: FontWeight.w700),
                                      ),
                                    ),
                                  ],
                                ),
                                const Spacer(),
                                ClipRRect(
                                  borderRadius: BorderRadius.circular(999),
                                  child: LinearProgressIndicator(
                                    value: w.progress,
                                    minHeight: 4,
                                    backgroundColor: p.separator,
                                    valueColor: AlwaysStoppedAnimation(p.purple),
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

                const SizedBox(height: 24),

                // Speed-Dial Header
                Row(
                  children: [
                    Text(
                      'FAVORITES',
                      style: TextStyle(
                        color: hasCustomPhoto ? Colors.white70 : p.textSecondary,
                        fontSize: 11.5,
                        fontWeight: FontWeight.w700,
                        letterSpacing: 0.6,
                      ),
                    ),
                    const Spacer(),
                    GlowPress(
                      onTap: () => _addShortcutDialog(context),
                      child: Padding(
                        padding: const EdgeInsets.symmetric(horizontal: 6, vertical: 4),
                        child: Row(
                          children: [
                            Icon(Icons.add_rounded, color: p.accent, size: 16),
                            const SizedBox(width: 3),
                            Text('Add', style: TextStyle(color: p.accent, fontSize: 12.5, fontWeight: FontWeight.w700)),
                          ],
                        ),
                      ),
                    ),
                  ],
                ),
                const SizedBox(height: 12),

                // Responsive Speed-Dial Grid
                GridView.builder(
                  shrinkWrap: true,
                  physics: const NeverScrollableScrollPhysics(),
                  gridDelegate: SliverGridDelegateWithFixedCrossAxisCount(
                    crossAxisCount: crossCount,
                    crossAxisSpacing: 12,
                    mainAxisSpacing: 14,
                    childAspectRatio: 0.86,
                  ),
                  itemCount: shortcuts.length,
                  itemBuilder: (context, idx) {
                    final item = shortcuts[idx];
                    return GlowPress(
                      pressScale: 0.92,
                      onTap: () => widget.onOpenUrl(item.url),
                      child: Column(
                        mainAxisSize: MainAxisSize.min,
                        children: [
                          GlassCard(
                            radius: 18,
                            padding: const EdgeInsets.all(10),
                            child: SiteFaviconAvatar(
                              host: item.host,
                              title: item.title,
                              size: 38,
                              radius: 11,
                            ),
                          ),
                          const SizedBox(height: 6),
                          Text(
                            item.title,
                            maxLines: 1,
                            overflow: TextOverflow.ellipsis,
                            style: TextStyle(
                              color: hasCustomPhoto ? Colors.white : p.textPrimary,
                              fontSize: 12,
                              fontWeight: FontWeight.w500,
                            ),
                          ),
                        ],
                      ),
                    );
                  },
                ),
              ],
            ),
          ),
        ),
      ],
    );
  }
}

class _MiniStat extends StatelessWidget {
  final String value;
  final String label;
  final Color color;

  const _MiniStat({required this.value, required this.label, required this.color});

  @override
  Widget build(BuildContext context) {
    final p = AurexPalette.of(context);
    return Column(
      mainAxisSize: MainAxisSize.min,
      children: [
        Text(value, style: TextStyle(color: color, fontSize: 15.5, fontWeight: FontWeight.w800)),
        Text(label, style: TextStyle(color: p.textSecondary, fontSize: 10.5, fontWeight: FontWeight.w600)),
      ],
    );
  }
}
