import 'dart:async';
import 'dart:convert';
import 'dart:io';

import 'package:flutter/material.dart';
import 'package:flutter/services.dart';
import 'package:kcast_native/kcast_native.dart';

import '../theme/app_theme.dart';

/// What the update file on your web page says.
class UpdateInfo {
  const UpdateInfo({
    required this.latestBuild,
    required this.minBuild,
    required this.latestVersion,
    required this.url,
    required this.message,
    required this.forceMessage,
  });

  final int latestBuild;
  final int minBuild;
  final String latestVersion;
  final String url;
  final String message;
  final String forceMessage;
}

/// Checks a small update.json that you host, and asks the person to update.
///
/// - current build below `min_build`  -> forced: the app is blocked until updated
/// - current build below `latest_build` -> optional: "Update" or "Later"
/// Offline, the last forced minimum that was seen still applies.
class UpdateChecker {
  static bool _busy = false;
  static bool _laterChosen = false;

  static Future<String> _configuredUrl() async {
    try {
      final text = await rootBundle.loadString('assets/config/update_url.txt');
      for (final raw in text.split('\n')) {
        final line = raw.trim();
        if (line.isNotEmpty && !line.startsWith('#')) return line;
      }
    } catch (_) {
      // No config file: updates are off.
    }
    return '';
  }

  static Future<UpdateInfo?> _fetch(String url) async {
    if (!url.startsWith('https://')) return null;
    final client = HttpClient()..connectionTimeout = const Duration(seconds: 6);
    try {
      final request = await client.getUrl(Uri.parse(url));
      request.headers.set('Cache-Control', 'no-cache');
      final response = await request.close().timeout(const Duration(seconds: 8));
      if (response.statusCode != 200) return null;
      final body = await response
          .transform(utf8.decoder)
          .join()
          .timeout(const Duration(seconds: 8));
      if (body.length > 20000) return null;
      final map = jsonDecode(body);
      if (map is! Map) return null;
      int n(dynamic v) => v is num ? v.toInt() : int.tryParse('$v') ?? 0;
      String s(dynamic v) => v is String ? v : '';
      return UpdateInfo(
        latestBuild: n(map['latest_build']),
        minBuild: n(map['min_build']),
        latestVersion: s(map['latest_version']),
        url: s(map['download_url']),
        message: s(map['message']),
        forceMessage: s(map['force_message']),
      );
    } catch (_) {
      return null; // Offline or unreachable: never bother the person.
    } finally {
      client.close(force: true);
    }
  }

  /// Call when the Home screen opens or the app comes back to the front.
  static Future<void> run(BuildContext context) async {
    if (_busy) return;
    _busy = true;
    try {
      final current = await KcastNative.appBuild();
      if (current <= 0) return;
      final url = await _configuredUrl();
      final info = url.isEmpty ? null : await _fetch(url);
      KcastNative.log(
        'update',
        url.isEmpty
            ? 'update check is off (no address set)'
            : info == null
                ? 'update file not reachable (build $current)'
                : 'build $current, latest ${info.latestBuild}, minimum ${info.minBuild}',
      );

      var minBuild = 0;
      var downloadUrl = '';
      var forceMessage = '';
      if (info != null) {
        minBuild = info.minBuild;
        downloadUrl = info.url;
        forceMessage = info.forceMessage;
        await KcastNative.setPref('upd_min', '$minBuild');
        await KcastNative.setPref('upd_url', downloadUrl);
        await KcastNative.setPref('upd_force', forceMessage);
      } else {
        // Offline: remember the last forced minimum.
        minBuild = int.tryParse(await KcastNative.getPref('upd_min') ?? '') ?? 0;
        downloadUrl = await KcastNative.getPref('upd_url') ?? '';
        forceMessage = await KcastNative.getPref('upd_force') ?? '';
      }
      if (!context.mounted) return;

      if (minBuild > current) {
        await _showForced(context, downloadUrl, forceMessage);
        return;
      }
      if (info != null && info.latestBuild > current && !_laterChosen) {
        await _showOptional(context, info);
      }
    } finally {
      _busy = false;
    }
  }

  static Future<void> _showForced(
    BuildContext context,
    String url,
    String message,
  ) {
    return showDialog<void>(
      context: context,
      barrierDismissible: false,
      builder: (ctx) {
        return PopScope(
          canPop: false,
          child: AlertDialog(
            icon: const Icon(Icons.system_update,
                color: AppColors.purple, size: 40),
            title: const Text('Update required'),
            content: Text(
              message.isNotEmpty
                  ? message
                  : 'This version of K-Cast is no longer supported. '
                      'Please update to keep using it.',
            ),
            actions: [
              TextButton(
                onPressed: () => SystemNavigator.pop(),
                child: const Text('Close app'),
              ),
              if (url.startsWith('https://'))
                FilledButton(
                  autofocus: true,
                  onPressed: () => KcastNative.openUrl(url),
                  child: const Text('Update now'),
                ),
            ],
          ),
        );
      },
    );
  }

  static Future<void> _showOptional(BuildContext context, UpdateInfo info) async {
    final update = await showDialog<bool>(
      context: context,
      builder: (ctx) {
        return AlertDialog(
          icon: const Icon(Icons.system_update,
              color: AppColors.purple, size: 40),
          title: Text(info.latestVersion.isNotEmpty
              ? 'Update available: ${info.latestVersion}'
              : 'Update available'),
          content: Text(
            info.message.isNotEmpty
                ? info.message
                : 'A new version of K-Cast is available.',
          ),
          actions: [
            TextButton(
              onPressed: () => Navigator.of(ctx).pop(false),
              child: const Text('Later'),
            ),
            if (info.url.startsWith('https://'))
              FilledButton(
                autofocus: true,
                onPressed: () => Navigator.of(ctx).pop(true),
                child: const Text('Update now'),
              ),
          ],
        );
      },
    );
    if (update == true) {
      await KcastNative.openUrl(info.url);
    } else {
      _laterChosen = true; // Ask again next time the app is opened.
    }
  }
}
