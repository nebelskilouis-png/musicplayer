import 'dart:async';
import 'dart:convert';
import 'dart:io';

import 'package:flutter/foundation.dart';
import 'package:just_audio/just_audio.dart';

import '../database/database_helper.dart';
import '../models/track.dart';
import 'audio_player_service.dart';
import 'playlist_sort.dart';
import 'sync_service.dart';

/// Ein Song in der Warteschlange des anderen Geräts
class RemoteItem {
  final String title;
  final String artist;
  final String key;
  const RemoteItem(this.title, this.artist, this.key);
}

/// Was gerade auf dem anderen Gerät läuft
class RemoteState {
  final bool has;
  final String title;
  final String artist;
  final int? trackId;
  final bool playing;
  final int posMs;
  final int durMs;
  final String playlistName;
  final bool shuffle;
  final int loop; // 0 aus, 1 alle, 2 einer
  final int index;
  final bool book;
  final DateTime at;

  const RemoteState({
    required this.has,
    required this.title,
    required this.artist,
    required this.trackId,
    required this.playing,
    required this.posMs,
    required this.durMs,
    required this.playlistName,
    required this.shuffle,
    required this.loop,
    required this.index,
    required this.book,
    required this.at,
  });

  /// Position jetzt (zählt zwischen zwei Abfragen weiter)
  int get livePosMs {
    if (!playing) return posMs;
    final p = posMs + DateTime.now().difference(at).inMilliseconds;
    return durMs > 0 ? p.clamp(0, durMs) : p;
  }

  RemoteState copyWith({bool? playing, int? posMs, bool? shuffle, int? loop}) => RemoteState(
        has: has,
        title: title,
        artist: artist,
        trackId: trackId,
        playing: playing ?? this.playing,
        posMs: posMs ?? livePosMs,
        durMs: durMs,
        playlistName: playlistName,
        shuffle: shuffle ?? this.shuffle,
        loop: loop ?? this.loop,
        index: index,
        book: book,
        at: DateTime.now(),
      );
}

/// Fernsteuerung: dieses Gerät steuert die Musik auf dem gekoppelten Gerät –
/// und beantwortet umgekehrt die Befehle des anderen Geräts.
class RemoteControl {
  RemoteControl._();
  static final RemoteControl instance = RemoteControl._();

  /// true = Bedienung hier steuert das andere Gerät ("Spielt auf: PC")
  final remote = ValueNotifier<bool>(false);
  final state = ValueNotifier<RemoteState?>(null);
  final queue = ValueNotifier<List<RemoteItem>>(const []);
  final online = ValueNotifier<bool>(true);

  int _ver = -1;
  Timer? _timer;
  bool _polling = false;
  int _fails = 0;

  static const _localZoneKey = #kobaltLocal;

  /// Soll ein Befehl hier ans andere Gerät gehen? (Nicht, wenn er gerade vom anderen Gerät kommt.)
  bool get shouldForward => remote.value && Zone.current[_localZoneKey] != true;

  static Future<T> runLocal<T>(Future<T> Function() f) => runZoned(f, zoneValues: {_localZoneKey: true});

  String get peerLabel {
    final p = KobaltLink.instance.peer.value;
    if (p == null) return 'anderes Gerät';
    return p.isPhone ? 'Handy' : 'PC (${p.name})';
  }

  /// Umschalten: hier spielen (unabhängig) oder das andere Gerät steuern.
  void setRemote(bool on) {
    if (on == remote.value) return;
    if (on && KobaltLink.instance.peer.value == null) return;
    remote.value = on;
    if (on) {
      // Hier nichts parallel weiterlaufen lassen
      final s = AudioPlayerService.instance;
      if (s.player.playing) s.player.pause();
      _ver = -1;
      _fails = 0;
      online.value = true;
      refresh();
      _timer?.cancel();
      _timer = Timer.periodic(const Duration(seconds: 1), (_) => refresh());
    } else {
      _timer?.cancel();
      _timer = null;
    }
  }

