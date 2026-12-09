import 'dart:async';
import 'dart:convert';
import 'dart:io';

import 'package:flutter/foundation.dart';
import 'package:just_audio/just_audio.dart';

import '../database/database_helper.dart';
import '../models/track.dart';
import 'audio_player_service.dart';
import 'sync_service.dart';

/// Gemeinsame Wiedergabe Handy <-> PC (wie Spotify Connect).
///
/// Wählt man in der Tonausgabe das andere Gerät, bilden beide ein System:
/// es gibt EINEN Wiedergabe-Stand (Song, Warteschlange, Play/Pause, Stelle, Zufall, Wiederholen).
/// Beide Geräte zeigen ihn in ihrer ganz normalen Oberfläche und können ihn ändern –
/// Ton kommt nur aus dem gewählten Gerät. Das andere spielt stumm im Gleichschritt mit.
///
/// Ablauf: jede Änderung hier wird als Stand ("Snapshot") ans andere Gerät geschickt,
/// das ihn übernimmt. Das Ausgabe-Gerät meldet zusätzlich alle 3 s seine Stelle.
class RemoteControl {
  RemoteControl._();
  static final RemoteControl instance = RemoteControl._();

  /// Ton kommt vom anderen Gerät, dieses Gerät spielt stumm mit und steuert
  final remote = ValueNotifier<bool>(false);

  /// Dieses Gerät ist die Tonausgabe für das andere (das andere steuert mit)
  final asOutput = ValueNotifier<bool>(false);

  final online = ValueNotifier<bool>(true);

  /// Kurze Meldung für die Oberfläche (z.B. Song fehlt am anderen Gerät)
  final message = ValueNotifier<String?>(null);

  bool get linked => remote.value || asOutput.value;

  AudioPlayerService get _s => AudioPlayerService.instance;

  bool _started = false;
  Timer? _debounce;

  bool _pendingSeek = false;
  DateTime _quietUntil = DateTime.fromMillisecondsSinceEpoch(0);
  int _applying = 0;
  // Eigene Änderung unterwegs -> Positionsmeldungen von drüben solange nicht übernehmen
  DateTime _localPendingUntil = DateTime.fromMillisecondsSinceEpoch(0);
  int _fails = 0;

  // Abgleich der Warteschlange: der Stand des anderen Geräts und was hier daraus wurde
  String? _peerQh; // Kennung der Warteschlange drüben (zuletzt übernommen/gesendet)
  String? _adoptedLocalQh; // Kennung der Warteschlange hier zu diesem Zeitpunkt
  int _peerLen = -1; // Länge drüben (gleich lang = Index direkt nutzbar)

  String get peerLabel {
    final p = KobaltLink.instance.peer.value;
    if (p == null) return 'anderes Gerät';
    return p.isPhone ? 'Handy' : 'PC';
  }

  /// Einmal beim App-Start.
  void init() {
    if (_started) return;
    _started = true;
    final s = _s;
    s.changes.addListener(_changed);
    s.shuffle.addListener(_changed);
    s.loopMode.addListener(_changed);
    s.player.playingStream.listen((_) => _changed());
    s.player.positionDiscontinuityStream.listen((d) {
      if (d.reason == PositionDiscontinuityReason.seek) _changed(seek: true);
    });
    // Stumm bleiben, egal wer die Lautstärke setzt
    s.player.volumeStream.listen((v) {
      if (remote.value && v > 0) s.player.setVolume(0);
    });
    // Hörbuch gestartet -> gemeinsame Musik-Wiedergabe beenden (Musik läuft drüben weiter)
    s.mode.addListener(() {
      if (!s.isMusicMode && linked) leave(stopPeer: false);
    });
    Timer.periodic(const Duration(seconds: 3), (_) {
      if (asOutput.value && s.musicActive && s.player.playing) _send(heartbeat: true);
    });
  }

