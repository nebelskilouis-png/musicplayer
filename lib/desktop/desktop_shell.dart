import 'package:flutter/gestures.dart';
import 'package:flutter/material.dart';
import 'package:flutter/services.dart';
import 'package:just_audio/just_audio.dart';

import '../database/database_helper.dart';
import '../screens/audiobooks_screen.dart';
import '../screens/library_screen.dart';
import '../screens/player_screen.dart';
import '../screens/playlist_screen.dart';
import '../screens/search_screen.dart';
import '../screens/settings_screen.dart';
import '../services/audio_player_service.dart';
import '../services/audiobook_service.dart';
import '../services/cover_service.dart';
import '../services/music_scanner.dart';
import '../services/settings_service.dart';
import '../theme.dart';
import '../widgets/common.dart';
import '../widgets/loop_banner.dart';

/// PC-Oberfläche (Linux): Seitenleiste links, Inhalt rechts, Player-Leiste unten.
/// Für Maus + Tastatur gemacht, Tastenkürzel wie bei Spotify.
class DesktopShell extends StatefulWidget {
  const DesktopShell({super.key});

  @override
  State<DesktopShell> createState() => _DesktopShellState();
}

class _DesktopShellState extends State<DesktopShell> {
  int _tab = 0;
  final _navKeys = [GlobalKey<NavigatorState>(), GlobalKey<NavigatorState>(), GlobalKey<NavigatorState>()];

  @override
  void initState() {
    super.initState();
    HardwareKeyboard.instance.addHandler(_onKey);
  }

  @override
  void dispose() {
    HardwareKeyboard.instance.removeHandler(_onKey);
    super.dispose();
  }

  void _selectTab(int i) {
    if (i == _tab) {
      _navKeys[i].currentState?.popUntil((r) => r.isFirst);
    } else {
      setState(() => _tab = i);
    }
  }

  void _openPlaylist(Map<String, dynamic> pl) {
    setState(() => _tab = 0);
    final nav = _navKeys[0].currentState;
    if (nav == null) return;
    nav.popUntil((r) => r.isFirst);
    nav.push(MaterialPageRoute(
      builder: (_) => PlaylistScreen(playlistId: pl['id'] as int, playlistName: pl['name'] as String),
    ));
  }

  void _openSettings() {
    _navKeys[_tab].currentState?.push(MaterialPageRoute(builder: (_) => const SettingsScreen()));
  }

  Widget _tabNavigator(int i, Widget root) => Navigator(
        key: _navKeys[i],
        onGenerateRoute: (settings) => MaterialPageRoute(builder: (_) => root),
      );

  // ---------- Tastenkürzel ----------

  bool get _typing {
    final ctx = FocusManager.instance.primaryFocus?.context;
    if (ctx == null) return false;
    return ctx.widget is EditableText || ctx.findAncestorWidgetOfExactType<EditableText>() != null;
  }

