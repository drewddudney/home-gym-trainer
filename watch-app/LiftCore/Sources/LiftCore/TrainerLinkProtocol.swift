import Foundation

/// The Bluetooth link between the watch and the trainer. The other end is `WatchPackets.java` in `trainer-app`: change
/// both or neither. `watch.json` in its tests has the bytes that both sides are held to.
///
/// watchOS can't advertise a service, so the trainer does, and the watch connects to it.
///
/// | Characteristic | Direction | Payload |
/// |---|---|---|
/// | `C0DE1002` | watch → trainer, write | heart `[1, wearer, bpm]` |
/// | `C0DE1003` | trainer → watch, read + notify | state `[2, state, people]`: 0 idle, 1 workout open, 2 workout saved |
/// | `C0DE1004` | trainer → watch, read + notify | live, 19 bytes: `[3, workout flags, music flags, people, weight (u16), least (u16), most (u16), words seq, music seq, mode, turn, watches, rest flags, rest left (u16), rest seq]`. After the watch has opted in a 20th byte counts the pictures, or an offer takes its place (TrainerOnGate) |
/// | `C0DE1005` | watch → trainer, write | command `[4, command, wearer, value (u16)]`, or an accepted offer. A refusal is an ATT error, 0x80 to 0x84 |
/// | `C0DE1006` | trainer → watch, read | words `[6, words seq, music seq] + "movement\ntitle\nartist"` in UTF-8 |
/// | `C0DE1007` | trainer → watch, notify | cue `[5, kind, left, people, seq]`: 2, 1 or 0 reps (kind 0) or seconds (kind 1) left |
/// | `C0DE1008` | watch → trainer, write | hello `[7, wearer, 0, name]`: whose watch this is. Then `[8, 1, wearer]` opts in to offers |
///
/// `wearer` is a place, 0 or 1. `people`, `turn` and `watches` have one bit for each place. Two bytes are little endian.
/// Weights are half pounds, as on the trainer's screen: for a bar the total of both arms (workout flag 64). The rest is in
/// tenths of a second.
///
/// Each watch has its own link. The weight belongs to the person whose set it is; the trainer refuses the other's wishes.
public enum TrainerLinkProtocol {
    public static let service = "C0DE1001-7269-6465-746F-676574686572"
    public static let heartIn = "C0DE1002-7269-6465-746F-676574686572"
    public static let stateOut = "C0DE1003-7269-6465-746F-676574686572"
    public static let liveOut = "C0DE1004-7269-6465-746F-676574686572"
    public static let commandIn = "C0DE1005-7269-6465-746F-676574686572"
    public static let wordsOut = "C0DE1006-7269-6465-746F-676574686572"
    public static let cueOut = "C0DE1007-7269-6465-746F-676574686572"
    public static let helloIn = "C0DE1008-7269-6465-746F-676574686572"
    /// The longest watch name the hello carries, in UTF-8 bytes.
    public static let helloNameBytes = 40

    /// The wearer's heart rate for the trainer; nil for an implausible reading.
    public static func heart(bpm: Double, wearer: Wearer) -> Data? {
        guard let slot = wearer.slot, bpm.isFinite, (30...230).contains(bpm) else { return nil }
        return Data([1, slot, UInt8(bpm.rounded())])
    }

    /// Whose watch this link is, with the watch's name cut to whole characters within `helloNameBytes`.
    public static func hello(wearer: Wearer, name: String) -> Data {
        guard let slot = wearer.slot else { return Data() }
        var bytes: [UInt8] = [7, slot, 0]
        var text = ""
        for character in name.trimmingCharacters(in: .whitespacesAndNewlines) {
            guard (text + String(character)).utf8.count <= helloNameBytes else { break }
            text.append(character)
        }
        bytes.append(contentsOf: Array(text.utf8))
        return Data(bytes)
    }

    /// The trainer's workout state, or nil for a packet this version doesn't know.
    public static func state(_ data: Data) -> TrainerLinkState? {
        let bytes = [UInt8](data)
        guard bytes.count >= 3, bytes[0] == 2, let phase = TrainerLinkState.Phase(rawValue: bytes[1]) else { return nil }
        return TrainerLinkState(phase: phase, people: Wearer.people(bytes[2]))
    }

