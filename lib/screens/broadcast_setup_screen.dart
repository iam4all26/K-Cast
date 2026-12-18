import 'dart:math';

import 'package:flutter/material.dart';
import 'package:flutter/services.dart';

import '../models/broadcast_config.dart';
import '../models/connection_mode.dart';
import '../theme/app_theme.dart';
import '../widgets/common.dart';
import 'casting_permission_screen.dart';

class BroadcastSetupScreen extends StatefulWidget {
  const BroadcastSetupScreen({super.key, required this.mode});

  final ConnectionMode mode;

  @override
  State<BroadcastSetupScreen> createState() => _BroadcastSetupScreenState();
}

class _BroadcastSetupScreenState extends State<BroadcastSetupScreen> {
  String _quality = '720p';
  int _fps = 30;
  int _maxViewers = 10;
  bool _usePin = true;
  bool _approve = true;
  late final String _pin;

  @override
  void initState() {
    super.initState();
    _pin = (100000 + Random.secure().nextInt(900000)).toString();
  }

  Future<void> _pick<T>(
    String title,
    List<T> options,
    T current,
    String Function(T) labelOf,
    void Function(T) onSelected,
  ) async {
    final result = await showModalBottomSheet<T>(
      context: context,
      builder: (ctx) => SafeArea(
        child: Column(
          mainAxisSize: MainAxisSize.min,
          children: [
            Padding(
              padding: const EdgeInsets.all(16),
              child: Text(
                title,
                style:
                    const TextStyle(fontSize: 17, fontWeight: FontWeight.w700),
              ),
            ),
            for (final o in options)
              ListTile(
                title: Text(labelOf(o)),
                trailing: o == current
                    ? const Icon(Icons.check, color: AppColors.purpleDark)
                    : null,
                onTap: () => Navigator.of(ctx).pop(o),
              ),
          ],
        ),
      ),
    );
    if (result != null && mounted) {
      setState(() => onSelected(result));
    }
  }

  @override
  Widget build(BuildContext context) {
    return GradientPage(
      title: 'Cast Screen',
      child: Column(
        crossAxisAlignment: CrossAxisAlignment.start,
        children: [
          const Text(
            'Broadcast Settings',
            style: TextStyle(
              color: AppColors.ink,
              fontSize: 20,
              fontWeight: FontWeight.w800,
            ),
          ),
          const SizedBox(height: 4),
          Text(
            'Connection: ${widget.mode.label}',
            style: const TextStyle(color: AppColors.muted),
          ),
          const SizedBox(height: 16),
          _SettingRow(
            icon: Icons.hd_outlined,
            label: 'Video Quality',
            value: _quality == '720p' ? '720p (Recommended)' : _quality,
            onTap: () => _pick<String>(
              'Video Quality',
              const ['480p', '720p', '1080p'],
              _quality,
              (v) => v == '720p' ? '720p (Recommended)' : v,
              (v) => _quality = v,
            ),
          ),
          const SizedBox(height: 10),
          _SettingRow(
            icon: Icons.speed,
            label: 'Frame Rate',
            value: '$_fps FPS',
            onTap: () => _pick<int>(
              'Frame Rate',
              const [15, 24, 30],
              _fps,
              (v) => '$v FPS',
              (v) => _fps = v,
            ),
          ),
          const SizedBox(height: 10),
          _SettingRow(
            icon: Icons.people_outline,
            label: 'Viewer Limit',
            value: '$_maxViewers Viewers',
            onTap: () => _pick<int>(
              'Viewer Limit',
              const [2, 5, 8, 10],
              _maxViewers,
              (v) => '$v Viewers',
              (v) => _maxViewers = v,
            ),
          ),
          const SizedBox(height: 10),
          SheetCard(
            child: Column(
              children: [
                Row(
                  children: [
                    const Icon(Icons.lock_outline, color: AppColors.purpleDark),
                    const SizedBox(width: 12),
                    const Expanded(
                      child: Text(
                        'Session PIN',
                        style: TextStyle(
                          color: AppColors.ink,
                          fontWeight: FontWeight.w700,
                        ),
                      ),
                    ),
                    Switch(
                      value: _usePin,
                      onChanged: (v) => setState(() => _usePin = v),
                    ),
                  ],
                ),
                if (_usePin)
                  Row(
                    children: [
                      Text(
                        _pin,
                        style: const TextStyle(
                          color: AppColors.ink,
                          fontSize: 24,
                          fontWeight: FontWeight.w800,
                          letterSpacing: 4,
                        ),
                      ),
                      const Spacer(),
                      IconButton(
                        icon: const Icon(Icons.copy, color: AppColors.muted),
                        onPressed: () {
                          Clipboard.setData(ClipboardData(text: _pin));
                          ScaffoldMessenger.of(context).showSnackBar(
                            const SnackBar(content: Text('PIN copied')),
                          );
                        },
                      ),
                    ],
                  ),
              ],
            ),
          ),
          const SizedBox(height: 10),
          SheetCard(
            child: Row(
              children: [
                const Icon(Icons.how_to_reg_outlined,
                    color: AppColors.purpleDark),
                const SizedBox(width: 12),
                const Expanded(
                  child: Column(
                    crossAxisAlignment: CrossAxisAlignment.start,
                    children: [
                      Text(
                        'Approve each viewer',
                        style: TextStyle(
                          color: AppColors.ink,
                          fontWeight: FontWeight.w700,
                        ),
                      ),
                      Text(
                        'Ask before a device can watch',
                        style: TextStyle(color: AppColors.muted, fontSize: 13),
                      ),
                    ],
                  ),
                ),
                Switch(
                  value: _approve,
                  onChanged: (v) => setState(() => _approve = v),
                ),
              ],
            ),
          ),
          const SizedBox(height: 22),
          GradientButton(
            label: 'Start Broadcast',
            icon: Icons.play_arrow_rounded,
            onPressed: () {
              final config = BroadcastConfig(
                mode: widget.mode,
                quality: _quality,
                fps: _fps,
                maxViewers: _maxViewers,
                pin: _usePin ? _pin : null,
                requireApproval: _approve,
              );
              Navigator.of(context).push(
                MaterialPageRoute<void>(
                  builder: (_) => CastingPermissionScreen(config: config),
                ),
              );
            },
          ),
        ],
      ),
    );
  }
}

class _SettingRow extends StatelessWidget {
  const _SettingRow({
    required this.icon,
    required this.label,
    required this.value,
    required this.onTap,
  });

  final IconData icon;
  final String label;
  final String value;
  final VoidCallback onTap;

  @override
  Widget build(BuildContext context) {
    return GestureDetector(
      onTap: onTap,
      child: SheetCard(
        child: Row(
          children: [
            Icon(icon, color: AppColors.purpleDark),
            const SizedBox(width: 12),
            Expanded(
              child: Column(
                crossAxisAlignment: CrossAxisAlignment.start,
                children: [
                  Text(
                    label,
                    style: const TextStyle(
                      color: AppColors.ink,
                      fontWeight: FontWeight.w700,
                    ),
                  ),
                  Text(
                    value,
                    style:
                        const TextStyle(color: AppColors.muted, fontSize: 13),
                  ),
                ],
              ),
            ),
            const Icon(Icons.chevron_right, color: AppColors.muted),
          ],
        ),
      ),
    );
  }
}
