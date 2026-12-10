import 'dart:async';
import 'dart:io';

import 'package:file_picker/file_picker.dart';
import 'package:flutter/material.dart';

import '../services/auto_sync.dart';
import '../database/database_helper.dart';
import '../services/settings_service.dart';
import '../services/sync_service.dart';
import '../theme.dart';

/// Einstellungen -> Handy ↔ PC: koppeln, Playlists abgleichen (beide Richtungen).
class LinkScreen extends StatefulWidget {
  const LinkScreen({super.key});

  @override
  State<LinkScreen> createState() => _LinkScreenState();
}

/// true = Handy -> PC, false = PC -> Handy
bool _lastDirectionPhoneToPc = true;

class _LinkScreenState extends State<LinkScreen> {
  final link = KobaltLink.instance;
  final ctl = SyncController.instance;

  List<String> _ips = [];
  List<FoundDevice> _found = [];
  bool _searching = false;
  String? _pairError;

  bool _phoneToPc = _lastDirectionPhoneToPc;
  List<Map<String, dynamic>> _playlists = [];
  final Set<int> _sel = {};
  bool _loadingPls = false;
  String? _plError;

  bool get _isPhone => SyncProtocol.isPhone;

  /// Läuft der Abgleich von hier weg? (sonst: das andere Gerät schickt hierher)
  bool get _fromHere => _phoneToPc == _isPhone;

  @override
  void initState() {
    super.initState();
    link.peer.addListener(_onPeer);
    _init();
  }

  Future<void> _init() async {
    await link.start(); // falls beim App-Start nicht geklappt
    _ips = await link.localIps();
    unawaited(link.pingNow()); // Verbindungsstatus gleich aktuell
    if (link.peer.value == null) {
      link.openPairing();
      _search();
    } else {
      _loadPlaylists();
    }
    if (mounted) setState(() {});
  }

  void _onPeer() {
    if (!mounted) return;
    if (link.peer.value != null) {
      link.closePairing();
      _loadPlaylists();
    } else {
      link.openPairing();
    }
    setState(() {});
  }

  @override
  void dispose() {
    link.peer.removeListener(_onPeer);
    link.closePairing();
    super.dispose();
  }

  // ---------- Koppeln ----------

  Future<void> _search() async {
    setState(() => _searching = true);
    final f = await link.discover();
    if (!mounted) return;
    setState(() {
      _found = f;
      _searching = false;
    });
  }

  Future<void> _pairWith(String ip, String name) async {
    final code = await _askCode(name);
    if (code == null || code.isEmpty) return;
    setState(() => _pairError = null);
    try {
      await link.pair(ip, code);
    } on SocketException {
      setState(() => _pairError = 'Keine Verbindung zu $ip (gleiches WLAN?)');
    } catch (e) {
      setState(() => _pairError = '$e');
    }
  }

  Future<String?> _askCode(String name) {
    final c = TextEditingController();
    return showDialog<String>(
      context: context,
      builder: (ctx) => AlertDialog(
        title: Text('Mit $name koppeln'),
        content: TextField(
          controller: c,
          autofocus: true,
          keyboardType: TextInputType.number,
          maxLength: 4,
          decoration: const InputDecoration(labelText: 'Code vom anderen Gerät', counterText: ''),
          onSubmitted: (v) => Navigator.pop(ctx, v.trim()),
        ),
        actions: [
          TextButton(onPressed: () => Navigator.pop(ctx), child: const Text('Abbrechen')),
          FilledButton(onPressed: () => Navigator.pop(ctx, c.text.trim()), child: const Text('Koppeln')),
        ],
      ),
    );
  }

  Future<void> _manualIp() async {
    final c = TextEditingController(text: AppSettings.instance.syncLastIp.value);
    final ip = await showDialog<String>(
      context: context,
      builder: (ctx) => AlertDialog(
        title: const Text('IP-Adresse eingeben'),
        content: TextField(
          controller: c,
          autofocus: true,
          keyboardType: TextInputType.number,
          decoration: const InputDecoration(labelText: 'z.B. 192.168.178.20'),
          onSubmitted: (v) => Navigator.pop(ctx, v.trim()),
        ),
        actions: [
          TextButton(onPressed: () => Navigator.pop(ctx), child: const Text('Abbrechen')),
          FilledButton(onPressed: () => Navigator.pop(ctx, c.text.trim()), child: const Text('Weiter')),
        ],
      ),
    );
    if (ip == null || ip.isEmpty) return;
    final st = AppSettings.instance;
    st.setString(st.syncLastIp, ip);
    await _pairWith(ip, ip);
  }