  bool _onKey(KeyEvent e) {
    if (e is! KeyDownEvent && e is! KeyRepeatEvent) return false;
    if (!mounted) return false;
    final hk = HardwareKeyboard.instance;
    final ctrl = hk.isControlPressed;
    final shift = hk.isShiftPressed;
    final k = e.logicalKey;
    final t = Transport.instance;

    // Escape: Vollbild-Player / Unterseite schließen
    if (k == LogicalKeyboardKey.escape && e is KeyDownEvent) {
      final root = Navigator.of(context, rootNavigator: true);
      if (root.canPop()) {
        root.maybePop();
        return true;
      }
      final nav = _navKeys[_tab].currentState;
      if (nav != null && nav.canPop()) {
        nav.maybePop();
        return true;
      }
      return false;
    }

    if (ctrl && k == LogicalKeyboardKey.keyF && e is KeyDownEvent) {
      setState(() => _tab = 2);
      return true;
    }
    if (_typing) return false; // beim Tippen (Suche) nicht stören

    if (k == LogicalKeyboardKey.space && e is KeyDownEvent) {
      t.toggle();
      return true;
    }
    if (ctrl && k == LogicalKeyboardKey.arrowRight) {
      t.next();
      return true;
    }
    if (ctrl && k == LogicalKeyboardKey.arrowLeft) {
      t.previous();
      return true;
    }
    if (shift && k == LogicalKeyboardKey.arrowRight) {
      t.seekBy(const Duration(seconds: 10));
      return true;
    }
    if (shift && k == LogicalKeyboardKey.arrowLeft) {
      t.seekBy(const Duration(seconds: -10));
      return true;
    }
    if (ctrl && k == LogicalKeyboardKey.arrowUp) {
      t.setVolume(t.volume.value + 0.05);
      return true;
    }
    if (ctrl && k == LogicalKeyboardKey.arrowDown) {
      t.setVolume(t.volume.value - 0.05);
      return true;
    }
    if (e is! KeyDownEvent) return false;
    if (ctrl && k == LogicalKeyboardKey.keyS) {
      AudioPlayerService.instance.toggleShuffle();
      return true;
    }
    if (ctrl && k == LogicalKeyboardKey.keyR) {
      AudioPlayerService.instance.cycleLoopMode();
      return true;
    }
    if (ctrl && k == LogicalKeyboardKey.keyL) {
      t.toggleFavorite();
      return true;
    }
    if (k == LogicalKeyboardKey.keyM) {
      t.toggleMute();
      return true;
    }
    if (ctrl && k == LogicalKeyboardKey.keyP) {
      openPlayer(context);
      return true;
    }
    return false;
  }

  @override
  Widget build(BuildContext context) {
    return Scaffold(
      backgroundColor: Colors.black,
      body: Column(
        children: [
          Expanded(
            child: Padding(
              padding: const EdgeInsets.fromLTRB(8, 8, 8, 0),
              child: Row(
                crossAxisAlignment: CrossAxisAlignment.stretch,
                children: [
                  SizedBox(
                    width: 260,
                    child: _Sidebar(
                      tab: _tab,
                      onTab: _selectTab,
                      onPlaylist: _openPlaylist,
                      onSettings: _openSettings,
                    ),
                  ),
                  const SizedBox(width: 8),
                  Expanded(
                    child: ClipRRect(
                      borderRadius: BorderRadius.circular(10),
                      child: IndexedStack(
                        index: _tab,
                        children: [
                          _tabNavigator(0, const LibraryScreen()),
                          _tabNavigator(1, const AudiobooksScreen()),
                          _tabNavigator(2, const SearchScreen()),
                        ],
                      ),
                    ),
                  ),
                ],
              ),
            ),
          ),
          const LoopBanner(),
          const DesktopPlayerBar(),
        ],
      ),
    );
  }
}

// ---------------------------------------------------------------------------

class _Sidebar extends StatefulWidget {
  final int tab;
  final ValueChanged<int> onTab;
  final ValueChanged<Map<String, dynamic>> onPlaylist;
  final VoidCallback onSettings;

  const _Sidebar({required this.tab, required this.onTab, required this.onPlaylist, required this.onSettings});

  @override
  State<_Sidebar> createState() => _SidebarState();
}

class _SidebarState extends State<_Sidebar> {
  List<Map<String, dynamic>> _playlists = [];

  @override
  void initState() {
    super.initState();
    _load();
    MusicScanner.libraryChanged.addListener(_load);
    AudioPlayerService.instance.changes.addListener(_onPlayer);
  }

  @override
  void dispose() {
    MusicScanner.libraryChanged.removeListener(_load);
    AudioPlayerService.instance.changes.removeListener(_onPlayer);
    super.dispose();
  }

  void _onPlayer() {
    if (mounted) setState(() {});
  }

  Future<void> _load() async {
    final pls = await DatabaseHelper.instance.getPlaylists();
    if (mounted) setState(() => _playlists = pls);
  }

