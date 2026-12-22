package ru.ventusceleri.pary

import android.content.Context
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.withContext
import java.io.File
import java.net.HttpURLConnection
import java.net.URL

data class GroupRef(val id: Int, val code: String)

data class AppSettings(
    val groupId: Int? = null,
    val groupCode: String? = null,
    /** All followed groups, user order. Empty in settings saved before 2.2. */
    val savedGroups: List<GroupRef> = emptyList(),
    val subgroup: Int = 1,
    val showMilitary: Boolean = false,
    val theme: String = ThemeId.SAND.key,
    val appearance: String = Appearance.SYSTEM.key,
    /** Hidden subjects per group id: "Предмет" (whole subject) or "Предмет|Преподаватель". */
    val hiddenSubjects: Map<Int, Set<String>> = emptyMap(),
    /** Optional features (Настройки → «Функции»), on by default. */
    val sessionMode: Boolean = true,
    val showChanges: Boolean = true,
    /** «Напоминания»: minutes before a class; null = off (default). */
    val remindMinutes: Int? = null,
    /** «Пара в шторке»: ongoing notification; off by default. */
    val livePair: Boolean = false,
    /** «Поделиться днём» button; on by default. */
    val shareDay: Boolean = true,
) {
    /** Filter for the main schedule (with cancelled classes, as on the day list). */
    /** «Календарь»: the group's .ics made by the server each night (hidden subjects not applied). */
    val calendarPath: String?
        get() = groupId?.let { "storage.yandexcloud.net/pary-rgu/ics/$it-$subgroup${if (showMilitary) "-m" else ""}.ics" }

    val filter: ScheduleFilter
        get() = ScheduleFilter(subgroup, showMilitary, includeCancelled = true, hidden = hidden(groupId))

    fun hidden(group: Int?): Set<String> = group?.let { hiddenSubjects[it] } ?: emptySet()

    fun withHidden(group: Int, keys: Set<String>): AppSettings =
        copy(hiddenSubjects = if (keys.isEmpty()) hiddenSubjects - group else hiddenSubjects + (group to keys))

    val themeId get() = ThemeId.from(theme)
    val appearanceMode get() = Appearance.from(appearance)

    /** Followed groups; always contains the active one. */
    val groups: List<GroupRef>
        get() {
            val id = groupId ?: return savedGroups
            return if (savedGroups.any { it.id == id }) savedGroups
                   else listOf(GroupRef(id, groupCode ?: "Группа")) + savedGroups
        }

    fun activate(g: GroupRef): AppSettings {
        val list = if (groups.any { it.id == g.id }) groups else groups + g
        return copy(savedGroups = list, groupId = g.id, groupCode = g.code)
    }

    fun remove(id: Int): AppSettings {
        val list = groups
        val i = list.indexOfFirst { it.id == id }
        if (list.size < 2 || i < 0) return this
        val rest = list.filterNot { it.id == id }
        if (groupId != id) return copy(savedGroups = rest)
        val n = rest[minOf(i, rest.size - 1)]
        return copy(savedGroups = rest, groupId = n.id, groupCode = n.code)
    }

    fun cycle(delta: Int): AppSettings {
        val list = groups
        val i = list.indexOfFirst { it.id == groupId }
        if (list.size < 2 || i < 0) return this
        val n = list[Math.floorMod(i + delta, list.size)]
        return copy(groupId = n.id, groupCode = n.code)
    }
}

data class LoadResult(val data: ScheduleData?, val offline: Boolean)

/** Newer build published on the site (pary-apk.json). */
data class UpdateInfo(val versionName: String, val versionCode: Long)

/** Settings (SharedPreferences) and schedule files (site + on-disk cache). Shared by app, widget and worker. */
object Repository {
    const val SITE = "https://ventusceleri.github.io/raspisanie/"
    /** Data mirrors in order: Yandex Object Storage (Russia) first, GitHub Pages as a fallback. */
    const val MIRROR = "https://storage.yandexcloud.net/pary-rgu/"
    val DATA_BASES = listOf(MIRROR, SITE)
    const val SHARE_URL = SITE + "app.html"
    /** Личный Telegram автора — жалобы и предложения (Макс, 22.12.2026). */
    const val CONTACT_URL = "https://t.me/Max_Neftega3"
    const val SHARE_MESSAGE = "Пары РГУ — расписание Губкина в телефоне"
    val legacyGroup = GroupInfo(9209, "РН-23-04", "")

    private const val PREFS = "pary"
    private var _settings: MutableStateFlow<AppSettings>? = null

    fun settings(ctx: Context): StateFlow<AppSettings> {
        _settings?.let { return it }
        return MutableStateFlow(loadSettings(ctx)).also { _settings = it }
    }

