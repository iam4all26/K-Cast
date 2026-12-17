import 'package:flutter/material.dart';

import '../widgets/action_card.dart';

class CastScreen extends StatelessWidget {
  const CastScreen({super.key});

  @override
  Widget build(BuildContext context) {
    return Scaffold(
      appBar: AppBar(title: const Text('Cast Screen')),
      body: const ComingSoonBody(
        icon: Icons.cast,
        message: 'Screen capture and broadcasting arrive in the next step.',
      ),
    );
  }
}
