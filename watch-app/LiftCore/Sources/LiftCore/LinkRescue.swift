import Foundation

/// What the watch does by itself when it wants the trainer and has had no Bluetooth link for a while. The ordinary retry
/// goes on all the time, but a link can stay away until somebody turns Bluetooth off and on. The ladder:
///
/// 1. `restartAfter` seconds without a link: drop the attempt under way and search from the start.
/// 2. `rebuildAfter` seconds: throw away the app's Bluetooth session and make a new one, the nearest an app can get to
///    turning Bluetooth off and on.
/// 3. Then rebuild again, first after `firstRepeat` seconds, doubling up to `longestRepeat`: the trainer may be switched off.
///
/// Fed once a second. A link that is up, or Bluetooth that can't be used, starts over.
public struct LinkRescue: Equatable, Sendable {
    public enum Step: Equatable, Sendable { case restartSearch, rebuildBluetooth }

    public static let restartAfter: TimeInterval = 20
    public static let rebuildAfter: TimeInterval = 45
    public static let firstRepeat: TimeInterval = 60
    public static let longestRepeat: TimeInterval = 300

    private var downSince: Date?
    private var lastStep: Date?
    private var taken = 0

    public init() {}

    /// How long the link has been down.
    public func down(at now: Date) -> TimeInterval { downSince.map { now.timeIntervalSince($0) } ?? 0 }

    /// - Parameters:
    ///   - linked: the Bluetooth link to the trainer is up.
    ///   - able: the watch wants the link and Bluetooth is on and allowed.
    public mutating func step(linked: Bool, able: Bool, now: Date) -> Step? {
        guard able, !linked else { self = LinkRescue(); return nil }
        guard let since = downSince else { downSince = now; return nil }
        let down = now.timeIntervalSince(since)
        switch taken {
        case 0:
            guard down >= Self.restartAfter else { return nil }
            taken = 1; lastStep = now
            return .restartSearch
        case 1:
            guard down >= Self.rebuildAfter else { return nil }
            taken = 2; lastStep = now
            return .rebuildBluetooth
        default:
            // 60, 120, 240, then every 300 s.
            let wait = min(Self.longestRepeat, Self.firstRepeat * pow(2, Double(taken - 2)))
            guard let last = lastStep, now.timeIntervalSince(last) >= wait else { return nil }
            taken += 1; lastStep = now
            return .rebuildBluetooth
        }
    }
}

/// The trainer can show up under more than one Bluetooth address. A fast one that doesn't answer must not win every scan.
/// Failures are kept when Bluetooth is rebuilt, but only addresses seen in the current scan are tried.
public struct TrainerSearch: Sendable {
    public static let alternativeWait: TimeInterval = 1.5
    private var failed: [UUID] = []
    public init() {}

    /// Short connections can still be part of the same outage. In particular,
    /// hearing two failing addresses in turn must not hide a third one.
    public mutating func missed(_ id: UUID, connectedFor seconds: TimeInterval = 0) {
        if seconds >= 10 { failed.removeAll() }
        failed.removeAll { $0 == id }
        failed.append(id)
        if failed.count > 3 { failed.removeFirst() }
    }

    /// Zero means try immediately. Among previously tried addresses prefer the least recent.
    public func priority(_ id: UUID) -> Int {
        failed.firstIndex(of: id).map { $0 + 1 } ?? 0
    }

    /// Keep the fast first try. When only a previously failed address is visible,
    /// give the controller longer to establish the connection, even with both partners nearby.
    public func connectWait(_ id: UUID) -> TimeInterval {
        failed.contains(id) ? 10 : 4
    }
}
