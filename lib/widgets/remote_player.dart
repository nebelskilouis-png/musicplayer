import 'dart:async';

import 'package:flutter/material.dart';

import '../screens/sync_screen.dart';
import '../services/audio_player_service.dart';
import '../services/remote_control.dart';
import '../services/sync_service.dart';
import '../theme.dart';

String _fmt(int ms) {
  final d = Duration(milliseconds: ms);
  final m = d.inMinutes;
  final s = d.inSeconds.remainder(60).toString().padLeft(2, '0');
  return '$m:$s';
}

/// Cover des Songs, der auf dem anderen Gerät läuft
class RemoteArt extends StatelessWidget {
  final int? trackId;
  final double size;
  final double radius;
  const RemoteArt({super.key, required this.trackId, required this.size, this.radius = 4});

  @override
  Widget build(BuildContext context) {
    final link = KobaltLink.instance;
    final uri = link.peerUri('/art', {'v': '${trackId ?? 0}'});
    Widget ph() => Container(
          width: size,
          height: size,
          color: AppColors.elevated,
          child: Icon(Icons.music_note, color: AppColors.textMuted, size: size * 0.45),
        );
    return ClipRRect(
      borderRadius: BorderRadius.circular(radius),
      child: (uri == null || trackId == null)
          ? ph()
          : Image.network(
              uri.toString(),
              key: ValueKey(trackId),
              headers: link.authHeaders,
              width: size,
              height: size,
              fit: BoxFit.cover,
              gaplessPlayback: true,
              errorBuilder: (_, __, ___) => ph(),
            ),
    );
  }
}

/// Baut neu, solange etwas auf dem anderen Gerät läuft (Position zählt weiter).
class _Ticker extends StatefulWidget {
  final Widget Function(BuildContext context, RemoteState? st) builder;
  const _Ticker({required this.builder});

  @override
  State<_Ticker> createState() => _TickerState();
}

class _TickerState extends State<_Ticker> {
  Timer? _t;

  @override
  void initState() {
    super.initState();
    _t = Timer.periodic(const Duration(milliseconds: 500), (_) {
      if (mounted && (RemoteControl.instance.state.value?.playing ?? false)) setState(() {});
    });
  }

  @override
  void dispose() {
    _t?.cancel();
    super.dispose();
  }

  @override
  Widget build(BuildContext context) => ValueListenableBuilder<RemoteState?>(
        valueListenable: RemoteControl.instance.state,
        builder: (context, st, _) => widget.builder(context, st),
      );
}

/// Hinweis, wenn das andere Gerät nicht antwortet
class _OfflineHint extends StatelessWidget {
  const _OfflineHint();

  @override
  Widget build(BuildContext context) => ValueListenableBuilder<bool>(
        valueListenable: RemoteControl.instance.online,
        builder: (context, on, _) => on
            ? const SizedBox.shrink()
            : Container(
                width: double.infinity,
                color: Colors.orange.withValues(alpha: 0.18),
                padding: const EdgeInsets.symmetric(horizontal: 12, vertical: 6),
                child: Text('${RemoteControl.instance.peerLabel} antwortet nicht (gleiches WLAN? Kobalt offen?)',
                    style: const TextStyle(color: Colors.orangeAccent, fontSize: 12)),
              ),
      );
}

// =====================================================================
// Handy: kleiner Player unten, wenn das andere Gerät gesteuert wird
// =====================================================================

class RemoteMiniBar extends StatelessWidget {
  const RemoteMiniBar({super.key});

