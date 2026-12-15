import 'dart:async';
import 'package:flutter/material.dart';
import 'package:flutter/services.dart';
import 'core/browser_controller.dart';
import 'core/browser_models.dart';
import 'ui/browser_shell.dart';
import 'ui/glass_theme.dart';

void main() {
  WidgetsFlutterBinding.ensureInitialized();
  SystemChrome.setEnabledSystemUIMode(SystemUiMode.edgeToEdge);
  final controller = BrowserController();
  unawaited(controller.init());
  runApp(AurexBrowserApp(controller: controller));
}

class AurexBrowserApp extends StatefulWidget {
  final BrowserController controller;
  const AurexBrowserApp({super.key, required this.controller});

  @override
  State<AurexBrowserApp> createState() => _AurexBrowserAppState();
}

class _AurexBrowserAppState extends State<AurexBrowserApp> {
  static final ThemeData _lightTheme = ThemeData(
    useMaterial3: true,
    brightness: Brightness.light,
    colorSchemeSeed: const Color(0xFF007AFF),
    scaffoldBackgroundColor: DaybreakWall.lightBase,
    splashFactory: NoSplash.splashFactory,
  );

  static final ThemeData _darkTheme = ThemeData(
    useMaterial3: true,
    brightness: Brightness.dark,
    colorSchemeSeed: const Color(0xFF0A84FF),
    scaffoldBackgroundColor: DaybreakWall.darkBase,
    splashFactory: NoSplash.splashFactory,
  );

  bool? _lastOverlayDark;
  late int _themeMode;
  late bool _isInitialized;

  @override
  void initState() {
    super.initState();
    _themeMode = widget.controller.themeMode;
    _isInitialized = widget.controller.isInitialized;
    widget.controller.addListener(_onRootChanged);
  }

  @override
  void dispose() {
    widget.controller.removeListener(_onRootChanged);
    super.dispose();
  }

  void _onRootChanged() {
    final c = widget.controller;
    if (c.themeMode != _themeMode || c.isInitialized != _isInitialized) {
      setState(() {
        _themeMode = c.themeMode;
        _isInitialized = c.isInitialized;
      });
    }
  }

  ThemeMode _resolveThemeMode(int mode) {
    switch (mode) {
      case AurexThemeModes.light:
        return ThemeMode.light;
      case AurexThemeModes.dark:
        return ThemeMode.dark;
      default:
        return ThemeMode.system;
    }
  }

  void _applySystemBars(bool isDark) {
    if (_lastOverlayDark == isDark) return;
    _lastOverlayDark = isDark;
    SystemChrome.setSystemUIOverlayStyle(
      SystemUiOverlayStyle(
        statusBarColor: Colors.transparent,
        systemNavigationBarColor: Colors.transparent,
        statusBarIconBrightness: isDark ? Brightness.light : Brightness.dark,
        systemNavigationBarIconBrightness: isDark ? Brightness.light : Brightness.dark,
      ),
    );
  }

  @override
  Widget build(BuildContext context) {
    final tm = _resolveThemeMode(_themeMode);
    final isDark = tm == ThemeMode.dark ||
        (tm == ThemeMode.system &&
            WidgetsBinding.instance.platformDispatcher.platformBrightness == Brightness.dark);
    _applySystemBars(isDark);

    return MaterialApp(
      title: 'Aurex Browser',
      debugShowCheckedModeBanner: false,
      themeMode: tm,
      theme: _lightTheme,
      darkTheme: _darkTheme,
      home: _isInitialized
          ? BrowserShell(controller: widget.controller)
          : const Scaffold(
              backgroundColor: DaybreakWall.darkBase,
              body: SizedBox.expand(),
            ),
    );
  }
}
