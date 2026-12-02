import 'dart:async';
import 'dart:io';
import 'dart:math';
import 'dart:typed_data';

import 'package:flutter/foundation.dart';

import '../services/audio_player_service.dart';
import '../services/settings_service.dart';

/// Lautstärke-Verlauf für das Wellenmuster.
/// Linux: liest den echten Ton vom Sound-Ausgang (PulseAudio/PipeWire-Monitor über `parec`).
/// Geht das nicht, wird beim Abspielen eine ruhige Ersatz-Welle erzeugt, bei Pause bleibt die Linie gerade.
class LevelMeter {
  LevelMeter._();
  static final LevelMeter instance = LevelMeter._();

  static const historyLength = 96;

  /// Neuester Wert vorne (0..1)
  final history = ValueNotifier<List<double>>(List.filled(historyLength, 0));

  Process? _proc;
  StreamSubscription? _sub;
  Timer? _timer;
  int _users = 0;
  double _level = 0; // aktueller (geglätteter) Pegel
  double _raw = 0; // letzter gemessener Pegel
  int _lastRawAt = 0;
  final _rnd = Random();
  double _fake = 0;

  void acquire() {
    _users++;
    if (_users == 1) _start();
  }

  void release() {
    _users = max(0, _users - 1);
    if (_users == 0) _stop();
  }

  Future<void> _start() async {
    _timer = Timer.periodic(const Duration(milliseconds: 40), (_) => _tick());
    if (!Platform.isLinux || !AppSettings.instance.pcWaveReal.value) return;
    try {
      final p = await Process.start('parec', [
        '--device=@DEFAULT_MONITOR@',
        '--format=s16le',
        '--rate=11025',
        '--channels=1',
        '--raw',
        '--latency-msec=40',
      ]);
      if (_users == 0) {
        p.kill();
        return;
      }
      _proc = p;
      p.stderr.drain<void>();
      _sub = p.stdout.listen(_onData, onDone: () => _proc = null, onError: (_) {});
    } catch (e) {
      debugPrint('parec nicht verfügbar: $e');
    }
  }

  void _stop() {
    _timer?.cancel();
    _timer = null;
    _sub?.cancel();
    _sub = null;
    _proc?.kill();
    _proc = null;
    history.value = List.filled(historyLength, 0);
    _level = 0;
  }

  final _carry = BytesBuilder();

  void _onData(List<int> chunk) {
    _carry.add(chunk);
    if (_carry.length < 1024) return;
    final bytes = _carry.takeBytes();
    final n = bytes.length ~/ 2;
    final data = ByteData.sublistView(Uint8List.fromList(bytes));
    var sum = 0.0;
    for (var i = 0; i < n; i++) {
      final v = data.getInt16(i * 2, Endian.little) / 32768.0;
      sum += v * v;
    }
    final rms = sqrt(sum / max(1, n));
    // in eine angenehme Skala bringen (leise Stellen sichtbar, laute nicht übersteuert)
    _raw = (log(1 + rms * 40) / log(41)).clamp(0.0, 1.0);
    _lastRawAt = DateTime.now().millisecondsSinceEpoch;
  }

  void _tick() {
    final playing = AudioPlayerService.instance.player.playing;
    final realFresh = _proc != null && DateTime.now().millisecondsSinceEpoch - _lastRawAt < 500;
    double target;
    if (realFresh) {
      target = _raw;
    } else if (playing) {
      // Ersatz-Welle: ruhig schwankend
      _fake += (_rnd.nextDouble() - 0.5) * 0.25;
      _fake = _fake.clamp(0.25, 0.75);
      target = _fake * (0.7 + _rnd.nextDouble() * 0.3);
    } else {
      target = 0;
    }
    // schnell hoch, langsamer runter
    _level += (target - _level) * (target > _level ? 0.6 : 0.25);
    if (_level < 0.004) _level = 0;
    final h = history.value;
    history.value = [_level, ...h.take(historyLength - 1)];
  }
}
