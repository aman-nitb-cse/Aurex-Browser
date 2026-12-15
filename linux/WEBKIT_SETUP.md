# Aurex Browser — Linux WebKitGTK Setup Guide

The Flutter shell, Tabs, Bookmarks, History, Offline Doc Viewer, Reader Mode, and Multi-Part Chunked Downloader compile and run out-of-the-box on Linux (`flutter build linux --release`).

To enable inline WebKitGTK page rendering inside `AurexWebEngineView` on Linux:

1. Install WebKitGTK development headers on your Linux distro:
   - **Ubuntu / Debian:** `sudo apt install libwebkit2gtk-4.1-dev libgtk-3-dev`
   - **Fedora:** `sudo dnf install webkit2gtk4.1-devel gtk3-devel`
   - **Arch:** `sudo pacman -S webkit2gtk-4.1 gtk3`

2. Add a Linux-compatible WebKitGTK Flutter plugin (such as `flutter_linux_webview` or `desktop_webview_window`) in `pubspec.yaml` and route the `_buildLinuxFallback` branch in `lib/engine/aurex_web_engine.dart` to it.
