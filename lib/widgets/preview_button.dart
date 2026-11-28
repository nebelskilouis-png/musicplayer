import 'package:flutter/material.dart';
import '../services/preview_service.dart';
import '../theme.dart';

/// Kleiner Knopf: Song kurz anhören (ab dem Höhepunkt). Nochmal tippen = stopp.
class PreviewButton extends StatelessWidget {
  final String path;
  final int durationMs;
  const PreviewButton({super.key, required this.path, this.durationMs = 0});

  @override
  Widget build(BuildContext context) {
    final pv = PreviewService.instance;
    return ValueListenableBuilder<String?>(
      valueListenable: pv.current,
      builder: (context, cur, _) {
        final on = cur == path;
        return IconButton(
          tooltip: on ? 'Vorschau stoppen' : 'Vorschau anhören',
          onPressed: () => pv.toggle(path, durationMs: durationMs),
          icon: on
              ? ValueListenableBuilder<double>(
                  valueListenable: pv.progress,
                  builder: (context, v, _) => SizedBox(
                    width: 26,
                    height: 26,
                    child: Stack(
                      alignment: Alignment.center,
                      children: [
                        CircularProgressIndicator(
                          value: v,
                          strokeWidth: 2.5,
                          color: AppColors.accentLight,
                          backgroundColor: Colors.white12,
                        ),
                        const Icon(Icons.stop, size: 16, color: AppColors.accentLight),
                      ],
                    ),
                  ),
                )
              : const Icon(Icons.headphones_outlined, color: AppColors.textSecondary, size: 22),
        );
      },
    );
  }
}
