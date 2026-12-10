import 'dart:async';
import 'dart:io';
import 'dart:math';

import 'package:flutter/material.dart';
import 'package:flutter/services.dart';
import 'package:just_audio/just_audio.dart';

import '../models/track.dart';
import '../services/audio_player_service.dart';
import '../services/cover_service.dart';
import '../services/lyrics_service.dart';
import '../services/settings_service.dart';
import '../theme.dart';
import 'common.dart';
import 'lyrics_view.dart';

/// Symbol für den Höhepunkt eines Songs (überall gleich)
const highlightIcon = Icons.bolt;

bool get _isDesktop => Platform.isLinux || Platform.isWindows || Platform.isMacOS;

/// Springt im aktuellen Song zum Höhepunkt (und spielt, falls pausiert).
Future<void> jumpToHighlight() async {
  final s = AudioPlayerService.instance;
  final at = AppSettings.instance.highlightOf(s.currentTrack?.id);
  if (at == null) return;
  HapticFeedback.lightImpact();
  await s.seekMusic(at);
  if (!s.player.playing) await s.togglePlay();
}

/// Knopf "Zum Höhepunkt". Hat der Song noch keinen, steht dort dezent
/// "Höhepunkt festlegen" und öffnet den Editor.
/// [compact]: kleine Variante für die PC-Leiste.
class HighlightJumpButton extends StatelessWidget {
  final bool compact;
  const HighlightJumpButton({super.key, this.compact = false});

  @override
  Widget build(BuildContext context) {
    final s = AudioPlayerService.instance;
    final st = AppSettings.instance;
    return ListenableBuilder(
      listenable: Listenable.merge([s.changes, s.mode, st.highlights]),
      builder: (context, _) {
        final track = s.currentTrack;
        if (!s.isMusicMode || track?.id == null) return const SizedBox.shrink();
        final at = st.highlightOf(track!.id);
        final has = at != null;
        final label = has
            ? (compact ? 'Höhepunkt' : 'Zum Höhepunkt  ·  ${formatDuration(at)}')
            : (compact ? 'Festlegen' : 'Höhepunkt festlegen');
        return Tooltip(
          message: has ? 'Zum Höhepunkt springen (${formatDuration(at)})' : 'Höhepunkt für diesen Song festlegen',
          child: Material(
            color: has ? AppColors.accent.withValues(alpha: compact ? 0.28 : 0.35) : Colors.transparent,
            shape: StadiumBorder(
                side: BorderSide(color: has ? AppColors.accentLight : Colors.white24, width: 1)),
            child: InkWell(
              customBorder: const StadiumBorder(),
              onTap: has ? jumpToHighlight : () => openHighlightEditor(context, track),
              child: Padding(
                padding: EdgeInsets.symmetric(horizontal: compact ? 10 : 16, vertical: compact ? 6 : 8),
                child: Row(
                  mainAxisSize: MainAxisSize.min,
                  children: [
                    Icon(highlightIcon,
                        size: compact ? 18 : 20, color: has ? AppColors.accentLight : Colors.white54),
                    const SizedBox(width: 4),
                    Text(label,
                        style: TextStyle(
                            fontSize: compact ? 12 : 14,
                            fontWeight: has ? FontWeight.w800 : FontWeight.w600,
                            color: has ? Colors.white : Colors.white60)),
                  ],
                ),
              ),
            ),
          ),
        );
      },
    );
  }
}

/// Menüeintrag "Höhepunkt festlegen / ändern"
class HighlightSheetItem extends StatelessWidget {
  final Track track;

  /// Kontext der Seite (das Menü selbst wird vorher geschlossen)
  final BuildContext pageContext;
  const HighlightSheetItem({super.key, required this.track, required this.pageContext});

  @override
  Widget build(BuildContext context) {
    final at = AppSettings.instance.highlightOf(track.id);
    return SheetItem(
      icon: highlightIcon,
      label: at == null ? 'Höhepunkt festlegen' : 'Höhepunkt ändern (jetzt ${formatDuration(at)})',
      onTap: () {
        Navigator.pop(context);
        openHighlightEditor(pageContext, track);
      },
    );
  }
}

