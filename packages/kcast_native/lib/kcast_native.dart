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
    this.admissionOpen = true,
    this.pin = '',
    this.quality = '720p',
    this.fps = 30,
    this.requireApproval = true,
    this.error,
  });

  final bool capturing;
  final int width;
  final int height;
  final int viewers;
  final int port;
  final bool admissionOpen;
  final String pin; // empty when no PIN is used
  final String quality;
  final int fps;
  final bool requireApproval;
  final String? error;

  factory CaptureStatus.fromMap(Map<dynamic, dynamic> m) {
    return CaptureStatus(
      capturing: m['capturing'] == true,
      width: (m['width'] as num?)?.toInt() ?? 0,
      height: (m['height'] as num?)?.toInt() ?? 0,
      viewers: (m['viewers'] as num?)?.toInt() ?? 0,
      port: (m['port'] as num?)?.toInt() ?? 0,
      admissionOpen: m['admissionOpen'] != false,
      pin: (m['pin'] as String?) ?? '',
      quality: (m['quality'] as String?) ?? '720p',
      fps: (m['fps'] as num?)?.toInt() ?? 30,
      requireApproval: m['requireApproval'] != false,
      error: m['error'] as String?,
    );
  }
}

/// A connected viewer, as seen by the broadcaster.
class ViewerInfo {
  const ViewerInfo({required this.id, required this.name, required this.address});

  final int id;
  final String name;
  final String address;

  factory ViewerInfo.fromMap(Map<dynamic, dynamic> m) {
    return ViewerInfo(
      id: (m['id'] as num?)?.toInt() ?? -1,
      name: (m['name'] as String?) ?? 'Unknown device',
      address: (m['address'] as String?) ?? '',
    );
  }
}

/// Event from the native engine. Types: started, stopped, stats, viewers,
/// error, viewer_closed, viewer_request, viewer_request_end, discovered, lost.
class CaptureEvent {
  const CaptureEvent({
    required this.type,
    this.fps = 0,
    this.width = 0,
    this.height = 0,
    this.kbps = 0,
    this.viewers = 0,
    this.id = -1,
    this.port = 0,
    this.pinRequired = false,
    this.name,
    this.address,
    this.host,
    this.message,
    this.pin = '',
  });

  final String type;
  final int fps;
  final int width;
  final int height;
  final int kbps;
  final int viewers;
  final int id;
  final int port;
  final bool pinRequired;
  final String? name;
  final String? address;
  final String? host;
  final String? message;
  final String pin;

