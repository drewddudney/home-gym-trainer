import Foundation

/// Who wears this watch, as the trainer knows it: one of its two places for watches. Which person has which place is set
/// on the server, so the watch never learns a name.
public enum Wearer: String, CaseIterable, Codable, Sendable {
    case first, second, unassigned

    /// The places to choose from.
    public static let places: [Wearer] = [.first, .second]

    /// The number of the place on the air; nil until one is chosen.
    public var slot: UInt8? {
        switch self {
        case .first: return 0
        case .second: return 1
        case .unassigned: return nil
        }
    }

    public var name: String { slot.map { "Watch \($0 + 1)" } ?? "No place yet" }

    /// The people in a byte of the trainer's, one bit for each place.
    static func people(_ bits: UInt8) -> Set<Wearer> {
        Set(places.filter { bits & (1 << ($0.slot ?? 7)) != 0 })
    }
}
