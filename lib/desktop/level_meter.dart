import 'dart:async';
import 'dart:io';
import 'dart:math';
import 'dart:typed_data';

import 'package:flutter/foundation.dart';

import '../services/audio_player_service.dart';
import '../services/settings_service.dart';
import '../services/ui_clock.dart';

/// Ton-Analyse für das Wellenmuster: Frequenzbänder (tief -> hoch), je 0..1.
/// Linux: liest den echten Ton vom Sound-Ausgang (PulseAudio/PipeWire-Monitor über `parec`) und zerlegt ihn per FFT.
/// Geht das nicht, gibt es beim Abspielen eine Ersatz-Animation; bei Pause bleibt alles 0 (gerade Linie).
class LevelMeter {
  LevelMeter._();
  static final LevelMeter instance = LevelMeter._();

  static const bandCount = 28;
  static const _rate = 22050;
  static const _n = 1024; // FFT-Größe (~46 ms Fenster, alle ~23 ms neu)

  final bands = ValueNotifier<List<double>>(List.filled(bandCount, 0));

  Process? _proc;
  StreamSubscription? _sub;
  Timer? _timer;
  int _users = 0;
  int _lastRawAt = 0;
  final _rnd = Random();

  final List<double> _target = List.filled(bandCount, 0);
  final List<double> _cur = List.filled(bandCount, 0);
  final List<double> _fake = List.filled(bandCount, 0);

  // Sample-Puffer (Ring)
  final Float64List _buf = Float64List(_n);
  int _bufPos = 0;
  int _sinceFft = 0;
  final BytesBuilder _carry = BytesBuilder(copy: false);

  late final Float64List _window = Float64List.fromList(
      List.generate(_n, (i) => 0.5 - 0.5 * cos(2 * pi * i / (_n - 1))));
  late final List<(int, int)> _bandBins = _makeBands();

  List<(int, int)> _makeBands() {
    const fMin = 40.0, fMax = 9000.0;
    final out = <(int, int)>[];
    for (var b = 0; b < bandCount; b++) {
      final f0 = fMin * pow(fMax / fMin, b / bandCount);
      final f1 = fMin * pow(fMax / fMin, (b + 1) / bandCount);
      final i0 = max(1, (f0 * _n / _rate).floor());
      final i1 = max(i0 + 1, (f1 * _n / _rate).ceil());
      out.add((i0, min(i1, _n ~/ 2)));
    }
    return out;
  }

  bool _running = false;
  bool _listening = false;

  /// Läuft nur, wenn jemand die Welle zeigt UND das Fenster den Fokus hat –
  /// beim Zocken (Fenster im Hintergrund) weder Tonaufnahme noch Neuzeichnen.
  bool get _wanted => _users > 0 && UiClock.instance.foreground.value && !UiClock.instance.hidden.value;

  void _update() {
    if (_wanted && !_running) {
      _running = true;
      _start();
    } else if (!_wanted && _running) {
      _running = false;
      _stop();
    }
  }

  void acquire() {
    _users++;
    if (!_listening) {
      _listening = true;
      UiClock.instance.foreground.addListener(_update);
      UiClock.instance.hidden.addListener(_update);
    }
    _update();
  }

  void release() {
    _users = max(0, _users - 1);
    _update();
  }

