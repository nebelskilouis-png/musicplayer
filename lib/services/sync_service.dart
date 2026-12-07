import 'dart:async';
import 'dart:convert';
import 'dart:io';
import 'dart:math';

import 'package:flutter/foundation.dart';
import 'package:path/path.dart' as p;
import 'package:path_provider/path_provider.dart';

import '../database/database_helper.dart';
import 'music_scanner.dart';
import 'playlist_sort.dart';
import 'settings_service.dart';

/// Handy -> PC übertragen: Playlists (Reihenfolge, Abschnitte, Datum), Lieblingssongs,
/// Playlist-Cover und MP3s, die auf dem PC noch fehlen. Läuft im eigenen WLAN.
///
/// PC = Empfänger (kleiner Server, Code zum Bestätigen), Handy = Sender.
class SyncProtocol {
  static const httpPort = 47800;
  static const discoveryPort = 47801;
  static const discoverMsg = 'KOBALT_DISCOVER';

  /// Gleicher Song auf beiden Geräten: Dateiname ohne Nummer, klein, nur Buchstaben/Ziffern
  static String cleanKey(String fileName) => cleanFileTitle(p.basenameWithoutExtension(fileName))
      .toLowerCase()
      .replaceAll(RegExp(r'[^a-z0-9äöüß]+'), '');
}

// =====================================================================
// PC: Empfänger
// =====================================================================

class SyncReceiver {
  SyncReceiver._();
  static final SyncReceiver instance = SyncReceiver._();

  HttpServer? _server;
  RawDatagramSocket? _udp;
  String code = '';
  final log = ValueNotifier<List<String>>([]);
  final running = ValueNotifier<bool>(false);

  /// Handy-Song-ID -> Datei auf dem PC (für die laufende Übertragung)
  final Map<int, String> _paths = {};
  final Map<int, String> _covers = {}; // Handy-Playlist-ID -> Cover-Datei
  final Map<int, (String, String)> _infos = {}; // Handy-Song-ID -> (Titel, Künstler)

  void _log(String s) => log.value = [...log.value, s];

  Future<List<String>> localIps() async {
    final out = <String>[];
    try {
      for (final ni in await NetworkInterface.list(type: InternetAddressType.IPv4)) {
        for (final a in ni.addresses) {
          if (!a.isLoopback) out.add(a.address);
        }
      }
    } catch (_) {}
    return out;
  }

  Future<void> start() async {
    if (running.value) return;
    code = (1000 + Random().nextInt(9000)).toString();
    log.value = [];
    _paths.clear();
    _covers.clear();
    _infos.clear();
    _server = await HttpServer.bind(InternetAddress.anyIPv4, SyncProtocol.httpPort, shared: true);
    _server!.listen(_handle, onError: (e) => _log('Fehler: $e'));
    try {
      _udp = await RawDatagramSocket.bind(InternetAddress.anyIPv4, SyncProtocol.discoveryPort, reuseAddress: true);
      _udp!.broadcastEnabled = true;
      _udp!.listen((ev) {
        if (ev != RawSocketEvent.read) return;
        final d = _udp!.receive();
        if (d == null) return;
        if (utf8.decode(d.data, allowMalformed: true).trim() == SyncProtocol.discoverMsg) {
          final reply = 'KOBALT|${Platform.localHostname}|${SyncProtocol.httpPort}';
          _udp!.send(utf8.encode(reply), d.address, d.port);
        }
      });
    } catch (e) {
      _log('Automatisches Finden aus ($e) – am Handy die IP eintippen.');
    }
    running.value = true;
    _log('Bereit. Warte auf das Handy…');
  }

  Future<void> stop() async {
    await _server?.close(force: true);
    _server = null;
    _udp?.close();
    _udp = null;
    running.value = false;
  }

  Future<void> _json(HttpRequest r, Object body, {int status = 200}) async {
    r.response.statusCode = status;
    r.response.headers.contentType = ContentType.json;
    r.response.write(jsonEncode(body));
    await r.response.close();
  }

