import XCTest
@testable import LiftCore

final class TrainerLinkProtocolTests: XCTestCase {
    func testHeart() {
        XCTAssertEqual(TrainerLinkProtocol.heart(bpm: 128.4, wearer: .first), Data([1, 0, 128]))
        XCTAssertEqual(TrainerLinkProtocol.heart(bpm: 96.6, wearer: .second), Data([1, 1, 97]))
        XCTAssertNil(TrainerLinkProtocol.heart(bpm: 12, wearer: .first))
        XCTAssertNil(TrainerLinkProtocol.heart(bpm: .nan, wearer: .first))
    }

    func testState() {
        XCTAssertEqual(TrainerLinkProtocol.state(Data([2, 1, 1])), TrainerLinkState(phase: .lifting, people: [.first]))
        XCTAssertEqual(TrainerLinkProtocol.state(Data([2, 1, 3])), TrainerLinkState(phase: .lifting, people: [.first, .second]))
        XCTAssertEqual(TrainerLinkProtocol.state(Data([2, 2, 2])), TrainerLinkState(phase: .saved, people: [.second]))
        XCTAssertEqual(TrainerLinkProtocol.state(Data([2, 0, 0])), TrainerLinkState(phase: .idle, people: []))
        XCTAssertEqual(TrainerLinkProtocol.state(Data([2, 1, 0xFD]))?.people, [.first])
        XCTAssertNil(TrainerLinkProtocol.state(Data([3, 1, 1])), "another packet type")
        XCTAssertNil(TrainerLinkProtocol.state(Data([2, 9, 1])), "an unknown phase")
        XCTAssertNil(TrainerLinkProtocol.state(Data([2, 1])), "too short")
        let partner = TrainerLinkState(phase: .lifting, people: [.first, .second])
        XCTAssertTrue(partner.lifting(for: .first)); XCTAssertTrue(partner.lifting(for: .second))
        XCTAssertFalse(TrainerLinkState(phase: .lifting, people: [.second]).lifting(for: .first))
        XCTAssertFalse(TrainerLinkState(phase: .idle, people: [.first]).lifting(for: .first))
    }

    func testFreshness() {
        let now = Date()
        XCTAssertTrue(TrainerLinkProtocol.isFresh(now.addingTimeInterval(-3), now: now))
        XCTAssertFalse(TrainerLinkProtocol.isFresh(now.addingTimeInterval(-11), now: now))
        XCTAssertFalse(TrainerLinkProtocol.isFresh(nil, now: now))
    }

