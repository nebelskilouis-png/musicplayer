// Automatischer Abgleich: nur Neues dazu, nur bewusst Entferntes raus, nichts überschreiben.
// Läuft am PC: flutter test test/auto_sync_test.dart
import 'dart:io';

import 'package:flutter_test/flutter_test.dart';
import 'package:musicplayer/database/database_helper.dart';
import 'package:musicplayer/services/auto_sync.dart';
import 'package:musicplayer/services/settings_service.dart';
import 'package:path/path.dart' as p;
// ignore: depend_on_referenced_packages
import 'package:path_provider_platform_interface/path_provider_platform_interface.dart';
import 'package:sqflite_common_ffi/sqflite_ffi.dart';

class _FakePaths extends PathProviderPlatform {
  final String dir;
  _FakePaths(this.dir);
  @override
  Future<String?> getApplicationSupportPath() async => dir;
  @override
  Future<String?> getApplicationDocumentsPath() async => dir;
  @override
  Future<String?> getTemporaryPath() async => dir;
}

late Directory tmp;
late String music;

Future<File> mp3(String dir, String name) async {
  await Directory(dir).create(recursive: true);
  final f = File(p.join(dir, name));
  final r = await Process.run(
      'ffmpeg', ['-y', '-loglevel', 'error', '-f', 'lavfi', '-i', 'sine=d=1', '-q:a', '9', f.path]);
  if (r.exitCode != 0) throw 'ffmpeg: ${r.stderr}';
  return f;
}

Future<int> track(File f, String title) async => (await DatabaseHelper.instance.database).insert('tracks', {
      'file_path': f.path,
      'title': title,
      'artist': 'X',
      'album': '',
      'duration_ms': 1000,
      'added_at': 1,
    });

Future<List<Map<String, dynamic>>> rowsOf(int pid) => DatabaseHelper.instance.getTracksForPlaylist(pid);

