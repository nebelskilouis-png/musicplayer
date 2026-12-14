import 'package:flutter/material.dart';
import '../services/noise_pause.dart';
import '../services/settings_service.dart';
import '../theme.dart';

String formatDb(num db) => '${db.round()} dB';

/// Schalter „Modus jetzt aktiv“ – fragt beim Einschalten nach dem Mikrofon.
class NoiseModeSwitch extends StatelessWidget {
  const NoiseModeSwitch({super.key});

  @override
  Widget build(BuildContext context) {
    final st = AppSettings.instance;
    return SwitchListTile(
      title: const Text('Modus jetzt aktiv', style: TextStyle(fontSize: 16)),
      subtitle: const Text('Geht auch über das Ohr-Symbol im Player',
          style: TextStyle(color: AppColors.textSecondary, fontSize: 13)),
      value: st.noiseModeOn.value,
      activeTrackColor: AppColors.accent,
      onChanged: (v) async {
        final messenger = ScaffoldMessenger.of(context);
        final err = await NoisePauseService.instance.setModeOn(v);
        if (err != null) messenger.showSnackBar(SnackBar(content: Text(err)));
      },
    );
  }
}

/// Live-Anzeige: aktueller Pegel und Schwelle als Balken.
class NoiseLevelMeter extends StatelessWidget {
  const NoiseLevelMeter({super.key});

  static const _min = -80.0;
  static const _max = 0.0;

  double _frac(double db) => ((db - _min) / (_max - _min)).clamp(0.0, 1.0).toDouble();

  @override
  Widget build(BuildContext context) {
    final n = NoisePauseService.instance;
    final st = AppSettings.instance;
    return ListenableBuilder(
      listenable: Listenable.merge([n.level, n.error, n.pausedByNoise, st.noiseThresholdDb]),
      builder: (context, _) {
        final db = n.level.value;
        final thr = st.noiseThresholdDb.value.toDouble();
        final loud = db != null && db >= thr;
        String status;
        if (n.error.value != null) {
          status = n.error.value!;
        } else if (db == null) {
          status = 'Misst gerade nicht (Modus aus)';
        } else if (n.pausedByNoise.value) {
          status = 'Jetzt: ${formatDb(db)} • wegen Lärm pausiert';
        } else {
          status = 'Jetzt: ${formatDb(db)}${loud ? ' • laut' : ''}';
        }
        return Padding(
          padding: const EdgeInsets.fromLTRB(16, 4, 16, 12),
          child: Column(
            crossAxisAlignment: CrossAxisAlignment.start,
            children: [
              Text(status, style: const TextStyle(color: AppColors.textSecondary, fontSize: 13)),
              const SizedBox(height: 8),
              LayoutBuilder(builder: (context, c) {
                final w = c.maxWidth;
                return SizedBox(
                  height: 14,
                  child: Stack(children: [
                    Container(
                      decoration: BoxDecoration(color: AppColors.elevated, borderRadius: BorderRadius.circular(7)),
                    ),
                    AnimatedContainer(
                      duration: const Duration(milliseconds: 100),
                      width: db == null ? 0 : w * _frac(db),
                      decoration: BoxDecoration(
                        color: loud ? Colors.orangeAccent : AppColors.accentLight,
                        borderRadius: BorderRadius.circular(7),
                      ),
                    ),
                    Positioned(
                      left: w < 4 ? 0.0 : (w * _frac(thr) - 1).clamp(0.0, w - 2).toDouble(),
                      top: 0,
                      bottom: 0,
                      child: Container(width: 2, color: Colors.white),
                    ),
                  ]),
                );
              }),
              const SizedBox(height: 4),
              Text('Weißer Strich = Schwelle (${formatDb(thr)})',
                  style: const TextStyle(color: AppColors.textMuted, fontSize: 12)),
            ],
          ),
        );
      },
    );
  }
}

/// Anlernen in 2 Schritten: Normalzustand, dann Maschine an.
Future<void> showNoiseTrainingDialog(BuildContext context) => showDialog(
      context: context,
      barrierDismissible: false,
      builder: (_) => const _NoiseTrainingDialog(),
    );