    func testLive() {
        // open, weight on, change allowed, weight known; music loaded + playing; first place; 52 lb in 5-200; versions 3/1; weight mode
        let packet = Data([3, 1 | 8 | 16 | 32, 1 | 2, 1, 104, 0, 10, 0, 144, 1, 3, 1, 1])
        let live = TrainerLinkProtocol.live(packet)
        XCTAssertEqual(live?.open, true); XCTAssertEqual(live?.paused, false); XCTAssertEqual(live?.weightOn, true)
        XCTAssertEqual(live?.weightChangeAllowed, true); XCTAssertEqual(live?.weightKnown, true)
        XCTAssertEqual(live?.musicLoaded, true); XCTAssertEqual(live?.musicPlaying, true); XCTAssertEqual(live?.musicFromPhone, false)
        XCTAssertEqual(live?.people, [.first]); XCTAssertEqual(live?.weight, 52); XCTAssertEqual(live?.minWeight, 5)
        XCTAssertEqual(live?.maxWeight, 200); XCTAssertEqual(live?.wordsVersion, 3); XCTAssertEqual(live?.musicVersion, 1)
        XCTAssertEqual(live?.mode, .weight); XCTAssertEqual(live?.weightIsTotal, false)
        // a bar: 15 lb total in 10-200, flag 64
        let bar = TrainerLinkProtocol.live(Data([3, 1 | 16 | 32 | 64, 0, 1, 30, 0, 20, 0, 144, 1, 0, 0, 1]))
        XCTAssertEqual(bar?.weightIsTotal, true); XCTAssertEqual(bar?.weight, 15); XCTAssertEqual(bar?.minWeight, 10)
        XCTAssertEqual(bar.map { $0.stepped(15, by: 1) }, 16, "a bar's total moves 1 lb a step, as on the trainer")
        XCTAssertEqual(live?.lifting(for: .first), true); XCTAssertEqual(live?.lifting(for: .second), false)
        XCTAssertEqual(TrainerLinkProtocol.live(Data([3, 2, 0, 3, 5, 0, 2, 0, 0, 2, 0, 0, 9]))?.mode, .other, "unknown mode")
        XCTAssertEqual(TrainerLinkProtocol.live(Data([3, 2, 0, 3, 5, 0, 2, 0, 0, 2, 0, 0, 2]))?.weight, 2.5, "half pounds")
        XCTAssertNil(TrainerLinkProtocol.live(Data([2, 1, 1])), "the state packet")
        XCTAssertNil(TrainerLinkProtocol.live(packet.prefix(12)), "too short")
        let range = TrainerLive(weightKnown: true, weight: 52, minWeight: 5, maxWeight: 200)
        XCTAssertEqual(range.stepped(52, by: 1), 53); XCTAssertEqual(range.stepped(5, by: -1), 5); XCTAssertEqual(range.stepped(200, by: 1), 200)
        XCTAssertEqual(range.stepped(52.5, by: 1), 54, "whole pounds")
    }

    /// Two watches at once: the hello, whose set it is and whose watches are linked (bytes 13 and 14).
    func testPartnerWatches() {
        XCTAssertEqual([UInt8](TrainerLinkProtocol.hello(wearer: .second, name: "Sam’s Apple Watch")),
                       [7, 1, 0] + Array("Sam’s Apple Watch".utf8))
        XCTAssertEqual([UInt8](TrainerLinkProtocol.hello(wearer: .first, name: "  Alex  ")), [7, 0, 0] + Array("Alex".utf8))
        let long = TrainerLinkProtocol.hello(wearer: .first, name: String(repeating: "é", count: 30))   // 2 bytes each
        XCTAssertEqual(long.count, 3 + 40, "cut to whole characters within 40 bytes")
        XCTAssertNotNil(String(data: long.dropFirst(3), encoding: .utf8))

        // the second place's set in a partner workout, both watches linked
        let partner = TrainerLinkProtocol.live(Data([3, 1 | 16 | 32, 0, 3, 40, 0, 10, 0, 144, 1, 0, 0, 1, 2, 3]))
        XCTAssertEqual(partner?.people, [.first, .second]); XCTAssertEqual(partner?.turn, [.second])
        XCTAssertEqual(partner?.watches, [.first, .second])
        XCTAssertEqual(partner?.yourSet(.second), true); XCTAssertEqual(partner?.yourSet(.first), false)
        // 13 bytes say neither: the weight is anyone's in the workout
        let old = TrainerLinkProtocol.live(Data([3, 1, 0, 3, 40, 0, 10, 0, 144, 1, 0, 0, 1]))
        XCTAssertEqual(old?.turn, []); XCTAssertEqual(old?.watches, []); XCTAssertEqual(old?.yourSet(.first), true)
        XCTAssertEqual(TrainerLinkProtocol.refusal(code: 0x84), .partnersSet)
        XCTAssertEqual(TrainerLinkProtocol.refusal(code: 0x85), .failed)
    }

