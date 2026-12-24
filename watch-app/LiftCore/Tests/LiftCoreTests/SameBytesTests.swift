import XCTest
@testable import LiftCore

/// Both ends of the link against the same bytes: what the trainer app sends is read as it was meant, and what the watch
/// sends is what the trainer app expects.
final class SameBytesTests: XCTestCase {
    private var shared: Shared!
    override func setUpWithError() throws { shared = try Shared.read() }

    func testTheServiceAndItsCharacteristics() {
        XCTAssertEqual(shared.service.uppercased(), TrainerLinkProtocol.service)
        let read = 2, write = 8, notify = 16
        let needed = [TrainerLinkProtocol.heartIn: write, TrainerLinkProtocol.stateOut: read | notify, TrainerLinkProtocol.liveOut: read | notify,
                      TrainerLinkProtocol.commandIn: write, TrainerLinkProtocol.wordsOut: read, TrainerLinkProtocol.cueOut: notify,
                      TrainerLinkProtocol.helloIn: write]
        XCTAssertEqual(Set(shared.characteristics.map { $0.id.uppercased() }), Set(needed.keys))
        for c in shared.characteristics {
            XCTAssertEqual(c.properties & needed[c.id.uppercased()]!, needed[c.id.uppercased()]!, c.id)
        }
    }

    func testEveryPictureIsReadAsItWasMeant() throws {
        var pictures = 0, rests = 0
        for (number, step) in shared.steps.enumerated() {
            guard let v = step.shown else { continue }
            let at = "step \(number)"
            let state = try XCTUnwrap(TrainerLinkProtocol.state(Shared.bytes(step.state!)), at)
            XCTAssertEqual(state, TrainerLinkState(phase: v.open ? .lifting : .idle, people: people(v.people)), at)

            let live = try XCTUnwrap(TrainerLinkProtocol.live(Shared.bytes(step.live!)), at)
            XCTAssertEqual(live.open, v.open, at)
            XCTAssertEqual(live.paused, v.open && v.paused, at)
            XCTAssertEqual(live.setInProgress, v.lifting, at)
            XCTAssertEqual(live.weightOn, v.on, at)
            XCTAssertEqual(live.weightChangeAllowed, v.mayChange, at)
            XCTAssertEqual(live.weightKnown, v.known, at)
            XCTAssertEqual(live.weightIsTotal, v.known && v.bar, at)
            XCTAssertEqual(live.musicLoaded, v.loaded || v.playing, at)
            XCTAssertEqual(live.musicPlaying, v.playing, at)
            XCTAssertEqual(live.musicFromPhone, v.phone, at)
            XCTAssertEqual(live.people, people(v.people), at)
            XCTAssertEqual(live.watches, people(v.watches), at)
            XCTAssertEqual(live.mode, v.mode == 1 ? .weight : .none, at)
            XCTAssertEqual(live.turn, v.open ? people(v.turn) : [], at)
            for wearer in Wearer.places {
                XCTAssertEqual(live.yourSet(wearer), !v.open || v.turn == 0 || people(v.turn).contains(wearer), at)
            }
            XCTAssertEqual(live.weight, half(v.known ? v.weight : 0), at)
            XCTAssertEqual(live.minWeight, half(v.known ? v.low : 0), at)
            XCTAssertEqual(live.maxWeight, half(v.known ? v.high : 0), at)

            XCTAssertEqual(live.rest != nil, v.open && v.rest != 0, at)
            if let rest = live.rest {
                XCTAssertEqual(rest.frozen, v.frozen, at)
                let later = try XCTUnwrap(TrainerLinkProtocol.live(Shared.bytes(step.live2!))?.rest, at)
                let passed = v.frozen ? 0 : min(rest.remaining, (step.t2! - step.t!) / 1000)
                XCTAssertEqual(later.remaining, rest.remaining - passed, accuracy: 0.11, at)
                rests += 1
            }

            let words = try XCTUnwrap(TrainerLinkProtocol.words(Shared.bytes(step.text!)), at)
            XCTAssertEqual(words.wordsVersion, live.wordsVersion, at)
            XCTAssertEqual(words.musicVersion, live.musicVersion, at)
            check(words.movement, is: v.open ? v.move : "", at)
            check(words.title, is: v.title, at)
            check(words.artist, is: v.artist, at)
            pictures += 1
        }
        XCTAssertGreaterThanOrEqual(pictures, 200)
        XCTAssertGreaterThanOrEqual(rests, 20)
    }

