import SwiftUI

// MARK: - Data

/// One entry of teachers.json (built by teachers.py from the group files).
struct TeacherInfo: Codable, Hashable, Identifiable {
    let id: String
    let name: String
    /// Main subjects, to tell namesakes apart.
    let s: [String]
    /// Classes in the published window.
    let n: Int

    private enum CodingKeys: String, CodingKey { case id, name, s, n }

    init(id: String, name: String, s: [String] = [], n: Int = 0) {
        self.id = id; self.name = name; self.s = s; self.n = n
    }

    init(from decoder: Decoder) throws {
        let c = try decoder.container(keyedBy: CodingKeys.self)
        id = try c.decode(String.self, forKey: .id)
        name = try c.decode(String.self, forKey: .name)
        s = (try? c.decodeIfPresent([String].self, forKey: .s)) ?? []
        n = c.flexInt(.n) ?? 0
    }

    /// «иванов», «Иванов И», «иванов и.и.» all match «Иванов И.И.».
    func matches(_ query: String) -> Bool {
        let q = TeacherInfo.normalize(query)
        let n = TeacherInfo.normalize(name)
        return q.isEmpty || n.hasPrefix(q) || (q.count >= 3 && n.contains(q))
    }

    static func normalize(_ s: String) -> String {
        s.lowercased().replacingOccurrences(of: "ё", with: "е").filter { $0.isLetter }
    }
}

struct TeachersIndex: Decodable {
    var updated: String?
    var teachers: [TeacherInfo]
}

extension ScheduleSource {
    static var teachersCacheURL: URL { dir.appendingPathComponent("teachers.json") }
    static func teacherCacheURL(_ id: String) -> URL { dir.appendingPathComponent("teacher-\(id).json") }

    static func loadTeachers() async -> [TeacherInfo] {
        if let raw = try? await get("teachers.json"),
           let idx = try? JSONDecoder().decode(TeachersIndex.self, from: raw) {
            try? raw.write(to: teachersCacheURL, options: .atomic)
            return idx.teachers
        }
        return cachedTeachers()
    }

    static func cachedTeachers() -> [TeacherInfo] {
        guard let raw = try? Data(contentsOf: teachersCacheURL),
              let idx = try? JSONDecoder().decode(TeachersIndex.self, from: raw) else { return [] }
        return idx.teachers
    }

    static func cached(teacher id: String) -> ScheduleData? {
        (try? Data(contentsOf: teacherCacheURL(id))).flatMap { try? decode($0) }
    }

    static func load(teacher id: String) async -> LoadResult {
        do {
            let raw = try await get("t/\(id).json")
            let parsed = try decode(raw)
            try? raw.write(to: teacherCacheURL(id), options: .atomic)
            return LoadResult(data: parsed, offline: false)
        } catch {
            return LoadResult(data: cached(teacher: id), offline: true)
        }
    }
}

/// Teacher list shared by the Teachers tab and the teacher links in a group's schedule.
@MainActor
final class TeachersModel: ObservableObject {
    @Published private(set) var all: [TeacherInfo] = ScheduleSource.cachedTeachers()
    @Published private(set) var loading = false
    @Published private(set) var recent: [TeacherInfo] = TeachersModel.loadRecent()
    private var byName: [String: TeacherInfo] = [:]
    private var lastFetch: Date?

    init() { reindex() }

    func refresh(force: Bool = false) async {
        if !force, let lastFetch, Date().timeIntervalSince(lastFetch) < 30 * 60 { return }
        guard !loading else { return }
        loading = true
        defer { loading = false }
        let list = await ScheduleSource.loadTeachers()
        if !list.isEmpty {
            all = list
            reindex()
            lastFetch = Date()
        }
    }

    /// Teachers mentioned in a lesson's `te` («Иванов И.И., Петров П.П.») that have a schedule.
    func teachers(in te: String) -> [TeacherInfo] {
        te.split(whereSeparator: { $0 == "," || $0 == ";" })
            .map { $0.split(separator: " ").joined(separator: " ") }
            .compactMap { byName[$0] }
    }

    func opened(_ t: TeacherInfo) {
        recent.removeAll { $0.id == t.id }
        recent.insert(t, at: 0)
        recent = Array(recent.prefix(8))
        if let raw = try? JSONEncoder().encode(recent) { UserDefaults.standard.set(raw, forKey: Self.recentKey) }
    }

    private func reindex() {
        byName = Dictionary(all.map { ($0.name, $0) }, uniquingKeysWith: { a, _ in a })
    }

    private static let recentKey = "recentTeachers"

    private static func loadRecent() -> [TeacherInfo] {
        guard let raw = UserDefaults.standard.data(forKey: recentKey) else { return [] }
        return (try? JSONDecoder().decode([TeacherInfo].self, from: raw)) ?? []
    }
}

// MARK: - Teachers tab

struct TeachersView: View {
    @EnvironmentObject private var model: AppModel
    @EnvironmentObject private var teachers: TeachersModel
    @Environment(\.colorScheme) private var scheme
    @State private var query = ""
    @State private var path: [TeacherInfo] = []

    private var c: Swatch { model.palette.colors(scheme) }

    private var found: [TeacherInfo] {
        let list = teachers.all.filter { $0.matches(query) }
        return Array(list.prefix(100))
    }

