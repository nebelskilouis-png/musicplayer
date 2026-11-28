import 'dart:async';

import 'package:flutter/foundation.dart';
import 'package:just_audio/just_audio.dart';

import 'audio_player_service.dart';
import 'settings_service.dart';

/// Kurze Song-Vorschau (wie beim Durchhören im Laden), ab dem typischen Höhepunkt.
/// Eigener Player – die normale Wiedergabe wird kurz pausiert und danach fortgesetzt.
class PreviewService {
  PreviewService._();
  static final PreviewService instance = PreviewService._();

  AudioPlayer? _p;
  AudioPlayer get _player => _p ??= AudioPlayer();

  /// Datei, die gerade vorgespielt wird (null = keine Vorschau)
  final ValueNotifier<String?> current = ValueNotifier(null);

  /// Fortschritt der Vorschau 0..1
  final ValueNotifier<double> progress = ValueNotifier(0);

  Timer? _tick;
  bool _resumeMain = false;
  int _token = 0;

  bool isPreviewing(String path) => current.value == path;

  Future<void> toggle(String path, {int durationMs = 0}) async {
    if (current.value == path) {
      await stop();
    } else {
      await start(path, durationMs: durationMs);
    }
  }

  /// Startpunkt: Anteil der Songlänge (Einstellung, Standard ≈ 1/3 = typischer erster Refrain).
  Duration _startFor(Duration total, Duration len) {
    final pct = AppSettings.instance.previewStartPct.value;
    if (total <= len + const Duration(seconds: 5)) return Duration.zero; // sehr kurzer Song
    var start = total * (pct / 100);
    final latest = total - len - const Duration(seconds: 2);
    if (start > latest) start = latest;
    if (start < Duration.zero) start = Duration.zero;
    return start;
  }

  Future<void> start(String path, {int durationMs = 0}) async {
    final token = ++_token;
    final main = AudioPlayerService.instance.player;
    if (current.value == null) {
      _resumeMain = main.playing;
      if (main.playing) await main.pause();
    }
    _tick?.cancel();
    current.value = path;
    progress.value = 0;
    final p = _player;
    try {
      await p.stop();
      final dur = await p.setFilePath(path) ?? Duration(milliseconds: durationMs);
      if (token != _token) return;
      final len = Duration(seconds: AppSettings.instance.previewSeconds.value);
      final from = _startFor(dur, len);
      await p.seek(from);
      await p.setVolume(0);
      p.play();
      // weich einblenden
      for (var i = 1; i <= 6; i++) {
        await Future.delayed(const Duration(milliseconds: 80));
        if (token != _token) return;
        await p.setVolume(i / 6);
      }
      final end = from + len;
      _tick = Timer.periodic(const Duration(milliseconds: 200), (_) {
        if (token != _token) return;
        final pos = p.position;
        progress.value = ((pos - from).inMilliseconds / len.inMilliseconds).clamp(0.0, 1.0);
        if (pos >= end || p.processingState == ProcessingState.completed) stop();
      });
    } catch (e) {
      debugPrint('Vorschau fehlgeschlagen: $e');
      if (token == _token) await stop();
    }
  }

  /// Normale Wiedergabe startet selbst -> Vorschau aus, ohne danach etwas fortzusetzen.
  void cancelForMainPlayback() {
    if (current.value == null) return;
    _resumeMain = false;
    stop();
  }

  /// Vorschau beenden, normale Wiedergabe wieder aufnehmen.
  Future<void> stop() async {
    final had = current.value != null;
    final token = ++_token;
    _tick?.cancel();
    _tick = null;
    final p = _p;
    if (p != null && p.playing) {
      // weich ausblenden
      for (var i = 5; i >= 0; i--) {
        await p.setVolume(i / 6);
        await Future.delayed(const Duration(milliseconds: 50));
      }
      await p.pause();
    }
    if (token != _token) return; // inzwischen neue Vorschau gestartet
    current.value = null;
    progress.value = 0;
    if (had && _resumeMain) {
      _resumeMain = false;
      AudioPlayerService.instance.player.play();
    }
  }
}
