import 'package:flutter/material.dart';
import '../services/noise_pause.dart';
import '../services/settings_service.dart';
import '../services/voice_pause.dart';
import '../theme.dart';

/// Schalter für den Maschinen-Modus im Player. Unsichtbar, wenn die Funktion in den Einstellungen aus ist.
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
          tooltip: on ? 'Maschinen-Modus ausschalten' : 'Maschinen-Modus einschalten',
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
                      ? 'Maschinen-Modus an • pausiert bei lauten Maschinen, läuft danach weiter'
                      : 'Maschinen-Modus aus')),
            ));
          },
        );
      },
    );
  }
}

/// Knopf für den Werkstatt-Modus (pausiert, wenn du sprichst). Unsichtbar, wenn in den Einstellungen aus.
class VoicePauseToggle extends StatelessWidget {
  const VoicePauseToggle({super.key});

  @override
  Widget build(BuildContext context) {
    final st = AppSettings.instance;
    final v = VoicePauseService.instance;
    if (!v.supported) return const SizedBox.shrink();
    return ListenableBuilder(
      listenable: Listenable.merge([st.voiceFeature, v.isOn, v.pausedByVoice]),
      builder: (context, _) {
        if (!st.voiceFeature.value) return const SizedBox.shrink();
        final on = v.isOn.value;
        final paused = on && v.pausedByVoice.value;
        return IconButton(
          tooltip: on ? 'Werkstatt-Modus ausschalten' : 'Werkstatt-Modus einschalten',
          icon: Icon(
            on ? Icons.record_voice_over : Icons.voice_over_off,
            color: paused ? Colors.orangeAccent : (on ? AppColors.accentLight : Colors.white70),
          ),
          onPressed: () async {
            final messenger = ScaffoldMessenger.of(context);
            final err = await v.toggle();
            messenger.hideCurrentSnackBar();
            messenger.showSnackBar(SnackBar(
              duration: const Duration(seconds: 3),
              content: Text(err ??
                  (v.isOn.value
                      ? 'Werkstatt-Modus an • pausiert, wenn du sprichst • ${v.describe()}'
                      : 'Werkstatt-Modus aus • ${v.describe()}')),
            ));
          },
        );
      },
    );
  }
}
