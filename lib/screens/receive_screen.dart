import 'dart:async';

import 'package:flutter/material.dart';
import 'package:flutter/services.dart';
import 'package:kcast_native/kcast_native.dart';
import 'package:mobile_scanner/mobile_scanner.dart';

import '../models/pairing.dart';
import '../theme/app_theme.dart';
import '../widgets/common.dart';
import 'viewing_screen.dart';

enum _Tab { qr, nearby, manual }

/// Join Session screen: scan a QR code, pick a nearby broadcast, or type the address.
class ReceiveScreen extends StatefulWidget {
  const ReceiveScreen({super.key});

  @override
  State<ReceiveScreen> createState() => _ReceiveScreenState();
}

class _ReceiveScreenState extends State<ReceiveScreen> {
  _Tab _tab = _Tab.nearby;
  final TextEditingController _host = TextEditingController();
  final TextEditingController _pin = TextEditingController();
  MobileScannerController? _scanner;
  StreamSubscription<CaptureEvent>? _sub;
  final Map<String, CaptureEvent> _found = <String, CaptureEvent>{};
  bool _handling = false;

  @override
  void initState() {
    super.initState();
    _sub = KcastNative.events().listen(_onEvent);
    _enterTab(_tab);
  }

  @override
  void dispose() {
    _sub?.cancel();
    _leaveTab();
    KcastNative.stopDiscovery();
    _host.dispose();
    _pin.dispose();
    super.dispose();
  }

  MobileScannerController _newScanner() {
    return MobileScannerController(
      formats: const [BarcodeFormat.qrCode],
      detectionSpeed: DetectionSpeed.noDuplicates,
    );
  }

  void _enterTab(_Tab t) {
    if (t == _Tab.nearby) {
      _found.clear();
      KcastNative.startDiscovery();
    } else if (t == _Tab.qr) {
      _scanner = _newScanner();
    }
  }

  void _leaveTab() {
    if (_tab == _Tab.nearby) KcastNative.stopDiscovery();
    _scanner?.dispose();
    _scanner = null;
  }

  void _setTab(_Tab t) {
    if (t == _tab) return;
    _leaveTab();
    _tab = t;
    _enterTab(t);
    setState(() {});
  }

  void _onEvent(CaptureEvent e) {
    if (!mounted || _tab != _Tab.nearby) return;
    if (e.type == 'discovered' && e.name != null) {
      setState(() => _found[e.name!] = e);
    } else if (e.type == 'lost' && e.name != null) {
      setState(() => _found.remove(e.name));
    }
  }

  void _onDetect(BarcodeCapture capture) {
    if (_handling) return;
    for (final b in capture.barcodes) {
      final raw = b.rawValue;
      if (raw == null) continue;
      final info = PairingInfo.parse(raw);
      if (info != null) {
        _handling = true;
        _open(info.hosts, info.port, info.pin);
        return;
      }
    }
  }

  Future<void> _open(List<String> hosts, int port, String pin) async {
    _handling = true;
    // Free the camera while watching.
    _scanner?.dispose();
    _scanner = null;
    if (mounted) setState(() {});
    await Navigator.of(context).push(
      MaterialPageRoute<void>(
        builder: (_) => ViewingScreen(hosts: hosts, port: port, pin: pin),
      ),
    );
    _handling = false;
    if (!mounted) return;
    if (_tab == _Tab.qr) {
      setState(() => _scanner = _newScanner());
    } else if (_tab == _Tab.nearby) {
      _found.clear();
      KcastNative.startDiscovery();
    }
  }

  Future<String?> _askPin() async {
    final controller = TextEditingController();
    final result = await showDialog<String>(
      context: context,
      builder: (ctx) => AlertDialog(
        title: const Text('Enter PIN'),
        content: TextField(
          controller: controller,
          autofocus: true,
          keyboardType: TextInputType.number,
          inputFormatters: [
            FilteringTextInputFormatter.digitsOnly,
            LengthLimitingTextInputFormatter(6),
          ],
          decoration: const InputDecoration(hintText: '6-digit PIN'),
        ),
        actions: [
          TextButton(
            onPressed: () => Navigator.of(ctx).pop(),
            child: const Text('Cancel'),
          ),
          FilledButton(
            onPressed: () => Navigator.of(ctx).pop(controller.text),
            child: const Text('Join'),
          ),
        ],
      ),
    );
    controller.dispose();
    return result;
  }

