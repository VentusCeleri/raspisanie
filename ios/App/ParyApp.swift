import SwiftUI
import WidgetKit

@main
struct ParyApp: App {
    @StateObject private var model = AppModel()
    @StateObject private var teachers = TeachersModel()
    @Environment(\.scenePhase) private var scenePhase

    var body: some Scene {
        WindowGroup {
            RootView()
                .environmentObject(model)
                .environmentObject(teachers)
                .preferredColorScheme(model.settings.appearanceMode.colorScheme)
                .task {
                    await model.refresh()
                    await teachers.refresh()
                }
                .onChange(of: scenePhase) { _, phase in
                    if phase == .active { Task { await model.refreshIfStale(); await model.updateLivePair() } }
                }
        }
    }
}

/// Bottom tabs: the group schedule and the teacher search.
struct RootView: View {
    @EnvironmentObject private var model: AppModel
    @Environment(\.colorScheme) private var scheme

    var body: some View {
        let c = model.palette.colors(scheme)
        TabView {
            ContentView()
                .tabItem { Label("Пары", systemImage: "calendar") }
            TeachersView()
                .tabItem { Label("Преподаватели", systemImage: "person.2") }
        }
        .tint(c.accent)
    }
}

@MainActor
final class AppModel: ObservableObject {
    @Published var settings: AppSettings {
        didSet {
            guard settings != oldValue else { return }
            SettingsStore.save(settings)
            if settings.groupId != oldValue.groupId {
                data = settings.groupId.flatMap { ScheduleSource.cached(group: $0) }
                changes = settings.groupId.map { Changes.pending(group: $0) } ?? []
                lastFetch = nil
                Task { await refresh() }
            } else if settings.filter != oldValue.filter, let g = settings.groupId, let data {
                // Subgroup / hidden subjects changed: re-baseline so it doesn't show up as "changes".
                Changes.update(group: g, lessons: data.timed(settings.filter), record: false)
            }
            if settings.groupId != oldValue.groupId || settings.filter != oldValue.filter
                || settings.remindMinutes != oldValue.remindMinutes {
                Reminders.reschedule(settings: settings, data: data)
            }
            if settings.groupId != oldValue.groupId || settings.filter != oldValue.filter
                || settings.liveActivity != oldValue.liveActivity {
                Task { await updateLivePair() }
            }
            WidgetCenter.shared.reloadAllTimelines()
        }
    }
    @Published private(set) var data: ScheduleData?
    @Published private(set) var offline = false
    @Published private(set) var loading = false
    @Published private(set) var groups: [GroupInfo] = []
    /// «Что изменилось» lines for the active group (until the user closes the banner).
    @Published private(set) var changes: [String] = []
    private var lastFetch: Date?

    init() {
        let s = SettingsStore.load()
        settings = s
        SettingsStore.save(s) // persists the 1.0 → 1.1 migration so the widget sees it too
        data = s.groupId.flatMap { ScheduleSource.cached(group: $0) }
        groups = ScheduleSource.cachedGroups()
        changes = s.groupId.map { Changes.pending(group: $0) } ?? []
        Reminders.reschedule(settings: s, data: data)
    }

    func dismissChanges() {
        if let g = settings.groupId { Changes.dismiss(group: g) }
        changes = []
    }

    var palette: Palette { settings.themeID.palette }

    func select(_ group: GroupInfo) {
        settings.activate(GroupRef(id: group.id, code: group.code))
    }

    func activate(_ g: GroupRef) { settings.activate(g) }
    func remove(_ id: Int) { settings.remove(id) }
    func cycle(_ delta: Int) { settings.cycle(delta) }

    func refresh() async {
        guard let group = settings.groupId, !loading else { return }
        loading = true
        defer { loading = false }
        let result = await ScheduleSource.load(group: group)
        guard group == settings.groupId else { return } // group changed while loading
        if let fresh = result.data { data = fresh }
        offline = result.offline
        if !result.offline, let fresh = result.data {
            Changes.update(group: group, lessons: fresh.timed(settings.filter), record: settings.showChanges)
            changes = Changes.pending(group: group)
            Reminders.reschedule(settings: settings, data: fresh)
            await updateLivePair()
        }
        if !result.offline {
            lastFetch = Date()
            WidgetCenter.shared.reloadAllTimelines()
            Stats.pingIfNeeded(group: group)
        }
    }

    func updateLivePair() async { await LivePair.update(settings: settings, data: data) }

    func refreshIfStale() async {
        if let lastFetch, Date().timeIntervalSince(lastFetch) < 10 * 60 { return }
        await refresh()
    }

    func loadGroups() async {
        let list = await ScheduleSource.loadGroups()
        if !list.isEmpty { groups = list }
    }
}
