import 'package:flutter/foundation.dart';
import '../database/database_helper.dart';

/// App-Einstellungen, gespeichert in der SQLite-Tabelle "settings".
class AppSettings {
  static final AppSettings instance = AppSettings._();
  AppSettings._();

  // ---------- Musik ----------
  final resumeOnStart = ValueNotifier<bool>(true);
  /// Handy <-> PC: spielt eins, kann das andere automatisch mitsteuern
  final linkAutoJoin = ValueNotifier<bool>(true);
  /// Handy <-> PC: Neues (Songs, Höhepunkte, Überschriften) automatisch abgleichen
  final linkAutoSync = ValueNotifier<bool>(true);
  final restartThreshold = ValueNotifier<int>(4); // Sekunden für "Zurück = Neustart"
  /// Playlist als Kreis: vom ersten Song zurück = letzter Song, vom letzten weiter = erster Song
  final playlistWrap = ValueNotifier<bool>(true);
  final showTrackNumbers = ValueNotifier<bool>(true);
  final showTrackCovers = ValueNotifier<bool>(true);
  final showDurations = ValueNotifier<bool>(true);
  final showSectionRail = ValueNotifier<bool>(true);
  final scanOnStart = ValueNotifier<bool>(false);
  /// Wo neue Songs in Playlists landen: 0 = oben (neueste zuerst), 1 = unten,
  /// 2 = wie im Ordner (an der passenden Stelle nach Dateiname).
  /// Danach bleibt die Reihenfolge so, wie du sie verschiebst.
  final newSongsPosition = ValueNotifier<int>(0);
  final onlineLyrics = ValueNotifier<bool>(true); // Lyrics bei lrclib.net suchen
  final carCoverBackground = ValueNotifier<bool>(true); // Auto-Modus: Song-Cover hinter Play-Button
  /// Lieblingssongs (Track-IDs, kommagetrennt). Gilt in allen Playlists.
  final favoriteIds = ValueNotifier<String>('');
  /// Höhepunkte: "trackId:ms,trackId:ms"
  final highlights = ValueNotifier<String>('');
  /// Wie oft ein Lieblingssong im Shuffle vorkommt (1 = normal, 2, 3)
  final favoriteWeight = ValueNotifier<int>(2);

  // Musik-Tempo
  /// Tempo-Regler im Player anbieten (aus = komplett ausgeblendet, Musik läuft mit 1,0x)
  final musicSpeedFeature = ValueNotifier<bool>(true);
  final musicSpeedPct = ValueNotifier<int>(100); // 100 = 1,0x
  final musicSpeedPresets = ValueNotifier<String>('50,75,100,125,150,200');

  // Song-Vorschau
  /// Start der Vorschau in % der Songlänge (≈ 1/3 = typischer erster Refrain/Höhepunkt)
  final previewStartPct = ValueNotifier<int>(33);
  final previewSeconds = ValueNotifier<int>(15);

  /// PC: Lautstärke-Regler in der Player-Leiste (0–100)
  final desktopVolumePct = ValueNotifier<int>(80);

  /// Bibliothek: 0 = eigene Reihenfolge, 1 = zuletzt erstellt, 2 = Name A–Z, 3 = meiste Songs
  final playlistSortMode = ValueNotifier<int>(0);