  @override
  Widget build(BuildContext context) {
    final rc = RemoteControl.instance;
    return _Ticker(builder: (context, st) {
      final dur = st?.durMs ?? 0;
      final ratio = (st == null || dur <= 0) ? 0.0 : (st.livePosMs / dur).clamp(0.0, 1.0);
      return Material(
        color: AppColors.miniPlayer,
        child: InkWell(
          onTap: () => openRemotePlayer(context),
          child: Column(
            mainAxisSize: MainAxisSize.min,
            children: [
              const _OfflineHint(),
              Padding(
                padding: const EdgeInsets.fromLTRB(8, 6, 4, 6),
                child: Row(
                  children: [
                    RemoteArt(trackId: st?.trackId, size: 44),
                    const SizedBox(width: 10),
                    Expanded(
                      child: Column(
                        crossAxisAlignment: CrossAxisAlignment.start,
                        mainAxisSize: MainAxisSize.min,
                        children: [
                          Text(st?.has == true ? st!.title : 'Nichts läuft',
                              maxLines: 1, overflow: TextOverflow.ellipsis,
                              style: const TextStyle(fontWeight: FontWeight.w700)),
                          Row(
                            children: [
                              const Icon(Icons.cast, size: 13, color: AppColors.accentLight),
                              const SizedBox(width: 4),
                              Flexible(
                                child: Text('Spielt auf ${rc.peerLabel}',
                                    maxLines: 1,
                                    overflow: TextOverflow.ellipsis,
                                    style: const TextStyle(fontSize: 12, color: AppColors.accentLight)),
                              ),
                            ],
                          ),
                        ],
                      ),
                    ),
                    IconButton(
                        tooltip: 'Vorheriger Titel',
                        icon: const Icon(Icons.skip_previous, color: Colors.white),
                        onPressed: rc.previous),
                    IconButton(
                      tooltip: 'Play/Pause',
                      icon: Icon((st?.playing ?? false) ? Icons.pause : Icons.play_arrow, color: Colors.white, size: 30),
                      onPressed: rc.toggle,
                    ),
                    IconButton(
                        tooltip: 'Nächster Titel',
                        icon: const Icon(Icons.skip_next, color: Colors.white),
                        onPressed: rc.next),
                  ],
                ),
              ),
              LinearProgressIndicator(
                value: ratio.toDouble(),
                minHeight: 2,
                color: Colors.white,
                backgroundColor: Colors.white12,
              ),
            ],
          ),
        ),
      );
    });
  }
}

// =====================================================================
// Großer Fernsteuerungs-Player (Handy + PC)
// =====================================================================

void openRemotePlayer(BuildContext context) {
  Navigator.of(context, rootNavigator: true).push(MaterialPageRoute(builder: (_) => const RemotePlayerScreen()));
}

class RemotePlayerScreen extends StatefulWidget {
  const RemotePlayerScreen({super.key});

  @override
  State<RemotePlayerScreen> createState() => _RemotePlayerScreenState();
}

class _RemotePlayerScreenState extends State<RemotePlayerScreen> {
  final rc = RemoteControl.instance;
  double? _drag;

  @override
  void initState() {
    super.initState();
    rc.remote.addListener(_onRemote);
  }

  @override
  void dispose() {
    rc.remote.removeListener(_onRemote);
    super.dispose();
  }

  void _onRemote() {
    // Wieder "hier spielen" gewählt -> Fernsteuerung schließen
    if (!rc.remote.value && mounted) Navigator.of(context).maybePop();
  }

  Future<void> _pullHere() async {
    final err = await rc.pullHere();
    if (!mounted) return;
    if (err != null) ScaffoldMessenger.of(context).showSnackBar(SnackBar(content: Text(err)));
  }

  @override
  Widget build(BuildContext context) {
    return Scaffold(
      appBar: AppBar(
        title: Text('Spielt auf ${rc.peerLabel}', style: const TextStyle(fontSize: 17)),
        actions: [
          IconButton(
            tooltip: 'Wo spielen?',
            icon: const Icon(Icons.devices),
            onPressed: () => showPlaybackTargetSheet(context),
          ),
        ],
      ),
      body: SafeArea(
        child: Center(
          child: ConstrainedBox(
            constraints: const BoxConstraints(maxWidth: 560),
            child: Column(
              children: [
                const _OfflineHint(),
                _Ticker(builder: (context, st) => _player(st)),
                Padding(
                  padding: const EdgeInsets.symmetric(horizontal: 16),
                  child: Row(
                    children: [
                      Expanded(
                        child: OutlinedButton.icon(
                          onPressed: () => Navigator.of(context)
                              .push(MaterialPageRoute(builder: (_) => const RemotePlaylistsScreen())),
                          icon: const Icon(Icons.queue_music),
                          label: const Text('Song wählen'),
                        ),
                      ),
                      const SizedBox(width: 10),
                      Expanded(
                        child: OutlinedButton.icon(
                          onPressed: _pullHere,
                          icon: const Icon(Icons.download_for_offline_outlined),
                          label: const Text('Hierher holen'),
                        ),
                      ),
                    ],
                  ),
                ),
                const SizedBox(height: 8),
                const Padding(
                  padding: EdgeInsets.fromLTRB(16, 4, 16, 4),
                  child: Align(
                    alignment: Alignment.centerLeft,
                    child: Text('Warteschlange', style: TextStyle(fontWeight: FontWeight.w800)),
                  ),
                ),
                Expanded(child: _queue()),
              ],
            ),
          ),
        ),
      ),
    );
  }

