import 'package:aurex_browser/core/browser_models.dart';
import 'package:aurex_browser/core/engines/smart_media_filter.dart';
import 'package:flutter_test/flutter_test.dart';

String _testUrl(String path, [Map<String, String>? query]) =>
    Uri.https('example.com', path, query).toString();

DetectedStream _stream(
  String url,
  String kind, {
  int sizeBytes = -1,
  String inlinePlaylist = '',
  String origin = '',
  String audioUrl = '',
}) =>
    DetectedStream(
      url: url,
      kind: kind,
      sizeBytes: sizeBytes,
      referer: _testUrl('/'),
      origin: origin,
      ua: 'Mozilla/5.0',
      inlinePlaylist: inlinePlaylist,
      audioUrl: audioUrl,
    );

void main() {
  group('SmartMediaFilterEngine - All-Sites Capture vs Decorative/GIF/UI Noise', () {
    test('rejects GIFs, Lottie animations, ads, decorative UI videos, and UI SFX', () {
      final unwanted = [
        _testUrl('/assets/hero-bg.mp4'),
        _testUrl('/ui/background-video.webm'),
        _testUrl('/cards/hover-preview.mp4'),
        _testUrl('/video/storyboard_01.mp4'),
        _testUrl('/anim/loader.lottie'),
        _testUrl('/stickers/happy.gifv'),
        _testUrl('/stickers/wave.gif'),
        _testUrl('/avatar-loop/user_loop.mp4'),
        _testUrl('/ads/preroll.mp4'),
        _testUrl('/vast/ad-video.mp4'),
        _testUrl('/audio/click-sound.mp3'),
        _testUrl('/sfx/notification-sound.wav'),
        _testUrl('/ui/ui-chime.ogg'),
        _testUrl('/ui/loading-spinner.mp4'),
        _testUrl('/ui/decorative-bg.mp4'),
        _testUrl('/ui/sprite-sheet.webm'),
        'blob:https://example.com/1234-5678',
        'data:video/mp4;base64,AAAA',
      ];

      for (final u in unwanted) {
        expect(
          SmartMediaFilterEngine.isDecorativeOrIrrelevantUrl(u),
          isTrue,
          reason: 'Should reject decorative/GIF/ad/SFX URL: $u',
        );
        expect(
          SmartMediaFilterEngine.shouldAcceptStream(_stream(u, 'MP4')),
          isFalse,
          reason: 'shouldAcceptStream must reject $u',
        );
      }
    });

    test('never falsely rejects real movies, reels, tutorials, or music with tricky names', () {
      final trickyValid = [
        _stream(_testUrl('/movies/avatar_2009_1080p.mp4'), 'MP4', sizeBytes: 120 * 1024 * 1024),
        _stream(_testUrl('/movies/emoji_movie_720p.mp4'), 'MP4', sizeBytes: 85 * 1024 * 1024),
        _stream(_testUrl('/music/ambient_rain_10hr.mp3'), 'AUDIO', sizeBytes: 25 * 1024 * 1024),
        _stream(_testUrl('/reels/short_7s_clip.mp4'), 'MP4', sizeBytes: 950 * 1024),
        _stream(_testUrl('/gifts/unboxing_video.mp4'), 'MP4', sizeBytes: 14 * 1024 * 1024),
        _stream(_testUrl('/tutorials/cake_decoration_ideas.mp4'), 'MP4', sizeBytes: 22 * 1024 * 1024),
        _stream(_testUrl('/shows/skeleton_crew_ep1.mp4'), 'MP4', sizeBytes: 310 * 1024 * 1024),
        _stream(_testUrl('/chess/ding_liren_match_highlights.mp4'), 'MP4', sizeBytes: 40 * 1024 * 1024),
        _stream(_testUrl('/movies/the_vast_of_night.mp4'), 'MP4', sizeBytes: 420 * 1024 * 1024),
        _stream(_testUrl('/diy/fidget_spinner_tricks.mp4'), 'MP4', sizeBytes: 11 * 1024 * 1024),
        _stream(_testUrl('/gamedev/pixel_sprite_tutorial.mp4'), 'MP4', sizeBytes: 28 * 1024 * 1024),
      ];

      for (final s in trickyValid) {
        expect(
          SmartMediaFilterEngine.shouldAcceptStream(s),
          isTrue,
          reason: 'Must NOT falsely reject valid media: ${s.url}',
        );
      }
    });

    test('rejects tiny progressive video loops (<160KB) and micro UI audio chimes (<28KB)', () {
      expect(
        SmartMediaFilterEngine.shouldAcceptStream(
          _stream(_testUrl('/clip.mp4'), 'MP4', sizeBytes: 42000),
        ),
        isFalse,
      );
      expect(
        SmartMediaFilterEngine.shouldAcceptStream(
          _stream(_testUrl('/beep.mp3'), 'AUDIO', sizeBytes: 8500),
        ),
        isFalse,
      );
      // HLS & DASH manifests are small text files and must still be accepted
      expect(
        SmartMediaFilterEngine.shouldAcceptStream(
          _stream(_testUrl('/hls/master.m3u8'), 'HLS', sizeBytes: 1200),
        ),
        isTrue,
      );
      expect(
        SmartMediaFilterEngine.shouldAcceptStream(
          _stream(_testUrl('/dash/manifest.mpd'), 'DASH', sizeBytes: 2400),
        ),
        isTrue,
      );
    });

    test('accepts real video and audio streams across all websites', () {
      final validStreams = [
        _stream(_testUrl('/movies/ep01/master.m3u8'), 'HLS'),
        _stream(_testUrl('/live/stream.mpd'), 'DASH'),
        _stream(_testUrl('/videos/lecture_1080p.mp4'), 'MP4', sizeBytes: 45 * 1024 * 1024),
        _stream(
          _testUrl('/stream', {'token': 'signed_abc', 'mime': 'video/mp4'}),
          'MP4',
          sizeBytes: 12 * 1024 * 1024,
        ),
        _stream(_testUrl('/episodes/ep42.mp3'), 'AUDIO', sizeBytes: 18 * 1024 * 1024),
        _stream(_testUrl('/track/lossless.flac'), 'AUDIO', sizeBytes: 32 * 1024 * 1024),
        _stream(_testUrl('/voice/clip.m4a'), 'AUDIO', sizeBytes: 420 * 1024),
        _stream(_testUrl('/videoplayback', {'itag': '22'}), 'YT_VID'),
      ];

      for (final s in validStreams) {
        expect(
          SmartMediaFilterEngine.shouldAcceptStream(s),
          isTrue,
          reason: 'Should accept real media stream: ${s.url}',
        );
      }
    });

    test('ranks master HLS > DASH > large MP4 > real audio > trailer/preview', () {
      final hlsMaster = _stream(
        _testUrl('/master.m3u8'),
        'HLS',
        inlinePlaylist: '#EXTM3U\n#EXT-X-STREAM-INF:BANDWIDTH=4000000\n1080.m3u8',
      );
      final dash = _stream(
        _testUrl('/manifest.mpd'),
        'DASH',
        inlinePlaylist: '<MPD></MPD>',
      );
      final bigMp4 = _stream(
        _testUrl('/full_movie.mp4'),
        'MP4',
        sizeBytes: 50 * 1024 * 1024,
      );
      final audio = _stream(
        _testUrl('/podcast.mp3'),
        'AUDIO',
        sizeBytes: 12 * 1024 * 1024,
      );
      final trailer = _stream(
        _testUrl('/movie_trailer.mp4'),
        'MP4',
        sizeBytes: 3 * 1024 * 1024,
      );

      expect(SmartMediaFilterEngine.scoreStream(hlsMaster), greaterThan(SmartMediaFilterEngine.scoreStream(dash)));
      expect(SmartMediaFilterEngine.scoreStream(dash), greaterThan(SmartMediaFilterEngine.scoreStream(bigMp4)));
      expect(SmartMediaFilterEngine.scoreStream(bigMp4), greaterThan(SmartMediaFilterEngine.scoreStream(audio)));
      expect(SmartMediaFilterEngine.scoreStream(bigMp4), greaterThan(SmartMediaFilterEngine.scoreStream(trailer)));
    });
  });
}
