import 'dart:io';

import 'package:flutter/material.dart';
import '../database/database_helper.dart';
import '../models/track.dart';
import '../services/audio_player_service.dart';
import '../services/cover_service.dart';
import '../services/playlist_sort.dart';
import '../services/music_scanner.dart';
import '../theme.dart';
import '../widgets/common.dart';
import 'playlist_screen.dart';

/// Lokale Suche über alle Songs.
class SearchScreen extends StatefulWidget {
  const SearchScreen({super.key});

  @override
  State<SearchScreen> createState() => _SearchScreenState();
}

/// Ein Suchtreffer = ein Song (auch wenn er in mehreren Playlists steckt).
class _Hit {
  final Track track; // abspielbare Datei
  final List<(int id, String name, int trackId)> places; // Playlists, in denen der Song ist
  _Hit(this.track, this.places);
}

class _SearchScreenState extends State<SearchScreen> {
  final _controller = TextEditingController();
  List<_Hit> _hits = [];
  String _query = '';

  @override
  void dispose() {
    _controller.dispose();
    super.dispose();
  }

  Future<void> _onChanged(String q) async {
    _query = q;
    if (q.trim().isEmpty) {
      setState(() => _hits = []);
      return;
    }
    final rows = await DatabaseHelper.instance.searchTracksInPlaylists(q.trim());
    if (!mounted || q != _query) return;
    setState(() => _hits = _group(rows));
  }

  /// Doppelte zusammenfassen (gleicher Song in mehreren Playlists oder als Kopie in mehreren Ordnern)
  /// und Einträge ohne vorhandene Datei weglassen – die ließen sich nicht abspielen.
  List<_Hit> _group(List<Map<String, dynamic>> rows) {
    final exists = <String, bool>{};
    // gleicher Titel (ohne Nummer/Satzzeichen) -> ein Treffer; Künstler nur unterscheiden, wenn beide bekannt
    String norm(String s) => cleanFileTitle(s).toLowerCase().replaceAll(RegExp(r'[^a-z0-9äöüß]+'), '');
    final byTitle = <String, List<_Hit>>{};
    final hits = <_Hit>[];
    for (final r in rows) {
      final t = Track.fromMap(r);
      final ok = exists.putIfAbsent(t.filePath, () => File(t.filePath).existsSync());
      if (!ok) continue;
      final title = norm(t.title);
      final artist = norm(t.artist);
      final same = byTitle.putIfAbsent(title.isEmpty ? t.filePath : title, () => []);
      var hit = same
          .where((h) {
            final a = norm(h.track.artist);
            return a.isEmpty || artist.isEmpty || a == artist;
          })
          .firstOrNull;
      if (hit == null) {
        hit = _Hit(t, []);
        same.add(hit);
        hits.add(hit);
      }
      final plId = r['pl_id'] as int?;
      if (plId != null && !hit.places.any((p) => p.$1 == plId)) {
        hit.places.add((plId, (r['pl_name'] as String?) ?? '', t.id ?? -1));
      }
    }
    return hits.where((h) => h.places.isNotEmpty).toList();
  }

  /// Bevorzugt die Playlist, die gerade läuft.
  (int, String, int)? _bestPlace(_Hit h) {
    if (h.places.isEmpty) return null;
    final cur = AudioPlayerService.instance.currentPlaylistId;
    return h.places.firstWhere((p) => p.$1 == cur, orElse: () => h.places.first);
  }

  /// Direkt abspielen – innerhalb seiner Playlist, danach geht es dort normal weiter.
  Future<void> _playResult(int i) async {
    final h = _hits[i];
    final s = AudioPlayerService.instance;
    final place = _bestPlace(h);
    if (place == null) {
      await s.playPlaylist([h.track], 0, playlistName: 'Suche');
      return;
    }
    final (plId, plName, trackId) = place;
    final rows = await loadSortedPlaylistTracks(plId);
    final tracks = rows.map(Track.fromMap).toList();
    var idx = tracks.indexWhere((x) => x.id == trackId);
    if (idx < 0) idx = tracks.indexWhere((x) => x.id == h.track.id);
    if (idx < 0) {
      await s.playPlaylist([h.track], 0, playlistName: 'Suche');
      return;
    }
    final pl = await DatabaseHelper.instance.getPlaylist(plId);
    await s.playPlaylist(
      tracks,
      idx,
      playlistId: plId,
      playlistName: plName,
      coverPath: pl?['cover_path'] as String?,
    );
  }

