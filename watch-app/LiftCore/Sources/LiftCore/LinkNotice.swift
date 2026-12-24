import Foundation

/// What a lift's pages say while the watch has no trainer to control.
public struct LinkNotice: Equatable, Sendable {
    /// How the watch's link to the trainer stands.
    public enum Link: Equatable, Sendable, CaseIterable {
        case notConnected, looking, connecting
        /// Connected, but the trainer's weight and controls haven't arrived.
        case withoutControls
        case bluetoothOff, bluetoothNotAllowed
    }

    /// The page's heading.
    public var title: String
    /// One line under the button.
    public var detail: String
    /// The watch is looking or connecting right now (the button shows it).
    public var trying: Bool
    /// Reconnect can do something (not with Bluetooth off or refused: that's fixed in Settings).
    public var canRetry: Bool

    public static let button = "Reconnect to trainer"
    public static let buttonTrying = "Reconnecting…"

    public static func make(_ link: Link) -> LinkNotice {
        let waiting = "Your lift goes on. The controls come back with the trainer."   // two lines at 41 mm
        switch link {
        case .notConnected:
            return .init(title: "Not connected", detail: waiting, trying: false, canRetry: true)
        case .looking:
            return .init(title: "Looking for trainer", detail: waiting, trying: true, canRetry: true)
        case .connecting:
            return .init(title: "Connecting", detail: waiting, trying: true, canRetry: true)
        case .withoutControls:
            return .init(title: "Connected", detail: "The trainer’s controls haven’t arrived yet.", trying: false, canRetry: true)
        case .bluetoothOff:
            return .init(title: "Bluetooth is off", detail: "Turn on Bluetooth in the watch’s Settings.",
                         trying: false, canRetry: false)
        case .bluetoothNotAllowed:
            return .init(title: "Bluetooth not allowed", detail: "Allow Bluetooth for Home Gym in the watch’s Settings.",
                         trying: false, canRetry: false)
        }
    }
}
