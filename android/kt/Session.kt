package ru.ventusceleri.pary

import android.content.Context
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.time.Instant
import java.time.LocalDate
import java.time.temporal.ChronoUnit

/** Final assessment: exam or credit (зачёт / дифф. зачёт). */
val Lesson.isFinal: Boolean
    get() = ty.lowercase().let { isExam || it.startsWith("зач") || "зачет" in it || "зачёт" in it }
val Lesson.isConsultation: Boolean get() = ty.lowercase().startsWith("консульт")
val Lesson.isSessionEvent: Boolean get() = isFinal || isConsultation

/** Exam session view: on when exams are ahead and no regular classes are left before the first one. */
object Session {
    data class Item(val final: TimedLesson, val consultation: TimedLesson?, val prepDays: Int)

    fun isActive(all: List<TimedLesson>, now: Instant): Boolean {
        val live = all.filter { !it.lesson.isCancelled && it.end > now }
        val first = live.filter { it.lesson.isFinal }.minByOrNull { it.start } ?: return false
        return live.none { !it.lesson.isSessionEvent && it.start < first.start }
    }

    fun items(all: List<TimedLesson>, now: Instant): List<Item> {
        val live = all.filter { !it.lesson.isCancelled && it.end > now }.sortedBy { it.start }
        var prev = now.atZone(Schedule.zone).toLocalDate()
        var prevStart = now
        return live.filter { it.lesson.isFinal }.mapIndexed { i, f ->
            val cons = live.lastOrNull {
                it.lesson.isConsultation && it.lesson.s == f.lesson.s && it.start < f.start && it.start >= prevStart
            }
            val days = ChronoUnit.DAYS.between(prev, f.day).toInt()
            prev = f.day; prevStart = f.start
            Item(f, cons, maxOf(0, if (i == 0) days else days - 1))
        }
    }

    /** «5 дней», «1 день», «2 дня». */
    fun days(n: Int): String {
        val m10 = n % 10; val m100 = n % 100
        val w = if (m10 == 1 && m100 != 11) "день" else if (m10 in 2..4 && m100 !in 12..14) "дня" else "дней"
        return "$n $w"
    }

    fun countdown(day: LocalDate, today: LocalDate): String {
        val d = ChronoUnit.DAYS.between(today, day).toInt()
        return when {
            d < 1 -> "сегодня"
            d == 1 -> "завтра"
            else -> "через ${days(d)}"
        }
    }
}

/**
 * «Что изменилось»: compares each fresh download with the last schedule the app showed for the group (own
 * snapshot, not the cache the widget also rewrites). Lessons from today on, after the user's filter.
 * Found lines stay until the user closes the banner.
 */
object Changes {
    private data class Entry(val d: String, val t: String, val s: String, val ty: String, val r: String,
                             val st: String, val sg: Int) {
        val key get() = "$d|$t|$s|$ty|$sg"
        fun json() = JSONObject().put("d", d).put("t", t).put("s", s).put("ty", ty).put("r", r).put("st", st).put("sg", sg)
    }

    private fun dir(ctx: Context) = File(ctx.filesDir, "changes").apply { mkdirs() }
    private fun seenFile(ctx: Context, g: Int) = File(dir(ctx), "seen-$g.json")
    private fun pendingFile(ctx: Context, g: Int) = File(dir(ctx), "pending-$g.json")

    fun pending(ctx: Context, group: Int): List<String> = runCatching {
        val a = JSONArray(pendingFile(ctx, group).readText())
        (0 until a.length()).map { a.getString(it) }
    }.getOrDefault(emptyList())

    fun dismiss(ctx: Context, group: Int) { pendingFile(ctx, group).delete() }

    fun update(ctx: Context, group: Int, lessons: List<TimedLesson>, record: Boolean) {
        val today = Schedule.today()
        val entries = lessons.filter { !it.day.isBefore(today) }.map {
            Entry(it.lesson.d, it.lesson.t, it.lesson.s, it.lesson.ty, it.lesson.r, it.lesson.st, it.lesson.sg)
        }
        val seenRaw = runCatching { seenFile(ctx, group).readText() }.getOrNull()
        seenFile(ctx, group).writeText(JSONArray().apply { entries.forEach { put(it.json()) } }.toString())
        if (!record || seenRaw == null) return
        val seen = runCatching {
            val a = JSONArray(seenRaw)
            (0 until a.length()).map { a.getJSONObject(it) }.map {
                Entry(it.getString("d"), it.getString("t"), it.getString("s"), it.getString("ty"), it.getString("r"),
                      it.getString("st"), it.getInt("sg"))
            }
        }.getOrDefault(emptyList())
        val todayIso = today.toString()
        val old = seen.filter { it.d >= todayIso }.associateBy { it.key }
        val new = entries.associateBy { it.key }

        val lines = mutableListOf<Pair<String, String>>()
        val added = new.values.filter { it.key !in old }.toMutableList()
        val removed = old.values.filter { it.key !in new }.toMutableList()
        for (r in removed.toList()) {
            val i = added.indexOfFirst { it.d == r.d && it.s == r.s && it.ty == r.ty && it.sg == r.sg }
            if (i >= 0) {
                val a = added.removeAt(i)
                lines += sortKey(a) to "${label(a)}: перенесена ${r.t} → ${a.t}"
                removed.remove(r)
            }
        }
        added.forEach { lines += sortKey(it) to "${label(it)}: новая пара в ${it.t}" + if (it.r.isEmpty()) "" else ", ауд. ${it.r}" }
        removed.forEach { lines += sortKey(it) to "${label(it)} в ${it.t}: пары больше нет" }
        for ((k, n) in new) {
            val o = old[k] ?: continue
            if (o.r != n.r && n.r.isNotEmpty()) lines += sortKey(n) to "${label(n)} в ${n.t}: аудитория ${o.r.ifEmpty { "—" }} → ${n.r}"
            if (o.st.isEmpty() && n.st.isNotEmpty()) lines += sortKey(n) to "${label(n)} в ${n.t}: ${n.st.lowercase()}"
        }
        if (lines.isEmpty()) return
        val all = pending(ctx, group).toMutableList()
        lines.sortedBy { it.first }.map { it.second }.forEach { if (it !in all) all += it }
        pendingFile(ctx, group).writeText(JSONArray(all).toString())
    }

    private fun sortKey(e: Entry) = e.d + e.t.padStart(5, '0')
    private fun label(e: Entry): String {
        val day = runCatching { Schedule.dayLabel(LocalDate.parse(e.d)) }.getOrDefault(e.d)
        return "$day · ${Schedule.shortName(e.s)}"
    }
}