  // =====================================================================
  // Tonausgabe wählen
  // =====================================================================

  /// Ton auf dem anderen Gerät ausgeben (dieses Gerät steuert mit).
  /// Läuft hier gerade Musik, wandert sie mit – sonst übernimmt dieses Gerät den Stand von drüben.
  Future<void> outputOnPeer() async {
    if (KobaltLink.instance.peer.value == null || remote.value) return;
    final s = _s;
    final localPlaying = s.musicActive && s.player.playing;
    Map? peer;
    try {
      final hello = await KobaltLink.instance.request('GET', '/hello') as Map;
      if (((hello['v'] as num?) ?? 0) < SyncProtocol.version) {
        message.value = 'Am $peerLabel läuft noch eine alte Kobalt-Version – bitte dort die neue installieren';
        return;
      }
      peer = await KobaltLink.instance.request('GET', '/session') as Map;
      online.value = true;
    } catch (e) {
      online.value = false;
      message.value = '$peerLabel nicht erreichbar';
      return;
    }
    final wasOutput = asOutput.value;
    asOutput.value = false;
    remote.value = true;
    await s.player.setVolume(0);
    _resetQueueSync();
    final peerHas = peer['has'] == true && peer['book'] != true;
    final peerPlaying = peerHas && peer['play'] == true;
    if (s.currentTrack == null || (peerPlaying && !localPlaying)) {
      // Drüben läuft schon etwas -> hier anzeigen und mitsteuern
      if (peerHas) await _apply(peer, fromLink: false);
      await _send(link: true);
    } else {
      // Musik von hier mitnehmen
      await _send(link: true, seek: true);
    }
    if (wasOutput) message.value = null;
  }

  /// Ton wieder hier. Die Musik läuft hier an derselben Stelle weiter, drüben wird pausiert.
  Future<void> outputHere() async {
    if (remote.value) {
      remote.value = false;
      await _s.player.setVolume(_s.userVolume);
      try {
        await KobaltLink.instance.request('POST', '/unlink', body: {'stop': true}, timeout: const Duration(seconds: 3));
      } catch (_) {}
    } else if (asOutput.value) {
      // Das andere Gerät soll nicht mehr mitsteuern; hier läuft alles weiter
      await leave(stopPeer: false);
    }
  }

  /// Gemeinsame Wiedergabe beenden. [stopPeer]: drüben pausieren.
  Future<void> leave({required bool stopPeer}) async {
    final wasRemote = remote.value;
    if (!linked) return;
    remote.value = false;
    asOutput.value = false;
    if (wasRemote) {
      // Ton kam von drüben -> hier still anhalten statt plötzlich laut weiterzuspielen
      if (_s.player.playing) await _s.player.pause();
      await _s.player.setVolume(_s.userVolume);
    }
    try {
      await KobaltLink.instance.request('POST', '/unlink', body: {'stop': stopPeer}, timeout: const Duration(seconds: 3));
    } catch (_) {}
  }

  /// Vom anderen Gerät: Verbindung beendet.
  Future<void> onUnlink(Map body) async {
    final stop = body['stop'] == true;
    if (asOutput.value) {
      asOutput.value = false;
      if (stop && _s.player.playing) await _s.player.pause();
    }
    if (remote.value) {
      remote.value = false;
      // Musik spielt drüben weiter – hier stumm angehalten, Lautstärke zurück
      if (_s.player.playing) await _s.player.pause();
      await _s.player.setVolume(_s.userVolume);
    }
  }

  void _resetQueueSync() {
    _peerQh = null;
    _adoptedLocalQh = null;
    _peerLen = -1;
  }

  // =====================================================================
  // Stand senden
  // =====================================================================

  static String _keyOf(Track t) => SyncProtocol.cleanKey(t.filePath);

