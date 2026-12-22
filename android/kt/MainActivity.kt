package ru.ventusceleri.pary

import android.app.Application
import android.content.Intent
import android.net.Uri
import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.SystemBarStyle
import androidx.activity.compose.BackHandler
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.detectHorizontalDragGestures
import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.foundation.lazy.grid.items
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.KeyboardArrowLeft
import androidx.compose.material.icons.automirrored.filled.KeyboardArrowRight
import androidx.compose.material.icons.filled.Check
import androidx.compose.material.icons.filled.DateRange
import androidx.compose.material.icons.filled.Notifications
import androidx.compose.material.icons.filled.Person
import androidx.compose.material.icons.filled.Refresh
import androidx.compose.material.icons.filled.Search
import androidx.compose.material.icons.filled.Settings
import androidx.compose.material.icons.filled.Share
import androidx.compose.material3.*
import androidx.compose.material3.pulltorefresh.PullToRefreshBox
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextDecoration
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewModelScope
import androidx.lifecycle.viewmodel.compose.viewModel
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.launch
import java.time.Instant
import java.time.LocalDate

class AppViewModel(app: Application) : AndroidViewModel(app) {
    private val ctx get() = getApplication<Application>()
    val settings: StateFlow<AppSettings> = Repository.settings(app)
    val data = MutableStateFlow(settings.value.groupId?.let { Repository.cached(app, it) })
    val offline = MutableStateFlow(false)
    val loading = MutableStateFlow(false)
    val groups = MutableStateFlow(Repository.cachedGroups(app))
    val update = MutableStateFlow<UpdateInfo?>(null)
    /** «Что изменилось» lines for the active group. */
    val changes = MutableStateFlow(settings.value.groupId?.let { Changes.pending(app, it) } ?: emptyList())

    fun dismissChanges() {
        settings.value.groupId?.let { Changes.dismiss(ctx, it) }
        changes.value = emptyList()
    }

    fun checkUpdate() = viewModelScope.launch { update.value = Repository.checkUpdate(ctx) }

    /** Side-loaded (and old RuStore) installs → download the new APK; RuStore was dropped 14.12.2026. */
    fun openUpdate(activity: android.content.Context) {
        val url = Repository.APK_URL
        activity.startActivity(Intent(Intent.ACTION_VIEW, Uri.parse(url)))
    }
    private var lastFetch = 0L

    fun change(f: (AppSettings) -> AppSettings) {
        val old = settings.value
        val oldGroup = old.groupId
        Repository.update(ctx, f)
        val s = settings.value
        if (s.groupId != oldGroup) {
            data.value = s.groupId?.let { Repository.cached(ctx, it) }
            changes.value = s.groupId?.let { Changes.pending(ctx, it) } ?: emptyList()
            lastFetch = 0
            refresh()
        } else if (s.filter != old.filter) {
            // Subgroup / hidden subjects changed: re-baseline so it doesn't show up as "changes".
            val g = s.groupId; val d = data.value
            if (g != null && d != null) Changes.update(ctx, g, d.timed(s.filter), record = false)
        }
        WidgetUpdates.updateNow(ctx)
    }

    fun select(g: GroupInfo) = change { it.activate(GroupRef(g.id, g.code)) }
    fun activate(g: GroupRef) = change { it.activate(g) }
    fun remove(id: Int) = change { it.remove(id) }
    fun cycle(delta: Int) = change { it.cycle(delta) }

    fun refresh(force: Boolean = true) {
        val group = settings.value.groupId ?: return
        if (loading.value) return
        if (!force && System.currentTimeMillis() - lastFetch < 10 * 60_000) return
        viewModelScope.launch {
            loading.value = true
            val r = Repository.load(ctx, group)
            if (group == settings.value.groupId) {
                r.data?.let { data.value = it }
                offline.value = r.offline
                val fresh = r.data
                if (!r.offline && fresh != null) {
                    val s = settings.value
                    Changes.update(ctx, group, fresh.timed(s.filter), record = s.showChanges)
                    changes.value = Changes.pending(ctx, group)
                }
                if (!r.offline) {
                    lastFetch = System.currentTimeMillis()
                    WidgetUpdates.updateNow(ctx)
                    Stats.pingIfNeeded(ctx, group)
                }
            }
            loading.value = false
        }
    }

    // ---- teachers

    val teachers = MutableStateFlow(Repository.cachedTeachers(app))
    val teachersLoading = MutableStateFlow(false)
    val recentTeachers = MutableStateFlow(Repository.recentTeachers(app))
    val teacher = MutableStateFlow<TeacherInfo?>(null)
    val teacherData = MutableStateFlow<ScheduleData?>(null)
    val teacherOffline = MutableStateFlow(false)
    val teacherLoading = MutableStateFlow(false)
    private var teachersFetch = 0L

    fun loadTeachers(force: Boolean = false) {
        if (teachersLoading.value) return
        if (!force && System.currentTimeMillis() - teachersFetch < 30 * 60_000) return
        viewModelScope.launch {
            teachersLoading.value = true
            val list = Repository.loadTeachers(ctx)
            if (list.isNotEmpty()) { teachers.value = list; teachersFetch = System.currentTimeMillis() }
            teachersLoading.value = false
        }
    }

    fun openTeacher(t: TeacherInfo) {
        teacher.value = t
        teacherData.value = Repository.cachedTeacher(ctx, t.id)
        recentTeachers.value = (listOf(t) + recentTeachers.value.filter { it.id != t.id }).take(8)
        Repository.saveRecentTeachers(ctx, recentTeachers.value)
        refreshTeacher()
    }

    fun refreshTeacher() {
        val t = teacher.value ?: return
        viewModelScope.launch {
            teacherLoading.value = true
            val r = Repository.loadTeacher(ctx, t.id)
            if (teacher.value?.id == t.id) {
                r.data?.let { teacherData.value = it }
                teacherOffline.value = r.offline
            }
            teacherLoading.value = false
        }
    }

    fun loadGroups() = viewModelScope.launch {
        val list = Repository.loadGroups(ctx)
        if (list.isNotEmpty()) groups.value = list
        // Group chosen by id only (screenshot launch extras): fill in its code from the list.
        val s = settings.value
        if (s.groupId != null && s.groupCode == null) {
            list.firstOrNull { it.id == s.groupId }?.let { g ->
                Repository.update(ctx) { st -> st.copy(groupCode = g.code,
                    savedGroups = st.savedGroups.map { if (it.id == g.id) GroupRef(g.id, g.code) else it }) }
            }
        }
    }
}

private enum class Screen { MAIN, SETTINGS, GROUPS, TEACHER, SUBJECTS }

var openSettingsOnStart = false

class MainActivity : ComponentActivity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        applyLaunchExtras()
        WidgetUpdates.schedule(this)
        setContent {
            val vm: AppViewModel = viewModel()
            val settings by vm.settings.collectAsStateWithLifecycle()
            val dark = settings.appearanceMode.isDark(isSystemInDarkTheme())
            val c = settings.themeId.palette.colors(dark)
            LaunchedEffect(dark, c) {
                val bar = if (dark) SystemBarStyle.dark(android.graphics.Color.TRANSPARENT)
                          else SystemBarStyle.light(android.graphics.Color.TRANSPARENT, android.graphics.Color.TRANSPARENT)
                enableEdgeToEdge(bar, bar)
            }
            LaunchedEffect(Unit) {
                vm.refresh()
                vm.checkUpdate()
                if (settings.groupId != null && settings.groupCode == null) vm.loadGroups()
            }
            MaterialTheme(colorScheme = if (dark) darkColorScheme(primary = c.accent) else lightColorScheme(primary = c.accent)) {
                App(vm, settings, c)
            }
        }
    }

    /** Used by the screenshot workflow: `am start --ei groupId 9209 --es theme ocean --es appearance dark --ez openSettings true`. */
    private fun applyLaunchExtras() {
        val e = intent?.extras ?: return
        Repository.update(this) { s ->
            var n = s
            if (e.containsKey("groupId")) n = n.copy(groupId = e.getInt("groupId"), groupCode = null)
            e.getString("theme")?.let { n = n.copy(theme = it) }
            e.getString("appearance")?.let { n = n.copy(appearance = it) }
            n
        }
        openSettingsOnStart = e.getBoolean("openSettings", false)
    }

    override fun onResume() {
        super.onResume()
        WidgetUpdates.updateNow(this)
    }
}

