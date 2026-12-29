# Aurex Browser — Architecture & Codebase Map

Aurex Browser is a high-performance Android browser built with a three-layer architecture:
- **Flutter / Dart (`lib/`)**: Liquid Glass UI (`liquid_glass_widgets v1.32.1`), state management, tab/download/media orchestration, and extractors (~107k LOC).
- **Android / Kotlin (`android/app/src/main/kotlin/com/aurex/browser/`)**: Native WebView host, Media3/ExoPlayer inline video player, PiP & background media services, AdBlocker/FilterEngine, extension runtime, and download service (~45k LOC, 59 files).
- **Rust FFI (`lib/core/rust_core_ffi.dart`)**: High-speed native parsing, filtering, and crypto/data primitives compiled for `arm64-v8a`.

---

## 1. Repository Layout

```text
Aurex-Browser/
├── ARCHITECTURE.md                  # Codebase map, contracts, guardrails, refactor roadmap
├── lib/
│   ├── core/
│   │   ├── browser_controller*.dart # Central browser state, tab lifecycle, media & tools
│   │   ├── browser_models.dart      # Core data models (tabs, bookmarks, vault, downloads)
│   │   ├── download_manager*.dart   # Multi-connection & stream download orchestration
│   │   ├── native_bridge.dart       # Typed Dart facade over com.aurex.browser/native
│   │   ├── rust_core_ffi.dart       # Rust FFI bindings
│   │   ├── engines/                 # Dark engine, distraction engine, stream downloader, vault
│   │   └── extractors/              # Universal & site-specific media extractors (YouTube, etc.)
│   ├── theme/
│   │   ├── aurex_theme.dart         # Liquid Glass theme tokens, colors, typography
│   │   └── aurex_components.dart    # Shared Liquid Glass widgets & surfaces
│   └── ui/
│       ├── browser_screen.dart      # Main browser viewport, omnibar, bottom bar, overlays
│       ├── tab_manager_sheet.dart   # Tab grid & switching UI
│       ├── panels_sheet.dart        # History, bookmarks, downloads, tools sheets
│       ├── video_player_screen.dart # Fullscreen native inline video player host
│       ├── inline_mini_player.dart  # Floating / inline mini video player
│       ├── player_hud_widgets.dart  # Video player HUD, gestures, controls, fit/crop/fill
│       ├── audio_player_screen.dart # Background audio player UI
│       ├── media_hub_screen.dart    # Central media library & vault UI
│       ├── start_page.dart          # New tab / speed dial start page
│       ├── settings_screen.dart     # App & privacy settings
│       ├── privacy_dashboard_screen.dart # Tracker/adblock stats & controls
│       └── extensions_sheet.dart    # Browser extension management & popup host
├── android/app/src/main/kotlin/com/aurex/browser/
│   ├── MainActivity.kt              # FlutterActivity + com.aurex.browser/native handler
│   ├── AurexBridgeContracts.kt      # Single-source-of-truth MethodChannel & PlatformView IDs
│   ├── AurexWebViewFactory.kt       # PlatformView factory & JS/native bridge for tabs
│   ├── webview/                     # Cohesive WebView modules (package com.aurex.browser)
│   │   ├── AurexWebViewUaHelper.kt       # Chrome version detection, UA presets, Client Hints & Accept-Language
│   │   ├── AurexWebViewBootScripts.kt    # Document-start JS boot script assembly (dark, guard, sniff, PiP)
│   │   ├── AurexWebViewMediaSniffer.kt   # Stream URL classification, unwanted filter & HTTP Range prober
│   │   ├── AurexExtensionPageShim.kt     # chrome.*/browser.* extension page shim & blob download JS
│   │   └── AurexWebViewSnapshotter.kt    # Tab snapshot capture (webView.draw + PixelCopy fallback)
│   ├── AurexWebView.kt              # Customized WebView subclass & touch/scroll handling
│   ├── AurexWebScripts.kt           # Injected web scripts (dark mode, media hooks, etc.)
│   ├── AurexPipScripts.kt           # Media/PiP scripts & strict Fit/Crop/Fill video framing
│   ├── AurexInlinePlayerFactory.kt  # Native Media3/ExoPlayer PlatformView & TextureView GPU scaling
│   ├── player/                      # Cohesive inline player modules (package com.aurex.browser)
│   │   ├── AurexLocalDataSources.kt      # 512 KB read-ahead & 64-bit FileChannel ContentResolver DataSources
│   │   ├── SeamlessPlayerHandoff.kt      # ExoPlayer parking, prewarm pool & fast/local LoadControls
│   │   ├── ActiveInlinePlayerRegistry.kt # Active inline player registry for PiP & external controls
│   │   └── AurexPlayerMediaHelpers.kt    # Headers, DataSource/Extractor factories, HLS/DASH & track labels
│   ├── AurexBackgroundMediaService.kt / AurexAudioService.kt # Background playback services
│   ├── AurexDownloadService.kt      # Foreground native download service & notifications
│   ├── AdBlocker.kt / FilterEngine.kt / AdultFilter.kt / PopupGuard.kt # Privacy & blocking
│   ├── AurexExtensionEngine.kt / AurexExtensionBackgroundHost.kt / AurexExtensionPopupFactory.kt
│   └── AurexMediaHub.kt / AurexCentralMediaHub.kt / AurexVaultCrypto.kt / AurexCrashVault.kt
├── test/                            # Unit & widget tests (8 files)
└── integration_test/                # On-device E2E & player transition tests (2 files)
```

