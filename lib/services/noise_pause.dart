import 'dart:async';
import 'dart:io';
import 'package:flutter/foundation.dart';
import 'package:flutter/services.dart';
import 'package:permission_handler/permission_handler.dart';
import 'audio_player_service.dart';
import 'audiobook_service.dart';
import 'media_handler.dart';
import 'settings_service.dart';

/// Maschinen-Modus (früher „Lärm-Pause“):
/// Das Handy-Mikrofon misst laufend die Lautstärke. Ist es länger laut (z. B. Kreissäge),
/// pausiert die Musik / das Hörbuch. Ist es wieder leise, geht es von selbst weiter.
/// Komplett offline, es wird nichts aufgenommen – nur der Pegel ausgewertet.
class NoisePauseService {
  static final NoisePauseService instance = NoisePauseService._();
  NoisePauseService._();

  static const _method = MethodChannel('musicplayer/noise');
  static const _events = EventChannel('musicplayer/noise_level');

  /// Abstand unter der Schwelle, ab dem es als „wieder leise“ gilt (gegen Flattern)
  static const hysteresisDb = 3;

  final AppSettings st = AppSettings.instance;
  final AudioPlayerService s = AudioPlayerService.instance;

  /// Aktueller Pegel in dBFS (-90 = Stille, 0 = maximal). null = misst gerade nicht.
  final level = ValueNotifier<double?>(null);

  /// true, solange die App wegen Lärm pausiert hat
  final pausedByNoise = ValueNotifier<bool>(false);

  /// Letzte Fehlermeldung (z. B. Mikrofon nicht erlaubt)
  final error = ValueNotifier<String?>(null);

  bool get supported => !kIsWeb && Platform.isAndroid;

  /// Modus wirklich aktiv (Funktion angeboten + Schalter im Player an)
  bool get active => supported && st.noiseFeature.value && st.noiseModeOn.value;

  StreamSubscription? _sub;
  bool _started = false;
  bool _nativeOn = false;
  int _measuring = 0; // laufende Anlern-Messungen
  final List<double> _samples = [];

  DateTime? _loudSince;
  DateTime? _quietSince;
  DateTime? _pausedAt;
  bool _busy = false;

  void start() {
    if (_started || !supported) return;
    _started = true;
    st.noiseFeature.addListener(_apply);
    st.noiseModeOn.addListener(_apply);
    s.player.playingStream.listen((playing) {
      // Selbst auf Play gedrückt -> Lärm-Pause ist erledigt
      if (playing && pausedByNoise.value && !_busy) _clearPause();
    });
    _apply();
  }

  /// Schalter im Player. Fragt beim Einschalten nach dem Mikrofon.
  /// Gibt eine Fehlermeldung zurück, wenn es nicht geht.
  Future<String?> setModeOn(bool on) async {
    if (on && !await _ensureMic()) {
      return 'Ohne Mikrofon-Zugriff geht der Maschinen-Modus nicht';
    }
    st.setBool(st.noiseModeOn, on);
    return null;
  }

  Future<bool> ensureMic() => _ensureMic();

  /// Hält gerade ein anderer Modus die Pause fest? Dann nicht von selbst weiterspielen.
  bool Function()? otherHoldsPause;

  Future<bool> _ensureMic() async {
    try {
      if (await Permission.microphone.isGranted) return true;
      return (await Permission.microphone.request()).isGranted;
    } catch (_) {
      return false;
    }
  }

  void _apply() {
    if (!active) _clearPause();
    _updateNative();
  }

  /// Andere Nutzer des Mikrofons (z. B. Werkstatt-Modus / Stimm-Erkennung)
  final Set<Object> _users = {};

  /// Bekommt jeden Messwert: Pegel (dB) + Klangfarbe ([Sprach-Anteil, MFCC 1–12]).
  void Function(double db, List<double> features)? onFeatures;

  /// Mikrofon für einen weiteren Nutzer an/aus.
  Future<void> acquire(Object who) async {
    _users.add(who);
    await _updateNative();
  }

  Future<void> release(Object who) async {
    _users.remove(who);
    await _updateNative();
  }

  /// Läuft das Mikrofon gerade?
  bool get micOn => _nativeOn;

  bool get _wantNative => active || _measuring > 0 || _users.isNotEmpty;

