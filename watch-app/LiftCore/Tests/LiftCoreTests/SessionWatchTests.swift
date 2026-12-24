import XCTest
@testable import LiftCore

final class SessionWatchTests: XCTestCase {
    private let start = Date(timeIntervalSince1970: 1_800_000_000)

    /// Recovered as "running", but Health's clock never leaves zero.
    func testAClockThatNeverMovesIsDeadAfterTheLimit() {
        var watch = SessionWatch()
        var dead: [Int] = []
        for second in 0...30 where watch.stalled(healthElapsed: 0, running: true, now: start.addingTimeInterval(Double(second))) {
            dead.append(second)
        }
        XCTAssertEqual(dead.first, 20, "not before the limit")
        XCTAssertEqual(dead.count, 11, "and it keeps saying so")
    }

    func testALiveWorkoutIsNeverDead() {
        var watch = SessionWatch()
        for second in 0...3600 {
            XCTAssertFalse(watch.stalled(healthElapsed: Double(second), running: true, now: start.addingTimeInterval(Double(second))))
        }
    }

    /// Health's clock stops while paused, starting or saving: none of that counts, and the count starts over after.
    func testAPausedWorkoutIsNotJudged() {
        var watch = SessionWatch()
        for second in 0...10 { XCTAssertFalse(watch.stalled(healthElapsed: Double(second), running: true, now: start.addingTimeInterval(Double(second)))) }
        for second in 11...600 { XCTAssertFalse(watch.stalled(healthElapsed: 10, running: false, now: start.addingTimeInterval(Double(second)))) }
        // Resumed: the same clock value is where it starts, and it moves again.
        for second in 601...640 {
            XCTAssertFalse(watch.stalled(healthElapsed: 10 + Double(second - 601), running: true, now: start.addingTimeInterval(Double(second))))
        }
    }

    func testAClockThatStopsMidWorkoutIsDeadTwentySecondsLater() {
        var watch = SessionWatch()
        for second in 0...100 { XCTAssertFalse(watch.stalled(healthElapsed: Double(second), running: true, now: start.addingTimeInterval(Double(second)))) }
        var first: Int?
        for second in 101...140 where first == nil {
            if watch.stalled(healthElapsed: 100, running: true, now: start.addingTimeInterval(Double(second))) { first = second }
        }
        XCTAssertEqual(first, 120)
    }

    /// The app slept for a minute (no looks) and the clock is where it was: one look isn't enough, three are.
    func testOneLateLookIsNotEnough() {
        var watch = SessionWatch()
        XCTAssertFalse(watch.stalled(healthElapsed: 50, running: true, now: start))
        XCTAssertFalse(watch.stalled(healthElapsed: 50, running: true, now: start.addingTimeInterval(60)))
        XCTAssertFalse(watch.stalled(healthElapsed: 50, running: true, now: start.addingTimeInterval(61)))
        XCTAssertTrue(watch.stalled(healthElapsed: 50, running: true, now: start.addingTimeInterval(62)))
    }

    /// The app slept, but the workout was alive all along: the clock moved, so nothing is wrong.
    func testAClockThatMovedWhileTheAppSleptIsAlive() {
        var watch = SessionWatch()
        XCTAssertFalse(watch.stalled(healthElapsed: 50, running: true, now: start))
        XCTAssertFalse(watch.stalled(healthElapsed: 110, running: true, now: start.addingTimeInterval(60)))
        XCTAssertFalse(watch.stalled(healthElapsed: 111, running: true, now: start.addingTimeInterval(61)))
    }

    /// The first second or two of a workout, before Health's clock starts: far inside the limit.
    func testASlowStartIsFine() {
        var watch = SessionWatch()
        for second in 0...5 { XCTAssertFalse(watch.stalled(healthElapsed: 0, running: true, now: start.addingTimeInterval(Double(second)))) }
        for second in 6...60 { XCTAssertFalse(watch.stalled(healthElapsed: Double(second - 5), running: true, now: start.addingTimeInterval(Double(second)))) }
    }
}
