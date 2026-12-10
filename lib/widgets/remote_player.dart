import 'package:flutter/material.dart';

import '../screens/sync_screen.dart';
import '../services/audio_player_service.dart';
import '../services/auto_sync.dart';
import '../services/settings_service.dart';
import '../services/remote_control.dart';
import '../services/sync_service.dart';
import '../theme.dart';

/// "Wo spielt die Musik?" – Tonausgabe hier oder auf dem gekoppelten Gerät.
/// Mit dem anderen Gerät als Ausgabe bilden beide ein System (wie Spotify Connect):
/// gleiche Warteschlange, Play/Pause, Song, Zufall, Wiederholen – von beiden Seiten bedienbar.
class PlaybackTargetSection extends StatelessWidget {
  /// Nach einer Auswahl (z.B. Menü schließen)
  final VoidCallback? onDone;
  const PlaybackTargetSection({super.key, this.onDone});

  @override
  Widget build(BuildContext context) {
    final rc = RemoteControl.instance;
    final link = KobaltLink.instance;
    final isPhone = SyncProtocol.isPhone;
    return ListenableBuilder(
      listenable: Listenable.merge([rc.remote, rc.asOutput, link.peer, AppSettings.instance.linkAutoJoin]),
      builder: (context, _) {
        final pr = link.peer.value;
        final onPeer = rc.remote.value;
        final other = pr?.isPhone == true ? 'Handy' : 'PC';
        return Column(
          mainAxisSize: MainAxisSize.min,
          crossAxisAlignment: CrossAxisAlignment.start,
          children: [
            const Padding(
              padding: EdgeInsets.fromLTRB(20, 16, 20, 4),
              child: Text('Wo spielt die Musik?', style: TextStyle(fontSize: 18, fontWeight: FontWeight.w800)),
            ),
            ListTile(
              leading: Icon(isPhone ? Icons.smartphone : Icons.computer,
                  color: onPeer ? AppColors.textSecondary : AppColors.accentLight),
              title: Text(isPhone ? 'Dieses Handy' : 'Dieser PC'),
              subtitle: Text(
                  rc.asOutput.value
                      ? 'Spielt hier – das $other steuert mit'
                      : (onPeer ? 'Musik hierher holen' : 'Spielt hier'),
                  style: const TextStyle(color: AppColors.textSecondary, fontSize: 12)),
              trailing: onPeer ? null : const Icon(Icons.check, color: AppColors.accentLight),
              onTap: () {
                onDone?.call();
                rc.outputHere();
              },
            ),
            if (pr == null)
              ListTile(
                leading: const Icon(Icons.link, color: AppColors.textSecondary),
                title: Text(isPhone ? 'Mit dem PC koppeln…' : 'Mit dem Handy koppeln…'),
                subtitle: const Text('Einmalig – danach kannst du das andere Gerät als Tonausgabe wählen',
                    style: TextStyle(color: AppColors.textSecondary, fontSize: 12)),
                onTap: () {
                  onDone?.call();
                  Navigator.of(context, rootNavigator: true)
                      .push(MaterialPageRoute(builder: (_) => const LinkScreen()));
                },
              )
            else
              ListTile(
                leading: Icon(pr.isPhone ? Icons.smartphone : Icons.computer,
                    color: onPeer ? AppColors.accentLight : AppColors.textSecondary),
                title: Text('${pr.kind} (${pr.name})'),
                subtitle: Text(
                    onPeer
                        ? 'Ton kommt vom $other – hier steuerst du alles mit'
                        : (AudioPlayerService.instance.currentTrack != null
                            ? 'Musik dort weiterspielen, beide steuern gemeinsam'
                            : 'Ton vom $other, beide steuern gemeinsam'),
                    style: const TextStyle(color: AppColors.textSecondary, fontSize: 12)),
                trailing: onPeer ? const Icon(Icons.check, color: AppColors.accentLight) : null,
                onTap: () {
                  onDone?.call();
                  rc.outputOnPeer();
                },
              ),
            if (onPeer)
              ListTile(
                leading: const Icon(Icons.link_off, color: AppColors.textSecondary),
                title: const Text('Nicht mehr mitsteuern'),
                subtitle: Text('Musik läuft am $other weiter, hier bist du wieder unabhängig',
                    style: const TextStyle(color: AppColors.textSecondary, fontSize: 12)),
                onTap: () {
                  onDone?.call();
                  rc.leave(stopPeer: false);
                },
              ),
            if (rc.asOutput.value)
              ListTile(
                leading: const Icon(Icons.link_off, color: AppColors.textSecondary),
                title: Text('$other nicht mehr mitsteuern lassen'),
                subtitle: const Text('Beide Geräte spielen wieder unabhängig',
                    style: TextStyle(color: AppColors.textSecondary, fontSize: 12)),
                onTap: () {
                  onDone?.call();
                  rc.leave(stopPeer: false);
                },
              ),
            if (pr != null)
              SwitchListTile(
                secondary: const Icon(Icons.sync_alt, color: AppColors.textSecondary),
                title: const Text('Automatisch mitsteuern'),
                subtitle: Text(
                    'Spielt eins der Geräte Musik und das andere nicht, steuert das andere von selbst mit '
                    '(z. B. Handy spielt, am $other pausieren)',
                    style: const TextStyle(color: AppColors.textSecondary, fontSize: 12)),
                value: AppSettings.instance.linkAutoJoin.value,
                onChanged: (v) => AppSettings.instance.setBool(AppSettings.instance.linkAutoJoin, v),
              ),
          ],
        );
      },
    );
  }
}

