#if DEBUG
import Foundation
import LiftCore

/// One page with made-up data, for a picture in the simulator: start the app with `-demo on`. Not in a release build.
enum Demo {
    enum Scene: String, CaseIterable { case place, home, settings, off, on, rest, partner, reconnect, controls, music, summary }
    static let scene = UserDefaults.standard.string(forKey: "demo").flatMap(Scene.init(rawValue:))

    static let summary = LiftWorkout.Summary(ended: Date(), duration: 2532, calories: 286, averageHeart: 118, highestHeart: 151,
                                             saved: true, note: nil)

    /// Packets as the trainer sends them, for the first of two people. The weights are half pounds.
    static func fill(_ trainer: TrainerLink, _ scene: Scene) {
        let open: UInt8 = 1, set: UInt8 = 4, on: UInt8 = 8, change: UInt8 = 16, known: UInt8 = 32, total: UInt8 = 64
        var flags = open | known | total | change
        var people: UInt8 = 1, turn: UInt8 = 1
        var rest: [UInt8] = [0, 0, 0, 0]
        switch scene {
        case .on: flags = open | known | total | set | on
        case .rest: rest = [1, 0x9A, 0x01, 1]               // 41 seconds
        case .partner: people = 3; turn = 2; flags = open | known | total | set | on
        default: break
        }
        let words = "Bar Bench Press\nMade-up Song\nThe Example Band"
        let live: [UInt8] = [3, flags, 3, people, 160, 0, 10, 0, 144, 1, 1, 1, 1, turn, people] + rest
        if scene == .reconnect {
            trainer.pretend(state: [2, 1, people], live: nil, words: words, status: .searching)
        } else {
            trainer.pretend(state: [2, 1, people], live: live, words: words)
        }
    }
}
#endif
