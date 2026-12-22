import Foundation
import UserNotifications
import ActivityKit

/// «Напоминания»: local notifications N minutes before each class (no server needed).
enum Reminders {
    static let options = [5, 10, 15, 30]
    private static let prefix = "pair-"

    static func label(_ m: Int) -> String { "За \(m) мин" }

    static func requestAccess() async -> Bool {
        (try? await UNUserNotificationCenter.current().requestAuthorization(options: [.alert, .sound])) ?? false
    }

    /// Replaces the scheduled reminders with the upcoming classes of the shown schedule.
    static func reschedule(settings: AppSettings, data: ScheduleData?) {
        let lessons = data?.timed(settings.filter) ?? []
        let minutes = settings.remindMinutes
        Task { await schedule(lessons, minutes: minutes) }
    }

    private static func schedule(_ lessons: [TimedLesson], minutes: Int?, now: Date = Date()) async {
        let center = UNUserNotificationCenter.current()
        let old = await center.pendingNotificationRequests().map(\.identifier).filter { $0.hasPrefix(prefix) }
        center.removePendingNotificationRequests(withIdentifiers: old)
        guard let minutes else { return }
        let before = TimeInterval(minutes * 60)
        let upcoming = lessons.filter { !$0.lesson.isCancelled && $0.start.addingTimeInterval(-before) > now }
            .sorted { $0.start < $1.start }
        // One notification per start time; iOS keeps at most 64 pending.
        var seen = Set<Date>()
        for item in upcoming where seen.insert(item.start).inserted {
            if seen.count > 60 { break }
            let l = item.lesson
            let content = UNMutableNotificationContent()
            content.title = "Через \(minutes) мин · " + (l.r.isEmpty ? "аудитория не указана" : "ауд. \(l.r)")
            content.body = "\(Schedule.shortName(l.s)) — \(Schedule.typeLabel(l.ty)), \(l.t)–\(item.endText)"
            content.sound = .default
            let comps = Calendar.current.dateComponents([.year, .month, .day, .hour, .minute],
                                                        from: item.start.addingTimeInterval(-before))
            let req = UNNotificationRequest(identifier: prefix + String(Int(item.start.timeIntervalSince1970)),
                                            content: content,
                                            trigger: UNCalendarNotificationTrigger(dateMatching: comps, repeats: false))
            try? await center.add(req)
        }
    }
}

/// «Пара на экране блокировки»: starts, updates and ends the Live Activity.
/// Without a push server it can only change while the app runs, so it is refreshed on every open.
@MainActor
enum LivePair {
    /// How long before a class it appears.
    static let lead: TimeInterval = 90 * 60

    static func update(settings: AppSettings, data: ScheduleData?, now: Date = Date()) async {
        let running = Activity<PairAttributes>.activities
        let live = (data?.timed(settings.filter) ?? [])
            .filter { !$0.lesson.isCancelled && $0.end > now }.sorted { $0.start < $1.start }
        guard settings.liveActivity, let cur = live.first, cur.start.timeIntervalSince(now) < lead,
              ActivityAuthorizationInfo().areActivitiesEnabled else {
            for a in running { await a.end(nil, dismissalPolicy: .immediate) }
            return
        }
        let next = live.dropFirst().first { $0.start >= cur.end && $0.day == cur.day }
        let l = cur.lesson
        let state = PairAttributes.ContentState(
            subject: Schedule.shortName(l.s), kind: Schedule.typeLabel(l.ty), room: l.shortRoom, teacher: l.te,
            start: cur.start, end: cur.end,
            next: next.map { "Дальше: \(Schedule.shortName($0.lesson.s)) в \($0.lesson.t)"
                + ($0.lesson.r.isEmpty ? "" : ", ауд. \($0.lesson.r)") })
        // Stale at the start (the view switches to the countdown to the end), then at the end.
        let content = ActivityContent(state: state, staleDate: now < cur.start ? cur.start : cur.end)
        if let a = running.first {
            for extra in running.dropFirst() { await extra.end(nil, dismissalPolicy: .immediate) }
            if a.content.state != state || a.content.staleDate != content.staleDate { await a.update(content) }
        } else {
            _ = try? Activity.request(attributes: PairAttributes(group: settings.groupCode ?? ""), content: content)
        }
    }
}
