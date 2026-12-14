import Foundation

/// «Что изменилось»: compares each fresh download with the last schedule the app showed for the group
/// (its own snapshot, not the shared cache the widget also rewrites). Only lessons from today on, after the
/// user's filter. Found changes stay until the user closes the banner.
enum Changes {
    private struct Entry: Codable, Hashable {
        let d, t, s, ty, r, st: String
        let sg: Int
        var key: String { [d, t, s, ty, String(sg)].joined(separator: "|") }
    }

    private static var dir: URL {
        let u = FileManager.default.urls(for: .applicationSupportDirectory, in: .userDomainMask)[0]
            .appendingPathComponent("changes", isDirectory: true)
        try? FileManager.default.createDirectory(at: u, withIntermediateDirectories: true)
        return u
    }
    private static func snapshotURL(_ g: Int) -> URL { dir.appendingPathComponent("seen-\(g).json") }
    private static func pendingURL(_ g: Int) -> URL { dir.appendingPathComponent("pending-\(g).json") }

    /// Pending change lines for the group (shown in the banner).
    static func pending(group: Int) -> [String] {
        (try? JSONDecoder().decode([String].self, from: Data(contentsOf: pendingURL(group)))) ?? []
    }

    static func dismiss(group: Int) { try? FileManager.default.removeItem(at: pendingURL(group)) }

    /// Diff `lessons` against the snapshot, add new lines to pending, save the new snapshot.
    /// `record == false` (feature off) only refreshes the snapshot.
    static func update(group: Int, lessons: [TimedLesson], now: Date = Date(), record: Bool) {
        let today = Schedule.startOfDay(now)
        let entries = lessons.filter { $0.day >= today }.map {
            Entry(d: $0.lesson.d, t: $0.lesson.t, s: $0.lesson.s, ty: $0.lesson.ty, r: $0.lesson.r,
                  st: $0.lesson.st, sg: $0.lesson.sg)
        }
        defer { try? JSONEncoder().encode(entries).write(to: snapshotURL(group)) }
        guard record, let raw = try? Data(contentsOf: snapshotURL(group)),
              let seen = try? JSONDecoder().decode([Entry].self, from: raw) else { return }
        let todayISO = Schedule.iso(today)
        let old = Dictionary(seen.filter { $0.d >= todayISO }.map { ($0.key, $0) }, uniquingKeysWith: { a, _ in a })
        let new = Dictionary(entries.map { ($0.key, $0) }, uniquingKeysWith: { a, _ in a })

        var lines: [(String, String)] = [] // (sort key, text)
        var added = new.values.filter { old[$0.key] == nil }
        var removed = old.values.filter { new[$0.key] == nil }
        // Same subject and type on the same day: the time moved.
        for r in removed {
            if let i = added.firstIndex(where: { $0.d == r.d && $0.s == r.s && $0.ty == r.ty && $0.sg == r.sg }) {
                let a = added.remove(at: i)
                lines.append((a.d + a.t, "\(label(a)): перенесена \(r.t) → \(a.t)"))
                removed.removeAll { $0 == r }
            }
        }
        for a in added { lines.append((a.d + a.t, "\(label(a)): новая пара в \(a.t)" + (a.r.isEmpty ? "" : ", ауд. \(a.r)"))) }
        for r in removed { lines.append((r.d + r.t, "\(label(r)) в \(r.t): пары больше нет")) }
        for (k, n) in new {
            guard let o = old[k] else { continue }
            if o.r != n.r, !n.r.isEmpty { lines.append((n.d + n.t, "\(label(n)) в \(n.t): аудитория \(o.r.isEmpty ? "—" : o.r) → \(n.r)")) }
            if o.st.isEmpty, !n.st.isEmpty { lines.append((n.d + n.t, "\(label(n)) в \(n.t): \(n.st.lowercased())")) }
        }
        guard !lines.isEmpty else { return }
        let fresh = lines.sorted { $0.0 < $1.0 }.map(\.1)
        var all = pending(group: group)
        for l in fresh where !all.contains(l) { all.append(l) }
        try? JSONEncoder().encode(all).write(to: pendingURL(group))
    }

    private static func label(_ e: Entry) -> String {
        let day = Schedule.day(e.d).map { Schedule.dayLabel($0) } ?? e.d
        return "\(day) · \(Schedule.shortName(e.s))"
    }
}
