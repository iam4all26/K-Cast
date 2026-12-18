import 'dart:async';

import 'package:flutter/material.dart';
import 'package:kcast_native/kcast_native.dart';
import 'package:qr_flutter/qr_flutter.dart';

import '../models/pairing.dart';
import '../theme/app_theme.dart';
import '../widgets/common.dart';

/// Shows the QR code other phones scan to join this broadcast.
class QrPairingScreen extends StatefulWidget {
  const QrPairingScreen({
    super.key,
    required this.hosts,
    required this.port,
    required this.pin,
  });

  final List<String> hosts;
  final int port;
  final String? pin;

  @override
  State<QrPairingScreen> createState() => _QrPairingScreenState();
}

class _QrPairingScreenState extends State<QrPairingScreen> {
  StreamSubscription<CaptureEvent>? _sub;
  late String _pin = widget.pin ?? '';

  @override
  void initState() {
    super.initState();
    // The PIN changes every 10 minutes, so keep the code up to date.
    _sub = KcastNative.events().listen((e) {
      if (e.type == 'pin' && mounted) setState(() => _pin = e.pin);
    });
  }

  @override
  void dispose() {
    _sub?.cancel();
    super.dispose();
  }

  @override
  Widget build(BuildContext context) {
    final hosts = widget.hosts;
    final port = widget.port;
    final hasAddress = hosts.isNotEmpty;
    final data = hasAddress
        ? PairingInfo(hosts: hosts, port: port, pin: _pin).toUri()
        : '';
    return GradientPage(
      title: 'Share Broadcast',
      child: Column(
        children: [
          const Text(
            'Scan to Join',
            style: TextStyle(
              color: AppColors.ink,
              fontSize: 22,
              fontWeight: FontWeight.w800,
            ),
          ),
          const SizedBox(height: 6),
          const Text(
            'Open K-Cast on the other phone, choose Receive Screen, then '
            'Scan QR. Both phones must be on this hotspot or the same Wi-Fi.',
            textAlign: TextAlign.center,
            style: TextStyle(color: AppColors.muted),
          ),
          const SizedBox(height: 20),
          if (hasAddress)
            Container(
              padding: const EdgeInsets.all(16),
              decoration: BoxDecoration(
                color: Colors.white,
                borderRadius: BorderRadius.circular(20),
                border: Border.all(color: AppColors.border, width: 1.5),
              ),
              child: QrImageView(
                data: data,
                version: QrVersions.auto,
                size: 250,
                backgroundColor: Colors.white,
              ),
            )
          else
            const PreviewNote(
              'No Wi-Fi or hotspot address found. Turn on your hotspot or '
              'connect to Wi-Fi, then reopen this screen.',
            ),
          const SizedBox(height: 18),
          SheetCard(
            child: Column(
              children: [
                _line('Address', hasAddress ? hosts.join('\n') : '--'),
                const Divider(height: 20),
                _line('Port', '$port'),
                const Divider(height: 20),
                _line('PIN', _pin.isEmpty ? 'Not required' : _pin),
              ],
            ),
          ),
        ],
      ),
    );
  }

  Widget _line(String label, String value) {
    return Row(
      crossAxisAlignment: CrossAxisAlignment.start,
      children: [
        Text(label, style: const TextStyle(color: AppColors.muted)),
        const Spacer(),
        Text(
          value,
          textAlign: TextAlign.right,
          style: const TextStyle(
            color: AppColors.ink,
            fontWeight: FontWeight.w700,
          ),
        ),
      ],
    );
  }
}