    fun update(ctx: Context, change: (AppSettings) -> AppSettings) {
        val flow = settings(ctx) as MutableStateFlow
        val new = change(flow.value)
        if (new == flow.value) return
        flow.value = new
        ctx.getSharedPreferences(PREFS, Context.MODE_PRIVATE).edit()
            .putInt("groupId", new.groupId ?: 0)
            .putString("groupCode", new.groupCode)
            .putString("groups", new.groups.joinToString(";") { "${it.id}:${it.code}" })
            .putInt("pg", new.subgroup)
            .putBoolean("mil", new.showMilitary)
            .putString("theme", new.theme)
            .putString("appearance", new.appearance)
            .putBoolean("sessionMode", new.sessionMode)
            .putBoolean("showChanges", new.showChanges)
            .putInt("remindMinutes", new.remindMinutes ?: 0)
            .putBoolean("livePair", new.livePair)
            .putBoolean("shareDay", new.shareDay)
            .putString("hidden", org.json.JSONObject().apply {
                new.hiddenSubjects.forEach { (g, keys) -> put(g.toString(), org.json.JSONArray(keys.sorted())) }
            }.toString())
            .apply()
    }

    private fun loadSettings(ctx: Context): AppSettings {
        val p = ctx.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
        var groupId = p.getInt("groupId", 0).takeIf { it > 0 }
        var groupCode = p.getString("groupCode", null)
        // Version 1.x (WebView) only knew РН-23-04 and stored the subgroup as "pg".
        if (groupId == null && p.contains("pg")) {
            groupId = legacyGroup.id; groupCode = legacyGroup.code
        }
        val saved = p.getString("groups", null).orEmpty().split(";").mapNotNull { part ->
            val id = part.substringBefore(":").toIntOrNull() ?: return@mapNotNull null
            GroupRef(id, part.substringAfter(":"))
        }
        return AppSettings(
            groupId = groupId, groupCode = groupCode, savedGroups = saved,
            subgroup = p.getInt("pg", 1), showMilitary = p.getBoolean("mil", false),
            theme = p.getString("theme", null) ?: ThemeId.SAND.key,
            appearance = p.getString("appearance", null) ?: Appearance.SYSTEM.key,
            sessionMode = p.getBoolean("sessionMode", true),
            showChanges = p.getBoolean("showChanges", true),
            remindMinutes = p.getInt("remindMinutes", 0).takeIf { it > 0 },
            livePair = p.getBoolean("livePair", false),
            shareDay = p.getBoolean("shareDay", true),
            hiddenSubjects = runCatching {
                val o = org.json.JSONObject(p.getString("hidden", null) ?: "{}")
                o.keys().asSequence().mapNotNull { k ->
                    val a = o.getJSONArray(k)
                    k.toIntOrNull()?.let { it to (0 until a.length()).map { i -> a.getString(i) }.toSet() }
                }.toMap()
            }.getOrDefault(emptyMap()),
        )
    }

    // ---- schedule

    private fun cacheFile(ctx: Context, group: Int) = File(ctx.filesDir, "group-$group.json")
    private fun groupsFile(ctx: Context) = File(ctx.filesDir, "groups.json")

    fun cached(ctx: Context, group: Int): ScheduleData? =
        runCatching { ScheduleData.parse(cacheFile(ctx, group).readText()) }.getOrNull()

    suspend fun load(ctx: Context, group: Int): LoadResult = withContext(Dispatchers.IO) {
        try {
            val text = get("g/$group.json")
            val data = ScheduleData.parse(text)
            cacheFile(ctx, group).writeText(text)
            LoadResult(data, offline = false)
        } catch (e: Exception) {
            LoadResult(cached(ctx, group), offline = true)
        }
    }

    const val RUSTORE_PACKAGE = "ru.vk.store"
    const val PLAY_PACKAGE = "com.android.vending"
    const val RUSTORE_PAGE = "https://www.rustore.ru/catalog/app/ru.ventusceleri.pary"
    const val APK_URL = MIRROR + "pary.apk"

    fun installedVersionCode(ctx: Context): Long = runCatching {
        val pi = ctx.packageManager.getPackageInfo(ctx.packageName, 0)
        if (android.os.Build.VERSION.SDK_INT >= 28) pi.longVersionCode else @Suppress("DEPRECATION") pi.versionCode.toLong()
    }.getOrDefault(0L)

