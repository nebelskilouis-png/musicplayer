import 'dart:async';
import 'package:flutter/material.dart';
import '../services/settings_service.dart';
import '../services/voice_pause.dart';
import '../theme.dart';

const _dayNames = ['Mo', 'Di', 'Mi', 'Do', 'Fr', 'Sa', 'So'];

String _hm(int min) => '${(min ~/ 60).toString().padLeft(2, '0')}:${(min % 60).toString().padLeft(2, '0')}';

/// Schalter „Jetzt an“ mit Anzeige, bis wann (Zeitplan / von Hand).
class VoiceModeSwitch extends StatefulWidget {
  const VoiceModeSwitch({super.key});

  @override
  State<VoiceModeSwitch> createState() => _VoiceModeSwitchState();
}

class _VoiceModeSwitchState extends State<VoiceModeSwitch> {
  Timer? _t;

  @override
  void initState() {
    super.initState();
    _t = Timer.periodic(const Duration(seconds: 30), (_) => mounted ? setState(() {}) : null);
  }

  @override
  void dispose() {
    _t?.cancel();
    super.dispose();
  }

  @override
  Widget build(BuildContext context) {
    final v = VoicePauseService.instance;
    return ValueListenableBuilder<bool>(
      valueListenable: v.isOn,
      builder: (context, on, _) => SwitchListTile(
        title: const Text('Jetzt an', style: TextStyle(fontSize: 16)),
        subtitle: Text('${v.describe()}\nGeht auch über das Sprech-Symbol im Player',
            style: const TextStyle(color: AppColors.textSecondary, fontSize: 13)),
        value: on,
        activeTrackColor: AppColors.accent,
        onChanged: (_) async {
          final messenger = ScaffoldMessenger.of(context);
          final err = await v.toggle();
          if (err != null) messenger.showSnackBar(SnackBar(content: Text(err)));
          if (mounted) setState(() {});
        },
      ),
    );
  }
}

/// Live: was hört der Modus gerade? Zum Ausprobieren.
class VoiceLiveStatus extends StatelessWidget {
  const VoiceLiveStatus({super.key});

  @override
  Widget build(BuildContext context) {
    final v = VoicePauseService.instance;
    return ListenableBuilder(
      listenable: Listenable.merge([v.heard, v.isOn, v.pausedByVoice, AppSettings.instance.voiceProfile]),
      builder: (context, _) {
        String text;
        Color color = AppColors.textSecondary;
        if (AppSettings.instance.voiceProfile.value.isEmpty) {
          text = 'Noch nicht angelernt – erst „Stimme anlernen“';
          color = Colors.orangeAccent;
        } else if (!v.isOn.value) {
          text = 'Hört gerade nicht zu (Modus aus)';
        } else {
          switch (v.heard.value) {
            case 'du':
              text = '🗣  Du sprichst';
              color = AppColors.accentLight;
            case 'andere':
              text = '👥  Jemand anderes / zu leise – wird ignoriert';
            case 'laut':
              text = '🔊  Geräusch, keine Sprache';
            default:
              text = '…  Still';
          }
          if (v.pausedByVoice.value) text += '  •  pausiert';
        }
        return Padding(
          padding: const EdgeInsets.fromLTRB(16, 2, 16, 10),
          child: Text(text, style: TextStyle(color: color, fontSize: 14, fontWeight: FontWeight.w600)),
        );
      },
    );
  }
}

/// Zeitplan: Zeiträume mit Wochentagen und Uhrzeit.
class VoiceScheduleEditor extends StatelessWidget {
  const VoiceScheduleEditor({super.key});

  Future<void> _edit(BuildContext context, int? index) async {
    final v = VoicePauseService.instance;
    final list = v.slots;
    final slot = index == null ? const VoiceSlot({1, 2, 3, 4, 5}, 7 * 60, 16 * 60) : list[index];
    final res = await showDialog<Object>(context: context, builder: (_) => _SlotDialog(slot: slot, canDelete: index != null));
    if (res == null) return;
    if (res == 'delete') {
      list.removeAt(index!);
    } else if (res is VoiceSlot) {
      if (index == null) {
        list.add(res);
      } else {
        list[index] = res;
      }
    }
    v.saveSlots(list);
  }

  @override
  Widget build(BuildContext context) {
    final st = AppSettings.instance;
    return ListenableBuilder(
      listenable: st.voiceSchedule,
      builder: (context, _) {
        final list = VoicePauseService.instance.slots;
        return Column(children: [
          for (int i = 0; i < list.length; i++)
            ListTile(
              contentPadding: const EdgeInsets.only(left: 32, right: 16),
              leading: const Icon(Icons.schedule, color: AppColors.textSecondary),
              title: Text('${_hm(list[i].from)} – ${_hm(list[i].to)}', style: const TextStyle(fontSize: 16)),
              subtitle: Text(
                  [for (int d = 1; d <= 7; d++) if (list[i].days.contains(d)) _dayNames[d - 1]].join(', '),
                  style: const TextStyle(color: AppColors.textSecondary, fontSize: 13)),
              trailing: const Icon(Icons.edit_outlined, size: 20),
              onTap: () => _edit(context, i),
            ),
          ListTile(
            contentPadding: const EdgeInsets.only(left: 32, right: 16),
            leading: const Icon(Icons.add, color: AppColors.accentLight),
            title: const Text('Zeitraum hinzufügen', style: TextStyle(color: AppColors.accentLight)),
            onTap: () => _edit(context, null),
          ),
        ]);
      },
    );
  }
}

