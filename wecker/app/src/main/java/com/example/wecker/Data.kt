package com.example.wecker

import android.content.Context
import org.json.JSONArray
import org.json.JSONObject
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import java.util.Locale

/**
 * Ein Wecker = eine Serie: klingelt von [start] bis [end] (Minuten seit Mitternacht)
 * alle [interval] Minuten. [days] = Bitmaske Mo(Bit 0) … So(Bit 6).
 * [pausedUntil] = Zeitpunkt (ms), ab dem er wieder klingelt (0 = keine Pause).
 */
data class Alarm(
    var id: Int = 0,
    var label: String = "Wecker",
    var enabled: Boolean = true,
    var start: Int = 6 * 60,
    var end: Int = 6 * 60 + 30,
    var interval: Int = 5,
    var days: Int = 0b0011111,
    var pausedUntil: Long = 0L,
    /** Wach-Check: erst nur Vibration, nach [checkMin] Minuten ohne Bestätigung laut. */
    var check: Boolean = false,
    var checkMin: Int = 2,
) {
    fun toJson(): JSONObject = JSONObject()
        .put("id", id)
        .put("label", label)
        .put("enabled", enabled)
        .put("start", start)
        .put("end", end)
        .put("interval", interval)
        .put("days", days)
        .put("pausedUntil", pausedUntil)
        .put("check", check)
        .put("checkMin", checkMin)

    companion object {
        fun fromJson(o: JSONObject) = Alarm(
            id = o.optInt("id"),
            label = o.optString("label", "Wecker"),
            enabled = o.optBoolean("enabled", true),
            start = o.optInt("start", 360),
            end = o.optInt("end", 390),
            interval = o.optInt("interval", 5),
            days = o.optInt("days", 127),
            pausedUntil = o.optLong("pausedUntil", 0L),
            check = o.optBoolean("check", false),
            checkMin = o.optInt("checkMin", 2),
        )
    }
}

class Prefs(c: Context) {
    private val p = c.applicationContext.getSharedPreferences("wecker", Context.MODE_PRIVATE)

    fun alarms(): MutableList<Alarm> {
        val arr = try {
            JSONArray(p.getString("alarms", "[]"))
        } catch (e: Exception) {
            JSONArray()
        }
        val out = ArrayList<Alarm>()
        for (i in 0 until arr.length()) out.add(Alarm.fromJson(arr.getJSONObject(i)))
        return out
    }

    fun saveAlarms(list: List<Alarm>) {
        val arr = JSONArray()
        for (a in list) arr.put(a.toJson())
        p.edit().putString("alarms", arr.toString()).commit()
    }

    fun upsert(a: Alarm) {
        val l = alarms()
        val i = l.indexOfFirst { it.id == a.id }
        if (i >= 0) l[i] = a else l.add(a)
        saveAlarms(l)
    }

    fun delete(id: Int) {
        saveAlarms(alarms().filter { it.id != id })
    }

    fun newId(): Int = (alarms().maxOfOrNull { it.id } ?: 0) + 1

    /** Alle Wecker vor diesem Zeitpunkt werden übersprungen ("Rest heute aus"). */
    var skipUntil: Long
        get() = p.getLong("skipUntil", 0L)
        set(v) {
            p.edit().putLong("skipUntil", v).commit()
        }

    var wakeCode: String?
        get() = p.getString("wakeCode", null)
        set(v) {
            p.edit().putString("wakeCode", v).commit()
        }

    var doorCode: String?
        get() = p.getString("doorCode", null)
        set(v) {
            p.edit().putString("doorCode", v).commit()
        }

    var scanSec: Int
        get() = p.getInt("scanSec", 60)
        set(v) {
            p.edit().putInt("scanSec", v).apply()
        }

    var rampSec: Int
        get() = p.getInt("rampSec", 60)
        set(v) {
            p.edit().putInt("rampSec", v).apply()
        }