  Future<void> _unpair() async {
    final ok = await showDialog<bool>(
      context: context,
      builder: (ctx) => AlertDialog(
        title: const Text('Verbindung trennen?'),
        content: const Text('Danach musst du die Geräte neu koppeln, um abzugleichen oder fernzusteuern.'),
        actions: [
          TextButton(onPressed: () => Navigator.pop(ctx, false), child: const Text('Abbrechen')),
          FilledButton(onPressed: () => Navigator.pop(ctx, true), child: const Text('Trennen')),
        ],
      ),
    );
    if (ok == true) await link.unpair();
  }

  // ---------- Abgleich ----------

  Future<void> _loadPlaylists() async {
    setState(() {
      _loadingPls = true;
      _plError = null;
      _playlists = [];
      _sel.clear();
    });
    try {
      final pls = _fromHere ? await DatabaseHelper.instance.getPlaylists() : await ctl.remotePlaylists();
      if (!mounted) return;
      setState(() {
        _playlists = pls;
        _sel.addAll(pls.map((p) => (p['id'] as num).toInt()));
      });
    } catch (e) {
      if (mounted) setState(() => _plError = '$e');
    } finally {
      if (mounted) setState(() => _loadingPls = false);
    }
  }

  void _setDirection(bool phoneToPc) {
    if (phoneToPc == _phoneToPc) return;
    _phoneToPc = phoneToPc;
    _lastDirectionPhoneToPc = phoneToPc;
    _loadPlaylists();
  }

  Future<void> _run() async {
    final ids = _playlists.map((p) => (p['id'] as num).toInt()).where(_sel.contains).toList();
    if (ids.isEmpty) return;
    if (_fromHere) {
      await ctl.pushToPeer(ids);
    } else {
      await ctl.pullFromPeer(ids);
    }
  }

  Future<void> _pickRoot() async {
    final dir = await FilePicker.platform.getDirectoryPath(dialogTitle: 'Musik-Ordner');
    if (dir == null) return;
    final st = AppSettings.instance;
    st.setString(st.syncMusicRoot, dir);
    setState(() {});
  }

  // ---------- Oberfläche ----------

  @override
  Widget build(BuildContext context) {
    return Scaffold(
      appBar: AppBar(title: const Text('Handy ↔ PC')),
      body: ValueListenableBuilder<Peer?>(
        valueListenable: link.peer,
        builder: (context, pr, _) => ListView(
          padding: const EdgeInsets.fromLTRB(16, 8, 16, 32),
          children: pr == null ? _pairing() : _paired(pr),
        ),
      ),
    );
  }

  Widget _h(String t) => Padding(
        padding: const EdgeInsets.only(top: 18, bottom: 8),
        child: Text(t, style: const TextStyle(fontSize: 16, fontWeight: FontWeight.w800)),
      );

  List<Widget> _pairing() {
    final other = _isPhone ? 'PC' : 'Handy';
    return [
      Text(
        'Einmal koppeln, danach gleichen Handy und PC Playlists in beide Richtungen ab, '
        'und du kannst das andere Gerät als Tonausgabe wählen. Beide im selben WLAN, Kobalt auf beiden offen.',
        style: const TextStyle(color: AppColors.textSecondary),
      ),
      _h('Code von diesem Gerät'),
      ValueListenableBuilder<bool>(
        valueListenable: link.pairingOpen,
        builder: (context, open, _) => Card(
          color: AppColors.topBar,
          child: Padding(
            padding: const EdgeInsets.all(18),
            child: Column(
              children: [
                SelectableText(open ? link.pairCode : '—',
                    style: const TextStyle(fontSize: 44, fontWeight: FontWeight.w900, letterSpacing: 8)),
                const SizedBox(height: 4),
                Text('Am $other: Einstellungen → Handy ↔ PC → dieses Gerät antippen und Code eingeben',
                    textAlign: TextAlign.center, style: const TextStyle(color: AppColors.textSecondary, fontSize: 13)),
                const SizedBox(height: 6),
                Text('Adresse: ${_ips.isEmpty ? '?' : _ips.join('  oder  ')}',
                    style: const TextStyle(color: AppColors.textMuted, fontSize: 12)),
              ],
            ),
          ),
        ),
      ),
      Row(
        children: [
          Expanded(child: _h('… oder anderes Gerät antippen')),
          TextButton.icon(
            onPressed: _searching ? null : _search,
            icon: _searching
                ? const SizedBox(width: 16, height: 16, child: CircularProgressIndicator(strokeWidth: 2))
                : const Icon(Icons.wifi_find),
            label: const Text('Suchen'),
          ),
        ],
      ),
      for (final d in _found)
        ListTile(
          contentPadding: EdgeInsets.zero,
          leading: Icon(d.isPhone ? Icons.smartphone : Icons.computer, color: AppColors.accentLight),
          title: Text(d.name),
          subtitle: Text(d.ip, style: const TextStyle(color: AppColors.textSecondary)),
          trailing: const Icon(Icons.chevron_right),
          onTap: () => _pairWith(d.ip, d.name),
        ),
      if (_found.isEmpty && !_searching)
        Text('Nichts gefunden. Ist Kobalt am $other offen (diese Seite dort öffnen)?',
            style: const TextStyle(color: AppColors.textSecondary, fontSize: 13)),
      Align(
        alignment: Alignment.centerLeft,
        child: TextButton(onPressed: _manualIp, child: const Text('IP-Adresse selbst eingeben')),
      ),
      if (_pairError != null)
        Padding(
          padding: const EdgeInsets.only(top: 6),
          child: Text(_pairError!, style: const TextStyle(color: Colors.redAccent)),
        ),
    ];
  }