@Composable
private fun App(vm: AppViewModel, s: AppSettings, c: Swatch) {
    var screen by remember { mutableStateOf(if (openSettingsOnStart) Screen.SETTINGS else Screen.MAIN) }
    var tab by remember { mutableIntStateOf(0) }
    val needsGroup = s.groupId == null
    val teachers by vm.teachers.collectAsStateWithLifecycle()
    val byName = remember(teachers) { teachers.associateBy { it.name } }
    val openTeacher: (TeacherInfo) -> Unit = { vm.openTeacher(it); screen = Screen.TEACHER }
    LaunchedEffect(Unit) { vm.loadTeachers() }
    val ctx = androidx.compose.ui.platform.LocalContext.current
    var showWhatsNew by remember { mutableStateOf(WhatsNew.shouldShow(ctx, hasGroup = !needsGroup)) }
    Box(Modifier.fillMaxSize().background(c.bg)) {
        when {
            needsGroup -> GroupPicker(vm, c, s, onboarding = true) {}
            screen == Screen.GROUPS -> GroupPicker(vm, c, s, onboarding = false) { screen = Screen.SETTINGS }
            screen == Screen.SETTINGS -> SettingsScreen(vm, s, c, onGroups = { screen = Screen.GROUPS },
                                                        onSubjects = { screen = Screen.SUBJECTS }) { screen = Screen.MAIN }
            screen == Screen.SUBJECTS -> SubjectsScreen(vm, s, c) { screen = Screen.SETTINGS }
            screen == Screen.TEACHER -> TeacherScreen(vm, c, byName, openTeacher) { screen = Screen.MAIN }
            else -> Column(Modifier.fillMaxSize()) {
                Box(Modifier.weight(1f)) {
                    if (tab == 0) MainScreen(vm, s, c, byName, openTeacher, openSettings = { screen = Screen.SETTINGS },
                                             openGroups = { screen = Screen.GROUPS })
                    else TeachersScreen(vm, c, openTeacher)
                }
                TabBar(tab, c) { tab = it }
            }
        }
        if (showWhatsNew && !needsGroup) WhatsNewScreen(c) { WhatsNew.markSeen(ctx); showWhatsNew = false }
    }
    BackHandler(enabled = !needsGroup && (screen != Screen.MAIN || tab != 0)) {
        when (screen) {
            Screen.GROUPS, Screen.SUBJECTS -> screen = Screen.SETTINGS
            Screen.MAIN -> tab = 0
            else -> screen = Screen.MAIN
        }
    }
    // Declared last so it wins while the "what's new" screen is open.
    BackHandler(enabled = showWhatsNew && !needsGroup) { WhatsNew.markSeen(ctx); showWhatsNew = false }
}

/** Bottom tabs: the group schedule and the teacher search. */
@Composable
private fun TabBar(tab: Int, c: Swatch, onSelect: (Int) -> Unit) {
    val colors = NavigationBarItemDefaults.colors(
        selectedIconColor = c.accent, selectedTextColor = c.accent, indicatorColor = c.accent.copy(alpha = 0.14f),
        unselectedIconColor = c.muted, unselectedTextColor = c.muted)
    NavigationBar(containerColor = c.card) {
        NavigationBarItem(tab == 0, { onSelect(0) }, icon = { Icon(Icons.Default.DateRange, null) },
                          label = { Text("Пары") }, colors = colors)
        NavigationBarItem(tab == 1, { onSelect(1) }, icon = { Icon(Icons.Default.Person, null) },
                          label = { Text("Преподаватели") }, colors = colors)
    }
}

/** Safe area for screens above the tab bar: the bar itself takes the bottom inset. */
private val topInsets get() = WindowInsetsSides.Top + WindowInsetsSides.Horizontal

// ---------------------------------------------------------------- teachers

@Composable
private fun TeachersScreen(vm: AppViewModel, c: Swatch, openTeacher: (TeacherInfo) -> Unit) {
    val teachers by vm.teachers.collectAsStateWithLifecycle()
    val loading by vm.teachersLoading.collectAsStateWithLifecycle()
    val recent by vm.recentTeachers.collectAsStateWithLifecycle()
    var query by rememberSaveable { mutableStateOf("") }
    val found = remember(teachers, query) { teachers.filter { it.matches(query) }.take(100) }

    Column(Modifier.fillMaxSize().windowInsetsPadding(WindowInsets.safeDrawing.only(topInsets))) {
        Text("Преподаватели", color = c.ink, fontSize = 20.sp, fontWeight = FontWeight.Bold,
             modifier = Modifier.padding(horizontal = 16.dp, vertical = 10.dp))
        OutlinedTextField(query, { query = it }, Modifier.fillMaxWidth().padding(horizontal = 16.dp),
            placeholder = { Text("Фамилия преподавателя") }, singleLine = true,
            leadingIcon = { Icon(Icons.Default.Search, null, tint = c.muted) },
            keyboardOptions = KeyboardOptions(autoCorrectEnabled = false),
            colors = OutlinedTextFieldDefaults.colors(focusedBorderColor = c.accent, unfocusedBorderColor = c.line,
                focusedTextColor = c.ink, unfocusedTextColor = c.ink, cursorColor = c.accent))
        if (teachers.isEmpty()) {
            Column(Modifier.fillMaxSize().padding(24.dp), horizontalAlignment = Alignment.CenterHorizontally,
                   verticalArrangement = Arrangement.Center) {
                if (loading) CircularProgressIndicator(color = c.accent)
                else {
                    Text("Не удалось загрузить список. Проверь интернет.", color = c.ink)
                    Spacer(Modifier.height(12.dp))
                    Button(onClick = { vm.loadTeachers(force = true) },
                           colors = ButtonDefaults.buttonColors(containerColor = c.accent)) { Text("Повторить") }
                }
            }
            return@Column
        }
        LazyColumn(contentPadding = PaddingValues(16.dp), verticalArrangement = Arrangement.spacedBy(2.dp)) {
            if (query.isBlank()) {
                if (recent.isNotEmpty()) {
                    item {
                        Text("НЕДАВНИЕ", color = c.muted, fontSize = 12.sp, fontWeight = FontWeight.SemiBold,
                             modifier = Modifier.padding(bottom = 4.dp))
                    }
                    items(recent, key = { "r" + it.id }) { TeacherRow(it, c) { openTeacher(it) } }
                }
                item {
                    Text("Начни вводить фамилию — покажу, где и когда у преподавателя пары. " +
                         "Всего в расписании: ${teachers.size}.", color = c.muted, fontSize = 13.sp,
                         modifier = Modifier.padding(top = 12.dp))
                }
            } else {
                if (found.isEmpty()) item { Text("Никого не нашёл", color = c.muted) }
                items(found, key = { it.id }) { TeacherRow(it, c) { openTeacher(it) } }
            }
        }
    }
}

