import 'dart:io';
import '../browser_models.dart';
import '../native_bridge.dart';

/// Video Vault Engine:
/// - `.nomedia` isolation so Android Gallery never scans vaulted media
/// - Natural alphanumeric sorting & filtering for hidden media items
class VideoVaultEngine {
  /// Ensures `.nomedia` exists in [vaultDir] so Android Gallery never scans vaulted media.
  static Future<void> ensureNoMediaGuard(Directory vaultDir) async {
    if (!await vaultDir.exists()) {
      await vaultDir.create(recursive: true);
    }
    final marker = File('${vaultDir.path}${Platform.pathSeparator}.nomedia');
    if (!await marker.exists()) {
      await marker.writeAsBytes(const <int>[], flush: true);
    }
  }

  static Future<List<VaultMediaItem>> listItems() async {
    final raw = await NativeBridge.vaultList();
    final out = raw.map(VaultMediaItem.fromMap).toList();
    out.sort((a, b) => b.hiddenAtMs.compareTo(a.hiddenAtMs));
    return out;
  }

  static int totalSizeBytes(List<VaultMediaItem> items) {
    var sum = 0;
    for (final it in items) {
      if (it.sizeBytes > 0) sum += it.sizeBytes;
    }
    return sum;
  }

  /// Natural alphanumeric compare matching Kotlin `MediaHubStore.naturalCompare` (e.g. "Ep 2" < "Ep 10").
  static int naturalCompare(String a, String b) {
    final la = a.toLowerCase();
    final lb = b.toLowerCase();
    var ia = 0;
    var ib = 0;
    final na = la.length;
    final nb = lb.length;
    while (ia < na && ib < nb) {
      final ca = la.codeUnitAt(ia);
      final cb = lb.codeUnitAt(ib);
      final da = ca >= 48 && ca <= 57;
      final db = cb >= 48 && cb <= 57;
      if (da && db) {
        final sa = ia;
        while (ia < na && la.codeUnitAt(ia) >= 48 && la.codeUnitAt(ia) <= 57) ia++;
        final sb = ib;
        while (ib < nb && lb.codeUnitAt(ib) >= 48 && lb.codeUnitAt(ib) <= 57) ib++;
        final numA = int.tryParse(la.substring(sa, ia)) ?? 0;
        final numB = int.tryParse(lb.substring(sb, ib)) ?? 0;
        if (numA != numB) return numA.compareTo(numB);
        final lenCmp = (ia - sa).compareTo(ib - sb);
        if (lenCmp != 0) return lenCmp;
      } else {
        if (ca != cb) return ca.compareTo(cb);
        ia++;
        ib++;
      }
    }
    return na.compareTo(nb);
  }

  static List<VaultMediaItem> filterAndSort(
    List<VaultMediaItem> items, {
    String query = '',
    int sortMode = 0,
    bool? ascending,
  }) {
    final q = query.trim().toLowerCase();
    final list = q.isEmpty
        ? List<VaultMediaItem>.from(items)
        : items
            .where((it) =>
                it.title.toLowerCase().contains(q) ||
                it.originalName.toLowerCase().contains(q))
            .toList();
    final asc = ascending ?? (sortMode == 1);
    list.sort((a, b) {
      int cmp;
      switch (sortMode) {
        case 1:
          cmp = naturalCompare(a.title, b.title);
          break;
        case 2:
          cmp = a.sizeBytes.compareTo(b.sizeBytes);
          break;
        case 3:
          cmp = a.durationMs.compareTo(b.durationMs);
          break;
        default:
          cmp = a.hiddenAtMs.compareTo(b.hiddenAtMs);
      }
      return asc ? cmp : -cmp;
    });
    return list;
  }
}
