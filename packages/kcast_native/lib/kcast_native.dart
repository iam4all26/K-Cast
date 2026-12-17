import 'dart:async';

import 'package:flutter/services.dart';

/// Snapshot of the native capture engine.
class CaptureStatus {
  const CaptureStatus({
    required this.capturing,
    required this.width,
    required this.height,
    this.error,
  });

  final bool capturing;
  final int width;
  final int height;
  final String? error;

  factory CaptureStatus.fromMap(Map<dynamic, dynamic> m) {
    return CaptureStatus(
      capturing: m['capturing'] == true,
      width: (m['width'] as num?)?.toInt() ?? 0,
      height: (m['height'] as num?)?.toInt() ?? 0,
      error: m['error'] as String?,
    );
  }
}

/// Event from the native engine: started, stopped, stats or error.
class CaptureEvent {
  const CaptureEvent({
    required this.type,
    this.fps = 0,
    this.width = 0,
    this.height = 0,
    this.message,
  });

  final String type;
  final int fps;
  final int width;
  final int height;
  final String? message;

  factory CaptureEvent.fromMap(Map<dynamic, dynamic> m) {
    return CaptureEvent(
      type: (m['event'] as String?) ?? 'unknown',
      fps: (m['fps'] as num?)?.toInt() ?? 0,
      width: (m['width'] as num?)?.toInt() ?? 0,
      height: (m['height'] as num?)?.toInt() ?? 0,
      message: m['message'] as String?,
    );
  }
}

class KcastNative {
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

  /// Shows the Android capture prompt and starts the foreground service.
  /// Returns null on success, otherwise a message to show the user.
  static Future<String?> startCapture() async {
    try {
      final launched = await _methods.invokeMethod<bool>('startCapture') ?? false;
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

  static Future<void> stopCapture() async {
    try {
      await _methods.invokeMethod<bool>('stopCapture');
    } on PlatformException {
      // Nothing to stop.
    }
  }
}
