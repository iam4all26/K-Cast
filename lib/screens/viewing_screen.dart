import 'dart:async';

import 'package:flutter/material.dart';
import 'package:flutter/services.dart';
import 'package:kcast_native/kcast_native.dart';

import '../theme/app_theme.dart';

/// Full-screen viewer: connects to a broadcaster and shows its screen.
class ViewingScreen extends StatefulWidget {
  const ViewingScreen({
    super.key,
    required this.hosts,
    required this.port,
    required this.pin,
  });

  final List<String> hosts;
  final int port;
  final String pin;

  @override
  State<ViewingScreen> createState() => _ViewingScreenState();
}

class _ViewingScreenState extends State<ViewingScreen> {
  StreamSubscription<CaptureEvent>? _sub;
  int? _textureId;
  int _w = 0;
  int _h = 0;
  String _message = 'Connecting...';
  bool _failed = false;

  @override
  void initState() {
    super.initState();
    _sub = KcastNative.events().listen(_onEvent);
    _connect();
  }

  @override
  void dispose() {
    _sub?.cancel();
    KcastNative.disconnectViewer();
    super.dispose();
  }

  Future<void> _connect() async {
    final name = await KcastNative.deviceName();
    ViewerConnection? r;
    // Try each address from the QR code until one answers.
    for (final host in widget.hosts) {
      if (!mounted) return;
      setState(() => _message = 'Connecting to $host...\n'
          'If the broadcaster asks, wait for approval.');
      r = await KcastNative.connectViewer(
        host: host,
        port: widget.port,
        pin: widget.pin,
        name: name,
      );
      final error = r.error;
      // Only keep trying other addresses when the phone could not be reached.
      if (error == null || !error.startsWith('Could not connect')) break;
    }
    if (!mounted) return;
    if (r == null || r.error != null || r.textureId == null) {
      setState(() {
        _failed = true;
        _message = r?.error ?? 'Could not connect.';
      });
      return;
    }
    setState(() {
      _textureId = r.textureId;
      _w = r.width;
      _h = r.height;
    });
  }

  void _onEvent(CaptureEvent e) {
    if (!mounted) return;
    if (e.type == 'viewer_closed') {
      final messenger = ScaffoldMessenger.of(context);
      final text = e.message ?? 'Disconnected.';
      Navigator.of(context).popUntil((route) => route.isFirst);
      messenger.showSnackBar(SnackBar(content: Text(text)));
    }
  }

  @override
  Widget build(BuildContext context) {
    final connected = _textureId != null && _w > 0 && _h > 0;
    return AnnotatedRegion<SystemUiOverlayStyle>(
      value: SystemUiOverlayStyle.light,
      child: Scaffold(
        backgroundColor: Colors.black,
        body: SafeArea(
          child: Column(
            children: [
              Padding(
                padding: const EdgeInsets.fromLTRB(4, 4, 12, 4),
                child: Row(
                  children: [
                    IconButton(
                      icon: const Icon(Icons.keyboard_arrow_down,
                          color: Colors.white, size: 30),
                      onPressed: () => Navigator.of(context).maybePop(),
                    ),
                    Icon(
                      Icons.circle,
                      color: connected ? AppColors.green : Colors.orange,
                      size: 10,
                    ),
                    const SizedBox(width: 8),
                    Text(
                      connected ? 'K-Cast Live' : 'K-Cast',
                      style: const TextStyle(
                        color: Colors.white,
                        fontWeight: FontWeight.w600,
                      ),
                    ),
                    const Spacer(),
                    if (connected)
                      Container(
                        padding: const EdgeInsets.symmetric(
                            horizontal: 10, vertical: 4),
                        decoration: BoxDecoration(
                          color: Colors.white24,
                          borderRadius: BorderRadius.circular(8),
                        ),
                        child: Text(
                          '${_w}x$_h',
                          style: const TextStyle(color: Colors.white),
                        ),
                      ),
                  ],
                ),
              ),
              Expanded(
                child: Center(
                  child: connected
                      ? AspectRatio(
                          aspectRatio: _w / _h,
                          child: Texture(textureId: _textureId!),
                        )
                      : Padding(
                          padding: const EdgeInsets.all(24),
                          child: Column(
                            mainAxisSize: MainAxisSize.min,
                            children: [
                              if (!_failed)
                                const CircularProgressIndicator(
                                    color: Colors.white)
                              else
                                const Icon(Icons.error_outline,
                                    color: Colors.white70, size: 48),
                              const SizedBox(height: 16),
                              Text(
                                _message,
                                textAlign: TextAlign.center,
                                style: const TextStyle(
                                    color: Colors.white, fontSize: 16),
                              ),
                            ],
                          ),
                        ),
                ),
              ),
              Padding(
                padding: const EdgeInsets.fromLTRB(16, 8, 16, 16),
                child: SizedBox(
                  width: double.infinity,
                  height: 54,
                  child: FilledButton.icon(
                    style: FilledButton.styleFrom(
                      backgroundColor: AppColors.red,
                      shape: RoundedRectangleBorder(
                        borderRadius: BorderRadius.circular(16),
                      ),
                    ),
                    onPressed: () => Navigator.of(context).maybePop(),
                    icon: const Icon(Icons.call_end),
                    label: const Text(
                      'Disconnect',
                      style:
                          TextStyle(fontSize: 16, fontWeight: FontWeight.w700),
                    ),
                  ),
                ),
              ),
            ],
          ),
        ),
      ),
    );
  }
}
