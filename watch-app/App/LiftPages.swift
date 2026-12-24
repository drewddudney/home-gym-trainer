import LiftCore
import SwiftUI
import WatchKit

/// The pages of a lift: the weight in the middle, where it opens, the workout's controls on the left, the music on the right.
/// While there is no trainer to control, the middle page shows the time and heart rate with a button to reconnect.
struct LiftPages: View {
    enum Page { case controls, weight, music }
    @ObservedObject var lift: LiftWorkout
    @ObservedObject var trainer: TrainerLink
    @State private var page = LiftPages.opening
    @State private var askEnd = false
    @State private var askDiscard = false

    var body: some View {
        TabView(selection: $page) {
            ControlsPage(lift: lift, trainer: trainer, controls: lift.controls, askEnd: $askEnd).tag(Page.controls)
            Group {
                if trainer.takesControls {
                    WeightPage(lift: lift, trainer: trainer, controls: lift.controls)
                } else {
                    ReconnectPage(lift: lift, trainer: trainer, controls: lift.controls)
                }
            }
            .tag(Page.weight)
            MusicPage(trainer: trainer, controls: lift.controls).tag(Page.music)
        }
        .tabViewStyle(.page)
        .overlay(alignment: .bottom) {
            if let doing {
                Text(doing).font(Theme.words(13, .semibold)).foregroundStyle(Theme.label)
                    .padding(.horizontal, 12).padding(.vertical, 6)
                    .background(Theme.raised, in: Capsule())
                    .allowsHitTesting(false)
            }
        }
        .confirmationDialog("End workout?", isPresented: $askEnd, titleVisibility: .visible) {
            Button("End and save") { end(saving: true) }
            Button("End without saving", role: .destructive) {
                // Asked once more, after this dialog has gone.
                DispatchQueue.main.asyncAfter(deadline: .now() + 0.4) { askDiscard = true }
            }
            Button("Keep lifting", role: .cancel) {}
        } message: {
            Text("Ends it on the trainer too. Your sets are saved there.")
        }
        .alert("Discard this lift?", isPresented: $askDiscard) {
            Button("Discard", role: .destructive) { end(saving: false) }
            Button("Keep lifting", role: .cancel) {}
        } message: {
            Text("Nothing is saved to Apple Health. The trainer keeps the sets you did.")
        }
    }

    /// What the watch is busy with, over the pages: the trainer can still be controlled.
    private var doing: String? {
        switch lift.phase {
        case .starting: return "Starting…"
        case .recovering: return "Getting your lift back…"
        case .saving: return "Saving…"
        case .idle, .running, .paused: return nil
        }
    }

    private func end(saving: Bool) {
        lift.requestEnd(saving: saving)
        withAnimation { page = .weight }
    }

    private static var opening: Page {
        #if DEBUG
        switch Demo.scene {
        case .controls: return .controls
        case .music: return .music
        default: break
        }
        #endif
        return .weight
    }
}

private extension View {
    /// A page that fills the screen, its first line beside the clock.
    func page() -> some View {
        frame(maxWidth: .infinity, maxHeight: .infinity, alignment: .topLeading)
            .padding(.horizontal, 4)
            .padding(.top, Theme.top)
            .ignoresSafeArea(edges: .top)
            .background(Theme.ground.ignoresSafeArea())
    }
}

// MARK: - Weight

/// The movement, the weight with − and + (and the Digital Crown), and weight on and off. The weight changes between sets;
/// during a set the buttons say so instead.
private struct WeightPage: View {
    @ObservedObject var lift: LiftWorkout
    @ObservedObject var trainer: TrainerLink
    @ObservedObject var controls: TrainerControls
    @State private var crown: Double = 0
    @State private var crownReady = false

