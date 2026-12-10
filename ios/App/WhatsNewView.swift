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
        Item(icon: "eye.slash", title: "Скрытие предметов",
             text: "Настройки → «Предметы»: выключи сданные предметы, факультативы или «не свой» язык — они пропадут из расписания, сессии и виджета."),
        Item(icon: "graduationcap", title: "Сессия у всех групп",
             text: "Экзамены и зачёты теперь подгружаются для всех групп, а не только для части."),
        Item(icon: "textformat.size", title: "Крупный шрифт",
             text: "Если в настройках iPhone увеличен текст, время и названия пар больше не разъезжаются."),
        Item(icon: "bolt", title: "Быстрее загрузка",
             text: "Расписание загружается с сервера в России — быстрее и надёжнее."),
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
