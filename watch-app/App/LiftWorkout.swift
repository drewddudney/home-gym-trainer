import Combine
import Foundation
import HealthKit
import LiftCore
import WatchKit

/// The workout on the watch. It begins, pauses and ends with the trainer's, or is started by hand. While it runs it measures
/// heart rate and calories, sends both to the trainer, and saves a strength workout to Apple Health at the end.
///
/// If the wearer doesn't allow Health, the pages still control the trainer, but nothing is measured or saved: watchOS gives
/// the heart rate only to a workout. Then `session` stays nil and the workout runs on the watch's own clock.
final class LiftWorkout: NSObject, ObservableObject, HKWorkoutSessionDelegate, HKLiveWorkoutBuilderDelegate {
    enum Phase { case idle, recovering, starting, running, paused, saving }

    /// A workout that has just ended.
    struct Summary: Equatable {
        /// How long the watch shows it when nobody taps Done.
        static let shownFor: TimeInterval = 15 * 60
        var ended: Date
        var duration: TimeInterval
        var calories, averageHeart, highestHeart: Double?
        var saved: Bool
        /// Something the wearer still needs to know or do.
        var note: String?
    }

    /// What is needed to take a workout back after the app was stopped in the middle of it.
    private struct Checkpoint: Codable {
        var started: Date
        var sawOpen: Bool
    }

    static let shared = LiftWorkout()

    /// Whose watch this is: one of the trainer's two places.
    @Published private(set) var wearer = UserDefaults.standard.string(forKey: "wearer").flatMap(Wearer.init(rawValue:)) ?? .unassigned
    @Published private(set) var phase = Phase.idle { didSet { if phase != oldValue { settle() } } }
    @Published private(set) var elapsed: TimeInterval = 0
    @Published private(set) var heartRate: Double?
    @Published private(set) var calories: Double?
    @Published private(set) var summary: Summary?
    /// Why something didn't happen, for a few seconds on the first page.
    @Published private(set) var notice: String?
    /// A tap for each of a set's last three reps or seconds.
    @Published var countdownTaps = UserDefaults.standard.object(forKey: "countdownTaps") as? Bool ?? true {
        didSet { UserDefaults.standard.set(countdownTaps, forKey: "countdownTaps") }
    }
    let trainer = TrainerLink()
    lazy var controls = TrainerControls(link: trainer, wearer: { [weak self] in self?.wearer ?? .unassigned })
    var active: Bool { phase != .idle }
    /// Health takes this workout. False: only the controls.
    var recording: Bool { session != nil }

    private let health = HKHealthStore()
    private let heartType = HKQuantityType(.heartRate)
    private let energyType = HKQuantityType(.activeEnergyBurned)
    private var session: HKWorkoutSession?
    private var builder: HKLiveWorkoutBuilder?
    private var collecting = false
    private var finishing = false
    private var askingHealth = false
    private var started = Date()
    private var clock = LiftClock()
    private var heartDate: Date?
    private var heartSent = Date.distantPast
    private var energySent = Date.distantPast
    private var trainerPaused = false
    /// Whether the trainer being done with the wearer's workout ends this lift.
    private var end = LiftEnd()
    /// This start came from the trainer. Its workout may be over by the time the question about Health is answered.
    private var startedByTrainer = false
    /// Spots a workout that says it's running while Health's clock for it stands still.
    private var sessionWatch = SessionWatch()
    /// Workouts let go as dead since the app was opened. After three it stops starting new ones by itself.
    private var deadSessions = 0
    /// The wearer ended this lift here while the trainer still has it open: that workout doesn't start another (for an hour
    /// at most, in case the watch never hears the trainer close it).
    private var dismissed: Date?
    private var dismissedLately: Bool { dismissed.map { Date().timeIntervalSince($0) <= 3600 } ?? false }
    /// The trainer was asked to end this lift, and whether the watch then saves its own workout; nil: it wasn't asked.
    private var endingOnTrainer: Bool?
    /// Goes into the summary.
    private var afterSave: String?
    private var timer: Timer?
    private var subscriptions: Set<AnyCancellable> = []
    private static let checkpointKey = "activeLift"
    /// Nobody lifts this long: the workout was forgotten.
    private static let longest: TimeInterval = 4 * 3600