    var body: some View {
        let live = trainer.live ?? TrainerLive()
        let shown = controls.shownWeight
        let canChange = trainer.takesControls && live.canChangeWeight(for: lift.wearer)
        // No scrolling (it fits a 41 mm screen): the Digital Crown only ever means weight.
        VStack(alignment: .leading, spacing: 0) {
            Heading(text: heading(live), dot: live.paused ? Theme.second : live.weightOn ? Theme.accent : Theme.unlit)
            HStack(spacing: 0) {
                step("minus", label: "Less weight", enabled: canChange) { controls.step(-1) }
                Spacer(minLength: 2)
                VStack(spacing: -2) {
                    Text(shown.map(Self.pounds) ?? "—")
                        .font(Theme.figure(48))
                        .foregroundStyle(controls.target != nil ? Theme.accent : live.paused ? Theme.second : Theme.label)
                        .contentTransition(.numericText())
                        .lineLimit(1).minimumScaleFactor(0.5)
                    // A bar's weight is the total of both arms, as on the trainer's screen.
                    Text(live.weightIsTotal ? "lb total" : "lb").font(Theme.words(12, .medium)).foregroundStyle(Theme.second)
                }
                .accessibilityElement(children: .ignore)
                .accessibilityLabel(shown.map { "\(Self.pounds($0)) pounds\(live.weightIsTotal ? " total" : "")" } ?? "No weight yet")
                Spacer(minLength: 2)
                step("plus", label: "More weight", enabled: canChange) { controls.step(1) }
            }
            .padding(.top, 4)
            // `live` is the picture this button was drawn from: weight on counts for that one only.
            WideButton(title: live.weightOn ? "Weight on" : "Weight off", busy: busy, bright: live.weightOn) {
                controls.toggleWeight(shown: live)
            }
            .accessibilityLabel(live.weightOn ? "Weight on. Double tap to turn it off" : "Weight off. Double tap to turn it on")
            .padding(.top, 8)
            footer(live).padding(.top, 8)
        }
        .page()
        .focusable(true)
        .focusEffectDisabled()
        .digitalCrownRotation($crown, from: live.weightKnown ? live.minWeight : 0, through: max(live.maxWeight, 1), by: 1,
                              sensitivity: .low, isContinuous: false, isHapticFeedbackEnabled: true)
        .onAppear { crown = shown ?? 0; crownReady = true }
        .onChange(of: shown) { _, value in if let value, abs(value - crown) >= 0.5 { crown = value } }
        .onChange(of: crown) { _, value in
            guard crownReady, let shown = controls.shownWeight, abs(value - shown) >= 0.5 else { return }
            // Turned when the weight can't change: the crown goes back, so the next turn starts from the weight.
            if !controls.turn(to: value) { crown = shown }
        }
    }

    private var busy: Bool { if case .weight = controls.busy { return true } else { return false } }

    private func heading(_ live: TrainerLive) -> String {
        if live.paused { return "Paused" }
        if !live.yourSet(lift.wearer) { return "Partner’s set" }
        if let move = trainer.words?.movement, !move.isEmpty { return move }
        return "Lifting"
    }

    private func step(_ icon: String, label: String, enabled: Bool, action: @escaping () -> Void) -> some View {
        Button(action: action) {
            Image(systemName: icon)
                .font(Theme.words(20, .bold))
                .foregroundStyle(enabled ? Theme.label : Theme.unlit)
                .frame(width: 46, height: 46)
                .background(Theme.raised, in: Circle())
        }
        .buttonStyle(.plain)
        .accessibilityLabel(label)
    }

    @ViewBuilder private func footer(_ live: TrainerLive) -> some View {
        if let note = controls.note {
            Remark(text: note, color: Theme.accent)
        } else if let rest = trainer.rest {
            // Until it runs out, then the heart rate and time again.
            TimelineView(.explicit([rest.endsAt])) { _ in
                if rest.showing(at: Date()) { restLine(rest) } else { heartLine }
            }
        } else if controls.lifting, !live.yourSet(lift.wearer), live.weightKnown {
            Remark(text: "Their weight, their set")
        } else if controls.lifting, !live.weightChangeAllowed, live.weightKnown {
            Remark(text: "Weight changes between sets")
        } else {
            heartLine
        }
    }

    private var heartLine: some View {
        HStack(spacing: 5) {
            Image(systemName: "heart.fill").font(Theme.words(11, .bold)).foregroundStyle(Theme.bad)
            Text(Theme.number(lift.heartRate)).font(Theme.figure(16)).foregroundStyle(Theme.label)
            Spacer(minLength: 4)
            Text(Theme.clock(lift.elapsed)).font(Theme.figure(13)).foregroundStyle(Theme.second)
        }
        .accessibilityElement(children: .combine)
    }