void main() {
  setUpAll(() async {
    tmp = Directory.systemTemp.createTempSync('kobalt_auto_sync');
    music = p.join(tmp.path, 'music');
    PathProviderPlatform.instance = _FakePaths(tmp.path);
    sqfliteFfiInit();
    databaseFactory = databaseFactoryFfi;
    await AppSettings.instance.load();
    AppSettings.instance.setString(AppSettings.instance.syncMusicRoot, music);
  });

  tearDownAll(() {
    try {
      tmp.deleteSync(recursive: true);
    } catch (_) {}
  });

  test('Neues dazu, bewusst Entferntes raus, nichts überschreiben', () async {
    final db = DatabaseHelper.instance;
    final raw = await db.database;
    final lib = p.join(music, 'lib');
    final a = await track(await mp3(lib, 'Alpha.mp3'), 'Alpha');
    final b = await track(await mp3(lib, 'Beta.mp3'), 'Beta');
    final c = await track(await mp3(lib, 'Gamma.mp3'), 'Gamma');
    await track(await mp3(lib, 'Delta.mp3'), 'Delta');
    // Xray liegt schon im Musik-Ordner, ist aber noch nicht in der Bibliothek
    await mp3(p.join(music, 'irgendwo'), 'Xray.mp3');

    final pid = await db.addPlaylist('Mix', '');
    for (final (i, id) in [a, b, c].indexed) {
      await db.addTrackToPlaylist(pid, id, i, addedAt: 100);
    }
    // Delta wurde HIER bewusst entfernt (nach dem Hinzufügen drüben)
    await raw.insert('playlist_removed', {'playlist_id': pid, 'file_key': 'delta', 'removed_at': 500});
    AppSettings.instance.setHighlight(b, const Duration(seconds: 10));

    final state = {
      'rev': 'x-1',
      'playlists': [
        {
          'id': 9,
          'name': 'Mix',
          'tracks': [
            {'k': 'alpha', 'at': 100, 't': 'Alpha', 'a': 'X', 'sec': 'Intro'},
            {'k': 'xray', 'at': 300, 't': 'Xray (schön)', 'a': 'Y'},
            {'k': 'beta', 'at': 100, 't': 'Beta', 'a': 'X', 'sec': 'Teil 2'},
            {'k': 'delta', 'at': 200, 't': 'Delta', 'a': 'X'},
            {'k': 'echo', 'at': 600, 't': 'Echo', 'a': 'Z'},
          ],
        },
        {
          'id': 10,
          'name': 'Nur drüben',
          'tracks': [
            {'k': 'alpha', 'at': 1}
          ],
        },
      ],
      'removed': [
        {'pl': 9, 'k': 'gamma', 'at': 400}, // drüben bewusst entfernt -> hier auch
        {'pl': 9, 'k': 'beta', 'at': 50}, // vor dem Hinzufügen hier -> bleibt
      ],
      'hl': {'alpha': 5000, 'beta': 99999, 'unbekannt': 1},
    };

    final downloaded = <String>[];
    Future<File?> fakeDownload(String key, Directory dir) async {
      downloaded.add(key);
      return mp3(dir.path, 'Echo.mp3');
    }

    final res = await AutoSync.instance.apply(state, download: fakeDownload);
    expect(downloaded, ['echo'], reason: 'nur die fehlende Datei wird geholt, Xray liegt schon im Musik-Ordner');
    expect(File(p.join(music, 'Vom Handy', 'Echo.mp3')).existsSync(), isTrue);

    final rows = await rowsOf(pid);
    expect(rows.map((r) => r['title']), ['Alpha', 'Xray (schön)', 'Beta', 'Echo'],
        reason: 'Neues hinter seinem Vorgänger, Gamma raus, Delta bleibt weg');
    expect(rows[0]['section_name'], 'Intro');
    expect(rows[2]['section_name'], 'Teil 2');
    expect(rows[1]['pl_added_at'], 300, reason: 'Hinzugefügt-Zeit wie drüben');

    expect(AppSettings.instance.highlightOf(a), const Duration(seconds: 5), reason: 'neuer Höhepunkt');
    expect(AppSettings.instance.highlightOf(b), const Duration(seconds: 10), reason: 'vorhandener bleibt');

    expect((await db.getPlaylists()).where((e) => e['name'] == 'Nur drüben'), isEmpty,
        reason: 'keine neuen Playlists');
    expect(res, contains('2 neue Songs'));
    expect(res, contains('1 MP3 kopiert'));
    expect(res, contains('1 Song entfernt'));
    expect(res, contains('2 Überschriften'));
    expect(res, contains('1 Höhepunkt'));

    // Nochmal: nichts mehr zu tun
    final again = await AutoSync.instance.apply(state, download: fakeDownload);
    expect(again, '');
    expect(downloaded.length, 1);
  });

  test('Überschrift hier wird nicht überschrieben, wieder hinzugefügt nach Entfernen kommt rüber', () async {
    final db = DatabaseHelper.instance;
    final raw = await db.database;
    final pid = (await db.getPlaylists()).firstWhere((e) => e['name'] == 'Mix')['id'] as int;
    final rows = await rowsOf(pid);
    await db.updateSectionName(pid, rows[0]['id'] as int, 'Mein Anfang');
    final state = {
      'playlists': [
        {
          'id': 9,
          'name': 'Mix',
          'tracks': [
            {'k': 'alpha', 'at': 100, 'sec': 'Anders'},
            {'k': 'delta', 'at': 900}, // drüben NACH unserem Entfernen (500) wieder hinzugefügt
          ],
        },
      ],
      'removed': [],
      'hl': {},
    };
    final res = await AutoSync.instance.apply(state, download: (k, d) async => null);
    final now = await rowsOf(pid);
    expect(now.first['section_name'], 'Mein Anfang');
    expect(now.map((r) => r['title']), contains('Delta'));
    expect(res, contains('1 neuer Song'));
    // Lokales Entfernen wird protokolliert
    await db.logRemoved(pid, 'delta');
    expect((await raw.query('playlist_removed', where: 'file_key = ?', whereArgs: ['delta'])).length, 1);
  });
}