  Widget _nav(int i, IconData icon, IconData active, String label) {
    final sel = widget.tab == i;
    return ListTile(
      dense: true,
      leading: Icon(sel ? active : icon, color: sel ? Colors.white : AppColors.textSecondary),
      title: Text(label,
          style: TextStyle(
              fontSize: 15,
              fontWeight: FontWeight.w700,
              color: sel ? Colors.white : AppColors.textSecondary)),
      onTap: () => widget.onTab(i),
    );
  }

  @override
  Widget build(BuildContext context) {
    final playing = AudioPlayerService.instance.currentPlaylistId;
    return Column(
      crossAxisAlignment: CrossAxisAlignment.stretch,
      children: [
        Container(
          decoration: BoxDecoration(color: AppColors.surface, borderRadius: BorderRadius.circular(10)),
          padding: const EdgeInsets.symmetric(vertical: 8),
          child: Column(
            crossAxisAlignment: CrossAxisAlignment.stretch,
            children: [
              const Padding(
                padding: EdgeInsets.fromLTRB(18, 6, 18, 10),
                child: Row(
                  children: [
                    Icon(Icons.graphic_eq, color: AppColors.accentLight),
                    SizedBox(width: 8),
                    Text('Kobalt', style: TextStyle(fontSize: 20, fontWeight: FontWeight.w900)),
                  ],
                ),
              ),
              _nav(0, Icons.library_music_outlined, Icons.library_music, 'Musik'),
              _nav(1, Icons.headphones_outlined, Icons.headphones, 'Hörbücher'),
              _nav(2, Icons.search, Icons.search, 'Suchen'),
              ListTile(
                dense: true,
                leading: const Icon(Icons.settings_outlined, color: AppColors.textSecondary),
                title: const Text('Einstellungen',
                    style: TextStyle(fontSize: 15, fontWeight: FontWeight.w700, color: AppColors.textSecondary)),
                onTap: widget.onSettings,
              ),
            ],
          ),
        ),
        const SizedBox(height: 8),
        Expanded(
          child: Container(
            decoration: BoxDecoration(color: AppColors.surface, borderRadius: BorderRadius.circular(10)),
            child: Column(
              crossAxisAlignment: CrossAxisAlignment.stretch,
              children: [
                const Padding(
                  padding: EdgeInsets.fromLTRB(18, 14, 18, 6),
                  child: Text('Playlists',
                      style: TextStyle(fontSize: 15, fontWeight: FontWeight.w700, color: AppColors.textSecondary)),
                ),
                Expanded(
                  child: Scrollbar(
                    child: ListView.builder(
                      padding: const EdgeInsets.only(bottom: 8),
                      itemCount: _playlists.length,
                      itemBuilder: (context, i) {
                        final p = _playlists[i];
                        final isPlaying = p['id'] == playing;
                        return ListTile(
                          dense: true,
                          leading: CoverArt(path: p['cover_path'] as String?, size: 40),
                          title: Text(p['name'] as String,
                              maxLines: 1,
                              overflow: TextOverflow.ellipsis,
                              style: TextStyle(
                                  fontSize: 14,
                                  fontWeight: FontWeight.w600,
                                  color: isPlaying ? AppColors.accentLight : Colors.white)),
                          subtitle: Text('${p['track_count'] ?? 0} Songs',
                              style: const TextStyle(fontSize: 12, color: AppColors.textSecondary)),
                          trailing: isPlaying
                              ? const Icon(Icons.volume_up, size: 16, color: AppColors.accentLight)
                              : null,
                          onTap: () => widget.onPlaylist(p),
                        );
                      },
                    ),
                  ),
                ),
              ],
            ),
          ),
        ),
      ],
    );
  }
}

// ---------------------------------------------------------------------------

