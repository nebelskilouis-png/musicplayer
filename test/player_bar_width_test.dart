import 'package:flutter/foundation.dart';
import 'package:flutter/material.dart';
import 'package:flutter_test/flutter_test.dart';
import 'package:musicplayer/desktop/desktop_shell.dart';
import 'package:musicplayer/services/audiobook_service.dart';
import 'package:musicplayer/services/settings_service.dart';

void main() {
  setUpAll(() {
    // Dienste vorab außerhalb der Test-Zeit anlegen (haben eigene Timer)
    Transport.instance;
    AudiobookService.instance;
    AppSettings.instance.pcBarLyrics.value = true;
    AppSettings.instance.pcBarQueue.value = true;
    AppSettings.instance.musicSpeedFeature.value = true;
    AppSettings.instance.pcBarSpeed.value = true;
  });
  for (final w in [1920.0, 1200.0, 1080.0, 900.0, 768.0, 600.0, 480.0]) {
    testWidgets('Player-Leiste passt bei Breite $w', (tester) async {
      debugDefaultTargetPlatformOverride = TargetPlatform.linux;
      tester.view.physicalSize = Size(w, 400);
      tester.view.devicePixelRatio = 1;
      addTearDown(tester.view.reset);
      await tester.pumpWidget(MaterialApp(
        home: Scaffold(
          body: Align(
            alignment: Alignment.bottomCenter,
            child: DesktopPlayerBar(
              big: false, lyricsOpen: false, lyricsBig: false, queueOpen: false,
              onBig: () {}, onLyrics: () {}, onQueue: () {}, onLyricsBig: () {},
            ),
          ),
        ),
      ));
      await tester.pump();
      expect(tester.takeException(), isNull);
      final slider = find.byType(Slider);
      // ignore: avoid_print
      print('$w: Regler ${slider.evaluate().map((e) => tester.getSize(find.byWidget(e.widget)).width).toList()}, '
          'Menü ${find.byIcon(Icons.more_horiz).evaluate().isNotEmpty}');
      await tester.pumpWidget(const SizedBox());
      await tester.pump(const Duration(minutes: 5));
      debugDefaultTargetPlatformOverride = null;
    });
  }
}