---

## 2. Dart ↔ Kotlin Bridge Contracts

All cross-layer communication runs over 4 explicit channels/PlatformViews, centralized in single-source-of-truth contract files:
- **Dart**: `lib/core/bridge_contracts.dart` (`AurexBridgeContracts`)
- **Kotlin**: `android/app/src/main/kotlin/com/aurex/browser/AurexBridgeContracts.kt` (`AurexBridgeContracts`)
- **Lockstep Test**: `test/bridge_contracts_test.dart`

| Channel / View Type | Kind | Dart Side | Kotlin Side |
|---|---|---|---|
| `com.aurex.browser/native` | `MethodChannel` | `lib/core/native_bridge.dart` | `MainActivity.kt` |
| `com.aurex.browser/webview` | `PlatformView` | `browser_screen.dart`, `link_peek_sheet.dart` | `AurexWebViewFactory.kt` |
| `com.aurex.browser/webview_$viewId` | `MethodChannel` | `browser_screen.dart`, `link_peek_sheet.dart` | `AurexWebViewFactory.kt` |
| `com.aurex.browser/inline_player` | `PlatformView` | `video_player_screen.dart`, `inline_mini_player.dart` | `AurexInlinePlayerFactory.kt` |
| `com.aurex.browser/inline_player_$viewId` | `MethodChannel` | `video_player_screen.dart`, `inline_mini_player.dart` | `AurexInlinePlayerFactory.kt` |
| `com.aurex.browser/extension_popup` | `PlatformView` | `extension_popup_sheet.dart` | `AurexExtensionPopupFactory.kt` |
| `com.aurex.browser/extension_popup_$viewId` | `MethodChannel` | `extension_popup_sheet.dart` | `AurexExtensionPopupFactory.kt` |

---

## 3. Non-Negotiable Architecture & Quality Guardrails

1. **Liquid Glass UI (`liquid_glass_widgets v1.32.1`)**:
   - Preserve full frosted blur and glass styling across all sheets, bars, and controls. Never degrade blur or replace official glass primitives with flat containers during refactors.
2. **Video Framing (`Fit` / `Crop` / `Fill`)**:
   - Keep strict standard `Fit`, `Crop`, and `Fill` behavior across `AurexPipScripts.kt` and `AurexInlinePlayerFactory.kt` (GPU aspect-ratio scaling on `TextureView` to avoid 1-frame layout snaps). Do not add automatic black-bar detection/cropping.
