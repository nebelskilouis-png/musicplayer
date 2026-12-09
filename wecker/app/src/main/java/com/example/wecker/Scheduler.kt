package com.example.wecker

import android.app.AlarmManager
import android.app.PendingIntent
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneId

object Scheduler {
    private val zone: ZoneId get() = ZoneId.systemDefault()

    /** Alle Klingel-Zeitpunkte der Serie, die am Tag [d] beginnt. */
    fun times(a: Alarm, d: LocalDate): List<Long> {
        val out = ArrayList<Long>()
        if ((a.days and (1 shl (d.dayOfWeek.value - 1))) == 0) return out
        val step = maxOf(1, a.interval).toLong()
        val startZ = d.atTime(a.start / 60, a.start % 60).atZone(zone)
        val endDay = if (a.end >= a.start) d else d.plusDays(1)
        val endZ = endDay.atTime(a.end / 60, a.end % 60).atZone(zone)
        var t = startZ
        var n = 0
        while (!t.isAfter(endZ) && n < 1440) {
            out.add(t.toInstant().toEpochMilli())
            t = t.plusMinutes(step)
            n++
        }
        return out
    }

    /** Nächstes Klingeln dieses Weckers nach [from], unter Beachtung von Pause und "heute aus". */
    fun next(a: Alarm, from: Long, skipUntil: Long): Long? {
        if (!a.enabled) return null
        val barrier = maxOf(from + 1, skipUntil, a.pausedUntil)
        val base = Instant.ofEpochMilli(barrier).atZone(zone).toLocalDate().minusDays(1)
        var best: Long? = null
        for (i in 0..8) {
            for (t in times(a, base.plusDays(i.toLong()))) {
                if (t >= barrier) {
                    val b = best
                    if (b == null || t < b) best = t
                    break
                }
            }
        }
        return best
    }

    fun nextAny(c: Context, from: Long = System.currentTimeMillis()): Pair<Alarm, Long>? {
        val p = Prefs(c)
        val skip = p.skipUntil
        var best: Pair<Alarm, Long>? = null
        for (a in p.alarms()) {
            val t = next(a, from, skip) ?: continue
            val b = best
            if (b == null || t < b.second) best = Pair(a, t)
        }
        return best
    }

    fun reschedule(c: Context, from: Long = System.currentTimeMillis()) {
        val am = c.getSystemService(AlarmManager::class.java) ?: return
        val n = nextAny(c, from)
        val intent = Intent(c, AlarmReceiver::class.java)
        if (n != null) {
            intent.putExtra("time", n.second)
            intent.putExtra("label", n.first.label)
            intent.putExtra("check", n.first.check)
            intent.putExtra("checkSec", n.first.checkMin * 60)
        }
        val pi = PendingIntent.getBroadcast(
            c, 1, intent,
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )
        if (n == null) {
            am.cancel(pi)
            return
        }
        val show = PendingIntent.getActivity(
            c, 2, Intent(c, MainActivity::class.java),
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )
        try {
            am.setAlarmClock(AlarmManager.AlarmClockInfo(n.second, show), pi)
        } catch (e: SecurityException) {
            am.setAndAllowWhileIdle(AlarmManager.RTC_WAKEUP, n.second, pi)
        }
    }
}

class AlarmReceiver : BroadcastReceiver() {
    override fun onReceive(c: Context, i: Intent) {
        val t = i.getLongExtra("time", System.currentTimeMillis())
        val label = i.getStringExtra("label") ?: "Wecker"
        // Sofort den nächsten Termin der Serie planen
        Scheduler.reschedule(c, maxOf(t, System.currentTimeMillis() - 1000))
        // Sicherheitscheck: "heute aus" könnte inzwischen gesetzt sein
        if (t < Prefs(c).skipUntil) return
        RingService.start(
            c, label,
            check = i.getBooleanExtra("check", false),
            checkSec = i.getIntExtra("checkSec", 120)
        )
    }
}

class BootReceiver : BroadcastReceiver() {
    override fun onReceive(c: Context, i: Intent) {
        Scheduler.reschedule(c)
        val p = Prefs(c)
        // Wurde das Handy während des Klingelns neu gestartet? Dann weiterklingeln.
        if (p.ringActive && i.action == Intent.ACTION_BOOT_COMPLETED) {
            try {
                RingService.start(c, p.ringLabel ?: "Wecker", p.ringCheck, p.ringCheckSec, resume = true)
            } catch (e: Exception) {
            }
        }
    }
}