    /// A turn of somebody this watch knows no place for is still not the wearer's.
    func testAnUnknownTurnStaysReserved() throws {
        let party: [UInt8] = [3, 1 | 16 | 32, 0, 3, 40, 0, 10, 0, 144, 1, 0, 0, 1]
        let hidden = try XCTUnwrap(TrainerLinkProtocol.live(Data(party + [4, 3])))
        XCTAssertTrue(hidden.lifting(for: .first))
        XCTAssertTrue(hidden.turn.isEmpty)
        XCTAssertFalse(hidden.yourSet(.first))
        XCTAssertFalse(hidden.canChangeWeight(for: .first))
        XCTAssertNil(TrainerLinkProtocol.cue(Data([5, 0, 2, 4, 7])))
        XCTAssertEqual(TrainerLinkProtocol.cue(Data([5, 0, 2, 0, 7]))?.for(.first), true)
        XCTAssertEqual(TrainerLinkProtocol.live(Data(party + [0, 3]))?.yourSet(.first), true)
        XCTAssertEqual(TrainerLinkProtocol.live(Data(party + [1, 3]))?.canChangeWeight(for: .first), true)
    }

    /// Without a place the watch has nothing to say, not even "weight off" in somebody's name.
    func testNothingIsSentWithoutAPlace() {
        XCTAssertNil(TrainerLinkProtocol.heart(bpm: 120, wearer: .unassigned))
        XCTAssertTrue(TrainerLinkProtocol.hello(wearer: .unassigned, name: "Watch").isEmpty)
        for command in [TrainerCommand.setWeight(20), .weight(on: false), .weight(on: true), .pause, .next, .musicPlay, .end] {
            XCTAssertNil(TrainerLinkProtocol.command(command, wearer: .unassigned))
        }
    }

    /// The rest countdown (bytes 15–18): flags, tenths left (u16 LE), sequence. Shorter packets have none.
    func testRest() {
        let base: [UInt8] = [3, 1 | 16 | 32, 0, 1, 40, 0, 10, 0, 144, 1, 0, 0, 1, 0, 1]
        // counting down, 42.5 s left (425 = 0x01A9), sequence 7
        let resting = TrainerLinkProtocol.live(Data(base + [1, 0xA9, 0x01, 7]))
        XCTAssertEqual(resting?.rest, TrainerRest(remaining: 42.5, frozen: false, sequence: 7))
        // everything before byte 15 reads as it did from a 15-byte packet
        var withoutRest = resting; withoutRest?.rest = nil
        XCTAssertEqual(withoutRest, TrainerLinkProtocol.live(Data(base)))
        // frozen: the trainer is paused mid-rest
        XCTAssertEqual(TrainerLinkProtocol.live(Data(base + [1 | 2, 90, 0, 8]))?.rest, TrainerRest(remaining: 9, frozen: true, sequence: 8))
        // a long rest: up to about 1 h 49 min fits (u16 tenths; 0xFFF0 = 65520)
        XCTAssertEqual(TrainerLinkProtocol.live(Data(base + [1, 0xF0, 0xFF, 1]))?.rest?.remaining, 6552)
        // no rest: flags 0 (between sets without a timed rest, or mid-set); "frozen" alone means nothing
        XCTAssertNil(TrainerLinkProtocol.live(Data(base + [0, 50, 0, 3]))?.rest)
        XCTAssertNil(TrainerLinkProtocol.live(Data(base + [2, 50, 0, 3]))?.rest)
        // 15 and 13 bytes, and a cut-off rest
        XCTAssertNil(TrainerLinkProtocol.live(Data(base))?.rest)
        XCTAssertNil(TrainerLinkProtocol.live(Data(base.prefix(13)))?.rest)
        XCTAssertNil(TrainerLinkProtocol.live(Data(base + [1, 50, 0]))?.rest, "18 bytes: no sequence, no rest")
        XCTAssertNotNil(TrainerLinkProtocol.live(Data(base + [1, 50, 0])), "the rest of the packet still reads")
        // bytes after the rest are ignored
        XCTAssertEqual(TrainerLinkProtocol.live(Data(base + [1, 50, 0, 3, 99]))?.rest?.remaining, 5)
    }

