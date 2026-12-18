import 'dart:async';

import 'package:flutter/material.dart';
import 'package:flutter/services.dart';
import 'package:kcast_native/kcast_native.dart';

import '../theme/app_theme.dart';

/// Shows the diagnostic log so it can be copied and shared when something goes wrong.
class LogScreen extends StatefulWidget {
  const LogScreen({super.key});

  @override
  State<LogScreen> createState() => _LogScreenState();
}

class _LogScreenState extends State<LogScreen> {
  String _text = '';
  Timer? _timer;
  bool _follow = true;
  final ScrollController _scroll = ScrollController();

  @override
  void initState() {
    super.initState();
    _refresh();
    _timer = Timer.periodic(const Duration(seconds: 2), (_) => _refresh());
  }

  @override
  void dispose() {
    _timer?.cancel();
    _scroll.dispose();
    super.dispose();
  }

  Future<void> _refresh() async {
    final t = await KcastNative.getLog();
    if (!mounted || t == _text) return;
    setState(() => _text = t);
    if (_follow) {
      WidgetsBinding.instance.addPostFrameCallback((_) {
        if (_scroll.hasClients) {
          _scroll.jumpTo(_scroll.position.maxScrollExtent);
        }
      });
    }
  }

  Future<void> _copy() async {
    await Clipboard.setData(ClipboardData(text: _text));
    if (!mounted) return;
    ScaffoldMessenger.of(context).showSnackBar(
      const SnackBar(content: Text('Log copied. Paste it into a message.')),
    );
  }

  Future<void> _clear() async {
    await KcastNative.clearLog();
    await _refresh();
  }

  @override
  Widget build(BuildContext context) {
    return Scaffold(
      appBar: AppBar(title: const Text('Diagnostic log')),
      body: Column(
        children: [
          Padding(
            padding: const EdgeInsets.fromLTRB(16, 8, 16, 8),
            child: Row(
              children: [
                Expanded(
                  child: FilledButton.icon(
                    onPressed: _copy,
                    icon: const Icon(Icons.copy),
                    label: const Text('Copy all'),
                  ),
                ),
                const SizedBox(width: 8),
                OutlinedButton.icon(
                  onPressed: _clear,
                  icon: const Icon(Icons.delete_outline),
                  label: const Text('Clear'),
                ),
              ],
            ),
          ),
          Padding(
            padding: const EdgeInsets.symmetric(horizontal: 16),
            child: Text(
              'The log never contains PINs or keys. It shows device names and '
              'local network addresses, so share it only with people you trust.',
              style: TextStyle(color: context.kc.muted, fontSize: 12),
            ),
          ),
          SwitchListTile(
            dense: true,
            title: const Text('Follow newest lines'),
            value: _follow,
            onChanged: (v) => setState(() => _follow = v),
          ),
          Expanded(
            child: Container(
              margin: const EdgeInsets.fromLTRB(12, 0, 12, 12),
              padding: const EdgeInsets.all(10),
              decoration: BoxDecoration(
                color: context.kc.card,
                borderRadius: BorderRadius.circular(12),
                border: Border.all(color: context.kc.border),
              ),
              child: SingleChildScrollView(
                controller: _scroll,
                child: SelectableText(
                  _text.isEmpty ? 'Nothing logged yet.' : _text,
                  style: TextStyle(
                    fontFamily: 'monospace',
                    fontSize: 11,
                    color: context.kc.ink,
                  ),
                ),
              ),
            ),
          ),
        ],
      ),
    );
  }
}
