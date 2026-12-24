import XCTest
@testable import LiftCore

final class RestCountdownTests: XCTestCase {
    private let t0 = Date(timeIntervalSince1970: 1_800_000_000)

    func testTimeLeftBecomesAnEndOnTheWatchClock() {
        let rest = RestCountdown(TrainerRest(remaining: 42.5, sequence: 3), at: t0)
        XCTAssertEqual(rest.endsAt.timeIntervalSince(t0), 42.5 - RestCountdown.transit, accuracy: 0.0001)
        XCTAssertFalse(rest.frozen); XCTAssertEqual(rest.sequence, 3)
        XCTAssertEqual(rest.remaining(at: t0.addingTimeInterval(10)), 32.45, accuracy: 0.0001)
        XCTAssertEqual(rest.remaining(at: t0.addingTimeInterval(60)), 0, "never below 0")
        XCTAssertTrue(rest.showing(at: t0.addingTimeInterval(42)))
        XCTAssertFalse(rest.showing(at: t0.addingTimeInterval(42.5)), "over")
        XCTAssertEqual(RestCountdown(TrainerRest(remaining: -3), at: t0).remaining(at: t0), 0)
    }

    func testFrozenStandsStill() {
        let paused = RestCountdown(TrainerRest(remaining: 9.3, frozen: true, sequence: 4), at: t0)
        XCTAssertTrue(paused.frozen)
        XCTAssertEqual(paused.remaining(at: t0.addingTimeInterval(600)), 9.3)
        XCTAssertTrue(paused.showing(at: t0.addingTimeInterval(600)))
        XCTAssertEqual(paused.frozenSeconds, 10, "rounded up, as a countdown reads")
        XCTAssertEqual(RestCountdown(TrainerRest(remaining: 9, frozen: true), at: t0).frozenSeconds, 9)
    }

    func testHeard() {
        XCTAssertNil(RestCountdown.heard(nil, at: t0, previous: nil))
        let first = RestCountdown.heard(TrainerRest(remaining: 60, sequence: 1), at: t0, previous: nil)
        XCTAssertEqual(first, RestCountdown(TrainerRest(remaining: 60, sequence: 1), at: t0))
        // the same rest re-sent 10 s later (a weight change re-sends the live packet): within settle, the end holds
        let resent = RestCountdown.heard(TrainerRest(remaining: 49.9, sequence: 1), at: t0.addingTimeInterval(10), previous: first)
        XCTAssertEqual(resent, first)
        // the same sequence, but the timing moved more than settle: re-timed
        let moved = RestCountdown.heard(TrainerRest(remaining: 48, sequence: 1), at: t0.addingTimeInterval(10), previous: first)
        XCTAssertEqual(moved?.endsAt.timeIntervalSince(t0) ?? 0, 58 - RestCountdown.transit, accuracy: 0.0001)
        // paused: a new sequence, frozen
        let paused = RestCountdown.heard(TrainerRest(remaining: 30, frozen: true, sequence: 2), at: t0.addingTimeInterval(30), previous: first)
        XCTAssertEqual(paused?.frozenLeft, 30)
        XCTAssertEqual(RestCountdown.heard(TrainerRest(remaining: 30.1, frozen: true, sequence: 2), at: t0.addingTimeInterval(90), previous: paused),
                       paused, "re-sent while paused")
        // resumed: running again from 30 s
        let resumed = RestCountdown.heard(TrainerRest(remaining: 30, sequence: 3), at: t0.addingTimeInterval(100), previous: paused)
        XCTAssertEqual(resumed?.frozen, false)
        XCTAssertEqual(resumed?.endsAt.timeIntervalSince(t0) ?? 0, 130 - RestCountdown.transit, accuracy: 0.0001)
        // a new rest that happens to land on the old end is still the new rest
        let next = RestCountdown.heard(TrainerRest(remaining: 59.95, sequence: 9), at: t0, previous: first)
        XCTAssertEqual(next?.sequence, 9)
        // skipped or over: the packet has no rest
        XCTAssertNil(RestCountdown.heard(nil, at: t0.addingTimeInterval(20), previous: first))
    }

    func testKeptThroughAShortDrop() {
        let rest = RestCountdown(TrainerRest(remaining: 60, sequence: 1), at: t0)
        let drop = t0.addingTimeInterval(10)
        XCTAssertEqual(RestCountdown.kept(rest, droppedAt: drop, now: drop.addingTimeInterval(2)), rest)
        XCTAssertEqual(RestCountdown.kept(rest, droppedAt: drop, now: drop.addingTimeInterval(RestCountdown.keepThroughDrop)), rest)
        XCTAssertNil(RestCountdown.kept(rest, droppedAt: drop, now: drop.addingTimeInterval(RestCountdown.keepThroughDrop + 1)),
                     "the link stayed down too long")
        let late = t0.addingTimeInterval(59)
        XCTAssertNil(RestCountdown.kept(rest, droppedAt: late, now: t0.addingTimeInterval(60)), "the rest is over")
        let paused = RestCountdown(TrainerRest(remaining: 20, frozen: true), at: t0)
        XCTAssertNil(RestCountdown.kept(paused, droppedAt: drop, now: drop.addingTimeInterval(1)),
                     "a paused rest isn't kept: the trainer may have resumed or ended it")
        XCTAssertNil(RestCountdown.kept(nil, droppedAt: drop, now: drop))
    }
}
