import 'dart:async';
import 'dart:convert';
import 'dart:io';
import 'dart:math';

import 'package:flutter/foundation.dart';
import 'package:path/path.dart' as p;
import 'package:path_provider/path_provider.dart';

import '../database/database_helper.dart';
import '../models/track.dart';
import 'music_scanner.dart';
import 'playlist_sort.dart';
import 'audio_player_service.dart';
import 'auto_sync.dart';
import 'remote_control.dart';
import 'settings_service.dart';

/// Verbindung Handy <-> PC im eigenen WLAN.
///
/// Beide Geräte laufen gleich: jedes hat einen kleinen Server (Port 47800) und antwortet
/// auf die Suche im WLAN (UDP 47801). Einmal mit Code koppeln, danach kennen sich die
/// Geräte über einen gemeinsamen Schlüssel. Darüber laufen:
///  - Playlists abgleichen in beide Richtungen (Handy -> PC oder PC -> Handy),
///  - Fernsteuerung (Play/Pause, Weiter, Song wählen) des jeweils anderen Geräts.
class SyncProtocol {
  static const httpPort = 47800;
  static const discoveryPort = 47801;
  static const discoverMsg = 'KOBALT_DISCOVER';

  /// Stand des Protokolls. Ältere Apps (ohne diese Angabe) können beim Abgleich abbrechen.
  static const version = 4;

  /// Mindestens nötig am anderen Gerät (2 = Abgleich-Korrektur + gemeinsame Wiedergabe)
  static const minPeerVersion = 2;

  /// Gleicher Song auf beiden Geräten: Dateiname ohne Nummer, klein, nur Buchstaben/Ziffern
  static String cleanKey(String fileName) => cleanFileTitle(p.basenameWithoutExtension(fileName))
      .toLowerCase()
      .replaceAll(RegExp(r'[^a-z0-9äöüß]+'), '');

  static bool get isPhone => Platform.isAndroid || Platform.isIOS;
}

/// Das gekoppelte andere Gerät.
class Peer {
  final String id;
  final String name;
  final String ip;
  final String key;
  final bool isPhone;
  const Peer({required this.id, required this.name, required this.ip, required this.key, required this.isPhone});

  Peer withIp(String newIp) => Peer(id: id, name: name, ip: newIp, key: key, isPhone: isPhone);

  /// "PC" / "Handy" – fürs Anzeigen
  String get kind => isPhone ? 'Handy' : 'PC';

  Map<String, Object> toJson() => {'id': id, 'name': name, 'ip': ip, 'key': key, 'phone': isPhone};

  static Peer? fromJson(String? s) {
    if (s == null || s.isEmpty) return null;
    try {
      final m = jsonDecode(s) as Map<String, dynamic>;
      return Peer(
        id: m['id'] as String,
        name: m['name'] as String,
        ip: m['ip'] as String,
        key: m['key'] as String,
        isPhone: m['phone'] as bool? ?? false,
      );
    } catch (_) {
      return null;
    }
  }
}

/// Gefundenes Gerät im WLAN
class FoundDevice {
  final String id;
  final String name;
  final String ip;
  final bool isPhone;
  const FoundDevice(this.id, this.name, this.ip, this.isPhone);
}

class LinkError implements Exception {
  final String message;
  LinkError(this.message);
  @override
  String toString() => message;
}

// =====================================================================
// Server + Verbindung (läuft auf beiden Geräten)
// =====================================================================

class KobaltLink {
  KobaltLink._();
  static final KobaltLink instance = KobaltLink._();

  HttpServer? _server;
  RawDatagramSocket? _udp;
  String deviceId = '';

  /// Das gekoppelte Gerät (null = noch nicht gekoppelt)
  final peer = ValueNotifier<Peer?>(null);

  /// Läuft der Server?
  final running = ValueNotifier<bool>(false);

  /// Ist das gekoppelte Gerät gerade erreichbar? (kleiner Verbindungs-Check alle 30 s)
  final peerOnline = ValueNotifier<bool>(false);

  /// Letzte Antwort des anderen Geräts auf den Verbindungs-Check
  Map<String, dynamic> peerState = const {};
  Timer? _presence;
  int _pingFails = 0;
  bool _pinging = false;

  /// Verbindungs-Check starten – bewusst verzögert, damit der Start (Autostart am PC) nicht ruckelt
  void _startPresence() {
    _presence?.cancel();
    // Testmodus (KOBALT_DEBUG): kurze Abstände
    final fast = Platform.environment['KOBALT_DEBUG'] == '1';
    _presence = Timer(Duration(seconds: fast ? 3 : (SyncProtocol.isPhone ? 15 : 40)), () {
      unawaited(pingNow());
      _presence = Timer.periodic(Duration(seconds: fast ? 4 : 30), (_) => unawaited(pingNow()));
    });
  }

