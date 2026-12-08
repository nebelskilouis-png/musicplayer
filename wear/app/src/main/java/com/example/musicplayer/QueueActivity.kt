package com.example.musicplayer

import android.app.Activity
import android.os.Bundle
import org.json.JSONObject

/**
 * Warteschlange am Handy ansehen und anpassen.
 * Tippen = diesen Song spielen. Gedrückt halten = Menü (Als Nächstes / Entfernen).
 */
class QueueActivity : Activity() {
    private lateinit var list: RowList
    private var items: List<JSONObject> = emptyList()
    private var selected: JSONObject? = null
    private var actions: List<String> = emptyList()
    private val listener: () -> Unit = { render() }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        list = RowList(this, "Warteschlange")
        list.onClick = { i -> onRow(i) }
        list.onLongClick = { i ->
            if (selected == null) items.getOrNull(i)?.let { if (it.has("i") && !it.optBoolean("cur")) select(it) }
        }
        list.onPullDownAtTop = { close() }
        Ui.setContent(this, list.view)
        Remote.queue = null
        request()
        render()
    }

    private val h = android.os.Handler(android.os.Looper.getMainLooper())
    private var asks = 0
    private val retry = Runnable { if (Remote.queue == null) { if (asks < 3) request() else render() } }

    private fun request() {
        asks++
        Phone.cmd(this, "queue")
        h.postDelayed(retry, 3000)
    }

    private fun close() {
        finish()
        @Suppress("DEPRECATION") overridePendingTransition(R.anim.stay, R.anim.slide_out_bottom)
    }

    override fun onDestroy() {
        super.onDestroy()
        h.removeCallbacks(retry)
    }

    override fun onResume() {
        super.onResume()
        Remote.listen(listener)
    }

    override fun onPause() {
        super.onPause()
        Remote.unlisten(listener)
    }

    @Deprecated("Deprecated in Java")
    override fun onBackPressed() {
        if (selected != null) {
            selected = null
            render()
        } else {
            @Suppress("DEPRECATION")
            super.onBackPressed()
        }
    }

    private fun select(o: JSONObject) {
        selected = o
        render()
    }

    private fun render() {
        val sel = selected
        if (sel != null) {
            val key = "${sel.optInt("i")}:${sel.optLong("id")}"
            list.set(listOf(
                Row(sel.optString("title"), sel.optString("artist"), header = true),
                Row("▶  Jetzt abspielen"),
                Row("⤴  Als Nächstes"),
                Row("✕  Entfernen"),
                Row("←  Zurück", dim = true),
            ))
            actions = listOf("", "qplay:$key", "qnext:$key", "qdel:$key", "back")
            return
        }
        val q = Remote.queue
        if (q == null) {
            items = emptyList()
            actions = emptyList()
            list.set(listOf(if (asks >= 3) Row("Keine Antwort vom Handy", "Kobalt am Handy offen + aktuell?", dim = true)
                else Row("Lade…", dim = true)))
            return
        }
        val arr = q.optJSONArray("items")
        val its = ArrayList<JSONObject>()
        val rows = ArrayList<Row>()
        val acts = ArrayList<String>()
        if (arr != null) for (i in 0 until arr.length()) {
            val o = arr.getJSONObject(i)
            its += o
            val cur = o.optBoolean("cur")
            rows += Row((if (cur) "▶  " else "") + o.optString("title"), o.optString("artist"), highlight = cur)
            acts += if (cur) "" else "qplay:${o.optInt("i")}:${o.optLong("id")}"
        }
        if (rows.isEmpty()) {
            rows += Row("Warteschlange leer", dim = true)
            acts += ""
        } else if (rows.size > 1) {
            // Hinweis unten
            rows += Row("Gedrückt halten = mehr", dim = true)
            acts += ""
        }
        if (selected == null && rows.isNotEmpty()) {
            rows.add(0, Row("↓  Zum Player: oben nach unten ziehen", dim = true))
            acts.add(0, "")
            its.add(0, JSONObject())
        }
        items = its
        actions = acts
        list.set(rows)
    }

    private fun onRow(i: Int) {
        val a = actions.getOrNull(i) ?: return
        when {
            a.isEmpty() -> return
            a == "back" -> { selected = null; render() }
            a.startsWith("qplay:") -> {
                Phone.cmd(this, a)
                finish() // zurück zum Player
            }
            else -> {
                Phone.cmd(this, a) // Handy schickt danach die neue Liste
                selected = null
                render()
            }
        }
    }
}
