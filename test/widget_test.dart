import 'package:flutter_test/flutter_test.dart';
import 'package:aurex_browser/core/engines/download_tools_engine.dart';

void main() {
  test('Aurex Browser core sanity check', () {
    expect(DlCategoryClassifier.classifyExt('mp4'), DlCategory.video);
    expect(DownloadTools.isSha256Hex('a' * 64), isTrue);
  });
}
