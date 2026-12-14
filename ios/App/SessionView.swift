import SwiftUI

/// Main screen during the exam session: countdown to the next exam, then all exams with consultations
/// and the free days before each. Turned off in Настройки → «Функции».
struct SessionView: View {
    let items: [Session.Item]
    let now: Date
    let c: Swatch
    let showRegular: () -> Void

    var body: some View {
        VStack(alignment: .leading, spacing: 14) {
            if let first = items.first { hero(first) }
            if items.count > 1 {
                Text("Дальше").font(.title3.weight(.bold)).foregroundStyle(c.ink).padding(.top, 4)
                ForEach(items.dropFirst()) { row($0) }
            }
            Button(action: showRegular) {
                Label("Обычное расписание", systemImage: "calendar")
                    .font(.subheadline.weight(.semibold))
            }
            .padding(.top, 2)
        }
    }

    private func hero(_ it: Session.Item) -> some View {
        let l = it.final.lesson
        return VStack(alignment: .leading, spacing: 8) {
            Text("СЕССИЯ · \(Session.countdown(to: it.final.start, now: now).uppercased())")
                .font(.caption.weight(.bold)).foregroundStyle(c.exam)
            Text(l.s).font(.title2.weight(.bold)).foregroundStyle(c.ink)
                .fixedSize(horizontal: false, vertical: true)
            Text("\(l.ty) · \(Schedule.dayLabel(it.final.start)) · \(l.t)" + (l.r.isEmpty ? "" : " · ауд. \(l.r)"))
                .font(.subheadline).foregroundStyle(c.ink)
            if let cons = it.consultation { consultation(cons) }
            if !l.te.isEmpty { Text(l.te).font(.footnote).foregroundStyle(c.muted) }
        }
        .padding(16)
        .frame(maxWidth: .infinity, alignment: .leading)
        .background(c.card, in: RoundedRectangle(cornerRadius: 18, style: .continuous))
        .overlay(RoundedRectangle(cornerRadius: 18, style: .continuous).stroke(c.exam.opacity(0.35), lineWidth: 1))
    }

    private func row(_ it: Session.Item) -> some View {
        let l = it.final.lesson
        return VStack(alignment: .leading, spacing: 6) {
            HStack(alignment: .firstTextBaseline) {
                Text(Schedule.dayLabel(it.final.start)).font(.caption.weight(.bold)).foregroundStyle(c.exam)
                Spacer()
                Text(l.t).font(.subheadline.monospacedDigit()).foregroundStyle(c.muted)
                if !l.r.isEmpty { Text(l.r).font(.headline).foregroundStyle(c.ink) }
            }
            Text(l.s).font(.subheadline.weight(.semibold)).foregroundStyle(c.ink)
                .fixedSize(horizontal: false, vertical: true)
            if let cons = it.consultation { consultation(cons) }
            Text("На подготовку: \(Session.days(it.prepDays))")
                .font(.caption.weight(.semibold))
                .padding(.horizontal, 8).padding(.vertical, 3)
                .background(c.accent.opacity(0.14), in: Capsule())
                .foregroundStyle(c.accent)
        }
        .padding(12)
        .frame(maxWidth: .infinity, alignment: .leading)
        .background(c.card, in: RoundedRectangle(cornerRadius: 14, style: .continuous))
    }

    private func consultation(_ t: TimedLesson) -> some View {
        Text("Консультация: \(Schedule.dayLabel(t.start)), \(t.lesson.t)" + (t.lesson.r.isEmpty ? "" : " · \(t.lesson.r)"))
            .font(.footnote).foregroundStyle(c.muted)
    }
}

/// «Что изменилось» banner on top of the main screen.
struct ChangesBanner: View {
    let lines: [String]
    let c: Swatch
    let close: () -> Void
    @State private var expanded = false

    var body: some View {
        let shown = expanded ? lines : Array(lines.prefix(3))
        VStack(alignment: .leading, spacing: 6) {
            HStack {
                Label("Что изменилось", systemImage: "arrow.triangle.2.circlepath")
                    .font(.subheadline.weight(.bold)).foregroundStyle(c.accent)
                Spacer()
                Button(action: close) { Image(systemName: "xmark").font(.subheadline.weight(.semibold)) }
                    .foregroundStyle(c.muted)
                    .accessibilityLabel("Закрыть")
            }
            ForEach(shown, id: \.self) { Text($0).font(.footnote).foregroundStyle(c.ink) }
            if lines.count > 3 {
                Button(expanded ? "Свернуть" : "Ещё \(lines.count - 3)") { withAnimation { expanded.toggle() } }
                    .font(.footnote.weight(.semibold))
            }
        }
        .padding(14)
        .frame(maxWidth: .infinity, alignment: .leading)
        .background(c.card, in: RoundedRectangle(cornerRadius: 14, style: .continuous))
        .overlay(RoundedRectangle(cornerRadius: 14, style: .continuous).stroke(c.accent.opacity(0.35), lineWidth: 1))
    }
}