  Widget _player(RemoteState? st) {
    final has = st?.has == true;
    final dur = (st?.durMs ?? 0).toDouble();
    final pos = _drag ?? (st?.livePosMs ?? 0).toDouble();
    return Padding(
      padding: const EdgeInsets.fromLTRB(20, 12, 20, 8),
      child: Column(
        children: [
          LayoutBuilder(builder: (context, box) {
            final h = MediaQuery.of(context).size.height;
            final size = (h * 0.28).clamp(120.0, box.maxWidth.clamp(120.0, 320.0)).toDouble();
            return RemoteArt(trackId: st?.trackId, size: size, radius: 8);
          }),
          const SizedBox(height: 14),
          Text(has ? st!.title : (st == null ? 'Verbinde…' : 'Nichts läuft'),
              maxLines: 1,
              overflow: TextOverflow.ellipsis,
              style: const TextStyle(fontSize: 20, fontWeight: FontWeight.w800)),
          const SizedBox(height: 2),
          Text(has ? st!.artist : '',
              maxLines: 1, overflow: TextOverflow.ellipsis, style: const TextStyle(color: AppColors.textSecondary)),
          if (has && st!.playlistName.isNotEmpty)
            Text(st.playlistName,
                maxLines: 1, overflow: TextOverflow.ellipsis, style: const TextStyle(color: AppColors.textMuted, fontSize: 12)),
          if (st?.book == true)
            const Text('Dort läuft gerade ein Hörbuch', style: TextStyle(color: Colors.orangeAccent, fontSize: 12)),
          Slider(
            value: dur <= 0 ? 0 : pos.clamp(0, dur),
            max: dur <= 0 ? 1 : dur,
            onChanged: dur <= 0 ? null : (v) => setState(() => _drag = v),
            onChangeEnd: dur <= 0
                ? null
                : (v) {
                    setState(() => _drag = null);
                    rc.seek(v.round());
                  },
          ),
          Padding(
            padding: const EdgeInsets.symmetric(horizontal: 22),
            child: Row(
              mainAxisAlignment: MainAxisAlignment.spaceBetween,
              children: [
                Text(_fmt(pos.round()), style: const TextStyle(color: AppColors.textSecondary, fontSize: 12)),
                Text(_fmt(dur.round()), style: const TextStyle(color: AppColors.textSecondary, fontSize: 12)),
              ],
            ),
          ),
          Row(
            mainAxisAlignment: MainAxisAlignment.spaceEvenly,
            children: [
              IconButton(
                tooltip: 'Zufall',
                icon: Icon(Icons.shuffle, color: (st?.shuffle ?? false) ? AppColors.accentLight : AppColors.textSecondary),
                onPressed: rc.toggleShuffle,
              ),
              IconButton(iconSize: 40, icon: const Icon(Icons.skip_previous), onPressed: rc.previous),
              Material(
                color: Colors.white,
                shape: const CircleBorder(),
                child: InkWell(
                  customBorder: const CircleBorder(),
                  onTap: rc.toggle,
                  child: Padding(
                    padding: const EdgeInsets.all(14),
                    child: Icon((st?.playing ?? false) ? Icons.pause : Icons.play_arrow, color: Colors.black, size: 38),
                  ),
                ),
              ),
              IconButton(iconSize: 40, icon: const Icon(Icons.skip_next), onPressed: rc.next),
              IconButton(
                tooltip: 'Wiederholen',
                icon: Icon((st?.loop ?? 0) == 2 ? Icons.repeat_one : Icons.repeat,
                    color: (st?.loop ?? 0) == 0 ? AppColors.textSecondary : AppColors.accentLight),
                onPressed: rc.cycleLoop,
              ),
            ],
          ),
        ],
      ),
    );
  }

