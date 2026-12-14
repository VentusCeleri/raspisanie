import Foundation
import Security

/// One entry of groups.json.
struct GroupInfo: Codable, Hashable, Identifiable {
    let id: Int
    let code: String
    /// Faculty name.
    let f: String
}

struct GroupsIndex: Decodable {
    var updated: String?
    var groups: [GroupInfo]
}

/// A group the user follows.
struct GroupRef: Codable, Equatable, Hashable, Identifiable {
    let id: Int
    let code: String
}

/// User choices shared by the app and the widget.
struct AppSettings: Codable, Equatable {
    /// Active group (the one shown now).
    var groupId: Int?
    var groupCode: String?
    /// All followed groups, in user order. Optional so settings saved by 1.1 still decode.
    var savedGroups: [GroupRef]?
    var subgroup: Int = 1
    var showMilitary: Bool = false
    var theme: String = ThemeID.sand.rawValue
    var appearance: String = AppearanceMode.system.rawValue
    /// Subjects the user hid, per group id: "Предмет" (whole subject) or "Предмет|Преподаватель".
    /// Optional so settings saved by older versions still decode.
    var hiddenSubjects: [String: [String]]?
    /// Optional features (Настройки → «Функции»). nil = default. Stored as "off" flags so old settings decode
    /// and the features that are on by default stay on.
    var sessionModeOff: Bool?
    var changesOff: Bool?
    /// «Напоминания»: minutes before a class; nil = off (default).
    var remindMinutes: Int?
    var shareDayOff: Bool?
    /// «Пара на экране блокировки» (Live Activity); off by default.
    var liveActivityOn: Bool?

    /// Filter for the main schedule (with cancelled classes, as on the day list).
    var filter: ScheduleFilter {
        ScheduleFilter(subgroup: subgroup, showMilitary: showMilitary, includeCancelled: true, hidden: hidden(for: groupId))
    }

    var sessionMode: Bool {
        get { sessionModeOff != true }
        set { sessionModeOff = newValue ? nil : true }
    }
    var showChanges: Bool {
        get { changesOff != true }
        set { changesOff = newValue ? nil : true }
    }

    var liveActivity: Bool {
        get { liveActivityOn == true }
        set { liveActivityOn = newValue ? true : nil }
    }

    var shareDay: Bool {
        get { shareDayOff != true }
        set { shareDayOff = newValue ? nil : true }
    }

    func hidden(for group: Int?) -> Set<String> {
        guard let group else { return [] }
        return Set(hiddenSubjects?[String(group)] ?? [])
    }

    mutating func setHidden(_ keys: Set<String>, for group: Int) {
        var all = hiddenSubjects ?? [:]
        all[String(group)] = keys.isEmpty ? nil : keys.sorted()
        hiddenSubjects = all.isEmpty ? nil : all
    }

    /// «Календарь»: .ics of the group made by the server each night (subgroup and military chosen here;
    /// hidden subjects are not applied — the file is shared by the whole group).
    var calendarPath: String? {
        guard let groupId else { return nil }
        return "storage.yandexcloud.net/pary-rgu/ics/\(groupId)-\(subgroup)\(showMilitary ? "-m" : "").ics"
    }

    var themeID: ThemeID { ThemeID.from(theme) }

    /// Followed groups; always contains the active one.
    var groups: [GroupRef] {
        var list = savedGroups ?? []
        if let id = groupId, !list.contains(where: { $0.id == id }) {
            list.insert(GroupRef(id: id, code: groupCode ?? "Группа"), at: 0)
        }
        return list
    }

    var activeIndex: Int? { groups.firstIndex { $0.id == groupId } }

    /// Makes `g` active, adding it to the list if needed.
    mutating func activate(_ g: GroupRef) {
        var list = groups
        if !list.contains(where: { $0.id == g.id }) { list.append(g) }
        savedGroups = list
        groupId = g.id
        groupCode = g.code
    }