@Composable
private fun TeacherRow(t: TeacherInfo, c: Swatch, onClick: () -> Unit) {
    Column(Modifier.fillMaxWidth().clip(RoundedCornerShape(10.dp)).background(c.card).clickable(onClick = onClick)
        .padding(horizontal = 14.dp, vertical = 12.dp)) {
        Text(t.name, color = c.ink, fontWeight = FontWeight.SemiBold, fontSize = 16.sp)
        if (t.subjects.isNotEmpty()) Text(t.subjects.joinToString(" · "), color = c.muted, fontSize = 12.sp,
                                          maxLines = 1, overflow = TextOverflow.Ellipsis)
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun TeacherScreen(vm: AppViewModel, c: Swatch, byName: Map<String, TeacherInfo>,
                          openTeacher: (TeacherInfo) -> Unit, close: () -> Unit) {
    val teacher by vm.teacher.collectAsStateWithLifecycle()
    val data by vm.teacherData.collectAsStateWithLifecycle()
    val loading by vm.teacherLoading.collectAsStateWithLifecycle()
    val offline by vm.teacherOffline.collectAsStateWithLifecycle()
    var now by remember { mutableStateOf(Instant.now()) }
    LaunchedEffect(Unit) { while (true) { delay(30_000); now = Instant.now() } }
    var selected by remember(teacher) { mutableStateOf(Schedule.today()) }
    val all = remember(data) {
        data?.timed(ScheduleFilter(0, showMilitary = true, includeCancelled = true)) ?: emptyList()
    }

    Column(Modifier.fillMaxSize().windowInsetsPadding(WindowInsets.safeDrawing)) {
        Row(Modifier.fillMaxWidth().padding(horizontal = 12.dp, vertical = 6.dp), verticalAlignment = Alignment.CenterVertically) {
            Pill("‹ Назад", c, close)
            Text(teacher?.name.orEmpty(), color = c.ink, fontWeight = FontWeight.SemiBold, fontSize = 17.sp,
                 maxLines = 1, overflow = TextOverflow.Ellipsis, textAlign = androidx.compose.ui.text.style.TextAlign.Center,
                 modifier = Modifier.weight(1f).padding(horizontal = 8.dp))
            Pill("Сегодня", c) { selected = Schedule.today() }
        }
        PullToRefreshBox(isRefreshing = loading, onRefresh = { vm.refreshTeacher() }, modifier = Modifier.fillMaxSize()) {
            LazyColumn(Modifier.fillMaxSize(), contentPadding = PaddingValues(16.dp, 8.dp, 16.dp, 32.dp),
                       verticalArrangement = Arrangement.spacedBy(16.dp)) {
                if (data == null) {
                    item { EmptyState(loading, c) { vm.refreshTeacher() } }
                } else {
                    item {
                        NowCard(all.filter { !it.lesson.isCancelled }, now, c,
                                emptyText = "В опубликованном расписании у преподавателя больше нет пар.")
                    }
                    item { WeekStrip(selected, { selected = it }, all, data?.meta?.upperMonday, c) }
                    item {
                        val d = Schedule.weekdayFull[selected.dayOfWeek.value - 1]
                        Text("$d, ${Schedule.longDate(selected)}", color = c.ink, fontSize = 20.sp, fontWeight = FontWeight.Bold)
                    }
                    val day = all.filter { it.day == selected }
                    if (day.isEmpty()) item { Text("Пар нет", color = c.muted) }
                    itemsIndexed(day, key = { i, l -> "d$i|${l.id}" }) { _, l -> LessonRow(l, now, c, byName, openTeacher) }
                    val exams = all.filter { it.lesson.isExam && it.end > now }
                    if (exams.isNotEmpty()) {
                        item { Text("Сессия", color = c.ink, fontSize = 20.sp, fontWeight = FontWeight.Bold) }
                        itemsIndexed(exams, key = { i, l -> "e$i|${l.id}" }) { _, l -> ExamRow(l, c) }
                    }
                }
                item {
                    Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
                        data?.meta?.updated?.takeIf { it.isNotEmpty() }?.let { Small("Обновлено: $it", c) }
                        if (offline && data != null) Small("Нет сети, показана последняя копия", c)
                        Small("Собрано из расписаний групп. Видно на 2–3 недели вперёд; " +
                              "однофамильцы с одинаковыми инициалами могут слиться.", c)
                    }
                }
            }
        }
    }
}

// ---------------------------------------------------------------- main

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun MainScreen(vm: AppViewModel, s: AppSettings, c: Swatch, byName: Map<String, TeacherInfo>,
                       openTeacher: (TeacherInfo) -> Unit, openSettings: () -> Unit, openGroups: () -> Unit) {
    val data by vm.data.collectAsStateWithLifecycle()
    val loading by vm.loading.collectAsStateWithLifecycle()
    val offline by vm.offline.collectAsStateWithLifecycle()
    val update by vm.update.collectAsStateWithLifecycle()
    val changes by vm.changes.collectAsStateWithLifecycle()
    val ctx = androidx.compose.ui.platform.LocalContext.current
    var now by remember { mutableStateOf(Instant.now()) }
    var regularDuringSession by remember { mutableStateOf(false) }
    LaunchedEffect(Unit) { while (true) { delay(30_000); now = Instant.now() } }
    var selected by remember { mutableStateOf(Schedule.today()) }

    val all = remember(data, s) {
        data?.timed(s.filter) ?: emptyList()
    }

    Column(Modifier.fillMaxSize().windowInsetsPadding(WindowInsets.safeDrawing.only(topInsets))) {
        Row(Modifier.fillMaxWidth().padding(horizontal = 12.dp, vertical = 6.dp), verticalAlignment = Alignment.CenterVertically) {
            Pill("Сегодня", c) { selected = Schedule.today() }
            Box(Modifier.weight(1f), contentAlignment = Alignment.Center) {
                GroupTitle(vm, s, c, onAdd = openGroups)
            }
            val ctx = androidx.compose.ui.platform.LocalContext.current
            IconButton(onClick = { shareApp(ctx) }, Modifier.clip(CircleShape).background(c.card)) {
                Icon(Icons.Default.Share, contentDescription = "Поделиться приложением", tint = c.accent)
            }
            Spacer(Modifier.width(8.dp))
            IconButton(onClick = openSettings, Modifier.clip(CircleShape).background(c.card)) {
                Icon(Icons.Default.Settings, contentDescription = "Настройки и оформление", tint = c.accent)
            }
        }
        PullToRefreshBox(isRefreshing = loading, onRefresh = { vm.refresh() }, modifier = Modifier.fillMaxSize()) {
            LazyColumn(Modifier.fillMaxSize(), contentPadding = PaddingValues(16.dp, 8.dp, 16.dp, 32.dp),
                       verticalArrangement = Arrangement.spacedBy(16.dp)) {
                update?.let { u -> item { UpdateBanner(u, c) { vm.openUpdate(ctx) } } }
                if (data == null) {
                    item { EmptyState(loading, c) { vm.refresh() } }
                } else {
                    if (s.showChanges && changes.isNotEmpty()) item { ChangesBanner(changes, c) { vm.dismissChanges() } }
                }
                val session = data != null && s.sessionMode && Session.isActive(all, now)
                if (session && !regularDuringSession) {
                    val items = Session.items(all, now)
                    items.firstOrNull()?.let { f -> item { SessionHero(f, c) } }
                    if (items.size > 1) {
                        item { Text("Дальше", color = c.ink, fontSize = 20.sp, fontWeight = FontWeight.Bold) }
                        itemsIndexed(items.drop(1), key = { i, it -> "s$i|${it.final.id}" }) { _, it -> SessionRow(it, c) }
                    }
                    item {
                        Text("Обычное расписание", color = c.accent, fontSize = 15.sp, fontWeight = FontWeight.SemiBold,
                             modifier = Modifier.clickable { regularDuringSession = true }.padding(vertical = 4.dp))
                    }
                } else if (data != null) {
                    if (session) item {
                        Text("Режим сессии", color = c.accent, fontSize = 15.sp, fontWeight = FontWeight.SemiBold,
                             modifier = Modifier.clickable { regularDuringSession = false }.padding(vertical = 4.dp))
                    }
                    item { NowCard(all.filter { !it.lesson.isCancelled }, now, c) }
                    item { WeekStrip(selected, { selected = it }, all, data?.meta?.upperMonday, c) }
                    val day = all.filter { it.day == selected }
                    item {
                        val d = Schedule.weekdayFull[selected.dayOfWeek.value - 1]
                        Row(verticalAlignment = Alignment.CenterVertically) {
                            Text("$d, ${Schedule.longDate(selected)}", color = c.ink, fontSize = 20.sp,
                                 fontWeight = FontWeight.Bold, modifier = Modifier.weight(1f))
                            if (s.shareDay) IconButton(onClick = {
                                DayShare.share(ctx, s.groupCode ?: "", selected, day, c)
                            }) { Icon(Icons.Default.Share, contentDescription = "Поделиться днём картинкой", tint = c.accent) }
                        }
                    }
                    if (day.isEmpty()) item { Text("Пар нет", color = c.muted) }
                    itemsIndexed(day, key = { i, l -> "d$i|${l.id}" }) { _, l -> LessonRow(l, now, c, byName, openTeacher) }
                    val exams = all.filter { it.lesson.isExam && it.end > now }
                    if (exams.isNotEmpty()) {
                        item { Text("Сессия", color = c.ink, fontSize = 20.sp, fontWeight = FontWeight.Bold) }
                        itemsIndexed(exams, key = { i, l -> "e$i|${l.id}" }) { _, l -> ExamRow(l, c) }
                    }
                }
                item {
                    Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
                        data?.meta?.updated?.takeIf { it.isNotEmpty() }?.let { Small("Обновлено с ЛК: $it", c) }
                        if (offline && data != null) Small("Нет сети, показана последняя копия", c)
                        Small("${s.subgroup} подгруппа · группа и подгруппа меняются в настройках", c)
                    }
                }
            }
        }
    }
}

