import 'package:flutter/material.dart';

import '../theme/app_theme.dart';
import '../widgets/action_card.dart';
import 'cast_screen.dart';
import 'receive_screen.dart';

class HomeScreen extends StatelessWidget {
  const HomeScreen({super.key});

  @override
  Widget build(BuildContext context) {
    return Scaffold(
      body: SafeArea(
        child: Padding(
          padding: const EdgeInsets.all(20),
          child: Column(
            crossAxisAlignment: CrossAxisAlignment.start,
            children: [
              const SizedBox(height: 12),
              const Text(
                'K-Cast',
                style: TextStyle(
                  fontSize: 32,
                  fontWeight: FontWeight.w800,
                  color: Colors.white,
                ),
              ),
              const SizedBox(height: 4),
              const Text(
                'One phone broadcasts. Multiple phones watch.',
                style: TextStyle(color: AppColors.textMuted, fontSize: 15),
              ),
              const SizedBox(height: 32),
              ActionCard(
                icon: Icons.cast,
                title: 'Cast Screen',
                subtitle: 'Share this phone\'s screen with others',
                colors: const [AppColors.blue, AppColors.purple],
                onTap: () => Navigator.of(context).push(
                  MaterialPageRoute<void>(builder: (_) => const CastScreen()),
                ),
              ),
              const SizedBox(height: 16),
              ActionCard(
                icon: Icons.smart_display_outlined,
                title: 'Receive Screen',
                subtitle: 'Watch a nearby phone\'s screen',
                colors: const [AppColors.cyan, AppColors.blue],
                onTap: () => Navigator.of(context).push(
                  MaterialPageRoute<void>(
                    builder: (_) => const ReceiveScreen(),
                  ),
                ),
              ),
              const Spacer(),
              Container(
                width: double.infinity,
                padding: const EdgeInsets.all(14),
                decoration: BoxDecoration(
                  color: AppColors.surface,
                  borderRadius: BorderRadius.circular(16),
                ),
                child: const Row(
                  children: [
                    Icon(Icons.wifi_off, color: AppColors.textMuted),
                    SizedBox(width: 12),
                    Expanded(
                      child: Text(
                        'Network status will appear here.',
                        style: TextStyle(color: AppColors.textMuted),
                      ),
                    ),
                  ],
                ),
              ),
            ],
          ),
        ),
      ),
    );
  }
}
