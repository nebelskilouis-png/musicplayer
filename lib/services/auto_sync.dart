import 'dart:async';
import 'dart:io';

import 'package:flutter/foundation.dart';
import 'package:path/path.dart' as p;
import 'package:sqflite/sqflite.dart';

import '../database/database_helper.dart';
import '../models/track.dart';
import 'music_scanner.dart';
import 'settings_service.dart';
import 'sync_service.dart';

/// Automatischer Abgleich Handy <-> PC (läuft still im Hintergrund).
///
/// Jedes Gerät holt sich beim Verbinden und nach Änderungen drüben das Neue vom anderen:
/// - Songs, die drüben in einer Playlist dazugekommen sind (fehlende MP3 wird geholt)
/// - Songs, die drüben BEWUSST entfernt wurden (Entfernen in der Playlist) -> hier auch raus
/// - Höhepunkte und Überschriften nur ergänzen, nie überschreiben oder löschen
/// Nur Playlists, die es auf beiden Geräten gibt. Nichts verschwindet "von selbst":
/// fehlt ein Song nur drüben, ohne dass er dort entfernt wurde, bleibt er hier.
class AutoSync {
  AutoSync._();
  static final AutoSync instance = AutoSync._();

  /// Kurze Meldung für die Oberfläche, wenn etwas übernommen wurde
  final message = ValueNotifier<String?>(null);
  final busy = ValueNotifier<bool>(false);

  /// Stand des anderen Geräts beim letzten erfolgreichen Abgleich
  String? _pulledRev;
  Timer? _timer;

  /// Kennung des eigenen Stands (ändert sich bei jeder Änderung an Playlists/Höhepunkten)
  static final String _session = DateTime.now().millisecondsSinceEpoch.toRadixString(36);
  static String get localRev => '$_session-${DatabaseHelper.changes}';

  /// Vom Verbindungs-Check: das andere Gerät hat diesen Stand
  void onPeerRev(String? rev) {
    if (!AppSettings.instance.linkAutoSync.value) return;
    if (rev == null || rev == _pulledRev) return;
    schedule(const Duration(seconds: 12));
  }

  /// Abgleich etwas später starten (mehrere Änderungen kurz hintereinander = ein Abgleich)
  void schedule(Duration delay) {
    if (Platform.environment['KOBALT_DEBUG'] == '1') delay = delay ~/ 5; // Testmodus
    _timer?.cancel();
    _timer = Timer(delay, () => unawaited(run()));
  }

  // =====================================================================
  // Server: eigener Stand + Dateien für das andere Gerät
  // =====================================================================

  /// GET /sync/state
  Future<Map<String, Object?>> state() async {
    final db = DatabaseHelper.instance;
    final raw = await db.database;
    final pls = <Map<String, Object?>>[];
    for (final pl in await db.getPlaylists()) {
      final rows = await db.getTracksForPlaylist(pl['id'] as int);
      pls.add({
        'id': pl['id'],
        'name': pl['name'],
        'tracks': [
          for (final r in rows)
            {
              'k': SyncProtocol.cleanKey(r['file_path'] as String),
              'at': (r['pl_added_at'] as int?) ?? 0,
              't': r['title'],
              'a': r['artist'],
              if (((r['section_name'] as String?) ?? '').trim().isNotEmpty) 'sec': r['section_name'],
            }
        ],
      });
    }
    final removed = [
      for (final r in await raw.query('playlist_removed'))
        {'pl': r['playlist_id'], 'k': r['file_key'], 'at': r['removed_at']}
    ];
    final hl = <String, int>{};
    final hlMap = AppSettings.instance.highlightMap;
    if (hlMap.isNotEmpty) {
      for (final r in await raw.query('tracks', columns: ['id', 'file_path'])) {
        final ms = hlMap[r['id'] as int];
        if (ms != null) hl[SyncProtocol.cleanKey(r['file_path'] as String)] = ms;
      }
    }
    return {'rev': localRev, 'playlists': pls, 'removed': removed, 'hl': hl};
  }