  Future<void> _joinNearby(CaptureEvent e) async {
    var pin = '';
    if (e.pinRequired) {
      final entered = await _askPin();
      if (entered == null || entered.isEmpty) return;
      pin = entered;
    }
    if (e.host == null) return;
    await _open(<String>[e.host!], e.port, pin);
  }

  bool get _canJoinManual {
    final pinOk = _pin.text.isEmpty || _pin.text.length == 6;
    return _host.text.trim().isNotEmpty && pinOk;
  }

  void _joinManual() {
    var host = _host.text.trim();
    var port = KcastNative.defaultPort;
    final colon = host.lastIndexOf(':');
    if (colon > 0) {
      final parsed = int.tryParse(host.substring(colon + 1));
      if (parsed != null) {
        port = parsed;
        host = host.substring(0, colon);
      }
    }
    _open(<String>[host], port, _pin.text);
  }

  @override
  Widget build(BuildContext context) {
    return GradientPage(
      title: 'Receive Screen',
      child: Column(
        children: [
          Row(
            children: [
              Expanded(
                child: _TabButton(
                  icon: Icons.qr_code_scanner,
                  label: 'Scan QR',
                  selected: _tab == _Tab.qr,
                  onTap: () => _setTab(_Tab.qr),
                ),
              ),
              const SizedBox(width: 8),
              Expanded(
                child: _TabButton(
                  icon: Icons.wifi_find,
                  label: 'Nearby',
                  selected: _tab == _Tab.nearby,
                  onTap: () => _setTab(_Tab.nearby),
                ),
              ),
              const SizedBox(width: 8),
              Expanded(
                child: _TabButton(
                  icon: Icons.dialpad,
                  label: 'Manual',
                  selected: _tab == _Tab.manual,
                  onTap: () => _setTab(_Tab.manual),
                ),
              ),
            ],
          ),
          const SizedBox(height: 20),
          if (_tab == _Tab.qr) _buildQr(),
          if (_tab == _Tab.nearby) _buildNearby(),
          if (_tab == _Tab.manual) _buildManual(),
        ],
      ),
    );
  }

  Widget _buildQr() {
    final scanner = _scanner;
    return Column(
      children: [
        const Text(
          'Scan the QR code',
          style: TextStyle(
            color: AppColors.ink,
            fontSize: 20,
            fontWeight: FontWeight.w800,
          ),
        ),
        const SizedBox(height: 4),
        const Text(
          'Point the camera at the QR code on the broadcaster\'s phone.',
          textAlign: TextAlign.center,
          style: TextStyle(color: AppColors.muted),
        ),
        const SizedBox(height: 16),
        ClipRRect(
          borderRadius: BorderRadius.circular(20),
          child: SizedBox(
            height: 320,
            width: double.infinity,
            child: scanner == null
                ? Container(color: Colors.black)
                : MobileScanner(controller: scanner, onDetect: _onDetect),
          ),
        ),
      ],
    );
  }

  Widget _buildNearby() {
    final items = _found.values.toList();
    return Column(
      crossAxisAlignment: CrossAxisAlignment.start,
      children: [
        const Text(
          'Nearby broadcasts',
          style: TextStyle(
            color: AppColors.ink,
            fontSize: 20,
            fontWeight: FontWeight.w800,
          ),
        ),
        const SizedBox(height: 4),
        const Text(
          'Connect to the broadcaster\'s hotspot or the same Wi-Fi first.',
          style: TextStyle(color: AppColors.muted),
        ),
        const SizedBox(height: 16),
        if (items.isEmpty)
          const SheetCard(
            child: Row(
              children: [
                SizedBox(
                  width: 22,
                  height: 22,
                  child: CircularProgressIndicator(strokeWidth: 2.5),
                ),
                SizedBox(width: 14),
                Expanded(
                  child: Text(
                    'Searching... If nothing appears, use Scan QR or Manual.',
                    style: TextStyle(color: AppColors.muted),
                  ),
                ),
              ],
            ),
          ),
        for (final e in items)
          Padding(
            padding: const EdgeInsets.only(bottom: 10),
            child: GestureDetector(
              onTap: () => _joinNearby(e),
              child: SheetCard(
                child: Row(
                  children: [
                    const Icon(Icons.cast_connected,
                        color: AppColors.purpleDark, size: 30),
                    const SizedBox(width: 12),
                    Expanded(
                      child: Column(
                        crossAxisAlignment: CrossAxisAlignment.start,
                        children: [
                          Text(
                            e.name ?? 'K-Cast',
                            style: const TextStyle(
                              color: AppColors.ink,
                              fontWeight: FontWeight.w700,
                            ),
                          ),
                          Text(
                            '${e.host}:${e.port}',
                            style: const TextStyle(
                                color: AppColors.muted, fontSize: 13),
                          ),
                        ],
                      ),
                    ),
                    if (e.pinRequired)
                      const Icon(Icons.lock_outline, color: AppColors.muted),
                    const Icon(Icons.chevron_right, color: AppColors.muted),
                  ],
                ),
              ),
            ),
          ),
      ],
    );
  }