    /// Removes a group; if it was active, the neighbour becomes active. The last group cannot be removed.
    mutating func remove(_ id: Int) {
        var list = groups
        guard list.count > 1, let i = list.firstIndex(where: { $0.id == id }) else { return }
        list.remove(at: i)
        savedGroups = list
        if groupId == id {
            let n = list[min(i, list.count - 1)]
            groupId = n.id; groupCode = n.code
        }
    }

    /// Switches to the next (+1) or previous (−1) followed group, wrapping around.
    mutating func cycle(_ delta: Int) {
        let list = groups
        guard list.count > 1, let i = activeIndex else { return }
        let n = list[((i + delta) % list.count + list.count) % list.count]
        groupId = n.id; groupCode = n.code
    }
    var appearanceMode: AppearanceMode { AppearanceMode.from(appearance) }
}

/// Settings live in a shared keychain item, so the widget sees what the app chose
/// (no App Group needed: the access group is covered by the team's App Store profiles).
enum SettingsStore {
    static let accessGroup = "P7FFVJWCKW.ru.ventusceleri.pary.shared"
    private static let service = "ru.ventusceleri.pary"
    private static let account = "settings"

    /// Group of version 1.0, which only knew РН-23-04.
    static let legacyGroup = GroupInfo(id: 9209, code: "РН-23-04", f: "")

    static func load() -> AppSettings {
        var s: AppSettings
        if let data = read(), let saved = try? JSONDecoder().decode(AppSettings.self, from: data) {
            s = saved
        } else {
            s = migrateFromV1()
        }
        // Launch-argument override (`-groupId 9209 -groupCode РН-23-04`), used by the screenshot workflow.
        let d = UserDefaults.standard
        if d.integer(forKey: "groupId") > 0 {
            s.groupId = d.integer(forKey: "groupId")
            s.groupCode = d.string(forKey: "groupCode") ?? s.groupCode
        }
        if let t = d.volatileDomain(forName: UserDefaults.argumentDomain)[ThemeID.storageKey] as? String { s.theme = t }
        if let a = d.volatileDomain(forName: UserDefaults.argumentDomain)[AppearanceMode.storageKey] as? String { s.appearance = a }
        return s
    }

    static func save(_ s: AppSettings) {
        guard let data = try? JSONEncoder().encode(s) else { return }
        let query: [String: Any] = baseQuery()
        let attrs: [String: Any] = [kSecValueData as String: data,
                                    kSecAttrAccessible as String: kSecAttrAccessibleAfterFirstUnlock]
        let status = SecItemUpdate(query as CFDictionary, attrs as CFDictionary)
        if status == errSecItemNotFound {
            var add = query
            add.merge(attrs) { $1 }
            SecItemAdd(add as CFDictionary, nil)
        }
    }

    private static func baseQuery() -> [String: Any] {
        [kSecClass as String: kSecClassGenericPassword,
         kSecAttrService as String: service,
         kSecAttrAccount as String: account,
         kSecAttrAccessGroup as String: accessGroup]
    }

    private static func read() -> Data? {
        var q = baseQuery()
        q[kSecReturnData as String] = true
        q[kSecMatchLimit as String] = kSecMatchLimitOne
        var out: CFTypeRef?
        guard SecItemCopyMatching(q as CFDictionary, &out) == errSecSuccess else { return nil }
        return out as? Data
    }

    /// 1.0 kept settings in the app's UserDefaults and had a single group.
    private static func migrateFromV1() -> AppSettings {
        let d = UserDefaults.standard
        var s = AppSettings()
        if let pg = d.object(forKey: "subgroup") as? Int { s.subgroup = pg }
        s.showMilitary = d.bool(forKey: "showMilitary")
        if let t = d.string(forKey: ThemeID.storageKey) { s.theme = t }
        if let a = d.string(forKey: AppearanceMode.storageKey) { s.appearance = a }
        if FileManager.default.fileExists(atPath: ScheduleSource.legacyCacheURL.path) {
            s.groupId = legacyGroup.id
            s.groupCode = legacyGroup.code
        }
        return s
    }
}
