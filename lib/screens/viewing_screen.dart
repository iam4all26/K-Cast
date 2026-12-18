import 'dart:async';

import 'package:flutter/material.dart';
import 'package:flutter/services.dart';
import 'package:kcast_native/kcast_native.dart';

import '../theme/app_theme.dart';

/// Full-screen viewer: connects to a broadcaster and shows its screen.
///
/// Double-tap the video to hide or show the controls. While controls are
/// hidden the cast fills the whole phone (system bars hidden too).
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

enum _Orient { auto, landscape, portrait }

/// fit = whole picture with bars, fill = covers the screen (crops edges),
/// stretch = covers the screen exactly (slightly distorted).
enum _Mode { fit, fill, stretch }

class _ViewingScreenState extends State<ViewingScreen> {
  StreamSubscription<CaptureEvent>? _sub;
  int? _textureId;
  int _w = 0;
  int _h = 0;
  String _message = 'Connecting...';
  bool _failed = false;
  String _debug = '';
  int _shown = -1; // pictures the decoder has shown so far
  int _lagMs = 0; // how far behind the broadcaster the picture runs

  bool _immersive = false; // controls and system bars hidden
  _Mode _mode = _Mode.fit;
  _Orient _orient = _Orient.auto;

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
    KcastNative.keepScreenOn(false);
    // Give the rest of the app its normal screen back.
    SystemChrome.setEnabledSystemUIMode(SystemUiMode.edgeToEdge);
    SystemChrome.setPreferredOrientations(<DeviceOrientation>[]);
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
    final result = r;
    final texture = result?.textureId;
    if (result == null || result.error != null || texture == null) {
      setState(() {
        _failed = true;
        _message = result?.error ?? 'Could not connect.';
      });
      return;
    }
    KcastNative.keepScreenOn(true);
    setState(() {
      _textureId = texture;
      _w = result.width;
      _h = result.height;
    });
  }

  void _onEvent(CaptureEvent e) {
    if (!mounted) return;
    if (e.type == 'viewer_debug') {
      setState(() {
        _debug = e.message ?? '';
        _shown = e.width;
        _lagMs = e.height;
      });
      return;
    }
    if (e.type == 'viewer_size' && e.width > 0 && e.height > 0) {
      // The broadcaster rotated their phone.
      setState(() {
        _w = e.width;
        _h = e.height;
      });
      return;
    }
    if (e.type == 'viewer_closed') {
      final messenger = ScaffoldMessenger.of(context);
      final text = e.message ?? 'Disconnected.';
      Navigator.of(context).popUntil((route) => route.isFirst);
      messenger.showSnackBar(SnackBar(content: Text(text)));
    }
  }

  void _setImmersive(bool on) {
    setState(() {
      _immersive = on;
      // Full screen should not leave black sides, so cover the screen by default.
      if (on && _mode == _Mode.fit) _mode = _Mode.fill;
    });
    SystemChrome.setEnabledSystemUIMode(
      on ? SystemUiMode.immersiveSticky : SystemUiMode.edgeToEdge,
    );
    if (on) {
      ScaffoldMessenger.of(context)
        ..hideCurrentSnackBar()
        ..showSnackBar(
          const SnackBar(
            duration: Duration(seconds: 2),
            content: Text('Double-tap to show the controls.'),
          ),
        );
    }
  }

  void _rotate() {
    // First tap goes landscape; after that it flips between landscape and portrait.
    final next =
        _orient == _Orient.landscape ? _Orient.portrait : _Orient.landscape;
    SystemChrome.setPreferredOrientations(
      next == _Orient.landscape
          ? <DeviceOrientation>[
              DeviceOrientation.landscapeLeft,
              DeviceOrientation.landscapeRight,
            ]
          : <DeviceOrientation>[DeviceOrientation.portraitUp],
    );
    setState(() => _orient = next);
  }

  Widget _video() {
    final id = _textureId!;
    if (_mode == _Mode.stretch) {
      return SizedBox.expand(child: Texture(textureId: id));
    }
    if (_mode == _Mode.fill) {
      return ClipRect(
        child: SizedBox.expand(
          child: FittedBox(
            fit: BoxFit.cover,
            clipBehavior: Clip.hardEdge,
            child: SizedBox(
              width: _w.toDouble(),
              height: _h.toDouble(),
              child: Texture(textureId: id),
            ),
          ),
        ),
      );
    }
    return Center(
      child: AspectRatio(
        aspectRatio: _w / _h,
        child: Texture(textureId: id),
      ),
    );
  }

  Widget _status() {
    return Center(
      child: Padding(
        padding: const EdgeInsets.all(24),
        child: Column(
          mainAxisSize: MainAxisSize.min,
          children: [
            if (!_failed)
              const CircularProgressIndicator(color: Colors.white)
            else
              const Icon(Icons.error_outline, color: Colors.white70, size: 48),
            const SizedBox(height: 16),
            Text(
              _message,
              textAlign: TextAlign.center,
              style: const TextStyle(color: Colors.white, fontSize: 16),
            ),
          ],
        ),
      ),
    );
  }

  Widget _topBar(bool connected) {
    return Padding(
      padding: const EdgeInsets.fromLTRB(4, 4, 8, 4),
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
          if (connected) ...[
            Container(
              padding: const EdgeInsets.symmetric(horizontal: 8, vertical: 4),
              decoration: BoxDecoration(
                color: Colors.white24,
                borderRadius: BorderRadius.circular(8),
              ),
              child: Text(
                '${_w}x$_h',
                style: const TextStyle(color: Colors.white, fontSize: 12),
              ),
            ),
            IconButton(
              tooltip: switch (_mode) {
                _Mode.fit => 'Fit: whole picture',
                _Mode.fill => 'Fill: crop edges',
                _Mode.stretch => 'Stretch: fill exactly',
              },
              icon: Icon(
                switch (_mode) {
                  _Mode.fit => Icons.fit_screen,
                  _Mode.fill => Icons.crop,
                  _Mode.stretch => Icons.open_in_full,
                },
                color: Colors.white,
              ),
              onPressed: () => setState(() {
                _mode = _Mode.values[(_mode.index + 1) % _Mode.values.length];
              }),
            ),
            IconButton(
              tooltip: 'Rotate',
              icon: const Icon(Icons.screen_rotation, color: Colors.white),
              onPressed: _rotate,
            ),
            IconButton(
              tooltip: 'Full screen',
              icon: const Icon(Icons.fullscreen, color: Colors.white),
              onPressed: () => _setImmersive(true),
            ),
          ],
        ],
      ),
    );
  }

  Widget _disconnectButton() {
    return Padding(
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
            style: TextStyle(fontSize: 16, fontWeight: FontWeight.w700),
          ),
        ),
      ),
    );
  }

  @override
  Widget build(BuildContext context) {
    final connected = _textureId != null && _w > 0 && _h > 0;
    final hideControls = _immersive && connected;

    final Widget body;
    if (hideControls) {
      // Only the cast, over the entire phone.
      body = Focus(
        autofocus: true,
        // With a remote or keyboard: any key brings the controls back.
        onKeyEvent: (node, event) {
          if (event is KeyDownEvent) {
            _setImmersive(false);
            return KeyEventResult.handled;
          }
          return KeyEventResult.ignored;
        },
        child: SizedBox.expand(child: _video()),
      );
    } else {
      body = SafeArea(
        child: Column(
          children: [
            _topBar(connected),
            Expanded(child: connected ? _video() : _status()),
            if (connected && _debug.isNotEmpty && (_shown == 0 || _lagMs > 1500))
              Padding(
                padding: const EdgeInsets.symmetric(horizontal: 16, vertical: 6),
                child: Text(
                  _shown == 0
                      ? 'No picture yet. Trying other video decoders...\n$_debug'
                      : 'The picture is running behind.\n$_debug',
                  textAlign: TextAlign.center,
                  style: const TextStyle(color: Colors.white70, fontSize: 12),
                ),
              ),
            _disconnectButton(),
          ],
        ),
      );
    }

    return PopScope(
      // Back first leaves full screen, then disconnects.
      canPop: !hideControls,
      onPopInvokedWithResult: (didPop, result) {
        if (!didPop && hideControls) _setImmersive(false);
      },
      child: AnnotatedRegion<SystemUiOverlayStyle>(
        value: SystemUiOverlayStyle.light,
        child: Scaffold(
          backgroundColor: Colors.black,
          body: GestureDetector(
            behavior: HitTestBehavior.opaque,
            onDoubleTap: connected ? () => _setImmersive(!_immersive) : null,
            child: body,
          ),
        ),
      ),
    );
  }
}
