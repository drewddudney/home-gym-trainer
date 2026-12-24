import Foundation

/// Notices a workout that says it's running while Health's clock for it stands still: its session is gone. That happens
/// when the app is replaced in the middle of a workout. Without a live session nothing keeps the app awake, so such a
/// workout is let go and a new one can start.
///
/// Fed once a second. Health's clock stops while a workout is paused, so only one that should be running is judged.
public struct SessionWatch: Equatable, Sendable {
    /// How long Health's clock may stand still in a running workout. A live one moves every second.
    public static let limit: TimeInterval = 20
    /// Stalled looks needed as well, so one late tick after a long gap isn't enough.
    public static let looks = 3

    private var lastElapsed: Double?
    private var lastAdvance: Date?
    private var stalls = 0

    public init() {}

    /// True when the workout should be given up as dead.
    /// - Parameters:
    ///   - healthElapsed: the workout builder's elapsed time.
    ///   - running: the workout is running and collecting (not paused, starting, recovering or saving).
    public mutating func stalled(healthElapsed: Double, running: Bool, now: Date) -> Bool {
        guard running else { self = SessionWatch(); return false }
        guard let last = lastElapsed, let since = lastAdvance, healthElapsed <= last + 0.01 else {
            lastElapsed = healthElapsed; lastAdvance = now; stalls = 0
            return false
        }
        stalls += 1
        return stalls >= Self.looks && now.timeIntervalSince(since) >= Self.limit
    }
}
