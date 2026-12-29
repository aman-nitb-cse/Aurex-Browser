import 'package:flutter/material.dart';

import '../core/browser_models.dart';
import '../core/engines/perf_tools.dart';
import '../theme/aurex_theme.dart';

/// Live multi-part / segmented download progress grid.
///
/// Shown when the download card is expanded (`v` chevron) and the file is
/// divided into multiple parts or HLS/DASH segments:
///   Parts · 16 parts · 4 done                   8 active
///   [████] [██░░] [████] [████] [█░░░] [░░░░] [████] [██░░] (8 per row)
class DownloadPartsView extends StatelessWidget {
  const DownloadPartsView({
    super.key,
    required this.item,
    required this.accent,
    this.expanded = false,
    this.onToggleExpand,
  });

  final DownloadItem item;
  final Color accent;
  final bool expanded;
  final VoidCallback? onToggleExpand;

  static const Color _doneColor = Color(0xFF34C759);
  static const Color _pausedColor = Color(0xFFFF9F0A);

  /// True whenever this item has multi-part or segmented data to render.
  static bool canShowParts(DownloadItem item) {
    if ((item.isHls || item.isDash) && item.hlsTotalSegments > 1) return true;
    final totalChunks = item.chunks.length + item.audioChunks.length;
    if (totalChunks >= 2) return true;
    return item.partCount >= 2 && item.totalBytes > 0 && item.status != DlStatus.done;
  }

  @override
  Widget build(BuildContext context) {
    if (!expanded) return const SizedBox.shrink();

    final p = AurexPalette.of(context);
    final isSegmented = (item.isHls || item.isDash) && item.hlsTotalSegments > 1;
    final allChunks = <DlChunk>[...item.chunks, ...item.audioChunks];

    if (!isSegmented && allChunks.length < 2 && !(item.partCount >= 2 && item.totalBytes > 0)) {
      return const SizedBox.shrink();
    }

    final running = item.status == DlStatus.running;
    final List<({double progress, bool active})> parts;
    final String summary;
    final String activeBadge;

    if (isSegmented) {
      final total = item.hlsTotalSegments;
      final done = item.hlsDoneSegments.clamp(0, total);
      final states = item.segmentStates;
      final isDone = item.status == DlStatus.done || done >= total;
      parts = List.generate(total, (i) {
        if (isDone) return (progress: 1.0, active: false);
        final st = i < states.length ? states[i] : (i < done ? 2 : 0);
        if (st == 2) return (progress: 1.0, active: false);
        if (st == 1) return (progress: 0.48, active: running);
        return (progress: 0.0, active: false);
      });
      final activeCount = states.where((s) => s == 1).length;
      final workers = activeCount > 0 ? activeCount : item.activeWorkerCount;
      summary = '$total segments · $done done';
      activeBadge = (running && workers > 0) ? '$workers active' : '';
    } else if (allChunks.length >= 2) {
      final n = allChunks.length;
      final finished = allChunks.where((c) => c.completed).length;
      parts = allChunks.map((c) {
        final isAct = running &&
            !c.completed &&
            (c.active || c.state == DlChunkState.downloading || c.state == DlChunkState.connecting);
        final prog = c.completed ? 1.0 : c.progress.clamp(0.0, 1.0);
        return (progress: prog, active: isAct);
      }).toList(growable: false);
      final activeConns = parts.where((e) => e.active).length;
      final conns = activeConns > 0 ? activeConns : item.activeWorkerCount;
      summary = '$n parts · $finished done';
      activeBadge = (n >= 2 && running && conns > 0) ? '$conns active' : '';
    } else {
      final n = item.partCount.clamp(2, 48);
      final overall = item.progress.clamp(0.0, 1.0);
      final filled = overall * n;
      final finished = filled.floor().clamp(0, n);
      parts = List.generate(n, (i) {
        if (i < finished) return (progress: 1.0, active: false);
        if (i == finished) return (progress: (filled - finished).clamp(0.0, 1.0), active: running);
        return (progress: 0.0, active: false);
      });
      summary = '$n parts · $finished done';
      activeBadge = (running && item.activeWorkerCount > 0) ? '${item.activeWorkerCount} active' : '';
    }

    final n = parts.length;
    // Cap at 48 cells; larger files average each bucket while preserving active state.
    final shown = n <= 48
        ? parts
        : List.generate(48, (i) {
            final from = i * n ~/ 48;
            final to = ((i + 1) * n ~/ 48).clamp(from + 1, n);
            var sum = 0.0;
            var anyActive = false;
            for (var j = from; j < to; j++) {
              sum += parts[j].progress;
              if (parts[j].active) anyActive = true;
            }
            return (progress: sum / (to - from), active: anyActive);
          });

    final perRow = shown.length <= 8 ? shown.length : 8;
    final activeColor = switch (item.status) {
      DlStatus.paused => _pausedColor,
      DlStatus.failed => p.bad,
      _ => accent,
    };
    final trackColor = p.dark ? p.textPrimary.withAlpha(32) : p.textPrimary.withAlpha(24);
    final rows = <List<({double progress, bool active})>>[];
    for (var i = 0; i < shown.length; i += perRow) {
      final end = (i + perRow).clamp(0, shown.length);
      rows.add(shown.sublist(i, end));
    }

    return Column(
      crossAxisAlignment: CrossAxisAlignment.start,
      mainAxisSize: MainAxisSize.min,
      children: [
        Row(
          children: [
            Text(
              'Parts',
              style: TextStyle(
                color: p.textSecondary,
                fontSize: 12,
                fontWeight: FontWeight.w600,
              ),
            ),
            const SizedBox(width: 6),
            Expanded(
              child: Text(
                summary,
                maxLines: 1,
                overflow: TextOverflow.ellipsis,
                style: TextStyle(
                  color: p.textPrimary,
                  fontSize: 12.5,
                  fontWeight: FontWeight.w600,
                  fontFeatures: const [FontFeature.tabularFigures()],
                ),
              ),
            ),
            if (activeBadge.isNotEmpty) ...[
              const SizedBox(width: 8),
              Container(
                padding: const EdgeInsets.symmetric(horizontal: 7, vertical: 2),
                decoration: BoxDecoration(
                  color: activeColor.withAlpha(p.dark ? 42 : 26),
                  borderRadius: BorderRadius.circular(999),
                ),
                child: Text(
                  activeBadge,
                  style: TextStyle(
                    color: activeColor,
                    fontSize: 10.5,
                    fontWeight: FontWeight.w700,
                    fontFeatures: const [FontFeature.tabularFigures()],
                  ),
                ),
              ),
            ],
          ],
        ),
        if (shown.isNotEmpty) ...[
          const SizedBox(height: 8),
          RepaintBoundary(
            child: Column(
              mainAxisSize: MainAxisSize.min,
              children: [
                for (var r = 0; r < rows.length; r++)
                  Padding(
                    padding: EdgeInsets.only(bottom: r < rows.length - 1 ? 5 : 0),
                    child: Row(
                      children: [
                        for (var c = 0; c < perRow; c++) ...[
                          if (c > 0) const SizedBox(width: 5),
                          Expanded(
                            child: c < rows[r].length
                                ? _PartCell(
                                    key: ValueKey('part_${r}_$c'),
                                    progress: rows[r][c].progress,
                                    active: rows[r][c].active,
                                    color: activeColor,
                                    trackColor: trackColor,
                                  )
                                : const SizedBox.shrink(),
                          ),
                        ],
                      ],
                    ),
                  ),
              ],
            ),
          ),
        ],
      ],
    );
  }
}