  Future<void> refresh() async {
    if (_polling) return;
    _polling = true;
    try {
      final m = await KobaltLink.instance.request('GET', '/state',
          query: {'v': '$_ver'}, timeout: const Duration(seconds: 3), rediscover: _fails >= 3) as Map;
      _apply(m);
      _fails = 0;
      online.value = true;
    } catch (_) {
      _fails++;
      if (_fails >= 3) online.value = false;
    } finally {
      _polling = false;
    }
  }

  void _apply(Map m) {
    state.value = RemoteState(
      has: m['has'] == true,
      title: (m['t'] as String?) ?? '',
      artist: (m['a'] as String?) ?? '',
      trackId: (m['tid'] as num?)?.toInt(),
      playing: m['play'] == true,
      posMs: (m['pos'] as num?)?.toInt() ?? 0,
      durMs: (m['dur'] as num?)?.toInt() ?? 0,
      playlistName: (m['pl'] as String?) ?? '',
      shuffle: m['sh'] == true,
      loop: (m['lp'] as num?)?.toInt() ?? 0,
      index: (m['qi'] as num?)?.toInt() ?? 0,
      book: m['book'] == true,
      at: DateTime.now(),
    );
    final q = m['q'] as List?;
    if (q != null) {
      _ver = (m['v'] as num?)?.toInt() ?? -1;
      queue.value = [
        for (final e in q.cast<Map>()) RemoteItem((e['t'] as String?) ?? '', (e['a'] as String?) ?? '', (e['k'] as String?) ?? ''),
      ];
    }
  }

  Future<Map?> cmd(Map<String, Object?> body) async {
    try {
      final r = await KobaltLink.instance.request('POST', '/cmd', body: body, timeout: const Duration(seconds: 8));
      online.value = true;
      Future.delayed(const Duration(milliseconds: 250), refresh);
      return r as Map?;
    } catch (e) {
      online.value = false;
      debugPrint('Fernsteuerung: $e');
      return null;
    }
  }

  // ---------- Befehle ans andere Gerät ----------

  Future<void> toggle() async {
    final st = state.value;
    if (st != null) state.value = st.copyWith(playing: !st.playing); // sofort anzeigen
    await cmd({'a': 'toggle'});
  }

  Future<void> next() => cmd({'a': 'next'});
  Future<void> previous() => cmd({'a': 'prev'});

  Future<void> seek(int ms) async {
    final st = state.value;
    if (st != null) state.value = st.copyWith(posMs: ms);
    await cmd({'a': 'seek', 'ms': ms});
  }

  Future<void> playQueueIndex(int i) => cmd({'a': 'playq', 'i': i});
  Future<void> toggleShuffle() => cmd({'a': 'shuffle'});
  Future<void> cycleLoop() => cmd({'a': 'loop'});

  /// Playlist des anderen Geräts (dortige ID) ab Song i spielen
  Future<void> playRemotePlaylist(int remotePlaylistId, int i, {bool shuffle = false}) =>
      cmd({'a': 'playpl', 'pl': remotePlaylistId, 'i': i, 'sh': shuffle});

  /// Songs von hier (z.B. in einer Playlist angetippt) auf dem anderen Gerät spielen.
  Future<void> playTracks(List<Track> tracks, int index,
      {int? playlistId, String name = '', bool shuffle = false}) async {
    final r = await cmd({
      'a': 'playkeys',
      'keys': [for (final t in tracks) SyncProtocol.cleanKey(t.filePath)],
      'i': index,
      'src': playlistId,
      'name': name,
      'sh': shuffle,
      'play': true,
    });
    _reportMissing(r);
  }

  final message = ValueNotifier<String?>(null);

  void _reportMissing(Map? r) {
    if (r == null) {
      message.value = '$peerLabel nicht erreichbar';
    } else if (r['ok'] == false) {
      message.value = (r['msg'] as String?) ?? 'Song gibt es dort nicht – erst abgleichen';
    }
  }

  /// Laufende Musik von hier auf das andere Gerät schicken (gleicher Song, gleiche Stelle).
  Future<void> sendThere() async {
    final s = AudioPlayerService.instance;
    final t = s.currentTrack;
    if (t != null && s.isMusicMode) {
      final wasPlaying = s.musicActive && s.player.playing;
      final r = await cmd({
        'a': 'playkeys',
        'keys': [for (final q in s.currentQueue) SyncProtocol.cleanKey(q.filePath)],
        'i': s.currentIndex,
        'src': s.currentPlaylistId,
        'name': s.currentPlaylistName,
        'pos': s.musicPosition.inMilliseconds,
        'sh': s.shuffle.value,
        'exact': true,
        'play': wasPlaying,
      });
      _reportMissing(r);
    }
    setRemote(true);
  }

