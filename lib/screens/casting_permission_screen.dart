import 'package:flutter/material.dart';
import 'package:kcast_native/kcast_native.dart';

import '../models/broadcast_config.dart';
import '../theme/app_theme.dart';
import '../widgets/common.dart';
import 'live_broadcast_screen.dart';

class CastingPermissionScreen extends StatefulWidget {
  const CastingPermissionScreen({super.key, required this.config});

  final BroadcastConfig config;

  @override
  State<CastingPermissionScreen> createState() =>
      _CastingPermissionScreenState();
}

class _CastingPermissionScreenState extends State<CastingPermissionScreen> {
  bool _busy = false;

  Future<void> _grant() async {
    if (_busy) return;
    setState(() => _busy = true);
    final messenger = ScaffoldMessenger.of(context);
    final navigator = Navigator.of(context);

    // Android 13+ needs notification permission so the broadcast
    // notification is visible. Capture can still start if it is refused.
    await KcastNative.requestNotificationPermission();
    final cfg = widget.config;
    final error = await KcastNative.startCapture(
      quality: cfg.quality,
      fps: cfg.fps,
      maxViewers: cfg.maxViewers,
      usePin: cfg.usePin,
      requireApproval: cfg.requireApproval,
    );
    if (!mounted) return;

    if (error != null) {
      messenger.showSnackBar(SnackBar(content: Text(error)));
      // Permission denied or failed: return to Home.
      navigator.popUntil((route) => route.isFirst);
      return;
    }
    navigator.pushReplacement(
      MaterialPageRoute<void>(
        builder: (_) => LiveBroadcastScreen(config: widget.config),
      ),
    );
  }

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
                Divider(height: 22),
                _InfoRow(
                  icon: Icons.notifications_active_outlined,
                  text: 'A notification stays visible while you broadcast.',
                ),
              ],
            ),
          ),
          const SizedBox(height: 20),
          GradientButton(
            label: _busy ? 'Starting...' : 'Grant Permission',
            icon: Icons.shield_outlined,
            onPressed: _busy ? null : _grant,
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
