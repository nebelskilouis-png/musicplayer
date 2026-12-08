package com.example.musicplayer

import android.app.Activity
import android.os.Bundle

/** Einstellungen der Uhr-App. */
class SettingsActivity : Activity() {
    private lateinit var list: RowList

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        list = RowList(this, "Einstellungen")
        list.onClick = { i ->
            if (i == 0) {
                Prefs.setShowRepeat(this, !Prefs.showRepeat(this))
                render()
            }
        }
        Ui.setContent(this, list.view)
        render()
    }

    private fun render() {
        list.set(listOf(
            Row("Schleife-Knopf", if (Prefs.showRepeat(this)) "An – tippen zum Ausblenden" else "Aus – tippen zum Einblenden",
                highlight = Prefs.showRepeat(this)),
        ))
    }
}