    /** Store that installed the app (null — side-loaded APK). */
    fun installer(ctx: Context): String? = runCatching {
        if (android.os.Build.VERSION.SDK_INT >= 30) ctx.packageManager.getInstallSourceInfo(ctx.packageName).installingPackageName
        else @Suppress("DEPRECATION") ctx.packageManager.getInstallerPackageName(ctx.packageName)
    }.getOrNull()

    /** Checks pary-apk.json; returns info only if the site has a newer build than the installed one. */
    suspend fun checkUpdate(ctx: Context): UpdateInfo? = withContext(Dispatchers.IO) {
        // Google Play updates the app itself (and its policy forbids self-updates); debug builds — screenshots.
        if (installer(ctx) == PLAY_PACKAGE) return@withContext null
        if (ctx.applicationInfo.flags and android.content.pm.ApplicationInfo.FLAG_DEBUGGABLE != 0) return@withContext null
        runCatching {
            val o = org.json.JSONObject(get("pary-apk.json"))
            val name = o.optString("version")
            val code = if (o.has("code")) o.optLong("code") else name.substringAfter(".").toLongOrNull() ?: 0L
            if (code > installedVersionCode(ctx)) UpdateInfo(name, code) else null
        }.getOrNull()
    }

    fun cachedGroups(ctx: Context): List<GroupInfo> =
        runCatching { GroupInfo.parseIndex(groupsFile(ctx).readText()) }.getOrDefault(emptyList())

    suspend fun loadGroups(ctx: Context): List<GroupInfo> = withContext(Dispatchers.IO) {
        try {
            val text = get("groups.json")
            val list = GroupInfo.parseIndex(text)
            if (list.isNotEmpty()) groupsFile(ctx).writeText(text)
            list
        } catch (e: Exception) {
            cachedGroups(ctx)
        }
    }

    // ---- teachers (teachers.json + t/<id>.json, built by teachers.py from the group files)

    private fun teachersFile(ctx: Context) = File(ctx.filesDir, "teachers.json")
    private fun teacherFile(ctx: Context, id: String) = File(ctx.filesDir, "teacher-$id.json")

    fun cachedTeachers(ctx: Context): List<TeacherInfo> =
        runCatching { TeacherInfo.parseIndex(teachersFile(ctx).readText()) }.getOrDefault(emptyList())

    suspend fun loadTeachers(ctx: Context): List<TeacherInfo> = withContext(Dispatchers.IO) {
        try {
            val text = get("teachers.json")
            val list = TeacherInfo.parseIndex(text)
            if (list.isNotEmpty()) teachersFile(ctx).writeText(text)
            list
        } catch (e: Exception) {
            cachedTeachers(ctx)
        }
    }

    fun cachedTeacher(ctx: Context, id: String): ScheduleData? =
        runCatching { ScheduleData.parse(teacherFile(ctx, id).readText()) }.getOrNull()

    suspend fun loadTeacher(ctx: Context, id: String): LoadResult = withContext(Dispatchers.IO) {
        try {
            val text = get("t/$id.json")
            val data = ScheduleData.parse(text)
            teacherFile(ctx, id).writeText(text)
            LoadResult(data, offline = false)
        } catch (e: Exception) {
            LoadResult(cachedTeacher(ctx, id), offline = true)
        }
    }

    /** Recently opened teachers, newest first: "id|name;…". */
    fun recentTeachers(ctx: Context): List<TeacherInfo> =
        ctx.getSharedPreferences(PREFS, Context.MODE_PRIVATE).getString("recentTeachers", null).orEmpty()
            .split(";").mapNotNull { part ->
                val id = part.substringBefore("|"); val name = part.substringAfter("|", "")
                if (id.isEmpty() || name.isEmpty()) null else TeacherInfo(id, name, emptyList())
            }

    fun saveRecentTeachers(ctx: Context, list: List<TeacherInfo>) {
        ctx.getSharedPreferences(PREFS, Context.MODE_PRIVATE).edit()
            .putString("recentTeachers", list.joinToString(";") { "${it.id}|${it.name}" }).apply()
    }

    private fun get(path: String): String {
        var last: Exception = IllegalStateException("no mirrors")
        for (base in DATA_BASES) {
            try {
                return get(base, path)
            } catch (e: Exception) {
                last = e
            }
        }
        throw last
    }

    private fun get(base: String, path: String): String {
        val url = URL(base + path + "?t=" + System.currentTimeMillis() / 60000)
        val c = url.openConnection() as HttpURLConnection
        c.connectTimeout = 10_000
        c.readTimeout = 15_000
        c.useCaches = false
        try {
            if (c.responseCode != 200) error("HTTP ${c.responseCode}")
            return c.inputStream.bufferedReader(Charsets.UTF_8).use { it.readText() }
        } finally {
            c.disconnect()
        }
    }
}
