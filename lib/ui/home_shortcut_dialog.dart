import 'package:flutter/material.dart';
import '../core/browser_controller.dart';
import '../core/browser_models.dart';
import '../core/engines/favicon_engine.dart';
import '../core/native_bridge.dart';
import '../theme/apple_icons.dart';
import '../theme/aurex_components.dart';
import '../theme/aurex_theme.dart';
import '../theme/favicon_avatar.dart';

Future<void> showHomeShortcutDialog(
  BuildContext context,
  BrowserController ctrl,
  BrowserTab tab,
) async {
  if (tab.isHome) {
    ctrl.notify('Open a website first');
    return;
  }
  AurexHaptics.windowOpen();
  final nameCtrl = TextEditingController(text: tab.displayTitle);
  var standalone = true;
  final p = AurexPalette.of(context);
  final accent = ctrl.accentColor;

  await showAurexDialog<void>(
    context: context,
    builder: (ctx) => StatefulBuilder(
      builder: (ctx, setDlg) => Center(
        child: Material(
          type: MaterialType.transparency,
          child: Padding(
            padding: const EdgeInsets.all(20),
            child: ConstrainedBox(
              constraints: const BoxConstraints(maxWidth: 344),
              child: GlassSurface(
                radius: kSheetRadius,
                variant: GlassVariant.liquid,
                padding: const EdgeInsets.all(20),
                child: Column(
                  mainAxisSize: MainAxisSize.min,
                  crossAxisAlignment: CrossAxisAlignment.start,
                  children: [
                    Row(
                      children: [
                        SiteBadge(host: hostOfUrl(tab.url), size: 36, letter: tab.displayTitle),
                        const SizedBox(width: 10),
                        Expanded(
                          child: Column(
                            crossAxisAlignment: CrossAxisAlignment.start,
                            children: [
                              Text(
                                ctrl.t('Install as app'),
                                style: TextStyle(color: p.textPrimary, fontSize: 16.5, fontWeight: FontWeight.w700),
                              ),
                              Text(
                                hostOfUrl(tab.url),
                                style: TextStyle(color: p.textTertiary, fontSize: 12),
                                maxLines: 1,
                                overflow: TextOverflow.ellipsis,
                              ),
                            ],
                          ),
                        ),
                      ],
                    ),
                    const SizedBox(height: 14),
                    GlassSurface(
                      radius: 14,
                      variant: GlassVariant.tile,
                      useBlur: false,
                      padding: const EdgeInsets.symmetric(horizontal: 12, vertical: 2),
                      child: TextField(
                        controller: nameCtrl,
                        autofocus: true,
                        style: TextStyle(color: p.textPrimary, fontSize: 15),
                        decoration: InputDecoration(
                          hintText: ctrl.t('App name'),
                          hintStyle: TextStyle(color: p.textTertiary),
                          border: InputBorder.none,
                        ),
                      ),
                    ),
                    const SizedBox(height: 10),
                    GlassSwitchRow(
                      icon: AppleIcons.addHome,
                      iconColor: accent,
                      title: 'Standalone Web App (PWA)',
                      value: standalone,
                      onChanged: (v) => setDlg(() => standalone = v),
                    ),
                    const SizedBox(height: 14),
                    Row(
                      mainAxisAlignment: MainAxisAlignment.end,
                      children: [
                        GlassPillButton(
                          text: ctrl.t('Cancel'),
                          onTap: () => Navigator.pop(ctx),
                        ),
                        const SizedBox(width: 8),
                        GlassPillButton(
                          text: ctrl.t('Install'),
                          icon: AppleIcons.add,
                          accent: true,
                          accentColor: accent,
                          onTap: () async {
                            final label = nameCtrl.text.trim().isEmpty ? tab.displayTitle : nameCtrl.text.trim();
                            Navigator.pop(ctx);
                            final iconBytes = FaviconEngine.instance.cached(tab.url) ??
                                await FaviconEngine.instance.ensureLoaded(tab.url);
                            final ok = await NativeBridge.addHomeShortcut(
                              tab.url,
                              label,
                              standalone: standalone,
                              iconBytes: iconBytes,
                            );
                            ctrl.notify(
                              ok
                                  ? (standalone ? '"$label" installed as Web App' : '"$label" added to Home Screen')
                                  : 'Launcher does not support pinned shortcuts',
                            );
                          },
                        ),
                      ],
                    ),
                  ],
                ),
              ),
            ),
          ),
        ),
      ),
    ),
  );
  disposeAfterRouteExit([nameCtrl]);
}