  /// Musik vom anderen Gerät hierher holen (dort pausieren, hier weiterspielen).
  Future<String?> pullHere() async {
    try {
      final m = await KobaltLink.instance.request('GET', '/state', query: {'v': '-2'}) as Map;
      setRemote(false);
      if (m['has'] != true) return null;
      final keys = [for (final e in (m['q'] as List? ?? const []).cast<Map>()) (e['k'] as String?) ?? ''];
      final playing = m['play'] == true;
      await cmd({'a': 'pause'});
      final r = await runLocal(() => playKeysHere(
            keys,
            (m['qi'] as num?)?.toInt() ?? 0,
            src: (m['plid'] as num?)?.toInt(),
            name: (m['pl'] as String?) ?? '',
            posMs: (m['pos'] as num?)?.toInt() ?? 0,
            shuffle: m['sh'] == true,
            exact: true,
            play: playing,
          ));
      return r['ok'] == true ? null : r['msg'] as String?;
    } catch (e) {
      return '$e';
    }
  }

  // =====================================================================
  // Auf dem gesteuerten Gerät: Zustand melden + Befehle ausführen
  // =====================================================================

  static Map<String, Object?> stateForPeer(int? v) {
    final s = AudioPlayerService.instance;
    final t = s.currentTrack;
    final dur = (t != null && t.durationMs > 0) ? t.durationMs : (s.player.duration?.inMilliseconds ?? 0);
    final ver = s.changes.value;
    return {
      'has': t != null,
      't': t?.title,
      'a': t?.artist,
      'tid': t?.id,
      'play': s.musicActive && s.player.playing,
      'pos': s.musicPosition.inMilliseconds,
      'dur': dur,
      'pl': s.currentPlaylistName,
      'plid': s.currentPlaylistId,
      'sh': s.shuffle.value,
      'lp': switch (s.loopMode.value) { LoopMode.off => 0, LoopMode.all => 1, LoopMode.one => 2 },
      'qi': s.currentIndex,
      'book': !s.isMusicMode,
      'v': ver,
      if (v != ver)
        'q': [
          for (final q in s.currentQueue) {'t': q.title, 'a': q.artist, 'k': SyncProtocol.cleanKey(q.filePath)},
        ],
    };
  }

  static Future<Map<String, Object?>> handleCommand(Map<String, dynamic> b) => runLocal(() async {
        final s = AudioPlayerService.instance;
        final a = b['a'] as String?;
        // Wird hier etwas gestartet, spielt dieses Gerät wieder selbst
        if (a == 'playpl' || a == 'playkeys' || a == 'playq') instance.setRemote(false);
        switch (a) {
          case 'toggle':
            await s.togglePlay();
          case 'play':
            if (!(s.musicActive && s.player.playing)) await s.togglePlay();
          case 'pause':
            if (s.player.playing) await s.player.pause();
          case 'next':
            await s.next();
          case 'prev':
            await s.previous();
          case 'seek':
            await s.seekMusic(Duration(milliseconds: (b['ms'] as num).toInt()));
          case 'playq':
            await s.playIndex((b['i'] as num).toInt());
          case 'shuffle':
            s.toggleShuffle();
          case 'loop':
            s.cycleLoopMode();
          case 'playpl':
            final pid = (b['pl'] as num).toInt();
            final pl = await DatabaseHelper.instance.getPlaylist(pid);
            if (pl == null) return {'ok': false, 'msg': 'Playlist nicht gefunden'};
            final tracks = (await loadSortedPlaylistTracks(pid)).map(Track.fromMap).toList();
            if (tracks.isEmpty) return {'ok': false, 'msg': 'Playlist ist leer'};
            final name = pl['name'] as String;
            final cover = pl['cover_path'] as String?;
            if (b['sh'] == true) {
              await s.playShuffled(tracks, playlistId: pid, playlistName: name, coverPath: cover);
            } else {
              s.shuffle.value = false;
              await s.playPlaylist(tracks, (b['i'] as num?)?.toInt() ?? 0,
                  playlistId: pid, playlistName: name, coverPath: cover);
            }
          case 'playkeys':
            return playKeysHere(
              (b['keys'] as List).cast<String>(),
              (b['i'] as num?)?.toInt() ?? 0,
              src: (b['src'] as num?)?.toInt(),
              name: (b['name'] as String?) ?? '',
              posMs: (b['pos'] as num?)?.toInt() ?? 0,
              shuffle: b['sh'] == true,
              exact: b['exact'] == true,
              play: b['play'] != false,
            );
          default:
            return {'ok': false, 'msg': 'unbekannter Befehl'};
        }
        return {'ok': true};
      });