/// Steuert Musik oder Hörbuch – je nachdem, was gerade aktiv ist.
class Transport {
  Transport._() {
    final v = AppSettings.instance.desktopVolumePct.value / 100.0;
    volume.value = v.clamp(0.0, 1.0);
    AudioPlayerService.instance.userVolume = volume.value;
    AudioPlayerService.instance.player.setVolume(volume.value);
  }
  static final Transport instance = Transport._();

  final volume = ValueNotifier<double>(1.0);
  double _beforeMute = 1.0;

  AudioPlayerService get s => AudioPlayerService.instance;
  AudiobookService get a => AudiobookService.instance;
  bool get isBook => s.mode.value == PlayMode.book && a.current != null;

  Future<void> toggle() async {
    if (s.player.playing) {
      await s.player.pause();
    } else if (isBook) {
      await a.togglePlay();
    } else {
      await s.togglePlay();
    }
  }

  Future<void> next() => isBook ? a.skipForward() : s.next();
  Future<void> previous() => isBook ? a.skipBack() : s.previous();

  Future<void> seekBy(Duration d) async {
    if (isBook) {
      await a.skip(d);
      return;
    }
    var t = s.musicPosition + d;
    if (t < Duration.zero) t = Duration.zero;
    await s.seekMusic(t);
  }

  void setVolume(double v) {
    v = v.clamp(0.0, 1.0);
    volume.value = v;
    s.userVolume = v;
    s.player.setVolume(v);
    AppSettings.instance.setInt(AppSettings.instance.desktopVolumePct, (v * 100).round());
  }

  void toggleMute() {
    if (volume.value > 0) {
      _beforeMute = volume.value;
      setVolume(0);
    } else {
      setVolume(_beforeMute <= 0 ? 0.7 : _beforeMute);
    }
  }

  void toggleFavorite() {
    final id = s.currentTrack?.id;
    if (id != null && !isBook) AppSettings.instance.toggleFavorite(id);
  }
}

String _fmt(Duration d) {
  final h = d.inHours;
  final m = d.inMinutes.remainder(60);
  final sec = d.inSeconds.remainder(60).toString().padLeft(2, '0');
  return h > 0 ? '$h:${m.toString().padLeft(2, '0')}:$sec' : '$m:$sec';
}

/// Player-Leiste unten (wie Spotify am PC).
class DesktopPlayerBar extends StatefulWidget {
  const DesktopPlayerBar({super.key});

  @override
  State<DesktopPlayerBar> createState() => _DesktopPlayerBarState();
}

class _DesktopPlayerBarState extends State<DesktopPlayerBar> {
  double? _drag; // Position beim Ziehen (ms)

  Transport get t => Transport.instance;
  AudioPlayerService get s => AudioPlayerService.instance;

