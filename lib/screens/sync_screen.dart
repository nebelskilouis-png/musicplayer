import 'dart:io';

import 'package:file_picker/file_picker.dart';
import 'package:flutter/material.dart';

import '../database/database_helper.dart';
import '../services/settings_service.dart';
import '../services/sync_service.dart';
import '../theme.dart';
import '../widgets/common.dart';

// =====================================================================
// PC: "Vom Handy übernehmen"
// =====================================================================

class SyncReceiveScreen extends StatefulWidget {
  const SyncReceiveScreen({super.key});

  @override
  State<SyncReceiveScreen> createState() => _SyncReceiveScreenState();
}

class _SyncReceiveScreenState extends State<SyncReceiveScreen> {
  final r = SyncReceiver.instance;
  List<String> _ips = [];
  String? _error;

  @override
  void initState() {
    super.initState();
    _init();
  }

  Future<void> _init() async {
    _ips = await r.localIps();
    if (AppSettings.instance.syncMusicRoot.value.isNotEmpty) await _start();
    if (mounted) setState(() {});
  }

  Future<void> _start() async {
    try {
      await r.start();
      _error = null;
    } catch (e) {
      _error = 'Konnte nicht starten: $e';
    }
    if (mounted) setState(() {});
  }

  Future<void> _pickRoot() async {
    final dir = await FilePicker.platform.getDirectoryPath(dialogTitle: 'Musik-Ordner auf dem PC');
    if (dir == null) return;
    final st = AppSettings.instance;
    st.setString(st.syncMusicRoot, dir);
    if (!r.running.value) await _start();
    setState(() {});
  }

  @override
  void dispose() {
    r.stop();
    super.dispose();
  }