class _SlotDialog extends StatefulWidget {
  final VoiceSlot slot;
  final bool canDelete;
  const _SlotDialog({required this.slot, required this.canDelete});

  @override
  State<_SlotDialog> createState() => _SlotDialogState();
}

class _SlotDialogState extends State<_SlotDialog> {
  late Set<int> _days = {...widget.slot.days};
  late int _from = widget.slot.from;
  late int _to = widget.slot.to;

  Future<void> _pick(bool from) async {
    final cur = from ? _from : _to;
    final t = await showTimePicker(
      context: context,
      initialTime: TimeOfDay(hour: cur ~/ 60, minute: cur % 60),
      builder: (context, child) =>
          MediaQuery(data: MediaQuery.of(context).copyWith(alwaysUse24HourFormat: true), child: child!),
    );
    if (t == null) return;
    setState(() {
      if (from) {
        _from = t.hour * 60 + t.minute;
      } else {
        _to = t.hour * 60 + t.minute;
      }
    });
  }

  @override
  Widget build(BuildContext context) {
    return AlertDialog(
      title: const Text('Zeitraum'),
      content: Column(mainAxisSize: MainAxisSize.min, crossAxisAlignment: CrossAxisAlignment.start, children: [
        Wrap(spacing: 6, runSpacing: 6, children: [
          for (int d = 1; d <= 7; d++)
            FilterChip(
              label: Text(_dayNames[d - 1]),
              selected: _days.contains(d),
              selectedColor: AppColors.accent,
              showCheckmark: false,
              onSelected: (v) => setState(() => v ? _days.add(d) : _days.remove(d)),
            ),
        ]),
        const SizedBox(height: 16),
        Row(children: [
          Expanded(child: OutlinedButton(onPressed: () => _pick(true), child: Text('Von ${_hm(_from)}'))),
          const SizedBox(width: 8),
          Expanded(child: OutlinedButton(onPressed: () => _pick(false), child: Text('Bis ${_hm(_to)}'))),
        ]),
        if (_to <= _from)
          const Padding(
            padding: EdgeInsets.only(top: 8),
            child: Text('Geht über Mitternacht', style: TextStyle(color: AppColors.textSecondary, fontSize: 12)),
          ),
      ]),
      actions: [
        if (widget.canDelete)
          TextButton(
            onPressed: () => Navigator.pop(context, 'delete'),
            child: const Text('Löschen', style: TextStyle(color: Colors.redAccent)),
          ),
        TextButton(onPressed: () => Navigator.pop(context), child: const Text('Abbrechen')),
        FilledButton(
          onPressed: _days.isEmpty || _from == _to ? null : () => Navigator.pop(context, VoiceSlot(_days, _from, _to)),
          child: const Text('Speichern'),
        ),
      ],
    );
  }
}

/// Anlernen: 1. Umgebung, 2. du sprichst, 3. (optional) andere sprechen.
Future<void> showVoiceTrainingDialog(BuildContext context) => showDialog(
      context: context,
      barrierDismissible: false,
      builder: (_) => const _VoiceTrainingDialog(),
    );

class _VoiceTrainingDialog extends StatefulWidget {
  const _VoiceTrainingDialog();

  @override
  State<_VoiceTrainingDialog> createState() => _VoiceTrainingDialogState();
}

class _VoiceTrainingDialogState extends State<_VoiceTrainingDialog> {
  static const _readText =
      'Heute bauen wir in der Werkstatt einen Schrank aus Eiche. Zuerst schneiden wir die Platten '
      'auf der Formatkreissäge zu, dann fräsen wir die Nuten für die Rückwand. Danach wird alles '
      'geschliffen, verleimt und mit Zwingen gespannt. Morgen kommen die Türen und die Beschläge dran. '
      'Kannst du mir mal den Akkuschrauber geben? Und wo ist eigentlich der Zollstock?';

  int _step = 0; // 0 Umgebung, 1 du, 2 andere, 3 fertig
  bool _running = false;
  int _left = 0;
  Timer? _tick;
  String? _error;
  List<(double, List<double>)>? _amb, _own, _other;
  VoiceProfile? _profile;
  (double, double)? _test;

  int get _seconds => _step == 0 ? 6 : 20;

  @override
  void dispose() {
    _tick?.cancel();
    super.dispose();
  }