  List<Widget> _paired(Peer pr) {
    final here = _isPhone ? 'Handy' : 'PC';
    return [
      Card(
        color: AppColors.elevated,
        child: ListTile(
          leading: Icon(pr.isPhone ? Icons.smartphone : Icons.computer, color: AppColors.accentLight),
          title: Text('Gekoppelt mit ${pr.kind}: ${pr.name}'),
          subtitle: ValueListenableBuilder<bool>(
            valueListenable: link.peerOnline,
            builder: (context, on, _) => Text(on ? 'Verbunden (${pr.ip})' : 'Gerade nicht erreichbar – zuletzt ${pr.ip}',
                style: TextStyle(color: on ? AppColors.accentLight : AppColors.textSecondary)),
          ),
          trailing: TextButton(onPressed: _unpair, child: const Text('Trennen')),
        ),
      ),
      const Padding(
        padding: EdgeInsets.only(top: 6),
        child: Text(
          'Gemeinsam spielen: im Player oben bei der Tonausgabe das andere Gerät wählen – '
          'dann bilden beide ein System (gleiche Warteschlange, beide steuern), Ton kommt nur vom gewählten Gerät.',
          style: TextStyle(color: AppColors.textSecondary, fontSize: 13),
        ),
      ),
      ValueListenableBuilder<bool>(
        valueListenable: AppSettings.instance.linkAutoSync,
        builder: (context, on, _) => SwitchListTile(
          contentPadding: EdgeInsets.zero,
          title: const Text('Automatisch abgleichen', style: TextStyle(fontWeight: FontWeight.w700)),
          subtitle: const Text(
              'Sobald beide verbunden sind: neue Songs (fehlende MP3s werden kopiert), Höhepunkte und Überschriften '
              'kommen von selbst aufs andere Gerät – nur bei Playlists, die es auf beiden gibt. '
              'Gelöscht wird nur, was du in einer Playlist bewusst entfernt hast. '
              'Höhepunkte/Überschriften werden nur ergänzt, nie überschrieben.',
              style: TextStyle(color: AppColors.textSecondary, fontSize: 12)),
          value: on,
          onChanged: (v) {
            AppSettings.instance.setBool(AppSettings.instance.linkAutoSync, v);
            if (v) AutoSync.instance.schedule(const Duration(seconds: 1));
          },
        ),
      ),
      ValueListenableBuilder<bool>(
        valueListenable: AutoSync.instance.busy,
        builder: (context, b, _) => b
            ? const Padding(
                padding: EdgeInsets.only(bottom: 4),
                child: Text('Gleicht gerade im Hintergrund ab…', style: TextStyle(color: AppColors.accentLight, fontSize: 12)),
              )
            : const SizedBox.shrink(),
      ),
      _h('Updaten – von wem zu wem?'),
      SegmentedButton<bool>(
        segments: const [
          ButtonSegment(value: true, icon: Icon(Icons.smartphone), label: Text('Handy → PC')),
          ButtonSegment(value: false, icon: Icon(Icons.computer), label: Text('PC → Handy')),
        ],
        selected: {_phoneToPc},
        onSelectionChanged: ctl.busy.value ? null : (s) => setState(() => _setDirection(s.first)),
      ),
      const SizedBox(height: 8),
      Text(
        'Der Stand vom ${_phoneToPc ? 'Handy' : 'PC'} wird übernommen: neue und entfernte Songs, Reihenfolge, '
        'Abschnitte, Namen, Cover, Lieblingssongs. Fehlende MP3s werden auf ${_phoneToPc ? 'den PC' : 'das Handy'} kopiert.',
        style: const TextStyle(color: AppColors.textSecondary, fontSize: 13),
      ),
      Row(
        children: [
          Expanded(child: _h('Playlists ${_fromHere ? 'hier am $here' : 'am ${pr.kind}'}')),
          if (_playlists.isNotEmpty)
            TextButton(
              onPressed: () => setState(() {
                if (_sel.length == _playlists.length) {
                  _sel.clear();
                } else {
                  _sel.addAll(_playlists.map((p) => (p['id'] as num).toInt()));
                }
              }),
              child: Text(_sel.length == _playlists.length ? 'Keine' : 'Alle'),
            ),
        ],
      ),
      if (_loadingPls) const Padding(padding: EdgeInsets.all(16), child: Center(child: CircularProgressIndicator())),
      if (_plError != null) ...[
        Text(_plError!, style: const TextStyle(color: Colors.redAccent)),
        TextButton(onPressed: _loadPlaylists, child: const Text('Nochmal versuchen')),
      ],
      for (final p in _playlists)
        CheckboxListTile(
          contentPadding: EdgeInsets.zero,
          dense: true,
          value: _sel.contains((p['id'] as num).toInt()),
          onChanged: (v) => setState(() {
            final id = (p['id'] as num).toInt();
            v == true ? _sel.add(id) : _sel.remove(id);
          }),
          title: Text(p['name'] as String),
          subtitle: Text('${p['track_count'] ?? p['n'] ?? 0} Songs',
              style: const TextStyle(color: AppColors.textSecondary)),
        ),
      const SizedBox(height: 12),
      ValueListenableBuilder<bool>(
        valueListenable: ctl.busy,
        builder: (context, busy, _) => Column(
          crossAxisAlignment: CrossAxisAlignment.stretch,
          children: [
            SizedBox(
              height: 52,
              child: busy
                  ? OutlinedButton(onPressed: ctl.cancel, child: const Text('Abbrechen'))
                  : FilledButton.icon(
                      onPressed: _sel.isEmpty ? null : _run,
                      icon: const Icon(Icons.sync),
                      label: Text('${_sel.length} ${_sel.length == 1 ? 'Playlist' : 'Playlists'} '
                          '${_phoneToPc ? 'Handy → PC' : 'PC → Handy'}'),
                    ),
            ),
            const SizedBox(height: 12),
            ValueListenableBuilder<double?>(
              valueListenable: ctl.progress,
              builder: (context, v, _) => busy
                  ? LinearProgressIndicator(value: v, color: AppColors.accentLight, backgroundColor: Colors.white12)
                  : const SizedBox.shrink(),
            ),
            const SizedBox(height: 8),
            ValueListenableBuilder<String>(
              valueListenable: ctl.status,
              builder: (context, t, _) => Text(t, textAlign: TextAlign.center),
            ),
          ],
        ),
      ),
      if (_isPhone)
        const Padding(
          padding: EdgeInsets.only(top: 12),
          child: Text('Tipp: Bildschirm anlassen, solange MP3s übertragen werden.',
              style: TextStyle(color: AppColors.textSecondary, fontSize: 12), textAlign: TextAlign.center),
        ),
      _h('Musik-Ordner hier'),
      Card(
        color: AppColors.elevated,
        child: ListTile(
          leading: const Icon(Icons.folder_outlined),
          title: Text(SyncReceiver.musicRoot),
          subtitle: Text(
              'Neue MP3s landen im Ordner der Playlist, sonst in „${SyncReceiver.incomingFolderName}“ hier drin',
              style: const TextStyle(color: AppColors.textSecondary, fontSize: 12)),
          trailing: TextButton(onPressed: _pickRoot, child: const Text('Ändern')),
        ),
      ),
      ValueListenableBuilder<List<String>>(
        valueListenable: link.log,
        builder: (context, lines, _) => lines.isEmpty
            ? const SizedBox.shrink()
            : Column(
                crossAxisAlignment: CrossAxisAlignment.start,
                children: [
                  _h('Empfangen'),
                  for (final l in lines.reversed.take(100))
                    Padding(
                      padding: const EdgeInsets.symmetric(vertical: 2),
                      child: Text(l,
                          style: TextStyle(
                              fontSize: 13,
                              color: l.startsWith('FERTIG') ? AppColors.accentLight : AppColors.textSecondary,
                              fontWeight: l.startsWith('FERTIG') ? FontWeight.w800 : FontWeight.normal)),
                    ),
                ],
              ),
      ),
    ];
  }
}
