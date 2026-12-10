import 'dart:io';
import 'dart:math';
import 'dart:ui' as ui;

import 'package:flutter/gestures.dart';
import 'package:flutter/material.dart';
import 'package:flutter/services.dart';
import 'package:just_audio/just_audio.dart';

import '../database/database_helper.dart';
import '../models/track.dart';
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
import '../services/playlist_sort.dart';
import '../services/preview_service.dart';
import '../services/remote_control.dart';
import '../widgets/highlight.dart';
import '../widgets/song_options.dart';
import '../widgets/remote_player.dart';
import '../services/settings_service.dart';
import '../theme.dart';
import '../widgets/common.dart';
import '../widgets/loop_banner.dart';
import '../widgets/lyrics_view.dart';
import '../widgets/preview_button.dart';
import 'level_meter.dart';
import '../services/ui_clock.dart';

enum _Panel { none, lyrics, queue }

/// PC-Oberfläche (Linux): Seitenleiste links (verstellbar / schmal), Inhalt, rechte Leiste
/// (Lyrics / Warteschlange), großer Player über dem Inhalt, Player-Leiste unten.
class DesktopShell extends StatefulWidget {
  const DesktopShell({super.key});

  @override
  State<DesktopShell> createState() => _DesktopShellState();
}

class _DesktopShellState extends State<DesktopShell> {
  int _tab = 0;
  _Panel _panel = _Panel.none;
  bool _big = false; // großer Player
  bool _lyricsBig = false; // Lyrics groß
  double? _dragWidth; // Seitenleiste beim Ziehen
  final _navKeys = [GlobalKey<NavigatorState>(), GlobalKey<NavigatorState>(), GlobalKey<NavigatorState>()];

  AppSettings get st => AppSettings.instance;

  @override
  void initState() {
    super.initState();
    HardwareKeyboard.instance.addHandler(_onKey);
    WidgetsBinding.instance.addPostFrameCallback((_) => _openStartPlaylist());
  }

  /// Beim Start: gewählte Playlist (Standard: „Lieblingssongs“) öffnen und zufällig hinscrollen.
  Future<void> _openStartPlaylist() async {
    final choice = st.pcStartPlaylist.value;
    if (choice == 0) return;
    final pls = await DatabaseHelper.instance.getPlaylists();
    Map<String, dynamic>? pl;
    if (choice > 0) {
      pl = pls.where((p) => p['id'] == choice).firstOrNull;
    } else {
      pl = pls.where((p) => (p['name'] as String).toLowerCase().contains('lieblings')).firstOrNull;
    }
    if (pl == null || !mounted) return;
    _openPlaylist(pl, randomJump: st.pcStartRandom.value);
  }

  @override
  void dispose() {
    HardwareKeyboard.instance.removeHandler(_onKey);
    super.dispose();
  }

  void _selectTab(int i) {
    setState(() => _big = false);
    if (i == _tab) {
      _navKeys[i].currentState?.popUntil((r) => r.isFirst);
    } else {
      setState(() => _tab = i);
    }
  }

  void _openPlaylist(Map<String, dynamic> pl, {bool randomJump = false}) {
    setState(() {
      _tab = 0;
      _big = false;
    });
    final nav = _navKeys[0].currentState;
    if (nav == null) return;
    nav.popUntil((r) => r.isFirst);
    nav.push(MaterialPageRoute(
      builder: (_) => PlaylistScreen(
        playlistId: pl['id'] as int,
        playlistName: pl['name'] as String,
        randomJump: randomJump,
      ),
    ));
  }

  void _openSettings() {
    setState(() => _big = false);
    _navKeys[_tab].currentState?.push(MaterialPageRoute(builder: (_) => const SettingsScreen()));
  }

  void _togglePanel(_Panel p) => setState(() {
        if (p == _Panel.lyrics && _lyricsBig) {
          _lyricsBig = false;
          _panel = _Panel.none;
          return;
        }
        _panel = _panel == p ? _Panel.none : p;
      });
  void _toggleBig() => setState(() => _big = !_big);

  void _toggleLyricsBig() => setState(() {
        _lyricsBig = !_lyricsBig;
        if (_lyricsBig && _panel == _Panel.lyrics) _panel = _Panel.none;
      });

  /// Zurück: großer Player zu -> Dialog/Overlay zu -> Unterseite zurück
  bool _goBack() {
    if (_lyricsBig) {
      setState(() => _lyricsBig = false);
      return true;
    }
    if (_big) {
      setState(() => _big = false);
      return true;
    }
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

    if (k == LogicalKeyboardKey.escape && e is KeyDownEvent) return _goBack();
    if ((k == LogicalKeyboardKey.browserBack) && e is KeyDownEvent) return _goBack();
    if (ctrl && k == LogicalKeyboardKey.keyF && e is KeyDownEvent) {
      _selectTab(2);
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
      _toggleBig();
      return true;
    }
    if (ctrl && shift && k == LogicalKeyboardKey.keyK) {
      _toggleLyricsBig();
      return true;
    }
    if (ctrl && k == LogicalKeyboardKey.keyK) {
      _togglePanel(_Panel.lyrics);
      return true;
    }
    if (ctrl && k == LogicalKeyboardKey.keyQ) {
      _togglePanel(_Panel.queue);
      return true;
    }
    if (ctrl && k == LogicalKeyboardKey.keyB) {
      st.setBool(st.pcSidebarCollapsed, !st.pcSidebarCollapsed.value);
      return true;
    }
    return false;
  }

