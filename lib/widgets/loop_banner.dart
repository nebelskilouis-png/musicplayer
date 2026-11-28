import 'package:flutter/material.dart';
import '../services/audio_player_service.dart';
import '../theme.dart';

/// Leiste über dem Mini-Player, solange eine Schleife läuft.
class LoopBanner extends StatelessWidget {
  const LoopBanner({super.key});

  @override
  Widget build(BuildContext context) {
    final s = AudioPlayerService.instance;
    return ValueListenableBuilder<int?>(
      valueListenable: s.loopSongCount,
      builder: (context, n, _) {
        if (n == null) return const SizedBox.shrink();
        return Material(
          color: AppColors.accent.withValues(alpha: 0.35),
          child: Padding(
            padding: const EdgeInsets.fromLTRB(12, 2, 4, 2),
            child: Row(
              children: [
                const Icon(Icons.repeat, size: 18, color: AppColors.accentLight),
                const SizedBox(width: 8),
                Expanded(
                  child: Text('Schleife: $n ${n == 1 ? 'Song' : 'Songs'}',
                      style: const TextStyle(fontSize: 13, fontWeight: FontWeight.w600)),
                ),
                TextButton(
                  onPressed: () => s.endLoop(),
                  child: const Text('Beenden'),
                ),
              ],
            ),
          ),
        );
      },
    );
  }
}
