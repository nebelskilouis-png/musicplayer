package com.example.musicplayer

import android.app.Activity
import android.content.Intent
import android.os.Bundle
import java.io.File

/** Einstellungen der Uhr-App, in Bereiche unterteilt (ohne Extra = Übersicht). */
class SettingsActivity : Activity() {
    private class Item(val row: Row, val action: (() -> Unit)? = null)

    private lateinit var list: RowList
    private var section: String? = null
    private var items: List<Item> = emptyList()
    private var confirmDelete = -1L

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        section = intent.getStringExtra("section")
        val title = when (section) {
            "player" -> "Player"
            "start" -> "Start"
            "display" -> "Anzeige"
            "storage" -> "Offline-Speicher"
            else -> "Einstellungen"
        }
        list = RowList(this, title)
        list.onClick = { i -> items.getOrNull(i)?.action?.invoke()?.also { render() } }
        Ui.setContent(this, list.view)
    }

    override fun onResume() {
        super.onResume()
        render()
    }

    private fun open(s: String) = startActivity(Intent(this, SettingsActivity::class.java).putExtra("section", s))

    private fun toggle(key: String, def: Boolean, title: String, onText: String = "An", offText: String = "Aus"): Item {
        val v = Prefs.bool(this, key, def)
        return Item(Row(title, if (v) onText else offText, highlight = v)) { Prefs.setBool(this, key, !v) }
    }

    private fun <T> choice(title: String, current: T, options: List<Pair<T, String>>, set: (T) -> Unit): Item {
        val idx = options.indexOfFirst { it.first == current }.coerceAtLeast(0)
        return Item(Row(title, options[idx].second + "  ›")) { set(options[(idx + 1) % options.size].first) }
    }

    private fun render() {
        items = when (section) {
            "player" -> listOf(
                toggle("show_repeat", true, "Schleife-Knopf", "Wird angezeigt", "Ausgeblendet"),
                choice("Vor/Zurück halten springt", Prefs.skipSec(this),
                    listOf(5 to "5 Sekunden", 10 to "10 Sekunden", 15 to "15 Sekunden", 30 to "30 Sekunden")) {
                    Prefs.setInt(this, "skip_sec", it)
                },
                choice("Krone (Lautstärke)", Prefs.crownStep(this),
                    listOf(18 to "Fein", 30 to "Normal", 48 to "Grob")) { Prefs.setInt(this, "crown_step", it) },
                toggle("vol_bar", true, "Lautstärke-Anzeige", "Balken am Rand", "Prozent als Text"),
                toggle("cover_bg", true, "Cover im Hintergrund"),
                toggle("keep_on", false, "Bildschirm anlassen", "An (Handgelenk-Sperre geht nicht)", "Aus (Handgelenk-Sperre geht)"),
            )
            "start" -> listOf(
                choice("Beim Öffnen", Prefs.startMode(this),
                    listOf("choose" to "Auswahl zeigen", "remote" to "Direkt Handy steuern", "local" to "Direkt auf der Uhr")) {
                    Prefs.setStr(this, "start_mode", it)
                },
                Item(Row("Zur Auswahl kommst du immer mit Wischen nach rechts", dim = true)),
            )
            "display" -> listOf(
                toggle("show_clock", true, "Uhrzeit oben"),
                toggle("swipe_back", true, "Listen durch Weiterziehen schließen"),
            )
            "storage" -> storageItems()
            else -> listOf(
                Item(Row("▶  Player", "Knöpfe, Spulen, Krone, Bildschirm")) { open("player") },
                Item(Row("🚀  Start", "Was beim Öffnen kommt")) { open("start") },
                Item(Row("⌚  Anzeige", "Uhrzeit, Listen")) { open("display") },
                Item(Row("💾  Offline-Speicher", "Playlists auf der Uhr löschen")) { open("storage") },
            )
        }
        list.set(items.map { it.row })
    }

    private fun storageItems(): List<Item> {
        val dir = File(filesDir, "music")
        val bytes = dir.walkTopDown().filter { it.isFile }.sumOf { it.length() }
        val out = ArrayList<Item>()
        out += Item(Row("Belegt: ${bytes / (1024 * 1024)} MB", dim = true))
        val pls = Library.playlists(this)
        if (pls.isEmpty()) out += Item(Row("Keine Playlists auf der Uhr", dim = true))
        for (p in pls) {
            val sure = confirmDelete == p.id
            out += Item(Row(if (sure) "✕  Wirklich löschen?" else "✕  ${p.name}",
                if (sure) "Nochmal tippen" else "${p.tracks.size} Songs", highlight = sure)) {
                if (sure) {
                    Library.deletePlaylist(this, p.id)
                    confirmDelete = -1
                } else {
                    confirmDelete = p.id
                }
            }
        }
        return out
    }
}
