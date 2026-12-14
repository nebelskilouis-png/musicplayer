import 'dart:async';
import 'dart:convert';
import 'dart:math' as math;
import 'package:flutter/foundation.dart';
import 'audio_player_service.dart';
import 'audiobook_service.dart';
import 'media_handler.dart';
import 'noise_pause.dart';
import 'settings_service.dart';

/// Ein Zeitraum im Zeitplan: Wochentage (1 = Mo … 7 = So), von/bis in Minuten ab 0 Uhr.
class VoiceSlot {
  final Set<int> days;
  final int from;
  final int to;
  const VoiceSlot(this.days, this.from, this.to);

  Map<String, Object> toJson() => {'d': days.toList()..sort(), 'f': from, 't': to};

  static VoiceSlot? fromJson(Object? o) {
    if (o is! Map) return null;
    final d = (o['d'] as List?)?.map((e) => (e as num).toInt()).where((e) => e >= 1 && e <= 7).toSet();
    final f = (o['f'] as num?)?.toInt();
    final t = (o['t'] as num?)?.toInt();
    if (d == null || f == null || t == null) return null;
    return VoiceSlot(d, f, t);
  }

  /// Gilt dieser Zeitraum zu [t]? Über Mitternacht (bis < von) geht auch.
  bool covers(DateTime t) {
    final m = t.hour * 60 + t.minute;
    if (from <= to) return days.contains(t.weekday) && m >= from && m < to;
    // über Mitternacht: Start-Tag ab „von“, Folgetag bis „bis“
    final prev = t.weekday == 1 ? 7 : t.weekday - 1;
    return (days.contains(t.weekday) && m >= from) || (days.contains(prev) && m < to);
  }
}

/// Angelernte Stimme: Mittelwert + Streuung der Klangfarbe, typische Lautstärke.
class VoiceProfile {
  final double ambientDb;
  final double ownDb;
  final double ownRatio;
  final List<double> ownMean;
  final List<double> ownVar;
  final double ownThr; // typischer Abstand der eigenen Stimme zum Mittelwert (90 %)
  final List<double>? otherMean;
  final List<double>? otherVar;
  final double? otherDb;

  VoiceProfile({
    required this.ambientDb,
    required this.ownDb,
    required this.ownRatio,
    required this.ownMean,
    required this.ownVar,
    required this.ownThr,
    this.otherMean,
    this.otherVar,
    this.otherDb,
  });

  Map<String, Object?> toJson() => {
        'amb': ambientDb,
        'ownDb': ownDb,
        'ownRatio': ownRatio,
        'ownMean': ownMean,
        'ownVar': ownVar,
        'ownThr': ownThr,
        if (otherMean != null) 'otherMean': otherMean,
        if (otherVar != null) 'otherVar': otherVar,
        if (otherDb != null) 'otherDb': otherDb,
      };

  static List<double>? _list(Object? o) => (o as List?)?.map((e) => (e as num).toDouble()).toList();

  static VoiceProfile? parse(String s) {
    if (s.isEmpty) return null;
    try {
      final m = jsonDecode(s) as Map<String, dynamic>;
      return VoiceProfile(
        ambientDb: (m['amb'] as num).toDouble(),
        ownDb: (m['ownDb'] as num).toDouble(),
        ownRatio: (m['ownRatio'] as num).toDouble(),
        ownMean: _list(m['ownMean'])!,
        ownVar: _list(m['ownVar'])!,
        ownThr: (m['ownThr'] as num).toDouble(),
        otherMean: _list(m['otherMean']),
        otherVar: _list(m['otherVar']),
        otherDb: (m['otherDb'] as num?)?.toDouble(),
      );
    } catch (_) {
      return null;
    }
  }

  bool get hasOther => otherMean != null && otherVar != null;
}

/// Werkstatt-Modus: Musik pausiert, wenn DU sprichst (nicht wenn andere reden),
/// und läuft weiter, wenn du wieder still bist.
/// Erkennung über Lautstärke (deine Stimme ist am Handy am lautesten) + Klangfarbe
/// (angelernt). Komplett offline, nichts wird aufgenommen.
class VoicePauseService {
  static final VoicePauseService instance = VoicePauseService._();
  VoicePauseService._();

  final AppSettings st = AppSettings.instance;
  final AudioPlayerService s = AudioPlayerService.instance;
  final NoisePauseService mic = NoisePauseService.instance;

