import 'dart:io';
import 'package:flutter/material.dart';
import '../services/audiobook_service.dart';
import '../services/cover_service.dart';
import '../services/media_handler.dart';
import '../services/music_scanner.dart';
import '../services/settings_service.dart';
import '../theme.dart';
import '../database/database_helper.dart';
import 'sync_screen.dart';
import '../widgets/common.dart';
import '../services/noise_pause.dart';
import '../widgets/noise_settings.dart';
import '../widgets/voice_settings.dart';
import 'book_player_screen.dart' show speedOptions;

class SettingsScreen extends StatelessWidget {
  const SettingsScreen({super.key});

  static const _actions = [0, 1, 2, 3, 4, 5, 6];

  String _sec(int v) => v == 0 ? 'Aus' : '$v Sekunden';

  String _sleepLabel(int v) {
    if (v == 0) return 'Kein Schlaf-Timer';
    if (v == -1) return 'Ende des Kapitels';
    return '$v Minuten';
  }

  @override
  Widget build(BuildContext context) {
    final st = AppSettings.instance;
    return Scaffold(
      appBar: AppBar(title: const Text('Einstellungen')),
      body: ListenableBuilder(
        listenable: st.listenable,
        builder: (context, _) => ListView(
          padding: const EdgeInsets.only(bottom: 32),
          children: [
            // ---------------- Musik ----------------
            const _Header('Musik'),
            _SwitchTile(
              title: 'Beim Start an letzter Stelle weitermachen',
              subtitle: 'Gilt für Musik und Hörbücher',
              notifier: st.resumeOnStart,
            ),
            _SwitchTile(
              title: 'Playlist als Kreis',
              subtitle: 'Beim ersten Song zurück = letzter Song, beim letzten Song weiter = erster Song',
              notifier: st.playlistWrap,
            ),
            _ChoiceTile(
              title: 'Lieblingssongs im Shuffle',
              notifier: st.favoriteWeight,
              options: const [1, 2, 3],
              format: (v) => v == 1 ? 'Normal (1x)' : '${v}x so oft',
            ),
            const Padding(
              padding: EdgeInsets.fromLTRB(16, 0, 16, 8),
              child: Text(
                'Lieblingssong: Song gedrückt halten → „Als Lieblingssong markieren“. '
                'Die Wiederholungen sind über die Warteschlange verteilt, nie direkt hintereinander.',
                style: TextStyle(color: AppColors.textSecondary, fontSize: 13),
              ),
            ),
            _ChoiceTile(
              title: 'Zurück-Taste startet Song neu nach',
              notifier: st.restartThreshold,
              options: const [2, 3, 4, 5, 10],
              format: (v) => '$v Sekunden',
            ),

            const _Header('Lyrics'),
            _SwitchTile(
              title: 'Lyrics online suchen',
              subtitle: 'Bei lrclib.net (kostenlos). Gefundene Lyrics werden gespeichert und gehen danach offline. '
                  'Eigene .lrc-Dateien neben der MP3 haben immer Vorrang.',
              notifier: st.onlineLyrics,
            ),

            const _Header('Auto-Modus'),
            _SwitchTile(
              title: 'Song-Cover hinter dem Play-Button',
              subtitle: 'Nur bei Musik. Aus = einfarbig blau.',
              notifier: st.carCoverBackground,
            ),

            if (!Platform.isAndroid) ...[
              const _Header('PC-Ansicht'),
              _SwitchTile(
                title: 'Seitenleiste schmal (nur Cover)',
                subtitle: 'Auch über den Pfeil in der Leiste oder Strg+B. Breite mit der Maus an der Kante ziehen.',
                notifier: st.pcSidebarCollapsed,
              ),
              _SwitchTile(title: 'Lyrics-Knopf in der Player-Leiste', notifier: st.pcBarLyrics),
              _SwitchTile(title: 'Warteschlange-Knopf in der Player-Leiste', notifier: st.pcBarQueue),
              _SwitchTile(title: 'Tempo-Knopf in der Player-Leiste', notifier: st.pcBarSpeed),
              _ChoiceTile(
                title: 'Großer Player zeigt',
                notifier: st.pcBigMode,
                options: const [0, 1, 2, 3],
                format: (v) => const ['Ton-Linie', 'Lyrics (mitlaufend)', 'Linie + Lyrics', 'Nichts (nur Cover)'][v],
              ),
              const _Header('Ton-Linie'),
              _SwitchTile(
                title: 'Reagiert auf den echten Ton',
                subtitle: 'Liest den Sound-Ausgang (braucht „parec“). Aus = Ersatz-Animation beim Abspielen.',
                notifier: st.pcWaveReal,
              ),
              _ChoiceTile(
                title: 'Mitte der Linie',
                notifier: st.pcWaveCenter,
                options: const [0, 1],
                format: (v) => v == 0 ? 'Tiefe Töne (Bass)' : 'Hohe Töne',
              ),
              _ChoiceTile(
                title: 'Ausschlag-Richtung',
                notifier: st.pcWaveDir,
                options: const [0, 1, 2],
                format: (v) => const ['Nach oben', 'Nach oben und unten', 'Nach unten'][v],
              ),
              _ChoiceTile(
                title: 'Empfindlichkeit',
                notifier: st.pcWaveSens,
                options: const [50, 75, 100, 125, 150, 200],
                format: (v) => '$v %',
              ),
              _ChoiceTile(
                title: 'Reaktion',
                notifier: st.pcWaveSpeed,
                options: const [0, 1, 2, 3],
                format: (v) => const ['Ruhig', 'Normal', 'Zackig', 'Sehr zackig'][v],
              ),
              _ChoiceTile(
                title: 'Max. Ausschlag',
                notifier: st.pcWaveHeight,
                options: const [15, 25, 38, 50, 65],
                format: (v) => '$v % der Höhe',
              ),
              _ChoiceTile(
                title: 'Position (von oben)',
                notifier: st.pcWavePos,
                options: const [35, 50, 62, 75, 88],
                format: (v) => '$v %',
              ),
              _ChoiceTile(
                title: 'Breite',
                notifier: st.pcWaveWidth,
                options: const [40, 60, 75, 88, 100],
                format: (v) => '$v %',
              ),
              _ChoiceTile(
                title: 'Strichstärke',
                notifier: st.pcWaveThick,
                options: const [1, 2, 3, 4, 6, 8],
                format: (v) => '$v px',
              ),
              _ChoiceTile(
                title: 'Strichlänge',
                notifier: st.pcWaveDash,
                options: const [0, 4, 8, 12, 20, 30],
                format: (v) => v == 0 ? 'Durchgezogen' : '$v px',
              ),
              _ChoiceTile(
                title: 'Lücke zwischen Strichen',
                notifier: st.pcWaveGap,
                options: const [3, 5, 8, 12, 20],
                format: (v) => '$v px',
              ),
              _ChoiceTile(
                title: 'Farbe',
                notifier: st.pcWaveColor,
                options: List.generate(waveColorNames.length, (i) => i),
                format: (v) => waveColorNames[v],
              ),
              _SwitchTile(title: 'Leuchten', notifier: st.pcWaveGlow),
              const _Header('Lyrics im großen Player'),
              _ChoiceTile(
                title: 'Zeilen davor/danach',
                notifier: st.pcLyricsAround,
                options: const [0, 1, 2, 3, 4],
                format: (v) => v == 0 ? 'Nur aktuelle Zeile' : '$v',
              ),
              _ChoiceTile(
                title: 'Schriftgröße',
                notifier: st.pcLyricsSize,
                options: const [24, 30, 36, 44, 54],
                format: (v) => '$v',
              ),
              _SwitchTile(title: 'Cover im großen Player unscharf', notifier: st.pcCoverBlur),
              const _StartPlaylistTile(),
              _SwitchTile(
                title: 'Beim Start zufällig in die Playlist springen',
                subtitle: 'Wie der Würfel-Knopf – scrollt nur, spielt nichts ab',
                notifier: st.pcStartRandom,
              ),
              _SwitchTile(
                title: 'Zurück-Taste der Maus',
                subtitle: 'Geht in der App eine Seite zurück / schließt den großen Player',
                notifier: st.pcMouseBack,
              ),
            ],

            const _Header('Handy ↔ PC'),
            _ActionTile(
              icon: Icons.sync_alt,
              title: 'Koppeln & Updaten',
              subtitle: 'Playlists abgleichen – Handy → PC oder PC → Handy, fehlende MP3s werden kopiert',
              onTap: () => Navigator.of(context).push(MaterialPageRoute(builder: (_) => const LinkScreen())),
            ),

            const _Header('Song-Vorschau'),
            const Padding(
              padding: EdgeInsets.fromLTRB(16, 0, 16, 8),
              child: Text(
                'Kopfhörer-Knopf 🎧 beim Hinzufügen, Sortieren, Auswählen und in der Warteschlange: '
                'spielt den Song kurz an. Die normale Wiedergabe pausiert solange und läuft danach weiter.',
                style: TextStyle(color: AppColors.textSecondary, fontSize: 13),
              ),
            ),
            _ChoiceTile(
              title: 'Vorschau startet bei',
              notifier: st.previewStartPct,
              options: const [0, 20, 25, 33, 40, 50],
              format: (v) => switch (v) {
                0 => 'Anfang',
                33 => '1/3 des Songs (Höhepunkt)',
                _ => '$v % des Songs',
              },
            ),
            _ChoiceTile(
              title: 'Vorschau-Länge',
              notifier: st.previewSeconds,
              options: const [10, 15, 20, 30],
              format: (v) => '$v Sekunden',
            ),

            const _Header('Musik-Tempo'),
            _SwitchTile(
              title: 'Tempo-Regler anbieten',
              subtitle: 'Zeigt im Player einen Tempo-Button. Aus = komplett ausgeblendet, Musik läuft mit 1,0x.',
              notifier: st.musicSpeedFeature,
            ),
            if (st.musicSpeedFeature.value)
              _ActionTile(
                icon: Icons.edit_outlined,
                title: 'Schnellwahl-Tempi anpassen',
                subtitle: st.musicSpeedPresetList.map(formatSpeed).join('  '),
                onTap: () async {
                  final input = await showTextInputDialog(
                    context,
                    title: 'Schnellwahl-Tempi',
                    initial: st.musicSpeedPresetList.map((p) => formatSpeed(p).replaceAll('x', '')).join('  '),
                    hint: 'mit Leerzeichen trennen, z.B. 0,5  1  1,5  2',
                  );
                  if (input == null) return;
                  final values = AppSettings.parseSpeedList(input);
                  if (values.isEmpty) return;
                  st.setString(st.musicSpeedPresets, values.take(10).join(','));
                },
              ),

            const _Header('Kopfhörer-Steuerung (Ski-Modus)'),
            _SwitchTile(
              title: 'Kopfhörer-Steuerung anbieten',
              subtitle: 'Zeigt im Player einen Schalter dafür. Aus = komplett ausgeblendet.',
              notifier: st.headsetFeature,
            ),
            if (st.headsetFeature.value) ...[
              _SwitchTile(
                title: 'Modus jetzt aktiv',
                subtitle: 'Geht auch über den Kopfhörer-Schalter im Player',
                notifier: st.headsetModeOn,
              ),
              const Padding(
                padding: EdgeInsets.fromLTRB(16, 4, 16, 8),
                child: Text(
                  'Nur am Handy (Android), auch bei gesperrtem Bildschirm. '
                  'Einmal Lauter/Leiser ändert die Lautstärke der App – dreh die Handy-Lautstärke '
                  'vorher hoch. Schnell 2x tippen löst die Aktion aus.',
                  style: TextStyle(color: AppColors.textSecondary, fontSize: 13),
                ),
              ),
              _ChoiceTile(
                title: '2x Lauter',
                notifier: st.headsetVolUp2,
                options: _actions,
                format: headsetActionLabel,
              ),
              _ChoiceTile(
                title: '2x Leiser',
                notifier: st.headsetVolDown2,
                options: _actions,
                format: headsetActionLabel,
              ),
              _ChoiceTile(
                title: '1x Play-Taste',
                notifier: st.headsetPlay1,
                options: _actions,
                format: headsetActionLabel,
              ),
              _ChoiceTile(
                title: '2x Play-Taste',
                notifier: st.headsetPlay2,
                options: _actions,
                format: headsetActionLabel,
              ),
              _ChoiceTile(
                title: '3x Play-Taste',
                notifier: st.headsetPlay3,
                options: _actions,
                format: headsetActionLabel,
              ),
              _ChoiceTile(
                title: 'Zeit für Doppeltippen',
                notifier: st.headsetWindowMs,
                options: const [300, 400, 450, 500, 600, 800],
                format: (v) => '$v ms',
              ),
            ],

            if (NoisePauseService.instance.supported) ...[
              const _Header('Maschinen-Modus'),
              _SwitchTile(
                title: 'Maschinen-Modus anbieten',
                subtitle: 'Zeigt im Player ein Ohr-Symbol dafür. Aus = komplett ausgeblendet.',
                notifier: st.noiseFeature,
              ),
              if (st.noiseFeature.value) ...[
                const NoiseModeSwitch(),
                const Padding(
                  padding: EdgeInsets.fromLTRB(16, 4, 16, 8),
                  child: Text(
                    'Das Handy-Mikrofon hört auf laute Maschinen (z. B. Kreissäge). Ist es länger laut, '
                    'pausiert die Musik und läuft weiter, wenn es wieder leise ist. Komplett offline, '
                    'es wird nichts aufgenommen. Geht mit Kopfhörer und mit Box/Lautsprecher – '
                    'dafür am besten einmal anlernen.',
                    style: TextStyle(color: AppColors.textSecondary, fontSize: 13),
                  ),
                ),
                const NoiseLevelMeter(),
                _ActionTile(
                  icon: Icons.school_outlined,
                  title: 'Anlernen',
                  subtitle: st.noiseQuietDb.value == 0
                      ? 'Normalzustand + Maschine messen, Schwelle wird automatisch gesetzt'
                      : 'Zuletzt: normal ${formatDb(st.noiseQuietDb.value)}, '
                          'Maschine ${formatDb(st.noiseLoudDb.value)}',
                  onTap: () => showNoiseTrainingDialog(context),
                ),
                _ChoiceTile(
                  title: 'Schwelle (ab wann es laut ist)',
                  notifier: st.noiseThresholdDb,
                  options: const [-60, -55, -50, -45, -40, -35, -30, -27, -24, -21, -18, -15, -12, -9, -6],
                  format: formatDb,
                ),
                _ChoiceTile(
                  title: 'Wartezeit bis zur Pause',
                  notifier: st.noiseTriggerMs,
                  options: const [500, 1000, 1500, 2000, 3000, 5000],
                  format: (v) => '${v % 1000 == 0 ? v ~/ 1000 : (v / 1000).toString().replaceAll('.', ',')} s laut',
                ),
                _ChoiceTile(
                  title: 'Wartezeit bis es weitergeht',
                  notifier: st.noiseResumeMs,
                  options: const [1000, 2000, 3000, 4000, 6000, 10000, 15000, 30000],
                  format: (v) => '${v ~/ 1000} s leise',
                ),
                _ChoiceTile(
                  title: 'Längste Pause',
                  notifier: st.noiseMaxPauseMin,
                  options: const [0, 1, 2, 5, 10, 15, 30, 60],
                  format: (v) => v == 0
                      ? 'Unbegrenzt (geht immer von selbst weiter)'
                      : 'Nach $v Min. nicht mehr von selbst weiter',
                ),
                _ChoiceTile(
                  title: 'Beim Weiterspielen zurückspulen',
                  notifier: st.noiseRewindSec,
                  options: const [0, 2, 5, 10, 15, 30],
                  format: _sec,
                ),
              ],
            ],

            if (NoisePauseService.instance.supported) ...[
              const _Header('Werkstatt-Modus'),
              _SwitchTile(
                title: 'Werkstatt-Modus anbieten',
                subtitle: 'Pausiert, wenn DU sprichst – nicht, wenn andere reden. Zeigt im Player ein Sprech-Symbol.',
                notifier: st.voiceFeature,
              ),
              if (st.voiceFeature.value) ...[
                const VoiceModeSwitch(),
                const VoiceLiveStatus(),
                _ActionTile(
                  icon: Icons.school_outlined,
                  title: 'Stimme anlernen',
                  subtitle: st.voiceProfile.value.isEmpty
                      ? 'Umgebung, deine Stimme und andere aufnehmen (ca. 1 Minute)'
                      : 'Angelernt • zum Verbessern nochmal anlernen',
                  onTap: () => showVoiceTrainingDialog(context),
                ),
                const Padding(
                  padding: EdgeInsets.fromLTRB(16, 4, 16, 4),
                  child: Text(
                    'Erkennt dich an Lautstärke (deine Stimme ist am Handy am lautesten) und Klangfarbe. '
                    'Komplett offline, nichts wird aufgenommen oder gespeichert – nur Zahlen. '
                    'Handy beim Anlernen so tragen wie bei der Arbeit.',
                    style: TextStyle(color: AppColors.textSecondary, fontSize: 13),
                  ),
                ),
                _SwitchTile(
                  title: 'Zeitplan',
                  subtitle: 'Geht an bestimmten Tagen/Uhrzeiten von selbst an und aus. '
                      'Der Knopf im Player schaltet trotzdem jederzeit um (bis zum nächsten Wechsel).',
                  notifier: st.voiceScheduleOn,
                ),
                if (st.voiceScheduleOn.value) const VoiceScheduleEditor(),
                _ChoiceTile(
                  title: 'Lautstärke-Abstand',
                  notifier: st.voiceLevelMargin,
                  options: const [3, 5, 8, 10, 12, 15, 20],
                  format: (v) => 'Bis $v dB leiser als beim Anlernen'
                      '${v <= 5 ? ' (andere werden sicher ignoriert)' : v >= 12 ? ' (erkennt dich auch leise)' : ''}',
                ),
                _ChoiceTile(
                  title: 'Stimme muss passen',
                  notifier: st.voiceStrict,
                  options: const [0, 1, 2],
                  format: (v) => const ['Locker (pausiert öfter)', 'Normal', 'Streng (nur eindeutig du)'][v],
                ),
                _ChoiceTile(
                  title: 'Wartezeit bis es weitergeht',
                  notifier: st.voiceResumeMs,
                  options: const [2000, 3000, 5000, 8000, 10000, 15000, 30000],
                  format: (v) => '${v ~/ 1000} s nicht gesprochen',
                ),
                _ChoiceTile(
                  title: 'Längste Pause',
                  notifier: st.voiceMaxPauseMin,
                  options: const [0, 1, 2, 5, 10, 15, 30],
                  format: (v) => v == 0 ? 'Unbegrenzt' : 'Nach $v Min. nicht mehr von selbst weiter',
                ),
                _ChoiceTile(
                  title: 'Beim Weiterspielen zurückspulen',
                  notifier: st.voiceRewindSec,
                  options: const [0, 2, 5, 10],
                  format: _sec,
                ),
              ],
            ],

            const _Header('Playlist-Ansicht'),
            _ChoiceTile(
              title: 'Neue Songs einfügen',
              notifier: st.newSongsPosition,
              options: const [0, 1, 2],
              format: (v) => v == 0
                  ? 'Oben (neueste zuerst)'
                  : (v == 1 ? 'Unten (neueste zuletzt)' : 'Wie im Ordner (passende Stelle nach Dateiname)'),
            ),
            const Padding(
              padding: EdgeInsets.fromLTRB(16, 0, 16, 8),
              child: Text(
                'Gilt nur beim Hinzufügen. Danach bleibt die Reihenfolge so, wie du sie verschiebst.',
                style: TextStyle(color: AppColors.textSecondary, fontSize: 13),
              ),
            ),
            _SwitchTile(title: 'Songnummern anzeigen', notifier: st.showTrackNumbers),
            _SwitchTile(title: 'Cover anzeigen', notifier: st.showTrackCovers),
            _SwitchTile(title: 'Songdauer anzeigen', notifier: st.showDurations),
            _SwitchTile(
              title: 'Seitlicher Abschnitts-Balken',
              subtitle: 'Zum Springen zwischen Abschnitten',
              notifier: st.showSectionRail,
            ),

            const _Header('Musik-Bibliothek'),
            _SwitchTile(
              title: 'Beim Start nach neuen Songs suchen',
              subtitle: 'Durchsucht alle Playlist-Ordner automatisch',
              notifier: st.scanOnStart,
            ),
            _ActionTile(
              icon: Icons.sync,
              title: 'Jetzt alle Ordner scannen',
              onTap: () async {
                final messenger = ScaffoldMessenger.of(context);
                final n = await MusicScanner.scanAllPlaylists();
                messenger.showSnackBar(
                  SnackBar(content: Text(n == 0 ? 'Keine neuen Songs gefunden' : '$n neue Songs hinzugefügt')),
                );
              },
            ),
            _ActionTile(
              icon: Icons.image_outlined,
              title: 'Song-Cover neu einlesen',
              subtitle: 'Falls Cover fehlen oder sich geändert haben',
              onTap: () {
                CoverService.instance.rebuild();
                ScaffoldMessenger.of(context)
                    .showSnackBar(const SnackBar(content: Text('Cover werden im Hintergrund neu eingelesen')));
              },
            ),

            // ---------------- Hörbücher ----------------
            const _Header('Hörbücher'),
            _ChoiceTile(
              title: 'Zurückspulen um',
              notifier: st.bookSkipBack,
              options: const [5, 10, 15, 20, 30, 45, 60, 90, 120],
              format: _sec,
            ),
            _ChoiceTile(
              title: 'Vorspulen um',
              notifier: st.bookSkipForward,
              options: const [5, 10, 15, 20, 30, 45, 60, 90, 120],
              format: _sec,
            ),
            _ChoiceTile(
              title: 'Wiedergabe-Tempo',
              notifier: st.bookSpeedPct,
              options: speedOptions,
              format: formatSpeed,
              onSelected: (v) => AudiobookService.instance.setSpeed(v),
            ),
            _ChoiceTile(
              title: 'Beim Fortsetzen zurückspulen',
              notifier: st.bookRewindOnResume,
              options: const [0, 2, 3, 5, 10, 15, 30],
              format: _sec,
            ),

            const _Header('Hörbuch-Schlaf-Timer'),
            _ChoiceTile(
              title: 'Schlaf-Timer',
              notifier: st.bookSleepMinutes,
              options: [0, ...st.sleepPresetList, -1],
              format: _sleepLabel,
            ),
            _ActionTile(
              icon: Icons.edit_outlined,
              title: 'Timer-Zeiten anpassen',
              subtitle: st.sleepPresetList.map((m) => '$m').join(', ') + ' Minuten',
              onTap: () async {
                final input = await showTextInputDialog(
                  context,
                  title: 'Timer-Zeiten (Minuten)',
                  initial: st.sleepPresetList.join(', '),
                  hint: 'z.B. 5, 10, 15, 30, 45, 60',
                );
                if (input == null) return;
                final values = input
                    .split(RegExp(r'[,; ]+'))
                    .map((s) => int.tryParse(s.trim()))
                    .whereType<int>()
                    .where((v) => v > 0 && v <= 600)
                    .toSet()
                    .toList()
                  ..sort();
                if (values.isEmpty) return;
                st.setString(st.sleepPresets, values.join(','));
              },
            ),
            _SwitchTile(
              title: 'Schütteln verlängert den Timer',
              subtitle: 'Nur am Handy. Kurze Vibration als Bestätigung.',
              notifier: st.shakeToExtend,
            ),

            const _Header('Info'),
            const ListTile(
              title: Text('Version'),
              trailing: Text('0.3.0', style: TextStyle(color: AppColors.textSecondary)),
            ),
          ],
        ),
      ),
    );
  }
}

