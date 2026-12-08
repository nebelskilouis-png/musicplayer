package com.example.musicplayer

import android.app.Activity
import android.content.Intent
import android.os.Bundle

/** Die gerade laufende Playlist am Handy: Song aussuchen, offline auf die Uhr laden. */
class RemotePlaylistActivity : Activity() {
    private lateinit var list: RowList
    private var actions: List<String> = emptyList()
    private var scrolled = false
    private val listener: () -> Unit = { render() }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        list = RowList(this, Remote.state?.optString("playlistName")?.ifEmpty { null } ?: "Playlist")
        list.onClick = { i -> onRow(i) }
        list.onPullUpAtBottom = { close() }
        Ui.setContent(this, list.view)
        Remote.plist = null
        request()
        render()
    }

    private val h = android.os.Handler(android.os.Looper.getMainLooper())
    private var asks = 0
    private val retry = Runnable { if (Remote.plist == null) { if (asks < 3) request() else render() } }

    private fun request() {
        asks++
        Phone.cmd(this, "plist")
        h.postDelayed(retry, 3000)
    }

    private fun close() {
        finish()
        @Suppress("DEPRECATION") overridePendingTransition(R.anim.stay, R.anim.slide_out_top)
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

    private fun render() {
        val p = Remote.plist
        val rows = ArrayList<Row>()
        val acts = ArrayList<String>()
        if (p == null) {
            rows += if (asks >= 3) Row("Keine Antwort vom Handy", "Kobalt am Handy offen + aktuell?", dim = true)
                else Row("Lade…", dim = true)
            acts += ""
            actions = acts
            list.set(rows)
            return
        }
        val pid = p.optLong("playlistId", -1)
        var curRow = -1
        if (pid < 0) {
            rows += Row("Gerade keine Playlist", dim = true); acts += ""
        } else {
            list.setTitle(p.optString("name").ifEmpty { "Playlist" })
            rows += Row("⌚  Offline auf die Uhr laden", "MP3s vom Handy auf die Uhr"); acts += "towatch:$pid"
            rows += Row("🔀  Zufällig abspielen"); acts += "shuffleplay:$pid"
            val arr = p.optJSONArray("items")
            if (arr != null) for (k in 0 until arr.length()) {
                val o = arr.getJSONObject(k)
                val i = o.optInt("i")
                val sec = o.optString("section")
                if (sec.isNotBlank()) {
                    rows += Row(sec, header = true); acts += "playat:$pid:$i"
                }
                val cur = o.optBoolean("cur")
                if (cur) curRow = rows.size
                rows += Row((if (cur) "▶  " else "") + o.optString("title"), o.optString("artist"), highlight = cur)
                acts += "playat:$pid:$i"
            }
        }
        rows += Row("☰  Andere Playlist"); acts += "browse"
        rows += Row("↑  Zum Player: unten nach oben ziehen", dim = true); acts += ""
        actions = acts
        list.set(rows)
        if (!scrolled && curRow >= 0) {
            scrolled = true
            list.scrollTo(curRow)
        }
    }

    private fun onRow(i: Int) {
        val a = actions.getOrNull(i) ?: return
        when {
            a.isEmpty() -> return
            a == "browse" -> startActivity(Intent(this, RemoteBrowseActivity::class.java))
            a.startsWith("towatch:") -> {
                Phone.cmd(this, a)
                startActivity(Intent(this, LocalLibraryActivity::class.java))
                finish()
            }
            else -> {
                Phone.cmd(this, a)
                close() // zurück zum Player
            }
        }
    }
}
