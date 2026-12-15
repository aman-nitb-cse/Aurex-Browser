import 'package:flutter/material.dart';
import '../core/browser_controller.dart';
import 'glass_theme.dart';

/// Built-in RSS & Atom Feed Reader (auto-discovers feeds on current site, syncs subscriptions in AXB4).
Future<void> showFeedsSheet(
  BuildContext context,
  BrowserController controller, {
  required void Function(String msg) onToast,
}) async {
  var tabIdx = 0; // 0 = Articles, 1 = Subscriptions
  if (controller.feedSubscriptions.isNotEmpty && controller.feedArticles.isEmpty && !controller.feedsLoading) {
    controller.refreshAllFeeds();
  }

  Future<void> promptAddFeed(BuildContext ctx) async {
    final p = AurexPalette.of(ctx);
    final urlCtrl = TextEditingController(text: 'https://');
    try {
      final url = await showDialog<String>(
        context: ctx,
        builder: (dCtx) => AlertDialog(
          backgroundColor: p.dark ? const Color(0xFF1A2030) : Colors.white,
          shape: RoundedRectangleBorder(borderRadius: BorderRadius.circular(24)),
          title: Text('Subscribe to RSS / Atom Feed', style: TextStyle(color: p.textPrimary, fontWeight: FontWeight.bold)),
          content: TextField(
            controller: urlCtrl,
            autofocus: true,
            style: TextStyle(color: p.textPrimary),
            decoration: InputDecoration(
              labelText: 'Feed URL (e.g. https://hnrss.org/frontpage)',
              labelStyle: TextStyle(color: p.textSecondary),
            ),
          ),
          actions: [
            TextButton(onPressed: () => Navigator.pop(dCtx), child: const Text('Cancel')),
            TextButton(
              onPressed: () => Navigator.pop(dCtx, urlCtrl.text.trim()),
              child: Text('Subscribe', style: TextStyle(color: p.accent, fontWeight: FontWeight.w700)),
            ),
          ],
        ),
      );
      if (url != null && url.isNotEmpty) {
        onToast('Fetching feed…');
        final ok = await controller.subscribeFeed(url);
        onToast(ok ? 'Subscribed to feed ✓' : 'Could not fetch feed URL');
      }
    } finally {
      urlCtrl.dispose();
    }
  }

  const starterFeeds = [
    ('Hacker News', 'https://hnrss.org/frontpage'),
    ('Flutter Blog', 'https://medium.com/feed/flutter'),
    ('GitHub Blog', 'https://github.blog/feed/'),
    ('The Verge', 'https://www.theverge.com/rss/index.xml'),
  ];

  await showModalBottomSheet<void>(
    context: context,
    isScrollControlled: true,
    useSafeArea: true,
    backgroundColor: Colors.transparent,
    builder: (ctx) => StatefulBuilder(
      builder: (ctx, setSheetState) => AnimatedBuilder(
        animation: controller,
        builder: (ctx, _) {
          final p = AurexPalette.of(ctx);
          final mq = MediaQuery.of(ctx);
          final discovered = controller.activeTab.discoveredFeeds;

          return Padding(
            padding: const EdgeInsets.fromLTRB(12, 8, 12, 14),
            child: ConstrainedBox(
              constraints: BoxConstraints(maxHeight: mq.size.height * 0.85),
              child: GlassCard(
                radius: AurexRadii.window,
                optical: true,
                opacityOverride: p.dark ? 0.92 : 0.96,
                padding: const EdgeInsets.fromLTRB(16, 12, 16, 14),
                child: Column(
                  mainAxisSize: MainAxisSize.min,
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
                        SquircleIcon(icon: Icons.rss_feed_rounded, color: p.warn, size: 34),
                        const SizedBox(width: 10),
                        Expanded(
                          child: Column(
                            crossAxisAlignment: CrossAxisAlignment.start,
                            children: [
                              Text('Aurex Feeds', style: TextStyle(color: p.textPrimary, fontSize: 16.5, fontWeight: FontWeight.w800)),
                              Text('${controller.feedSubscriptions.length} subscriptions · RSS & Atom', style: TextStyle(color: p.textSecondary, fontSize: 11.5)),
                            ],
                          ),
                        ),
                        GlassIconButton(
                          icon: Icons.refresh_rounded,
                          size: 36,
                          iconSize: 19,
                          tooltip: 'Refresh Feeds',
                          onTap: controller.feedsLoading ? null : () => controller.refreshAllFeeds(),
                        ),
                        const SizedBox(width: 6),
                        GlassIconButton(
                          icon: Icons.add_rounded,
                          size: 36,
                          iconSize: 20,
                          accent: true,
                          tooltip: 'Add Feed URL',
                          onTap: () => promptAddFeed(ctx),
                        ),
                      ],
                    ),

                    // Auto-Discovered Feed Banner on Current Webpage
                    if (discovered.isNotEmpty) ...[
                      const SizedBox(height: 10),
                      GlassCard(
                        radius: 16,
                        padding: const EdgeInsets.symmetric(horizontal: 12, vertical: 9),
                        child: Row(
                          children: [
                            Icon(Icons.sensors_rounded, color: p.goodText, size: 19),
                            const SizedBox(width: 8),
                            Expanded(
                              child: Column(
                                crossAxisAlignment: CrossAxisAlignment.start,
                                children: [
                                  Text('Feed found on this page', style: TextStyle(color: p.goodText, fontSize: 11.5, fontWeight: FontWeight.w700)),
                                  Text(discovered.first.title, maxLines: 1, overflow: TextOverflow.ellipsis, style: TextStyle(color: p.textPrimary, fontSize: 12.8, fontWeight: FontWeight.w600)),
                                ],
                              ),
                            ),
                            const SizedBox(width: 8),
                            TintedGlassButton(
                              label: 'Follow',
                              height: 32,
                              onTap: () async {
                                final ok = await controller.subscribeFeed(discovered.first.url, title: discovered.first.title);
                                onToast(ok ? 'Following ${discovered.first.title} ✓' : 'Could not follow feed');
                              },
                            ),
                          ],
                        ),
                      ),
                    ],

                    const SizedBox(height: 10),
                    GlassSegmented(
                      options: [
                        'Articles (${controller.feedArticles.length})',
                        'Sources (${controller.feedSubscriptions.length})',
                      ],
                      selectedIndex: tabIdx,
                      onSelected: (i) => setSheetState(() => tabIdx = i),
                    ),
                    const SizedBox(height: 10),

                    if (controller.feedsLoading)
                      Padding(
                        padding: const EdgeInsets.symmetric(vertical: 30),
                        child: CircularProgressIndicator(color: p.accent),
                      )
                    else if (controller.feedSubscriptions.isEmpty)
                      Padding(
                        padding: const EdgeInsets.symmetric(vertical: 16),
                        child: Column(
                          mainAxisSize: MainAxisSize.min,
                          children: [
                            Text(
                              'Follow blogs & news without algorithms or ads',
                              textAlign: TextAlign.center,
                              style: TextStyle(color: p.textSecondary, fontSize: 13),
                            ),
                            const SizedBox(height: 12),
                            Wrap(
                              spacing: 8,
                              runSpacing: 8,
                              alignment: WrapAlignment.center,
                              children: starterFeeds.map((sf) {
                                return GlowPress(
                                  onTap: () async {
                                    onToast('Subscribing to ${sf.$1}…');
                                    await controller.subscribeFeed(sf.$2, title: sf.$1);
                                  },
                                  child: Container(
                                    padding: const EdgeInsets.symmetric(horizontal: 12, vertical: 8),
                                    decoration: BoxDecoration(
                                      borderRadius: BorderRadius.circular(999),
                                      color: p.warn.withValues(alpha: p.dark ? 0.18 : 0.12),
                                      border: Border.all(color: p.warn.withValues(alpha: 0.35)),
                                    ),
                                    child: Text('+ ${sf.$1}', style: TextStyle(color: p.textPrimary, fontSize: 12.2, fontWeight: FontWeight.w700)),
                                  ),
                                );
                              }).toList(),
                            ),
                          ],
                        ),
                      )
                    else if (tabIdx == 0)
                      Flexible(
                        child: controller.feedArticles.isEmpty
                            ? Center(child: Text('Tap Refresh to load latest posts', style: TextStyle(color: p.textTertiary)))
                            : ListView.builder(
                                shrinkWrap: true,
                                itemCount: controller.feedArticles.length,
                                itemBuilder: (_, idx) {
                                  final a = controller.feedArticles[idx];
                                  return Padding(
                                    padding: const EdgeInsets.only(bottom: 8),
                                    child: GlassCard(
                                      radius: 16,
                                      padding: const EdgeInsets.all(12),
                                      onTap: () {
                                        Navigator.pop(ctx);
                                        controller.openNewTab(url: a.url, isPrivate: controller.activeTab.isPrivate);
                                      },
                                      child: Column(
                                        crossAxisAlignment: CrossAxisAlignment.start,
                                        children: [
                                          Row(
                                            children: [
                                              SiteFaviconAvatar(host: a.host, title: a.feedTitle, size: 22, radius: 6),
                                              const SizedBox(width: 8),
                                              Expanded(
                                                child: Text(
                                                  '${a.feedTitle}${a.publishedLabel.isNotEmpty ? ' · ${a.publishedLabel}' : ''}',
                                                  maxLines: 1,
                                                  overflow: TextOverflow.ellipsis,
                                                  style: TextStyle(color: p.accent, fontSize: 11.2, fontWeight: FontWeight.w700),
                                                ),
                                              ),
                                            ],
                                          ),
                                          const SizedBox(height: 5),
                                          Text(
                                            a.title,
                                            maxLines: 2,
                                            overflow: TextOverflow.ellipsis,
                                            style: TextStyle(color: p.textPrimary, fontSize: 13.8, fontWeight: FontWeight.w700, height: 1.3),
                                          ),
                                          if (a.summary.isNotEmpty) ...[
                                            const SizedBox(height: 4),
                                            Text(
                                              a.summary,
                                              maxLines: 2,
                                              overflow: TextOverflow.ellipsis,
                                              style: TextStyle(color: p.textSecondary, fontSize: 12, height: 1.35),
                                            ),
                                          ],
                                        ],
                                      ),
                                    ),
                                  );
                                },
                              ),
                      )
                    else
                      Flexible(
                        child: ListView.builder(
                          shrinkWrap: true,
                          itemCount: controller.feedSubscriptions.length,
                          itemBuilder: (_, idx) {
                            final s = controller.feedSubscriptions[idx];
                            return Padding(
                              padding: const EdgeInsets.only(bottom: 8),
                              child: GlassCard(
                                radius: 16,
                                padding: const EdgeInsets.symmetric(horizontal: 12, vertical: 9),
                                child: Row(
                                  children: [
                                    SiteFaviconAvatar(host: s.host, title: s.title, size: 32, radius: 9),
                                    const SizedBox(width: 10),
                                    Expanded(
                                      child: Column(
                                        crossAxisAlignment: CrossAxisAlignment.start,
                                        children: [
                                          Text(s.title, maxLines: 1, overflow: TextOverflow.ellipsis, style: TextStyle(color: p.textPrimary, fontSize: 13.8, fontWeight: FontWeight.w700)),
                                          Text(s.feedUrl, maxLines: 1, overflow: TextOverflow.ellipsis, style: TextStyle(color: p.textSecondary, fontSize: 11.2)),
                                        ],
                                      ),
                                    ),
                                    IconButton(
                                      icon: Icon(Icons.delete_outline_rounded, color: p.badText, size: 19),
                                      onPressed: () => controller.unsubscribeFeed(s.id),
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
        },
      ),
    ),
  );
}
