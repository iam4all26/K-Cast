import 'dart:async';

import 'package:flutter/services.dart';

/// Snapshot of the native broadcast engine.
class CaptureStatus {
  const CaptureStatus({
    required this.capturing,
    required this.width,
    required this.height,
    this.viewers = 0,
    this.port = 0,
    this.error,
  });

  final bool capturing;
  final int width;
  final int height;
  final int viewers;
  final int port;
  final String? error;

  factory CaptureStatus.fromMap(Map<dynamic, dynamic> m) {
    return CaptureStatus(
      capturing: m['capturing'] == true,
      width: (m['width'] as num?)?.toInt() ?? 0,
      height: (m['height'] as num?)?.toInt() ?? 0,
      viewers: (m['viewers'] as num?)?.toInt() ?? 0,
      port: (m['port'] as num?)?.toInt() ?? 0,
      error: m['error'] as String?,
    );
  }
}

/// Event from the native engine: started, stopped, stats, viewers, error,
/// viewer_closed.
class CaptureEvent {
  const CaptureEvent({
    required this.type,
    this.fps = 0,
    this.width = 0,
    this.height = 0,
    this.kbps = 0,
    this.viewers = 0,
    this.message,
  });

  final String type;
  final int fps;
  final int width;
  final int height;
  final int kbps;
  final int viewers;
  final String? message;

  factory CaptureEvent.fromMap(Map<dynamic, dynamic> m) {
    return CaptureEvent(
      type: (m['event'] as String?) ?? 'unknown',
      fps: (m['fps'] as num?)?.toInt() ?? 0,
      width: (m['width'] as num?)?.toInt() ?? 0,
      height: (m['height'] as num?)?.toInt() ?? 0,
      kbps: (m['kbps'] as num?)?.toInt() ?? 0,
      viewers: (m['viewers'] as num?)?.toInt() ?? 0,
      message: m['message'] as String?,
    );
  }
}

/// Result of connecting to a broadcaster as a viewer.
class ViewerConnection {
  const ViewerConnection({
    this.textureId,
    this.width = 0,
    this.height = 0,
    this.error,
  });

  final int? textureId;
  final int width;
  final int height;
  final String? error;
}

class KcastNative {
  /// TCP port the broadcaster listens on.
  static const int defaultPort = 47800;

  static const MethodChannel _methods =
      MethodChannel('com.kainuwa.cast/capture');
  static const EventChannel _events =
      EventChannel('com.kainuwa.cast/capture_events');

  static Stream<CaptureEvent> events() {
    return _events.receiveBroadcastStream().map(
          (dynamic e) => CaptureEvent.fromMap(e as Map<dynamic, dynamic>),
        );
  }

  /// Android 13+ asks for notification permission. Returns true if allowed.
  static Future<bool> requestNotificationPermission() async {
    try {
      return await _methods.invokeMethod<bool>('requestNotificationPermission') ??
          false;
    } on PlatformException {
      return false;
    }
  }

  static Future<CaptureStatus> status() async {
    try {
      final m = await _methods.invokeMethod<Map<dynamic, dynamic>>('status');
      return CaptureStatus.fromMap(m ?? <dynamic, dynamic>{});
    } on PlatformException {
      return const CaptureStatus(capturing: false, width: 0, height: 0);
    }
  }

  /// Phone IPv4 addresses on Wi-Fi / hotspot interfaces.
  static Future<List<String>> localAddresses() async {
    try {
      final list = await _methods.invokeListMethod<String>('localAddresses');
      return list ?? <String>[];
    } on PlatformException {
      return <String>[];
    }
  }

  /// Shows the Android capture prompt and starts broadcasting.
  /// Returns null on success, otherwise a message to show the user.
  static Future<String?> startCapture({
    required String quality,
    required int fps,
    required int maxViewers,
    String? pin,
  }) async {
    try {
      final launched = await _methods.invokeMethod<bool>('startCapture', {
            'quality': quality,
            'fps': fps,
            'maxViewers': maxViewers,
            'pin': pin,
          }) ??
          false;
      if (!launched) {
        return 'Screen capture permission was not granted.';
      }
    } on PlatformException catch (e) {
      return e.message ?? 'Could not start screen capture.';
    }
    for (var i = 0; i < 25; i++) {
      await Future<void>.delayed(const Duration(milliseconds: 200));
      final s = await status();
      if (s.capturing) return null;
      if (s.error != null) return s.error;
    }
    return 'Screen capture did not start in time.';
  }

  static Future<void> setPaused(bool paused) async {
    try {
      await _methods.invokeMethod<bool>('setPaused', {'paused': paused});
    } on PlatformException {
      // Not broadcasting.
    }
  }

  static Future<void> stopCapture() async {
    try {
      await _methods.invokeMethod<bool>('stopCapture');
    } on PlatformException {
      // Nothing to stop.
    }
  }

  /// Connects to a broadcaster and returns a texture to show with [Texture].
  static Future<ViewerConnection> connectViewer({
    required String host,
    required int port,
    String pin = '',
  }) async {
    try {
      final m = await _methods.invokeMethod<Map<dynamic, dynamic>>(
        'connectViewer',
        {'host': host, 'port': port, 'pin': pin},
      );
      if (m == null) {
        return const ViewerConnection(error: 'No answer from the phone engine.');
      }
      final error = m['error'] as String?;
      if (error != null) return ViewerConnection(error: error);
      return ViewerConnection(
        textureId: (m['textureId'] as num?)?.toInt(),
        width: (m['width'] as num?)?.toInt() ?? 0,
        height: (m['height'] as num?)?.toInt() ?? 0,
      );
    } on PlatformException catch (e) {
      return ViewerConnection(error: e.message ?? 'Could not connect.');
    }
  }

  static Future<void> disconnectViewer() async {
    try {
      await _methods.invokeMethod<bool>('disconnectViewer');
    } on PlatformException {
      // Not connected.
    }
  }
}