    override init() {
        super.init()
        #if DEBUG
        if let scene = Demo.scene { show(scene); return }
        #endif
        trainer.wearer = { [weak self] in self?.wearer ?? .unassigned }
        timer = Timer.scheduledTimer(withTimeInterval: 1, repeats: true) { [weak self] _ in self?.tick() }
        // After the change has landed, so that the link reads the new value.
        trainer.$state.receive(on: DispatchQueue.main).sink { [weak self] state in self?.follow(state) }.store(in: &subscriptions)
        trainer.$live.receive(on: DispatchQueue.main).sink { [weak self] live in self?.followPause(live) }.store(in: &subscriptions)
        trainer.cues.receive(on: DispatchQueue.main).sink { [weak self] cue in self?.countdown(cue) }.store(in: &subscriptions)
        recover()
    }

    /// The app was opened or came back.
    func appeared() {
        guard !isDemo else { return }
        if let summary, Date().timeIntervalSince(summary.ended) >= Summary.shownFor { self.summary = nil }
        trainer.resume()
    }

    /// Not in the middle of a workout: it belongs to the one who started it.
    func choose(_ next: Wearer) {
        guard !active, next != wearer else { return }
        wearer = next
        UserDefaults.standard.set(next.rawValue, forKey: "wearer")
        dismissed = nil
        trainer.reset()
        trainer.resume()
        prepareHealth()
    }

    // MARK: Health permission

    private var types: Set<HKSampleType> { [.workoutType(), heartType, energyType] }

    /// Asks before the first workout, so that it can begin without a question.
    func prepareHealth() {
        guard !isDemo, !active, !askingHealth, wearer.slot != nil, HKHealthStore.isHealthDataAvailable() else { return }
        askingHealth = true
        health.requestAuthorization(toShare: types, read: types) { _, _ in
            DispatchQueue.main.async {
                self.askingHealth = false
                if self.phase == .starting { self.begin() }
            }
        }
    }

    // MARK: Starting

    /// By hand.
    func start() {
        end = LiftEnd(sawOpen: trainer.state?.lifting(for: wearer) == true)
        startedByTrainer = false
        ask()
    }

    /// The trainer runs the workout: one that opens for this watch's wearer starts it here. Once the trainer has had the
    /// wearer's workout open during a lift, closing it, or moving on to somebody else's, ends and saves the lift.
    private func follow(_ state: TrainerLinkState?) {
        guard let state else { return }
        if !state.lifting(for: wearer) { dismissed = nil }
        guard active else {
            guard !dismissedLately, state.lifting(for: wearer) else { return }
            end = LiftEnd(sawOpen: true)
            startedByTrainer = true
            ask()
            return
        }
        guard phase != .saving, phase != .recovering else { return }
        let step = end.follow(state, wearer: wearer)
        if step.opened, phase != .starting { checkpoint() }
        if step.over { endWithTrainer() }
    }

    private func ask() {
        guard !active, wearer.slot != nil else { return }
        summary = nil
        phase = .starting
        guard HKHealthStore.isHealthDataAvailable() else { begin(); return }
        guard !askingHealth else { return }        // the question is on the screen already
        askingHealth = true
        health.requestAuthorization(toShare: types, read: types) { _, _ in
            DispatchQueue.main.async {
                self.askingHealth = false
                if self.phase == .starting { self.begin() }
            }
        }
    }

    private func begin() {
        if startedByTrainer, trainer.state?.lifting(for: wearer) == false {
            phase = .idle
            return
        }
        started = Date(); elapsed = 0; clock = LiftClock()
        heartRate = nil; heartDate = nil; calories = nil
        collecting = false; finishing = false
        sessionWatch = SessionWatch()
        dismissed = nil; endingOnTrainer = nil; afterSave = nil
        WKInterfaceDevice.current().play(.start)
        guard health.authorizationStatus(for: .workoutType()) == .sharingAuthorized else {
            apply(.running, at: started)
            return
        }
        let configuration = HKWorkoutConfiguration()
        configuration.activityType = .traditionalStrengthTraining
        configuration.locationType = .indoor
        do {
            let next = try HKWorkoutSession(healthStore: health, configuration: configuration)
            let nextBuilder = next.associatedWorkoutBuilder()
            let source = HKLiveWorkoutDataSource(healthStore: health, workoutConfiguration: configuration)
            source.enableCollection(for: heartType, predicate: nil)
            nextBuilder.dataSource = source
            next.delegate = self; nextBuilder.delegate = self
            session = next; builder = nextBuilder
            checkpoint()
            next.startActivity(with: started)
            nextBuilder.beginCollection(withStart: started) { success, error in
                DispatchQueue.main.async {
                    guard self.session === next, self.builder === nextBuilder else { return }
                    guard success else { self.failedStart(error?.localizedDescription ?? "The workout could not start"); return }
                    self.collecting = true
                    if next.state == .ended { self.finish(at: next.endDate ?? Date()) }
                }
            }
        } catch { failedStart(error.localizedDescription) }
    }