  Future<void> _start() async {
    _timer = Timer.periodic(const Duration(milliseconds: 20), (_) => _tick());
    if (!Platform.isLinux || !AppSettings.instance.pcWaveReal.value) return;
    try {
      final p = await Process.start('parec', [
        '--device=@DEFAULT_MONITOR@',
        '--format=s16le',
        '--rate=$_rate',
        '--channels=1',
        '--raw',
        '--latency-msec=20',
      ]);
      if (!_running || _proc != null) {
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
    for (var i = 0; i < bandCount; i++) {
      _cur[i] = 0;
      _target[i] = 0;
    }
    bands.value = List.filled(bandCount, 0);
  }

  void _onData(List<int> chunk) {
    _carry.add(chunk);
    if (_carry.length < 2) return;
    var bytes = _carry.takeBytes();
    if (bytes.length.isOdd) {
      _carry.add(bytes.sublist(bytes.length - 1));
      bytes = bytes.sublist(0, bytes.length - 1);
    }
    final data = ByteData.sublistView(bytes);
    final count = bytes.length ~/ 2;
    for (var i = 0; i < count; i++) {
      _buf[_bufPos] = data.getInt16(i * 2, Endian.little) / 32768.0;
      _bufPos = (_bufPos + 1) % _n;
    }
    _sinceFft += count;
    if (_sinceFft >= _n ~/ 2) {
      _sinceFft = 0;
      _analyze();
    }
  }

  void _analyze() {
    final re = Float64List(_n);
    final im = Float64List(_n);
    for (var i = 0; i < _n; i++) {
      re[i] = _buf[(_bufPos + i) % _n] * _window[i];
    }
    _fft(re, im);
    const norm = _n / 4;
    for (var b = 0; b < bandCount; b++) {
      final (i0, i1) = _bandBins[b];
      var peak = 0.0;
      for (var k = i0; k < i1; k++) {
        final m = sqrt(re[k] * re[k] + im[k] * im[k]) / norm;
        if (m > peak) peak = m;
      }
      // -54 dB .. 0 dB -> 0..1, hohe Töne etwas anheben (haben weniger Energie)
      final db = 20 * log(peak + 1e-9) / ln10 + b * 0.55;
      _target[b] = ((db + 54) / 54).clamp(0.0, 1.0);
    }
    _lastRawAt = DateTime.now().millisecondsSinceEpoch;
  }

  /// In-place Radix-2-FFT
  static void _fft(Float64List re, Float64List im) {
    final n = re.length;
    for (var i = 1, j = 0; i < n; i++) {
      var bit = n >> 1;
      for (; (j & bit) != 0; bit >>= 1) {
        j ^= bit;
      }
      j ^= bit;
      if (i < j) {
        final tr = re[i];
        re[i] = re[j];
        re[j] = tr;
        final ti = im[i];
        im[i] = im[j];
        im[j] = ti;
      }
    }
    for (var len = 2; len <= n; len <<= 1) {
      final ang = -2 * pi / len;
      final wr = cos(ang), wi = sin(ang);
      for (var i = 0; i < n; i += len) {
        var cr = 1.0, ci = 0.0;
        for (var k = 0; k < len ~/ 2; k++) {
          final ar = re[i + k + len ~/ 2] * cr - im[i + k + len ~/ 2] * ci;
          final ai = re[i + k + len ~/ 2] * ci + im[i + k + len ~/ 2] * cr;
          re[i + k + len ~/ 2] = re[i + k] - ar;
          im[i + k + len ~/ 2] = im[i + k] - ai;
          re[i + k] += ar;
          im[i + k] += ai;
          final ncr = cr * wr - ci * wi;
          ci = cr * wi + ci * wr;
          cr = ncr;
        }
      }
    }
  }

  void _tick() {
    final playing = AudioPlayerService.instance.player.playing;
    final realFresh = _proc != null && DateTime.now().millisecondsSinceEpoch - _lastRawAt < 400;
    List<double> target;
    if (realFresh) {
      target = _target;
    } else if (playing) {
      // Ersatz: zufällige, zackige Ausschläge, tiefe Töne stärker
      for (var b = 0; b < bandCount; b++) {
        if (_rnd.nextDouble() < 0.35) {
          _fake[b] = (_rnd.nextDouble() * (1 - b / bandCount * 0.6)).clamp(0.0, 1.0);
        }
      }
      target = _fake;
    } else {
      target = List.filled(bandCount, 0);
    }
    final st = AppSettings.instance;
    final sens = st.pcWaveSens.value / 100.0;
    final (up, down) = switch (st.pcWaveSpeed.value) {
      0 => (0.25, 0.08),
      1 => (0.5, 0.18),
      3 => (1.0, 0.6),
      _ => (0.85, 0.35),
    };
    var changed = false;
    for (var b = 0; b < bandCount; b++) {
      final t = (target[b] * sens).clamp(0.0, 1.0);
      final old = _cur[b];
      _cur[b] += (t - _cur[b]) * (t > _cur[b] ? up : down);
      if (_cur[b] < 0.01) _cur[b] = 0;
      if (_cur[b] != old) changed = true;
    }
    // Pause / Stille: gerade Linie steht -> nicht 50x pro Sekunde neu zeichnen
    if (changed) bands.value = List.of(_cur);
  }
}