  @override
  Widget build(BuildContext context) {
    return ListenableBuilder(
      listenable: Listenable.merge([
        s.changes,
        s.mode,
        s.shuffle,
        s.loopMode,
        AudiobookService.instance.changes,
        AppSettings.instance.favoriteIds,
        CoverService.instance.version,
      ]),
      builder: (context, _) {
        final book = t.isBook;
        final track = s.currentTrack;
        final b = AudiobookService.instance.current;
        final title = book ? (AudiobookService.instance.currentFile?.name ?? b?.title ?? '') : (track?.title ?? '');
        final sub = book ? (b?.title ?? '') : (track?.artist ?? '');
        final cover = book ? b?.coverPath : (track == null ? null : (CoverService.instance.pathFor(track) ?? s.currentCoverPath));
        final hasSomething = book ? b != null : track != null;
        final fav = !book && AppSettings.instance.isFavorite(track?.id);

        return Container(
          height: 92,
          color: Colors.black,
          padding: const EdgeInsets.symmetric(horizontal: 16),
          child: Row(
            children: [
              // ---- links: Song ----
              Expanded(
                flex: 3,
                child: !hasSomething
                    ? const SizedBox.shrink()
                    : Row(
                        children: [
                          MouseRegion(
                            cursor: SystemMouseCursors.click,
                            child: GestureDetector(
                              onTap: () => openPlayer(context),
                              child: CoverArt(path: cover, size: 60),
                            ),
                          ),
                          const SizedBox(width: 14),
                          Flexible(
                            child: InkWell(
                              onTap: () => openPlayer(context),
                              child: Column(
                                mainAxisSize: MainAxisSize.min,
                                crossAxisAlignment: CrossAxisAlignment.start,
                                children: [
                                  Text(title,
                                      maxLines: 1,
                                      overflow: TextOverflow.ellipsis,
                                      style: const TextStyle(fontSize: 15, fontWeight: FontWeight.w700)),
                                  const SizedBox(height: 2),
                                  Text(sub,
                                      maxLines: 1,
                                      overflow: TextOverflow.ellipsis,
                                      style: const TextStyle(fontSize: 13, color: AppColors.textSecondary)),
                                ],
                              ),
                            ),
                          ),
                          if (!book)
                            IconButton(
                              tooltip: fav ? 'Kein Lieblingssong mehr (Strg+L)' : 'Als Lieblingssong (Strg+L)',
                              icon: Icon(fav ? Icons.favorite : Icons.favorite_border,
                                  size: 20, color: fav ? AppColors.accentLight : AppColors.textSecondary),
                              onPressed: t.toggleFavorite,
                            ),
                        ],
                      ),
              ),
              // ---- Mitte: Steuerung + Fortschritt ----
              Expanded(
                flex: 4,
                child: Column(
                  mainAxisAlignment: MainAxisAlignment.center,
                  children: [
                    Row(
                      mainAxisAlignment: MainAxisAlignment.center,
                      children: [
                        if (!book)
                          IconButton(
                            tooltip: 'Zufallswiedergabe (Strg+S)',
                            icon: Icon(Icons.shuffle,
                                size: 20, color: s.shuffle.value ? AppColors.accentLight : AppColors.textSecondary),
                            onPressed: s.toggleShuffle,
                          ),
                        IconButton(
                          tooltip: book ? 'Zurückspulen' : 'Zurück (Strg+←)',
                          icon: Icon(book ? Icons.replay_30 : Icons.skip_previous, size: 28),
                          onPressed: hasSomething ? t.previous : null,
                        ),
                        const SizedBox(width: 6),
                        StreamBuilder<bool>(
                          stream: s.player.playingStream,
                          builder: (context, snap) {
                            final playing = (snap.data ?? false) && (book ? s.mode.value == PlayMode.book : s.isMusicMode);
                            return Material(
                              color: Colors.white,
                              shape: const CircleBorder(),
                              child: InkWell(
                                customBorder: const CircleBorder(),
                                onTap: hasSomething ? t.toggle : null,
                                child: Padding(
                                  padding: const EdgeInsets.all(8),
                                  child: Icon(playing ? Icons.pause : Icons.play_arrow, color: Colors.black, size: 26),
                                ),
                              ),
                            );
                          },
                        ),
                        const SizedBox(width: 6),
                        IconButton(
                          tooltip: book ? 'Vorspulen' : 'Weiter (Strg+→)',
                          icon: Icon(book ? Icons.forward_30 : Icons.skip_next, size: 28),
                          onPressed: hasSomething ? t.next : null,
                        ),
                        if (!book)
                          IconButton(
                            tooltip: 'Wiederholen (Strg+R)',
                            icon: Icon(s.loopMode.value == LoopMode.one ? Icons.repeat_one : Icons.repeat,
                                size: 20,
                                color: s.loopMode.value == LoopMode.off
                                    ? AppColors.textSecondary
                                    : AppColors.accentLight),
                            onPressed: s.cycleLoopMode,
                          ),
                      ],
                    ),
                    _progress(book),
                  ],
                ),
              ),
              // ---- rechts: Lautstärke etc. ----
              Expanded(
                flex: 3,
                child: Row(
                  mainAxisAlignment: MainAxisAlignment.end,
                  children: [
                    IconButton(
                      tooltip: 'Player öffnen – Warteschlange & Lyrics (Strg+P)',
                      icon: const Icon(Icons.open_in_full, size: 20, color: AppColors.textSecondary),
                      onPressed: hasSomething ? () => openPlayer(context) : null,
                    ),
                    ValueListenableBuilder<double>(
                      valueListenable: t.volume,
                      builder: (context, v, _) => Row(
                        mainAxisSize: MainAxisSize.min,
                        children: [
                          IconButton(
                            tooltip: 'Stumm (M)',
                            icon: Icon(
                              v == 0 ? Icons.volume_off : (v < 0.5 ? Icons.volume_down : Icons.volume_up),
                              size: 20,
                              color: AppColors.textSecondary,
                            ),
                            onPressed: t.toggleMute,
                          ),
                          SizedBox(
                            width: 130,
                            child: Listener(
                              // Mausrad über dem Regler = lauter/leiser
                              onPointerSignal: (e) {
                                if (e is PointerScrollEvent) t.setVolume(v + (e.scrollDelta.dy < 0 ? 0.05 : -0.05));
                              },
                              child: _slimSlider(
                                value: v,
                                max: 1,
                                onChanged: t.setVolume,
                              ),
                            ),
                          ),
                        ],
                      ),
                    ),
                  ],
                ),
              ),
            ],
          ),
        );
      },
    );
  }