  Widget _queue() {
    return ValueListenableBuilder<List<RemoteItem>>(
      valueListenable: rc.queue,
      builder: (context, q, _) => ValueListenableBuilder<RemoteState?>(
        valueListenable: rc.state,
        builder: (context, st, _) {
          final cur = st?.index ?? -1;
          if (q.isEmpty) {
            return const Center(child: Text('Leer', style: TextStyle(color: AppColors.textSecondary)));
          }
          return ListView.builder(
            itemCount: q.length,
            itemBuilder: (context, i) {
              final it = q[i];
              final now = i == cur;
              return ListTile(
                dense: true,
                leading: now
                    ? const Icon(Icons.volume_up, color: AppColors.accentLight, size: 20)
                    : SizedBox(
                        width: 24,
                        child: Text('${i + 1}',
                            textAlign: TextAlign.center, style: const TextStyle(color: AppColors.textMuted))),
                title: Text(it.title,
                    maxLines: 1,
                    overflow: TextOverflow.ellipsis,
                    style: TextStyle(color: now ? AppColors.accentLight : Colors.white, fontWeight: FontWeight.w600)),
                subtitle: Text(it.artist,
                    maxLines: 1, overflow: TextOverflow.ellipsis, style: const TextStyle(color: AppColors.textSecondary)),
                onTap: () => rc.playQueueIndex(i),
              );
            },
          );
        },
      ),
    );
  }
}

// =====================================================================
// Song auf dem anderen Gerät wählen: Playlists -> Songs
// =====================================================================

class RemotePlaylistsScreen extends StatefulWidget {
  const RemotePlaylistsScreen({super.key});

  @override
  State<RemotePlaylistsScreen> createState() => _RemotePlaylistsScreenState();
}

class _RemotePlaylistsScreenState extends State<RemotePlaylistsScreen> {
  late Future<List<Map<String, dynamic>>> _f = SyncController.instance.remotePlaylists();

  @override
  Widget build(BuildContext context) {
    return Scaffold(
      appBar: AppBar(title: Text('Playlists auf ${RemoteControl.instance.peerLabel}')),
      body: FutureBuilder<List<Map<String, dynamic>>>(
        future: _f,
        builder: (context, snap) {
          if (snap.hasError) {
            return Center(
              child: Column(mainAxisSize: MainAxisSize.min, children: [
                Text('${snap.error}', textAlign: TextAlign.center),
                TextButton(
                    onPressed: () => setState(() => _f = SyncController.instance.remotePlaylists()),
                    child: const Text('Nochmal')),
              ]),
            );
          }
          if (!snap.hasData) return const Center(child: CircularProgressIndicator());
          final pls = snap.data!;
          return ListView(
            children: [
              for (final pl in pls)
                ListTile(
                  leading: const Icon(Icons.queue_music),
                  title: Text(pl['name'] as String),
                  subtitle: Text('${pl['n']} Songs', style: const TextStyle(color: AppColors.textSecondary)),
                  onTap: () => Navigator.of(context).push(MaterialPageRoute(
                      builder: (_) => _RemoteTracksScreen(id: (pl['id'] as num).toInt(), name: pl['name'] as String))),
                ),
            ],
          );
        },
      ),
    );
  }
}

class _RemoteTracksScreen extends StatefulWidget {
  final int id;
  final String name;
  const _RemoteTracksScreen({required this.id, required this.name});

  @override
  State<_RemoteTracksScreen> createState() => _RemoteTracksScreenState();
}

class _RemoteTracksScreenState extends State<_RemoteTracksScreen> {
  late final Future<List> _f =
      KobaltLink.instance.request('GET', '/tracks', query: {'pl': '${widget.id}'}).then((v) => v as List);