  /// Treffer antippen: zur Playlist springen, genau an die Stelle des Songs.
  /// Steckt der Song in mehreren Playlists, wird gefragt, in welche.
  Future<void> _openResult(int i) async {
    final h = _hits[i];
    if (h.places.isEmpty) {
      AudioPlayerService.instance.playPlaylist([h.track], 0, playlistName: 'Suche');
      return;
    }
    var place = h.places.first;
    if (h.places.length > 1) {
      final chosen = await showModalBottomSheet<(int, String, int)>(
        context: context,
        useRootNavigator: true,
        isScrollControlled: true,
        builder: (ctx) => SafeArea(
          child: SingleChildScrollView(
            child: Column(
              mainAxisSize: MainAxisSize.min,
              crossAxisAlignment: CrossAxisAlignment.start,
              children: [
                const Padding(
                  padding: EdgeInsets.fromLTRB(16, 18, 16, 8),
                  child: Text('In welcher Playlist?', style: TextStyle(fontSize: 18, fontWeight: FontWeight.w800)),
                ),
                for (final p in h.places)
                  ListTile(
                    leading: const Icon(Icons.queue_music, color: AppColors.textSecondary),
                    title: Text(p.$2),
                    onTap: () => Navigator.pop(ctx, p),
                  ),
                const SizedBox(height: 8),
              ],
            ),
          ),
        ),
      );
      if (chosen == null || !mounted) return;
      place = chosen;
    }
    FocusScope.of(context).unfocus();
    Navigator.of(context).push(MaterialPageRoute(
      builder: (_) => PlaylistScreen(
        playlistId: place.$1,
        playlistName: place.$2,
        focusTrackId: place.$3,
      ),
    ));
  }

  String _subtitle(_Hit h) {
    final a = h.track.artist;
    if (h.places.isEmpty) return 'Song • $a';
    final names = h.places.map((p) => p.$2).toList();
    if (names.length <= 2) return '$a • in ${names.join(', ')}';
    return '$a • in ${names.take(2).join(', ')} +${names.length - 2}';
  }

  @override
  Widget build(BuildContext context) {
    final s = AudioPlayerService.instance;
    return Scaffold(
      body: SafeArea(
        bottom: false,
        child: Column(
          crossAxisAlignment: CrossAxisAlignment.start,
          children: [
            const Padding(
              padding: EdgeInsets.fromLTRB(16, 16, 16, 12),
              child: Text('Suchen', style: TextStyle(fontSize: 26, fontWeight: FontWeight.w800)),
            ),
            Padding(
              padding: const EdgeInsets.symmetric(horizontal: 16),
              child: TextField(
                controller: _controller,
                onChanged: _onChanged,
                style: const TextStyle(color: Colors.black, fontSize: 16),
                cursorColor: Colors.black,
                decoration: InputDecoration(
                  filled: true,
                  fillColor: Colors.white,
                  hintText: 'Was willst du hören?',
                  hintStyle: const TextStyle(color: Color(0xFF535353)),
                  prefixIcon: const Icon(Icons.search, color: Colors.black),
                  suffixIcon: _query.isEmpty
                      ? null
                      : IconButton(
                          icon: const Icon(Icons.close, color: Colors.black),
                          onPressed: () {
                            _controller.clear();
                            _onChanged('');
                          },
                        ),
                  contentPadding: const EdgeInsets.symmetric(vertical: 12),
                  border: OutlineInputBorder(borderRadius: BorderRadius.circular(6), borderSide: BorderSide.none),
                  enabledBorder:
                      OutlineInputBorder(borderRadius: BorderRadius.circular(6), borderSide: BorderSide.none),
                  focusedBorder:
                      OutlineInputBorder(borderRadius: BorderRadius.circular(6), borderSide: BorderSide.none),
                ),
              ),
            ),
            const SizedBox(height: 8),
            Expanded(
              child: _hits.isEmpty
                  ? Center(
                      child: Text(
                        _query.trim().isEmpty ? 'Suche nach Titel, Künstler oder Album' : 'Keine Treffer',
                        style: const TextStyle(color: AppColors.textSecondary),
                      ),
                    )
                  : ValueListenableBuilder<int>(
                      valueListenable: s.changes,
                      builder: (context, _, __) => ListView.builder(
                        padding: const EdgeInsets.only(bottom: 16),
                        itemCount: _hits.length,
                        itemBuilder: (context, i) {
                          final h = _hits[i];
                          final t = h.track;
                          final isCurrent = s.currentTrack?.id == t.id ||
                              h.places.any((p) => p.$3 == s.currentTrack?.id);
                          return InkWell(
                            onTap: () => _openResult(i),
                            child: Padding(
                              padding: const EdgeInsets.fromLTRB(16, 6, 4, 6),
                              child: Row(
                                children: [
                                  CoverArt(path: CoverService.instance.pathFor(t), size: 48),
                                  const SizedBox(width: 12),
                                  Expanded(
                                    child: Column(
                                      crossAxisAlignment: CrossAxisAlignment.start,
                                      children: [
                                        Text(t.title,
                                            maxLines: 1,
                                            overflow: TextOverflow.ellipsis,
                                            style: TextStyle(
                                              fontSize: 16,
                                              color: isCurrent ? AppColors.accentLight : Colors.white,
                                            )),
                                        const SizedBox(height: 2),
                                        Text(_subtitle(h),
                                            maxLines: 1,
                                            overflow: TextOverflow.ellipsis,
                                            style: const TextStyle(fontSize: 13, color: AppColors.textSecondary)),
                                      ],
                                    ),
                                  ),
                                  IconButton(
                                    tooltip: 'Abspielen',
                                    icon: const Icon(Icons.play_circle_outline, color: AppColors.textSecondary),
                                    onPressed: () => _playResult(i),
                                  ),
                                ],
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
    );
  }
}