class _NoiseTrainingDialog extends StatefulWidget {
  const _NoiseTrainingDialog();

  @override
  State<_NoiseTrainingDialog> createState() => _NoiseTrainingDialogState();
}

class _NoiseTrainingDialogState extends State<_NoiseTrainingDialog> {
  static const _seconds = 5;
  int _step = 0; // 0 = Normal, 1 = Maschine, 2 = fertig
  bool _running = false;
  double? _quiet;
  double? _loud;
  String? _error;

  Future<void> _measure() async {
    setState(() {
      _running = true;
      _error = null;
    });
    final v = await NoisePauseService.instance
        .measure(const Duration(seconds: _seconds), loud: _step == 1);
    if (!mounted) return;
    setState(() {
      _running = false;
      if (v == null) {
        _error = NoisePauseService.instance.error.value ?? 'Messung hat nicht geklappt – Mikrofon erlaubt?';
        return;
      }
      if (_step == 0) {
        _quiet = v;
        _step = 1;
      } else {
        _loud = v;
        _step = 2;
      }
    });
  }

  void _save() {
    final st = AppSettings.instance;
    final q = _quiet!, l = _loud!;
    st.setInt(st.noiseQuietDb, q.round());
    st.setInt(st.noiseLoudDb, l.round());
    st.setInt(st.noiseThresholdDb, NoisePauseService.thresholdFrom(q, l));
    Navigator.pop(context);
  }

  @override
  Widget build(BuildContext context) {
    final tooClose = _step == 2 && _loud! - _quiet! < 6;
    String text;
    switch (_step) {
      case 0:
        text = 'Schritt 1 von 2: Normalzustand\n\n'
            'Leg das Handy dahin, wo es beim Arbeiten immer liegt. Lass die Musik laufen wie sonst '
            '(Box oder Kopfhörer), aber ohne Maschine. Dann auf „Messen“ – dauert $_seconds Sekunden.';
      case 1:
        text = 'Schritt 2 von 2: Maschine\n\n'
            'Normal: ${formatDb(_quiet!)}\n\n'
            'Jetzt die Maschine anmachen (z. B. Kreissäge), Musik weiterlaufen lassen, '
            'dann auf „Messen“.';
      default:
        {
        final thr = NoisePauseService.thresholdFrom(_quiet!, _loud!);
        text = 'Fertig!\n\n'
            'Normal: ${formatDb(_quiet!)}\n'
            'Maschine: ${formatDb(_loud!)}\n'
            'Neue Schwelle: ${formatDb(thr)}'
            '${tooClose ? '\n\nAchtung: Maschine ist kaum lauter als normal. Handy näher an die Maschine legen '
                'oder Musik leiser machen und nochmal anlernen.' : ''}';
        }
    }
    return AlertDialog(
      title: const Text('Maschinen-Modus anlernen'),
      content: Column(
        mainAxisSize: MainAxisSize.min,
        crossAxisAlignment: CrossAxisAlignment.start,
        children: [
          Text(text),
          if (_running) ...[
            const SizedBox(height: 16),
            const LinearProgressIndicator(),
            const SizedBox(height: 12),
            ValueListenableBuilder<double?>(
              valueListenable: NoisePauseService.instance.level,
              builder: (context, db, _) => Text(db == null ? 'Startet …' : 'Jetzt: ${formatDb(db)}',
                  style: const TextStyle(color: AppColors.textSecondary)),
            ),
          ],
          if (_error != null) ...[
            const SizedBox(height: 12),
            Text(_error!, style: const TextStyle(color: Colors.redAccent)),
          ],
        ],
      ),
      actions: [
        TextButton(
          onPressed: _running ? null : () => Navigator.pop(context),
          child: const Text('Abbrechen'),
        ),
        if (_step < 2)
          FilledButton(
            onPressed: _running ? null : _measure,
            child: Text(_running ? 'Misst …' : 'Messen'),
          )
        else ...[
          TextButton(
            onPressed: () => setState(() {
              _step = 0;
              _quiet = null;
              _loud = null;
            }),
            child: const Text('Nochmal'),
          ),
          FilledButton(onPressed: _save, child: const Text('Übernehmen')),
        ],
      ],
    );
  }
}
