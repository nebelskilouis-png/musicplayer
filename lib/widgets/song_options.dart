import 'package:flutter/material.dart';
import 'package:flutter/services.dart';

import '../models/track.dart';
import '../services/audio_player_service.dart';
import '../services/cover_service.dart';
import '../services/music_scanner.dart';
import '../services/settings_service.dart';
import 'add_to_playlist.dart';
import 'common.dart';
import 'edit_track.dart';
import 'highlight.dart';

/// Menü zum aktuellen Song (3 Punkte im großen Player / Rechtsklick) –
/// wie Gedrückthalten in der Liste, nur ohne die Playlist-eigenen Punkte.
void showTrackOptionsSheet(BuildContext context, Track t) {
  showModalBottomSheet(
    isScrollControlled: true,
    context: context,
    useRootNavigator: true,
    builder: (ctx) => SafeArea(
      child: SingleChildScrollView(
        child: Column(
          mainAxisSize: MainAxisSize.min,
          children: [
            SheetHeader(
                coverPath: CoverService.instance.pathFor(t) ?? AudioPlayerService.instance.currentCoverPath,
                title: t.title,
                subtitle: t.artist),
            const Divider(height: 1),
            HighlightSheetItem(track: t, pageContext: context),
            SheetItem(
              icon: Icons.edit_outlined,
              label: 'Song bearbeiten (Name, Künstler, Cover)',
              onTap: () async {
                Navigator.pop(ctx);
                if (await showEditTrackDialog(context, t)) MusicScanner.libraryChanged.value++;
              },
            ),
            if (t.id != null)
              Builder(builder: (_) {
                final fav = AppSettings.instance.isFavorite(t.id);
                return SheetItem(
                  icon: fav ? Icons.favorite : Icons.favorite_border,
                  label: fav ? 'Kein Lieblingssong mehr' : 'Als Lieblingssong markieren',
                  onTap: () {
                    Navigator.pop(ctx);
                    HapticFeedback.lightImpact();
                    AppSettings.instance.toggleFavorite(t.id!);
                  },
                );
              }),
            SheetItem(
              icon: Icons.playlist_add,
              label: 'Zu Playlist hinzufügen',
              onTap: () {
                Navigator.pop(ctx);
                showAddToPlaylistSheet(context, t);
              },
            ),
            const SizedBox(height: 8),
          ],
        ),
      ),
    ),
  );
}