class _Header extends StatelessWidget {
  final String text;
  const _Header(this.text);

  @override
  Widget build(BuildContext context) => Padding(
        padding: const EdgeInsets.fromLTRB(16, 28, 16, 8),
        child: Text(text, style: const TextStyle(fontSize: 20, fontWeight: FontWeight.w800)),
      );
}

class _SwitchTile extends StatelessWidget {
  final String title;
  final String? subtitle;
  final ValueNotifier<bool> notifier;

  const _SwitchTile({required this.title, required this.notifier, this.subtitle});

  @override
  Widget build(BuildContext context) => SwitchListTile(
        title: Text(title, style: const TextStyle(fontSize: 16)),
        subtitle: subtitle == null
            ? null
            : Text(subtitle!, style: const TextStyle(color: AppColors.textSecondary, fontSize: 13)),
        value: notifier.value,
        activeTrackColor: AppColors.accent,
        onChanged: (v) => AppSettings.instance.setBool(notifier, v),
      );
}

class _ChoiceTile extends StatelessWidget {
  final String title;
  final ValueNotifier<int> notifier;
  final List<int> options;
  final String Function(int) format;
  final void Function(int)? onSelected;

  const _ChoiceTile({
    required this.title,
    required this.notifier,
    required this.options,
    required this.format,
    this.onSelected,
  });