  @override
  Widget build(BuildContext context) {
    return ListenableBuilder(
      listenable: Listenable.merge([st.pcSidebarCollapsed, st.pcSidebarWidth]),
      builder: (context, _) {
        final collapsed = st.pcSidebarCollapsed.value;
        final width = collapsed ? 76.0 : (_dragWidth ?? st.pcSidebarWidth.value.toDouble());
        return Listener(
          // Zurück-Taste an der Maus
          onPointerDown: (e) {
            if (st.pcMouseBack.value && (e.buttons & kBackMouseButton) != 0) _goBack();
          },
          child: Scaffold(
            backgroundColor: Colors.black,
            body: Column(
              children: [
                Expanded(
                  child: Stack(
                    children: [
                      Padding(
                        padding: const EdgeInsets.fromLTRB(8, 8, 8, 0),
                        child: Row(
                          crossAxisAlignment: CrossAxisAlignment.stretch,
                          children: [
                            SizedBox(
                              width: width,
                              child: _Sidebar(
                                tab: _tab,
                                collapsed: collapsed,
                                onTab: _selectTab,
                                onPlaylist: _openPlaylist,
                                onSettings: _openSettings,
                                onToggleCollapsed: () => st.setBool(st.pcSidebarCollapsed, !collapsed),
                                onDeleted: (id) {
                                  _navKeys[0].currentState?.popUntil((r) => r.isFirst);
                                },
                              ),
                            ),
                            _Resizer(
                              onDrag: (dx) {
                                if (collapsed) {
                                  if (dx > 8) {
                                    st.setBool(st.pcSidebarCollapsed, false);
                                    setState(() => _dragWidth = 200);
                                  }
                                  return;
                                }
                                setState(() => _dragWidth = ((_dragWidth ?? width) + dx).clamp(120.0, 520.0));
                              },
                              onEnd: () {
                                final w = _dragWidth;
                                if (w == null) return;
                                if (w < 170) {
                                  st.setBool(st.pcSidebarCollapsed, true);
                                } else {
                                  st.setInt(st.pcSidebarWidth, w.round());
                                }
                                setState(() => _dragWidth = null);
                              },
                            ),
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
                            if (_panel != _Panel.none) ...[
                              const SizedBox(width: 8),
                              SizedBox(
                                width: 360,
                                child: ClipRRect(
                                  borderRadius: BorderRadius.circular(10),
                                  child: _panel == _Panel.lyrics
                                      ? _LyricsPanel(
                                          onClose: () => setState(() => _panel = _Panel.none),
                                          onToggleBig: () => setState(() {
                                            _lyricsBig = true;
                                            _panel = _Panel.none;
                                          }),
                                        )
                                      : _QueuePanel(onClose: () => setState(() => _panel = _Panel.none)),
                                ),
                              ),
                            ],
                          ],
                        ),
                      ),
                      // Großer Player: deckt alles über der Leiste ab (außer der rechten Leiste)
                      if (_big)
                        Positioned(
                          left: 0,
                          top: 0,
                          bottom: 0,
                          right: _panel == _Panel.none ? 0 : 368 + 8,
                          child: NowPlayingView(onClose: () => setState(() => _big = false)),
                        ),
                      // Lyrics groß: ebenfalls über allem außer der Leiste unten
                      if (_lyricsBig)
                        Positioned.fill(
                          child: Padding(
                            padding: const EdgeInsets.fromLTRB(8, 8, 8, 0),
                            child: ClipRRect(
                              borderRadius: BorderRadius.circular(10),
                              child: _LyricsPanel(
                                big: true,
                                onClose: () => setState(() => _lyricsBig = false),
                                onToggleBig: () => setState(() {
                                  _lyricsBig = false;
                                  _panel = _Panel.lyrics;
                                }),
                              ),
                            ),
                          ),
                        ),
                    ],
                  ),
                ),
                const LoopBanner(),
                DesktopPlayerBar(
                  big: _big,
                  lyricsOpen: _panel == _Panel.lyrics || _lyricsBig,
                  lyricsBig: _lyricsBig,
                  onLyricsBig: _toggleLyricsBig,
                  queueOpen: _panel == _Panel.queue,
                  onBig: _toggleBig,
                  onLyrics: () => _togglePanel(_Panel.lyrics),
                  onQueue: () => _togglePanel(_Panel.queue),
                ),
              ],
            ),
          ),
        );
      },
    );
  }
}

/// Grenze zwischen Seitenleiste und Inhalt – mit der Maus verschiebbar.
class _Resizer extends StatelessWidget {
  final ValueChanged<double> onDrag;
  final VoidCallback onEnd;
  const _Resizer({required this.onDrag, required this.onEnd});

  @override
  Widget build(BuildContext context) {
    return MouseRegion(
      cursor: SystemMouseCursors.resizeColumn,
      child: GestureDetector(
        behavior: HitTestBehavior.opaque,
        onHorizontalDragUpdate: (d) => onDrag(d.delta.dx),
        onHorizontalDragEnd: (_) => onEnd(),
        child: const SizedBox(
          width: 8,
          child: Center(child: VerticalDivider(width: 2, thickness: 2, color: Colors.transparent)),
        ),
      ),
    );
  }
}

// ---------------------------------------------------------------------------

class _Sidebar extends StatefulWidget {
  final int tab;
  final bool collapsed;
  final ValueChanged<int> onTab;
  final ValueChanged<Map<String, dynamic>> onPlaylist;
  final VoidCallback onSettings;
  final VoidCallback onToggleCollapsed;
  final ValueChanged<int> onDeleted;

  const _Sidebar({
    required this.tab,
    required this.collapsed,
    required this.onTab,
    required this.onPlaylist,
    required this.onSettings,
    required this.onToggleCollapsed,
    required this.onDeleted,
  });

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

  Future<void> _play(Map<String, dynamic> pl, {required bool shuffled}) async {
    final rows = await loadSortedPlaylistTracks(pl['id'] as int);
    final tracks = rows.map(Track.fromMap).toList();
    if (tracks.isEmpty) return;
    final s = AudioPlayerService.instance;
    if (shuffled) {
      await s.playShuffled(tracks,
          playlistId: pl['id'] as int, playlistName: pl['name'] as String, coverPath: pl['cover_path'] as String?);
    } else {
      if (s.shuffle.value) s.toggleShuffle();
      await s.playPlaylist(tracks, 0,
          playlistId: pl['id'] as int, playlistName: pl['name'] as String, coverPath: pl['cover_path'] as String?);
    }
  }

  /// Rechtsklick-Menü einer Playlist
  Future<void> _menu(Map<String, dynamic> pl, Offset pos) async {
    final overlay = Overlay.of(context).context.findRenderObject() as RenderBox;
    final choice = await showMenu<String>(
      context: context,
      color: AppColors.elevated,
      position: RelativeRect.fromRect(pos & const Size(1, 1), Offset.zero & overlay.size),
      items: const [
        PopupMenuItem(
            value: 'open', child: ListTile(dense: true, leading: Icon(Icons.open_in_new), title: Text('Öffnen'))),
        PopupMenuItem(
            value: 'play', child: ListTile(dense: true, leading: Icon(Icons.play_arrow), title: Text('Abspielen'))),
        PopupMenuItem(
            value: 'shuffle',
            child: ListTile(dense: true, leading: Icon(Icons.shuffle), title: Text('Zufällig abspielen'))),
        PopupMenuItem(
            value: 'rename',
            child: ListTile(dense: true, leading: Icon(Icons.edit_outlined), title: Text('Umbenennen'))),
        PopupMenuDivider(),
        PopupMenuItem(
            value: 'delete',
            child: ListTile(
                dense: true,
                leading: Icon(Icons.delete_outline, color: Colors.redAccent),
                title: Text('Playlist löschen', style: TextStyle(color: Colors.redAccent)))),
      ],
    );
    if (!mounted || choice == null) return;
    final db = DatabaseHelper.instance;
    switch (choice) {
      case 'open':
        widget.onPlaylist(pl);
      case 'play':
        await _play(pl, shuffled: false);
      case 'shuffle':
        await _play(pl, shuffled: true);
      case 'rename':
        final name = await showTextInputDialog(context, title: 'Playlist umbenennen', initial: pl['name'] as String);
        if (name == null || name.trim().isEmpty) return;
        await db.renamePlaylist(pl['id'] as int, name.trim());
        MusicScanner.libraryChanged.value++;
      case 'delete':
        if (!mounted) return;
        final ok = await showConfirmDialog(
          context,
          title: 'Playlist löschen?',
          message: '„${pl['name']}“ wird gelöscht. Die MP3-Dateien bleiben erhalten.',
        );
        if (!ok) return;
        await db.deletePlaylist(pl['id'] as int);
        widget.onDeleted(pl['id'] as int);
        MusicScanner.libraryChanged.value++;
    }
  }

