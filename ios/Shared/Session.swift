import Foundation

extension Lesson {
    /// Final assessment: exam or credit (зачёт / дифф. зачёт).
    var isFinal: Bool {
        let t = ty.lowercased()
        return isExam || t.hasPrefix("зач") || t.contains("зачет") || t.contains("зачёт")
    }
    var isConsultation: Bool { ty.lowercased().hasPrefix("консульт") }
    var isSessionEvent: Bool { isFinal || isConsultation }
}

/// Exam session view: on when exams are ahead and no regular classes are left before the first one.
enum Session {
    struct Item: Identifiable {
        let final: TimedLesson
        let consultation: TimedLesson?
        /// Free days before this exam: from today (first one) or from the previous exam.
        let prepDays: Int
        var id: String { final.id }
    }

    static func isActive(_ all: [TimedLesson], now: Date) -> Bool {
        let live = all.filter { !$0.lesson.isCancelled && $0.end > now }
        guard let first = live.filter({ $0.lesson.isFinal }).min(by: { $0.start < $1.start }) else { return false }
        return !live.contains { !$0.lesson.isSessionEvent && $0.start < first.start }
    }

    static func items(_ all: [TimedLesson], now: Date) -> [Item] {
        let live = all.filter { !$0.lesson.isCancelled && $0.end > now }.sorted { $0.start < $1.start }
        let finals = live.filter { $0.lesson.isFinal }
        var out: [Item] = []
        var prev = Schedule.startOfDay(now)
        var prevStart = now
        for (i, f) in finals.enumerated() {
            let cons = live.last { $0.lesson.isConsultation && $0.lesson.s == f.lesson.s && $0.start < f.start && $0.start >= prevStart }
            let days = Schedule.calendar.dateComponents([.day], from: prev, to: f.day).day ?? 0
            out.append(Item(final: f, consultation: cons, prepDays: max(0, i == 0 ? days : days - 1)))
            prev = f.day
            prevStart = f.start
        }
        return out
    }
}

extension Session {
    /// «5 дней», «1 день», «2 дня».
    static func days(_ n: Int) -> String {
        let m10 = n % 10, m100 = n % 100
        let w = (m10 == 1 && m100 != 11) ? "день" : ((2...4).contains(m10) && !(12...14).contains(m100)) ? "дня" : "дней"
        return "\(n) \(w)"
    }

    /// «сегодня», «завтра», «через 12 дней».
    static func countdown(to date: Date, now: Date) -> String {
        let d = Schedule.calendar.dateComponents([.day], from: Schedule.startOfDay(now), to: Schedule.startOfDay(date)).day ?? 0
        switch d {
        case ..<1: return "сегодня"
        case 1: return "завтра"
        default: return "через \(days(d))"
        }
    }
}

/// Current time; screenshots and tests can pass `-now 2026-12-30T12:00:00+03:00` as a launch argument.
enum AppClock {
    static var now: Date {
        if let s = UserDefaults.standard.string(forKey: "now"), let d = ISO8601DateFormatter().date(from: s) { return d }
        return Date()
    }
}
