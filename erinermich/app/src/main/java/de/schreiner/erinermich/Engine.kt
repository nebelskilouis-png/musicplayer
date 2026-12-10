package de.schreiner.erinermich

import android.app.AlarmManager
import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent

/** Plant die Termine und verschickt die Nachrichten. */
object Engine {

    /** Alles Fällige melden, danach den nächsten Termin stellen. */
    fun tick(c: Context) {
        val store = Store(c)
        val list = store.all()
        val now = System.currentTimeMillis()
        val fired = list.filter { it.fire(now) }
        if (fired.isNotEmpty()) {
            store.save(list)
            for (r in fired) Notif.show(c, r, silent = false)
        }
        schedule(c, list)
    }

    private fun schedule(c: Context, list: List<Reminder>) {
        val am = c.getSystemService(AlarmManager::class.java) ?: return
        val pi = PendingIntent.getBroadcast(
            c, 1, Intent(c, AlarmReceiver::class.java),
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )
        val t = list.map { it.next() }.filter { it > 0 }.minOrNull()
        if (t == null) {
            am.cancel(pi)
            return
        }
        try {
            am.setExactAndAllowWhileIdle(AlarmManager.RTC_WAKEUP, t, pi)
        } catch (e: SecurityException) {
            am.setAndAllowWhileIdle(AlarmManager.RTC_WAKEUP, t, pi)
        }
    }

    /** Offene Nachrichten leise wieder hinlegen (nach Neustart oder Update sind sie sonst weg). */
    fun restoreOpen(c: Context) {
        for (r in Store(c).all()) if (r.open > 0) Notif.show(c, r, silent = true)
    }

    fun done(c: Context, id: Int) = change(c, id) { it.finish(System.currentTimeMillis()) }

    fun later(c: Context, id: Int, until: Long) = change(c, id) { it.later(until) }

    fun delete(c: Context, id: Int) {
        Store(c).delete(id)
        Notif.cancel(c, id)
        tick(c)
    }

    fun put(c: Context, r: Reminder) {
        Store(c).put(r)
        if (r.open == 0L) Notif.cancel(c, r.id) else Notif.show(c, r, silent = true)
        tick(c)
    }

    private fun change(c: Context, id: Int, f: (Reminder) -> Unit) {
        val s = Store(c)
        val r = s.get(id)
        if (r != null) {
            f(r)
            s.put(r)
        }
        Notif.cancel(c, id)
        tick(c)
    }
}

object Notif {
    const val CH = "erinnerung"
    const val DONE = "de.schreiner.erinermich.DONE"
    const val LATER = "de.schreiner.erinermich.LATER"

    private fun nm(c: Context): NotificationManager = c.getSystemService(NotificationManager::class.java)

    fun ensureChannel(c: Context) {
        if (nm(c).getNotificationChannel(CH) != null) return
        val ch = NotificationChannel(CH, "Erinnerungen", NotificationManager.IMPORTANCE_HIGH)
        ch.enableVibration(true)
        ch.enableLights(true)
        ch.lockscreenVisibility = Notification.VISIBILITY_PUBLIC
        nm(c).createNotificationChannel(ch)
    }

    fun cancel(c: Context, id: Int) = nm(c).cancel(id)

    private fun act(c: Context, r: Reminder, action: String): PendingIntent = PendingIntent.getBroadcast(
        c, r.id, Intent(c, ActionReceiver::class.java).setAction(action).putExtra("id", r.id),
        PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
    )

    fun show(c: Context, r: Reminder, silent: Boolean) {
        ensureChannel(c)
        val flags = PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        val nav = Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TOP or Intent.FLAG_ACTIVITY_SINGLE_TOP
        val open = PendingIntent.getActivity(c, 2, Intent(c, MainActivity::class.java).addFlags(nav), flags)
        val choose = PendingIntent.getActivity(
            c, r.id,
            Intent(c, MainActivity::class.java).setAction("choose").addFlags(nav).putExtra("choose", r.id),
            flags
        )
        val done = act(c, r, DONE)
        val n = Notification.Builder(c, CH)
            .setSmallIcon(R.drawable.ic_bell)
            .setColor(0xFFFFD34D.toInt())
            .setContentTitle(r.text)
            .setContentText(Fmt.time(r.open))
            .setCategory(Notification.CATEGORY_REMINDER)
            .setVisibility(Notification.VISIBILITY_PUBLIC)
            .setWhen(r.open)
            .setShowWhen(true)
            .setGroup("r${r.id}")
            // Einzelne Nachricht einer Gruppe ohne eigene Meldung = lautlos
            .setGroupAlertBehavior(if (silent) Notification.GROUP_ALERT_SUMMARY else Notification.GROUP_ALERT_ALL)
            .setContentIntent(open)
            .setDeleteIntent(done)
            .addAction(Notification.Action.Builder(null, "Erledigt", done).build())
            .addAction(
                Notification.Action.Builder(
                    null, "Nochmal in ${Fmt.span(Store(c).snoozeMin)}", act(c, r, LATER)
                ).build()
            )
            .addAction(Notification.Action.Builder(null, "Später …", choose).build())
        // Lange Texte aufgeklappt ganz zeigen
        if (r.text.length > 35) {
            n.setStyle(Notification.BigTextStyle().setBigContentTitle(Fmt.time(r.open)).bigText(r.text))
        }
        try {
            nm(c).notify(r.id, n.build())
        } catch (e: SecurityException) {
        }
    }
}

class AlarmReceiver : BroadcastReceiver() {
    override fun onReceive(c: Context, i: Intent) = Engine.tick(c)
}

/** Knöpfe in der Nachricht und Wegwischen. */
class ActionReceiver : BroadcastReceiver() {
    override fun onReceive(c: Context, i: Intent) {
        val id = i.getIntExtra("id", -1)
        when (i.action) {
            Notif.DONE -> Engine.done(c, id)
            Notif.LATER -> Engine.later(c, id, System.currentTimeMillis() + Store(c).snoozeMin * 60_000L)
        }
    }
}

class BootReceiver : BroadcastReceiver() {
    override fun onReceive(c: Context, i: Intent) {
        if (i.action == Intent.ACTION_BOOT_COMPLETED || i.action == Intent.ACTION_MY_PACKAGE_REPLACED) {
            Engine.restoreOpen(c)
        }
        Engine.tick(c)
    }
}