  static String _hash(List<String> keys) {
    // einfache, stabile Kennung (FNV-1a)
    var h = 0x811c9dc5;
    for (final k in keys) {
      for (final c in k.codeUnits) {
        h ^= c;
        h = (h * 0x01000193) & 0xffffffff;
      }
      h ^= 0x7c;
      h = (h * 0x01000193) & 0xffffffff;
    }
    return '${keys.length}-${h.toRadixString(16)}';
  }

  List<String> get _localKeys => [for (final t in _s.currentQueue) _keyOf(t)];

  /// Kennung der Warteschlange, wie das andere Gerät sie kennt
  String _queueId(List<String> keys) {
    final local = _hash(keys);
    if (_adoptedLocalQh != null && local == _adoptedLocalQh && _peerQh != null) return _peerQh!;
    return local;
  }

  /// Aktueller Stand dieses Geräts
  Map<String, Object?> snapshot({bool withKeys = true}) {
    final s = _s;
    final t = s.currentTrack;
    final keys = _localKeys;
    return {
      'has': t != null,
      'book': !s.isMusicMode,
      'qh': _queueId(keys),
      if (withKeys) 'keys': keys,
      'n': keys.length,
      'i': s.currentIndex,
      'k': t == null ? null : _keyOf(t),
      'pos': s.musicPosition.inMilliseconds,
      'play': s.musicActive && s.player.playing,
      'sh': s.shuffle.value,
      'lp': switch (s.loopMode.value) { LoopMode.off => 0, LoopMode.all => 1, LoopMode.one => 2 },
      'name': s.currentPlaylistName,
      'src': s.currentPlaylistId,
    };
  }

  void _changed({bool seek = false}) {
    if (!linked || _applying > 0 || DateTime.now().isBefore(_quietUntil)) return;
    if (!_s.isMusicMode) return;
    if (seek) _pendingSeek = true;
    _localPendingUntil = DateTime.now().add(const Duration(milliseconds: 1500));
    _debounce?.cancel();
    _debounce = Timer(const Duration(milliseconds: 150), () {
      final sk = _pendingSeek;
      _pendingSeek = false;
      _send(seek: sk);
    });
  }

  String? _lastSentQh;

  Future<void> _send({bool seek = false, bool heartbeat = false, bool link = false, bool forceKeys = false}) async {
    if (!linked && !link) return;
    if (_s.currentTrack == null && !link) return;
    final keys = _localKeys;
    final qh = _queueId(keys);
    final withKeys = forceKeys || link || qh != _lastSentQh;
    final body = {
      ...snapshot(withKeys: withKeys),
      if (seek) 'seek': true,
      if (heartbeat) 'hb': true,
      if (link) 'link': 'controller',
    };
    try {
      final r = await KobaltLink.instance.request('POST', '/session',
          body: body, timeout: const Duration(seconds: 6), rediscover: _fails >= 2) as Map?;
      _fails = 0;
      online.value = true;
      if (r?['needKeys'] == true && !withKeys) {
        await _send(seek: seek, heartbeat: heartbeat, forceKeys: true);
        return;
      }
      if (withKeys) _lastSentQh = qh;
      if (keys.isNotEmpty) {
        // Drüben ist jetzt dieser Stand
        _peerQh = qh;
        _adoptedLocalQh = _hash(keys);
        _peerLen = keys.length;
      }
      final miss = (r?['missing'] as num?)?.toInt() ?? 0;
      if (r?['msg'] != null) {
        message.value = r!['msg'] as String;
      } else if (miss > 0 && withKeys) {
        message.value = '$miss Songs gibt es am $peerLabel nicht – dort übersprungen (Playlist abgleichen)';
      }
    } catch (e) {
      _fails++;
      if (_fails >= 2) online.value = false;
      debugPrint('Gemeinsame Wiedergabe: $e');
    }
  }

  // =====================================================================
  // Stand vom anderen Gerät übernehmen
  // =====================================================================

