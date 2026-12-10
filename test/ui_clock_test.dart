// PC-Ruckeln beim Zocken: die Oberfläche darf nicht bei jedem Positionsschritt von mpv neu zeichnen.
// Läuft am PC: flutter test test/ui_clock_test.dart
import 'dart:async';

import 'package:flutter/widgets.dart';
import 'package:flutter_test/flutter_test.dart';
import 'package:just_audio/just_audio.dart';
// ignore: depend_on_referenced_packages
import 'package:just_audio_platform_interface/just_audio_platform_interface.dart';
import 'package:musicplayer/services/ui_clock.dart';

/// Player-Backend wie mpv: meldet die Position sehr oft.
class _FakeMpv extends AudioPlayerPlatform {
  _FakeMpv(super.id);
  final events = StreamController<PlaybackEventMessage>.broadcast();
  Timer? _spam;
  var pos = Duration.zero;

  void _event() => events.add(PlaybackEventMessage(
        processingState: ProcessingStateMessage.ready,
        updateTime: DateTime.now(),
        updatePosition: pos,
        bufferedPosition: pos,
        duration: const Duration(minutes: 3),
        icyMetadata: null,
        currentIndex: 0,
        androidAudioSessionId: null,
      ));

  @override
  Stream<PlaybackEventMessage> get playbackEventMessageStream => events.stream;
  @override
  Stream<PlayerDataMessage> get playerDataMessageStream => const Stream.empty();
  @override
  Future<LoadResponse> load(LoadRequest r) async {
    _event();
    return LoadResponse(duration: const Duration(minutes: 3));
  }

  @override
  Future<PlayResponse> play(PlayRequest r) async {
    // 100 Positionsmeldungen pro Sekunde
    _spam = Timer.periodic(const Duration(milliseconds: 10), (_) {
      pos += const Duration(milliseconds: 10);
      _event();
    });
    return PlayResponse();
  }

  @override
  Future<PauseResponse> pause(PauseRequest r) async {
    _spam?.cancel();
    return PauseResponse();
  }

  @override
  Future<SetVolumeResponse> setVolume(SetVolumeRequest r) async => SetVolumeResponse();
  @override
  Future<SetSpeedResponse> setSpeed(SetSpeedRequest r) async => SetSpeedResponse();
  @override
  Future<SetPitchResponse> setPitch(SetPitchRequest r) async => SetPitchResponse();
  @override
  Future<SetSkipSilenceResponse> setSkipSilence(SetSkipSilenceRequest r) async => SetSkipSilenceResponse();
  @override
  Future<SetLoopModeResponse> setLoopMode(SetLoopModeRequest r) async => SetLoopModeResponse();
  @override
  Future<SetShuffleModeResponse> setShuffleMode(SetShuffleModeRequest r) async => SetShuffleModeResponse();
  @override
  Future<SetShuffleOrderResponse> setShuffleOrder(SetShuffleOrderRequest r) async => SetShuffleOrderResponse();
  @override
  Future<SeekResponse> seek(SeekRequest r) async {
    pos = r.position ?? Duration.zero;
    _event();
    return SeekResponse();
  }

  @override
  Future<DisposeResponse> dispose(DisposeRequest r) async {
    _spam?.cancel();
    return DisposeResponse();
  }

  @override
  Future<ConcatenatingInsertAllResponse> concatenatingInsertAll(ConcatenatingInsertAllRequest r) async =>
      ConcatenatingInsertAllResponse();
}

class _FakePlatform extends JustAudioPlatform {
  @override
  Future<AudioPlayerPlatform> init(InitRequest r) async => _FakeMpv(r.id);
  @override
  Future<DisposePlayerResponse> disposePlayer(DisposePlayerRequest r) async => DisposePlayerResponse();
  @override
  Future<DisposeAllPlayersResponse> disposeAllPlayers(DisposeAllPlayersRequest r) async =>
      DisposeAllPlayersResponse();
}

Future<(int, int)> _count(AudioPlayer p, Duration d) async {
  var ui = 0, raw = 0;
  final a = UiClock.instance.positionOf(p).listen((_) => ui++);
  final b = p.positionStream.listen((_) => raw++);
  await Future<void>.delayed(d);
  await a.cancel();
  await b.cancel();
  return (ui, raw);
}

void main() {
  TestWidgetsFlutterBinding.ensureInitialized();
  JustAudioPlatform.instance = _FakePlatform();

  test('Positions-Takt gedrosselt: Fokus 4/s, im Hintergrund 1/s, minimiert 0', () async {
    UiClock.instance.start();
    final p = AudioPlayer();
    await p.setAudioSource(AudioSource.uri(Uri.parse('file:///x.mp3')));
    unawaited(p.play());
    await Future<void>.delayed(const Duration(milliseconds: 100));

    UiClock.instance.didChangeAppLifecycleState(AppLifecycleState.resumed);
    final (fg, raw) = await _count(p, const Duration(seconds: 2));
    // ignore: avoid_print
    print('Fokus: $fg Neuzeichnungen in 2 s (just_audio direkt: $raw)');
    expect(raw, greaterThan(100), reason: 'Backend spammt wie mpv');
    expect(fg, inInclusiveRange(7, 10));

    UiClock.instance.didChangeAppLifecycleState(AppLifecycleState.inactive); // Spiel hat den Fokus
    final (bg, _) = await _count(p, const Duration(seconds: 3));
    // ignore: avoid_print
    print('Hintergrund: $bg in 3 s');
    expect(bg, inInclusiveRange(3, 5), reason: "Startwert + 3 Takte (+1 beim Fokuswechsel)");

    UiClock.instance.didChangeAppLifecycleState(AppLifecycleState.hidden); // minimiert
    final (hid, _) = await _count(p, const Duration(seconds: 2));
    expect(hid, lessThanOrEqualTo(1), reason: 'nur der Startwert für den neuen Zuhörer');

    // Spulen kommt auch im Hintergrund sofort an
    UiClock.instance.didChangeAppLifecycleState(AppLifecycleState.inactive);
    final got = <Duration>[];
    final sub = UiClock.instance.positionOf(p).listen(got.add);
    await Future<void>.delayed(const Duration(milliseconds: 50));
    got.clear();
    await p.seek(const Duration(seconds: 90));
    await Future<void>.delayed(const Duration(milliseconds: 50));
    expect(got.any((d) => d >= const Duration(seconds: 90)), isTrue);
    await sub.cancel();

    // Pause: kein Takt mehr
    UiClock.instance.didChangeAppLifecycleState(AppLifecycleState.resumed);
    await p.pause();
    final (paused, _) = await _count(p, const Duration(seconds: 1));
    expect(paused, lessThanOrEqualTo(1));
    await p.dispose();
  });
}
