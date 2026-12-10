package de.schreiner.erinermich

import android.content.Context
import android.content.SharedPreferences
import org.json.JSONArray
import org.json.JSONObject

/** Speichert alles lokal auf dem Handy. */
class Store(c: Context) {
    val sp: SharedPreferences = c.applicationContext.getSharedPreferences("erinnerungen", Context.MODE_PRIVATE)

    var snoozeMin: Int
        get() = sp.getInt("snoozeMin", 10)
        set(v) { sp.edit().putInt("snoozeMin", v).commit() }

    fun all(): MutableList<Reminder> {
        val out = ArrayList<Reminder>()
        val arr = JSONArray(sp.getString("list", "[]"))
        for (i in 0 until arr.length()) {
            val o = arr.getJSONObject(i)
            val start = o.getLong("start")
            val name = o.optString("rep")
            // Ältere Version: "Mo–Fr" und "Wöchentlich" sind jetzt gewählte Wochentage
            val rep = when (name) {
                "WORKDAYS", "WEEKLY" -> Rep.DAYS
                else -> Rep.entries.firstOrNull { it.name == name } ?: Rep.NONE
            }
            val days = when (name) {
                "WORKDAYS" -> 31
                "WEEKLY" -> Days.of(start)
                else -> o.optInt("days")
            }
            out.add(
                Reminder(
                    id = o.getInt("id"),
                    text = o.getString("text"),
                    start = start,
                    rep = rep,
                    days = days,
                    due = o.optLong("due"),
                    snooze = o.optLong("snooze"),
                    open = o.optLong("open"),
                    done = o.optLong("done")
                )
            )
        }
        return out
    }

    fun get(id: Int): Reminder? = all().firstOrNull { it.id == id }

    fun save(list: List<Reminder>) {
        // Von den erledigten nur die letzten 30 behalten
        val keep = list.filter { it.done > 0 }.sortedByDescending { it.done }.take(30).map { it.id }.toSet()
        val arr = JSONArray()
        for (r in list) {
            if (r.done > 0 && r.id !in keep) continue
            arr.put(
                JSONObject()
                    .put("id", r.id).put("text", r.text).put("start", r.start).put("rep", r.rep.name).put("days", r.days)
                    .put("due", r.due).put("snooze", r.snooze).put("open", r.open).put("done", r.done)
            )
        }
        sp.edit().putString("list", arr.toString()).commit()
    }

    fun put(r: Reminder) {
        val l = all()
        val i = l.indexOfFirst { it.id == r.id }
        if (i >= 0) l[i] = r else l.add(r)
        save(l)
    }

    fun delete(id: Int) = save(all().filter { it.id != id })

    fun clearDone() = save(all().filter { it.done == 0L })

    fun newId(): Int {
        val n = sp.getInt("lastId", 0) + 1
        sp.edit().putInt("lastId", n).commit()
        return n
    }
}