/// Auswahl als Menü von unten (PC-Leiste)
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

/// Kleiner Hinweis, wohin der Ton gerade geht (PC-Leiste)
class LinkedOutputLabel extends StatelessWidget {
  const LinkedOutputLabel({super.key});

  @override
  Widget build(BuildContext context) {
    final rc = RemoteControl.instance;
    return ListenableBuilder(
      listenable: Listenable.merge([rc.remote, rc.asOutput, rc.online]),
      builder: (context, _) {
        if (!rc.linked) return const SizedBox.shrink();
        final color = rc.online.value ? AppColors.accentLight : Colors.orangeAccent;
        final text = !rc.online.value
            ? '${rc.peerLabel} antwortet nicht'
            : (rc.remote.value ? 'Spielt auf: ${rc.peerLabel}' : '${rc.peerLabel} steuert mit');
        return Padding(
          padding: const EdgeInsets.only(right: 4),
          child: Text(text,
              maxLines: 1,
              overflow: TextOverflow.ellipsis,
              style: TextStyle(fontSize: 12, fontWeight: FontWeight.w700, color: color)),
        );
      },
    );
  }
}

/// Meldungen der gemeinsamen Wiedergabe als Snackbar zeigen
class LinkMessageListener extends StatefulWidget {
  final Widget child;
  const LinkMessageListener({super.key, required this.child});

  @override
  State<LinkMessageListener> createState() => _LinkMessageListenerState();
}

class _LinkMessageListenerState extends State<LinkMessageListener> {
  final rc = RemoteControl.instance;

  @override
  void initState() {
    super.initState();
    rc.message.addListener(_show);
    AutoSync.instance.message.addListener(_showSync);
  }

  void _showSync() {
    final m = AutoSync.instance.message.value;
    if (m == null || !mounted) return;
    AutoSync.instance.message.value = null;
    ScaffoldMessenger.maybeOf(context)?.showSnackBar(SnackBar(content: Text(m)));
  }

  @override
  void dispose() {
    rc.message.removeListener(_show);
    AutoSync.instance.message.removeListener(_showSync);
    super.dispose();
  }

  void _show() {
    final m = rc.message.value;
    if (m == null || !mounted) return;
    rc.message.value = null;
    ScaffoldMessenger.maybeOf(context)?.showSnackBar(SnackBar(content: Text(m)));
  }

  @override
  Widget build(BuildContext context) => widget.child;
}
