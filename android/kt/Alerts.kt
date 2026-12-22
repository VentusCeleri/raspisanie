package ru.ventusceleri.pary

import android.app.AlarmManager
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.RectF
import android.graphics.Typeface
import android.os.Build
import androidx.compose.ui.graphics.toArgb
import java.io.File
import java.time.Duration
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneId

/**
 * «Напоминания» (a notification N minutes before each class) and «Пара в шторке» (an ongoing notification with the
 * current or next class and a countdown). Both run on one inexact alarm that re-arms itself for the next moment
 * something changes; no server needed.
 */
object Alerts {
    private const val CH_REMIND = "remind"
    private const val CH_LIVE = "live"
    private const val LIVE_ID = 7001
    /** How long before a class the ongoing notification appears. */
    private val LEAD: Duration = Duration.ofMinutes(90)
    val reminderOptions = listOf(5, 10, 15, 30)

    private fun lessons(ctx: Context, s: AppSettings): List<TimedLesson> {
        val g = s.groupId ?: return emptyList()
        return Repository.cached(ctx, g)?.timed(s.filter)?.filter { !it.lesson.isCancelled }?.sortedBy { it.start } ?: emptyList()
    }

    private fun canNotify(ctx: Context) = Build.VERSION.SDK_INT < 33 ||
        ctx.checkSelfPermission(android.Manifest.permission.POST_NOTIFICATIONS) == PackageManager.PERMISSION_GRANTED

    private fun channels(nm: NotificationManager) {
        nm.createNotificationChannel(NotificationChannel(CH_REMIND, "Напоминания о парах", NotificationManager.IMPORTANCE_HIGH))
        nm.createNotificationChannel(NotificationChannel(CH_LIVE, "Пара сейчас", NotificationManager.IMPORTANCE_LOW).apply {
            setShowBadge(false)
        })
    }

    private fun openApp(ctx: Context) = PendingIntent.getActivity(ctx, 0,
        Intent(ctx, MainActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TOP),
        PendingIntent.FLAG_IMMUTABLE)

    /** Posts what is due now and arms the alarm for the next change. `fired` = called from the alarm. */
    fun sync(ctx: Context, fired: Boolean = false) {
        val s = Repository.settings(ctx).value
        val nm = ctx.getSystemService(NotificationManager::class.java)
        channels(nm)
        val now = Instant.now()
        val all = lessons(ctx, s)
        val remind = s.remindMinutes
        val ok = canNotify(ctx)

        // Reminders that came due since the alarm was armed (late by up to 5 min is fine, older are skipped).
        if (fired && remind != null && ok) {
            val before = Duration.ofMinutes(remind.toLong())
            all.distinctBy { it.start }.filter {
                val at = it.start.minus(before)
                !at.isAfter(now.plusSeconds(30)) && at.isAfter(now.minus(Duration.ofMinutes(5)))
            }.forEach { postReminder(ctx, nm, it, remind) }
        }

        // Ongoing «пара сейчас».
        val live = all.filter { it.end > now }
        val cur = live.firstOrNull()
        if (s.livePair && ok && cur != null && Duration.between(now, cur.start) < LEAD) {
            val next = live.drop(1).firstOrNull { it.start >= cur.end && it.day == cur.day }
            postLive(ctx, nm, cur, next, now)
        } else nm.cancel(LIVE_ID)

        // Next moment anything changes.
        val moments = buildList {
            if (remind != null) all.forEach { add(it.start.minus(Duration.ofMinutes(remind.toLong()))) }
            if (s.livePair) all.forEach { add(it.start.minus(LEAD)); add(it.start); add(it.end) }
        }.filter { it.isAfter(now.plusSeconds(1)) }
        val pi = PendingIntent.getBroadcast(ctx, 2, Intent(ctx, AlertReceiver::class.java),
                                            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE)
        val am = ctx.getSystemService(AlarmManager::class.java)
        val nextAt = moments.minOrNull()
        if (nextAt == null) am.cancel(pi) else am.setAndAllowWhileIdle(AlarmManager.RTC_WAKEUP, nextAt.toEpochMilli(), pi)
    }

    private fun room(l: Lesson) = if (l.r.isEmpty()) "аудитория не указана" else "ауд. ${l.r}"

    private fun postReminder(ctx: Context, nm: NotificationManager, t: TimedLesson, m: Int) {
        val l = t.lesson
        val n = android.app.Notification.Builder(ctx, CH_REMIND)
            .setSmallIcon(android.R.drawable.ic_popup_reminder)
            .setContentTitle("Через $m мин · ${room(l)}")
            .setContentText("${Schedule.shortName(l.s)} — ${Schedule.typeLabel(l.ty)}, ${l.t}–${t.endText}")
            .setContentIntent(openApp(ctx))
            .setAutoCancel(true)
            .setTimeoutAfter(Duration.between(Instant.now(), t.end).toMillis().coerceAtLeast(60_000))
            .build()
        nm.notify((t.start.epochSecond % 100_000).toInt(), n)
    }