  /// Server: POST /session
  Future<Map<String, Object?>> receive(Map<String, dynamic> body) async {
    if (body['link'] == 'controller') {
      // Das andere Gerät steuert ab jetzt mit -> dieses Gerät gibt den Ton aus
      final wasRemote = remote.value;
      remote.value = false;
      asOutput.value = true;
      if (wasRemote) await _s.player.setVolume(_s.userVolume);
      _resetQueueSync();
    }
    if (!linked) return {'ok': false, 'unlinked': true};
    // Nur eine Positionsmeldung, während hier gerade etwas geändert wurde -> eigene Änderung gewinnt
    if (body['hb'] == true && DateTime.now().isBefore(_localPendingUntil)) return {'ok': true};
    if (body['book'] == true || body['has'] != true) return {'ok': true};
    if (!_s.isMusicMode) return {'ok': false, 'msg': 'Am $peerLabel läuft gerade ein Hörbuch'};
    return _apply(body, fromLink: body['link'] == 'controller');
  }

  Future<Map<String, Object?>> _apply(Map body, {required bool fromLink}) async {
    final s = _s;
    _applying++;
    try {
      final qh = body['qh'] as String?;
      final keys = (body['keys'] as List?)?.cast<String>();
      final peerIndex = (body['i'] as num?)?.toInt() ?? 0;
      final key = body['k'] as String?;
      final play = body['play'] == true;
      final pos = Duration(milliseconds: (body['pos'] as num?)?.toInt() ?? 0);
      final seek = body['seek'] == true;
      final hb = body['hb'] == true;
      var missing = 0;

      // Wiederholen + Zufall (nur Anzeige/Verhalten, Reihenfolge kommt mit der Warteschlange)
      s.setLoopMode(switch ((body['lp'] as num?)?.toInt() ?? 0) { 1 => LoopMode.all, 2 => LoopMode.one, _ => LoopMode.off });
      if (s.shuffle.value != (body['sh'] == true)) s.shuffle.value = body['sh'] == true;

      final sameQueue = qh != null && (qh == _queueId(_localKeys));
      if (!sameQueue) {
        if (keys == null) return {'ok': true, 'needKeys': true};
        // Neue Warteschlange übernehmen
        final res = await _resolve(keys, peerIndex, body['src'] as num?);
        missing = res.missing;
        if (res.tracks.isEmpty) {
          return {'ok': false, 'msg': 'Diese Songs gibt es am ${KobaltLink.instance.deviceName} nicht – erst abgleichen'};
        }
        await s.adoptQueue(
          res.tracks,
          res.index,
          playlistId: res.playlistId,
          playlistName: res.playlistName ?? ((body['name'] as String?) ?? ''),
          coverPath: res.cover,
          play: play,
          position: res.currentMissing ? null : pos,
        );
        _peerQh = qh;
        _adoptedLocalQh = _hash(_localKeys);
        _peerLen = keys.length;
        _lastSentQh = qh;
        if (res.currentMissing) {
          return {'ok': true, 'missing': missing, 'msg': 'Dieser Song fehlt am ${KobaltLink.instance.deviceName}'};
        }
        return {'ok': true, 'missing': missing};
      }

      // Gleiche Warteschlange: Song, Stelle, Play/Pause angleichen
      final local = s.currentQueue;
      var idx = (_peerLen == local.length) ? peerIndex : -1;
      if (idx < 0 || idx >= local.length || (key != null && _keyOf(local[idx]) != key)) {
        idx = _findKey(local, key, near: s.currentIndex);
      }
      if (idx < 0) return {'ok': true, 'msg': 'Dieser Song fehlt am ${KobaltLink.instance.deviceName}'};

      if (idx != s.currentIndex || !s.musicActive) {
        await s.jumpTo(idx, play: play, position: pos);
        return {'ok': true};
      }
      final diff = (s.player.position - pos).inMilliseconds.abs();
      // Stelle: bei Spulen immer, sonst nur bei deutlicher Abweichung
      if (seek || diff > (hb ? 1500 : 3000)) await s.player.seek(pos);
      if (play && !s.player.playing) {
        s.player.play();
      } else if (!play && s.player.playing) {
        await s.player.pause();
      }
      return {'ok': true};
    } finally {
      _quietUntil = DateTime.now().add(const Duration(milliseconds: 700));
      _applying--;
    }
  }