/// Öffnet den eigenen Player zum Festlegen des Höhepunkts.
void openHighlightEditor(BuildContext context, Track track) {
  if (track.id == null) return;
  Navigator.of(context, rootNavigator: true).push(PageRouteBuilder(
    opaque: false,
    transitionDuration: const Duration(milliseconds: 260),
    reverseTransitionDuration: const Duration(milliseconds: 200),
    pageBuilder: (_, __, ___) {
      final screen = HighlightEditorScreen(track: track);
      if (_isDesktop) {
        return ColoredBox(
          color: Colors.black54,
          child: Center(
            child: ConstrainedBox(
              constraints: const BoxConstraints(maxWidth: 620),
              child: ClipRRect(borderRadius: BorderRadius.circular(12), child: screen),
            ),
          ),
        );
      }
      return SwipeDownToClose(child: screen);
    },
    transitionsBuilder: (_, anim, __, child) => SlideTransition(
      position: Tween(begin: const Offset(0, 1), end: Offset.zero)
          .animate(CurvedAnimation(parent: anim, curve: Curves.easeOutCubic)),
      child: child,
    ),
  ));
}

/// Eigener Player nur für den Höhepunkt: Fortschrittsbalken + Lyrics,
/// an die Stelle springen und "Hier festlegen" drücken.
class HighlightEditorScreen extends StatefulWidget {
  final Track track;
  const HighlightEditorScreen({super.key, required this.track});

  @override
  State<HighlightEditorScreen> createState() => _HighlightEditorScreenState();
}

class _HighlightEditorScreenState extends State<HighlightEditorScreen> {
  final _main = AudioPlayerService.instance;
  final _player = AudioPlayer();
  bool _resumeMain = false;
  Duration _duration = Duration.zero;
  Duration? _saved;
  double? _dragMs;
  Lyrics? _lyrics;
  bool _lyricsLoading = true;
  String? _error;

  Track get t => widget.track;

  @override
  void initState() {
    super.initState();
    _saved = AppSettings.instance.highlightOf(t.id);
    _duration = Duration(milliseconds: t.durationMs);
    _start();
    LyricsService.instance.getLyrics(t).then((l) {
      if (!mounted) return;
      setState(() {
        _lyrics = l;
        _lyricsLoading = false;
      });
    }).catchError((_) {
      if (mounted) setState(() => _lyricsLoading = false);
    });
  }

  Future<void> _start() async {
    // Haupt-Musik anhalten, solange hier gespielt wird
    final sameSong = _main.currentTrack?.id == t.id;
    final mainPos = sameSong ? _main.player.position : Duration.zero;
    _resumeMain = _main.player.playing;
    if (_resumeMain) await _main.player.pause();
    try {
      final d = await _player.setFilePath(t.filePath);
      if (d != null && mounted) setState(() => _duration = d);
      await _player.setVolume(_isDesktop ? _main.userVolume : 1.0);
      await _player.seek(_saved ?? mainPos);
      unawaited(_player.play());
    } catch (e) {
      if (mounted) setState(() => _error = 'Song kann nicht abgespielt werden');
    }
  }

  @override
  void dispose() {
    _player.dispose();
    if (_resumeMain) _main.player.play();
    super.dispose();
  }

  void _seek(Duration d) {
    final max = _duration > Duration.zero ? _duration : d;
    _player.seek(d < Duration.zero ? Duration.zero : (d > max ? max : d));
  }

  void _set() {
    final at = _player.position;
    HapticFeedback.mediumImpact();
    AppSettings.instance.setHighlight(t.id!, at);
    // Meldung über die App (bleibt nach dem Schließen sichtbar), dann Editor schließen
    final messenger = ScaffoldMessenger.maybeOf(context);
    Navigator.pop(context);
    messenger?.showSnackBar(SnackBar(
      duration: const Duration(seconds: 2),
      content: Text('Höhepunkt bei ${formatDuration(at)} festgelegt'),
    ));
  }