  @override
  Widget build(BuildContext context) {
    final root = AppSettings.instance.syncMusicRoot.value;
    return Scaffold(
      appBar: AppBar(title: const Text('Vom Handy übernehmen')),
      body: ListView(
        padding: const EdgeInsets.all(20),
        children: [
          const Text(
            'Überträgt Playlists genau wie am Handy: Reihenfolge, Abschnitte, Lieblingssongs, Cover. '
            'Songs, die auf dem PC schon im Musik-Ordner liegen, werden benutzt – nur fehlende MP3s werden kopiert '
            '(in den Unterordner „Vom Handy“).',
            style: TextStyle(color: AppColors.textSecondary),
          ),
          const SizedBox(height: 20),
          Card(
            color: AppColors.elevated,
            child: ListTile(
              leading: const Icon(Icons.folder_outlined),
              title: const Text('Musik-Ordner auf dem PC'),
              subtitle: Text(root.isEmpty ? 'Bitte zuerst auswählen' : root,
                  style: TextStyle(color: root.isEmpty ? Colors.orangeAccent : AppColors.textSecondary)),
              trailing: FilledButton(onPressed: _pickRoot, child: Text(root.isEmpty ? 'Auswählen' : 'Ändern')),
            ),
          ),
          const SizedBox(height: 20),
          if (_error != null) Text(_error!, style: const TextStyle(color: Colors.redAccent)),
          ValueListenableBuilder<bool>(
            valueListenable: r.running,
            builder: (context, on, _) {
              if (!on) return const SizedBox.shrink();
              return Card(
                color: AppColors.topBar,
                child: Padding(
                  padding: const EdgeInsets.all(20),
                  child: Column(
                    children: [
                      const Text('Am Handy: Einstellungen → „Auf den PC übertragen“'),
                      const SizedBox(height: 14),
                      const Text('Code', style: TextStyle(color: AppColors.textSecondary)),
                      SelectableText(r.code,
                          style: const TextStyle(fontSize: 48, fontWeight: FontWeight.w900, letterSpacing: 8)),
                      const SizedBox(height: 8),
                      Text('PC-Adresse: ${_ips.isEmpty ? '?' : _ips.join('  oder  ')}',
                          style: const TextStyle(color: AppColors.textSecondary)),
                    ],
                  ),
                ),
              );
            },
          ),
          const SizedBox(height: 12),
          ValueListenableBuilder<List<String>>(
            valueListenable: r.log,
            builder: (context, lines, _) => Column(
              crossAxisAlignment: CrossAxisAlignment.start,
              children: [
                for (final l in lines.reversed.take(200))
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
        ],
      ),
    );
  }
}

// =====================================================================
// Handy: "Auf den PC übertragen"
// =====================================================================

class SyncSendScreen extends StatefulWidget {
  const SyncSendScreen({super.key});

  @override
  State<SyncSendScreen> createState() => _SyncSendScreenState();
}

class _SyncSendScreenState extends State<SyncSendScreen> {
  final s = SyncSender.instance;
  final _ip = TextEditingController();
  final _code = TextEditingController();
  List<FoundPc> _found = [];
  bool _searching = false;
  List<Map<String, dynamic>> _playlists = [];
  final Set<int> _sel = {};

  @override
  void initState() {
    super.initState();
    _ip.text = AppSettings.instance.syncLastIp.value;
    _load();
    _search();
  }

  @override
  void dispose() {
    _ip.dispose();
    _code.dispose();
    super.dispose();
  }

  Future<void> _load() async {
    final pls = await DatabaseHelper.instance.getPlaylists();
    if (!mounted) return;
    setState(() {
      _playlists = pls;
      _sel
        ..clear()
        ..addAll(pls.map((p) => p['id'] as int));
    });
  }

  Future<void> _search() async {
    setState(() => _searching = true);
    final f = await s.discover();
    if (!mounted) return;
    setState(() {
      _found = f;
      _searching = false;
      if (f.length == 1) _ip.text = f.first.ip;
    });
  }

  Future<void> _send() async {
    final ip = _ip.text.trim();
    final code = _code.text.trim();
    if (ip.isEmpty || code.isEmpty || _sel.isEmpty) return;
    FocusScope.of(context).unfocus();
    final st = AppSettings.instance;
    st.setString(st.syncLastIp, ip);
    try {
      await s.send(ip, code, _playlists.map((p) => p['id'] as int).where(_sel.contains).toList());
    } catch (_) {}
  }

  @override
  Widget build(BuildContext context) {
    return Scaffold(
      appBar: AppBar(title: const Text('Auf den PC übertragen')),
      body: ListView(
        padding: const EdgeInsets.fromLTRB(16, 12, 16, 32),
        children: [
          const Text(
            'Am PC in Kobalt: Einstellungen → „Vom Handy übernehmen“ öffnen. Handy und PC im selben WLAN.',
            style: TextStyle(color: AppColors.textSecondary),
          ),
          const SizedBox(height: 12),
          Row(
            children: [
              const Text('PC', style: TextStyle(fontSize: 16, fontWeight: FontWeight.w800)),
              const Spacer(),
              TextButton.icon(
                onPressed: _searching ? null : _search,
                icon: _searching
                    ? const SizedBox(width: 16, height: 16, child: CircularProgressIndicator(strokeWidth: 2))
                    : const Icon(Icons.wifi_find),
                label: const Text('Suchen'),
              ),
            ],
          ),
          for (final pc in _found)
            ListTile(
              contentPadding: EdgeInsets.zero,
              leading: Icon(Icons.computer,
                  color: _ip.text == pc.ip ? AppColors.accentLight : AppColors.textSecondary),
              title: Text(pc.name),
              subtitle: Text(pc.ip),
              onTap: () => setState(() => _ip.text = pc.ip),
            ),
          if (_found.isEmpty && !_searching)
            const Padding(
              padding: EdgeInsets.only(bottom: 6),
              child: Text('Kein PC gefunden – IP-Adresse vom PC-Fenster eintippen.',
                  style: TextStyle(color: AppColors.textSecondary, fontSize: 13)),
            ),
          Row(
            children: [
              Expanded(
                flex: 3,
                child: TextField(
                  controller: _ip,
                  keyboardType: TextInputType.number,
                  decoration: const InputDecoration(labelText: 'IP-Adresse vom PC'),
                ),
              ),
              const SizedBox(width: 12),
              Expanded(
                flex: 2,
                child: TextField(
                  controller: _code,
                  keyboardType: TextInputType.number,
                  maxLength: 4,
                  decoration: const InputDecoration(labelText: 'Code', counterText: ''),
                ),
              ),
            ],
          ),
          const SizedBox(height: 20),
          Row(
            children: [
              const Text('Playlists', style: TextStyle(fontSize: 16, fontWeight: FontWeight.w800)),
              const Spacer(),
              TextButton(
                onPressed: () => setState(() {
                  if (_sel.length == _playlists.length) {
                    _sel.clear();
                  } else {
                    _sel.addAll(_playlists.map((p) => p['id'] as int));
                  }
                }),
                child: Text(_sel.length == _playlists.length ? 'Keine' : 'Alle'),
              ),
            ],
          ),
          for (final p in _playlists)
            CheckboxListTile(
              contentPadding: EdgeInsets.zero,
              value: _sel.contains(p['id']),
              onChanged: (v) => setState(() => v == true ? _sel.add(p['id'] as int) : _sel.remove(p['id'])),
              secondary: CoverArt(path: p['cover_path'] as String?, size: 40),
              title: Text(p['name'] as String),
              subtitle: Text('${p['track_count'] ?? 0} Songs',
                  style: const TextStyle(color: AppColors.textSecondary)),
            ),
          const SizedBox(height: 16),
          ValueListenableBuilder<bool>(
            valueListenable: s.busy,
            builder: (context, busy, _) => Column(
              crossAxisAlignment: CrossAxisAlignment.stretch,
              children: [
                SizedBox(
                  height: 52,
                  child: busy
                      ? OutlinedButton(onPressed: s.cancel, child: const Text('Abbrechen'))
                      : FilledButton.icon(
                          onPressed: _sel.isEmpty ? null : _send,
                          icon: const Icon(Icons.send_to_mobile),
                          label: Text('${_sel.length} Playlists übertragen'),
                        ),
                ),
                const SizedBox(height: 12),
                ValueListenableBuilder<double?>(
                  valueListenable: s.progress,
                  builder: (context, v, _) => busy
                      ? LinearProgressIndicator(value: v, color: AppColors.accentLight, backgroundColor: Colors.white12)
                      : const SizedBox.shrink(),
                ),
                const SizedBox(height: 8),
                ValueListenableBuilder<String>(
                  valueListenable: s.status,
                  builder: (context, t, _) => Text(t, textAlign: TextAlign.center),
                ),
              ],
            ),
          ),
          if (Platform.isAndroid)
            const Padding(
              padding: EdgeInsets.only(top: 16),
              child: Text(
                'Tipp: Bildschirm anlassen, solange neue MP3s übertragen werden.',
                style: TextStyle(color: AppColors.textSecondary, fontSize: 12),
                textAlign: TextAlign.center,
              ),
            ),
        ],
      ),
    );
  }
}