/** Group code in the header: swipe left/right to switch followed groups, tap for a menu. */
@Composable
private fun GroupTitle(vm: AppViewModel, s: AppSettings, c: Swatch, onAdd: () -> Unit) {
    var menu by remember { mutableStateOf(false) }
    val groups = s.groups
    Column(
        Modifier.clip(RoundedCornerShape(12.dp)).clickable { menu = true }
            .pointerInput(groups.size, s.groupId) {
                var total = 0f
                detectHorizontalDragGestures(onDragStart = { total = 0f }, onDragEnd = {
                    if (total < -80) vm.cycle(1) else if (total > 80) vm.cycle(-1)
                }) { _, dx -> total += dx }
            }
            .padding(horizontal = 6.dp, vertical = 4.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
    ) {
        // Код группы всегда в одну строку: если не влезает (крупный шрифт в системе, длинный код) — уменьшаем кегль.
        val title = (s.groupCode ?: "Пары") + " ▾"
        var titleSize by remember(title) { mutableStateOf(18f) }
        Text(title, color = c.ink, fontWeight = FontWeight.SemiBold, fontSize = titleSize.sp,
             maxLines = 1, softWrap = false,
             onTextLayout = { if (it.hasVisualOverflow && titleSize > 10f) titleSize -= 1f })
        if (groups.size > 1) {
            Row(horizontalArrangement = Arrangement.spacedBy(4.dp), modifier = Modifier.padding(top = 3.dp)) {
                groups.forEach { g ->
                    Box(Modifier.size(5.dp).clip(CircleShape)
                        .background(if (g.id == s.groupId) c.accent else c.muted.copy(alpha = 0.4f)))
                }
            }
        }
        DropdownMenu(expanded = menu, onDismissRequest = { menu = false }, containerColor = c.card) {
            groups.forEach { g ->
                DropdownMenuItem(text = { Text(g.code, color = c.ink) }, onClick = { menu = false; vm.activate(g) },
                    trailingIcon = { if (g.id == s.groupId) Icon(Icons.Default.Check, null, tint = c.accent) })
            }
            HorizontalDivider(color = c.line)
            DropdownMenuItem(text = { Text("+ Добавить группу", color = c.accent) }, onClick = { menu = false; onAdd() })
        }
    }
}

@Composable
private fun UpdateBanner(u: UpdateInfo, c: Swatch, onUpdate: () -> Unit) {
    Row(Modifier.fillMaxWidth().clip(RoundedCornerShape(16.dp)).background(c.accent.copy(alpha = 0.14f))
        .border(1.dp, c.accent, RoundedCornerShape(16.dp)).padding(horizontal = 16.dp, vertical = 12.dp),
        verticalAlignment = Alignment.CenterVertically) {
        Column(Modifier.weight(1f)) {
            Text("Доступна новая версия ${u.versionName}", color = c.ink, fontWeight = FontWeight.SemiBold, fontSize = 15.sp)
            Text("Исправления и новые функции", color = c.muted, fontSize = 13.sp)
        }
        Button(onClick = onUpdate, colors = ButtonDefaults.buttonColors(containerColor = c.accent, contentColor = c.bg)) {
            Text("Обновить", fontWeight = FontWeight.SemiBold)
        }
    }
}

@Composable private fun Small(t: String, c: Swatch) = Text(t, color = c.muted, fontSize = 13.sp)

@Composable
private fun Pill(text: String, c: Swatch, onClick: () -> Unit) {
    Text(text, color = c.accent, fontSize = 16.sp, maxLines = 1, softWrap = false,
         modifier = Modifier.clip(RoundedCornerShape(50)).background(c.card).clickable(onClick = onClick)
             .padding(horizontal = 16.dp, vertical = 8.dp))
}

@Composable
private fun EmptyState(loading: Boolean, c: Swatch, retry: () -> Unit) {
    Column(Modifier.fillMaxWidth().padding(top = 80.dp), horizontalAlignment = Alignment.CenterHorizontally,
           verticalArrangement = Arrangement.spacedBy(12.dp)) {
        if (loading) {
            CircularProgressIndicator(color = c.accent)
            Text("Загружаю расписание…", color = c.muted)
        } else {
            Text("Нет данных. Подключись к интернету и потяни экран вниз.", color = c.ink)
            Button(onClick = retry, colors = ButtonDefaults.buttonColors(containerColor = c.accent)) { Text("Повторить") }
        }
    }
}

@Composable
private fun Card(c: Swatch, modifier: Modifier = Modifier, content: @Composable ColumnScope.() -> Unit) {
    Column(modifier.fillMaxWidth().clip(RoundedCornerShape(18.dp)).background(c.card)
        .border(1.dp, c.line, RoundedCornerShape(18.dp)).padding(16.dp),
        verticalArrangement = Arrangement.spacedBy(6.dp), content = content)
}

@Composable
private fun NowCard(lessons: List<TimedLesson>, now: Instant, c: Swatch,
                    emptyText: String = "В расписании впереди пусто — каникулы или данные ещё не выложены.") {
    val st = NowState(lessons, now)
    val f = st.focus
    Card(c) {
        if (f == null) {
            Text("Пар больше нет", color = c.ink, fontWeight = FontWeight.SemiBold, fontSize = 17.sp)
            Text(emptyText, color = c.muted)
            return@Card
        }
        val l = f.lesson
        val head = when {
            st.current != null -> "СЕЙЧАС · ДО ${f.endText}"
            f.day == Schedule.today() -> "СЛЕДУЮЩАЯ · ЧЕРЕЗ ${Schedule.until(now, f.start).uppercase()}"
            else -> "СЛЕДУЮЩАЯ · ${Schedule.relativeDay(f.day).uppercase()} В ${l.t}"
        }
        Text(head, color = if (l.isExam) c.exam else c.accent, fontWeight = FontWeight.Bold, fontSize = 12.sp)
        if (l.hasLongRoom) {
            Text(l.r, color = if (l.isExam) c.exam else c.ink, fontSize = 22.sp, lineHeight = 27.sp, fontWeight = FontWeight.Black)
            Text("${l.t}–${f.endText}", color = c.muted, fontSize = 17.sp, fontWeight = FontWeight.SemiBold)
        } else Row(verticalAlignment = Alignment.Bottom) {
            Text(l.r.ifEmpty { "—" }, color = if (l.isExam) c.exam else c.ink, fontSize = 44.sp,
                 fontWeight = FontWeight.Black, maxLines = 1, modifier = Modifier.weight(1f))
            Text("${l.t}–${f.endText}", color = c.muted, fontSize = 17.sp, fontWeight = FontWeight.SemiBold)
        }
        Text(l.s, color = c.ink, fontWeight = FontWeight.SemiBold, fontSize = 17.sp)
        val sub = listOfNotNull(l.ty.ifEmpty { null }, if (l.n > 1) "×${l.n}" else null, l.g.ifEmpty { null },
                                l.te.ifEmpty { null },
                                if (l.sg != 0) "${l.sg} подгр." else null).joinToString(" · ")
        if (sub.isNotEmpty()) Text(sub, color = c.muted, fontSize = 15.sp)
        if (l.note.isNotEmpty()) Text(l.note, color = c.exam, fontWeight = FontWeight.SemiBold, fontSize = 15.sp)
        if (st.rest.isNotEmpty()) {
            HorizontalDivider(color = c.line)
            Text(st.rest.joinToString("   ") { "${it.lesson.t} · ${it.lesson.r}" }, color = c.muted, fontSize = 13.sp)
        }
    }
}

@Composable
private fun WeekStrip(selected: LocalDate, onSelect: (LocalDate) -> Unit, lessons: List<TimedLesson>,
                      upperMonday: String?, c: Swatch) {
    val monday = Schedule.monday(selected)
    val hasSunday = lessons.any { it.day == monday.plusDays(6) }
    val days = (0 until if (hasSunday) 7 else 6).map { monday.plusDays(it.toLong()) }
    val today = Schedule.today()
    Column(Modifier.pointerInput(selected) {
        var total = 0f
        detectHorizontalDragGestures(onDragStart = { total = 0f }, onDragEnd = {
            if (total < -120) onSelect(selected.plusWeeks(1)) else if (total > 120) onSelect(selected.minusWeeks(1))
        }) { _, dx -> total += dx }
    }, verticalArrangement = Arrangement.spacedBy(10.dp)) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            IconButton(onClick = { onSelect(selected.minusWeeks(1)) }) {
                Icon(Icons.AutoMirrored.Filled.KeyboardArrowLeft, "Прошлая неделя", tint = c.accent)
            }
            Column(Modifier.weight(1f), horizontalAlignment = Alignment.CenterHorizontally) {
                Text("${Schedule.shortDate(monday)} – ${Schedule.shortDate(days.last())}", color = c.ink,
                     fontWeight = FontWeight.SemiBold)
                Schedule.isUpperWeek(monday, upperMonday)?.let { up ->
                    Text(if (up) "верхняя неделя" else "нижняя неделя", color = if (up) c.accent else c.muted, fontSize = 13.sp)
                }
            }
            IconButton(onClick = { onSelect(selected.plusWeeks(1)) }) {
                Icon(Icons.AutoMirrored.Filled.KeyboardArrowRight, "Следующая неделя", tint = c.accent)
            }
        }
        Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
            days.forEach { d ->
                val isSel = d == selected
                val count = lessons.count { it.day == d && !it.lesson.isCancelled }
                val fg = if (isSel) c.bg else if (d == today) c.accent else c.ink
                Column(Modifier.weight(1f).clip(RoundedCornerShape(12.dp)).background(if (isSel) c.accent else c.card)
                    .clickable { onSelect(d) }.padding(vertical = 8.dp),
                    horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.spacedBy(3.dp)) {
                    Text(Schedule.weekdayShort[d.dayOfWeek.value - 1], color = fg, fontSize = 12.sp, fontWeight = FontWeight.SemiBold)
                    Text("${d.dayOfMonth}", color = fg, fontSize = 17.sp, fontWeight = FontWeight.SemiBold)
                    Box(Modifier.size(5.dp).clip(CircleShape)
                        .background(if (count == 0) Color.Transparent else if (isSel) c.bg else c.accent))
                }
            }
        }
    }
}

