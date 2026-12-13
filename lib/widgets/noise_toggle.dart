import 'package:flutter/material.dart';
import '../services/noise_pause.dart';
import '../services/settings_service.dart';
import '../theme.dart';

/// Schalter für die Lärm-Pause im Player. Unsichtbar, wenn die Funktion in den Einstellungen aus ist.
class NoisePauseToggle extends StatelessWidget {
  const NoisePauseToggle({super.key});

  @override
  Widget build(BuildContext context) {
    final st = AppSettings.instance;
    final n = NoisePauseService.instance;
    if (!n.supported) return const SizedBox.shrink();
    return ListenableBuilder(
      listenable: Listenable.merge([st.noiseFeature, st.noiseModeOn, n.pausedByNoise]),
      builder: (context, _) {
        if (!st.noiseFeature.value) return const SizedBox.shrink();
        final on = st.noiseModeOn.value;
        final paused = on && n.pausedByNoise.value;
        return IconButton(
          tooltip: on ? 'Lärm-Pause ausschalten' : 'Lärm-Pause einschalten',
          icon: Icon(
            paused ? Icons.hearing : (on ? Icons.hearing : Icons.hearing_disabled),
            color: paused ? Colors.orangeAccent : (on ? AppColors.accentLight : Colors.white70),
          ),
          onPressed: () async {
            final messenger = ScaffoldMessenger.of(context);
            final err = await n.setModeOn(!on);
            messenger.hideCurrentSnackBar();
            messenger.showSnackBar(SnackBar(
              duration: const Duration(seconds: 3),
              content: Text(err ??
                  (!on
                      ? 'Lärm-Pause an • pausiert bei lauten Maschinen, läuft danach weiter'
                      : 'Lärm-Pause aus')),
            ));
          },
        );
      },
    );
  }
}