    /// The trainer's live state, or nil for a packet this version doesn't know. The first 13 bytes are enough.
    public static func live(_ data: Data) -> TrainerLive? {
        let b = [UInt8](data)
        guard b.count >= 13, b[0] == 3 else { return nil }
        func u16(_ i: Int) -> Double { Double(Int(b[i]) | Int(b[i + 1]) << 8) / 2 }
        return TrainerLive(open: b[1] & 1 != 0, paused: b[1] & 2 != 0, setInProgress: b[1] & 4 != 0, weightOn: b[1] & 8 != 0,
                           weightChangeAllowed: b[1] & 16 != 0, weightKnown: b[1] & 32 != 0, weightIsTotal: b[1] & 64 != 0,
                           musicLoaded: b[2] & 1 != 0, musicPlaying: b[2] & 2 != 0, musicFromPhone: b[2] & 4 != 0,
                           people: Wearer.people(b[3]), weight: u16(4), minWeight: u16(6), maxWeight: u16(8),
                           wordsVersion: b[10], musicVersion: b[11], mode: TrainerLive.Mode(rawValue: b[12]) ?? .other,
                           turn: b.count > 13 && b[13] != 0 ? Wearer.people(b[13]) : nil,
                           watches: b.count > 14 ? Wearer.people(b[14]) : [],
                           rest: b.count >= 19 ? rest(flags: b[15], tenths: Int(b[16]) | Int(b[17]) << 8, sequence: b[18]) : nil)
    }

    /// The rest in a live packet (bytes 15–18): nil unless the trainer says one is counting down.
    static func rest(flags: UInt8, tenths: Int, sequence: UInt8) -> TrainerRest? {
        guard flags & 1 != 0 else { return nil }
        return TrainerRest(remaining: Double(tenths) / 10, frozen: flags & 2 != 0, sequence: sequence)
    }

    /// The movement and the track.
    public static func words(_ data: Data) -> TrainerWords? {
        let b = [UInt8](data)
        guard b.count >= 3, b[0] == 6 else { return nil }
        let text = String(decoding: b[3...], as: UTF8.self)
        let lines = text.split(separator: "\n", omittingEmptySubsequences: false).map(String.init)
        func line(_ i: Int) -> String { i < lines.count ? lines[i].trimmingCharacters(in: .whitespaces) : "" }
        return TrainerWords(wordsVersion: b[1], musicVersion: b[2], movement: line(0), title: line(1), artist: line(2))
    }

    /// A countdown cue.
    public static func cue(_ data: Data) -> TrainerCue? {
        let b = [UInt8](data)
        guard b.count >= 5, b[0] == 5, let kind = TrainerCue.Kind(rawValue: b[1]), b[2] <= 2 else { return nil }
        let people = Wearer.people(b[3])
        guard b[3] == 0 || !people.isEmpty else { return nil }
        return TrainerCue(kind: kind, left: Int(b[2]), people: people, sequence: b[4])
    }

    /// A command for the trainer from `wearer`'s watch.
    /// Weight ON has no packet here. Only TrainerOnGate can provide one, for one tap.
    public static func command(_ command: TrainerCommand, wearer: Wearer) -> Data? {
        guard let who = wearer.slot else { return nil }
        switch command {
        case .setWeight(let pounds):
            guard pounds.isFinite else { return nil }
            let halves = UInt16(max(0, min(800, (pounds * 2).rounded())))
            return Data([4, 1, who, UInt8(halves & 0xff), UInt8(halves >> 8)])
        case .weight(let on): return on ? nil : Data([4, 2, who, 0])
        case .pause: return Data([4, 3, who])
        case .resume: return Data([4, 4, who])
        case .previous: return Data([4, 5, who])
        case .next: return Data([4, 6, who])
        case .musicPlay: return Data([4, 7, who])
        case .musicPause: return Data([4, 8, who])
        case .musicPrevious: return Data([4, 9, who])
        case .musicNext: return Data([4, 10, who])
        case .energy(let kcal):
            guard kcal.isFinite else { return nil }
            let value = UInt16(max(0, min(5000, kcal.rounded())))
            return Data([4, 11, who, UInt8(value & 0xff), UInt8(value >> 8)])
        case .end: return Data([4, 12, who])
        }
    }