    /// The time left. watchOS keeps a timer text going by itself, with the wrist down too.
    private func restLine(_ rest: RestCountdown) -> some View {
        let now = Date(), color = rest.frozen ? Theme.second : Theme.accent
        return HStack(alignment: .firstTextBaseline, spacing: 6) {
            Text("Rest").font(Theme.words(13, .semibold))
            if rest.frozen {
                Text(Theme.clock(Double(rest.frozenSeconds))).font(Theme.figure(20))
            } else {
                Text(timerInterval: min(now, rest.endsAt)...rest.endsAt, countsDown: true).font(Theme.figure(20))
            }
            Spacer(minLength: 0)
        }
        .foregroundStyle(color)
        .accessibilityElement(children: .ignore)
        .accessibilityLabel(rest.frozen ? "Rest paused, \(rest.frozenSeconds) seconds left"
                                        : "Rest, \(Int(rest.remaining(at: now).rounded(.up))) seconds left")
    }

    private static func pounds(_ value: Double) -> String {
        value.rounded() == value ? String(Int(value)) : String(format: "%.1f", value)
    }
}

// MARK: - Without the trainer

/// Still the lift: time, heart rate and calories go on. The link looks for the trainer by itself; the button starts it over.
private struct ReconnectPage: View {
    @ObservedObject var lift: LiftWorkout
    @ObservedObject var trainer: TrainerLink
    @ObservedObject var controls: TrainerControls

    var body: some View {
        let notice = trainer.notice
        VStack(alignment: .leading, spacing: 0) {
            Heading(text: notice.title, dot: notice.trying ? Theme.accent : Theme.unlit)
            Text(Theme.clock(lift.elapsed)).font(Theme.figure(40))
                .foregroundStyle(lift.phase == .paused ? Theme.second : Theme.label)
                .accessibilityLabel("Time \(Theme.clock(lift.elapsed))")
            HStack(alignment: .firstTextBaseline, spacing: 5) {
                Image(systemName: "heart.fill").font(Theme.words(11, .bold)).foregroundStyle(Theme.bad)
                Text(Theme.number(lift.heartRate)).font(Theme.figure(18))
                Spacer(minLength: 4)
                Text(Theme.number(lift.calories)).font(Theme.figure(18))
                Text("cal").font(Theme.words(12, .medium)).foregroundStyle(Theme.second)
            }
            .foregroundStyle(Theme.label)
            .accessibilityElement(children: .ignore)
            .accessibilityLabel("Heart rate \(Theme.number(lift.heartRate)), \(Theme.number(lift.calories)) calories")
            WideButton(title: notice.trying ? LinkNotice.buttonTrying : LinkNotice.button, icon: "arrow.clockwise",
                       busy: notice.trying, bright: true, enabled: notice.canRetry) {
                WKInterfaceDevice.current().play(notice.canRetry ? .click : .failure)
                trainer.reconnect()
            }
            .accessibilityLabel(notice.trying ? "Reconnecting to the trainer. Double tap to start over" : LinkNotice.button)
            .padding(.top, 8)
            Remark(text: controls.note ?? notice.detail).padding(.top, 6)
        }
        .page()
    }
}

// MARK: - Controls

private struct ControlsPage: View {
    @ObservedObject var lift: LiftWorkout
    @ObservedObject var trainer: TrainerLink
    @ObservedObject var controls: TrainerControls
    @Binding var askEnd: Bool

    var body: some View {
        let paused = trainer.live?.paused == true
        let lost = trainer.takesControls ? nil : trainer.notice
        ScrollView {
            VStack(alignment: .leading, spacing: 0) {
                Heading(text: lost?.title ?? "Controls the trainer")
                LazyVGrid(columns: [GridItem(.flexible()), GridItem(.flexible())], spacing: 10) {
                    if let lost {
                        control("Reconnect", "arrow.clockwise", lost.canRetry ? Theme.accent : Theme.second, busy: lost.trying) {
                            WKInterfaceDevice.current().play(lost.canRetry ? .click : .failure)
                            trainer.reconnect()
                        }
                    } else {
                        control(paused ? "Resume" : "Pause", paused ? "play.fill" : "pause.fill",
                                busy: controls.busy == .pause || controls.busy == .resume) { controls.pauseOrResume(paused: paused) }
                        control("Skip", "forward.end.fill", busy: controls.busy == .next) { controls.next() }
                        control("Back", "backward.end.fill", busy: controls.busy == .previous) { controls.previous() }
                    }
                    control("End", "xmark", Theme.bad) { askEnd = true }
                        .disabled(lift.phase != .running && lift.phase != .paused)
                    control("Water Lock", "drop.fill") { WKInterfaceDevice.current().enableWaterLock() }
                }
                .padding(.top, 12)
                if let note = controls.note { Remark(text: note, color: Theme.accent).padding(.top, 12) }
                Remark(text: lost == nil ? "End finishes your workout on the trainer too. Your sets are saved there."
                       : "Pause, Skip and Back come back with the trainer. Until then End only ends this watch’s workout.")
                    .padding(.top, 20)
            }
            .padding(.horizontal, 4)
            .padding(.top, Theme.top)
        }
        .ignoresSafeArea(edges: .top)
        .background(Theme.ground.ignoresSafeArea())
    }

