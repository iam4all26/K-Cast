import 'package:flutter/material.dart';

import '../theme/app_theme.dart';
import '../theme/theme_controller.dart';

/// Bottom sheet to choose System, Light or Dark.
Future<void> showAppearanceSheet(BuildContext context) {
  return showModalBottomSheet<void>(
    context: context,
    builder: (ctx) {
      return SafeArea(
        child: ValueListenableBuilder<ThemeMode>(
          valueListenable: ThemeController.mode,
          builder: (context, current, _) {
            Widget option(ThemeMode value, IconData icon, String label,
                String note) {
              final selected = current == value;
              return ListTile(
                leading: Icon(icon, color: AppColors.purple),
                title: Text(label),
                subtitle: Text(note),
                trailing: selected
                    ? const Icon(Icons.check_circle, color: AppColors.purple)
                    : const Icon(Icons.circle_outlined),
                onTap: () => ThemeController.set(value),
              );
            }

            return Column(
              mainAxisSize: MainAxisSize.min,
              children: [
                const Padding(
                  padding: EdgeInsets.fromLTRB(20, 16, 20, 4),
                  child: Align(
                    alignment: Alignment.centerLeft,
                    child: Text(
                      'Appearance',
                      style: TextStyle(
                        fontSize: 18,
                        fontWeight: FontWeight.w700,
                      ),
                    ),
                  ),
                ),
                option(ThemeMode.system, Icons.brightness_auto, 'System',
                    'Follow the phone setting'),
                option(ThemeMode.light, Icons.light_mode_outlined, 'Light',
                    'Always light'),
                option(ThemeMode.dark, Icons.dark_mode_outlined, 'Dark',
                    'Always dark'),
                const SizedBox(height: 8),
              ],
            );
          },
        ),
      );
    },
  );
}