    /// The time left in a new rest is the trainer's, to a tenth.
    func testARestBeginsWithTheTimeTheTrainerHas() throws {
        var checked = 0, before: Shared.Picture?
        for step in shared.steps {
            guard let v = step.shown else { continue }
            defer { before = v }
            guard v.open, v.rest != 0, before?.open != true || before?.rest != v.rest else { continue }
            let rest = try XCTUnwrap(TrainerLinkProtocol.live(Shared.bytes(step.live!))?.rest)
            XCTAssertEqual(rest.remaining, v.restLeft / 1000, accuracy: 0.051)
            checked += 1
        }
        XCTAssertGreaterThanOrEqual(checked, 5)
    }

    func testEveryCue() throws {
        var cues = 0
        for step in shared.steps {
            guard let cue = step.cue else { continue }
            let told = try XCTUnwrap(step.told.first)
            XCTAssertEqual(told.digit, 7)
            let heard = try XCTUnwrap(TrainerLinkProtocol.cue(Shared.bytes(told.bytes)))
            XCTAssertEqual(heard.kind, cue[0] == 1 ? .seconds : .reps)
            XCTAssertEqual(heard.left, cue[1])
            XCTAssertEqual(heard.people, people(cue[2]))
            cues += 1
            XCTAssertEqual(Int(heard.sequence), cues & 255)
        }
        XCTAssertGreaterThanOrEqual(cues, 30)
    }

    func testEverythingTheWatchSends() throws {
        var commands = Set<Int>()
        for sent in shared.sends {
            let bytes = try Shared.bytes(sent.bytes)
            if let c = sent.command {
                let command = try XCTUnwrap(self.command(c[0], c[2]))
                XCTAssertEqual(TrainerLinkProtocol.command(command, wearer: Wearer.places[c[1]]), bytes, "\(command)")
                commands.insert(c[0])
            } else if let h = sent.heart {
                XCTAssertEqual(TrainerLinkProtocol.heart(bpm: Double(h[1]), wearer: Wearer.places[h[0]]), bytes)
            } else if let h = sent.hello {
                XCTAssertEqual(TrainerLinkProtocol.hello(wearer: Wearer.places[h.wearer], name: h.name), bytes, h.name)
            } else { XCTFail("unknown entry") }
        }
        XCTAssertEqual(commands, Set(1...12))
    }

    func testEveryRefusal() {
        let meant: [String: TrainerRefusal] = ["notInWorkout": .notInWorkout, "notNow": .notNow, "failed": .failed, "unknown": .unknown,
                                               "partnersSet": .partnersSet]
        XCTAssertEqual(Set(shared.refusals.keys), Set(meant.keys))
        for (name, code) in shared.refusals { XCTAssertEqual(TrainerLinkProtocol.refusal(code: code), meant[name], name) }
    }

    private func people(_ bits: Int) -> Set<Wearer> {
        Set(Wearer.places.enumerated().filter { bits >> $0.offset & 1 != 0 }.map(\.element))
    }
    private func half(_ pounds: Double) -> Double { (pounds * 2 + 0.5).rounded(.down) / 2 }
    /// The trainer sends at most 60 UTF-16 units, without line breaks.
    private func check(_ heard: String, is said: String, _ at: String) {
        let flat = said.replacingOccurrences(of: "\n", with: " ").trimmingCharacters(in: .whitespaces)
        if flat.utf16.count <= 60 { XCTAssertEqual(heard, flat, at) }
        else { XCTAssertTrue(heard.utf16.count >= 58 && flat.hasPrefix(heard.dropLast()), at) }
    }
    private func command(_ what: Int, _ value: Int) -> TrainerCommand? {
        switch what {
        case 1: return .setWeight(Double(value) / 2)
        case 2: return value == 0 ? .weight(on: false) : nil
        case 3: return .pause
        case 4: return .resume
        case 5: return .previous
        case 6: return .next
        case 7: return .musicPlay
        case 8: return .musicPause
        case 9: return .musicPrevious
        case 10: return .musicNext
        case 11: return .energy(Double(value))
        case 12: return .end
        default: return nil
        }
    }
}
