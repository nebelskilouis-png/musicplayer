// Ende-zu-Ende-Test für Koppeln + Playlist-Abgleich über den echten HTTP-Server.
// Läuft am PC: flutter test test/link_sync_test.dart
import 'dart:convert';
import 'dart:io';

import 'package:flutter_test/flutter_test.dart';
import 'package:musicplayer/database/database_helper.dart';
import 'package:musicplayer/services/settings_service.dart';
import 'package:musicplayer/services/sync_service.dart';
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
const phoneId = 'PHONE123';
final phoneKey = 'k' * 32;

Future<(int, dynamic)> call(String method, String path,
    {Object? body, List<int>? bytes, Map<String, String>? q, String? key, String? id}) async {
  final c = HttpClient();
  try {
    final req = await c.openUrl(method, Uri.http('127.0.0.1:${SyncProtocol.httpPort}', path, q));
    req.headers.set('x-kobalt-key', key ?? phoneKey);
    req.headers.set('x-kobalt-id', id ?? phoneId);
    if (body != null) {
      req.headers.contentType = ContentType.json;
      req.write(jsonEncode(body));
    }
    if (bytes != null) {
      req.contentLength = bytes.length;
      req.add(bytes);
    }
    final res = await req.close();
    final t = await utf8.decoder.bind(res).join();
    return (res.statusCode, t.isEmpty ? null : jsonDecode(t));
  } finally {
    c.close(force: true);
  }
}

Future<File> mp3(String dir, String name, int seconds) async {
  await Directory(dir).create(recursive: true);
  final f = File(p.join(dir, name));
  final r = await Process.run('ffmpeg', ['-y', '-loglevel', 'error', '-f', 'lavfi', '-i', 'sine=d=$seconds', '-q:a', '9', f.path]);
  if (r.exitCode != 0) throw 'ffmpeg: ${r.stderr}';
  return f;
}

Future<List<Map<String, dynamic>>> tracksOf(int pid) => DatabaseHelper.instance.getTracksForPlaylist(pid);