    /// A late callback must never reach the next workout: let go of both delegates first.
    private func failedStart(_ reason: String) {
        let previous = session
        previous?.delegate = nil
        builder?.delegate = nil
        builder?.discardWorkout()
        session = nil; builder = nil; collecting = false
        if let previous, previous.state != .ended { previous.end() }
        forgetCheckpoint()
        // The trainer's state would start it again at once.
        if startedByTrainer { dismissed = Date() }
        phase = .idle
        say(reason)
    }

    // MARK: Taken back after a restart of the app

    private func checkpoint() {
        guard recording else { return }
        UserDefaults.standard.set(try? JSONEncoder().encode(Checkpoint(started: started, sawOpen: end.sawOpen)), forKey: Self.checkpointKey)
    }
    private func forgetCheckpoint() { UserDefaults.standard.removeObject(forKey: Self.checkpointKey) }

    func recover() {
        guard session == nil, phase == .idle, let data = UserDefaults.standard.data(forKey: Self.checkpointKey),
              let saved = try? JSONDecoder().decode(Checkpoint.self, from: data) else { return }
        phase = .recovering
        health.recoverActiveWorkoutSession { recovered, _ in
            DispatchQueue.main.async {
                guard let recovered else {
                    self.forgetCheckpoint()
                    self.phase = .idle
                    self.follow(self.trainer.state)
                    return
                }
                let builder = recovered.associatedWorkoutBuilder()
                self.session = recovered; self.builder = builder; self.started = saved.started
                self.end = LiftEnd(sawOpen: saved.sawOpen)
                // One that ended while the app was away is only finished off. Shown as running, it would stand still.
                guard recovered.state == .running || recovered.state == .paused else {
                    self.abandon("Your earlier workout had ended.")
                    return
                }
                builder.dataSource = HKLiveWorkoutDataSource(healthStore: self.health, workoutConfiguration: recovered.workoutConfiguration)
                builder.delegate = self; recovered.delegate = self
                self.collecting = true; self.finishing = false
                self.sessionWatch = SessionWatch()
                self.phase = recovered.state == .paused ? .paused : .running
                self.trainer.resume()
            }
        }
    }

    // MARK: Following the trainer

    /// The trainer is done with this lift's workout: end and save the lift.
    private func endWithTrainer() {
        guard phase == .running || phase == .paused else { return }
        let discarding = endingOnTrainer == false
        endingOnTrainer = nil
        if discarding { discard() } else { endHere() }      // the wearer asked for that a moment ago
    }

    /// The trainer paused or resumed this wearer's workout: follow, so that time and calories match.
    private func followPause(_ live: TrainerLive?) {
        guard let live, live.lifting(for: wearer), active else { trainerPaused = false; return }
        defer { trainerPaused = live.paused }
        guard live.paused != trainerPaused else { return }
        if live.paused, phase == .running {
            if let session { session.pause() } else { apply(.paused, at: Date()) }
        } else if !live.paused, phase == .paused {
            if let session { session.resume() } else { apply(.running, at: Date()) }
        }
    }

    /// The end of a set, felt: strong pulses at 2 and 1 left, a longer burst at 0. They are 0.35 s apart so that watchOS
    /// plays each one.
    private func countdown(_ cue: TrainerCue) {
        guard countdownTaps, phase == .running, cue.for(wearer) else { return }
        let device = WKInterfaceDevice.current()
        let burst: [WKHapticType] = cue.left == 0 ? [.notification, .stop, .notification] : [.notification, .stop]
        for (i, type) in burst.enumerated() {
            if i == 0 { device.play(type); continue }
            DispatchQueue.main.asyncAfter(deadline: .now() + 0.35 * Double(i)) { device.play(type) }
        }
    }

    /// Looks at the trainer's state once more when the workout has settled: it may have changed while starting or saving.
    private func settle() {
        DispatchQueue.main.async { [weak self] in
            guard let self, self.phase == .running || self.phase == .paused else { return }
            self.follow(self.trainer.state)
        }
    }

    // MARK: Ending

