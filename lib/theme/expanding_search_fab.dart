import 'package:flutter/material.dart';
import 'apple_icons.dart';
import '../core/engines/perf_tools.dart';
import 'aurex_theme.dart';

class ExpandingSearchFabController extends ChangeNotifier {
  bool _expanded = false;
  bool get expanded => _expanded;

  void open() {
    if (_expanded) return;
    _expanded = true;
    notifyListeners();
  }

  void requestClose() {
    if (!_expanded) return;
    _expanded = false;
    notifyListeners();
  }
}

/// Exact Flutter Liquid Glass port of `SearchFab.kt`:
/// 54dp frosted round search button in bottom-end corner that smoothly morphs into
/// a full-width glass search bar with auto-focus, haptics, and clear/back collapse.
class ExpandingSearchFab extends StatefulWidget {
  final String query;
  final ValueChanged<String> onQuery;
  final String placeholder;
  final Color accent;
  final ExpandingSearchFabController? controller;

  const ExpandingSearchFab({
    super.key,
    required this.query,
    required this.onQuery,
    required this.placeholder,
    required this.accent,
    this.controller,
  });

  @override
  State<ExpandingSearchFab> createState() => _ExpandingSearchFabState();
}

class _ExpandingSearchFabState extends State<ExpandingSearchFab> {
  late final ExpandingSearchFabController _ctrl;
  late final bool _ownsCtrl;
  final TextEditingController _textCtrl = TextEditingController();
  final FocusNode _focusNode = FocusNode();

  @override
  void initState() {
    super.initState();
    _ownsCtrl = widget.controller == null;
    _ctrl = widget.controller ?? ExpandingSearchFabController();
    _textCtrl.text = widget.query;
    _ctrl.addListener(_onCtrlChanged);
  }

  void _onCtrlChanged() {
    if (!mounted) return;
    if (_ctrl.expanded) {
      AurexHaptics.windowOpen();
      Future<void>.delayed(const Duration(milliseconds: 40), () {
        if (mounted && _ctrl.expanded) _focusNode.requestFocus();
      });
    } else {
      _focusNode.unfocus();
      if (_textCtrl.text.isNotEmpty) {
        _textCtrl.clear();
        widget.onQuery('');
      }
    }
    setState(() {});
  }

  @override
  void didUpdateWidget(covariant ExpandingSearchFab oldWidget) {
    super.didUpdateWidget(oldWidget);
    if (widget.query != _textCtrl.text) {
      _textCtrl.text = widget.query;
    }
  }

  @override
  void dispose() {
    _ctrl.removeListener(_onCtrlChanged);
    if (_ownsCtrl) _ctrl.dispose();
    _textCtrl.dispose();
    _focusNode.dispose();
    super.dispose();
  }

  void _close() {
    AurexHaptics.windowClose();
    _textCtrl.clear();
    widget.onQuery('');
    _ctrl.requestClose();
  }

  @override
  Widget build(BuildContext context) {
    final p = AurexPalette.of(context);
    final reduceMotion = MediaQuery.disableAnimationsOf(context) || AurexPerfTier.instance.reducedMotion;
    final expanded = _ctrl.expanded;

    return LayoutBuilder(
      builder: (context, constraints) {
        final maxW = constraints.maxWidth.isFinite
            ? (constraints.maxWidth - 32.0).clamp(54.0, 520.0)
            : 320.0;
        final targetW = expanded ? maxW : 54.0;

        return Align(
          alignment: AlignmentDirectional.bottomEnd,
          child: Padding(
            padding: const EdgeInsets.fromLTRB(16, 0, 16, 16),
            child: RepaintBoundary(
              child: AnimatedContainer(
              duration: reduceMotion ? Duration.zero : const Duration(milliseconds: 240),
              curve: AurexMotion.easeSpring,
              width: targetW,
              height: 54,
              child: GlassSurface(
                radius: 27,
                variant: GlassVariant.bar,
                padding: expanded ? const EdgeInsets.symmetric(horizontal: 12) : EdgeInsets.zero,
                onTap: expanded ? null : _ctrl.open,
                child: expanded
                    ? Row(
                        children: [
                          AppleIcon(AppleIcons.search, color: widget.accent, size: 20),
                          const SizedBox(width: 8),
                          Expanded(
                            child: TextField(
                              controller: _textCtrl,
                              focusNode: _focusNode,
                              textInputAction: TextInputAction.search,
                              style: TextStyle(color: p.textPrimary, fontSize: 15),
                              decoration: InputDecoration(
                                hintText: widget.placeholder,
                                hintStyle: TextStyle(color: p.textTertiary, fontSize: 14.5),
                                border: InputBorder.none,
                                isDense: true,
                              ),
                              onChanged: widget.onQuery,
                              onSubmitted: (_) => _focusNode.unfocus(),
                            ),
                          ),
                          Semantics(
                            button: true,
                            label: 'Close search',
                            child: GestureDetector(
                              behavior: HitTestBehavior.opaque,
                              onTap: _close,
                              child: SizedBox(
                                width: 40,
                                height: 40,
                                child: AppleIcon(AppleIcons.close, color: p.textSecondary, size: 18),
                              ),
                            ),
                          ),
                        ],
                      )
                    : Semantics(
                        button: true,
                        label: widget.placeholder,
                        child: Center(
                          child: AppleIcon(AppleIcons.search, color: widget.accent, size: 22),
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

/// Standard bottom-end floating search FAB matching Kotlin `BoxScope.StandardSearchFab`
/// with automatic comfortable nav-bar clearance and back-button collapse.
class StandardSearchFab extends StatelessWidget {
  final String query;
  final ValueChanged<String> onQuery;
  final String placeholder;
  final Color? accent;
  final ExpandingSearchFabController controller;
  final double extraBottomPadding;

  const StandardSearchFab({
    super.key,
    required this.query,
    required this.onQuery,
    required this.placeholder,
    this.accent,
    required this.controller,
    this.extraBottomPadding = 0.0,
  });

  @override
  Widget build(BuildContext context) {
    final effectiveAccent = accent ?? AurexGlassScope.of(context).accent;
    final bottomPad = comfortableNavBottomPadding(context, extra: extraBottomPadding);
    return ListenableBuilder(
      listenable: controller,
      builder: (context, _) => PopScope(
        canPop: !controller.expanded,
        onPopInvokedWithResult: (didPop, _) {
          if (!didPop && controller.expanded) controller.requestClose();
        },
        child: Padding(
          padding: EdgeInsets.only(bottom: (bottomPad - 16.0).clamp(0.0, 64.0)),
          child: ExpandingSearchFab(
            query: query,
            onQuery: onQuery,
            placeholder: placeholder,
            accent: effectiveAccent,
            controller: controller,
          ),
        ),
      ),
    );
  }
}