  void _play(int i, {bool shuffle = false}) {
    RemoteControl.instance.playRemotePlaylist(widget.id, i, shuffle: shuffle);
    // zurück zum Fernsteuerungs-Player
    Navigator.of(context)
      ..pop()
      ..pop();
  }

  @override
  Widget build(BuildContext context) {
    return Scaffold(
      appBar: AppBar(
        title: Text(widget.name),
        actions: [
          IconButton(tooltip: 'Zufällig abspielen', icon: const Icon(Icons.shuffle), onPressed: () => _play(0, shuffle: true)),
        ],
      ),
      body: FutureBuilder<List>(
        future: _f,
        builder: (context, snap) {
          if (snap.hasError) return Center(child: Text('${snap.error}'));
          if (!snap.hasData) return const Center(child: CircularProgressIndicator());
          final l = snap.data!.cast<Map>();
          return ListView.builder(
            itemCount: l.length,
            itemBuilder: (context, i) => ListTile(
              dense: true,
              leading: SizedBox(
                  width: 28,
                  child: Text('${i + 1}', textAlign: TextAlign.center, style: const TextStyle(color: AppColors.textMuted))),
              title: Text('${l[i]['t']}', maxLines: 1, overflow: TextOverflow.ellipsis),
              subtitle: Text('${l[i]['a']}',
                  maxLines: 1, overflow: TextOverflow.ellipsis, style: const TextStyle(color: AppColors.textSecondary)),
              trailing: Text(_fmt(((l[i]['d'] as num?) ?? 0).toInt()),
                  style: const TextStyle(color: AppColors.textMuted, fontSize: 12)),
              onTap: () => _play(i),
            ),
          );
        },
      ),
    );
  }
}

// =====================================================================
// "Wo spielt die Musik?" – hier oder auf dem anderen Gerät
// =====================================================================

/// Auswahl für die Tonausgabe: dieses Gerät (unabhängig) oder das gekoppelte Gerät fernsteuern.
class PlaybackTargetSection extends StatelessWidget {
  /// Nach einer Auswahl (z.B. Menü schließen)
  final VoidCallback? onDone;
  const PlaybackTargetSection({super.key, this.onDone});

