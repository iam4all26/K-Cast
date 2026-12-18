import 'package:flutter/material.dart';

import '../screens/splash_screen.dart';
import '../theme/app_theme.dart';
import '../theme/theme_controller.dart';

class KCastApp extends StatelessWidget {
  const KCastApp({super.key});

  @override
  Widget build(BuildContext context) {
    return ValueListenableBuilder<ThemeMode>(
      valueListenable: ThemeController.mode,
      builder: (context, mode, _) {
        return MaterialApp(
          title: 'K-Cast',
          debugShowCheckedModeBanner: false,
          theme: AppTheme.light(),
          darkTheme: AppTheme.dark(),
          themeMode: mode,
          home: const SplashScreen(),
        );
      },
    );
  }
}