    var maxVolume: Boolean
        get() = p.getBoolean("maxVolume", true)
        set(v) {
            p.edit().putBoolean("maxVolume", v).apply()
        }

    var vibrate: Boolean
        get() = p.getBoolean("vibrate", true)
        set(v) {
            p.edit().putBoolean("vibrate", v).apply()
        }

    var ringtone: String?
        get() = p.getString("ringtone", null)
        set(v) {
            p.edit().putString("ringtone", v).apply()
        }

    var ringActive: Boolean
        get() = p.getBoolean("ringActive", false)
        set(v) {
            p.edit().putBoolean("ringActive", v).commit()
        }

    var ringCheck: Boolean
        get() = p.getBoolean("ringCheck", false)
        set(v) {
            p.edit().putBoolean("ringCheck", v).commit()
        }

    var ringCheckSec: Int
        get() = p.getInt("ringCheckSec", 120)
        set(v) {
            p.edit().putInt("ringCheckSec", v).commit()
        }

    var ringEscalated: Boolean
        get() = p.getBoolean("ringEscalated", false)
        set(v) {
            p.edit().putBoolean("ringEscalated", v).commit()
        }

    var ringWord: String?
        get() = p.getString("ringWord", null)
        set(v) {
            p.edit().putString("ringWord", v).commit()
        }

    /** Taschenlampe beim Scannen (merkt sich die letzte Wahl) */
    var torch: Boolean
        get() = p.getBoolean("torch", false)
        set(v) {
            p.edit().putBoolean("torch", v).apply()
        }

    var ringLabel: String?
        get() = p.getString("ringLabel", null)
        set(v) {
            p.edit().putString("ringLabel", v).commit()
        }
}

object Fmt {
    private val zone: ZoneId get() = ZoneId.systemDefault()
    private val dayFmt = DateTimeFormatter.ofPattern("EE dd.MM.", Locale.GERMAN)
    val dayNames = arrayOf("Mo", "Di", "Mi", "Do", "Fr", "Sa", "So")

    fun hm(min: Int): String = String.format(Locale.GERMAN, "%02d:%02d", min / 60, min % 60)

    fun time(ms: Long): String {
        val z = Instant.ofEpochMilli(ms).atZone(zone)
        return hm(z.hour * 60 + z.minute)
    }

    fun startOfDay(d: LocalDate): Long = d.atStartOfDay(zone).toInstant().toEpochMilli()

    fun tomorrowStart(): Long = startOfDay(LocalDate.now().plusDays(1))

    fun date(ms: Long): String {
        val d = Instant.ofEpochMilli(ms).atZone(zone).toLocalDate()
        val t = LocalDate.now()
        return when (d) {
            t -> "heute"
            t.plusDays(1) -> "morgen"
            else -> d.format(dayFmt)
        }
    }

    fun moment(ms: Long): String = date(ms) + " " + time(ms)

    fun until(ms: Long, now: Long = System.currentTimeMillis()): String {
        val m = ((ms - now + 59_999) / 60_000).toInt()
        if (m < 1) return "gleich"
        val d = m / 1440
        val hh = (m % 1440) / 60
        val mm = m % 60
        return "in " + when {
            d > 0 -> "$d T $hh Std"
            hh > 0 -> "$hh Std $mm Min"
            else -> "$mm Min"
        }
    }

    fun longDate(): String =
        LocalDate.now().format(DateTimeFormatter.ofPattern("EEEE, d. MMMM", Locale.GERMAN))

    fun cap(s: String): String = s.replaceFirstChar { it.uppercase() }

    fun days(mask: Int): String = when (mask) {
        127 -> "täglich"
        31 -> "Mo–Fr"
        96 -> "Sa, So"
        0 -> "kein Tag"
        else -> (0..6).filter { (mask and (1 shl it)) != 0 }.joinToString(", ") { dayNames[it] }
    }

    fun range(a: Alarm): String =
        if (a.start == a.end) hm(a.start) else hm(a.start) + " – " + hm(a.end)
}
