import Foundation
import Security

/// Anonymous daily "I'm in use" ping for the coverage summary (server/stats).
/// Sends a random install id (UUID made here, not tied to the person or device), the active group id,
/// the platform and the app version — at most once a day per process. The app and the widget share
/// the install id through the keychain, so the server counts them as one install.
enum Stats {
    /// Yandex Cloud function URL; nil turns the ping off.
    static let endpoint: URL? = URL(string: "https://functions.yandexcloud.net/d4efmrvvs6u24bcjqnhn")
    /// Filters stray traffic on the server; not a secret.
    static let key = "pary-stats-v1"

    private static let lastPingKey = "statsLastPingDay"

    static func pingIfNeeded(group: Int?) {
        guard let endpoint, let group else { return }
        let today = Schedule.iso(Date())
        let defaults = UserDefaults.standard
        if defaults.string(forKey: lastPingKey) == today { return }

        var req = URLRequest(url: endpoint, timeoutInterval: 10)
        req.httpMethod = "POST"
        req.setValue("application/json", forHTTPHeaderField: "Content-Type")
        req.setValue(key, forHTTPHeaderField: "X-Pary-Key")
        let version = Bundle.main.object(forInfoDictionaryKey: "CFBundleShortVersionString") as? String ?? ""
        let body: [String: Any] = ["i": installId(), "g": group, "p": "ios", "v": version]
        req.httpBody = try? JSONSerialization.data(withJSONObject: body)

        URLSession.shared.dataTask(with: req) { _, response, _ in
            if let http = response as? HTTPURLResponse, (200..<300).contains(http.statusCode) {
                defaults.set(today, forKey: lastPingKey)
            }
        }.resume()
    }

    // MARK: install id (shared keychain item, created once)

    private static func baseQuery() -> [String: Any] {
        [kSecClass as String: kSecClassGenericPassword,
         kSecAttrService as String: "ru.ventusceleri.pary",
         kSecAttrAccount as String: "installId",
         kSecAttrAccessGroup as String: SettingsStore.accessGroup]
    }

    static func installId() -> String {
        var q = baseQuery()
        q[kSecReturnData as String] = true
        q[kSecMatchLimit as String] = kSecMatchLimitOne
        var out: CFTypeRef?
        if SecItemCopyMatching(q as CFDictionary, &out) == errSecSuccess,
           let data = out as? Data, let id = String(data: data, encoding: .utf8), !id.isEmpty {
            return id
        }
        let id = UUID().uuidString.lowercased()
        var add = baseQuery()
        add[kSecValueData as String] = Data(id.utf8)
        add[kSecAttrAccessible as String] = kSecAttrAccessibleAfterFirstUnlock
        SecItemAdd(add as CFDictionary, nil)
        return id
    }
}