  Future<dynamic> _readJson(HttpRequest r) async => jsonDecode(await utf8.decoder.bind(r).join());

  Future<void> _handle(HttpRequest r) async {
    try {
      if (r.uri.queryParameters['code'] != code) {
        await _json(r, {'error': 'Falscher Code'}, status: 401);
        return;
      }
      switch (r.uri.path) {
        case '/hello':
          _log('Handy verbunden (${r.connectionInfo?.remoteAddress.address ?? ''})');
          await _json(r, {'ok': true, 'name': Platform.localHostname});
        case '/plan':
          await _plan(r);
        case '/file':
          await _file(r);
        case '/cover':
          await _cover(r);
        case '/apply':
          await _apply(r);
        default:
          await _json(r, {'error': 'unbekannt'}, status: 404);
      }
    } catch (e) {
      _log('Fehler: $e');
      try {
        await _json(r, {'error': '$e'}, status: 500);
      } catch (_) {}
    }
  }

  String get _root => AppSettings.instance.syncMusicRoot.value;

  /// Welche Songs hat der PC schon? Gesucht wird im Musik-Ordner (inkl. Unterordner).
  Future<void> _plan(HttpRequest r) async {
    final body = await _readJson(r) as Map<String, dynamic>;
    final tracks = (body['tracks'] as List).cast<Map<String, dynamic>>();
    _log('Prüfe ${tracks.length} Songs im Musik-Ordner…');

    final byName = <String, List<(String, int)>>{};
    final byKey = <String, List<(String, int)>>{};
    final root = Directory(_root);
    if (_root.isNotEmpty && await root.exists()) {
      await for (final e in root.list(recursive: true, followLinks: false)) {
        if (e is! File || !e.path.toLowerCase().endsWith('.mp3')) continue;
        int size;
        try {
          size = e.lengthSync();
        } catch (_) {
          continue;
        }
        final name = p.basename(e.path).toLowerCase();
        byName.putIfAbsent(name, () => []).add((e.path, size));
        byKey.putIfAbsent(SyncProtocol.cleanKey(name), () => []).add((e.path, size));
      }
    }

    final missing = <int>[];
    for (final t in tracks) {
      final k = (t['k'] as num).toInt();
      final tt = (t['t'] as String?)?.trim();
      if (tt != null && tt.isNotEmpty) _infos[k] = (tt, (t['a'] as String?) ?? '');
      final name = (t['n'] as String).toLowerCase();
      final size = (t['s'] as num).toInt();
      final key = SyncProtocol.cleanKey(name);
      String? found;
      for (final c in byName[name] ?? const <(String, int)>[]) {
        if (c.$2 == size) found = c.$1;
      }
      found ??= (byKey[key] ?? const <(String, int)>[]).where((c) => c.$2 == size).firstOrNull?.$1;
      found ??= (byName[name] ?? const <(String, int)>[]).firstOrNull?.$1;
      found ??= (byKey[key] ?? const <(String, int)>[]).firstOrNull?.$1;
      if (found != null) {
        _paths[k] = found;
      } else {
        missing.add(k);
      }
    }
    _log('${tracks.length - missing.length} Songs schon auf dem PC, ${missing.length} fehlen.');
    await _json(r, {'missing': missing});
  }

  Future<void> _file(HttpRequest r) async {
    final k = int.parse(r.uri.queryParameters['k']!);
    final name = p.basename(r.uri.queryParameters['n'] ?? '$k.mp3');
    final dir = Directory(p.join(_root, 'Vom Handy'));
    await dir.create(recursive: true);
    var dest = File(p.join(dir.path, name));
    var n = 2;
    while (dest.existsSync()) {
      dest = File(p.join(dir.path, '${p.basenameWithoutExtension(name)} ($n)${p.extension(name)}'));
      n++;
    }
    final tmp = File('${dest.path}.part');
    final sink = tmp.openWrite();
    await sink.addStream(r);
    await sink.close();
    await tmp.rename(dest.path);
    _paths[k] = dest.path;
    _log('Neu: $name');
    await _json(r, {'ok': true});
  }