  Widget _buildManual() {
    return Column(
      children: [
        const Text(
          'Connect manually',
          style: TextStyle(
            color: AppColors.ink,
            fontSize: 20,
            fontWeight: FontWeight.w800,
          ),
        ),
        const SizedBox(height: 4),
        const Text(
          'Type the address and PIN shown on the broadcaster\'s Live Broadcast '
          'screen.',
          textAlign: TextAlign.center,
          style: TextStyle(color: AppColors.muted),
        ),
        const SizedBox(height: 16),
        TextField(
          controller: _host,
          keyboardType: TextInputType.url,
          onChanged: (_) => setState(() {}),
          style: const TextStyle(color: AppColors.ink, fontSize: 18),
          decoration: InputDecoration(
            labelText: 'Broadcaster address',
            hintText: '192.168.43.1',
            filled: true,
            fillColor: Colors.white,
            border: OutlineInputBorder(
              borderRadius: BorderRadius.circular(16),
              borderSide: const BorderSide(color: AppColors.border),
            ),
          ),
        ),
        const SizedBox(height: 12),
        TextField(
          controller: _pin,
          keyboardType: TextInputType.number,
          textAlign: TextAlign.center,
          inputFormatters: [
            FilteringTextInputFormatter.digitsOnly,
            LengthLimitingTextInputFormatter(6),
          ],
          onChanged: (_) => setState(() {}),
          style: const TextStyle(
            color: AppColors.ink,
            fontSize: 26,
            fontWeight: FontWeight.w800,
            letterSpacing: 8,
          ),
          decoration: InputDecoration(
            hintText: '------',
            helperText: 'Leave empty if the broadcast has no PIN',
            filled: true,
            fillColor: Colors.white,
            border: OutlineInputBorder(
              borderRadius: BorderRadius.circular(16),
              borderSide: const BorderSide(color: AppColors.border),
            ),
          ),
        ),
        const SizedBox(height: 20),
        GradientButton(
          label: 'Join Broadcast',
          icon: Icons.play_arrow_rounded,
          onPressed: _canJoinManual ? _joinManual : null,
        ),
      ],
    );
  }
}

class _TabButton extends StatelessWidget {
  const _TabButton({
    required this.icon,
    required this.label,
    required this.selected,
    required this.onTap,
  });

  final IconData icon;
  final String label;
  final bool selected;
  final VoidCallback onTap;

  @override
  Widget build(BuildContext context) {
    return GestureDetector(
      onTap: onTap,
      child: Container(
        height: 46,
        decoration: BoxDecoration(
          borderRadius: BorderRadius.circular(14),
          color: selected ? AppColors.purpleDark : Colors.white,
          border: Border.all(color: AppColors.border, width: 1.5),
        ),
        child: Row(
          mainAxisAlignment: MainAxisAlignment.center,
          children: [
            Icon(icon,
                size: 18,
                color: selected ? Colors.white : AppColors.purpleDark),
            const SizedBox(width: 5),
            Text(
              label,
              style: TextStyle(
                fontSize: 13,
                fontWeight: FontWeight.w600,
                color: selected ? Colors.white : AppColors.ink,
              ),
            ),
          ],
        ),
      ),
    );
  }
}
