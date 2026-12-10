import 'package:flutter/material.dart';
import 'package:flutter_test/flutter_test.dart';
import 'package:musicplayer/models/track.dart';
import 'package:musicplayer/services/audiobook_service.dart';
import 'package:musicplayer/services/settings_service.dart';
import 'package:musicplayer/widgets/highlight.dart';

void main() {
  setUpAll(() => AudiobookService.instance);

  for (final size in [const Size(360, 740), const Size(620, 1000)]) {
    testWidgets('Höhepunkt-Editor passt auf $size', (tester) async {
      tester.view.physicalSize = size;
      tester.view.devicePixelRatio = 1;
      addTearDown(tester.view.reset);
      AppSettings.instance.highlights.value = '7:83000';
      final t = Track(id: 7, filePath: '/gibt/es/nicht.mp3', title: 'Testsong', artist: 'Künstler', album: '',
          durationMs: 200000, addedAt: 0);
      await tester.pumpWidget(MaterialApp(home: HighlightEditorScreen(track: t)));
      await tester.pump(const Duration(seconds: 1));
      expect(tester.takeException(), isNull);
      expect(find.text('Hier neu festlegen'), findsOneWidget);
      expect(find.text('Gespeichert: 1:23'), findsOneWidget);
      await tester.pumpWidget(const SizedBox());
      await tester.pump(const Duration(minutes: 5));
    });
  }
}