  // PC-Ansicht
  final pcSidebarWidth = ValueNotifier<int>(300);
  final pcSidebarCollapsed = ValueNotifier<bool>(false);
  final pcBarLyrics = ValueNotifier<bool>(true); // Lyrics-Knopf in der Leiste
  final pcBarQueue = ValueNotifier<bool>(true); // Warteschlange-Knopf in der Leiste
  final pcBarSpeed = ValueNotifier<bool>(false); // Tempo-Knopf in der Leiste
  final pcWave = ValueNotifier<bool>(true); // (alt) – ersetzt durch pcBigMode
  /// Großer Player: 0 = Linie, 1 = Lyrics, 2 = beides, 3 = nichts
  final pcBigMode = ValueNotifier<int>(0);
  // Linie
  final pcWaveHeight = ValueNotifier<int>(38); // max. Ausschlag in % der Höhe
  final pcWavePos = ValueNotifier<int>(62); // Höhe der Linie in % (oben = 0)
  final pcWaveWidth = ValueNotifier<int>(88); // Breite in %
  final pcWaveThick = ValueNotifier<int>(3); // Strichstärke px
  final pcWaveDash = ValueNotifier<int>(12); // Strichlänge (0 = durchgezogen)
  final pcWaveGap = ValueNotifier<int>(8); // Lücke
  final pcWaveColor = ValueNotifier<int>(0); // siehe waveColors
  final pcWaveGlow = ValueNotifier<bool>(true);
  final pcWaveSens = ValueNotifier<int>(100); // Empfindlichkeit %
  final pcWaveSpeed = ValueNotifier<int>(2); // 0 ruhig, 1 normal, 2 zackig, 3 sehr zackig
  final pcWaveCenter = ValueNotifier<int>(0); // 0 Mitte = Bass, 1 Mitte = Höhen
  final pcWaveDir = ValueNotifier<int>(0); // 0 nach oben, 1 oben + unten, 2 nach unten
  // Lyrics im großen Player
  final pcLyricsAround = ValueNotifier<int>(2); // Zeilen davor/danach
  final pcLyricsSize = ValueNotifier<int>(36); // Schriftgröße aktuelle Zeile
  final pcWaveReal = ValueNotifier<bool>(true); // Welle reagiert auf den echten Ton (parec)
  final pcCoverBlur = ValueNotifier<bool>(false); // Cover im großen Player unscharf
  final pcMouseBack = ValueNotifier<bool>(true); // Zurück-Taste der Maus
  /// PC-Start: Playlist öffnen. -1 = automatisch „Lieblingssongs“, 0 = keine, sonst Playlist-ID
  final pcStartPlaylist = ValueNotifier<int>(-1);
  final pcStartRandom = ValueNotifier<bool>(true); // dabei an zufällige Stelle springen

  // Handy -> PC
  final syncMusicRoot = ValueNotifier<String>(''); // PC: Musik-Ordner
  final syncLastIp = ValueNotifier<String>(''); // Handy: zuletzt benutzte PC-Adresse

  // ---------- Kopfhörer-Steuerung (Ski-Modus) ----------
  /// Funktion überhaupt anbieten (Schalter im Player sichtbar)?
  final headsetFeature = ValueNotifier<bool>(false);
  /// Modus gerade eingeschaltet (Schalter im Player)
  final headsetModeOn = ValueNotifier<bool>(false);
  // Belegung: Index in HeadsetAction (0 nichts, 1 Play/Pause, 2 nächster, 3 vorheriger,
  // 4 vorspulen, 5 zurückspulen, 6 Song neu starten)
  final headsetVolUp2 = ValueNotifier<int>(2);
  final headsetVolDown2 = ValueNotifier<int>(3);
  final headsetPlay1 = ValueNotifier<int>(1);
  final headsetPlay2 = ValueNotifier<int>(2);
  final headsetPlay3 = ValueNotifier<int>(3);
  final headsetWindowMs = ValueNotifier<int>(450); // max. Abstand zwischen zwei Tippern

  // ---------- Lärm-Pause (Werkstatt-Modus) ----------
  /// Funktion überhaupt anbieten (Schalter im Player sichtbar)?
  final noiseFeature = ValueNotifier<bool>(false);
  /// Modus gerade eingeschaltet (Schalter im Player)
  final noiseModeOn = ValueNotifier<bool>(false);
  /// Ab diesem Pegel (dBFS, -90 = Stille, 0 = maximal) gilt es als laut
  final noiseThresholdDb = ValueNotifier<int>(-30);
  /// So lange muss es laut sein, bis pausiert wird
  final noiseTriggerMs = ValueNotifier<int>(1500);
  /// So lange muss es wieder leise sein, bis es weitergeht
  final noiseResumeMs = ValueNotifier<int>(4000);
  /// Längste automatische Pause in Minuten (0 = unbegrenzt). Danach geht es nicht mehr von selbst weiter.
  final noiseMaxPauseMin = ValueNotifier<int>(0);
  /// Beim Weiterspielen ein Stück zurückspulen (Sekunden)
  final noiseRewindSec = ValueNotifier<int>(0);
  /// Angelernte Pegel (0 = noch nicht angelernt)
  final noiseQuietDb = ValueNotifier<int>(0);
  final noiseLoudDb = ValueNotifier<int>(0);