  Future<void> _updateNative() async {
    final want = _wantNative;
    if (want == _nativeOn) return;
    _nativeOn = want;
    if (want) {
      if (!await _ensureMic()) {
        _nativeOn = false;
        error.value = 'Mikrofon nicht erlaubt';
        return;
      }
      error.value = null;
      _sub ??= _events.receiveBroadcastStream().listen(_onEvent, onError: (_) {});
      try {
        final ok = await _method.invokeMethod<bool>('start');
        if (ok != true) {
          _nativeOn = false;
          error.value = 'Mikrofon konnte nicht gestartet werden – App einmal öffnen und nochmal einschalten';
        }
      } catch (e) {
        _nativeOn = false;
        error.value = 'Mikrofon konnte nicht gestartet werden';
      }
    } else {
      try {
        await _method.invokeMethod('stop');
      } catch (_) {}
      level.value = null;
      _loudSince = null;
      _quietSince = null;
    }
  }

  void _onEvent(dynamic e) {
    if (e is String) {
      error.value = e;
      level.value = null;
      _nativeOn = false;
      return;
    }
    double db;
    if (e is List) {
      if (e.isEmpty) return;
      final v = e.map((x) => (x as num).toDouble()).toList();
      db = v[0];
      if (v.length > 2) onFeatures?.call(db, v.sublist(1));
    } else if (e is num) {
      db = e.toDouble();
    } else {
      return;
    }
    level.value = db;
    if (_measuring > 0) _samples.add(db);
    if (active) _evaluate(db);
  }

  void _evaluate(double db) {
    final now = DateTime.now();
    final threshold = st.noiseThresholdDb.value;
    final loud = db >= threshold;
    final quiet = db < threshold - hysteresisDb;

    if (loud) {
      _loudSince ??= now;
      _quietSince = null;
    } else {
      _loudSince = null;
      if (quiet) {
        _quietSince ??= now;
      } else {
        _quietSince = null; // im Grenzbereich: weder noch
      }
    }

    final playing = s.player.playing;

    // Laut genug lange -> pausieren
    if (playing &&
        !pausedByNoise.value &&
        _loudSince != null &&
        now.difference(_loudSince!).inMilliseconds >= st.noiseTriggerMs.value) {
      _pause();
      return;
    }

    if (!pausedByNoise.value) return;

    // Zu lange pausiert -> nicht mehr von selbst weiter
    final maxMin = st.noiseMaxPauseMin.value;
    if (maxMin > 0 && _pausedAt != null && now.difference(_pausedAt!).inMinutes >= maxMin) {
      _clearPause();
      return;
    }

    // Wieder leise genug lange -> weiter
    if (!playing &&
        !(otherHoldsPause?.call() ?? false) &&
        _quietSince != null &&
        now.difference(_quietSince!).inMilliseconds >= st.noiseResumeMs.value) {
      _resume();
    }
  }

  Future<void> _pause() async {
    if (_busy) return;
    _busy = true;
    try {
      pausedByNoise.value = true;
      _pausedAt = DateTime.now();
      _quietSince = null;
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
      final rw = st.noiseRewindSec.value;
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
    pausedByNoise.value = false;
    _pausedAt = null;
    _loudSince = null;
    _quietSince = null;
  }

  /// Anlernen: misst [duration] lang und gibt einen typischen Pegel zurück.
  /// [loud] = Maschine läuft (Mittelwert), sonst Normalzustand (obere Spitzen, damit
  /// laute Stellen in der Musik nicht schon als Lärm zählen).
  Future<double?> measure(Duration duration, {required bool loud}) async {
    if (!supported) return null;
    _measuring++;
    _samples.clear();
    await _updateNative();
    if (!_nativeOn) {
      _measuring--;
      return null;
    }
    await Future.delayed(duration);
    // die ersten Werte überspringen (Mikrofon pendelt sich ein)
    final values = _samples.skip(3).toList()..sort();
    _measuring--;
    _samples.clear();
    await _updateNative();
    if (values.length < 5) return null;
    if (loud) {
      // Median: robust gegen kurze Aussetzer der Maschine
      return values[values.length ~/ 2];
    }
    // 90 %-Wert: laute Stellen der Musik gehören zum Normalzustand
    return values[(values.length * 0.9).floor().clamp(0, values.length - 1).toInt()];
  }

  /// Schwelle aus den beiden angelernten Pegeln: in der Mitte, aber mindestens
  /// 4 dB über dem Normalzustand.
  static int thresholdFrom(double quiet, double loud) {
    final mid = quiet + (loud - quiet) * 0.5;
    final t = mid < quiet + 4 ? quiet + 4 : mid;
    return t.round().clamp(-80, -1).toInt();
  }
}
