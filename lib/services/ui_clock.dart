import 'dart:async';
import 'dart:io';

import 'package:flutter/widgets.dart';
import 'package:just_audio/just_audio.dart';

/// Gedrosselte Positions-Takte für die Oberfläche (PC).
///
/// `player.positionStream` feuert bei JEDEM Positionsschritt von mpv (viele pro Sekunde) – jedes Mal zeichnet
/// Flutter das Fenster neu auf der Grafikkarte. Das lässt Spiele nebenher ruckeln.
/// Hier: im Vordergrund 4x pro Sekunde, ohne Fokus (z. B. beim Zocken) 1x pro Sekunde,
/// minimiert/verdeckt gar nicht. Spulen/Play/Pause kommen sofort.
class UiClock with WidgetsBindingObserver {
  UiClock._();
  static final UiClock instance = UiClock._();

  /// Fenster hat den Fokus (resumed).
  final foreground = ValueNotifier<bool>(true);

  /// Fenster ist minimiert / unsichtbar.
  final hidden = ValueNotifier<bool>(false);

  bool _started = false;
  final _streams = Expando<Stream<Duration>>();

  void start() {
    if (_started) return;
    _started = true;
    WidgetsBinding.instance.addObserver(this);
  }

  @override
  void didChangeAppLifecycleState(AppLifecycleState state) {
    foreground.value = state == AppLifecycleState.resumed;
    hidden.value = state == AppLifecycleState.hidden || state == AppLifecycleState.paused;
  }

  Duration get _period => hidden.value
      ? Duration.zero
      : foreground.value
          ? const Duration(milliseconds: 250)
          : const Duration(seconds: 1);

  /// Positions-Stream für die Oberfläche. Auf dem Handy unverändert der von just_audio.
  Stream<Duration> positionOf(AudioPlayer p) {
    if (!Platform.isLinux) return p.positionStream;
    return _streams[p] ??= _withCurrent(p, _make(p));
  }

  /// Jeder neue Zuhörer bekommt sofort die aktuelle Position (auch bei Pause).
  Stream<Duration> _withCurrent(AudioPlayer p, Stream<Duration> base) => Stream<Duration>.multi((m) {
        m.add(p.position);
        final sub = base.listen(m.addSync, onError: m.addErrorSync, onDone: m.closeSync);
        m.onCancel = sub.cancel;
      }, isBroadcast: true);

  Stream<Duration> _make(AudioPlayer p) {
    late StreamController<Duration> c;
    Timer? timer;
    final subs = <StreamSubscription>[];

    void emit() {
      if (!c.isClosed) c.add(p.position);
    }

    void restart() {
      timer?.cancel();
      timer = null;
      final per = _period;
      if (per > Duration.zero && p.playing) timer = Timer.periodic(per, (_) => emit());
    }

    void onLifecycle() {
      restart();
      if (!hidden.value) emit(); // beim Zurückkommen sofort aktuell
    }

    c = StreamController<Duration>.broadcast(
      onListen: () {
        subs
          ..add(p.playingStream.skip(1).listen((_) {
            restart();
            emit();
          }))
          ..add(p.positionDiscontinuityStream.listen((_) => emit()))
          ..add(p.durationStream.skip(1).listen((_) => emit())); // skip: Startwert kommt schon über _withCurrent
        foreground.addListener(onLifecycle);
        hidden.addListener(onLifecycle);
        restart();
      },
      onCancel: () {
        timer?.cancel();
        timer = null;
        for (final s in subs) {
          s.cancel();
        }
        subs.clear();
        foreground.removeListener(onLifecycle);
        hidden.removeListener(onLifecycle);
      },
    );
    return c.stream;
  }
}