  /// Letzte Erkennung: 'still', 'du', 'andere', 'laut' (Geräusch, keine Sprache)
  final heard = ValueNotifier<String>('still');
  final pausedByVoice = ValueNotifier<bool>(false);
  /// Modus gerade wirklich an (Zeitplan oder von Hand)
  final isOn = ValueNotifier<bool>(false);

  bool get supported => mic.supported;

  bool _started = false;
  bool _micHeld = false;
  Timer? _timer;
  VoiceProfile? _profile;
  final List<bool> _window = [];
  DateTime? _lastOwn;
  DateTime? _pausedAt;
  bool _busy = false;

  // Anlernen
  List<List<double>>? _rec;
  final List<double> _recDb = [];

  void start() {
    if (_started || !supported) return;
    _started = true;
    mic.onFeatures = _onFeatures;
    mic.otherHoldsPause = () => pausedByVoice.value;
    _profile = VoiceProfile.parse(st.voiceProfile.value);
    st.voiceProfile.addListener(() => _profile = VoiceProfile.parse(st.voiceProfile.value));
    for (final n in [st.voiceFeature, st.voiceScheduleOn, st.voiceSchedule, st.voiceOverride]) {
      n.addListener(_apply);
    }
    s.player.playingStream.listen((playing) {
      if (playing && pausedByVoice.value && !_busy) _clearPause();
      if (playing) _apply(); // z. B. Zeitplan beim Losspielen prüfen
    });
    _timer = Timer.periodic(const Duration(seconds: 30), (_) => _apply());
    _apply();
  }

  // ---------------- Zeitplan / an-aus ----------------

  List<VoiceSlot> get slots {
    try {
      return (jsonDecode(st.voiceSchedule.value) as List).map(VoiceSlot.fromJson).whereType<VoiceSlot>().toList();
    } catch (_) {
      return [];
    }
  }

  void saveSlots(List<VoiceSlot> list) =>
      st.setString(st.voiceSchedule, jsonEncode(list.map((e) => e.toJson()).toList()));

  bool scheduleCovers(DateTime t) => st.voiceScheduleOn.value && slots.any((x) => x.covers(t));

  /// Von Hand gesetzt und noch gültig? (null = nein)
  bool? get _override {
    final o = st.voiceOverride.value;
    final i = o.indexOf(':');
    if (i < 0) return null;
    final until = int.tryParse(o.substring(i + 1)) ?? 0;
    if (DateTime.now().millisecondsSinceEpoch >= until) return null;
    return o.startsWith('on');
  }

  bool _wanted(DateTime now) => st.voiceFeature.value && (_override ?? scheduleCovers(now));

  /// Nächster Zeitpunkt, an dem der Zeitplan umschaltet (max. 8 Tage voraus).
  DateTime? nextChange(DateTime from) {
    if (!st.voiceScheduleOn.value || slots.isEmpty) return null;
    final start = DateTime(from.year, from.month, from.day, from.hour, from.minute);
    final now = scheduleCovers(start);
    for (int i = 1; i <= 8 * 24 * 60; i++) {
      final t = start.add(Duration(minutes: i));
      if (scheduleCovers(t) != now) return t;
    }
    return null;
  }

  /// Knopf im Player: umschalten. Gilt bis zum nächsten Wechsel im Zeitplan.
  Future<String?> toggle() async {
    final on = !isOn.value;
    if (on) {
      if (!await mic.ensureMic()) return 'Ohne Mikrofon-Zugriff geht der Werkstatt-Modus nicht';
    }
    final now = DateTime.now();
    final until = nextChange(now) ?? DateTime(3000);
    // stimmt es dann mit dem Zeitplan überein, braucht es keine Ausnahme
    st.setString(st.voiceOverride, on == scheduleCovers(now) && st.voiceScheduleOn.value
        ? ''
        : '${on ? 'on' : 'off'}:${until.millisecondsSinceEpoch}');
    _apply();
    return null;
  }

  /// Text für die Anzeige, z. B. „an bis 16:00 (Zeitplan)“
  String describe() {
    final now = DateTime.now();
    final on = _wanted(now);
    final next = nextChange(now);
    final o = _override;
    String hm(DateTime t) {
      final today = t.day == now.day && t.month == now.month;
      final d = today ? '' : '${const ['Mo', 'Di', 'Mi', 'Do', 'Fr', 'Sa', 'So'][t.weekday - 1]} ';
      return '$d${t.hour.toString().padLeft(2, '0')}:${t.minute.toString().padLeft(2, '0')}';
    }
    final why = o != null ? 'von Hand' : (st.voiceScheduleOn.value ? 'Zeitplan' : 'von Hand');
    if (next != null) return '${on ? 'An' : 'Aus'} bis ${hm(next)} ($why)';
    return on ? 'An ($why)' : 'Aus';
  }