    func testWordsAndCues() {
        var words = Data([6, 3, 1]); words.append(Data("Bench Press\nA Song\nSomebody".utf8))
        XCTAssertEqual(TrainerLinkProtocol.words(words), TrainerWords(wordsVersion: 3, musicVersion: 1, movement: "Bench Press", title: "A Song", artist: "Somebody"))
        XCTAssertEqual(TrainerLinkProtocol.words(Data([6, 0, 0]))?.movement, "")
        XCTAssertEqual(TrainerLinkProtocol.words(Data([6, 1, 0]) + Data("Row".utf8))?.title, "")
        XCTAssertNil(TrainerLinkProtocol.words(Data([3, 0, 0])))
        let cue = TrainerLinkProtocol.cue(Data([5, 0, 2, 1, 7]))
        XCTAssertEqual(cue, TrainerCue(kind: .reps, left: 2, people: [.first], sequence: 7))
        XCTAssertEqual(cue?.for(.first), true); XCTAssertEqual(cue?.for(.second), false)
        XCTAssertEqual(TrainerLinkProtocol.cue(Data([5, 1, 0, 0, 8]))?.for(.second), true, "nobody named: anyone in the workout")
        XCTAssertNil(TrainerLinkProtocol.cue(Data([5, 2, 1, 0, 8])), "unknown kind")
        XCTAssertNil(TrainerLinkProtocol.cue(Data([5, 0, 3, 0, 8])), "only the last three")
    }

    func testCommands() {
        XCTAssertEqual(TrainerLinkProtocol.command(.setWeight(53), wearer: .first), Data([4, 1, 0, 106, 0]))
        XCTAssertEqual(TrainerLinkProtocol.command(.setWeight(150.5), wearer: .second), Data([4, 1, 1, 45, 1]))
        XCTAssertEqual(TrainerLinkProtocol.command(.setWeight(-3), wearer: .first), Data([4, 1, 0, 0, 0]))
        XCTAssertNil(TrainerLinkProtocol.command(.weight(on: true), wearer: .first))
        XCTAssertEqual(TrainerLinkProtocol.command(.weight(on: false), wearer: .second), Data([4, 2, 1, 0]))
        XCTAssertEqual(TrainerLinkProtocol.command(.pause, wearer: .first), Data([4, 3, 0]))
        XCTAssertEqual(TrainerLinkProtocol.command(.resume, wearer: .first), Data([4, 4, 0]))
        XCTAssertEqual(TrainerLinkProtocol.command(.previous, wearer: .first), Data([4, 5, 0]))
        XCTAssertEqual(TrainerLinkProtocol.command(.next, wearer: .first), Data([4, 6, 0]))
        XCTAssertEqual(TrainerLinkProtocol.command(.musicPlay, wearer: .first), Data([4, 7, 0]))
        XCTAssertEqual(TrainerLinkProtocol.command(.musicNext, wearer: .second), Data([4, 10, 1]))
        XCTAssertEqual(TrainerLinkProtocol.command(.energy(312.6), wearer: .first), Data([4, 11, 0, 57, 1]))
        XCTAssertEqual(TrainerLinkProtocol.command(.energy(-1), wearer: .second), Data([4, 11, 1, 0, 0]))
        XCTAssertEqual(TrainerLinkProtocol.command(.end, wearer: .first), Data([4, 12, 0]))
        XCTAssertEqual(TrainerLinkProtocol.command(.end, wearer: .second), Data([4, 12, 1]))
        XCTAssertTrue(TrainerCommand.end.isWorkout)
        XCTAssertEqual(TrainerLinkProtocol.refusal(code: 0x83), .unknown)
        XCTAssertTrue(TrainerCommand.energy(5).isWorkout)
        XCTAssertTrue(TrainerCommand.next.isWorkout); XCTAssertFalse(TrainerCommand.musicPause.isWorkout)
        XCTAssertEqual(TrainerLinkProtocol.refusal(code: 0x80), .notInWorkout)
        XCTAssertEqual(TrainerLinkProtocol.refusal(code: 0x81), .notNow)
        XCTAssertEqual(TrainerLinkProtocol.refusal(code: 14), .failed)
    }
}