    /// The wearer is done. The trainer ends it too and keeps their sets; a partner goes on. The link closes with this
    /// watch's workout, so that waits for the trainer's answer, two seconds at most.
    func requestEnd(saving: Bool) {
        guard phase == .running || phase == .paused, endingOnTrainer == nil else { return }
        func finish() { if saving { endHere() } else { discard() } }
        // Out of reach the trainer may still have it open: when the link comes back, that must not start another.
        if end.sawOpen { dismissed = Date() }
        guard trainer.state?.lifting(for: wearer) == true else { finish(); return }
        endingOnTrainer = saving
        func over(_ note: String?) {
            guard endingOnTrainer != nil else { return }        // answered, or the trainer closed it first
            endingOnTrainer = nil
            afterSave = note
            finish()
            if let note, !saving { say(note) }
        }
        let late = DispatchWorkItem { over("End it on the trainer too: it didn’t answer.") }
        DispatchQueue.main.asyncAfter(deadline: .now() + 2, execute: late)
        trainer.send(.end, wearer: wearer) { [weak self] result in
            late.cancel()
            switch result {
            case .success, .failure(.notInWorkout):
                // Its state says so in a moment. If that never gets here, the next workout may start after 20 s.
                if self?.dismissed != nil { self?.dismissed = Date().addingTimeInterval(20 - 3600) }
                over(nil)
            case .failure: over("End it on the trainer too.")
            }
        }
    }

    private func endHere() {
        guard phase == .running || phase == .paused else { return }
        phase = .saving
        if let session { session.end() } else { apply(.ended, at: Date()) }
    }

    /// Ends the workout without saving it.
    private func discard() {
        guard phase == .running || phase == .paused else { return }
        collecting = false; finishing = true
        builder?.discardWorkout()
        session?.end()
        letGo()
        WKInterfaceDevice.current().play(.stop)
        say("Nothing was saved to Health.")
    }

    private func letGo() {
        forgetCheckpoint()
        session = nil; builder = nil; collecting = false
        clock.stop(at: Date())
        heartRate = nil; calories = nil
        phase = .idle
    }

    /// Lets go of a workout whose session is no longer alive, so that a new one can start. Health saves what it has of it, if
    /// it will. Nothing here waits for that: the watch must not hang on a dead session.
    private func abandon(_ note: String) {
        let dead = session, deadBuilder = builder
        deadSessions += 1
        dead?.delegate = nil; deadBuilder?.delegate = nil
        letGo()
        say(note)
        if let deadBuilder {
            if deadBuilder.elapsedTime > 0 {
                let end = deadBuilder.startDate.map { $0.addingTimeInterval(deadBuilder.elapsedTime) } ?? Date()
                deadBuilder.endCollection(withEnd: end) { ended, _ in
                    if ended { deadBuilder.finishWorkout { _, _ in } } else { deadBuilder.discardWorkout() }
                }
            } else {
                deadBuilder.discardWorkout()
            }
        }
        if let dead, dead.state != .ended { dead.end() }
        // If the trainer still has the wearer's workout open, a new lift starts at once.
        if deadSessions <= 3 { trainer.resume(); follow(trainer.state) } else { dismissed = Date() }
    }

    private func finish(at date: Date) {
        guard !finishing, let builder else { return }
        finishing = true; collecting = false; phase = .saving
        let bpm = HKUnit.count().unitDivided(by: .minute())
        let heart = builder.statistics(for: heartType)
        var done = Summary(ended: Date(), duration: builder.elapsedTime, calories: calories,
                           averageHeart: heart?.averageQuantity()?.doubleValue(for: bpm),
                           highestHeart: heart?.maximumQuantity()?.doubleValue(for: bpm), saved: false, note: nil)
        func show(_ workout: HKWorkout?, _ error: Error?) {
            DispatchQueue.main.async {
                guard self.builder === builder else { return }
                done.saved = workout != nil
                done.note = self.afterSave ?? (workout == nil ? error?.localizedDescription : nil)
                self.finished(done)
            }
        }
        builder.endCollection(withEnd: date) { success, error in
            guard success else { show(nil, error); return }
            builder.finishWorkout { workout, error in show(workout, error) }
        }
    }

    private func finished(_ done: Summary) {
        letGo()
        summary = done
        WKInterfaceDevice.current().play(done.saved ? .success : .stop)
        DispatchQueue.main.asyncAfter(deadline: .now() + Summary.shownFor) { [weak self] in
            if self?.summary == done { self?.summary = nil }
        }
    }

    func dismissSummary() { summary = nil }