  // ---------- Werkstatt-Modus (pausiert, wenn DU sprichst) ----------
  /// Funktion überhaupt anbieten (Knopf im Player sichtbar)?
  final voiceFeature = ValueNotifier<bool>(false);
  /// Zeitplan benutzen (Wochentage + Uhrzeit)
  final voiceScheduleOn = ValueNotifier<bool>(false);
  /// Zeitplan als JSON: [{"d":[1,2,3,4,5],"f":420,"t":960}] (Wochentag 1=Mo, Minuten ab 0 Uhr)
  final voiceSchedule = ValueNotifier<String>('[]');
  /// Von Hand an/aus: "on:<bis ms>" / "off:<bis ms>" / "" (dann gilt der Zeitplan)
  final voiceOverride = ValueNotifier<String>('');
  /// Angelernte Stimme (JSON)
  final voiceProfile = ValueNotifier<String>('');
  /// So viel leiser als beim Anlernen darf deine Stimme sein (dB) – kleiner = andere werden eher ignoriert
  final voiceLevelMargin = ValueNotifier<int>(8);
  /// Wie genau die Stimme passen muss: 0 = locker, 1 = normal, 2 = streng
  final voiceStrict = ValueNotifier<int>(1);
  /// So lange musst du still sein, bis es weitergeht
  final voiceResumeMs = ValueNotifier<int>(5000);
  /// Längste automatische Pause in Minuten (0 = unbegrenzt)
  final voiceMaxPauseMin = ValueNotifier<int>(0);
  /// Beim Weiterspielen zurückspulen (Sekunden)
  final voiceRewindSec = ValueNotifier<int>(2);

  // ---------- Hörbücher ----------
  final bookSkipBack = ValueNotifier<int>(30); // Sekunden
  final bookSkipForward = ValueNotifier<int>(30); // Sekunden
  final bookSpeedPct = ValueNotifier<int>(100); // 100 = 1,0x
  final bookRewindOnResume = ValueNotifier<int>(0); // Sekunden zurück beim Fortsetzen
  /// Schlaf-Timer Hörbuch: 0 = kein Timer, -1 = Ende des Kapitels, >0 = Minuten.
  /// Bleibt aktiv, bis "Kein Schlaf-Timer" gewählt wird.
  final bookSleepMinutes = ValueNotifier<int>(0);
  final shakeToExtend = ValueNotifier<bool>(true);
  final sleepPresets = ValueNotifier<String>('5,10,15,20,30,45,60');
  /// Zuletzt gewählte Tempi (in %), neueste zuerst – für die Schnellwahl unter dem Regler
  final bookSpeedRecent = ValueNotifier<String>('100,125,150');

  late final Map<String, ValueNotifier<bool>> _bools = {
    'resume_on_start': resumeOnStart,
    'link_auto_join': linkAutoJoin,
    'link_auto_sync': linkAutoSync,
    'playlist_wrap': playlistWrap,
    'show_track_numbers': showTrackNumbers,
    'show_track_covers': showTrackCovers,
    'show_durations': showDurations,
    'show_section_rail': showSectionRail,
    'scan_on_start': scanOnStart,
    'shake_to_extend': shakeToExtend,
    'car_cover_background': carCoverBackground,
    'online_lyrics': onlineLyrics,
    'headset_feature': headsetFeature,
    'headset_mode_on': headsetModeOn,
    'noise_feature': noiseFeature,
    'noise_mode_on': noiseModeOn,
    'voice_feature': voiceFeature,
    'voice_schedule_on': voiceScheduleOn,
    'music_speed_feature': musicSpeedFeature,
    'pc_sidebar_collapsed': pcSidebarCollapsed,
    'pc_bar_lyrics': pcBarLyrics,
    'pc_bar_queue': pcBarQueue,
    'pc_bar_speed': pcBarSpeed,
    'pc_wave': pcWave,
    'pc_wave_real': pcWaveReal,
    'pc_wave_glow': pcWaveGlow,
    'pc_cover_blur': pcCoverBlur,
    'pc_mouse_back': pcMouseBack,
    'pc_start_random': pcStartRandom,
  };