  void _remove() {
    AppSettings.instance.setHighlight(t.id!, null);
    setState(() => _saved = null);
    ScaffoldMessenger.of(context)
        .showSnackBar(const SnackBar(duration: Duration(seconds: 2), content: Text('Höhepunkt entfernt')));
  }

  @override
  Widget build(BuildContext context) {
    final cover = CoverService.instance.pathFor(t) ?? t.coverPath;
    return Scaffold(
      backgroundColor: const Color(0xFF14204A),
      body: SafeArea(
        child: Column(
          children: [
            // Kopf
            Padding(
              padding: const EdgeInsets.fromLTRB(4, 4, 12, 0),
              child: Row(
                children: [
                  IconButton(
                    tooltip: 'Schließen',
                    icon: Icon(_isDesktop ? Icons.close : Icons.keyboard_arrow_down, size: 30),
                    onPressed: () => Navigator.pop(context),
                  ),
                  CoverArt(path: cover, size: 44, radius: 6),
                  const SizedBox(width: 12),
                  Expanded(
                    child: Column(
                      crossAxisAlignment: CrossAxisAlignment.start,
                      children: [
                        const Text('HÖHEPUNKT FESTLEGEN',
                            style: TextStyle(fontSize: 10, color: Colors.white70, letterSpacing: 1.3)),
                        Text(t.title,
                            maxLines: 1,
                            overflow: TextOverflow.ellipsis,
                            style: const TextStyle(fontSize: 16, fontWeight: FontWeight.w800)),
                        Text(t.artist,
                            maxLines: 1,
                            overflow: TextOverflow.ellipsis,
                            style: const TextStyle(fontSize: 13, color: Colors.white70)),
                      ],
                    ),
                  ),
                ],
              ),
            ),
            // Lyrics
            Expanded(child: _lyricsArea()),
            if (_error != null)
              Padding(
                padding: const EdgeInsets.all(8),
                child: Text(_error!, style: const TextStyle(color: Colors.orangeAccent)),
              ),
            _progress(),
            _controls(),
            _actions(),
            const SizedBox(height: 12),
          ],
        ),
      ),
    );
  }

  Widget _lyricsArea() {
    if (_lyricsLoading) return const Center(child: CircularProgressIndicator(color: Colors.white));
    final l = _lyrics;
    if (l == null) {
      return const Center(
        child: Padding(
          padding: EdgeInsets.all(24),
          child: Text('Keine Lyrics gefunden – such die Stelle einfach mit dem Balken.',
              textAlign: TextAlign.center, style: TextStyle(color: Colors.white60)),
        ),
      );
    }
    return ShaderMask(
      shaderCallback: (r) => const LinearGradient(
        begin: Alignment.topCenter,
        end: Alignment.bottomCenter,
        colors: [Colors.transparent, Colors.white, Colors.white, Colors.transparent],
        stops: [0, 0.08, 0.88, 1],
      ).createShader(r),
      blendMode: BlendMode.dstIn,
      child: LyricsView(
        lyrics: l,
        fontSize: 22,
        interactive: true,
        alignment: 0.4,
        padding: const EdgeInsets.fromLTRB(24, 24, 24, 80),
        positionStream: _player.positionStream,
        position: () => _player.position,
        onSeek: _seek,
      ),
    );
  }

