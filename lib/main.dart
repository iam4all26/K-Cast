import 'dart:ui';

import 'package:flutter/foundation.dart';
import 'package:flutter/material.dart';
import 'package:kcast_native/kcast_native.dart';

import 'app/app.dart';
import 'theme/theme_controller.dart';

Future<void> main() async {
  WidgetsFlutterBinding.ensureInitialized();

  // Errors go into the diagnostic log too.
  final previous = FlutterError.onError;
  FlutterError.onError = (details) {
    KcastNative.log('error', details.exceptionAsString());
    if (previous != null) {
      previous(details);
    } else {
      FlutterError.presentError(details);
    }
  };
  PlatformDispatcher.instance.onError = (error, stack) {
    KcastNative.log('error', '$error');
    return false;
  };

  await ThemeController.load();
  runApp(const KCastApp());
}
