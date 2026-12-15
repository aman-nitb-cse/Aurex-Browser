import 'package:flutter/material.dart';
import 'package:flutter/services.dart';
import '../core/browser_controller.dart';
import 'glass_theme.dart';

/// Cross-platform Daybreak Liquid Glass 4-Digit PIN Setup Dialog (Settings -> Private Tabs Lock).
Future<void> showPrivatePinSetupDialog(
  BuildContext context,
  BrowserController controller, {
  required void Function(String msg) onToast,
}) async {
  final pinCtrl = TextEditingController();
  final p = AurexPalette.of(context);
  try {
    final pin = await showDialog<String>(
      context: context,
      builder: (dCtx) => AlertDialog(
        backgroundColor: p.dark ? const Color(0xFF1A2030) : Colors.white,
        shape: RoundedRectangleBorder(borderRadius: BorderRadius.circular(24)),
        title: Text('Lock Private Tabs', style: TextStyle(color: p.textPrimary, fontWeight: FontWeight.bold)),
        content: TextField(
          controller: pinCtrl,
          autofocus: true,
          obscureText: true,
          keyboardType: TextInputType.number,
          maxLength: 6,
          style: TextStyle(color: p.textPrimary, fontSize: 18, letterSpacing: 6),
          decoration: InputDecoration(
            labelText: 'Enter 4-6 digit Private PIN',
            labelStyle: TextStyle(color: p.textSecondary, letterSpacing: 0),
          ),
        ),
        actions: [
          TextButton(onPressed: () => Navigator.pop(dCtx), child: const Text('Cancel')),
          TextButton(
            onPressed: () => Navigator.pop(dCtx, pinCtrl.text.trim()),
            child: Text('Save PIN', style: TextStyle(color: p.purple, fontWeight: FontWeight.w700)),
          ),
        ],
      ),
    );
    if (pin != null && pin.length >= 4) {
      await controller.setPrivatePin(pin);
      onToast('Private Tabs PIN lock enabled ✓');
    } else if (pin != null && pin.isNotEmpty) {
      onToast('PIN must be at least 4 digits');
    }
  } finally {
    pinCtrl.dispose();
  }
}

/// Sleek Daybreak Liquid Glass Passcode Gate covering Private Tabs when locked.
class PrivatePinGateOverlay extends StatefulWidget {
  final BrowserController controller;
  const PrivatePinGateOverlay({super.key, required this.controller});

  @override
  State<PrivatePinGateOverlay> createState() => _PrivatePinGateOverlayState();
}

class _PrivatePinGateOverlayState extends State<PrivatePinGateOverlay> {
  final _pinCtrl = TextEditingController();
  String? _error;

  @override
  void dispose() {
    _pinCtrl.dispose();
    super.dispose();
  }

  Future<void> _tryUnlock() async {
    final ok = await widget.controller.verifyPrivatePin(_pinCtrl.text);
    if (!mounted) return;
    if (ok) {
      HapticFeedback.mediumImpact();
      _pinCtrl.clear();
      setState(() => _error = null);
    } else {
      HapticFeedback.heavyImpact();
      setState(() => _error = 'Incorrect Private PIN');
    }
  }

  @override
  Widget build(BuildContext context) {
    final p = AurexPalette.of(context);
    return Center(
      child: Padding(
        padding: const EdgeInsets.all(24),
        child: ConstrainedBox(
          constraints: const BoxConstraints(maxWidth: 360),
          child: GlassCard(
            radius: AurexRadii.window,
            optical: true,
            padding: const EdgeInsets.all(24),
            child: Column(
              mainAxisSize: MainAxisSize.min,
              children: [
                SquircleIcon(icon: Icons.lock_rounded, color: p.purple, size: 54),
                const SizedBox(height: 14),
                Text('Private Tabs Locked', style: TextStyle(color: p.textPrimary, fontSize: 20, fontWeight: FontWeight.w800)),
                const SizedBox(height: 6),
                Text(
                  'Enter your Private PIN to view this tab',
                  textAlign: TextAlign.center,
                  style: TextStyle(color: p.textSecondary, fontSize: 13),
                ),
                const SizedBox(height: 16),
                TextField(
                  controller: _pinCtrl,
                  obscureText: true,
                  keyboardType: TextInputType.number,
                  textAlign: TextAlign.center,
                  onSubmitted: (_) => _tryUnlock(),
                  style: TextStyle(color: p.textPrimary, fontSize: 20, letterSpacing: 8, fontWeight: FontWeight.w700),
                  decoration: InputDecoration(
                    hintText: '••••',
                    hintStyle: TextStyle(color: p.textTertiary, letterSpacing: 8),
                    filled: true,
                    fillColor: p.dark ? Colors.white.withValues(alpha: 0.08) : const Color(0xFF0F172A).withValues(alpha: 0.06),
                    border: OutlineInputBorder(borderRadius: BorderRadius.circular(16), borderSide: BorderSide(color: p.purple.withValues(alpha: 0.45))),
                  ),
                ),
                if (_error != null) ...[
                  const SizedBox(height: 8),
                  Text(_error!, style: TextStyle(color: p.badText, fontSize: 12.5, fontWeight: FontWeight.w600)),
                ],
                const SizedBox(height: 14),
                SizedBox(
                  width: double.infinity,
                  child: TintedGlassButton(
                    label: 'Unlock Private Tab',
                    icon: Icons.lock_open_rounded,
                    color: p.purple,
                    onTap: _tryUnlock,
                  ),
                ),
                const SizedBox(height: 8),
                TextButton(
                  onPressed: () {
                    final normal = widget.controller.normalTabs;
                    if (normal.isNotEmpty) {
                      widget.controller.selectTab(normal.last.id);
                    } else {
                      widget.controller.openNewTab(isPrivate: false);
                    }
                  },
                  child: Text('Switch to Normal Tab', style: TextStyle(color: p.textSecondary, fontSize: 12.5)),
                ),
              ],
            ),
          ),
        ),
      ),
    );
  }
}