  Future<void> _apply() async {
    final want = _wanted(DateTime.now());
    // abgelaufene Ausnahme aufräumen
    if (st.voiceOverride.value.isNotEmpty && _override == null) {
      st.setString(st.voiceOverride, '');
    }
    isOn.value = want;
    if (!want) _clearPause();
    if (want && !_micHeld) {
      _micHeld = true;
      await mic.acquire(this);
    } else if (!want && _micHeld) {
      _micHeld = false;
      _window.clear();
      heard.value = 'still';
      await mic.release(this);
    }
  }

  // ---------------- Erkennung ----------------

  static double _dist(List<double> x, List<double> mean, List<double> v) {
    double d = 0;
    for (int i = 0; i < x.length && i < mean.length; i++) {
      final diff = x[i] - mean[i];
      d += diff * diff / (v[i] < 1e-3 ? 1e-3 : v[i]);
    }
    return d / mean.length;
  }

  /// Einordnen: 'still', 'laut', 'andere' oder 'du'
  String classify(double db, List<double> f) {
    final p = _profile;
    if (p == null || f.length < 2) return 'still';
    final ratio = f[0];
    final c = f.sublist(1);
    final speechRatio = math.max(0.3, p.ownRatio * 0.7);
    if (db < p.ambientDb + 6) return 'still';
    if (ratio < speechRatio) return 'laut';
    final k = const [1.4, 1.0, 0.75][st.voiceStrict.value.clamp(0, 2).toInt()];
    final loudEnough = db >= p.ownDb - st.voiceLevelMargin.value;
    final dOwn = _dist(c, p.ownMean, p.ownVar);
    bool own;
    if (p.hasOther) {
      final dOther = _dist(c, p.otherMean!, p.otherVar!);
      own = dOwn * (1 / k) < dOther && dOwn <= p.ownThr * 1.5 * k;
    } else {
      own = dOwn <= p.ownThr * k;
    }
    return loudEnough && own ? 'du' : 'andere';
  }

  void _onFeatures(double db, List<double> f) {
    final rec = _rec;
    if (rec != null) {
      rec.add(f);
      _recDb.add(db);
      return;
    }
    if (!isOn.value) return;
    final h = classify(db, f);
    heard.value = h;
    final now = DateTime.now();
    final own = h == 'du';
    if (own) _lastOwn = now;
    _window.add(own);
    if (_window.length > 8) _window.removeAt(0);

    final playing = s.player.playing;
    // 3 von 0,8 s eindeutig du -> pausieren
    if (playing && !pausedByVoice.value && _window.where((e) => e).length >= 3) {
      _pause();
      return;
    }
    if (!pausedByVoice.value) return;
    final maxMin = st.voiceMaxPauseMin.value;
    if (maxMin > 0 && _pausedAt != null && now.difference(_pausedAt!).inMinutes >= maxMin) {
      _clearPause();
      return;
    }
    final quietFor = now.difference(_lastOwn ?? _pausedAt ?? now).inMilliseconds;
    if (!playing && quietFor >= st.voiceResumeMs.value && !mic.pausedByNoise.value) _resume();
  }

  Future<void> _pause() async {
    if (_busy) return;
    _busy = true;
    try {
      pausedByVoice.value = true;
      _pausedAt = DateTime.now();
      _lastOwn = _pausedAt;
      await s.player.pause();
    } catch (_) {
    } finally {
      _busy = false;
    }
  }

  Future<void> _resume() async {
    if (_busy) return;
    _busy = true;
    try {
      final rw = st.voiceRewindSec.value;
      if (rw > 0) {
        final book = s.mode.value == PlayMode.book && AudiobookService.instance.current != null;
        if (book) {
          await AudiobookService.instance.skip(Duration(seconds: -rw));
        } else {
          var t = s.musicPosition - Duration(seconds: rw);
          if (t < Duration.zero) t = Duration.zero;
          await s.seekMusic(t);
        }
      }
      _clearPause();
      final h = AppAudioHandler.instance;
      if (h != null) {
        await h.play();
      } else {
        await s.player.play();
      }
    } catch (_) {
    } finally {
      _busy = false;
    }
  }

  void _clearPause() {
    pausedByVoice.value = false;
    _pausedAt = null;
    _window.clear();
  }

