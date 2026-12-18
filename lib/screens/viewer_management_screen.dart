import 'dart:async';

import 'package:flutter/material.dart';
import 'package:kcast_native/kcast_native.dart';

import '../theme/app_theme.dart';
import '../widgets/common.dart';

class ViewerManagementScreen extends StatefulWidget {
  const ViewerManagementScreen({super.key, required this.maxViewers});

  final int maxViewers;

  @override
  State<ViewerManagementScreen> createState() => _ViewerManagementScreenState();
}

class _ViewerManagementScreenState extends State<ViewerManagementScreen> {
  StreamSubscription<CaptureEvent>? _sub;
  List<ViewerInfo> _viewers = <ViewerInfo>[];
  bool _admissionOpen = true;

  @override
  void initState() {
    super.initState();
    _sub = KcastNative.events().listen((e) {
      if (e.type == 'viewers') _refresh();
    });
    _refresh();
  }

  @override
  void dispose() {
    _sub?.cancel();
    super.dispose();
  }

  Future<void> _refresh() async {
    final list = await KcastNative.listViewers();
    final status = await KcastNative.status();
    if (!mounted) return;
    setState(() {
      _viewers = list;
      _admissionOpen = status.admissionOpen;
    });
  }

  Future<void> _remove(ViewerInfo v) async {
    await KcastNative.removeViewer(v.id);
    await _refresh();
  }

  Future<void> _toggleAdmission() async {
    final next = !_admissionOpen;
    await KcastNative.setAdmission(next);
    if (!mounted) return;
    setState(() => _admissionOpen = next);
  }

  @override
  Widget build(BuildContext context) {
    return GradientPage(
      title: 'Viewers (${_viewers.length}/${widget.maxViewers})',
      child: Column(
        crossAxisAlignment: CrossAxisAlignment.start,
        children: [
          PreviewNote(
            _admissionOpen
                ? 'New devices can ask to join.'
                : 'New devices are blocked until you allow them again.',
          ),
          const SizedBox(height: 12),
          if (_viewers.isEmpty)
            const Padding(
              padding: EdgeInsets.symmetric(vertical: 24),
              child: Center(
                child: Text(
                  'No viewers connected yet.',
                  style: TextStyle(color: AppColors.muted),
                ),
              ),
            ),
          for (final v in _viewers)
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
                            v.name,
                            style: const TextStyle(
                              color: AppColors.ink,
                              fontWeight: FontWeight.w700,
                            ),
                          ),
                          Text(
                            'Viewing now  •  ${v.address}',
                            style: const TextStyle(
                                color: AppColors.green, fontSize: 13),
                          ),
                        ],
                      ),
                    ),
                    PopupMenuButton<String>(
                      onSelected: (_) => _remove(v),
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
            onPressed: _toggleAdmission,
          ),
        ],
      ),
    );
  }
}
