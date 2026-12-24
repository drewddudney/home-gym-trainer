import XCTest
@testable import LiftCore

/// The lift is the first place's; the second place is the partner's.
final class LiftEndTests: XCTestCase {
    private let idle = TrainerLinkState(phase: .idle, people: [])
    private let saved = TrainerLinkState(phase: .saved, people: [.first])
    private let mine = TrainerLinkState(phase: .lifting, people: [.first])
    private let theirs = TrainerLinkState(phase: .lifting, people: [.second])
    private let both = TrainerLinkState(phase: .lifting, people: [.first, .second])
    private let guest = TrainerLinkState(phase: .lifting, people: [])

    /// Started by hand before the link was ready, many reconnects during the lift, then the trainer closes the workout.
    func testALiftStartedByHandEndsWhenTheTrainerCloses() {
        var end = LiftEnd()
        XCTAssertFalse(end.sawOpen)
        var step = end.follow(mine, wearer: .first)
        XCTAssertFalse(step.over); XCTAssertTrue(step.opened)
        for _ in 0..<30 {                              // each reconnect reads the state again
            step = end.follow(mine, wearer: .first)
            XCTAssertFalse(step.over); XCTAssertFalse(step.opened)
        }
        XCTAssertTrue(end.follow(idle, wearer: .first).over)
    }

    func testSavedEndsItToo() {
        var end = LiftEnd(sawOpen: true)
        XCTAssertTrue(end.follow(saved, wearer: .first).over)
    }

    /// No workout of the wearer's is ever open, so the trainer never ends the lift, whatever else it does.
    func testALiftOffTheTrainerIsNeverEndedByIt() {
        var end = LiftEnd()
        for state in [idle, saved, theirs, guest, idle, theirs, idle] {
            XCTAssertFalse(end.follow(state, wearer: .first).over)
        }
        XCTAssertFalse(end.sawOpen)
    }

    /// Somebody else's workout alone changes nothing. Once the wearer's has been open, it means that theirs is over: the
    /// close may have come while the link was down.
    func testSomebodyElsesWorkout() {
        var end = LiftEnd()
        XCTAssertFalse(end.follow(theirs, wearer: .first).over)
        XCTAssertFalse(end.follow(mine, wearer: .first).over)
        XCTAssertTrue(end.follow(theirs, wearer: .first).over)

        var guestAfter = LiftEnd(sawOpen: true)
        XCTAssertTrue(guestAfter.follow(guest, wearer: .first).over)
    }

    func testAPartnerWorkoutCountsForBoth() {
        for wearer in Wearer.places {
            var end = LiftEnd()
            let step = end.follow(both, wearer: wearer)
            XCTAssertTrue(step.opened, "\(wearer)"); XCTAssertFalse(step.over)
            XCTAssertTrue(end.follow(idle, wearer: wearer).over, "\(wearer)")
        }
        // One person's workout says nothing about the other's lift.
        var other = LiftEnd()
        XCTAssertFalse(other.follow(mine, wearer: .second).opened)
        XCTAssertFalse(other.follow(idle, wearer: .second).over)
    }

    /// The app was started again in the middle of a lift: what it saved comes back, and the first state read decides.
    func testARelaunchKeepsWhatTheLiftSaw() {
        var seen = LiftEnd(sawOpen: true)
        XCTAssertFalse(seen.follow(mine, wearer: .first).over)
        XCTAssertTrue(seen.follow(idle, wearer: .first).over)

        var notSeen = LiftEnd(sawOpen: false)
        XCTAssertFalse(notSeen.follow(idle, wearer: .first).over)
    }

    func testEveryNoticeSaysWhatToDo() {
        for link in LinkNotice.Link.allCases {
            let notice = LinkNotice.make(link)
            XCTAssertFalse(notice.title.isEmpty || notice.detail.isEmpty)
            XCTAssertTrue(notice.canRetry || !notice.trying, "nothing is tried while Bluetooth can't be used")
        }
    }
}