  // ---------------- Anlernen ----------------

  /// Nimmt [duration] lang Merkmale auf (nichts wird gespeichert außer den Zahlen).
  /// Gibt die Messwerte zurück: (dB, Merkmale) – oder null bei Fehler.
  Future<List<(double, List<double>)>?> record(Duration duration) async {
    if (!await mic.ensureMic()) return null;
    _rec = [];
    _recDb.clear();
    await mic.acquire(#train);
    if (!mic.micOn) {
      _rec = null;
      await mic.release(#train);
      return null;
    }
    await Future.delayed(duration);
    final r = _rec!;
    _rec = null;
    await mic.release(#train);
    final out = <(double, List<double>)>[];
    for (int i = 3; i < r.length && i < _recDb.length; i++) {
      out.add((_recDb[i], r[i]));
    }
    return out.length < 10 ? null : out;
  }

  static double _percentile(List<double> v, double p) {
    final s = [...v]..sort();
    return s[(s.length * p).floor().clamp(0, s.length - 1).toInt()];
  }

  /// Aus den Aufnahmen ein Profil bauen. Gibt eine Fehlermeldung zurück, wenn es nicht reicht.
  static (VoiceProfile?, String?) buildProfile({
    required List<(double, List<double>)> ambient,
    required List<(double, List<double>)> own,
    List<(double, List<double>)>? other,
  }) {
    final amb = _percentile(ambient.map((e) => e.$1).toList(), 0.5);
    List<(double, List<double>)> speech(List<(double, List<double>)> l) =>
        l.where((e) => e.$1 >= amb + 6 && e.$2.length > 2).toList();
    final o = speech(own);
    if (o.length < 15) {
      return (null, 'Zu wenig Sprache erkannt – lauter oder länger sprechen, Handy wie bei der Arbeit tragen');
    }
    (List<double>, List<double>) stats(List<(double, List<double>)> l) {
      final n = l.first.$2.length - 1;
      final mean = List<double>.filled(n, 0);
      for (final e in l) {
        for (int i = 0; i < n; i++) {
          mean[i] += e.$2[i + 1];
        }
      }
      for (int i = 0; i < n; i++) {
        mean[i] /= l.length;
      }
      final v = List<double>.filled(n, 0);
      for (final e in l) {
        for (int i = 0; i < n; i++) {
          final d = e.$2[i + 1] - mean[i];
          v[i] += d * d;
        }
      }
      for (int i = 0; i < n; i++) {
        v[i] = v[i] / l.length + 1e-3;
      }
      return (mean, v);
    }

    final (om, ov) = stats(o);
    final dists = o.map((e) => _dist(e.$2.sublist(1), om, ov)).toList();
    final ownThr = _percentile(dists, 0.9);
    final ownDb = _percentile(o.map((e) => e.$1).toList(), 0.5);
    final ownRatio = _percentile(o.map((e) => e.$2[0]).toList(), 0.5);
    List<double>? xm, xv;
    double? xDb;
    if (other != null) {
      final x = speech(other);
      if (x.length >= 15) {
        final r = stats(x);
        xm = r.$1;
        xv = r.$2;
        xDb = _percentile(x.map((e) => e.$1).toList(), 0.5);
      }
    }
    return (
      VoiceProfile(
        ambientDb: amb,
        ownDb: ownDb,
        ownRatio: ownRatio,
        ownMean: om,
        ownVar: ov,
        ownThr: ownThr,
        otherMean: xm,
        otherVar: xv,
        otherDb: xDb,
      ),
      null
    );
  }

  void saveProfile(VoiceProfile p) => st.setString(st.voiceProfile, jsonEncode(p.toJson()));

  /// Wie gut trennt das Profil die Aufnahmen? (Anteil richtig erkannt, 0..1)
  (double own, double other) testProfile(VoiceProfile p, List<(double, List<double>)> own,
      List<(double, List<double>)>? other) {
    final old = _profile;
    _profile = p;
    double rate(List<(double, List<double>)> l, String want, bool invert) {
      final sp = l.where((e) => e.$1 >= p.ambientDb + 6).toList();
      if (sp.isEmpty) return 0;
      final hits = sp.where((e) => (classify(e.$1, e.$2) == want) != invert).length;
      return hits / sp.length;
    }
    final a = rate(own, 'du', false);
    final b = other == null ? -1.0 : rate(other, 'du', true);
    _profile = old;
    return (a, b);
  }

  void dispose() => _timer?.cancel();
}
