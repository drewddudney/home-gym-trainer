import Combine
import Foundation
import LiftCore
import WatchKit

/// The wearer's wishes on their way to the trainer: weight up and down (buttons and the Digital Crown), weight on and off,
/// pause and resume, back and skip, and the music.
///
/// A new weight is held as a target while you tap or turn, then sent once, 0.4 s after the last change. The target shows
/// until the trainer's weight reaches it. The trainer changes it only between sets and inside its range; a refusal says why
/// for a few seconds. When partners train, the weight belongs to the one whose set it is. Weight off, pause, resume
/// and music are anyone's in the workout.
final class TrainerControls: ObservableObject {
    /// The weight being asked for, before the trainer shows it.
    @Published private(set) var target: Double?
    /// The command waiting for the trainer's answer (or for the live state to follow it).
    @Published private(set) var busy: TrainerCommand?
    /// Why the last command didn't happen, for a few seconds.
    @Published private(set) var note: String?

    let link: TrainerLink
    private let wearer: () -> Wearer
    private var sendWork: DispatchWorkItem?
    private var settleWork: DispatchWorkItem?
    private var noteWork: DispatchWorkItem?
    private var subscriptions: Set<AnyCancellable> = []

    init(link: TrainerLink, wearer: @escaping () -> Wearer) {
        self.link = link
        self.wearer = wearer
        link.$live.receive(on: DispatchQueue.main).sink { [weak self] live in self?.follow(live) }.store(in: &subscriptions)
    }

    var live: TrainerLive? { link.live }
    /// The weight to show: the one asked for, else the trainer's.
    var shownWeight: Double? { target ?? (live?.weightKnown == true ? live?.weight : nil) }
    /// The controls are this wearer's: a workout open on the trainer with them in it.
    var lifting: Bool { link.takesControls && live?.lifting(for: wearer()) == true }

    // MARK: Weight

    /// One step up or down (the buttons).
    func step(_ by: Double) {
        guard let live, lifting, let from = shownWeight else { refuse(.notInWorkout); return }
        guard live.weightChangeAllowed else { refuse(.notNow); return }
        guard live.yourSet(wearer()) else { refuse(.partnersSet); return }
        let next = live.stepped(from, by: by)
        guard next != from else { WKInterfaceDevice.current().play(.failure); return }
        ask(next)
        WKInterfaceDevice.current().play(.click)
    }

    /// The Digital Crown landed on `pounds`. False when the weight can't change now (the crown should go back).
    @discardableResult
    func turn(to pounds: Double) -> Bool {
        guard let live, lifting else {
            if note == nil { refuse(.notInWorkout) }
            return false
        }
        guard live.weightChangeAllowed else {
            if note == nil { refuse(.notNow) }   // once, not a buzz for every detent
            return false
        }
        guard live.yourSet(wearer()) else {
            if note == nil { refuse(.partnersSet) }
            return false
        }
        let next = live.stepped(pounds, by: 0)
        if next != shownWeight { ask(next) }
        return true
    }

    private func ask(_ pounds: Double) {
        target = pounds
        settleWork?.cancel()
        sendWork?.cancel()
        let owner = wearer()
        let work = DispatchWorkItem { [weak self] in self?.sendTarget(for: owner) }
        sendWork = work
        DispatchQueue.main.asyncAfter(deadline: .now() + 0.4, execute: work)
    }

    private func sendTarget(for owner: Wearer) {
        guard let pounds = target else { return }
        // A partner can take over during the debounce interval.
        let current = wearer()
        guard current == owner, current.slot == owner.slot, let live,
              link.takesControls, live.canChangeWeight(for: owner) else {
            cancelTarget()
            return
        }
        busy = .setWeight(pounds)
        link.send(.setWeight(pounds), wearer: owner) { [weak self] result in
            guard let self else { return }
            if self.busy == .setWeight(pounds) { self.busy = nil }
            switch result {
            case .success:
                // Keep showing the target until the live weight gets there (or 3 s: the trainer rounded it).
                let settle = DispatchWorkItem { [weak self] in if self?.target == pounds { self?.target = nil } }
                self.settleWork = settle
                DispatchQueue.main.asyncAfter(deadline: .now() + 3, execute: settle)
            case .failure(let refusal):
                if self.target == pounds { self.target = nil }
                self.refuse(refusal)
            }
        }
    }

    /// Weight on or off, the other way from now.
    func toggleWeight(shown: TrainerLive) {
        // A tap intended as OFF must remain OFF even if the live value just changed.
        if shown.weightOn || live?.weightOn == true || busy == .weight(on: true) {
            send(.weight(on: false)); return
        }
        let on = TrainerCommand.weight(on: true)
        guard lifting, target == nil, shown.yourSet(wearer()) else { refuse(.notNow, to: on); return }
        noteWork?.cancel(); note = nil
        send(on, shown: shown)
    }

    // MARK: Workout and music

    func pauseOrResume(paused: Bool) {
        send(paused ? .resume : .pause)
    }
    func previous() { send(.previous) }
    func next() { send(.next) }

    func music(_ command: TrainerCommand) {
        guard link.takesControls else { refuse(.failed); return }
        send(command)
    }

    private func send(_ command: TrainerCommand, shown: TrainerLive? = nil) {
        guard link.takesControls else { refuse(.failed); return }
        if command.isWorkout, !lifting, command != .weight(on: false), command != .pause {
            refuse(.notInWorkout, to: command); return
        }
        busy = command
        WKInterfaceDevice.current().play(.click)
        link.send(command, wearer: wearer(), shown: shown) { [weak self] result in
            guard let self else { return }
            // A deliberate stop supersedes an outstanding ON. Don't prompt another press.
            if command == .weight(on: true), self.busy == .weight(on: false) || self.busy == .pause { return }
            if self.busy == command { self.busy = nil }
            if case .failure(let refusal) = result { self.refuse(refusal, to: command) }
        }
    }

    // MARK: Following the trainer

    private func cancelTarget() {
        sendWork?.cancel()
        settleWork?.cancel()
        target = nil
    }

    private func follow(_ live: TrainerLive?) {
        guard let target else { return }
        guard let live, live.canChangeWeight(for: wearer()) else { cancelTarget(); return }
        if abs(live.weight - target) < 0.26 { cancelTarget() }
    }

    private func refuse(_ refusal: TrainerRefusal, to command: TrainerCommand? = nil) {
        WKInterfaceDevice.current().play(.failure)
        if command == .weight(on: true) {
            note = "Try again"
        } else {
            note = refusal.message
        }
        noteWork?.cancel()
        let work = DispatchWorkItem { [weak self] in self?.note = nil }
        noteWork = work
        DispatchQueue.main.asyncAfter(deadline: .now() + 3, execute: work)
    }
}
