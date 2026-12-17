import 'package:flutter/material.dart';

import '../widgets/action_card.dart';

class ReceiveScreen extends StatelessWidget {
  const ReceiveScreen({super.key});

  @override
  Widget build(BuildContext context) {
    return Scaffold(
      appBar: AppBar(title: const Text('Receive Screen')),
      body: const ComingSoonBody(
        icon: Icons.smart_display_outlined,
        message: 'Finding and watching broadcasts arrives in a later step.',
      ),
    );
  }
}