  @override
  Widget build(BuildContext context) {
    final rc = RemoteControl.instance;
    final link = KobaltLink.instance;
    final here = SyncProtocol.isPhone ? 'diesem Handy' : 'diesem PC';
    return ListenableBuilder(
      listenable: Listenable.merge([rc.remote, link.peer]),
      builder: (context, _) {
        final pr = link.peer.value;
        final on = rc.remote.value;
        return Column(
          mainAxisSize: MainAxisSize.min,
          crossAxisAlignment: CrossAxisAlignment.start,
          children: [
            const Padding(
              padding: EdgeInsets.fromLTRB(20, 16, 20, 4),
              child: Text('Wo spielt die Musik?', style: TextStyle(fontSize: 18, fontWeight: FontWeight.w800)),
            ),
            ListTile(
              leading: Icon(SyncProtocol.isPhone ? Icons.smartphone : Icons.computer,
                  color: on ? AppColors.textSecondary : AppColors.accentLight),
              title: Text('Hier auf $here'),
              subtitle: const Text('Unabhängig – das andere Gerät spielt für sich',
                  style: TextStyle(color: AppColors.textSecondary, fontSize: 12)),
              trailing: on ? null : const Icon(Icons.check, color: AppColors.accentLight),
              onTap: () {
                rc.setRemote(false);
                onDone?.call();
              },
            ),
            if (pr == null)
              ListTile(
                leading: const Icon(Icons.link, color: AppColors.textSecondary),
                title: Text(SyncProtocol.isPhone ? 'Mit dem PC koppeln…' : 'Mit dem Handy koppeln…'),
                subtitle: const Text('Einmalig, danach steuerst du das andere Gerät von hier',
                    style: TextStyle(color: AppColors.textSecondary, fontSize: 12)),
                onTap: () {
                  onDone?.call();
                  Navigator.of(context, rootNavigator: true)
                      .push(MaterialPageRoute(builder: (_) => const LinkScreen()));
                },
              )
            else ...[
              ListTile(
                leading: Icon(pr.isPhone ? Icons.smartphone : Icons.computer,
                    color: on ? AppColors.accentLight : AppColors.textSecondary),
                title: Text('${pr.kind} fernsteuern'),
                subtitle: Text('${pr.name} – Play/Pause, Weiter, Song wählen von hier',
                    style: const TextStyle(color: AppColors.textSecondary, fontSize: 12)),
                trailing: on ? const Icon(Icons.check, color: AppColors.accentLight) : null,
                onTap: () {
                  rc.setRemote(true);
                  onDone?.call();
                },
              ),
              if (!on && AudioPlayerService.instance.currentTrack != null)
                ListTile(
                  leading: const Icon(Icons.cast, color: AppColors.textSecondary),
                  title: Text('Musik auf ${pr.isPhone ? 'dem Handy' : 'dem PC'} weiterspielen'),
                  subtitle: const Text('Gleicher Song, gleiche Stelle – hier wird pausiert',
                      style: TextStyle(color: AppColors.textSecondary, fontSize: 12)),
                  onTap: () {
                    rc.sendThere();
                    onDone?.call();
                  },
                ),
              if (on)
                ListTile(
                  leading: const Icon(Icons.download_for_offline_outlined, color: AppColors.textSecondary),
                  title: const Text('Musik hierher holen'),
                  subtitle: Text('Dort pausieren, hier an derselben Stelle weiter',
                      style: const TextStyle(color: AppColors.textSecondary, fontSize: 12)),
                  onTap: () async {
                    onDone?.call();
                    final err = await rc.pullHere();
                    if (err != null && context.mounted) {
                      ScaffoldMessenger.maybeOf(context)?.showSnackBar(SnackBar(content: Text(err)));
                    }
                  },
                ),
            ],
          ],
        );
      },
    );
  }
}

/// Auswahl als Menü von unten (PC-Leiste, Fernsteuerung)
void showPlaybackTargetSheet(BuildContext context) {
  showModalBottomSheet(
    context: context,
    useRootNavigator: true,
    builder: (ctx) => SafeArea(
      child: Padding(
        padding: const EdgeInsets.only(bottom: 12),
        child: PlaybackTargetSection(onDone: () => Navigator.of(ctx).pop()),
      ),
    ),
  );
}

// =====================================================================
// PC: Leiste unten, wenn das Handy gesteuert wird
// =====================================================================

class RemoteDesktopBar extends StatefulWidget {
  const RemoteDesktopBar({super.key});

  @override
  State<RemoteDesktopBar> createState() => _RemoteDesktopBarState();
}

class _RemoteDesktopBarState extends State<RemoteDesktopBar> {
  double? _drag;
  final rc = RemoteControl.instance;