  Widget _progress() {
    return StreamBuilder<Duration>(
      stream: _player.positionStream,
      builder: (context, snap) {
        final maxMs = max(_duration.inMilliseconds.toDouble(), 1.0);
        final posMs = (_dragMs ?? (snap.data ?? Duration.zero).inMilliseconds.toDouble()).clamp(0.0, maxMs);
        final saved = _saved;
        return Padding(
          padding: const EdgeInsets.symmetric(horizontal: 20),
          child: Column(
            children: [
              LayoutBuilder(builder: (context, box) {
                // Slider hat links/rechts je 14 px Rand (Overlay)
                const inset = 14.0;
                final x = saved == null
                    ? null
                    : inset + (box.maxWidth - 2 * inset) * (saved.inMilliseconds / maxMs).clamp(0.0, 1.0);
                return Stack(
                  clipBehavior: Clip.none,
                  children: [
                    SliderTheme(
                      data: SliderTheme.of(context).copyWith(
                        trackHeight: 4,
                        thumbShape: const RoundSliderThumbShape(enabledThumbRadius: 7),
                        overlayShape: const RoundSliderOverlayShape(overlayRadius: 14),
                        activeTrackColor: Colors.white,
                        inactiveTrackColor: Colors.white24,
                        thumbColor: Colors.white,
                      ),
                      child: Slider(
                        value: posMs.toDouble(),
                        max: maxMs,
                        onChanged: (v) => setState(() => _dragMs = v),
                        onChangeEnd: (v) {
                          _seek(Duration(milliseconds: v.round()));
                          setState(() => _dragMs = null);
                        },
                      ),
                    ),
                    // Markierung: gespeicherter Höhepunkt
                    if (x != null)
                      Positioned(
                        left: x - 9,
                        top: -6,
                        child: const IgnorePointer(
                          child: Icon(highlightIcon, size: 18, color: AppColors.accentLight),
                        ),
                      ),
                  ],
                );
              }),
              Padding(
                padding: const EdgeInsets.symmetric(horizontal: 8),
                child: Row(
                  mainAxisAlignment: MainAxisAlignment.spaceBetween,
                  children: [
                    Text(formatDuration(Duration(milliseconds: posMs.round())),
                        style: const TextStyle(color: Colors.white70, fontSize: 12)),
                    Text(formatDuration(_duration), style: const TextStyle(color: Colors.white70, fontSize: 12)),
                  ],
                ),
              ),
            ],
          ),
        );
      },
    );
  }

  Widget _controls() {
    Widget skip(IconData icon, String tip, int sec) => IconButton(
          tooltip: tip,
          iconSize: 32,
          icon: Icon(icon),
          onPressed: () => _seek(_player.position + Duration(seconds: sec)),
        );
    return Row(
      mainAxisAlignment: MainAxisAlignment.center,
      children: [
        skip(Icons.replay_5, '5 Sekunden zurück', -5),
        const SizedBox(width: 16),
        StreamBuilder<bool>(
          stream: _player.playingStream,
          builder: (context, snap) {
            final playing = snap.data ?? false;
            return Material(
              color: Colors.white,
              shape: const CircleBorder(),
              child: InkWell(
                customBorder: const CircleBorder(),
                onTap: () => playing ? _player.pause() : _player.play(),
                child: SizedBox(
                  width: 60,
                  height: 60,
                  child: Icon(playing ? Icons.pause : Icons.play_arrow, size: 36, color: Colors.black),
                ),
              ),
            );
          },
        ),
        const SizedBox(width: 16),
        skip(Icons.forward_5, '5 Sekunden vor', 5),
      ],
    );
  }

  Widget _actions() {
    final saved = _saved;
    return Padding(
      padding: const EdgeInsets.fromLTRB(20, 12, 20, 0),
      child: Column(
        children: [
          SizedBox(
            width: double.infinity,
            child: FilledButton.icon(
              style: FilledButton.styleFrom(
                backgroundColor: AppColors.accent,
                foregroundColor: Colors.white,
                padding: const EdgeInsets.symmetric(vertical: 14),
              ),
              onPressed: _error == null ? _set : null,
              icon: const Icon(highlightIcon),
              label: Text(saved == null ? 'Hier festlegen' : 'Hier neu festlegen',
                  style: const TextStyle(fontSize: 16, fontWeight: FontWeight.w800)),
            ),
          ),
          const SizedBox(height: 6),
          Row(
            children: [
              Expanded(
                child: Text(
                  saved == null ? 'Noch kein Höhepunkt' : 'Gespeichert: ${formatDuration(saved)}',
                  style: const TextStyle(color: Colors.white70, fontSize: 13),
                ),
              ),
              if (saved != null) ...[
                TextButton(onPressed: () => _seek(saved), child: const Text('Anhören')),
                TextButton(
                  onPressed: _remove,
                  child: const Text('Entfernen', style: TextStyle(color: Colors.redAccent)),
                ),
              ],
            ],
          ),
        ],
      ),
    );
  }
}