@Composable
private fun LessonRow(item: TimedLesson, now: Instant, c: Swatch, teachers: Map<String, TeacherInfo> = emptyMap(),
                      onTeacher: (TeacherInfo) -> Unit = {}) {
    val l = item.lesson
    val strike = if (l.isCancelled) TextDecoration.LineThrough else null
    val dim = if (l.isCancelled) 0.55f else if (item.end < now) 0.6f else 1f
    Row(Modifier.fillMaxWidth().alpha(dim).clip(RoundedCornerShape(14.dp)).background(c.card).padding(14.dp),
        horizontalArrangement = Arrangement.spacedBy(12.dp)) {
        Column(Modifier.width(48.dp)) {
            Text(l.t, color = c.ink, fontWeight = FontWeight.Bold, fontSize = 15.sp)
            Text(item.endText, color = c.muted, fontSize = 12.sp)
        }
        Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(4.dp)) {
            Text(l.s, color = c.ink, fontWeight = FontWeight.SemiBold, fontSize = 16.sp, textDecoration = strike)
            // A long name on the right would leave no width for the subject.
            if (l.hasLongRoom) Text(l.r, color = if (l.isExam) c.exam else c.ink, fontSize = 15.sp,
                                    fontWeight = FontWeight.Black, textDecoration = strike)
            Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                if (l.ty.isNotEmpty()) Tag(l.ty, if (l.isExam) c.exam else c.accent)
                if (l.sg != 0) Tag("${l.sg} подгр.", c.muted)
                if (l.mil) Tag("военка", c.muted)
            }
            if (l.g.isNotEmpty()) Text(l.g, color = c.ink, fontSize = 13.sp, fontWeight = FontWeight.SemiBold)
            // Teachers with a schedule open it on tap.
            TeacherInfo.split(l.te).forEach { name ->
                val t = teachers[name]
                if (t == null) Text(name, color = c.muted, fontSize = 13.sp)
                else Text("$name ›", color = c.accent, fontSize = 13.sp,
                          modifier = Modifier.clip(RoundedCornerShape(6.dp)).clickable { onTeacher(t) })
            }
            if (l.note.isNotEmpty()) Text(l.note, color = c.exam, fontSize = 13.sp, fontWeight = FontWeight.SemiBold)
        }
        if (!l.hasLongRoom) Text(l.r.ifEmpty { "—" }, color = if (l.isExam) c.exam else c.ink, fontSize = 20.sp,
             fontWeight = FontWeight.Black, textDecoration = strike)
    }
}

@Composable
private fun Tag(text: String, color: Color) {
    Text(text, color = color, fontSize = 11.sp, fontWeight = FontWeight.SemiBold,
         modifier = Modifier.clip(RoundedCornerShape(50)).background(color.copy(alpha = 0.14f))
             .padding(horizontal = 7.dp, vertical = 3.dp))
}

@Composable
private fun ExamRow(e: TimedLesson, c: Swatch) {
    Row(Modifier.fillMaxWidth().clip(RoundedCornerShape(14.dp)).background(c.card).padding(12.dp),
        verticalAlignment = Alignment.CenterVertically) {
        Column(Modifier.weight(1f)) {
            Text(Schedule.dayLabel(e.day), color = c.exam, fontSize = 12.sp, fontWeight = FontWeight.Bold)
            Text(e.lesson.s, color = c.ink, fontWeight = FontWeight.SemiBold)
        }
        Column(Modifier.widthIn(max = 150.dp), horizontalAlignment = Alignment.End) {
            Text(e.lesson.t, color = c.muted)
            Text(e.lesson.shortRoom, color = c.ink, fontWeight = FontWeight.Bold)
        }
    }
}

// ---------------------------------------------------------------- session / changes

private fun finalLine(e: TimedLesson): String {
    val kind = if (e.lesson.isExam) "Экзамен" else e.lesson.ty.replaceFirstChar { it.uppercase() }
    return "$kind · ${Schedule.dayLabel(e.day)} · ${e.lesson.t}" + if (e.lesson.r.isEmpty()) "" else " · ауд. ${e.lesson.r}"
}

@Composable
private fun FeatureSwitch(title: String, hint: String, on: Boolean, c: Swatch, set: (Boolean) -> Unit) {
    Row(verticalAlignment = Alignment.CenterVertically) {
        Column(Modifier.weight(1f)) {
            Text(title, color = c.ink, fontSize = 16.sp)
            Text(hint, color = c.muted, fontSize = 12.sp)
        }
        Switch(on, set, colors = SwitchDefaults.colors(checkedTrackColor = c.accent))
    }
}

@Composable
private fun SessionHero(it: Session.Item, c: Swatch) {
    val f = it.final
    Card(c) {
        Text("СЕССИЯ · ${Session.countdown(f.day, Schedule.today()).uppercase()}", color = c.exam,
             fontSize = 12.sp, fontWeight = FontWeight.Bold)
        Text(f.lesson.s, color = c.ink, fontSize = 22.sp, fontWeight = FontWeight.Bold)
        Text(finalLine(f), color = c.ink, fontSize = 15.sp)
        it.consultation?.let { k ->
            Text("Консультация · ${Schedule.dayLabel(k.day)} · ${k.lesson.t}" + if (k.lesson.r.isEmpty()) "" else " · ауд. ${k.lesson.r}",
                 color = c.muted, fontSize = 14.sp)
        }
        if (f.lesson.te.isNotEmpty()) Text(f.lesson.te, color = c.muted, fontSize = 14.sp)
    }
}

@Composable
private fun SessionRow(it: Session.Item, c: Swatch) {
    val f = it.final
    Column(Modifier.fillMaxWidth().clip(RoundedCornerShape(14.dp)).background(c.card).padding(12.dp),
           verticalArrangement = Arrangement.spacedBy(3.dp)) {
        Text(f.lesson.s, color = c.ink, fontWeight = FontWeight.SemiBold)
        Text(finalLine(f), color = c.muted, fontSize = 14.sp)
        it.consultation?.let { k -> Text("Консультация · ${Schedule.dayLabel(k.day)} · ${k.lesson.t}", color = c.muted, fontSize = 13.sp) }
        if (it.prepDays > 0) Text("На подготовку: ${Session.days(it.prepDays)}", color = c.exam, fontSize = 12.sp,
                                  fontWeight = FontWeight.Bold,
                                  modifier = Modifier.clip(RoundedCornerShape(8.dp)).background(c.exam.copy(alpha = 0.12f))
                                      .padding(horizontal = 7.dp, vertical = 3.dp))
    }
}