  @override
  Widget build(BuildContext context) => ListTile(
        title: Text(title, style: const TextStyle(fontSize: 16)),
        subtitle: Text(format(notifier.value), style: const TextStyle(color: AppColors.accentLight)),
        trailing: const Icon(Icons.chevron_right, color: AppColors.textSecondary),
        onTap: () => showModalBottomSheet(
          context: context,
          useRootNavigator: true,
          isScrollControlled: true,
          builder: (ctx) => SafeArea(
            child: ConstrainedBox(
              constraints: BoxConstraints(maxHeight: MediaQuery.of(ctx).size.height * 0.8),
              child: SingleChildScrollView(
                child: Column(
                  mainAxisSize: MainAxisSize.min,
                  crossAxisAlignment: CrossAxisAlignment.start,
                  children: [
                    Padding(
                      padding: const EdgeInsets.fromLTRB(20, 20, 20, 8),
                      child: Text(title, style: const TextStyle(fontSize: 18, fontWeight: FontWeight.w800)),
                    ),
                    for (final o in options)
                      ListTile(
                        title: Text(format(o)),
                        trailing: o == notifier.value ? const Icon(Icons.check, color: AppColors.accentLight) : null,
                        onTap: () {
                          if (onSelected != null) {
                            onSelected!(o);
                          } else {
                            AppSettings.instance.setInt(notifier, o);
                          }
                          Navigator.pop(ctx);
                        },
                      ),
                    const SizedBox(height: 8),
                  ],
                ),
              ),
            ),
          ),
        ),
      );
}