  late final Map<String, ValueNotifier<int>> _ints = {
    'restart_threshold': restartThreshold,
    'new_songs_position': newSongsPosition,
    'book_skip_back': bookSkipBack,
    'book_skip_forward': bookSkipForward,
    'book_speed_pct': bookSpeedPct,
    'book_rewind_on_resume': bookRewindOnResume,
    'book_sleep_minutes': bookSleepMinutes,
    'headset_vol_up2': headsetVolUp2,
    'headset_vol_down2': headsetVolDown2,
    'headset_play1': headsetPlay1,
    'headset_play2': headsetPlay2,
    'headset_play3': headsetPlay3,
    'headset_window_ms': headsetWindowMs,
    'noise_threshold_db': noiseThresholdDb,
    'noise_trigger_ms': noiseTriggerMs,
    'noise_resume_ms': noiseResumeMs,
    'noise_max_pause_min': noiseMaxPauseMin,
    'noise_rewind_sec': noiseRewindSec,
    'noise_quiet_db': noiseQuietDb,
    'noise_loud_db': noiseLoudDb,
    'voice_level_margin': voiceLevelMargin,
    'voice_strict': voiceStrict,
    'voice_resume_ms': voiceResumeMs,
    'voice_max_pause_min': voiceMaxPauseMin,
    'voice_rewind_sec': voiceRewindSec,
    'favorite_weight': favoriteWeight,
    'music_speed_pct': musicSpeedPct,
    'preview_start_pct': previewStartPct,
    'preview_seconds': previewSeconds,
    'desktop_volume_pct': desktopVolumePct,
    'pc_sidebar_width': pcSidebarWidth,
    'playlist_sort_mode': playlistSortMode,
    'pc_start_playlist': pcStartPlaylist,
    'pc_big_mode': pcBigMode,
    'pc_wave_height': pcWaveHeight,
    'pc_wave_pos': pcWavePos,
    'pc_wave_width': pcWaveWidth,
    'pc_wave_thick': pcWaveThick,
    'pc_wave_dash': pcWaveDash,
    'pc_wave_gap': pcWaveGap,
    'pc_wave_color': pcWaveColor,
    'pc_wave_sens': pcWaveSens,
    'pc_wave_speed': pcWaveSpeed,
    'pc_wave_center': pcWaveCenter,
    'pc_wave_dir': pcWaveDir,
    'pc_lyrics_around': pcLyricsAround,
    'pc_lyrics_size': pcLyricsSize,
  };

  late final Map<String, ValueNotifier<String>> _strings = {
    'sleep_presets': sleepPresets,
    'book_speed_recent': bookSpeedRecent,
    'favorite_ids': favoriteIds,
    'highlights': highlights,
    'sync_music_root': syncMusicRoot,
    'sync_last_ip': syncLastIp,
    'music_speed_presets': musicSpeedPresets,
    'voice_schedule': voiceSchedule,
    'voice_override': voiceOverride,
    'voice_profile': voiceProfile,
  };

  /// Feuert bei jeder Änderung irgendeiner Einstellung.
  late final Listenable listenable =
      Listenable.merge([..._bools.values, ..._ints.values, ..._strings.values]);

  /// Schlaf-Timer-Zeiten als sortierte Liste (Minuten).
  List<int> get sleepPresetList {
    final list = sleepPresets.value
        .split(RegExp(r'[,; ]+'))
        .map((s) => int.tryParse(s.trim()))
        .whereType<int>()
        .where((v) => v > 0 && v <= 600)
        .toSet()
        .toList()
      ..sort();
    return list;
  }

  List<int> get bookSpeedRecentList => bookSpeedRecent.value
      .split(',')
      .map((s) => int.tryParse(s.trim()))
      .whereType<int>()
      .where((v) => v >= 50 && v <= 300)
      .take(3)
      .toList();

  /// Schnellwahl-Tempi für Musik (Prozent, sortiert)
  List<int> get musicSpeedPresetList => (musicSpeedPresets.value
          .split(',')
          .map((s) => int.tryParse(s.trim()))
          .whereType<int>()
          .where((v) => v >= 50 && v <= 300)
          .toSet()
          .toList()
        ..sort());

  /// Eingabe des Nutzers: "0,5  1  1,5  2" / "0.5, 1, 1.5" / "50 100 150" -> [50, 100, 150, 200]
  static List<int> parseSpeedList(String input) {
    final out = <int>{};
    for (var raw in input.split(RegExp(r'[;\s]+|,(?=\s)|,(?!\d)'))) {
      raw = raw.trim().toLowerCase().replaceAll('x', '').replaceAll(',', '.');
      if (raw.isEmpty) continue;
      final v = double.tryParse(raw);
      if (v == null) continue;
      final pct = v <= 5 ? (v * 100).round() : v.round();
      if (pct >= 50 && pct <= 300) out.add(pct);
    }
    return out.toList()..sort();
  }