class _PartCell extends StatelessWidget {
  const _PartCell({
    super.key,
    required this.progress,
    required this.active,
    required this.color,
    required this.trackColor,
  });

  final double progress;
  final bool active;
  final Color color;
  final Color trackColor;

  @override
  Widget build(BuildContext context) {
    final raw = progress.clamp(0.0, 1.0);
    // Active parts show a subtle live leading floor (6%) while connecting/streaming
    // so they never look frozen at 0% before the first chunk flush arrives.
    final p = active && raw < 0.06 ? 0.06 : raw;
    final isDone = raw >= 0.999;
    final tint = isDone ? DownloadPartsView._doneColor : color;
    final instant = MediaQuery.disableAnimationsOf(context) ||
        AurexPerfTier.instance.reducedMotion ||
        AurexPerfTier.instance.lightGpu;

    // Keep AnimatedFractionallySizedBox always mounted (even at widthFactor 0.0)
    // so the very first update from 0 -> N% glides smoothly instead of snapping.
    return ClipRRect(
      borderRadius: BorderRadius.circular(4),
      child: SizedBox(
        height: 8,
        child: Stack(
          fit: StackFit.expand,
          children: [
            ColoredBox(color: active ? color.withAlpha(36) : trackColor),
            Align(
              alignment: Alignment.centerLeft,
              child: instant
                  ? FractionallySizedBox(
                      widthFactor: p,
                      heightFactor: 1.0,
                      child: ColoredBox(color: tint),
                    )
                  : AnimatedFractionallySizedBox(
                      duration: const Duration(milliseconds: 140),
                      curve: Curves.easeOut,
                      widthFactor: p,
                      heightFactor: 1.0,
                      child: DecoratedBox(
                        decoration: BoxDecoration(
                          color: tint,
                          borderRadius: BorderRadius.circular(4),
                        ),
                      ),
                    ),
            ),
          ],
        ),
      ),
    );
  }
}