    /// Why the trainer refused a command, from the ATT error code it answered with.
    public static func refusal(code: Int) -> TrainerRefusal {
        switch code {
        case 0x80: return .notInWorkout
        case 0x81: return .notNow
        case 0x83: return .unknown
        case 0x84: return .partnersSet
        default: return .failed
        }
    }

    /// A reading this old is no longer the wearer's heart rate; it isn't sent.
    public static let freshFor: TimeInterval = 10

    /// Whether a reading taken at `at` still counts at `now`.
    public static func isFresh(_ at: Date?, now: Date = Date()) -> Bool {
        guard let at else { return false }
        let age = now.timeIntervalSince(at)
        return age >= -2 && age < freshFor
    }
}

/// What the trainer says it's doing.
public struct TrainerLinkState: Equatable, Sendable {
    public enum Phase: UInt8, Sendable { case idle = 0, lifting = 1, saved = 2 }
    public let phase: Phase
    /// Who's in the workout (both when partners train; empty for a guest or somebody without a place).
    public let people: Set<Wearer>
    public init(phase: Phase, people: Set<Wearer>) { self.phase = phase; self.people = people }
    /// A workout is open on the trainer with `wearer` in it.
    public func lifting(for wearer: Wearer) -> Bool { phase == .lifting && people.contains(wearer) }
}

/// What the trainer is doing right now, for the watch's controls. Weights in pounds.
public struct TrainerLive: Equatable, Sendable {
    public enum Mode: UInt8, Sendable { case none = 0, weight = 1, adjustable = 2, other = 3 }
    public var open: Bool
    public var paused: Bool
    public var setInProgress: Bool
    /// The motors hold the weight.
    public var weightOn: Bool
    /// The trainer takes a new weight now.
    public var weightChangeAllowed: Bool
    /// There is a weight (the weight and its range below mean something).
    public var weightKnown: Bool
    /// The weight is a bar's total, both arms together, as the trainer's screen shows it.
    public var weightIsTotal: Bool
    public var musicLoaded: Bool
    public var musicPlaying: Bool
    /// The trainer's music comes from a phone.
    public var musicFromPhone: Bool
    public var people: Set<Wearer>
    public var weight: Double
    public var minWeight: Double
    public var maxWeight: Double
    public var wordsVersion: UInt8
    public var musicVersion: UInt8
    public var mode: Mode
    /// nil means the trainer specified no turn. An assigned turn may name nobody this watch knows.
    private let assignedTurn: Set<Wearer>?
    public var turn: Set<Wearer> { assignedTurn ?? [] }
    /// Whose watches are linked to the trainer right now (empty: the trainer doesn't say).
    public var watches: Set<Wearer>
    /// A timed rest between sets counting down on the trainer (nil: none).
    public var rest: TrainerRest?
    // Part of the rendered button's value. A queued action cannot borrow a later notification.
    var onPacket: Data?

    public init(open: Bool = false, paused: Bool = false, setInProgress: Bool = false, weightOn: Bool = false,
                weightChangeAllowed: Bool = false, weightKnown: Bool = false, weightIsTotal: Bool = false,
                musicLoaded: Bool = false,
                musicPlaying: Bool = false, musicFromPhone: Bool = false, people: Set<Wearer> = [], weight: Double = 0,
                minWeight: Double = 0, maxWeight: Double = 0, wordsVersion: UInt8 = 0, musicVersion: UInt8 = 0,
                mode: Mode = .none, turn: Set<Wearer>? = nil, watches: Set<Wearer> = [], rest: TrainerRest? = nil) {
        self.open = open; self.paused = paused; self.setInProgress = setInProgress; self.weightOn = weightOn
        self.weightChangeAllowed = weightChangeAllowed; self.weightKnown = weightKnown; self.weightIsTotal = weightIsTotal
        self.musicLoaded = musicLoaded
        self.musicPlaying = musicPlaying; self.musicFromPhone = musicFromPhone; self.people = people; self.weight = weight
        self.minWeight = minWeight; self.maxWeight = maxWeight; self.wordsVersion = wordsVersion
        self.musicVersion = musicVersion; self.mode = mode; self.assignedTurn = turn; self.watches = watches; self.rest = rest
    }

