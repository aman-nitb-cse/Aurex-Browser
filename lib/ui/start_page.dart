import 'package:flutter/material.dart';
import 'package:uuid/uuid.dart';
import '../core/browser_controller.dart';
import '../core/browser_models.dart';
import 'aurex_player_screen.dart';
import 'glass_theme.dart';

class AurexStartPage extends StatelessWidget {
  final BrowserController controller;
  final bool isPrivate;
  final VoidCallback onFocusSearch;
  final ValueChanged<String> onOpenUrl;

  const AurexStartPage({
    super.key,
    required this.controller,
    required this.isPrivate,
    required this.onFocusSearch,
    required this.onOpenUrl,
  });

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
                        final resolved = controller.resolveOmnibarInput(rawUrl);
                        final t = titleCtrl.text.trim().isNotEmpty
                            ? titleCtrl.text.trim()
                            : (Uri.tryParse(resolved)?.host.replaceFirst('www.', '') ?? rawUrl);
                        controller.upsertBookmark(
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
    final shortcuts = controller.startPageShortcuts;
    final watchItems = isPrivate ? const <WatchHistoryItem>[] : controller.watchHistory.take(6).toList();
    final width = MediaQuery.sizeOf(context).width;
    final isWide = width >= 840;
    final crossCount = isWide ? 6 : 4;

    final presetGrad = isPrivate ? null : _presetGradientColors(controller.wallpaperPreset);
    final hasCustomPhoto = !isPrivate &&
        controller.wallpaperPreset == StartWallpaperPreset.custom &&
        controller.customWallpaperBytes != null;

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
            constraints: const BoxConstraints(maxWidth: 720),
            child: ListView(
              padding: EdgeInsets.fromLTRB(20, isWide ? 48 : 30, 20, isWide ? 48 : 112),
              physics: const BouncingScrollPhysics(),
              children: [
                // Brand Hero
                Center(
                  child: Column(
                    children: [
                      ClipRRect(
                        borderRadius: BorderRadius.circular(20),
                        child: Image.asset('assets/logo.png', width: 64, height: 64, fit: BoxFit.cover),
                      ),
                      const SizedBox(height: 12),
                      Text(
                        isPrivate ? 'Private Browsing' : 'Aurex Browser',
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
                                      ? 'Aurex Shield ON · ${controller.totalAdsBlocked} blocked'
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

                const SizedBox(height: 22),

                // Quick Search Capsule
                GlassCard(
                  radius: AurexRadii.capsule,
                  padding: const EdgeInsets.symmetric(horizontal: 16, vertical: 13),
                  onTap: onFocusSearch,
                  child: Row(
                    children: [
                      Icon(Icons.search_rounded, color: p.accent, size: 21),
                      const SizedBox(width: 11),
                      Expanded(
                        child: Text(
                          'Search ${controller.searchEngine.label} or enter address',
                          style: TextStyle(color: p.textTertiary, fontSize: 14.5),
                        ),
                      ),
                      Icon(Icons.arrow_forward_rounded, color: p.textTertiary, size: 18),
                    ],
                  ),
                ),

                // Continue Watching Strip
                if (watchItems.isNotEmpty) ...[
                  const SizedBox(height: 24),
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

                // Favorites Header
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

                // Favorites Speed-Dial Grid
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
                      onTap: () => onOpenUrl(item.url),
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