  Widget _nav(int i, IconData icon, IconData active, String label) {
    final sel = widget.tab == i;
    final c = sel ? Colors.white : AppColors.textSecondary;
    if (widget.collapsed) {
      return Tooltip(
        message: label,
        child: IconButton(onPressed: () => widget.onTab(i), icon: Icon(sel ? active : icon, color: c)),
      );
    }
    return ListTile(
      dense: true,
      leading: Icon(sel ? active : icon, color: c),
      title: Text(label, style: TextStyle(fontSize: 15, fontWeight: FontWeight.w700, color: c)),
      onTap: () => widget.onTab(i),
    );
  }

  @override
  Widget build(BuildContext context) {
    final playing = AudioPlayerService.instance.currentPlaylistId;
    final collapsed = widget.collapsed;
    return Column(
      crossAxisAlignment: CrossAxisAlignment.stretch,
      children: [
        Container(
          decoration: BoxDecoration(color: AppColors.surface, borderRadius: BorderRadius.circular(10)),
          padding: const EdgeInsets.symmetric(vertical: 8),
          child: Column(
            crossAxisAlignment: collapsed ? CrossAxisAlignment.center : CrossAxisAlignment.stretch,
            children: [
              if (!collapsed)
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
              _nav(2, Icons.search, Icons.search, 'Suchen (Strg+F)'),
              if (collapsed)
                IconButton(
                  tooltip: 'Einstellungen',
                  onPressed: widget.onSettings,
                  icon: const Icon(Icons.settings_outlined, color: AppColors.textSecondary),
                )
              else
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
                Padding(
                  padding: EdgeInsets.fromLTRB(collapsed ? 0 : 18, 6, 4, 0),
                  child: Row(
                    mainAxisAlignment: collapsed ? MainAxisAlignment.center : MainAxisAlignment.start,
                    children: [
                      if (!collapsed)
                        const Expanded(
                          child: Text('Playlists',
                              style:
                                  TextStyle(fontSize: 15, fontWeight: FontWeight.w700, color: AppColors.textSecondary)),
                        ),
                      IconButton(
                        tooltip: collapsed ? 'Leiste aufklappen (Strg+B)' : 'Nur Cover zeigen (Strg+B)',
                        icon: Icon(collapsed ? Icons.keyboard_double_arrow_right : Icons.keyboard_double_arrow_left,
                            color: AppColors.textSecondary),
                        onPressed: widget.onToggleCollapsed,
                      ),
                    ],
                  ),
                ),
                Expanded(
                  child: Scrollbar(
                    child: ReorderableListView.builder(
                      padding: const EdgeInsets.only(bottom: 8),
                      buildDefaultDragHandles: false,
                      itemCount: _playlists.length,
                      onReorder: (oldIndex, newIndex) async {
                        if (oldIndex < newIndex) newIndex -= 1;
                        final list = List<Map<String, dynamic>>.of(_playlists);
                        final m = list.removeAt(oldIndex);
                        list.insert(newIndex, m);
                        setState(() => _playlists = list);
                        await DatabaseHelper.instance.updatePlaylistsOrder(list.map((e) => e['id'] as int).toList());
                        final st = AppSettings.instance;
                        if (st.playlistSortMode.value != 0) st.setInt(st.playlistSortMode, 0);
                        MusicScanner.libraryChanged.value++;
                      },
                      itemBuilder: (context, i) {
                        final p = _playlists[i];
                        final isPlaying = p['id'] == playing;
                        final cover = CoverArt(path: p['cover_path'] as String?, size: collapsed ? 48 : 44);
                        // gedrückt halten + ziehen = verschieben
                        return ReorderableDelayedDragStartListener(
                          key: ValueKey('sb_${p['id']}'),
                          index: i,
                          child: Material(
                            color: AppColors.surface,
                            child: GestureDetector(
                              onSecondaryTapUp: (d) => _menu(p, d.globalPosition),
                              child: collapsed
                                  ? Tooltip(
                                      message: '${p['name']}',
                                      waitDuration: const Duration(milliseconds: 300),
                                      child: InkWell(
                                        onTap: () => widget.onPlaylist(p),
                                        child: Padding(
                                          padding: const EdgeInsets.symmetric(vertical: 5),
                                          child: Center(
                                            child: Container(
                                              decoration: BoxDecoration(
                                                borderRadius: BorderRadius.circular(6),
                                                border: isPlaying
                                                    ? Border.all(color: AppColors.accentLight, width: 2)
                                                    : null,
                                              ),
                                              child: cover,
                                            ),
                                          ),
                                        ),
                                      ),
                                    )
                                  : ListTile(
                                      dense: true,
                                      leading: cover,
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
                                    ),
                            ),
                          ),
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
// Rechte Leiste: Lyrics / Warteschlange

class _PanelFrame extends StatelessWidget {
  final String title;
  final VoidCallback onClose;
  final Widget child;
  final Widget? action;
  final Color? color;
  const _PanelFrame({required this.title, required this.onClose, required this.child, this.action, this.color});

  @override
  Widget build(BuildContext context) {
    return Container(
      color: color ?? AppColors.surface,
      child: Column(
        crossAxisAlignment: CrossAxisAlignment.stretch,
        children: [
          Padding(
            padding: const EdgeInsets.fromLTRB(18, 8, 6, 4),
            child: Row(
              children: [
                Expanded(child: Text(title, style: const TextStyle(fontSize: 17, fontWeight: FontWeight.w800))),
                if (action != null) action!,
                IconButton(tooltip: 'Schließen', icon: const Icon(Icons.close), onPressed: onClose),
              ],
            ),
          ),
          Expanded(child: child),
        ],
      ),
    );
  }
}

class _LyricsPanel extends StatelessWidget {
  final VoidCallback onClose;
  final VoidCallback onToggleBig;
  final bool big;
  const _LyricsPanel({required this.onClose, required this.onToggleBig, this.big = false});

  @override
  Widget build(BuildContext context) {
    return _PanelFrame(
      title: 'Lyrics',
      onClose: onClose,
      color: big ? AppColors.topBar : null,
      action: IconButton(
        tooltip: big ? 'Verkleinern (Esc)' : 'Groß anzeigen',
        icon: Icon(big ? Icons.close_fullscreen : Icons.open_in_full),
        onPressed: onToggleBig,
      ),
      child: CurrentTrackLyrics(
        builder: (context, track, lyrics, loading, reload) {
          if (track == null) {
            return const Center(child: Text('Nichts läuft', style: TextStyle(color: AppColors.textSecondary)));
          }
          if (loading) return const Center(child: CircularProgressIndicator());
          if (lyrics == null || lyrics.isEmpty) {
            return Center(
              child: Column(
                mainAxisSize: MainAxisSize.min,
                children: [
                  const Text('Keine Lyrics gefunden', style: TextStyle(color: AppColors.textSecondary)),
                  TextButton(onPressed: reload, child: const Text('Nochmal suchen')),
                ],
              ),
            );
          }
          if (big) {
            return Center(
              child: ConstrainedBox(
                constraints: const BoxConstraints(maxWidth: 900),
                child: LyricsView(
                  lyrics: lyrics,
                  fontSize: 34,
                  alignment: 0.4,
                  padding: const EdgeInsets.fromLTRB(40, 24, 40, 200),
                ),
              ),
            );
          }
          return LyricsView(
            lyrics: lyrics,
            fontSize: 20,
            padding: const EdgeInsets.fromLTRB(18, 12, 18, 120),
          );
        },
      ),
    );
  }
}

class _QueuePanel extends StatelessWidget {
  final VoidCallback onClose;
  const _QueuePanel({required this.onClose});

  @override
  Widget build(BuildContext context) {
    final s = AudioPlayerService.instance;
    return _PanelFrame(
      title: 'Warteschlange',
      onClose: () {
        PreviewService.instance.stop();
        onClose();
      },
      child: ValueListenableBuilder<int>(
        valueListenable: s.changes,
        builder: (context, _, __) {
          final cur = s.currentIndex;
          final len = s.currentQueue.length;
          final upcoming = [for (int i = cur + 1; i < len; i++) i];
          final current = s.currentTrack;
          Widget tile(int idx, {bool now = false, int? dragIndex}) {
            final t = s.currentQueue[idx];
            return ListTile(
              key: ValueKey('dq_$idx'),
              dense: true,
              leading: CoverArt(path: CoverService.instance.pathFor(t) ?? s.currentCoverPath, size: 40),
              title: Text(t.title,
                  maxLines: 1,
                  overflow: TextOverflow.ellipsis,
                  style: TextStyle(color: now ? AppColors.accentLight : Colors.white, fontWeight: FontWeight.w600)),
              subtitle: Text(t.artist,
                  maxLines: 1, overflow: TextOverflow.ellipsis, style: const TextStyle(color: AppColors.textSecondary)),
              onTap: now ? null : () => s.playIndex(idx),
              trailing: now
                  ? null
                  : Row(
                      mainAxisSize: MainAxisSize.min,
                      children: [
                        PreviewButton(path: t.filePath, durationMs: t.durationMs),
                        IconButton(
                          tooltip: 'Entfernen',
                          icon: const Icon(Icons.close, size: 18, color: AppColors.textSecondary),
                          onPressed: () => s.removeFromQueue(idx),
                        ),
                        if (dragIndex != null)
                          ReorderableDragStartListener(
                            index: dragIndex,
                            child: const Padding(
                              padding: EdgeInsets.all(6),
                              child: Icon(Icons.drag_handle, color: AppColors.textSecondary),
                            ),
                          ),
                      ],
                    ),
            );
          }

          return ReorderableListView.builder(
            buildDefaultDragHandles: false,
            padding: const EdgeInsets.only(bottom: 20),
            header: Column(
              crossAxisAlignment: CrossAxisAlignment.start,
              children: [
                const Padding(
                  padding: EdgeInsets.fromLTRB(18, 4, 18, 4),
                  child: Text('Jetzt läuft', style: TextStyle(fontWeight: FontWeight.w800)),
                ),
                if (current != null) tile(cur, now: true),
                Padding(
                  padding: const EdgeInsets.fromLTRB(18, 14, 18, 4),
                  child: Text('Als Nächstes${s.currentPlaylistName.isEmpty ? '' : ' aus: ${s.currentPlaylistName}'}',
                      style: const TextStyle(fontWeight: FontWeight.w800)),
                ),
              ],
            ),
            itemCount: upcoming.length,
            onReorder: (oldIndex, newIndex) {
              if (oldIndex < newIndex) newIndex -= 1;
              final order = List<int>.of(upcoming);
              final m = order.removeAt(oldIndex);
              order.insert(newIndex, m);
              final before = [for (int i = 0; i < cur; i++) i];
              s.setUpcoming([
                for (final i in [...order, ...before]) s.currentQueue[i]
              ]);
            },
            itemBuilder: (context, i) => Material(
              key: ValueKey('dqm_${upcoming[i]}'),
              color: AppColors.surface,
              child: tile(upcoming[i], dragIndex: i),
            ),
          );
        },
      ),
    );
  }
}

// ---------------------------------------------------------------------------
// Großer Player: Cover im Hintergrund, Wellenmuster davor

class NowPlayingView extends StatefulWidget {
  final VoidCallback onClose;
  const NowPlayingView({super.key, required this.onClose});

  @override
  State<NowPlayingView> createState() => _NowPlayingViewState();
}

class _NowPlayingViewState extends State<NowPlayingView> {
  bool _meter = false;

  @override
  void initState() {
    super.initState();
    _syncWave();
    AppSettings.instance.pcBigMode.addListener(_syncWave);
  }

  void _syncWave() {
    final m = AppSettings.instance.pcBigMode.value;
    final on = m == 0 || m == 2;
    if (on && !_meter) {
      LevelMeter.instance.acquire();
      _meter = true;
    } else if (!on && _meter) {
      LevelMeter.instance.release();
      _meter = false;
    }
    if (mounted) setState(() {});
  }

  @override
  void dispose() {
    AppSettings.instance.pcBigMode.removeListener(_syncWave);
    if (_meter) LevelMeter.instance.release();
    super.dispose();
  }

  @override
  Widget build(BuildContext context) {
    final s = AudioPlayerService.instance;
    final st = AppSettings.instance;
    return ListenableBuilder(
      listenable: Listenable.merge([
        s.changes,
        CoverService.instance.version,
        st.pcCoverBlur,
        AudiobookService.instance.changes,
        st.pcBigMode,
        st.pcWaveHeight,
        st.pcWavePos,
        st.pcWaveWidth,
        st.pcWaveThick,
        st.pcWaveDash,
        st.pcWaveGap,
        st.pcWaveColor,
        st.pcWaveGlow,
        st.pcWaveCenter,
        st.pcWaveDir,
        st.pcLyricsAround,
        st.pcLyricsSize,
        st.highlights,
      ]),
      builder: (context, _) {
        final book = Transport.instance.isBook;
        final t = s.currentTrack;
        final b = AudiobookService.instance.current;
        final cover =
            book ? b?.coverPath : (t == null ? null : (CoverService.instance.pathFor(t) ?? s.currentCoverPath));
        final title = book ? (AudiobookService.instance.currentFile?.name ?? b?.title ?? '') : (t?.title ?? '');
        final sub = book ? (b?.title ?? '') : (t?.artist ?? '');
        final hasCover = cover != null && File(cover).existsSync();

        return LayoutBuilder(
          builder: (context, box) {
            final shortSide = min(box.maxWidth, box.maxHeight);
            final titleSize = (shortSide / 12).clamp(22.0, 64.0);
            Widget bg = hasCover
                ? Image.file(File(cover),
                    fit: BoxFit.cover, width: box.maxWidth, height: box.maxHeight, gaplessPlayback: true)
                : Container(
                    decoration: const BoxDecoration(
                      gradient: LinearGradient(
                        begin: Alignment.topLeft,
                        end: Alignment.bottomRight,
                        colors: [AppColors.headerTop, AppColors.headerMid, Colors.black],
                      ),
                    ),
                  );
            if (hasCover && st.pcCoverBlur.value) {
              bg = ImageFiltered(imageFilter: ui.ImageFilter.blur(sigmaX: 18, sigmaY: 18), child: bg);
            }
            return ClipRRect(
              borderRadius: BorderRadius.circular(10),
              child: Stack(
                fit: StackFit.expand,
                children: [
                  bg,
                  // abdunkeln, damit Welle + Text gut lesbar sind
                  const DecoratedBox(
                    decoration: BoxDecoration(
                      gradient: LinearGradient(
                        begin: Alignment.topCenter,
                        end: Alignment.bottomCenter,
                        colors: [Color(0x55000000), Color(0x33000000), Color(0xCC000000)],
                        stops: [0, 0.45, 1],
                      ),
                    ),
                  ),
                  // Klick aufs Cover = Play/Pause
                  GestureDetector(
                    behavior: HitTestBehavior.opaque,
                    onTap: () => Transport.instance.toggle(),
                    onSecondaryTap: (book || t == null) ? null : () => showTrackOptionsSheet(context, t),
                    child: MouseRegion(cursor: SystemMouseCursors.click, child: const SizedBox.expand()),
                  ),
                  if (st.pcBigMode.value == 0 || st.pcBigMode.value == 2)
                    IgnorePointer(
                      child: RepaintBoundary(
                        child: ValueListenableBuilder<List<double>>(
                          valueListenable: LevelMeter.instance.bands,
                          builder: (context, bands, _) => CustomPaint(
                            painter: _WavePainter(bands, _WaveStyle.fromSettings()),
                            size: Size.infinite,
                          ),
                        ),
                      ),
                    ),
                  if (!book && (st.pcBigMode.value == 1 || st.pcBigMode.value == 2))
                    IgnorePointer(
                      child: Align(
                        alignment: st.pcBigMode.value == 1 ? const Alignment(0, -0.15) : const Alignment(0, -0.55),
                        child: Padding(
                          padding: const EdgeInsets.symmetric(horizontal: 48),
                          child: _BigLyrics(maxHeight: box.maxHeight * (st.pcBigMode.value == 1 ? 0.7 : 0.45)),
                        ),
                      ),
                    ),
                  // Pause-Symbol in der Mitte, solange pausiert
                  IgnorePointer(
                    child: StreamBuilder<bool>(
                      stream: s.player.playingStream,
                      builder: (context, snap) => AnimatedOpacity(
                        opacity: (snap.data ?? false) ? 0 : 1,
                        duration: const Duration(milliseconds: 200),
                        child: const Center(
                          child: Icon(Icons.pause_circle_filled, size: 96, color: Colors.white38),
                        ),
                      ),
                    ),
                  ),
                  Positioned(
                    left: 40,
                    right: 40,
                    bottom: 36,
                    child: Row(
                      crossAxisAlignment: CrossAxisAlignment.end,
                      children: [
                        Expanded(
                          child: Column(
                            crossAxisAlignment: CrossAxisAlignment.start,
                            mainAxisSize: MainAxisSize.min,
                            children: [
                              Text(title,
                                  maxLines: 2,
                                  overflow: TextOverflow.ellipsis,
                                  style: TextStyle(
                                      fontSize: titleSize,
                                      fontWeight: FontWeight.w900,
                                      height: 1.05,
                                      shadows: const [Shadow(blurRadius: 12, color: Colors.black)])),
                              const SizedBox(height: 6),
                              Text(sub,
                                  maxLines: 1,
                                  overflow: TextOverflow.ellipsis,
                                  style: TextStyle(
                                      fontSize: titleSize * 0.45,
                                      color: Colors.white70,
                                      shadows: const [Shadow(blurRadius: 10, color: Colors.black)])),
                            ],
                          ),
                        ),
                        if (!book)
                          const Padding(
                            padding: EdgeInsets.only(left: 16, bottom: 6),
                            child: HighlightJumpButton(),
                          ),
                      ],
                    ),
                  ),
                  Positioned(
                    top: 12,
                    right: 12,
                    child: Row(
                      children: [
                        if (!book && t != null) ...[
                          IconButton.filledTonal(
                            tooltip: 'Mehr zum Song (Höhepunkt festlegen …)',
                            onPressed: () => showTrackOptionsSheet(context, t),
                            icon: const Icon(Icons.more_vert),
                          ),
                          const SizedBox(width: 8),
                        ],
                        IconButton.filledTonal(
                          tooltip: 'Verkleinern (Esc)',
                          onPressed: widget.onClose,
                          icon: const Icon(Icons.close_fullscreen),
                        ),
                      ],
                    ),
                  ),
                ],
              ),
            );
          },
        );
      },
    );
  }
}

class _WaveStyle {
  final double height, pos, width, thick, dash, gap;
  final Color color;
  final bool glow;
  final bool bassCenter;
  final int dir;
  const _WaveStyle(this.height, this.pos, this.width, this.thick, this.dash, this.gap, this.color, this.glow,
      this.bassCenter, this.dir);

  factory _WaveStyle.fromSettings() {
    final st = AppSettings.instance;
    final ci = st.pcWaveColor.value.clamp(0, waveColorValues.length - 1);
    return _WaveStyle(
      st.pcWaveHeight.value / 100,
      st.pcWavePos.value / 100,
      st.pcWaveWidth.value / 100,
      st.pcWaveThick.value.toDouble(),
      st.pcWaveDash.value.toDouble(),
      st.pcWaveGap.value.toDouble(),
      Color(waveColorValues[ci]),
      st.pcWaveGlow.value,
      st.pcWaveCenter.value == 0,
      st.pcWaveDir.value,
    );
  }
}

/// Linie, die sich mit dem Ton ausbeult (einstellbar).
/// Mitte = tiefe Töne (oder Höhen), nach außen gespiegelt die anderen. Lauter = größere Beule.
/// Ohne Ton: gerade (gestrichelte) Linie.
class _WavePainter extends CustomPainter {
  final List<double> bands;
  final _WaveStyle st;
  _WavePainter(this.bands, this.st);

  double _value(double u) {
    // u: 0 (Mitte) .. 1 (Rand)
    final uu = st.bassCenter ? u : 1 - u;
    final f = uu * (bands.length - 1);
    final i = f.floor().clamp(0, bands.length - 1);
    final j = min(i + 1, bands.length - 1);
    final v = bands[i] + (bands[j] - bands[i]) * (f - i);
    final edge = pow(cos(u * pi / 2), 0.7).toDouble(); // zum Rand hin flach auslaufen
    return v * edge;
  }

  Path _dashed(List<Offset> pts) {
    final path = Path();
    if (pts.isEmpty) return path;
    path.moveTo(pts.first.dx, pts.first.dy);
    if (st.dash <= 0) {
      for (final p in pts.skip(1)) {
        path.lineTo(p.dx, p.dy);
      }
      return path;
    }
    var on = true;
    var rest = st.dash;
    for (var k = 1; k < pts.length; k++) {
      var a = pts[k - 1];
      final b = pts[k];
      var seg = (b - a).distance;
      while (seg > 0) {
        final take = min(seg, rest);
        final t = take / max(seg, 1e-6);
        final p = Offset(a.dx + (b.dx - a.dx) * t, a.dy + (b.dy - a.dy) * t);
        if (on) {
          path.lineTo(p.dx, p.dy);
        } else {
          path.moveTo(p.dx, p.dy);
        }
        seg -= take;
        rest -= take;
        a = p;
        if (rest <= 0) {
          on = !on;
          rest = on ? st.dash : max(1.0, st.gap);
        }
      }
    }
    return path;
  }

  @override
  void paint(Canvas canvas, Size size) {
    final w = size.width * st.width;
    final left = (size.width - w) / 2, right = left + w;
    final cx = size.width / 2;
    final half = w / 2;
    final base = size.height * st.pos;
    final maxH = size.height * st.height;

    final up = <Offset>[];
    final down = <Offset>[];
    for (double x = left; x <= right; x += 2) {
      final u = ((x - cx).abs() / half).clamp(0.0, 1.0);
      final v = _value(u) * maxH;
      switch (st.dir) {
        case 1:
          up.add(Offset(x, base - v / 2));
          down.add(Offset(x, base + v / 2));
        case 2:
          up.add(Offset(x, base + v));
        default:
          up.add(Offset(x, base - v));
      }
    }

    final line = Paint()
      ..color = st.color.withValues(alpha: 0.95)
      ..strokeWidth = st.thick
      ..style = PaintingStyle.stroke
      ..strokeCap = StrokeCap.round;
    final glow = Paint()
      ..color = st.color.withValues(alpha: 0.35)
      ..strokeWidth = st.thick * 3.3
      ..style = PaintingStyle.stroke
      ..strokeCap = StrokeCap.round
      ..maskFilter = const MaskFilter.blur(BlurStyle.normal, 6);
    for (final pts in [up, down]) {
      if (pts.isEmpty) continue;
      final path = _dashed(pts);
      if (st.glow) canvas.drawPath(path, glow);
      canvas.drawPath(path, line);
    }
  }

  @override
  bool shouldRepaint(_WavePainter old) => true;
}

/// Lyrics im großen Player: läuft fließend nach oben (wie ein Wisch), aktuelle Zeile groß,
/// Zeilen davor/danach kleiner und blasser – Größe und Helligkeit gleiten mit.
class _BigLyrics extends StatelessWidget {
  final double maxHeight;
  const _BigLyrics({required this.maxHeight});

  @override
  Widget build(BuildContext context) {
    final s = AudioPlayerService.instance;
    final st = AppSettings.instance;
    return CurrentTrackLyrics(
      builder: (context, track, lyrics, loading, reload) {
        if (lyrics == null || !lyrics.isSynced) return const SizedBox.shrink();
        final lines = lyrics.synced;
        return StreamBuilder<Duration>(
          stream: UiClock.instance.positionOf(s.player),
          builder: (context, _) {
            final pos = s.musicPosition + const Duration(milliseconds: 200);
            var idx = -1;
            for (var i = 0; i < lines.length; i++) {
              if (lines[i].time <= pos) {
                idx = i;
              } else {
                break;
              }
            }
            final around = st.pcLyricsAround.value;
            final size = st.pcLyricsSize.value.toDouble();
            final small = size * 0.62;
            // feste Zeilenhöhe (Platz für 2 Zeilen der großen Schrift), damit das Gleiten gleichmäßig ist
            final rowH = size * 1.2 * 2 + 8;
            final rows = around * 2 + 1;
            final height = min(maxHeight, rows * rowH);
            return SizedBox(
              height: height,
              width: 1000,
              child: ShaderMask(
                // oben/unten weich ausblenden
                shaderCallback: (r) => const LinearGradient(
                  begin: Alignment.topCenter,
                  end: Alignment.bottomCenter,
                  colors: [Colors.transparent, Colors.white, Colors.white, Colors.transparent],
                  stops: [0, 0.18, 0.82, 1],
                ).createShader(r),
                blendMode: BlendMode.dstIn,
                child: ClipRect(
                  child: TweenAnimationBuilder<double>(
                    tween: Tween(end: idx.toDouble()),
                    duration: const Duration(milliseconds: 650),
                    curve: Curves.easeOutCubic,
                    builder: (context, v, _) {
                      final center = height / 2;
                      final first = max(0, (v - around - 2).floor());
                      final last = min(lines.length - 1, (v + around + 2).ceil());
                      return Stack(
                        clipBehavior: Clip.hardEdge,
                        children: [
                          for (var k = first; k <= last; k++)
                            () {
                              final d = (k - v).abs(); // fließender Abstand zur aktuellen Zeile
                              final t = d.clamp(0.0, 1.0);
                              final fs = size + (small - size) * t;
                              final alpha = d < 1 ? 1 - 0.45 * d : (0.55 - (d - 1) * 0.14).clamp(0.12, 0.55);
                              final txt = lines[k].text.trim();
                              return Positioned(
                                left: 0,
                                right: 0,
                                top: center + (k - v) * rowH - rowH / 2,
                                height: rowH,
                                child: Center(
                                  child: Text(
                                    txt.isEmpty ? '♪' : txt,
                                    textAlign: TextAlign.center,
                                    maxLines: 2,
                                    overflow: TextOverflow.ellipsis,
                                    style: TextStyle(
                                      fontSize: fs,
                                      fontWeight: d < 0.5 ? FontWeight.w900 : FontWeight.w600,
                                      color: Colors.white.withValues(alpha: alpha),
                                      height: 1.15,
                                      shadows: const [Shadow(blurRadius: 14, color: Colors.black)],
                                    ),
                                  ),
                                ),
                              );
                            }(),
                        ],
                      );
                    },
                  ),
                ),
              ),
            );
          },
        );
      },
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
  final bool big;
  final bool lyricsOpen;
  final bool lyricsBig;
  final VoidCallback onLyricsBig;
  final bool queueOpen;
  final VoidCallback onBig;
  final VoidCallback onLyrics;
  final VoidCallback onQueue;
  const DesktopPlayerBar({
    super.key,
    required this.big,
    required this.lyricsOpen,
    required this.lyricsBig,
    required this.onLyricsBig,
    required this.queueOpen,
    required this.onBig,
    required this.onLyrics,
    required this.onQueue,
  });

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
        AppSettings.instance.pcBarLyrics,
        AppSettings.instance.pcBarQueue,
        AppSettings.instance.pcBarSpeed,
        AppSettings.instance.musicSpeedFeature,
        AppSettings.instance.musicSpeedPct,
        RemoteControl.instance.remote,
        AppSettings.instance.highlights,
      ]),
      builder: (context, _) {
        final book = t.isBook;
        final track = s.currentTrack;
        final b = AudiobookService.instance.current;
        final title = book ? (AudiobookService.instance.currentFile?.name ?? b?.title ?? '') : (track?.title ?? '');
        final sub = book ? (b?.title ?? '') : (track?.artist ?? '');
        final cover =
            book ? b?.coverPath : (track == null ? null : (CoverService.instance.pathFor(track) ?? s.currentCoverPath));
        final hasSomething = book ? b != null : track != null;
        final fav = !book && AppSettings.instance.isFavorite(track?.id);
        // Schmales Fenster (z.B. Bildschirm hochkant): rechts mehr Platz für die Knöpfe
        final narrow = MediaQuery.sizeOf(context).width < 1400;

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
                              onTap: widget.onBig,
                              child: CoverArt(path: cover, size: 60),
                            ),
                          ),
                          const SizedBox(width: 14),
                          Flexible(
                            child: InkWell(
                              onTap: widget.onBig,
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
                          if (!book)
                            const Padding(
                              padding: EdgeInsets.only(left: 4, right: 8),
                              child: HighlightJumpButton(compact: true),
                            ),
                        ],
                      ),
              ),
              // ---- Mitte: Steuerung + Fortschritt ----
              Expanded(
                flex: narrow ? 3 : 4,
                child: Column(
                  mainAxisAlignment: MainAxisAlignment.center,
                  children: [
                    FittedBox(
                      fit: BoxFit.scaleDown,
                      child: Row(
                        mainAxisSize: MainAxisSize.min,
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
                              final playing =
                                  (snap.data ?? false) && (book ? s.mode.value == PlayMode.book : s.isMusicMode);
                              return Material(
                                color: Colors.white,
                                shape: const CircleBorder(),
                                child: InkWell(
                                  customBorder: const CircleBorder(),
                                  onTap: hasSomething ? t.toggle : null,
                                  child: Padding(
                                    padding: const EdgeInsets.all(8),
                                    child:
                                        Icon(playing ? Icons.pause : Icons.play_arrow, color: Colors.black, size: 26),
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
                    ),
                    _progress(book),
                  ],
                ),
              ),
              // ---- rechts: Lautstärke etc. ----
              Expanded(
                flex: narrow ? 4 : 3,
                child: LayoutBuilder(builder: (context, c) => _rightControls(book, c.maxWidth)),
              ),
            ],
          ),
        );
      },
    );
  }

  AppSettings get st => AppSettings.instance;

  /// Rechte Seite der Leiste. Wird es eng (z.B. Bildschirm hochkant), zieht sich
  /// der Lautstärkeregler zusammen und weniger wichtige Knöpfe wandern ins "⋯"-Menü.
  Widget _rightControls(bool book, double width) {
    // Breite eines Knopfs (am PC kompakter als am Handy)
    final btn = 48.0 + Theme.of(context).visualDensity.baseSizeAdjustment.dx;
    final onPeer = RemoteControl.instance.remote.value;
    final speedOn = !book && st.musicSpeedFeature.value && st.pcBarSpeed.value;
    final speedColor = st.musicSpeedPct.value == 100 ? AppColors.textSecondary : AppColors.accentLight;

    // (Priorität: kleiner = wichtiger, Gruppe, Breite, Knopf, Menüeintrag)
    final items = <({int prio, int group, double w, Widget button, PopupMenuEntry<void> entry})>[];
    void add(int prio, int group, IconData icon, String label, String tip, bool active, VoidCallback onTap,
        {double w = 54}) {
      items.add((
        prio: prio,
        group: group,
        w: w,
        button: _labeled(icon, label, tip, active, onTap, w: w),
        entry: PopupMenuItem<void>(
          onTap: onTap,
          child: Row(children: [
            Icon(icon, size: 20, color: active ? AppColors.accentLight : AppColors.textSecondary),
            const SizedBox(width: 12),
            Flexible(child: Text(tip)),
          ]),
        ),
      ));
    }

    if (speedOn) {
      items.add((
        prio: 5,
        group: 0,
        w: 54,
        button: _labeled(
            Icons.speed, 'Tempo', 'Tempo', st.musicSpeedPct.value != 100, () => showMusicSpeedSheet(context),
            top: Text(formatSpeed(st.musicSpeedPct.value),
                style: TextStyle(fontSize: 15, fontWeight: FontWeight.w800, color: speedColor))),
        entry: PopupMenuItem<void>(
          onTap: () => showMusicSpeedSheet(context),
          child: Row(children: [
            Icon(Icons.speed, size: 20, color: speedColor),
            const SizedBox(width: 12),
            Text('Tempo ${formatSpeed(st.musicSpeedPct.value)}'),
          ]),
        ),
      ));
    }
    if (!book && st.pcBarLyrics.value) {
      add(3, 1, Icons.mic_none, 'Lyrics', 'Lyrics am Rand (Strg+K)', widget.lyricsOpen && !widget.lyricsBig,
          widget.onLyrics);
      add(4, 1, Icons.subtitles_outlined, 'Lyrics groß', 'Lyrics groß (Strg+Shift+K)', widget.lyricsBig,
          widget.onLyricsBig,
          w: 66);
    }
    if (st.pcBarQueue.value) {
      add(1, 1, Icons.format_list_numbered, 'Warteschlange', 'Warteschlange (Strg+Q)', widget.queueOpen, widget.onQueue,
          w: 80);
    }
    add(0, 2, onPeer ? Icons.speaker_group : Icons.devices, 'Ausgabe', 'Wo spielt die Musik? (dieser PC oder Handy)',
        onPeer, () => showPlaybackTargetSheet(context));
    add(2, 2, widget.big ? Icons.close_fullscreen : Icons.open_in_full, 'Player',
        widget.big ? 'Großen Player schließen (Esc)' : 'Großer Player (Strg+P)', widget.big, widget.onBig);

    // Platz: Stumm-Knopf + Regler (mind. 70) + Trennstriche bleiben immer
    final room = width - btn - 70 - 2 * 13;
    var shown = [...items];
    double sum(List l) => l.fold(0.0, (a, e) => a + (e.w as double));
    if (sum(shown) > room) {
      final byPrio = [...items]..sort((a, b) => b.prio.compareTo(a.prio));
      for (final it in byPrio) {
        if (sum(shown) + btn <= room) break; // + "⋯"-Knopf
        shown.remove(it);
      }
    }
    final hidden = items.where((e) => !shown.contains(e)).toList();
    final menuRoom = room - sum(shown) - (hidden.isEmpty ? 0 : btn);
    const divider = SizedBox(
      width: 13,
      child: Center(child: SizedBox(width: 1, height: 30, child: ColoredBox(color: Colors.white12))),
    );
    final visible = [
      for (final it in items)
        if (shown.contains(it)) it
    ];

    return Row(
      mainAxisAlignment: MainAxisAlignment.end,
      children: [
        if (menuRoom > 120) const Flexible(child: LinkedOutputLabel()),
        for (var i = 0; i < visible.length; i++) ...[
          if (i > 0 && visible[i].group != visible[i - 1].group) divider,
          visible[i].button,
        ],
        if (hidden.isNotEmpty)
          PopupMenuButton<void>(
            tooltip: 'Mehr',
            icon: const Icon(Icons.more_horiz, size: 20, color: AppColors.textSecondary),
            itemBuilder: (_) => [
              for (final it in items)
                if (hidden.contains(it)) it.entry
            ],
          ),
        divider,
        Flexible(
          child: ValueListenableBuilder<double>(
            valueListenable: t.volume,
            builder: (context, v, _) => Listener(
              // Mausrad über Symbol/Regler = lauter/leiser
              onPointerSignal: (e) {
                if (e is PointerScrollEvent) t.setVolume(v + (e.scrollDelta.dy < 0 ? 0.05 : -0.05));
              },
              child: Row(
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
                  Flexible(
                    child: ConstrainedBox(
                      constraints: const BoxConstraints(maxWidth: 130),
                      child: _slimSlider(value: v, max: 1, onChanged: t.setVolume),
                    ),
                  ),
                ],
              ),
            ),
          ),
        ),
      ],
    );
  }

  /// Knopf mit Symbol und kleiner Beschriftung darunter (deutlicher als nur Symbole)
  Widget _labeled(IconData icon, String label, String tip, bool active, VoidCallback onTap,
      {double w = 54, Widget? top}) {
    final color = active ? AppColors.accentLight : AppColors.textSecondary;
    return Tooltip(
      message: tip,
      child: SizedBox(
        width: w,
        child: Material(
          color: active ? AppColors.accent.withValues(alpha: 0.22) : Colors.transparent,
          borderRadius: BorderRadius.circular(8),
          child: InkWell(
            borderRadius: BorderRadius.circular(8),
            onTap: onTap,
            child: Padding(
              padding: const EdgeInsets.symmetric(vertical: 5),
              child: Column(
                mainAxisSize: MainAxisSize.min,
                children: [
                  SizedBox(
                    height: 22,
                    child: Center(
                        child: top ?? Icon(icon, size: 22, color: active ? AppColors.accentLight : Colors.white70)),
                  ),
                  const SizedBox(height: 2),
                  Text(label,
                      maxLines: 1,
                      overflow: TextOverflow.fade,
                      softWrap: false,
                      style: TextStyle(fontSize: 10, fontWeight: FontWeight.w600, color: color)),
                ],
              ),
            ),
          ),
        ),
      ),
    );
  }

  Widget _slimSlider(
      {required double value,
      required double max,
      required ValueChanged<double> onChanged,
      ValueChanged<double>? onEnd}) {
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
    return RepaintBoundary(child: _progressInner(book));
  }

  Widget _progressInner(bool book) {
    return StreamBuilder<Duration>(
      stream: UiClock.instance.positionOf(s.player),
      builder: (context, _) {
        final a = AudiobookService.instance;
        Duration pos;
        Duration dur;
        if (book) {
          pos = a.bookActive ? s.player.position : a.filePosition;
          dur = (a.bookActive ? s.player.duration : null) ?? Duration(milliseconds: a.currentFile?.durationMs ?? 0);
        } else {
          pos = s.musicPosition;
          dur = (s.musicActive ? s.player.duration : null) ?? Duration(milliseconds: s.currentTrack?.durationMs ?? 0);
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
