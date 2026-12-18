/// What a K-Cast QR code carries: kcast://join?h=<ip,ip>&p=<port>&pin=<pin>
class PairingInfo {
  const PairingInfo({required this.hosts, required this.port, this.pin = ''});

  final List<String> hosts;
  final int port;
  final String pin;

  static final RegExp _ipv4 = RegExp(r'^\d{1,3}(\.\d{1,3}){3}$');
  static final RegExp _pinDigits = RegExp(r'^\d{1,6}$');

  String toUri() {
    return Uri(
      scheme: 'kcast',
      host: 'join',
      queryParameters: <String, String>{
        'h': hosts.join(','),
        'p': '$port',
        if (pin.isNotEmpty) 'pin': pin,
      },
    ).toString();
  }

  static PairingInfo? parse(String raw) {
    final uri = Uri.tryParse(raw.trim());
    if (uri == null || uri.scheme != 'kcast' || uri.host != 'join') return null;
    final h = uri.queryParameters['h'];
    final port = int.tryParse(uri.queryParameters['p'] ?? '');
    if (h == null || port == null || port < 1 || port > 65535) return null;
    final hosts = h
        .split(',')
        .map((e) => e.trim())
        .where((e) => _ipv4.hasMatch(e))
        .toList();
    if (hosts.isEmpty) return null;
    final pin = uri.queryParameters['pin'] ?? '';
    if (pin.isNotEmpty && !_pinDigits.hasMatch(pin)) return null;
    return PairingInfo(hosts: hosts, port: port, pin: pin);
  }
}
