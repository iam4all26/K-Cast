import 'package:flutter/material.dart';
import 'package:flutter/services.dart';

import '../theme/app_theme.dart';
import '../widgets/common.dart';
import 'viewing_screen.dart';

/// Join Session screen: scan a QR code or enter the session PIN.
class ReceiveScreen extends StatefulWidget {
  const ReceiveScreen({super.key});

  @override
  State<ReceiveScreen> createState() => _ReceiveScreenState();
}

class _ReceiveScreenState extends State<ReceiveScreen> {
  bool _usePinTab = false;
  final TextEditingController _pin = TextEditingController();

  @override
  void dispose() {
    _pin.dispose();
    super.dispose();
  }

  @override
  Widget build(BuildContext context) {
    return GradientPage(
      title: 'Receive Screen',
      child: Column(
        children: [
          const SizedBox(height: 4),
          Container(
            width: 96,
            height: 96,
            decoration: BoxDecoration(
              borderRadius: BorderRadius.circular(26),
              gradient: const LinearGradient(
                colors: [AppColors.purpleDark, AppColors.purple],
              ),
            ),
            child: Icon(
              _usePinTab ? Icons.dialpad : Icons.qr_code_2,
              color: Colors.white,
              size: 54,
            ),
          ),
          const SizedBox(height: 16),
          Text(
            _usePinTab ? 'Enter Session PIN' : 'Join a Broadcast',
            style: const TextStyle(
              color: AppColors.ink,
              fontSize: 22,
              fontWeight: FontWeight.w800,
            ),
          ),
          const SizedBox(height: 6),
          Text(
            _usePinTab
                ? 'Type the joining PIN from the broadcaster.'
                : 'Scan the QR code from the broadcaster or enter the '
                    'session PIN.',
            textAlign: TextAlign.center,
            style: const TextStyle(color: AppColors.muted),
          ),
          const SizedBox(height: 18),
          Row(
            children: [
              Expanded(
                child: _TabButton(
                  icon: Icons.qr_code_scanner,
                  label: 'Scan QR',
                  selected: !_usePinTab,
                  onTap: () => setState(() => _usePinTab = false),
                ),
              ),
              const SizedBox(width: 10),
              Expanded(
                child: _TabButton(
                  icon: Icons.dialpad,
                  label: 'Enter PIN',
                  selected: _usePinTab,
                  onTap: () => setState(() => _usePinTab = true),
                ),
              ),
            ],
          ),
          const SizedBox(height: 20),
          if (!_usePinTab)
            GradientButton(
              label: 'Scan QR Code',
              icon: Icons.qr_code_scanner,
              onPressed: () {
                ScaffoldMessenger.of(context).showSnackBar(
                  const SnackBar(
                    content: Text('QR scanning arrives in a later step.'),
                  ),
                );
              },
            )
          else ...[
            TextField(
              controller: _pin,
              keyboardType: TextInputType.number,
              textAlign: TextAlign.center,
              inputFormatters: [
                FilteringTextInputFormatter.digitsOnly,
                LengthLimitingTextInputFormatter(6),
              ],
              onChanged: (_) => setState(() {}),
              style: const TextStyle(
                color: AppColors.ink,
                fontSize: 28,
                fontWeight: FontWeight.w800,
                letterSpacing: 10,
              ),
              decoration: InputDecoration(
                hintText: '------',
                filled: true,
                fillColor: Colors.white,
                border: OutlineInputBorder(
                  borderRadius: BorderRadius.circular(16),
                  borderSide: const BorderSide(color: AppColors.border),
                ),
              ),
            ),
            const SizedBox(height: 20),
            GradientButton(
              label: 'Join Broadcast',
              icon: Icons.play_arrow_rounded,
              onPressed: _pin.text.length == 6
                  ? () => Navigator.of(context).push(
                        MaterialPageRoute<void>(
                          builder: (_) => const ViewingScreen(),
                        ),
                      )
                  : null,
            ),
          ],
        ],
      ),
    );
  }
}

class _TabButton extends StatelessWidget {
  const _TabButton({
    required this.icon,
    required this.label,
    required this.selected,
    required this.onTap,
  });

  final IconData icon;
  final String label;
  final bool selected;
  final VoidCallback onTap;

  @override
  Widget build(BuildContext context) {
    return GestureDetector(
      onTap: onTap,
      child: Container(
        height: 48,
        decoration: BoxDecoration(
          borderRadius: BorderRadius.circular(14),
          color: selected ? AppColors.purpleDark : Colors.white,
          border: Border.all(color: AppColors.border, width: 1.5),
        ),
        child: Row(
          mainAxisAlignment: MainAxisAlignment.center,
          children: [
            Icon(icon,
                size: 20,
                color: selected ? Colors.white : AppColors.purpleDark),
            const SizedBox(width: 6),
            Text(
              label,
              style: TextStyle(
                fontWeight: FontWeight.w600,
                color: selected ? Colors.white : AppColors.ink,
              ),
            ),
          ],
        ),
      ),
    );
  }
}