    /// The weight is `wearer`'s to change: it's their set, or the trainer doesn't say whose it is.
    public func yourSet(_ wearer: Wearer) -> Bool { assignedTurn?.contains(wearer) ?? true }

    /// Checked again at the end of a Digital Crown adjustment.
    public func canChangeWeight(for wearer: Wearer) -> Bool {
        weightChangeAllowed && lifting(for: wearer) && yourSet(wearer)
    }

    /// `wearer` is in the open workout: the controls are theirs.
    public func lifting(for wearer: Wearer) -> Bool { open && people.contains(wearer) }

    /// The weight a step from `from` lands on, inside the trainer's range (the trainer checks it too).
    public func stepped(_ from: Double, by step: Double) -> Double {
        let next = (from + step).rounded()
        guard maxWeight > 0 else { return max(1, next) }
        return min(maxWeight, max(minWeight, next))
    }
}

/// A timed rest between sets on the trainer: the time left when the trainer sent it, whether it stands still, and its
/// sequence number (it goes up whenever the rest gets a new time: a new rest, a pause or resume). The time left, not an
/// end time, because the clocks of the trainer and the watch can be seconds apart. RestCountdown puts it on the watch's.
public struct TrainerRest: Equatable, Sendable {
    /// Seconds left (tenths) when the trainer sent the packet.
    public var remaining: TimeInterval
    /// The countdown stands still: the trainer is paused.
    public var frozen: Bool
    public var sequence: UInt8
    public init(remaining: TimeInterval, frozen: Bool = false, sequence: UInt8 = 0) {
        self.remaining = remaining; self.frozen = frozen; self.sequence = sequence
    }
}

/// The movement on the trainer and its music.
public struct TrainerWords: Equatable, Sendable {
    public var wordsVersion: UInt8
    public var musicVersion: UInt8
    public var movement: String
    public var title: String
    public var artist: String
    public init(wordsVersion: UInt8, musicVersion: UInt8, movement: String, title: String, artist: String) {
        self.wordsVersion = wordsVersion; self.musicVersion = musicVersion
        self.movement = movement; self.title = title; self.artist = artist
    }
}

/// The trainer's countdown at the end of a set: 2, 1, 0 reps or seconds left.
public struct TrainerCue: Equatable, Sendable {
    public enum Kind: UInt8, Sendable { case reps = 0, seconds = 1 }
    public var kind: Kind
    public var left: Int
    /// Whose set it is (empty: anyone in the workout).
    public var people: Set<Wearer>
    public var sequence: UInt8
    public init(kind: Kind, left: Int, people: Set<Wearer>, sequence: UInt8) {
        self.kind = kind; self.left = left; self.people = people; self.sequence = sequence
    }
    /// The cue is for `wearer`'s watch.
    public func `for`(_ wearer: Wearer) -> Bool { people.isEmpty || people.contains(wearer) }
}

/// What the watch asks the trainer.
public enum TrainerCommand: Equatable, Sendable {
    case setWeight(Double)
    case weight(on: Bool)
    case pause, resume, previous, next
    case musicPlay, musicPause, musicPrevious, musicNext
    /// The wearer's active calories so far, for the trainer's summary.
    case energy(Double)
    /// The wearer is done: the trainer ends their workout and saves their sets. A partner goes on.
    case end

    /// A workout command, which needs the wearer in the open workout (music doesn't).
    public var isWorkout: Bool {
        switch self {
        case .musicPlay, .musicPause, .musicPrevious, .musicNext: return false
        default: return true
        }
    }
}

/// Why the trainer said no.
public enum TrainerRefusal: Error, Equatable, Sendable {
    /// No workout is open on the trainer with the wearer in it.
    case notInWorkout
    /// Not right now: the weight changes only between sets.
    case notNow
    /// Partners train and it's the other one's set: their weight is theirs to change.
    case partnersSet
    case unknown, failed

    public var message: String {
        switch self {
        case .notInWorkout: return "Start the workout on the trainer first"
        case .notNow: return "Change the weight between sets"
        case .partnersSet: return "It’s your partner’s set"
        case .unknown: return "Update the trainer app for this"
        case .failed: return "The trainer didn’t take that"
        }
    }
}