  Widget _slimSlider({required double value, required double max, required ValueChanged<double> onChanged, ValueChanged<double>? onEnd}) {
    return SliderTheme(
      data: SliderTheme.of(context).copyWith(
        trackHeight: 4,
        activeTrackColor: AppColors.accentLight,
        inactiveTrackColor: Colors.white24,
        thumbColor: Colors.white,
        overlayShape: const RoundSliderOverlayShape(overlayRadius: 12),
        thumbShape: const RoundSliderThumbShape(enabledThumbRadius: 6),
      ),
      child: Slider(value: value.clamp(0, max), max: max, onChanged: onChanged, onChangeEnd: onEnd),
    );
  }

  Widget _progress(bool book) {
    return StreamBuilder<Duration>(
      stream: s.player.positionStream,
      builder: (context, _) {
        final a = AudiobookService.instance;
        Duration pos;
        Duration dur;
        if (book) {
          pos = a.bookActive ? s.player.position : a.filePosition;
          dur = (a.bookActive ? s.player.duration : null) ??
              Duration(milliseconds: a.currentFile?.durationMs ?? 0);
        } else {
          pos = s.musicPosition;
          dur = (s.musicActive ? s.player.duration : null) ??
              Duration(milliseconds: s.currentTrack?.durationMs ?? 0);
        }
        final maxMs = dur.inMilliseconds <= 0 ? 1.0 : dur.inMilliseconds.toDouble();
        final shown = _drag ?? pos.inMilliseconds.toDouble();
        return Row(
          children: [
            SizedBox(
              width: 48,
              child: Text(_fmt(Duration(milliseconds: shown.round())),
                  textAlign: TextAlign.right, style: const TextStyle(fontSize: 12, color: AppColors.textSecondary)),
            ),
            Expanded(
              child: _slimSlider(
                value: shown,
                max: maxMs,
                onChanged: (v) => setState(() => _drag = v),
                onEnd: (v) async {
                  final d = Duration(milliseconds: v.round());
                  if (book) {
                    await a.seekInFile(d);
                  } else {
                    await s.seekMusic(d);
                  }
                  if (mounted) setState(() => _drag = null);
                },
              ),
            ),
            SizedBox(
              width: 48,
              child: Text(_fmt(dur), style: const TextStyle(fontSize: 12, color: AppColors.textSecondary)),
            ),
          ],
        );
      },
    );
  }
}
