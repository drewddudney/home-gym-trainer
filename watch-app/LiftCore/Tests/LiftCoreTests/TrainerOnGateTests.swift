import XCTest
@testable import LiftCore

final class TrainerOnGateTests: XCTestCase {
    private var packets = [String: Data]()
    private var gate = TrainerOnGate()
    private let on = TrainerCommand.weight(on: true)
    private let now = ContinuousClock.now

    override func setUpWithError() throws {
        for (key, hex) in try Shared.read().on { packets[key] = try Shared.bytes(hex) }
    }

    private func join() {
        gate = TrainerOnGate()
        XCTAssertEqual(gate.optIn(packets["live"]!, wearer: .second), packets["optIn"])
    }

    func testAnOfferBelongsToOneWearer() throws {
        XCTAssertNil(gate.optIn(packets["live"]!, wearer: .unassigned))
        XCTAssertNil(gate.packet(on, wearer: .unassigned))
        XCTAssertEqual(gate.optIn(packets["live"]!, wearer: .second), packets["optIn"])
        let shown = try XCTUnwrap(gate.receive(packets["challenge"]!, now: now))
        XCTAssertTrue(shown.people.contains(.second))
        XCTAssertNil(gate.packet(on, wearer: .first, shown: shown, now: now))
        XCTAssertNil(gate.packet(on, wearer: .second, shown: shown, now: now), "a wrong try used the offer up")
        XCTAssertEqual(gate.packet(.weight(on: false), wearer: .second), packets["off"])

        // The same offer on the other person's watch: it opts in for itself and gets nothing out of it.
        var other = TrainerOnGate()
        XCTAssertEqual(other.optIn(packets["live"]!, wearer: .first), Data([8, 1, 0]))
        let unrelated = try XCTUnwrap(other.receive(packets["challenge"]!, now: now))
        XCTAssertNil(other.packet(on, wearer: .first, shown: unrelated, now: now))
    }

    func testAnotherTurnCannotAuthorizeAnOffer() throws {
        join()
        var packet = try XCTUnwrap(packets["challenge"])
        // The offer names slot 1, yet the turn mask names only slot 0.
        packet[2] = (packet[2] & 0b1001_1111) | 0b0010_0000
        let live = try XCTUnwrap(gate.receive(packet, now: now))
        XCTAssertFalse(live.yourSet(.second))
        XCTAssertNil(gate.packet(on, wearer: .second, shown: live, now: now))
    }

    func testBothEndsAndOneUse() throws {
        join()
        let b = packets["challenge"]!
        var shown = try XCTUnwrap(gate.receive(b, now: now))
        XCTAssertEqual(gate.packet(on, wearer: .second, shown: shown, now: now), packets["on"])
        XCTAssertNil(gate.receive(b))
        XCTAssertNil(gate.packet(on, wearer: .second, shown: shown))
        shown.onPacket = nil
        XCTAssertEqual(shown, TrainerLinkProtocol.live(packets["live"]!))
    }

    func testNoDowngradeAndNoRefreshingAnEarlierTap() throws {
        var old = packets["live"]!
        old[1] &= 127
        for size in [13, 15, 19] {
            let data = old.prefix(size)
            XCTAssertNil(gate.optIn(data, wearer: .second))
            let shown = try XCTUnwrap(gate.receive(data))
            XCTAssertNil(gate.packet(on, wearer: .second, shown: shown))
            XCTAssertEqual(gate.packet(.weight(on: false), wearer: .second), packets["off"])
            XCTAssertEqual(gate.packet(.pause, wearer: .second), packets["pause"])
        }
        join()
        let before = gate.receive(packets["live"]!)
        XCTAssertNotNil(gate.receive(packets["challenge"]!))
        XCTAssertNil(gate.packet(on, wearer: .second, shown: before))
    }

    func testExpiryClockJumpWrongWearerReconnectAndStop() {
        let b = packets["challenge"]!
        for delay in [Duration.seconds(2), .seconds(3), .milliseconds(-1)] {
            join()
            let shown = gate.receive(b, now: now)
            XCTAssertNil(gate.packet(on, wearer: .second, shown: shown, now: now + delay))
        }
        join()
        let shown = gate.receive(b)
        XCTAssertNil(gate.packet(on, wearer: .first, shown: shown))
        join()
        XCTAssertNil(gate.packet(on, wearer: .second, shown: shown))
        for stop in [TrainerCommand.pause, .weight(on: false), .next, .setWeight(60)] {
            join()
            let live = gate.receive(b)
            XCTAssertNotNil(gate.packet(stop, wearer: .second))
            XCTAssertNil(gate.packet(on, wearer: .second, shown: live))
        }
    }

    func testNewTurnAndReorderingAcrossSerialWrap() {
        join()
        var packet = packets["challenge"]!
        let first = gate.receive(packet)
        packet[10] &+= 1
        packet[11] = 255
        packet[12] &+= 1
        let next = gate.receive(packet)
        XCTAssertNotNil(next)
        XCTAssertNil(gate.packet(on, wearer: .second, shown: first))
        packet[11] = 0
        let latest = gate.receive(packet)
        XCTAssertNil(gate.receive(packets["challenge"]!))
        XCTAssertNotNil(gate.packet(on, wearer: .second, shown: latest))
        packet[11] = 1
        let ready = gate.receive(packet)
        var paused = packets["live"]!
        paused[1] |= 2
        paused.append(2)
        XCTAssertEqual(gate.receive(paused)?.paused, true)
        XCTAssertNil(gate.receive(packet))
        XCTAssertNil(gate.packet(on, wearer: .second, shown: ready))
    }
}