    private func control(_ title: String, _ icon: String, _ color: Color = Theme.label, busy: Bool = false,
                         action: @escaping () -> Void) -> some View {
        Button(action: action) {
            VStack(spacing: 5) {
                ZStack {
                    Circle().fill(Theme.raised)
                    if busy { ProgressView().tint(Theme.label) } else { Image(systemName: icon).font(Theme.words(21, .bold)).foregroundStyle(color) }
                }
                .frame(width: 60, height: 60)
                Text(title).font(Theme.words(13, .medium)).foregroundStyle(Theme.label).lineLimit(1).minimumScaleFactor(0.7)
            }
            .frame(maxWidth: .infinity)
        }
        .buttonStyle(.plain)
        .accessibilityLabel(title)
    }
}

// MARK: - Music

/// The trainer's own player while it plays (or played in the last five minutes). Otherwise what plays on the watch or its
/// iPhone, which is also right when the phone plays through the trainer's loudspeakers.
private struct MusicPage: View {
    @ObservedObject var trainer: TrainerLink
    @ObservedObject var controls: TrainerControls
    @State private var showPhone = false

    var body: some View {
        Group {
            if let live = trainer.live, live.musicLoaded, trainer.musicActive { player(live) } else { NowPlayingView() }
        }
        .sheet(isPresented: $showPhone) { NowPlayingView() }
        .background(Theme.ground.ignoresSafeArea())
    }

    private func player(_ live: TrainerLive) -> some View {
        let title = trainer.words?.title ?? ""
        return ScrollView {
            VStack(alignment: .leading, spacing: 0) {
                Heading(text: live.musicFromPhone ? "Music from a phone" : "Music on the trainer")
                Text(title.isEmpty ? "Unknown track" : title)
                    .font(Theme.words(21, .bold)).foregroundStyle(Theme.label).lineLimit(2).padding(.top, 6)
                Text(trainer.words?.artist ?? "").font(Theme.words(15)).foregroundStyle(Theme.second).lineLimit(1).padding(.top, 2)
                HStack {
                    key("backward.fill", label: "Previous track", size: 44) { controls.music(.musicPrevious) }
                    Spacer(minLength: 4)
                    key(live.musicPlaying ? "pause.fill" : "play.fill", label: live.musicPlaying ? "Pause" : "Play",
                        size: 60, bright: true) { controls.music(live.musicPlaying ? .musicPause : .musicPlay) }
                    Spacer(minLength: 4)
                    key("forward.fill", label: "Next track", size: 44) { controls.music(.musicNext) }
                }
                .padding(.top, 18)
                if let note = controls.note { Remark(text: note, color: Theme.accent).padding(.top, 8) }
                Button { showPhone = true } label: {
                    Text("Phone and watch audio").font(Theme.words(13, .medium)).foregroundStyle(Theme.second)
                        .frame(maxWidth: .infinity, minHeight: 30)
                }
                .buttonStyle(.plain)
                .padding(.top, 10)
            }
            .padding(.horizontal, 4)
            .padding(.top, Theme.top)
        }
        .ignoresSafeArea(edges: .top)
    }

    private func key(_ icon: String, label: String, size: CGFloat, bright: Bool = false, action: @escaping () -> Void) -> some View {
        Button(action: action) {
            Image(systemName: icon)
                .font(Theme.words(bright ? 22 : 16, .bold))
                .foregroundStyle(bright ? Color.black : Theme.label)
                .frame(width: size, height: size)
                .background(bright ? Theme.label : Theme.raised, in: Circle())
        }
        .buttonStyle(.plain)
        .accessibilityLabel(label)
    }
}