  Future<void> _cover(HttpRequest r) async {
    final pl = int.parse(r.uri.queryParameters['pl']!);
    final dir = Directory(p.join((await getApplicationSupportDirectory()).path, 'custom_covers'));
    await dir.create(recursive: true);
    final f = File(p.join(dir.path, 'sync_${pl}_${DateTime.now().millisecondsSinceEpoch}.jpg'));
    final sink = f.openWrite();
    await sink.addStream(r);
    await sink.close();
    _covers[pl] = f.path;
    await _json(r, {'ok': true});
  }

  /// Playlists anlegen bzw. ersetzen – exakt wie auf dem Handy.
  Future<void> _apply(HttpRequest r) async {
    final body = await _readJson(r) as Map<String, dynamic>;
    final pls = (body['playlists'] as List).cast<Map<String, dynamic>>();
    final db = DatabaseHelper.instance;
    final raw = await db.database;

    // Zuordnung Handy-Playlist -> PC-Playlist (für spätere Übertragungen)
    final settings = await db.getSettings();
    final map = <String, int>{};
    try {
      (jsonDecode(settings['sync_playlist_map'] ?? '{}') as Map).forEach((k, v) => map['$k'] = (v as num).toInt());
    } catch (_) {}
    final existing = await db.getPlaylists();
    final existingIds = existing.map((p) => p['id'] as int).toSet();

    // Track-IDs auf dem PC anlegen/finden
    final trackIds = <int, int>{};
    for (final e in _paths.entries) {
      final id = await MusicScanner.trackIdForFile(File(e.value));
      if (id != null) {
        trackIds[e.key] = id;
        final info = _infos[e.key];
        if (info != null) await db.updateTrackInfo(id, info.$1, info.$2); // Namen wie am Handy
      }
    }

    var songs = 0;
    for (final pl in pls) {
      final phoneId = '${pl['id']}';
      final name = pl['name'] as String;
      var pcId = map[phoneId];
      // Noch keine Zuordnung: gleichnamige PC-Playlist aktualisieren statt eine zweite anzulegen
      if (pcId == null || !existingIds.contains(pcId)) {
        final same = existing.where((e) => (e['name'] as String).trim().toLowerCase() == name.trim().toLowerCase());
        if (same.isNotEmpty) pcId = same.first['id'] as int;
      }
      if (pcId != null && existingIds.contains(pcId)) {
        // ab jetzt Playlist ohne Ordner -> ein Ordner-Scan verändert die Reihenfolge nicht mehr
        await raw.update('playlists', {'folder_path': ''}, where: 'id = ?', whereArgs: [pcId]);
        await raw.delete('playlist_excluded', where: 'playlist_id = ?', whereArgs: [pcId]);
      }
      if (pcId == null || !existingIds.contains(pcId)) {
        pcId = await db.addPlaylist(name, ''); // Playlist ohne Ordner: Reihenfolge bleibt genau so
        map[phoneId] = pcId;
        _log('Neue Playlist: $name');
      } else {
        await db.renamePlaylist(pcId, name);
        map[phoneId] = pcId;
        _log('Aktualisiert: $name');
      }
      await db.setPlaylistSortMode(pcId, 0); // "Eigene" Reihenfolge
      final cover = _covers[(pl['id'] as num).toInt()];
      if (cover != null) await db.updatePlaylistCover(pcId, cover);

      final rows = (pl['tracks'] as List).cast<Map<String, dynamic>>();
      final pid = pcId;
      await raw.transaction((txn) async {
        await txn.delete('playlist_tracks', where: 'playlist_id = ?', whereArgs: [pid]);
        final batch = txn.batch();
        var pos = 0;
        final seen = <int>{};
        for (final t in rows) {
          final tid = trackIds[(t['k'] as num).toInt()];
          if (tid == null || !seen.add(tid)) continue;
          final sec = (t['sec'] as String?)?.trim();
          batch.insert('playlist_tracks', {
            'playlist_id': pid,
            'track_id': tid,
            'position': pos++,
            'added_at': (t['at'] as num?)?.toInt() ?? 0,
            'section_name': (sec == null || sec.isEmpty) ? null : sec,
          });
        }
        await batch.commit(noResult: true);
        songs += pos;
      }, exclusive: true);
    }

    // Lieblingssongs dazunehmen
    final favs = (body['favorites'] as List? ?? const []).map((e) => (e as num).toInt());
    final st = AppSettings.instance;
    final set = Set<int>.of(st.favorites);
    for (final k in favs) {
      final id = trackIds[k];
      if (id != null) set.add(id);
    }
    st.setString(st.favoriteIds, set.join(','));

    await db.setSetting('sync_playlist_map', jsonEncode(map));
    MusicScanner.libraryChanged.value++;
    _log('FERTIG: ${pls.length} Playlists, $songs Songs.');
    await _json(r, {'ok': true, 'playlists': pls.length, 'songs': songs});
  }
}

