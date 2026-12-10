import SwiftUI

/// "Предметы": turn off subjects the user does not attend (passed early, electives, the other language).
/// Hidden subjects disappear from the schedule, the "now" card, the exams list and the widget.
struct SubjectsView: View {
    @EnvironmentObject private var model: AppModel
    @Environment(\.colorScheme) private var scheme

    private var c: Swatch { model.palette.colors(scheme) }
    private var group: Int? { model.settings.groupId }
    private var hidden: Set<String> { model.settings.hidden(for: group) }
    private var subjects: [SubjectEntry] {
        model.data?.subjects(subgroup: model.settings.subgroup, showMilitary: model.settings.showMilitary) ?? []
    }

    var body: some View {
        Form {
            if subjects.isEmpty {
                Text("Расписание группы ещё не загружено.").foregroundStyle(c.muted)
                    .listRowBackground(c.card)
            } else {
                Section {
                    ForEach(subjects) { e in
                        Toggle(isOn: binding(e.subject)) {
                            Text(e.subject).foregroundStyle(c.ink)
                        }
                        if e.teachers.count > 1 && !hidden.contains(e.subject) {
                            ForEach(e.teachers, id: \.self) { t in
                                Toggle(isOn: binding(SubjectEntry.key(e.subject, t))) {
                                    Text(t).font(.subheadline).foregroundStyle(c.muted)
                                }
                                .padding(.leading, 18)
                            }
                        }
                    }
                } header: {
                    Text(model.settings.groupCode ?? "Группа")
                } footer: {
                    Text("Выключенные предметы не показываются в расписании, сессии и виджете. Если предмет ведут несколько преподавателей (языки, факультативы), можно выключить только «не своего».")
                }
                .listRowBackground(c.card)

                if !hidden.isEmpty {
                    Section {
                        Button("Показать все предметы") { set([]) }
                    }
                    .listRowBackground(c.card)
                }
            }
        }
        .scrollContentBackground(.hidden)
        .background(c.bg.ignoresSafeArea())
        .tint(c.accent)
        .navigationTitle("Предметы")
        .navigationBarTitleDisplayMode(.inline)
    }

    private func binding(_ key: String) -> Binding<Bool> {
        Binding(get: { !hidden.contains(key) }, set: { on in
            var h = hidden
            if on { h.remove(key) } else { h.insert(key) }
            set(h)
        })
    }

    private func set(_ h: Set<String>) {
        guard let group else { return }
        model.settings.setHidden(h, for: group)
    }
}
