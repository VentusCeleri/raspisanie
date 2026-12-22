import SwiftUI

/// «Поделиться днём»: the day's classes as a picture for a chat.
struct DayShareCard: View {
    let group: String
    let day: Date
    let lessons: [TimedLesson]
    let c: Swatch

    var body: some View {
        VStack(alignment: .leading, spacing: 14) {
            VStack(alignment: .leading, spacing: 2) {
                Text(group).font(.system(size: 15, weight: .bold)).foregroundStyle(c.accent)
                Text("\(Schedule.weekdayFull[Schedule.weekday(day)].capitalized), \(Schedule.longDate(day))")
                    .font(.system(size: 24, weight: .bold)).foregroundStyle(c.ink)
            }
            if lessons.isEmpty {
                Text("Пар нет").font(.system(size: 17)).foregroundStyle(c.muted)
            }
            ForEach(lessons) { item in
                let l = item.lesson
                HStack(alignment: .top, spacing: 12) {
                    VStack(alignment: .leading, spacing: 1) {
                        Text(l.t).font(.system(size: 16, weight: .semibold)).monospacedDigit()
                        Text(item.endText).font(.system(size: 13)).foregroundStyle(c.muted).monospacedDigit()
                    }
                    .frame(width: 52, alignment: .leading)
                    VStack(alignment: .leading, spacing: 2) {
                        Text(l.s).font(.system(size: 16, weight: .semibold))
                            .strikethrough(l.isCancelled)
                        Text([Schedule.typeLabel(l.ty), l.te].filter { !$0.isEmpty }.joined(separator: " · "))
                            .font(.system(size: 13)).foregroundStyle(c.muted)
                        if l.isCancelled { Text(l.st).font(.system(size: 13, weight: .semibold)).foregroundStyle(c.exam) }
                    }
                    Spacer(minLength: 8)
                    Text(l.shortRoom).font(.system(size: 17, weight: .bold))
                }
                .foregroundStyle(c.ink)
                .padding(12)
                .background(c.card, in: RoundedRectangle(cornerRadius: 14))
            }
            Text("Пары РГУ — расписание Губкинского").font(.system(size: 12)).foregroundStyle(c.muted)
        }
        .padding(22)
        .frame(width: 390, alignment: .leading)
        .background(c.bg)
    }
}

@MainActor
enum DayShare {
    static func image(group: String, day: Date, lessons: [TimedLesson], c: Swatch, scheme: ColorScheme) -> Image? {
        let r = ImageRenderer(content: DayShareCard(group: group, day: day, lessons: lessons, c: c)
            .environment(\.colorScheme, scheme))
        r.scale = 3
        guard let ui = r.uiImage else { return nil }
        return Image(uiImage: ui)
    }
}
