import 'dart:async';

import 'package:flutter/material.dart';

import '../models/broadcast_config.dart';
import '../models/connection_mode.dart';
import '../theme/app_theme.dart';
import '../widgets/common.dart';
import 'viewer_management_screen.dart';

class LiveBroadcastScreen extends StatefulWidget {
  const LiveBroadcastScreen({super.key, required this.config});

  final BroadcastConfig config;

  @override
  State<LiveBroadcastScreen> createState() => _LiveBroadcastScreenState();
}

class _LiveBroadcastScreenState extends State<LiveBroadcastScreen> {
  Timer? _timer;
  int _seconds = 0;
  bool _paused = false;

  @override
  void initState() {
    super.initState();
    _timer = Timer.periodic(const Duration(seconds: 1), (_) {
      if (!_paused && mounted) {
        setState(() => _seconds++);
      }
    });
  }

  @override
  void dispose() {
    _timer?.cancel();
    super.dispose();
  }

  String _two(int n) => n.toString().padLeft(2, '0');

  String get _clock {
    final h = _seconds ~/ 3600;
    final m = (_seconds % 3600) ~/ 60;
    final s = _seconds % 60;
    return '${_two(h)}:${_two(m)}:${_two(s)}';
  }

  void _openViewers() {
    Navigator.of(context).push(
      MaterialPageRoute<void>(
        builder: (_) =>
            ViewerManagementScreen(maxViewers: widget.config.maxViewers),
      ),
    );
  }

  @override
  Widget build(BuildContext context) {
    final cfg = widget.config;
    return GradientPage(
      title: 'Live Broadcast',
      actions: [
        IconButton(
          icon: const Icon(Icons.people_outline, color: Colors.white),
          onPressed: _openViewers,
        ),
      ],
      child: Column(
        crossAxisAlignment: CrossAxisAlignment.start,
        children: [
          Row(
            children: [
              Container(
                padding:
                    const EdgeInsets.symmetric(horizontal: 12, vertical: 6),
                decoration: BoxDecoration(
                  color: _paused ? AppColors.muted : AppColors.green,
                  borderRadius: BorderRadius.circular(20),
                ),
                child: Row(
                  mainAxisSize: MainAxisSize.min,
                  children: [
                    const Icon(Icons.circle, color: Colors.white, size: 10),
                    const SizedBox(width: 6),
                    Text(
                      _paused ? 'Paused' : 'Broadcasting',
                      style: const TextStyle(
                        color: Colors.white,
                        fontWeight: FontWeight.w600,
                        fontSize: 13,
                      ),
                    ),
                  ],
                ),
              ),
              const Spacer(),
              Text(
                _clock,
                style: const TextStyle(
                  color: AppColors.ink,
                  fontSize: 16,
                  fontWeight: FontWeight.w700,
                ),
              ),
            ],
          ),
          const SizedBox(height: 12),
          Container(
            height: 190,
            width: double.infinity,
            decoration: BoxDecoration(
              borderRadius: BorderRadius.circular(18),
              gradient: const LinearGradient(
                begin: Alignment.topLeft,
                end: Alignment.bottomRight,
                colors: [Color(0xFF1E1B4B), Color(0xFF5B21B6)],
              ),
            ),
            child: const Column(
              mainAxisAlignment: MainAxisAlignment.center,
              children: [
                Icon(Icons.cast_connected, color: Colors.white, size: 46),
                SizedBox(height: 8),
                Text('Screen preview', style: TextStyle(color: Colors.white70)),
              ],
            ),
          ),
          const SizedBox(height: 8),
          Text(
            '${cfg.mode.label}  •  ${cfg.quality}  •  ${cfg.fps} FPS'
            '${cfg.pin != null ? '  •  PIN ${cfg.pin}' : ''}',
            style: const TextStyle(color: AppColors.muted, fontSize: 13),
          ),
          const SizedBox(height: 12),
          SheetCard(
            child: Row(
              children: [
                Expanded(
                  child: InkWell(
                    onTap: _openViewers,
                    child: const _Stat(
                      icon: Icons.people_outline,
                      value: '0',
                      label: 'Viewers',
                    ),
                  ),
                ),
                const Expanded(
                  child: _Stat(
                    icon: Icons.network_check,
                    value: '--',
                    label: 'Outgoing',
                  ),
                ),
                Expanded(
                  child: _Stat(
                    icon: Icons.hd_outlined,
                    value: cfg.quality,
                    label: 'Quality',
                  ),
                ),
              ],
            ),
          ),
          const SizedBox(height: 18),
          Row(
            mainAxisAlignment: MainAxisAlignment.spaceEvenly,
            children: [
              _RoundAction(
                icon: _paused ? Icons.play_arrow : Icons.pause,
                label: _paused ? 'Resume' : 'Pause',
                background: Colors.white,
                iconColor: AppColors.purpleDark,
                onTap: () => setState(() => _paused = !_paused),
              ),
              _RoundAction(
                icon: Icons.stop,
                label: 'Stop',
                background: AppColors.red,
                iconColor: Colors.white,
                onTap: () =>
                    Navigator.of(context).popUntil((route) => route.isFirst),
              ),
              _RoundAction(
                icon: Icons.settings_outlined,
                label: 'Settings',
                background: Colors.white,
                iconColor: AppColors.purpleDark,
                onTap: () {
                  ScaffoldMessenger.of(context).showSnackBar(
                    const SnackBar(
                      content: Text('Live settings will arrive later.'),
                    ),
                  );
                },
              ),
            ],
          ),
          const SizedBox(height: 18),
          const PreviewNote(
            'Preview build: screen capture and streaming are not connected '
            'yet. Viewer and speed values are placeholders.',
          ),
        ],
      ),
    );
  }
}

class _Stat extends StatelessWidget {
  const _Stat({required this.icon, required this.value, required this.label});

  final IconData icon;
  final String value;
  final String label;

  @override
  Widget build(BuildContext context) {
    return Column(
      children: [
        Icon(icon, color: AppColors.purpleDark),
        const SizedBox(height: 4),
        Text(
          value,
          style: const TextStyle(
            color: AppColors.ink,
            fontSize: 16,
            fontWeight: FontWeight.w800,
          ),
        ),
        Text(label,
            style: const TextStyle(color: AppColors.muted, fontSize: 12)),
      ],
    );
  }
}

class _RoundAction extends StatelessWidget {
  const _RoundAction({
    required this.icon,
    required this.label,
    required this.background,
    required this.iconColor,
    required this.onTap,
  });

  final IconData icon;
  final String label;
  final Color background;
  final Color iconColor;
  final VoidCallback onTap;

  @override
  Widget build(BuildContext context) {
    return Column(
      children: [
        Material(
          color: background,
          shape: const CircleBorder(
            side: BorderSide(color: AppColors.border, width: 1.5),
          ),
          child: InkWell(
            customBorder: const CircleBorder(),
            onTap: onTap,
            child: SizedBox(
              width: 60,
              height: 60,
              child: Icon(icon, color: iconColor, size: 28),
            ),
          ),
        ),
        const SizedBox(height: 6),
        Text(label,
            style: const TextStyle(color: AppColors.ink, fontSize: 13)),
      ],
    );
  }
}
