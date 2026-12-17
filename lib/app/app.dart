import 'package:flutter/material.dart';

import '../screens/splash_screen.dart';
import '../theme/app_theme.dart';

class KCastApp extends StatelessWidget {
  const KCastApp({super.key});

  @override
  Widget build(BuildContext context) {
    return MaterialApp(
      title: 'K-Cast',
      debugShowCheckedModeBanner: false,
      theme: AppTheme.light(),
      home: const SplashScreen(),
    );
  }
}