    private fun postLive(ctx: Context, nm: NotificationManager, t: TimedLesson, next: TimedLesson?, now: Instant) {
        val l = t.lesson
        val ongoing = !now.isBefore(t.start)
        val text = buildString {
            append(if (ongoing) "До конца пары" else "Начало в ${l.t}")
            append(" · ${Schedule.typeLabel(l.ty)} ${l.t}–${t.endText}")
            next?.let { append("\nДальше: ${Schedule.shortName(it.lesson.s)} в ${it.lesson.t}" +
                               if (it.lesson.r.isEmpty()) "" else ", ауд. ${it.lesson.r}") }
        }
        val n = android.app.Notification.Builder(ctx, CH_LIVE)
            .setSmallIcon(android.R.drawable.ic_menu_my_calendar)
            .setContentTitle("${l.r.ifEmpty { "—" }} · ${Schedule.shortName(l.s)}")
            .setContentText(text.lineSequence().first())
            .setStyle(android.app.Notification.BigTextStyle().bigText(text))
            .setWhen((if (ongoing) t.end else t.start).toEpochMilli())
            .setShowWhen(true)
            .setUsesChronometer(true)
            .setChronometerCountDown(true)
            .setOngoing(true)
            .setOnlyAlertOnce(true)
            .setCategory(android.app.Notification.CATEGORY_EVENT)
            .setContentIntent(openApp(ctx))
            .setTimeoutAfter(Duration.between(now, t.end).toMillis().coerceAtLeast(1000))
            .build()
        nm.notify(LIVE_ID, n)
    }
}

class AlertReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        Alerts.sync(context.applicationContext, fired = true)
    }
}

/** «Поделиться днём»: the day's classes drawn as a PNG for a chat. */
object DayShare {
    fun share(ctx: Context, group: String, day: LocalDate, lessons: List<TimedLesson>, c: Swatch) {
        val file = render(ctx, group, day, lessons, c)
        val uri = androidx.core.content.FileProvider.getUriForFile(ctx, ctx.packageName + ".share", file)
        val send = Intent(Intent.ACTION_SEND).apply {
            type = "image/png"
            putExtra(Intent.EXTRA_STREAM, uri)
            addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
        }
        ctx.startActivity(Intent.createChooser(send, "Поделиться днём"))
    }

    private fun render(ctx: Context, group: String, day: LocalDate, lessons: List<TimedLesson>, c: Swatch): File {
        val d = 3f // px per dp
        val w = (390 * d).toInt()
        val pad = 22 * d
        val rowH = 74 * d
        val gap = 10 * d
        val h = (pad * 2 + 70 * d + (if (lessons.isEmpty()) 30 * d else lessons.size * (rowH + gap)) + 24 * d).toInt()
        val bmp = Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888)
        val cv = Canvas(bmp)
        cv.drawColor(c.bg.toArgb())
        fun paint(color: Int, size: Float, bold: Boolean = false) = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            this.color = color; textSize = size * d
            typeface = Typeface.create(Typeface.DEFAULT, if (bold) Typeface.BOLD else Typeface.NORMAL)
        }
        val ink = c.ink.toArgb(); val muted = c.muted.toArgb()
        var y = pad + 15 * d
        cv.drawText(group, pad, y, paint(c.accent.toArgb(), 15f, true))
        y += 32 * d
        val title = Schedule.weekdayFull[day.dayOfWeek.value - 1].replaceFirstChar { it.uppercase() } + ", " + Schedule.longDate(day)
        cv.drawText(title, pad, y, paint(ink, 24f, true))
        y += 22 * d
        if (lessons.isEmpty()) { cv.drawText("Пар нет", pad, y + 18 * d, paint(muted, 17f)); y += 30 * d }
        val card = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = c.card.toArgb() }
        val roomP = paint(ink, 18f, true)
        for (t in lessons) {
            val l = t.lesson
            cv.drawRoundRect(RectF(pad, y, w - pad, y + rowH), 14 * d, 14 * d, card)
            val x0 = pad + 12 * d
            cv.drawText(l.t, x0, y + 26 * d, paint(ink, 16f, true))
            cv.drawText(t.endText, x0, y + 46 * d, paint(muted, 13f))
            val room = ellipsize(l.shortRoom, roomP, 130 * d)
            val roomW = roomP.measureText(room)
            cv.drawText(room, w - pad - 12 * d - roomW, y + 28 * d, roomP)
            val x1 = x0 + 62 * d
            val maxW = w - pad - 24 * d - roomW - x1
            val subj = paint(ink, 16f, true).apply { isStrikeThruText = l.isCancelled }
            cv.drawText(ellipsize(Schedule.shortName(l.s), subj, maxW), x1, y + 26 * d, subj)
            val sub = if (l.isCancelled) l.st else listOf(Schedule.typeLabel(l.ty), l.te).filter { it.isNotEmpty() }.joinToString(" · ")
            val subP = paint(if (l.isCancelled) c.exam.toArgb() else muted, 13f)
            cv.drawText(ellipsize(sub, subP, maxW), x1, y + 48 * d, subP)
            y += rowH + gap
        }
        cv.drawText("Пары РГУ — расписание Губкинского", pad, y + 14 * d, paint(muted, 12f))
        val dir = File(ctx.cacheDir, "share").apply { mkdirs() }
        val f = File(dir, "day.png")
        f.outputStream().use { bmp.compress(Bitmap.CompressFormat.PNG, 100, it) }
        return f
    }

    private fun ellipsize(s: String, p: Paint, maxW: Float): String {
        if (p.measureText(s) <= maxW) return s
        var t = s
        while (t.isNotEmpty() && p.measureText("$t…") > maxW) t = t.dropLast(1)
        return "$t…"
    }
}