@Composable
private fun ChangesBanner(lines: List<String>, c: Swatch, close: () -> Unit) {
    var open by remember { mutableStateOf(false) }
    Card(c) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Text("Что изменилось", color = c.ink, fontSize = 16.sp, fontWeight = FontWeight.Bold, modifier = Modifier.weight(1f))
            Text("✕", color = c.muted, fontSize = 16.sp, modifier = Modifier.clickable(onClick = close).padding(4.dp))
        }
        (if (open) lines else lines.take(3)).forEach { Text(it, color = c.ink, fontSize = 14.sp) }
        if (lines.size > 3) Text(if (open) "Свернуть" else "Ещё ${lines.size - 3}", color = c.accent, fontSize = 14.sp,
                                 modifier = Modifier.clickable { open = !open })
    }
}

// ---------------------------------------------------------------- what's new

/** "Что нового": shown once after an update that brings `ID`; fresh installs skip it. */
object WhatsNew {
    private const val ID = "2026-12-session"
    private const val PREFS = "whatsnew"

    data class Item(val icon: androidx.compose.ui.graphics.vector.ImageVector, val title: String, val text: String)

    val items = listOf(
        Item(Icons.Default.DateRange, "Режим сессии",
             "Когда начинается сессия, на главном — ближайший экзамен, отсчёт дней, консультации и сколько дней на подготовку."),
        Item(Icons.Default.Refresh, "Что изменилось",
             "Если пару перенесли, сменили аудиторию или отменили — увидишь это сверху при открытии."),
        Item(Icons.Default.Notifications, "Напоминания",
             "За 5–30 минут до пары — уведомление с предметом и аудиторией. Включается в Настройках → «Функции»."),
        Item(Icons.Default.DateRange, "Пара в шторке",
             "Текущая пара, аудитория и обратный отсчёт до конца — прямо в уведомлениях."),
        Item(Icons.Default.Share, "Поделиться днём",
             "Кнопка рядом с датой: расписание дня картинкой — сразу в чат группы."),
        Item(Icons.Default.Settings, "Скрытие предметов",
             "Настройки → «Предметы»: выключи сданные предметы, факультативы или «не свой» язык — они пропадут из расписания, сессии и виджета."),
        Item(Icons.Default.Check, "Всё отключается",
             "Настройки → «Функции»: лишнее можно выключить — останется просто расписание."),
    )

    fun shouldShow(ctx: android.content.Context, hasGroup: Boolean): Boolean {
        val p = ctx.getSharedPreferences(PREFS, android.content.Context.MODE_PRIVATE)
        if (p.getString("seen", null) == ID) return false
        if (!hasGroup) { markSeen(ctx); return false }
        return true
    }

    fun markSeen(ctx: android.content.Context) {
        ctx.getSharedPreferences(PREFS, android.content.Context.MODE_PRIVATE).edit().putString("seen", ID).apply()
    }
}

@Composable
private fun WhatsNewScreen(c: Swatch, close: () -> Unit) {
    // The clickable without indication swallows taps so they don't reach the schedule underneath.
    Column(Modifier.fillMaxSize().background(c.bg)
               .clickable(interactionSource = remember { androidx.compose.foundation.interaction.MutableInteractionSource() },
                          indication = null) {}
               .windowInsetsPadding(WindowInsets.safeDrawing)) {
        LazyColumn(Modifier.weight(1f), contentPadding = PaddingValues(horizontal = 24.dp, vertical = 28.dp),
                   verticalArrangement = Arrangement.spacedBy(22.dp)) {
            item {
                Text("Что нового", color = c.ink, fontSize = 32.sp, fontWeight = FontWeight.Bold)
            }
            items(WhatsNew.items) { it ->
                Row(horizontalArrangement = Arrangement.spacedBy(14.dp)) {
                    Icon(it.icon, null, tint = c.accent, modifier = Modifier.size(28.dp))
                    Column(verticalArrangement = Arrangement.spacedBy(3.dp)) {
                        Text(it.title, color = c.ink, fontSize = 17.sp, fontWeight = FontWeight.SemiBold)
                        Text(it.text, color = c.muted, fontSize = 15.sp)
                    }
                }
            }
        }
        Text("Понятно", color = androidx.compose.ui.graphics.Color.White, fontSize = 17.sp, fontWeight = FontWeight.SemiBold,
             textAlign = androidx.compose.ui.text.style.TextAlign.Center,
             modifier = Modifier.padding(horizontal = 24.dp, vertical = 16.dp).fillMaxWidth()
                 .clip(RoundedCornerShape(14.dp)).background(c.accent).clickable(onClick = close).padding(vertical = 14.dp))
    }
}

// ---------------------------------------------------------------- subjects

/** "Предметы": turn off subjects the user does not attend (passed early, electives, the other language). */
@Composable
private fun SubjectsScreen(vm: AppViewModel, s: AppSettings, c: Swatch, close: () -> Unit) {
    val data by vm.data.collectAsStateWithLifecycle()
    val group = s.groupId ?: return
    val hidden = s.hidden(group)
    val subjects = remember(data, s.subgroup, s.showMilitary) { data?.subjects(s.subgroup, s.showMilitary) ?: emptyList() }
    fun toggle(key: String, on: Boolean) = vm.change { it.withHidden(group, if (on) hidden - key else hidden + key) }
    Column(Modifier.fillMaxSize().windowInsetsPadding(WindowInsets.safeDrawing)) {
        Row(Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 10.dp), verticalAlignment = Alignment.CenterVertically) {
            Text("Предметы", Modifier.weight(1f), color = c.ink, fontSize = 20.sp, fontWeight = FontWeight.Bold)
            Pill("Готово", c, close)
        }
        LazyColumn(contentPadding = PaddingValues(16.dp), verticalArrangement = Arrangement.spacedBy(14.dp)) {
            item {
                Small("Выключенные предметы не показываются в расписании, сессии и виджете. Если предмет ведут несколько " +
                      "преподавателей (языки, факультативы), можно выключить только «не своего».", c)
            }
            if (subjects.isEmpty()) item { Small("Расписание группы ещё не загружено.", c) }
            else item {
                Card(c) {
                    Text(s.groupCode ?: "Группа", color = c.muted, fontSize = 13.sp)
                    subjects.forEachIndexed { i, e ->
                        if (i > 0) HorizontalDivider(color = c.line)
                        val on = e.subject !in hidden
                        Row(verticalAlignment = Alignment.CenterVertically) {
                            Text(e.subject, color = if (on) c.ink else c.muted, modifier = Modifier.weight(1f), fontSize = 16.sp)
                            Switch(on, { v -> toggle(e.subject, v) }, colors = SwitchDefaults.colors(checkedTrackColor = c.accent))
                        }
                        if (on && e.teachers.size > 1) e.teachers.forEach { t ->
                            val key = SubjectEntry.key(e.subject, t)
                            val tOn = key !in hidden
                            Row(Modifier.padding(start = 18.dp), verticalAlignment = Alignment.CenterVertically) {
                                Text(t, color = c.muted, modifier = Modifier.weight(1f), fontSize = 14.sp)
                                Switch(tOn, { v -> toggle(key, v) }, colors = SwitchDefaults.colors(checkedTrackColor = c.accent))
                            }
                        }
                    }
                }
            }
            if (hidden.isNotEmpty()) item {
                Text("Показать все предметы", color = c.accent, fontSize = 16.sp,
                     modifier = Modifier.fillMaxWidth().clickable { vm.change { it.withHidden(group, emptySet()) } }.padding(vertical = 6.dp))
            }
        }
    }
}

// ---------------------------------------------------------------- settings

