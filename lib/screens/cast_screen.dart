import 'package:flutter/material.dart';

import '../models/connection_mode.dart';
import '../theme/app_theme.dart';
import '../widgets/common.dart';
import 'broadcast_setup_screen.dart';

/// Connection Mode screen: hotspot or existing Wi-Fi.
class CastScreen extends StatefulWidget {
  const CastScreen({super.key});

  @override
  State<CastScreen> createState() => _CastScreenState();
}

class _CastScreenState extends State<CastScreen> {
  ConnectionMode _mode = ConnectionMode.hotspot;

  @override
  Widget build(BuildContext context) {
    return GradientPage(
      title: 'Cast Screen',
      child: Column(
        crossAxisAlignment: CrossAxisAlignment.start,
        children: [
          const Text(
            'Choose Connection Method',
            style: TextStyle(
              color: AppColors.ink,
              fontSize: 20,
              fontWeight: FontWeight.w800,
            ),
          ),
          const SizedBox(height: 4),
          const Text(
            'Select how viewers will connect to you',
            style: TextStyle(color: AppColors.muted),
          ),
          const SizedBox(height: 18),
          _ModeTile(
            icon: Icons.wifi_tethering,
            title: 'Use My Hotspot',
            subtitle: 'Create a Wi-Fi hotspot from this phone',
            selected: _mode == ConnectionMode.hotspot,
            onTap: () => setState(() => _mode = ConnectionMode.hotspot),
          ),
          const SizedBox(height: 12),
          _ModeTile(
            icon: Icons.router_outlined,
            title: 'Use Existing Wi-Fi',
            subtitle: 'Broadcast on a shared Wi-Fi network',
            selected: _mode == ConnectionMode.wifi,
            onTap: () => setState(() => _mode = ConnectionMode.wifi),
          ),
          const SizedBox(height: 12),
          const SheetCard(
            child: Row(
              children: [
                Icon(Icons.info_outline, color: AppColors.purpleDark),
                SizedBox(width: 12),
                Expanded(
                  child: Column(
                    crossAxisAlignment: CrossAxisAlignment.start,
                    children: [
                      Text(
                        'No internet required',
                        style: TextStyle(
                          color: AppColors.ink,
                          fontWeight: FontWeight.w700,
                        ),
                      ),
                      Text(
                        'K-Cast works on a local network without mobile data.',
                        style: TextStyle(color: AppColors.muted, fontSize: 13),
                      ),
                    ],
                  ),
                ),
              ],
            ),
          ),
          const SizedBox(height: 22),
          GradientButton(
            label: 'Continue',
            icon: Icons.arrow_forward,
            onPressed: () => Navigator.of(context).push(
              MaterialPageRoute<void>(
                builder: (_) => BroadcastSetupScreen(mode: _mode),
              ),
            ),
          ),
        ],
      ),
    );
  }
}

class _ModeTile extends StatelessWidget {
  const _ModeTile({
    required this.icon,
    required this.title,
    required this.subtitle,
    required this.selected,
    required this.onTap,
  });

  final IconData icon;
  final String title;
  final String subtitle;
  final bool selected;
  final VoidCallback onTap;

  @override
  Widget build(BuildContext context) {
    return GestureDetector(
      onTap: onTap,
      child: SheetCard(
        borderColor: selected ? AppColors.purple : AppColors.border,
        child: Row(
          children: [
            Icon(icon, color: AppColors.purpleDark, size: 32),
            const SizedBox(width: 14),
            Expanded(
              child: Column(
                crossAxisAlignment: CrossAxisAlignment.start,
                children: [
                  Text(
                    title,
                    style: const TextStyle(
                      color: AppColors.ink,
                      fontSize: 16,
                      fontWeight: FontWeight.w700,
                    ),
                  ),
                  const SizedBox(height: 2),
                  Text(
                    subtitle,
                    style:
                        const TextStyle(color: AppColors.muted, fontSize: 13),
                  ),
                ],
              ),
            ),
            Icon(
              selected ? Icons.check_circle : Icons.radio_button_unchecked,
              color: selected ? AppColors.purple : AppColors.muted,
            ),
          ],
        ),
      ),
    );
  }
}