    private func say(_ text: String) {
        notice = text
        DispatchQueue.main.asyncAfter(deadline: .now() + 5) { [weak self] in if self?.notice == text { self?.notice = nil } }
    }

    // MARK: Every second

    private func tick() {
        let now = Date()
        trainer.tend(now: now)
        guard phase == .running || phase == .paused else { return }
        elapsed = builder?.elapsedTime ?? clock.elapsed(at: now)
        if sessionWatch.stalled(healthElapsed: builder?.elapsedTime ?? 0, running: phase == .running && collecting && session != nil, now: now) {
            abandon("That workout had stopped recording.")
            return
        }
        if now.timeIntervalSince(started) >= Self.longest, endingOnTrainer == nil {
            dismissed = now
            afterSave = "The watch ended it after four hours."
            endHere()
            return
        }
        guard phase == .running else { return }
        if let bpm = heartRate, TrainerLinkProtocol.isFresh(heartDate, now: now), now.timeIntervalSince(heartSent) >= 1 {
            heartSent = now
            trainer.sendHeart(bpm, wearer: wearer)
        }
        if trainer.takesControls, let kcal = calories, kcal > 0, now.timeIntervalSince(energySent) >= 10 {
            energySent = now
            trainer.send(.energy(kcal), wearer: wearer)
        }
    }

    // MARK: HealthKit

    func workoutSession(_ workoutSession: HKWorkoutSession, didChangeTo toState: HKWorkoutSessionState,
                        from fromState: HKWorkoutSessionState, date: Date) {
        DispatchQueue.main.async {
            guard workoutSession === self.session else { return }
            self.apply(toState, at: date)
        }
    }

    /// The session's new state, or the same steps without one.
    private func apply(_ state: HKWorkoutSessionState, at date: Date) {
        switch state {
        case .running: clock.run(at: date); phase = .running
        case .paused: clock.stop(at: date); phase = .paused
        case .ended:
            clock.stop(at: date)
            if collecting { finish(at: date) }
            else if session == nil {
                finished(Summary(ended: date, duration: clock.elapsed(at: date), saved: false,
                                 note: afterSave ?? "Allow Health for Home Gym to measure and save your workouts."))
            }
        default: break
        }
    }

    func workoutSession(_ workoutSession: HKWorkoutSession, didFailWithError error: Error) {
        DispatchQueue.main.async {
            guard workoutSession === self.session else { return }
            if self.collecting { self.finish(at: Date()) }
            else if !self.finishing { self.failedStart(error.localizedDescription) }
        }
    }

    func workoutBuilderDidCollectEvent(_ workoutBuilder: HKLiveWorkoutBuilder) {}

    func workoutBuilder(_ workoutBuilder: HKLiveWorkoutBuilder, didCollectDataOf collectedTypes: Set<HKSampleType>) {
        let heart = workoutBuilder.statistics(for: heartType)
        let bpm = heart?.mostRecentQuantity()?.doubleValue(for: HKUnit.count().unitDivided(by: .minute()))
        let at = heart?.mostRecentQuantityDateInterval()?.end
        let kcal = workoutBuilder.statistics(for: energyType)?.sumQuantity()?.doubleValue(for: .kilocalorie())
        DispatchQueue.main.async {
            guard workoutBuilder === self.builder else { return }
            if collectedTypes.contains(self.heartType), let bpm, let at { self.heartRate = bpm; self.heartDate = at }
            if let kcal { self.calories = kcal }
        }
    }

    // MARK: Pictures

    #if DEBUG
    private var isDemo: Bool { Demo.scene != nil }
    /// A page with made-up data. No timer, no Bluetooth and nothing of Health.
    private func show(_ scene: Demo.Scene) {
        wearer = scene == .place ? .unassigned : .first
        guard scene != .place, scene != .home, scene != .settings else { return }
        if scene == .summary { summary = Demo.summary; return }
        Demo.fill(trainer, scene)
        phase = .running
        elapsed = 1421; heartRate = 128; calories = 164
    }
    #else
    private var isDemo: Bool { false }
    #endif
}

/// Counts while the workout runs and stands still while it is paused.
private struct LiftClock {
    private var gone: TimeInterval = 0
    private var since: Date?
    func elapsed(at now: Date) -> TimeInterval { gone + (since.map { max(0, now.timeIntervalSince($0)) } ?? 0) }
    mutating func run(at now: Date) { if since == nil { since = now } }
    mutating func stop(at now: Date) { gone = elapsed(at: now); since = nil }
}