  /// GET /sync/get?k=… – eine MP3 ans andere Gerät geben
  Future<void> serveFile(HttpRequest r) async {
    final k = r.uri.queryParameters['k'] ?? '';
    final t = (await tracksByKey())[k];
    final f = t == null ? null : File(t.filePath);
    if (f == null || !f.existsSync()) {
      r.response.statusCode = 404;
      await r.response.close();
      return;
    }
    r.response.headers
      ..contentType = ContentType('audio', 'mpeg')
      ..contentLength = f.lengthSync()
      ..set('x-name', Uri.encodeComponent(p.basename(f.path)));
    await r.response.addStream(f.openRead());
    await r.response.close();
  }

  /// Alte Einträge "bewusst entfernt" aufräumen (älter als ein halbes Jahr)
  static Future<void> prune() async {
    try {
      final raw = await DatabaseHelper.instance.database;
      final limit = DateTime.now().subtract(const Duration(days: 180)).millisecondsSinceEpoch;
      await raw.delete('playlist_removed', where: 'removed_at < ?', whereArgs: [limit]);
    } catch (_) {}
  }

  // =====================================================================
  // Abholen: das Neue vom anderen Gerät hier übernehmen
  // =====================================================================

  Future<void> run() async {
    final link = KobaltLink.instance;
    if (busy.value || link.peer.value == null || !AppSettings.instance.linkAutoSync.value) return;
    // Manueller Abgleich läuft gerade -> später nochmal
    if (SyncSender.instance.busy.value) {
      schedule(const Duration(minutes: 1));
      return;
    }
    busy.value = true;
    try {
      final st = await link.request('GET', '/sync/state', timeout: const Duration(seconds: 30), rediscover: false)
          as Map<String, dynamic>;
      final res = await apply(st, download: _download);
      _pulledRev = st['rev'] as String?;
      if (res.isNotEmpty) {
        message.value = 'Vom ${link.peer.value?.kind ?? 'anderen Gerät'} übernommen: $res';
      }
    } on LinkError catch (e) {
      // Ältere App drüben kennt den Abgleich noch nicht -> still ignorieren
      if (!e.message.contains('unbekannt')) debugPrint('Auto-Abgleich: ${e.message}');
    } catch (e) {
      debugPrint('Auto-Abgleich: $e');
    } finally {
      busy.value = false;
    }
  }

  /// Fehlende MP3 vom anderen Gerät holen -> Datei hier (oder null)
  Future<File?> _download(String key, Directory dir) async {
    final link = KobaltLink.instance;
    final pr = link.peer.value;
    if (pr == null) return null;
    final c = HttpClient()..connectionTimeout = const Duration(seconds: 8);
    try {
      final req = await c.getUrl(Uri(
          scheme: 'http', host: pr.ip, port: SyncProtocol.httpPort, path: '/sync/get', queryParameters: {'k': key}));
      link.authHeaders.forEach(req.headers.set);
      final res = await req.close().timeout(const Duration(seconds: 20));
      if (res.statusCode != 200) {
        await res.drain<void>();
        return null;
      }
      final name = p.basename(Uri.decodeComponent(res.headers.value('x-name') ?? '$key.mp3'));
      await dir.create(recursive: true);
      var dest = File(p.join(dir.path, name));
      var n = 2;
      while (dest.existsSync()) {
        dest = File(p.join(dir.path, '${p.basenameWithoutExtension(name)} ($n)${p.extension(name)}'));
        n++;
      }
      final tmp = File('${dest.path}.part');
      final sink = tmp.openWrite();
      try {
        await sink.addStream(res).timeout(const Duration(minutes: 3));
      } finally {
        await sink.close();
      }
      return await tmp.rename(dest.path);
    } catch (e) {
      debugPrint('Auto-Abgleich Datei $key: $e');
      return null;
    } finally {
      c.close(force: true);
    }
  }