// =====================================================================
// Handy: Sender
// =====================================================================

class FoundPc {
  final String name;
  final String ip;
  const FoundPc(this.name, this.ip);
}

class SyncSender {
  SyncSender._();
  static final SyncSender instance = SyncSender._();

  final status = ValueNotifier<String>('');
  final progress = ValueNotifier<double?>(null);
  final busy = ValueNotifier<bool>(false);
  bool _cancel = false;

  /// PCs im WLAN suchen (PC muss "Vom Handy übernehmen" geöffnet haben).
  Future<List<FoundPc>> discover({Duration wait = const Duration(milliseconds: 1500)}) async {
    final found = <String, FoundPc>{};
    RawDatagramSocket? s;
    try {
      s = await RawDatagramSocket.bind(InternetAddress.anyIPv4, 0);
      s.broadcastEnabled = true;
      s.listen((ev) {
        if (ev != RawSocketEvent.read) return;
        final d = s!.receive();
        if (d == null) return;
        final msg = utf8.decode(d.data, allowMalformed: true);
        if (msg.startsWith('KOBALT|')) {
          final parts = msg.split('|');
          found[d.address.address] = FoundPc(parts.length > 1 ? parts[1] : d.address.address, d.address.address);
        }
      });
      final data = utf8.encode(SyncProtocol.discoverMsg);
      for (var i = 0; i < 3; i++) {
        s.send(data, InternetAddress('255.255.255.255'), SyncProtocol.discoveryPort);
        await Future.delayed(wait ~/ 3);
      }
    } catch (e) {
      debugPrint('Suche: $e');
    } finally {
      s?.close();
    }
    return found.values.toList();
  }

  void cancel() => _cancel = true;

  Uri _u(String ip, String path, String code, [Map<String, String>? q]) => Uri(
        scheme: 'http',
        host: ip,
        port: SyncProtocol.httpPort,
        path: path,
        queryParameters: {'code': code, ...?q},
      );

  Future<dynamic> _post(HttpClient c, Uri u, Object body) async {
    final req = await c.postUrl(u);
    req.headers.contentType = ContentType.json;
    req.write(jsonEncode(body));
    final res = await req.close();
    final text = await utf8.decoder.bind(res).join();
    if (res.statusCode == 401) throw 'Falscher Code';
    if (res.statusCode != 200) throw 'PC meldet Fehler ${res.statusCode}: $text';
    return jsonDecode(text);
  }

  Future<void> _put(HttpClient c, Uri u, File f) async {
    final req = await c.putUrl(u);
    req.contentLength = await f.length();
    await req.addStream(f.openRead());
    final res = await req.close();
    await res.drain<void>();
    if (res.statusCode != 200) throw 'Upload fehlgeschlagen (${res.statusCode})';
  }

  /// Prüft Verbindung + Code.
  Future<String> hello(String ip, String code) async {
    final c = HttpClient()..connectionTimeout = const Duration(seconds: 5);
    try {
      final req = await c.getUrl(_u(ip, '/hello', code));
      final res = await req.close();
      final text = await utf8.decoder.bind(res).join();
      if (res.statusCode == 401) throw 'Falscher Code';
      if (res.statusCode != 200) throw 'Fehler ${res.statusCode}';
      return (jsonDecode(text) as Map)['name'] as String? ?? ip;
    } finally {
      c.close(force: true);
    }
  }

