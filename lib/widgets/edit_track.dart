import 'dart:io';

import 'package:file_picker/file_picker.dart';
import 'package:flutter/material.dart';

import '../database/database_helper.dart';
import '../models/track.dart';
import '../services/audio_player_service.dart';
import '../services/cover_service.dart';
import '../theme.dart';
import 'common.dart';

/// Song umbenennen (Titel, Künstler) und Cover ändern. Die MP3-Datei selbst bleibt unverändert.
/// Gibt true zurück, wenn gespeichert wurde.
Future<bool> showEditTrackDialog(BuildContext context, Track t) async {
  if (t.id == null) return false;
  final title = TextEditingController(text: t.title);
  final artist = TextEditingController(text: t.artist);
  String? newCover; // neu gewähltes Bild
  bool resetCover = false;
  final current = CoverService.instance.pathFor(t);

  final ok = await showDialog<bool>(
    context: context,
    builder: (ctx) => StatefulBuilder(
      builder: (ctx, setD) {
        final shown = resetCover ? null : (newCover ?? current);
        return AlertDialog(
          backgroundColor: AppColors.elevated,
          title: const Text('Song bearbeiten'),
          content: SizedBox(
            width: 420,
            child: SingleChildScrollView(
              child: Column(
                mainAxisSize: MainAxisSize.min,
                children: [
                  InkWell(
                    borderRadius: BorderRadius.circular(8),
                    onTap: () async {
                      final res = await FilePicker.platform.pickFiles(type: FileType.image);
                      final p = res?.files.single.path;
                      if (p != null) {
                        setD(() {
                          newCover = p;
                          resetCover = false;
                        });
                      }
                    },
                    child: Stack(
                      alignment: Alignment.bottomRight,
                      children: [
                        shown != null && File(shown).existsSync()
                            ? ClipRRect(
                                borderRadius: BorderRadius.circular(8),
                                child: Image.file(File(shown), width: 160, height: 160, fit: BoxFit.cover),
                              )
                            : const CoverArt(path: null, size: 160),
                        const Padding(
                          padding: EdgeInsets.all(6),
                          child: CircleAvatar(
                            radius: 16,
                            backgroundColor: AppColors.accent,
                            child: Icon(Icons.edit, size: 16, color: Colors.white),
                          ),
                        ),
                      ],
                    ),
                  ),
                  const SizedBox(height: 6),
                  Wrap(
                    alignment: WrapAlignment.center,
                    children: [
                      TextButton.icon(
                        icon: const Icon(Icons.image_outlined),
                        label: const Text('Cover ändern'),
                        onPressed: () async {
                          final res = await FilePicker.platform.pickFiles(type: FileType.image);
                          final p = res?.files.single.path;
                          if (p != null) {
                            setD(() {
                              newCover = p;
                              resetCover = false;
                            });
                          }
                        },
                      ),
                      TextButton.icon(
                        icon: const Icon(Icons.restore),
                        label: const Text('Original-Cover'),
                        onPressed: () => setD(() {
                          newCover = null;
                          resetCover = true;
                        }),
                      ),
                    ],
                  ),
                  const SizedBox(height: 8),
                  TextField(
                    controller: title,
                    autofocus: true,
                    decoration: const InputDecoration(labelText: 'Titel'),
                  ),
                  const SizedBox(height: 8),
                  TextField(
                    controller: artist,
                    decoration: const InputDecoration(labelText: 'Künstler'),
                  ),
                  const SizedBox(height: 10),
                  const Text(
                    'Ändert nur die Anzeige in Kobalt – die MP3-Datei bleibt, wie sie ist.',
                    style: TextStyle(fontSize: 12, color: AppColors.textSecondary),
                  ),
                ],
              ),
            ),
          ),
          actions: [
            TextButton(onPressed: () => Navigator.pop(ctx, false), child: const Text('Abbrechen')),
            FilledButton(onPressed: () => Navigator.pop(ctx, true), child: const Text('Speichern')),
          ],
        );
      },
    ),
  );
  if (ok != true) return false;

  final db = DatabaseHelper.instance;
  final newTitle = title.text.trim().isEmpty ? t.title : title.text.trim();
  final newArtist = artist.text.trim();
  await db.updateTrackInfo(t.id!, newTitle, newArtist);

  String? coverPath = t.coverPath;
  if (newCover != null) {
    coverPath = await persistCoverImage(newCover!, 'track_${t.id}');
    await db.setTrackCover(t.id!, coverPath);
    CoverService.instance.setCustom(t.id!, coverPath);
  } else if (resetCover) {
    coverPath = null;
    await db.resetTrackCover(t.id!);
    CoverService.instance.setCustom(t.id!, null);
    CoverService.instance.run(); // Original aus der MP3 neu einlesen
  }

  AudioPlayerService.instance.replaceTrack(Track(
    id: t.id,
    filePath: t.filePath,
    title: newTitle,
    artist: newArtist,
    album: t.album,
    durationMs: t.durationMs,
    addedAt: t.addedAt,
    coverPath: coverPath,
  ));
  return true;
}