  Future<void> _record() async {
    setState(() {
      _running = true;
      _error = null;
      _left = _seconds;
    });
    _tick = Timer.periodic(const Duration(seconds: 1), (_) => mounted ? setState(() => _left--) : null);
    final r = await VoicePauseService.instance.record(Duration(seconds: _seconds));
    _tick?.cancel();
    if (!mounted) return;
    setState(() {
      _running = false;
      if (r == null) {
        _error = 'Aufnahme hat nicht geklappt – Mikrofon erlaubt?';
        return;
      }
      switch (_step) {
        case 0:
          _amb = r;
          _step = 1;
        case 1:
          _own = r;
          _step = 2;
        case 2:
          _other = r;
          _finish();
      }
    });
  }

  void _finish() {
    final (p, err) = VoicePauseService.buildProfile(ambient: _amb!, own: _own!, other: _other);
    if (p == null) {
      _error = err;
      _step = 1; // nochmal sprechen
      return;
    }
    _profile = p;
    _test = VoicePauseService.instance.testProfile(p, _own!, _other);
    _step = 3;
  }

  String _pct(double v) => '${(v * 100).round()} %';

  @override
  Widget build(BuildContext context) {
    Widget body;
    switch (_step) {
      case 0:
        body = const Text('Schritt 1 von 3: Umgebung\n\n'
            'Trag das Handy so, wie bei der Arbeit (z. B. Hosentasche). Sei still, die Werkstatt darf '
            'normal klingen. Dann „Aufnehmen“ – 6 Sekunden.');
      case 1:
        body = Column(mainAxisSize: MainAxisSize.min, crossAxisAlignment: CrossAxisAlignment.start, children: [
          const Text('Schritt 2 von 3: Deine Stimme\n\n'
              'Handy wie bei der Arbeit tragen. Auf „Aufnehmen“ und dann 20 Sekunden in normaler Lautstärke '
              'vorlesen (so wie du mit Kollegen redest):'),
          const SizedBox(height: 10),
          Container(
            padding: const EdgeInsets.all(10),
            decoration: BoxDecoration(color: AppColors.elevated, borderRadius: BorderRadius.circular(8)),
            child: const Text(_readText, style: TextStyle(fontSize: 14, height: 1.35)),
          ),
        ]);
      case 2:
        body = const Text('Schritt 3 von 3: Andere (empfohlen)\n\n'
            'Jetzt still sein und jemand anderen in deiner Nähe 20 Sekunden reden lassen – '
            'oder ein Video mit Leuten, die reden, in 1–2 m Abstand abspielen.\n\n'
            'Macht die Erkennung deutlich besser. Kannst du aber auch überspringen.');
      default:
        final t = _test!;
        body = Text('Fertig!\n\n'
            'Deine Stimme erkannt: ${_pct(t.$1)}\n'
            '${t.$2 >= 0 ? 'Andere richtig ignoriert: ${_pct(t.$2)}\n' : ''}'
            '\nDanach kannst du in den Einstellungen live sehen, was erkannt wird, '
            'und „Lautstärke-Abstand“ / „Stimme muss passen“ nachstellen.'
            '${t.$1 < 0.6 ? '\n\nDeine Stimme wurde oft nicht erkannt – lieber nochmal lauter/länger anlernen.' : ''}');
    }
    return AlertDialog(
      title: const Text('Stimme anlernen'),
      content: SingleChildScrollView(
        child: Column(mainAxisSize: MainAxisSize.min, crossAxisAlignment: CrossAxisAlignment.start, children: [
          body,
          if (_running) ...[
            const SizedBox(height: 16),
            LinearProgressIndicator(value: 1 - (_left / _seconds).clamp(0.0, 1.0)),
            const SizedBox(height: 8),
            Text('Noch $_left s …', style: const TextStyle(color: AppColors.textSecondary)),
          ],
          if (_error != null) ...[
            const SizedBox(height: 12),
            Text(_error!, style: const TextStyle(color: Colors.redAccent)),
          ],
        ]),
      ),
      actions: [
        TextButton(onPressed: _running ? null : () => Navigator.pop(context), child: const Text('Abbrechen')),
        if (_step == 2 && !_running)
          TextButton(
            onPressed: () => setState(() {
              _other = null;
              _finish();
            }),
            child: const Text('Überspringen'),
          ),
        if (_step < 3)
          FilledButton(onPressed: _running ? null : _record, child: Text(_running ? 'Nimmt auf …' : 'Aufnehmen'))
        else ...[
          TextButton(
            onPressed: () => setState(() {
              _step = 0;
              _amb = _own = _other = null;
              _profile = null;
            }),
            child: const Text('Nochmal'),
          ),
          FilledButton(
            onPressed: () {
              VoicePauseService.instance.saveProfile(_profile!);
              Navigator.pop(context);
            },
            child: const Text('Übernehmen'),
          ),
        ],
      ],
    );
  }
}
