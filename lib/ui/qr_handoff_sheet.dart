import 'package:flutter/material.dart';
import 'package:flutter/services.dart';
import '../core/browser_controller.dart';
import '../core/native_bridge.dart';
import '../core/qr_encoder.dart';
import 'glass_theme.dart';

/// Instant Scannable QR Code Handoff Sheet (zero external packages — works across Android, macOS, Windows & Linux).
Future<void> showQrHandoffSheet(
  BuildContext context,
  BrowserController controller, {
  required void Function(String msg) onToast,
}) async {
  final tab = controller.activeTab;
  final initial = tab.isStartPage
      ? 'https://github.com/Aman-nitb-cse'
      : controller.cleanUrlForPrivacy(tab.url);
  final textCtrl = TextEditingController(text: initial);
  var editing = false;

  try {
    await showModalBottomSheet<void>(
      context: context,
      isScrollControlled: true,
      useSafeArea: true,
      backgroundColor: Colors.transparent,
      builder: (ctx) => StatefulBuilder(
        builder: (ctx, setSheetState) {
          final p = AurexPalette.of(ctx);
          final mq = MediaQuery.of(ctx);
          final payload = textCtrl.text.trim().isEmpty ? initial : textCtrl.text.trim();

          return Padding(
            padding: EdgeInsets.only(left: 12, right: 12, top: 8, bottom: mq.viewInsets.bottom + 14),
            child: GlassCard(
              radius: AurexRadii.window,
              optical: true,
              opacityOverride: p.dark ? 0.92 : 0.96,
              padding: const EdgeInsets.fromLTRB(18, 12, 18, 18),
              child: SingleChildScrollView(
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
                        SquircleIcon(icon: Icons.qr_code_2_rounded, color: p.accent, size: 34),
                        const SizedBox(width: 10),
                        Expanded(
                          child: Column(
                            crossAxisAlignment: CrossAxisAlignment.start,
                            children: [
                              Text('QR Link Handoff', style: TextStyle(color: p.textPrimary, fontSize: 16.5, fontWeight: FontWeight.w800)),
                              Text('Scan on any phone or desktop to open instantly', style: TextStyle(color: p.textSecondary, fontSize: 11.5)),
                            ],
                          ),
                        ),
                        IconButton(
                          icon: Icon(editing ? Icons.check_rounded : Icons.edit_rounded, color: p.accent, size: 20),
                          tooltip: editing ? 'Done' : 'Edit text/URL',
                          onPressed: () => setSheetState(() => editing = !editing),
                        ),
                      ],
                    ),
                    const SizedBox(height: 16),
                    AurexQrCodeView(data: payload, size: 224),
                    const SizedBox(height: 14),
                    if (editing)
                      TextField(
                        controller: textCtrl,
                        autofocus: true,
                        onChanged: (_) => setSheetState(() {}),
                        style: TextStyle(color: p.textPrimary, fontSize: 13.5),
                        decoration: InputDecoration(
                          labelText: 'Custom URL or text (up to 260 chars)',
                          labelStyle: TextStyle(color: p.textSecondary),
                          border: OutlineInputBorder(borderRadius: BorderRadius.circular(14)),
                        ),
                      )
                    else
                      Text(
                        payload,
                        maxLines: 2,
                        textAlign: TextAlign.center,
                        overflow: TextOverflow.ellipsis,
                        style: TextStyle(color: p.textSecondary, fontSize: 12.2),
                      ),
                    const SizedBox(height: 14),
                    Row(
                      children: [
                        Expanded(
                          child: TintedGlassButton(
                            label: 'Copy Clean URL',
                            icon: Icons.copy_rounded,
                            height: 42,
                            onTap: () {
                              Clipboard.setData(ClipboardData(text: payload));
                              Navigator.pop(ctx);
                              onToast('Clean URL copied ✓');
                            },
                          ),
                        ),
                        const SizedBox(width: 8),
                        GlassIconButton(
                          icon: Icons.ios_share_rounded,
                          size: 42,
                          iconSize: 19,
                          onTap: () async {
                            Navigator.pop(ctx);
                            final ok = await NativeBridge.shareText(payload, subject: tab.title);
                            if (!ok) onToast('URL copied ✓');
                          },
                        ),
                      ],
                    ),
                  ],
                ),
              ),
            ),
          );
        },
      ),
    );
  } finally {
    textCtrl.dispose();
  }
}