  /// Nur für Tests (KOBALT_DEBUG=1): dieselben Aufrufe wie die Knöpfe in der Oberfläche.
  static Future<Map<String, Object?>> debugAction(Map<String, dynamic> b) async {
    final rc = instance;
    final s = rc._s;
    switch (b['a']) {
      case 'playpl':
        final pid = (b['pl'] as num).toInt();
        final rows = await DatabaseHelper.instance.getTracksForPlaylist(pid);
        await s.playPlaylist(rows.map(Track.fromMap).toList(), (b['i'] as num?)?.toInt() ?? 0,
            playlistId: pid, playlistName: 'Test');
      case 'toggle':
        await s.togglePlay();
      case 'next':
        await s.next();
      case 'shuffle':
        s.toggleShuffle();
      case 'loop':
        s.cycleLoopMode();
      case 'seek':
        await s.seekMusic(Duration(milliseconds: (b['ms'] as num).toInt()));
      case 'peer':
        await rc.outputOnPeer();
      case 'here':
        await rc.outputHere();
    }
    await Future.delayed(const Duration(milliseconds: 50));
    return {
      'remote': rc.remote.value,
      'asOutput': rc.asOutput.value,
      'vol': s.player.volume,
      'online': rc.online.value,
      ...rc.snapshot(withKeys: false),
      'keys': [for (final t in s.currentQueue) SyncProtocol.cleanKey(t.filePath)],
    };
  }

  static int _findKey(List<Track> q, String? key, {required int near}) {
    if (key == null) return -1;
    var best = -1;
    for (var i = 0; i < q.length; i++) {
      if (_keyOf(q[i]) != key) continue;
      if (best < 0 || (i - near).abs() < (best - near).abs()) best = i;
    }
    return best;
  }

  /// Schlüssel vom anderen Gerät -> Songs hier
  Future<_Resolved> _resolve(List<String> keys, int index, num? src) async {
    final byKey = await tracksByKey();
    final list = <Track>[];
    var start = -1;
    for (var i = 0; i < keys.length; i++) {
      final t = byKey[keys[i]];
      if (t == null || !File(t.filePath).existsSync()) continue;
      if (i == index) start = list.length;
      list.add(t);
    }
    // Zugehörige Playlist hier (über die Abgleich-Zuordnung)
    int? pid;
    String? name;
    String? cover;
    if (src != null) {
      try {
        final settings = await DatabaseHelper.instance.getSettings();
        final map = jsonDecode(settings['sync_playlist_map'] ?? '{}') as Map;
        pid = (map['${src.toInt()}'] as num?)?.toInt();
        if (pid != null) {
          final pl = await DatabaseHelper.instance.getPlaylist(pid);
          if (pl == null) {
            pid = null;
          } else {
            name = pl['name'] as String;
            cover = pl['cover_path'] as String?;
          }
        }
      } catch (_) {}
    }
    return _Resolved(
      tracks: list,
      index: start < 0 ? 0 : start,
      currentMissing: start < 0,
      missing: keys.length - list.length,
      playlistId: pid,
      playlistName: name,
      cover: cover,
    );
  }
}

class _Resolved {
  final List<Track> tracks;
  final int index;
  final bool currentMissing;
  final int missing;
  final int? playlistId;
  final String? playlistName;
  final String? cover;
  const _Resolved({
    required this.tracks,
    required this.index,
    required this.currentMissing,
    required this.missing,
    this.playlistId,
    this.playlistName,
    this.cover,
  });
}