3. **WebView & PlatformView Stability**:
   - Keep Kotlin refactored files in the same `com.aurex.browser` package when splitting God-files so internal visibility, ProGuard rules, and AndroidManifest bindings remain intact.
4. **Release Build Contract**:
   - Build target is `arm64-v8a` Release APK via `/Users/aman/Downloads/brow.command`, with strict output filename `aurex_browser.apk`.
5. **Refactor Discipline**:
   - Structural refactors must be zero-behavior-change commits, isolated per phase, verified with `flutter analyze`, `flutter test`, and a full release APK build.

---

## 4. Oversized Files Targeted for Modularization

### Kotlin (Top Targets)
- `AurexWebViewFactory.kt` (4,376 → 3,515 LOC) ✅ → Split into cohesive `webview/` modules (`AurexWebViewUaHelper.kt`, `AurexWebViewBootScripts.kt`, `AurexWebViewMediaSniffer.kt`, `AurexExtensionPageShim.kt`, `AurexWebViewSnapshotter.kt`) in package `com.aurex.browser`
- `AurexInlinePlayerFactory.kt` (2,569 → 1,822 LOC) ✅ → Split into cohesive `player/` modules (`AurexLocalDataSources.kt`, `SeamlessPlayerHandoff.kt`, `ActiveInlinePlayerRegistry.kt`, `AurexPlayerMediaHelpers.kt`) in package `com.aurex.browser`

### Dart (Top Targets — Phase 5)
- `lib/ui/player_hud_widgets.dart` (~5,181 LOC)
- `lib/ui/browser_screen.dart` (~5,106 LOC)
- `lib/core/browser_controller.dart` (~4,907 LOC)
- `lib/ui/panels_sheet.dart` (~4,771 LOC)
- `lib/theme/aurex_components.dart` (~4,498 LOC)
- `lib/ui/media_hub_screen.dart` (~4,285 LOC)
- `lib/core/download_manager.dart` (~3,255 LOC)
- `lib/ui/video_player_screen.dart` (~2,082 LOC)

---

## 5. Six-Phase Re-Organization Roadmap

- **Phase 1 (Safety Net & Map)** ✅: Fix analyzer errors/warnings, fix real download notification ID type bug, repair `aurex_e2e_test.dart`, and establish `ARCHITECTURE.md`.
- **Phase 2 (Bridge Contracts)** ✅: Centralize all Dart ↔ Kotlin MethodChannel and PlatformView identifiers into single-source-of-truth contract constants (`bridge_contracts.dart` + `AurexBridgeContracts.kt` + lockstep test).
- **Phase 3 (Kotlin Player Split)** ✅: Split `AurexInlinePlayerFactory.kt` (2,569 → 1,822 LOC) into focused, cohesive modules under `player/` (`AurexLocalDataSources.kt`, `SeamlessPlayerHandoff.kt`, `ActiveInlinePlayerRegistry.kt`, `AurexPlayerMediaHelpers.kt`) while keeping `package com.aurex.browser`.
- **Phase 4 (Kotlin WebView Split)** ✅: Split `AurexWebViewFactory.kt` (4,376 → 3,515 LOC) into focused, cohesive modules under `webview/` (`AurexWebViewUaHelper.kt`, `AurexWebViewBootScripts.kt`, `AurexWebViewMediaSniffer.kt`, `AurexExtensionPageShim.kt`, `AurexWebViewSnapshotter.kt`) while keeping `package com.aurex.browser`.
- **Phase 5 (Dart Modularization)**: Break down oversized Dart UI/controller files into clean feature-focused modules and part files without altering UI or animations.
- **Phase 6 (Final Hygiene)**: Dead-code cleanup, import/lint sweep, and final `ARCHITECTURE.md` update.
