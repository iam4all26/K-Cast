import 'package:flutter/material.dart';

import '../models/broadcast_config.dart';
import '../theme/app_theme.dart';
import '../widgets/common.dart';
import 'live_broadcast_screen.dart';

class CastingPermissionScreen extends StatelessWidget {
  const CastingPermissionScreen({super.key, required this.config});

  final BroadcastConfig config;

  @override
  Widget build(BuildContext context) {
    return GradientPage(
      title: 'Cast Screen',
      child: Column(
        children: [
          const SizedBox(height: 8),
          Container(
            width: 100,
            height: 100,
            decoration: BoxDecoration(
              borderRadius: BorderRadius.circular(28),
              gradient: const LinearGradient(
                colors: [AppColors.purpleDark, AppColors.purple],
              ),
            ),
            child: const Icon(Icons.screen_share_outlined,
                color: Colors.white, size: 52),
          ),
          const SizedBox(height: 18),
          const Text(
            'Allow Screen Capture',
            style: TextStyle(
              color: AppColors.ink,
              fontSize: 22,
              fontWeight: FontWeight.w800,
            ),
          ),
          const SizedBox(height: 8),
          const Text(
            'K-Cast needs permission to capture your screen so you can '
            'broadcast it to other devices.',
            textAlign: TextAlign.center,
            style: TextStyle(color: AppColors.muted),
          ),
          const SizedBox(height: 18),
          const SheetCard(
            child: Column(
              children: [
                _InfoRow(
                  icon: Icons.desktop_windows_outlined,
                  text: 'Select "Start now" on the next screen.',
                ),
                Divider(height: 22),
                _InfoRow(
                  icon: Icons.lock_outline,
                  text: 'Your screen will be shared with connected viewers only.',
                ),
              ],
            ),
          ),
          const SizedBox(height: 12),
          const PreviewNote(
            'Preview build: the real Android capture prompt is added in the '
            'next step.',
          ),
          const SizedBox(height: 20),
          GradientButton(
            label: 'Grant Permission',
            icon: Icons.shield_outlined,
            onPressed: () => Navigator.of(context).pushReplacement(
              MaterialPageRoute<void>(
                builder: (_) => LiveBroadcastScreen(config: config),
              ),
            ),
          ),
        ],
      ),
    );
  }
}

class _InfoRow extends StatelessWidget {
  const _InfoRow({required this.icon, required this.text});

  final IconData icon;
  final String text;

  @override
  Widget build(BuildContext context) {
    return Row(
      children: [
        Icon(icon, color: AppColors.purpleDark),
        const SizedBox(width: 12),
        Expanded(
          child: Text(
            text,
            style: const TextStyle(color: AppColors.ink, fontSize: 14),
          ),
        ),
      ],
    );
  }
}
