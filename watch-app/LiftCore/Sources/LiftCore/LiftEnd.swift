import Foundation

/// When a lift on the watch ends with the trainer's workout, however the lift was started.
///
/// The trainer must have had a workout open for the wearer at some point during the lift (`sawOpen`, kept through a dropped
/// link and a relaunch). After that, any state without the wearer in an open workout ends it: idle, saved, or somebody
/// else's workout. The first state read after a reconnect counts too, so a close that the dropped link missed still ends it.
///
/// A lift whose wearer never had a workout open on the trainer is never ended by it.
public struct LiftEnd: Equatable, Sendable {
    /// The trainer had a workout open with the wearer in it at some point during this lift.
    public private(set) var sawOpen: Bool

    /// `sawOpen`: the lift starts with the trainer's workout already open for the wearer.
    public init(sawOpen: Bool = false) { self.sawOpen = sawOpen }

    /// The trainer's state was read.
    /// - Returns: `over` when the lift should end and be saved; `opened` when this is the first state during the lift with
    ///   the wearer's workout open.
    public mutating func follow(_ state: TrainerLinkState, wearer: Wearer) -> (over: Bool, opened: Bool) {
        if state.lifting(for: wearer) {
            let opened = !sawOpen
            sawOpen = true
            return (false, opened)
        }
        return (sawOpen, false)
    }
}