@Composable
private fun SettingsScreen(vm: AppViewModel, s: AppSettings, c: Swatch, onGroups: () -> Unit, onSubjects: () -> Unit,
                           close: () -> Unit) {
    val data by vm.data.collectAsStateWithLifecycle()
    val ctx = androidx.compose.ui.platform.LocalContext.current
    val dark = s.appearanceMode.isDark(isSystemInDarkTheme())
    Column(Modifier.fillMaxSize().windowInsetsPadding(WindowInsets.safeDrawing)) {
        Row(Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 10.dp), verticalAlignment = Alignment.CenterVertically) {
            Text("Настройки", Modifier.weight(1f), color = c.ink, fontSize = 20.sp, fontWeight = FontWeight.Bold)
            Pill("Готово", c, close)
        }
        LazyColumn(contentPadding = PaddingValues(16.dp), verticalArrangement = Arrangement.spacedBy(14.dp)) {
            item { Header("Расписание", c) }
            item {
                Card(c) {
                    Text("Мои группы", color = c.muted, fontSize = 13.sp)
                    s.groups.forEach { g ->
                        Row(Modifier.fillMaxWidth().clickable { vm.activate(g) }.padding(vertical = 6.dp),
                            verticalAlignment = Alignment.CenterVertically) {
                            Text(g.code, color = c.ink, fontSize = 16.sp, modifier = Modifier.weight(1f),
                                 fontWeight = if (g.id == s.groupId) FontWeight.SemiBold else FontWeight.Normal)
                            if (g.id == s.groupId) Icon(Icons.Default.Check, null, tint = c.accent)
                            if (s.groups.size > 1) Text("  ✕", color = c.muted, fontSize = 16.sp,
                                                        modifier = Modifier.clickable { vm.remove(g.id) })
                        }
                    }
                    Text("+ Добавить группу", color = c.accent, fontSize = 16.sp,
                         modifier = Modifier.fillMaxWidth().clickable(onClick = onGroups).padding(vertical = 6.dp))
                    Text("Переключать группы — свайпом по названию вверху главного экрана", color = c.muted, fontSize = 12.sp)
                    HorizontalDivider(color = c.line)
                    Segmented(listOf("1 подгруппа", "2 подгруппа"), s.subgroup - 1, c) { i -> vm.change { it.copy(subgroup = i + 1) } }
                    HorizontalDivider(color = c.line)
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Text("Показывать военку", color = c.ink, modifier = Modifier.weight(1f), fontSize = 16.sp)
                        Switch(s.showMilitary, { v -> vm.change { it.copy(showMilitary = v) } },
                               colors = SwitchDefaults.colors(checkedTrackColor = c.accent))
                    }
                    HorizontalDivider(color = c.line)
                    Row(Modifier.fillMaxWidth().clickable(onClick = onSubjects).padding(vertical = 6.dp),
                        verticalAlignment = Alignment.CenterVertically) {
                        Text("Предметы", color = c.ink, modifier = Modifier.weight(1f), fontSize = 16.sp)
                        val n = s.hidden(s.groupId).size
                        if (n > 0) Text("скрыто: $n  ", color = c.muted, fontSize = 14.sp)
                        Text("›", color = c.muted, fontSize = 20.sp)
                    }
                }
            }
            item { Header("Функции", c) }
            item {
                Card(c) {
                    FeatureSwitch("Режим сессии", "Во время сессии на главном — экзамены и отсчёт", s.sessionMode, c) { v ->
                        vm.change { it.copy(sessionMode = v) }
                    }
                    HorizontalDivider(color = c.line)
                    FeatureSwitch("Что изменилось", "Плашка о переносах, отменах и смене аудиторий", s.showChanges, c) { v ->
                        if (!v) vm.dismissChanges()
                        vm.change { it.copy(showChanges = v) }
                    }
                    HorizontalDivider(color = c.line)
                    // Notifications need a runtime permission on Android 13+; the switch turns on only if granted.
                    var pendingOn by remember { mutableStateOf<((AppSettings) -> AppSettings)?>(null) }
                    val askNotif = androidx.activity.compose.rememberLauncherForActivityResult(
                        androidx.activity.result.contract.ActivityResultContracts.RequestPermission()) { granted ->
                        val f = pendingOn; pendingOn = null
                        if (granted && f != null) vm.change(f)
                        else if (!granted) android.widget.Toast.makeText(ctx,
                            "Разреши уведомления для «Пар» в настройках телефона", android.widget.Toast.LENGTH_LONG).show()
                    }
                    fun withNotif(f: (AppSettings) -> AppSettings) {
                        if (android.os.Build.VERSION.SDK_INT >= 33 && ctx.checkSelfPermission(
                                android.Manifest.permission.POST_NOTIFICATIONS) != android.content.pm.PackageManager.PERMISSION_GRANTED) {
                            pendingOn = f
                            askNotif.launch(android.Manifest.permission.POST_NOTIFICATIONS)
                        } else vm.change(f)
                    }
                    FeatureSwitch("Напоминания", "Уведомление перед парой: предмет и аудитория", s.remindMinutes != null, c) { v ->
                        if (v) withNotif { it.copy(remindMinutes = 10) } else vm.change { it.copy(remindMinutes = null) }
                    }
                    s.remindMinutes?.let { m ->
                        Segmented(Alerts.reminderOptions.map { "$it мин" }, Alerts.reminderOptions.indexOf(m).coerceAtLeast(0), c) { i ->
                            vm.change { it.copy(remindMinutes = Alerts.reminderOptions[i]) }
                        }
                    }
                    HorizontalDivider(color = c.line)
                    FeatureSwitch("Пара в шторке", "Текущая или следующая пара, аудитория и сколько до конца — в уведомлениях",
                                  s.livePair, c) { v ->
                        if (v) withNotif { it.copy(livePair = true) } else vm.change { it.copy(livePair = false) }
                    }
                    HorizontalDivider(color = c.line)
                    FeatureSwitch("Поделиться днём", "Кнопка у дня: расписание картинкой — в чат группы", s.shareDay, c) { v ->
                        vm.change { it.copy(shareDay = v) }
                    }
                    s.calendarPath?.let { path ->
                        HorizontalDivider(color = c.line)
                        Column(Modifier.fillMaxWidth().clickable {
                            // Google Calendar subscribes by URL (syncs to the phone's calendar app with the account).
                            val cid = java.net.URLEncoder.encode("webcal://$path", "UTF-8")
                            ctx.startActivity(Intent(Intent.ACTION_VIEW, Uri.parse("https://calendar.google.com/calendar/render?cid=$cid")))
                        }.padding(vertical = 6.dp)) {
                            Text("Добавить пары в Google Календарь", color = c.accent, fontSize = 16.sp)
                            Text("Подписка: пары появятся в календаре и будут обновляться сами. Скрытые предметы там останутся.",
                                 color = c.muted, fontSize = 12.sp)
                        }
                        Text("Скопировать ссылку для другого календаря", color = c.accent, fontSize = 13.sp,
                             modifier = Modifier.clickable {
                                 val cm = ctx.getSystemService(android.content.ClipboardManager::class.java)
                                 cm.setPrimaryClip(android.content.ClipData.newPlainText("Пары — календарь", "https://$path"))
                                 android.widget.Toast.makeText(ctx, "Ссылка скопирована", android.widget.Toast.LENGTH_SHORT).show()
                             }.padding(vertical = 4.dp))
                    }
                    Text("Всё лишнее можно выключить — останется просто расписание.", color = c.muted, fontSize = 12.sp)
                }
            }
            item { Header("Тема", c) }
            item {
                Card(c) {
                    LazyVerticalGrid(GridCells.Fixed(4), Modifier.heightIn(max = 400.dp),
                                     horizontalArrangement = Arrangement.spacedBy(10.dp),
                                     verticalArrangement = Arrangement.spacedBy(10.dp), userScrollEnabled = false) {
                        items(ThemeId.entries) { t ->
                            ThemeSwatch(t, dark, t == s.themeId, c.ink) { vm.change { it.copy(theme = t.key) } }
                        }
                    }
                    HorizontalDivider(color = c.line)
                    Text("Оформление", color = c.ink, fontSize = 16.sp)
                    Segmented(Appearance.entries.map { it.title }, s.appearanceMode.ordinal, c) { i ->
                        vm.change { it.copy(appearance = Appearance.entries[i].key) }
                    }
                }
            }
            item { Header("Виджет", c) }
            item {
                Card(c) {
                    Text("Виджет берёт группу, подгруппу и тему отсюда. Добавить: долгое нажатие на рабочий стол → Виджеты → «Пары».",
                         color = c.ink, fontSize = 14.sp)
                }
            }
            item { Header("Поделиться", c) }
            item {
                Card(c) {
                    Text("Поделиться приложением", color = c.accent, fontSize = 16.sp,
                         modifier = Modifier.fillMaxWidth().clickable { shareApp(ctx) }.padding(vertical = 6.dp))
                }
            }
            item { Header("Обратная связь", c) }
            item {
                Card(c) {
                    Text("Написать автору в Telegram", color = c.accent, fontSize = 16.sp,
                         modifier = Modifier.fillMaxWidth().clickable {
                             ctx.startActivity(Intent(Intent.ACTION_VIEW, Uri.parse(Repository.CONTACT_URL)))
                         }.padding(vertical = 6.dp))
                    Text("Нашёл ошибку или есть идея — пиши.", color = c.muted, fontSize = 13.sp)
                }
            }
            item { Header("О приложении", c) }
            item {
                Card(c) {
                    data?.meta?.updated?.takeIf { it.isNotEmpty() }?.let { Text("Данные из ЛК: $it", color = c.ink) }
                    Text("Сайт расписания", color = c.accent, modifier = Modifier.clickable {
                        ctx.startActivity(Intent(Intent.ACTION_VIEW, Uri.parse(Repository.SITE)))
                    })
                    Text("Политика конфиденциальности", color = c.accent, modifier = Modifier.clickable {
                        ctx.startActivity(Intent(Intent.ACTION_VIEW, Uri.parse(Repository.SITE + "privacy.html")))
                    })
                    Text("Версия ${BuildConfigCompat.versionName(ctx)}", color = c.muted, fontSize = 13.sp)
                }
            }
        }
    }
}