  /// Sofort prüfen, ob das andere Gerät da ist (und was es gerade macht)
  Future<void> pingNow() async {
    if (_pinging) return;
    _pinging = true;
    try {
      if (peer.value == null) {
        peerOnline.value = false;
        return;
      }
      final was = peerOnline.value;
      Map<String, dynamic>? r;
      try {
        r = ((await request('GET', '/ping', timeout: const Duration(seconds: 3), rediscover: _pingFails % 4 == 3))
                as Map)
            .cast<String, dynamic>();
        _pingFails = 0;
      } on LinkError catch (e) {
        if (e.message.contains('unbekannt')) {
          r = {}; // ältere App ohne Verbindungs-Check – aber erreichbar
        } else {
          _pingFails++;
        }
      } catch (_) {
        _pingFails++;
      }
      peerOnline.value = r != null;
      if (r == null) return;
      peerState = r;
      // Gerade (wieder) verbunden -> Neues abgleichen
      if (!was) AutoSync.instance.schedule(const Duration(seconds: 10));
      AutoSync.instance.onPeerRev(r['rev'] as String?);
      await RemoteControl.instance.onPeerPing(r);
    } finally {
      _pinging = false;
    }
  }

  /// Was beim Empfangen passiert (für die Anzeige)
  final log = ValueNotifier<List<String>>([]);

  // Koppeln: nur solange das Koppel-Fenster offen ist
  final pairingOpen = ValueNotifier<bool>(false);
  String pairCode = '';
  int _failed = 0;
  DateTime? _lockedUntil;

  String get deviceName => SyncProtocol.isPhone ? 'Handy' : Platform.localHostname;

  void _log(String s) {
    final l = [...log.value, s];
    log.value = l.length > 300 ? l.sublist(l.length - 300) : l;
  }

  Future<void> start() async {
    if (running.value || kIsWeb) return;
    final db = DatabaseHelper.instance;
    final m = await db.getSettings();
    deviceId = m['link_device_id'] ?? '';
    if (deviceId.isEmpty) {
      deviceId = _randomToken(12);
      await db.setSetting('link_device_id', deviceId);
    }
    peer.value = Peer.fromJson(m['link_peer']);
    try {
      // KOBALT_BIND nur für Tests (zwei Instanzen auf einem Rechner)
      final bind = Platform.environment['KOBALT_BIND'];
      _server = await HttpServer.bind(bind ?? InternetAddress.anyIPv4, SyncProtocol.httpPort);
      _server!.listen(_handle, onError: (e) => debugPrint('Link: $e'));
    } catch (e) {
      debugPrint('Link-Server startet nicht: $e');
      return;
    }
    try {
      _udp = await RawDatagramSocket.bind(InternetAddress.anyIPv4, SyncProtocol.discoveryPort, reuseAddress: true);
      _udp!.broadcastEnabled = true;
      _udp!.listen((ev) {
        if (ev != RawSocketEvent.read) return;
        final d = _udp!.receive();
        if (d == null) return;
        if (utf8.decode(d.data, allowMalformed: true).trim() == SyncProtocol.discoverMsg) {
          final reply = 'KOBALT|$deviceName|${SyncProtocol.httpPort}|$deviceId|${SyncProtocol.isPhone ? 1 : 0}';
          _udp!.send(utf8.encode(reply), d.address, d.port);
        }
      });
    } catch (e) {
      debugPrint('Suche im WLAN aus: $e');
    }
    running.value = true;
    _startPresence();
    unawaited(AutoSync.prune());
  }

  static String _randomToken(int bytes) {
    final r = Random.secure();
    return List.generate(bytes, (_) => r.nextInt(256).toRadixString(16).padLeft(2, '0')).join();
  }

  Future<void> _savePeer(Peer? pr) async {
    final fresh = pr != null && peer.value?.id != pr.id;
    peer.value = pr;
    if (pr == null) peerOnline.value = false;
    // Neu gekoppelt -> gleich prüfen statt erst beim nächsten Check
    if (fresh) Timer(const Duration(seconds: 3), () => unawaited(pingNow()));
    await DatabaseHelper.instance.setSetting('link_peer', pr == null ? '' : jsonEncode(pr.toJson()));
  }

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

  // ---------- Koppeln ----------

  /// Koppel-Fenster öffnen: zeigt einen Code, den das andere Gerät eintippt.
  void openPairing() {
    pairCode = (1000 + Random.secure().nextInt(9000)).toString();
    pairingOpen.value = true;
  }

  void closePairing() => pairingOpen.value = false;

  /// Mit einem gefundenen Gerät koppeln (Code steht auf dem anderen Gerät).
  Future<Peer> pair(String ip, String code) async {
    final key = _randomToken(24);
    final res = await _rawRequest(ip, 'POST', '/pair', null, body: {
      'code': code.trim(),
      'id': deviceId,
      'name': deviceName,
      'phone': SyncProtocol.isPhone,
      'key': key,
    });
    final m = res as Map<String, dynamic>;
    final pr = Peer(id: m['id'] as String, name: m['name'] as String, ip: ip, key: key, isPhone: m['phone'] == true);
    await _savePeer(pr);
    return pr;
  }

