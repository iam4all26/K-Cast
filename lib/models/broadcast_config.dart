import 'connection_mode.dart';

class BroadcastConfig {
  const BroadcastConfig({
    required this.mode,
    required this.quality,
    required this.fps,
    required this.maxViewers,
    this.usePin = true,
    this.requireApproval = true,
  });

  final ConnectionMode mode;
  final String quality;
  final int fps;
  final int maxViewers;
  /// The broadcast creates a fresh 6-digit PIN itself and renews it every 10 minutes.
  final bool usePin;
  final bool requireApproval;
}
