import XCTest
@testable import LiftCore

final class LinkRescueTests: XCTestCase {
    private let start = Date(timeIntervalSince1970: 1_800_000_000)
    private func at(_ second: Double) -> Date { start.addingTimeInterval(second) }

    /// Feeds one look a second and returns when each step was taken.
    private func run(seconds: Int, linked: (Int) -> Bool = { _ in false }, able: (Int) -> Bool = { _ in true }) -> [(Int, LinkRescue.Step)] {
        var rescue = LinkRescue()
        var steps: [(Int, LinkRescue.Step)] = []
        for second in 0...seconds {
            if let step = rescue.step(linked: linked(second), able: able(second), now: at(Double(second))) { steps.append((second, step)) }
        }
        return steps
    }

    /// Down for an hour: restart, rebuild, then rebuilds that space out.
    func testTheLadder() {
        let steps = run(seconds: 3600)
        XCTAssertEqual(steps.prefix(6).map(\.0), [20, 45, 105, 225, 465, 765])
        XCTAssertEqual(steps.first?.1, .restartSearch)
        XCTAssertTrue(steps.dropFirst().allSatisfy { $0.1 == .rebuildBluetooth })
        // Every 5 minutes at the slowest: about a dozen more in the rest of the hour, not hundreds.
        XCTAssertEqual(steps.count, 15)
        for (earlier, later) in zip(steps.dropFirst(5), steps.dropFirst(6)) { XCTAssertEqual(later.0 - earlier.0, 300) }
    }

    /// Back within 15 s: nothing is done.
    func testAnOrdinaryReconnectIsLeftAlone() {
        XCTAssertTrue(run(seconds: 600, linked: { $0 % 60 >= 15 }).isEmpty)
    }

    /// The link coming back starts the ladder over: the next outage gets the restart first, 20 s in.
    func testComingBackStartsOver() {
        let steps = run(seconds: 400, linked: { (100..<200).contains($0) })
        XCTAssertEqual(steps.map(\.0), [20, 45, 220, 245, 305])
        XCTAssertEqual(steps.map(\.1), [.restartSearch, .rebuildBluetooth, .restartSearch, .rebuildBluetooth, .rebuildBluetooth])
    }

    /// Bluetooth off or not allowed: nothing to do, and the clock starts when it can.
    func testNothingWhileBluetoothCannotBeUsed() {
        XCTAssertTrue(run(seconds: 600, able: { _ in false }).isEmpty)
        let steps = run(seconds: 200, able: { $0 >= 100 })
        XCTAssertEqual(steps.map(\.0), [120, 145])
    }

    func testDownTime() {
        var rescue = LinkRescue()
        XCTAssertEqual(rescue.down(at: at(0)), 0)
        _ = rescue.step(linked: false, able: true, now: at(0))
        XCTAssertEqual(rescue.down(at: at(12)), 12)
        _ = rescue.step(linked: true, able: true, now: at(13))
        XCTAssertEqual(rescue.down(at: at(20)), 0)
    }
}

final class TrainerSearchTests: XCTestCase {
    func testFastestAdvertiserCannotStarveTheSpare() {
        let first = UUID(), second = UUID(), recovery = UUID()
        var search = TrainerSearch()
        XCTAssertEqual(search.priority(first), 0)
        XCTAssertEqual(search.connectWait(first), 4)
        search.missed(first)
        XCTAssertGreaterThan(search.priority(first), 0)
        XCTAssertEqual(search.priority(second), 0)
        search.missed(second)
        // The first address arrives first on every scan for a whole outage.
        for i in 0..<145 {
            let chosen = [first, second].min { search.priority($0) < search.priority($1) }!
            XCTAssertEqual(chosen, i.isMultiple(of: 2) ? first : second)
            search.missed(chosen)
        }
        XCTAssertEqual(search.priority(recovery), 0)
    }

    func testBriefConnectionsDoNotMakeFailingAddressesFresh() {
        let first = UUID(), second = UUID(), spare = UUID()
        var search = TrainerSearch()
        search.missed(first)
        search.missed(second, connectedFor: 1)
        search.missed(first, connectedFor: 4)
        XCTAssertEqual(search.priority(spare), 0)
        XCTAssertGreaterThan(search.priority(second), 0)
        XCTAssertLessThan(search.priority(second), search.priority(first))
        search.missed(spare, connectedFor: 10)
        XCTAssertEqual(search.priority(first), 0)
        XCTAssertEqual(search.priority(second), 0)
        XCTAssertGreaterThan(search.priority(spare), 0)
    }

    func testOnlyOneAddressGetsLongerAttempts() {
        let only = UUID()
        var search = TrainerSearch()
        for _ in 0..<20 {
            search.missed(only)
            XCTAssertEqual(search.priority(only), 1)
            XCTAssertGreaterThan(search.connectWait(only), 4)
            XCTAssertLessThan(TrainerSearch.alternativeWait + search.connectWait(only), LinkRescue.restartAfter)
        }
    }
}