@Composable private fun Header(t: String, c: Swatch) = Text(t, color = c.ink, fontSize = 18.sp, fontWeight = FontWeight.Bold)

@Composable
private fun Segmented(options: List<String>, selected: Int, c: Swatch, onSelect: (Int) -> Unit) {
    Row(Modifier.fillMaxWidth().clip(RoundedCornerShape(50)).background(c.line).padding(3.dp)) {
        options.forEachIndexed { i, o ->
            Text(o, color = if (i == selected) c.ink else c.muted, fontSize = 14.sp, maxLines = 1,
                 overflow = TextOverflow.Ellipsis, fontWeight = if (i == selected) FontWeight.SemiBold else FontWeight.Normal,
                 textAlign = androidx.compose.ui.text.style.TextAlign.Center,
                 modifier = Modifier.weight(1f).clip(RoundedCornerShape(50))
                     .background(if (i == selected) c.card else Color.Transparent)
                     .clickable { onSelect(i) }.padding(vertical = 8.dp))
        }
    }
}

@Composable
private fun ThemeSwatch(t: ThemeId, dark: Boolean, selected: Boolean, label: Color, onClick: () -> Unit) {
    val s = t.palette.colors(dark)
    Column(Modifier.clickable(onClick = onClick), horizontalAlignment = Alignment.CenterHorizontally) {
        Column(Modifier.fillMaxWidth().height(60.dp).clip(RoundedCornerShape(12.dp)).background(s.bg)
            .border(if (selected) 3.dp else 1.dp, if (selected) s.accent else s.line, RoundedCornerShape(12.dp))
            .padding(8.dp), verticalArrangement = Arrangement.spacedBy(4.dp, Alignment.Bottom)) {
            Box(Modifier.width(26.dp).height(6.dp).clip(RoundedCornerShape(3.dp)).background(s.accent))
            Box(Modifier.width(34.dp).height(6.dp).clip(RoundedCornerShape(3.dp)).background(s.ink))
            Box(Modifier.width(20.dp).height(6.dp).clip(RoundedCornerShape(3.dp)).background(s.muted))
        }
        Text(t.title, fontSize = 12.sp, color = label, maxLines = 1)
    }
}

// ---------------------------------------------------------------- groups

@Composable
private fun GroupPicker(vm: AppViewModel, c: Swatch, s: AppSettings, onboarding: Boolean, close: () -> Unit) {
    val groups by vm.groups.collectAsStateWithLifecycle()
    var query by remember { mutableStateOf("") }
    var loading by remember { mutableStateOf(true) }
    LaunchedEffect(Unit) { vm.loadGroups().join(); loading = false }
    val filtered = remember(groups, query) { groups.filter { it.matches(query) } }

    Column(Modifier.fillMaxSize().windowInsetsPadding(WindowInsets.safeDrawing)) {
        Row(Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 10.dp), verticalAlignment = Alignment.CenterVertically) {
            Text(if (onboarding) "Твоя группа" else "Группа", Modifier.weight(1f), color = c.ink, fontSize = 20.sp,
                 fontWeight = FontWeight.Bold)
            if (!onboarding) Pill("Отмена", c, close)
        }
        OutlinedTextField(query, { query = it }, Modifier.fillMaxWidth().padding(horizontal = 16.dp),
            placeholder = { Text("Например, РН-23-04") }, singleLine = true,
            keyboardOptions = KeyboardOptions(autoCorrectEnabled = false),
            colors = OutlinedTextFieldDefaults.colors(focusedBorderColor = c.accent, unfocusedBorderColor = c.line,
                focusedTextColor = c.ink, unfocusedTextColor = c.ink, cursorColor = c.accent))
        if (groups.isEmpty()) {
            Column(Modifier.fillMaxSize().padding(24.dp), horizontalAlignment = Alignment.CenterHorizontally,
                   verticalArrangement = Arrangement.Center) {
                if (loading) CircularProgressIndicator(color = c.accent)
                else {
                    Text("Не удалось загрузить список групп. Проверь интернет.", color = c.ink)
                    Spacer(Modifier.height(12.dp))
                    Button(onClick = { loading = true; vm.loadGroups().invokeOnCompletion { loading = false } },
                           colors = ButtonDefaults.buttonColors(containerColor = c.accent)) { Text("Повторить") }
                }
            }
            return@Column
        }
        LazyColumn(contentPadding = PaddingValues(16.dp), verticalArrangement = Arrangement.spacedBy(2.dp)) {
            if (query.isBlank()) {
                filtered.groupBy { it.f.ifEmpty { "Без факультета" } }.toSortedMap().forEach { (faculty, list) ->
                    item(key = "h$faculty") {
                        Text(faculty.uppercase(), color = c.muted, fontSize = 12.sp, fontWeight = FontWeight.SemiBold,
                             modifier = Modifier.padding(top = 14.dp, bottom = 4.dp))
                    }
                    items(list, key = { it.id }) { GroupRow(it, s, c, showFaculty = false) { vm.select(it); close() } }
                }
            } else {
                if (filtered.isEmpty()) item { Text("Нет такой группы", color = c.muted) }
                items(filtered.take(200), key = { it.id }) { GroupRow(it, s, c, showFaculty = true) { vm.select(it); close() } }
            }
        }
    }
}

@Composable
private fun GroupRow(g: GroupInfo, s: AppSettings, c: Swatch, showFaculty: Boolean, onClick: () -> Unit) {
    Row(Modifier.fillMaxWidth().clip(RoundedCornerShape(10.dp)).background(c.card).clickable(onClick = onClick)
        .padding(horizontal = 14.dp, vertical = 12.dp), verticalAlignment = Alignment.CenterVertically) {
        Column(Modifier.weight(1f)) {
            Text(g.code, color = c.ink, fontWeight = FontWeight.SemiBold, fontSize = 16.sp)
            if (showFaculty && g.f.isNotEmpty()) Text(g.f, color = c.muted, fontSize = 12.sp, maxLines = 1,
                                                      overflow = TextOverflow.Ellipsis)
        }
        if (g.id == s.groupId) Icon(Icons.Default.Check, null, tint = c.accent)
    }
}

private fun shareApp(ctx: android.content.Context) {
    val send = Intent(Intent.ACTION_SEND).apply {
        type = "text/plain"
        putExtra(Intent.EXTRA_SUBJECT, "Пары РГУ")
        putExtra(Intent.EXTRA_TEXT, Repository.SHARE_MESSAGE + " " + Repository.SHARE_URL)
    }
    ctx.startActivity(Intent.createChooser(send, "Поделиться приложением"))
}

object BuildConfigCompat {
    fun versionName(ctx: android.content.Context): String =
        runCatching { ctx.packageManager.getPackageInfo(ctx.packageName, 0).versionName }.getOrNull() ?: "?"
}