  /// Stand des anderen Geräts hier anwenden. Gibt eine kurze Zusammenfassung zurück ('' = nichts geändert).
  /// [download]: fehlende MP3 holen (in Tests ersetzbar).
  @visibleForTesting
  Future<String> apply(Map<String, dynamic> st,
      {required Future<File?> Function(String key, Directory dir) download}) async {
    final db = DatabaseHelper.instance;
    final raw = await db.database;
    final map = await SyncReceiver.loadPlaylistMap();
    final existing = await db.getPlaylists();
    final byKey = await tracksByKey();
    Map<String, String>? rootFiles; // Musik-Ordner, nur bei Bedarf durchsucht

    // Hier bewusst entfernt: Playlist -> Song -> wann
    final mine = <int, Map<String, int>>{};
    for (final r in await raw.query('playlist_removed')) {
      mine.putIfAbsent(r['playlist_id'] as int, () => {})[r['file_key'] as String] = r['removed_at'] as int;
    }
    // Drüben bewusst entfernt
    final theirs = <String, Map<String, int>>{};
    for (final r in (st['removed'] as List? ?? const []).cast<Map>()) {
      theirs.putIfAbsent('${r['pl']}', () => {})['${r['k']}'] = (r['at'] as num).toInt();
    }

    var added = 0, removed = 0, sections = 0, files = 0;
    final musicRoot = SyncReceiver.musicRoot;

    for (final ppl in (st['playlists'] as List? ?? const []).cast<Map>()) {
      final peerId = '${ppl['id']}';
      final local = SyncReceiver.resolvePlaylist(peerId, ppl['name'] as String, existing, map);
      if (local == null) continue; // nur Playlists, die es hier schon gibt
      final pid = local['id'] as int;
      final folder = ((local['folder_path'] as String?) ?? '').isNotEmpty &&
              Directory(local['folder_path'] as String).existsSync()
          ? local['folder_path'] as String
          : null;
      final rows = await db.getTracksForPlaylist(pid);
      final localByKey = <String, Map<String, dynamic>>{};
      for (final r in rows) {
        localByKey.putIfAbsent(SyncProtocol.cleanKey(r['file_path'] as String), () => r);
      }
      final peerTracks = (ppl['tracks'] as List? ?? const []).cast<Map>();

      // 1) Drüben bewusst entfernt -> hier auch (nur wenn hier nicht erst danach wieder hinzugefügt)
      final drop = <Map<String, dynamic>>[];
      (theirs[peerId] ?? const {}).forEach((k, at) {
        final r = localByKey[k];
        if (r != null && ((r['pl_added_at'] as int?) ?? 0) < at) drop.add(r);
      });
      final dropIds = drop.map((r) => r['id'] as int).toSet();

      // 2) Drüben dazugekommen -> hier ergänzen (außer hier bewusst entfernt, nachdem es drüben dazukam)
      final newIds = <String, int>{}; // Schlüssel -> Track-Id hier
      final newAt = <String, int>{};
      for (final pt in peerTracks) {
        final k = pt['k'] as String;
        if (localByKey.containsKey(k) || newIds.containsKey(k)) continue;
        final at = (pt['at'] as num?)?.toInt() ?? 0;
        final gone = mine[pid]?[k];
        if (gone != null && gone >= at) continue;
        var t = byKey[k];
        if (t == null || !File(t.filePath).existsSync()) {
          // Datei schon irgendwo im Musik-Ordner?
          rootFiles ??= await _scanRoot(musicRoot);
          var path = rootFiles[k];
          if (path == null) {
            final f = await download(k, Directory(folder ?? p.join(musicRoot, SyncReceiver.incomingFolderName)));
            if (f == null) continue; // klappt beim nächsten Mal
            files++;
            path = f.path;
            rootFiles[k] = path;
          }
          final id = await MusicScanner.trackIdForFile(File(path));
          if (id == null || id <= 0) continue;
          final title = (pt['t'] as String?)?.trim() ?? '';
          if (title.isNotEmpty) await db.updateTrackInfo(id, title, (pt['a'] as String?) ?? '');
          final row = (await raw.query('tracks', where: 'id = ?', whereArgs: [id], limit: 1)).firstOrNull;
          if (row == null) continue;
          t = Track.fromMap(row);
          byKey[k] = t;
        }
        if (t.id == null || rows.any((r) => r['id'] == t!.id)) continue;
        newIds[k] = t.id!;
        newAt[k] = at;
      }

      // 3) Überschriften nur ergänzen
      final secs = <int, String>{};
      for (final pt in peerTracks) {
        final sec = (pt['sec'] as String?)?.trim() ?? '';
        final r = localByKey[pt['k']];
        if (sec.isEmpty || r == null || dropIds.contains(r['id'])) continue;
        if (((r['section_name'] as String?) ?? '').trim().isEmpty) secs[r['id'] as int] = sec;
      }

      if (drop.isEmpty && newIds.isEmpty && secs.isEmpty) continue;

      // Neue Reihenfolge: Neues direkt hinter seinem Vorgänger von drüben
      final order = [for (final r in rows) if (!dropIds.contains(r['id'])) r['id'] as int];
      final idOfKey = <String, int>{
        for (final r in rows)
          if (!dropIds.contains(r['id'])) SyncProtocol.cleanKey(r['file_path'] as String): r['id'] as int,
      };
      for (var i = 0; i < peerTracks.length; i++) {
        final k = peerTracks[i]['k'] as String;
        final id = newIds[k];
        if (id == null) continue;
        var at = 0;
        for (var j = i - 1; j >= 0; j--) {
          final prev = idOfKey[peerTracks[j]['k'] as String];
          if (prev != null) {
            at = order.indexOf(prev) + 1;
            break;
          }
        }
        order.insert(at, id);
        idOfKey[k] = id;
      }

      await raw.transaction((txn) async {
        for (final r in drop) {
          await txn.delete('playlist_tracks', where: 'playlist_id = ? AND track_id = ?', whereArgs: [pid, r['id']]);
          if (folder != null) {
            await txn.insert('playlist_excluded', {'playlist_id': pid, 'file_path': r['file_path']},
                conflictAlgorithm: ConflictAlgorithm.ignore);
          }
        }
        for (final e in newIds.entries) {
          await txn.insert('playlist_tracks', {
            'playlist_id': pid,
            'track_id': e.value,
            'position': 0,
            'added_at': newAt[e.key] ?? DateTime.now().millisecondsSinceEpoch,
            'section_name': null,
          });
        }
        final batch = txn.batch();
        for (var i = 0; i < order.length; i++) {
          batch.update('playlist_tracks', {'position': i},
              where: 'playlist_id = ? AND track_id = ?', whereArgs: [pid, order[i]]);
        }
        secs.forEach((id, sec) => batch.update('playlist_tracks', {'section_name': sec},
            where: 'playlist_id = ? AND track_id = ?', whereArgs: [pid, id]));
        await batch.commit(noResult: true);
      });
      DatabaseHelper.changes++;
      added += newIds.length;
      removed += drop.length;
      sections += secs.length;
      // Zwischendurch Luft lassen, damit die Oberfläche flüssig bleibt
      await Future<void>.delayed(const Duration(milliseconds: 20));
    }

    // 4) Höhepunkte nur ergänzen
    final st0 = AppSettings.instance;
    final hlChanges = <int, int?>{};
    (st['hl'] as Map? ?? const {}).forEach((k, v) {
      final t = byKey['$k'];
      if (t?.id == null || v is! num) return;
      if (st0.highlightOf(t!.id) == null) hlChanges[t.id!] = v.toInt();
    });
    if (hlChanges.isNotEmpty) st0.setHighlights(hlChanges);

    if (added + removed + sections + hlChanges.length > 0) MusicScanner.libraryChanged.value++;
    String n(int c, String one, String many) => c == 1 ? '1 $one' : '$c $many';
    return [
      if (added > 0) n(added, 'neuer Song', 'neue Songs'),
      if (files > 0) n(files, 'MP3 kopiert', 'MP3s kopiert'),
      if (removed > 0) '${n(removed, 'Song', 'Songs')} entfernt',
      if (sections > 0) n(sections, 'Überschrift', 'Überschriften'),
      if (hlChanges.isNotEmpty) n(hlChanges.length, 'Höhepunkt', 'Höhepunkte'),
    ].join(', ');
  }

  static Future<Map<String, String>> _scanRoot(String root) async {
    final out = <String, String>{};
    final dir = Directory(root);
    if (!await dir.exists()) return out;
    try {
      await for (final e in dir.list(recursive: true, followLinks: false)) {
        if (e is File && e.path.toLowerCase().endsWith('.mp3')) {
          out.putIfAbsent(SyncProtocol.cleanKey(e.path), () => e.path);
        }
      }
    } catch (_) {}
    return out;
  }
}