  Future<void> unpair() async {
    final pr = peer.value;
    if (pr != null) {
      try {
        await request('POST', '/unpair', timeout: const Duration(seconds: 3), rediscover: false);
      } catch (_) {}
    }
    await RemoteControl.instance.leave(stopPeer: false);
    await _savePeer(null);
  }

  // ---------- Suchen ----------

  Future<List<FoundDevice>> discover({Duration wait = const Duration(milliseconds: 1500)}) async {
    final found = <String, FoundDevice>{};
    RawDatagramSocket? s;
    try {
      s = await RawDatagramSocket.bind(InternetAddress.anyIPv4, 0);
      s.broadcastEnabled = true;
      s.listen((ev) {
        if (ev != RawSocketEvent.read) return;
        final d = s!.receive();
        if (d == null) return;
        final msg = utf8.decode(d.data, allowMalformed: true);
        if (!msg.startsWith('KOBALT|')) return;
        final parts = msg.split('|');
        final id = parts.length > 3 ? parts[3] : d.address.address;
        if (id == deviceId) return; // sich selbst nicht anzeigen
        found[id] = FoundDevice(id, parts.length > 1 ? parts[1] : d.address.address, d.address.address,
            parts.length > 4 && parts[4] == '1');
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

  // ---------- Anfragen an das andere Gerät ----------

  Future<dynamic> _rawRequest(
    String ip,
    String method,
    String path,
    String? key, {
    Object? body,
    Map<String, String>? query,
    Duration timeout = const Duration(seconds: 6),
  }) async {
    final c = HttpClient()..connectionTimeout = timeout;
    try {
      final u = Uri(scheme: 'http', host: ip, port: SyncProtocol.httpPort, path: path, queryParameters: query);
      final req = await c.openUrl(method, u).timeout(timeout);
      if (key != null) req.headers.set('x-kobalt-key', key);
      req.headers.set('x-kobalt-id', deviceId);
      if (body != null) {
        req.headers.contentType = ContentType.json;
        req.write(jsonEncode(body));
      }
      final res = await req.close().timeout(timeout);
      final text = await utf8.decoder.bind(res).join().timeout(timeout);
      if (res.statusCode == 401) {
        throw LinkError(text.contains('Code') ? 'Falscher Code' : 'Nicht mehr gekoppelt – bitte neu koppeln');
      }
      if (res.statusCode == 423) throw LinkError('Am anderen Gerät ist das Koppeln gerade nicht offen');
      if (res.statusCode == 429) throw LinkError('Zu viele falsche Codes – kurz warten');
      if (res.statusCode != 200) {
        var msg = text;
        try {
          msg = '${(jsonDecode(text) as Map)['error']}';
        } catch (_) {}
        throw LinkError('Fehler am anderen Gerät: $msg');
      }
      return text.isEmpty ? null : jsonDecode(text);
    } finally {
      c.close(force: true);
    }
  }

  /// Anfrage an das gekoppelte Gerät. Ist es unter der alten Adresse nicht erreichbar,
  /// wird es im WLAN gesucht (IP kann sich ändern).
  Future<dynamic> request(
    String method,
    String path, {
    Object? body,
    Map<String, String>? query,
    Duration timeout = const Duration(seconds: 6),
    bool rediscover = true,
  }) async {
    final pr = peer.value;
    if (pr == null) throw LinkError('Nicht gekoppelt');
    try {
      return await _rawRequest(pr.ip, method, path, pr.key, body: body, query: query, timeout: timeout);
    } on SocketException {
      if (!rediscover) rethrow;
    } on TimeoutException {
      if (!rediscover) rethrow;
    }
    final ip = await findPeerIp();
    if (ip == null || ip == pr.ip) throw LinkError('${pr.kind} nicht erreichbar (gleiches WLAN? Kobalt offen?)');
    return _rawRequest(ip, method, path, pr.key, body: body, query: query, timeout: timeout);
  }

  /// Version der App am anderen Gerät. Ältere Apps melden keine Nummer:
  /// kennt die App schon die gemeinsame Wiedergabe (/session), ist es Stand 2, sonst 1.
  Future<int> peerVersion() async {
    final hello = await request('GET', '/hello') as Map;
    final v = (hello['v'] as num?)?.toInt();
    if (v != null) return v;
    try {
      await request('GET', '/session', timeout: const Duration(seconds: 4), rediscover: false);
      return 2;
    } on LinkError catch (e) {
      if (e.message.contains('unbekannt')) return 1;
      rethrow;
    }
  }

  /// Gekoppeltes Gerät im WLAN suchen und neue Adresse merken.
  Future<String?> findPeerIp() async {
    final pr = peer.value;
    if (pr == null) return null;
    final f = (await discover()).where((d) => d.id == pr.id).firstOrNull;
    if (f == null) return null;
    if (f.ip != pr.ip) await _savePeer(pr.withIp(f.ip));
    return f.ip;
  }

  /// Adresse für Bilder (Cover) vom anderen Gerät
  Uri? peerUri(String path, [Map<String, String>? query]) {
    final pr = peer.value;
    if (pr == null) return null;
    return Uri(scheme: 'http', host: pr.ip, port: SyncProtocol.httpPort, path: path, queryParameters: query);
  }

  Map<String, String> get authHeaders => {'x-kobalt-key': peer.value?.key ?? '', 'x-kobalt-id': deviceId};

  // ---------- Server ----------

  Future<void> _json(HttpRequest r, Object? body, {int status = 200}) async {
    r.response.statusCode = status;
    r.response.headers.contentType = ContentType.json;
    r.response.write(jsonEncode(body));
    await r.response.close();
  }

  Future<dynamic> _readJson(HttpRequest r) async {
    final t = await utf8.decoder.bind(r).join();
    return t.isEmpty ? <String, dynamic>{} : jsonDecode(t);
  }

  Future<void> _handle(HttpRequest r) async {
    try {
      final path = r.uri.path;
      if (path == '/hello') {
        await _json(r, {'id': deviceId, 'name': deviceName, 'phone': SyncProtocol.isPhone, 'v': SyncProtocol.version});
        return;
      }
      if (path == '/pair') {
        await _pair(r);
        return;
      }
      // Alles andere nur für das gekoppelte Gerät
      final pr = peer.value;
      if (pr == null || r.headers.value('x-kobalt-key') != pr.key || r.headers.value('x-kobalt-id') != pr.id) {
        await _json(r, {'error': 'nicht gekoppelt'}, status: 401);
        return;
      }
      // Adresse des anderen Geräts aktuell halten
      // (nie eine Adresse dieses Geräts selbst, z.B. 127.0.0.1)
      final from = r.connectionInfo?.remoteAddress;
      if (from != null &&
          !from.isLoopback &&
          from.address != pr.ip &&
          Platform.environment['KOBALT_BIND'] == null) {
        await _savePeer(pr.withIp(from.address));
      }

      switch (path) {
        case '/unpair':
          await _json(r, {'ok': true});
          await RemoteControl.instance.onUnlink({'stop': false});
          await _savePeer(null);
        case '/sync/plan':
          await SyncReceiver.instance.plan(r, await _readJson(r) as Map<String, dynamic>);
        case '/sync/file':
          await SyncReceiver.instance.file(r);
        case '/sync/cover':
          await SyncReceiver.instance.cover(r);
        case '/sync/apply':
          await _json(r, await SyncReceiver.instance.apply(await _readJson(r) as Map<String, dynamic>));
        case '/sync/push':
          // Das andere Gerät möchte, dass WIR an es senden (Richtung "von hier nach dort")
          final body = await _readJson(r) as Map<String, dynamic>;
          final ids = (body['ids'] as List).map((e) => (e as num).toInt()).toList();
          if (SyncSender.instance.busy.value) {
            await _json(r, {'error': 'läuft schon'}, status: 409);
            return;
          }
          unawaited(SyncSender.instance.send(ids).catchError((_) => ''));
          await _json(r, {'ok': true});
        case '/sync/status':
          final s = SyncSender.instance;
          await _json(r, {'busy': s.busy.value, 'status': s.status.value, 'progress': s.progress.value, 'ok': s.lastOk});
        case '/sync/cancel':
          SyncSender.instance.cancel();
          await _json(r, {'ok': true});
        case '/playlists':
          await _json(r, await _playlists());
        case '/ping':
          // Verbindungs-Check: Version, Stand der Playlists, spielt gerade Musik?
          final au = AudioPlayerService.instance;
          await _json(r, {
            'v': SyncProtocol.version,
            'rev': AutoSync.localRev,
            'play': au.musicActive && au.player.playing,
            'has': au.currentTrack != null,
            'linked': RemoteControl.instance.linked,
          });
        case '/sync/state':
          await _json(r, await AutoSync.instance.state());
        case '/sync/get':
          await AutoSync.instance.serveFile(r);
        case '/session':
          // Gemeinsame Wiedergabe: Stand abfragen (GET) oder übernehmen (POST)
          if (r.method == 'GET') {
            await _json(r, RemoteControl.instance.snapshot());
          } else {
            await _json(r, await RemoteControl.instance.receive(await _readJson(r) as Map<String, dynamic>));
          }
        case '/debug' when Platform.environment['KOBALT_DEBUG'] == '1':
          // Nur für Tests: Bedienung wie über die Oberfläche auslösen
          await _json(r, await RemoteControl.debugAction(await _readJson(r) as Map<String, dynamic>));
        case '/unlink':
          await RemoteControl.instance.onUnlink(await _readJson(r) as Map<String, dynamic>);
          await _json(r, {'ok': true});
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

  Future<void> _pair(HttpRequest r) async {
    final lock = _lockedUntil;
    if (lock != null && DateTime.now().isBefore(lock)) {
      await _json(r, {'error': 'gesperrt'}, status: 429);
      return;
    }
    if (!pairingOpen.value) {
      await _json(r, {'error': 'Koppeln nicht offen'}, status: 423);
      return;
    }
    final body = await _readJson(r) as Map<String, dynamic>;
    if ('${body['code']}'.trim() != pairCode) {
      _failed++;
      if (_failed >= 5) {
        _failed = 0;
        _lockedUntil = DateTime.now().add(const Duration(minutes: 1));
      }
      await _json(r, {'error': 'Falscher Code'}, status: 401);
      return;
    }
    _failed = 0;
    final key = body['key'] as String;
    if (key.length < 16) {
      await _json(r, {'error': 'ungültig'}, status: 400);
      return;
    }
    final pr = Peer(
      id: body['id'] as String,
      name: body['name'] as String,
      ip: r.connectionInfo?.remoteAddress.address ?? '',
      key: key,
      isPhone: body['phone'] == true,
    );
    await _savePeer(pr);
    pairingOpen.value = false;
    _log('Gekoppelt mit ${pr.name}');
    await _json(r, {'id': deviceId, 'name': deviceName, 'phone': SyncProtocol.isPhone});
  }

  Future<List<Map<String, Object?>>> _playlists() async {
    final pls = await DatabaseHelper.instance.getPlaylists();
    return [
      for (final pl in pls) {'id': pl['id'], 'name': pl['name'], 'n': pl['track_count'] ?? 0},
    ];
  }
}

// =====================================================================
// Empfangen (Playlists übernehmen + fehlende MP3s speichern)
// =====================================================================

class SyncReceiver {
  SyncReceiver._();
  static final SyncReceiver instance = SyncReceiver._();

  /// Song-ID beim Sender -> Datei hier
  final Map<int, String> _paths = {};
  final Map<int, String> _dest = {}; // Song-ID beim Sender -> Zielordner für neue Datei
  final Map<int, String> _covers = {}; // Playlist-ID beim Sender -> Cover-Datei
  final Map<int, (String, String)> _infos = {}; // Song-ID beim Sender -> (Titel, Künstler)

  void _log(String s) => KobaltLink.instance._log(s);

  /// Musik-Ordner auf diesem Gerät (dort landen neue MP3s, wenn die Playlist keinen Ordner hat)
  static String get musicRoot {
    final set = AppSettings.instance.syncMusicRoot.value;
    if (set.isNotEmpty) return set;
    if (Platform.isAndroid) return '/storage/emulated/0/Music';
    final home = Platform.environment['HOME'] ?? Platform.environment['USERPROFILE'] ?? '';
    for (final n in ['Musik', 'Music']) {
      if (Directory(p.join(home, n)).existsSync()) return p.join(home, n);
    }
    return p.join(home, 'Music');
  }

  static String get incomingFolderName => SyncProtocol.isPhone ? 'Vom PC' : 'Vom Handy';

  Future<Map<String, int>> _loadMap() async {
    final settings = await DatabaseHelper.instance.getSettings();
    final map = <String, int>{};
    try {
      (jsonDecode(settings['sync_playlist_map'] ?? '{}') as Map).forEach((k, v) => map['$k'] = (v as num).toInt());
    } catch (_) {}
    return map;
  }

  /// Für den automatischen Abgleich: Zuordnung Playlist drüben -> hier
  static Future<Map<String, int>> loadPlaylistMap() => instance._loadMap();

  static Map<String, dynamic>? resolvePlaylist(
          String remoteId, String name, List<Map<String, dynamic>> existing, Map<String, int> map) =>
      _resolve(remoteId, name, existing, map);

  static Future<void> saveMap(Map<String, int> map) =>
      DatabaseHelper.instance.setSetting('sync_playlist_map', jsonEncode(map));

  /// Playlist beim Sender -> Playlist hier (gemerkte Zuordnung, sonst gleicher Name)
  static Map<String, dynamic>? _resolve(
      String remoteId, String name, List<Map<String, dynamic>> existing, Map<String, int> map) {
    final mapped = map[remoteId];
    if (mapped != null) {
      final hit = existing.where((e) => e['id'] == mapped).firstOrNull;
      if (hit != null) return hit;
    }
    return existing.where((e) => (e['name'] as String).trim().toLowerCase() == name.trim().toLowerCase()).firstOrNull;
  }

  static bool _hasFolder(Map<String, dynamic>? pl) {
    final f = (pl?['folder_path'] as String?) ?? '';
    return f.isNotEmpty && Directory(f).existsSync();
  }

  /// Welche Songs gibt es hier schon? Gesucht wird in der Bibliothek und im Musik-Ordner.
  Future<void> plan(HttpRequest r, Map<String, dynamic> body) async {
    _paths.clear();
    _dest.clear();
    _covers.clear();
    _infos.clear();
    final tracks = (body['tracks'] as List).cast<Map<String, dynamic>>();
    final pls = (body['playlists'] as List? ?? const []).cast<Map<String, dynamic>>();
    final peerName = KobaltLink.instance.peer.value?.kind ?? 'anderen Gerät';
    _log('Abgleich vom $peerName: prüfe ${tracks.length} Songs…');

    final byName = <String, List<(String, int)>>{};
    final byKey = <String, List<(String, int)>>{};
    void add(String path) {
      int size;
      try {
        size = File(path).lengthSync();
      } catch (_) {
        return;
      }
      final name = p.basename(path).toLowerCase();
      if ((byName[name] ?? const []).any((c) => c.$1 == path)) return;
      byName.putIfAbsent(name, () => []).add((path, size));
      byKey.putIfAbsent(SyncProtocol.cleanKey(name), () => []).add((path, size));
    }

    // 1) Songs, die die App hier schon kennt
    final db = await DatabaseHelper.instance.database;
    for (final row in await db.query('tracks', columns: ['file_path'])) {
      add(row['file_path'] as String);
    }
    // 2) Musik-Ordner (inkl. Unterordner)
    final root = Directory(musicRoot);
    if (await root.exists()) {
      try {
        await for (final e in root.list(recursive: true, followLinks: false)) {
          if (e is File && e.path.toLowerCase().endsWith('.mp3')) add(e.path);
        }
      } catch (e) {
        _log('Musik-Ordner nicht ganz lesbar: $e');
      }
    }

    // Zielordner für fehlende Songs: Ordner der Playlist hier (falls vorhanden), sonst "Vom …"
    final existing = await DatabaseHelper.instance.getPlaylists();
    final map = await _loadMap();
    final folderFor = <int, String>{};
    for (final pl in pls) {
      final local = _resolve('${pl['id']}', pl['name'] as String, existing, map);
      if (!_hasFolder(local)) continue;
      for (final k in (pl['tracks'] as List? ?? const [])) {
        folderFor.putIfAbsent((k as num).toInt(), () => local!['folder_path'] as String);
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
        _dest[k] = folderFor[k] ?? p.join(musicRoot, incomingFolderName);
      }
    }
    _log('${tracks.length - missing.length} Songs schon da, ${missing.length} fehlen.');
    await KobaltLink.instance._json(r, {'missing': missing});
  }

  Future<void> file(HttpRequest r) async {
    final k = int.parse(r.uri.queryParameters['k']!);
    final name = p.basename(r.uri.queryParameters['n'] ?? '$k.mp3');
    final dir = Directory(_dest[k] ?? p.join(musicRoot, incomingFolderName));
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
    await KobaltLink.instance._json(r, {'ok': true});
  }

  Future<void> cover(HttpRequest r) async {
    final pl = int.parse(r.uri.queryParameters['pl']!);
    final dir = Directory(p.join((await getApplicationSupportDirectory()).path, 'custom_covers'));
    await dir.create(recursive: true);
    final f = File(p.join(dir.path, 'sync_${pl}_${DateTime.now().millisecondsSinceEpoch}.jpg'));
    final sink = f.openWrite();
    await sink.addStream(r);
    await sink.close();
    _covers[pl] = f.path;
    await KobaltLink.instance._json(r, {'ok': true});
  }

  /// Playlists anlegen bzw. ersetzen – exakt wie auf dem anderen Gerät.
  Future<Map<String, Object?>> apply(Map<String, dynamic> body) async {
    final pls = (body['playlists'] as List).cast<Map<String, dynamic>>();
    final db = DatabaseHelper.instance;
    final raw = await db.database;
    final map = await _loadMap();
    final existing = await db.getPlaylists();
    final existingIds = existing.map((p) => p['id'] as int).toSet();

    // Track-IDs hier anlegen/finden
    final trackIds = <int, int>{};
    for (final e in _paths.entries) {
      final id = await MusicScanner.trackIdForFile(File(e.value));
      if (id != null && id > 0) {
        trackIds[e.key] = id;
        final info = _infos[e.key];
        if (info != null) await db.updateTrackInfo(id, info.$1, info.$2); // Namen wie am anderen Gerät
      }
    }

    var songs = 0;
    final result = <String, int>{};
    for (final pl in pls) {
      final remoteId = '${pl['id']}';
      final name = pl['name'] as String;
      final local = _resolve(remoteId, name, existing, map);
      int pid;
      if (local == null || !existingIds.contains(local['id'])) {
        pid = await db.addPlaylist(name, ''); // Playlist ohne Ordner: Reihenfolge bleibt genau so
        _log('Neue Playlist: $name');
      } else {
        pid = local['id'] as int;
        await db.renamePlaylist(pid, name);
        if (!_hasFolder(local)) {
          // Ordner gibt es hier nicht (mehr) -> Playlist ohne Ordner
          await raw.update('playlists', {'folder_path': ''}, where: 'id = ?', whereArgs: [pid]);
        }
        _log('Aktualisiert: $name');
      }
      map[remoteId] = pid;
      result[remoteId] = pid;
      await db.setPlaylistSortMode(pid, 0); // "Eigene" Reihenfolge
      final cover = _covers[(pl['id'] as num).toInt()];
      if (cover != null) await db.updatePlaylistCover(pid, cover);

      final rows = (pl['tracks'] as List).cast<Map<String, dynamic>>();
      final keepPaths = <String>{};
      await raw.transaction((txn) async {
        await txn.delete('playlist_tracks', where: 'playlist_id = ?', whereArgs: [pid]);
        final batch = txn.batch();
        var pos = 0;
        final seen = <int>{};
        for (final t in rows) {
          final k = (t['k'] as num).toInt();
          final tid = trackIds[k];
          if (tid == null || tid <= 0 || !seen.add(tid)) continue;
          final path = _paths[k];
          if (path != null) keepPaths.add(path);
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

      // Ordner-Playlist: Songs im Ordner, die drüben entfernt wurden, beim nächsten Scan
      // nicht wieder hinzufügen. Übernommene Songs dürfen wieder rein.
      final now = await db.getPlaylist(pid);
      if (_hasFolder(now)) {
        await raw.delete('playlist_excluded', where: 'playlist_id = ?', whereArgs: [pid]);
        try {
          for (final e in Directory(now!['folder_path'] as String).listSync(followLinks: false)) {
            if (e is File && e.path.toLowerCase().endsWith('.mp3') && !keepPaths.contains(e.path)) {
              await db.excludeFromPlaylist(pid, e.path);
            }
          }
        } catch (_) {}
      } else {
        await raw.delete('playlist_excluded', where: 'playlist_id = ?', whereArgs: [pid]);
      }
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

    // Höhepunkte übernehmen (k -> ms)
    final hl = body['highlights'];
    if (hl is Map) {
      final changes = <int, int?>{};
      hl.forEach((k, v) {
        final id = trackIds[int.tryParse('$k') ?? -1];
        if (id != null && v is num) changes[id] = v.toInt();
      });
      if (changes.isNotEmpty) st.setHighlights(changes);
    }

    await saveMap(map);
    MusicScanner.libraryChanged.value++;
    _log('FERTIG: ${pls.length} Playlists, $songs Songs.');
    return {'ok': true, 'playlists': pls.length, 'songs': songs, 'map': result};
  }
}

// =====================================================================
// Senden (dieses Gerät -> gekoppeltes Gerät)
// =====================================================================

class SyncSender {
  SyncSender._();
  static final SyncSender instance = SyncSender._();

  final status = ValueNotifier<String>('');
  final progress = ValueNotifier<double?>(null);
  final busy = ValueNotifier<bool>(false);
  bool lastOk = false;
  bool _cancel = false;

  void cancel() => _cancel = true;

  KobaltLink get _link => KobaltLink.instance;

  Future<void> _put(Peer pr, String path, Map<String, String> q, File f) async {
    final c = HttpClient()
      ..connectionTimeout = const Duration(seconds: 8)
      ..idleTimeout = const Duration(seconds: 30);
    try {
      final u = Uri(scheme: 'http', host: pr.ip, port: SyncProtocol.httpPort, path: path, queryParameters: q);
      final req = await c.putUrl(u);
      _link.authHeaders.forEach(req.headers.set);
      req.contentLength = await f.length();
      await req.addStream(f.openRead());
      final res = await req.close();
      await res.drain<void>();
      if (res.statusCode != 200) throw LinkError('Übertragung fehlgeschlagen (${res.statusCode})');
    } finally {
      c.close(force: true);
    }
  }

  /// Ausgewählte Playlists an das gekoppelte Gerät schicken.
  /// Dort wird die Playlist genau so übernommen; fehlende MP3s werden kopiert.
  Future<String> send(List<int> playlistIds) async {
    if (busy.value) throw LinkError('Abgleich läuft schon');
    busy.value = true;
    lastOk = false;
    _cancel = false;
    progress.value = null;
    try {
      final pr0 = _link.peer.value;
      if (pr0 == null) throw LinkError('Nicht gekoppelt');
      status.value = 'Verbinde mit ${pr0.name}…';
      if (await _link.peerVersion() < SyncProtocol.minPeerVersion) {
        throw LinkError('Am ${pr0.kind} läuft noch eine alte Kobalt-Version – bitte dort zuerst die neue installieren.');
      }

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

      status.value = '${pr0.kind} prüft, welche Songs fehlen…';
      final plan = await _link.request('POST', '/sync/plan', timeout: const Duration(minutes: 3), body: {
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
        'playlists': [
          for (final pl in playlists)
            {'id': pl['id'], 'name': pl['name'], 'tracks': [for (final t in pl['tracks'] as List) (t as Map)['k']]},
        ],
      }) as Map;
      final missing = (plan['missing'] as List).map((e) => (e as num).toInt()).toList();

      final pr = _link.peer.value!; // Adresse kann sich bei der Anfrage aktualisiert haben
      for (var i = 0; i < missing.length; i++) {
        if (_cancel) throw LinkError('Abgebrochen');
        final f = files[missing[i]]!;
        status.value = 'Neue Songs: ${i + 1} / ${missing.length}\n${p.basename(f.path)}';
        progress.value = i / missing.length;
        await _put(pr, '/sync/file', {'k': '${missing[i]}', 'n': p.basename(f.path)}, f);
      }

      // Playlist-Cover mitschicken
      for (final pl in playlists) {
        final cover = pl['cover'] as String?;
        if (cover == null || cover.isEmpty || !File(cover).existsSync()) continue;
        try {
          await _put(pr, '/sync/cover', {'pl': '${pl['id']}'}, File(cover));
        } catch (_) {}
      }

      status.value = 'Playlists werden übernommen…';
      progress.value = null;
      final favs = AppSettings.instance.favorites.where(files.containsKey).toList();
      final res = await _link.request('POST', '/sync/apply', timeout: const Duration(minutes: 3), body: {
        'playlists': [for (final pl in playlists) {'id': pl['id'], 'name': pl['name'], 'tracks': pl['tracks']}],
        'favorites': favs,
        'highlights': {
          for (final e in AppSettings.instance.highlightMap.entries)
            if (files.containsKey(e.key)) '${e.key}': e.value,
        },
      }) as Map;

      // Zuordnung auch hier merken (Playlist drüben -> Playlist hier), damit der Abgleich
      // in die andere Richtung dieselbe Playlist trifft und Song-Wahl per Fernsteuerung klappt.
      final back = res['map'] as Map?;
      if (back != null) {
        final settings = await db.getSettings();
        final map = <String, int>{};
        try {
          (jsonDecode(settings['sync_playlist_map'] ?? '{}') as Map).forEach((k, v) => map['$k'] = (v as num).toInt());
        } catch (_) {}
        back.forEach((mine, theirs) => map['${(theirs as num).toInt()}'] = int.parse('$mine'));
        await SyncReceiver.saveMap(map);
      }

      final msg = 'Fertig! ${res['playlists']} Playlists mit ${res['songs']} Songs auf ${pr.kind == 'PC' ? 'dem PC' : 'dem Handy'}'
          '${missing.isEmpty ? '' : ' (${missing.length} neue MP3s kopiert)'}.';
      status.value = msg;
      progress.value = 1;
      lastOk = true;
      return msg;
    } catch (e) {
      status.value = e is SocketException ? 'Keine Verbindung (gleiches WLAN? Kobalt am anderen Gerät offen?)' : '$e';
      progress.value = null;
      rethrow;
    } finally {
      busy.value = false;
    }
  }
}

// =====================================================================
// Abgleich in beide Richtungen – von hier aus gesteuert
// =====================================================================

class SyncController {
  SyncController._();
  static final SyncController instance = SyncController._();

  final status = ValueNotifier<String>('');
  final progress = ValueNotifier<double?>(null);
  final busy = ValueNotifier<bool>(false);

  /// Playlists des anderen Geräts (für "von dort nach hier")
  Future<List<Map<String, dynamic>>> remotePlaylists() async {
    final l = await KobaltLink.instance.request('GET', '/playlists') as List;
    return l.cast<Map<String, dynamic>>();
  }

  /// Von hier zum anderen Gerät
  Future<void> pushToPeer(List<int> ids) async {
    final s = SyncSender.instance;
    void st() => status.value = s.status.value;
    void pg() => progress.value = s.progress.value;
    s.status.addListener(st);
    s.progress.addListener(pg);
    busy.value = true;
    try {
      await s.send(ids);
    } catch (_) {
      // Meldung steht schon im Status
    } finally {
      s.status.removeListener(st);
      s.progress.removeListener(pg);
      status.value = s.status.value;
      progress.value = s.progress.value;
      busy.value = false;
    }
  }

  bool _cancelled = false;

  void cancel() {
    _cancelled = true;
    SyncSender.instance.cancel();
    KobaltLink.instance.request('POST', '/sync/cancel', rediscover: false).catchError((_) => null);
  }

  /// Vom anderen Gerät hierher: das andere Gerät sendet, dieses Gerät empfängt.
  Future<void> pullFromPeer(List<int> remoteIds) async {
    final link = KobaltLink.instance;
    busy.value = true;
    _cancelled = false;
    progress.value = null;
    status.value = 'Verbinde…';
    try {
      await link.request('POST', '/sync/push', body: {'ids': remoteIds});
      var seenBusy = false;
      var fails = 0;
      final started = DateTime.now();
      while (true) {
        await Future.delayed(const Duration(milliseconds: 700));
        Map st;
        try {
          st = await link.request('GET', '/sync/status', rediscover: false) as Map;
          fails = 0;
        } catch (e) {
          if (++fails > 8) throw LinkError('Verbindung verloren');
          continue;
        }
        final b = st['busy'] == true;
        status.value = (st['status'] as String?) ?? '';
        progress.value = (st['progress'] as num?)?.toDouble();
        if (b) seenBusy = true;
        if (!b && (seenBusy || DateTime.now().difference(started) > const Duration(seconds: 4))) {
          if (_cancelled && st['ok'] != true) status.value = 'Abgebrochen';
          break;
        }
      }
    } catch (e) {
      status.value = '$e';
      progress.value = null;
    } finally {
      busy.value = false;
    }
  }
}

/// Alle Songs der Bibliothek nach Dateinamen-Schlüssel (für Fernsteuerung + Übergabe).
Future<Map<String, Track>> tracksByKey() async {
  final db = await DatabaseHelper.instance.database;
  final out = <String, Track>{};
  for (final row in await db.query('tracks')) {
    final t = Track.fromMap(row);
    out.putIfAbsent(SyncProtocol.cleanKey(t.filePath), () => t);
  }
  return out;
}