    var body: some View {
        NavigationStack(path: $path) {
            Group {
                if teachers.all.isEmpty {
                    VStack(spacing: 12) {
                        if teachers.loading {
                            ProgressView()
                            Text("Загружаю преподавателей…").foregroundStyle(c.muted)
                        } else {
                            Image(systemName: "wifi.slash").font(.largeTitle).foregroundStyle(c.muted)
                            Text("Не удалось загрузить список. Проверь интернет.")
                                .multilineTextAlignment(.center).foregroundStyle(c.ink)
                            Button("Повторить") { Task { await teachers.refresh(force: true) } }
                                .buttonStyle(.borderedProminent)
                        }
                    }
                    .padding()
                    .frame(maxWidth: .infinity, maxHeight: .infinity)
                } else {
                    List {
                        if query.isEmpty {
                            if !teachers.recent.isEmpty {
                                Section("Недавние") { rows(teachers.recent) }.listRowBackground(c.card)
                            }
                            Section {
                                Text("Начни вводить фамилию — покажу, где и когда у преподавателя пары. "
                                     + "Всего в расписании: \(teachers.all.count).")
                                    .font(.footnote).foregroundStyle(c.muted)
                            }
                            .listRowBackground(Color.clear)
                        } else if found.isEmpty {
                            Text("Никого не нашёл").foregroundStyle(c.muted).listRowBackground(c.card)
                        } else {
                            rows(found).listRowBackground(c.card)
                        }
                    }
                    .scrollContentBackground(.hidden)
                }
            }
            .background(c.bg.ignoresSafeArea())
            .searchable(text: $query, placement: .navigationBarDrawer(displayMode: .always), prompt: "Фамилия преподавателя")
            .autocorrectionDisabled()
            .navigationTitle("Преподаватели")
            .navigationBarTitleDisplayMode(.inline)
            .toolbarBackground(c.bg, for: .navigationBar)
            .navigationDestination(for: TeacherInfo.self) { TeacherScheduleView(teacher: $0) }
            .refreshable { await teachers.refresh(force: true) }
        }
        .tint(c.accent)
        .task { await teachers.refresh() }
    }

    private func rows(_ list: [TeacherInfo]) -> some View {
        ForEach(list) { t in
            NavigationLink(value: t) {
                VStack(alignment: .leading, spacing: 2) {
                    Text(t.name).font(.body.weight(.semibold)).foregroundStyle(c.ink)
                    if !t.s.isEmpty {
                        Text(t.s.joined(separator: " · ")).font(.caption).foregroundStyle(c.muted).lineLimit(1)
                    }
                }
            }
        }
    }
}

// MARK: - One teacher

struct TeacherScheduleView: View {
    let teacher: TeacherInfo

    @EnvironmentObject private var model: AppModel
    @EnvironmentObject private var teachers: TeachersModel
    @Environment(\.colorScheme) private var scheme
    @State private var data: ScheduleData?
    @State private var offline = false
    @State private var loading = false
    @State private var selectedDay = Schedule.startOfDay(Date())

    private var c: Swatch { model.palette.colors(scheme) }
    private static let filter = ScheduleFilter(subgroup: 0, showMilitary: true, includeCancelled: true)

    var body: some View {
        let all = data?.timed(Self.filter) ?? []
        ScrollView {
            VStack(alignment: .leading, spacing: 18) {
                if data == nil {
                    VStack(spacing: 12) {
                        if loading {
                            ProgressView()
                        } else {
                            Image(systemName: "wifi.slash").font(.largeTitle).foregroundStyle(c.muted)
                            Text("Нет данных. Подключись к интернету.").foregroundStyle(c.ink)
                            Button("Повторить") { Task { await load() } }.buttonStyle(.borderedProminent)
                        }
                    }
                    .frame(maxWidth: .infinity)
                    .padding(.top, 80)
                } else {
                    TimelineView(.periodic(from: .now, by: 30)) { ctx in
                        NowCard(lessons: all.filter { !$0.lesson.isCancelled }, now: ctx.date, c: c,
                                emptyText: "В опубликованном расписании у преподавателя больше нет пар.")
                    }
                    WeekStrip(selectedDay: $selectedDay, lessons: all, upperMonday: data?.meta.upperMonday, c: c)
                    DayList(day: selectedDay, lessons: all.filter { $0.day == selectedDay }, c: c)
                    ExamsSection(lessons: all.filter { $0.lesson.isExam && $0.end > Date() }, c: c)
                    VStack(alignment: .leading, spacing: 4) {
                        if let updated = data?.meta.updated, !updated.isEmpty { Text("Обновлено: \(updated)") }
                        if offline { Label("Нет сети, показана последняя копия", systemImage: "wifi.slash") }
                        Text("Собрано из расписаний групп. Видно на 2–3 недели вперёд; "
                             + "однофамильцы с одинаковыми инициалами могут слиться.")
                    }
                    .font(.footnote)
                    .foregroundStyle(c.muted)
                }
            }
            .padding(.horizontal, 16)
            .padding(.bottom, 24)
        }
        .refreshable { await load() }
        .background(c.bg.ignoresSafeArea())
        .navigationTitle(teacher.name)
        .navigationBarTitleDisplayMode(.inline)
        .toolbar {
            ToolbarItem(placement: .topBarTrailing) {
                Button("Сегодня") { selectedDay = Schedule.startOfDay(Date()) }
            }
        }
        .task {
            teachers.opened(teacher)
            if data == nil { data = ScheduleSource.cached(teacher: teacher.id) }
            await load()
        }
    }

    private func load() async {
        loading = true
        defer { loading = false }
        let r = await ScheduleSource.load(teacher: teacher.id)
        if let d = r.data { data = d }
        offline = r.offline
    }
}
