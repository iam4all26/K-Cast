import 'package:flutter/material.dart';

import '../theme/app_theme.dart';
import '../widgets/common.dart';

class ViewerManagementScreen extends StatefulWidget {
  const ViewerManagementScreen({super.key, required this.maxViewers});

  final int maxViewers;

  @override
  State<ViewerManagementScreen> createState() => _ViewerManagementScreenState();
}

class _ViewerManagementScreenState extends State<ViewerManagementScreen> {
  // Demo names from the design mock-up. Real viewers arrive with networking.
  final List<String> _viewers = [
    'Infinix Note 30',
    'TECNO Spark 20',
    'Samsung A14',
    'Redmi 12',
    'Itel P55',
  ];
  bool _admissionOpen = true;

  @override
  Widget build(BuildContext context) {
    return GradientPage(
      title: 'Viewers (${_viewers.length}/${widget.maxViewers})',
      child: Column(
        crossAxisAlignment: CrossAxisAlignment.start,
        children: [
          const PreviewNote('Demo viewers shown for the design preview.'),
          const SizedBox(height: 12),
          if (_viewers.isEmpty)
            const Padding(
              padding: EdgeInsets.symmetric(vertical: 24),
              child: Center(
                child: Text(
                  'No viewers connected.',
                  style: TextStyle(color: AppColors.muted),
                ),
              ),
            ),
          for (final name in _viewers)
            Padding(
              padding: const EdgeInsets.only(bottom: 10),
              child: SheetCard(
                child: Row(
                  children: [
                    const CircleAvatar(
                      backgroundColor: AppColors.border,
                      child: Icon(Icons.person, color: AppColors.purpleDark),
                    ),
                    const SizedBox(width: 12),
                    Expanded(
                      child: Column(
                        crossAxisAlignment: CrossAxisAlignment.start,
                        children: [
                          Text(
                            name,
                            style: const TextStyle(
                              color: AppColors.ink,
                              fontWeight: FontWeight.w700,
                            ),
                          ),
                          const Text(
                            'Viewing now',
                            style: TextStyle(
                                color: AppColors.green, fontSize: 13),
                          ),
                        ],
                      ),
                    ),
                    PopupMenuButton<String>(
                      onSelected: (_) =>
                          setState(() => _viewers.remove(name)),
                      itemBuilder: (_) => const [
                        PopupMenuItem<String>(
                          value: 'remove',
                          child: Text('Remove viewer'),
                        ),
                      ],
                    ),
                  ],
                ),
              ),
            ),
          const SizedBox(height: 12),
          GradientButton(
            label: _admissionOpen ? 'Pause New Viewers' : 'Allow New Viewer',
            icon: _admissionOpen ? Icons.lock_outline : Icons.add,
            onPressed: () => setState(() => _admissionOpen = !_admissionOpen),
          ),
        ],
      ),
    );
  }
}
