import SwiftUI

/// "Что нового": shown once after an update to `WhatsNew.version`. Fresh installs skip it
/// (they pick a group first and have nothing to compare with).
enum WhatsNew {
    static let version = "1.5"
    private static let key = "whatsNewSeen"

    struct Item: Identifiable {
        let icon: String
        let title: String
        let text: String
        var id: String { title }
    }

    static let items: [Item] = [
        Item(icon: "graduationcap", title: "Режим сессии",
             text: "Когда пары закончатся, на главном экране — отсчёт до экзамена, консультации и сколько дней на подготовку."),
        Item(icon: "arrow.triangle.2.circlepath", title: "Что изменилось",
             text: "Перенесли пару или сменили аудиторию — сверху появится плашка с изменениями."),
        Item(icon: "bell", title: "Напоминания",
             text: "За 5–30 минут до пары — уведомление с предметом и аудиторией. Включается в Настройках → «Функции»."),
        Item(icon: "lock.iphone", title: "Пара на экране блокировки",
             text: "Текущая пара, аудитория и сколько до конца — на экране блокировки и в Dynamic Island."),
        Item(icon: "square.and.arrow.up", title: "Поделиться днём",
             text: "Кнопка рядом с датой: расписание дня картинкой — сразу в чат группы."),
        Item(icon: "eye.slash", title: "Скрытие предметов",
             text: "Настройки → «Предметы»: выключи сданные предметы, факультативы или «не свой» язык — они пропадут из расписания, сессии и виджета."),
        Item(icon: "textformat.size", title: "Крупный шрифт",
             text: "Если в настройках iPhone увеличен текст, время и названия пар больше не разъезжаются."),
        Item(icon: "switch.2", title: "Всё отключается",
             text: "Новые функции можно выключить в Настройках → «Функции» — останется просто расписание."),
    ]

    /// Whether to show the sheet now; marks fresh installs as seen.
    static func shouldShow(hasGroup: Bool) -> Bool {
        if ProcessInfo.processInfo.arguments.contains("-whatsNew") { return true }
        let d = UserDefaults.standard
        if d.string(forKey: key) == version { return false }
        if !hasGroup { markSeen(); return false }
        return true
    }

    static func markSeen() { UserDefaults.standard.set(version, forKey: key) }
}

struct WhatsNewView: View {
    @EnvironmentObject private var model: AppModel
    @Environment(\.colorScheme) private var scheme
    @Environment(\.dismiss) private var dismiss

    private var c: Swatch { model.palette.colors(scheme) }

    var body: some View {
        VStack(spacing: 0) {
            ScrollView {
                VStack(alignment: .leading, spacing: 22) {
                    VStack(alignment: .leading, spacing: 4) {
                        Text("Что нового").font(.largeTitle.weight(.bold)).foregroundStyle(c.ink)
                        Text("Версия \(WhatsNew.version)").font(.subheadline).foregroundStyle(c.muted)
                    }
                    .padding(.top, 28)

                    ForEach(WhatsNew.items) { item in
                        HStack(alignment: .top, spacing: 14) {
                            Image(systemName: item.icon)
                                .font(.title2)
                                .foregroundStyle(c.accent)
                                .frame(width: 34)
                            VStack(alignment: .leading, spacing: 3) {
                                Text(item.title).font(.headline).foregroundStyle(c.ink)
                                Text(item.text).font(.subheadline).foregroundStyle(c.muted)
                                    .fixedSize(horizontal: false, vertical: true)
                            }
                        }
                    }
                }
                .padding(.horizontal, 24)
                .frame(maxWidth: .infinity, alignment: .leading)
            }

            Button {
                dismiss()
            } label: {
                Text("Понятно")
                    .font(.headline)
                    .frame(maxWidth: .infinity)
                    .padding(.vertical, 14)
                    .background(c.accent, in: RoundedRectangle(cornerRadius: 14, style: .continuous))
                    .foregroundStyle(.white)
            }
            .padding(.horizontal, 24)
            .padding(.vertical, 16)
        }
        .background(c.bg.ignoresSafeArea())
        .onDisappear { WhatsNew.markSeen() }
    }
}
