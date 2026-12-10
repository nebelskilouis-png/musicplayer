package de.schreiner.erinermich

import java.time.Instant
import java.time.LocalDate
import java.time.LocalDateTime
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import java.time.temporal.ChronoUnit
import java.util.Locale

enum class Rep(val label: String) {
    NONE("Einmal"),
    DAILY("Täglich"),
    WORKDAYS("Mo–Fr"),
    WEEKLY("Wöchentlich"),
    MONTHLY("Monatlich"),
    YEARLY("Jährlich")
}

/**
 * Eine Erinnerung. Alle Zeiten in Millisekunden, 0 = nicht gesetzt.
 * [start] erster Termin (Anker für Wiederholungen), [due] nächster planmäßiger Termin,
 * [snooze] "nochmal erinnern" um, [open] Nachricht ist draußen und wartet auf Antwort, [done] erledigt am.
 */
data class Reminder(
    val id: Int,
    var text: String,
    var start: Long,
    var rep: Rep = Rep.NONE,
    var due: Long = 0,
    var snooze: Long = 0,
    var open: Long = 0,
    var done: Long = 0
) {
    fun next(): Long = listOf(due, snooze).filter { it > 0 }.minOrNull() ?: 0

    fun plan(at: Long, r: Rep, now: Long) {
        start = at
        rep = r
        due = if (r == Rep.NONE) at else Times.after(at, r, now)
        snooze = 0
        open = 0
        done = 0
    }

    /** Fällig? Dann auf "offen" stellen und bei Wiederholungen den nächsten Termin setzen. */
    fun fire(now: Long): Boolean {
        val dueHit = due in 1..now
        val snoozeHit = snooze in 1..now
        if (!dueHit && !snoozeHit) return false
        if (dueHit) due = if (rep == Rep.NONE) 0 else Times.after(start, rep, now)
        snooze = 0
        open = now
        return true
    }

    fun later(until: Long) {
        open = 0
        done = 0
        snooze = until
    }

    fun finish(now: Long) {
        open = 0
        snooze = 0
        if (rep == Rep.NONE) {
            due = 0
            done = now
        }
    }
}

object Times {
    private val zone: ZoneId get() = ZoneId.systemDefault()

    fun local(ms: Long): LocalDateTime = Instant.ofEpochMilli(ms).atZone(zone).toLocalDateTime()
    fun ms(t: LocalDateTime): Long = t.atZone(zone).toInstant().toEpochMilli()

    /** Erster Termin der Serie, der nach [after] liegt. Immer vom Anker aus gerechnet (31. bleibt 31.). */
    fun after(start: Long, rep: Rep, after: Long): Long {
        val s = local(start)
        val a = local(after)
        val unit = when (rep) {
            Rep.NONE -> return start
            Rep.DAILY, Rep.WORKDAYS -> ChronoUnit.DAYS
            Rep.WEEKLY -> ChronoUnit.WEEKS
            Rep.MONTHLY -> ChronoUnit.MONTHS
            Rep.YEARLY -> ChronoUnit.YEARS
        }
        var n = maxOf(0L, unit.between(s, a) - 1)
        while (true) {
            val d = s.plus(n, unit)
            n++
            if (rep == Rep.WORKDAYS && d.dayOfWeek.value > 5) continue
            val t = ms(d)
            if (t > after) return t
        }
    }

    /** Nächstes Mal [hour] Uhr, mindestens eine halbe Stunde entfernt. */
    fun nextHour(hour: Int, now: Long): Long {
        val t = local(now).toLocalDate().atTime(hour, 0)
        return if (ms(t) > now + 30 * 60_000) ms(t) else ms(t.plusDays(1))
    }
}

object Fmt {
    private val short = DateTimeFormatter.ofPattern("EE d. MMM", Locale.GERMAN)
    private val long = DateTimeFormatter.ofPattern("EEEE, d. MMMM", Locale.GERMAN)
    private val longYear = DateTimeFormatter.ofPattern("d. MMMM yyyy", Locale.GERMAN)
    private val shortYear = DateTimeFormatter.ofPattern("dd.MM.yyyy", Locale.GERMAN)
    private val hm = DateTimeFormatter.ofPattern("HH:mm", Locale.GERMAN)

    fun time(ms: Long): String = Times.local(ms).format(hm)

    private fun near(d: LocalDate): String? {
        val t = LocalDate.now()
        return when (d) {
            t.minusDays(1) -> "Gestern"
            t -> "Heute"
            t.plusDays(1) -> "Morgen"
            else -> null
        }
    }

    fun day(ms: Long): String {
        val d = Times.local(ms).toLocalDate()
        return near(d) ?: d.format(if (d.year == LocalDate.now().year) short else shortYear)
    }

    fun dayLong(ms: Long): String {
        val d = Times.local(ms).toLocalDate()
        return near(d) ?: d.format(if (d.year == LocalDate.now().year) long else longYear)
    }

    fun moment(ms: Long): String = day(ms) + " " + time(ms)

    fun span(min: Int): String = when {
        min < 60 -> "$min Min"
        min % 60 == 0 -> "${min / 60} Std"
        else -> "${min / 60} Std ${min % 60} Min"
    }
}
