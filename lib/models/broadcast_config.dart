import 'connection_mode.dart';

class BroadcastConfig {
  const BroadcastConfig({
    required this.mode,
    required this.quality,
    required this.fps,
    required this.maxViewers,
    this.pin,
    this.requireApproval = true,
  });

  final ConnectionMode mode;
  final String quality;
  final int fps;
  final int maxViewers;
  final String? pin;
  final bool requireApproval;
}