  // ---------- Lieblingssongs ----------
  Set<int>? _favCache;
  String? _favCacheSrc;

  Set<int> get favorites {
    if (_favCache == null || _favCacheSrc != favoriteIds.value) {
      _favCacheSrc = favoriteIds.value;
      _favCache = favoriteIds.value.split(',').map((s) => int.tryParse(s.trim())).whereType<int>().toSet();
    }
    return _favCache!;
  }

  bool isFavorite(int? trackId) => trackId != null && favorites.contains(trackId);

  /// Umschalten. Gibt den neuen Zustand zurück.
  bool toggleFavorite(int trackId) {
    final s = Set<int>.of(favorites);
    final now = !s.remove(trackId);
    if (now) s.add(trackId);
    setString(favoriteIds, s.join(','));
    return now;
  }

  // ---------- Höhepunkte ----------
  Map<int, int>? _hlCache;
  String? _hlCacheSrc;

  /// Track-Id -> Stelle des Höhepunkts (ms)
  Map<int, int> get highlightMap {
    if (_hlCache == null || _hlCacheSrc != highlights.value) {
      _hlCacheSrc = highlights.value;
      final m = <int, int>{};
      for (final part in highlights.value.split(',')) {
        final kv = part.split(':');
        if (kv.length != 2) continue;
        final id = int.tryParse(kv[0].trim());
        final ms = int.tryParse(kv[1].trim());
        if (id != null && ms != null && ms >= 0) m[id] = ms;
      }
      _hlCache = m;
    }
    return _hlCache!;
  }

  Duration? highlightOf(int? trackId) {
    final ms = trackId == null ? null : highlightMap[trackId];
    return ms == null ? null : Duration(milliseconds: ms);
  }

  /// Höhepunkt setzen (null = entfernen)
  void setHighlight(int trackId, Duration? at) => setHighlights({trackId: at?.inMilliseconds});

  /// Mehrere auf einmal setzen (Wert null = entfernen)
  void setHighlights(Map<int, int?> changes) {
    final m = Map<int, int>.of(highlightMap);
    changes.forEach((id, ms) => ms == null ? m.remove(id) : m[id] = ms);
    setString(highlights, [for (final e in m.entries) '${e.key}:${e.value}'].join(','));
    DatabaseHelper.changes++;
  }

  Future<void> load() async {
    final m = await DatabaseHelper.instance.getSettings();
    _bools.forEach((key, n) {
      final v = m[key];
      if (v != null) n.value = v == 'true';
    });
    _ints.forEach((key, n) {
      final v = int.tryParse(m[key] ?? '');
      if (v != null) n.value = v;
    });
    _strings.forEach((key, n) {
      final v = m[key];
      if (v != null) n.value = v;
    });
  }

  void setBool(ValueNotifier<bool> n, bool value) {
    n.value = value;
    final key = _bools.entries.firstWhere((e) => identical(e.value, n)).key;
    DatabaseHelper.instance.setSetting(key, '$value');
  }

  void setInt(ValueNotifier<int> n, int value) {
    n.value = value;
    final key = _ints.entries.firstWhere((e) => identical(e.value, n)).key;
    DatabaseHelper.instance.setSetting(key, '$value');
  }

  void setString(ValueNotifier<String> n, String value) {
    n.value = value;
    final key = _strings.entries.firstWhere((e) => identical(e.value, n)).key;
    DatabaseHelper.instance.setSetting(key, value);
  }
}

/// Farben für die Linie im großen Player (Index = gespeicherter Wert)
const waveColorNames = ['Weiß', 'Kobalt-Blau', 'Hellblau', 'Türkis', 'Violett', 'Pink', 'Orange', 'Grün'];
const waveColorValues = [0xFFFFFFFF, 0xFF1E50E0, 0xFF5B8CFF, 0xFF2EE6D6, 0xFFA66BFF, 0xFFFF5FA2, 0xFFFF9A3C, 0xFF4CE07A];

String formatSpeed(int pct) {
  final v = pct / 100;
  var s = v.toStringAsFixed(2);
  if (s.endsWith('0')) s = s.substring(0, s.length - 1);
  return '${s.replaceAll('.', ',')}x';
}
