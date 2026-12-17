import 'package:flutter/material.dart';

class AppColors {
  static const Color background = Color(0xFF0B0B1E);
  static const Color surface = Color(0xFF15153A);
  static const Color blue = Color(0xFF2E7BFF);
  static const Color cyan = Color(0xFF22D3EE);
  static const Color purple = Color(0xFF8B5CF6);
  static const Color textMuted = Color(0xFFA9AACB);
}

class AppTheme {
  static ThemeData dark() {
    final scheme = ColorScheme.fromSeed(
      seedColor: AppColors.blue,
      brightness: Brightness.dark,
    ).copyWith(
      primary: AppColors.blue,
      secondary: AppColors.purple,
      tertiary: AppColors.cyan,
      surface: AppColors.surface,
    );
    return ThemeData(
      useMaterial3: true,
      colorScheme: scheme,
      scaffoldBackgroundColor: AppColors.background,
      appBarTheme: const AppBarTheme(
        backgroundColor: Colors.transparent,
        elevation: 0,
        centerTitle: true,
      ),
    );
  }
}