  /// Ausgewählte Playlists an den PC schicken.
  Future<String> send(String ip, String code, List<int> playlistIds) async {
    busy.value = true;
    _cancel = false;
    progress.value = null;
    final c = HttpClient()
      ..connectionTimeout = const Duration(seconds: 8)
      ..idleTimeout = const Duration(seconds: 30);
    try {
      status.value = 'Verbinde…';
      await hello(ip, code);

      final db = DatabaseHelper.instance;
      final allPls = {for (final p in await db.getPlaylists()) p['id'] as int: p};
      final playlists = <Map<String, Object?>>[];
      final files = <int, File>{};
      final infos = <int, (String, String)>{}; // Titel/Künstler (auch umbenannte)
      for (final id in playlistIds) {
        final pl = allPls[id];
        if (pl == null) continue;
        final rows = await loadSortedPlaylistTracks(id);
        final tracks = <Map<String, Object?>>[];
        for (final r in rows) {
          final tid = r['id'] as int;
          final f = File(r['file_path'] as String);
          if (!f.existsSync()) continue;
          files[tid] = f;
          infos[tid] = ((r['title'] as String?) ?? '', (r['artist'] as String?) ?? '');
          tracks.add({'k': tid, 'sec': r['section_name'], 'at': r['pl_added_at'] ?? r['added_at']});
        }
        playlists.add({'id': id, 'name': pl['name'], 'cover': pl['cover_path'], 'tracks': tracks});
      }

      status.value = 'PC prüft, welche Songs fehlen…';
      final plan = await _post(c, _u(ip, '/plan', code), {
        'tracks': [
          for (final e in files.entries)
            {
              'k': e.key,
              'n': p.basename(e.value.path),
              's': e.value.lengthSync(),
              if (infos[e.key] != null) 't': infos[e.key]!.$1,
              if (infos[e.key] != null) 'a': infos[e.key]!.$2,
            },
        ],
      }) as Map;
      final missing = (plan['missing'] as List).map((e) => (e as num).toInt()).toList();

      for (var i = 0; i < missing.length; i++) {
        if (_cancel) throw 'Abgebrochen';
        final f = files[missing[i]]!;
        status.value = 'Neue Songs: ${i + 1} / ${missing.length}\n${p.basename(f.path)}';
        progress.value = missing.isEmpty ? null : i / missing.length;
        await _put(c, _u(ip, '/file', code, {'k': '${missing[i]}', 'n': p.basename(f.path)}), f);
      }

      // Playlist-Cover mitschicken
      for (final pl in playlists) {
        final cover = pl['cover'] as String?;
        if (cover == null || cover.isEmpty || !File(cover).existsSync()) continue;
        try {
          await _put(c, _u(ip, '/cover', code, {'pl': '${pl['id']}'}), File(cover));
        } catch (_) {}
      }

      status.value = 'Playlists werden übernommen…';
      progress.value = null;
      final favs = AppSettings.instance.favorites.where(files.containsKey).toList();
      final res = await _post(c, _u(ip, '/apply', code), {
        'playlists': [for (final pl in playlists) {'id': pl['id'], 'name': pl['name'], 'tracks': pl['tracks']}],
        'favorites': favs,
      }) as Map;
      final msg = 'Fertig! ${res['playlists']} Playlists mit ${res['songs']} Songs auf dem PC'
          '${missing.isEmpty ? '' : ' (${missing.length} neue MP3s kopiert)'}.';
      status.value = msg;
      progress.value = 1;
      return msg;
    } catch (e) {
      status.value = e is SocketException ? 'Keine Verbindung zum PC (gleiches WLAN? Fenster am PC offen?)' : '$e';
      progress.value = null;
      rethrow;
    } finally {
      c.close(force: true);
      busy.value = false;
    }
  }
}

