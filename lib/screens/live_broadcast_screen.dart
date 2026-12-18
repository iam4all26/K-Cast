import 'dart:async';

import 'package:flutter/material.dart';
import 'package:kcast_native/kcast_native.dart';

import '../models/broadcast_config.dart';
import '../models/connection_mode.dart';
import '../theme/app_theme.dart';
import '../widgets/common.dart';
import '../widgets/appearance_sheet.dart';
import 'log_screen.dart';
import 'qr_pairing_screen.dart';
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
  StreamSubscription<CaptureEvent>? _sub;
  bool _capturing = false;
  int _fps = 0;
  int _w = 0;
  int _h = 0;
  int _kbps = 0;
  int _viewers = 0;
  int _port = 0;
  String _pin = '';
  late String _quality = widget.config.quality;
  late int _fps2 = widget.config.fps;
  late bool _approve = widget.config.requireApproval;
  bool _awake = true;
  List<String> _addresses = const [];
  final Map<int, BuildContext> _dialogs = <int, BuildContext>{};

  @override
  void initState() {
    super.initState();
    _sub = KcastNative.events().listen(_onEvent);
    _loadStatus();
    _loadAddresses();
    KcastNative.keepScreenOn(true);
    _timer = Timer.periodic(const Duration(seconds: 1), (_) {
      if (!_paused && mounted) {
        setState(() => _seconds++);
      }
    });
  }

  @override
  void dispose() {
    _timer?.cancel();
    _sub?.cancel();
    KcastNative.keepScreenOn(false);
    KcastNative.stopCapture();
    super.dispose();
  }

  String _two(int n) => n.toString().padLeft(2, '0');

  String get _clock {
    final h = _seconds ~/ 3600;
    final m = (_seconds % 3600) ~/ 60;
    final s = _seconds % 60;
    return '${_two(h)}:${_two(m)}:${_two(s)}';
  }

  Future<void> _loadStatus() async {
    final s = await KcastNative.status();
    if (!mounted) return;
    setState(() {
      _capturing = s.capturing;
      _w = s.width;
      _h = s.height;
      _viewers = s.viewers;
      _port = s.port;
      _pin = s.pin;
      if (s.capturing) {
        _quality = s.quality;
        _fps2 = s.fps;
        _approve = s.requireApproval;
      }
    });
  }

  Future<void> _loadAddresses() async {
    final list = await KcastNative.localAddresses();
    if (!mounted) return;
    setState(() => _addresses = list);
  }

  String get _outgoing {
    if (!_capturing) return '--';
    if (_kbps >= 1000) return '${(_kbps / 1000).toStringAsFixed(1)} Mbps';
    return '$_kbps kbps';
  }

  void _onEvent(CaptureEvent e) {
    if (!mounted) return;
    if (e.type == 'viewer_request') {
      _askApproval(e);
      return;
    }
    if (e.type == 'viewer_request_end') {
      final ctx = _dialogs.remove(e.id);
      if (ctx != null && ctx.mounted) Navigator.of(ctx).pop();
      return;
    }
    if (e.type == 'stopped') {
      // Stopped from the notification or by Android.
      Navigator.of(context).popUntil((route) => route.isFirst);
      return;
    }
    if (e.type == 'pin') {
      setState(() => _pin = e.pin);
      return;
    }
    if (e.type == 'viewers') {
      setState(() => _viewers = e.viewers);
      return;
    }
    if (e.type == 'started' || e.type == 'stats') {
      setState(() {
        _capturing = true;
        _fps = e.fps;
        _w = e.width;
        _h = e.height;
        if (e.type == 'stats') {
          _kbps = e.kbps;
          _viewers = e.viewers;
        }
      });
      if (_port == 0) _loadStatus();
    }
  }

  Future<void> _askApproval(CaptureEvent e) async {
    final answer = await showDialog<bool>(
      context: context,
      barrierDismissible: false,
      builder: (ctx) {
        _dialogs[e.id] = ctx;
        return AlertDialog(
          title: const Text('Viewer wants to join'),
          content: Text(
            '${e.name ?? 'A device'} (${e.address ?? 'unknown address'}) '
            'is asking to watch your screen.',
          ),
          actions: [
            TextButton(
              onPressed: () => Navigator.of(ctx).pop(false),
              child: const Text('Reject'),
            ),
            FilledButton(
              onPressed: () => Navigator.of(ctx).pop(true),
              child: const Text('Approve'),
            ),
          ],
        );
      },
    );
    _dialogs.remove(e.id);
    if (answer == true) {
      KcastNative.approveViewer(e.id);
    } else {
      KcastNative.rejectViewer(e.id);
    }
  }

  void _openQr() {
    Navigator.of(context).push(
      MaterialPageRoute<void>(
        builder: (_) => QrPairingScreen(
          hosts: _addresses,
          port: _port == 0 ? KcastNative.defaultPort : _port,
          pin: _pin,
        ),
      ),
    );
  }

  void _openSettings() {
    showModalBottomSheet<void>(
      context: context,
      isScrollControlled: true,
      builder: (ctx) {
        return StatefulBuilder(
          builder: (sheetContext, setSheet) {
            void both(VoidCallback fn) {
              setState(fn);
              setSheet(() {});
            }

            return SafeArea(
              child: SingleChildScrollView(
                padding: const EdgeInsets.fromLTRB(20, 16, 20, 20),
                child: Column(
                  crossAxisAlignment: CrossAxisAlignment.start,
                  mainAxisSize: MainAxisSize.min,
                  children: [
                    const Text(
                      'Live settings',
                      style:
                          TextStyle(fontSize: 18, fontWeight: FontWeight.w700),
                    ),
                    const SizedBox(height: 16),
                    const Text('Quality',
                        style: TextStyle(fontWeight: FontWeight.w600)),
                    const SizedBox(height: 8),
                    SegmentedButton<String>(
                      segments: const [
                        ButtonSegment(value: '480p', label: Text('480p')),
                        ButtonSegment(value: '720p', label: Text('720p')),
                        ButtonSegment(value: '1080p', label: Text('1080p')),
                      ],
                      selected: {_quality},
                      onSelectionChanged: (v) {
                        both(() => _quality = v.first);
                        KcastNative.setQuality(_quality, _fps2);
                      },
                    ),
                    const SizedBox(height: 4),
                    Text(
                      'Lower quality uses less Wi-Fi and is smoother with many viewers.',
                      style: TextStyle(color: context.kc.muted, fontSize: 12),
                    ),
                    const SizedBox(height: 16),
                    const Text('Frame rate',
                        style: TextStyle(fontWeight: FontWeight.w600)),
                    const SizedBox(height: 8),
                    SegmentedButton<int>(
                      segments: const [
                        ButtonSegment(value: 15, label: Text('15')),
                        ButtonSegment(value: 24, label: Text('24')),
                        ButtonSegment(value: 30, label: Text('30')),
                      ],
                      selected: {_fps2},
                      onSelectionChanged: (v) {
                        both(() => _fps2 = v.first);
                        KcastNative.setQuality(_quality, _fps2);
                      },
                    ),
                    const SizedBox(height: 8),
                    SwitchListTile(
                      contentPadding: EdgeInsets.zero,
                      title: const Text('Approve each new viewer'),
                      subtitle: const Text('Applies to devices that join next.'),
                      value: _approve,
                      onChanged: (v) {
                        both(() => _approve = v);
                        KcastNative.setRequireApproval(v);
                      },
                    ),
                    SwitchListTile(
                      contentPadding: EdgeInsets.zero,
                      title: const Text('Keep my screen awake'),
                      subtitle:
                          const Text('A sleeping screen would show black to viewers.'),
                      value: _awake,
                      onChanged: (v) {
                        both(() => _awake = v);
                        KcastNative.keepScreenOn(v);
                      },
                    ),
                    if (_pin.isNotEmpty)
                      ListTile(
                        contentPadding: EdgeInsets.zero,
                        leading: const Icon(Icons.refresh,
                            color: AppColors.purple),
                        title: const Text('New PIN now'),
                        subtitle: Text('Current PIN: $_pin. People already watching stay connected.'),
                        onTap: () async {
                          final fresh = await KcastNative.renewPin();
                          if (fresh != null && mounted) {
                            both(() => _pin = fresh);
                          }
                        },
                      ),
                    ListTile(
                      contentPadding: EdgeInsets.zero,
                      leading: const Icon(Icons.bug_report_outlined,
                          color: AppColors.purple),
                      title: const Text('Diagnostic log'),
                      subtitle: const Text('View and copy the log'),
                      onTap: () {
                        Navigator.of(context).push(
                          MaterialPageRoute<void>(
                              builder: (_) => const LogScreen()),
                        );
                      },
                    ),
                    ListTile(
                      contentPadding: EdgeInsets.zero,
                      leading: const Icon(Icons.brightness_6_outlined,
                          color: AppColors.purple),
                      title: const Text('Appearance'),
                      subtitle: const Text('System, light or dark'),
                      onTap: () => showAppearanceSheet(context),
                    ),
                  ],
                ),
              ),
            );
          },
        );
      },
    );
  }

  /// Asks before ending the broadcast, so nobody stops it by accident.
  Future<void> _confirmStop() async {
    final count = _viewers;
    final who = count == 0
        ? 'No one is watching right now.'
        : count == 1
            ? '1 person is watching. They will be disconnected immediately.'
            : '$count people are watching. They will all be disconnected '
                'immediately.';
    final stop = await showDialog<bool>(
      context: context,
      builder: (ctx) {
        return AlertDialog(
          icon: const Icon(Icons.warning_amber_rounded,
              color: AppColors.red, size: 40),
          title: const Text('Stop broadcasting?'),
          content: Text(
            '$who\n\nYour screen will stop being shared. To share again you '
            'will need to start a new broadcast.',
          ),
          actions: [
            FilledButton(
              autofocus: true,
              onPressed: () => Navigator.of(ctx).pop(false),
              child: const Text('Keep broadcasting'),
            ),
            TextButton(
              style: TextButton.styleFrom(foregroundColor: AppColors.red),
              onPressed: () => Navigator.of(ctx).pop(true),
              child: const Text('Stop broadcast'),
            ),
          ],
        );
      },
    );
    if (stop == true) await _stop();
  }

  Future<void> _stop() async {
    await KcastNative.stopCapture();
    if (!mounted) return;
    Navigator.of(context).popUntil((route) => route.isFirst);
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
    return PopScope(
      // Back, the arrow and the Stop button all ask first.
      canPop: false,
      onPopInvokedWithResult: (didPop, result) {
        if (!didPop) _confirmStop();
      },
      child: GradientPage(
      title: 'Live Broadcast',
      actions: [
        IconButton(
          icon: const Icon(Icons.qr_code_2, color: Colors.white),
          onPressed: _openQr,
        ),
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
                  color: _paused ? context.kc.muted : AppColors.green,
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
                style: TextStyle(
                  color: context.kc.ink,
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
            child: Column(
              mainAxisAlignment: MainAxisAlignment.center,
              children: [
                Icon(
                  _capturing ? Icons.cast_connected : Icons.cast,
                  color: Colors.white,
                  size: 46,
                ),
                const SizedBox(height: 8),
                Text(
                  _capturing ? 'Screen capture is running' : 'Starting capture...',
                  style: const TextStyle(color: Colors.white),
                ),
                if (_capturing) ...[
                  const SizedBox(height: 4),
                  Text(
                    '$_w x $_h  •  $_fps frames/s',
                    style: const TextStyle(color: Colors.white70, fontSize: 13),
                  ),
                ],
              ],
            ),
          ),
          const SizedBox(height: 8),
          Text(
            '${cfg.mode.label}  •  $_quality  •  $_fps2 FPS'
            '${_pin.isNotEmpty ? '  •  PIN $_pin' : ''}',
            style: TextStyle(color: context.kc.muted, fontSize: 13),
          ),
          const SizedBox(height: 12),
          SheetCard(
            child: Row(
              children: [
                Expanded(
                  child: InkWell(
                    onTap: _openViewers,
                    child: _Stat(
                      icon: Icons.people_outline,
                      value: '$_viewers',
                      label: 'Viewers',
                    ),
                  ),
                ),
                Expanded(
                  child: _Stat(
                    icon: Icons.network_check,
                    value: _outgoing,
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
          const SizedBox(height: 12),
          SheetCard(
            child: Row(
              children: [
                const Icon(Icons.link, color: AppColors.purpleDark),
                const SizedBox(width: 12),
                Expanded(
                  child: Column(
                    crossAxisAlignment: CrossAxisAlignment.start,
                    children: [
                      Text(
                        'Viewers connect to',
                        style: TextStyle(
                          color: context.kc.ink,
                          fontWeight: FontWeight.w700,
                        ),
                      ),
                      Text(
                        _addresses.isEmpty
                            ? 'No Wi-Fi or hotspot address found yet.'
                            : _addresses
                                .map((a) =>
                                    '$a:${_port == 0 ? KcastNative.defaultPort : _port}')
                                .join('\n'),
                        style: TextStyle(
                          color: context.kc.muted,
                          fontSize: 14,
                        ),
                      ),
                    ],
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
                background: context.kc.card,
                iconColor: AppColors.purpleDark,
                onTap: () {
                  setState(() => _paused = !_paused);
                  KcastNative.setPaused(_paused);
                },
              ),
              _RoundAction(
                icon: Icons.stop,
                label: 'Stop',
                background: AppColors.red,
                iconColor: Colors.white,
                onTap: _confirmStop,
              ),
              _RoundAction(
                icon: Icons.settings_outlined,
                label: 'Settings',
                background: context.kc.card,
                iconColor: AppColors.purpleDark,
                onTap: _openSettings,
              ),
            ],
          ),
          const SizedBox(height: 18),
          const PreviewNote(
            'Viewers can scan the QR code, find you under Nearby, or type the '
            'address above. The stream is encrypted. Share the PIN only with '
            'people you want to watch.',
          ),
        ],
      ),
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
          style: TextStyle(
            color: context.kc.ink,
            fontSize: 16,
            fontWeight: FontWeight.w800,
          ),
        ),
        Text(label,
            style: TextStyle(color: context.kc.muted, fontSize: 12)),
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
          shape: CircleBorder(
            side: BorderSide(color: context.kc.border, width: 1.5),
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
            style: TextStyle(color: context.kc.ink, fontSize: 13)),
      ],
    );
  }
}
