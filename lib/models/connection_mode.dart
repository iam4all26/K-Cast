enum ConnectionMode { hotspot, wifi }

extension ConnectionModeLabel on ConnectionMode {
  String get label =>
      this == ConnectionMode.hotspot ? 'Hotspot' : 'Existing Wi-Fi';
}
