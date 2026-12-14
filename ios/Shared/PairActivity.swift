import Foundation
#if canImport(ActivityKit)
import ActivityKit

/// Live Activity «Пара сейчас»: the current or next class of today on the lock screen and in the Dynamic Island.
/// Started and updated by the app (no push server), so it refreshes when the app is opened.
struct PairAttributes: ActivityAttributes {
    struct ContentState: Codable, Hashable {
        var subject: String
        var kind: String
        var room: String
        var teacher: String
        var start: Date
        var end: Date
        /// «Дальше: СДН в 12:00, ауд. 206» or nil.
        var next: String?
    }
    var group: String
}
#endif