  /// Songs (per Dateinamen-Schlüssel vom anderen Gerät) hier abspielen.
  /// [src] = Playlist-ID auf dem anderen Gerät -> über die Abgleich-Zuordnung die Playlist hier.
  /// [exact] = genau diese Reihenfolge (Übergabe der Warteschlange), sonst Playlist-Reihenfolge.
  static Future<Map<String, Object?>> playKeysHere(
    List<String> keys,
    int index, {
    int? src,
    String name = '',
    int posMs = 0,
    bool shuffle = false,
    bool exact = false,
    bool play = true,
  }) async {
    final s = AudioPlayerService.instance;
    if (keys.isEmpty) return {'ok': false, 'msg': 'Nichts zum Abspielen'};
    final want = keys[index.clamp(0, keys.length - 1)];
    final pos = posMs > 0 ? Duration(milliseconds: posMs) : null;

    // Zugehörige Playlist hier?
    int? pid;
    Map<String, dynamic>? pl;
    if (src != null) {
      try {
        final settings = await DatabaseHelper.instance.getSettings();
        final map = jsonDecode(settings['sync_playlist_map'] ?? '{}') as Map;
        pid = (map['$src'] as num?)?.toInt();
        if (pid != null) pl = await DatabaseHelper.instance.getPlaylist(pid);
      } catch (_) {}
      if (pl == null) pid = null;
    }

    if (pl != null && !exact) {
      final tracks = (await loadSortedPlaylistTracks(pid!)).map(Track.fromMap).toList();
      final i = tracks.indexWhere((t) => SyncProtocol.cleanKey(t.filePath) == want);
      if (i >= 0) {
        s.shuffle.value = shuffle;
        await s.playPlaylist(tracks, i,
            playlistId: pid, playlistName: pl['name'] as String, coverPath: pl['cover_path'] as String?,
            autoplay: play, position: pos);
        return {'ok': true};
      }
    }

    // Sonst: Songs einzeln über den Dateinamen finden
    final byKey = await tracksByKey();
    final list = <Track>[];
    var start = -1;
    for (var i = 0; i < keys.length; i++) {
      final t = byKey[keys[i]];
      if (t == null || !File(t.filePath).existsSync()) continue;
      if (i == index) start = list.length;
      list.add(t);
    }
    if (list.isEmpty) return {'ok': false, 'msg': 'Diese Songs gibt es hier nicht – erst abgleichen'};
    final missingCurrent = start < 0;
    if (start < 0) start = 0;
    final cover = pl?['cover_path'] as String?;
    final plName = pl?['name'] as String? ?? (name.isEmpty ? 'Vom anderen Gerät' : name);
    if (exact) {
      // Reihenfolge genau übernehmen, Shuffle-Anzeige wie drüben
      s.shuffle.value = false;
      await s.playPlaylist(list, start,
          playlistId: pid, playlistName: plName, coverPath: cover, autoplay: play, position: missingCurrent ? null : pos);
      s.shuffle.value = shuffle;
    } else {
      s.shuffle.value = shuffle;
      await s.playPlaylist(list, start, playlistId: pid, playlistName: plName, coverPath: cover, autoplay: play);
    }
    final miss = keys.length - list.length;
    return {
      'ok': !missingCurrent,
      if (missingCurrent) 'msg': 'Dieser Song fehlt dort – erst abgleichen',
      if (miss > 0) 'missing': miss,
    };
  }
}
