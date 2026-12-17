import 'package:flutter/material.dart';

class AppColors {
  // Kept from step 1 (still used by older files).
  static const Color background = Color(0xFF0B0B1E);
  static const Color surface = Color(0xFF15153A);
  static const Color blue = Color(0xFF2E7BFF);
  static const Color cyan = Color(0xFF22D3EE);
  static const Color purple = Color(0xFF8B5CF6);
  static const Color textMuted = Color(0xFFA9AACB);

  // Mock-up design colors.
  static const Color purpleDark = Color(0xFF5B21B6);
  static const Color ink = Color(0xFF1E1B4B);
  static const Color muted = Color(0xFF6B6A8A);
  static const Color sheet = Color(0xFFF5F3FF);
  static const Color border = Color(0xFFE4DFFB);
  static const Color green = Color(0xFF16A34A);
  static const Color red = Color(0xFFEF4444);

  static const LinearGradient pageGradient = LinearGradient(
    begin: Alignment.topCenter,
    end: Alignment.bottomCenter,
    colors: [Color(0xFF2A0F6B), Color(0xFF5B21B6), Color(0xFF7C3AED)],
  );

  static const LinearGradient homeGradient = LinearGradient(
    begin: Alignment.topCenter,
    end: Alignment.bottomCenter,
    colors: [Color(0xFF0B0820), Color(0xFF2A0F6B), Color(0xFF5B21B6)],
    stops: [0.0, 0.45, 1.0],
  );
}

class AppTheme {
  static ThemeData light() {
    final scheme = ColorScheme.fromSeed(
      seedColor: AppColors.purpleDark,
      brightness: Brightness.light,
    );
    return ThemeData(
      useMaterial3: true,
      colorScheme: scheme,
      scaffoldBackgroundColor: AppColors.sheet,
    );
  }
}