  @override
  Widget build(BuildContext context) {
    return _Ticker(builder: (context, st) {
      final has = st?.has == true;
      final dur = (st?.durMs ?? 0).toDouble();
      final pos = _drag ?? (st?.livePosMs ?? 0).toDouble();
      return Container(
        height: 92,
        color: Colors.black,
        padding: const EdgeInsets.symmetric(horizontal: 16),
        child: Row(
          children: [
            Expanded(
              flex: 3,
              child: InkWell(
                onTap: () => openRemotePlayer(context),
                child: Row(
                  children: [
                    RemoteArt(trackId: st?.trackId, size: 60),
                    const SizedBox(width: 14),
                    Flexible(
                      child: Column(
                        mainAxisSize: MainAxisSize.min,
                        crossAxisAlignment: CrossAxisAlignment.start,
                        children: [
                          Text(has ? st!.title : 'Nichts läuft',
                              maxLines: 1,
                              overflow: TextOverflow.ellipsis,
                              style: const TextStyle(fontSize: 15, fontWeight: FontWeight.w700)),
                          Text(has ? st!.artist : '',
                              maxLines: 1,
                              overflow: TextOverflow.ellipsis,
                              style: const TextStyle(fontSize: 13, color: AppColors.textSecondary)),
                          const SizedBox(height: 2),
                          ValueListenableBuilder<bool>(
                            valueListenable: rc.online,
                            builder: (context, on, _) => Row(
                              children: [
                                Icon(Icons.cast, size: 13, color: on ? AppColors.accentLight : Colors.orangeAccent),
                                const SizedBox(width: 4),
                                Flexible(
                                  child: Text(on ? 'Spielt auf ${rc.peerLabel}' : '${rc.peerLabel} antwortet nicht',
                                      maxLines: 1,
                                      overflow: TextOverflow.ellipsis,
                                      style: TextStyle(
                                          fontSize: 12, color: on ? AppColors.accentLight : Colors.orangeAccent)),
                                ),
                              ],
                            ),
                          ),
                        ],
                      ),
                    ),
                  ],
                ),
              ),
            ),
            Expanded(
              flex: 4,
              child: Column(
                mainAxisAlignment: MainAxisAlignment.center,
                children: [
                  Row(
                    mainAxisAlignment: MainAxisAlignment.center,
                    children: [
                      IconButton(
                        tooltip: 'Zufallswiedergabe',
                        icon: Icon(Icons.shuffle,
                            size: 20, color: (st?.shuffle ?? false) ? AppColors.accentLight : AppColors.textSecondary),
                        onPressed: rc.toggleShuffle,
                      ),
                      IconButton(icon: const Icon(Icons.skip_previous, size: 28), onPressed: rc.previous),
                      const SizedBox(width: 6),
                      Material(
                        color: Colors.white,
                        shape: const CircleBorder(),
                        child: InkWell(
                          customBorder: const CircleBorder(),
                          onTap: rc.toggle,
                          child: Padding(
                            padding: const EdgeInsets.all(8),
                            child: Icon((st?.playing ?? false) ? Icons.pause : Icons.play_arrow,
                                color: Colors.black, size: 26),
                          ),
                        ),
                      ),
                      const SizedBox(width: 6),
                      IconButton(icon: const Icon(Icons.skip_next, size: 28), onPressed: rc.next),
                      IconButton(
                        tooltip: 'Wiederholen',
                        icon: Icon((st?.loop ?? 0) == 2 ? Icons.repeat_one : Icons.repeat,
                            size: 20, color: (st?.loop ?? 0) == 0 ? AppColors.textSecondary : AppColors.accentLight),
                        onPressed: rc.cycleLoop,
                      ),
                    ],
                  ),
                  Row(
                    children: [
                      Text(_fmt(pos.round()), style: const TextStyle(fontSize: 11, color: AppColors.textSecondary)),
                      Expanded(
                        child: SliderTheme(
                          data: SliderTheme.of(context).copyWith(
                            trackHeight: 3,
                            thumbShape: const RoundSliderThumbShape(enabledThumbRadius: 5),
                            overlayShape: SliderComponentShape.noOverlay,
                          ),
                          child: Slider(
                            value: dur <= 0 ? 0 : pos.clamp(0, dur),
                            max: dur <= 0 ? 1 : dur,
                            onChanged: dur <= 0 ? null : (v) => setState(() => _drag = v),
                            onChangeEnd: dur <= 0
                                ? null
                                : (v) {
                                    setState(() => _drag = null);
                                    rc.seek(v.round());
                                  },
                          ),
                        ),
                      ),
                      Text(_fmt(dur.round()), style: const TextStyle(fontSize: 11, color: AppColors.textSecondary)),
                    ],
                  ),
                ],
              ),
            ),
            Expanded(
              flex: 3,
              child: Row(
                mainAxisAlignment: MainAxisAlignment.end,
                children: [
                  TextButton.icon(
                    onPressed: () => openRemotePlayer(context),
                    icon: const Icon(Icons.queue_music, size: 20),
                    label: const Text('Song wählen'),
                  ),
                  IconButton(
                    tooltip: 'Wo spielen?',
                    icon: const Icon(Icons.devices, color: AppColors.accentLight),
                    onPressed: () => showPlaybackTargetSheet(context),
                  ),
                ],
              ),
            ),
          ],
        ),
      );
    });
  }
}