void main() {
  setUpAll(() async {
    tmp = Directory.systemTemp.createTempSync('kobalt_link_test');
    music = p.join(tmp.path, 'music');
    PathProviderPlatform.instance = _FakePaths(tmp.path);
    sqfliteFfiInit();
    databaseFactory = databaseFactoryFfi;
    await AppSettings.instance.load();
    AppSettings.instance.setString(AppSettings.instance.syncMusicRoot, music);
    await KobaltLink.instance.start();
    expect(KobaltLink.instance.running.value, isTrue);
  });

  tearDownAll(() {
    try {
      tmp.deleteSync(recursive: true);
    } catch (_) {}
  });

  test('Koppeln nur mit offenem Fenster und richtigem Code', () async {
    final link = KobaltLink.instance;
    final body = {'code': '0000', 'id': phoneId, 'name': 'Handy', 'phone': true, 'key': phoneKey};

    var r = await call('POST', '/pair', body: body);
    expect(r.$1, 423, reason: 'Koppeln nicht offen');

    link.openPairing();
    final wrong = link.pairCode == '1111' ? '2222' : '1111';
    r = await call('POST', '/pair', body: {...body, 'code': wrong});
    expect(r.$1, 401);
    expect(link.peer.value, isNull);

    r = await call('POST', '/pair', body: {...body, 'code': link.pairCode});
    expect(r.$1, 200);
    expect((r.$2 as Map)['id'], link.deviceId);
    final h = await call('GET', '/hello');
    expect((h.$2 as Map)['v'], SyncProtocol.version);
    expect(link.peer.value?.id, phoneId);
    expect(link.peer.value?.isPhone, isTrue);
    expect(link.pairingOpen.value, isFalse, reason: 'Fenster schließt nach dem Koppeln');
  });

  test('Ohne Schlüssel keine Steuerung / kein Abgleich', () async {
    var r = await call('GET', '/playlists', key: 'falsch' * 5);
    expect(r.$1, 401);
    r = await call('POST', '/cmd', body: {'a': 'toggle'}, id: 'jemand');
    expect(r.$1, 401);
  });

  test('Abgleich empfangen: fehlende MP3 kopiert, Reihenfolge + Abschnitt + Entfernen übernommen', () async {
    final db = DatabaseHelper.instance;
    // Hier schon vorhanden: "Song A" in Playlist "Chill"
    final a = await mp3(p.join(music, 'alt'), 'Song A.mp3', 1);
    final pid = await db.addPlaylist('Chill', '');
    final aId = await (await db.database).insert('tracks', {
          'file_path': a.path,
          'title': 'Song A',
          'artist': 'X',
          'album': 'Y',
          'duration_ms': 1000,
          'added_at': 1,
        });
    await db.addTrackToPlaylist(pid, aId, 0);

    // Auf dem Handy: "001 - Song A.mp3" (gleicher Song, andere Nummer) + neuer "Song B"
    final phoneDir = p.join(tmp.path, 'phone');
    final b = await mp3(phoneDir, 'Song B.mp3', 2);
    var r = await call('POST', '/sync/plan', body: {
      'tracks': [
        {'k': 1, 'n': '001 - Song A.mp3', 's': a.lengthSync(), 't': 'Song A', 'a': 'X'},
        {'k': 2, 'n': 'Song B.mp3', 's': b.lengthSync(), 't': 'Song B (umbenannt)', 'a': 'Z'},
      ],
      'playlists': [
        {'id': 7, 'name': 'Chill', 'tracks': [1, 2]},
      ],
    });
    expect(r.$1, 200);
    expect((r.$2 as Map)['missing'], [2]);

    r = await call('PUT', '/sync/file', q: {'k': '2', 'n': 'Song B.mp3'}, bytes: b.readAsBytesSync());
    expect(r.$1, 200);
    final copied = File(p.join(music, 'Vom Handy', 'Song B.mp3'));
    expect(copied.existsSync(), isTrue);

    r = await call('POST', '/sync/apply', body: {
      'playlists': [
        {
          'id': 7,
          'name': 'Chill',
          'tracks': [
            {'k': 2, 'sec': 'Intro', 'at': 5},
            {'k': 1, 'at': 4},
          ],
        },
      ],
      'favorites': [2],
      'highlights': {'2': 61500, '99': 5},
    });
    expect(r.$1, 200);
    expect((r.$2 as Map)['map'], {'7': pid}, reason: 'bestehende Playlist per Name gefunden');

    var rows = await tracksOf(pid);
    expect(rows.map((e) => e['title']), ['Song B (umbenannt)', 'Song A']);
    expect(rows.first['section_name'], 'Intro');
    expect(AppSettings.instance.isFavorite(rows.first['id'] as int), isTrue);
    expect(AppSettings.instance.highlightOf(rows.first['id'] as int), const Duration(milliseconds: 61500),
        reason: 'Höhepunkt kommt mit');
    expect(AppSettings.instance.highlightMap.length, 1, reason: 'unbekannter Song wird ignoriert');

    // Zweiter Abgleich: auf dem Handy wurde Song A entfernt -> hier auch weg, keine Kopie nötig
    r = await call('POST', '/sync/plan', body: {
      'tracks': [
        {'k': 2, 'n': 'Song B.mp3', 's': b.lengthSync()},
      ],
      'playlists': [
        {'id': 7, 'name': 'Chill umbenannt', 'tracks': [2]},
      ],
    });
    expect((r.$2 as Map)['missing'], isEmpty, reason: 'Song B ist jetzt schon da');
    r = await call('POST', '/sync/apply', body: {
      'playlists': [
        {'id': 7, 'name': 'Chill umbenannt', 'tracks': [{'k': 2}]},
      ],
    });
    expect((r.$2 as Map)['map'], {'7': pid}, reason: 'gemerkte Zuordnung trotz neuem Namen');
    rows = await tracksOf(pid);
    expect(rows.map((e) => e['title']), ['Song B (umbenannt)']);
    expect((await db.getPlaylist(pid))!['name'], 'Chill umbenannt');
    expect(Directory(p.join(music, 'Vom Handy')).listSync().length, 1, reason: 'keine doppelte Kopie');
  });

  test('Playlists des anderen Geräts (für "PC -> Handy")', () async {
    final r = await call('GET', '/playlists');
    expect(r.$1, 200);
    final pls = (r.$2 as List).cast<Map>();
    final chill = pls.firstWhere((e) => e['name'] == 'Chill umbenannt');
    expect(chill['n'], 1);
  });

  test('Testzugang /debug ist ohne KOBALT_DEBUG gesperrt', () async {
    final r = await call('POST', '/debug', body: {'a': 'state'});
    expect(r.$1, 404);
  });

  test('Senden über den Sender-Weg (Gerät spricht mit sich selbst)', () async {
    final link = KobaltLink.instance;
    // Als Gegenstelle sich selbst eintragen -> echter Sende-Ablauf über HTTP
    await DatabaseHelper.instance.setSetting(
        'link_peer',
        jsonEncode(Peer(id: link.deviceId, name: 'ich', ip: '127.0.0.1', key: phoneKey, isPhone: false).toJson()));
    link.peer.value = Peer(id: link.deviceId, name: 'ich', ip: '127.0.0.1', key: phoneKey, isPhone: false);
    final pls = await DatabaseHelper.instance.getPlaylists();
    final msg = await SyncSender.instance.send([pls.first['id'] as int]);
    expect(msg, startsWith('Fertig!'));
    expect(SyncSender.instance.lastOk, isTrue);
  });

  test('Entkoppeln', () async {
    await KobaltLink.instance.unpair();
    expect(KobaltLink.instance.peer.value, isNull);
    final r = await call('GET', '/playlists', id: KobaltLink.instance.deviceId);
    expect(r.$1, 401);
  });
}
