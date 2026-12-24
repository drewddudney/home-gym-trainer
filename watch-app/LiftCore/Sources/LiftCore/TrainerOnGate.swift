import Foundation

/// Weight on takes an offer from the trainer that is good for one tap. One gate per connection. Live flag 128 says that the
/// trainer makes offers; after the ordinary hello the watch opts in with 08 01 wearer. Sequenced pictures replace earlier
/// offers, including across byte wrap. The trainer's time since issue is authoritative. The watch's own clock only rejects
/// early.
public struct TrainerOnGate {
    private var rider: Wearer?
    private var serial: UInt8?
    private var held: Data?
    private var heard: ContinuousClock.Instant?

    public init() {}

    public mutating func optIn(_ data: Data, wearer: Wearer) -> Data? {
        let b = [UInt8](data)
        guard let slot = wearer.slot, rider != wearer, b.count >= 19, b[0] == 3, b[1] & 128 != 0 else { return nil }
        rider = wearer
        return Data([8, 1, slot])
    }

    public mutating func receive(_ data: Data, now: ContinuousClock.Instant = .now) -> TrainerLive? {
        let b = [UInt8](data)
        let offer = b.first == 9
        let sequenced = b.count == 20 && (offer || b[0] == 3 && b[1] & 128 != 0)
        if sequenced {
            guard rider != nil else { return nil }
            let next = b[offer ? 11 : 19]
            if let serial, !(1...127).contains(next &- serial) { return nil }
            serial = next
        } else if offer || serial != nil { return nil }

        held = nil
        guard offer else { return TrainerLinkProtocol.live(data) }
        // A ready turn has no rest. Unpack music, people, turn, mode and linked watches.
        let low: UInt8 = b[1] & 32 == 0 ? 0 : b[1] & 64 == 0 ? 10 : 20
        let plain: [UInt8] = [3, b[1], b[2] & 7, b[2] >> 3 & 3, b[4], b[5], low, 0,
                              b[6], b[7], b[8], b[9], b[3] & 3, b[2] >> 5 & 3, b[3] >> 2 & 3]
        guard var live = TrainerLinkProtocol.live(Data(plain)), let rider else { return nil }
        let who = b[2] >> 7
        if who == rider.slot, live.lifting(for: rider), live.yourSet(rider),
           !live.weightOn, !live.paused {
            held = Data([10, 1, who] + b[10...]) // generation, serial, 64-bit nonce
            heard = now
            live.onPacket = held
        }
        return live
    }

    public mutating func packet(_ command: TrainerCommand, wearer: Wearer, shown: TrainerLive? = nil,
                                now: ContinuousClock.Instant = .now) -> Data? {
        if command == .weight(on: true) {
            defer { held = nil }
            guard rider == wearer, rider?.slot == wearer.slot, let held, held == shown?.onPacket, let heard,
                  now >= heard, now - heard < .seconds(2) else { return nil }
            return held
        }
        switch command {
        case .weight, .pause, .resume, .next, .previous, .setWeight, .end: held = nil
        default: break
        }
        return TrainerLinkProtocol.command(command, wearer: wearer)
    }
}