class _ActionTile extends StatelessWidget {
  final IconData icon;
  final String title;
  final String? subtitle;
  final VoidCallback onTap;

  const _ActionTile({required this.icon, required this.title, required this.onTap, this.subtitle});

  @override
  Widget build(BuildContext context) => ListTile(
        leading: Icon(icon, color: AppColors.textSecondary),
        title: Text(title, style: const TextStyle(fontSize: 16)),
        subtitle: subtitle == null
            ? null
            : Text(subtitle!, style: const TextStyle(color: AppColors.textSecondary, fontSize: 13)),
        onTap: onTap,
      );
}


/// PC: welche Playlist beim Start geöffnet wird
class _StartPlaylistTile extends StatelessWidget {
  const _StartPlaylistTile();

  @override
  Widget build(BuildContext context) {
    final st = AppSettings.instance;
    return FutureBuilder<List<Map<String, dynamic>>>(
      future: DatabaseHelper.instance.getPlaylists(),
      builder: (context, snap) {
        final pls = snap.data ?? const [];
        final items = <DropdownMenuItem<int>>[
          const DropdownMenuItem(value: -1, child: Text('Automatisch: Lieblingssongs')),
          const DropdownMenuItem(value: 0, child: Text('Keine')),
          for (final p in pls)
            DropdownMenuItem(
              value: p['id'] as int,
              child: Text(p['name'] as String, maxLines: 1, overflow: TextOverflow.ellipsis),
            ),
        ];
        var v = st.pcStartPlaylist.value;
        if (!items.any((i) => i.value == v)) v = -1;
        return ListTile(
          title: const Text('Beim Start öffnen'),
          subtitle: const Text('Diese Playlist ist nach dem Hochfahren direkt offen'),
          trailing: ConstrainedBox(
            constraints: const BoxConstraints(maxWidth: 280),
            child: DropdownButton<int>(
              value: v,
              isExpanded: true,
              items: items,
              onChanged: (n) {
                if (n != null) st.setInt(st.pcStartPlaylist, n);
              },
            ),
          ),
        );
      },
    );
  }
}
