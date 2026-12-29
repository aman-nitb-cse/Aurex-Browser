import 'package:flutter_test/flutter_test.dart';
import 'package:shared_preferences/shared_preferences.dart';
import 'package:aurex_browser/core/browser_models.dart';
import 'package:aurex_browser/core/engines/ad_blocker_engine.dart';
import 'package:aurex_browser/core/engines/full_text_history_engine.dart';
import 'package:aurex_browser/core/engines/privacy_engine.dart';
import 'package:aurex_browser/core/engines/spaces_fireproof_engine.dart';
import 'package:aurex_browser/core/engines/sync_backup_engine.dart';
import 'package:aurex_browser/core/engines/webhook_actions_engine.dart';

void main() {
  TestWidgetsFlutterBinding.ensureInitialized();

  group('Priority 1: Spaces & Fireproofing', () {
    test('normalizes hosts, creates spaces, and toggles fireproof whitelist', () async {
      SharedPreferences.setMockInitialValues({});
      final sp = await SharedPreferences.getInstance();
      final engine = SpacesFireproofEngine();
      await engine.load(sp);

      expect(engine.spaces.length, greaterThanOrEqualTo(3));
      expect(engine.activeSpaceId, 'personal');

      final custom = await engine.createSpace(name: 'Study', colorArgb: 0xFF30D158);
      await engine.selectSpace(custom.id);
      expect(engine.activeSpaceId, custom.id);
      expect(engine.activeSpace.profileName, startsWith('AurexSpace_'));

      final siteUrl = Uri.https('www.example.org', '/dashboard').toString();
      expect(SpacesFireproofEngine.normalizeHost(siteUrl), 'example.org');
      expect(engine.isFireproofed(siteUrl), isFalse);

      await engine.toggleFireproof(siteUrl);
      expect(engine.isFireproofed(siteUrl), isTrue);

      await engine.toggleFireproof(siteUrl);
      expect(engine.isFireproofed(siteUrl), isFalse);
    });
  });

  group('Priority 2: Next-Gen Adblock, Cookie Auto-Dismiss & Bounce Defense', () {
    test('includes HaGeZi Multi PRO, Fanboy Cookie Notices & uBlock Annoyances', () {
      final ids = AdBlockerEngine.builtinLists.map((l) => l.id).toSet();
      expect(ids.contains('hagezi_pro'), isTrue);
      expect(ids.contains('fanboy_cookies'), isTrue);
      expect(ids.contains('ubo_annoyances'), isTrue);
    });

    test('unwraps bounce redirect trackers and exposes cookie banner dismiss JS', () {
      final destination = Uri.https('news.example.com', '/story', {'id': '42'}).toString();
      final bounce = Uri.https('l.facebook.com', '/l.php', {'u': destination}).toString();
      final unwrapped = PrivacyUrlSanitizer.unwrapBounceRedirect(bounce);
      expect(unwrapped, destination);

      expect(PrivacyScripts.cookieBannerAutoDismissJs, contains('reject'));
    });
  });

  group('Priority 3: Zero-Cloud E2EE Sync & Encrypted Backup Envelope', () {
    test('round-trips sync envelope JSON cleanly', () {
      final raw = SyncBackupEngine.buildEnvelopeJson(
        bookmarks: [
          {'title': 'Docs', 'url': Uri.https('docs.example.com', '/').toString()},
        ],
        readingList: [
          {'title': 'Read Later', 'url': Uri.https('read.example.com', '/').toString()},
        ],
        fireproofHosts: ['example.org'],
        settings: {'instantOpenLinks': true, 'autoDismissCookies': true},
      );
      final parsed = SyncBackupEngine.parseEnvelopeJson(raw);
      expect(parsed, isNotNull);
      expect(parsed!['schema'], SyncBackupEngine.schemaVersion);
      expect((parsed['bookmarks'] as List).length, 1);
      expect((parsed['fireproofHosts'] as List).first, 'example.org');
    });
  });

  group('Priority 5 & UX Polish: Full-Text History, Webhooks & Install as app', () {
    test('indexes and ranks on-device full-text history', () async {
      SharedPreferences.setMockInitialValues({});
      final sp = await SharedPreferences.getInstance();
      final ft = FullTextHistoryEngine();
      await ft.load(sp);

      final u1 = Uri.https('flutter.example.dev', '/perf').toString();
      final u2 = Uri.https('kotlin.example.dev', '/coroutines').toString();
      await ft.indexPage(
        url: u1,
        title: 'Flutter Performance Guide',
        bodyText: 'Impeller rendering pipeline eliminates shader compilation jank.',
      );
      await ft.indexPage(
        url: u2,
        title: 'Kotlin Coroutines',
        bodyText: 'Structured concurrency for Android background tasks.',
      );

      final hits = ft.search('shader compilation');
      expect(hits.length, 1);
      expect(hits.first.url, u1);
    });

    test('expands webhook URL/body templates and renames Add to home screen -> Install as app', () {
      final pageUrl = Uri.https('blog.example.com', '/post').toString();
      final expanded = WebhookActionsEngine.expandTemplate(
        'obsidian://new?name={{title}}&content={{url}}',
        url: pageUrl,
        title: 'Liquid Glass Guide',
      );
      expect(expanded, contains('Liquid%20Glass%20Guide'));
      expect(expanded, contains(Uri.encodeComponent(pageUrl)));

      expect(MenuAction.addHome.label, 'Install as app');
      expect(MenuAction.defaultPinned, contains(MenuAction.spaces.id));

      const shot = ShotResultData(
        path: '/tmp/shot.png',
        width: 1080,
        height: 24000,
        pages: 12,
        stripPaths: ['/tmp/s1.jpg', '/tmp/s2.jpg'],
        limitNote: 'Gallery height cap reached',
      );
      expect(shot.stripPaths.length, 2);
      expect(shot.limitNote, isNotNull);
    });
  });
}