  factory CaptureEvent.fromMap(Map<dynamic, dynamic> m) {
    return CaptureEvent(
      type: (m['event'] as String?) ?? 'unknown',
      fps: (m['fps'] as num?)?.toInt() ?? 0,
      width: (m['width'] as num?)?.toInt() ?? 0,
      height: (m['height'] as num?)?.toInt() ?? 0,
      kbps: (m['kbps'] as num?)?.toInt() ?? 0,
      viewers: (m['viewers'] as num?)?.toInt() ?? 0,
      id: (m['id'] as num?)?.toInt() ?? -1,
      port: (m['port'] as num?)?.toInt() ?? 0,
      pinRequired: m['pinRequired'] == true,
      name: m['name'] as String?,
      address: m['address'] as String?,
      host: m['host'] as String?,
      message: m['message'] as String?,
      pin: (m['pin'] as String?) ?? '',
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

  // One shared stream: every screen listens to the same native subscription.
  static final Stream<CaptureEvent> _sharedEvents = _events
      .receiveBroadcastStream()
      .map((dynamic e) => CaptureEvent.fromMap(e as Map<dynamic, dynamic>));

  static Stream<CaptureEvent> events() => _sharedEvents;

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

  /// Keeps the screen from dimming or locking while watching a broadcast.
  static Future<void> keepScreenOn(bool on) => _simple('keepScreenOn', {'on': on});

  static Future<String> deviceName() async {
    try {
      return await _methods.invokeMethod<String>('deviceName') ??
          'Android device';
    } on PlatformException {
      return 'Android device';
    }
  }

  /// Changes quality ('480p', '720p', '1080p') and frame rate while live.
  static Future<void> setQuality(String quality, int fps) async {
    await _methods.invokeMethod<bool>('setQuality', {'quality': quality, 'fps': fps});
  }

  /// Turns "approve each viewer" on or off while live.
  static Future<void> setRequireApproval(bool value) async {
    await _methods.invokeMethod<bool>('setRequireApproval', {'value': value});
  }

  /// Makes a new PIN now. Returns it, or null if this broadcast uses no PIN.
  static Future<String?> renewPin() async {
    return _methods.invokeMethod<String>('renewPin');
  }

  /// This app's build number (the number after + in the pubspec version). 0 if unknown.
  static Future<int> appBuild() async {
    try {
      final m = await _methods.invokeMethod<Map<dynamic, dynamic>>('appVersion');
      return (m?['code'] as num?)?.toInt() ?? 0;
    } catch (_) {
      return 0;
    }
  }

  /// Opens a web address (https only) in the browser.
  static Future<bool> openUrl(String url) async {
    try {
      return await _methods.invokeMethod<bool>('openUrl', {'url': url}) ?? false;
    } catch (_) {
      return false;
    }
  }

  /// The diagnostic log (newest last).
  static Future<String> getLog() async {
    try {
      return await _methods.invokeMethod<String>('getLog') ?? '';
    } catch (_) {
      return '';
    }
  }

  static Future<void> clearLog() async {
    try {
      await _methods.invokeMethod<bool>('clearLog');
    } catch (_) {
      // Ignore.
    }
  }

  /// Adds a line to the diagnostic log. Never include PINs or other secrets.
  static Future<void> log(String tag, String message) async {
    try {
      await _methods.invokeMethod<bool>('log', {'tag': tag, 'message': message});
    } catch (_) {
      // Logging must never break the app.
    }
  }

  /// Small saved settings (for example the theme choice). Null if nothing is saved.
  static Future<String?> getPref(String key) async {
    try {
      return await _methods.invokeMethod<String>('getPref', {'key': key});
    } catch (_) {
      return null;
    }
  }

  static Future<void> setPref(String key, String value) async {
    try {
      await _methods.invokeMethod<bool>('setPref', {'key': key, 'value': value});
    } catch (_) {
      // The setting still applies for this session.
    }
  }

  /// Shows the Android capture prompt and starts broadcasting.
  /// Returns null on success, otherwise a message to show the user.
  static Future<String?> startCapture({
    required String quality,
    required int fps,
    required int maxViewers,
    bool usePin = true,
    bool requireApproval = true,
  }) async {
    try {
      final launched = await _methods.invokeMethod<bool>('startCapture', {
            'quality': quality,
            'fps': fps,
            'maxViewers': maxViewers,
            'usePin': usePin,
            'requireApproval': requireApproval,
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

  // ---- Broadcaster: viewer management ----

  static Future<void> approveViewer(int id) => _simple('approveViewer', {'id': id});

  static Future<void> rejectViewer(int id) => _simple('rejectViewer', {'id': id});

  static Future<void> removeViewer(int id) => _simple('removeViewer', {'id': id});

  static Future<void> setAdmission(bool open) =>
      _simple('setAdmission', {'open': open});

  static Future<List<ViewerInfo>> listViewers() async {
    try {
      final list = await _methods.invokeListMethod<dynamic>('listViewers');
      return (list ?? <dynamic>[])
          .map((dynamic e) => ViewerInfo.fromMap(e as Map<dynamic, dynamic>))
          .toList();
    } on PlatformException {
      return <ViewerInfo>[];
    }
  }

  static Future<void> _simple(String method, Map<String, Object?> args) async {
    try {
      await _methods.invokeMethod<bool>(method, args);
    } on PlatformException {
      // Not broadcasting.
    }
  }

  // ---- Viewer: discovery and connection ----

  static Future<void> startDiscovery() => _simple('startDiscovery', {});

  static Future<void> stopDiscovery() => _simple('stopDiscovery', {});

  /// Connects to a broadcaster and returns a texture to show with [Texture].
  static Future<ViewerConnection> connectViewer({
    required String host,
    required int port,
    String pin = '',
    String name = 'Android device',
  }) async {
    try {
      final m = await _methods.invokeMethod<Map<dynamic, dynamic>>(
        'connectViewer',
        {'host': host, 'port': port, 'pin': pin, 'name': name},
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

  static Future<void> disconnectViewer() => _simple('disconnectViewer', {});
}
